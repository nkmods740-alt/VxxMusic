const fs = require('fs');
const path = require('path');
const { DatabaseSync } = require('node:sqlite');

function ensureDir(dir) {
  if (!fs.existsSync(dir)) {
    fs.mkdirSync(dir, { recursive: true });
  }
}

class VxxDatabase {
  constructor(dataDir) {
    ensureDir(dataDir);
    this.dbPath = path.join(dataDir, 'vxxshare.sqlite');
    this.db = new DatabaseSync(this.dbPath);
    this.db.exec('PRAGMA journal_mode = WAL;');
    this.db.exec('PRAGMA foreign_keys = ON;');
    this.db.exec('PRAGMA busy_timeout = 5000;');
    this.initSchema();
  }

  initSchema() {
    this.db.exec(`
      CREATE TABLE IF NOT EXISTS kv_config (
        key TEXT PRIMARY KEY,
        value TEXT NOT NULL
      );

      CREATE TABLE IF NOT EXISTS paired_users (
        user_id TEXT PRIMARY KEY,
        telegram_username TEXT,
        chat_id TEXT,
        active_device_id TEXT,
        updated_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS devices (
        device_id TEXT PRIMARY KEY,
        device_name TEXT NOT NULL,
        telegram_user_id TEXT NOT NULL,
        chat_id TEXT NOT NULL,
        revoked INTEGER NOT NULL DEFAULT 0,
        revoked_at INTEGER,
        updated_at INTEGER NOT NULL,
        last_seen INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS device_files (
        device_id TEXT NOT NULL,
        file_id TEXT NOT NULL,
        name TEXT NOT NULL,
        extension TEXT NOT NULL DEFAULT '',
        size_bytes INTEGER NOT NULL DEFAULT 0,
        location TEXT NOT NULL DEFAULT '',
        relative_path TEXT NOT NULL DEFAULT '',
        parent_path TEXT NOT NULL DEFAULT '',
        parent_id TEXT NOT NULL DEFAULT '',
        last_modified INTEGER NOT NULL DEFAULT 0,
        directory INTEGER NOT NULL DEFAULT 0,
        PRIMARY KEY (device_id, file_id),
        FOREIGN KEY (device_id) REFERENCES devices(device_id) ON DELETE CASCADE
      );
      CREATE INDEX IF NOT EXISTS idx_device_files_ext ON device_files(device_id, directory, extension);

      CREATE TABLE IF NOT EXISTS pairing_codes (
        code TEXT PRIMARY KEY,
        telegram_user_id TEXT NOT NULL,
        telegram_username TEXT NOT NULL,
        chat_id TEXT NOT NULL,
        used INTEGER NOT NULL DEFAULT 0,
        created_at INTEGER NOT NULL,
        expires_at INTEGER NOT NULL
      );

      CREATE TABLE IF NOT EXISTS pending_commands (
        command_id TEXT PRIMARY KEY,
        dedupe_key TEXT,
        type TEXT NOT NULL,
        device_id TEXT NOT NULL,
        chat_id TEXT NOT NULL,
        telegram_user_id TEXT NOT NULL,
        command TEXT NOT NULL,
        requested_by TEXT NOT NULL,
        filter_extension TEXT NOT NULL DEFAULT 'ALL',
        target_name TEXT,
        folder_id TEXT,
        folder_name TEXT,
        split_part_index INTEGER NOT NULL DEFAULT 0,
        split_total_parts INTEGER NOT NULL DEFAULT 0,
        file_count INTEGER NOT NULL DEFAULT 0,
        total_bytes INTEGER NOT NULL DEFAULT 0,
        file_ids_json TEXT NOT NULL,
        file_names_json TEXT NOT NULL,
        uploaded_file_ids_json TEXT NOT NULL DEFAULT '[]',
        status TEXT NOT NULL,
        telegram_confirmed INTEGER NOT NULL DEFAULT 0,
        android_confirmed INTEGER NOT NULL DEFAULT 0,
        confirmed_by TEXT,
        confirmed_at INTEGER,
        progress_text TEXT,
        error TEXT,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL
      );
      CREATE UNIQUE INDEX IF NOT EXISTS idx_active_dedupe
        ON pending_commands(dedupe_key)
        WHERE dedupe_key IS NOT NULL AND status IN ('awaiting_telegram_approval', 'waiting_android', 'in_progress');

      CREATE TABLE IF NOT EXISTS transfer_history (
        id TEXT PRIMARY KEY,
        command_id TEXT,
        device_id TEXT,
        telegram_user_id TEXT,
        file_name TEXT NOT NULL,
        size_bytes INTEGER NOT NULL DEFAULT 0,
        direction TEXT NOT NULL DEFAULT 'Sent',
        status TEXT NOT NULL,
        details TEXT,
        created_at INTEGER NOT NULL
      );
      CREATE INDEX IF NOT EXISTS idx_history_user_time ON transfer_history(telegram_user_id, created_at DESC);
    `);
  }

