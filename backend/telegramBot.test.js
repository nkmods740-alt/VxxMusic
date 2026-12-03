const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');

const { ConfigStore } = require('./configStore');
const { createServerApp } = require('./server');
const TelegramBotController = require('./telegramBot');

function makeTempDir() {
  return fs.mkdtempSync(path.join(os.tmpdir(), 'vxx-test-'));
}

function createMemoryHarness(envOverrides = {}) {
  const dataDir = makeTempDir();
  const prevEnv = {};
  for (const [k, v] of Object.entries(envOverrides)) {
    prevEnv[k] = process.env[k];
    if (v === undefined) delete process.env[k];
    else process.env[k] = v;
  }

  const configStore = new ConfigStore({ dataDir });
  const runtimeState = {
    pairingCodes: new Map(),
    disambiguations: new Map(),
    splitPlans: new Map(),
  };

  const sentMessages = [];
  const uploadedDocs = [];
  const bot = new TelegramBotController(configStore, runtimeState);
  bot.testConnection = async () => ({ ok: true, botUsername: 'vxx_test_bot' });
  bot.sendMessage = async (chatId, text, replyMarkup) => {
    sentMessages.push({ chatId: String(chatId), text, replyMarkup });
  };
  bot.sendDocumentStreamOrPath = async (chatId, filePath, fileName, caption) => {
    const stat = fs.statSync(filePath);
    uploadedDocs.push({ chatId: String(chatId), fileName, caption, size: stat.size });
    return { ok: true, result: { message_id: uploadedDocs.length + 100 } };
  };

  const serverBundle = createServerApp({
    dataDir,
    configStore,
    bot,
    rateLimitMax: 1000,
  });

  // Wire harness runtimeState if serverBundle created its own
  bot.runtime = serverBundle.runtimeState;

  const cleanup = () => {
    try { configStore.close(); } catch (_) {}
    for (const [k, v] of Object.entries(prevEnv)) {
      if (v === undefined) delete process.env[k];
      else process.env[k] = v;
    }
    fs.rmSync(dataDir, { recursive: true, force: true });
  };

  return {
    dataDir,
    configStore,
    bot,
    app: serverBundle.app,
    runtimeState: serverBundle.runtimeState,
    sentMessages,
    uploadedDocs,
    cleanup,
  };
}

function seedSampleDevice(configStore, userId = '111222333') {
  configStore.setPairedUser(userId, { telegramUserId: userId, telegramUsername: 'owner', chatId: userId });
  const files = [
    // Root folders
    { id: 'folder-dl', name: 'Downloads', directory: true, relativePath: 'Downloads', parentPath: '', location: 'Downloads', sizeBytes: 0, extension: '' },
    { id: 'folder-music', name: 'Music', directory: true, relativePath: 'Music', parentPath: '', location: 'Music', sizeBytes: 0, extension: '' },
    { id: 'folder-music-sub', name: 'Live', directory: true, relativePath: 'Music/Live', parentPath: 'Music', parentId: 'folder-music', location: 'Music', sizeBytes: 0, extension: '' },
    { id: 'folder-empty', name: 'EmptyDir', directory: true, relativePath: 'EmptyDir', parentPath: '', location: 'EmptyDir', sizeBytes: 0, extension: '' },
    { id: 'folder-big', name: 'BigArchive', directory: true, relativePath: 'BigArchive', parentPath: '', location: 'BigArchive', sizeBytes: 0, extension: '' },
    { id: 'folder-dup1', name: 'Backup', directory: true, relativePath: 'Phone/Backup', parentPath: 'Phone', location: 'Phone', sizeBytes: 0, extension: '' },
    { id: 'folder-dup2', name: 'Backup', directory: true, relativePath: 'SDCard/Backup', parentPath: 'SDCard', location: 'SDCard', sizeBytes: 0, extension: '' },
    // Files across extensions (12+ items to test pagination too)
    { id: 'f-mp3-1', name: 'track one.mp3', directory: false, extension: 'mp3', sizeBytes: 3 * 1024 * 1024, relativePath: 'Music/track one.mp3', parentPath: 'Music', parentId: 'folder-music', location: 'Music' },
    { id: 'f-mp3-2', name: 'concert.mp3', directory: false, extension: 'mp3', sizeBytes: 4 * 1024 * 1024, relativePath: 'Music/Live/concert.mp3', parentPath: 'Music/Live', parentId: 'folder-music-sub', location: 'Music' },
    { id: 'f-mp4', name: 'holiday clip.mp4', directory: false, extension: 'mp4', sizeBytes: 12 * 1024 * 1024, relativePath: 'Downloads/holiday clip.mp4', parentPath: 'Downloads', parentId: 'folder-dl', location: 'Downloads' },
    { id: 'f-mkv', name: 'movie.mkv', directory: false, extension: 'mkv', sizeBytes: 15 * 1024 * 1024, relativePath: 'Downloads/movie.mkv', parentPath: 'Downloads', parentId: 'folder-dl', location: 'Downloads' },
    { id: 'f-apk', name: 'vxx.apk', directory: false, extension: 'apk', sizeBytes: 8 * 1024 * 1024, relativePath: 'Downloads/vxx.apk', parentPath: 'Downloads', parentId: 'folder-dl', location: 'Downloads' },
    { id: 'f-png', name: 'banner.png', directory: false, extension: 'png', sizeBytes: 500 * 1024, relativePath: 'Downloads/banner.png', parentPath: 'Downloads', parentId: 'folder-dl', location: 'Downloads' },
    { id: 'f-jpg', name: 'photo.jpg', directory: false, extension: 'jpg', sizeBytes: 700 * 1024, relativePath: 'Downloads/photo.jpg', parentPath: 'Downloads', parentId: 'folder-dl', location: 'Downloads' },
    { id: 'f-jpeg', name: 'portrait.jpeg', directory: false, extension: 'jpeg', sizeBytes: 800 * 1024, relativePath: 'Downloads/portrait.jpeg', parentPath: 'Downloads', parentId: 'folder-dl', location: 'Downloads' },
    { id: 'f-xml', name: 'manifest.xml', directory: false, extension: 'xml', sizeBytes: 4096, relativePath: 'Downloads/manifest.xml', parentPath: 'Downloads', parentId: 'folder-dl', location: 'Downloads' },
    { id: 'f-pdp', name: 'project.pdp', directory: false, extension: 'pdp', sizeBytes: 2048, relativePath: 'Downloads/project.pdp', parentPath: 'Downloads', parentId: 'folder-dl', location: 'Downloads' },
    { id: 'f-zip-dup1', name: 'notes.txt', directory: false, extension: 'txt', sizeBytes: 1024, relativePath: 'Phone/Backup/notes.txt', parentPath: 'Phone/Backup', parentId: 'folder-dup1', location: 'Phone' },
    { id: 'f-zip-dup2', name: 'notes.txt', directory: false, extension: 'txt', sizeBytes: 2048, relativePath: 'SDCard/Backup/notes.txt', parentPath: 'SDCard/Backup', parentId: 'folder-dup2', location: 'SDCard' },
    { id: 'f-huge', name: 'huge_iso.zip', directory: false, extension: 'zip', sizeBytes: 60 * 1024 * 1024, relativePath: 'Downloads/huge_iso.zip', parentPath: 'Downloads', parentId: 'folder-dl', location: 'Downloads' },
    { id: 'f-hidden', name: '.hidden_secret.txt', directory: false, extension: 'txt', sizeBytes: 100, relativePath: 'Downloads/.hidden_secret.txt', parentPath: 'Downloads', parentId: 'folder-dl', location: 'Downloads' },
    // Big folder > 45 MB (2 x 30 MB files -> should trigger 2-part split plan!)
    { id: 'f-big-1', name: 'partA.bin', directory: false, extension: 'bin', sizeBytes: 30 * 1024 * 1024, relativePath: 'BigArchive/partA.bin', parentPath: 'BigArchive', parentId: 'folder-big', location: 'BigArchive' },
    { id: 'f-big-2', name: 'partB.bin', directory: false, extension: 'bin', sizeBytes: 30 * 1024 * 1024, relativePath: 'BigArchive/partB.bin', parentPath: 'BigArchive', parentId: 'folder-big', location: 'BigArchive' },
  ];

  configStore.upsertDevice({
    deviceId: 'dev-android-1',
    deviceName: 'Pixel Test',
    telegramUserId: userId,
    chatId: userId,
    files,
  });
}

