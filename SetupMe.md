# Vxx Share — Complete Setup Guide (`SetupMe.md`)

- **App Name:** Vxx Share
- **Package Name:** `com.vxxshare.NawabKingMods`
- **Developer:** NawabKingMods
- **Transfer Modes:**
  - **Offline Share (Zapya-style):** Wi-Fi Direct, Local Wi-Fi (NSD), QR Code Pairing (15-min TTL), and Bluetooth fallback with ECDH P-256 + HKDF-SHA256 + AES-256-GCM encryption, resume offsets, folder hierarchy preservation, and SHA-256 verification.
  - **Online Share (Telegram Bot + HTTPS):** Background & manual sync via `TelegramSyncWorker` and `OnlineTransferManager`, controlled by Telegram Bot commands and Settings/Share Hub controls.

---

## 1. Security Architecture (Important)

1. **No Secrets in APK:** `TELEGRAM_BOT_TOKEN`, `TELEGRAM_API_ID`, `TELEGRAM_API_HASH`, `JWT_SECRET`, and all proxy credentials (`PROXY_SECRET`, `PROXY_USERNAME`, `PROXY_PASSWORD`) live **strictly on your backend server** (`backend/.env` or server environment variables). Never place them in Java source code, XML resources, `BuildConfig`, or `.env.example`.
2. **Android KeyStore Encryption:** Pairing JWTs on Android are encrypted strictly via hardware/system `AndroidKeyStore` AES-256-GCM (never stored in plaintext SharedPreferences).
3. **HTTPS Only:** `AndroidManifest.xml` sets `android:usesCleartextTraffic="false"` and `ApiClient.java` strictly requires `https://` for `VXX_BACKEND_URL`.
4. **Two-Step Authorization & Device Routing:** Only Telegram user IDs listed in `ALLOWED_TELEGRAM_USER_IDS` can run commands or tap inline confirmation buttons, and `/SendAll*`, `/SendMe`, `/SendMeFolder` commands require interactive **`Confirm Transfer`** approval on Telegram showing target device and destination.

---

## 2. Backend Prerequisites & Installation

Install Node.js (v18+ recommended) on your Linux/VPS/Cloud host, then install backend dependencies:

```bash
cd backend
cp .env.example .env
npm install
```

Key backend files:
- `backend/server.js` — Express HTTPS-ready API server (Helmet, rate limiter, strict JWT auth with `iss`/`aud`/`jti`, `/api/pair`, multi-device routing, history, file relay).
- `backend/database.js` & `backend/configStore.js` — SQLite persistence (`backend/data/vxxshare.sqlite`, WAL mode) storing paired users, active device selection, devices, indexed files, pending commands, pairing codes, and transfer history.
- `backend/telegramBot.js` — Telegram Bot command handler supporting standard Bot API HTTPS (direct, SOCKS5, HTTPS proxy) and GramJS MTProto transport.
- `backend/mtprotoProxy.js` — MTProto secret validator (`32-hex`, `dd`-padded, and `ee`-Fake-TLS) plus TCP/Fake-TLS handshake prober.
- `backend/.env` — Your private runtime configuration (ignored by Git).

---

## 3. Telegram Bot Token Setup

1. Open **@BotFather** on Telegram and create or select your bot (`/newbot` or `/mybots` -> **API Token**).
2. Copy the **complete token** in `<BOT_ID>:<BOT_SECRET>` format (for example: `1234567890:AAEM...`).
   > **Note:** Make sure you include the numeric `<BOT_ID>:` prefix before the colon, not just the token suffix.
3. Get your numeric Telegram User ID from **@userinfobot** (or **@raw_data_bot**) so only your account can control files.
4. Generate a strong random `JWT_SECRET` (at least 32 characters):
   ```bash
   openssl rand -hex 32
   ```
