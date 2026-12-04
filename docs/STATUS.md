# Status

## NEXT SESSION: start here
Session 4d (2026-12-04): **limbo auto-return** (`velocity-return/`, smp-return Velocity plugin; DECISIONS.md). Deploy:
`./ops.sh build-return` + `docker compose up -d velocity` (recreate for the new /plugins mount; kicks everyone).

Session 4c (2026-12-04): **Discord bot** (`bot/`, plan + decisions in DECISIONS.md § Discord bot): online status,
cryptic transmission posts, #general ⇄ game chat bridge, 21:00 day recap. smp-polish: DiscordRelay + console
`smppolish discord`. Tests: bot 12, smp-polish 24, e2e test_polish 8/8 (incl. bridge both ways). Owner steps for the
live bot: Message Content intent, bot allowed in the channel, `./ops.sh discord` (channel ID), `docker compose up -d --build bot smp`.

Session 4b (2026-12-04): **test plot lockdown** (owner felt the creative plot was easy to lag out). `TestGuard` in
smp-polish (testworld only): no mobs, banned lag/grief items, per-chunk entity caps, creative items sanitised, per-chunk
redstone throttle (pause 30s, doubling to 10 min). Plus `smp/config/testworld/paper-world.yml`. Tunables: smp-polish
config.yml `test-guard:`. Unit tests 21 (GuardTest 7). Details + verification: DECISIONS.md § Pre-season test phase.

Session 4 (2026-12-04): the Discord credentials changed. New `./ops.sh discord` (homelab) re-asks every Discord value
(secrets hidden), checks them with the Discord API (token, token↔client ID, client secret, redirect registered, bot in the
server, role) and recreates the gateway. `secrets` is an alias. Owner ran it; real Discord OAuth login WORKS.
First-login fixes: (1) /var/www/mc/game was 700 → nginx 403; chmod 755 + push-client now rsyncs --chmod=D755,F644.
(2) Paper never got ANY of our configs (itzg copies /config → /data/config by default, nesting ours one level too deep):
no Velocity forwarding ("did not send a forwarding request"), no anti-xray, no spigot.yml. Fixed: COPY_CONFIG_DEST=/data,
Paper-written copies moved to data/smp/config-bak-20261204/ (deletable), smp recreated; forwarding + anti-xray verified.

Session 3 (2026-12-03) ended waiting on the Discord server's owner (a friend) to add the bot.

**Built + deployed this session**
- Server polish: TAB 6.2.1 + PlaceholderAPI (pinned) + our plugin `smp/polish` (chat `[SMP] ✦flair✦ name » msg` + hover
  card, /flair, /stats, achievement-style milestone lines, season firsts, daily title 21:00 +04, `DAY n / 14`). Silent and
  stateless before the season start (private file). Inside jokes (optional, later) only in gitignored `smp/private/polish.yml`.
- Branding: login + error pages (`brand/`, strict CSP), client splash/title/favicon/SmpScreen, GitHub link as a vanilla
  server link (pause → Server Links…). Discord server name on the pages comes from `GUILD_NAME` (homelab .env only).
- Homelab deploy (details: gitignored `docs/HOMELAB.local.md`, alias `ssh homelab`): repo `~/smp`, data + backups on
  `/mnt/smp.cuzzilla.fun`, production client in `/var/www/mc/game`, nginx :8443 + LE cert (auto-renew), ufw, router 8443.
  Root steps: `deploy/homelab-root.sh` (owner ran it). `./ops.sh perms` done.
- **Pre-season test phase live** (`./ops.sh phase test`): flat creative `testworld`, 512 border, no TNT/mobs/fire.
  Teaser hub has a "SIGNAL TEST" panel → play.smp.cuzzilla.fun:8443 (remove at launch).
- README refreshed with real token stats from the session logs. Tests: client 28, gateway 49, smp-polish 13, teaser 9.

**Next, in order**
1. When the bot is in the Discord server: owner logs in at https://play.smp.cuzzilla.fun:8443 (ideally once on mobile
   data). Check `docker compose logs gateway smp` on the homelab for problems. Then command audit as a non-op player
   (`/` + Tab: only vanilla + /flair /stats), and `/mspt` via `./ops.sh console` with a few players (N5105 is weak).
