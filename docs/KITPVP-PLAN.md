# KitPvP arena (2026-12-05, owner)

A fun side thing next to the SMP (and before it exists): a KitPvP arena on a custom map, on its OWN small server, opened
from the pause menu's Server Links (`/kitpvp/`), with its own leaderboards on `/stats` (tab "kitpvp").
Owner picks: map = "Simple KitPvP" by iHasTechno (credit shown in the welcome line), **vanilla 26.3 combat** (reversed 2026-12-09: 1.8 combat, docs/COMBAT-PLAN.md),
extra = **kill streaks + bounties**, **always open** (tab swap like Season 0, no combat-tag block on the SMP side).
Layout: `kitpvp/README.md`. Why: DECISIONS.md § KitPvP arena.

## Done
- [x] World pipeline: `./ops.sh kitpvp-install <map.zip> [--force]`: untouched copy in `$DATA/kitpvp-import/`, then on a
      copy: a throwaway Paper (`throwaway_paper`, now shared with `season0-upgrade`) migrates the 2016 layout, every
      generator goes void (`tools/season0_void.py`), a second throwaway run force-loads the arena box once so every
      chunk is converted to 26.x and saved. Box from the map's schematic (`tools/kitpvp_box.py`: -1026 -176 → -854 -4)
      or `KITPVP_BOX`. Writes `plugins/SmpPolish/kitpvp-arena.txt` (the plugin's go-ahead; without it players are
      kicked: "isn't set up yet"). Tried locally: 132 chunks converted, blocks present.
- [x] Server + routing: compose `kitpvp` (adventure, no mobs, 1 GB; deliberately NOT in Velocity's depends_on: an
      early start would generate a world), Velocity server + forced host `kitpvp.arena`, gateway `/connect/kitpvp`
      (path → host table in bridge.py; side servers skip the launch gate), nginx `/kitpvp/` + `/connect/kitpvp`, client
      guard picks the connect path from the page path, voice regex, smp-return "kitpvp opened in another tab",
      Server Link "kitpvp arena", opening-soon page button, watchdog (service + /kitpvp/ gated).
- [x] Gameplay (smp-polish `KitPvp.java`, `kitpvp.server: true` in kitpvp/polish.yml; pure logic `core/Streaks`,
      `core/KitSpec`): compass → kit menu (6 kits in config.yml), a kit to leave the safe zone, no walking back in with
      one, `/spawn` (3 s still, not mid-fight, resets the kit), instant respawn, no drops/pickups, hunger never drops
      (slow regen), unbreakable kit items, killer gets Regen II 4 s, streak broadcasts 3/5/10/15/+5, rewards 3/5/10,
      bounty at 5 (glow; claimed by whoever ends it, "ended on its own" otherwise), credit to the last hitter within
      15 s (falls, logouts), logging out mid-fight = death, sidebar, map frozen (auto-save off, chunks dropped unsaved,
      border = box + 4), containers/frames/stands are decoration, SMP commands refused. Ops: `/kitpvp setspawn`,
      `/kitpvp radius <n>` (kitpvp-spot.yml), `/kitpvp zone pos1|pos2|clear` (a box instead of the circle, 2026-12-09).