  runInTransaction(fn) {
    this.db.exec('BEGIN IMMEDIATE;');
    try {
      const res = fn();
      this.db.exec('COMMIT;');
      return res;
    } catch (err) {
      try {
        this.db.exec('ROLLBACK;');
      } catch (_) {}
      throw err;
    }
  }

  close() {
    try {
      this.db.close();
    } catch (_) {}
  }

  getConfigJson() {
    const row = this.db.prepare('SELECT value FROM kv_config WHERE key = ?').get('main_config');
    if (!row) return null;
    try {
      return JSON.parse(row.value);
    } catch (_) {
      return null;
    }
  }

  saveConfigJson(configObj) {
    this.db
      .prepare('INSERT INTO kv_config (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value')
      .run('main_config', JSON.stringify(configObj));
  }

  setPairedUser(userId, entry) {
    const uid = String(userId);
    const now = Date.now();
    this.db
      .prepare(`
        INSERT INTO paired_users (user_id, telegram_username, chat_id, active_device_id, updated_at)
        VALUES (?, ?, ?, ?, ?)
        ON CONFLICT(user_id) DO UPDATE SET
          telegram_username = COALESCE(excluded.telegram_username, paired_users.telegram_username),
          chat_id = COALESCE(excluded.chat_id, paired_users.chat_id),
          active_device_id = COALESCE(excluded.active_device_id, paired_users.active_device_id),
          updated_at = excluded.updated_at
      `)
      .run(
        uid,
        entry && entry.telegramUsername ? String(entry.telegramUsername) : uid,
        entry && entry.chatId ? String(entry.chatId) : uid,
        entry && entry.activeDeviceId ? String(entry.activeDeviceId) : null,
        now
      );
  }

  getPairedUser(userId) {
    const row = this.db.prepare('SELECT * FROM paired_users WHERE user_id = ?').get(String(userId));
    if (!row) return null;
    return {
      telegramUserId: row.user_id,
      telegramUsername: row.telegram_username,
      chatId: row.chat_id,
      activeDeviceId: row.active_device_id,
      updatedAt: row.updated_at,
    };
  }

  createPairingCode(entry) {
    this.db.prepare('DELETE FROM pairing_codes WHERE expires_at <= ? OR used = 1').run(Date.now());
    this.db
      .prepare(`
        INSERT OR REPLACE INTO pairing_codes (code, telegram_user_id, telegram_username, chat_id, used, created_at, expires_at)
        VALUES (?, ?, ?, ?, 0, ?, ?)
      `)
      .run(
        String(entry.code),
        String(entry.telegramUserId),
        String(entry.telegramUsername || entry.telegramUserId),
        String(entry.chatId),
        Number(entry.createdAt || Date.now()),
        Number(entry.expiresAt)
      );
  }

  consumePairingCode(code, customExpiryCheckMs) {
    const codeKey = String(code || '').trim().toUpperCase();
    const now = Date.now();
    return this.runInTransaction(() => {
      const row = this.db.prepare('SELECT * FROM pairing_codes WHERE code = ?').get(codeKey);
      if (!row || row.used === 1 || row.expires_at <= now || (customExpiryCheckMs && customExpiryCheckMs <= now)) {
        if (row) {
          this.db.prepare('DELETE FROM pairing_codes WHERE code = ?').run(codeKey);
        }
        return null;
      }
      const res = this.db
        .prepare('UPDATE pairing_codes SET used = 1 WHERE code = ? AND used = 0 AND expires_at > ?')
        .run(codeKey, now);
      if (!res || res.changes !== 1) {
        return null;
      }
      this.db.prepare('DELETE FROM pairing_codes WHERE code = ?').run(codeKey);
      return {
        code: row.code,
        telegramUserId: row.telegram_user_id,
        telegramUsername: row.telegram_username,
        chatId: row.chat_id,
        createdAt: row.created_at,
        expiresAt: row.expires_at,
      };
    });
  }