5. Put these values in `backend/.env`:
   ```env
   PORT=8443
   JWT_SECRET=<YOUR_32_PLUS_CHAR_RANDOM_SECRET>

   # Full @BotFather token (<bot_id>:<token_secret>)
   TELEGRAM_BOT_TOKEN=<YOUR_BOT_ID>:<YOUR_BOT_TOKEN_SECRET>

   # Comma-separated numeric Telegram user IDs allowed to run commands
   ALLOWED_TELEGRAM_USER_IDS=<YOUR_NUMERIC_TELEGRAM_USER_ID>

   # Allows Vxx Share background worker? NO — public auto-registration is permanently disabled; keep false
   AUTO_REGISTER_DEVICE=false
   ```

---

## 4. Proxy Setup (MTProto, SOCKS5, or HTTPS)

The backend supports **three proxy modes**, configured completely server-side in `backend/.env`.

### Option A: MTProto Proxy (`PROXY_TYPE=mtproto`)

When `PROXY_TYPE=mtproto` is enabled, `backend/telegramBot.js` tunnels the bot session through GramJS (`telegram` npm package) over the MTProto proxy and verifies the proxy handshake with `backend/mtprotoProxy.js`.

1. Because MTProto binary connections require Telegram App API credentials, log in at **https://my.telegram.org** -> **API development tools** and copy your `api_id` and `api_hash`.
2. Add your MTProto server details to `backend/.env`:
   ```env
   TELEGRAM_API_ID=<YOUR_MY_TELEGRAM_ORG_API_ID>
   TELEGRAM_API_HASH=<YOUR_MY_TELEGRAM_ORG_API_HASH>

   PROXY_ENABLED=true
   PROXY_TYPE=mtproto
   PROXY_HOST=<YOUR_MTPROTO_SERVER_HOST>
   PROXY_PORT=<YOUR_MTPROTO_PORT>
   PROXY_SECRET=<YOUR_MTPROTO_SECRET>
   ```
   *(The backend also reads `MTPROTO_PROXY_SERVER`, `MTPROTO_PROXY_PORT`, and `MTPROTO_PROXY_SECRET` if those env variable names are used.)*

3. **Supported MTProto Secret Formats:**
   - **Standard (32 hex chars / 16 bytes):** Basic obfuscated2 MTProto secret.
   - **Padded (`dd` + 32 hex chars / 17 bytes):** Random-padded MTProto secret.
   - **Fake-TLS (`ee` + 32 hex chars + hex-encoded SNI domain / 18+ bytes):** Disguises traffic as TLS 1.3 to the embedded SNI domain; `mtprotoProxy.js` automatically extracts the SNI domain, builds an HMAC-SHA256-stamped Fake-TLS `ClientHello`, and validates the `ServerHello`.
   - **Base64 / Base64url:** Automatically decoded to hex by `parseMtprotoSecret()`.

### Option B: SOCKS5 Proxy (`PROXY_TYPE=socks5`)

Used with the standard Telegram Bot HTTPS API (`api.telegram.org`) without needing `TELEGRAM_API_ID` / `TELEGRAM_API_HASH`:

```env
PROXY_ENABLED=true
PROXY_TYPE=socks5
PROXY_HOST=127.0.0.1
PROXY_PORT=1080
PROXY_USERNAME=
PROXY_PASSWORD=
```

### Option C: HTTPS Proxy (`PROXY_TYPE=https`)

Used with an HTTP/HTTPS proxy in front of `api.telegram.org`:

```env
PROXY_ENABLED=true
PROXY_TYPE=https
PROXY_HOST=proxy.example.com
PROXY_PORT=8080
PROXY_USERNAME=
PROXY_PASSWORD=
```

### Option D: Direct Connection (No Proxy)

```env
PROXY_ENABLED=false
```

---

## 5. Running the Backend Behind HTTPS

Start the backend server:

```bash
cd backend
npm start
```

