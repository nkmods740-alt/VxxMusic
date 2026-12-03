const fs = require('fs');
const axios = require('axios');
const FormData = require('form-data');
const crypto = require('crypto');
const { SocksProxyAgent } = require('socks-proxy-agent');
const { HttpsProxyAgent } = require('https-proxy-agent');
const { parseMtprotoSecret, probeMtprotoProxy } = require('./mtprotoProxy');

const PAGE_SIZE = 10;
const TELEGRAM_MAX_BYTES = 50 * 1024 * 1024;
const FOLDER_SINGLE_ZIP_LIMIT = 45 * 1024 * 1024;
const FOLDER_SPLIT_PART_TARGET = 40 * 1024 * 1024;
const UNAPPROVED_TTL_MS = 30 * 60 * 1000;
const CALLBACK_REPLAY_TTL_MS = 10 * 60 * 1000;
const MAX_PROCESSED_CALLBACKS = 2000;

class TelegramBotController {
  constructor(configStore, runtimeState) {
    this.configStore = configStore;
    this.runtime = runtimeState || {};
    if (!this.runtime.pairingCodes) this.runtime.pairingCodes = new Map();
    if (!this.runtime.disambiguations) this.runtime.disambiguations = new Map();
    if (!this.runtime.splitPlans) this.runtime.splitPlans = new Map();
    if (!this.runtime.processedCallbacks) this.runtime.processedCallbacks = new Map();
    this.offset = 0;
    this.polling = false;
    this.botUsername = null;
    this.telegramConnected = false;
    this.lastError = null;
    this.mtprotoClient = null;
  }

  sanitizeText(input) {
    if (input === undefined || input === null) return '';
    let out = String(input);

    const secrets = new Set();
    const token = this.getToken();
    if (token && token !== 'YOUR_TELEGRAM_BOT_TOKEN_HERE') secrets.add(token);
    const envHash = (process.env.TELEGRAM_API_HASH || '').trim();
    if (envHash) secrets.add(envHash);
    const envJwt = (process.env.JWT_SECRET || '').trim();
    if (envJwt) secrets.add(envJwt);
    if (this.configStore && typeof this.configStore.getJwtSecret === 'function') {
      const storeJwt = String(this.configStore.getJwtSecret() || '').trim();
      if (storeJwt) secrets.add(storeJwt);
    }
    const envProxyPwd = (process.env.PROXY_PASSWORD || '').trim();
    if (envProxyPwd) secrets.add(envProxyPwd);
    const envProxySecret = (process.env.PROXY_SECRET || '').trim();
    if (envProxySecret) secrets.add(envProxySecret);
    const p = this.getProxy();
    if (p) {
      if (p.password) secrets.add(String(p.password));
      if (p.secret) secrets.add(String(p.secret));
      if (p.username && String(p.username).length >= 3) secrets.add(String(p.username));
    }

    for (const secret of secrets) {
      if (secret && secret.length >= 3) {
        out = out.split(secret).join('[REDACTED]');
      }
    }

    // Pattern-based redaction for Telegram Bot tokens, proxy URL creds, and JWTs
    out = out.replace(/bot\d{5,}:[A-Za-z0-9_-]{8,}/gi, 'bot[REDACTED]');
    out = out.replace(/\b\d{6,}:[A-Za-z0-9_-]{20,}\b/g, '[REDACTED_TOKEN]');
    out = out.replace(/([a-zA-Z0-9+.-]+:\/\/)([^/\s:@]+):([^/\s@]+)@/g, '$1[REDACTED]:[REDACTED]@');
    out = out.replace(/\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\b/g, '[REDACTED_JWT]');
    return out;
  }

  getToken() {
    return (process.env.TELEGRAM_BOT_TOKEN || '').trim();
  }

  getApiCredentials() {
    const apiId = parseInt(process.env.TELEGRAM_API_ID || String(this.configStore.config.telegramApiId || '0'), 10);
    const apiHash = (process.env.TELEGRAM_API_HASH || '').trim();
    return { apiId, apiHash, valid: apiId > 0 && apiHash.length > 0 };
  }

  getProxy() {
    return this.configStore.getProxyConfig();
  }

  isMtprotoMode() {
    const p = this.getProxy();
    return Boolean(p && p.enabled && p.type === 'mtproto');
  }

  getProxyAgent() {
    const p = this.getProxy();
    if (!p || !p.enabled || p.type === 'direct') {
      return undefined;
    }
    if (p.type === 'mtproto') {
      return undefined;
    }
    if (!p.host || !p.port) {
      throw new Error(`Proxy (${p.type}) is enabled without valid host/port; refusing unproxied fallback.`);
    }
    const auth = p.username
      ? `${encodeURIComponent(p.username)}:${encodeURIComponent(p.password || '')}@`
      : '';
    if (p.type === 'https') {
      const scheme = p.scheme === 'https' ? 'https' : 'http';
      return new HttpsProxyAgent(`${scheme}://${auth}${p.host}:${p.port}`);
    }
    return new SocksProxyAgent(`socks5h://${auth}${p.host}:${p.port}`);
  }

  createHttpClient() {
    const token = this.getToken();
    const agent = this.getProxyAgent();
    return axios.create({
      baseURL: `https://api.telegram.org/bot${token}`,
      timeout: 30000,
      httpsAgent: agent,
      httpAgent: agent,
      proxy: false,
    });
  }

  async testConnection() {
    if (this.isMtprotoMode()) {
      const p = this.getProxy();
      const parsed = parseMtprotoSecret(p.secret);
      if (!parsed.valid) {
        this.telegramConnected = false;
        this.lastError = parsed.error;
        return { ok: false, error: parsed.error };
      }

      const probe = await probeMtprotoProxy({
        host: p.host,
        port: p.port,
        secret: p.secret,
      });
      if (!probe.ok) {
        this.telegramConnected = false;
        this.lastError = this.sanitizeText(probe.error);
        return { ok: false, error: this.lastError };
      }

      const token = this.getToken();
      if (!token || token === 'YOUR_TELEGRAM_BOT_TOKEN_HERE') {
        this.telegramConnected = false;
        this.lastError = this.sanitizeText(`${probe.message}, but TELEGRAM_BOT_TOKEN is not configured.`);
        return { ok: false, error: this.lastError };
      }

      const apiCreds = this.getApiCredentials();
      if (!apiCreds.valid) {
        this.telegramConnected = false;
        this.lastError = this.sanitizeText(
          `${probe.message}. Set TELEGRAM_API_ID & TELEGRAM_API_HASH in backend/.env to tunnel Bot traffic through MTProto.`
        );
        return { ok: false, error: this.lastError };
      }

      if (this.mtprotoClient && this.mtprotoClient.connected && this.telegramConnected) {
        return {
          ok: true,
          botUsername: this.botUsername,
          message: this.sanitizeText(`${probe.message} (${probe.latencyMs}ms)`),
        };
      }

      return {
        ok: Boolean(this.telegramConnected),
        botUsername: this.botUsername,
        message: this.sanitizeText(probe.message),
        error: this.lastError || 'MTProto Bot session connecting…',
      };
    }

    if (!this.getToken() || this.getToken() === 'YOUR_TELEGRAM_BOT_TOKEN_HERE') {
      this.telegramConnected = false;
      this.lastError = 'TELEGRAM_BOT_TOKEN not configured on backend.';
      return { ok: false, error: this.lastError };
    }
    try {
      const client = this.createHttpClient();
      const res = await client.get('/getMe');
      if (res.data && res.data.ok) {
        this.telegramConnected = true;
        this.botUsername = res.data.result.username;
        this.lastError = null;
        return { ok: true, botUsername: this.botUsername };
      }
      this.telegramConnected = false;
      this.lastError = 'Telegram API returned failure.';
      return { ok: false, error: this.lastError };
    } catch (err) {
      this.telegramConnected = false;
      const p = this.getProxy();
      const safeErr = this.sanitizeText(err && err.message ? err.message : 'Unknown error');
      this.lastError = p && p.enabled
        ? `Proxy/Telegram connection error: ${safeErr}`
        : `Telegram connection error: ${safeErr}`;
      return { ok: false, error: this.lastError };
    }
  }

  async restartTransport() {
    this.polling = false;
    if (this.mtprotoClient) {
      try {
        await this.mtprotoClient.disconnect();
      } catch (_) {}
      this.mtprotoClient = null;
    }
    this.telegramConnected = false;
    this.startPolling();
  }

