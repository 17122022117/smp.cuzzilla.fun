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

## Going live: one switch, `RACE_LIVE` (.env, default 0)

Merging and even deploying racing shows friends nothing until the operator flips `RACE_LIVE=1`. While it is 0:
no "racing" Server Link on the smp, kitpvp, fps or museum (config `server-links`, entry `live: race`), no racing line
or `[race]` tag on the smp's /help (`[[race:...]]` parts of help.yml), the bot keeps racing out of cross chat and
/online, /stats has no racing tab, `/race/` shows "racing isn't open yet" (nginx asks the gateway with
`X-SMP-Area: race`), `/connect/race` refuses, smp-return never names "racing", and the watchdog skips the race
service, page and RCON (a deploy before the race server is up stays silent).

Order:
1. A client build with the /race/ page routing (smp-guard.js, smp-voice.js are inlined at build time), pushed.
2. `./ops.sh secrets` (RCON_PASSWORD_RACE, RACE_EVENT_SECRET), nginx synced (`/_auth_race`, `@race_closed`).
3. `docker compose up -d race`, check the log (tracks built, smp-polish in racing mode) and play it as an op.
4. Set `RACE_LIVE=1` in .env, then recreate what reads it: `docker compose up -d gateway bot velocity smp museum
   kitpvp fps race` (the watchdog reads .env on its next run).

## Ops notes: moving a seated player
A race car's driver can't simply be moved during a running race. The racing server's car rules refuse the first sneak
out of a race car ("sneak again to retire", CarNet.Rules.mayLeave). That refusal cancels the EntityDismountEvent, and
a cancelled dismount also blocks a teleport or world change of the seated player. So **an op's `/tp` of a driver in a
running race silently fails.** Use `/race lobby <player>` instead: it takes them out of the car first (CarNet.eject,
which mayLeave never refuses) and then moves them. Everything Racing moves goes through `eject()` (people) or
`place()` (cars). Time trials, the lobby and finished races don't ask, so `/tp` works there.
