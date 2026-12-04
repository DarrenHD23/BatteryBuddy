# Log receiver (Cloudflare Worker)

1. Create a free Cloudflare account, then Workers & Pages > Create > Worker. Paste `worker.js`.
2. Storage > KV > create a namespace (e.g. `bb-logs`), then in the Worker's Settings > Bindings add it as `LOGS`.
3. Settings > Variables and Secrets (type: secret):
   - `APP_KEY`: any long random string. The same string goes in `LogUpload.kt` (`KEY`).
   - `DISCORD_WEBHOOK` (optional): a Discord channel webhook URL; each log is posted there as a file.
   - `ADMIN_KEY` (optional): a long random string; then `https://<worker>/list?k=ADMIN_KEY` lists logs and `/log?id=<name>&k=ADMIN_KEY` opens one.
4. Deploy. The Worker address (e.g. `https://bb-logs.yourname.workers.dev/log`) goes in `LogUpload.kt` (`URL`).

Limits built in: 3 MB per log as sent (compressed; 6 MB unpacked), one log per install per minute, logs kept 30 days.
The app key is inside the app, so it only keeps casual abuse out; rotate `APP_KEY` (and the app) if it is ever misused.
