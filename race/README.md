# race: the racing server (the cars' side server)

Its own small Paper server, like fps and kitpvp (docs/RACING-PLAN.md). smp-polish runs in racing mode
(`race.server: true`, Racing.java + the pure logic in core/race/) with cars on: the only cars here are race cars the
plugin spawns for a session (no items, no fuel, no wear, nothing kept). Pick a track, a mode and a car from the hotbar
race menu; players never type commands (ops get `/race ...`).

- Reached from the pause menu's Server Links ("racing" → `/race/`); Velocity's forced host `race.track`.
  Its own Server Links start with the way back ("smp.cuzzilla.fun (back to the smp)", config `side-server-links`).
- `config/help.yml`: /help on this server (Racing page; synced to /data like the other side servers').
- World: a flat void (compose `GENERATOR_SETTINGS`); the plugin builds every track from `tracks/<id>.yml` (mounted at
  `/tracks`, `SMP_RACE_TRACKS`), each track `race.instances` times for private time-trial copies.
- Records (personal bests, track records per track × car and class) live in the plugin's JSON store in the data dir;
  the stats page shows them (`/stats?s=race`); a new track record posts one line to Discord through the bot.
- Car geometry: the smp's private `smp/private/cars-geometry.json` (gitignored), mounted read-only.