  upsertDevice(device) {
    if (!device || !device.deviceId) return;
    const now = Date.now();
    const devId = String(device.deviceId).trim();
    const uid = String(device.telegramUserId || '').trim();
    const cid = String(device.chatId || uid).trim();
    const dName = String(device.deviceName || 'Android Device').slice(0, 80);

    this.runInTransaction(() => {
      this.db
        .prepare(`
          INSERT INTO devices (device_id, device_name, telegram_user_id, chat_id, revoked, revoked_at, updated_at, last_seen)
          VALUES (?, ?, ?, ?, 0, NULL, ?, ?)
          ON CONFLICT(device_id) DO UPDATE SET
            device_name = excluded.device_name,
            telegram_user_id = excluded.telegram_user_id,
            chat_id = excluded.chat_id,
            revoked = 0,
            revoked_at = NULL,
            updated_at = excluded.updated_at,
            last_seen = excluded.last_seen
        `)
        .run(devId, dName, uid, cid, now, now);

      if (Array.isArray(device.files)) {
        this.db.prepare('DELETE FROM device_files WHERE device_id = ?').run(devId);
        const ins = this.db.prepare(`
          INSERT OR REPLACE INTO device_files
            (device_id, file_id, name, extension, size_bytes, location, relative_path, parent_path, parent_id, last_modified, directory)
          VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        `);
        for (const f of device.files) {
          if (!f || !f.id || !f.name) continue;
          ins.run(
            devId,
            String(f.id),
            String(f.name),
            String(f.extension || '').toLowerCase(),
            Number(f.sizeBytes || 0),
            String(f.location || ''),
            String(f.relativePath || ''),
            String(f.parentPath || ''),
            String(f.parentId || ''),
            Number(f.lastModified || 0),
            f.directory ? 1 : 0
          );
        }
      }

      if (uid) {
        const user = this.getPairedUser(uid);
        if (!user) {
          this.setPairedUser(uid, { telegramUsername: uid, chatId: cid, activeDeviceId: devId });
        } else {
          const activeDev = user.activeDeviceId ? this.getDevice(user.activeDeviceId, false) : null;
          if (!activeDev || activeDev.revoked || String(activeDev.telegramUserId) !== uid) {
            this.db.prepare('UPDATE paired_users SET active_device_id = ?, updated_at = ? WHERE user_id = ?').run(devId, now, uid);
          }
        }
      }
    });
  }

  getDeviceFiles(deviceId) {
    const rows = this.db
      .prepare('SELECT * FROM device_files WHERE device_id = ? ORDER BY rowid ASC')
      .all(String(deviceId));
    return rows.map((r) => ({
      id: r.file_id,
      name: r.name,
      extension: r.extension,
      sizeBytes: r.size_bytes,
      location: r.location,
      relativePath: r.relative_path,
      parentPath: r.parent_path,
      parentId: r.parent_id,
      lastModified: r.last_modified,
      directory: r.directory === 1,
    }));
  }

  getDevice(deviceId, includeFiles = true) {
    if (!deviceId) return null;
    const row = this.db.prepare('SELECT * FROM devices WHERE device_id = ?').get(String(deviceId));
    if (!row || row.revoked === 1) return null;
    return {
      deviceId: row.device_id,
      deviceName: row.device_name,
      telegramUserId: row.telegram_user_id,
      chatId: row.chat_id,
      revoked: row.revoked === 1,
      revokedAt: row.revoked_at,
      updatedAt: row.updated_at,
      lastSeen: row.last_seen,
      files: includeFiles ? this.getDeviceFiles(row.device_id) : [],
    };
  }

  isDeviceRevoked(deviceId) {
    if (!deviceId) return false;
    const row = this.db.prepare('SELECT revoked FROM devices WHERE device_id = ?').get(String(deviceId));
    return Boolean(row && row.revoked === 1);
  }

  listDevicesForUser(telegramUserId) {
    const uid = String(telegramUserId || '').trim();
    if (!uid) return [];
    const user = this.getPairedUser(uid);
    const activeId = user ? user.activeDeviceId : null;
    const rows = this.db
      .prepare(`
        SELECT d.*, (SELECT COUNT(*) FROM device_files df WHERE df.device_id = d.device_id) AS file_count
        FROM devices d
        WHERE d.telegram_user_id = ? AND d.revoked = 0
        ORDER BY d.last_seen DESC
      `)
      .all(uid);
    return rows.map((r) => ({
      deviceId: r.device_id,
      deviceName: r.device_name,
      telegramUserId: r.telegram_user_id,
      chatId: r.chat_id,
      lastSeen: r.last_seen,
      updatedAt: r.updated_at,
      fileCount: r.file_count || 0,
      isActive: activeId ? activeId === r.device_id : false,
    }));
  }

