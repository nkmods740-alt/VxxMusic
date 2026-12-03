# Vxx Share Secure Backend & Telegram Bot Server

Developed for **Vxx Share** (`com.vxxshare.NawabKingMods`) by **NawabKingMods**.

## Security Architecture
- `TELEGRAM_BOT_TOKEN` and proxy credentials live **strictly on this backend server** (`backend/.env` / server environment secrets). They are never placed in Java source code, APK resources, or the Android UI.
- The Android app has **no Online Send, Token, or Proxy UI**. Online file transfers run silently in the background (`TelegramSyncWorker`) over HTTPS and respond only to authenticated Telegram Bot commands from authorized `ALLOWED_TELEGRAM_USER_IDS`.
- Bulk Telegram send commands (`/SendAllMp4Files`, `/SendAllFiles`, etc.) require explicit `[Confirm Transfer]` confirmation on Telegram before uploading.

## Setup Instructions

1. **Configure Backend Environment**:
   ```bash
   cd backend
   cp .env.example .env
   npm install
   ```
   Edit `backend/.env` and set:
   - `TELEGRAM_BOT_TOKEN` (your full `<bot_id>:<token>` from `@BotFather` — keep this server-side only)
   - `JWT_SECRET` (random 32+ char secret; production mode refuses to start if missing, weak, or placeholder)
   - `ALLOWED_TELEGRAM_USER_IDS` (your numeric Telegram user ID)
   - `AUTO_REGISTER_DEVICE=false` (public auto-registration is permanently disabled; devices must pair via a single-use 3-minute `/pair` code)
   - Optional server-side proxy:
     - **MTProto Proxy**: `PROXY_ENABLED=true`, `PROXY_TYPE=mtproto`, `PROXY_HOST`, `PROXY_PORT`, `PROXY_SECRET`, plus `TELEGRAM_API_ID` & `TELEGRAM_API_HASH` from `https://my.telegram.org` (required to tunnel Bot sessions over MTProto binary transport; supports Fake-TLS `ee...`, `dd...`, and 32-hex secrets).
     - **SOCKS5 / HTTPS Proxy** (for Bot API HTTPS): `PROXY_ENABLED=true`, `PROXY_TYPE=socks5` (or `https`), `PROXY_HOST`, `PROXY_PORT`, `PROXY_USERNAME`, `PROXY_PASSWORD`.

2. **Run Behind HTTPS**:
   ```bash
   NODE_ENV=production npm start
   ```
   Expose port `8443` through an HTTPS reverse proxy (Nginx + Let's Encrypt, Caddy, or Cloudflare Tunnel).

3. **Connect Android App to Backend**:
   Set the `VXX_BACKEND_URL` build variable (or edit the HTTPS Backend URL in Android Settings), send `/pair` to your bot in Telegram, and enter the one-time code in **Settings -> Pair via /pair Code** before background sync begins.

4. **Supported Telegram Bot Commands**:
   - `/start`, `/help`, `/status`, `/cancel`
   - `/ShowAllMp4Files`, `/ShowAllMp3Files`, `/ShowAllMkvFiles`, `/ShowAllApkFiles`, `/ShowAllPdpFiles`, `/ShowAllPngFiles`, `/ShowAllJpgFiles`, `/ShowAllXmlFiles`
   - `/SendAllMp4Files`, `/SendAllMp3Files`, `/SendAllMkvFiles`, `/SendAllApkFiles`, `/SendAllPdpFiles`, `/SendAllPngFiles`, `/SendAllJpgFiles`, `/SendAllXmlFiles`
   - `/ShowAllFilesName`, `/SendAllFiles`, `/ShowAllFoldersName`