2. Fix whatever the first real logins show (real Discord OAuth + bot membership check + outside network are untested).
3. ~2 months out: regenerate for the season: `./ops.sh wipe` (old random `world`), optional SMP_SEED,
   `./ops.sh phase season`, decide whether to clear test-phase flairs, `./ops.sh pregen 5000` days before launch.
   Remove the teaser's SIGNAL TEST panel; launch switch: the Worker becomes the entry page → play.smp.cuzzilla.fun:8443.
4. Optional: inside-joke overrides for milestone lines; NanoLimbo waiting-room text in the brand voice.

**Gotchas**
- `~/webcraft-build/site` is currently the PRODUCTION build (real packs). The client tests need the test-pack build:
  `PACKS_DIR=~/smp/client/test/packs client/build.sh` before `pytest`.
- 26.x gamerules are snake_case (`advance_time`, `spawn_mobs`, …). `rcon()` in ops.sh sends one command per argument.
- The homelab's `/` has ~8 GB free (Docker images). Claude has no sudo there except `nginx -t` / reload.
- Never write the homelab's LAN address/user/other services, player data, the season date or the Discord server's name
  into tracked files (public repo). Run `cd teaser && npm test` (repo-wide leak scan) before pushing.
Handy: teaser preview `cd teaser && npm run preview` (TEASER_NOW=<iso> fakes the clock); redeploy `npm run deploy`.
Manual game test stack: `cd client/test && .venv/bin/python stack.py` → http://127.0.0.1:8770/dev-login.

_Last updated: 2026-12-04 session 4_

## Phase 0: Planning ✅
- [x] Viability research (webcraft chosen, see DECISIONS.md)
- [x] Architecture + network design around the ISP blocking 80/443
- [x] Project directory created

## Phase 1: Owner prerequisites (see SETUP.md), blocked on owner
- [ ] SSH access to the homelab + Docker/CPU/RAM/nginx info
- [ ] Domain name chosen (`play.` + `mc.` subdomains), static or dynamic IP known
- [ ] Router: forward TCP 8443 → homelab; confirm reachable from mobile data
- [ ] Cloudflare API token (Zone.DNS:Edit, single zone)
- [ ] Discord application + bot invited to the server; client ID/secret, bot token, guild ID
- [ ] Official launcher installed on this PC, 26.3 launched once

## Phase 2: Gateway (`gateway/`) ✅ code done, not yet run against real Discord/Velocity
- [x] Discord OAuth login + membership check (bot token, optional role) + signed cookie sessions
- [x] Username sanitiser + SQLite binding (locked, case-insensitive unique) + admin CLI (`python -m smpgate.cli`)
- [x] `/_auth` for nginx auth_request (204 + `X-SMP-Player`, else 401)
- [x] `/connect` WS↔TCP bridge: Origin check, Eaglercraft-probe close → raw mode, handshake host rewrite,
      Login Start name/UUID rewrite, PROXY v2 header
- [x] Periodic revocation (leavers/banned are kicked within RECHECK_SECONDS)
- [x] pytest: 41 tests incl. end-to-end with fake Discord + fake Velocity (`cd gateway && .venv/bin/python -m pytest`)
- [ ] Verify the Login Start layout against a real 26.3 client (assumed unchanged since 1.20.2: String name + UUID;
      the gateway fails closed with "unexpected login start layout" if it differs)
- [ ] Docker image build (no Docker on the dev PC; build on homelab)

## Phase 3: Server stack ✅ files written, not yet run (no Docker on dev PC)
- [x] docker-compose.yml: gateway (127.0.0.1:8765), velocity (itzg/mc-proxy), smp (itzg Paper 26.3),
      limbo (NanoLimbo v1.14.0 image), backup (itzg/mc-backup every 6h, 5-day prune)
