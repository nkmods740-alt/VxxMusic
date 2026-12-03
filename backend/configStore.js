const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { parseMtprotoSecret } = require('./mtprotoProxy');
const { VxxDatabase } = require('./database');

function readJsonSafe(filePath, fallback) {
  try {
    if (!fs.existsSync(filePath)) return fallback;
    const raw = fs.readFileSync(filePath, 'utf8');
    return JSON.parse(raw);
  } catch (_) {
    return fallback;
  }
}

function isWeakSecret(secret) {
  if (!secret || typeof secret !== 'string') return true;
  const trimmed = secret.trim();
  if (trimmed.length < 32) return true;
  const lower = trimmed.toLowerCase();
  const knownPlaceholders = [
    'dev-only-change-in-production',
    'change_me_to_a_strong_random_secret_32_chars',
    'change_me_generate_with_openssl_rand_hex_32',
    'your_jwt_secret_here',
    'your_32_plus_char_random_secret',
    'secret',
    'changeme',
    'default_secret',
    'test_secret',
  ];
  if (knownPlaceholders.some((p) => lower.includes(p))) return true;
  if (new Set(trimmed).size < 8) return true;
  return false;
}

function parseUserIdList(raw) {
  const arr = Array.isArray(raw)
    ? raw
    : String(raw || '')
        .split(',')
        .map((s) => s.trim())
        .filter(Boolean);
  const valid = [];
  const invalid = [];
  for (const item of arr) {
    const s = String(item).trim();
    if (/^\d{3,20}$/.test(s)) {
      if (!valid.includes(s)) valid.push(s);
    } else if (s.length > 0) {
      invalid.push(s);
    }
  }
  return { valid, invalid };
}

function validateProxyConfig(input = {}) {
  const rawType = String(input.type || 'direct').trim().toLowerCase();
  const normalizedType = ['mtproto', 'socks5', 'https', 'direct'].includes(rawType)
    ? rawType
    : null;
  if (!normalizedType) {
    return { ok: false, error: 'Unsupported proxy type. Expected mtproto, socks5, https, or direct.' };
  }

  const enabled = normalizedType === 'direct' ? false : Boolean(input.enabled);
  const host = String(input.host || '').trim();
  const defaultPort = normalizedType === 'mtproto' ? '443' : (normalizedType === 'https' ? '8080' : '1080');
  const port = parseInt(input.port || defaultPort, 10);
  const secret = String(input.secret || '').trim();
  const username = String(input.username || '').trim();
  const password = String(input.password || '');
  const scheme = String(input.scheme || 'http').trim().toLowerCase() === 'https' ? 'https' : 'http';

  if (enabled) {
    if (!host || /[\s/\\@:]/.test(host)) {
      return { ok: false, error: 'Valid proxy host is required when proxy is enabled.' };
    }
    if (!Number.isInteger(port) || port < 1 || port > 65535) {
      return { ok: false, error: 'Proxy port must be between 1 and 65535.' };
    }
    if (normalizedType === 'mtproto') {
      const parsed = parseMtprotoSecret(secret);
      if (!parsed.valid) {
        return { ok: false, error: parsed.error };
      }
    }
  }

  return {
    ok: true,
    proxy: {
      enabled,
      type: normalizedType,
      host,
      port: Number.isInteger(port) ? port : 443,
      secret,
      username,
      password,
      scheme,
    },
  };
}

class ConfigStore {
  constructor(options = {}) {
    this.dataDir = options.dataDir || process.env.VXX_DATA_DIR || path.join(__dirname, 'data');
    this.configFile = path.join(this.dataDir, 'config.json');
    this.stateFile = path.join(this.dataDir, 'state.json');

    this.db = new VxxDatabase(this.dataDir);
    this.jwtSecret = this.loadOrInitJwtSecret(options);
    this.migrateLegacyFilesIfNeeded();
    this.config = this.loadOrInitConfig();
    this.startupProxyValidation = validateProxyConfig(this.config.proxy);
  }

  close() {
    this.db.close();
  }

  migrateLegacyFilesIfNeeded() {
    const existingCfg = this.db.getConfigJson();
    if (!existingCfg && fs.existsSync(this.configFile)) {
      const legacyCfg = readJsonSafe(this.configFile, null);
      if (legacyCfg && typeof legacyCfg === 'object') {
        legacyCfg.autoRegisterDevice = false;
        this.db.saveConfigJson(legacyCfg);
      }
    }
    if (fs.existsSync(this.stateFile) && this.db.getPairedDeviceCount() === 0) {
      const legacyState = readJsonSafe(this.stateFile, null);
      if (legacyState && typeof legacyState === 'object') {
        const users = legacyState.pairedUsers || {};
        for (const [uid, entry] of Object.entries(users)) {
          this.db.setPairedUser(uid, {
            ...(entry || {}),
            activeDeviceId: legacyState.activeDeviceId || undefined,
          });
        }
        const devices = legacyState.devices || {};
        for (const dev of Object.values(devices)) {
          if (dev && dev.deviceId && !dev.revoked) {
            this.db.upsertDevice(dev);
          }
        }
        if (Array.isArray(legacyState.pendingCommands)) {
          for (const cmd of legacyState.pendingCommands) {
            if (cmd && cmd.commandId && cmd.deviceId) {
              this.db.insertPendingCommand(cmd);
            }
          }
        }
      }
    }
  }

