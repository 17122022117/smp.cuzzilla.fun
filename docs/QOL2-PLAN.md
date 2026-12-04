# Season QoL batch 2 + client/infra fixes (multi-session plan)

## Context
Batch 1 (crops, AFK/sleep, veinminer, sorting, graves, warps, map) is live. The owner asked three questions and
requested 7 more features plus client, seed, season-end and anti-lag work, with the same test rigor, and expects the
work to span several sessions. So this plan becomes `docs/QOL2-PLAN.md` (step 0) with a checklist in STATUS.md;
every package below is independent, ends with tests + commit + push + STATUS tick, and can be picked up cold.

## Answers to the owner's questions (to put in DECISIONS.md)
- **Grave cap**: there was none. New (owner): max 3 per player; a 4th death breaks open the OLDEST grave at once (items
  drop there, exactly once) and the player is told (chat line with its coordinates). Warn already at the 3rd grave.
- **Phantoms**: vanilla only resets "time since rest" for players who actually slept. Owner: keep vanilla (no change).
- **warp-not-yours**: only for `/warp delete`: anyone who knows a code can USE it, only the owner can delete it.
  Reword the message: "only the owner of that code can delete it".

## Ground rules (same as batch 1)
- Everything in smp-polish where possible; player commands visible: vanilla + /flair /stats /warp + new
  **/vault /trade /image** (update the command-tree test, help.yml, PLAN/DECISIONS).
- Each feature: pure `core/` logic + JUnit (≥90% gate), e2e in `client/test/qol/` with real browser players, exploit
  cases with the item ledger, brand checker on every message, one-time discovery hint + welcome/`/help` mention,
  mutation check (feature switch off → its tests fail), perf check where it does work per tick.
- Season worlds only (`qol.worlds`). Deploy at the end of each session that finishes a package (owner restarts are
  now allowed for me: exact `docker compose restart|up -d smp|velocity` forms; nginx root steps stay with the owner).

## Package 0: docs + quick fixes (first, ~small)
- [x] Write this plan as `docs/QOL2-PLAN.md`; STATUS "NOW" checklist with packages A-H; DECISIONS entries (answers above).
- [x] GitHub About still says "A two-week Minecraft season": `gh repo edit --description "A month-long Minecraft season. Coming soon."`
- [x] README header: `# SMP.CUZZILLA<sub>.FUN</sub>` makes ".FUN" small → `# SMP.CUZZILLA.FUN`.
- [x] Warp message reword. (Grave cap: Package A.)

## Package A: small gameplay changes (one session)
- [x] **Grave cap 3** (`Graves.java`, config `graves.max-per-player: 3`): on the 3rd grave a warning line; a 4th death
  expires the oldest immediately (reuse the expiry path: chunk load, drop once, remove, save) + message with coords.
  Tests: 4 deaths → oldest dropped exactly once (ledger), 3 remain, messages branded.
- [x] **Twerking crops** (`Twerk.java`): each sneak-down in a QoL world (≤4 counted per second per player) has a 15%
  chance to apply one bone-meal step (`Block#applyBoneMeal`) to one random growable within 3 blocks (crops, saplings,
  stems, berries; not grass/flowers spreading). Config `twerk.chance/radius/max-per-second`. Hint the first time a player
  sneaks next to crops. Tests: seeded chance via test hook, rate limit (spam 40 sneaks/s → ≤4/s counted), radius, no
  effect outside QoL worlds, mutation.
- [x] **No "Too Expensive!" cap** (anvil): `PrepareAnvilEvent` → `AnvilView#setMaximumRepairCost(huge)`. Risk to verify
  in the real client: RESOLVED, the browser client takes 40+ results fine once the server allows it; the real cost is
  also shown in the action bar (the client may label it "Too Expensive!"). Tests: 45-level combine
  succeeds and charges 45 levels in the browser client; can't take with too few levels.