- [x] Stats: kills/deaths/best streak/bounties/favourite kit in `kitpvp-stats.json` → StatsExport (`server: kitpvp`,
      every minute) → gateway `/stats?s=kitpvp` (kills, K/D from 10 kills, best streak, bounties, deaths). The gateway's
      6-hourly self-backup now also copies the stats snapshots (the arena's only off-server copy).
- [x] Discovery: Server Link, SMP welcome + help.yml line, arena welcome (+ credit), one-time hints (streak rewards on
      the first kit, "2 more kills and there's a bounty" at 3).
- [x] Tests: core unit tests (KitPvpCoreTest), ConfigTest (links, every kit item/enchant/effect real), gateway (route,
      gate, stats tab, backup), smp-return (destination), test_configs (wiring), e2e `qol/test_kitpvp.py` (third Paper
      with the converted map, two real browsers; fixture `client/test/stack/fixtures/kitpvp`, gitignored).

- [x] Deployed 2026-12-05: build-polish + build-return, `./ops.sh kitpvp-install` (132 chunks converted), gateway
      rebuild, Velocity restart, nginx sync, smp + museum restarted (new Server Link), client pushed. Watchdog 18/18.
      Live check (owner's Chromium copy): /kitpvp/ → arena, compass, sidebar; spawn is inside the map's spawn hall.
      Full regression: 218 passed, 3 failed under load (clouds, veinminer: pass alone; kitpvp stats wait fixed → 12/12).

- [x] Owner set the spawn + safe zone in-game (2026-12-05): spawn -939.5 7 -89.5 on the elevated spawn platform (the
      level.dat spawn -942.5 4 -98.5 was under it), radius 9 (`kitpvp-spot.yml` in the data dir; survives restarts and
      `kitpvp-install --force`). The spot is the exact centre of the arena box.

- [x] Mace kit (owner, 2026-12-22): the mace has **Wind Burst I + Density III** (`"mace wind_burst:1 density:3"`), the menu
      says so; wind charge and Wind Burst launches work under 1.8 combat again (COMBAT-PLAN). e2e `qol/test_kitpvp_mace.py`.
- [x] No shooting out of the safe zone (owner, 2026-12-05): bows/crossbows and thrown projectiles (wind charges,
      tridents, snowballs, pearls) are refused in spawn, nothing used up. Arrows from spawn already did no damage, but a
      wind charge's burst pushes without a hit: ledge kills from safety. e2e 13/13.
- [x] Over the wall (owner, 2026-12-05): wind charges got him over the 37-high outer wall into the 4-block strip the
      border left behind it. Border now exactly on the wall (`border-margin: 0`, 173 = the box) + `ceiling-y: 40`
      (moving higher is refused, "that's as high as the arena goes"). e2e 14/14 (one slow-boot run had a count off by
      one; two clean reruns).

## Spawn edge (live since 2026-12-31)
Owner, 12-23: standing on the very edge of the spawn, you can get stuck between spawn and arena.
- **Why:** the spawn platform is a 17 x 17 square, the line was a circle of radius 9 around its middle. In the corners, and on the rim away
  from the middle of each side, a player still stands on the platform but counts as "in the arena": with a kit every step back was cancelled.
  The cancel also put them back at the old height, so whoever fell beside the platform and steered towards it hung in the air.
- **Now** (`core/SpawnLine`): one line for walking, hits, shots and damage. It is the platform's own floor, found once at start from the spawn
  point, and reaches half a body past it: whoever can still stand on the spawn is in the spawn. A box from `/kitpvp zone` wins; a spawn level
  with the ground has no edge and keeps the circle. The line stops you like a wall: along it and down you go on.
- **With a slow connection** (12-31, branch `pvp-edge-lag`): every correction holds a fall until the player's game has heard it, so whoever fell
  beside the platform steering in hung there and was kicked for flying (new line: at 200 and 400 ms; old rules: at 60 ms too), or stood on the edge.
  Paper also tells of a step only when more than 1/16 block has come together. Now whoever has to stay out is kept 8 cm off the line, a falling
  player gets one push away from the platform, and at the floor's height they are put below a step's reach. e2e `qol/test_kitpvp_edge_lag.py`.
- Switch `kitpvp.spawn-edge` (on; `false` = the old rules). Tests: `SpawnLineTest`, e2e `qol/test_kitpvp_edge.py`.

## Duels (in the live version since 2026-12-31, but switched off)
Switch `kitpvp.duels.enabled`: to open them, set it to true in `kitpvp/polish.yml` and restart the arena. It also brings the /help lines.
- **Asking:** in the spawn, right-click a player, pick a kit (both get the same; owner, 12-30). They right-click back = yes; doing nothing = no, after 30 s.
- **Pit** (`core/DuelPit`, `KitDuels.build`): built at each start under the arena's bedrock, straight below the spawn. Same chunks as the
  spawn, so no loading; nobody in the arena sees it. If a block is in the way, nothing is built and duels stay off (log line);
  its own blocks, written into the map by a `save-all`, are not in the way.
- **Round** (`core/Duel`): 3 s countdown held in place, 2 minutes at most (then more health wins), best of 3. The deadly blow is cancelled and
  ends the round: no respawn screen. Both down in the same tick = a draw, played again, at most 2 extra rounds.
- **Their own things:** kept in memory and given back exactly, with health, effects and place. Kills, deaths, streaks and bounties don't
  move; duels have their own numbers (`duelWins`, `duelLosses`; stats page "duels won", only once there are any).
- **Leaving:** the other one wins (owner, 12-30). It counts for the numbers only after a real fight: a blow had ended a round, or the leaver had
  lost half their health to the other one (`Duel.counts`), so taking turns leaving gives nothing. Before the first round it is called off. Every join on this server starts with an empty kit, so leaving, a
  crash or a stop can neither keep nor double anything. `/spawn` twice = giving up.
- **Watching:** while a duel runs, everyone in the spawn without a kit has an eye in the last slot: right-click = the rim, 4 blocks over
  the pit's floor (pit radius 9, so the two are near). There the first two slots show what a fighter sees (`kitpvp.duels.eyes`; the game's own
  spectating, sneak = back to the rim), the last one leads back, and the sidebar shows both names' hearts and the rounds. An unseen wall is
  between rim and pit; hits, shots and damage across it are refused. One duel at a time: whoever asks meanwhile, or had asked
  before, is told the pit is taken, and again when it's free.

## Open
- See the two sections above; next in the list: weekly board, kit of the day, King of the Hill, supply drops, kit unlocks, kill effects.

## Later ideas (not built)
Rotating "kit of the day", Discord kill feed + `/kitpvp` slash leaderboard, King of the
Hill on the spawn roof, timed supply drops in the biome zones, kit unlocks by kills, weekly leaderboard reset,
cosmetic kill effects tied to flair, spectator view from spawn.