It listens locally on `PORT` (default `8443`). In production, place it behind an **HTTPS reverse proxy** with a valid TLS certificate (e.g., Nginx + Let's Encrypt, Caddy, or Cloudflare Tunnel) because the Android app refuses plain `http://` URLs.

Verify server & proxy status (never exposes secrets):

```bash
curl -s https://your-backend.example.com/api/health
```

Example response fields:
- `telegramConnected`: `true` when bot session is active
- `botUsername`: your bot's `@username`
- `proxyEnabled` / `proxyType` / `proxyStatus`: active proxy health

Run MTProto parser & Fake-TLS handshake unit tests:

```bash
cd backend
node --test mtprotoProxy.test.js
```

---

## 6. Connecting the Android App (`Vxx Share`)

You can either pre-bake a default HTTPS URL at build time or edit it dynamically in **Settings -> Telegram Remote Sync & Access**:

```bash
export VXX_BACKEND_URL="https://your-backend.example.com"
gradle :app:assembleDebug
```

How background online sync works (`TelegramSyncWorker.java` + `ApiClient.java` + `SettingsFragment.java`):
1. **Zero Secrets in Android:** Bot tokens, MTProto `API_ID`/`API_HASH`, JWT secrets, and proxy credentials remain strictly in `backend/.env` / `backend/data/`. The Android app only stores its HTTPS Backend URL and encrypted JWT session token (Android KeyStore AES-256-GCM).
2. **Mandatory One-Time `/pair` Pairing:**
   - Public auto-registration is disabled. `TelegramSyncWorker` never silently registers a device or uploads files until a valid JWT exists.
   - Run `/pair` in Telegram to receive an 8-character, single-use, 3-minute pairing code and enter it in **Settings -> Pair via /pair Code** (failed attempts are rate-limited).
3. **Scoped Indexing & Controls:** Once paired, the worker indexes permitted non-hidden files & SAF folders (`relativePath`, `parentPath`, `parentId`) via `POST /api/index/sync`. In **Settings**, you can trigger **Sync Now**, **Pause / Resume**, **Cancel**, or **Revoke Access** (which immediately revokes the backend device session and clears all persisted SAF folder grants).

---

## 7. Supported Telegram Bot Commands

Send these commands to your bot from an authorized Telegram account:

### System & Multi-Device Commands
- `/start` — Shows welcome card and readiness status.
- `/help` — Lists all supported commands.
- `/status` — Shows active Android device status, indexed item count, proxy state, and active transfers.
- `/pair` — Generates a single-use 3-minute pairing code.
- `/devices` — Lists all paired Android phones with inline switch buttons.
- `/use <nameOrId>` — Selects which paired Android phone handles subsequent commands.
- `/cancel` — Cancels active/pending transfers for the current chat.

### Browse / List Commands (Read-Only, Paginated Inline Buttons)
- `/ShowAllFilesName` — Lists all indexed files
- `/ShowAllFoldersName` — Lists all indexed folders
- `/ShowAllMp3Files` — Lists `.mp3` audio files
- `/ShowAllMp4Files` — Lists `.mp4` videos
- `/ShowAllMkvFiles` — Lists `.mkv` videos
- `/ShowAllApkFiles` — Lists `.apk` packages
- `/ShowAllPngFiles` — Lists `.png` images
- `/ShowAllJpgFiles` — Lists `.jpg` / `.jpeg` images
- `/ShowAllXmlFiles` — Lists `.xml` files
- `/ShowAllPdpFiles` — Lists `.pdp` files

### Background Transfer Commands (Owner Approval Required)
- `/SendAllFiles`, `/SendAllMp3Files`, `/SendAllMp4Files`, `/SendAllMkvFiles`, `/SendAllApkFiles`, `/SendAllPngFiles`, `/SendAllJpgFiles`, `/SendAllXmlFiles`, `/SendAllPdpFiles`
- `/SendMe <filename.ext>` — Exact filename lookup (supports spaces & quotes, disambiguates duplicate paths, enforces 50 MB limit, never silently substitutes another file).
- `/SendMeFolder <FolderName>` — Streams permitted folder hierarchy to a temporary ZIP archive on disk (`ZipArchiver`), excludes hidden dotfiles/symlinks/outside-scope paths, deletes temp archives after upload/cancel, and offers a per-part split-archive plan if >45 MB.

> Files or archives larger than **50 MB** hit the Telegram Bot API upload cap and trigger clear notices or multi-part split plans. Duplicate commands and duplicate uploads are automatically blocked.

---

## 8. Backend API Endpoints Reference

| Method | Endpoint | Auth | Purpose |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/health` | Public | Returns Telegram, proxy, and `startupProxyValid` health (no secrets). |
| `POST` | `/api/pair` | Public (rate-limited) | Verifies single-use 3-minute `/pair` code and issues JWT. |
| `GET` | `/api/devices` | Bearer JWT | Lists paired devices and currently active target device for the user. |
| `POST` | `/api/devices/:deviceId/select` | Bearer JWT | Switches active target device for Telegram commands. |
| `POST` | `/api/devices/:deviceId/revoke` | Bearer JWT | Revokes a specific paired device session. |
| `POST` | `/api/device/register` | Closed (`403`) | Public auto-registration permanently disabled. |
| `POST` | `/api/device/revoke` | Bearer JWT | Immediately revokes the current device session and cancels pending commands. |
| `GET` | `/api/transfers/history` | Bearer JWT | Fetches SQLite-persisted Telegram upload history for the user. |
| `GET` / `POST` | `/api/config` | Bearer JWT | Views/updates persistent backend config (proxy, Fake-TLS, allowed IDs, JWT rotation). |
| `GET` | `/api/telegram/status` | Bearer JWT | Authenticated Telegram & proxy status check. |
| `POST` | `/api/proxy/configure` | Bearer JWT | Updates server-side proxy (`mtproto`, `socks5`, `https`, `direct`) and restarts transport. |
| `POST` | `/api/proxy/test` | Bearer JWT | Tests active proxy & Telegram connection. |
| `POST` | `/api/index/sync` | Bearer JWT | Receives permitted file/folder hierarchy index from Android. |
| `GET` | `/api/commands/pending` | Bearer JWT | Fetches Telegram-confirmed commands awaiting upload for that device. |
| `POST` | `/api/commands/respond` | Bearer JWT | Reports `in_progress`, `completed`, `failed`, or `cancelled` status to Telegram. |
| `POST` | `/api/files/upload` | Bearer JWT | Streaming disk-backed multipart upload (`<=50 MB`) gated by confirmed `commandId`. |

---

## 9. Android UI Sections, Offline Mode & Verification Tests

- **App Sections:** Home Dashboard, Offline Share, Online Share, File Manager, Transfer History (Local + Server), Paired Devices, Telegram Status, Settings, and Permissions & Setup.
- **First-Time Welcome Setup (`WelcomeSetupActivity`):** Guides the user through 7 mandatory checks (All Files Access via SAF, Scoped Storage/Media, Camera for QR scanning, Internet Access, Bluetooth, Nearby Wi-Fi Devices, and Notifications) before unlocking `MainActivity`.
- **Offline Transfer (`TransferFragment` + `OfflineTransferManager`):** Works completely without internet using Zapya-style QR pairing (15-min TTL), Wi-Fi Direct, Local Wi-Fi (NSD), Manual IP/Code, and Bluetooth with **ECDH P-256 + HKDF-SHA256 + `VXX-XXXXXX` HMAC** handshake, **AES-256-GCM** encrypted frames, **cross-disconnect `.vxxpart` resume**, folder hierarchy preservation, and **SHA-256** verification.
- **Automated Verification Tests:**
  - Backend: `node --test --test-force-exit backend/mtprotoProxy.test.js backend/telegramBot.test.js`
  - Android: `gradle :app:testDebugUnitTest`
- **Troubleshooting:**
  - *Bot not polling:* Verify `TELEGRAM_BOT_TOKEN` has the full `<bot_id>:<secret>` format in `backend/.env`.
  - *MTProto not connecting:* Confirm `TELEGRAM_API_ID` and `TELEGRAM_API_HASH` are set in `backend/.env`, `PROXY_TYPE=mtproto`, and `npm install` ran inside `backend/`.
  - *Android not syncing:* Ensure **Settings -> Backend HTTPS URL** uses `https://` with a valid certificate and the device is paired via `/pair`.
