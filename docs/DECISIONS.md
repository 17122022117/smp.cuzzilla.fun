# Decisions

## Client: webcraft (first pinned @ 50c8314; now 7852f0e since 2026-12-21, see CLAUDE.md + client/UPSTREAM.md)
- The only project running the **real** Java client (26.3) in a browser: WasmGC + WebGPU/WebGL2.
  Eaglercraft is stuck on 1.8/1.12. PrismarineJS-based clients are reimplementations with worse parity.
- Risk: the repo was created 2026-11-18, has ~25 stars, one author and is AI-assisted. Mitigation: pin the commit,
  disable the auto-updater, test everyone's browser before day 1.
- Chromium and Safari only. **No Firefox.**
- Source checks that informed the design:
  - `?server=` param → quick-play auto-join (`wasm-gc/minecraft-web-shell.js` ~l.110, `WebMain.java` ~l.357).
  - `wss://` URLs **with a port** work end to end. The shell regex allows `:port`. The ServerAddress patch keeps
    ws/wss URIs whole (no host:port split). ServerNameResolver skips DNS for them.
    `WebSocketChannel.uriFor` passes any `://` string unchanged to `new WebSocket()`.
    The old Eaglercraft "must be 443" experience came from hosting/proxy setups, not from the protocol.
  - `EaglerWsSession` falls back to raw TCP-over-WebSocket, so a plain WS↔TCP bridge works. No vex relay.
  - Built-in Sodium-style optimisations are on by default. No Sodium jar (it would run through the
    in-browser JVM translator, likely slower).
- Legal: the build contains Mojang code. Everyone owns Java Edition, and the site stays behind the Discord login.

