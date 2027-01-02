# smp.cuzzilla.fun — month-long browser Minecraft SMP

**Name/brand: smp.cuzzilla.fun** — always the full name, NEVER bare "cuzzilla.fun" (the owner uses that domain for other
servers). The Discord server is NOT ours: it's a friend's existing server with its own name (shown on the login page via
`GUILD_NAME` in the homelab .env, kept out of git). Everything (client, auth/login, server, site) must feel
purpose-built for smp.cuzzilla.fun — see `docs/BRANDING.md`. Public repo: https://github.com/17122022117/smp.cuzzilla.fun (README = low-key teaser;
never list planned server features there). What the teaser countdown means is in `teaser/private/NOTES.md` only.

Read this first, then `docs/STATUS.md` (where we are, short) and `docs/DECISIONS.md` (why things are the way they are);
`docs/HISTORY.md` has the dated session history, on demand.
Where we are + what's open: `docs/STATUS.md` "NEXT SESSION". 1.8 combat (LIVE everywhere): `docs/COMBAT-PLAN.md` (smp-polish `Combat`, config `legacy-combat`). Done + live: batch 1 `docs/QOL-PLAN.md`, batch 2
`docs/QOL2-PLAN.md`, batch 3 `docs/QOL3-PLAN.md` (Season 0 museum server `museum/`, proximity voice), KitPvP arena
`docs/KITPVP-PLAN.md` (own server `kitpvp/`, `./ops.sh kitpvp-install`), launch automation
`docs/LAUNCH-PLAN.md` (user cron: `./ops.sh launch-plan|launch-status|launch-unschedule`), health watchdog
(`./ops.sh watchdog-show`) + outside heartbeat Worker (`heartbeat/`), backups + restore drill (DEPLOY.md § 7), stats page (/stats), bot slash commands.
Tests: `client/test` (QoL e2e `qol/`, `test_launch.py`, `test_watchdog.py`, `test_configs.py`), `gateway/tests`,
`bot/tests`, `smp/polish` (gradle check), `teaser` (npm test). Every suite: **`tools/test-all.sh`** (fast, ~1 min) / `tools/test-all.sh --slow` (+ real-server e2e; about 7 h for a full release gate on 2026-12-30, so run the touched files first).
Client lockdown (done): `docs/CLIENT-LOCKDOWN-PLAN.md`, `client/UPSTREAM.md` (how our layer sits on upstream webcraft). Lockdown tests: `cd client/test && .venv/bin/python -m pytest -v`
(build with `PACKS_DIR=$PWD/client/test/packs client/build.sh` first, from the repo root).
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
   /connect     -> gateway WS bridge ──PROXY v2/TCP──> velocity:25565 (docker net only)
                                                        ├─ smp    (Paper 26.3, modern forwarding)
                                                        ├─ limbo  (NanoLimbo, fallback/waiting room)
                                                        ├─ museum (Season 0, forced host season0.museum)
                                                        ├─ kitpvp (arena, forced host kitpvp.arena)
                                                        ├─ fps    (gun deathmatch)
                                                        ├─ race   (races, time trials, drifting: race/README.md)
                                                        ├─ plots  (everyone's creative plot, asleep until wanted: plots/README.md)
                                                        └─ brawl  (four-player Brawl, asleep until wanted: brawl/README.md)
```
- Client: https://github.com/chiikabu/webcraft, **pinned at `7852f0e72294c99cf772c73f90d1de1174e4d26f`**
  (2026-12-15 upstream; moved from c892cb0 on 2026-12-21 by the owner after the trial: ~16 % less memory, all 429 browser tests pass; see client/UPSTREAM.md). It is a young, single-author project, so do not bump it casually. It ships an
  update checker (`minecraft-web-updater.js`). It only shows a "new version" popup and never replaces files; the gateway's redirect adds `&noupdate=1` to disable it.
- The client auto-joins via `/game/?server=wss://play.smp.cuzzilla.fun:8443/connect` (quick-play).
  `wss://` with a port has been verified to work (see DECISIONS.md). Avoid `/socket/` in the WS path,
  because the client treats that as a vex relay.
- webcraft speaks raw Minecraft-over-WebSocket to our bridge. No vex relay is used.
- Gateway rewrites the Login Start packet: name = bound name, UUID = offline UUID. Usernames are generated
  from the Discord username (sanitised, collision suffix; names that only match after trimming symbols off the ends
  or padding, like "bob.", always get a suffix) and locked to the Discord ID.

## Layout
```
CLAUDE.md            this file (+ gitignored CLAUDE.local.md: machine/ops specifics)
docs/                STATUS (where we are), DECISIONS (why), DEPLOY (runbook), SETUP (owner-only steps), PLAN, *-PLAN
docker-compose.yml   velocity, smp, limbo, museum, kitpvp, fps, race, plots, brawl, gateway, bot, backup
.env.example         every setting + secret name (the real .env is gitignored)
velocity/            velocity.toml            velocity-return/  our Velocity plugin (limbo return, newest tab wins)
smp/                 config/ (Paper yml, help.yml), plugins/, polish/ (our Paper plugin smp-polish)
museum/, kitpvp/     Season 0 and the arena (config + install helpers)
brawl/               the Brawl server (config, README; sleeps with plots/run.sh)
fps/, race/          gun deathmatch; racing + drifting (race/tracks/*.yml); these two, kitpvp, plots and brawl may live on a second computer (race/SECOND-COMPUTER.md)
cars/                vehicle physics + netcode, shared by the server plugin and the client (docs/CARS-PLAN.md)
plots/               the plot server: run.sh (sleeps until the gateway rings bell.py), config, README
limbo/               NanoLimbo settings.yml + Dockerfile (jar pinned by sha256)
gateway/             Python aiohttp: login, WS bridge, voice relay, skins, stats, self-backup + tests
bot/                 Discord bot (chat bridge, transmissions, slash commands) + tests
client/              our layer on webcraft (overlay, guard, voice, packs) + test/ (e2e, lockdown, configs, watchdog)
teaser/              smp.cuzzilla.fun Worker (private/ is gitignored)   heartbeat/  outside probe Worker
tools/               launch.py, watchdog.py, versions.py, world tools   deploy/  root-only homelab steps
nginx/               mc.conf + smp-csp.conf (host nginx, 8443)          ops.sh   every operator command
brand/               login + error pages (the gateway serves them)      .github/ CI (gradle check + the fast suites)
```

## Gateway notes
- Package `gateway/smpgate/`: `mcproto.py` (framing, rewrite, PROXY v2), `bridge.py` (/connect),
  `app.py` (routes + revocation loop), `discord.py`, `db.py`, `names.py`, `sessions.py`, `config.py`, `cli.py`,
  `voice.py` (relay), `skins.py`, `stats.py`, `gallery.py` (screenshot gallery), `plots.py` (/plots/: waiting page, wakes the plot server), `schematics.py` + `nbt.py`, `browse*.py` (Browse skins/schematics, docs/BROWSE-PLAN.md), `builds.py` (builds saved on the plot server, docs/PLOTWORLD-PLAN.md),
  `uploads.py` (upload worker + per-player hold), `inputs.py` (input badges: POST /input), `backup.py`.
- Dev: `cd gateway && python3 -m venv .venv && .venv/bin/pip install -r requirements.txt -r requirements-dev.txt`,
  then `.venv/bin/python -m pytest`.
- webcraft connection quirk: the first connect to a URL speaks Eaglercraft ("Accept: MOTD" text or binary
  0x01 0x02 …). The bridge closes it and webcraft retries in raw mode (cached per page load).
- The gateway trusts `X-Real-IP`, so its port must only be published on 127.0.0.1 (nginx is the only client).

## Discord bot (`bot/`)
- `smpbot/`: `main.py` (discord.py client: presence, reveal loop, on_message → RCON), `events.py` (internal /event for
  smp-polish + chat outbox), `hub.py` (the hidden channels on a second Discord server, where our bot is NOT a member; DECISIONS.md), `voice.py` (every line the bot says), `text.py`, `reveals.py`, `rcon.py`, `names.py`, `commands.py` (slash commands), `config.py`.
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
  A crash (kill -9: Velocity's own "internal server connection error") and a freeze (3 unanswered pings while players
  are on the smp, ~10 s) also end in the limbo, never on a disconnect screen.
  Build: `./ops.sh build-return` (homelab) or `cd velocity-return && JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew test jar`.
  Velocity 4.3 API needs Java 25. No commands registered. Also does "newest tab wins" (PreLoginEvent kicks the old
  session with the same name): Velocity's kick-existing-players is online-mode only.

## Work folder (local machine)
- Everything local sits in ONE work folder (the main checkout's parent; exact path in CLAUDE.local.md): the main
  checkout `smp/`, its `smp-*` git worktrees, `webcraft-build*` / `webcraft-next` / `webcraft-upstream-ab` (webcraft
  clones), `webcraft-sites/` (test/trial client builds) and `misc/`. Scripts find the siblings with `tools/workdir.sh`
  (python: `client/test/workdir.py`; override `SMP_WORKDIR`), never `$HOME`. New worktrees and clones go in the work
  folder too, not in `~`. Moved out of `~` on 2026-12-24 (`git worktree repair` + venv shebangs fixed).
  `~/smp` in docs/ops commands run over `ssh homelab` is the HOMELAB checkout, unrelated.

## Client build
- Overlay classes (client/overlay/…/web/smp/): SmpLock (lockdown + frame hooks), SmpHud/SmpMinimap/SmpWorldMap/SmpMapScreen/
  SmpWaypoints/SmpLookAt/SmpFood (HUD), SmpTooltips/SmpSchematics, SmpCombat, SmpTouch/SmpGamepad/SmpPadMenu, SmpVoice*,
  SmpSkins*, SmpSkinView, SmpBrowse*/SmpSkinShelf/SmpSchemDetail (Browse), SmpFullscreen (key label, Ctrl tip, install), SmpGallery*, SmpPacks, SmpClouds,
  SmpCar* (cars), SmpGun*/SmpOptic/SmpLens/SmpThermal (guns), SmpCard*/SmpLinks/SmpPictures (picture menus), SmpDriftHud/SmpHype, SmpFriends*, SmpActivity/SmpLive* (what friends are doing), SmpReel (lucky block),
  SmpTv* (TVs, off). Page scripts: client/smp-*.js (inlined into /game/ without comments).
- `client/build.sh` builds the pinned webcraft (our layer and TeaVM fixes: `client/UPSTREAM.md`, `client/fix_teavm.py`),
  then `./ops.sh push-client <site> <user@homelab>`. Build-machine paths, quirks and logs: **CLAUDE.local.md** (gitignored).

## Skins & packs (client)
- Skins: overlay SmpSkins/SmpSkinScreen (Options → SMP Settings… → Skins…, the hub replaces "Online…" via OptionsScreen.webOnlineButtonOverride);
  gateway smpgate/skins.py stores PNGs next to the DB (/data/skins/<discord id>.png); clients load /skins/<offline uuid>.png
  (WebRemoteSkins hooks). Moderation: `./ops.sh players skin-reset <who>`.
- Packs: client/packs.json pins Modrinth files (sha1); SmpPacks downloads from cdn.modrinth.com (the only external
  origin in the CSP). Don't self-host zips unless the licence allows redistribution.
- port263 (Mojang) classes can't reference webcraft classes (compiled first) → use static hook fields set at boot.
- Debugging the client in a real browser: see CLAUDE.local.md.

## Homelab
- Specifics (SSH alias, addresses, disks, sudo rules, other services, DNS records that aren't ours) are in gitignored
  **`docs/HOMELAB.local.md`** and **`CLAUDE.local.md`**: this repo is public, never write them into tracked files.
- Phase: `./ops.sh phase test` (creative testworld) / `./ops.sh phase season` (survival `world`).
- The project only uses `smp.cuzzilla.fun` + `*.smp.cuzzilla.fun`: never touch other cuzzilla.fun records.

## Conventions
- Never commit secrets (`.env`, tokens, forwarding secret). Keep `.env.example` in sync.
- Keep `docs/STATUS.md` short and current (overwrite it; next session, owner to-do, live table, launch checklist) and add a
  dated entry on top of `docs/HISTORY.md` whenever a step is completed or blocked. Add to `docs/DECISIONS.md` when a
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
  A hint that can wait goes into config `hints.later` / `hints.tips` (they take turns); more than one line = a card (`HowTo`).
- **No quality shortcuts (owner rule, 2026-12-20):** if a shortcut could make a feature feel worse or behave unpredictably,
  don't take it; build it fully, the way it was meant to be (ports: the original's whole behaviour, not an approximation).
- Bases (`Bases`, `BaseRaids`, `BaseBorder`, `BaseMenu`, `BaseAlarm`, core `BaseBook`): new features hook in through `Bases.listen(Events)`/`baseAt`/`allowed`;
  item moves only through `BaseBook.change` (journal + stamp), never by hand. DECISIONS.md § Bases.
- Gun changes: look at every gun from every angle, in first person and as a world model, and check every pair of actions.
- Every player-facing feature gets a light discovery path (owner rule, DECISIONS.md § Season QoL): one-time hint per
  player in the brand voice + /help (`smp/config/help.yml`, Features). The first-join welcome stays short (3-4 items) and
  points to /help features (owner 2026-12-13). Never in their face, never repeated.
- **The game explains itself (owner, 2026-12-27):** assume a player reads nothing beforehand. Every feature says what it does and what to do
  next at the moment it's needed: item tooltip, menu line, small first-use card, a refusal that says why. /help alone doesn't count.
- Game version is a variable (`SMP_VERSION`): by launch we may be past 26.3 (Paper + webcraft + Velocity all update).