  setActiveDeviceForUser(telegramUserId, deviceId) {
    const uid = String(telegramUserId || '').trim();
    const dev = this.getDevice(deviceId, false);
    if (!dev || String(dev.telegramUserId) !== uid) {
      return false;
    }
    this.db
      .prepare('UPDATE paired_users SET active_device_id = ?, updated_at = ? WHERE user_id = ?')
      .run(dev.deviceId, Date.now(), uid);
    return true;
  }

  getActiveDevice(preferredTelegramUserId) {
    if (preferredTelegramUserId !== undefined && preferredTelegramUserId !== null && String(preferredTelegramUserId).trim() !== '') {
      const uid = String(preferredTelegramUserId).trim();
      const user = this.getPairedUser(uid);
      if (user && user.activeDeviceId) {
        const active = this.getDevice(user.activeDeviceId, true);
        if (active && String(active.telegramUserId) === uid) {
          return active;
        }
      }
      const firstRow = this.db
        .prepare('SELECT device_id FROM devices WHERE telegram_user_id = ? AND revoked = 0 ORDER BY last_seen DESC LIMIT 1')
        .get(uid);
      return firstRow ? this.getDevice(firstRow.device_id, true) : null;
    }
    const anyRow = this.db
      .prepare('SELECT device_id FROM devices WHERE revoked = 0 ORDER BY last_seen DESC LIMIT 1')
      .get();
    return anyRow ? this.getDevice(anyRow.device_id, true) : null;
  }

  getPairedDeviceCount() {
    const row = this.db.prepare('SELECT COUNT(*) AS cnt FROM devices WHERE revoked = 0').get();
    return row ? row.cnt : 0;
  }

  revokeDevice(deviceId) {
    const devId = String(deviceId || '').trim();
    const now = Date.now();
    this.runInTransaction(() => {
      const dev = this.db.prepare('SELECT * FROM devices WHERE device_id = ?').get(devId);
      if (dev) {
        this.db.prepare('UPDATE devices SET revoked = 1, revoked_at = ?, updated_at = ? WHERE device_id = ?').run(now, now, devId);
        this.db.prepare('DELETE FROM device_files WHERE device_id = ?').run(devId);

        const nextRow = this.db
          .prepare('SELECT device_id FROM devices WHERE telegram_user_id = ? AND revoked = 0 ORDER BY last_seen DESC LIMIT 1')
          .get(dev.telegram_user_id);
        this.db
          .prepare('UPDATE paired_users SET active_device_id = ?, updated_at = ? WHERE user_id = ? AND active_device_id = ?')
          .run(nextRow ? nextRow.device_id : null, now, dev.telegram_user_id, devId);
      }
      this.db
        .prepare(`
          UPDATE pending_commands
          SET status = 'cancelled', updated_at = ?, error = 'Device access revoked'
          WHERE device_id = ? AND status NOT IN ('completed', 'cancelled', 'failed')
        `)
        .run(now, devId);
    });
  }

  rowToCommand(row) {
    if (!row) return null;
    return {
      commandId: row.command_id,
      dedupeKey: row.dedupe_key,
      type: row.type,
      deviceId: row.device_id,
      chatId: row.chat_id,
      telegramUserId: row.telegram_user_id,
      command: row.command,
      requestedBy: row.requested_by,
      filterExtension: row.filter_extension,
      targetName: row.target_name,
      folderId: row.folder_id,
      folderName: row.folder_name,
      splitPartIndex: row.split_part_index,
      splitTotalParts: row.split_total_parts,
      fileCount: row.file_count,
      totalBytes: row.total_bytes,
      fileIds: JSON.parse(row.file_ids_json || '[]'),
      fileNames: JSON.parse(row.file_names_json || '[]'),
      uploadedFileIds: JSON.parse(row.uploaded_file_ids_json || '[]'),
      status: row.status,
      telegramConfirmed: row.telegram_confirmed === 1,
      androidConfirmed: row.android_confirmed === 1,
      confirmedBy: row.confirmed_by || undefined,
      confirmedAt: row.confirmed_at || undefined,
      progressText: row.progress_text || undefined,
      error: row.error || undefined,
      createdAt: row.created_at,
      updatedAt: row.updated_at,
    };
  }

  getPendingCommands() {
    const rows = this.db.prepare('SELECT * FROM pending_commands ORDER BY created_at ASC').all();
    return rows.map((r) => this.rowToCommand(r));
  }

  getCommand(commandId) {
    const row = this.db.prepare('SELECT * FROM pending_commands WHERE command_id = ?').get(String(commandId));
    return this.rowToCommand(row);
  }