## Auth: web login + gateway, not limbo auth
- Discord OAuth on the website before the game loads; the session cookie is sent on the same-origin WS upgrade.
- Gateway enforces the username by rewriting Login Start, so spoofing a friend's name is impossible.
- Limbo is kept only as a waiting room/fallback when the SMP restarts.
- Usernames: generated automatically from the Discord username (owner's choice), locked per Discord ID.

## Server: Paper, not Fabric
- The homelab CPU is weak. Paper has async chunk loading, cheaper ticking and built-in anti-xray (owner wants it).
- Vanilla parity restored via Paper `unsupported-settings` (duping, headless pistons, block-break exploits).
- Paper has 26.3 builds (checked against the fill.papermc.io API on 2026-12-03).

## Networking: port 8443 + Cloudflare redirect
- The ISP blocks inbound 80/443 but allows other forwarded ports.
- The ISP is hostile to VPNs, so the WireGuard/VPS relay was rejected as unreliable.
- `play.smp.cuzzilla.fun:8443` is direct (grey cloud). (Superseded 2026-12-03: the entry link is the `smp.cuzzilla.fun` Worker, not an `mc.` Redirect Rule.)
- Let's Encrypt via DNS-01, so blocked 80/443 don't matter. The cert is on the homelab, not Cloudflare.
- Known limit: friends on networks that block outbound 8443 (school/work) can't connect.

## Commands: vanilla-only autocomplete
- Velocity `announce-proxy-commands=false` + smp-return denying players every `velocity.command.*` (Velocity runs no
  LuckPerms).
- Paper `spigot.yml commands.send-namespaced: false` + LuckPerms negating `bukkit.command.*`
  (except help) and `paper.command.*`.
- SkinsRestorer is off by default, since `/skin` would be a non-vanilla command.

## Deployment: Docker Compose
- itzg/mc-proxy (Velocity), itzg/minecraft-server (Paper), NanoLimbo on temurin, gateway image.
- Host nginx (already installed) handles TLS on 8443.

## Client lockdown (2026-12-03)
- The client must be SMP-only: no title screen, singleplayer, server list, mods, imports. Settings + curated packs only.
- Enforcement is client-side only (owner's call). Accepted limit: devtools / self-built clients can bypass;
  storage injections are purged at boot. Anti-xray remains the server-side safety net.
- Mod system OFF entirely. Real Fabric perf mods can't run (the translator only hooks ~54 events); webcraft's
  built-in optimisations (sodiumChunks, culling, fastGui, …) are the performance layer and can't be toggled
  (URL params are stripped).
- Shader and resource packs: curated by the owner, shipped with the site, and anything else is purged at boot.
- Maintainability: overlay files + anchor-based edit scripts on top of a pinned upstream commit; anchors fail
  loudly when upstream changes.

## Client follow-ups after owner testing (2026-12-03)
- Owner plays without op, same privileges as everyone; moderation only via server console over SSH.
- Options → "Online..." button removed (server listing toggle is pointless without a server list).
- Curated packs are downloaded by each browser **from Modrinth's CDN**, pinned by hash (client/packs.json).
  Reason: self-hosting zips is redistribution, which Complementary ("not allowed ... direct file upload") and the
  All-Rights-Reserved packs forbid; downloading from Modrinth is normal use. CSP allows only cdn.modrinth.com extra.
  Picks: shaders Complementary Reimagined, MakeUp Ultra Fast, Miniature, Photon; resource packs Fast Better Grass,
  Better Leaves, Default Dark Mode, Faithful 32x. Advantage packs (fullbright, glowing ores) deliberately excluded.
- Skins: in-client "Skins" screen (Options) with a per-browser list of PNGs; the chosen skin is uploaded to the
  gateway (validated PNG, bound to the player's Discord-bound name) and every client fetches others' skins from
  our own /skins endpoint. No Mojang signing, no SkinsRestorer, no in-game command. Requires one controlled
  exception to the file-input ban (PNG-only skin picker).
- Pack compatibility checked in webcraft's shader engine (2026-12-03): Complementary Reimagined r5.10, MakeUp
  Ultra Fast 9.6b, Miniature 2.19 load with 0 errors. **Photon v1.4 removed**: GLSL ES compile errors (uint/int
  arithmetic in composite19/final) + undecodable custom textures in webcraft's WebGL2 translator. Re-test on webcraft
  updates. All 4 resource packs download + verify fine.

## Branding + teaser (2026-12-03, session 2)
- Project name = **smp.cuzzilla.fun** (renamed from bare "cuzzilla.fun" the same day: the owner's other servers use the
  bare domain). Repo, site, client, server: all "smp.cuzzilla.fun". (Correction 2026-12-03: the Discord server is a
  friend's existing server with its own name, not smp.cuzzilla.fun; its name is `GUILD_NAME` in the homelab .env.) Game host `play.smp.cuzzilla.fun:8443`.
  Every surface gets branded (docs/BRANDING.md).
- Teaser site runs as a **Cloudflare Worker** on **smp.cuzzilla.fun** (apex/www/mc. are the owner's DDNS for other
  servers, so they're off limits). It is also the friends' entry link at launch, replacing the planned mc. Redirect Rule. Free, port 443 (the homelab can't serve 443),
  live before the homelab exists. Not the game path, so the "no Cloudflare proxy in the game path" rule still holds.
- Teaser reveals must be unleakable: the schedule and the player data are compiled into the Worker (server-side only),
  `/api/state` returns only entries whose reveal time has passed (Cloudflare's clock), media sits under random names
  and the Worker returns 404 for unrevealed media. The public repo contains only the mechanism, never the data
  (`teaser/private/` is gitignored). Rejected GitHub Pages: static hosting can't hide future reveals.
- Earlier reveals stay viewable in an archive row (people who miss a week can catch up).
- Teaser media is self-hosted (downloaded once) because the original links (Discord CDN especially) expire.
- Repo goes public as github.com/17122022117/cuzzilla.fun (renamed to **smp.cuzzilla.fun** the same day); history rewritten to the GitHub noreply email first.
- Plugins: "vanilla" stays the spirit, but plugins will be added on request (first: a TAB plugin). `./data/smp` is the
  persistent bind mount (world + plugins + configs survive updates); `smp/plugins/` holds custom jars; the version is
  `SMP_VERSION` because launch may happen on a newer release than 26.3.
- Test stack: peaceful + fresh player state per run (a dead test player broke a screen-flow test).

## Server polish (2026-12-03, session 3 brainstorm with the owner)
- **Tab list = "cinematic"**: TAB (NEZNAMY, Modrinth, pinned) shows a wordmark header plus a brand line, each row shows
  `name ☠ deaths ⏱ playtime ping`, and the footer reads `DAY n / <length> · online · your ping`. The day counts real days from the
  season start, which lives in the private config.
- **Stats**: deaths and playtime appear in the tab list, as deaths under name tags (TAB belowname), and through `/stats [player]`.
  Source is the vanilla statistics (DEATHS, PLAY_ONE_MINUTE), so nothing new is tracked.
- **Chat = branded prefix + flair + hover card**: `[SMP] ✦flair✦ name » msg`. Hovering the name shows the flair, deaths,
  playtime and first-join day.
- **Flair is player-chosen** with `/flair <text>` / `/flair clear`: length-limited, plain text only (no formatting codes),
  rate-limited, with a private blocklist. Moderation is console-only (`smppolish flair clear <player>` over SSH).
- **Inside jokes = milestone broadcasts only** (owner picked): death-count steps, playtime steps, season firsts (first
  death, Nether, End, diamonds, dragon) and a daily title at 21:00 in daily.zone (most deaths, most playtime that day).
  The owner writes the lines; they live in the private config. No custom join/leave or death lines, no rotating MOTD.
- **Implementation**: TAB for the tab list and belowname. Our own small Paper plugin **smp-polish** (`smp/polish/`, Java,
  Gradle) does chat, /flair, /stats, milestones and the day counter, and exposes `%smppolish_*%` placeholders to TAB via
  PlaceholderAPI. Rejected off-the-shelf chat plugins: each adds a dozen commands to hide, and none does the
  milestones or flair rules we want. The public repo holds the code plus neutral default lines; real jokes and the season start
  go in gitignored `smp/private/`.
- Players get exactly two new commands, `/flair` and `/stats`. TAB's and PlaceholderAPI's commands are hidden via `ops.sh perms`.
- Announcement lines (owner, 2026-12-03): generic achievement-style lines for now, as the public defaults in smp-polish's
  bundled config.yml (one per death/playtime step, season firsts, daily title). Inside jokes may override them later in
  `smp/private/polish.yml`. The config is always read from the jar, so new defaults ship with a new jar; the private file
  is the only override. The owner confirmed the season start (private file only).

## Limbo auto-return (2026-12-04, owner)
- Own Velocity plugin `smp-return` (no third-party jar, brand voice): players in the limbo go back to the smp by
  themselves when it answers 2 pings in a row; "▚ SIGNAL LOST ▚" title on arrival in the limbo, "reconnecting..." action
  bar while waiting, "▚ SIGNAL RESTORED ▚" on return. Verified in the e2e stack (test_server_flows: Paper stop → limbo →
  Paper start → back on the smp without a page refresh, ~25 s incl. Paper boot).

## Discord bot (2026-12-04, owner)
- Branding first: the bot is part of smp.cuzzilla.fun. `bot/` (discord.py) is the only live Discord connection; the
  gateway keeps using the same token for REST membership checks only.
- Online with a rotating teasing custom status (`T-<days>` from the public /api/state target, "receiving
  transmissions", "signal test in progress" in the test phase). Never says what the countdown is for.
- Transmission posts in the bot channel (#general): cryptic, NO player name (redacted bar of fixed length), no
  mention; the site does the reveal. Source = public /api/state, so no private teaser data on the homelab. First run
  seeds silently; after downtime only the newest is posted.
- Chat bridge both ways, plain bot messages (no webhooks), live in the test phase too. Game → Discord: smp-polish
  POSTs to bot:8090/event (shared secret); batched, markdown escaped, allowed_mentions none. Discord → game: bot →
  RCON `smppolish discord "<name>" <msg>` → `discord.chat-line` with unparsed values; the name is the author's bound
  MC name (gateway DB), else their Discord display name.
- Day recap at the 21:00 daily title (season only): `DAY n / <length>` + the daily title lines.
- Not wanted: join/leave/death/advancement posts, signal lost/restored. (/online was here too; superseded by the slash
  commands below, owner 2026-12-05.)
- Channel ID lives only in the homelab .env (DISCORD_BRIDGE_CHANNEL_ID): friend's server, public repo.

### A second Discord server (2027-01-02, owner)
- The smp stays in the friends' server and also gets hidden channels on the owner's bigger community server: room for more, less chat spam at the
  friends'. Only people who are in the friends' server may see them, and nobody else there may even see our bot.
- So our bot is **not a member there**: a member can always be found (mentions, commands, member search). It posts through one webhook per hidden
  channel. That server's own bot does the rest and asks ours on 127.0.0.1 (`bot/smpbot/hub.py`, `HUB_SECRET`): `GET /hub/members` = who may have the
  access role (`GUILD_ID` by the gateway's rule), `POST /hub/chat` = a line for the game. An answer that isn't a whole list changes nobody's access.
- Consequence: no slash commands there. They stay in the friends' server.
- The server's admins can always see the channels; Discord offers no way around that.
- Discord sends every member the **names, topics and role list** of channels they can't open, and client plugins show them (messages are never sent).
  So the category, the channels and the role have neutral names there that don't mention the smp (owner 2027-01-02). Keep it so for new ones.
- The login doesn't change: `GUILD_ID` (the friends' server) stays the whitelist. Being on the second server lets nobody in.
- Where posts go: big news (transmissions, launch, day recap, a pod coming down) in both, with the ping only in the friends' server. Game chat and small
  posts (lucky blocks, records, how a drop ended, gallery) go to the second server alone with `DISCORD_HOME_CHAT=0`. With 1, chat is in both and the
  gallery stays at the friends'.
- The webhook URLs and the secret are only in the homelab .env (`HUB_*`, all four or none).

## Pre-season test phase (2026-12-03, owner)
- Until the season, the server is a flat creative test plot (`testworld`) so friends can check the browser client works
  without getting an SMP experience early. Separate world from the season's `world`. `./ops.sh phase test|season`.
- smp-polish announces nothing before the season start (no milestones, firsts or daily title in the test world).
- The teaser advertises it ("SIGNAL TEST") without mentioning dates or what the countdown means.
- Test plot lockdown (owner, 2026-12-04): redstone allowed but throttled; no mobs at all; explosives/crystals/anchors,
  command/structure blocks, xp bottles, thrown eggs banned; per-chunk entity caps; creative-menu items rebuilt with
  vanilla cosmetic data only. Implemented as `TestGuard` in smp-polish, active ONLY in the worlds under
  `test-guard.worlds` (testworld), plus `smp/config/testworld/paper-world.yml` (Alternate Current, armor stands don't
  tick, lower collision/fluid limits). The season world gets neither. Verified on a local Paper 26.3: mobs/TNT/crystals
  /displays blocked, armor stands/minecarts/boats capped at 8 and items at 64 per chunk, a 128-piston observer-clock
  machine (4315 points/s) frozen within a second, MSPT back to 0.3. Minecarts/boats only fire VehicleCreateEvent.
- Test plot join / world-change sweep (2026-12-23, owner: an armored elytra came back as a plain chestplate after a
  relog): it removes banned items and cuts over-full stacks to the item's own maximum, nothing else. It used to rebuild
  every item with the creative-menu clean-up, which wiped our own items' data (armored elytra, guns + attachments, hang
  glider, radios, benches, mailboxes, lucky blocks, elevators, loaders, shulker/bundle contents). That inventory is the
  server's own data: creative-menu items were cleaned when they were taken, and off the plot a non-op has no creative.
  The creative clean-up itself is unchanged (made-up items still lose their data; recently held own items keep theirs).
- **Test plot = everything testable (owner 2026-12-22: "the 'test plot' is a TEST plot, that is its purpose, anything you
  ask me to test should be testable there").** Supersedes "no SMP experience early" for the plot's features:
  - smp-polish `Settings.play(world)` = season worlds (`qol.worlds`) OR the test plot (`test-guard.worlds`, the same list
    TestGuard now reads on every reload). Every player feature uses `play()`: lucky blocks, mailboxes, vault, trade,
    warps, /image, radios, graves, vein mining, crops, sorting, sit, elevators, chunk loaders, lights, leaf decay, anvil,
    fishing, AFK/sleep, hints. Season-only systems keep `qol()`: scheduled signal drops, the finale, the season welcome,
    SeasonGuard (TestGuard does that job on the plot), LagWatch, the museum, milestones.
  - Lucky block traps: `TestGuard.trusted(type, spawn)` lets exactly one of the plugin's own spawns of that one kind
    through the no-mobs rule and the caps (the traps' zombies, creeper, TNT, the sheep). Anything else (a chicken jockey's
    chicken, zombie reinforcements, every player's or console's spawn) stays blocked. The sheep leave after mob-seconds
    on the plot (a gift that stays in the season).
  - Vanilla `/gamemode` for every non-op, only while on the plot, only their own mode (smp-polish `TestPlotModes`: a
    permission attachment for `minecraft.command.gamemode` granted on the plot and taken away elsewhere, so tab-complete
    shows it only there and the season world needs no permission entry; `/gamemode <mode> <someone else>` is refused
    before vanilla sees it). Owner: "add an accessible command to the test plot to switch gamemode". Leaving the plot
    resets a non-op to the server's default mode. /help gets a `Testplot` page (listed and opened only on the plot,
    `only: test-plot` in help.yml) and a one-time hint on joining the plot.
  - The test phase is now **hard** with **TNT on** and **day + night** (`./ops.sh phase test`): survival there has to
    feel like the season (explosion damage is zero in peaceful, so frags did nothing), the traps' mobs need a
    difficulty above peaceful, the TNT trap needs `tnt_explodes`, a thermal sight / sleeping / the light overlay's night
    marks need nights. Players still can't get mobs or TNT themselves (TestGuard bans and blocks them).
  - Signal drops: an op's `/smppolish drop now` on the plot (no season world loaded) lands a test pod 12-40 blocks from
    them, told to the plot only, never to Discord. Scheduled drops stay season-only.
  - Nothing carries over: the launch wipes every smp-polish data file except flairs (mailboxes.yml, vaults.yml,
    warps.yml, lucky.yml, ...; tools/launch.py TEST_DATA, checked by test_launch.py) and the plot is its own world.
  - Not testable on the plot, on purpose: horse/llama stats (no mobs for players: allowing them would undo the guard's
    point), natural mob behaviour (gunfire drawing monsters), scheduled signal drops and the finale (season clock; ops
    can preview both: `/smppolish drop now`, `/smppolish finale preview`).

## Season QoL (2026-12-04, owner)
- Season length: about a month (was 14 days). Length + start live only in the private polish file.
- QoL is built into **smp-polish** (no third-party QoL jars): controlled by sneaking/clicks, so the player command tree
  stays vanilla + our own (/flair, /stats, /warp). Third-party exception: squaremap (web map).
- Lineup: veinminer (sneak; ores except ancient debris + whole trees; max 64; durability per block; hunger cost =
  exhaustion of mining each block by hand, configurable), inventory/chest sorting (click gesture), graves (10 min
  owner-only → public until 30 min → items drop), death coordinates, AFK tag (AFK players ignored for sleep), sleep at
  30% (`players_sleeping_percentage`), right-click crop harvest + replant, farmland trample protection, secret warps
  (server-generated codes shared by word of mouth; cooldown only, 5 min; max 3 per player), squaremap at /map/ behind
  the Discord login with players hidden.
- Not wanted: /home /spawn /tpa (secret warps instead), CoreProtect/admin safety net, keep_inventory.
- Rigor: the test environment gets as much effort as the features (unit + e2e with real browser clients, multiple
  players, test clock, item-count ledger for dupes, brand checker, per-feature exploit matrix). Plan: STATUS.md.
- **Convention: every player-facing feature is advertised, lightly.** Players must learn that a feature exists without
  it being shoved in their face: a one-time contextual hint per player (action bar, brand voice, never repeated), a
  mention in the first-join welcome and in /help. Applies to all future features, not just this batch.
  2026-12-22 (skeptic phase, **owner confirmed 12-22: keep in chat**): a hint too wide for the action bar (wider than 410 GUI px; it never
  wraps, so both ends were cut off on a 16:9 screen) goes to chat instead, whole; 21 hints do. Two action-bar hints at
  the same moment queue (3 s each) instead of the second overwriting the first. The other way would be shorter wording.
- Sleep implementation: smp-polish sets `players_sleeping_percentage` per QoL world (once a second) so vanilla needs
  exactly ceil(30% of non-AFK players), min 1. `setSleepingIgnored` was rejected: AFK players would still raise the
  number of sleepers needed and show up as "sleeping" in the vanilla counter. AFK = no real input for 5 min; passive
  movement (water, pistons, vehicles) is not input, so AFK pools don't work.
- Testing: QoL tests are mutation-checked (each feature switched off → its tests must fail), see QOL-PLAN.md.
- Veinminer implementation: each extra block goes through Player#breakBlock (exactly hand mining: tool wear with
  Unbreaking, Fortune/Silk Touch, XP, stats, vanilla 0.005 exhaustion); config exhaustion-per-block adds the
  difference. Trees = logs/stems touching natural canopy (non-persistent leaves; wart blocks/shroomlight), so log
  builds are safe. Known limit: a log build touching a natural tree of the same wood counts as part of that tree
  (capped at 64). Drops + XP gather at the first block. Stops 1 point before the tool breaks and at 0 food.
- Sorting gesture: right-click an EMPTY slot with an EMPTY cursor (a vanilla no-op; middle-click isn't sent by survival
  clients). Sorts real block containers (chest, double chest, barrel, shulker box) and your own ender chest, or the 27
  main slots of your inventory (hotbar/armour/offhand untouched). Items merge only when ItemStack#isSimilar. Plugin GUIs
  (graves) are never sortable. 250 ms rate limit.
- Graves implementation: items live in plugins/SmpPolish/graves.yml (base64 item bytes, written atomically before the
  drops are cleared), the grave block is the owner's head (no container: hoppers can't drain it). One shared GUI per
  grave; only taking out is allowed. XP = what vanilla would drop, given to whoever opens it first. Placement: death
  spot, else up to 6 up, else rings around; void deaths use the last safe ground spot; liquid only if nothing dry is
  near. >54 stacks or no spot → vanilla drops (never lose items). Expiry loads the chunk and drops exactly once.
  Death coordinates are sent on respawn (chat), with a one-time hint explaining the rules.
- Warps implementation: codes are 6 chars from a 31-char alphabet without look-alikes (887M), shown "abc-def"; only the
  owner sees their codes (delete suggests own codes; /warp <code> never suggests). Cooldown 5 min persisted in
  warps.yml (relog/restart proof); 5 wrong codes per 10 min; unsafe landings refused without using the cooldown;
  warping dismounts and discards in-flight ender pearls. Hint the first time a player is 256+ blocks from spawn.
- Discovery: one-time welcome chat line on the first join in a season world; /help preamble names every feature;
  pause → Server Links has the map (owner, 2026-12-05: keep both links; feature docs in the public repo are fine).
- Map privacy: squaremap's tracker off is not enough (players.json still lists online players for the sidebar), so
  smp-polish runs `squaremap hide <player>` on every join and nginx answers /map/tiles/players.json with an empty list.
  Commands registered through other frameworks (squaremap/cloud) are removed from the player command tree in
  PlayerCommandSendEvent (hide-commands names); permissions still deny running them (ops.sh perms: squaremap.*).
- Veinminer performance: breaking happens over several ticks with a 2 ms/tick budget (≥1 block per tick); one tick
  for 64 blocks measured ~100 ms even on the dev PC.

## Season QoL batch 2 (2026-12-05, owner; plan: docs/QOL2-PLAN.md)
- Grave cap: none before; now max 3 per player (warning at the 3rd; a 4th death breaks open the oldest at once).
- Phantoms: vanilla (only players who slept are reset). Owner chose not to change it.
- Warps: anyone with a code can use it; only its owner can delete it (message reworded).
- New: twerking crops (15% per sneak, ≤4/s, radius 3, one bone-meal step), /vault (9 slots, forever, anywhere, not in
  combat), /trade <player> (anywhere), /image <url> [auto|w h] (consumes maps + item frames, hangs on the wall, any
  https image, logged + deletable), no anvil "Too Expensive!" cap, Mending + Infinity on bows, fishing treasure without
  the open-water rule (like 1.15).
- Client: forced V-Sync; sprint off Ctrl (Ctrl+W can't be blocked by a page); leave-page warning; fullscreen keyboard lock.
- Seed: structure/feature seeds randomised, secret seed (Paper has no option to hide the hashed seed).
- Season end: read-only "museum" + world download behind the login.
- Anti-lag/nuisance (owner meant lag abuse, not player-vs-player griefing): Paper tuning, farm limits, SeasonGuard
  (loose redstone throttle, entity caps, TNT/wither limits, chat/sign/book limits), lag watchdog → Discord, dynamic
  view distance. No claims.
- Vault implementation: vaults.yml (base64, atomic), one live 9-slot inventory per player, written back the tick after
  every change, immediately on close (covers quit + death), and on shutdown. A PvP hit (dealt or taken, projectiles
  too) closes an open vault and locks /vault for 15 s. Hint after the first death.
- Trade implementation: per-player 6-row screen (own 4×4 offer left, partner's mirrored read-only right, ready
  buttons, countdown). Shift-click fills only your own offer. Cancel (close/quit/death/world change) returns each
  offer exactly once; a player dying mid-trade gets their offer added to the death drops (→ grave).
- **A trade and a crash** (12-31; before, a kill -9 between the two players' saves left the items twice or nowhere): while the
  window is open each offer is also noted in its owner's own data (the "tray", `smppolish:trade-tray`, refreshed the tick
  after each click), so no save ever misses it. The swap (`core/TradeBook`): both windows close (the cursor's stack goes back), both
  players are saved and read back, `trades.yml` gets one entry with what each side receives (fsync: from here on the trade counts),
  things move, both are saved, the entry goes. A counter in each player's data says whether that side is through; the other one is
  finished when they join. What doesn't fit waits in the tray and comes as soon as there is room (it no longer drops on the
  ground). Any save of a player from elsewhere that may hit an open trade goes through `SmpPolish.savePlayer`. Known rest: a
  `save-all` over RCON in the same tick as a click, plus a crash before the next save.
  Cost (12-31, measured on a weak test PC, the biggest trade there is: 16 full shulker boxes from each side, 2 × 100
  swaps): one swap 38 ms median, 118 ms at most, on the main thread, once per trade; a click in the window 3.4 ms, 7 ms at most.
- Client implementation (package E): V-Sync is forced in two places: the frame pacer ignores the option (apply_smp.py
  edit in WebMain), and SmpLock.enforceOptions turns the option back on (and the frame limit back to ≥60) on every
  screen change, so the Video Settings toggle only "sticks" until the next screen. Sprint moves from Ctrl to R ONCE
  per browser (localStorage `smp.sprint-moved`), only if it's still the default; a player can bind it back.
  Leave-page prompt (beforeunload) only while in the world (`window.__smpInWorld`, set by SmpLock). Fullscreen asks
  for `navigator.keyboard.lock()` (Chromium; Firefox/Safari don't support it), released on leaving fullscreen.
  Pointer lock: a lock the browser grants after a screen opened is dropped at once (SDLBrowser edit) and SmpLock
  releases any lock when a screen opens in the world: this was a real client race, first seen by the e2e harness.
- Seed protection (package F): secret world seed (SMP_SEED) + secret salts for every Spigot structure-placement key
  (`seed-village` ... `seed-slime`) in the private .env, generated by `./ops.sh seeds` (fills only empty values),
  substituted into the public spigot.yml as `${CFG_SEED_*}` (compose passes them, vanilla values when unset, for
  dev/test). Paper `feature-seeds.generate-random-seeds-for-all: true` (decorators/features use their own random
  seeds). Paper can't hide the hashed seed in the login packet; with no structure/feature link to the seed, it's a
  64-bit brute force (SeedCrackerX-style tools need the 48-bit structure seed first). `./ops.sh phase season`
  refuses without the secrets. They only affect chunks generated afterwards: the season world must be generated
  after `./ops.sh seeds` (the early 2026-12-03 `world` has to be wiped first).
- /image implementation (package D): wall = looked-at solid block (top-left) and its N/S/E/W face; tiles go right
  (viewer's right) and down; every spot must be air with no hanging entity. Picture is cropped to fill the grid
  ("cover", centred), scaled with area averaging, Floyd–Steinberg-dithered to the map palette as one image, then cut
  into 128² tiles. Maps are locked, untracked, scale CLOSEST; pixels in plugins/SmpPolish/images/<id>.bin, renderer
  re-attached on MapInitializeEvent. Frames are normal item frames (players may take the maps out). Creative players
  pay nothing. Formats: png/jpeg/gif/bmp (JDK ImageIO; no webp). Console: `smppolish image list [n]`,
  `smppolish image delete <n>` (blanks every map of picture n, keeps the ids). Test mode alone allows plain
  http://127.0.0.1 (the e2e image server).
- Anti-lag (package G): Paper/Spigot tuning in the public partial configs: Alternate Current redstone (fewer dust
  updates; rare contraptions relying on vanilla's update order can differ), optimize-explosions, per-chunk save limits
  for arrows/xp/pearls/fireballs/snowballs, hopper move event off (nothing of ours listens), item/xp merge radius
  2.0/3.0. SeasonGuard (season worlds, loose: about 10× a busy farm chunk): breeding/eggs refused at 32 animals or
  24 villagers per chunk; per-chunk caps on items 400, xp 200, boats 24, minecarts 32, armor stands 48, falling
  blocks 128, primed TNT 48, projectiles 128; redstone meter 1500 points/s for 10 s (or 8000 in one second) pauses a
  chunk 30 s, doubling to 10 min; one living wither per player (builder = whoever placed the skulls); chat 6 per 4 s,
  commands 12 per 4 s (ops exempt); signs ≤ 90 chars/line; books ≤ 50 pages, 1024 chars/page, 25 600 total. Every
  refusal: action-bar line to the player, owner note (log + Discord DM through the bot's new "admin" event; only if
  DISCORD_OWNER_ID is set, never in the public channel), once per kind+chunk per 10 min.
- Lag watch: average tick time every 5 s; > 40 ms for 30 s → owner note naming the busiest chunk (entities, block
  entities, redstone points), at most every 15 min; > 45 ms for 20 s → season worlds' view distance −1 (min 6), back
  +1 per 2 quiet minutes (< 30 ms) up to the server's setting.
- Season end (package H): Museum.java. `museum.mode: auto` (on once day > season length), SMP_MUSEUM env
  (`./ops.sh phase museum`) overrides. Everyone but ops in adventure; no block/entity/container changes, drops,
  pickups, buckets, damage (except /kill, void, border), hunger, explosions (block lists cleared + tnt_explodes,
  mob_griefing, spawn_mobs, phantoms off, fire spread 0); containers open read-only; /trade /image /vault refused;
  chat and /warp stay. One announcement (in game + the Discord recap channel), then a one-time chat hint per player.
  `./ops.sh archive` zips the season world (save-off while zipping; no lock file, no paper-world.yml with the
  feature seeds) to /var/www/mc/download/ (root script makes the folder), nginx `/download/` behind the login.

## Batch 3 (2026-12-05, owner; plan: docs/QOL3-PLAN.md)
- Trade re-confirmation and the /image materials check already existed (owner asked): any offer change un-readies both
  sides; /image checks maps + frames before fetching and again before hanging, takes them only when hung.
- Voice chat: the owner's ISP is strict about voice traffic → no UDP/WebRTC. Voice runs over a WebSocket on the
  existing TLS site (wss :8443 /voice), relayed by the gateway with server-side range gating (positions from
  smp-polish), so it looks like HTTPS, needs no ports and leaks no IPs. Client-heavy: Opus via WebCodecs, HRTF
  panning, status icons over heads (talking/muted/deafened/off, DonutSMP-style), Options → Voice... with the talk
  mode the player picks (push-to-talk default / voice activation / always on).
- Season 0 (last year's server, a separate dir on the homelab): open forever, not playable: visitors are spectators. Visitable
  world on the current server (void generator: never grows new terrain) + the web map. Landmarks come automatically
  from the old Essentials warps (86). Copy is made by the owner with sudo (deploy/import-old-smp.sh); the source is
  never modified.
- Season 0 is SEPARATE (owner, 2026-12-05): its own small Paper server ("museum"), reached from the site, never a
  command in the SMP (a museum command where people play would be a way out of fights). Everyone a spectator there,
  `/go <place>` between landmarks, nothing saved. Plus the old world on the web map.
- Season 0 routing: the site page /season0/ (same client files) connects to /connect/season0; the gateway's only
  change is the handshake host ("season0.museum"), which Velocity maps to the museum server (forced host). Same
  login, same forced names. No cookies (they'd leak into SMP tabs).
- Season 0 never writes: auto-save off + chunk unloads not saved + every chunk dropped unsaved on shutdown (Paper
  saves all worlds on stop otherwise). Missing chunks are void via the world's own generator settings (an empty flat
  generator, tools/season0_void.py), not a plugin generator.
- Old ImageFrame pictures are restored onto their original map ids (owner can skip any by index).
- Animated GIF maps for /image: wanted, after voice chat.
- Launch day (docs/LAUNCH-PLAN.md): fully automatic (owner). The launch announcement on Discord pings @everyone
  (owner, 2026-12-05); every other bot post keeps all mentions off, and the ping is added by the bot, never taken
  from message text. Needs the bot role's "Mention @everyone" permission in that channel (Discord setting).
- Security pass (2026-12-05, before players): fixed an animated-GIF memory bomb (headers of EVERY frame checked
  before any pixel is decoded; moving-picture canvas ≤ 512², ≤ 500 frames; only the kept frames are copied), capped
  voice talk-state changes at 10/s per client (each is relayed to everyone near), and the voice socket now requires
  current Discord membership like /connect. Reviewed and fine: WebSocket auth/origin, internal positions endpoint
  (secret + refused via nginx), owner/launch/load-test bypasses (owner ID only; bot IDs can't collide with Discord
  snowflakes; windows expire), /image DNS pinning + redirect checks, @everyone only from the secret event, gated
  pages (/season0/, /season0-map/, /download/).

## Newest tab wins (2026-12-05, owner)
- A player in the SMP who opened Season 0 from Server Links got "You are already connected to this proxy!" (SMP and
  museum share one Velocity, same name). `kick-existing-players` would fix that, but Velocity applies it only in
  online mode, and we're offline. So a refresh before the old session timed out was refused too.
- Owner picked **newest tab wins** over running both at once (two ~250 MB clients, and an AFK SMP character mobs can
  reach) and over a friendlier refusal (still a dead end). smp-return's PreLoginEvent disconnects the old session with
  a line naming where the new tab went ("season 0 opened in another tab · your smp spot is saved") and holds the login
  until Velocity lets go of the name (≤ 3 s). Same name = same person, because the gateway locks names to Discord IDs.
- The client doesn't ping-pong: a kick while in the world shows the stopped screen and waits for the player
  (SmpLock). Only a drop before reaching the world auto-retries.

## Owner test feedback (2026-12-05, owner)
- The season is **hard** difficulty (`./ops.sh phase season`); since 12-22 the test plot is hard too (test plot = everything testable).
- The "Chat messages can't be verified" toast is removed in the client: the server is offline mode on purpose
  (identity comes from the gateway), so the warning only confuses players.
- V-Sync is forced, so its button is removed rather than shown as a toggle that springs back.
- Clouds: fixed the WebGL bug (see STATUS) instead of hiding the option. Fresh browsers on WebGL still start with
  clouds off (upstream's cost default); turning them on now sticks.

## Clouds under shader packs (2026-12-05, owner report)
- While a shader pack is active on WebGL, vanilla clouds are not drawn (the frame's copy of the option reads OFF; the
  saved option stays, so turning the pack off brings them back). The pack draws its own clouds. Routing the
  vertex-less 26.3 cloud pipeline through the pack's gbuffers_clouds would be the "real" fix, but that's deep in
  upstream's runtime; packs hide or restyle vanilla clouds anyway. Revisit if upstream routes them (UPSTREAM.md).
- Server Links gain "season 0 map" (the museum's web map), next to "season 0".

## KitPvP arena (2026-12-05, owner; docs/KITPVP-PLAN.md)
- A fun side thing next to the SMP (good now, while there's no season yet): a KitPvP arena on a custom map, on its OWN
  server (compose `kitpvp`), reached like Season 0 (Server Links → `/kitpvp/` → `/connect/kitpvp` → Velocity forced
  host `kitpvp.arena`). Same login, same forced names, newest tab wins.
- Map: the owner's pick, "Simple KitPvP" by iHasTechno (1.10-era world + schematic; the readme allows changes with
  credit → credit in the welcome line, map files never committed). Upgraded once by a throwaway Paper; generators void
  BEFORE any arena chunk loads; the arena box force-loaded once so every chunk is converted and saved; world border =
  box + 4. Nothing outside the map can ever generate, and nothing is saved while people play.
- ~~Vanilla 26.3 combat (owner): no 1.8 combat plugin.~~ Reversed 2026-12-09 by the owner: 1.8 combat everywhere, see
  § 1.8 combat.
- Extras (owner picked one): kill streaks + bounties. Not now: duels, kit of the day, Discord kill feed.
- Always open, also after launch (owner), with no combat-tag block on the SMP side: leaving an SMP fight through Server
  Links stays possible, exactly as with Season 0. Inside the arena, logging out mid-fight is a death (last hitter gets
  the kill), and walking back into the safe zone with a kit is refused (/spawn takes 3 still seconds and resets the kit).
- Kit-pvp numbers are the plugin's own (kitpvp-stats.json), not vanilla statistics: the world is frozen and restarts
  clean. The gateway's self-backup copies the stats snapshots, the arena's only off-server copy.
- The kitpvp service is not in Velocity's depends_on on purpose: started before `./ops.sh kitpvp-install`, itzg would
  generate a fresh world. Without kitpvp-arena.txt the plugin kicks players ("isn't set up yet").


## Config placeholders only at sync time (2026-12-06)
- smp/museum/kitpvp set `REPLACE_ENV_IN_PLACE: "FALSE"` + `REPLACE_ENV_DURING_SYNC: "TRUE"`: `${CFG_*}` is filled only in
  files copied from `/config` (paper-global.yml, spigot.yml). In-place mode rewrote every text file under /data on each
  start, plugin data included, which is not a place for substitution. test_configs enforces it.
- Consequence: a changed secret or salt reaches /data only when its source file is re-synced (itzg copies newer files
  only): `touch` the source (`./ops.sh seeds --rotate` does this for spigot.yml), then `up -d` the server.

## Name allocation for lookalike Discord names (2026-12-06)
- A Discord name that only becomes a short valid name by trimming symbols off its ends or by padding ("bob.", "_bob",
  "bob_", "x") always gets a numeric suffix, even when the plain name is free, so it can't take the name the plain
  "bob" would get. Names cleaned in the middle ("steve.builder" → "steve_builder") keep the clean name (owner's choice:
  no numbers for ordinary dotted names). Existing bindings are unchanged; the owner can still `players rename`.

## Graves in lava or the void (owner, 2026-12-07)
- A grave that expires where it is (lava included) drops its items right there: getting to your grave in time is on
  you. The only fallback is for placement: dying in the void with no remembered safe spot puts the grave at that
  dimension's spawn (it would otherwise float at the bottom of the world, out of reach).

## Screenshot gallery (owner, 2026-12-07)
- F2 keeps saving the PNG to the player's device, and in a world it also asks "Post to the gallery?" (caption optional,
  Esc = keep it). Nothing leaves the browser without pressing Post.
- The gallery page (/gallery) is members-only, like the game; pictures are re-encoded JPEGs, never the uploaded file;
  no coordinates or game state are stored, only the caption. The window warns when F3 was open (coordinates visible).
- The bot posts a plain message in its channel (#general): "X posted a screenshot in the gallery" and the link. The
  picture shows through Discord's own preview of that link, no attachment (owner, 2026-12-07): requests with
  Discord's link-preview User-Agent get /gallery/<id> as a bare preview card and the picture without logging in.
  The User-Agent can be faked, so a screenshot's real protection is its unguessable link (16 random hex digits,
  posted only in the Discord); the grid of all screenshots stays members only. Deleting a screenshot (poster or
  owner, or `./ops.sh players gallery-delete <id>`) also deletes that post.
- Pause → Server Links has "screenshot gallery" (owner, 2026-12-07), between stats and GitHub.
- Limits: one post per 20 s and 15 a day per player; 16 MB upload, 4096 px a side.
- Discovery: one-time hint on the first trip to the Nether/End or after 45 min of play, the welcome line, /help.
- Upstream F2 always saved a black picture on WebGL (the main target is invalidated right after present); our layer
  reads the frame at present time instead (SmpGallery + a hook in presentTexture). WebGPU keeps webcraft's own path.
- iPhone / iPad (owner 2026-12-14, screen recording): the PNG download opened Safari's full-screen preview over the
  page and the game's connection dropped, so the post window was useless. On iOS, while connected, nothing is
  downloaded: the window has "Post to gallery", "Save to Photos" (Web Share sheet with the full PNG; Save Image →
  Photos; the sheet slides over the page) and "Close". The PNG is encoded when the window opens so the share call
  runs straight from the tap. The game handles a tap a frame late; if iOS refuses that as "no user gesture", the
  next tap anywhere (15 s) opens the sheet from the touch itself. If sharing isn't available: "post it, then save it
  from the gallery". Android and desktop keep the download.
- Touch controls are in the picture (owner 2026-12-14): SmpGallery.withControls draws the visible touch buttons
  (and the joystick while shown) onto the captured frame, as they look. Whenever the touch layer is on; PCs unchanged.

## Animated pictures play at their own speed (owner, 2026-12-07)
- Vanilla resends a map in an item frame only every 10 ticks (2 frames a second), so moving pictures (/image GIFs and
  last year's Season 0 ones) crawled. smp-polish now pushes every frame change to players within 48 blocks itself,
  like last year's ImageFrame did. The caps stay: 2×2 maps, ≥ 100 ms a frame, 64 frames.
  (Since 2026-12-26 only the fallback: § Moving pictures play in the browser.)

## Controller + touch input (owner, 2026-12-07; docs/TOUCH-GAMEPAD-PLAN.md)
- One input core, gamepad first: vanilla Java has no controller support; webcraft exposes the Gamepad API through
  GLFW but nothing reads it. The overlay polls `navigator.getGamepads()` itself (one standard-mapping pad) every frame.
- In the world the pad drives vanilla's own KeyMappings (setDown / click through the binding's key), never raw key
  codes, so rebinds and vanilla rules hold; the camera turns via `Entity.turn`. In screens a drawn cursor sends real SDL
  mouse events, so every vanilla, plugin and SMP screen works unchanged. Only bindings the pad pressed are released by
  it (a real key held at the same time stays down).
- Synthetic input is queued and the game reads modifiers when it handles an event: multi-key gestures (shift-click)
  are spread over frames.
- Touch (phase 3) will replace BOTH upstream touch layers, which collide (phase 0 finding) and send raw key codes.

## Controlify dropped (owner, 2026-12-08)
- The Controlify spike (Fabric controller mod replacing SmpGamepad) is off the table: our own controller support
  already has the console cursor, on-screen keyboard, settings and menu navigation, and Controlify needed a webcraft
  bump plus a curated-mods path the lockdown doesn't have.

## Touch defaults (2026-12-08)
- Touch-only devices (coarse pointer, no fine one) start on voice-activated talk: phones have no V key. The mic button
  then mutes; a mode the player picks in Skins & Voice sticks. Echo cancellation is on, so the speaker doesn't loop.
- The touch layer refuses pointer lock while it's on (the camera turns from our own drag; a locked pointer sent the
  fingers' moves to the canvas). On a touchscreen laptop it stays off until a finger touches the screen and hides
  again when the mouse is used, so a mouse always reaches the game.

## Several fingers at once on the touch controls (2026-12-26, owner's iPhone report of 12-24)
- Report: moving with the stick and looking with the other thumb didn't work together. The cause on the iPhone is NOT
  proven: in Chromium the old code did both at once. Two things in it could cause exactly that, both fixed: (1) WebKit's
  source cancels the pointers of every finger when it takes two of them for a pinch, and a cancelled stick stayed dead
  until re-touched; (2) the stick zone started after the notch's safe area, so a thumb 16-75 px from the edge turned the
  camera, and the finger that should look was ignored because the camera was "taken".
- `client/smp-touch.js` tracks each finger by its pointer AND its touch events. A cancelled pointer doesn't end a finger
  whose touch events go on; a finger missing from a touch event's list is over, whatever end event got lost; a cancelled
  pointer without any touch event for 0.6 s lets go. Limit: a finger whose every end event is lost lets go at the next
  touch, menu, app switch or rotation, not before (a resting finger looks the same to the page).
- World controls prevent touchstart / touchmove (no browser pinch, swipe or long-press); menus and the top bar don't (the
  iOS keyboard needs the tap's own focus). A second finger never steals the stick or the camera; it gets the other one if
  that's free, else it waits its turn.
- "Touch test" in "…" → Touch settings: shows fingers, cancels and pinches on screen. Off after every load, sends nothing.
  A row in the panel instead of a URL flag: the lockdown strips URL parameters, and the home-screen app has no URL.
- Tests: the DevTools touchEnd LIFTS the points it names. The old helpers named the fingers that stay, so "lift one finger"
  lifted the wrong one; `client/test/fingers.py` is the one helper now.

## Phones switch game pages cleanly (owner, iPhone, 2026-12-08)
- Server Links to kitpvp / season 0 joined, then iOS reloaded the page by itself: the old game (engine + loaded world)
  was still in memory while the new one loaded, and location.assign kept the old page for "back". A phone hop now
  disconnects first (SmpHop, like the pause menu's Disconnect: the world is freed and the server logs the player out at
  once), voice and the WebGL context let go, then location.replace (no history entry). Desktop still opens a tab.

## 1.8 combat (owner, 2026-12-09; docs/COMBAT-PLAN.md)
- Owner asked for 1.8 combat on every game server (smp, kitpvp, museum), PvP and PvE, balanced, with every vanilla
  system it touches given a job. Reverses the kitpvp "vanilla 26.3 combat" choice. Every row below was asked one by one.
- Own code, not OldCombatMechanics: a `Combat` feature inside smp-polish (already on all three servers, Messenger/Hints/
  TestHooks, one switch `legacy-combat.enabled`). OCM (MPL-2.0) is the reference for the numbers; no PacketEvents.
- No attack cooldown (player base attack speed raised); mace, trident, spear keep their own slow speeds (no spam smash).
- Hit delay stays the 20-tick vanilla/1.8 window. 1.8 damage table (OCM) + Sharpness 1.25/level; crits 1.5x also sprinting.
- Sweep: plain swords never sweep; Sweeping Edge swords still do, so the enchant keeps a job (mob grinding).
- Sword block (right-click, item components): melee only, (d+1)/2. Shields keep a different job: 100% of projectiles and
  explosions from the front, only half of melee, axes still disable them. So a shield is still the only arrow/creeper block.
- 1.8 knockback (OCM numbers); knockback resistance ignored player-vs-player, kept vs mobs.
- 1.8 regen (1/2 heart per 4 s at food >= 18, 3 exhaustion, no saturation burst). Potions vanilla.
- Notch apple: 1.8 effects, still not craftable (stays rare). Normal golden apple vanilla.
- Armour: 1.8 flat 4%/point + 0.5%/toughness point, cap 86% (netherite keeps a small edge). Protection vanilla.
- 1.8 rod knockback on players (no pull), no ender pearl cooldown, bow boosting, 1.8 projectile trajectory.
- Kept modern: offhand, totems, elytra, mace + wind charges, spear jab/charge. Every explosion push stays vanilla, your own
  wind charge / Wind Burst launch included (2026-12-22: the bow boost's self-hit rule had been eating it).
- Wind charges push OTHER players x1.6 vanilla (owner 2026-12-23: as hard as a self-launch, ~1.0-1.1 at close range),
  same direction and fall-off; `wind-charge.push-others` in config.yml, separate from legacy-combat (holds with 1.8 off,
  on every server). The thrower's own launch, Wind Burst, breezes, TNT/creepers and fall damage stay vanilla.
- Kits: warrior + rod, axe Sharpness I, archer Punch I, mace Wind Burst I + Density III (owner 2026-12-22).
- Client: holding touch Attack / pad R on a mob or player re-hits every 10 ticks (= the hit window, so no edge over
  clicking); modern attack swing sounds muted (sweep only with Sweeping Edge).
- Discovery: one-time hint on the first sword swing, /help combat page, half a line in the first-join welcome.
- Item numbers are written into the items' own components (tooltips tell the truth), tagged; switching off resets them.
- Found while building (Claude, 2026-12-09): a sword that always blocks would eat every right-click, so a shield, food
  or torch in the off hand could never be used. A sword only blocks while the off hand is EMPTY (the 1.8 situation);
  with a shield there, right-click raises the shield as in vanilla.
- Bow boost is deterministic (a self-hit from a real arrow is unreliable on 26.x): a weak shot (force <= 0.4) aimed
  steeply down (pitch >= 55) while on the ground costs the arrow + half a heart and launches you the way you face
  (Punch: further), at most once a second. No chaining in the air (it would be flight).
- Knockback goes through Paper's EntityKnockbackByEntityEvent (its vector is the CHANGE, checked in the 26.3 server
  bytecode); the push direction is read back from vanilla's own push, so projectiles and rods work too.
- Players keep the raised base attack speed in their saved data: switch off with `legacy-combat.enabled: false` (it
  resets players and items), not by deleting the plugin.

## KitPvP safe zone can be a box (owner, 2026-12-09)
- The circle (radius around the spawn) didn't fit the square spawn platform. An op marks two corner blocks in-game
  (`/kitpvp zone pos1`, `/kitpvp zone pos2`, any height); the box replaces the circle, saved in kitpvp-spot.yml as
  `zone`. `/kitpvp zone clear` = the circle again. pos2 warns if the spawn point is outside the box.

## Owner test round with a friend (owner, 2026-12-09)
- KitPvP kills: the repeat-kill rule (one credited kill per killer>victim pair per 5 min) made a 1v1 count ~2 kills
  against 24 deaths. Owner: rule off (`kitpvp.streaks.repeat-kill-minutes: 0`); the mechanism stays for N > 0. Kills
  that weren't credited before were never stored, so old stats stay as they are.
- Locator bar (other players as dots on the XP bar) off on every server and world: smp-polish `WorldRules`
  (`world-rules.locator-bar: false`).
- Voice mark: the client-drawn icon over heads lagged (20 Hz raw positions, the FOV setting instead of the real FOV, a
  separate canvas one frame late). Replaced by a glyph in the name tag (Donut-SMP style), drawn by the game itself:
  U+E103 mic (talking, glow) / U+E104 struck mic (muted or deafened, iron) from the built-in icon pack. The gateway
  answers smp-polish's positions post with `voice: {name: mark}` (talking = state "talking" AND audio in the last
  0.6 s); smp = TAB tagsuffix `%smppolish_voice%` (100 ms refresh), kitpvp + museum = a team per player on every
  scoreboard (`voice.name-tags`). Rejected: a client-side name tag hook (EntityRenderer isn't in webcraft's patch set).
  Delay talk -> mark is ~0.2-0.4 s. "off" / "no mic" show nothing; your own badge stays bottom-left.
- Pointer lock on Chromium (a friend on Brave: cursor not locking, keys "dead"): our own port of upstream 19bc3ef
  (#8) as SDLBrowser edits in apply_smp.py, NOT a pin bump: the first Esc (kept by the browser) opens the pause menu,
  the re-grab after Esc waits 350 ms, any non-Esc key retries a refused lock, and the lock request retries without
  unadjustedMovement on any refusal. Extra guards vs upstream (it broke our e2e): a lock lost within 300 ms of its
  grant or while the page has no focus is not an Esc.
- Chunk loaders: a crafted lodestone (obsidian x4, eye of ender, diamond block x3, netherite ingot; "expensive, no
  nether star") keeps its own chunk loaded with a plugin chunk ticket. 1 chunk, 2 per player (owner = whoever places
  it; the item has no owner, so it can be traded), one per chunk, season worlds only, recipe book shows it.
  No server-wide cap (owner 2026-12-10): a full cap blocked players behind loaders they couldn't reach or break, and the
  cost is small (2 per player ~ 1/8 of one more online player's 169 simulated chunks). Instead a loader sleeps while
  its owner hasn't played for 3 days (`dormant-days`) and wakes when they're back. Look (owner: "glowing green runes"):
  a model in the client's built-in pack (assets/smp, animated pulse) worn by an item display around the lodestone (a
  block texture can't change per block); a text display says "X's chunk loader" (owner's wish), "· asleep" when dormant. Can't be blown up, pushed or burned (expensive; like graves);
  breaking it gives the loader back. Only the tagged item loads: a plain lodestone stays vanilla. Admin:
  `smppolish loaders` / `smppolish loaders remove <world:x:y:z>`.

## Making the server unique: Signal Drops, voice acoustics, and a season-end surprise (owner, 2026-12-10)
Owner picked these from a list of ideas (others kept for later: clips/killcams, join-a-friend link, Hall of Firsts,
radios, message in a bottle, chest shops, mailbox, timelapse).
- **Signal Drops** (smp-polish `SignalDrops`, `core/DropSchedule` + `core/DropPod`): ~3 a week (min 36 h apart) at a
  random time in the 18:00-23:00 window (daily.zone), only while 2+ players are in the season worlds (else retry every
  10 min that evening, then a new slot). Spot: 500-1500 from world spawn, inside the border, dry solid land (no
  ocean/river biomes, Warps hazards), chunks loaded async (pregenerated: no generation). The pod is a protected barrel
  (graves-style guards + no hoppers + nothing can be put in) wearing a client-pack model (`assets/smp/items/
  signal_pod`), a countdown label, a glowing light column (one BlockDisplay, seen ~380 blocks), a squaremap circle
  (compileOnly squaremap-api 1.4.4, soft dependency) and a countdown boss bar within 96 blocks. Sealed 10 min; the
  first to take an item claims it (chat + Discord + /stats "signal drops claimed"); gone 30 min after opening or once
  emptied after a claim. Loot: vanilla buried_treasure + simple_dungeon rolls + guaranteed diamonds 3-6, xp bottles,
  a random non-treasure book, golden apples; never elytra/netherite blocks/notch apples/nether stars/beacons/totems.
  Discord: the landing post pings @here (owner: pull the lazy friends in); claimed/gone posts never ping.
  Admin `smppolish drop status|now|cancel`. One drop at a time; drops.yml resumes it after a restart.
- **Voice acoustics** (client only): SmpVoice.java adds per-player flags (underwater = eye in water, cave = below
  y 60 with sky light <= 2, walls = a block clip between the camera and their eyes, every 5 frames) and the listener's
  own water/cave state; smp-voice.js: panner -> lowpass (water 700 Hz, wall 1800, both 500) -> gain, a send to ONE
  shared convolver (cave echo 0.35; phones skip it), a looping static source per speaker (36 blocks -> range edge,
  only while they talk). Options > Skins & Voice > "Acoustics" turns it off.
- **Season-end sequence** (`Finale`, `core/FinaleCurve`, client/smp-signal.js): effects only, never touches blocks;
  kept a surprise for the players. Design + owner tools: gitignored `docs/FINALE.local.md` (owner 2026-12-13).

## Mod-style gameplay pack (owner, 2026-12-10)
Owner asked for "cool gameplay mods" and picked: hang glider, elevators, sit on stairs/slabs, fast leaf decay, dynamic
lights, shulker previews, durability warning, horse stats, light level overlay, and a Litematica-style building guide
(allowed: ghost overlay + layers + material list, from uploaded .litematic files; not allowed: Easy Place, printer,
saving from the world, pasting). Config `mods:` (each has `enabled`). Season worlds only, except the durability warning.
- **Sit** (`Seats`): right-click a bottom stair/slab with an empty hand; an invisible never-saved item display is the
  seat (riding = sitting pose); sneak to stand (put on top), seat gone on quit/death/teleport/break/push/explosion.
  One player per block. Seat entity at +0.35 (a sitter's hips ~0.75 above their position).
- **Fast leaf decay** (`FastLeafDecay`): after a log breaks (hand or sneak-felling), scans at +8 and +50 ticks
  (vanilla needs ticks to spread leaf distances), loose leaves (not persistent, distance 7) break with normal drops at
  a random 10-40 ticks each (LeavesDecayEvent fired), ≤ 400 per log. Player-placed leaves never.
- **Durability warning** (`DurabilityWarning`): action bar at ~10 % uses left (at least 10) and at 3, soft bell. Every
  world (a warning isn't a gameplay change).
- **Horse stats** (`HorseStats`): looking at a horse-like mob within 8 blocks: speed (attribute × 42.16 blocks/s),
  jump (Minecraft wiki fit of measured heights; plain gravity overshoots), max health, owner / wild / llama slots.
- **Light overlay** (`LightOverlay`): holding a torch/lantern: particles only you see on spawnable spots within 10
  blocks (block light 0 + solid top + 2 free): red = any time (sky light ≤ 7), yellow = only at night. ≤ 300 a pulse.
- **Hang glider** (`HangGlider`): an item (paper base) with vanilla's `glider` + `equippable` (OFF_HAND) components:
  26.3 `LivingEntity.canGlide` checks every equipment slot incl. hands, so it is vanilla elytra flight, predicted by
  the client (smooth in the browser). Weaker than an elytra: rockets refused (`PlayerElytraBoostEvent`, not consumed),
  180 s durability, repairable with leather. Recipe: leather ×3 / stick string stick / stick. Model from the client pack.
- **Elevators** (`Elevators`, `core/ElevatorRules`): crafted (8 any wool + ender pearl → 2); placed = smooth stone with
  the elevator model on an item display (chunk-loader trick), elevators.yml; jump → nearest clear elevator above
  (≤ 64), sneak → below; teleport a tick later and the jump event is NOT cancelled (Paper puts a cancelled jumper back
  where the jump began, after us). Guarded like loaders; breaking returns the item.
- **Dynamic lights** (`DynamicLights`, `core/LightLevels`): server-side and fake. Every 2 ticks: players holding a
  light item (either hand), burning players and dropped light items within 32 blocks of a player are sources; the air
  (or still water: waterlogged) block at the head / item gets a client-only `light[level=n]` sent to players within
  64 blocks; moving on (or putting it away) sends the real block back. Only on a change of block or level; skipped
  where block light is already ≥ n. Nothing in the world changes (no farming/placing/breaking with it). Chosen over a
  client patch (LambDynamicLights-style vertex light): testable, works for every client, no TeaVM renderer surgery.
- **Shulker previews** (client `SmpTooltips`): a slot grid of the contents in the tooltip of any item carrying container
  contents (shulker boxes: 27 slots), vanilla's "x3 / and N more" lines taken out. Mojang-class patch on
  GuiGraphicsExtractor (already patched by webcraft): `webItemTooltipImage` in the ItemStack overload, and for container
  screens (they pass lines + image, not the stack) the hovered slot's item via `webHoveredStack` (SmpSlots, which can see
  the protected hoveredSlot). ItemStack/ClientTooltipComponent aren't in webcraft's patch manifest, so not hooked there.
- **Schematics** (gateway `schematics.py` + `nbt.py`, client `SmpSchematics` + `SmpSchematicScreen`): the
  player's own files (in the game since 2026-12-27, see § Schematics in the game), per player, ≤ 4 MB / 128³ / 4 regions / 50 each, vanilla block
  names only, stored as our own re-encoded NBT (no tile entities/entities). In the game: Options › SMP Settings ›
  Schematics…: "Place here" (corner at the block you look at), nudge, rotate, mirror, all layers / one, hide; ghosts are
  client-only block displays at 0.6 scale (Display setters are private: built through Entity.load from NBT) for missing
  blocks, red glow for wrong ones, right ones vanish; ≤ 2048 nearest within 24 blocks, re-checked ~6×/s; the material
  list (needed, carried, missing; whole build or this layer). Full-size translucent ghosts (Litematica's look) would need a
  renderer patch on a class webcraft doesn't patch: mini blocks instead. Nothing reaches the game server. Tests drive it
  through window.__smpSchemCmd / read window.__smpSchematic (only your own guide; no gameplay effect).
- **Dynamic lights vs shader packs** (owner: "make sure it doesn't clash with shaderpack lighting for torches"): packs with
  handheld lighting (Complementary: HELD_LIGHTING_MODE 2 by default; Miniature; both read heldBlockLightValue) light
  the holder's own torch themselves, for the holder only. The client reports it (SmpClouds.handLightFrame →
  window.__smpHandLight → smp-guard's /input report "handlight" → gateway inputs.py → the positions response
  "handlight" → smp-polish), and DynamicLights then leaves the holder out of their own fake light (others still get
  it; packs don't light other players' torches). MakeUp has no handheld light: it keeps ours.
- **/help** (`HelpCommand`, owner: "more themed to fit the server"): our own /help replaces Bukkit's yellow/gold pages:
  vanilla-style plain lines in the brand palette (Messenger help-*), no [SMP] tag, clickable topics (/help features,
  /help combat), content still from smp/config/help.yml (+ one-line command descriptions in config.yml help.descriptions).

## Client mods round: minimap + waypoints, zoom, look-at panel, AppleSkin, chat heads (owner, 2026-12-10)
- **Zoom**: vanilla 26.3 already has one (key.zoom: hold, scroll to adjust, smoother mouse) but unbound; SmpHud.bootOptions
  binds it to C the first time (options.txt), the player can rebind it. No zoom code of ours.
- **Keys** (Options › Controls › smp.cuzzilla.fun): B add waypoint, U "Map, waypoints & HUD" screen, Y minimap on/off
  (Xaero's keys; first M/N, which clashed with voice mute/deafen: the slow suite caught N opening the screen mid-test) —
  Options.webExtraKeys (Options patch), registered at WebMain boot before Options is built. Key codes must be the port's
  InputConstants (webcraft's codes aren't GLFW's: 66 came out as F9).
- **Vanilla keys that clash with ours are unbound once (owner, 2026-12-23):** 26.3 binds Friends to O (our ping) and
  Quick Actions to G (gun fire mode), and creative's Save Hotbar to C, where our boot binds zoom (owner kept zoom on C:
  no saving hotbars on the test plot). SmpLock.unbindVanilla clears all three on the first boot with the rule (localStorage
  `smp.vanilla-keys-unbound`), only while they're still on vanilla's default; a key the player sets later stays theirs.
  `test_configs.py::test_no_two_default_keys_collide` checks that no default key of ours meets another of ours, a vanilla key
  (outside F3 combos, pinned and checked against the port's Options) or a key another branch reserved (cars: H, K).
- **Look-at panel** (SmpLookAt, Jade-like, top-left: boss bars from signal drops / the finale own the top centre): block
  or mob + icon + only what the client already knows (growth %, composter/honey/cake/anchor levels, redstone power, note,
  your tool gets the drop or not; mob health but not players' — no PvP edge; baby).
- **Food bar** (SmpFood, AppleSkin-like): holding food flashes the hunger it restores and, as gold outlines, the
  saturation it adds (since 2026-12-26 never what you already have). Hud.webFoodOverlay right after vanilla's extractFood, same icon layout.
- **Minimap** (SmpMinimap; owner: "make sure players can't use the minimap as ESP"): north-up, top-right, one pixel per block, vanilla map colours + height/water shading from the
  client's loaded chunks (DynamicTexture, 8 rows a frame). Not ESP (one exception, made by the server: § Friends): reads only the top block of a column
  (WORLD_SURFACE) and the water under a water top, never entities (test_configs.py checks the source; test_client_mods
  checks a roofed diamond shows as roof and mobs/players leave no trace); a ceiling (nether) = "no map here". Waypoint dots, your arrow, coordinates.
- **Waypoints** (SmpWaypoints): per server + dimension in localStorage; B / U / death point (DeathScreen seen); drawn on
  the HUD by projecting through the camera (yaw/pitch/fov), so any distance works (client entities only exist in loaded
  chunks). Hud.webHudAlwaysRebuild while markers or the minimap show (webcraft's HUD cache would otherwise redraw them
  only once a tick); the minimap alone stays per tick. Phones (coarse pointer) start with the minimap off: the touch top
  bar is up there.
- **World map** (J; SmpWorldMap + SmpMapScreen, owner 2026-12-10: "a fullscreen map key that shows their waypoints and
  stuff like xaeros"): Xaero's uses M, which is voice mute, so J. A background scanner reads the client's loaded chunks
  (5×5 around you + a sweep of the view distance, 2 chunks every other frame) through SmpMinimap.packed — the same
  top-block reader, so the same not-ESP guarantee (test_configs checks the map classes read no blocks/entities of their
  own; the e2e checks a roofed diamond shows as the roof). Stored as vanilla map bytes in 128×128 regions, saved to
  IndexedDB `smp-worldmap` at most 5 s after a change, keyed by server address + dimension + the world's hashed seed (vanilla sends it
  to every client; ClientPacketListener.webSeed patch) so the test plot's map never shows in the season world.
  Screen: drag, scroll/−/+ zoom (1:16 … 8:1), Space/Me back to you, right-click drops a waypoint, J/Esc closes;
  waypoints drawn with names (off-screen ones pinned to the edge). Also a button in the U screen.
  Mouse buttons are the port's InputConstants too (LEFT = 1, RIGHT = 3, not GLFW's 0/1): use the constants.
- **Chat heads** (smp-polish ChatFormat, `chat.heads`): Adventure 5.2 player-head object before the name; 26.3 clients draw
  the face (our skins included). Its plain-text form is "[unknown player head]" (client logs, tests); Discord gets only
  the message text, unaffected.

## Chat bridge on the side servers (owner, 2026-12-10: "chat bridge doesnt work in kitpvp?")
- KitPvP + Season 0 chat now reaches #general, tagged `kitpvp` / `season 0`; #general reaches all three servers (bot
  RCON to smp, kitpvp, museum; a stopped one just misses the line).
- They post with their OWN secrets (AUD-019 part 2 kept): the bot accepts only `chat` and `admin` (owner DM, labelled)
  from them, never announcements/@everyone, drops, recaps or gallery posts (403). The bot already holds RCON for every
  server, so knowing the side secrets adds nothing it couldn't do.


## Saving a build from your own plot (owner 2026-12-27, docs/PLOTWORLD-PLAN.md § 5)
- Only from your own plot, never other people's builds, never the smp world. Blocks only (no chest contents, no sign text).
- Who owns a box is one interface (`core/schem/PlotOwners`); a server without an answer has no `/build` at all.
- Ownership is asked when ordered, every tick while reading and right before sending (`core/schem/SaveLine`).
- The main thread only copies chunks, one a tick; reading the copies, writing and sending happen on a worker.
- The gateway (`builds.py`) takes a save only with the plot server's own secret and only for a player whose game connection
  to that server runs through it right then. After that it is an upload like any other: parser, quota, attempts, one at a time.

## Browse skins and schematics (2026-12-30, docs/BROWSE-PLAN.md)
- Only the gateway asks other sites: fixed https hosts checked at every redirect, limits per player and in all, a site that failed three times rests a minute.
  Nothing about the player goes out. The client's CSP did not change.
- "Friends can copy: no" works on the next request: lists and files read the switch from the DB each time and the file is never cached by a browser. It can't
  stop somebody who copies the picture another way: every client must have it to draw the player.
- A schematic from MineMev is looked at before it is added; author and address stay with it. Zips and .schem files are not read (more to attack).
- Famous skins are our copies of one day and stay out of the public repo.
- All skins in sight are drawn in one picture: the game's own skin preview holds one texture per kind, so several in a frame overwrote each other.

## Schematics in the game, no website page (2026-12-27)
- Owner: "schematic uploading the same as the skins page, no separate tab in the website. with 3d spinning preview of selected schematic etc".
- The page is gone; `/schematics` sends a member into the game (a note instead when it is clicked inside a running game:
  a second game tab would kick the first). `POST /schematics/upload` (raw file, `X-Schem-Name`), `DELETE /schematics/<id>`,
  `mine.json` and `file/<id>.nbt` answer JSON or files, with the guards the page had. The upload path stayed, so nginx's
  5 MB rule for it did not change. A tab with the older client keeps listing and loading.
- "Save as file": `file/<id>.litematic` is made on request from the stored NBT as a Litematica version 6 file (newer
  Litematica reads older versions, not the other way round). What an upload lost (chest contents, sign texts, entities) is not in it.
- Picking a file only previews it; the placed guide stays until "Place here".
- The preview (`SmpSchemView`) uses the game's own block, fluid and block entity models, made once in 4 ms slices and
  kept on the graphics card. A flood fill from the box's edge leaves out what is sealed in. The size is counted before
  building: over 32 MB (8 MB on phones) it is built in half, quarter or eighth detail (n×n×n blocks as one big block, the most
  common one) and says so on screen. A coarser whole build tells more than an exact piece of one. See-through faces are
  ordered per 16-block section as it turns. Everything is freed when the pick changes or the screen closes.
  Measured (desktop, 60 Hz): a full 128³ landscape builds in 1.2 s, 14 MB, no frame over 25 ms; everything given back.
- No drag and drop: the client blocks dropped files on purpose (lockdown), the Skins screen has none either.


## Browse schematics (2026-12-30, live since 2026-12-31)
- Schematics screen, "Browse...": tabs MineMev and Friends (`SmpBrowseSchem`), then a look at the build before it is added (`SmpSchemDetail`):
  3D, size, warnings, materials with what you carry. Gateway: `browse_schem.py` (sources, shares), on `browse.py` (limits, cache, the way out).
- Every file and picture from outside is unpacked in its own process (`browse_work.py`: one job at a time, nice 10, 768 MB, 30 s), so a hostile
  file can end that process and never the gateway. Players get our own re-encoded copy.
- Only `.litematic`: zips and `.schem` are refused with a reason. Old block names become today's in browsed files only, not in uploads.
- Sharing is off by default; only whoever added a build can share it (a taken copy can't be shared on). Friends see a random share id, never the
  schematic's own. After "Stop sharing" the answer is the same 404 as for a build that never existed. Copies friends already took stay theirs.
- The site's own link and author stand on every post. `BROWSE_OUTSIDE=0` switches everything outside off; friends' builds go on working.

## Member uploads: own worker, one at a time, files kept through restores (2026-12-13)
- Screenshot and schematic decoding runs on one dedicated worker thread (`smpgate/uploads.py`), never asyncio's default
  executor: that one also resolves the proxy's address for every game connection.
- One upload in flight per player and kind; the quota is checked and the result stored under that hold. Refused files
  count toward an attempt allowance (schematics 30/h, screenshots 30/day) next to the existing limits.
- The NBT reader has a tag budget (walked and kept) and walks, without keeping, the parts we drop anyway (tile entities,
  entities, ticks, preview image). Block states must be a real long array. A schematic's regions together must fit
  the same 256-a-side / 128³ box the client allocates, near the origin.
- Schematics are mirrored in the gateway backup like screenshots (deleted ones kept 14 days). `players forget` deletes
  the player's screenshots, schematics and skin itself; there is no startup sweep of schematic folders, and screenshot
  files without a row are set aside in `swept/` for 14 days instead of deleted. So restoring an older DB copy never
  costs newer files, and `restore-gateway` copies back any screenshots/schematics missing from the volume.

## smp-polish fix round (owner answers, 2026-12-13)
- **1.8 knockback**: Paper raises a melee hit's normal push as `ENTITY_ATTACK` (not `DAMAGE`) whenever the hit has a
  direct entity; only the strength tells it from the sprint/enchant extra push (hurt = 0.4 × (1 − resistance)). Both now
  get their 1.8 vector. Projectile hits take the 1.8 hurt push too; the rod bobber's push stays with the rod handler, and the
  bow boost's self-hit has no push (the boost sets the velocity).
- **Flat 1.8 armour is player-vs-player only** (owner): mobs, explosions and the mace smash use vanilla armour, so endgame
  PvE isn't trivial.
- A weapon's 1.8 tag includes the item type: smithing diamond → netherite re-applies the netherite numbers. A sword block
  no longer adds vanilla's shield bash. The bow boost checks the block under the feet on the server, and a shot cancelled
  later (arena safe zone) launches nobody.
- **Elevators link only to the same placer's elevators** (owner), never through bedrock (the Nether roof), and skip a
  landing with lava, fire, cobweb, powder snow, berry bushes or wither roses. Elevators placed before this have no placer and
  keep linking to each other. There is no "trust" list: that would need a player command, and players see vanilla only.
- **Signal Drops**: a missed evening carries the slot to the next evening (owner), never outside the window; none in
  museum mode (a live pod goes quietly). Pod displays left in an unloaded chunk are swept when its entities load.
- **Welcome**: three things plus a click to `/help features` (owner); the full list lives in /help. Side servers' /help
  has its own short index.
- **Launch** archives the test-phase screenshots (`smpgate.cli gallery-archive`, Discord posts stay; owner) and wipes
  every smp-polish data file except the flairs and the Season 0 archive; a test fails if a new data file isn't classified.

## Discord slash commands (owner, 2026-12-05)
`/online` (who's on the smp, the arena and Season 0), `/season` (day n of the season), `/stats [player]` and `/map` (links).
Replies only the asker sees (ephemeral), so #general stays clean. Data: RCON `list` on each server and the gateway's
`/internal/summary` (shared secret). Formatting is pure and tested (bot/smpbot/commands.py, bot/tests).


## Leftover ideas, batch J (owner said yes to each, 2026-12-14)
- Touch/pad held attack re-hits every 500 ms, the server's hit window: as fast as a perfect clicker, never faster.
- SMP ↔ arena chat in game, both ways (the bot relays it with `smppolish fromserver <smp|arena>`, tagged, shown with
  Bukkit.broadcast so it never echoes). Season 0 stays out. `/stats player:` autocompletes from the stats summary.
- Shared waypoints are plain chat (`[wp] name: x y z overworld`); every client keeps the newest 5 and U offers them
  (same dimension). Nothing on the server, nothing a non-smp client can't see in chat anyway. Read through upstream's
  `ClientPacketListener.webChatReceiveHook` (free: mods are locked out), set every frame, never swallows a line.
- Schematic footprint outline (12 thin block displays, no x-ray), "next missing block" arrow within 64 m, materials
  "still to place" + stacks; waypoint range + nearest-first list; world map forget (here / all, asks twice) + size
  readout; look-at note names + horse speed/jump (same maths as smp-polish HorseMath).
- Paper 26.3 #277 (fixes only). One random-order e2e run (pytest-random-order, module buckets); not the default.

## "The game closed by itself" tip (owner, 2026-12-14)
- Browsers don't tell a page it crashed, so client/smp-crash.js infers it: a localStorage record per game page (beat
  every 2 s, "hidden" while in the background), removed on pagehide. On load: a record < 3 min old, not hidden, whose
  page doesn't answer on BroadcastChannel "smp-alive" within 0.7 s = died → card (center, OK button) with the fixes:
  close tabs/apps, lower Render Distance, iOS home-screen app → remove and add again, else restart the phone.
- Hidden pages don't count: iOS closing a background app to free memory is normal, not something to fix. Safari
  < 15.4 (no BroadcastChannel): only records whose beat stopped > 5 s ago count. Off in automated browsers unless a
  test sets window.__smpCrashTest. Client-side only for now (nothing reported to the server).

## Phone keyboard for the game's text boxes (owner, 2026-12-14)
- iOS opens the keyboard only for a page field focused inside the tap, and not for the invisible 2 px field: SmpTouch
  publishes the open screen's EditBox / MultiLineEditBox rects (window.__smpFields), and a tap on one shows the hidden
  field as the chat-style bar at the top, focused in the touchend; a tap elsewhere in the menu puts it away. The bar
  also keeps what's typed visible (bottom-of-screen boxes are under the keyboard). Signs and books: Keyboard button.

## Guns (owner, 2026-12-14)
- Owner's past gun servers failed on clunky feel, balance (a pistol killed a wither), resource-pack consent and silly
  recipes. We own client + server, so: TaCZ's default gun pack assets (CC BY-NC-ND 4.0: used unmodified, credited,
  non-commercial) drawn by our own Bedrock geo/animation player in the client, client-predicted firing,
  server-authoritative lag-compensated hits in smp-polish, all numbers in one server config sent to clients (tuning
  without a client push). The TaCZ mod itself can't run (NeoForge vs Paper + webcraft).
- Owner answers: guns in survival from day 1 (balance signed off on the deathmatch server before launch); the owner
  picks a downloaded deathmatch map (scripted arena until then); grenades yes but never break blocks; rocket launcher
  deathmatch-only. Not on kitpvp (keeps its 1.8 identity) or the museum.
- Plan and spike notes: docs/GUNS-PLAN.md.
- 2026-12-15: owner signed off the balance on the deathmatch (recoil +30 % over the first numbers: guns.recoil-scale
  1.3) and guns are ON on the smp: `guns.enabled: true` is the default (the smp's own polish.yml is private), the museum
  and KitPvP switch it off in their public polish.yml (test_configs pins all four). Survival crafting as built: the
  Gunsmith's Bench (any fletching table), parts by tier, ammo + grenades from it, wear + bench repair, gunfire draws
  monsters. The RPG-7 / M320 stay deathmatch-only (tier dm). Owner review of the survival side next.
- Survival crafting (2026-12-15): the Gunsmith's Bench is ANY fletching table (vanilla gives it no screen, so nothing
  is lost and no custom block has to be tracked). Its menu makes parts (barrel, receiver, stock, precision parts,
  netherite mechanism) and guns; a gun = its tier's parts + its class's extras (config `guns.gunsmith`, pinned by
  GunsmithRulesTest: tier 1 overworld iron, tier 2 needs the Nether, tier 3 netherite, a higher tier of a class
  always costs more). Parts are tagged iron nuggets with a vanilla item look (no client change), guarded like guns and
  ammo; only untagged items count as materials. Ammo stays a crafting-table recipe (gunpowder is the gate).
- Survival gun balance (owner 2026-12-21, from docs/GUNS-SURVIVAL-REVIEW.md): the Kar98 moves to tier 2 (a day-1
  rifle one-shot unarmoured players at 220 blocks; damage kept), the netherite mechanism needs a full netherite ingot
  (tier 3 should feel like netherite gear), repair scales with tier (t1 barrel + 2 iron; t2 + 2 quartz; t3 + 1
  diamond), rifle rounds 5 per craft (an LMG magazine was 25 creepers). Durability unchanged (800/1200/1600).
- The Gunsmith's Bench is its own block (owner 2026-12-21, replaces "any fletching table"): smp-polish `GunBench`, a
  tagged polished-deepslate block with our own look (client/icons/make_bench.py: steel worktop, vise, a green
  crosshair, walnut cabinet; original art, tracked; shown on an item display around the block like the chunk loader,
  so it needs the client build that embeds the icon pack). Recipe (recipe book, discovered on join): iron / redstone /
  iron, iron / crafting table / iron, 3 logs of any wood = 4 iron + 1 redstone, about what a tier-1 gun's parts
  cost, so the bench is a small first step and never the gate (tier 1 already needs 7 iron). Polished deepslate:
  no screen of its own, can't burn, mined with a pickaxe, not a beacon base. Bench positions live in each chunk's
  persistent data (restarts keep them); explosions, pistons, fire and mobs can't move or take one; breaking one drops
  the bench item (never plain deepslate, nothing in creative); the item can't be crafted or stonecut into slabs
  (SpecialItems). A record whose block is gone (/setblock, /fill) is dropped when its chunk loads.
  Transition (guns are already live on the smp test world): until the season starts, a fletching table still opens
  the menu (config `guns.gunsmith.fletching-until-season`, default on), and the first time a player uses one they get
  a one-time hint that the bench is its own block now and fletching tables go back to normal at the season start.
  From the season start (season.start in the private polish.yml) fletching tables are vanilla. Chosen because the
  season world is a fresh survival world anyway: no one loses a placed bench mid-season, and the test world keeps
  working until it's retired. Discovery: recipe book, the item's lore, hint `gunsmith` on the first gunpowder or gun
  item picked up ("craft one: it's in your recipe book"), hint `gun-bench` on crafting/placing it, /help guns.
- Feel (2026-12-15): manual-action guns cycle their bolt/pump after each shot (TaCZ "bolt" animation), tube-fed guns
  (M870, SPAS-12, M1014, Kar98k) load round by round on the server too (core/ReloadPlan, TaCZ's timings) and a
  shot with rounds in ends the reload (CoD). Cases eject in first person (TaCZ shell models + physics; the revolver
  doesn't eject). Near misses crack and whizz past you (synthesised: TaCZ has no fly-by sound). The animations'
  camera bone shakes the view (half while aiming).
- Wear + grenades (2026-12-15): guns wear (vanilla's durability bar, never break, repaired only at the bench: a barrel
  + 2 iron) so ammo isn't the only running cost; grenades never touch blocks (our own damage, not a vanilla explosion),
  the flashbang is a client white-out sized by facing + distance (GrenadeMath), with Blindness as the vanilla fallback.
- The client backports upstream webcraft `adac51e` (renamed translation keys vanishing once any pack adds lang
  entries: raw item names in creative search, owner screenshot 2026-12-14) instead of moving the pin.

## Sprint key (owner, 2026-12-20; changed 2026-12-22)
**Now (owner 12-22): Ctrl everywhere, like vanilla.** X clashed with vanilla's Load Hotbar Activator and Toggle Improved
Transparency. Anyone our code had moved to R or X goes back to Ctrl once; a key a player picked stays. Ctrl+W in a
window: the leave-page prompt (in a world) catches it; in fullscreen the keyboard lock takes every key except the
Windows keys (and Print Screen), so browser shortcuts go to the game and the Windows key reaches the system again
(owner 12-22: "just make it disable the browser hotkeys"). Earlier: R (collided with reload), then X outside fullscreen
and Ctrl in it. localStorage `smp.sprint-key` holds the key we set last: anything else in the options is the player's
own pick and stays.

## Server links to our own pages (owner, 2026-12-22)
A link to one of our game pages (`/`, `/game/`, `/kitpvp/`, `/fps/`, `/season0/` on the page's own origin) switches THIS
tab on every device (SmpHop disconnects first, then location.replace): a new tab piled up and kicked the old one (newest
tab wins). Other links: a new tab on a PC, the "open" button only on touch screens. window.open's null result
means nothing on a PC (the auth vault forces noopener, which always returns null), so it's no longer read as "blocked".

## Deathmatch round end (owner, 2026-12-20)
10 s without guns or damage, winner + own score on screen, loadout menu usable. Dead players are respawned, never healed:
healing a dead player leaves a ghost that can't die again.

## Deathmatch respawn screen: pick before spawning (owner, 2026-12-21)
Against spawn-trapping (killed while choosing, the menu lost): like CoD's respawn screen. Dying, joining and a round's end
leave you WAITING: hidden from everyone (Paper hidePlayer: no model, no collision, also gone from the others' tab list
for those seconds), can't be hit or hurt (not even by /kill), can't shoot or touch anything, frozen where you died and
turned to face whoever killed you, the loadout menu open on the page you had. Picks there are simply yours when you go
in. You appear only when you click DEPLOY: six green slots across the bottom row, each named "▶ DEPLOY · 7 s" with
the seconds as the stack count (wide so nobody misses it, and still visible where Minecraft's first-visit "Move with
WASD" toast covers the right edge), the title "Pick a gun, then click DEPLOY ▼" and the action bar "click DEPLOY ... or
wait 7 s" (seen under the menu on tall screens) or after
`fps.deploy-seconds` (10). The spawn is picked at that moment, as far as possible from everyone on the map; then the
usual 2 s protection. A closed menu comes back with any key or click. During a round's result Deploy is grey and
everyone deploys together when the next round starts. A joining player's menu opens once their client has the world
on screen (PlayerClientLoadedWorldEvent): a screen sent while it still loads can be lost. Their deploy timer starts
then too, so a slow phone doesn't get dropped onto the map before it has seen the menu.
- **Camera: where you died, not an overview.** You see only what you saw then: no flying through walls, no view of the
  whole arena to plan around; the menu covers most of it anyway. Joining (or a death out of the map): a spawn point.
- **Not spectator mode:** the server ignores a spectator's clicks in a menu (checked in Paper 26.3), so the menu
  couldn't work there. Adventure mode, hovering with zero speed, instead.
- **The title doesn't count down:** a new title means reopening the screen, and every reopen throws a gamepad's
  cursor back to the middle (SmpGamepad). The countdown is on the DEPLOY row and in the action bar instead.
- **Voice: muted both ways while waiting.** smp-polish leaves waiting players out of the voice position feed, like
  dead ones, so the gateway neither sends their voice nor gives them anyone's (no gateway change). Not hearing others
  is on purpose: footsteps and callouts near your death spot would be intel from off the map. For up to 3 s after
  dying (the gateway's staleness window) the last position still counts, as on any death screen.
- **Idle players are never put on the map by the clock (owner 12-22, AFK = free kills).** The deploy clock only runs for
  someone who is there: they pressed or clicked something in this wait (a key, a click in the menu, closing it, turning
  the head), or within `fps.idle-seconds` (30) before it, i.e. they were fighting until they died. Anyone else waits
  out of sight with "▶ DEPLOY" and "when you're ready" (no number) until their first touch, which starts the full
  `deploy-seconds`. The same at a round's start: everyone who is there goes in together, an idle player stays out.
  A fresh join is always idle (nothing touched yet), so the clock never runs before the player has done something.
  Worst case for an AFK player: one more auto-deploy right after their last input, then never again.
- **Phone's first visit: the voice question no longer races the deploy clock (skeptic sd).** The voice-choice dialog
  covers the loadout on a phone's very first visit (shared localStorage: only when the deathmatch is the first page they
  ever open). Fixed by the rule above, not in the client: the dialog's taps never reach the game, so no clock runs
  while it is open, and the loadout is still there when it closes. Rejected: (a) pausing the timer while the dialog is
  open needs a new client → gateway → server signal (and a client could claim it forever); (b) asking only after the
  first deploy puts a modal over the screen the moment the player is visible and shootable.
- **The welcome: the whole thing once, one line after (owner 12-22).** `fps-welcome` (5 lines in chat) on a player's
  first join ever (remembered in data.yml like the hints: `Hints.firstTime`, not switched off with the hints); every
  later join `fps-welcome-short` ("pick your guns, click DEPLOY · /help deathmatch"). The fps server got its own
  help.yml (index + Deathmatch + Guns pages); before, /help there was an empty header.

## Side servers link back to the smp (skeptic sd, 2026-12-22)
The pause menu's Server Links on the deathmatch, the arena and Season 0 start with "smp.cuzzilla.fun (back to the smp)"
(`side-server-links` in config.yml, the site's front door, which sends a member straight into the game); before there
was no way back but editing the address. The smp itself doesn't show it. The smp's /help servers page says so.

## Armored elytra (owner, 2026-12-20)
Smithing table: netherite ingot + chestplate + elytra; grindstone + 5 levels splits them. The elytra is stored whole in the
chestplate's data, so nothing is lost either way. Flying wears the wings, not the plate; their own Unbreaking and
Mending count; worn-out wings stop flying until repaired. A broken chestplate gives the elytra back.

## No quality shortcuts (owner, 2026-12-20)
Our own approximation of scope rendering wasn't usable and ended up replaced by a port of TaCZ's. From now on a feature is
built in full the first time; if a part can't be, that is said before a substitute is built, not after.

## Gun actions are TaCZ's own (2026-12-20)
The client runs TaCZ's animation scripts and timings instead of our reading of them, with one rule book for what may
interrupt what (docs/GUNS-PLAN.md § Actions). Reload, draw, aim and bolt times are therefore TaCZ's per gun (generated
`gun-actions.yml`); damage, rate of fire, magazine sizes and recoil stay ours (config.yml). The Lua scripts and all art
stay in the private gun pack, never in this repo.

## Scope glass is see-through at the hip; attachments give half back (owner, 2026-12-20)
The one place the optics leave TaCZ on purpose: its scopes are solid dark glass until you aim, ours are
lightly tinted and show what is under the crosshair, up to 2x (`SmpLens`). TaCZ's lens effect (bent edge, fringes,
vignette, tint) covers all of that glass, not only the part the aim circle has opened (2026-12-21): the see-through
glass is ours, and a seam inside it would look like a fault. Its outline map is TaCZ's 512 cells, half on a weak GPU,
where the flood is most of the cost. Measured with `test_lens_bench` (gl.finish timing, sighted in through the 8x):
real GPU ≤ 0.4 ms at 512 for every case; software renderer ~80 ms at 512, ~26–49 ms at 256, ~16 ms without an outline
(noisy: machine load 17–33 during the run). 256 and 512 look the same on screen, so the weak-GPU half costs nothing visible.
Removing or swapping an attachment in survival returns half its materials, each rounded down (`guns.attachments.refund`).

## Thermal sights show their picture at the hip too (2026-12-21)
TaCZ draws a thermal optic's heat picture only while aiming (its glass is dark at the hip). Ours shows it whenever
the glass shows anything (see above): a thermal device's screen is a screen, and a normal picture there would switch to
heat colours halfway through raising the gun. The mask pass therefore runs whenever a thermal optic is held in first
person, not only while aiming; it is one extra draw of the visible living things. Everything else is TaCZ's: which
optics, which things are hot, the palettes and grain, walls hiding heat.

## Lucky blocks: a gamble that feels good, like CS2 cases (owner, 2026-12-21)
"Addictive but not necessarily worth it, like CS2 cases." The average return stays below the recipe's worth (~63 %,
kept between 50 and 80 % by `LuckyTableTest`), so lucky blocks are never an income; the fun is the opening: a ~1.8 s spin
with slowing ticks, a near miss (the tier above flashes last), a tier reveal in CS2 colours (common grey, uncommon blue,
rare purple, epic pink, jackpot gold; traps red) with a sound per tier, and jackpots the whole server hears. The odds stay
honest: rolled at the break before the show, published in config.yml, `/help lucky` (a test keeps it equal to the table)
and `/smppolish lucky`. The tier colours are the one place off the brand palette (`<tier-*>` tags, BRANDING.md).
Traps change blocks anywhere (owner), but never what other features guard. What a trap digs (pit shaft, lava ring)
is deleted, built blocks included (owner 12-22: "delete like before"; the skeptic pass had made built blocks drop, reverted). Table + rules: docs/LUCKY-PLAN.md.

## Lucky block reel: like opening a CS2 case (owner, 2026-12-26)
The opener's own client shows a strip of items rolling past a marker: half a second of standing still
with one unlock sound, then 6 s of rolling ("like cs2", owner 12-27). For everyone else the block spins as long.
Server `LuckyReelNet` (smp:qol 11, feature bit 8192) and `core/LuckyReel`, client `SmpReel`. A client without it, or with it
switched off (SMP Settings, Map/waypoints/HUD), opens as before. Nothing of Valve's is used: Minecraft sounds, our drawing.
- **The numbers are the real one's, measured** in two 60 fps clips and read from the game's public UI files: 38 items, the
  result the fourth from the end, 31 items of way, the marker stops anywhere in the middle 80 % of the result, never on purpose
  in the centre. What is left of the way shrinks like (1 - t)^2.45 (measured 2.4 to 2.55; the stylesheet's own bezier is not
  what is on screen). One tick for every item that passes, about 13 a second at the start.
- **The filler:** every item but the result is rolled on its own from the same table, with the same odds, as the result.
  So the strip shows traps, blues and golds as often as they really come, and gold beside the marker is plain luck: nothing is
  staged, unlike the block's glow (its last flicker is the tier above). CS2 never shows a gold on the strip unless it is won; ours may (owner),
  at its real 3 %. Gold is one emblem on the strip; what it is comes with the reveal.
- **The result is owed, not scheduled** (`core/LuckyDebts`, `owed:` in lucky.yml). One file write forgets the block and notes the
  result; it leaves the file when it is handed out. Quitting, switching servers, dying, /stop and kill -9 only make it wait for
  the opener (dropped beside them, 3 s after they join). If a crash rolled the world back and the block is there again, the debt is
  void: one block, one result. Until it is paid no other lucky block opens for that player.
- **Knowing it early is worth nothing.** The strip has to show the result before it lands, so a modified client could read it up
  to ~3.7 s ahead (it is sent 0.4 s before it can roll into view; anyone sees it come in after that). So a trap can't be dodged
  instead of being kept secret: it springs when its opener stands on solid ground, however long that takes. Leaving, a boat, a ladder, water or a
  jump only postpone it. The roll has a secure random generator of its own; the filler uses another, so the one says nothing about the other.
- **Never in the way:** it is a HUD piece above the crosshair. The opener can walk, fight and open menus; Enter, a tap on it or d-pad
  down skips to the same result. Traps leave half a second after the reveal to read it.
- **Everything about a result is rolled with it** (`core/LuckyPick`, 12-27): amounts, which tool, discs, ammo kind, grenades, tier, car
  part. The debt keeps it ("tool:diamond_axe", "diamonds:13"); tile, card, chat and payout read it. Before, the card always
  showed a pickaxe and the payout then picked one of four tools. A debt from before that gets its details when it is paid.
- **Red means trap here, the best tier in CS2:** so a trap's bar is hazard tape, on the tile and on the card, and the card says what
  became of the diamonds ("your diamonds. now coal"), with the colour draining out and a short shake.
- **How big the moment is follows the tier:** a jackpot card is half as big again, stays 4.6 s, with rays, a breathing border and one gold
  flash across the screen; epic is a lighter version (3.4 s); the rest stays plain (2.6 s) on purpose. The game's "Hide Lightning
  Flashes" switches every flash off, "Distortion Effects" turns the shake and the rays' turning down.
- **No motion blur:** at 60 fps the strip moves 0.19 of an item per frame at its fastest (0.27 at worst), so nothing flickers or seems to run
  backwards; measured 12-27, 17 ms median, 25 ms at the 99th percentile. A blur would only cost sharpness.
- **On small phones the strip lies over the stick's side of the screen too:** a tap on it skips there as well, a push still walks.
- **Loudness by numbers** (ffmpeg ebur128, loudest 0.4 s at our volume and pitch, LUFS): tick -34, unlock (vault, at 0.8) -26,
  trap -18 (being hit -20, a zombie -18), common -28, uncommon -26, rare -14, epic -16, jackpot -10 (an explosion -10). The totem at full
  volume was -7, louder than an explosion.

## Hand radios (owner, 2026-12-21)
A craftable radio (smp-polish `Radios`, recipe: lightning rod over iron / redstone / iron, iron / copper / iron) on an
open channel 1-99. Built on proximity voice: smp-polish adds `rtx`/`rrx` to its 5 Hz position post, the gateway relay
(`voice.py`) sends radio frames (`0x02 ch name codec seq payload`) and the client plays them through a walkie-talkie chain.
- **Talk = held (main hand wins, else off hand) + push-to-talk; listen = carried anywhere in the inventory.** Holding
  is the deliberate act, so a radio in the bag never broadcasts by accident; a radio on your belt still plays, which is
  what a real one does and what lazy players expect. Up to 4 carried channels are heard (the plugin caps it; the gateway
  takes at most 8 from a row), 40 listeners per call.
- **The server decides, never the client:** channels come from the items smp-polish sees; the client only renders.
  Season worlds only (off in kitpvp, fps, museum: empty qol worlds), not for spectators or the dead.
- **Someone in earshot hears your real voice only, no radio copy on top** (no echo; it also keeps deafen/mute and the
  per-player volume the single control). "In earshot" for this is 24 blocks (back to the voice at 24, to the radio past
  28), not the 48-block voice range: the real voice fades to nothing at 48, so a channel mate 40-52 blocks away heard
  neither (hard-test phase 2026-12-22; **owner confirmed 12-22: keep 24**). Past that line they get the radio instead of the voice, never both.
- Volume is independent of distance (Options → SMP Settings → Voice → "Radio volume", × that player's own volume).
  Sound: 350 Hz-3.2 kHz band, presence bump, soft clipping, a faint hiss under a call, a squelch click as a call opens
  and a "kssh" as it closes; the talker hears their own click.
- **Open channels, no locks, no listener count** (owner: anyone on the number hears it; part of the fun is not knowing).
- Tuning: right-click (sneak-right-click on a chest/door etc.) opens a 9-slot dial: −10 −1 [radio] +1 +10, wrapping.
  The channel is on the item name ("Radio · CH n"), its lore and the HUD pill.
- Discovery (owner: friends need it spelled out, never in their face): the recipe is in the recipe book from join, lore
  says what to do, a one-time hint on the first craft or pickup, a one-time "that was <who> on your radio" the first time
  someone calls, the HUD pill ("radio CH n · hold V to talk"), and the /help social line.

## Mailboxes (owner, 2026-12-21)
A crafted mailbox block (iron + a barrel + a wooden fence, in the recipe book) you place at your base. Anyone else
right-clicks it: a dialog takes a short letter (256 characters, 8 lines; it arrives as a written book "Letter from X")
and then a 9-slot parcel screen with a Send button, or the letter goes on its own. The owner gets a ping when mail
arrives and a "you've got mail" line on every login until they open it, and only they can take mail out.
- **The mail belongs to the player, not the block.** One mailbox per player (it's where friends find you); breaking it
  (only its owner can) gives the item back (a drop only they can pick up: the friend standing beside them took it
  about one break in three, 2026-12-22) and the mail waits; placing it again moves the mailbox. So "breaking it while
  full" can neither drop nor lose anything. 27 slots; a send that doesn't fit is refused whole (all or nothing).
- **Underneath it is plain smooth stone**, not a container: hoppers, comparators, droppers and the Crafter see nothing.
  The look is the item-display route of the chunk loader (`smp:mailbox`, `smp:mailbox_full` with the flag up while
  there's unopened mail) and a "✉ X's mailbox" label. Explosions, pistons, fire and endermen can't touch it.
- **Dupes:** the parcel's items go back to the sender when the screen closes (Esc, quit, death, the mailbox going away);
  Send empties the parcel in the same tick the items go in; the owner's screen is take-only and one live view per owner
  (the /vault pattern); the file is written right after every send (takes: at most 2 s later) and the players' data is
  saved with it.
- **Season worlds only** (qol.worlds): not in the museum, the arena or the deathmatch.
- **Discovery** ("my friends are pretty stupid… advertised properly but not too in their face"): recipe-book entry, one
  line of lore on the item, a one-time hint after 20 minutes of play ("craft a mailbox so friends can send you stuff"),
  one after crafting ("put it down at your base"), one after placing ("friends right-click it…"), the sender's
  "delivered" line, and /help social. Each hint once, ever (e2e checks it).
- **No Discord ping.** A DM or channel post would leak who sends what to whom outside the game and add noise to a
  server that isn't ours; the login line already covers "while you're away". Could come later as an opt-in DM, only
  if the owner asks.

## First visit waits for the gun pack (owner, 2026-12-21)
A first visit used to start the game at once, load every resource, then load them all again when the 35 MB gun pack
arrived ~seconds later (the world was already on screen): ~1 GB renderer / ~430 MB heap at the peak on an iPhone-sized
page, the biggest memory moment of the whole client. Now `SmpPacks.beforeBoot` (WebMain: `WebSaves.restore(() ->
beforeBoot(() -> boot(canvas)))`) holds the boot screen until the pack is stored, so the first resource load already has
the guns and there is no second one.
- The boot screen says what it's doing: "downloading the guns… 12 / 34 MB · first visit only" with its bar following the
  download (streamed into one buffer of the manifest's size: progress, and no second copy of 35 MB).
- Never a trap: a failed download starts the game at once, a slow one after 60 s (the boot screen's own give-up is
  90 s) or 15 s with no bytes; then the pack keeps downloading and loads in the world, as before. Later visits (pack
  stored) and new pack versions go through the same path: no wait when stored, one load when not.
- Hard-test pass 12-22: the download is given up after 2 min without an answer or 30 s without a byte (not 2 min for
  the whole file: slow lines never finished it); a failed or corrupt download is tried again in the same session
  (twice, 20 s apart; the pack then loads in the world); an update of a stored pack says "updating the guns… · one
  time". A crash or freeze of the smp ends in the waiting room, never on a disconnect screen (smp-return: Velocity's own
  "internal server connection error" is a crash, three unanswered pings in a row are a freeze).


## Cross chat everywhere (owner, 2026-12-21)
"Cross chat should work everywhere, including deathmatch and season0 and any other side servers we make." Game chat said
on any game server now shows on every other one, tagged with where it came from (`[smp]`, `[arena]`, `[deathmatch]`,
`[season 0]`); it was smp <-> arena only since 12-14 (Season 0 and the deathmatch reached Discord only). The bot keeps
one list of servers (`SmpBot.servers`: event label -> tag + RCON); smp-polish accepts any short lowercase tag
(`DiscordRelay.SERVER_TAG`, `_` shows as a space), so a new side server is one line in the bot plus its RCON + event
secret. Discord <-> every server is unchanged. Also fixed: the bot logged every relayed line as "refused" (RCON hands back
the broadcast's console echo); only the plugin's "refused: ..." answer counts now.

## Cars: the registry is the only save (2026-12-22, supervisor ruling)
- A survival car's entities are not persistent: `cars.yml` (SafeYaml, atomic) is the only record, and a placed car is
  stood up from it when its surroundings load. One save path means a backup, a crash or a cloned chunk can never bring
  back a second car; the price is that the file must be written before anything is handed over (it is, in the same tick).
- Items carry only id + generation; what the car is worth lives in the registry. A stale copy turns to "car wreckage".
- Items owed (`owed`): set before an item is handed over, cleared once the player's data or the mail with it is on disk;
  still set at the next login = they get it then, one generation on.
- A car that comes back (void, walled in, an admin restore) goes into its owner's mailbox when they have one (with a
  letter), else to their inventory now or at their next login.

## What the server trusts a client for (hard-test phase, 2026-12-22)
A member can join with a modified client (CLIENT-1), so every new feature was read for what it believes. Changed:
- **Fire rate: the slack is time, not shots.** The bucket banked whole shots, so a paused bolt-action held a second
  round and two sniper shots could land in one millisecond (from one rifle or two). Now: at most one shot plus
  `guns.burst-ms` (300) of the gun's own rate. Guns at 200 rpm and up are judged exactly as before; an honest shot may
  still arrive 300 ms early on any gun (GunMathTest proves both).
- **An option, not built (2026-12-28): forgive a short hitch.** Shots held up by a hitch arrive together and the third is
  refused. An early shot could be let through as a debt that the next shots pay back: the average rate stays the same.
  Worked out for the M249: 200 ms of debt lets nearly every burst through a 250 ms hitch, and a modified client could
  then land 4 rounds at once instead of 2 (pumps and bolt-actions: still 1). Only if real lag spikes refuse honest shots;
  the one hitch we know of is gone (docs/HISTORY.md, block state table).
- **Where a bullet starts.** The client's eye is used when it is within `guns.eye-tolerance` AND no block stands
  between the server's eye and it; else the server's eye. Not refused: a shot that was honest after all still fires.
  An honest client's eye is where the server has it (same packet stream, in order), or a pose change / a ride away.
- **Deathmatch: waiting from the join itself**, not a tick later (they rejoin holding the guns they left with).
- **/trade and a server stop:** both offers go back in `onDisable` (they sat in the screens and were lost).
- **Cross chat:** names and messages from a side server lose control characters before they become an RCON command.
Left as they are, on purpose (cheats that need a modified client and that a tighter server check would not stop, or
that would cost honest players): the "aiming" flag of a shot (the server has no ADS state; sprinting and jumping still
force hip spread), draw time after a slot switch, an eye up to 1.5 blocks off in open air (over cover), the 25°
aim tolerance, a shot while a server screen is open, rewind by a ping the client inflated (capped at 200 ms).
For the cars: a passenger's eye lags the server's by the ride's speed × (ping + interpolation), so `eye-tolerance` 1.5
refuses honest passengers of anything fast; widen it for passengers there (the block check above still holds).
  Done: riders get `SurvivalCars.eyeSlack` (1 + speed × (0.15 s + ping)) on top, the block check unchanged.
- **Servers without a permission plugin** (arena, deathmatch, Season 0) only took Bukkit's and Paper's own commands out
  of the tree a player is sent: `/plugins` and `/version` were invisible but ran. smp-polish now denies each non-op the
  same nodes `./ops.sh perms` denies on the smp (one list, `test_configs` keeps them equal), so they answer like a
  command that doesn't exist.

## Custom menus survive being opened again while open (cars-audit finding, 2026-12-22)
Opening the same Inventory for someone who already views it (a second right-click on a mailbox or grave, /vault typed
while the vault is open: a modified client can send either at will) makes Paper close the current view first
(InventoryCloseEvent, reason OPEN_NEW) and then open it anew in the same call. So a menu that keeps bookkeeping (a holder
in a map that the screen writes back through) **never drops it inside the close event**: it waits one tick and drops it
only if `getViewers()` is empty then (Vault, Mailboxes owner view, Graves already did). A screen that holds items
without such a map (trade, parcel) settles or hands back in the close itself and is never reopened (a new holder each
time). Button menus cancel every click and hold no items. e2e: `test_menu_reopen.py` with the test hook
`smppolish test reopen <player>`. A new menu (e.g. the car trunk) follows the same rule.

## The same tab menu on every server (owner, 2026-12-23)
- Owner: "the same tab menu on all servers, I like the one in the test plot". The smp, kitpvp, the deathmatch and Season 0
  all run TAB + PlaceholderAPI with ONE shared config (`smp/plugins/TAB/`, mounted on each); never a copy per server.
  Per-server parts come from smp-polish placeholders (`TabLines`): season stats (day, playtime, deaths) stay on the smp
  ("own stats per server", owner); kitpvp shows kills / K/D / best streak, the deathmatch time left + your score + the
  leader, Season 0 "last year's world" + visitors so far (a new count, `season0/visitors.txt`). Under name tags: deaths on
  the smp, kills in the arenas, nothing on Season 0.
- Network line on every server: counts per server, no names ("counts per server", owner). Source: Velocity (smp-return
  pushes counts over plugin messaging, channel `smp:network`, on every join/hop/leave + every 5 s); no new port, no
  gateway/bot hop, survives a backend restart; clients can't forge it (Velocity drops the channel from clients). The
  waiting room counts as "reconnecting"; your own server glows.
- Supersedes the 12-09 "kitpvp + museum: vanilla tab list, VoiceTags teams / InputBadges list names" path: TAB owns the
  teams and list names everywhere now (the old code stays as the fallback for a server without TAB).
- Racing (2026-12-29; forgotten when it opened, the owner asked): the footer has the track you are on and your own best there (a time
  trial lap, a race lap or a drift run), in the lobby your races, wins and podiums; after each name 🏆 wins, on a drift map their best
  run there. Only what is kept for good, never the running race's order: the standings stay away while driving (DriveHud). Nothing
  under name tags: everybody sits in a car. A compose test now asks every server with our plugin for the tab list.

## QoL batch 4 (owner 2026-12-23; docs/QOL4-PLAN.md)
### Server group (worker A)
- Switches live in their own top-level block `qol4-server:` (not `qol4:`), so the client group's keys can't collide in
  config.yml (a duplicate top-level YAML key would silently drop one block).
- Portals link back: the stored portal is handed to vanilla as the PlayerPortalEvent destination, so vanilla's own exit
  search still places the player (no hand-made exit spot). A portal is keyed by world + axis + lowest corner + size; a
  changed or broken frame makes the link stale (forgotten, vanilla decides). 16 links per player, `portal-links.yml`.
- Half slabs: done at MONITOR (only when nothing cancelled the break, so every protection had its say), then the vanilla
  break is cancelled and redone by hand with one slab's loot-table drops, BlockDropItemEvent, tool wear
  (`tool.damage_per_block`), the mining stat and exhaustion. Sneaking = vanilla (whole block).
- Pet protection resolves the attacker through the damage source's causing entity: melee, sweeps, projectiles, guns
  and grenades (their DamageSource names the shooter), TNT, potions and fire all follow from that one rule.
- Double doors: the partner follows one tick later and only if vanilla really toggled the clicked door, so a refused
  click (protection, spectator) never moves the partner. Knock = the door's own hit sound, two raps.
- Ladders: a real BlockPlaceEvent decides each downward ladder; clicking a ladder column with a ladder never does the
  vanilla side placement (sneak for vanilla).
- Invisible frames: a frame that loses its item turns visible (no lost empty invisible frames). A /image picture hides
  and shows as a whole (all tiles of that picture within 8 blocks, one point of shear wear); the maps, renderers and
  animation pushes don't depend on frame visibility (owner: "must not clash", tested in qol/test_image.py).
- Death recap: hits are capped at the health left, so the parts always add up to the life lost; a hit by a living
  source within 10 s before a fall/void/lava death makes it "doomed by". After Graves' line (Graves at +5 ticks, the
  recap at +6). Not on side servers.
- Auto-refill: a potion/stew's leftover bottle/bowl swaps places with the refill (no free slot needed, never a copy);
  milk buckets aren't refilled (the empty bucket stays, as planned for buckets).
- [item] in chat: the hover is a text card we build (never `show_item` with the raw item), from core/ItemCard caps.
  It crosses to every server as an opaque base64url code in the bot's chat event; the bot only checks the charset and
  length, the receiving plugin decodes and re-sanitises (`smppolish fromserveritem`). Discord gets "[Name]" as text.
- Poser: one dialog with presets, toggles and a button per part; each part opens its own 3-slider dialog (6 × 3
  sliders in one dialog would be a wall on a phone). Refused on markers, invulnerable stands and stands with plugin data.
- Test plot animals + test nether (owner 12-23, after the server group showed portals, pets and breeding lines couldn't
  be tried on the plot):
  - `test-guard.animals`: passive and tameable mobs (animals, fish/squid/dolphins, bats; never an `Enemy`, so no
    hoglins) from spawn eggs, breeding, thrown eggs, buckets and natural spawning, under a per-chunk `animal` cap (16).
    The eggs/buckets that only make animals leave the banned list while it's on. Natural spawning: smp-polish sets the
    plot's gamerules at startup (`spawn_mobs` = the switch, `spawn_monsters` false); ops.sh no longer turns all mobs off.
  - `test-guard.test-nether`: the real Nether stays off in the test phase; smp-polish creates its own NETHER world
    `testnether` (key minecraft:testnether, 256 border, no structures, no mob griefing/fire spread, the plot's difficulty)
    and routes plot portals there and back with Paper's EntityPortalReadyEvent (vanilla still finds/builds the exit
    portal, Portals' link-back works on top); with a real Nether loaded (the e2e) the PlayerPortalEvent/EntityPortalEvent
    reroute does the same. The world is made ahead of time (startup, then a 5 s check), never inside a portal: Paper
    refuses to create a world while worlds tick. It's a test plot world (Settings adds it), so TestGuard covers it.
  - Never in the season: the world is created/loaded only while a test-guard world is loaded on this server (season
    loads `world`), never on a side server or in the museum (core/TestPlotRules, unit + config + e2e tested). Its data
    stays in the plot's level folder; portal-links.yml joins TEST_DATA/WORLD_FILES (wiped at launch / set aside on wipe).

## QoL batch 4: inventory buttons and the smp:qol channel (worker B, 2026-12-23)
- **One channel, `smp:qol`** (server QolNet, client SmpQolNet), built like smp:gun: typed binary messages with a fixed
  length per type, a per-player budget (burst 20, 10/s) plus a minimum gap per type, a 64-byte cap. Anything that is
  too big, too fast, unknown or the wrong length is dropped and counted, never answered with a kick. Only helloed
  clients get answers, and the server says which buttons are on (FEATURES), so a switched-off feature shows no button.
- **Every item mover acts on the open view the client clicked in, as the client saw it:** the request names the window
  id, and for the cursor and grid movers the state id. Bukkit doesn't expose either, so MenuIds reads them by
  reflection (Mojang-mapped Paper: `containerMenu.containerId`, `getStateId()`). If that lookup ever fails, every mover
  refuses (logged severe), never a guess. A stale state id resyncs the client (`updateInventory`).
- **Planner plus count check:** core/ItemMoves plans rotate, spread, clear and quick-stack (property-tested: the item
  multiset never changes). InvButtons counts every touched slot by `isSimilar` kinds before and after it writes, and
  puts everything back if a total moved (never seen; the belt to the planner's braces).
- **Where the buttons sit:** the right side of the inventory is the status effects' column (vanilla draws them there,
  down the whole height), and the left is the recipe book. So the inventory buttons use the free corner inside the panel:
  the crafting row under the result slot, then the trash slot beside the recipe-book button, quick-stack and sort.
  Chests: the title row and the "Inventory" label row. Crafting table: a column right of the result. Creative inventory
  tab: the space right of the armour. One grid since 2026-12-26 (owner: "kind of ugly, misaligned, some touch each other"):
  10x10 sprites of our own (`client/icons/make_inv_buttons.py`), 2 px apart, every group flush with the right edge of the
  slots; `test_inv_buttons.py` fails when a button touches a slot, the recipe-book button or another one.
- **A click on a button never reaches the slot logic**, and neither does its release: AbstractContainerScreen hook.
  A release outside the panel with an item on the cursor would otherwise throw the item.
- **Sort button:** the same Sorting.sort and the same 250 ms gap as the right-click (one shared timer). It shows on a
  container only when the server says (VIEW) that this window is a real container, so plugin GUIs (vault, graves) get
  no container sort button. It works in the creative inventory, where the right-click can't (no server click).
- **Quick-stack:** main inventory only (never the hotbar, armour or off hand), into containers within 6 blocks that
  already hold that kind, nearest first, partial stacks before free slots. ContainerAccess.canOpen decides for
  quick-stack and chest peek alike: chests, trapped chests, barrels and placed shulker boxes; not locked; vanilla's own
  refusals (a solid block or a sitting cat on a chest, a blocked shulker lid); line of sight; never our special blocks
  (signal pod, mailbox, grave, lucky block, the bench). A container someone has open is skipped, so nothing changes
  under another player's cursor.
- **Trash:** deletes the open inventory's cursor item, keeps it as the last deleted item in memory (lost on disconnect
  and death; the hint says so). The client shows the item it sent, and only after the server confirms (TRASHED with a
  result: deleted / empty / unchanged).
- **Test ledger counts open crafting grids** (a ledgerExtra), because the grid buttons move items in and out of them.
- **Trash slot moved into the panel (supervisor 12-23):** hanging below the panel it covered the HUD's last food icons;
  it is now an 18 px slot right of the recipe-book button, the stack/sort buttons shifted 2 px right to make room.
- **Faster ladders (#21) are client movement:** a LivingEntity patch (hook `webFastLadder`) raises the climb impulse
  0.2 → 0.26 (2.35 → 3.5 blocks/s up) and the slide cap 0.15 → 0.225 (3 → 4.5 blocks/s down), only for our own
  player, only on ladders (vines, scaffolding stay vanilla), not while sneaking (sneak holds and climbs at vanilla
  speed), not flying. Paper's checks never notice: "moved too quickly" starts near 10 blocks per packet, "moved
  wrongly" only compares collisions, and a ladder counts as a block around you for the floating check. The server
  switches it per player (FEATURES bit 16: config, museum). The discovery text rides on worker A's ladder hint and
  help line (one path for ladders).
- **Mouse tweaks (#9) are vanilla clicks only:** scroll = pick up, right-click one onto the target, put back; shift-drag
  = a quick-move per slot passed. So the server validates every step and a refusal just resyncs. Never on a slot an
  item can't go back into (result slots: picking those up would craft), never with a held item, never in the creative
  screen, and a bundle under the cursor scrolls itself first. Own inventory: main ↔ hotbar. FEATURES bit 32.
- **Chest peek (#12) is a deliberate exception** to "the look-at panel shows only what the client already knows"
  (owner 12-23). Bounded so it never becomes an x-ray: the server (LookNet) answers only for a chest, barrel or shulker
  box the player looks at (its box within 0.35 blocks of the view ray), within block reach + 2, and only if
  ContainerAccess.canOpen says they could open it right now (not locked, not blocked, in sight, never a mailbox, grave,
  lucky block, pod or bench). Up to 9 kinds by total, then "and N more". The client asks on a new target (≤ 5/s) and
  once a second while looking (so it updates); the same request path carries worker A's animal and pet lines (#13/#17).
- **Pickup feed (#11)** comes from the take-item packet (our own player collecting a ground item, with its count), so
  /give, trades and crafting never show; it sits in a FEED-shaped slot (right edge, above the car/gun panel) behind one
  draw function, ready for SmpHudKit. Server switch (FEATURES 128) + a player toggle in SMP Settings → HUD.
- **Ping (#14):** key O; on a controller D-pad up stays the camera-view tap and a **hold** pings (taking the tap away
  would lose the camera view); on a phone a ping button in the top bar. Server-checked: 128 blocks, 1 per 1.5 s,
  6 per 30 s, relayed within 256 blocks to players who can see the pinger (the sender too). 8 s marker pinned to the
  screen edge when behind you (clear of the map and the bottom corners), a dot on both maps, a bell. FEATURES 256.
- **Activity icons (#1):** the client sends only an id from its open screen (typing, container, crafting, book, map,
  inventory; ≤ 4/s), never content; away is the server's own AFK state, a client can't claim it. Relayed within 32 blocks
  to players who can see them (not invisible, vanished or spectating), non-zero ids repeated each second, forgotten by
  the client after 3 s. Drawn by voice-hud's SmpNameMarks (a provider, so hidden whenever the name tag is); no arm pose
  for now (the icon carries it, and the player model hook is voice-hud's). Config `qol4-client.activity` ships **off**
  until the name marks are merged (a hint about an icon nobody can see would be wrong); FEATURES 512.

## Voice badge in the HUD, hints as a toast (owner, 2026-12-23)
- Your own voice badge and the radio label are drawn by the game's HUD (SmpVoiceHud via Hud.webHudLate), never as page
  elements over the game on desktop: they scale with the GUI scale, hide with F1 and sit under screens like the hotbar.
  While the chat is open they hide (the chat box owns that corner, and V is text then).
- Icons are pixel art from grids in code, one icon pixel per GUI pixel, with a computed black outline (readable on snow
  and in caves). Style inspired by a voice mod's mic; never its texture.
- The one-time hint and the mic-blocked notice are a tutorial-style toast: the bottom-left strip is chat territory, and
  a hint wrapped into it landed on the join messages (seen in the first screenshots).
- Phones keep the page-element radio pill at the top and no badge (the talk button shows the state).
- No "Exclusive Fullscreen Mode" slider in Video Settings: browsers can't change the monitor's video mode.

## One local work folder, found from git (owner, 2026-12-24)
- The owner wants `~` clean. All local project folders live in one work folder (the main checkout's parent), and
  scripts derive it from `git rev-parse --git-common-dir` (`tools/workdir.sh`, `client/test/workdir.py`, override
  `SMP_WORKDIR`) instead of hardcoding `$HOME/...`: it works from every worktree (sibling or `.claude/worktrees/`) and
  survives another move. The concrete path is machine-specific, so it stays in CLAUDE.local.md.

## Hidden settings (owner, 2026-12-23)
Settings that do nothing in a browser, lie, or break our mods are hidden from every options screen and pinned (overlay
SmpOptions, asked by webcraft's WebOptionsList; enforced at every screen change, Improved Transparency + Only Show Secure
Chat + the F3+X key every frame). The owner ticked them from an audit:
- Video: Max Framerate (Unlimited; V-Sync paces frames, and webcraft's chunk-mesh budget now follows the measured
  display rate instead of the option), Reduce fps when (AFK), Improved Transparency (off, F3+X unbound: it froze the
  client), Simulation Distance, Autosave Indicator, Exclusive Fullscreen Mode.
- Sound: Narrator/Voice (1.0; our voice chat has its own volume), Directional Audio (ignored by the browser engine).
- Chat/Accessibility/Controls: Narrator + Narrator Hotkey (off), Only Show Secure Chat (off: it strips our chat format),
  High Contrast (off: pack not shipped), Quit Shortcuts, Monochrome Logo, Hide Splash Texts, Panorama Scroll Speed,
  Rotate with Minecarts. Skin: Cape.
- No half rows: a lone option at a section's end becomes full width; a button whose partner was hidden pairs with the
  next option. The Graphics Preset is a separate change (browser-tuned presets, branch shader-switch-fix).

## Voice mic beside the name tag, drawn by the client (owner 2026-12-23)
- Owner: the popular voice mod draws the mic *beside* the name above the head, natively, and it follows perfectly; ours
  was a glyph in the name (TAB tagsuffix `%smppolish_voice%`), so it also showed in chat. Now each client draws it:
  overlay `SmpVoiceTags`, hooked into the game's own name-tag pass (PATCH_EDITS: `EntityRenderer.webNameMark`,
  `SubmitNodeCollection.webSubmitNameMark`; one owner, overlay `SmpNameMarks`, joins marks from several providers, voice
  first, then qol4's activity icons): a second text one box right of the tag, same plane, scale, light and
  see-through rules. It is asked only when vanilla shows the tag, so sneaking (dimmed, hidden behind walls), invisibility,
  team tag visibility, F1, spectators, the 64-block distance and "never your own" all hold by construction.
- Icons: bitmap font `smp:voice` (client/icons/make_voice_tags.py) generated from the HUD badge's grids (talking with the
  voice level, muted, deafened); a config test keeps them in sync.
- Who: smp-voice.js (audio in the last 350 ms = talking, own voice or radio; muted / deafened from the gateway's states).
  The gateway now also sends a speaker's state to whoever comes near later (`Relay.state_sync`, with each positions post;
  "off" when they drift apart), since `set_state` only reached who was near at the moment of the change.
- smp-polish `VoiceTags` keeps knowing who talks (radios need it) but writes no name: `%smppolish_voice%` is "", TAB's
  tagsuffix is empty, `voice.name-tags` is gone, the old `smpv.*` teams a saved scoreboard kept are removed at start.
- The 12-09 client-drawn icon over heads lagged because it was a separate overlay; this one is the name tag's own pass.

## No setting may freeze the game; browser-tuned presets (owner, 2026-12-23)
Owner: "the player should not be able to crash the game just by changing their settings." The Fabulous! freeze (Improved
Transparency + water or stained glass in view) was an upstream webcraft bug: a buffer upload inside the open OIT render
pass threw, and RenderPass.close() then left the encoder "in a pass" forever, so every later frame failed (picture frozen,
sound and clicks alive, the saved choice back after a reload). Fixed at the cause (upload before the pass) and made
structurally impossible to repeat (close releases the encoder first: an exception inside any pass costs one frame).
- Safety net (overlay `SmpRecover`, WebMain's frame loop): after 3 failed frames in a row, roll back the video options and
  the active shader pack to the last state that drew 90 frames in a row; if that changes nothing or doesn't help, switch
  the shader pack off; then the Low preset. Persisted, one calm chat line each, never for a single transient failure.
  The first failed frame's real cause is logged (`[smp] frame failed: ...`). Chosen over hiding settings alone: it also
  covers what we didn't think of.
- Presets (overlay `SmpPresets`, owner pick "browser-tuned presets"): the same slider and slots, reading Low / Medium /
  High; vanilla's values were desktop ones (8/16/32 chunks, Fabulous! = OIT). Low is exactly webcraft's first-run fast
  defaults, so a new player starts on a named preset (seeded), not "Custom". No preset turns on Improved Transparency.
  High's render distance follows the smp's per-player cap (view-distance branch: normal 12). The Render Distance slider
  itself is unchanged. Measured 12-23 in Season 0 (4 views, server sending 16, uncapped, frames per second):
  real GPU (desktop, WebGL2): Low 1560-2190, Medium 1570-1970, High 1360-1680 (at 16: 1450-1600), nothing near a limit;
  no GPU at all (SwiftShader, the worst case): Low 88-159, Medium 42-125, High at 10 21-71, at 12 11-34, at 16 13-21.
  So High = 12 (an opt-in for real GPUs), Medium = 6 holds even without a GPU, and everyone starts on Low.
- The label never flips to Custom by itself: values we force (V-Sync: with it off and the game faster than the monitor,
  mouse input breaks; webcraft's chunk-update priority) are applied under vanilla's preset guard (`Options.webQuietly`)
  and again after every preset (`Options.webAfterPreset`), so no preset can turn V-Sync off either. Before, the Fast
  preset became Custom on every reload (webcraft forced chunk priority at boot).

## A memory kill undoes the heavy change at the next boot; phones ask first (owner, 2026-12-24)
Owner on an iPhone: maxed graphics + a heavy shader pack ran Safari out of memory; the tab was killed and reloaded, the
crash card explained it, but the heavy settings were still saved (a loop). A memory kill has no failed frames, so
SmpRecover never saw it.
- At boot (overlay `SmpCrashRecover`, after the resources loaded, before the world): smp-crash.js's verdict (the last page
  died, not closed or backgrounded) + settings heavier than the last *proven* state = SmpRecover's steps, one per crash:
  undo what got heavier (never raises anything), then pack off, then Low. Saved at once, one calm line inside the crash card
  (or in chat when the card was already dismissed), never two messages.
- Proven = 10 minutes in a world without a change, not SmpRecover's 90 frames: a memory kill comes a while after the change
  (chunks and the pack's buffers fill memory), so 90 frames would already call the heavy state good. Proven also ends a run
  of steps. First boot with this: what the player has is proven (grandfathered), unless that boot is a crash (then
  compared with Low: pack off, then Low).
- Never punishes an unrelated crash: nothing heavier than proven and no step in progress = untouched. Never loops: one
  step per crash, nothing left = nothing changes; heavier again after a step = undo that again (no escalation by itself).
- Phones (UA / coarse pointer) and webcraft's constrained-memory path are asked once per page load before High or a shader
  pack (overlay `SmpHeavy`, gates `Options.webPresetGate` / `ShaderPacks.webSelectGate`); only a player's own pick in Video
  Settings / Shader Packs, never at boot, by our code or on a desktop. The heavy values are never applied while it asks.
- Tests: `client/test/qol/test_oom_recover.py` (Page.crash = the kill: no pagehide).

## Dynamic view distance per player (owner, 2026-12-23)
- Owner: a slider up to 32 when the server only gives 10 is misleading, 10 is too low, find a balance, maybe dynamic by
  server performance, and show the actual amount next to the setting ("32 (Actual: 18)"). Design, measurements and
  defaults: docs/VIEW-DISTANCE-PLAN.md.
- Per player, not per world: each player gets min(their render distance, cap) through Paper's per-player LOAD distance
  only (send follows it, simulation stays 6). Nobody gets more than they asked for, so a phone on 6 costs 6.
- The cap: floor 8, normal 12 (where it starts and settles), ceiling 16. Down fast (over 40 ms/tick for 10 s: −1, over
  50: −2), up slow (60 s quiet; above normal a stricter 15 ms), 5 min hold after a step down, a dead band between. Above
  normal only with at most 8 players online and while little terrain is being generated (< 20 new chunks/s server-wide).
- Whoever generates fresh terrain fast (≥ 15 new chunks/s near them: elytra, cars past the pregen) gets the floor until
  it calms down. Measured: at speed a bigger radius spreads the generator out and the flier sees LESS (0 chunks ahead
  from 12 up, 2 at 8), so the floor is both cheaper and better for them. Pre-generation stays the real answer.
- smp only (`enabled: auto`); kitpvp, the deathmatch and Season 0 keep their fixed small distance (small or static maps).
  The old world-wide step-down in the lag watch is gone (the lag watch keeps its owner alert).
- Client: the slider's range stays; the label fixes the misleading part. "Render Dist.: 32 (actual: 12)" (the longest
  wording that fits the 150-px button, measured with the game font), only while in a world and only when the server
  gives less; live (the server's own chunk-radius packet; a new setting is sent at once, not on closing the screen).
  No new plugin channel. `/smppolish view` for ops, the watchdog's `show` and /stats show the cap.

## Typing bubble (owner, 2026-12-26)
- What a player types in chat shows live in a bubble above their head for players within 32 blocks. The inspiration (the mod
  "What Are They Up To") only shows an animated "typing" sign in front of the player and in the chat screen, never the text; it
  also stays silent for lines starting with "/". The live text and the place above the head are ours, by the owner's wish.
- **Commands never show.** The client doesn't send a line whose first *visible* character is a slash (leading spaces, colour
  codes, zero-width characters and the full-width slash included; vanilla runs " /msg" as a command too), nor anything else of
  that line until the box has been empty once: taking the slash off "/msg bob secret" must not show the rest. The server refuses
  such a line again (`TypingText`), clears the bubble that was there, and never keeps or logs a line. What it can't catch:
  a modified client that strips the slash itself, and words that were already shown before a slash was put in front.
- Sent whole (≤ 256 characters, so the server can check it), shown cleaned (no colour codes, controls, invisible or icon
  characters) and cut to its last 96 characters, at most 4 lines. Client ≤ 5/s, server relays the newest line at most every
  150 ms however many arrive.
- It goes at once on send, close, empty box, death, world change, disconnect and server switch, when a viewer walks out of
  range, and when the typist turns invisible, vanished or a spectator (same rule as the activity icon). A frozen tab: 5 s.
- Around a head: name tag; right of it the activity icon (the mic's old spot), then the mic, last because it comes and goes with
  every word and would push the icon about; above the tag, centred, the bubble, growing upwards. The typing icon hides while the
  text itself is up. Drawn only where vanilla draws the tag, and never through walls (the tag is; a chat line shouldn't be).
- One switch in SMP Settings → Map, waypoints & HUD: **ON** (both ways) / **READ** (you see others', yours isn't sent) / **OFF**
  (neither). No "send but don't see": nobody needs it. Kept in the browser, on by default, one hint to both sides the first time
  somebody can read along. Switch for everyone: `qol4-client.typing.enabled`.

## Live activity (owner, 2026-12-27)
- What a player does shows on their body, live: the menu they have open floats see-through in front of them (one hand holds it, the
  other is where their mouse is and pokes on a click), moved items fly between them and the container, both arms type while they write
  in chat, a sign or a book, and an AFK player sleeps on their feet with a drifting zZ. Our own version of what the mod "What Are They
  Up To" does; that mod is all rights reserved, nothing of it was opened or copied. Panels are vanilla's own menu textures.
- **Items are for friends only** (`qol4-client.live.items`: `friends`, `everyone` or `nobody`; anything else counts as nobody).
  The server decides at every send (`LiveNet.mayRead`): others get the same menu, hand and clicks and not one item id. Unfriending
  blanks it at once. Which menu and what is in it comes from the server's own view, never from the client's word.
- **Of an item only its look leaves** (`LiveLook`): id, count, model, glint, wear, colour. Names, lore, book text and what is inside a
  bundle or shulker have no field, so they can't leak. A menu's own slots show only if it is plainly a container (or our holder says
  `LiveNet.Shown`: trunk, bench, grave); shops, mailboxes, the vault, trades and anything new stay blank, for friends too,
  the player's own rows under them included.
- **Who sees it:** same world, ≤ 32 blocks, able to see the player, who is not invisible, vanished, spectating or dead. Items: ≤ 12
  blocks. The panel is drawn up to 20 blocks; past that, and whenever a stronger pose is on, the old icon beside the name comes back.
  Panel and icon never show together, nor zZ and the moon, nor the typed text and the typing icon.
- **Pose order**, first that applies wins: dead or in a bed; swimming, gliding, riptide; driving or in a trunk; using an item (bow,
  shield, spyglass, eating); menu; typing; AFK; vanilla (walking, sitting, a held gun). In a menu or typing the held items are put
  away: a rifle through the panel looked broken and the hands are needed. AFK keeps the item, the arms hang.
- **"name is typing"** stands over your own open chat line for the whole server, because chat goes to the whole server. Same hiding
  rules. More than 50 characters of names: "Several people are typing". Ends 3 s after the last key. A command shows nothing: no name,
  no hands, no icon. Only the number of keystrokes is sent, never which; for signs and books too.
- **AFK is the server's own rule** (`Afk`, 5 min): clicks in a menu count as active, moving the mouse in one does not. Keystrokes in
  chat keep a player from *looking* asleep, nothing more (a modified client can fake them, and the night vote must not hang on that).
  The tab list already had its "zzz"; there is no chat line about it.
- **Smooth by construction:** every state is a spring towards its goal, stepped by time. The mouse is played back 170 ms late by the
  sender's own clock, so ten updates a second glide and up to that much jitter doesn't show.
- **Confirmed by the owner (2026-12-28), as built:** items for friends only; shops, mailboxes, the vault and trades show an empty panel
  to everyone; held items and guns are away in a menu and while typing; "name is typing" goes to the whole server; moving only the
  mouse in a menu isn't activity, a click is. **Wanted later, not built:** the same poses on your own body in third person (F5).
- **Cost, measured** (ten friends side by side, 27 stacks each, all mice moving; the owner's PC): 1.5 ms of script a frame against 0.8
  with the same ten just standing; 0.26 ms a server round, ten rounds a second; 1.5 KB/s to a player who watches all ten. Drawing the
  items' models whole cost 4.7 ms: a flat item's outline is up to a hundred faces, which on a panel nobody can see (`SmpLiveItem`).
- One switch in SMP Settings: **ON** / **READ** (you see others, nothing of yours is sent) / **OFF**. Switches for everyone:
  `qol4-client.live.{enabled, menu, flying-items, typing-pose, typing-names, afk-pose, sounds}`.

## Moving pictures play in the browser (owner, 2026-12-26)
- Measured cause of the choppy GIFs: 20 map tiles a second per player, spent tile by tile; a 2×2 GIF at 10 fps needs 40. Every tile
  stood still for ~0.5 s of each second, and 79 % of the time the four tiles showed different frames.
- Now the server sends all frames once, compressed (`PictureNet`, `PictureCodec`: only what changed since the frame before), and
  the client (overlay `SmpPictures`) writes the due frame into the vanilla map data of all tiles together. One clock for everything:
  tiles, copies of a GIF and other players are in step.
- **Memory:** palette bytes (16 KB per tile and frame, unchanged tiles shared), so 4 MB for the largest /image GIF. Room: 24 MB on a
  PC, 8 MB on phones and weak machines (`SmpHeavy.lowMemory`); the server never gives more than `image.client-memory-mb`. No
  GPU memory more: vanilla's own map textures are reused. Not chosen: one GPU texture per frame (4 x the memory).
- **Above it** (`PictureShelf`): nearest first; out of sight goes before in sight; a picture in sight only for one that is
  clearly nearer. What doesn't fit is pushed by the server as before, but the budget now goes to whole pictures in turn: fewer
  frames, evenly spaced, tiles together. The same path serves clients that never said they can play, and the seconds until a
  picture has arrived.
- **Bandwidth:** 256 KB/s per player, 1 MB/s for all, in 12 KB parts, at most 192 KB unconfirmed: a slow line takes longer, it
  doesn't delay the game. Afterwards nothing is sent at all.
- Walking away keeps it for 2 minutes (back = plays at once), then the memory is freed. Deleted or replaced: dropped at once and
  the maps' real content follows. Season 0's old pictures play as whole pictures too.
- The client confirms on `smp:qol` client → server **10** (ready + memory, received bytes, "can't").

## Playtest fixes in the client's UI (owner, 2026-12-26)
- **Gold in the food bar** only previews what eating would give back: the saturation you would gain, flashing, while you hold food
  you can eat. The steady outline for the saturation you already have is gone (it read as "why are three hunger icons
  highlighted?"). Same in a car as on foot; hiding the row in cars was tried and dropped the same day.
- **Skins screen:** the selected skin on the game's own player model and skin renderer (`GuiGraphicsExtractor.skin`), not a
  renderer of ours. One texture at a time, freed on change and on close. The list shows as many rows as fit.
- **Fullscreen:** F11 always worked; the button in Video Settings now says so. The Ctrl tip counts in the browser
  (`smp.ctrl-tip`): once per visit, three times ever, never after fullscreen was used once. No tip on a Mac (Ctrl+W closes
  nothing there). The installed app gets it too: Ctrl+T reaches the game there, but Ctrl+W closes the window even though
  the page prevents it (tried in Chromium with the app really installed). While the mouse is captured the page keeps every Ctrl shortcut it is allowed to
  (Ctrl+S, Ctrl+D...); a tab's Ctrl+W/T/N stay the browser's.
- **Installing as an app:** Chromium reports nothing missing, behind the login wall and the production CSP too, so the
  manifest is unchanged. "Install app..." in SMP Settings shows while the browser offers it. No service worker: nothing may be
  cached past the login or go stale.
- **Shader packs:** Complementary's coloured lighting and world-space reflections need Iris's custom images, so both options
  are pinned to off for any pack that has them, whatever a profile or saved options say.

## Race cars ×1.2 (owner, 2026-12-26)
The owner wants every car on the racing server 1.2 times faster: the fastest two go from 108 to 130 km/h, the rest in
proportion. The cars on the smp stay exactly as they are. All of it is `core/race/RaceSpec`; nothing in `cars/` changed.
- **Not `topSpeedScale`:** the spec's top speed is what the server's speed and teleport checks allow, so a scaled car would be
  corrected at its own top speed; the grid hold and its release own that scale; it can't carry grip, brakes or steering;
  records are kept per spec. The client gets each car's exact spec from the server, so no client build is needed.
- **Torque ×1.2:** with the old torque the truck took 10 s to its top speed instead of 7; now every car takes at most a fifth
  longer than before (0-top, a sport car: 3.0 → 3.1 s).
- **Grip and brakes up to ×1.3:** with the speed alone, braking from the top takes 1.44 times the road, Ridgeway gets five
  slow corners instead of three and keyboard laps drop out of the 5 % bar. ×1.2 still turned a flat-out bend into a
  braking corner; ×1.3 is the least that keeps every corner of both circuits in its class (TrackRulesTest).
- **Only as much grip as a car carries without tipping:** with more, the quad and the truck rolled over in a handbrake turn.
  So thunderclap and vandal ×1.30, highwayman ×1.28, diplomat ×1.22, estate ×1.17, cagouille ×1.15; quad, crocodile, prospector,
  hippo and longhauler ×1.00. Those five brake and corner as before and need 1.4 times the road to stop from their new top speed.
- **Steering rate ×0.7:** at speed a key tap swings a faster car further. Keyboard laps: 98 of 110 clean before, 102 with
  this (×0.83: 93); every car within 4.5 % of the analog lap (bar 5 %).
- **Not kept:** a handbrake pull from the same 50 km/h turns the two sport cars 75-81° instead of 100-113° (more grip stops them
  sooner). From the same share of their top speed they turn as they did.
- **Records:** the layout key holds the spec's bytes, so the first start archives every board that has laps (kept in the records file with
  its paths, the future ghosts) and starts empty ones; later starts do nothing (RecordsTest). Medals follow the new reference laps.

### The spin catcher (owner, 2026-12-27: the handbrake is "unusable" in racing)
A race car has 30 % more grip and 20 % more speed on the same handbrake, so a pull went from "nothing" to "spun" within a
tenth of a second. Now it bites as before, and past 35° of slide the car resists turning further (`CarSpec.SpinCatch`: full at
55°, at most 14 rad/s², fading in from 5 to 8 blocks/s, 40 % less on grass). It only slows a slide that is still growing: it
never turns a car. On loose ground it must be weaker: at full strength a turn held on full lock on grass got only 79 to 86° round,
and `RaceCarsTest` promises 90.
- **Numbers** (all 11 cars, pulls of 0.1 to 1 s from 30 to 100 % of the top speed, six kinds of driver, 2310 pulls;
  "helps" = 10° or more further round than the wheel alone): helps 23 → 44 %, nothing 40 → 56 %, **spins 37 → 0 %**
  (`SpinCatchTest`). "Nothing" goes up because many pulls that spun now end as an ordinary turn. The driver who does nothing
  after the pull gains most, the one who keeps the key held least. On grass spins go 41 → 0 % too (1 of 2310).
- **On the calm cars (2026-12-28):** hold 14 → 16 (`race.tuning.handbrake`): with 14 the estate and the highwayman spun after a full second's pull at
  half speed on grass (4 of 2310). Now 1 there and none on the road; it helps in 45 % of the pulls on the road, 48 % on grass. Holding more on loose
  ground as well (1.3 instead of 1.5) took the last spin and the highwayman's handbrake turn with it (87 degrees, at least 90: `RaceCarsTest`).
- **By speed:** at 30 % of the top speed the wheel alone turns as tight as the handbrake (89 % "nothing", as before); at 50 % two
  pulls of three help; from 70 % up half to two thirds were spins.
- **Not faster:** the lap bot pulling it in every bend or only in the hairpins, briefly or all the way round, laps as it did
  without the catcher, on a stick and on keys (`HandbrakeLapTest`). A short tap in a slow corner does gain a keyboard driver time, mostly 0.1 to
  0.4 s (over 2 s for the bot in the cagouille and the vandal, whose clean keyboard laps are poor), and did before.
- **Only after a pull** (`CarState.pulled`, a free bit of the exact state): from the pull until its slide is over. A driver who never
  touches the handbrake has the car as it was, to the bit, on road and loose ground, however wide they slide (`SpinCatchTest`); the
  first version caught every wide slide and changed laps on gravel.
- **Race cars only.** The smp's cars are the same to the bit (`UntouchedCarsTest`), and a race car without it is the one of
  2026-12-26. Not a weaker handbrake: that takes the spins away and the turn at low speed with them.
- **It is in the physics, so client and race server go out together:** the spec's bytes are format 3 (2 is the drift
  handling's), which an older client can't read.
- **Records:** the spec's bytes are in the layout key, so every board starts again once, the old ones archived as on 12-26. Reference
  laps on the circuits are the same to the bit; off-road too.

### The smp's handbrake (owner, 2026-12-27: not as forgiving as racing's, not as it was)
The smp's cars have racing's spin catcher at a sixth of its strength (`cars.handbrake-hold` 2.5, `core.SmpHandbrake`; 0 is the handbrake as it was). It is
in the car's spec, so it takes a client that knows spec format 3, and a restart for another value.
- **Half the spins:** 2310 pulls on each ground, every car, six kinds of driver, 0.1 to 1 s: road 603 → 202 spins, grass 613 → 351, dirt 587 → 306
  (`SmpHandbrakeTest`). Racing: none.
- **A turn on purpose still works:** 0.6 and 0.8 s at 14 blocks/s turn at most 2 % less on the road, 8 % on grass (13 start speeds each).
- **It can't help** on one-block steps and up a slope: the ground turns the car there, not the slide.
- **Nothing else changed:** without a pull every car is the same to the bit, and race and drift cars are the same to the byte.

### The slipstream (owner, 2026-12-27)
In a race, a car close behind another on a straight gets up to 9 % more top speed and 10 % more engine (`core.race.Slipstream`; values: `race.tuning.slipstream`). Nowhere else: not in time
trial, on the proving ground, in drift mode or on the smp. Races and time trials have separate boards for it.
- **Where:** 0.5 to 25 blocks behind the bumper, within 3.2 sideways (all of it within 1.6), both cars over 12 blocks/s and going the same way (all
  of it within 9°, nothing from 18°; the first version had 2.6 blocks and 6°/14°, hard to stay in with keys. With the wake still pulling through
  whole bends, cars on The Cauldron ran wide twice as often). Slipping out for a moment doesn't start the half second over. Never through a wall, from
  oncoming cars or from another level. Two cars ahead count once.
- **How it builds:** after 0.5 s, full 1 s later, runs out over 4 s. Bumper to bumper it is gone in half a second, so pushing gains nothing.
- **Why 9 %, 10 % and 4 s:** two equal cars flat out, the chaser 10 blocks back. With the calm acceleration the first version (8 %, engine as it is)
  brought the chaser alongside after 290 blocks or never: a car gaining speed slowly hardly uses a higher top speed, and the limiter, 8 % above
  the top speed, held it at 5 %. So in a tow the last gear may turn as much further as the tow gives (`CarSim.limitRpm`), and the engine helps a
  little; with 30 % the quad was three lengths past out of every bend. Now the chaser has its nose at the
  leader's door after 206 to 235 blocks (177 to 236 before calm), out of a bend it gains up to one length on 260 blocks, and it ends up about level, never past by itself (`SlipstreamTest`, all 11 cars). Passing takes a
  decision: the inside, a later braking point. A leader who moves over keeps the place.
- **The server decides.** It works the level (0 to 6) out of its own poses, each taken forward to the same moment, and sends it as a server-owned value from a step
  on; the driver's client drives with the same number. No corrections for it at 20, 120 and 250 ms with loss; a client that claims a tow is corrected
  (`NetSimSlipstreamTest`). The speed check needed no change: 9 % is inside its 20 %.
- **Known:** at 250 ms with 5 % loss, following nose to tail gets corrections with or without the tow: the client touches the late picture of
  the car ahead, and the server refuses the touch.
- **Measured in packs, before the calm acceleration and these values,** of equal cars (scripted drivers, 6 races each, without → with the tow). They defend with one move a straight, pull out in time, keep
  to their half beside somebody and lift when they're wide. Places changed a race: The Cauldron with 8 cars 9.8 → 17.3, with 4 2.2 → 2.5; Coldlight with
  4 cars 2.0 → 3.3, with 8 15.0 → 13.7; Foundry, with its short straights, about the same (10.3 → 11.3). Contacts a race with 8 cars: 0 → 0.7,
  1.2 → 1.3, 1.2 → 0.2. Lap times hardly move. Two equal cars rarely swap places by the tow alone, as intended.
- **An earlier measurement showed twice the contacts** (3.2 → 8.5 on The Cauldron). A trace showed why: those drivers took the last bend flat out
  off their line, ran wide and cut back into the car beside them. That was their driving, not the tow, so the tow stays as it is.
- **What the driver sees:** long lines of air running back along the car, from inside only a few beside the windscreen's edges, and "slipstream" over
  the speedometer while it works; one hint the first time. With the fewest particles (Low, which every new player starts with) short, faint ones; none with reduced motion.
  **Cost on Low (2026-12-28, `test_wake_cost.py`):** none that could be measured. On the test PC without a frame cap 2.0 to 2.7 ms between frames with
  the lines and 2.3 to 3.2 without (four drives each, medians); drives alike differ by up to 0.9 ms, so half a millisecond would not show. With the
  processor slowed four times the car never got into the tow, so there are no numbers for a slow machine.

## The gearbox (owner, 2026-12-27; docs/GEARBOX-PLAN.md)
The cars stopped in third of six gears and hit their top speed like a wall. Every car now has its gears spread to its own top speed, and
its pull runs out against the air instead of being cut. The smp's cars keep their top speeds; so do the race cars (×1.2).
- **How the top ends:** the push fades with the cube of the speed and is balanced against drag and rolling at exactly the top speed. The old
  governor is still there from 100 to 105 %, for downhill; nobody feels it. Drag is real now, so letting go at speed slows a car a little more (racing: clearly).
- **Slower at the end, on purpose:** the time to 90 % is 1.1 × the old one on the smp and 1.14 to 1.16 × the smp's in racing. The cagouille's is
  1.00 ×, the crocodile's 1.05 ×: with less power they lost 11 to 14 % of their speed on a gentle hill. No car loses more than 10 % there; steep hills are faster than before.
- **Fuel:** a tank goes as far as before within 5 %: cruising, flat out, and in stop and go.
- **Handbrake turns** go at least 95 % as far as before on the smp. That set how much air drag the smp's cars may have.
- **Manual** is a choice in the car menu, on the smp, in races, time trials and drift; the drag strip is manual for everybody. Click or X / Z,
  RB / LB, or the phone's buttons. A shift too early wastes push, one on the limiter wastes time, a well-timed one is quicker than the
  automatic's. A gear that would over-rev is refused with a grinding sound. No stalling and no clutch: standing still finds first by itself.
- **Worth it, not needed:** shifting at the automatic's own moments, a lap by hand is level to 0.7 % faster in 10 of 11 cases (the prospector: 0.2 %
  slower). Half a second on the limiter before every shift costs 2 to 8 % a lap.
- **One leaderboard** with an "M" on times driven by hand (owner).
- **The choice is remembered in the browser,** not on the server: another device starts with automatic.
- **Drift cars keep the engine and speed they were tuned with** (`CarGeometry.classic`), or their slides would all change.

## Faster test runs (owner asked, 2026-12-26)
- The Java suite ran its classes one at a time (~29 min of cars physics and netcode simulators on one core of 16). Now half
  the cores run classes side by side and the three draws of the netcode simulator run at once (`smp/polish/gradle.properties`
  configuration cache): ~8-10 min on the dev PC with other work running, same 1016 tests. `-PtestForks=1` = one at a time (timing work).
- `tools/heavy.sh`: gradle no longer waits for the single build lock (only client builds need it, for their memory).
- `tools/e2e.py`: whole browser test files dealt out over several stacks. Files stay whole and in one stack: tests inside a
  file may build on each other. No skips, no retries.

## Friends (owner-approved plan 2026-12-26; docs/FRIENDS-BASES-PLAN.md § 1-2)
Rules: core/FriendBook (pure). Friends = store (`friends.yml`), `/friend`, sneak + right-click, join pings; FriendNet = the
page + map heads (smp:qol 9 in, 8 out, feature 2048); FriendFire = no damage. Other features ask `plugin.friends()`:
`areFriends(a, b)`, `friendsOf(a)`, `onChange(...)`. The client: SmpFriends, SmpFriendsScreen.
- **Positions: the one exception to "no players on the map"** (§ Client mods round). The server decides each second, per
  pair: mutual friends, same world, and the friend isn't hiding, a spectator, invisible, dead or hidden from the viewer.
  Whatever fails is never written to a connection (test_friends.py checks the bytes). "Hide me" hides only you. AFK friends
  stay, greyed. Entity tracking is vanilla's and unchanged. The web map still shows nobody.
- **Friendly fire** is cancelled at LOWEST with its push, fire and harmful potions, before combat tags see a fight. The
  attacker is whoever is behind it (shooter, who lit the TNT, the tamer, even offline). Bed and anchor blasts name nobody:
  they belong to whoever clicked one in that tick. Redstone-lit TNT, lava and falling blocks stay nobody's and hurt.
  A bullet stops at a friend. Your own TNT and wind charges still move you. Riding with a friend who hits a wall hurts.
- **Details the plan left open** (the owner can overrule): the 10 s also hold when the second switch goes on; two who
  had friendly fire on for each other get no 10 s when they unfriend (it would be a way out of a fight); switching it off
  counts at once, as the plan says.
- **Elevators**: friends' link only for a rider who is, to both placers, that placer or a friend. Otherwise anyone stepping
  on a friend's elevator above a sealed base would be let in.
- **Join pings** go to friends who are on the smp; `friends.yml` lives there. Who is on a side server comes from smp-return
  on `smp:network` (version 2), a channel Velocity never takes from a client. Racing is unnamed until RACE_LIVE.
- **The click needs both hands empty**: with a shield in the off hand the same click raises it.
- **Season end**: `friends.yml` is wiped at launch (tools/launch.py TEST_DATA). It is not in the world download
  (archive_world.py zips world folders only): who was friends with whom is nobody else's business. It stays in the private backups.

## Bases (owner-approved plan 2026-12-26; docs/FRIENDS-BASES-PLAN.md § 3-6, § 8)
- One `bases.yml` holds every base, blocks and mailboxes still owed to someone, and running times. It is wiped at launch (`TEST_DATA`).
- **What a newer version wrote there is carried along** (a jar that was rolled back, 12-28): sections and details this version doesn't know, and owed items of a kind it doesn't know, stay as they are through
  every change and are written back; one warning at the start says how many. They are never handed out and do nothing. Details inside `base:` belong to that base block and go with it, so anything worth an
  item belongs beside it (like `alarm:`) or into `owed`. A new kind of block that stands in the world must cope with its base having gone meanwhile (hand itself back at the start). A file that is really
  damaged (no YAML, an owed item without id or kind, a base in no world) still switches the bases off and is never written over.
  A change that moves items (place, grow, take down, hand over) goes the shops' way: memory, file with a journal line, the player's
  save, reading it back. After a crash the stamp in the player's save says which side counts: paid and done, or neither. A save that
  can't be read back undoes the change; base changes are refused while a backup has saving switched off.
- The block in the world is only a picture of the file: bedrock with an item display on it, put back or cleared when its chunk loads.
  Nothing in the game breaks, moves or explodes it; the server decides raids.
- **It protects** (owner, 2026-12-27; docs/BASE-PROTECTION.md has every rule, number and text): outsiders change nothing in it until its block falls.
  A breach charge starts a raid; a failed one puts every block back from `raids/<owner>.log`, whose line is written before its block changes.
  Walls and digging are tied together (`wall-times`), so equal sides both have a chance (SiegeTest). AFK is like offline, only after 5 minutes.
  No listener on hopper moves, block physics or player moves: `Bases.at` is a few comparisons per event.
- Borders are display entities only that player gets, so no smp:qol message and no client code were needed.
- **Distances count the whole square.** Spawn (150), a stranger's bed (48) and other bases are measured from the border, for placing and for
  growing. Strangers' bases keep one block between them, friends' may touch. A refusal never says whose base or bed it was.
- Only the owner grows a base, takes it down or sends things back. A friend's shop is no stranger's; an ex-friend's stays until the owner
  sends it back.
- Sending a shop back uses the shops' own "lost shop" path: stock, till and arriving items wait under "My shops". It counts towards the
  ten shops until collected. The chest stays as an ordinary empty chest. A mailbox goes into its owner's hands, or waits for them; their
  mail stays theirs.
- **The base block:** 8 minutes with any tool, more raiders are not faster. 30 s after the last hit it falls back at half speed. A raid runs to its
  end even if every defender leaves: 30 minutes, or 5 without a dig or a hit. A restart ends it, nobody lost, the charge comes back. Fallen: the
  block goes to its owner by mail, or into their hands without a mailbox; no new base for an hour; shops and mailboxes stay.
- One alarm line per raid (a raid costs a charge) and at most one DM every 10 minutes.
- Walking into someone's base tells the one who walks in nothing (owner: hidden bases stay hidden). `Bases.listen(Events)` hears it.
- **Base alarm** (owner's yes to the idea, 2026-12-28; its numbers and texts are proposals, docs/BASE-PROTECTION.md § 3b): shows strangers to the owner's side
  (a glow through walls that is sent to those players only, a mark on their maps) and tells an absent owner that somebody is there, never who. The intruder learns of it in a raid only,
  where they can break it. Broken is a state in memory, like the raid: the block and its item stay in the owner's record. The plugin waits for the bot's answer, because only a message that arrived may replace the note in the game.
  It is a second block of the same record in bases.yml: its item moves in the base's own commits, so a base and its alarm can't come apart in a crash.
- **Base turrets** (owner, 2026-12-28: build them now; one's own base only, 4 at most, only its owner; never at a player outside the border; docs/BASE-TURRETS.md § 0): nobody outside can hurt them
  either (**P**, taken by the coordinator), because sniping them safely would undo nearly all they do. 1 heart a second and 80 health instead of the design's 2 hearts: the simulation showed even raids nearly
  unwinnable with those. The block is a barrier wearing a model, not bedrock: the model is no full cube. A friend's rounds go through what is owed to that friend, since one commit only covers one player's items.

### Bases: what the owner settled (2026-12-27)
- **Turrets shoot back** (owner, 2026-12-28; docs/BASE-TURRETS.md § 0): a raider who hits one is shot at from up to 48 blocks, on the base's land and in plain sight only;
  nobody hurts one from further away. Otherwise a rifle from 20 blocks was a free win over it. It costs raiders 2 points at most in the simulation. Aiming finer
  beyond 16 blocks alone would have made running useless at 48, so out there it is 0.15 s behind whoever runs across.
- **No base on** strongholds, Nether fortresses, bastions, ocean monuments, ancient cities and trial chambers. Villages are allowed.
- **Raiders who die** come back 400-500 blocks from the base too, like defenders.
- **Logging off to dodge a raid** (2026-12-28): before the breach charge is used it works, with no grace period; a raider who is seen too early
  has lost the chance. Once a raid runs, it runs to its end, whoever is offline. AFK still needs its 5 minutes.
- **Thick walls buy less time** (2026-12-28): the first 90 s of digging in a raid go as before, after that no block takes longer than 1 s; what a
  defender puts back always takes its full time. Raiders may dig around it (else one block would slow down several). Even sides stay the defenders' game:
  `SiegeSim`, ranges in docs/BASE-PROTECTION.md § 2.
- **Signal Jammer prices:** 1 day = 8 diamonds + a redstone block; 3 days = 20 diamonds + 5 gold ingots; 5 days = 16 diamonds + 1 netherite ingot.
- **What release 3 brings together, in a base** (found when the branches met; the owner's rule "no griefing until the block falls"):
  - An outsider's lucky block result waits until they are out of the base. Before, whoever opened one outside and walked in while it rolled
    got the pit, the lava or the cage inside the base, because the trap's own question counts it as lit in there.
  - Splashes, clouds and piercing arrows of outsiders don't take a stack apart. Pushes, poison, bait and boats don't move or hurt animals.
    Lightning they called and a mace smash next to an animal count as theirs too.
  - **Cars (P, not asked yet):** an empty car in a base can't be hurt, entered or opened by outsiders; its owner always may. With one of
    theirs in it, it is a car like any other, or a defender would sit out the raid in one.
- **Still a proposal:** the breach charge's price (4 TNT, 4 iron ingots, 1 ender pearl), and whatever else has a **P** in docs/BASE-PROTECTION.md.

## The plot server (owner approved docs/PLOTWORLD-PLAN.md, 2026-12-27)
- **Decided by the owner:** our own plots in smp-polish, no plot plugin; 128 x 128, two each; added friends build and use
  WorldEdit but can't save or `//copy`; 100,000 blocks an edit, 500,000 a minute.
- **FAWE is a library, not a plugin players use.** The plan said "give players exactly these permissions and hide the rest". Then
  every FAWE command, tool, pattern and alias would be ours to keep shut, on every update. Now players have none of it: our own
  parser, wand, box, clipboard, undo and brushes; `FaweEngine` opens one session per edit that can write in one plot only.
  An edit is all or nothing. Undo belongs to a plot and is refused once you can't build there any more.
- **One FAWE edit at a time.** FAWE 2.16.3 can't run two bulk edits at once: they share its pool threads, and each thread has one
  queue that the second edit resets in the middle of the first. Seen in our ten-player test (one edit lost 24 chunks of undo,
  another got a foreign one); its plot limit can't be trusted then either. Everybody's edits wait in one line (a full
  100,000 blocks take about 0.2 s). Don't raise that to two threads, and check it again before any FAWE update.
- **Our own last look at every chunk** (`FaweEngine.Gate`), because FAWE's rules alone don't hold at the end: it writes what a
  check handed back as "nothing", and an exception thrown in a check stays in one of its threads and spoils somebody's next edit
  (a refused `//set chest` left 1,024 blocks behind; an innocent `//set stone` later couldn't be undone). The gate empties a
  chunk outside the plot or over the chest limit in place, throws nothing, and counts what is written against the undo:
  "plots: undo is missing" or "plots: FAWE wanted to write" in the log means FAWE broke a rule again. After a failed edit all of
  its threads forget their queues.
- **What isn't in the command tree doesn't run either.** `/we` and `/worldedit version` answered players although FAWE's
  commands need permissions nobody has; now everything but ours and vanilla's few is refused before FAWE sees it.
- **Copying is the owner's.** `//copy`, `//cut` and `/build save` need your own plot; `//move` and `//stack` stay inside the plot
  they start in, otherwise a friend could carry a build home with them.
- **Two rules guard the borders** (PlotGuard): a player needs the plot they touch; whatever moves by itself stays in the plot it
  started in. Everything that isn't a player has a home plot and is removed the tick it is anywhere else. No bypass, not for ops.
- **Asleep by default.** The container's script (plots/run.sh) starts Minecraft when the time of one file changes. The gateway
  rings a bell beside it (plots/bell.py, two fixed requests, one secret): no Docker, no RCON, no words passed on. Whoever takes over the
  gateway can wake the plots and nothing else. (Until 2027-01-01 the gateway touched the file itself, in a shared folder; that can't work
  from another computer, and two ways would have been two things to test. So it is the bell everywhere.)
- **Staying awake is a switch, off by default** (PLOTS_AWAKE, BRAWL_AWAKE; 2027-01-01). Whoever starts because nobody asked needs more free memory than whoever starts
  for a player (4 GB, 2.5 GB), and its own 1.5 GB alone never bring it back: otherwise it would go up and down when memory is short. A start anew each night instead
  of hunting for leaks: nobody notices it, and the backup of a stopped server is the best one.
- **Nothing of the season in it:** own flat world (seed 0), own RCON password without the usual fallback to the smp's, own event
  secret, none of the smp's folders. Velocity's forwarding secret is the one thing all servers behind the proxy share.
- **FAWE pinned by sha512**, checked by the container before every start: another file and it doesn't start.
- **A damaged plots.json stops all building** and is never overwritten: better nobody builds for an evening than everybody's
  plot counted as free.
- **Saving a build copies one chunk a tick at most** (it was "as many as fit in 2 ms"): no tick can carry more than one copy.

## Drift handling (2026-12-27, owner drives it before points are built)
- Its own part of a car's spec (`CarSpec.Drift`, made by `core/race/DriftSpec`), null for every other car: the smp's and the race cars'
  spec bytes, record keys and motion are bit for bit what they were (`UntouchedCarsTest`, recorded on the code before).
- Keys ask for an **angle**, the car steers to it. Why: with whole keys and 0.25 s of reaction nobody can balance a tyre that loses
  grip past its peak; three tries that only trimmed the engine failed on that.
- A drift spec is encoded as format 2: an older client refuses it. Client and race server ship together (`race.drift-trial`).

## Drift points (2026-12-28)
Rules and numbers: docs/DRIFT-PLAN.md § Points; values: `race.drift-points`.
- **The combo goes to x8 on Cedar Pass, Dockyard and Old Town, to x5 on The Lot (owner's decision, 2026-12-28).** With x5 the last hype
  lines were out of reach on every road map: the best run a search found (0.2 s of reaction) had 428,000 points at stake. With x8 it banked
  685,000 on Cedar Pass; Dockyard 511,000, Old Town 360,000 (lower limits, a search proves no maximum). Ordinary drivers don't notice:
  the same 396 simulated runs scored both ways have the same median, best quarter and best tenth, and reach every line up to 38,000 at the
  same moment; one single run got past x5. On The Lot 600,000 comes after 43 s with either, so x8 would only have lifted what lies beyond.
- **The Lot pays one side less and less** (in full for 4 s, then to 37 % every 15 s, until a real swing). The same ground pays again there, and
  circling with the key held reached 600,000 in three minutes; now it levels off at 45,000-62,000.
- **Slips pay nothing, moderate drifts more, very deep ones less (owner's decision, 2026-12-29).** Holding only the gas earned 36 % of a good run
  in the quad on Cedar Pass (48 tries a side), over the limit of 35 %. Now nothing under 20 degrees, the entry bonus only from 22, 25 to 30
  degrees pay more, 43 and more about a third less, and every point × 40 instead of 50. The quad is at 28 %, a good run is worth about the
  same as before (396 simulated runs each: the middle one 3 to 7 % less, by map), circling The Lot on the gas alone about 30 % more, with the key held 29 % less.
- **How far the best runs get with it** (searched as for x8 above, 3 cars a map, a lower limit; before -> after): Cedar Pass 813,000 -> 689,000,
  Old Town 732,000 -> 582,000, Dockyard 470,000 -> 489,000 (511,000 once before). On The Lot 21 -> 20 of 132 linked runs reach 600,000.
- **The scale is a config value** (`race.drift-points.scale`): it moves how soon the hype lines come, by a reload, without touching what pays best.
- **One small word at a time**, under the points: what just happened, why little comes in, a beginner's next step, or that the combo is full.
- A new ceiling is part of the boards' key: the old scores are set aside, never mixed.
- **A run on a map with a finish has a time limit (owner, 2026-12-29), against farming points; who isn't there in time gets nothing.** Per map and car, by a formula instead of a
  list, so a new map has one without anybody entering it. Meant to be missed only by crawling, waiting or driving about: a slow honest run with a wall in it has time to spare
  (numbers: docs/DRIFT-PLAN.md § The time limit). The clock is the car's own steps, not the server's, so a lagging server never takes more than the time they drove. The boards stay.

## TVs (owner 2026-12-27; docs/TV-PLAN.md, off by default: `tvs.enabled`)
- **The picture is on the TV and everybody near sees the same moment.** The server keeps start time, pause, queue and votes (`core/TvClock`,
  `TvPlay`); a client works out where the video is. More than 1.5 s off: seek. Less: the player runs at 0.75 or 1.25 until it is within 0.05 s.
  Somebody's ad or slow line holds up nobody else.
- **YouTube's own player, unmodified**, in one frame behind the canvas (`client/smp-tv-player.js`): no download, no ad blocking, none of Google's
  scripts in our page. The script runs before upstream's account vault, which takes frames away from everything later; it takes a video id
  (11 characters), never an address, and never hands out the frame. CSP: `frame-src` that one host, `img-src` the thumbnails' host.
- **YouTube's rule on covering the player: the owner's informed choice, 2026-12-27.** YouTube asks: "You must not display overlays, frames, or other
  visual elements in front of any part of a YouTube embedded player, including player controls." In the world, blocks and players can stand in front of it.
  The owner accepts that: a small private server, and few TVs, because they take work to craft. Possible consequence: YouTube may stop embeds on our
  site. Then the TV says so and the rest of the game doesn't notice. The other rules we keep where we can: the player is never under 200x200, no ad
  blocking, none of YouTube's controls or branding hidden, nothing in front of the full-screen view, it pauses when nobody can see it, and the
  consent question has a privacy note naming YouTube API Services. TVs stay off until the owner approves the release.
- **No Twitch for now.** Its player only allows being framed by `https://<parent>` without a port, which means 443; we are on 8443, and it checks
  every page above it. localhost is the exception, so a local test passes and proves nothing.
- **Asked once**, before anything is loaded from YouTube (thumbnails too): it sees the player's internet address. In SMP Settings: on/off, volume.
- **Five sizes, grown in place**: 3x2, 5x3, 7x4, 9x5, 16x9 ("The Colossus": its lamps dim, stairs are its seats). Room, rights and price are looked at
  before anything is taken, and the refusal says what is in the way. The picture is never stretched.
- **Block states are the parts** (TV cell, cable, 16 plastic colours are states vanilla never makes), so a piston, a blast or a restart can't separate
  a block from a record of it. A state alone isn't proof, though: redstone or two tripwire hooks can change it. So a standing TV's block is known by place and record in any
  state, and what would change a cable's state is refused. The TV as a whole is in `tvs.yml` (`TvBook`: journal + a counter in the player's data, like bases: exactly once
  over kill -9).
- **Nobody loses a TV**: broken by somebody else, it goes back to its builder in its full size. The world (blasts, pistons, water) doesn't break it.
- **A TV is no wall in a raid**: raiders dig it like any block, at the raid's speed; all of it goes and it is its builder's again. It isn't on the
  list of walls that come back after a raid that failed (it would be there twice). None goes up while a raid is on.
- **A TV that reaches into a base is all inside it**: for breaking and raids every part counts to every base it touches, also one put there or grown
  later; a stranger who broke the half outside would open the wall inside. Putting one up or growing it needs the right in each of them.
- **Only blocks of our own TVs are ever taken away.** A server that dies before the world is saved brings back the blocks of a TV that is gone. So each block's position is written into its
  chunk's own data, saved together with the block: marked and no TV there = it goes when the chunk comes. Any other open, unpowered iron trapdoor is somebody's build, also on an old
  TV's place. Not a list in `tvs.yml`: that one knew them by place and looks only, and a full disk could lose it. The list (`stood`) stays for TVs from before the marks (12-31):
  those get theirs when their chunk is looked at, and count as marked half an hour later. Nothing is looked for while TVs are off.
- **Skip votes: the builder's choice** (owner 2026-12-30, "tv owner can decide whether to allow voting or not"): a switch on the TV's page, on as it comes,
  kept with the TV. Off: the builder skips anything, whoever put the video on that one, nobody votes; the others read who can; a running vote is dropped.
- **Who may choose**: builder and friends; the builder can say "only me" or "anyone", and lock it. Anyone watching may vote to skip (0.66).
- **A video's length comes from the players' own players** (YouTube's keyless lookup has none): the middle of what they report. It only moves the
  progress bar and the end of a video.
- **For the console later** (docs/CONSOLE-PLAN.md): a TV has an `input` in its save and its message, cable has a second kind, the picture has
  one place where its source is picked (`SmpTv.picture`).

## Menu background: three pictures, one at a time (owner 2026-12-27)
- **Only on the reconnect screen** (owner 2026-12-29; before, also while the game loaded and connected): left, kicked, connection
  lost, server restarting, not let in. Loading and the first "connecting" are plain dark and fetch nothing (2 MB less at every start).
  The options opened from there keep the picture, and after Reconnect it stays until the world shows; one that is still being
  fetched then doesn't come any more.
- **Another one each time**, never the one seen last. No change while somebody sits there, also not when a pack is switched: a
  crossfade needs two sets on the GPU at once and a second panorama pass; not worth it.
- **Ours, whichever resource pack is on** (2026-12-29). Faithful 32x has a panorama of its own, and "a pack's own stays" meant its
  players never saw ours. No panorama file is read any more, so a pack's six faces (1024 px, 24 MB of video memory) aren't
  even decoded: the plain dark cube is made in the client, and ours comes from the page.
- **Not in the asset bundle.** Everybody downloads that, so it holds only tiny placeholders (the game's own were 4.1 MB). The chosen set comes from `objects/menu/<set>-<hash>/`: the one folder nginx already lets browsers keep for good, behind
  the login, so nginx needs no change. A page and files from different builds only mean the dark background.
- **All six faces or none**, decoded off the main thread, then faded in from exactly the plain cube's colour.
- **Phones and devices with little memory get 512 px** (6 MB of video memory instead of 14; the game's own took 25 everywhere).
- **A soft shade behind the text** instead of darker pictures: the text has a contrast of at least 4.5 all the way round.

## Race sessions: nobody left behind (2026-12-27)
Rules in `core/race/RaceSession` and `RaceVote` (RaceLifeTest plays whole races with 1, 2, 3 and 8 drivers); with real clients: `qol/test_race_session.py`.
- **Race again:** everyone joins the next race first, then everyone is ready. One by one, the first two started it without the third.
- **The vote is part of the session**, on one clock. Before, the session closed itself just before the vote's own time was
  looked at, so one silent friend left everybody on the finished track. Whoever leaves is no longer waited for.
- **Who comes along:** everyone still there, answered or not (the dialog says so). The lobby for whoever neither answered nor
  drove off the start, and for a last one who didn't ask for another race.
- **"Next track"** skips tracks with a race on and tracks with too few grid slots (Quarry Dash has four).
- **Time after the winner:** 60 s or 1.3 reference laps of the driver's own car, whichever is longer. Whoever still drives then
  gets a place by distance ("time was up · 87 % of the race"), not "out". Out = left the race.
- **A race nobody drives** (no gate reached by anyone for 2 minutes, no winner yet) ends without places; it used to block the track for good.
- **Reverse grid:** drivers without a time start in the middle. They were on pole, in front of the whole field.
- **Alone on the server** the time trial is on top of the menu; a race needs a second driver.
- **Opened a race alone:** you drive laps on its track (a warm-up, timed on screen, no record) for as long as you drive. The
  next driver ends it: everyone to their box, and the 30 s of forming start then. Alone again, you drive again. Before, it was
  30 s in a held car and then the lobby. Two minutes without anyone moving closes the race.
- **A rematch waits 10 s on the grid** (`races.rematch-hold`) although everyone in it counts as ready, so a friend who is late,
  still loading or back in the lobby, gets in through the menu.
- **The driver's look** in first person comes back to the road after 1.5 s of driving without the mouse (touch, stick), like
  the chase camera always did. Not while standing, not in a menu; a passenger's look is left alone.

## The road is free while driving (2026-12-27)
The minimap and the sidebar covered 47 % of the windscreen right of the wheel. Owner, shown four pictures: both hidden while driving.
- **When** (`core/race/DriveHud`): gone the moment the car moves (1.5 blocks/s), back after 1.75 s of standing, so a spin, a wall
  or a slow hairpin doesn't make them flicker. Shown at once on the grid, under the lights and from the finish on. Every mode on
  the racing server, first person and chase view.
- **One decision, on the server:** it takes its sidebar away and tells our client about the minimap (`smp:qol` 20 HUD). Out of
  the car the client shows the map whatever it was told last. The map's switch, its key and the big map (J) are untouched.
- **The boss bar has what's needed meanwhile:** lap, place, clock, gaps ahead and behind; in a time trial lap, clock, last delta,
  best. Every line fits 320 GUI px, the narrowest GUI there is (`ConfigTest`); checkpoints flash their delta on the action bar.
- **Standing, everything is readable:** the sidebar starts below the minimap's coordinates (its title lay on them, on every server),
  and with a car's gauges below it the minimap gives up the room it needs on a small GUI. No recipe pop-ups on the racing server
  (they lay on the boss bar), and "restart lap" is an arrow, no second clock beside the race menu's.
- **Phones:** boss bars (all of them, not only racing's) start under the page's row of top buttons, which covered them.

## Races and time trials keep separate records (2026-12-27)
Owner: a slipstream gives an advantage, so race records and time trial records are separate.
- **Three boards** per track and car (`Records.Board`): **time trial** (alone on the track; the medals, the reference lap and
  the reverse grid belong to it), **race lap** (best lap in a race; lap 1 starts standing and never counts) and **race time**
  (the whole race, penalties included, full distance only; no Discord post). A sprint has no race lap, only a race time.
- Every place names the board it shows: action bar, both sidebars, results, menus, /stats, the Discord line. In a race the
  checkpoints compare with your own best race lap, in a time trial with your time trial best.
- **The old boards had both kinds mixed.** They are archived in `race-records.json` (no `kind`), never deleted; the layout
  key ends in `:split` for that. A fresh start for everyone, so it goes live with the new tracks, which reset the boards anyway.
- Another kind (drift points) is another constant in `Records.Board` with its own `beats`.

## The click that takes the cursor does nothing else (owner 2026-12-27)
Browsers only hand a page the mouse on a click or key press, and refuse for about a second after Esc. That click also reached the
game, so on the creative test plot people broke whatever they looked at.
- While the game wants the mouse and doesn't have it, a mouse press only asks for it (any button, held or not). "click to play"
  under the crosshair after 0.6 s, so a click without effect explains itself. A key press still takes the mouse too.
- Menus, touch and controllers are untouched. A browser that never gives the mouse gets its clicks back after 3 tries and 3 s.
- Price: a hit in the same moment a menu closes can be lost. Rejected: only in creative (a wrong hit on a villager, pet or friend is as bad).
- **Moving the mouse before that click doesn't turn the view either** (measured 12-27: 320 px on a fresh page = 48 degrees). The browser also
  sends one jump to the page's corner when it gives the lock, now and then before it says so (2 of 10 in headless Chromium: 96 degrees); both are
  dropped. For 600 ms after a menu closes small moves still count, because the lock comes back about 350 ms after an Esc.

## Race tracks: what the track tests judge (2026-12-28, with the racing reviewer)
The owner chose the calmer acceleration, so the rules' yardstick moved, not the tracks.
- **Lap time and top speed are judged on a good lap** (the key search's, `race/tracks/<id>.keys.json`, written by `KeyLap -Dkeep`), no longer on
  the simple test driver's. That one is some 14 % slower and leaves corners so slowly that it made every straight look too short. It keeps
  its own tests: a clean lap, no wall, room on the grid.
- **Top speed held: 97 % for 5.5 s in one go, no tow** (2026-12-30; until then a provisional 7 s, which The Cauldron missed). The rule was fixed before the
  measurement: midway between the lowest full lap (Coldlight and Night Shift, 6.30 s) and the highest with a third of the longest straight cut out
  (all three tracks, 4.85 s), to the nearest half second. The Cauldron was not in the full group; its laps hold it 6.70 and 6.95 s. Known
  beforehand: a part of the full laps; only the cut side was unseen. "5 s above 90 %" was tried earlier and dropped: every cut track passed it too.
  All searches: docs/RACE-MAPS-PLAN.md § How long at top speed.
- **Loose ground beside The Cauldron's road**: cutting over the stone there won 0.17-0.26 s a lap. Rooted dirt, not red sand: on sand a small
  slip ended in the wall 14 times in 200, on dirt once.
- **A late braker may back out once per corner** in the test and must then get away in 5 s: a car nose-first at a wall often stays there on the
  gas alone (about two thirds of hits at up to 18 b/s, all cars and tracks). The game gets a hint for it.
- **Loose ground beside Night Shift's road: coarse dirt** (owner, 2026-12-28; it was polished deepslate, which drives like road). On stone
  the highwayman won 0.31 s a lap (median of six searches 0.21) in the last corner with one wheel left on the road, which the track limits allow,
  and 0.43 (0.37) with all four off; the vandal 0.14 (0.02). On dirt: highwayman 0.21 (0.14) and nothing more with all four off, vandal 0.05
  (0.00). That is a racing line, so the layout stays. Dirt over gravel: a slip costs less there, most of all on a phone. On the two ramps some 3 % of it are slabs, which drive like road (no dirt slab exists); none lie in a corner
  where cars brake.
- **Night Shift's straight after the street corner stays 38 blocks** (reviewer's rule: at most a third of the cars side by side there touch a
  wall, nobody stuck; 8 to 16 % do). 50 blocks gave the highwayman more passing (18 place changes per five 8-car races instead of 10), but the
  sport cars then braked too little for the corner (33 % of their speed instead of 37; 35 % or 12 b/s is wanted). Time lost isn't part of the
  rule: cars fighting through any slow corner lose over a second (89 % after the hairpin, 8 % in a wide easy bend).
- **No boards before corners the real cars take flat**: without the private shapes the test can't tell and says so.

## Track limits: a clipped edge is no return to the road (2026-12-27)
A cut of 0.44 s counted as a valid best lap (e2e, Quarry Dash): the road's edge is jagged (whole blocks), and right after leaving,
one wheel clipped a corner of it for one tick. `Limits` took that as "back on", forgot the driver's pace and judged the rest at the
reference lap's. Whether it happened hung on where the tick fell (8 of 25 offsets missed it). Races too.
- **Now:** one wheel, for at most 2 blocks (or a single step): the same excursion, at the pace it began with; what its pieces saved is
  added up, and it is called once. Two wheels back on is a return, however short.
- **Compared** on 18,000 random drives along the edges of three tracks, judged against the same road with a smooth edge (2,170 cuts,
  14,577 clean, the rest too close to call): the old rule missed 196 cuts and called 85 clean drives; this one 23 and 120. "Back for
  less than half a second" called about 870 (257 when adding up): out. Any number of wheels for 2 blocks was as good (19 and 107), but it
  makes one cut of two small runs with the car really back in between.
- The lap itself is a test (`LimitsTest`, with its own copy of the track). The 12 other stored test laps keep their verdict.

## Animals that stand together (owner-approved plan, 2026-12-27)
Cows, pigs, sheep and chickens of one kind in a pen are one entity with "×12" over it (`Herds`, config `animal-stacking`).
Why: every animal costs a tick and every viewer's client a model; a farm is the one place where dozens stand still.
- **The others are inside the front animal.** One stays a real animal, the rest are kept whole in its own data: the bytes a
  chunk save would write (health, variant, uuid, how it once spawned, everything). No list beside the world, so nothing can
  disagree with it: they are saved, unloaded and backed up in the same write as the front. Nothing about an animal is
  averaged or guessed; one that can't be read stays in the data and the log says so.
- **One uuid always stands for the same animals.** Chunks are saved at different moments, so after a kill -9 an animal that
  walked can be on disk twice. Paper deletes the second one with the same uuid, and a stack would take everybody inside with
  it. So a front goes on under a new uuid whenever somebody joins or steps out (it remembers who it was), both copies come in,
  and they are compared animal by animal: each stays once ("is in the world twice" in the log).
- **What is a pen:** a flood fill from the animal finds no way out: steps up one block, any drop, swimming, open gates; at most
  400 spots. An unloaded chunk counts as a way out. One that stands on the gate can leave; the ones inside still can't. **Together:** at least 5 of the exact same kind (species, variant, wool colour,
  shorn or not), in one chunk, each a minute in the pen without anybody touching, hitting or luring it, within 5 blocks. So a
  wild herd never stacks, nor do two animals somebody just led home. Later ones join the stack one by one after their minute.
- **Never in a stack:** a name, a lead, a saddle or anything else worn, a rider, a boat, babies, love, the 5 minutes after breeding, fire,
  potion effects, a team or tag, any plugin's data on it (pets, the lucky block's sheep).
- **At most 24 in one.** Vanilla crushes the 25th animal on one spot (`max_entity_cramming`), so a bigger stack could die of coming apart.
- **What one would do, one does.** Killing brings out the next one. Shears, dye, a name, a lead, food, a saddle: the clicked one
  stays itself and steps aside, the others are their own stack beside it. Eggs: everyone keeps their own timer.
  Wool: each shorn sheep rolls vanilla's 1 in 1000 a tick and needs grass on a spot of the pen, which it eats.
- **What would hit everyone hits everyone** (lava, fire, falls, TNT, drowning, suffocation, a car, splash potions, a sweeping
  blade, a piercing arrow): they come apart first, and each takes its own damage. They stack again after a calm minute.
- **The 32 animals per chunk count everyone** (`SeasonGuard`, `TestGuard`).
- **Off = apart.** `animal-stacking.enabled: false`: stacks in loaded chunks come out, up to 8 every 5 s and only where there is
  room; the rest when their chunk loads. **Taking the plugin away is not the off switch:** the front lives on as one animal with the
  others asleep in its data (they wake up when the plugin is back), but if it dies meanwhile they are gone. So switch it off
  first and keep the jar until the farms were loaded once.
- **The world download** (`tools/archive_world.py`) lets them out in the copy (`tools/unstack_herds.py`): vanilla would show one cow.
- **Not like vanilla:** a stack walks, panics, follows food and is pushed as one; no cramming inside it; it goes through
  a portal whole; when lightning hits, one pig turns and the others step out unhurt; sheep inside a woolly stack don't graze, so the grass
  stays greener; a shorn one steps out where it ate; eggs drop where the front stands; a baby zombie can't ride a stacked
  chicken; wild animals in a natural hollow without a way out count as penned; a stack counts as one for natural animal spawns.

## Monsters per player: 70, like normal Minecraft (owner 2026-12-28)
- For a day (release 3, 12-27) it was 50, to save server time. Measured properly that saves only 0.5-0.8 ms a tick (5-7 %), so the owner went
  back to 70. `spawn-limits.monster` in smp/config/config/paper-world-defaults.yml. The reasoning and the numbers behind the 50:
- Bukkit's limit of 70 is made for monsters spread over the 17 x 17 chunks vanilla spawns in. Paper counts it per player, and with our
  simulation distance of 6 they all stand in 13 x 13: 1.7 times as crowded. 41 would be vanilla's density, 50 stays 1.2 times above.
- Measured on a test PC with a small Celeron (`client/test/herd_bench.py`, rows `mobs-<limit>-<players>`; night, players standing still
  far apart, a fresh warmed-up server per run, 2400 ticks, mean of three runs; only our plugin, the players run on the same PC):

| limit | players | monsters | average ms | p95 | worst tick of the three runs |
|---|---|---|---|---|---|
| 70 | 1 | 71-72 | 7.3 | 9.4 | 35 |
| 50 | 1 | 51-52 | 6.8 | 9.0 | 42 |
| 40 | 1 | 41-42 | 6.7 | 8.8 | 37 |
| 70 | 3 | 222-235 | 17.0 | 20.3 | 57 |
| 50 | 3 | 161-165 | 16.2 | 19.4 | 68 |
| 40 | 3 | 128-130 | 15.6 | 19.1 | 56 |

- **These averages are too low** (the test clients were never sent our plugin's own messages, so the real figure is higher; found 12-30, to be repeated).
  The difference between the limits should hold, because every row lacks the same.
- So 50 instead of 70 saves about 0.5 ms with one player and 0.8 ms with three (5-7 %): small. An earlier single run on a faster PC,
  without a proper warm-up, had shown far more (4.1 against 2.6 ms); don't use it. The worst ticks don't follow the limit.
- Spawners, raids, patrols and trial chambers don't count and aren't touched. A dark-room farm makes at most as much less as the limit is
  lower (-29 %), and only while monsters wait in it instead of dying; one that kills at once is held back by the spawn attempts, not the limit.

## Our own resource packs are forced (owner 2026-12-28)
- `smp-guns.zip` (guns, cars) and `smp-icons.zip` (the signs in texts and on buttons) can't be switched off, moved or covered by another pack.
  FolderRepositorySource makes them required + fixed, PackRepository keeps them last (= on top; icons above guns) whatever a screen or
  options.txt asks for. The players' own choice among the curated packs works below them and is remembered.
- **Hidden, not shown locked:** there is nothing a player can do with them.
- They stay in options.txt, unlike vanilla's fixed packs: left out, the list would differ at every Done and everything would load again.
- **A load that fails** drops the player's packs and keeps ours. If it fails again with only ours, one of ours is broken: the game
  goes on without them until the page loads again. Vanilla would end the session there; a broken icon must never keep anybody from playing.

## The action bar and the chat (2026-12-29)
- Where the chat's lines reach under vanilla's place (68 above the bottom), the line goes just above the topmost of them, and back once that place is free. Text, colour and
  timing are the game's own.
- A message moves once at most, so it doesn't climb with every new line. Covered again after that, or without room above the chat (a very tall one, or the open chat at
  1280 x 720), it is drawn over the lines on a dark ground.
- Up there it keeps off the crosshair, a title, the drift arc and points, the sidebar, the gauges and a phone's buttons; on a crowded phone it gets smaller, never under 70 %.
- The line under the crosshair ("LOW AMMO", "RELOAD", "click to play", a schematic's arrow) keeps its place free all the time, shown or not (**P**): otherwise the bar would
  jump whenever one of them comes or goes. A long line gets narrower beside the ammo panel (a passenger's panel is as high as vanilla's place for the bar).
- The lucky block reel is the one exception to "moves once" (**P**): a bar that stands where the reel starts makes room for it, onto the chat on its dark ground, and stays there.
- Lying and upright phones: ten lines of chat end below the middle of the screen, so the bar never gets to these; a phone never shows "click to play".
- A new thing on the HUD that can stand between the chat and the middle of the screen has to be added to `SmpActionBar.spot`.

## Race medals (2026-12-29)
- Owner: on from the start, their times changed on the live server once real laps are in; first laps bronze at most, gold well ahead of them.
- Gold is for a strong player after a good evening on the track, silver for a good, regular player, bronze for somebody who has learned it. Measured against the
  quickest lap a search found with a keyboard's keys: on the cars of before this update a strong player's best was 0.98 × (Foundry) and 0.99 × (Ridgeway) of it,
  their first lap 1.16 ×; on dirt 1.12 × (Quarry Dash), perhaps a first run. Others were 2 to 3 % behind them. So circuits 0.985, 1.02, 1.06 and dirt 1.00, 1.04, 1.10 (**P**).
- Cars nobody has searched a lap for yet have an estimate on the hard side: easier times can follow any day, a medal that was too easy stays.
- A medal is stored when it is won and never taken: stricter times, another layout and a records reset leave it. The other way round, times that are too easy for a
  day give medals that stay, so a line far from the car's known lap (gold under half of it, bronze over three times) is not used.
- Medals from before the update (worked out from the boards then, by the simple driver's lap) are taken over once, on the first start.

## A finish says the time at once, the place when it is certain (2026-12-30)
- Two cars 14 ms apart were both told "1st": the news of the earlier crossing came in last. Now the line says "finished" and the time, and the place follows once
  nobody still driving can come in before it: every car's report says how soon it could be at the line (its own time, plus the straight way there at 120 blocks/s, plus its
  penalties; 0.1 s of margin for its clock). Usually that is one report later; after a time penalty it can take as long as the penalty. A car that goes silent near the
  line keeps it open until it is back, out, or out of time; the results always have the place. Wins and podiums are counted from the results, medals only in time trials.
- Whoever drops out of a running race leaves one line in the server's log with the reason and where they were (`race: … is out on …`).

## Drift together and the menu's tabs (2026-12-30)
- Owner: drifting is for several players too, and the menu must make obvious whether one goes in alone. The Lot was taken for a drift map with a hidden end: it and the
  Proving Ground have a Practice tab of their own.
- Cars go through each other on drift maps (owner, 2026-12-30): with contact one player can end another's run, and the runs with others would need boards of their own.
- The Lot is open with others too, as practice without records (owner, 2026-12-30); the Proving Ground stays solo.
- Gold is with others, green is solo, everywhere in the menu, also what the mouse is on (owner, 2026-12-30: "very clear").

## Rounding off the race update (owner, 2026-12-29/30)
- **Cars have our own names everywhere** (menus, chat, Discord, docs): never a real brand, because the reader has to recognise one name for one car.
- **A race menu says at first sight whether you drive alone or with others:** gold and two people = with others, green and one person = solo.
- **A new side server gets everything the others have,** checked against the list of places that name an existing one (`grep -rn kitpvp`): cross-server chat, Tab list,
  Server Links and wheel, velocity-return, gateway, /help and hints, friends, stats, bot, watchdog, backup, launch rehearsal, phone and controller. Racing went live
  without its Tab list and first without its drift maps, both because nobody compared.
- **A map that fails its drivability test stays closed, the test keeps its marks** (2026-12-30, Bayline): `race.tracks-off` leaves it out of the build, the menu and the boards, and the
  other highway doesn't wait for it. Opening it makes `HighwayTest` ask for it again.
- **No finish place is announced before it is certain:** the time at once, the place when nobody can still come in ahead (`drift-together`).

## Other cars are drawn where they are now (2026-12-30)
- Owner, after a race with somebody at 250-300 ms: "he kept rubberbanding boosting in front of me and the same for me on his screen".
- Drivers now see the others in the present (a guess from the newest news), not 0.45 s in the past. The price: a sudden brake is seen late and
  the car eases back, instead of every close race jumping back and forth. A guess may block our car, never push it, and decides nothing on the server.
- Measured and rejected: the joint simulation switched off, others steadily in the past (no jumps, but 12 to 17 blocks behind, and side by side the
  two screens disagree nearly all the time about who is ahead); the full car physics on the last known input for the guess (0.8 to 1.0 blocks
  off after 0.35 s against 0.6 to 0.8 for turn rate and acceleration: keys are up again 80 ms later, and it costs far more). docs/CARS-PLAN.md § Netcode, "The others in the present".

## Fullscreen across servers (2027-01-01)
- A server switch stays a new page (§ Phones switch game pages cleanly), so fullscreen does end; the first press brings it back. The press does its own work first: in the running game it is taken
  0.3 s later, and a button still held waits for its release unless the mouse is caught, because the page changes its size under it. Escape and F11 keep their meaning.
- The note says nothing about where it may be used except "a page that one of ours led to" (the referrer) and 15 minutes: the waiting pages pass it on without knowing about it, a typed address doesn't count.
- **Not built: an outer page that keeps fullscreen, with the game in a frame.** Tried roughly in Chromium (GTX 1080, 1280x720, flat test world, 6 switches smp <-> racing, memory of the page's process after a forced
  clean-up): new page each time 544 -> 508 MB, peak 703; frame 560 -> 623 MB, peak 787; a new frame each time 548 -> 608 MB, peak 956. So the old game is mostly let go, but it creeps up by about 10 MB a switch.
  Fullscreen did stay on over a switch. Against it: a click is still needed to catch the mouse; the keyboard lock works only from the outer page (else Ctrl+W closes the game); fullscreen asked for inside the
  frame, as the game and section 14 do today, was gone at the next switch, and the keys with it; `frame-ancestors 'none'` would have to go from the game pages and the waiting pages, and Discord's login
  has to break out of the frame. All of that to save one click the player makes anyway.
