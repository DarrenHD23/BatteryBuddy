// Fisker Battery Buddy log receiver: a free Cloudflare Worker.
// The app POSTs the event log (plain text) here when the user has allowed it.
// It checks a shared key, caps the size, rate-limits per install, keeps the log in KV for 30 days
// and (optionally) posts it to a Discord channel as a file so it can be opened and forwarded.
//
// Bindings / secrets (see README.md):
//   LOGS           KV namespace
//   APP_KEY        secret: must equal LOG_KEY in the app (LogUpload.kt)
//   DISCORD_WEBHOOK  optional secret: a Discord webhook URL
//   RESEND_KEY     optional secret: a Resend API key; with MAIL_TO the log is emailed as an attachment
//   MAIL_TO        optional secret: the address to email the log to (with Resend's free sandbox: the address you signed up with)
//   ADMIN_KEY      optional secret: lets you open GET /list and GET /log?id=... in a browser with ?k=ADMIN_KEY

const MAX_SENT = 3_000_000;       // as sent (the app sends it gzip-compressed)
const MAX_TEXT = 6_000_000;       // after unpacking
const MIN_GAP_SECONDS = 60;

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (req.method === "GET" && env.ADMIN_KEY && url.searchParams.get("k") === env.ADMIN_KEY) {
      if (url.pathname === "/list") {
        const l = await env.LOGS.list({ prefix: "log:" });
        return new Response(l.keys.map(k => k.name + "  " + JSON.stringify(k.metadata || {})).join("\n"), { headers: { "content-type": "text/plain" } });
      }
      if (url.pathname === "/log") {
        const v = await env.LOGS.get(url.searchParams.get("id") || "");
        return new Response(v || "not found", { headers: { "content-type": "text/plain; charset=utf-8" } });
      }
    }
    if (req.method !== "POST" || url.pathname !== "/log") return new Response("not found", { status: 404 });
    if (req.headers.get("x-bb-key") !== env.APP_KEY) return new Response("no", { status: 403 });
    const len = parseInt(req.headers.get("content-length") || "0", 10);
    if (len > MAX_SENT) return new Response("too large", { status: 413 });
    let text;
    try {
      text = req.headers.get("x-bb-gzip") === "1"
        ? await new Response(req.body.pipeThrough(new DecompressionStream("gzip"))).text()
        : await req.text();
    } catch (e) { return new Response("bad body", { status: 400 }); }
    if (text.length > MAX_TEXT) return new Response("too large", { status: 413 });

    const install = (req.headers.get("x-bb-install") || "unknown").slice(0, 40).replace(/[^A-Za-z0-9-]/g, "");
    const rl = "rl:" + install;
    if (await env.LOGS.get(rl)) return new Response("slow down", { status: 429 });
    await env.LOGS.put(rl, "1", { expirationTtl: MIN_GAP_SECONDS });

    const ver = (req.headers.get("x-bb-ver") || "?").slice(0, 20);
    const car = decodeURIComponent(req.headers.get("x-bb-car") || "").slice(0, 40);
    const id = "log:" + new Date().toISOString().replace(/[:.]/g, "-") + ":" + install;
    await env.LOGS.put(id, text, { expirationTtl: 30 * 86400, metadata: { ver, car, bytes: text.length } });

    if (env.DISCORD_WEBHOOK) {
      const form = new FormData();
      form.append("content", `New event log: build ${ver}${car ? ", car \"" + car + "\"" : ""}, install ${install.slice(0, 8)}, ${text.length} chars`);
      form.append("files[0]", new Blob([text], { type: "text/plain" }), `event-log-${ver}-${install.slice(0, 8)}.txt`);
      try { await fetch(env.DISCORD_WEBHOOK, { method: "POST", body: form }); } catch (e) {}
    }
    if (env.RESEND_KEY && env.MAIL_TO) {
      try {
        const bytes = new TextEncoder().encode(text);
        let bin = ""; for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
        await fetch("https://api.resend.com/emails", {
          method: "POST",
          headers: { "Authorization": "Bearer " + env.RESEND_KEY, "Content-Type": "application/json" },
          body: JSON.stringify({
            from: "Battery Buddy <onboarding@resend.dev>",
            to: [env.MAIL_TO],
            subject: `Battery Buddy event log: build ${ver}${car ? ", " + car : ""}`,
            text: `New event log.\nBuild: ${ver}\nCar: ${car || "(not named)"}\nInstall: ${install}\nSize: ${text.length} characters\n\nThe log is attached.`,
            attachments: [{ filename: `event-log-${ver}-${install.slice(0, 8)}.txt`, content: btoa(bin) }]
          })
        });
      } catch (e) {}
    }
    return new Response("ok");
  }
};