  findActiveCommandByDedupeKey(dedupeKey) {
    if (!dedupeKey) return null;
    const row = this.db
      .prepare(`
        SELECT * FROM pending_commands
        WHERE dedupe_key = ? AND status IN ('awaiting_telegram_approval', 'waiting_android', 'in_progress')
        LIMIT 1
      `)
      .get(String(dedupeKey));
    return this.rowToCommand(row);
  }

  insertPendingCommand(cmd) {
    try {
      this.db
        .prepare(`
          INSERT INTO pending_commands (
            command_id, dedupe_key, type, device_id, chat_id, telegram_user_id, command,
            requested_by, filter_extension, target_name, folder_id, folder_name,
            split_part_index, split_total_parts, file_count, total_bytes,
            file_ids_json, file_names_json, uploaded_file_ids_json,
            status, telegram_confirmed, android_confirmed, confirmed_by, confirmed_at,
            progress_text, error, created_at, updated_at
          ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        `)
        .run(
          cmd.commandId,
          cmd.dedupeKey || null,
          cmd.type,
          cmd.deviceId,
          String(cmd.chatId),
          String(cmd.telegramUserId),
          cmd.command,
          cmd.requestedBy,
          cmd.filterExtension || 'ALL',
          cmd.targetName || null,
          cmd.folderId || null,
          cmd.folderName || null,
          cmd.splitPartIndex || 0,
          cmd.splitTotalParts || 0,
          cmd.fileCount || 0,
          cmd.totalBytes || 0,
          JSON.stringify(cmd.fileIds || []),
          JSON.stringify(cmd.fileNames || []),
          JSON.stringify(cmd.uploadedFileIds || []),
          cmd.status,
          cmd.telegramConfirmed ? 1 : 0,
          cmd.androidConfirmed ? 1 : 0,
          cmd.confirmedBy || null,
          cmd.confirmedAt || null,
          cmd.progressText || null,
          cmd.error || null,
          cmd.createdAt || Date.now(),
          cmd.updatedAt || Date.now()
        );
      return { inserted: true, command: cmd };
    } catch (err) {
      if (err && String(err.message || '').includes('UNIQUE')) {
        const existing = this.findActiveCommandByDedupeKey(cmd.dedupeKey);
        return { inserted: false, duplicate: existing };
      }
      throw err;
    }
  }

  replacePendingCommands(list) {
    this.runInTransaction(() => {
      this.db.prepare('DELETE FROM pending_commands').run();
      for (const cmd of list || []) {
        this.insertPendingCommand(cmd);
      }
    });
  }

  updateCommand(cmd) {
    this.db
      .prepare(`
        UPDATE pending_commands SET
          uploaded_file_ids_json = ?,
          status = ?,
          telegram_confirmed = ?,
          android_confirmed = ?,
          confirmed_by = ?,
          confirmed_at = ?,
          progress_text = ?,
          error = ?,
          updated_at = ?
        WHERE command_id = ?
      `)
      .run(
        JSON.stringify(cmd.uploadedFileIds || []),
        cmd.status,
        cmd.telegramConfirmed ? 1 : 0,
        cmd.androidConfirmed ? 1 : 0,
        cmd.confirmedBy || null,
        cmd.confirmedAt || null,
        cmd.progressText || null,
        cmd.error || null,
        cmd.updatedAt || Date.now(),
        cmd.commandId
      );
  }

  addTransferHistory(entry) {
    this.db
      .prepare(`
        INSERT INTO transfer_history (id, command_id, device_id, telegram_user_id, file_name, size_bytes, direction, status, details, created_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
      `)
      .run(
        entry.id,
        entry.commandId || null,
        entry.deviceId || null,
        entry.telegramUserId ? String(entry.telegramUserId) : null,
        entry.fileName,
        Number(entry.sizeBytes || 0),
        entry.direction || 'Sent',
        entry.status || 'Success',
        entry.details || '',
        Number(entry.createdAt || Date.now())
      );
  }

  getTransferHistoryForUser(telegramUserId, limit = 50) {
    const uid = String(telegramUserId || '').trim();
    const rows = this.db
      .prepare('SELECT * FROM transfer_history WHERE telegram_user_id = ? ORDER BY created_at DESC LIMIT ?')
      .all(uid, Math.max(1, Math.min(200, Number(limit) || 50)));
    return rows.map((r) => ({
      id: r.id,
      commandId: r.command_id,
      deviceId: r.device_id,
      telegramUserId: r.telegram_user_id,
      fileName: r.file_name,
      sizeBytes: r.size_bytes,
      direction: r.direction,
      status: r.status,
      details: r.details,
      createdAt: r.created_at,
    }));
  }
}

module.exports = { VxxDatabase };
