# Racing — plan (side server, after the cars)

Owner 2026-12-22/23: a racing side server for smp.cuzzilla.fun with tracks, a car selection menu, time trials, sprints and
circuits, and a proving ground for tuning the cars. Tracks are built around the cars we made, and so the gamemode can
read a track easily (start/finish, checkpoints and sectors, boundaries, penalties, grid, pit). Ties into ENGAGEMENT-PLAN
item 15 (car culture: speed traps, km counters, drift scores, timed runs). Branch `racing` (local, from `cars`).

Everything below is the plan; "Open" at the end lists what needs the owner or the cars team.

## Principles
- **The server's car is the clock.** Lap and sector times come from the server's own simulation of each car (the same
  re-simulated state the cars' netcode already holds), never from a client's word. A modified client can't make a lap
  faster than the physics allows, and can't skip a checkpoint.
- **Readable and fair for lazy friends in a browser** (keyboard, gamepad, phones): one menu, no commands, a big clear
  countdown, lap/sector times as they happen, best times and the gap to them, a reset that always works.
- **A track is data.** One file per track describes the road; the plugin builds the blocks AND the gates from it, so the
  geometry and the timing can never disagree. Headless tests drive the real physics core around every track.
- **Vanilla commands only** in tab-complete: players never type `/race`. Everything is a menu (a hotbar item, like the
  arena's compass) and the welcome/hints. Ops get `/race ...` (hidden like every plugin command).
- **No quality shortcuts.** A mode ships when it feels right in a real browser, not when a unit test is green.

## Server layout (the side-server pattern: kitpvp, fps)
- Own small Paper server `race` (compose service like `fps`: adventure mode, no mobs, flat void world, nothing saved;
  the plugin builds the tracks from the track files on start when their hash changed, stamp file in the data dir).
- smp-polish in race mode: `race/polish.yml` with `race.server: true` (+ `cars.enabled: true`, `qol.worlds: []`).
  Code: `Racing.java` (Paper side) + pure logic in `core/race/` (track model, gates, timing, penalties, sessions) so
  almost everything is unit-tested without a server.
- Routing: Velocity server + forced host `race.track`, gateway `/connect/race` (bridge.py path table), nginx `/race/`
  + `/connect/race`, smp-guard.js side-page regex gets `race`, Server Link "racing" on every server, the race server's
  own links start with "smp.cuzzilla.fun (back to the smp)" (`side-server-links`), smp-return message, voice server
  `race`, watchdog (service + /race/ gated), `./ops.sh` helpers. All of this is wiring we write; deploying is the
  coordinator's and the owner's.
- Cross chat: one line in the bot's `SmpBot.servers` (tag `[race]`) + its own RCON password and event secret.
- Stats: race records exported like kitpvp (StatsExport `server: race`) → `/stats?s=race` tab (best lap per track and
  class, wins, podiums, km raced). Optional Discord: a new track record posts one line in #general (owner question).

## Race cars (server-provided)
- The only cars on the race server are **race cars**: spawned by the plugin for a session, non-persistent, removed when
  the session ends or the player leaves. No item, no fuel use, no tyre wear (or wear only inside a race: owner
  question), no trunk, no ownership, no pickup, no paint shop beyond a per-player colour pick. Nothing can leave the
  server, so there is no dupe surface; survival car items stay refused here exactly as today.
- Health: car damage off in races (a wreck mid-race is no fun); crashes still feel like crashes (the physics), and the
  occupants take no damage. Players on foot exist only in the lobby/pit; cars never enter the lobby.
- One driver per car, no passengers in a race (spectators ride along in practice only, owner question). Left Shift out
  of a race car = retire (asks "Shift again to retire") or reset, never stranded on the track.

## Car selection
- Lobby menu (chest-style menu like the car workshop's): track → mode → car. The car list shows each of the 11 launch
  cars with its class, top speed road/grass, 0→top, grip/climb words, and the player's best on that track in that car.
- **Classes** keep races fair (proposal; owner question): **Sport** (thunderclap, vandal), **Road** (diplomat,
  diplomat_estate, highwayman, cagouille), **Off-road** (quad, crocodile, prospector), **Heavy** (hippo, longhauler),
  plus **One-make** races where everyone gets the same car (the fairest; default for quick races). Each track lists
  the classes it suits (no road cars on the off-road track; no trucks on the hairpin track).
- Balance inside a class may later use the cars' own `CarModifiers` power/top-speed scale on the race server only
  (never touching survival tuning); first measure every car's reference lap on every track headlessly.

## Modes
1. **Time trial** (solo, any time): pick track + car, start through a flying or standing start, laps timed
   until you stop; sector splits with green/red deltas to your best; personal best and track record per car and per
   class; a **ghost** of your best lap (and optionally the record's). Other players on the same track can't touch you
   in time trial: each trialist drives a private copy of the track (instances, see "Needs" item 5) until collision
   groups exist; later they share one copy and see each other as ghosts.
2. **Circuit race** (2-8 players, N laps): join through the menu while a race is "forming" (60 s, starts early when
   everyone readies), grid by qualifying (best time trial lap) or reverse/random (owner question), standing start with
   5 red lights → out, jump-start = +3 s. Live positions, lap counter, gap ahead/behind, final results with podium.
3. **Sprint** (point-to-point A → B): same flow as a circuit race, one run, or solo against the clock.
4. **Elimination** (knockout, later): last car over the line each lap is out.
5. **Drift** (later): needs the cars' holdable drift, which is not achieved yet (CARS-PLAN § Physics wave 3, the power
   slide). Not before the physics allows it.
6. **Proving ground** (always open, the owner's tuning place): a free area with a drag strip (0→100 / quarter-mile
   timing lights), a skidpad (lateral grip, steady circle time), a braking box (100→0 distance), a slalom, a slab
   climb and a speed trap. Prints numbers per car; ops can change `CarModifiers` / spec values there live (`/race tune`)
   without touching survival.

Ideas tied to ENGAGEMENT-PLAN item 15 that live here or on the smp later: speed traps, km counters (the cars already
keep an odometer), timed delivery runs. Not in scope until the core modes ship.

## Track file (`race/tracks/<id>.yml`, tracked: our own designs, no assets)
One file per track, read by `core/race/TrackSpec`. Coordinates are relative to the track's origin; the plugin places
each track at its own slot in the void world. Y is the road surface.

```yaml
id: harbour            # neutral id
name: "Harbour Loop"   # display name (ours)
kind: circuit          # circuit | sprint | proving
classes: [road, sport, one-make]
laps: 3                # default for races
surface: smooth_stone  # road block (must be one of the cars' road blocks: CARS-PLAN § Numbers)
centerline:            # closed for circuits; points in order of travel; the generator splines them (Catmull-Rom)
  - {x: 0,   z: 0,   y: 0, w: 12}     # w = road width in blocks at this point
  - {x: 120, z: 0,   y: 0, w: 12, bank: 0}
  - ...
kerbs: 1               # kerb width each side (red/white concrete), counts as track
runoff: {width: 6, block: gravel}     # slows a car (off-road speed), counts as off track
barrier: {block: stone_brick_wall, height: 2, gap: 0}   # hard edge beyond the run-off
start: {at: 0.0}       # distance along the centerline (0..length): the start/finish line
sectors: [0.33, 0.66]  # sector boundaries as fractions of the lap
checkpoints: 24        # gates spread along the centerline (more where it bends), all must be passed in order
grid: {slots: 8, spacing: 8, stagger: 3}   # behind the start line, two columns
pit: {from: 0.95, to: 0.05, side: left}    # optional pit lane (later: a drive-through penalty)
limits:
  off-track: all-wheels   # a wheel on the kerb is on track; all four past the kerb = off track
  cut-seconds: 1.0        # time gained off track beyond this = lap invalid (time trial) / +penalty (race)
  warn-after: 3           # track-limit warnings before a penalty in a race
reset: {each: 1}          # reset points = every checkpoint (car put back on the centerline, facing forward, 1 s held)
scenery: [...]            # optional: grandstands, gantry, trees, lights (primitive shapes, ours)
```

What the plugin derives from it (and what the tests check):
- The road, kerbs, run-off, barriers and the start gantry, block by block (`core/race/TrackBuild`, pure Java: same
  output on every run; elevation through the cars' slab-road rule, never steeper than 1:2 for road cars; banking
  only as slab steps).
- **Gates**: a vertical plane across the road at each checkpoint, sector line and the start/finish, as wide as road +
  kerbs + run-off + a margin, so a car can't go round one without leaving the track.
- **Boundary**: the polygon of road + kerbs (on track) and the polygon of everything inside the barriers (allowed).
- **Reset poses**: on the centerline at each checkpoint, facing the direction of travel.
- **Grid poses** and the pit lane.

## Timing and penalties (server side, `core/race/Timing`)
- Input: every tick, each race car's authoritative pose from CarNet (position, yaw, wheel contact points). A gate
  crossing is the segment between two consecutive server poses crossing the gate plane in the direction of travel;
  the crossing time is interpolated along that segment (to 1/120 s if CarNet gives the step index with each pose,
  else to the tick with interpolation; see "Needs").
- A lap counts when every checkpoint was crossed in order since the last start/finish crossing. Crossing gates out of
  order, or backwards, says "wrong way" (title, once) and doesn't count.
- Off track: all four wheels outside the on-track polygon. Time spent off track is added up; if the time it saved
  (measured against the reference line over the same stretch) exceeds `cut-seconds`, the lap is invalid in time trial
  ("lap invalid: track limits" in the action bar) and gets a warning, then a time penalty, in races.
- Reset: from the menu key (R, the cars' menu key, gets a "reset to track" entry on the race server) or automatically
  when the car is upside down / stuck for 3 s / below the track: the car is placed on the last reset pose, held 1 s,
  no collisions for 3 s; a reset lap is invalid in time trial and costs the time it takes in a race.
- Anti-cheat: the clock is the server's car; checkpoint order makes shortcuts impossible; each sector time is compared
  to the headless reference for that car and track (e.g. faster than 0.9 × reference = flagged to ops and kept off the
  leaderboard until an op confirms). The cars' validator already corrects impossible speed/teleport/through-wall claims.

## HUD and sounds
First version from vanilla elements (no client build needed): a title countdown (5 red lights as coloured blocks, a
tick sound per light, a higher note on green), the action bar for live lap time + delta, a boss bar for lap N/M and
position, the sidebar for the standings, chat for the results. The cars' own HUD (speed, revs) stays as it is.
Later (client overlay, owner question): a proper race panel (lap time with tenths updating at frame rate, sector
colours, a track minimap with the other cars, a translucent ghost car).

## Lobby, discovery
- Spawn in a lobby (pit building) with the hotbar item "race menu" and a board of track records (signs/maps).
- First join: a short welcome (3 lines: pick a track, pick a car, press R on track to reset) + `/help racing`; one-time
  hints on the first time trial ("your best lap leaves a ghost"), first race, first penalty, first reset. Never more.
- The smp's /help features gets a line pointing at the Server Link "racing".

## How tracks are built and tested
- The track builder writes the YAML; a generator renders it. No hand-placed blocks: the same file gives the blocks,
  the gates and the tests.
- **Headless (gradle)**: the generated track goes into the cars' physics `World` interface; a pure-pursuit bot drives
  every allowed car around it with the real physics core. Checks: every gate is crossed in order; the bot never leaves
  the allowed area at its target speed; no section is too steep for the track's classes; the reference lap time per
  car is recorded (`race/tracks/<id>.ref.json`, used by anti-cheat and the menu). Plus: gates are crossable, the
  boundary encloses the road, grid slots don't overlap and stand on road, reset poses face forward.
- **Pictures**: a top-down render of each track (Python, from the generated block list: road, kerbs, run-off,
  barriers, gates, sectors, grid, checkpoints numbered) for every revision; and in-game screenshots from a real browser
  on a test stack (SMP_GPU=1): the start straight, the grid, each corner from the driver's seat. Pictures showing the
  car models are private (scratchpad only).
- **Real server (e2e)**: `client/test/qol/test_race.py`: the cars' CarBot drives a scripted lap on the test stack; a
  lap time comes out, a cut is caught, a reset works, a two-player race runs the countdown and gives results.

## Needs from the cars team (answered by the cars supervisor 2026-12-23)
General rule: we may write the OK'd items on `racing`, each as a **separate commit that changes nothing when
`race.server` is off**; the cars supervisor reviews every one before it goes near `cars`. Physics goldens are never
touched. Never pull from `cars` mid-merge (green tip 30afeb8; next tips are announced).
1. **CarNet on the race server** (OK, ours): `CarNet.on` also when `race.server: true`. Tests: the survival server is
   unchanged, SurvivalCars stays off on the race server, survival car items are still refused there.
2. **Rules from the race module** (OK): `Racing` implements `CarNet.Rules`. A new hook = a default method with no
   behaviour change.
3. **`place(Body, CarState)`** (OK, ours, netcode-reviewed by the cars' netcode worker): only through the existing
   correction path, no new wire message. NetSim tests: a placed car costs exactly one correction on the driver's screen,
   no rate hold, watchers see one jump (no blend through the scenery).
4. **Grid hold** (OK): existing modifiers (engine off + handbrake). Jump starts from the server's own received inputs,
   never a client claim. All S_MODS use behind ONE small adapter (`RaceMods`): S_MODS is about to become step-stamped.
5. **Collision groups: NOT now** (clients predict contacts; groups need a wire field). We write a spec here (below);
   the cars team staffs it later. Until then **time trial runs one car per track instance**: the plugin builds each
   track N times (slots in the void world, N = `race.instances`, default 4); a time trialist gets a free copy to
   themselves; other trialists are invisible (hideEntity) on other copies. Races use the main copy.
6. **Pose feed** (OK, ours): a read-only listener per server step (body, step index, wheel contacts). Nothing in the
   step may change; cost stays under the server-time bar (`bandwidthAndServerTime` green, ≤ 10 physics steps per report).
7. **Dismount veto** (OK): `Rules.mayLeave(Player, Body)` default true, a test that survival is unchanged; the player can
   always leave when the race ends.
8. **Ghost car** (later): a new overlay class that only reads a pose stream; no change to the renderer or SmpCarNet.

### Collision groups (spec for the cars team, later)
Each car gets a group byte (0 = everyone). Two cars touch only if their groups are equal or one is 0. Carried in the
car's add/spec message so every client's prediction and joint grouping uses the same rule as the server; a group change
is a server event both clients hear before it applies. Races: one group; time trial: one group per player; 3 s after a
reset: a private group, then back. With this, time trial no longer needs instances.

## Work split
- Gamemode worker: the server (`race/`), routing wiring, `Racing.java` + `core/race/*` (track model, generator,
  gates, timing, penalties, sessions, modes, menus, HUD, stats export), tests (unit, headless bot laps, e2e).
- Track worker: the tracks themselves (YAML), the top-down renderer, in-game screenshots, the headless reference laps,
  feedback on the format. First tracks (proposal): a proving ground, a short technical circuit for road cars, a fast
  circuit for sport cars, an off-road rally sprint for the 4×4s and the quad.

## Owner decisions (2026-12-23, do not re-litigate)
- **Who races what:** one-make by default (everyone gets the same car) + class races (Sport / Road / Off-road / Heavy).
- **Contact in races:** on; a car is see-through (no contact) for 3 s after a reset. This needs the collision groups
  (spec above, cars team's queue). Until they exist: a reset waits until its reset pose is clear of other cars (then
  places), so a reset never drops a car onto another; the 3 s see-through comes with the groups.
- **Tyre wear and fuel in races:** neither.
- **Client race panel + ghost cars:** after phase 1 plays well with the vanilla HUD.
- **Discord:** a new track record posts one line (records only). Plan default, reversible; the coordinator confirms
  with the owner when it is built.

## Open
- Elimination and drift modes (drift after the cars' physics can hold one); events (track of the week).
