# Month-long browser SMP (originally planned as 2 weeks) — webcraft + Discord-gated Velocity stack

> **Historical (approved 2026-12-02).** Since then: the project is named **smp.cuzzilla.fun**; the game host is
> `play.smp.cuzzilla.fun:8443`; the friends' entry link is the `smp.cuzzilla.fun` Worker (no `mc.` Redirect Rule).
> Current truth lives in CLAUDE.md / DECISIONS.md / STATUS.md.

## Context
A month-long SMP (first planned as 2 weeks) for friends who won't install anything. Target: open the domain → "Login with Discord" once → the real Java 26.3 client loads in the browser and auto-joins the SMP. Whitelist = membership in the user's Discord server. The server runs in offline mode, so name spoofing must be stopped at our own gateway. Everything is self-hosted on the homelab with our own Let's Encrypt cert.

**Constraints learned:**
- The ISP blocks inbound 80/443, but other ports can be port-forwarded (not CGNAT).
- The ISP is hostile to VPNs, so **no WireGuard/VPS tunnel**.
- Players should see only vanilla commands in tab-complete.

## Verdict on viability (researched)
**Viable. webcraft is the right base, but it carries real risk.**
- It's the only project that runs the *actual* Java client (26.3) in a browser. The alternatives are Eaglercraft (stuck on 1.8/1.12) and PrismarineJS-based clients (reimplementations).
- Risks: the repo is ~2 weeks old, has 25 stars, one author and is heavily AI-assisted. **Pin a commit**, and do a full test with every friend's browser before day 1.
- **Chromium/Safari only.** Firefox users must switch.
- Verified in the source:
  - `?server=` quick-play auto-join (`wasm-gc/minecraft-web-shell.js:110`, `WebMain.java:357`).
  - Its server-address validator **accepts ports** (`CLEAN_PORT` in the `CLEAN_WS` regex), so `wss://host:8443/connect` is valid.
  - Direct `wss://` servers with a raw TCP-over-WebSocket fallback (`EaglerWsSession.java`), so no vex relay is needed.
  - Sodium-style optimisations are built in and on by default (`WebMain.java:100-118`). No Sodium jar.
- Legal: everyone owns Java Edition, and the **entire site, client files included, sits behind the Discord login**.

## Network design (port 443 blocked, no tunnel)
- **Game host** `play.<domain>`: A record → home IP, **DNS-only (grey cloud)**. Router forwards **TCP 8443 → homelab**. That port is the only one exposed.
  - nginx listens on 8443 with TLS. The browser URL is `https://play.<domain>:8443` and the socket is `wss://play.<domain>:8443/connect`.
  - Still full HTTPS/WSS: the cert is for the hostname, and the port doesn't matter.
  - All game, login and WebSocket traffic goes directly to the homelab. Cloudflare is never in the path.
- **Bare domain for the boys**: `mc.<domain>` set to **proxied (orange)**, with a Cloudflare **Redirect Rule**: 302 → `https://play.<domain>:8443/`. Cloudflare only serves that one redirect on the first click; nothing after it goes through Cloudflare, so latency is unaffected. Bookmarking the `:8443` URL skips even that hop.
- **TLS**: Let's Encrypt via **DNS-01** (`certbot-dns-cloudflare`, token scoped to Zone.DNS:Edit for this zone). DNS-01 needs no inbound 80/443, so blocked ports don't matter.
- If the home IP is dynamic: a `cloudflare-ddns` container keeps `play` updated.
- Caveat: a friend on a locked-down network (school/work Wi-Fi) may block outbound 8443. Home and mobile connections are fine.
- Step 0 check: confirm 8443 is reachable from outside, e.g. from a phone on mobile data hitting a test page.

## Architecture
```
browser ─(mc.<domain> → CF 302 once)→ https://play.<domain>:8443  (host nginx, LE cert, direct)
   /            -> gateway (login page, Discord OAuth)
   /game/*      -> static webcraft build, protected by auth_request -> gateway /_auth
   /connect     -> gateway WS bridge ──PROXY v2/TCP──> velocity:25577 (docker net only)
                                                        ├─ smp   (Paper 26.3, modern forwarding)
                                                        └─ limbo (NanoLimbo, fallback/waiting room)
```

## 1. Auth gateway (`gateway/`, Python 3.12 + aiohttp + SQLite, one container)
- **OAuth**: scope `identify`, redirect URI `https://play.<domain>:8443/callback` (Discord allows ports). A bot token checks `GET /guilds/{GUILD_ID}/members/{id}` (optional `REQUIRED_ROLE_ID`). Then it sets a signed `HttpOnly; Secure; SameSite=Lax` 30-day cookie and redirects to `/game/?server=wss://play.<domain>:8443/connect`.
- **Username**: generated automatically from the Discord username. Lowercase, `[^a-z0-9_]`→`_`, truncate to 16, pad to ≥3, add a numeric suffix if it collides. Locked to the Discord ID after that. Admin CLI: `rename`, `ban`, `list`.
- **`/_auth`**: cookie check for nginx `auth_request`.
- **`/connect` WS bridge**:
  1. Validate the cookie and guild membership (5-min cache). Reject with 401 if either fails.
  2. Open TCP to Velocity and send a PROXY v2 header carrying the real IP.
  3. Parse the VarInt frames:
     - Status ping → pass through.
     - Login/transfer → **rewrite Login Start** to the bound name and its offline UUID.
     - After that, pipe raw bytes both ways.