  startPolling() {
    if (this.polling) return;
    if (!this.getToken() || this.getToken() === 'YOUR_TELEGRAM_BOT_TOKEN_HERE') {
      console.warn('[VxxShare] Telegram polling paused: set TELEGRAM_BOT_TOKEN in backend/.env');
      return;
    }
    this.polling = true;
    if (this.isMtprotoMode()) {
      this.startMtprotoBot().catch((err) => {
        this.telegramConnected = false;
        const safeErr = this.sanitizeText(err && err.message ? err.message : 'MTProto start failed');
        this.lastError = safeErr;
        console.error('[VxxShare] MTProto start error:', safeErr);
      });
    } else {
      this.testConnection().then(() => this.pollLoop());
    }
  }

  async startMtprotoBot() {
    const p = this.getProxy();
    const parsed = parseMtprotoSecret(p.secret);
    if (!parsed.valid) {
      this.lastError = this.sanitizeText(parsed.error);
      console.warn('[VxxShare] Invalid MTProto proxy secret:', this.lastError);
      return;
    }

    const apiCreds = this.getApiCredentials();
    if (!apiCreds.valid) {
      this.lastError = 'TELEGRAM_API_ID and TELEGRAM_API_HASH are required for MTProto proxy transport.';
      console.warn('[VxxShare]', this.lastError);
      return;
    }

    let TelegramClient, Api, StringSession, NewMessage;
    try {
      ({ TelegramClient, Api } = require('telegram'));
      ({ StringSession } = require('telegram/sessions'));
      ({ NewMessage } = require('telegram/events'));
    } catch (_) {
      this.lastError = 'Run `npm install` in backend/ to install GramJS (`telegram`) for MTProto proxy support.';
      console.warn('[VxxShare]', this.lastError);
      return;
    }

    const client = new TelegramClient(
      new StringSession(''),
      apiCreds.apiId,
      apiCreds.apiHash,
      {
        connectionRetries: 5,
        proxy: {
          ip: p.host,
          port: Number(p.port),
          secret: parsed.normalizedHex,
          MTProxy: true,
        },
      }
    );

    this.mtprotoClient = client;
    await client.start({
      botAuthToken: this.getToken(),
    });

    const me = await client.getMe();
    this.botUsername = me && me.username ? me.username : null;
    this.telegramConnected = true;
    this.lastError = null;
    console.log(`[VxxShare] MTProto Bot connected via ${p.host}:${p.port} (@${this.botUsername || 'bot'})`);

    client.addEventHandler(async (event) => {
      try {
        const msg = event.message;
        if (!msg || !msg.message) return;
        const sender = await msg.getSender().catch(() => null);
        const chatId = msg.chatId ? String(msg.chatId) : (sender ? String(sender.id) : '');
        const userId = sender ? String(sender.id) : chatId;
        const username = (sender && (sender.username || sender.firstName)) || userId;
        await this.processTextCommand(chatId, userId, username, msg.message.trim());
      } catch (err) {
        console.error('[VxxShare] MTProto message error:', this.sanitizeText(err && err.message));
      }
    }, new NewMessage({}));

    client.addEventHandler(async (update) => {
      try {
        if (update instanceof Api.UpdateBotCallbackQuery) {
          const userId = String(update.userId || '');
          const authorized = this.isAuthorizedUser(userId);
          await client.invoke(
            new Api.messages.SetBotCallbackAnswer({
              queryId: update.queryId,
              ...(authorized ? {} : { message: 'Unauthorized Telegram account.', alert: true }),
            })
          ).catch(() => {});
          const data = update.data ? Buffer.from(update.data).toString('utf8') : '';
          let chatId = userId;
          if (update.peer) {
            if (update.peer.channelId) chatId = `-100${update.peer.channelId}`;
            else if (update.peer.chatId) chatId = `-${update.peer.chatId}`;
            else if (update.peer.userId) chatId = String(update.peer.userId);
          }
          await this.processCallbackData(chatId, userId, data, `mt:${String(update.queryId)}`);
        }
      } catch (err) {
        console.error('[VxxShare] MTProto callback error:', this.sanitizeText(err && err.message));
      }
    });
  }

  async pollLoop() {
    while (this.polling && !this.isMtprotoMode()) {
      try {
        const client = this.createHttpClient();
        const res = await client.get('/getUpdates', {
          params: { offset: this.offset, timeout: 20 },
          timeout: 25000,
        });
        if (res.data && res.data.ok) {
          this.telegramConnected = true;
          for (const update of res.data.result) {
            this.offset = update.update_id + 1;
            await this.handleUpdate(update);
          }
        }
      } catch (err) {
        this.telegramConnected = false;
        this.lastError = this.sanitizeText(err && err.message ? err.message : 'Polling error');
        await new Promise((r) => setTimeout(r, 4000));
      }
    }
  }

  isAuthorizedUser(userId) {
    if (userId === undefined || userId === null || userId === '') return false;
    const idStr = String(userId).trim();
    if (!/^\d{3,20}$/.test(idStr)) return false;
    const allowedIds = this.configStore.getAllowedUserIds();
    // Fail closed: require explicit numeric Telegram user ID in ALLOWED_TELEGRAM_USER_IDS
    if (!Array.isArray(allowedIds) || allowedIds.length === 0) return false;
    return allowedIds.includes(idStr);
  }

  formatCard(lines) {
    const safeLines = (Array.isArray(lines) ? lines : [lines]).map((l) => this.sanitizeText(l));
    return ['VXX SHARE', '━━━━━━━━━━━━━━', ...safeLines].join('\n');
  }

  formatBytes(bytes) {
    if (!bytes || bytes <= 0) return '0 B';
    const units = ['B', 'KB', 'MB', 'GB'];
    let idx = 0;
    let val = bytes;
    while (val >= 1024 && idx < units.length - 1) {
      val /= 1024;
      idx++;
    }
    return `${val.toFixed(idx === 0 ? 0 : 1)} ${units[idx]}`;
  }

  async sendMessage(chatId, text, replyMarkup) {
    const safeText = this.sanitizeText(text);
    if (this.isMtprotoMode()) {
      if (!this.mtprotoClient || !this.mtprotoClient.connected) {
        throw new Error('MTProto proxy session is not connected; refusing unproxied fallback.');
      }
      const options = { message: safeText };
      if (replyMarkup && Array.isArray(replyMarkup.inline_keyboard)) {
        const { Button } = require('telegram/tl/custom/button');
        options.buttons = replyMarkup.inline_keyboard.map((row) =>
          row.map((btn) => Button.inline(btn.text, Buffer.from(btn.callback_data, 'utf8')))
        );
      }
      await this.mtprotoClient.sendMessage(chatId, options);
      return;
    }

    const client = this.createHttpClient();
    const payload = { chat_id: chatId, text: safeText };
    if (replyMarkup) payload.reply_markup = replyMarkup;
    await client.post('/sendMessage', payload);
  }

  async sendDocumentStreamOrPath(chatId, filePath, fileName, caption) {
    const safeCaption = this.sanitizeText(caption || fileName);
    if (this.isMtprotoMode()) {
      if (!this.mtprotoClient || !this.mtprotoClient.connected) {
        throw new Error('MTProto proxy session is not connected; refusing unproxied fallback.');
      }
      const res = await this.mtprotoClient.sendFile(chatId, {
        file: filePath,
        caption: safeCaption,
        forceDocument: true,
        attributes: [],
      });
      return { ok: true, result: { message_id: res && res.id ? res.id : Date.now() } };
    }

    const client = this.createHttpClient();
    const form = new FormData();
    form.append('chat_id', String(chatId));
    form.append('caption', safeCaption);
    form.append('document', fs.createReadStream(filePath), { filename: fileName });
    const res = await client.post('/sendDocument', form, {
      headers: form.getHeaders(),
      maxBodyLength: Infinity,
      maxContentLength: Infinity,
    });
    return res.data;
  }

  async handleUpdate(update) {
    if (!update || typeof update !== 'object') return;
    if (update.callback_query) {
      await this.handleCallback(update.callback_query);
      return;
    }
    const msg = update.message;
    if (!msg || typeof msg.text !== 'string' || !msg.from || !msg.chat) return;

    const chatId = msg.chat.id;
    const userId = msg.from.id;
    const username = msg.from.username || msg.from.first_name || String(userId);
    await this.processTextCommand(chatId, userId, username, msg.text.trim());
  }

