# fps: the deathmatch server (guns test range)

Its own small Paper server, like kitpvp (docs/GUNS-PLAN.md § Deathmatch server). smp-polish runs in deathmatch mode
(`fps.server: true`, Deathmatch.java) with guns on and infinite reserve ammo: pick a loadout, fight, respawn. Nothing is
saved: a restart gives a clean map.

- Reached from the pause menu's Server Links ("fps deathmatch" → `/fps/`); Velocity's forced host `fps.arena`.
  Its own Server Links start with the way back ("smp.cuzzilla.fun (back to the smp)", config `side-server-links`).
- `config/help.yml`: /help on this server (Deathmatch + Guns pages; synced to /data like kitpvp's).
- Map: `./ops.sh fps-install <map.zip>` (same steps as kitpvp-install: arena box, upgrade, void generator). The
  live map is the owner's own.
- Tuning (ops): `/gun set <id> <key> <value>`, `/gun dump`, `/gun reload` (live; clients get the new table).

## On a second computer
It can run on another computer in the same house: `race/SECOND-COMPUTER.md`, `tools/race-move.sh there fps ...`.
