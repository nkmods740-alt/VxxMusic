require('dotenv').config();
const fs = require('fs');
const os = require('os');
const path = require('path');
const crypto = require('crypto');
const express = require('express');
const helmet = require('helmet');
const rateLimit = require('express-rate-limit');
const jwt = require('jsonwebtoken');
const multer = require('multer');
const { ConfigStore } = require('./configStore');
const TelegramBotController = require('./telegramBot');

function createServerApp(options = {}) {
  const app = express();
  const configStore = options.configStore || new ConfigStore({
    dataDir: options.dataDir,
    jwtSecret: options.jwtSecret,
    requireStrongJwtSecret: options.requireStrongJwtSecret,
  });
  const runtimeState = {
    pairingCodes: new Map(),
    disambiguations: new Map(),
    splitPlans: new Map(),
    processedCallbacks: new Map(),
  };

  const bot = options.bot || new TelegramBotController(configStore, runtimeState);

  app.use(helmet());
  app.use(express.json({ limit: '5mb' }));
  app.use(
    '/api/',
    rateLimit({
      windowMs: 60 * 1000,
      max: options.rateLimitMax || 120,
      standardHeaders: true,
      legacyHeaders: false,
    })
  );

  const pairFailedAttemptLimiter = rateLimit({
    windowMs: options.pairRateLimitWindowMs || 15 * 60 * 1000,
    max: options.pairRateLimitMax || 5,
    skipSuccessfulRequests: true,
    standardHeaders: true,
    legacyHeaders: false,
    message: {
      ok: false,
      message: 'Too many failed pairing attempts. Wait 15 minutes or generate a new /pair code in Telegram.',
    },
  });

  // Disk-backed Multer upload storage (avoids 50 MB RAM buffering; cleaned up in finally)
  const uploadTempDir = path.join(os.tmpdir(), 'vxx-share-uploads');
  if (!fs.existsSync(uploadTempDir)) {
    fs.mkdirSync(uploadTempDir, { recursive: true });
  }
  const upload = multer({
    storage: multer.diskStorage({
      destination: (_req, _file, cb) => cb(null, uploadTempDir),
      filename: (_req, file, cb) => {
        const safeBase = path.basename(file.originalname || 'file.bin').replace(/[^a-zA-Z0-9._-]/g, '_');
        cb(null, `${Date.now()}-${crypto.randomBytes(6).toString('hex')}-${safeBase}`);
      },
    }),
    limits: { fileSize: 50 * 1024 * 1024 },
  });

  const JWT_ISSUER = 'vxx-share-backend';
  const JWT_AUDIENCE = 'vxx-share-android';

  function signDeviceToken(payload) {
    return jwt.sign(
      {
        ...payload,
        keyVersion: configStore.getJwtKeyVersion(),
      },
      configStore.getJwtSecret(),
      {
        algorithm: 'HS256',
        issuer: JWT_ISSUER,
        audience: JWT_AUDIENCE,
        jwtid: crypto.randomUUID(),
        expiresIn: configStore.getJwtExpiresIn(),
      }
    );
  }

  function requireAuth(req, res, next) {
    const authHeader = req.headers.authorization || '';
    if (!authHeader.startsWith('Bearer ')) {
      return res.status(401).json({ ok: false, error: 'Authorization Bearer token required' });
    }
    const token = authHeader.slice(7);
    try {
      const decoded = jwt.verify(token, configStore.getJwtSecret(), {
        algorithms: ['HS256'],
        issuer: JWT_ISSUER,
        audience: JWT_AUDIENCE,
      });
      if ((decoded.keyVersion || 1) !== configStore.getJwtKeyVersion()) {
        return res.status(401).json({ ok: false, error: 'Session invalidated after JWT rotation' });
      }
      if (!decoded.deviceId || !decoded.telegramUserId) {
        return res.status(401).json({ ok: false, error: 'Invalid device token claims' });
      }
      if (configStore.isDeviceRevoked(decoded.deviceId)) {
        return res.status(401).json({ ok: false, error: 'Device access has been revoked' });
      }
      const dev = configStore.getDevice(decoded.deviceId);
      if (!dev || String(dev.telegramUserId || '') !== String(decoded.telegramUserId || '')) {
        return res.status(401).json({ ok: false, error: 'Paired device not found or ownership mismatch' });
      }
      req.user = decoded;
      req.device = dev;
      next();
    } catch (_) {
      return res.status(401).json({ ok: false, error: 'Invalid or expired token' });
    }
  }

  // Public health check (never exposes secrets)
  app.get('/api/health', async (_req, res) => {
    const check = await bot.testConnection();
    const proxy = configStore.getProxyConfig();
    const startupProxyValid = configStore.startupProxyValidation ? Boolean(configStore.startupProxyValidation.ok) : true;
    const startupProxyError = !startupProxyValid && configStore.startupProxyValidation
      ? bot.sanitizeText(configStore.startupProxyValidation.error || 'Invalid proxy config')
      : null;
    res.json({
      ok: true,
      service: 'Vxx Share Backend',
      telegramConnected: Boolean(check.ok),
      botUsername: check.botUsername || null,
      proxyEnabled: Boolean(proxy.enabled),
      proxyType: proxy.type,
      startupProxyValid,
      startupProxyError,
      proxyStatus: !startupProxyValid
        ? startupProxyError
        : proxy.enabled
          ? check.ok
            ? `Connected via ${String(proxy.type).toUpperCase()}`
            : check.error || 'Proxy error'
          : 'Direct',
      message: check.ok ? 'Telegram Bot online' : check.error || 'Telegram disconnected',
    });
  });

  // Single-use, short-expiry pairing with /pair code generated by authorized Telegram user (failed attempts strictly rate-limited)
  app.post('/api/pair', pairFailedAttemptLimiter, (req, res) => {
    const { pairingCode, deviceName, deviceId } = req.body || {};
    if (!pairingCode || !deviceId) {
      return res.status(400).json({ ok: false, message: 'pairingCode and deviceId are required.' });
    }
    const cleanDeviceId = String(deviceId).trim();
    if (!/^[a-zA-Z0-9._-]{3,128}$/.test(cleanDeviceId)) {
      return res.status(400).json({ ok: false, message: 'Invalid deviceId format.' });
    }
    const codeKey = String(pairingCode).trim().toUpperCase();
    if (!/^[A-F0-9]{6,16}$/.test(codeKey)) {
      return res.status(403).json({ ok: false, message: 'Invalid, expired, or already-used /pair code. Run /pair in Telegram.' });
    }

    const mem = runtimeState.pairingCodes.get(codeKey);
    const customExpiry = mem ? mem.expiresAt : undefined;
    const entry = configStore.consumePairingCode(codeKey, customExpiry);
    runtimeState.pairingCodes.delete(codeKey);

    if (!entry) {
      return res.status(403).json({ ok: false, message: 'Invalid, expired, or already-used /pair code. Run /pair in Telegram.' });
    }

    const cleanDeviceName = String(deviceName || 'Android Device')
      .replace(/[\x00-\x1f\x7f]/g, '')
      .trim()
      .slice(0, 80) || 'Android Device';

    configStore.setPairedUser(entry.telegramUserId, {
      ...entry,
      activeDeviceId: cleanDeviceId,
    });
    configStore.upsertDevice({
      deviceId: cleanDeviceId,
      deviceName: cleanDeviceName,
      telegramUserId: entry.telegramUserId,
      chatId: entry.chatId,
      files: [],
    });

    const token = signDeviceToken({
      deviceId: cleanDeviceId,
      deviceName: cleanDeviceName,
      telegramUserId: entry.telegramUserId,
      telegramUsername: entry.telegramUsername,
      chatId: entry.chatId,
    });

    return res.json({
      ok: true,
      token,
      deviceId: cleanDeviceId,
      deviceName: cleanDeviceName,
      telegramUserId: entry.telegramUserId,
      telegramUsername: entry.telegramUsername,
      message: 'Device paired securely.',
    });
  });

  // Insecure public auto-registration permanently disabled (regardless of AUTO_REGISTER_DEVICE env var)
  app.post('/api/device/register', (_req, res) => {
    return res.status(403).json({
      ok: false,
      message: 'Public auto-registration is disabled. Generate a one-time /pair code in Telegram and pair from Android Settings.',
    });
  });

  app.get('/api/device/register/status', (_req, res) => {
    return res.status(403).json({
      ok: false,
      message: 'Public device registration is disabled. Use /api/pair with a one-time Telegram /pair code.',
    });
  });

  app.get('/api/devices', requireAuth, (req, res) => {
    const devices = configStore.listDevicesForUser(req.user.telegramUserId);
    res.json({ ok: true, devices, currentDeviceId: req.user.deviceId });
  });

  app.post('/api/devices/:deviceId/select', requireAuth, (req, res) => {
    const targetId = String(req.params.deviceId || '').trim();
    const targetDev = configStore.getDevice(targetId);
    if (!targetDev || String(targetDev.telegramUserId) !== String(req.user.telegramUserId)) {
      return res.status(403).json({ ok: false, message: 'Device not found or belongs to another user.' });
    }
    const ok = configStore.setActiveDeviceForUser(req.user.telegramUserId, targetId);
    if (!ok) {
      return res.status(404).json({ ok: false, message: 'Could not activate device.' });
    }
    return res.json({ ok: true, activeDeviceId: targetId, message: `Active device switched to ${targetDev.deviceName}` });
  });

  app.post('/api/devices/:deviceId/revoke', requireAuth, async (req, res) => {
    const targetId = String(req.params.deviceId || '').trim();
    const targetDev = configStore.getDevice(targetId);
    if (!targetDev || String(targetDev.telegramUserId) !== String(req.user.telegramUserId)) {
      return res.status(403).json({ ok: false, message: 'Device not found or belongs to another user.' });
    }
    configStore.revokeDevice(targetId);
    await bot
      .sendMessage(
        req.user.chatId || req.user.telegramUserId,
        bot.formatCard([
          `Device Revoked: ${targetDev.deviceName || targetId}`,
          'Status: Access revoked on device.',
        ])
      )
      .catch(() => {});
    return res.json({ ok: true, deviceId: targetId, message: 'Device access revoked.' });
  });

  app.post('/api/device/revoke', requireAuth, async (req, res) => {
    configStore.revokeDevice(req.user.deviceId);
    await bot
      .sendMessage(
        req.user.chatId || req.user.telegramUserId,
        bot.formatCard([
          `Device Revoked: ${req.user.deviceName || req.user.deviceId}`,
          'Status: Access revoked on Android device.',
        ])
      )
      .catch(() => {});
    res.json({ ok: true, message: 'Device access revoked.' });
  });

  app.get('/api/transfers/history', requireAuth, (req, res) => {
    const history = configStore.getTransferHistoryForUser(req.user.telegramUserId, req.query.limit);
    res.json({ ok: true, history });
  });

  app.get('/api/telegram/status', requireAuth, async (_req, res) => {
    const check = await bot.testConnection();
    const proxy = configStore.getProxyConfig();
    res.json({
      ok: true,
      telegramConnected: Boolean(check.ok),
      botUsername: check.botUsername || null,
      proxyEnabled: Boolean(proxy.enabled),
      proxyType: proxy.type,
      proxyStatus: proxy.enabled ? (check.ok ? 'Connected' : check.error) : 'Direct',
      message: check.ok ? 'Connected' : check.error,
    });
  });

  // Centralized editable backend configuration (never returns secrets)
  app.get('/api/config', requireAuth, (_req, res) => {
    res.json({ ok: true, config: configStore.getSafeSummary() });
  });

  app.post('/api/config', requireAuth, async (req, res) => {
    const result = configStore.updateConfig(req.body || {});
    if (!result.ok) {
      return res.status(400).json({ ok: false, message: result.error });
    }
    if (req.body && req.body.proxy !== undefined) {
      await bot.restartTransport();
    }
    res.json({ ok: true, config: result.summary, message: 'Backend configuration updated.' });
  });

  app.post('/api/proxy/configure', requireAuth, async (req, res) => {
    const result = configStore.updateProxyConfig(req.body || {});
    if (!result.ok) {
      return res.status(400).json({ ok: false, message: result.error });
    }
    await bot.restartTransport();
    const check = await bot.testConnection();
    const proxy = configStore.getProxyConfig();
    res.json({
      ok: Boolean(check.ok) || !proxy.enabled,
      message: proxy.enabled
        ? check.ok
          ? `Proxy connected (${String(proxy.type).toUpperCase()})`
          : check.error
        : 'Direct connection active (proxy disabled).',
    });
  });

  app.post('/api/proxy/test', requireAuth, async (_req, res) => {
    const check = await bot.testConnection();
    res.json({ ok: Boolean(check.ok), message: check.ok ? check.message || 'Connection OK' : check.error });
  });

  // Sync permitted file metadata index from paired Android device
  app.post('/api/index/sync', requireAuth, (req, res) => {
    const { deviceName, files } = req.body || {};
    if (!Array.isArray(files)) {
      return res.status(400).json({ ok: false, message: 'Invalid index payload' });
    }
    const cleanDeviceName = String(deviceName || req.user.deviceName || 'Android Device')
      .replace(/[\x00-\x1f\x7f]/g, '')
      .trim()
      .slice(0, 80) || 'Android Device';
    configStore.upsertDevice({
      deviceId: req.user.deviceId,
      deviceName: cleanDeviceName,
      telegramUserId: req.user.telegramUserId,
      chatId: req.user.chatId || req.user.telegramUserId,
      files,
    });
    res.json({ ok: true, message: `Indexed ${files.length} permitted items.` });
  });

  // Fetch Telegram-confirmed commands for this authenticated Android device
  app.get('/api/commands/pending', requireAuth, (req, res) => {
    const deviceId = req.user.deviceId;
    const pending = configStore
      .getPendingCommands()
      .filter(
        (c) =>
          c.deviceId === deviceId &&
          String(c.telegramUserId || '') === String(req.user.telegramUserId || '') &&
          c.telegramConfirmed &&
          !c.androidConfirmed &&
          ['waiting_android', 'in_progress'].includes(c.status)
      );
    res.json({ ok: true, pending });
  });

  // Update command approval/progress/completion/failure/cancellation state and notify Telegram
  app.post('/api/commands/respond', requireAuth, async (req, res) => {
    const { commandId, approved, status, progressText, error } = req.body || {};
    if (!commandId) {
      return res.status(400).json({ ok: false, message: 'commandId is required' });
    }
    const cmd = configStore.getCommand(commandId);
    if (
      !cmd ||
      cmd.deviceId !== req.user.deviceId ||
      String(cmd.telegramUserId || '') !== String(req.user.telegramUserId || '')
    ) {
      return res.status(404).json({ ok: false, message: 'Pending command not found' });
    }

    if (approved === false || status === 'cancelled') {
      cmd.status = 'cancelled';
      cmd.updatedAt = Date.now();
      configStore.updateCommand(cmd);
      configStore.addTransferHistory({
        id: crypto.randomUUID(),
        commandId: cmd.commandId,
        deviceId: req.user.deviceId,
        telegramUserId: req.user.telegramUserId,
        fileName: cmd.command,
        sizeBytes: cmd.totalBytes || 0,
        direction: 'Online (Telegram)',
        status: 'Cancelled',
        details: 'Cancelled on device',
        createdAt: Date.now(),
      });
      await bot
        .sendMessage(
          cmd.chatId,
          bot.formatCard([`Command: ${cmd.command}`, 'Status: Transfer cancelled.'])
        )
        .catch(() => {});
      return res.json({ ok: true, message: 'Transfer cancelled' });
    }

    if (status === 'in_progress') {
      cmd.androidConfirmed = true;
      cmd.status = 'in_progress';
      cmd.progressText = progressText || 'Transfer in progress';
      cmd.updatedAt = Date.now();
      configStore.updateCommand(cmd);
      await bot
        .sendMessage(
          cmd.chatId,
          bot.formatCard([`Command: ${cmd.command}`, `Status: ${cmd.progressText}`])
        )
        .catch(() => {});
      return res.json({ ok: true, message: 'Transfer in progress' });
    }

    if (status === 'completed') {
      cmd.androidConfirmed = true;
      cmd.status = 'completed';
      cmd.updatedAt = Date.now();
      configStore.updateCommand(cmd);
      configStore.addTransferHistory({
        id: crypto.randomUUID(),
        commandId: cmd.commandId,
        deviceId: req.user.deviceId,
        telegramUserId: req.user.telegramUserId,
        fileName: cmd.targetName || cmd.folderName || cmd.command,
        sizeBytes: cmd.totalBytes || 0,
        direction: 'Online (Telegram)',
        status: 'Success',
        details: `${cmd.command} (${(cmd.uploadedFileIds || []).length}/${cmd.fileCount || 1})`,
        createdAt: Date.now(),
      });
      await bot
        .sendMessage(
          cmd.chatId,
          bot.formatCard([`Command: ${cmd.command}`, 'Status: Transfer completed'])
        )
        .catch(() => {});
      return res.json({ ok: true, message: 'Transfer completed' });
    }

    if (status === 'failed') {
      cmd.androidConfirmed = false; // Allow retry when owner taps Retry
      cmd.status = 'failed';
      cmd.error = error || 'Transfer failed';
      cmd.updatedAt = Date.now();
      configStore.updateCommand(cmd);
      configStore.addTransferHistory({
        id: crypto.randomUUID(),
        commandId: cmd.commandId,
        deviceId: req.user.deviceId,
        telegramUserId: req.user.telegramUserId,
        fileName: cmd.targetName || cmd.folderName || cmd.command,
        sizeBytes: cmd.totalBytes || 0,
        direction: 'Online (Telegram)',
        status: 'Failed',
        details: cmd.error,
        createdAt: Date.now(),
      });
      await bot
        .sendMessage(
          cmd.chatId,
          bot.formatCard([`Command: ${cmd.command}`, `Status: Transfer failed (${cmd.error})`]),
          {
            inline_keyboard: [[
              { text: 'Retry Transfer', callback_data: `retry:${cmd.commandId}` },
              { text: 'Cancel', callback_data: `cancel:${cmd.commandId}` },
            ]],
          }
        )
        .catch(() => {});
      return res.json({ ok: true, message: 'Failure recorded' });
    }

    cmd.androidConfirmed = true;
    cmd.status = 'in_progress';
    cmd.updatedAt = Date.now();
    configStore.updateCommand(cmd);
    await bot
      .sendMessage(
        cmd.chatId,
        bot.formatCard([`Command: ${cmd.command}`, 'Status: Transfer in progress'])
      )
      .catch(() => {});
    return res.json({ ok: true, message: 'Approved for upload' });
  });

  // Upload file or packaged folder ZIP from Android -> stream safely to paired Telegram chat
  app.post('/api/files/upload', requireAuth, upload.single('file'), async (req, res) => {
    const uploadedPath = req.file ? req.file.path : null;
    try {
      if (!req.file) {
        return res.status(400).json({ ok: false, message: 'No file uploaded' });
      }
      if (req.file.size > 50 * 1024 * 1024) {
        return res.status(413).json({ ok: false, message: 'File too large (exceeds 50 MB Telegram limit)' });
      }
      const commandId = req.body.commandId ? String(req.body.commandId).trim() : '';
      const sourceFileId = req.body.fileId ? String(req.body.fileId).trim() : '';

      if (!commandId) {
        return res.status(400).json({ ok: false, message: 'commandId is required for authorized Telegram transfer' });
      }

      const cmd = configStore.getCommand(commandId);
      if (!cmd || cmd.deviceId !== req.user.deviceId || String(cmd.telegramUserId || '') !== String(req.user.telegramUserId || '')) {
        return res.status(403).json({ ok: false, message: 'Transfer command not found or unauthorized for this device' });
      }
      if (!cmd.telegramConfirmed) {
        return res.status(403).json({ ok: false, message: 'Transfer has not been confirmed by authorized Telegram owner' });
      }
      if (cmd.status === 'cancelled') {
        return res.status(409).json({ ok: false, message: 'Transfer cancelled' });
      }
      if (cmd.status === 'completed') {
        return res.status(409).json({ ok: false, message: 'Duplicate upload blocked (already completed)' });
      }
      if (sourceFileId && Array.isArray(cmd.uploadedFileIds) && cmd.uploadedFileIds.includes(sourceFileId)) {
        return res.status(409).json({ ok: false, message: 'Duplicate file upload blocked for command' });
      }

      const fileName = req.body.fileName || req.file.originalname || 'file.bin';
      const caption =
        req.body.caption ||
        bot.formatCard([
          `File Name: ${fileName}`,
          `File Size: ${bot.formatBytes(req.file.size)}`,
          `Device: ${req.device.deviceName || req.user.deviceId}`,
          'Status: Transfer completed',
        ]);

      const tgRes = await bot.sendDocumentStreamOrPath(
        req.user.chatId || req.user.telegramUserId,
        uploadedPath,
        fileName,
        caption
      );
      if (tgRes && tgRes.ok) {
        if (sourceFileId) {
          cmd.uploadedFileIds = Array.isArray(cmd.uploadedFileIds) ? cmd.uploadedFileIds : [];
          cmd.uploadedFileIds.push(sourceFileId);
        }
        cmd.updatedAt = Date.now();
        configStore.updateCommand(cmd);
        configStore.addTransferHistory({
          id: crypto.randomUUID(),
          commandId: cmd.commandId,
          deviceId: req.user.deviceId,
          telegramUserId: req.user.telegramUserId,
          fileName,
          sizeBytes: req.file.size,
          direction: 'Online (Telegram)',
          status: 'Uploaded',
          details: `Sent to Telegram (${cmd.command})`,
          createdAt: Date.now(),
        });
        return res.json({
          ok: true,
          fileName,
          sizeBytes: req.file.size,
          telegramMessageId: String(tgRes.result.message_id),
          message: 'Sent to Telegram successfully',
        });
      }
      return res.status(502).json({ ok: false, message: 'Telegram Bot API rejected file' });
    } catch (err) {
      const safeErr = typeof bot.sanitizeText === 'function' ? bot.sanitizeText(err.message) : 'Relay error';
      return res.status(502).json({ ok: false, message: `Telegram relay failed: ${safeErr}` });
    } finally {
      if (uploadedPath) {
        fs.unlink(uploadedPath, () => {});
      }
    }
  });

  // Multer error handler (including >50 MB LIMIT_FILE_SIZE)
  app.use((err, _req, res, _next) => {
    if (err && err.code === 'LIMIT_FILE_SIZE') {
      return res.status(413).json({ ok: false, message: 'File too large (exceeds 50 MB Telegram limit)' });
    }
    const safeErr = typeof bot.sanitizeText === 'function'
      ? bot.sanitizeText(err ? err.message : 'Internal server error')
      : 'Internal server error';
    return res.status(500).json({ ok: false, message: safeErr });
  });

  return { app, configStore, runtimeState, bot };
}

if (require.main === module) {
  try {
    const PORT = parseInt(process.env.PORT || '8443', 10);
    const { app, bot } = createServerApp();
    bot.startPolling();
    app.listen(PORT, () => {
      console.log(`Vxx Share Secure Backend listening on port ${PORT} (place behind HTTPS TLS proxy in production)`);
    });
  } catch (err) {
    console.error(err && err.message ? err.message : err);
    process.exit(1);
  }
}

module.exports = { createServerApp };