  parseCommandText(rawText) {
    if (typeof rawText !== 'string') return { cmdRaw: '', cmdLower: '', arg: '', invalid: true };
    const trimmed = rawText.trim();
    if (!trimmed || trimmed.length > 512 || /[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]/.test(trimmed)) {
      return { cmdRaw: '', cmdLower: '', arg: '', invalid: true };
    }
    const match = trimmed.match(/^(\S+)(?:\s+([\s\S]+))?$/);
    if (!match) return { cmdRaw: '', cmdLower: '', arg: '', invalid: true };
    let cmdToken = match[1];
    const atIdx = cmdToken.indexOf('@');
    if (atIdx > 0) {
      const botSuffix = cmdToken.slice(atIdx + 1);
      if (!/^[a-zA-Z0-9_]{3,32}$/.test(botSuffix)) {
        return { cmdRaw: '', cmdLower: '', arg: '', invalid: true };
      }
      cmdToken = cmdToken.slice(0, atIdx);
    }
    if (!/^\/[a-zA-Z0-9_]{1,32}$/.test(cmdToken)) {
      return { cmdRaw: '', cmdLower: '', arg: '', invalid: true };
    }
    let arg = (match[2] || '').trim();
    if (
      (arg.startsWith('"') && arg.endsWith('"') && arg.length >= 2) ||
      (arg.startsWith("'") && arg.endsWith("'") && arg.length >= 2)
    ) {
      arg = arg.slice(1, -1).trim();
    }
    return {
      cmdRaw: cmdToken,
      cmdLower: cmdToken.toLowerCase(),
      arg,
      invalid: false,
    };
  }

  validateFileNameArg(rawName) {
    if (typeof rawName !== 'string') return { ok: false, error: 'Missing filename.' };
    const name = rawName.trim();
    if (!name) return { ok: false, error: 'Usage: /SendMe <filename.ext>\nExample: /SendMe backup.zip' };
    if (
      name.length > 255 ||
      /[\x00-\x1f\x7f]/.test(name) ||
      name.includes('/') ||
      name.includes('\\') ||
      name.includes('..') ||
      name.startsWith('.') ||
      /[*?]/.test(name)
    ) {
      return {
        ok: false,
        error: 'Status: Invalid filename argument\nProvide an exact filename without paths or wildcards (e.g. /SendMe backup.zip).',
      };
    }
    return { ok: true, value: name };
  }

  validateFolderNameArg(rawFolder) {
    if (typeof rawFolder !== 'string') return { ok: false, error: 'Missing folder name.' };
    const folder = rawFolder.trim().replace(/\/+$/, '');
    if (!folder) return { ok: false, error: 'Usage: /SendMeFolder <FolderName>\nExample: /SendMeFolder Downloads' };
    if (
      folder.length > 255 ||
      /[\x00-\x1f\x7f]/.test(folder) ||
      folder.includes('\\') ||
      folder.includes('..') ||
      folder.startsWith('/') ||
      /[*?]/.test(folder) ||
      folder.split('/').some((seg) => !seg || seg.startsWith('.'))
    ) {
      return {
        ok: false,
        error: 'Status: Invalid folder argument\nProvide a permitted folder name without traversal or hidden segments (e.g. /SendMeFolder Downloads).',
      };
    }
    return { ok: true, value: folder };
  }

  cleanupStaleEntries() {
    const now = Date.now();
    const current = this.configStore.getPendingCommands();
    const filtered = current.filter((c) => {
      if (c.status === 'awaiting_telegram_approval' && now - (c.createdAt || now) > UNAPPROVED_TTL_MS) {
        return false;
      }
      return true;
    });
    if (filtered.length !== current.length) {
      this.configStore.setPendingCommands(filtered);
    }
    if (this.runtime && this.runtime.disambiguations) {
      for (const [k, v] of this.runtime.disambiguations.entries()) {
        if (now - v.createdAt > UNAPPROVED_TTL_MS) this.runtime.disambiguations.delete(k);
      }
    }
    if (this.runtime && this.runtime.splitPlans) {
      for (const [k, v] of this.runtime.splitPlans.entries()) {
        if (now - v.createdAt > UNAPPROVED_TTL_MS) this.runtime.splitPlans.delete(k);
      }
    }
    if (this.runtime && this.runtime.processedCallbacks) {
      for (const [k, expiresAt] of this.runtime.processedCallbacks.entries()) {
        if (expiresAt <= now) this.runtime.processedCallbacks.delete(k);
      }
    }
  }

  consumeCallbackReplayToken(callbackQueryId) {
    if (!callbackQueryId) return true;
    const key = String(callbackQueryId).trim();
    if (!key) return true;
    if (!this.runtime.processedCallbacks) {
      this.runtime.processedCallbacks = new Map();
    }
    const now = Date.now();
    const existingExpiry = this.runtime.processedCallbacks.get(key);
    if (existingExpiry && existingExpiry > now) {
      return false;
    }
    if (this.runtime.processedCallbacks.size >= MAX_PROCESSED_CALLBACKS) {
      this.cleanupStaleEntries();
      if (this.runtime.processedCallbacks.size >= MAX_PROCESSED_CALLBACKS) {
        const oldestKey = this.runtime.processedCallbacks.keys().next().value;
        if (oldestKey !== undefined) this.runtime.processedCallbacks.delete(oldestKey);
      }
    }
    this.runtime.processedCallbacks.set(key, now + CALLBACK_REPLAY_TTL_MS);
    return true;
  }

  verifyPendingOwnership(pending, userId, chatId) {
    if (!pending) {
      return { ok: false, error: 'Status: Transfer not found or expired.' };
    }
    const uid = String(userId).trim();
    const cid = String(chatId).trim();
    if (String(pending.telegramUserId || '') !== uid || String(pending.chatId || '') !== cid) {
      return {
        ok: false,
        error: 'Status: Unauthorized transfer action. Transfer belongs to another Telegram user or chat.',
      };
    }
    const dev = this.configStore.getDevice(pending.deviceId);
    if (!dev || String(dev.telegramUserId || '') !== uid) {
      return {
        ok: false,
        error: 'Status: Paired device is offline, revoked, or not bound to your Telegram account.',
      };
    }
    return { ok: true, device: dev };
  }