- [x] **Mending + Infinity on a bow** (anvil only, as vanilla books): `PrepareAnvilEvent` result keeps both when the
  base/addition hold them; cost = vanilla-like. Tests: book+bow both orders, enchanting table unchanged, other
  exclusive pairs (e.g. Sharpness+Smite) still blocked.
- [x] **Fishing like 1.15**: treasure anywhere (no open-water rule) at vanilla rates incl. Luck of the Sea.
  `PlayerFishEvent(CAUGHT_FISH)`: if `!hook.isInOpenWater()`, re-roll the catch category with vanilla weights
  (fish/junk/treasure from the fishing loot tables with luck) and replace the caught item. Pure `core/FishingRoll`
  (category weights by luck level, statistical test). e2e: 1×1 water hole, many catches via test hook → treasure share
  ≈ vanilla open-water rate (±tolerance); open water untouched.

## Package B: /vault (one session)
- 9 slots per player, forever, opened anywhere with `/vault`; refused while in combat (dealt/took PvP damage in the
  last 15 s; config). Items live in `vaults.yml` (base64 bytes, atomic save like graves) + GUI like the grave GUI but
  owner-only and two-way; one live inventory per player (a second open = same instance); saved on every change and
  close; not dropped on death (it's not on the player).
- Exploits to test: dupe via close/reopen spam, disconnect with GUI open, server restart mid-edit, death with GUI open,
  shift-click/drag/number-key into+out of the vault, a shulker box in the vault (allowed? yes, it's 9 slots), opening
  another player's vault (impossible), combat lock, ledger conserved through restart.
- Hint: first death message mentions /vault; welcome + /help mention it.

## Package C: /trade (one session)
- `/trade <player>` anywhere (owner), the other gets a clickable request (60 s), `/trade accept|deny`; a shared
  2-sided GUI (your 4×4 left, theirs right), both "ready" toggles, then a 3-second countdown that resets on any change;
  swap happens atomically on the main thread; leftovers that don't fit drop at the receiver's feet (never lost).
  Cancel on: close, disconnect, death, either player's inventory full-check, world change.
- Exploits to test: changing items during the countdown, closing at the last tick, disconnect mid-trade, both
  trading with a third player at once (one trade per player), shulker/bundle contents, ledger across both players.
- Hint: first time a player is within 5 blocks of another for a while → "/trade <name>".

## Package D: /image (two sessions: core + placement)
- `/image <url> [auto | <w> <h>]` (max 4×4; `auto` picks w×h from the image aspect ratio within 4×4). Requires
  and consumes from the inventory: w×h empty maps + w×h item frames (glow frames optional later). Look at a wall: the
  picture is hung there (top-left = the looked-at block's face), refusing if any spot is blocked/occupied.
- Fetch safely (homelab is on a LAN): https only, resolve DNS once and refuse private/loopback/link-local/CGNAT IPs
  (SSRF), no redirects to such hosts, ≤5 MB, 10 s timeout, png/jpeg/webp/gif (first frame), max 4096² decode;
  async download + resize + dither to the map palette off the main thread; rate limit per player (e.g. 1 per 30 s).
- Store pixels per map id in plugin data (survive restarts; custom `MapRenderer` re-attached on load).
- Every image logged (player, url, map ids, coords); console `smppolish image delete <mapId>` blanks it.
- Tests: core (aspect → w×h, dithering palette, URL/IP validation incl. tricky cases: IPv6, decimal IPs, DNS to
  127.0.0.1), e2e with a local test image server (allowed via a test-only override), resources consumed exactly,
  wall placement in the browser client, refusal messages, restart persistence.

## Package E: browser client (needs a client rebuild + push-client; one session)
- [ ] **V-Sync forced**: the client supports it (`FramePacer`: vsync → requestAnimationFrame). Force `enableVsync=true`
  and max-fps "unlimited" on boot (SmpLock/overlay) and replace the toggle with a locked one, so input/stutter is
  consistent. Verify in the Playwright suite (option stays on after a reload).
- [ ] **Check by hand: pointer lock after reopening a screen.** The e2e harness saw the page keep pointer lock while a
  container screen opened from chat (clicks then land outside the window, server slot -999); the driver now calls
  exitPointerLock. In a real Chrome/Safari: close a chest with Esc, type /vault, try clicking items at once. If it's
  real, release the lock in the client whenever a screen opens (SmpLock screen hook).
- [ ] **Browser shortcuts**: default sprint key off Ctrl (Ctrl+W/T/N close/open tabs and can't be blocked) → R (or
  toggle-sprint), keep double-tap W; `beforeunload` "Leave smp.cuzzilla.fun?" while in-game (smp-guard.js); in
  fullscreen request `navigator.keyboard.lock()` (Chromium) so Ctrl+W etc. reach the game. Tests in client/test.

## Package F: world seed protection (small)
- Players can't run /seed (op only, hidden) and the browser client can't load seed-cracking mods. Remaining routes:
  structure/decorator-based cracking and the hashed seed in the login packet. Do: Paper world config
  `feature-seeds.generate-random: true` (structures/features no longer follow the world seed), set a random secret
  `SMP_SEED` (private .env only), check Paper's option for the hashed seed sent to clients and enable it if it exists;
  document in DECISIONS. Verify: /seed denied for a player (command-tree test), config present.
- Research (2026-12-05, Paper 26.3 #273 generated configs): world config `feature-seeds.generate-random-seeds-for-all`
  (default false) randomises feature/decorator seeds; Spigot `world-settings.default.seed-village/desert/igloo/jungle/
  swamp/monument/shipwreck/ocean/outpost/endcity/...` set the structure placement salts. Crackers (SeedCrackerX)
  recover the 48-bit STRUCTURE seed from structure positions, then use the hashed seed from the login packet to
  finish; with random secret structure + feature seeds there's nothing to recover. Paper has no "hide hashed seed"
  option. spigot.yml is in the PUBLIC repo → the secret salts must come from the private .env through the existing
  `CFG_*` placeholder replacement (`seed-village: ${CFG_SEED_VILLAGE}` …), generated once by an ops.sh command.
  Set before the season world is generated (changing them later moves future structures only).

## Package G: anti-lag + anti-nuisance (two sessions)
- Paper config tuning for the season world (`smp/config/config/paper-world-defaults.yml`): item/xp merge, per-chunk
  entity limits for arrows/items/xp, hopper + redstone optimisations (alternate current), villager/AI cost limits.
- Farm limits: animals per chunk (32), villagers per chunk (configurable); breeding refused above the cap (message).
- SeasonGuard (reuse TestGuard pieces, tuned loose): redstone throttle for runaway clocks/flying machines only;
  per-chunk entity caps (items, xp, boats, minecarts, armor stands, falling blocks); TNT per chunk per second; one
  living wither per player; chat/command rate limit, sign and book size caps. Each pause/refusal → Discord note to
  the owner with coordinates (bot event).
- Lag watchdog: smp-polish samples tick time; sustained >40 ms → find the worst chunk (entities/redstone counters)
  → Discord note. Dynamic view distance: lower by 1-2 under sustained load, restore after.
- Tests: lag machines from the TestGuard suite in survival (must be paused), normal farms (must NOT be), caps,
  Discord events, perf.

## Package H: season end (Ramadan over) (one session, before launch)
- After day 30 (season length from the private file): "museum" mode: everyone in adventure, no damage, no block/
  container/entity changes, no pickups, chat stays; day recap posts a final summary. `./ops.sh phase museum`.
- World download: `./ops.sh archive` zips the world (season dims) to `/var/www/mc/download/` served by nginx behind
  the Discord login (`/download/smp.cuzzilla.fun-season-1.zip`); announced in game + Discord.
- Tests: museum mode blocks every change type (break/place/containers/buckets/pistons via players/entities, item
  drops/pickups), still allows walking/looking/chat; archive opens in a clean local Paper.

## Order + session split
0 → A → B → C → E → F → D → G → H (H must land before the season ends; E before the friends' browser test).
Each session: read STATUS "NOW", take the next unchecked package, finish it fully (tests, mutation, docs), deploy.