  loadOrInitJwtSecret(options = {}) {
    const isProd = process.env.NODE_ENV === 'production' || options.requireStrongJwtSecret === true;
    const rawCandidate = options.jwtSecret !== undefined ? options.jwtSecret : process.env.JWT_SECRET;
    const candidate = typeof rawCandidate === 'string' ? rawCandidate.trim() : '';

    if (candidate) {
      if (isWeakSecret(candidate)) {
        throw new Error(
          'FATAL: JWT_SECRET is a placeholder or too weak (minimum 32 high-entropy characters required).'
        );
      }
      return candidate;
    }

    if (isProd) {
      throw new Error(
        'FATAL: JWT_SECRET environment variable is required in production mode. Refusing to start without a strong secret.'
      );
    }

    console.warn('[VxxShare] WARNING: JWT_SECRET not set (non-production). Using ephemeral in-memory random key.');
    return crypto.randomBytes(32).toString('hex');
  }

  loadOrInitConfig() {
    const envProxyType = (process.env.PROXY_TYPE || 'socks5').trim().toLowerCase();
    const envProxyEnabled = process.env.PROXY_ENABLED === 'true';
    const envProxy = validateProxyConfig({
      enabled: envProxyEnabled,
      type: envProxyEnabled ? envProxyType : (['mtproto', 'socks5', 'https', 'direct'].includes(envProxyType) ? envProxyType : 'direct'),
      host: process.env.PROXY_HOST || process.env.MTPROTO_PROXY_SERVER || '',
      port: process.env.PROXY_PORT || process.env.MTPROTO_PROXY_PORT || (envProxyType === 'mtproto' ? '443' : '1080'),
      secret: process.env.PROXY_SECRET || process.env.MTPROTO_PROXY_SECRET || '',
      username: process.env.PROXY_USERNAME || '',
      password: process.env.PROXY_PASSWORD || '',
      scheme: process.env.HTTPS_PROXY_SCHEME || 'http',
    });

    if (envProxyEnabled && !envProxy.ok) {
      console.warn(`[VxxShare] Invalid startup proxy environment configuration: ${envProxy.error}`);
    }

    const envUsers = parseUserIdList(process.env.ALLOWED_TELEGRAM_USER_IDS || '').valid;
    const saved = this.db.getConfigJson();
    const merged = {
      proxy: (saved && saved.proxy) || (envProxy.ok ? envProxy.proxy : { enabled: envProxyEnabled, type: envProxyType, host: '', port: 443, secret: '', username: '', password: '', scheme: 'http', invalidReason: envProxy.error }),
      allowedTelegramUserIds: (saved && Array.isArray(saved.allowedTelegramUserIds)) ? saved.allowedTelegramUserIds : envUsers,
      autoRegisterDevice: false,
      jwtExpiresIn: (saved && saved.jwtExpiresIn) || process.env.JWT_EXPIRES_IN || '30d',
      jwtKeyVersion: (saved && Number.isInteger(saved.jwtKeyVersion)) ? saved.jwtKeyVersion : 1,
      telegramApiId: (saved && saved.telegramApiId) || parseInt(process.env.TELEGRAM_API_ID || '0', 10) || 0,
    };

    if (!saved || saved.autoRegisterDevice !== false) {
      this.db.saveConfigJson(merged);
    }
    return merged;
  }

  saveConfig() {
    this.config.autoRegisterDevice = false;
    this.db.saveConfigJson(this.config);
  }

  getJwtSecret() {
    return this.jwtSecret;
  }

  getJwtKeyVersion() {
    return this.config.jwtKeyVersion || 1;
  }

  getJwtExpiresIn() {
    return this.config.jwtExpiresIn || '30d';
  }

  rotateJwtSecret() {
    this.jwtSecret = crypto.randomBytes(32).toString('hex');
    this.config.jwtKeyVersion = (this.config.jwtKeyVersion || 1) + 1;
    this.saveConfig();
    return this.config.jwtKeyVersion;
  }

  getAllowedUserIds() {
    const envIds = parseUserIdList(process.env.ALLOWED_TELEGRAM_USER_IDS || '').valid;
    const merged = new Set([...(this.config.allowedTelegramUserIds || []), ...envIds]);
    return Array.from(merged);
  }

  getProxyConfig() {
    return this.config.proxy;
  }