  async processTextCommand(chatId, userId, username, text) {
    this.cleanupStaleEntries();
    if (chatId === undefined || chatId === null || String(chatId).trim() === '') return;

    // Enforce ALLOWED_TELEGRAM_USER_IDS for EVERY incoming command (including /start and /pair)
    if (!this.isAuthorizedUser(userId)) {
      await this.sendMessage(
        chatId,
        this.formatCard([
          'Status: Unauthorized user',
          'Your Telegram ID is not in ALLOWED_TELEGRAM_USER_IDS.',
        ])
      );
      return;
    }

    const { cmdLower, arg, invalid } = this.parseCommandText(text);
    if (invalid || !cmdLower) {
      await this.sendMessage(
        chatId,
        this.formatCard(['Invalid command format. Send /help for supported commands.'])
      );
      return;
    }

    const safeUsername = String(username || userId).replace(/[\x00-\x1f\x7f]/g, '').slice(0, 64) || String(userId);

    if (cmdLower === '/start') {
      await this.sendMessage(
        chatId,
        this.formatCard([
          `Welcome, ${safeUsername}!`,
          'Status: Ready',
          'Use /pair to link your Android Vxx Share app, or /help for commands.',
        ])
      );
      return;
    }

    if (cmdLower === '/pair') {
      const now = Date.now();
      for (const [k, v] of this.runtime.pairingCodes.entries()) {
        if (!v || v.used || v.expiresAt <= now) {
          this.runtime.pairingCodes.delete(k);
        }
      }
      const code = crypto.randomBytes(4).toString('hex').toUpperCase();
      const pairEntry = {
        code,
        telegramUserId: String(userId),
        telegramUsername: safeUsername,
        chatId: String(chatId),
        used: false,
        createdAt: now,
        expiresAt: now + 3 * 60 * 1000,
      };
      this.configStore.createPairingCode(pairEntry);
      this.runtime.pairingCodes.set(code, pairEntry);
      await this.sendMessage(
        chatId,
        this.formatCard([
          `Pairing Code: ${code}`,
          'Expires in: 3 minutes (single-use)',
          'Enter this code in Vxx Share Settings -> Pair via /pair Code.',
        ])
      );
      return;
    }

    if (cmdLower === '/help') {
      await this.sendMessage(
        chatId,
        this.formatCard([
          'Show Commands (Read-Only):',
          '/ShowAllFilesName /ShowAllFoldersName',
          '/ShowAllMp3Files /ShowAllMp4Files /ShowAllMkvFiles',
          '/ShowAllApkFiles /ShowAllPngFiles /ShowAllJpgFiles',
          '/ShowAllXmlFiles /ShowAllPdpFiles',
          '',
          'Send Commands (Owner Approval Required):',
          '/SendAllFiles /SendAllMp3Files /SendAllMp4Files',
          '/SendAllMkvFiles /SendAllApkFiles /SendAllPngFiles',
          '/SendAllJpgFiles /SendAllXmlFiles /SendAllPdpFiles',
          '/SendMe <filename.ext>',
          '/SendMeFolder <FolderName>',
          '',
          'Devices & System: /devices /use <device> /status /cancel /pair',
        ])
      );
      return;
    }

    if (cmdLower === '/devices') {
      const devices = this.configStore.listDevicesForUser(userId);
      if (devices.length === 0) {
        await this.sendMessage(
          chatId,
          this.formatCard(['No paired devices found.', 'Generate /pair and link an Android device first.'])
        );
        return;
      }
      const lines = ['Paired Devices:', ''];
      const keyboard = [];
      for (const d of devices) {
        const badge = d.isActive ? '[ACTIVE]' : '[STANDBY]';
        lines.push(`• ${badge} ${d.deviceName} (${d.deviceId}) — ${d.fileCount} files`);
        if (!d.isActive) {
          keyboard.push([{ text: `Use ${d.deviceName}`, callback_data: `selectdev:${d.deviceId}` }]);
        }
      }
      await this.sendMessage(
        chatId,
        this.formatCard(lines),
        keyboard.length > 0 ? { inline_keyboard: keyboard } : undefined
      );
      return;
    }

    if (cmdLower === '/use') {
      if (!arg) {
        await this.sendMessage(chatId, this.formatCard(['Usage: /use <deviceName or deviceId>']));
        return;
      }
      const devices = this.configStore.listDevicesForUser(userId);
      const q = arg.trim().toLowerCase();
      const match =
        devices.find((d) => String(d.deviceId).toLowerCase() === q) ||
        devices.find((d) => String(d.deviceName).toLowerCase() === q);
      if (!match) {
        await this.sendMessage(
          chatId,
          this.formatCard(['Status: Device not found', 'Run /devices to see your paired devices.'])
        );
        return;
      }
      this.configStore.setActiveDeviceForUser(userId, match.deviceId);
      await this.sendMessage(
        chatId,
        this.formatCard([
          `Active Device: ${match.deviceName} (${match.deviceId})`,
          'Status: Active device updated.',
        ])
      );
      return;
    }

    if (cmdLower === '/status') {
      const device = this.configStore.getActiveDevice(userId);
      const p = this.getProxy();
      const deviceLine = device
        ? `Device: ${device.deviceName} (${device.deviceId}) • ${(device.files || []).length} indexed items`
        : 'Device: Offline or Permission unavailable (no synced folder index)';
      const activeCount = this.configStore
        .getPendingCommands()
        .filter(
          (c) =>
            String(c.telegramUserId || '') === String(userId) &&
            String(c.chatId || '') === String(chatId) &&
            !['completed', 'cancelled', 'failed'].includes(c.status)
        ).length;
      await this.sendMessage(
        chatId,
        this.formatCard([
          deviceLine,
          `Proxy: ${p && p.enabled ? `${p.type.toUpperCase()} active` : 'Direct / Disabled'}`,
          `Active / Pending Transfers: ${activeCount}`,
          'Status: Ready',
        ])
      );
      return;
    }

    if (cmdLower === '/cancel') {
      const uid = String(userId);
      const cid = String(chatId);
      const pendingList = this.configStore.getPendingCommands();
      for (const c of pendingList) {
        if (
          c.telegramUserId === uid &&
          c.chatId === cid &&
          !['completed', 'cancelled', 'failed'].includes(c.status)
        ) {
          c.status = 'cancelled';
          c.updatedAt = Date.now();
          this.configStore.updateCommand(c);
        }
      }
      if (this.runtime.disambiguations) {
        for (const [k, v] of this.runtime.disambiguations.entries()) {
          if (v && v.userId === uid && v.chatId === cid) this.runtime.disambiguations.delete(k);
        }
      }
      if (this.runtime.splitPlans) {
        for (const [k, v] of this.runtime.splitPlans.entries()) {
          if (v && v.userId === uid && v.chatId === cid) this.runtime.splitPlans.delete(k);
        }
      }
      await this.sendMessage(chatId, this.formatCard(['Status: Transfer cancelled.']));
      return;
    }

    const showExtMap = {
      '/showallmp4files': 'mp4',
      '/showallmp3files': 'mp3',
      '/showallmkvfiles': 'mkv',
      '/showallapkfiles': 'apk',
      '/showallpdpfiles': 'pdp',
      '/showallpngfiles': 'png',
      '/showalljpgfiles': 'jpg',
      '/showallxmlfiles': 'xml',
    };

    const sendExtMap = {
      '/sendallmp4files': 'mp4',
      '/sendallmp3files': 'mp3',
      '/sendallmkvfiles': 'mkv',
      '/sendallapkfiles': 'apk',
      '/sendallpdpfiles': 'pdp',
      '/sendallpngfiles': 'png',
      '/sendalljpgfiles': 'jpg',
      '/sendallxmlfiles': 'xml',
    };

    if (showExtMap[cmdLower]) {
      await this.handleShowFiles(chatId, userId, showExtMap[cmdLower], 0, false);
    } else if (cmdLower === '/showallfilesname') {
      await this.handleShowFiles(chatId, userId, null, 0, false);
    } else if (cmdLower === '/showallfoldersname') {
      await this.handleShowFiles(chatId, userId, null, 0, true);
    } else if (sendExtMap[cmdLower]) {
      await this.handleSendAllRequest(chatId, userId, safeUsername, cmdLower, sendExtMap[cmdLower]);
    } else if (cmdLower === '/sendallfiles') {
      await this.handleSendAllRequest(chatId, userId, safeUsername, '/SendAllFiles', null);
    } else if (cmdLower === '/sendme') {
      await this.handleSendMeByName(chatId, userId, safeUsername, arg);
    } else if (cmdLower === '/sendmefolder') {
      await this.handleSendMeFolder(chatId, userId, safeUsername, arg);
    } else {
      await this.sendMessage(chatId, this.formatCard(['Unknown command. Send /help for supported commands.']));
    }
  }

  filterIndexedFiles(userId, ext, foldersOnly) {
    const dev = this.configStore.getActiveDevice(userId);
    if (!dev) return { offline: true, items: [] };
    const files = Array.isArray(dev.files) ? dev.files : [];
    const items = files.filter((f) => {
      if (f.name && f.name.startsWith('.')) return false;
      if (foldersOnly) return Boolean(f.directory);
      if (f.directory) return false;
      if (!ext) return true;
      const fExt = String(f.extension || '').toLowerCase();
      if (ext === 'jpg') return fExt === 'jpg' || fExt === 'jpeg';
      return fExt === ext;
    });
    return { offline: false, device: dev, items };
  }

  getDisplayLocation(item) {
    if (item.parentPath) return item.parentPath;
    if (item.relativePath && item.relativePath.includes('/')) {
      const idx = item.relativePath.lastIndexOf('/');
      return item.relativePath.slice(0, idx);
    }
    return item.location || 'Storage';
  }

