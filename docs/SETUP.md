# Owner setup checklist

Steps only you can do. Paste results/IDs into the session (never paste secrets into git-tracked files).

## 1. Homelab access
- Give Claude an SSH target (`user@host`). Key-based auth is recommended.
- Info needed: OS, whether Docker + compose plugin are installed, CPU model, RAM, where the nginx sites live.

## 2. Router
- Forward **TCP 8443** → homelab IP. Nothing else needs to be forwarded.
- Test from your phone on **mobile data** (not Wi-Fi) once a test page is up.

## 3. Cloudflare
- DNS: `play.smp.cuzzilla.fun` **CNAME → `cuzzilla.fun`** (follows your existing DDNS), **proxy OFF (grey cloud)**.
  Don't touch the apex, `www` or `mc.`: they are your other servers. `smp.cuzzilla.fun` is created by wrangler (teaser Worker).
  Note: Cloudflare's free certificate doesn't cover 2-level names like `play.smp.`, which is fine: it's grey-cloud with our own Let's Encrypt cert.
- SUPERSEDED (2026-12-03): `mc.cuzzilla.fun` is the owner's existing record; the entry link is the smp.cuzzilla.fun Worker.
- (old) DNS: `mc.<domain>` A record → any IP (e.g. `192.0.2.1`), **proxy ON (orange)**. It only serves a redirect.
- (old) Rules → Redirect Rules: if hostname equals `mc.<domain>` → static redirect to `https://play.smp.cuzzilla.fun:8443/`, 302.
- My Profile → API Tokens → Create token → "Edit zone DNS" template, limited to your zone. Used by certbot
  (and DDNS if your IP is dynamic).

## 4. Discord
1. https://discord.com/developers/applications → New Application.
2. OAuth2 → add redirect `https://play.smp.cuzzilla.fun:8443/callback`. Copy the **Client ID** and **Client Secret**.
3. Bot → Reset Token → copy the **Bot Token**. Privileged Gateway Intents → turn on **Message Content Intent** (the
   `bot/` chat bridge reads #general; the login itself needs no intents).
   Then on the homelab: `cd ~/smp && ./ops.sh discord` asks for every value below (secrets hidden), checks them with Discord and restarts the gateway.
4. Add the bot to the server with View Channel + Send Messages + Embed Links (`./ops.sh discord` prints the invite
   URL, permissions=19456). If it's already in, the server owner can instead allow those in the bot channel.
   Copy the bot channel's **Channel ID** (chat bridge + transmission posts); `./ops.sh discord` asks for it.
5. Discord settings → Advanced → Developer Mode on → right-click your server → Copy **Server ID**.
6. Optional: create a role (e.g. "SMP") and copy its ID if only that role should be able to join.

## 5. This PC (client build)
- Install the official Minecraft Launcher, launch **26.3** once, then close it.
- Claude will handle the JDK 17 + 25 install and the build.