  updateProxyConfig(input) {
    const res = validateProxyConfig(input);
    if (!res.ok) return res;
    this.config.proxy = res.proxy;
    this.startupProxyValidation = res;
    this.saveConfig();
    return { ok: true, proxy: this.config.proxy };
  }

  updateConfig(patch = {}) {
    if (patch.proxy !== undefined) {
      const pRes = validateProxyConfig(patch.proxy);
      if (!pRes.ok) return pRes;
      this.config.proxy = pRes.proxy;
      this.startupProxyValidation = pRes;
    }

    if (patch.allowedTelegramUserIds !== undefined) {
      const parsed = parseUserIdList(patch.allowedTelegramUserIds);
      if (parsed.invalid.length > 0) {
        return { ok: false, error: `Invalid Telegram user ID(s): ${parsed.invalid.join(', ')}` };
      }
      this.config.allowedTelegramUserIds = parsed.valid;
    }

    if (patch.autoRegisterDevice === true) {
      return { ok: false, error: 'Public auto-registration is permanently disabled. Devices must pair using a one-time /pair code.' };
    }
    this.config.autoRegisterDevice = false;

    if (patch.jwtExpiresIn !== undefined) {
      const exp = String(patch.jwtExpiresIn).trim();
      if (!/^\d+[mhdw]$/.test(exp)) {
        return { ok: false, error: 'jwtExpiresIn must match <number>(m|h|d|w), e.g. 30d.' };
      }
      this.config.jwtExpiresIn = exp;
    }

    if (patch.rotateJwtSecret === true) {
      this.rotateJwtSecret();
    } else {
      this.saveConfig();
    }

    return { ok: true, summary: this.getSafeSummary() };
  }

  getSafeSummary() {
    const p = this.config.proxy || {};
    const token = (process.env.TELEGRAM_BOT_TOKEN || '').trim();
    const apiId = parseInt(process.env.TELEGRAM_API_ID || String(this.config.telegramApiId || 0), 10);
    const apiHash = (process.env.TELEGRAM_API_HASH || '').trim();
    return {
      botTokenConfigured: Boolean(token && token !== 'YOUR_TELEGRAM_BOT_TOKEN_HERE'),
      mtprotoApiCredsConfigured: apiId > 0 && apiHash.length > 0,
      proxy: {
        enabled: Boolean(p.enabled),
        type: p.type || 'direct',
        host: p.host || '',
        port: p.port || 443,
        scheme: p.scheme || 'http',
        hasSecret: Boolean(p.secret),
        hasCredentials: Boolean(p.username || p.password),
      },
      allowedTelegramUserIds: this.getAllowedUserIds(),
      autoRegisterDevice: false,
      jwtExpiresIn: this.config.jwtExpiresIn,
      jwtKeyVersion: this.config.jwtKeyVersion,
      pairedDeviceCount: this.db.getPairedDeviceCount(),
    };
  }

  createPairingCode(entry) {
    this.db.createPairingCode(entry);
  }

  consumePairingCode(code, customExpiryCheckMs) {
    return this.db.consumePairingCode(code, customExpiryCheckMs);
  }

  upsertDevice(device) {
    this.db.upsertDevice(device);
  }

  getDevice(deviceId) {
    return this.db.getDevice(deviceId, true);
  }

  getActiveDevice(preferredTelegramUserId) {
    return this.db.getActiveDevice(preferredTelegramUserId);
  }

  listDevicesForUser(telegramUserId) {
    return this.db.listDevicesForUser(telegramUserId);
  }

  setActiveDeviceForUser(telegramUserId, deviceId) {
    return this.db.setActiveDeviceForUser(telegramUserId, deviceId);
  }

  revokeDevice(deviceId) {
    this.db.revokeDevice(deviceId);
  }

  isDeviceRevoked(deviceId) {
    return this.db.isDeviceRevoked(deviceId);
  }

  setPairedUser(userId, entry) {
    this.db.setPairedUser(userId, entry);
  }

  hasPairedUser(userId) {
    return Boolean(this.db.getPairedUser(userId));
  }

  getPendingCommands() {
    return this.db.getPendingCommands();
  }

  getCommand(commandId) {
    return this.db.getCommand(commandId);
  }

  findActiveCommandByDedupeKey(dedupeKey) {
    return this.db.findActiveCommandByDedupeKey(dedupeKey);
  }

  insertPendingCommand(cmd) {
    return this.db.insertPendingCommand(cmd);
  }

  updateCommand(cmd) {
    this.db.updateCommand(cmd);
  }

  setPendingCommands(list) {
    this.db.replacePendingCommands(list);
  }

  addTransferHistory(entry) {
    this.db.addTransferHistory(entry);
  }

  getTransferHistoryForUser(telegramUserId, limit) {
    return this.db.getTransferHistoryForUser(telegramUserId, limit);
  }
}

module.exports = {
  ConfigStore,
  validateProxyConfig,
  parseUserIdList,
  isWeakSecret,
};