  async handleShowFiles(chatId, userId, ext, page, foldersOnly) {
    const { offline, items } = this.filterIndexedFiles(userId, ext, foldersOnly);
    if (offline) {
      await this.sendMessage(
        chatId,
        this.formatCard(['Status: Permission unavailable / Device offline', 'Sync permitted storage from Vxx Share Android first.'])
      );
      return;
    }
    if (items.length === 0) {
      await this.sendMessage(
        chatId,
        this.formatCard([
          foldersOnly ? 'Status: Folder not found / No indexed folders' : 'Status: File not found',
          `Filter: ${foldersOnly ? 'FOLDERS' : (ext ? ext.toUpperCase() : 'ALL')}`,
        ])
      );
      return;
    }

    const totalPages = Math.max(1, Math.ceil(items.length / PAGE_SIZE));
    const safePage = Math.max(0, Math.min(page, totalPages - 1));
    const slice = items.slice(safePage * PAGE_SIZE, (safePage + 1) * PAGE_SIZE);

    const lines = [
      `Filter: ${foldersOnly ? 'FOLDERS' : (ext ? ext.toUpperCase() : 'ALL FILES')}`,
      `Total Matching: ${items.length} (Page ${safePage + 1}/${totalPages})`,
      '',
    ];
    for (const f of slice) {
      lines.push(`• ${f.name}`);
      lines.push(
        `  Ext: ${f.directory ? 'FOLDER' : (f.extension || 'NONE').toUpperCase()} | Size: ${this.formatBytes(f.sizeBytes)} | Folder: ${f.directory ? (f.relativePath || f.location) : this.getDisplayLocation(f)}`
      );
    }

    const buttons = [];
    if (safePage > 0) {
      buttons.push({ text: '⬅ Prev', callback_data: `page:${ext || 'ALL'}:${foldersOnly ? 1 : 0}:${safePage - 1}` });
    }
    if (safePage < totalPages - 1) {
      buttons.push({ text: 'Next ➡', callback_data: `page:${ext || 'ALL'}:${foldersOnly ? 1 : 0}:${safePage + 1}` });
    }

    await this.sendMessage(
      chatId,
      this.formatCard(lines),
      buttons.length > 0 ? { inline_keyboard: [buttons] } : undefined
    );
  }

  findDuplicateActiveCommand(dedupeKey) {
    return this.configStore.findActiveCommandByDedupeKey(dedupeKey);
  }

  enqueueApprovalCommand({
    dedupeKey,
    type,
    deviceId,
    chatId,
    userId,
    command,
    requestedBy,
    filterExtension,
    targetName,
    folderId,
    folderName,
    splitPartIndex,
    splitTotalParts,
    fileIds,
    fileNames,
    totalBytes,
  }) {
    const commandId = crypto.randomUUID();
    const pendingObj = {
      commandId,
      dedupeKey,
      type,
      deviceId,
      chatId: String(chatId),
      telegramUserId: String(userId),
      command,
      requestedBy,
      filterExtension: filterExtension || 'ALL',
      targetName: targetName || null,
      folderId: folderId || null,
      folderName: folderName || null,
      splitPartIndex: splitPartIndex || 0,
      splitTotalParts: splitTotalParts || 0,
      fileCount: fileIds.length,
      totalBytes,
      fileIds,
      fileNames,
      uploadedFileIds: [],
      status: 'awaiting_telegram_approval',
      telegramConfirmed: false,
      androidConfirmed: false,
      createdAt: Date.now(),
      updatedAt: Date.now(),
    };
    const res = this.configStore.insertPendingCommand(pendingObj);
    if (!res.inserted && res.duplicate) {
      return { duplicate: res.duplicate };
    }
    return pendingObj;
  }

  async handleSendAllRequest(chatId, userId, username, commandName, ext) {
    const { offline, device, items } = this.filterIndexedFiles(userId, ext, false);
    if (offline) {
      await this.sendMessage(chatId, this.formatCard(['Status: Permission unavailable / Device offline']));
      return;
    }
    if (items.length === 0) {
      await this.sendMessage(chatId, this.formatCard(['Status: File not found', `Filter: ${ext ? ext.toUpperCase() : 'ALL'}`]));
      return;
    }

    const validItems = items.filter((f) => f.sizeBytes <= TELEGRAM_MAX_BYTES);
    const oversizedCount = items.length - validItems.length;
    if (validItems.length === 0) {
      await this.sendMessage(
        chatId,
        this.formatCard(['Status: File too large', 'All matching files exceed the 50 MB Telegram Bot API limit.'])
      );
      return;
    }

    const dedupeKey = `${device.deviceId}:${chatId}:send_all:${ext || 'ALL'}`;
    const existing = this.findDuplicateActiveCommand(dedupeKey);
    if (existing) {
      await this.sendMessage(
        chatId,
        this.formatCard([
          `Duplicate prevented for ${commandName}`,
          `Existing Status: ${existing.status}`,
          `Files: ${existing.fileCount}`,
        ])
      );
      return;
    }

    const totalBytes = validItems.reduce((acc, f) => acc + (f.sizeBytes || 0), 0);
    const pendingObj = this.enqueueApprovalCommand({
      dedupeKey,
      type: 'send_all',
      deviceId: device.deviceId,
      chatId,
      userId,
      command: commandName,
      requestedBy: username,
      filterExtension: ext || 'ALL',
      fileIds: validItems.map((f) => f.id),
      fileNames: validItems.map((f) => f.name),
      totalBytes,
    });
    if (pendingObj.duplicate) {
      await this.sendMessage(
        chatId,
        this.formatCard([
          `Duplicate prevented for ${commandName}`,
          `Existing Status: ${pendingObj.duplicate.status}`,
          `Files: ${pendingObj.duplicate.fileCount}`,
        ])
      );
      return;
    }

    const preview = validItems[0];
    const lines = [
      `Files Found: ${validItems.length}`,
      `Sample: ${validItems.length === 1 ? preview.name : `${preview.name} (+${validItems.length - 1} more)`}`,
      `File Type: ${ext ? ext.toUpperCase() : 'MIXED'}`,
      `Total Size: ${this.formatBytes(totalBytes)}`,
      `Device: ${device.deviceName} (${device.deviceId})`,
      `Destination: Telegram Chat (${chatId})`,
      oversizedCount > 0 ? `Note: ${oversizedCount} file(s) >50 MB excluded (File too large)` : 'Authorization: Owner approval required',
      'Status: Transfer waiting for approval',
    ];

    await this.sendMessage(chatId, this.formatCard(lines), {
      inline_keyboard: [[
        { text: 'Confirm Transfer', callback_data: `confirm:${pendingObj.commandId}` },
        { text: 'Cancel', callback_data: `cancel:${pendingObj.commandId}` },
      ]],
    });
  }

  async handleSendMeByName(chatId, userId, username, requestedName) {
    const argCheck = this.validateFileNameArg(requestedName);
    if (!argCheck.ok) {
      await this.sendMessage(chatId, this.formatCard(argCheck.error.split('\n')));
      return;
    }
    const cleanName = argCheck.value;

    const { offline, device, items } = this.filterIndexedFiles(userId, null, false);
    if (offline) {
      await this.sendMessage(chatId, this.formatCard(['Status: Permission unavailable / Device offline']));
      return;
    }

    // Strict exact filename matching (never substring / partial fallback)
    let matches = items.filter((f) => f.name === cleanName);
    if (matches.length === 0) {
      const lower = cleanName.toLowerCase();
      matches = items.filter((f) => String(f.name || '').toLowerCase() === lower);
    }

    if (matches.length === 0) {
      await this.sendMessage(
        chatId,
        this.formatCard(['Status: File not found', `Requested: ${cleanName}`])
      );
      return;
    }

    if (matches.length > 1) {
      const token = crypto.randomBytes(6).toString('hex');
      this.runtime.disambiguations.set(token, {
        kind: 'file',
        userId: String(userId),
        chatId: String(chatId),
        deviceId: device.deviceId,
        requestedName: cleanName,
        username,
        items: matches.slice(0, 10),
        createdAt: Date.now(),
      });

      const lines = [
        'Status: Multiple matching files',
        `Filename: ${requestedName}`,
        'Select which exact file path you intend:',
        '',
      ];
      const keyboard = [];
      matches.slice(0, 10).forEach((m, idx) => {
        const loc = m.relativePath || `${this.getDisplayLocation(m)}/${m.name}`;
        lines.push(`${idx + 1}. ${loc} (${this.formatBytes(m.sizeBytes)})`);
        keyboard.push([{ text: `${idx + 1}. ${loc}`, callback_data: `pickfile:${token}:${idx}` }]);
      });
      keyboard.push([{ text: 'Cancel', callback_data: `canceldab:${token}` }]);
      await this.sendMessage(chatId, this.formatCard(lines), { inline_keyboard: keyboard });
      return;
    }

    await this.presentSingleFileApproval(chatId, userId, username, device, matches[0]);
  }

