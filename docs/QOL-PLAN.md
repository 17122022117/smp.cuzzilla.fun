# SMP season QoL: features in smp-polish + squaremap

## Context
The owner wants quality-of-life for the month-long season. Decisions from the brainstorm (2026-12-04):
- **Build it into smp-polish**, our own plugin, controlled by sneaking and clicks, so players still see only vanilla
  commands plus our own (/flair, /stats, and now /warp). No third-party QoL jars.
- Constraints: browser client (server-side only; no client mods; no server resource packs because of the pack
  lockdown), Paper 26.3 (e.g. CoreProtect and EssentialsX have no 26.3 build yet), a weak homelab CPU.
- Not chosen: teleports like /home, /spawn, /tpa (replaced by secret warps), admin safety net (CoreProtect).

## Features (all in `smp/polish/`, season world only unless noted; each one can be switched off in config.yml)

1. **Veinminer**: sneak + mine with the right tool.
   - Ores (every ore type incl. deepslate, nether gold and quartz; **not** ancient debris) with a pickaxe.
   - Whole trees (logs of the same type, connected, leaves untouched) with an axe.
   - Max 64 blocks; 1 durability per block, stops before the tool breaks; Unbreaking, Fortune and Silk Touch apply
     (use `breakNaturally(tool)` per block); drops gather at the first block.
   - **Hunger cost** (owner): every extra block adds the exhaustion that mining it by hand would
     (`player.setExhaustion(+ n × veinminer.exhaustion-per-block)`, default 0.005, vanilla's value per broken block).
     It's configurable. Vanilla's value is tiny (64 blocks ≈ 0.3 exhaustion; 4 exhaustion = 1 hunger point), so if it
     should be noticeable the owner can raise it, e.g. 0.05 → a full 64-block tree costs about 1 drumstick.
     Stops when the food level reaches 0 (no veinmining while starving).
   - Pure part (`core/Vein.java`): flood fill with a limit, ore/log tag matching → JUnit tests.
2. **Inventory sorting**: a click gesture sorts a chest, barrel or shulker, or your own inventory (main 27 slots, not the
   hotbar). Order: by item type/category, then merge stacks. The trigger has to be one the browser client really sends
   in survival. Test candidates in the e2e stack (shift + right-click an empty slot; right-click an empty slot with an
   empty cursor), then pick one that doesn't conflict with vanilla behaviour. Pure part `core/Sorter.java` + tests.
3. **Graves** on death (replaces item drops; keep_inventory stays off).
   - A grave block (player head on the death spot, or the first safe air block above void/lava) holds the items and
     the XP the player would have dropped.
   - 0–10 min: only the owner can open it. 10–30 min: anyone can. After 30 min: the grave is removed and its items
     drop on the ground (they then despawn normally).
   - Opening shows a chest-style GUI; taking everything removes the grave. The grave block can't be broken, exploded
     or moved by pistons.
   - Saved in a `graves.yml` store (same pattern as `Store.java`), so graves survive restarts; timers count real time.
   - Pure part `core/GraveClock.java` (state at time t: OWNER_ONLY / PUBLIC / EXPIRED) + tests.
4. **Death coordinates**: on respawn, a private line with the coordinates and dimension (= where the grave is), in the
   brand voice.
5. **AFK**: no movement, chat or interaction for 5 min → AFK. Shows a `zzz` tag in the tab list (new placeholder
   `%smppolish_afk%`, used in the TAB config) and `player.setSleepingIgnored(true)`, so AFK players don't count for sleep.
6. **Sleep**: 30% of the non-AFK players. DONE differently than first planned: vanilla's `setSleepingIgnored` only fakes
   AFK players as sleepers (they still count in "needed"), so smp-polish sets each QoL world's
   `players_sleeping_percentage` every second to the value that makes vanilla need exactly ceil(30% of non-AFK), min 1
   (`core/SleepMath`). No ops.sh step needed.
7. **Crops**: right-click a fully grown crop (wheat, carrots, potatoes, beetroot, nether wart, cocoa) → drops +
   automatic replant (one seed is used up). **Trample protection**: farmland can't be turned into dirt by players or
   mobs jumping on it (cancel the PHYSICAL interaction / EntityInteractEvent on FARMLAND).
8. **Secret warps** (`/warp`, the only new command):
   - `/warp set [label]` → the server generates an unguessable code (e.g. `k7q-2mx`, from a 32-character alphabet without
     look-alike characters) and tells only you. Your label is private.
   - `/warp <code>` teleports anyone who knows the code. `/warp list` shows only your own warps (code + label).
     `/warp delete <code>` works on your own warps only.
   - Codes never show up anywhere public: no tab-completion of codes, not in chat logs or the Discord bridge, and
     Paper's "issued server command" log line for `/warp` is fine since the console is the owner's.
   - Rules: **cooldown only**, 5 min between warps (configurable). Max 3 warps per player (configurable). A wrong code
     answers "no signal at that code" and counts against a small brute-force limit.
   - Store `warps.yml`. Pure part `core/WarpCodes.java` (generate, normalise, validate) + tests.
   - Audit: add `/warp` to the allowed player tree (test_polish regression test, PLAN.md §3, DECISIONS.md).
9. **Web map** (third-party, the one exception): squaremap 1.4.4 (Modrinth, has a 26.3 build), **players hidden**,
   overworld + nether with the nether roof hidden.
   - Served by nginx at `https://play.smp.cuzzilla.fun:8443/map/` behind the same Discord `auth_request` as /game/.
   - squaremap's internal web server listens only inside the Docker network; nginx proxies to it.
   - Hide `/squaremap` via `hide-commands`.
   - Note for the owner: the map still shows what's built (bases are visible from above).

10. **Discovery (owner rule, applies to every player feature from now on):** players are told, lightly, that each
    feature exists. Nothing in their face; each hint is shown once per player.
    - **One-time contextual hints** (action bar, brand voice, stored per player in `Store` so they never repeat):
      - first ore or log mined without sneaking → "▚ sneak while mining to take the whole vein"
      - first container opened → the sort gesture
      - first fully grown crop broken by hand → "right-click to harvest + replant"
      - on respawn after a death → the coordinates line also says the grave rules (10 min yours, 30 min total)
      - first night with others online → "30% asleep skips the night"
    - **First join of the season**: one short welcome line listing the features + "/help for the rest".
    - **/help**: the Default index (smp/config/help.yml) gets a "things you can do here" preamble naming the
      non-command features, with /warp next to /flair /stats.
    - Every hint can be switched off in config.yml (`hints.*`). Tests: each hint appears exactly once, is branded
      (brand checker), and doesn't come back after a relog or restart.
    - Record the rule as a project convention: DECISIONS.md ("Every player-facing feature ships with a light, one-time
      discovery hint") + CLAUDE.md conventions + a feedback memory, so future features follow it.

## Files
- `smp/polish/src/main/java/fun/cuzzilla/smp/polish/`: new `Veinminer.java`, `Sorting.java`, `Graves.java`,
  `Afk.java`, `Crops.java`, `Warps.java`. Register them in `SmpPolish.onEnable` the way `Milestones` is.
  `/warp` goes in `PolishCommands.java` next to /flair, /stats. Pure logic goes in `core/` next to `Season`, `FlairRules`.
- `smp/polish/src/main/resources/config.yml`: new sections (veinminer, sorting, graves, afk, crops, warps) with
  defaults. `hide-commands` gets `squaremap`. Messages go through `Lines`/`Brand` like the milestone lines.
- `smp/plugins/TAB/config.yml`: the AFK tag in the tab list row.
- `smp/config/help.yml`: add `/warp` to the Default index.
- `docker-compose.yml`: `squaremap` in MODRINTH_PROJECTS (pinned version id); expose its port only on the internal
  network. `nginx/mc.conf`: `location /map/` with auth_request + proxy. `ops.sh`: the sleep gamerule in `phase season`.
- Docs: DECISIONS.md (new section "Season QoL"), STATUS.md, BRANDING.md (message tone). NOT the README: it stays a
  low-key teaser and never lists server features (CLAUDE.md).
- Tests: `client/test/stack.py` loads the new config; new e2e file `client/test/test_qol.py`.

## Test environment (built FIRST, as much effort as the features)
The owner's bar: every aspect works, nothing is exploitable, everything is branded. So the test environment is built
before the features, and each feature lands only with its tests (test-first per feature).

### Layer 1: unit tests (JUnit, fast, no server)
- All decision logic lives in pure `core/` classes: `Vein` (flood fill, cap, tag matching, durability/hunger budget),
  `Sorter` (order, merge only for identical item data), `GraveClock` (states at t, boundaries 9:59/10:00/29:59/30:00),
  `GraveXp` (vanilla dropped-XP formula), `WarpCodes` (generation, normalisation, no look-alikes, entropy),
  `Cooldowns`, `AfkTracker`, `SleepMath` (30% of non-AFK, rounding, 0 active players).
- Property-style tests for invariants: sorting never changes the multiset of items; a vein never exceeds the cap or
  leaves its world/height; codes never collide in 1e5 generations.
- **JaCoCo coverage gate: ≥ 90% lines on `core/`**; the build fails below it.

### Layer 2: in-server integration tests: DROPPED (2026-12-04)
MockBukkit v26.3 4.130.1 crashes at startup with every 26.3 paper-api build (its data lacks the `minecraft:world_clock`
registry). These cases run on the real Paper server instead, through the test hooks (more faithful anyway).
Retry when MockBukkit catches up.
- Listener-level tests without a browser: events in → world/inventory state out (veinminer drops + tool damage +
  exhaustion, grave creation and protection, crop replant, trample cancel, warp cooldown persistence).

### Layer 3: e2e on the local stack with the real browser client (`client/test`)
Harness upgrades in `client/test/stack.py` + a new `qol_fixtures.py`:
- **Season-mode stack**: a survival, normal-difficulty world (fixed seed) instead of only the creative test world, with
  a private test config that turns on all QoL features.
- **Two (or three) players**: a second Discord ID in the stub's member list + `stack.cookie(uid)` → separate browser
  contexts, needed for every "someone else" case (graves, warps, chests, sleep).
- **Scenario builder**: RCON helpers that build exact setups with vanilla commands (`fill`/`setblock` an ore vein,
  a tree, farmland + crops, chests with given items; `give` items with enchantments/names/data; `tp`, `kill`,
  `effect`), then check results with vanilla queries (`execute if block`, `data get`, `clear <p> <item> 0` for counts).
- **Test clock**: smp-polish reads time through one `Clock`. A console-only `smppolish clock +10m`, compiled in but
  only registered when `SMP_POLISH_TEST=1` (never set in compose), fast-forwards graves, AFK, cooldowns. A JUnit test
  checks it doesn't exist without the env var.
- **Item-count ledger**: before/after totals of every item across player inventory, graves, containers and ground
  entities. This is the core dupe detector, used by every exploit test.
- **Brand checker**: captures every chat line, action bar, title and GUI title a test triggers and asserts each comes
  from config.yml lines (exact text, brand prefix and palette), with no Bukkit/plugin default text
  ("You do not have permission", stack traces, raw MiniMessage tags).
- One file per feature: `test_qol_veinminer.py`, `_sorting`, `_graves`, `_warps`, `_crops`, `_afk_sleep`, `_map`,
  `_commands`.

### Exploit matrix (each line = at least one test)
- **Veinminer**: can't break grave blocks or anything outside the tag; never more than 64 blocks; no ancient debris;
  stops before the tool breaks and at food 0; exhaustion matches n × per-block; Fortune/Silk Touch stay correct with
  no extra drops (ledger); doesn't run without sneaking or with the wrong tool; stops at unloaded chunks and world
  borders.
- **Sorting**: no dupes or losses (ledger) while another player has the same chest open, with an item on the cursor,
  with hoppers moving items, or when two sorts land at once; items with different data (enchants, names, damage, shulker
  contents, books) never merge; armour, offhand and hotbar untouched; can't sort a grave GUI or other players'
  inventories; ender chest works on your own only.
- **Graves**: items come out exactly once (ledger, two players opening at the same time); no hoppers, pistons, TNT,
  creepers, lava, water, falling blocks, endermen or veinminer can break or drain them; deaths in the void, lava, the
  Nether roof, the End void or at build height → safe placement; empty inventory → no grave; Curse of Vanishing items
  vanish; totem deaths make no grave; correct XP; protection boundaries at 10/30 min; persists over a server restart
  mid-timer; expiry in an unloaded chunk still drops the items exactly once; the owner logging out doesn't matter.
- **Warps**: a code never leaks (no tab-complete, not in /help, not over the Discord bridge, not visible to other
  players); a wrong-code limit stops brute force; the cooldown survives relog and restart; unsafe destinations (now
  inside blocks or lava) are refused or offset safely; max 3; only the owner can delete; works while riding, with a
  pearl in flight, across dimensions without dupes or ghost entities; codes are case-insensitive.
- **Crops**: replant uses up one seed (ledger), only fully grown crops, bone meal behaviour unchanged; farmland survives
  players, mobs and falls.
- **AFK/sleep**: 30% of non-AFK players skips the night; an AFK player can't block it; any action clears AFK; the tag
  shows/hides in TAB.
- **Map**: `/map/` without a session → login redirect; with one → map; no player positions in any map JSON; nether
  roof hidden; CSP header present; `/squaremap` hidden from players.
- **Commands**: the non-op tree = vanilla + /flair /stats /warp (extends the existing audit test).

### Mutation checks (proof the tests can fail)
Every feature's e2e tests are rerun once with the feature switched off through the test-only private config
(`QOL_MUTATE="crops.enabled=false" .venv/bin/python -m pytest -q qol/test_crops.py`); the tests guarding it must fail.
AFK off → 9/10 fail (the pass is the sleep hint); sleep off → all 3 sleep tests fail.
Veinminer off → 10/14 fail (passing: 3 wrong-tool + log-build, which assert "nothing extra"); trees off → tree test fails.
Sorting off → 10/12 fail (passing: cursor-click and furnace, which assert "no sort").
Graves off → 10/12 fail (passing: no-grave cases + brand); `graves.indestructible=false` → the survival test fails.
Warps off → 8/9 fail (passing: the command tree, /warp stays registered).
Crops (2026-12-04): harvest off → 9/12 fail (the 3 passing are trample + "must not harvest"); trample off → both
trample tests fail.

### Layer 4: performance + review
- Timing checks on the stack: a 64-block vein and a full sort stay under a small per-event budget; graves/AFK checks
  don't tick per player per tick; `/mspt` with three bots active stays near baseline.
- Before each feature merges: `/code-review` on the diff plus a written exploit checklist sign-off in DECISIONS.md.

### Build order
1. Harness (season stack, players, scenario builder, clock, ledger, brand checker) + JaCoCo gate, all green with the
   existing suites.
0. Write down the discovery rule (DECISIONS.md, CLAUDE.md, memory).
2. Features one at a time, tests first, each with its discovery hint: crops → AFK/sleep → veinminer → sorting →
   graves → warps → map, then the welcome line + /help preamble.
3. Docs (DECISIONS, STATUS, BRANDING; never the README), leak scan (`cd teaser && npm test`), push. The owner restarts the
   homelab; then check logs, `/map/` logged in/out and `/mspt` live.
