# smp.cuzzilla.fun — month-long browser Minecraft SMP

**Name/brand: smp.cuzzilla.fun** — always the full name, NEVER bare "cuzzilla.fun" (the owner uses that domain for other
servers). The Discord server is NOT ours: it's a friend's existing server with its own name (shown on the login page via
`GUILD_NAME` in the homelab .env, kept out of git). Everything (client, auth/login, server, site) must feel
purpose-built for smp.cuzzilla.fun — see `docs/BRANDING.md`. Public repo: https://github.com/17122022117/smp.cuzzilla.fun (README = low-key teaser;
never list planned server features there). What the teaser countdown means is in `teaser/private/NOTES.md` only.

Read this first, then `docs/STATUS.md` (where we are) and `docs/DECISIONS.md` (why things are the way they are).
Where we are + what's open: `docs/STATUS.md` "NEXT SESSION". Done + live: batch 1 `docs/QOL-PLAN.md`, batch 2
`docs/QOL2-PLAN.md`, batch 3 `docs/QOL3-PLAN.md` (Season 0 museum server `museum/`, proximity voice), KitPvP arena
`docs/KITPVP-PLAN.md` (own server `kitpvp/`, `./ops.sh kitpvp-install`), launch automation
`docs/LAUNCH-PLAN.md` (user cron: `./ops.sh launch-plan|launch-status|launch-unschedule`), health watchdog
(`./ops.sh watchdog-show`) + outside heartbeat Worker (`heartbeat/`), backups + restore drill (DEPLOY.md § 7), stats page (/stats), bot slash commands.
Tests: `client/test` (QoL e2e `qol/`, `test_launch.py`, `test_watchdog.py`, `test_configs.py`), `gateway/tests`,
`bot/tests`, `smp/polish` (gradle check), `teaser` (npm test). Full regression ≈ 25 min:
`.venv/bin/python -m pytest -q qol test_polish.py test_configs.py test_client_qol.py test_server_flows.py`.
Client lockdown (done): `docs/CLIENT-LOCKDOWN-PLAN.md`, `client/UPSTREAM.md` (how our layer sits on upstream webcraft). Lockdown tests: `cd client/test && .venv/bin/python -m pytest -v`
(build with `PACKS_DIR=~/smp/client/test/packs client/build.sh` first).
The full original plan is in `docs/PLAN.md`.
Teaser site (live on https://smp.cuzzilla.fun, Cloudflare Worker): `teaser/` — see `teaser/README.md`. **Player list, reveal
schedule and media live only in gitignored `teaser/private/` (NOTES.md has every owner instruction). Never commit them,
never mention players/inside jokes in tracked files — the repo is public.**

## Goal
The friends ("the boys") are lazy. They open one link, click "Login with Discord" once, and the real
Minecraft Java 26.3 client loads in the browser and auto-joins the SMP. They install nothing, type no server IP and remember no password.
Whitelist = membership in the owner's Discord server. Runs on the owner's homelab.

## Hard constraints (do not re-litigate)
- **ISP blocks inbound 80/443.** Other ports CAN be forwarded (not CGNAT). The site runs on **8443**.
- **ISP is hostile to VPNs**, so no WireGuard/VPS tunnels and no Cloudflare Tunnel.
- **Cloudflare proxy is never in the game path.** `play.smp.cuzzilla.fun` is DNS-only (grey cloud). Only `smp.cuzzilla.fun`
  (teaser/launch Worker) is on Cloudflare, and it only links/redirects to `https://play.smp.cuzzilla.fun:8443/`.
- TLS = Let's Encrypt via **DNS-01** (certbot-dns-cloudflare), cert lives on the homelab.
- Server is **offline mode**, so identity is enforced by our gateway (forced username per Discord ID).
- **Paper** (not Fabric): weak homelab CPU, built-in anti-xray. Keep gameplay as vanilla as possible.
- Players must see **only vanilla commands** in tab-complete (no bukkit/paper/velocity/plugin commands).
- Everyone owns Java Edition. The whole site, client files included, must stay behind the Discord login.
  Never make the webcraft build publicly downloadable.
- Deployment: Docker Compose on the homelab. Host nginx does TLS.

## Architecture
```
browser ─(smp.cuzzilla.fun Worker → link/redirect)→ https://play.smp.cuzzilla.fun:8443  (host nginx, LE cert, direct)
   /            -> gateway (login page, Discord OAuth)
   /game/*      -> static webcraft build, protected by auth_request -> gateway /_auth
   /connect     -> gateway WS bridge ──PROXY v2/TCP──> velocity:25577 (docker net only)
                                                        ├─ smp    (Paper 26.3, modern forwarding)
                                                        ├─ limbo  (NanoLimbo, fallback/waiting room)
                                                        ├─ museum (Season 0, forced host season0.museum)
                                                        └─ kitpvp (arena, forced host kitpvp.arena)
```
- Client: https://github.com/chiikabu/webcraft, **pinned at `50c8314331a05b6f7ce1e79a11aff38137f4b0ec`**
  (v26.3.1, 2026-11-30). It is a young, single-author project, so do not bump it casually. It ships an
  update checker (`minecraft-web-updater.js`). It only shows a "new version" popup and never replaces files; the gateway's redirect adds `&noupdate=1` to disable it.
- The client auto-joins via `/game/?server=wss://play.smp.cuzzilla.fun:8443/connect` (quick-play).
  `wss://` with a port has been verified to work (see DECISIONS.md). Avoid `/socket/` in the WS path,
  because the client treats that as a vex relay.
- webcraft speaks raw Minecraft-over-WebSocket to our bridge. No vex relay is used.
- Gateway rewrites the Login Start packet: name = bound name, UUID = offline UUID. Usernames are generated
  from the Discord username (sanitised, collision suffix; names that only match after trimming symbols off the ends
  or padding, like "bob.", always get a suffix) and locked to the Discord ID.

## Layout (planned)
```
CLAUDE.md            this file
docs/STATUS.md       phase checklist, kept current
docs/DECISIONS.md    decision log with reasons
docs/SETUP.md        manual steps only the owner can do (Discord app, CF, router, SSH)
docs/PLAN.md         original approved plan
docs/DEPLOY.md       deploy runbook + troubleshooting map (start here when deploying)
docker-compose.yml   velocity, smp, limbo, gateway (+ optional cloudflare-ddns)
.env.example         secrets template (real .env is gitignored)
velocity/            velocity.toml, LuckPerms config
smp/config/          server.properties, paper-*.yml, spigot.yml
limbo/               NanoLimbo settings.yml + Dockerfile
gateway/             Python 3.12 aiohttp app + WS bridge + tests
nginx/mc.conf        host nginx site (listen 8443 ssl)
ops.sh               backup / wipe / admin helpers
```

## Gateway notes
- Package `gateway/smpgate/`: `mcproto.py` (framing, rewrite, PROXY v2), `bridge.py` (/connect),
  `app.py` (routes + revocation loop), `discord.py`, `db.py`, `names.py`, `sessions.py`, `config.py`, `cli.py`.
- Dev: `cd gateway && python3 -m venv .venv && .venv/bin/pip install -r requirements.txt -r requirements-dev.txt`,
  then `.venv/bin/python -m pytest`.
- webcraft connection quirk: the first connect to a URL speaks Eaglercraft ("Accept: MOTD" text or binary
  0x01 0x02 …). The bridge closes it and webcraft retries in raw mode (cached per page load).
- The gateway trusts `X-Real-IP`, so its port must only be published on 127.0.0.1 (nginx is the only client).

## Discord bot (`bot/`)
- `smpbot/`: `main.py` (discord.py client: presence, reveal loop, on_message → RCON), `events.py` (internal /event for
  smp-polish + chat outbox), `voice.py` (every line the bot says), `text.py`, `reveals.py`, `rcon.py`, `names.py`.
- Dev: `cd bot && python3 -m venv .venv && .venv/bin/pip install -r requirements.txt -r requirements-dev.txt && .venv/bin/python -m pytest`.
- Runs as uid 10001 like the gateway: it reads the gateway's WAL SQLite (needs the -shm file writable, opens read-only).
- Never put a player name in a transmission post or status; only /api/state (public) as the reveal source.

## Stack notes (non-obvious)
- Velocity listens on 25565 inside docker (itzg/mc-proxy default), gateway VELOCITY_PORT=25565.
- Velocity has no LuckPerms on purpose: announce-proxy-commands=false hides proxy commands, and smp-return denies
  players every `velocity.command.*` (so /server, /velocity are unknown to them; audit 2026-12-04).
- itzg syncs ./smp/config → /data (needs `COPY_CONFIG_DEST=/data`; the default /data/config silently nested our files so
  Paper never saw them, found 2026-12-04) only when the source is newer: after Paper rewrites its configs, edit data/smp/ directly.
- The webcraft engine is ~250 MB raw (classes263.wasm 140 MB + server worker 109 MB); serve precompressed .gz/.br.
- Limbo auto-return: our Velocity plugin `velocity-return/` (smp-return) pings the smp every 3 s while anyone is in the
  limbo; after 2 good pings it sends them back (staggered, 15 s retry). Titles "SIGNAL LOST" / "SIGNAL RESTORED".
  Build: `./ops.sh build-return` (homelab) or `cd velocity-return && JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew test jar`.
  Velocity 4.3 API needs Java 25. No commands registered. Also does "newest tab wins" (PreLoginEvent kicks the old
  session with the same name): Velocity's kick-existing-players is online-mode only.

## Client build
- Source checkout: `~/webcraft-build` (pinned commit, outside this repo). Log: `~/webcraft-build/build.log`.
- Game files come from **Prism Launcher** (owner's preference), not the official launcher:
  `~/.local/share/PrismLauncher` has the same `libraries/` + `assets/` layout; client jar is
  `libraries/com/mojang/minecraft/26.3/minecraft-26.3-client.jar` (sha1 matches webcraft's manifest).
- Quirk: webcraft's manifest wants plain `org/lwjgl/lwjgl-freetype/3.4.3/lwjgl-freetype-3.4.3.jar`, but Mojang's
  26.3 json ships `3.4.3-mojang-2.15.0`. fetch_libs.py adds the Maven Central 3.4.3 jar (sha1 d2b129…236).
  (An earlier copy was also placed in Prism's libraries dir; harmless, no longer used.)
- Deps installed: jdk17-openjdk, jdk25-openjdk, binaryen, python-pillow, python-brotli, nodejs, npm (TeaVM build needs npm).
- Build: **`client/build.sh`** (wraps build.py with the Prism paths, applies `client/fix_teavm.py`,
  republishes TeaVM when the fix is new, then `build.py all`). Log: `~/webcraft-build/build.log`.
- TeaVM bug we hit: `Field index must be >= 0` in `ClassIntrinsic.generateGetDeclaredAnnotations` during
  `:target_teavm_263:generateWasmGC`. Cause: the Class "annotations" struct field is only created when
  `Class.getDeclaredAnnotations` is marked used, but the `getDeclaredAnnotationsImpl` intrinsic was reachable
  anyway. `client/fix_teavm.py` (1) makes ClassMetadataRequirements honour the Impl too — NOT sufficient alone — and (2) makes the ClassIntrinsic return an empty Annotation[] when the field is absent.
  Root cause (found after a 2nd crash in `WasmGCReflectionIntrinsics.initReflectionMethods`): TeaVM's
  ClassMetadataRequirements keys flags off public methods (getDeclaredFields/Methods/Annotations), but
  webcraft's patched TClass reaches the `*Impl` natives via other paths (e.g. getDeclaredConstructors →
  getDeclaredMethodsImpl; the patch checks a nonexistent getDeclaredConstructorsImpl). Fix (3) derives the
  flags from reachable `Class.*Impl` natives. Gson reflection at startup (DetectedVersion) triggers this. build.py never re-applies
  patches to an already-built compiler (stamp `build/teavm/built.txt`), hence the separate republish.
- `stage_site.py` needs the official version JSON beside the jar, which Prism lacks. build.sh creates
  `~/webcraft-build/mc-official/` (versions/26.3/26.3.jar = hard link to Prism jar — NOT a symlink, stage_site resolves symlinks —, 26.3.json fetched from Mojang with sha1 check,
  assets/ a real dir with indexes+objects symlinked to Prism — stage_site resolves assets/ and takes libraries/ from its parent) and builds from that. `libraries/` is a REAL dir filled by `client/fetch_libs.py`
  from the official JSON (Linux rules, sha1-verified from libraries.minecraft.net) + Maven lwjgl-freetype 3.4.3,
  because the shader bake loads every official library incl. natives and Prism swaps some (e.g. jtracy natives).
- `wgsl-translator` (Rust, WebGPU *shader pack* translator) is skipped: needs `rustup target add wasm32-unknown-unknown`
  and rustup isn't installed. Not needed unless we want shader packs.
  Then `./ops.sh push-client <site> <user@homelab>`.

## Skins & packs (client)
- Skins: overlay SmpSkins/SmpSkinScreen (Options → Skins…, replaces "Online…" via OptionsScreen.webOnlineButtonOverride);
  gateway smpgate/skins.py stores PNGs next to the DB (/data/skins/<discord id>.png); clients load /skins/<offline uuid>.png
  (WebRemoteSkins hooks). Moderation: `./ops.sh players skin-reset <who>`.
- Packs: client/packs.json pins Modrinth files (sha1); SmpPacks downloads from cdn.modrinth.com (the only external
  origin in the CSP). Don't self-host zips unless the licence allows redistribution.
- port263 (Mojang) classes can't reference webcraft classes (compiled first) → use static hook fields set at boot.
- Debugging the client in the owner's real setup: Playwright `launch_persistent_context` with `/usr/bin/chromium` on a
  COPY of the needed profile files (Local State, Default/{Preferences,Cookies,Local Storage}, the play.smp IndexedDB)
  in the scratchpad, against the live site; delete the copy afterwards. `ctx.add_init_script` can hook WebGL calls.
  Test options presets need `version:5023` + `graphicsPreset:"custom"` + localStorage `minecraft_web:defaults=3`,
  or the client re-applies its defaults. Probe globals (`__minecraftChurn` etc.) are stripped by the lockdown.

## Homelab
- Specifics (SSH alias `homelab`, LAN address, user, other services on the box) are in **gitignored `docs/HOMELAB.local.md`**:
  this repo is public, so never write them into tracked files. Claude has no sudo except `nginx -t`, the reload and `sudo -n /usr/local/sbin/smp-nginx-sync`
  (copies the repo's nginx/mc.conf + smp-csp.conf live, rolls back on a failed test); other root steps go into `deploy/homelab-root.sh`.
- World + backups on the big SSD (`/mnt/smp.cuzzilla.fun/{data,backups}` via SMP_DATA_DIR/SMP_BACKUP_DIR); `/` is small.
- Phase: `./ops.sh phase test` (creative testworld, live now) / `./ops.sh phase season` (survival `world`).
- Domain: cuzzilla.fun zone on Cloudflare DNS, but the project only uses `smp.cuzzilla.fun` + `*.smp.cuzzilla.fun`. Apex `cuzzilla.fun`, `www` and `mc.` are the owner's EXISTING DDNS/other-server
  records: never touch them. `smp.cuzzilla.fun` = teaser Worker now, friends' entry link at launch (replaces the planned
  mc. redirect). Game: `play.smp.cuzzilla.fun:8443` (grey cloud).
  Home IP: dynamic; the owner's own script on the homelab keeps the DNS record current (nothing to do here).

## Conventions
- Never commit secrets (`.env`, tokens, forwarding secret). Keep `.env.example` in sync.
- Update `docs/STATUS.md` whenever a step is completed or blocked. Add to `docs/DECISIONS.md` when a
  choice is made.
- Commit (and push) at every checkpoint, and keep CLAUDE.md + docs/STATUS.md current, in case a session is cut off.
- Repo is PUBLIC: commits use the GitHub noreply email (repo-local git config); no secrets, no private teaser data.
  Leak scan before every push: `cp tools/pre-push-leak-scan.sh .git/hooks/pre-push` (once per clone); it checks new
  commits against the gitignored `docs/leak-patterns.local.md`. Teaser dates live in gitignored `teaser/private/timeline.json`.
- Plugins will be added over time (owner's friends will ask). `./data/smp` is the persistent server dir; custom jars
  go in `smp/plugins/`, Modrinth ones in `MODRINTH_PROJECTS`; every plugin's commands get hidden via `ops.sh perms`
  (commands declared without a permission: smp-polish `hide-commands`). See smp/plugins/README.md.
- smp-polish (`smp/polish/`, our Paper plugin: chat/flair/stats/milestones). Build: `cd smp/polish && JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew test jar`
  (homelab: `./ops.sh build-polish`). Inside jokes + season start ONLY in gitignored `smp/private/polish.yml`.
  e2e: `client/test/test_polish.py` (uses a test-only private config from stack.py, never the real one).
  QoL e2e: `cd client/test && .venv/bin/python -m pytest -q qol` (harness: `qol_fixtures.py`; venv: requirements.txt).
  Player-facing QoL text goes through `Messenger` (config.yml `messages:`, brand colour tags only) and one-time hints
  through `Hints`; time through `plugin.clock()` (tests jump it). Test hooks (`TestHooks`) need SMP_POLISH_TEST=1.
- Every player-facing feature gets a light discovery path (owner rule, DECISIONS.md § Season QoL): one-time hint per
  player in the brand voice + first-join welcome + /help (`smp/config/help.yml`). Never in their face, never repeated.
- Game version is a variable (`SMP_VERSION`): by launch we may be past 26.3 (Paper + webcraft + Velocity all update).