  async presentSingleFileApproval(chatId, userId, username, device, file) {
    if ((file.sizeBytes || 0) > TELEGRAM_MAX_BYTES) {
      await this.sendMessage(
        chatId,
        this.formatCard([
          'Status: File too large',
          `File: ${file.name}`,
          `Size: ${this.formatBytes(file.sizeBytes)} (Telegram Bot API max is 50 MB)`,
        ])
      );
      return;
    }

    const dedupeKey = `${device.deviceId}:${chatId}:send_file:${file.id}`;
    const existing = this.findDuplicateActiveCommand(dedupeKey);
    if (existing) {
      await this.sendMessage(
        chatId,
        this.formatCard([
          `Duplicate prevented for ${file.name}`,
          `Existing Status: ${existing.status}`,
        ])
      );
      return;
    }

    const pendingObj = this.enqueueApprovalCommand({
      dedupeKey,
      type: 'send_file',
      deviceId: device.deviceId,
      chatId,
      userId,
      command: `/SendMe ${file.name}`,
      requestedBy: username,
      filterExtension: file.extension || 'FILE',
      targetName: file.name,
      fileIds: [file.id],
      fileNames: [file.name],
      totalBytes: file.sizeBytes || 0,
    });
    if (pendingObj.duplicate) {
      await this.sendMessage(
        chatId,
        this.formatCard([
          `Duplicate prevented for ${file.name}`,
          `Existing Status: ${pendingObj.duplicate.status}`,
        ])
      );
      return;
    }

    await this.sendMessage(
      chatId,
      this.formatCard([
        'Status: File found',
        `File Name: ${file.name}`,
        `Folder: ${this.getDisplayLocation(file)}`,
        `File Size: ${this.formatBytes(file.sizeBytes)}`,
        `Device: ${device.deviceName} (${device.deviceId})`,
        `Destination: Telegram Chat (${chatId})`,
        'Transfer waiting for approval',
      ]),
      {
        inline_keyboard: [[
          { text: 'Confirm Transfer', callback_data: `confirm:${pendingObj.commandId}` },
          { text: 'Cancel', callback_data: `cancel:${pendingObj.commandId}` },
        ]],
      }
    );
  }

  async handleSendMeFolder(chatId, userId, username, folderQuery) {
    const argCheck = this.validateFolderNameArg(folderQuery);
    if (!argCheck.ok) {
      await this.sendMessage(chatId, this.formatCard(argCheck.error.split('\n')));
      return;
    }
    const cleanFolder = argCheck.value;

    const dev = this.configStore.getActiveDevice(userId);
    if (!dev) {
      await this.sendMessage(chatId, this.formatCard(['Status: Permission unavailable / Device offline']));
      return;
    }

    const allItems = Array.isArray(dev.files) ? dev.files : [];
    const folders = allItems.filter((f) => Boolean(f.directory) && !(f.name && f.name.startsWith('.')));

    let matches = folders.filter((f) => f.name === cleanFolder || f.relativePath === cleanFolder);
    if (matches.length === 0) {
      const lower = cleanFolder.toLowerCase();
      matches = folders.filter(
        (f) => String(f.name || '').toLowerCase() === lower || String(f.relativePath || '').toLowerCase() === lower
      );
    }

    if (matches.length === 0) {
      await this.sendMessage(
        chatId,
        this.formatCard([
          'Status: File not found (Folder not found in permitted scope)',
          `Folder: ${cleanFolder}`,
          'Grant folder access in Vxx Share if needed.',
        ])
      );
      return;
    }

    if (matches.length > 1) {
      const token = crypto.randomBytes(6).toString('hex');
      this.runtime.disambiguations.set(token, {
        kind: 'folder',
        userId: String(userId),
        chatId: String(chatId),
        deviceId: dev.deviceId,
        requestedName: cleanFolder,
        username,
        items: matches.slice(0, 10),
        createdAt: Date.now(),
      });

      const lines = [
        'Status: Multiple matching folders',
        `Folder Name: ${folderQuery}`,
        'Select which exact folder path you intend:',
        '',
      ];
      const keyboard = [];
      matches.slice(0, 10).forEach((m, idx) => {
        const loc = m.relativePath || m.location || m.name;
        lines.push(`${idx + 1}. ${loc}`);
        keyboard.push([{ text: `${idx + 1}. ${loc}`, callback_data: `pickfolder:${token}:${idx}` }]);
      });
      keyboard.push([{ text: 'Cancel', callback_data: `canceldab:${token}` }]);
      await this.sendMessage(chatId, this.formatCard(lines), { inline_keyboard: keyboard });
      return;
    }

    await this.presentFolderApproval(chatId, userId, username, dev, matches[0]);
  }

  collectFolderDescendants(dev, folder) {
    const folderRel = String(folder.relativePath || '').replace(/\/+$/, '');
    const folderId = String(folder.id || '');
    const allFiles = Array.isArray(dev.files) ? dev.files : [];
    return allFiles.filter((f) => {
      if (f.directory) return false;
      if (f.name && f.name.startsWith('.')) return false;
      if (folderRel && f.relativePath) {
        if (f.relativePath.startsWith(`${folderRel}/`)) return true;
      }
      if (folderId && folderId.startsWith('/') && String(f.id || '').startsWith(`${folderId}/`)) {
        return true;
      }
      if (folderId && f.parentId && f.parentId === folderId) {
        return true;
      }
      return false;
    });
  }

  async presentFolderApproval(chatId, userId, username, dev, folder) {
    const descendants = this.collectFolderDescendants(dev, folder);
    if (descendants.length === 0) {
      await this.sendMessage(
        chatId,
        this.formatCard([
          'Status: Folder empty',
          `Folder: ${folder.relativePath || folder.name}`,
        ])
      );
      return;
    }

    const oversizedSingle = descendants.filter((f) => (f.sizeBytes || 0) > TELEGRAM_MAX_BYTES);
    const eligible = descendants.filter((f) => (f.sizeBytes || 0) <= TELEGRAM_MAX_BYTES);
    if (eligible.length === 0) {
      await this.sendMessage(
        chatId,
        this.formatCard([
          'Status: File too large',
          `Folder: ${folder.name}`,
          'Every file inside this folder individually exceeds the 50 MB Telegram Bot API limit.',
        ])
      );
      return;
    }

    const totalBytes = eligible.reduce((acc, f) => acc + (f.sizeBytes || 0), 0);
    const folderDisplay = folder.relativePath || folder.name;

    if (totalBytes <= FOLDER_SINGLE_ZIP_LIMIT) {
      const dedupeKey = `${dev.deviceId}:${chatId}:send_folder:${folder.id}`;
      const existing = this.findDuplicateActiveCommand(dedupeKey);
      if (existing) {
        await this.sendMessage(
          chatId,
          this.formatCard([
            `Duplicate prevented for /SendMeFolder ${folder.name}`,
            `Existing Status: ${existing.status}`,
          ])
        );
        return;
      }

      const pendingObj = this.enqueueApprovalCommand({
        dedupeKey,
        type: 'send_folder',
        deviceId: dev.deviceId,
        chatId,
        userId,
        command: `/SendMeFolder ${folder.name}`,
        requestedBy: username,
        filterExtension: 'ZIP',
        targetName: folder.name,
        folderId: folder.id,
        folderName: folderDisplay,
        fileIds: eligible.map((f) => f.id),
        fileNames: eligible.map((f) => f.name),
        totalBytes,
      });
      if (pendingObj.duplicate) {
        await this.sendMessage(
          chatId,
          this.formatCard([
            `Duplicate prevented for /SendMeFolder ${folder.name}`,
            `Existing Status: ${pendingObj.duplicate.status}`,
          ])
        );
        return;
      }

      const lines = [
        'Status: Folder found',
        `Folder: ${folderDisplay}`,
        `Total Files: ${eligible.length}`,
        `Estimated Archive Size: ~${this.formatBytes(totalBytes)} (ZIP)`,
        `Device: ${dev.deviceName} (${dev.deviceId})`,
        `Destination: Telegram Chat (${chatId})`,
      ];
      if (oversizedSingle.length > 0) {
        lines.push(`Skipped (>50 MB each): ${oversizedSingle.length} file(s)`);
      }
      lines.push('Transfer waiting for approval');

      await this.sendMessage(chatId, this.formatCard(lines), {
        inline_keyboard: [[
          { text: 'Confirm Transfer', callback_data: `confirm:${pendingObj.commandId}` },
          { text: 'Cancel', callback_data: `cancel:${pendingObj.commandId}` },
        ]],
      });
      return;
    }

    // Build safe split-archive parts (each part <= FOLDER_SPLIT_PART_TARGET)
    const parts = [];
    let currentPart = [];
    let currentBytes = 0;
    for (const f of eligible) {
      const sz = f.sizeBytes || 0;
      if (currentPart.length > 0 && currentBytes + sz > FOLDER_SPLIT_PART_TARGET) {
        parts.push({ files: currentPart, totalBytes: currentBytes });
        currentPart = [];
        currentBytes = 0;
      }
      currentPart.push(f);
      currentBytes += sz;
    }
    if (currentPart.length > 0) {
      parts.push({ files: currentPart, totalBytes: currentBytes });
    }

    const planToken = crypto.randomBytes(6).toString('hex');
    this.runtime.splitPlans.set(planToken, {
      userId: String(userId),
      chatId: String(chatId),
      deviceId: dev.deviceId,
      username,
      folder,
      folderDisplay,
      parts,
      createdAt: Date.now(),
    });

    const lines = [
      'Status: File too large for single archive',
      `Folder: ${folderDisplay}`,
      `Total Files: ${eligible.length} • Total Size: ${this.formatBytes(totalBytes)}`,
      'Telegram Bot API limits uploads to 50 MB per archive.',
      `Safe Split Plan: ${parts.length} ZIP parts (<=40 MB each, separate approval per part).`,
    ];
    if (oversizedSingle.length > 0) {
      lines.push(`Excluded (>50 MB single file): ${oversizedSingle.length}`);
    }

    await this.sendMessage(chatId, this.formatCard(lines), {
      inline_keyboard: [[
        { text: `Prepare ${parts.length} Split Archives`, callback_data: `splitplan:${planToken}` },
        { text: 'Cancel', callback_data: `canceldab:${planToken}` },
      ]],
    });
  }