test('All /ShowAll* commands are read-only, exclude hidden files, show metadata, and paginate', async () => {
  const h = createMemoryHarness({ ALLOWED_TELEGRAM_USER_IDS: '111222333', TELEGRAM_BOT_TOKEN: '123456:fake' });
  try {
    seedSampleDevice(h.configStore, '111222333');

    const commands = [
      ['/ShowAllFilesName', 'ALL FILES'],
      ['/ShowAllFoldersName', 'FOLDERS'],
      ['/ShowAllMp3Files', 'track one.mp3'],
      ['/ShowAllMp4Files', 'holiday clip.mp4'],
      ['/ShowAllMkvFiles', 'movie.mkv'],
      ['/ShowAllApkFiles', 'vxx.apk'],
      ['/ShowAllPngFiles', 'banner.png'],
      ['/ShowAllJpgFiles', 'portrait.jpeg'], // includes BOTH jpg & jpeg
      ['/ShowAllXmlFiles', 'manifest.xml'],
      ['/ShowAllPdpFiles', 'project.pdp'],
    ];

    for (const [cmd, expectedText] of commands) {
      h.sentMessages.length = 0;
      await h.bot.processTextCommand('111222333', '111222333', 'owner', `${cmd}@VxxShareBot`);
      assert.equal(h.sentMessages.length, 1, `Expected 1 reply for ${cmd}`);
      assert.ok(h.sentMessages[0].text.includes(expectedText), `Expected "${expectedText}" in output for ${cmd}`);
      assert.ok(!h.sentMessages[0].text.includes('.hidden_secret.txt'), 'Hidden files must never appear');
    }

    // Check /ShowAllFilesName pagination (16 non-hidden files -> page 1 of 2 -> Next callback shows page 2)
    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/showallfilesname');
    assert.ok(h.sentMessages[0].text.includes('Page 1/2'));
    assert.ok(h.sentMessages[0].replyMarkup?.inline_keyboard?.[0]?.[0]?.callback_data === 'page:ALL:0:1');

    h.sentMessages.length = 0;
    await h.bot.processCallbackData('111222333', '111222333', 'page:ALL:0:1');
    assert.ok(h.sentMessages[0].text.includes('Page 2/2'));

    // Zero uploads & zero queued commands triggered by Show commands
    assert.equal(h.uploadedDocs.length, 0);
    assert.equal(h.configStore.getPendingCommands().length, 0);
  } finally {
    h.cleanup();
  }
});

test('All /SendAll* commands require explicit owner approval and block duplicates', async () => {
  const h = createMemoryHarness({ ALLOWED_TELEGRAM_USER_IDS: '111222333', TELEGRAM_BOT_TOKEN: '123456:fake' });
  try {
    seedSampleDevice(h.configStore, '111222333');

    const sendAllCmds = [
      '/SendAllFiles',
      '/SendAllMp3Files',
      '/SendAllMp4Files',
      '/SendAllMkvFiles',
      '/SendAllApkFiles',
      '/SendAllPngFiles',
      '/SendAllJpgFiles',
      '/SendAllXmlFiles',
      '/SendAllPdpFiles',
    ];

    for (const cmd of sendAllCmds) {
      h.sentMessages.length = 0;
      await h.bot.processTextCommand('111222333', '111222333', 'owner', cmd);
      assert.equal(h.sentMessages.length, 1);
      const reply = h.sentMessages[0];
      assert.ok(reply.text.includes('Transfer waiting for approval'), `Approval card expected for ${cmd}`);
      const confirmBtn = reply.replyMarkup?.inline_keyboard?.[0]?.find((b) => b.callback_data.startsWith('confirm:'));
      assert.ok(confirmBtn, `Confirm button expected for ${cmd}`);

      // Duplicate invocation before approval must be prevented
      h.sentMessages.length = 0;
      await h.bot.processTextCommand('111222333', '111222333', 'owner', cmd);
      assert.ok(h.sentMessages[0].text.includes('Duplicate prevented'));

      // Cancel to clean queue before next iteration
      const cmdId = confirmBtn.callback_data.split(':')[1];
      await h.bot.processCallbackData('111222333', '111222333', `cancel:${cmdId}`);
    }
  } finally {
    h.cleanup();
  }
});

test('/SendMe supports exact names with spaces/quotes, disambiguates duplicates, rejects missing & >50MB', async () => {
  const h = createMemoryHarness({ ALLOWED_TELEGRAM_USER_IDS: '111222333', TELEGRAM_BOT_TOKEN: '123456:fake' });
  try {
    seedSampleDevice(h.configStore, '111222333');

    // Exact match with quotes and space
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMe "holiday clip.mp4"');
    assert.ok(h.sentMessages[0].text.includes('Status: File found'));
    assert.ok(h.sentMessages[0].text.includes('File Name: holiday clip.mp4'));
    assert.ok(h.sentMessages[0].text.includes('12.0 MB'));

    // Not found -> must NEVER pick holiday clip.mp4 on substring "holiday"
    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMe holiday');
    assert.ok(h.sentMessages[0].text.includes('Status: File not found'));

    // Duplicate filename -> shows folder paths & pickfile callbacks
    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMe notes.txt');
    assert.ok(h.sentMessages[0].text.includes('Status: Multiple matching files'));
    assert.ok(h.sentMessages[0].text.includes('Phone/Backup/notes.txt'));
    assert.ok(h.sentMessages[0].text.includes('SDCard/Backup/notes.txt'));
    const pickCb = h.sentMessages[0].replyMarkup.inline_keyboard[1][0].callback_data;
    assert.ok(pickCb.startsWith('pickfile:'));

    // Picking second match presents single-file approval card
    h.sentMessages.length = 0;
    await h.bot.processCallbackData('111222333', '111222333', pickCb);
    assert.ok(h.sentMessages[0].text.includes('Status: File found'));
    assert.ok(h.sentMessages[0].text.includes('Folder: SDCard/Backup'));

    // >50 MB -> File too large
    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMe huge_iso.zip');
    assert.ok(h.sentMessages[0].text.includes('Status: File too large'));
  } finally {
    h.cleanup();
  }
});

