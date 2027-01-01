# KitPvP arena server

A custom map on its own small Paper server (compose service `kitpvp`), never inside the SMP. Players open it from the
pause menu (Server Links → "kitpvp arena") or the site's `/kitpvp/` page; the gateway puts `kitpvp.arena` in the
handshake and Velocity's forced host sends it here. smp-polish runs in arena mode here (`polish.yml`:
`kitpvp.server: true`, `KitPvp.java`). Plan + status: docs/KITPVP-PLAN.md.

- Map: **"Simple KitPvP" by iHasTechno** (free to modify, credit required: it's in the arena's welcome line). The map
  files are NOT in this repo; `./ops.sh kitpvp-install <map.zip>` installs them into `$SMP_DATA_DIR/kitpvp/kitpvp`.
- Never grows, never saves: every dimension's generator is void, the world border sits around the arena box
  (`plugins/SmpPolish/kitpvp-arena.txt`), auto-save is off and chunks are dropped unsaved. A restart = a clean map.
- Kept: `plugins/SmpPolish/kitpvp-stats.json` (kills, deaths, best streaks, bounties; the stats page reads it, and the
  gateway's backup keeps its newest snapshot) and `kitpvp-spot.yml` (spawn + safe-zone radius set in-game by an op:
  `/kitpvp setspawn`, `/kitpvp radius <blocks>`, or a box: stand on one corner block `/kitpvp zone pos1`, on the
  opposite one `/kitpvp zone pos2`; `/kitpvp zone clear` = the circle again).
- Kits, streak rewards, bounty and timings: `kitpvp:` in smp/polish/src/main/resources/config.yml.

## On a second computer
It can run on another computer in the same house: `race/SECOND-COMPUTER.md`, `tools/race-move.sh there kitpvp ...`.