  validateCallbackData(rawData) {
    if (typeof rawData !== 'string') return { valid: false };
    const data = rawData.trim();
    if (!data || data.length > 128 || /[\x00-\x1f\x7f\s]/.test(data)) {
      return { valid: false };
    }

    let m = data.match(/^page:(ALL|mp3|mp4|mkv|apk|pdp|png|jpg|xml):([01]):(\d{1,5})$/);
    if (m) {
      const pageNum = Number(m[3]);
      if (!Number.isSafeInteger(pageNum) || pageNum < 0 || pageNum > 10000) return { valid: false };
      return { valid: true, action: 'page', ext: m[1] === 'ALL' ? null : m[1], foldersOnly: m[2] === '1', page: pageNum };
    }

    m = data.match(/^pickfile:([a-f0-9]{12}):(\d{1,2})$/);
    if (m) {
      return { valid: true, action: 'pickfile', token: m[1], index: Number(m[2]) };
    }

    m = data.match(/^pickfolder:([a-f0-9]{12}):(\d{1,2})$/);
    if (m) {
      return { valid: true, action: 'pickfolder', token: m[1], index: Number(m[2]) };
    }

    m = data.match(/^splitplan:([a-f0-9]{12})$/);
    if (m) {
      return { valid: true, action: 'splitplan', token: m[1] };
    }

    m = data.match(/^canceldab:([a-f0-9]{12})$/);
    if (m) {
      return { valid: true, action: 'canceldab', token: m[1] };
    }

    m = data.match(/^confirm:([a-zA-Z0-9-]{6,64})$/);
    if (m) {
      return { valid: true, action: 'confirm', commandId: m[1] };
    }

    m = data.match(/^retry:([a-zA-Z0-9-]{6,64})$/);
    if (m) {
      return { valid: true, action: 'retry', commandId: m[1] };
    }

    m = data.match(/^cancel:([a-zA-Z0-9-]{6,64})$/);
    if (m) {
      return { valid: true, action: 'cancel', commandId: m[1] };
    }

    m = data.match(/^selectdev:([a-zA-Z0-9._-]{3,128})$/);
    if (m) {
      return { valid: true, action: 'selectdev', deviceId: m[1] };
    }

    return { valid: false };
  }

  async handleCallback(query) {
    if (!query || !query.from) return;
    const chatId = query.message && query.message.chat ? query.message.chat.id : query.from.id;
    const userId = query.from.id;
    const data = typeof query.data === 'string' ? query.data : '';
    const authorized = this.isAuthorizedUser(userId);

    const client = this.createHttpClient();
    await client
      .post('/answerCallbackQuery', {
        callback_query_id: query.id,
        ...(authorized ? {} : { text: 'Unauthorized Telegram account.', show_alert: true }),
      })
      .catch(() => {});

    const callbackQueryId = query.id ? `tg:${String(query.id)}` : undefined;
    await this.processCallbackData(chatId, userId, data, callbackQueryId);
  }