test('/SendMeFolder handles exact folders, duplicates, empty folders, and split ZIP plans >45 MB', async () => {
  const h = createMemoryHarness({ ALLOWED_TELEGRAM_USER_IDS: '111222333', TELEGRAM_BOT_TOKEN: '123456:fake' });
  try {
    seedSampleDevice(h.configStore, '111222333');

    // Exact folder <=45 MB (Music contains track one.mp3 + Live/concert.mp3 = 7 MB)
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMeFolder Music');
    assert.ok(h.sentMessages[0].text.includes('Status: Folder found'));
    assert.ok(h.sentMessages[0].text.includes('Total Files: 2'));
    assert.ok(h.sentMessages[0].replyMarkup.inline_keyboard[0][0].callback_data.startsWith('confirm:'));

    // Duplicate folders ("Backup" in Phone/Backup and SDCard/Backup)
    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMeFolder Backup');
    assert.ok(h.sentMessages[0].text.includes('Status: Multiple matching folders'));
    const pickFolderCb = h.sentMessages[0].replyMarkup.inline_keyboard[0][0].callback_data;
    assert.ok(pickFolderCb.startsWith('pickfolder:'));
    h.sentMessages.length = 0;
    await h.bot.processCallbackData('111222333', '111222333', pickFolderCb);
    assert.ok(h.sentMessages[0].text.includes('Folder: Phone/Backup'));

    // Empty folder
    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMeFolder EmptyDir');
    assert.ok(h.sentMessages[0].text.includes('Status: Folder empty'));

    // Large folder >45 MB -> split plan with separate per-part approvals
    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMeFolder BigArchive');
    assert.ok(h.sentMessages[0].text.includes('Status: File too large for single archive'));
    const splitCb = h.sentMessages[0].replyMarkup.inline_keyboard[0][0].callback_data;
    assert.ok(splitCb.startsWith('splitplan:'));

    h.sentMessages.length = 0;
    await h.bot.processCallbackData('111222333', '111222333', splitCb);
    assert.equal(h.sentMessages.length, 2, 'Expected 2 separate approval cards for 2 split parts');
    assert.ok(h.sentMessages[0].text.includes('Split Archive Part 1/2'));
    assert.ok(h.sentMessages[1].text.includes('Split Archive Part 2/2'));
    assert.ok(h.sentMessages[0].replyMarkup.inline_keyboard[0][0].text.includes('Confirm Part 1/2'));
    assert.ok(h.sentMessages[1].replyMarkup.inline_keyboard[0][0].text.includes('Confirm Part 2/2'));
  } finally {
    h.cleanup();
  }
});

test('Unauthorized Telegram user is blocked on both commands and callbacks; MTProto mode refuses unproxied fallback', async () => {
  const h = createMemoryHarness({ ALLOWED_TELEGRAM_USER_IDS: '111222333', TELEGRAM_BOT_TOKEN: '123456:fake' });
  try {
    seedSampleDevice(h.configStore, '111222333');

    // Intruder attempts command & callback
    await h.bot.processTextCommand('999888777', '999888777', 'attacker', '/ShowAllFilesName');
    assert.ok(h.sentMessages[0].text.includes('Unauthorized user'));

    h.sentMessages.length = 0;
    await h.bot.processCallbackData('999888777', '999888777', 'confirm:fake-id');
    assert.ok(h.sentMessages[0].text.includes('Unauthorized user'));

    // Check MTProto refuses unproxied fallback when mtprotoClient is disconnected
    const realBot = new TelegramBotController(h.configStore, h.runtimeState);
    h.configStore.updateProxyConfig({
      enabled: true,
      type: 'mtproto',
      host: 'mtproto.online',
      port: 443,
      secret: 'ee139e0ee36150c1ea3bf299796586b5457777772e7674622e7275',
    });
    await assert.rejects(
      () => realBot.sendMessage('111222333', 'hello'),
      /refusing unproxied fallback/i
    );
  } finally {
    h.cleanup();
  }
});

