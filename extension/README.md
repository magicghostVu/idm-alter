# Downloader browser extension (Chrome)

Hands the browser's downloads to the Downloader app running on this computer (`127.0.0.1:49321`).

1. Build (Node 22.18+): `npm install && npm run build` in this folder.
2. Chrome: `chrome://extensions` → Developer mode → **Load unpacked** → choose `extension/dist`.
3. Start the Downloader app. Clicking a download link now adds it to the app and starts it; if the app is not running, Chrome downloads the file itself. The toolbar button switches capture on and off (badge `OFF`).

Only `http://` and `https://` downloads are captured. Details: `CLAUDE.md`, "Browser integration".
