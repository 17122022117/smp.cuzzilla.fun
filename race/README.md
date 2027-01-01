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
- Tracks for the faster cars (12-27, docs/RACE-MAPS-PLAN.md): Coldlight Circuit, Night Shift, Rust Canyon, The Cauldron. Layouts in
  `layouts/`, pictures from above with `tools/race_track_picture.py <id>` (after TrackDumpTest).
- Drift maps (`mode: drift`, docs/DRIFT-PLAN.md): `zones:` lists the corners painted yellow for extra combo, each with `from`, `to` (blocks
  along the centreline), `side` (left or right) and `depth` (blocks in from the road's edge). A change is a new layout: its board starts again.
- `race.tracks-off` (config) keeps a track closed: not built, in no menu, no board. Read at the start; to open one, set the list in the server's own file and restart.
- `tracks/<id>.card.json` (one line, difficulty 1-3, order) and `<id>.card.png` (640 x 360) are the track's card in the race menu. The pictures
  ship with the client build, the rest is read on the server's start.
- Records (personal bests, track records per track × car and class) live in the plugin's JSON store in the data dir;
  the stats page shows them (`/stats?s=race`); a new track record posts one line to Discord through the bot.
- Medal times: `race.medal-times` in smp-polish's config.yml, per track and car `[gold, silver, bronze]` in seconds. To change some on the
  running server, write only those cars into the homelab's `smp/private/polish.yml` (gitignored, so no update overwrites it):

      race:
        medal-times:
          foundry:
            diplomat: [38.0, 39.2, 41.5]

  then `smppolish reload` in the racing server's console. Nobody is thrown out; sidebar, menus, cards and the next lap go by the new times;
  no record changes. **Write into the file, don't replace it** (`cat new.yml > polish.yml`, not `mv`, `sed -i` or rsync): compose mounts the
  file itself, and a replaced one is not seen until the container is recreated. The log says how many times are new, and names a line
  that can't be meant. A medal is stored when it is won: stricter times take none back, and too easy ones give medals that stay.
- `./ops.sh race-laps` (read-only): the laps really driven per track and car, first laps and bests, next to the medal times. No names.
- Car geometry: the smp's private `smp/private/cars-geometry.json` (gitignored), mounted read-only.

## The private hype line
The lines over the drift points are in the plugin's config (`race.drift-points.lines`, score: text). The scores in `private-lines` have their
real text only in the smp's private `smp/private/polish.yml` (gitignored), under the same keys:

    race:
      drift-points:
        lines:
          "400000": "..."

This server's own private file is the tracked `polish.yml`, so compose mounts the smp's file too (`SMP_RACE_SHARED`), and only these lines
and the medal times are read from it. **Before the release that brings the drift points:** put the line into that file on the homelab. Without it everything works with the
public stand-in, and the log says at the start: "drift: the private hype line for 400,000 points is missing".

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

## On a second computer
It can run on another computer in the same house (`SECOND-COMPUTER.md`, `tools/race-move.sh`). Without the two lines in `.env` it runs here.

## Ops notes: moving a seated player
A race car's driver can't simply be moved during a running race. The racing server's car rules refuse the first sneak
out of a race car ("sneak again to retire", CarNet.Rules.mayLeave). That refusal cancels the EntityDismountEvent, and
a cancelled dismount also blocks a teleport or world change of the seated player. So **an op's `/tp` of a driver in a
running race silently fails.** Use `/race lobby <player>` instead: it takes them out of the car first (CarNet.eject,
which mayLeave never refuses) and then moves them. Everything Racing moves goes through `eject()` (people) or
`place()` (cars). Time trials, the lobby and finished races don't ask, so `/tp` works there.
