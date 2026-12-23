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

## Open
- nothing; ideas below.

## Later ideas (not built)
1v1 duels (`/duel`, own pit), rotating "kit of the day", Discord kill feed + `/kitpvp` slash leaderboard, King of the
Hill on the spawn roof, timed supply drops in the biome zones, kit unlocks by kills, weekly leaderboard reset,
cosmetic kill effects tied to flair, spectator view from spawn.