test('Full HTTP API lifecycle: one-time /pair, upload dedupe, /api/config validation, JWT rotation, revoke, and restart persistence', async () => {
  const strongSecret = require('crypto').randomBytes(32).toString('hex');
  const h = createMemoryHarness({
    ALLOWED_TELEGRAM_USER_IDS: '111222333',
    TELEGRAM_BOT_TOKEN: '123456:fake',
    JWT_SECRET: strongSecret,
  });
  const server = http.createServer(h.app);
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const baseUrl = `http://127.0.0.1:${server.address().port}`;

  try {
    // 1. Public health never exposes token/secret/proxy password
    const healthRes = await fetch(`${baseUrl}/api/health`);
    const healthJson = await healthRes.json();
    assert.equal(healthJson.ok, true);
    assert.equal(JSON.stringify(healthJson).includes('123456:fake'), false);
    assert.equal(JSON.stringify(healthJson).includes(strongSecret), false);

    // 2. Pair via single-use /pair code from authorized Telegram user
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/pair');
    const code1 = h.sentMessages[0].text.match(/Pairing Code: ([A-F0-9]{8})/)[1];
    const pair1Res = await fetch(`${baseUrl}/api/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pairingCode: code1, deviceId: 'dev-1', deviceName: 'Pixel 9' }),
    });
    assert.equal(pair1Res.status, 200);
    const pair1Json = await pair1Res.json();
    assert.ok(pair1Json.token);
    const jwt1 = pair1Json.token;

    // 3. Sync file index, issue /SendMe, confirm in Telegram, upload once + block duplicate
    const syncRes = await fetch(`${baseUrl}/api/index/sync`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${jwt1}` },
      body: JSON.stringify({
        deviceName: 'Pixel 9',
        files: [
          { id: 'doc-1', name: 'report.pdf', directory: false, extension: 'pdf', sizeBytes: 12, relativePath: 'Docs/report.pdf', parentPath: 'Docs', location: 'Docs' },
        ],
      }),
    });
    assert.equal(syncRes.status, 200);

    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMe report.pdf');
    const confirmCb = h.sentMessages[0].replyMarkup.inline_keyboard[0][0].callback_data;
    const commandId = confirmCb.split(':')[1];
    await h.bot.processCallbackData('111222333', '111222333', confirmCb);

    const pendRes = await fetch(`${baseUrl}/api/commands/pending`, {
      headers: { Authorization: `Bearer ${jwt1}` },
    });
    const pendJson = await pendRes.json();
    assert.equal(pendJson.pending.length, 1);
    assert.equal(pendJson.pending[0].commandId, commandId);

    // Mark in_progress
    await fetch(`${baseUrl}/api/commands/respond`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${jwt1}` },
      body: JSON.stringify({ commandId, approved: true, status: 'in_progress', progressText: 'Uploading...' }),
    });

    // Multipart upload via native Web FormData
    const form = new FormData();
    form.append('file', new Blob(['hello-vxx-12'], { type: 'application/pdf' }), 'report.pdf');
    form.append('fileName', 'report.pdf');
    form.append('commandId', commandId);
    form.append('fileId', 'doc-1');

    const upRes = await fetch(`${baseUrl}/api/files/upload`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${jwt1}` },
      body: form,
    });
    assert.equal(upRes.status, 200);
    assert.equal(h.uploadedDocs.length, 1);

    // Duplicate upload of same fileId + commandId must return 409!
    const dupForm = new FormData();
    dupForm.append('file', new Blob(['hello-vxx-12'], { type: 'application/pdf' }), 'report.pdf');
    dupForm.append('fileName', 'report.pdf');
    dupForm.append('commandId', commandId);
    dupForm.append('fileId', 'doc-1');
    const dupRes = await fetch(`${baseUrl}/api/files/upload`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${jwt1}` },
      body: dupForm,
    });
    assert.equal(dupRes.status, 409);

    // Complete command
    await fetch(`${baseUrl}/api/commands/respond`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${jwt1}` },
      body: JSON.stringify({ commandId, approved: true, status: 'completed' }),
    });

    // 4. Config validation + editing (SOCKS5 + Fake-TLS + reject invalid)
    const badCfg = await fetch(`${baseUrl}/api/config`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${jwt1}` },
      body: JSON.stringify({ allowedTelegramUserIds: ['not_a_number'] }),
    });
    assert.equal(badCfg.status, 400);

    const goodCfg = await fetch(`${baseUrl}/api/config`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${jwt1}` },
      body: JSON.stringify({
        allowedTelegramUserIds: ['111222333'],
        proxy: {
          enabled: true,
          type: 'socks5',
          host: '127.0.0.1',
          port: 1080,
          username: 'proxyuser',
          password: 'secret_password_hidden',
        },
      }),
    });
    assert.equal(goodCfg.status, 200);
    const cfgJson = await goodCfg.json();
    assert.equal(cfgJson.config.proxy.type, 'socks5');
    assert.equal(cfgJson.config.proxy.hasCredentials, true);
    assert.equal(JSON.stringify(cfgJson).includes('secret_password_hidden'), false);

    // 5. Persistence across backend restart
    const restarted = createServerApp({ dataDir: h.dataDir, rateLimitMax: 1000 });
    assert.equal(restarted.configStore.getProxyConfig().type, 'socks5');
    assert.equal(restarted.configStore.getDevice('dev-1').files.length, 1);
    assert.equal(restarted.configStore.getPendingCommands()[0].status, 'completed');
    restarted.configStore.close();

    // 6. JWT rotation invalidates old JWT immediately
    await fetch(`${baseUrl}/api/config`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${jwt1}` },
      body: JSON.stringify({ rotateJwtSecret: true }),
    });
    const afterRotate = await fetch(`${baseUrl}/api/config`, {
      headers: { Authorization: `Bearer ${jwt1}` },
    });
    assert.equal(afterRotate.status, 401);

    // 7. Re-pair with /pair code and then test /api/device/revoke
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/pair');
    const codeMatch = h.sentMessages[h.sentMessages.length - 1].text.match(/Pairing Code: ([A-F0-9]{8})/);
    assert.ok(codeMatch);
    const pairRes = await fetch(`${baseUrl}/api/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pairingCode: codeMatch[1], deviceId: 'dev-1', deviceName: 'Pixel 9' }),
    });
    const pairJson = await pairRes.json();
    assert.equal(pairRes.status, 200);
    const jwt2 = pairJson.token;

    const revRes = await fetch(`${baseUrl}/api/device/revoke`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${jwt2}` },
    });
    assert.equal(revRes.status, 200);

    const afterRevoke = await fetch(`${baseUrl}/api/config`, {
      headers: { Authorization: `Bearer ${jwt2}` },
    });
    assert.equal(afterRevoke.status, 401);
  } finally {
    if (typeof server.closeAllConnections === 'function') server.closeAllConnections();
    await new Promise((resolve) => server.close(resolve));
    h.cleanup();
  }
});

test('Upload failure & Retry Transfer flow preserves uploadedFileIds', async () => {
  const h = createMemoryHarness({
    ALLOWED_TELEGRAM_USER_IDS: '111222333',
    TELEGRAM_BOT_TOKEN: '123456:fake',
  });
  const server = http.createServer(h.app);
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const baseUrl = `http://127.0.0.1:${server.address().port}`;

  try {
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/pair');
    const code = h.sentMessages[0].text.match(/Pairing Code: ([A-F0-9]{8})/)[1];
    const pairJson = await (await fetch(`${baseUrl}/api/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pairingCode: code, deviceId: 'dev-retry-1', deviceName: 'Pixel Retry' }),
    })).json();
    const jwt = pairJson.token;

    await fetch(`${baseUrl}/api/index/sync`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${jwt}` },
      body: JSON.stringify({
        deviceName: 'Pixel Retry',
        files: [
          { id: 'm1', name: 'a.mp3', directory: false, extension: 'mp3', sizeBytes: 10, relativePath: 'Music/a.mp3' },
          { id: 'm2', name: 'b.mp3', directory: false, extension: 'mp3', sizeBytes: 10, relativePath: 'Music/b.mp3' },
        ],
      }),
    });

    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendAllMp3Files');
    const cmdId = h.sentMessages[0].replyMarkup.inline_keyboard[0][0].callback_data.split(':')[1];
    await h.bot.processCallbackData('111222333', '111222333', `confirm:${cmdId}`);

    const f1 = new FormData();
    f1.append('file', new Blob(['mp3-data-1'], { type: 'audio/mpeg' }), 'a.mp3');
    f1.append('fileName', 'a.mp3');
    f1.append('commandId', cmdId);
    f1.append('fileId', 'm1');
    assert.equal((await fetch(`${baseUrl}/api/files/upload`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${jwt}` },
      body: f1,
    })).status, 200);

    h.sentMessages.length = 0;
    await fetch(`${baseUrl}/api/commands/respond`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${jwt}` },
      body: JSON.stringify({ commandId: cmdId, approved: true, status: 'failed', error: 'Socket reset' }),
    });
    const retryCb = h.sentMessages[0].replyMarkup.inline_keyboard[0][0].callback_data;
    assert.equal(retryCb, `retry:${cmdId}`);

    await h.bot.processCallbackData('111222333', '111222333', retryCb);
    const pendAfterRetry = await (await fetch(`${baseUrl}/api/commands/pending`, {
      headers: { Authorization: `Bearer ${jwt}` },
    })).json();
    assert.equal(pendAfterRetry.pending.length, 1);

    const dupF1 = new FormData();
    dupF1.append('file', new Blob(['mp3-data-1'], { type: 'audio/mpeg' }), 'a.mp3');
    dupF1.append('fileName', 'a.mp3');
    dupF1.append('commandId', cmdId);
    dupF1.append('fileId', 'm1');
    assert.equal((await fetch(`${baseUrl}/api/files/upload`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${jwt}` },
      body: dupF1,
    })).status, 409);

    const f2 = new FormData();
    f2.append('file', new Blob(['mp3-data-2'], { type: 'audio/mpeg' }), 'b.mp3');
    f2.append('fileName', 'b.mp3');
    f2.append('commandId', cmdId);
    f2.append('fileId', 'm2');
    assert.equal((await fetch(`${baseUrl}/api/files/upload`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${jwt}` },
      body: f2,
    })).status, 200);

    await fetch(`${baseUrl}/api/commands/respond`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${jwt}` },
      body: JSON.stringify({ commandId: cmdId, approved: true, status: 'completed' }),
    });
    assert.equal(h.uploadedDocs.length, 2);

    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMe a.mp3');
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/cancel');
    assert.ok(h.sentMessages[h.sentMessages.length - 1].text.includes('Transfer cancelled'));
  } finally {
    if (typeof server.closeAllConnections === 'function') server.closeAllConnections();
    await new Promise((resolve) => server.close(resolve));
    h.cleanup();
  }
});

test('Security Fix: /api/device/register closed even with AUTO_REGISTER_DEVICE=true, pairing code single-use/expired/rate-limited, valid code issues JWT', async () => {
  const dir = makeTempDir();
  const strongSecret = require('crypto').randomBytes(32).toString('hex');
  const prevAuto = process.env.AUTO_REGISTER_DEVICE;
  const prevAllowed = process.env.ALLOWED_TELEGRAM_USER_IDS;
  const prevSecret = process.env.JWT_SECRET;

  process.env.AUTO_REGISTER_DEVICE = 'true';
  process.env.ALLOWED_TELEGRAM_USER_IDS = '111222333';
  process.env.JWT_SECRET = strongSecret;

  const configStore = new ConfigStore({ dataDir: dir });
  assert.equal(configStore.config.autoRegisterDevice, false, 'AUTO_REGISTER_DEVICE must stay false even when env var is true');

  const bot = new TelegramBotController(configStore, { pairingCodes: new Map(), disambiguations: new Map(), splitPlans: new Map() });
  const sent = [];
  bot.testConnection = async () => ({ ok: true, botUsername: 'sec_bot' });
  bot.sendMessage = async (_chatId, text, replyMarkup) => sent.push({ text, replyMarkup });

  const bundle = createServerApp({
    dataDir: dir,
    configStore,
    bot,
    rateLimitMax: 500,
    pairRateLimitMax: 3,
  });
  bot.runtime = bundle.runtimeState;

  const server = http.createServer(bundle.app);
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const baseUrl = `http://127.0.0.1:${server.address().port}`;

  try {
    // 1. Public registration without pairing code is ALWAYS rejected (even with AUTO_REGISTER_DEVICE=true)
    const regPost = await fetch(`${baseUrl}/api/device/register`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ deviceId: 'attacker-dev', deviceName: 'Rogue' }),
    });
    assert.equal(regPost.status, 403);
    const regJson = await regPost.json();
    assert.equal(Boolean(regJson.token), false);

    const regStatus = await fetch(`${baseUrl}/api/device/register/status?requestId=abc&deviceId=attacker-dev`);
    assert.equal(regStatus.status, 403);

    // Unpaired index sync is rejected (401)
    const unauthSync = await fetch(`${baseUrl}/api/index/sync`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ deviceName: 'Rogue', files: [] }),
    });
    assert.equal(unauthSync.status, 401);

    // 2. Expired pairing code is rejected (403)
    await bot.processTextCommand('111222333', '111222333', 'owner', '/pair');
    const expiredCode = sent[sent.length - 1].text.match(/Pairing Code: ([A-F0-9]{8})/)[1];
    bundle.runtimeState.pairingCodes.get(expiredCode).expiresAt = Date.now() - 1000;

    const expiredRes = await fetch(`${baseUrl}/api/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pairingCode: expiredCode, deviceId: 'dev-sec-1', deviceName: 'Pixel' }),
    });
    assert.equal(expiredRes.status, 403);
    assert.equal(Boolean((await expiredRes.json()).token), false);

    // 3. Valid one-time pairing code issues JWT, then reuse of the same code is rejected (403)
    await bot.processTextCommand('111222333', '111222333', 'owner', '/pair');
    const validCode = sent[sent.length - 1].text.match(/Pairing Code: ([A-F0-9]{8})/)[1];

    const validRes = await fetch(`${baseUrl}/api/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pairingCode: validCode, deviceId: 'dev-sec-1', deviceName: 'Pixel' }),
    });
    assert.equal(validRes.status, 200);
    const validJson = await validRes.json();
    assert.ok(validJson.token);

    // Confirm valid JWT works on authenticated API
    const cfgAuth = await fetch(`${baseUrl}/api/config`, {
      headers: { Authorization: `Bearer ${validJson.token}` },
    });
    assert.equal(cfgAuth.status, 200);

    // Cannot enable autoRegisterDevice via /api/config either
    const enableAuto = await fetch(`${baseUrl}/api/config`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${validJson.token}` },
      body: JSON.stringify({ autoRegisterDevice: true }),
    });
    assert.equal(enableAuto.status, 400);

    // Reuse attempt (2nd time using validCode) must fail (403) + counts as failed attempt
    const reuseRes = await fetch(`${baseUrl}/api/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pairingCode: validCode, deviceId: 'dev-sec-2', deviceName: 'Clone' }),
    });
    assert.equal(reuseRes.status, 403);
    assert.equal(Boolean((await reuseRes.json()).token), false);

    // 4. Remaining failed attempt + brute-force hits strict 429 rate limit!
    const invalidRes = await fetch(`${baseUrl}/api/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pairingCode: 'DEADBEEF', deviceId: 'dev-sec-3', deviceName: 'Brute' }),
    });
    assert.equal(invalidRes.status, 403);

    const rateLimitedRes = await fetch(`${baseUrl}/api/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pairingCode: 'DEADBEE0', deviceId: 'dev-sec-3', deviceName: 'Brute' }),
    });
    assert.equal(rateLimitedRes.status, 429);
  } finally {
    if (prevAuto === undefined) delete process.env.AUTO_REGISTER_DEVICE; else process.env.AUTO_REGISTER_DEVICE = prevAuto;
    if (prevAllowed === undefined) delete process.env.ALLOWED_TELEGRAM_USER_IDS; else process.env.ALLOWED_TELEGRAM_USER_IDS = prevAllowed;
    if (prevSecret === undefined) delete process.env.JWT_SECRET; else process.env.JWT_SECRET = prevSecret;
    if (typeof server.closeAllConnections === 'function') server.closeAllConnections();
    await new Promise((resolve) => server.close(resolve));
    try { configStore.close(); } catch (_) {}
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('Security Fix: JWT_SECRET missing, placeholder, or weak prevents startup in production mode', () => {
  const dir = makeTempDir();
  const prevNodeEnv = process.env.NODE_ENV;
  const prevSecret = process.env.JWT_SECRET;

  try {
    process.env.NODE_ENV = 'production';

    // Missing secret in production -> throws
    delete process.env.JWT_SECRET;
    assert.throws(() => new ConfigStore({ dataDir: dir }), /FATAL: JWT_SECRET/i);

    // Placeholder secret in production -> throws
    process.env.JWT_SECRET = 'CHANGE_ME_TO_A_STRONG_RANDOM_SECRET_32_CHARS';
    assert.throws(() => new ConfigStore({ dataDir: dir }), /placeholder or too weak/i);

    // Old dev placeholder -> throws even outside production
    process.env.NODE_ENV = 'development';
    process.env.JWT_SECRET = 'dev-only-change-in-production';
    assert.throws(() => new ConfigStore({ dataDir: dir }), /placeholder or too weak/i);

    // Short / low-entropy secret in production -> throws
    process.env.NODE_ENV = 'production';
    process.env.JWT_SECRET = 'too-short-secret';
    assert.throws(() => new ConfigStore({ dataDir: dir }), /placeholder or too weak/i);

    process.env.JWT_SECRET = 'a'.repeat(40);
    assert.throws(() => new ConfigStore({ dataDir: dir }), /placeholder or too weak/i);

    // Strong random secret in production -> succeeds
    process.env.JWT_SECRET = require('crypto').randomBytes(32).toString('hex');
    const store = new ConfigStore({ dataDir: dir });
    assert.equal(store.getJwtSecret(), process.env.JWT_SECRET);
    store.close();
  } finally {
    if (prevNodeEnv === undefined) delete process.env.NODE_ENV; else process.env.NODE_ENV = prevNodeEnv;
    if (prevSecret === undefined) delete process.env.JWT_SECRET; else process.env.JWT_SECRET = prevSecret;
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('Step 2 Security: Fail-closed allowlist blocks unauthorized users on EVERY command (including /start & /pair) and callback', async () => {
  // 1. Empty ALLOWED_TELEGRAM_USER_IDS fails closed
  const hEmpty = createMemoryHarness({ ALLOWED_TELEGRAM_USER_IDS: '', TELEGRAM_BOT_TOKEN: '123456:secret_tok_val' });
  try {
    seedSampleDevice(hEmpty.configStore, '111222333');
    for (const cmd of ['/start', '/pair', '/help', '/status', '/ShowAllFilesName', '/SendAllFiles', '/SendMe track one.mp3']) {
      hEmpty.sentMessages.length = 0;
      await hEmpty.bot.processTextCommand('111222333', '111222333', 'owner', cmd);
      assert.equal(hEmpty.sentMessages.length, 1);
      assert.ok(hEmpty.sentMessages[0].text.includes('Unauthorized user'), `Empty allowlist must reject ${cmd}`);
    }
    assert.equal(hEmpty.runtimeState.pairingCodes.size, 0);
    assert.equal(hEmpty.configStore.getPendingCommands().length, 0);
  } finally {
    hEmpty.cleanup();
  }

  // 2. Populated allowlist blocks non-allowlisted user across ALL commands and ALL callbacks
  const h = createMemoryHarness({ ALLOWED_TELEGRAM_USER_IDS: '111222333', TELEGRAM_BOT_TOKEN: '123456:secret_tok_val' });
  try {
    seedSampleDevice(h.configStore, '111222333');

    // Authorized owner creates pending command + disambiguation
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMe track one.mp3');
    const confirmCb = h.sentMessages[0].replyMarkup.inline_keyboard[0][0].callback_data;
    const cmdId = confirmCb.split(':')[1];

    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMe notes.txt');
    const pickCb = h.sentMessages[1].replyMarkup.inline_keyboard[0][0].callback_data;
    const dabToken = pickCb.split(':')[1];

    for (const cmd of ['/start', '/pair', '/help', '/status', '/cancel', '/ShowAllFilesName', '/SendAllFiles', '/SendMe track one.mp3', '/SendMeFolder Music']) {
      h.sentMessages.length = 0;
      await h.bot.processTextCommand('999888777', '999888777', 'intruder', cmd);
      assert.equal(h.sentMessages.length, 1);
      assert.ok(h.sentMessages[0].text.includes('Unauthorized user'), `Unauthorized user must be blocked on ${cmd}`);
      assert.ok(!h.sentMessages[0].text.includes('track one.mp3'), 'File names must not leak to unauthorized user');
    }

    const callbacks = [
      `confirm:${cmdId}`,
      `cancel:${cmdId}`,
      `retry:${cmdId}`,
      'page:ALL:0:1',
      pickCb,
      `pickfolder:${dabToken}:0`,
      `splitplan:${dabToken}`,
      `canceldab:${dabToken}`,
    ];
    for (const cb of callbacks) {
      h.sentMessages.length = 0;
      await h.bot.handleCallback({
        id: `cb-${cb}`,
        from: { id: 999888777 },
        message: { chat: { id: 999888777 } },
        data: cb,
      });
      assert.equal(h.sentMessages.length, 1);
      assert.ok(h.sentMessages[0].text.includes('Unauthorized user'), `Unauthorized callback must be rejected: ${cb}`);
    }

    // Verify owner's state was completely untouched
    const pending = h.configStore.getPendingCommands().find((c) => c.commandId === cmdId);
    assert.equal(pending.status, 'awaiting_telegram_approval');
    assert.equal(pending.telegramConfirmed, false);
    assert.ok(h.runtimeState.disambiguations.has(dabToken));
  } finally {
    h.cleanup();
  }
});

test('Step 2 Security: Cross-user isolation, paired device binding, and revoked device checks', async () => {
  // Both 111222333 (User A) and 444555666 (User B) are in allowlist, only User A has a paired device
  const h = createMemoryHarness({ ALLOWED_TELEGRAM_USER_IDS: '111222333,444555666', TELEGRAM_BOT_TOKEN: '123456:fake' });
  try {
    seedSampleDevice(h.configStore, '111222333');

    // User B with no paired device must NOT see User A's files or device!
    await h.bot.processTextCommand('444555666', '444555666', 'userB', '/ShowAllFilesName');
    assert.ok(h.sentMessages[0].text.includes('Device offline'));
    assert.ok(!h.sentMessages[0].text.includes('track one.mp3'));

    // User A queues a pending file transfer + a file disambiguation
    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'userA', '/SendMe track one.mp3');
    const cmdId = h.sentMessages[0].replyMarkup.inline_keyboard[0][0].callback_data.split(':')[1];

    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'userA', '/SendMe notes.txt');
    const pickCb = h.sentMessages[0].replyMarkup.inline_keyboard[0][0].callback_data;
    const cancelDabCb = h.sentMessages[0].replyMarkup.inline_keyboard[2][0].callback_data;

    // User B attempts to confirm, cancel, pick, or canceldab User A's items -> all rejected!
    for (const cb of [`confirm:${cmdId}`, `cancel:${cmdId}`, `retry:${cmdId}`, pickCb, cancelDabCb]) {
      h.sentMessages.length = 0;
      await h.bot.processCallbackData('444555666', '444555666', cb);
      assert.ok(
        /Unauthorized|expired/i.test(h.sentMessages[0].text),
        `Cross-user callback must fail for ${cb}: got ${h.sentMessages[0].text}`
      );
    }

    // Wrong chatId even by User A must fail confirm
    h.sentMessages.length = 0;
    await h.bot.processCallbackData('777777777', '111222333', `confirm:${cmdId}`);
    assert.ok(h.sentMessages[0].text.includes('Unauthorized transfer action'));

    // Revoking User A's device blocks confirming User A's pending command
    h.configStore.revokeDevice('dev-android-1');
    h.sentMessages.length = 0;
    await h.bot.processCallbackData('111222333', '111222333', `confirm:${cmdId}`);
    assert.ok(h.sentMessages[0].text.includes('revoked') || h.sentMessages[0].text.includes('cancelled'));
  } finally {
    h.cleanup();
  }
});

test('Step 2 Security: Callback replay protection, duplicate approval blocking, and strict input/callback validation', async () => {
  const h = createMemoryHarness({ ALLOWED_TELEGRAM_USER_IDS: '111222333', TELEGRAM_BOT_TOKEN: '123456:fake' });
  try {
    seedSampleDevice(h.configStore, '111222333');

    // Invalid / traversal command args rejected
    for (const badCmd of ['/SendMe ../../etc/passwd', '/SendMe *.mp3', '/SendMe .hidden', '/SendMeFolder ../Secrets', '/SendMeFolder Sub\\Folder']) {
      h.sentMessages.length = 0;
      await h.bot.processTextCommand('111222333', '111222333', 'owner', badCmd);
      assert.ok(h.sentMessages[0].text.includes('Invalid'), `Expected validation error for ${badCmd}`);
    }

    // Invalid / malformed / removed callback data rejected
    for (const badCb of ['approve_device:req1', 'reject_device:req1', 'page:badtype:0:1', 'page:ALL:9:-5', 'confirm:../../bad', 'unknown:123']) {
      h.sentMessages.length = 0;
      await h.bot.processCallbackData('111222333', '111222333', badCb);
      assert.ok(h.sentMessages[0].text.includes('Invalid or unsupported callback action'), `Expected rejection for ${badCb}`);
    }

    // Create pending command
    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMe track one.mp3');
    const cmdId = h.sentMessages[0].replyMarkup.inline_keyboard[0][0].callback_data.split(':')[1];

    // retry: must be rejected while status is awaiting_telegram_approval (cannot bypass confirm!)
    h.sentMessages.length = 0;
    await h.bot.processCallbackData('111222333', '111222333', `retry:${cmdId}`);
    assert.ok(h.sentMessages[0].text.includes('Retry blocked'));
    assert.equal(h.configStore.getPendingCommands()[0].telegramConfirmed, false);

    // First confirm via handleCallback succeeds
    h.sentMessages.length = 0;
    await h.bot.handleCallback({
      id: 'unique-cb-101',
      from: { id: 111222333 },
      message: { chat: { id: 111222333 } },
      data: `confirm:${cmdId}`,
    });
    assert.ok(h.sentMessages[0].text.includes('Status: Confirmed'));
    assert.equal(h.configStore.getPendingCommands()[0].telegramConfirmed, true);

    // Replay of SAME callback_query.id blocked
    h.sentMessages.length = 0;
    await h.bot.handleCallback({
      id: 'unique-cb-101',
      from: { id: 111222333 },
      message: { chat: { id: 111222333 } },
      data: `confirm:${cmdId}`,
    });
    assert.ok(h.sentMessages[0].text.includes('Duplicate callback replay blocked'));

    // Duplicate confirm with DIFFERENT callback_query.id blocked
    h.sentMessages.length = 0;
    await h.bot.handleCallback({
      id: 'unique-cb-102',
      from: { id: 111222333 },
      message: { chat: { id: 111222333 } },
      data: `confirm:${cmdId}`,
    });
    assert.ok(h.sentMessages[0].text.includes('Duplicate upload blocked'));
  } finally {
    h.cleanup();
  }
});

test('Step 2 Security: Secrets (Bot Token, API Hash, JWT Secret, Proxy credentials) never leak in bot replies or sanitized errors', async () => {
  const jwtSecret = require('crypto').randomBytes(32).toString('hex');
  const botToken = '987654321:AAFakeSecretBotTokenXYZ123456';
  const apiHash = 'abcdef0123456789abcdef0123456789';
  const proxyPass = 'SuperSecretProxyPass!';
  const mtSecret = 'ee139e0ee36150c1ea3bf299796586b5457777772e7674622e7275';

  const h = createMemoryHarness({
    ALLOWED_TELEGRAM_USER_IDS: '111222333',
    TELEGRAM_BOT_TOKEN: botToken,
    TELEGRAM_API_HASH: apiHash,
    JWT_SECRET: jwtSecret,
    PROXY_PASSWORD: proxyPass,
    PROXY_SECRET: mtSecret,
  });

  try {
    h.configStore.updateProxyConfig({
      enabled: true,
      type: 'socks5',
      host: '127.0.0.1',
      port: 1080,
      username: 'proxyadmin',
      password: proxyPass,
    });

    const leakyErr = `Request failed https://api.telegram.org/bot${botToken}/getMe via socks5h://proxyadmin:${proxyPass}@127.0.0.1:1080 apiHash=${apiHash} jwt=${jwtSecret} mt=${mtSecret}`;
    const cleaned = h.bot.sanitizeText(leakyErr);

    for (const secretVal of [botToken, apiHash, jwtSecret, proxyPass, mtSecret, 'proxyadmin']) {
      assert.equal(cleaned.includes(secretVal), false, `Sanitized output leaked secret: ${secretVal}`);
    }

    const card = h.bot.formatCard([leakyErr]);
    for (const secretVal of [botToken, apiHash, jwtSecret, proxyPass, mtSecret]) {
      assert.equal(card.includes(secretVal), false, `Bot reply card leaked secret: ${secretVal}`);
    }
  } finally {
    h.cleanup();
  }
});

test('SQLite Hardening: Strict JWT iss/aud, mandatory confirmed commandId on upload, approval cards show device/destination, and multi-device switching', async () => {
  const jwt = require('jsonwebtoken');
  const net = require('net');
  const strongSecret = require('crypto').randomBytes(32).toString('hex');
  const h = createMemoryHarness({
    ALLOWED_TELEGRAM_USER_IDS: '111222333,444555666',
    TELEGRAM_BOT_TOKEN: '123456:fake',
    JWT_SECRET: strongSecret,
  });
  const server = http.createServer(h.app);
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const baseUrl = `http://127.0.0.1:${server.address().port}`;

  try {
    // Pair Device 1 (Phone A) for User 1
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/pair');
    const code1 = h.sentMessages.pop().text.match(/Pairing Code: ([A-F0-9]{8})/)[1];
    const p1 = await (await fetch(`${baseUrl}/api/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pairingCode: code1, deviceId: 'phone-a', deviceName: 'Pixel Alpha' }),
    })).json();
    const jwt1 = p1.token;

    // Pair Device 2 (Phone B) for User 1
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/pair');
    const code2 = h.sentMessages.pop().text.match(/Pairing Code: ([A-F0-9]{8})/)[1];
    const p2 = await (await fetch(`${baseUrl}/api/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pairingCode: code2, deviceId: 'phone-b', deviceName: 'Tablet Beta' }),
    })).json();
    const jwt2 = p2.token;

    // Pair Device 3 for User 2 (444555666) to verify cross-user device isolation
    await h.bot.processTextCommand('444555666', '444555666', 'other', '/pair');
    const code3 = h.sentMessages.pop().text.match(/Pairing Code: ([A-F0-9]{8})/)[1];
    const p3 = await (await fetch(`${baseUrl}/api/pair`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pairingCode: code3, deviceId: 'phone-u2', deviceName: 'User2 Phone' }),
    })).json();
    assert.ok(p3.token);

    // Sync sample file on Phone A
    await fetch(`${baseUrl}/api/index/sync`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${jwt1}` },
      body: JSON.stringify({
        deviceName: 'Pixel Alpha',
        files: [
          { id: 'f-alpha', name: 'alpha.mp3', directory: false, extension: 'mp3', sizeBytes: 1024, relativePath: 'Music/alpha.mp3', parentPath: 'Music', location: 'Music' },
        ],
      }),
    });

    // Reject forged JWT with wrong issuer/audience even if signed with strongSecret
    const wrongClaimJwt = jwt.sign(
      { deviceId: 'phone-a', telegramUserId: '111222333', keyVersion: 1 },
      strongSecret,
      { algorithm: 'HS256', issuer: 'rogue', audience: 'vxx-share-android' }
    );
    const badAuthRes = await fetch(`${baseUrl}/api/devices`, {
      headers: { Authorization: `Bearer ${wrongClaimJwt}` },
    });
    assert.equal(badAuthRes.status, 401);

    // /devices lists BOTH User 1 devices (and NEVER User 2's device)
    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/devices');
    assert.ok(h.sentMessages[0].text.includes('Pixel Alpha'));
    assert.ok(h.sentMessages[0].text.includes('Tablet Beta'));
    assert.ok(!h.sentMessages[0].text.includes('User2 Phone'));

    // /use switches active device back to Pixel Alpha
    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/use Pixel Alpha');
    assert.ok(h.sentMessages[0].text.includes('Active Device: Pixel Alpha (phone-a)'));

    // GET /api/devices confirms active status and isolation; User 1 CANNOT select/revoke User 2's device
    const devsJson = await (await fetch(`${baseUrl}/api/devices`, {
      headers: { Authorization: `Bearer ${jwt1}` },
    })).json();
    assert.equal(devsJson.devices.length, 2);
    const crossSelect = await fetch(`${baseUrl}/api/devices/phone-u2/select`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${jwt1}` },
    });
    assert.equal(crossSelect.status, 403);
    const crossRevoke = await fetch(`${baseUrl}/api/devices/phone-u2/revoke`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${jwt1}` },
    });
    assert.equal(crossRevoke.status, 403);

    // Approval card shows Device & Destination
    h.sentMessages.length = 0;
    await h.bot.processTextCommand('111222333', '111222333', 'owner', '/SendMe alpha.mp3');
    const approvalCard = h.sentMessages[0].text;
    assert.ok(approvalCard.includes('Device: Pixel Alpha (phone-a)'));
    assert.ok(approvalCard.includes('Destination: Telegram Chat (111222333)'));
    const cmdId = h.sentMessages[0].replyMarkup.inline_keyboard[0][0].callback_data.split(':')[1];

    // Upload WITHOUT commandId -> 400
    const noCmdForm = new FormData();
    noCmdForm.append('file', new Blob(['abc']), 'alpha.mp3');
    assert.equal((await fetch(`${baseUrl}/api/files/upload`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${jwt1}` },
      body: noCmdForm,
    })).status, 400);

    // Upload BEFORE Telegram confirmation -> 403
    const unconfirmedForm = new FormData();
    unconfirmedForm.append('file', new Blob(['abc']), 'alpha.mp3');
    unconfirmedForm.append('commandId', cmdId);
    unconfirmedForm.append('fileId', 'f-alpha');
    assert.equal((await fetch(`${baseUrl}/api/files/upload`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${jwt1}` },
      body: unconfirmedForm,
    })).status, 403);

    // Confirm in Telegram, upload succeeds, and /api/transfers/history logs it!
    await h.bot.processCallbackData('111222333', '111222333', `confirm:${cmdId}`);
    const confirmedForm = new FormData();
    confirmedForm.append('file', new Blob(['abc']), 'alpha.mp3');
    confirmedForm.append('commandId', cmdId);
    confirmedForm.append('fileId', 'f-alpha');
    assert.equal((await fetch(`${baseUrl}/api/files/upload`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${jwt1}` },
      body: confirmedForm,
    })).status, 200);

    const histJson = await (await fetch(`${baseUrl}/api/transfers/history`, {
      headers: { Authorization: `Bearer ${jwt2}` },
    })).json();
    assert.ok(histJson.history.length >= 1);
    assert.equal(histJson.history[0].fileName, 'alpha.mp3');

    // SOCKS5 & HTTPS real socket tunneling verification
    const socksHandshakeBytes = [];
    const socksSrv = net.createServer((sock) => {
      sock.once('data', (d) => {
        socksHandshakeBytes.push(Buffer.from(d));
        sock.write(Buffer.from([0x05, 0x02])); // request username/password auth (RFC 1929)
        sock.once('data', (authBuf) => {
          socksHandshakeBytes.push(Buffer.from(authBuf));
          sock.write(Buffer.from([0x01, 0x00])); // auth success
          sock.once('data', (reqBuf) => {
            socksHandshakeBytes.push(Buffer.from(reqBuf));
            sock.write(Buffer.from([0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0x01, 0xbb]));
            sock.once('data', () => {
              sock.write('HTTP/1.1 200 OK\r\nContent-Length: 11\r\nConnection: close\r\n\r\n{"ok":true}');
              sock.end();
            });
          });
        });
      });
    });
    await new Promise((r) => socksSrv.listen(0, '127.0.0.1', r));
    h.configStore.updateProxyConfig({
      enabled: true,
      type: 'socks5',
      host: '127.0.0.1',
      port: socksSrv.address().port,
      username: 'u',
      password: 'p',
    });
    const socksAgent = h.bot.getProxyAgent();
    assert.ok(socksAgent);
    await new Promise((resolve, reject) => {
      const req = http.request({ host: 'api.telegram.org', port: 80, path: '/getMe', agent: socksAgent }, (res) => {
        let body = '';
        res.on('data', (c) => (body += c));
        res.on('end', () => {
          assert.equal(body, '{"ok":true}');
          resolve();
        });
      });
      req.on('error', reject);
      req.end();
    });
    assert.equal(socksHandshakeBytes[0][0], 0x05); // SOCKS5 greeting observed on wire!
    socksSrv.close();

    // HTTPS CONNECT proxy tunneling verification
    const connectLines = [];
    const httpProxySrv = http.createServer();
    httpProxySrv.on('connect', (req, clientSock) => {
      connectLines.push(req.url);
      clientSock.write('HTTP/1.1 200 Connection Established\r\n\r\n');
      clientSock.once('data', () => {
        clientSock.write('HTTP/1.1 200 OK\r\nContent-Length: 11\r\nConnection: close\r\n\r\n{"ok":true}');
        clientSock.end();
      });
    });
    await new Promise((r) => httpProxySrv.listen(0, '127.0.0.1', r));
    h.configStore.updateProxyConfig({
      enabled: true,
      type: 'https',
      host: '127.0.0.1',
      port: httpProxySrv.address().port,
      username: 'u',
      password: 'p',
    });
    const httpsAgent = h.bot.getProxyAgent();
    assert.ok(httpsAgent);
    await new Promise((resolve, reject) => {
      const req = http.request({ host: 'api.telegram.org', port: 80, path: '/getMe', agent: httpsAgent }, (res) => {
        let body = '';
        res.on('data', (c) => (body += c));
        res.on('end', () => {
          assert.equal(body, '{"ok":true}');
          resolve();
        });
      });
      req.on('error', reject);
      req.end();
    });
    assert.equal(connectLines[0], 'api.telegram.org:80');
    httpProxySrv.close();
  } finally {
    if (typeof server.closeAllConnections === 'function') server.closeAllConnections();
    await new Promise((resolve) => server.close(resolve));
    h.cleanup();
  }
});