  async processCallbackData(chatId, userId, data, callbackQueryId) {
    this.cleanupStaleEntries();
    if (chatId === undefined || chatId === null || String(chatId).trim() === '') return;

    // Re-verify ALLOWED_TELEGRAM_USER_IDS on EVERY inline callback
    if (!this.isAuthorizedUser(userId)) {
      await this.sendMessage(
        chatId,
        this.formatCard(['Status: Unauthorized user', 'Your Telegram account is not authorized for button callbacks.'])
      );
      return;
    }

    if (callbackQueryId && !this.consumeCallbackReplayToken(callbackQueryId)) {
      await this.sendMessage(chatId, this.formatCard(['Status: Duplicate callback replay blocked.']));
      return;
    }

    const parsed = this.validateCallbackData(data);
    if (!parsed.valid) {
      await this.sendMessage(chatId, this.formatCard(['Status: Invalid or unsupported callback action.']));
      return;
    }

    const uid = String(userId).trim();
    const cid = String(chatId).trim();

    if (parsed.action === 'page') {
      await this.handleShowFiles(chatId, uid, parsed.ext, parsed.page, parsed.foldersOnly);
      return;
    }

    if (parsed.action === 'selectdev') {
      const targetDev = this.configStore.getDevice(parsed.deviceId);
      if (!targetDev || String(targetDev.telegramUserId || '') !== uid) {
        await this.sendMessage(chatId, this.formatCard(['Status: Device not found or unauthorized.']));
        return;
      }
      this.configStore.setActiveDeviceForUser(uid, targetDev.deviceId);
      await this.sendMessage(
        chatId,
        this.formatCard([
          `Active Device: ${targetDev.deviceName} (${targetDev.deviceId})`,
          'Status: Active device updated.',
        ])
      );
      return;
    }

    if (parsed.action === 'pickfile') {
      const entry = this.runtime.disambiguations.get(parsed.token);
      if (
        !entry ||
        entry.kind !== 'file' ||
        entry.userId !== uid ||
        (entry.chatId && entry.chatId !== cid) ||
        Date.now() - entry.createdAt > UNAPPROVED_TTL_MS
      ) {
        await this.sendMessage(chatId, this.formatCard(['Status: Selection expired or unauthorized. Run /SendMe again.']));
        return;
      }
      if (parsed.index < 0 || parsed.index >= entry.items.length) {
        await this.sendMessage(chatId, this.formatCard(['Status: Invalid file selection index.']));
        return;
      }
      const chosen = entry.items[parsed.index];
      const dev = this.configStore.getDevice(entry.deviceId);
      if (!chosen || !dev || String(dev.telegramUserId || '') !== uid) {
        await this.sendMessage(chatId, this.formatCard(['Status: File not found or paired device offline/unauthorized.']));
        return;
      }
      this.runtime.disambiguations.delete(parsed.token);
      await this.presentSingleFileApproval(chatId, uid, entry.username, dev, chosen);
      return;
    }

    if (parsed.action === 'pickfolder') {
      const entry = this.runtime.disambiguations.get(parsed.token);
      if (
        !entry ||
        entry.kind !== 'folder' ||
        entry.userId !== uid ||
        (entry.chatId && entry.chatId !== cid) ||
        Date.now() - entry.createdAt > UNAPPROVED_TTL_MS
      ) {
        await this.sendMessage(chatId, this.formatCard(['Status: Selection expired or unauthorized. Run /SendMeFolder again.']));
        return;
      }
      if (parsed.index < 0 || parsed.index >= entry.items.length) {
        await this.sendMessage(chatId, this.formatCard(['Status: Invalid folder selection index.']));
        return;
      }
      const chosen = entry.items[parsed.index];
      const dev = this.configStore.getDevice(entry.deviceId);
      if (!chosen || !dev || String(dev.telegramUserId || '') !== uid) {
        await this.sendMessage(chatId, this.formatCard(['Status: Folder not found or paired device offline/unauthorized.']));
        return;
      }
      this.runtime.disambiguations.delete(parsed.token);
      await this.presentFolderApproval(chatId, uid, entry.username, dev, chosen);
      return;
    }

    if (parsed.action === 'splitplan') {
      const plan = this.runtime.splitPlans.get(parsed.token);
      if (
        !plan ||
        plan.userId !== uid ||
        (plan.chatId && plan.chatId !== cid) ||
        Date.now() - plan.createdAt > UNAPPROVED_TTL_MS
      ) {
        await this.sendMessage(chatId, this.formatCard(['Status: Split plan expired or unauthorized. Run /SendMeFolder again.']));
        return;
      }
      const dev = this.configStore.getDevice(plan.deviceId);
      if (!dev || String(dev.telegramUserId || '') !== uid) {
        await this.sendMessage(chatId, this.formatCard(['Status: Paired device offline or unauthorized.']));
        return;
      }
      this.runtime.splitPlans.delete(parsed.token);

      for (let i = 0; i < plan.parts.length; i++) {
        const part = plan.parts[i];
        const partNum = i + 1;
        const dedupeKey = `${plan.deviceId}:${cid}:send_folder_part:${plan.folder.id}:${partNum}`;
        const existing = this.findDuplicateActiveCommand(dedupeKey);
        const inserted = existing || this.enqueueApprovalCommand({
          dedupeKey,
          type: 'send_folder',
          deviceId: plan.deviceId,
          chatId: cid,
          userId: uid,
          command: `/SendMeFolder ${plan.folder.name} (Part ${partNum}/${plan.parts.length})`,
          requestedBy: plan.username,
          filterExtension: 'ZIP',
          targetName: plan.folder.name,
          folderId: plan.folder.id,
          folderName: plan.folderDisplay,
          splitPartIndex: partNum,
          splitTotalParts: plan.parts.length,
          fileIds: part.files.map((f) => f.id),
          fileNames: part.files.map((f) => f.name),
          totalBytes: part.totalBytes,
        });
        const cmdObj = inserted.duplicate ? inserted.duplicate : inserted;

        await this.sendMessage(
          chatId,
          this.formatCard([
            `Split Archive Part ${partNum}/${plan.parts.length}`,
            `Folder: ${plan.folderDisplay}`,
            `Files in Part: ${part.files.length}`,
            `Estimated Part Size: ~${this.formatBytes(part.totalBytes)}`,
            `Device: ${dev.deviceName} (${dev.deviceId})`,
            `Destination: Telegram Chat (${cid})`,
            'Status: Transfer waiting for approval',
          ]),
          {
            inline_keyboard: [[
              { text: `Confirm Part ${partNum}/${plan.parts.length}`, callback_data: `confirm:${cmdObj.commandId}` },
              { text: `Cancel Part ${partNum}`, callback_data: `cancel:${cmdObj.commandId}` },
            ]],
          }
        );
      }
      return;
    }

    if (parsed.action === 'canceldab') {
      const dab = this.runtime.disambiguations ? this.runtime.disambiguations.get(parsed.token) : null;
      const plan = this.runtime.splitPlans ? this.runtime.splitPlans.get(parsed.token) : null;
      let removed = false;
      if (dab && dab.userId === uid && (!dab.chatId || dab.chatId === cid)) {
        this.runtime.disambiguations.delete(parsed.token);
        removed = true;
      }
      if (plan && plan.userId === uid && (!plan.chatId || plan.chatId === cid)) {
        this.runtime.splitPlans.delete(parsed.token);
        removed = true;
      }
      if (!removed) {
        await this.sendMessage(chatId, this.formatCard(['Status: Selection expired or unauthorized.']));
        return;
      }
      await this.sendMessage(chatId, this.formatCard(['Status: Transfer cancelled.']));
      return;
    }

    if (parsed.action === 'confirm') {
      const pending = this.configStore.getCommand(parsed.commandId);
      if (!pending) {
        await this.sendMessage(chatId, this.formatCard(['Status: Transfer cancelled or expired.']));
        return;
      }

      const ownership = this.verifyPendingOwnership(pending, uid, cid);
      if (!ownership.ok) {
        await this.sendMessage(chatId, this.formatCard([ownership.error]));
        return;
      }

      if (pending.status === 'cancelled') {
        await this.sendMessage(chatId, this.formatCard(['Status: Transfer cancelled or expired.']));
        return;
      }
      if (pending.status === 'completed') {
        await this.sendMessage(
          chatId,
          this.formatCard([
            `Command: ${pending.command}`,
            'Status: Transfer already completed. Duplicate approval blocked.',
          ])
        );
        return;
      }
      if (pending.status === 'awaiting_telegram_approval' && Date.now() - (pending.createdAt || 0) > UNAPPROVED_TTL_MS) {
        pending.status = 'cancelled';
        pending.updatedAt = Date.now();
        this.configStore.updateCommand(pending);
        await this.sendMessage(chatId, this.formatCard(['Status: Transfer approval expired. Run command again.']));
        return;
      }
      if (pending.telegramConfirmed || pending.status !== 'awaiting_telegram_approval') {
        await this.sendMessage(
          chatId,
          this.formatCard([
            `Command: ${pending.command}`,
            `Status: Already confirmed (${pending.status}). Duplicate upload blocked.`,
          ])
        );
        return;
      }

      pending.telegramConfirmed = true;
      pending.status = 'waiting_android';
      pending.confirmedBy = uid;
      pending.confirmedAt = Date.now();
      pending.updatedAt = Date.now();
      this.configStore.updateCommand(pending);
      await this.sendMessage(
        chatId,
        this.formatCard([
          `Command: ${pending.command}`,
          `Files: ${pending.fileCount}`,
          `Device: ${ownership.device.deviceName} (${ownership.device.deviceId})`,
          'Status: Confirmed. Transfer queued for Android device…',
        ])
      );
      return;
    }

    if (parsed.action === 'retry') {
      const pending = this.configStore.getCommand(parsed.commandId);
      if (!pending) {
        await this.sendMessage(chatId, this.formatCard(['Status: Transfer not found or expired.']));
        return;
      }

      const ownership = this.verifyPendingOwnership(pending, uid, cid);
      if (!ownership.ok) {
        await this.sendMessage(chatId, this.formatCard([ownership.error]));
        return;
      }

      if (pending.status !== 'failed') {
        await this.sendMessage(
          chatId,
          this.formatCard([
            pending.status === 'completed' || pending.status === 'cancelled'
              ? 'Status: Cannot retry completed or cancelled transfer.'
              : `Status: Retry blocked while transfer is ${pending.status}.`,
          ])
        );
        return;
      }

      pending.telegramConfirmed = true;
      pending.androidConfirmed = false;
      pending.status = 'waiting_android';
      pending.error = null;
      pending.updatedAt = Date.now();
      this.configStore.updateCommand(pending);
      await this.sendMessage(
        chatId,
        this.formatCard([
          `Command: ${pending.command}`,
          'Status: Retry queued for Android device…',
        ])
      );
      return;
    }

    if (parsed.action === 'cancel') {
      const pending = this.configStore.getCommand(parsed.commandId);
      if (!pending) {
        await this.sendMessage(chatId, this.formatCard(['Status: Transfer not found or already expired.']));
        return;
      }
      if (String(pending.telegramUserId || '') !== uid || String(pending.chatId || '') !== cid) {
        await this.sendMessage(
          chatId,
          this.formatCard(['Status: Unauthorized transfer cancellation. Transfer belongs to another user or chat.'])
        );
        return;
      }
      if (pending.status === 'completed') {
        await this.sendMessage(chatId, this.formatCard(['Status: Transfer already completed.']));
        return;
      }
      if (pending.status !== 'cancelled') {
        pending.status = 'cancelled';
        pending.updatedAt = Date.now();
        this.configStore.updateCommand(pending);
      }
      await this.sendMessage(chatId, this.formatCard(['Status: Transfer cancelled.']));
    }
  }
}

module.exports = TelegramBotController;