- **Live revocation**: every 5 minutes, close sockets for anyone who left the Discord or got banned.
- `.env`: `DISCORD_CLIENT_ID/SECRET`, `DISCORD_BOT_TOKEN`, `GUILD_ID`, `REQUIRED_ROLE_ID?`, `SESSION_SECRET`, `PUBLIC_URL`, `VELOCITY_ADDR`.
- `pytest`: sanitiser, packet-rewrite round-trip, cookie sign/verify.

## 2. Server stack (`docker-compose.yml`)
- **velocity** (`itzg/mc-proxy`, `TYPE=VELOCITY`, 4.3.x/snapshot with 26.3 support):
  - `online-mode=false`, modern forwarding, `haproxy-protocol=true`.
  - Try `smp`, fall back to `limbo`.
  - **`announce-proxy-commands=false`**.
- **smp** (`itzg/minecraft-server`, `TYPE=PAPER`, `VERSION=26.3`, Aikar flags):
  - Paper suits the weak CPU and has anti-xray built in.
  - Anti-xray: `engine-mode: 2`.
  - Vanilla-parity unsupported-settings: dupes, headless pistons, block-break exploits.
  - `view-distance=10`, `simulation-distance=6`.
  - Chunky pre-generates a ~5k radius before launch.
- **limbo**: NanoLimbo v1.14.0 (26.3) on `eclipse-temurin:25-jre`, with a "SMP restarting" message.
- **gateway** container on the same network. Volumes for the world, configs and the DB. `ops.sh` handles nightly backup and wipe.

## 3. Hide non-vanilla commands
Goal: a non-op typing `/` sees only vanilla commands (`help, list, me, msg, random, teammsg, tell, tm, trigger, w`).
- **Velocity**:
  - `announce-proxy-commands=false` keeps `/server`, `/velocity` and `/glist` out of the client's command tree.
  - LuckPerms-Velocity `default` group negates `velocity.command.*`, so they're also unusable.
- **Paper**:
  - `spigot.yml` `commands.send-namespaced: false` removes the `minecraft:` / `bukkit:` / `paper:` duplicates.
  - LuckPerms (Paper) `default` group negates `bukkit.command.version`, `bukkit.command.plugins` and other `bukkit.command.*`, plus `paper.command.*`. Keep `bukkit.command.help`, since `/help` is a vanilla name.
  - Paper only sends commands a player has permission for, so negated ones disappear from autocomplete.
- Plugin commands (Chunky, LuckPerms) are op-only by default.
- SkinsRestorer stays **off by default**, because its `/skin` would be the one non-vanilla command. It's a toggle if you want skins.
- Verify by tab-auditing as a default player and negating anything extra that shows up.

## 4. Client (webcraft build)
- Build on this PC (30 GB RAM): install the official launcher and run 26.3 once, install JDK 17 + 25, then `python build.py all …` at the pinned commit.
- rsync `site/` to the homelab at `/var/www/mc/game/`. No vex, no `encode_relays.py`.

## 5. nginx on the homelab
`/etc/nginx/sites-available/mc.conf`:
- `listen 8443 ssl http2`, TLS 1.2/1.3, HSTS.
- `/game/`: `auth_request`, `application/wasm` MIME type, long cache, compression.
- `/connect`: Upgrade headers, `proxy_read_timeout 1d`, `proxy_buffering off`, `X-Real-IP`.
- `/`: proxied to the gateway.

## 6. Project directory, set up first (`~/smp/`, git repo)
- `CLAUDE.md`: auto-loaded when a session opens there. Holds the goals, constraints (ISP blocks 80/443 so we use 8443, no VPN/tunnel, Cloudflare redirect only, Paper, vanilla-only commands, everyone owns MC), architecture, the pinned webcraft commit, where things live on the homelab, and the conventions.
- `docs/STATUS.md`: phase checklist with done/next/blockers. Updated as we go, so a fresh session can resume.
- `docs/DECISIONS.md`: each decision with its reason (webcraft vs alternatives, Paper vs Fabric, 8443 + redirect, gateway auth vs limbo auth, auto usernames).
- `docs/SETUP.md`: the user's manual steps (Discord app + bot, CF API token + Redirect Rule, router forward 8443, SSH access).
- Then the code: `docker-compose.yml`, `.env.example`, `velocity/`, `smp/config/`, `limbo/`, `gateway/`, `nginx/mc.conf`, `ops.sh`.

## What I need from you at execution time
- SSH access to the homelab, plus Docker availability, CPU/RAM and the existing nginx layout.
- The domain, and whether the home IP is static.
- A Discord app + bot + guild ID. I'll give click-steps in `docs/SETUP.md`.

## Verification
1. `pytest gateway/tests`.
2. Local `docker compose up`, then join with the webcraft local build. Lobby → SMP works and the name is forced.
3. Spoof test: typing a friend's name still lands you as your own bound name.
4. Not in the guild → 401. Leaving the guild → kicked within 5 minutes.
5. Stop smp → players drop into the limbo.
6. Anti-xray: an X-ray pack shows fake ores.
7. **Command audit**: as a non-op, `/`+Tab shows only the vanilla list. `/version`, `/pl`, `/server` and `/velocity` are unknown or denied.
8. From mobile data:
   - `https://mc.<domain>` → 302 → `play…:8443` with a Let's Encrypt cert.
   - `dig play.<domain>` returns the home IP.
   - `certbot renew --dry-run` passes.
9. Every friend's browser completes the full flow before day 1.