- [x] Forwarding secret via compose secret `secrets/forwarding.secret` → Velocity file, Paper `CFG_FORWARDING_SECRET_FILE`, NanoLimbo `@file`
- [x] velocity.toml: offline, modern fwd, haproxy-protocol, try smp→limbo, failover on, announce-proxy-commands=false, kick-existing-players
- [x] Paper partial configs (smp/config/): velocity fwd, anti-xray mode 2 (overworld + nether ores), vanilla-parity unsupported-settings; spigot send-namespaced=false
- [x] Plugins via MODRINTH_PROJECTS: luckperms, chunky (both have 26.3 builds as of 2026-12-03)
- [x] ops.sh: init, perms (LuckPerms negations), pregen, players, backup, logs, console, wipe, push-client
- [x] nginx/mc.conf (8443, auth_request on /game/, gzip_static, WS /connect)
- [x] docs/DEPLOY.md runbook + troubleshooting map
- [ ] First real `docker compose up` on homelab
- [ ] Command audit as non-op; extend `ops.sh perms` node list as needed
- [ ] Chunky pre-generation

## Phase 4: Client
- [ ] Build webcraft @ 50c8314 on this PC (JDK 17 + 25)
- [x] Disable the update checker (gateway adds `&noupdate=1`)
- [x] Source cloned at `~/webcraft-build` @ 50c8314
- [x] JDKs/deps installed; 26.3 via Prism launched once; missing lwjgl-freetype 3.4.3 supplied
- [x] Fixed missing npm (nodejs/npm installed)
- [x] Fixed TeaVM annotations crash (`client/fix_teavm.py`)
- [x] **Client built** (2026-12-03): `~/webcraft-build/site`, 530 MB on disk (472 MB is lazily-loaded
      sounds/languages in objects/), engine 34.9 MB → 6.8–7.3 MB compressed (.br/.zst/.gz siblings shipped)
- [ ] Local smoke test: `python scripts/serve_minecraft_web.py --web site --port 8262` → http://127.0.0.1:8262
- [ ] Optional: WebGPU shaders need `naga` (build said "no WebGPU shaders"; WebGL2 is the default and works)
- [ ] Deploy `site/` to homelab `/var/www/mc/game/`

## Phase 4b: Client lockdown (plan: docs/CLIENT-LOCKDOWN-PLAN.md), IN PROGRESS
Owner decisions: client-side lockdown only (no anticheat); curated shader/resource packs only; mod system OFF
(real perf mods can't run in webcraft's translator; built-in optimisations are the "performance mods").
- [x] 1. build.sh restructure: pin reset (`WEBCRAFT_COMMIT`), apply_smp.py, post_stage.py
- [x] 2. Screen gate (Gui.webScreenFilter → SmpLock.filter) + SmpScreen (Reconnect/Options, auto-retry backoff)
- [x] 3. Mods off; profile/relays/LAN/skins off; integrated-server worker off; debug globals off
- [x] 4. smp-guard.js (URL params stripped, server frozen to own origin, LS purge, drop block, file-input killer),
      updater + upstream links removed, translator/Modrinth/updater files deleted from site
- [x] 5. Curated packs: SmpPacks.sync at boot (purge non-manifest, install from site/smp-packs), shader gating
- [x] 6a. Playwright suite part A (no server): **10/10 passing** (`client/test`, run per UPSTREAM.md)
- [x] 6b. CSP (nginx/smp-csp.conf, included in mc.conf; needs 'unsafe-eval' for TeaVM runtime)
- [x] 7. Gateway redirects to plain /game/; client/UPSTREAM.md
- [x] 6c. Part B with a real local stack (client/test/stack.py: discord stub → gateway → Velocity 4.3.2-SNAPSHOT
      → Paper 26.3 #273 + NanoLimbo 1.14.0): join with forced name, Pause→Disconnect (no auto-reconnect),
      Discord leave → kicked + can't rejoin, proxy down → auto-reconnect, Paper stop → limbo. **Full suite 15/15.**
      Confirmed for production: Velocity 4.3.2-SNAPSHOT + Paper 26.3 + NanoLimbo 1.14.0 all work with webcraft 26.3,
      and the gateway name rewrite works. Paper 26.3 enables the whitelist by default → keep ENABLE_WHITELIST=FALSE.
- [x] Owner manual check #1 (2026-12-03): loads into world; Pause→Disconnect correct. Feedback implemented:
      no op for owner; Options "Online..." → replaced by "Skins..."; curated packs; skins.
- [x] Curated packs from Modrinth CDN, sha1-pinned (client/packs.json): shaders Complementary Reimagined,
      MakeUp Ultra Fast, Miniature (Photon dropped: fails in webcraft); resource packs Fast Better Grass, Better
      Leaves, Default Dark Mode, Faithful 32x. Check with client/test/check_packs.py.
- [x] Skins: Options → Skins… (per-browser PNG library, Wear uploads to gateway /skin, everyone loads /skins/<uuid>)
- [x] Suite: 18/18 (incl. Modrinth download + tamper rejection, skin upload → client applies it)
- [x] Owner manual check #2 (2026-12-03): skin added + worn, shader pack and resource pack tested, all fine.
- [ ] PRODUCTION build: `client/build.sh` WITHOUT PACKS_DIR (uses client/packs.json); test builds use PACKS_DIR

## Phase 5: nginx + TLS
- [ ] certbot DNS-01 cert for `play.smp.cuzzilla.fun` (commands in DEPLOY.md)
- [ ] install nginx/mc.conf (written)
- [ ] Launch: smp.cuzzilla.fun Worker sends players to `https://play.smp.cuzzilla.fun:8443/` (replaces the mc. Redirect Rule; mc. is the owner's)

## Phase 6: Verification (see PLAN.md § Verification)
- [ ] All 9 checks pass
- [ ] Every friend has tested in their own browser (Chromium/Safari, no Firefox)

## Phase 7: smp.cuzzilla.fun teaser + public repo (session 2) ✅
- [x] Teaser media downloaded into gitignored teaser/private/ (Discord links expired 2026-12-04 ~03:00 +04)
- [x] Test stack deterministic (peaceful, player state reset per run)
- [x] docker-compose: SMP_VERSION variable, smp/plugins/ mount, persistent ./data/smp documented; MOTD smp.cuzzilla.fun
- [x] Public GitHub repo https://github.com/17122022117/smp.cuzzilla.fun (history rewritten to noreply, teaser README, topics)
- [x] Teaser Worker (teaser/): API + gated media + Doomsday-style page; 9/9 leak tests (`cd teaser && npm test`);
      visually checked desktop + phone (gate, sequence, act, hub, archive, egg, NOT-return card, overlay); OG image
      Schedule FROZEN in teaser/private/schedule.json (owner reveal 2026-12-03 15:00 +04, 17 random reveals 21:00 +04, Dec 6 → Feb 5)
- [x] **LIVE on https://smp.cuzzilla.fun** (2026-12-03). Verified live: only the owner reveal in /api/state, 27/27 media gated
      correctly, random /m/ guesses 404, CSP on. Redeploy: `cd teaser && npm run deploy` (wrangler logged in on this PC).
- [x] Renamed everything to smp.cuzzilla.fun (site, OG image, README, docs, MOTD, env/nginx templates, GitHub repo)
- [x] Owner approved the live site

## Phase 8: Branding (planned, see docs/BRANDING.md)
- [x] Login/auth page + error pages in the smp.cuzzilla.fun look (`brand/`, gateway tests/test_pages.py)
- [x] Client: title/favicon/loading splash, SmpScreen wordmark, GitHub link via pause → Server Links (smp-polish) +
  client/test/test_branding.py + test_polish GitHub-link test
- [x] Server polish brainstorm with owner (decisions: docs/DECISIONS.md § Server polish)
- [x] smp-polish plugin (`smp/polish/`, Java 25/Gradle, 13 JUnit tests incl. MiniMessage check of every line): chat prefix+flair+hover, /flair, /stats, milestones,
  daily title, day counter, `%smppolish_*%` placeholders, hides /tab + /papi. Verified in the browser client (screenshots).
- [x] TAB 6.2.1 + PlaceholderAPI 2.12.3 pinned in compose + test stack; TAB config in `smp/plugins/TAB/`; e2e `client/test/test_polish.py`
- [x] Generic achievement-style lines as defaults (owner); season start confirmed, set in the private file
- [ ] Optional later: inside-joke overrides in gitignored `smp/private/polish.yml`
- [ ] Homelab: `./ops.sh build-polish`, copy `smp/private/` over, restart smp, `./ops.sh perms`, command audit
- [ ] Launch switch: smp.cuzzilla.fun Worker → launch page pointing to play.smp.cuzzilla.fun:8443

## Blockers / notes
- Waiting on owner for Phase 1 items.
