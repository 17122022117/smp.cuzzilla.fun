# Racing — plan (side server, after the cars)

> **Status:** LIVE since 2026-12-24, the big update (calmer cars, gears, drift, new tracks, picture menus) since 2026-12-29 20:55 as main 57263458 / 9ec97b09. The old
> branches `race-release*` and what is built on them must never be pushed (history from before the squash).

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
- Stats: race records exported like kitpvp (StatsExport `server: race`) → `/stats?s=race` tab (per track and class:
  time trial, race lap, race time; wins, podiums, km raced). Optional Discord: a new track record posts one line in #general (owner question).

## Race cars (server-provided)
- In a race a car close behind another on a straight gets a tow, up to 8 % more top speed (docs/DECISIONS.md § The slipstream).
- A race car can't be spun with the handbrake: the spin catcher (docs/DECISIONS.md § The spin catcher).
- The only cars on the race server are **race cars**: spawned by the plugin for a session, non-persistent, removed when
  the session ends or the player leaves. No item, no fuel use, no tyre wear (or wear only inside a race: owner
  question), no trunk, no ownership, no pickup, no paint shop beyond a per-player colour pick. Nothing can leave the
  server, so there is no dupe surface; survival car items stay refused here exactly as today.
- Health: car damage off in races (a wreck mid-race is no fun); crashes still feel like crashes (the physics), and the
  occupants take no damage. Players on foot exist only in the lobby/pit; cars never enter the lobby.
- One driver per car, no passengers in a race (spectators ride along in practice only, owner question). Left Shift out
  of a race car = retire (asks "Shift again to retire") or reset, never stranded on the track.

## Car selection
- Lobby menu (G5: vanilla server dialogs with text buttons, `RaceMenus` + `core/race/RaceMenuPlan`; the chest menus
  were icon-only, car-nerd review G4): quick race, time trial on the last track, proving ground, then track → mode → car.
  Seated players get dialogs too (S2: `race.menus.seated-dialogs: true`; the e2e reads the client's screens from
  `window.__smpScreens`). The chest path (`RaceMenus.showChest`: named items, restart and reset first, the exit item
  below) stays behind that switch. The "dialogs fail while seated" finding (e2e G5 runs 1-3) came from the harness's
  late console screen read, not from the client (client/UPSTREAM.md). The corner-cut e2e drives Quarry
  Dash's long bend in the quad (12-27): Foundry's inside run-off is too narrow to cut over. The car list shows each of the 11 launch
  cars with its class, top speed road/grass, 0→top, grip/climb words, and the player's best on that track in that car.
- **Classes** keep races fair (proposal; owner question): **Sport** (thunderclap, vandal), **Road** (diplomat,
  diplomat_estate, highwayman, cagouille), **Off-road** (quad, crocodile, prospector), **Heavy** (hippo, longhauler),
  plus **One-make** races where everyone gets the same car (the fairest; default for quick races). Each track lists
  the classes it suits (no road cars on the off-road track; no trucks on the hairpin track).
- **Off-road step hint** (for the gamemode worker; one-time per player, brand voice, the first time they reach a
  whole-block step in an off-road race, shown as an action-bar line): "Steps ahead: ease off and crawl up them. Hit
  a block at speed and it's a wall." And the first time they drop down a flight: "Going down: easy on the gas,
  let it roll." Measured: every off-road car climbs a 1-block step from 2 b/s, at any speed up to 8 b/s on a 1:2
  flight; flat out at a step the prospector takes a heavy jolt (impact 8+).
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
   3-2-1 "get ready", 5 red lights → out, no jump start (car-game review: the car is held with the engine running until
   GO; see "The start" below). Live positions, lap counter, gap ahead/behind, final results with podium.
3. **Sprint** (point-to-point A → B): same flow as a circuit race, one run, or solo against the clock.
4. **Elimination** (knockout, later): last car over the line each lap is out.
5. **Drift** (docs/DRIFT-PLAN.md): its own handling (`core/race/DriftSpec`), built and proven headlessly; the owner drives it on the
   Proving Ground first (`race.drift-trial`), then points, maps and the menu.
6. **Proving ground** (always open, the owner's tuning place): a free area with a drag strip (0→100 / quarter-mile
   timing lights), a skidpad (lateral grip, steady circle time), a braking box (100→0 distance), a slalom, a slab
   climb and a speed trap. Prints numbers per car; ops can change `CarModifiers` / spec values there live (`/race tune`)
   without touching survival.

Ideas tied to ENGAGEMENT-PLAN item 15 that live here or on the smp later: speed traps, km counters (the cars already
keep an odometer), timed delivery runs. Not in scope until the core modes ship.

## Track file (`race/tracks/<id>.yml`, tracked: our own designs, no assets)
One file per track, read by `core/race/TrackSpec` (unknown keys and bad values are refused with the file, key and
reason). Coordinates are relative to the track's origin; the plugin places each track at its own slot in the void
world. A `y` is a surface height: the ground a car stands on (a full block at cell y−1 or a slab at cell y−0.5).

```yaml
id: harbour            # neutral id, a-z 0-9 _, must match the file name
name: "Harbour Loop"   # display name (ours)
kind: circuit          # circuit (closed) | sprint (point to point) | proving (free area, see below)
classes: [road, sport, one-make]   # sport | road | offroad (or off-road) | heavy | one-make
laps: 3                # races' default (circuits only)
surface: smooth_stone  # road block: one of the cars' road blocks with a slab (smooth_stone, stone_bricks,
                       # polished_andesite/diorite/granite/blackstone/deepslate/tuff, deepslate_tiles, bricks, mud_bricks)
                       # or *_concrete (no slab: level tracks only). An offroad-only track may drive on gravel,
                       # grass_block, dirt, coarse_dirt, podzol, rooted_dirt, moss_block, sand, red_sand.
elevation: slabs       # slabs (default: ≤ 0.5 between neighbouring cells, grade ≤ 1:2, every car) |
                       # blocks (whole-block steps, grade ≤ 1:3; offroad-only tracks: the "best" climbers)
centerline:            # closed for circuits; points in order of travel; centripetal Catmull-Rom spline through them
  - {x: 0,   z: 0,   y: 0, w: 12, ro: 6}   # w road width; ro run-off each side, or [left, right]
  - {x: 120, z: 0}                          # w, ro and y carry over from the previous point (y starts at 0)
  - ...                                     # (w, ro, y are eased between points; bank: only 0 for now)
kerbs: 1               # kerb width (red/white concrete; slabs at half heights), counts as track. Corners only:
                       # inside from 3 blocks before the corner to 3 after, outside from the apex to 6 + 0.15·radius
                       # past the exit; a white concrete edge line (road) of the same width everywhere else
boards: [60, 40, 20]   # braking boards 3/2/1 before every slow corner (radius ≤ 16): blocks before its turn-in,
                       # farthest first; [] = none (default: these three; none on a proving ground)
chevrons: true         # chevron walls (red/white, a block higher) outside corners of radius ≤ 25 (default: on)
runoff: {width: 6, block: gravel}          # default ro; block = the run-off ground (off track)
barrier: {block: white_concrete, height: 2}  # full block; built on EVERY cell outside but touching an allowed cell
ground: {block: grass_block, fill: stone, margin: 12, hull: true}   # grass inside the lap + a margin; fill under
                       # raised road; hull: also the track's convex hull (no void in an open infield or a notch)
start: {at: 0}         # blocks along the centerline from the first point (sprint default: room for the grid)
finish: {at: 900}      # sprints only (default: 60 before the end; at least 20 blocks to stop after it)
sectors: [0.33, 0.66]  # sector lines as fractions of the lap
checkpoints: 24        # gates spread by 1 + 40·|curvature| (more where it bends), ≥ 5 blocks from other gates
grid: {slots: 8, spacing: 8, stagger: 4, pole: left}   # two columns; pole slot's ground point 8 blocks behind the line
pit: {from: 0.95, to: 0.05, side: left, width: 6}     # circuits; lane behind a 1-high pit wall, 20-block tapers
                       # (no track has one: no pit rules, no wear/fuel; 12-23)
limits: {off-track: all-wheels, cut-seconds-trial: 0.2, cut-seconds-race: 0.5, warn-after: 3}   # passed through to the timing
                       # (the old single cut-seconds is refused: time trial/records 0.2 s, races 0.5 s)
reset: {each: 1}       # a reset pose 3 blocks past every N-th lap gate
surfaces: [{from: 120, to: 160, block: gravel}]   # stretches of another surface (blocks from the FIRST POINT)
gantry: true           # start gantry: pillars outside the barriers, beam 7 above the road, 5 lamps (start lights)
# proving ground pieces (any kind may use them):
lines: [{name: "100", at: 120, label: "0-100"}]   # named timing lines (gates of kind LINE, not part of a lap); label:
                       # block letters (A-Z 0-9 - / .; "|" = next line, 6 a line) on a board outside the left barrier
pads: [{name: apron, rect: [x0, z0, x1, z1], y: 0, block: smooth_stone}]   # flat paved areas (road); a later pad
                       # overrides an earlier one's cells; `hole: true` cuts a pad's cells out again (walls, gaps)
rings: [{name: skidpad, x: 0, z: 0, r: 25, w: 1, block: yellow_concrete}]   # painted circles on pads
markers: [{name: slalom, from: 60, to: 200, every: 15, offset: 3, block: orange_carpet}]  # carpets, ±offset
format: club           # club (default) | grand | street | oval: which design rules the track is held to (TrackRulesTest)
about: "one line"      # its character in at most 40 characters (cards, menu); required for every format but club
time: 18000            # this track's own time of day, for its drivers only (default: race.time)
board-radius: 30       # corners up to this radius get braking boards (default 17), and
chevron-radius: 50     # chevron walls (default 26): at 36 blocks/s a radius-25 corner needs both
scenery:               # what stands beside the track (core/race/Scenery, every key and its range: Scenery.type).
  - {type: terrain, look: mesa, height: 40}        # in file order; a tower, stand or sign before the city that would
  - {type: arch, at: 1795, look: mesa, rise: 24}   # take its place. at/from/to: blocks from the START LINE (below 0: behind it)
  - {type: strip, from: -50, to: 900, in: 2, width: 1}               # paint: a line `in` blocks from the road's edge
  - {type: zebra, at: 40, length: 12, bar: 3, gap: 1, in: 4}         # paint: bars along the road, all the way across it
  - {type: overpass, at: 570, height: 10, depth: 11, reach: 34}      # a road over this one, down an earth ramp `reach` behind the barriers
  - {type: shops, from: 10, to: 90, side: right, text: "FUEL TEA"}   # a paved row, one shop a word; FUEL gets pumps under a roof
  - {type: wall, from: 10, to: 90, start: 4, height: 7}              # a plain wall `start` blocks behind the barrier, posts in it
  - {type: flags, from: 10, to: 90, every: 14}                       # `city` takes look: day (light walls); `sign` beside takes posts: 1
```

What `core/race/TrackBuild` derives (pure Java, deterministic: `BuiltTrack.hash()` is the rebuild stamp):
- **Blocks** (relative cells): road, kerbs, run-off, pit lane, pit wall, barriers, ground, fill, start line
  (checkered), gantry + 5 lamps (`startLights`). Only full cubes, bottom slabs and carpets, so the cars' world adapter
  knows every shape exactly. A step between neighbouring allowed cells is never more than a slab (or a block on an
  `elevation: blocks` track); a block without a slab at a half height is refused.
- **Corners** (`corners`: from, to, apex, turn-in, direction, tightest radius): runs of the centerline bending
  tighter than radius 130 one way and turning at least 0.2 rad, measured over ±2 blocks (a little tighter than the
  laid-out arc where the spline joins a straight). They place the kerbs, the braking boards (outside the barrier on
  the corner's outside, a black 5 × 7 panel with the white number, its bottom at the barrier's top, on two posts;
  refused when the ground there isn't free) and the chevron walls (the stripes slant into a ">" pointing the way
  the track goes). A board falling inside the corner before it is left out.
- **No blind crest**: where a climb of a block or more ends, the road runs straight (radius ≥ 150) for 40 blocks,
  or the file is refused.
- **Cell map** (`kind(x,z)`: road, kerb, run-off, pit, pit wall, barrier, ground): `onTrack` = road or kerb,
  `allowed` = road, kerb, run-off or pit. The queries read exactly what was built.
- **Samples** every 0.5 block: position, surface y, heading, distance along `s` (0 at the start line; a sprint's are
  negative behind it), width, curvature. `distanceAlong(x,z)` = nearest sample + offset along it.
- **Gates** (`Gate`): vertical segment across the whole allowed width + 3 blocks each side, heights y−3..y+8,
  forward direction, kind START / SECTOR / CHECKPOINT / FINISH (sprint) with their lap `order`, plus LINE gates
  (order −1). `cross(p0, p1)` = fraction along the move where it crosses forward, or −1; `crossBack` for wrong way.
- **Boundaries** as polylines (on track, allowed; right and left edges) for drawing; the truth is the cell map.
- **Reset poses** (3 blocks past every reset gate, facing the way of travel), **grid poses** (ground point under
  the car's model origin, yaw), the **pit lane** centre line.
- Refused: overlaps (no bridges yet: two parts of the track claiming one cell, or touching without a barrier),
  too steep, a step over a slab, grid slots off the road, a gantry pillar on the track, and (on `elevation: blocks`)
  a whole-block step where the road doesn't run along x or z: across a diagonal road a step is a jagged staircase of
  cell corners that stops even the best climbers (measured on the rally sprint), so height changes go on straights
  along an axis. A flight of steps is at most one block every 3 (measured on the off-road cars: 1:2 is the steepest
  they all climb and descend at 3-8 b/s; 1:1, a 45° staircase, stops every one of them going up and flips them coming
  down at 5 b/s and more).
- Level ground for cars that are let go: a **reset pose** slides forward from 3 blocks past its gate (up to 60 more)
  to the first spot with level road 3 blocks around the car (behind it, to the longest car's nose + 3, the widest
  car's half width + 3 to each side); a **grid slot** on or near a step or a slab slope is refused.
- The renderer's json (`BuiltTrack.toJson`) also has `tops` + `topRows` (the top block of every allowed cell), so the
  sheet shows the real surfaces (dirt, grass, gravel, sand).

- **Scenery** (`Scenery`: terrain, water, trees, rocks, city, stand, sign, lamps, edge, arch, tunnel, tower, dashes, strip, zebra, overpass,
  shops, wall, flags) never
  touches a car: it is built on ground cells, 6 or more blocks above the road, or as paint made of road blocks. The cell
  map, gates and poses are the same with and without it (SceneryTest).
- A layout is quicker to draw as straights and arcs: `race/layouts/<id>.txt` → `tools/race_track_layout.py` writes the centerline.

Known limits (accepted by the racing supervisor 12-23, no cars change asked): slabs are road to a car (`CarBlocks`:
every `*_slab` and `*_carpet` is ROAD), so run-off cells at half heights (on a slope) grip like road. The tracks put
slopes on straights and keep the run-off there narrow. No banking. No bridges/crossovers (the cell map is 2-D, so
track limits would be ambiguous: ask the supervisor before designing one).

**Reference laps** (`race/tracks/<id>.ref.json`, written by `TrackLapTest` with `-Drace.record=true` on the real geometry, in the race cars: `RaceSpec`, ×1.2 since
2026-12-27, docs/DECISIONS.md § Race cars ×1.2): a bot on a relaxed
racing line with pure pursuit (look-ahead 6-20 blocks with speed, yaw-rate damping) and a speed plan from the
line's curvature and the steady speed each car holds on measured circles (radius 8 to 45: the steering lock shrinks
with speed, so tight corners are slower than the lateral grip says); the reference is its fastest clean lap over
margins 1.0–2.0 (and step-up speeds 3.5–8 b/s on off-road tracks). A clean lap: every wheel stays on road/kerb, no
climb-block on slab tracks, never tipped more than 35° sideways (the quad's tip angle), never stuck or overturned.
Each car's row also has `avgOfTop` (average speed / top speed), `maxRoll` and `maxPitch`. A keyboard driver (steering only −1 / 0 / +1
and the pedals on or off, as A / D and W / S give them; the analog wish turned into key taps by sigma-delta at 20 Hz,
each press held at least 0.1 s) must lap every car cleanly within 5 % of the analog reference (`TrackLapTest`); the
car-game rules for circuits are checked by `TrackRulesTest`. It is a decent driver,
not a perfect one: braking 12 blocks late was faster for the cagouille on Foundry. Humans will beat it, so anti-cheat
must not flag at 0.9 × reference on its own (see Timing).

## Timing and penalties (server side, `core/race/Timing`)
- Input: every tick, each race car's authoritative pose from CarNet (position, yaw, wheel contact points). A gate
  crossing is the segment between two consecutive server poses crossing the gate plane in the direction of travel;
  the crossing time is interpolated along that segment (to 1/120 s if CarNet gives the step index with each pose,
  else to the tick with interpolation; see "Needs").
- A lap counts when every checkpoint was crossed in order since the last start/finish crossing. Crossing gates out of
  order, or backwards, says "wrong way" (title, once) and doesn't count.
- Off track: all four wheels outside the on-track polygon. Time spent off track is added up; if the time it saved
  (measured against the reference line over the same stretch) exceeds `cut-seconds-trial` (0.2 s), the lap is invalid in time trial
  ("lap invalid: track limits" in the action bar) and gets a warning, then a time penalty, in races (above `cut-seconds-race`, 0.5 s).
- Reset: from the menu key (R, the cars' menu key, gets a "reset to track" entry on the race server) or automatically
  when the car is upside down / stuck for 3 s / below the track: the car is placed on the last reset pose, held 1 s,
  no collisions for 3 s; a reset lap is invalid in time trial and costs the time it takes in a race.
- Anti-cheat: the clock is the server's car; checkpoint order makes shortcuts impossible; each sector time is compared
  to the headless reference for that car and track (e.g. faster than 0.9 × reference = flagged to ops and kept off the
  leaderboard until an op confirms). The reference bot is beatable (see Reference laps), so treat the ratio as a hint
  next to the validator's corrections and the checkpoint order, and tune it on real laps from the test phase. The cars' validator already corrects impossible speed/teleport/through-wall claims.

## HUD and sounds
First version from vanilla elements (no client build needed): a title countdown (5 red lights as coloured blocks, a
tick sound per light, a higher note on green), the boss bar's title for the per-frame numbers (G5: "Lap 3/4 · P1 ·
0:18.6 · ▼ +4.3", 10 updates a second; the time trial "track · lap n · clock delta · best"), the action bar only for
events (a checkpoint's delta, track limits, an invalid lap, what Shift does right after seating), the sidebar for the
standings (⚠n = warnings, +5s = penalty), the results first (a "P2 · 2:23.8" title and the chat table), then after 7 s
the race-again dialog with the table as its body (seated or not; a chest of three items only with the seated-dialogs switch off). The cars' own HUD (speed, revs) stays as it is.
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
- **Default race grid (12-23):** reverse of best lap (`race.races.grid: reverse`). Without a time: the middle (12-27,
  docs/DECISIONS.md § Race sessions).
- **Medals (12-23):** bronze/silver/gold per track × car in time trial, shown in the menu and beside the
  times. Since 12-29 on, with times per track and car in the config (`race.medal-times`, a first guess: 0.985, 1.02 and 1.06 × the quickest
  lap found with a keyboard's keys, `race/tracks/<id>.keys.json`; on dirt 1.00, 1.04 and 1.10), changed on the running server (race/README.md). A medal is stored in the
  records file when it is won: other times, a new layout or a records reset take none, and those from before were taken over. Off
  (`race.medals: false`) means nothing mentions them; times driven while they are off count once they are on.
- **Discord:** a new track record posts one line (records only). Plan default, reversible; the coordinator confirms
  with the owner when it is built.

## Open
- Elimination mode; drift mode (docs/DRIFT-PLAN.md); events (track of the week).

## Car-game review (2026-12-23, accepted by the supervisor; research: racing-notes/CAR-NERD-RESEARCH.md, private)
Binding for the workers; numbers are the reviewer's. M = before go-live, S = should, L = later.
- **Starts:** no jump-start penalty at all (M): the car is held with the **engine running** + brake, so holding or
  revving during the lights gains nothing; release at GO on one server step, the same for ping 20 and 250 (NetSim proof,
  cars review). 3-2-1 "get ready" before light 1, crisp titles (fade 0), a tick per light, a higher note at GO (S).
- **Track limits:** time trial/records: lap invalid when all four wheels off AND saved > 0.2 s; the timer greys out for
  the rest of the lap (M). Races: time-gained rule at 0.5 s, 3 warnings then +5 s, shown on the sidebar ("+5"), the
  action bar ("track limits 2/3") and in the results (S). Log saved values in the test phase before trusting 0.5 s.
- **Wrong way in a race:** auto-reset after 3 s (S).
- **Restart loop (M):** time trial "restart lap" (flying start ~2 s before the line, or standing on it) and "reset to
  checkpoint" are the first two car-menu entries (a single key comes with the phase-2 client).
- **Reset placement in races (M):** reset poses at the track edge off the racing line; place only when no car arrives
  within ~2 s (time to arrival); capped wait with "waiting for a gap"; hold 1 s. Auto-reset when stuck only at < 1 b/s
  for 3 s and not touching another car for 1 s (S).
- **Lazy flow (M):** "Quick race" and "Time trial (last track)" at the top of the menu: one click to sitting in the car
  on the grid/start. "Race again" after results keeps the group (vote same/next track). Forming 30 s, early when all
  ready; a "[race] someone opened a race on <track>" line only when RACE_LIVE (S).
- **HUD (M/S):** per-checkpoint delta on the action bar ("1:12.4  -0.31", green/red) (M); sector colours purple/green/
  yellow + theoretical best (S); boss bar "Lap 3/5 · P2", red + "FINAL LAP" on the last lap; sidebar gaps in seconds;
  action bar gap ahead/behind; fastest lap in results (S); sounds per event (S).
- **Records (M):** keyed by (track id, BuiltTrack hash, car, physics/balance version); old boards archived as "previous
  layout". Store each PB/record lap's pose trace (10 Hz, quantised) so phase-2 ghosts have phase-1 records (S). Discord
  record post only after validity + server checks; ref ratio kept for ops.
- **Cars:** race-only balance per class (≤ 3 % spread per track, via RaceMods) after G3; menu shows class + 1-5 bars
  (speed/grip/accel); one-make default car per track chosen for fun (S).
- **Phones/gamepad (M):** every race action without chat or keys (menu item, car menu, sneak twice to retire); HUD
  checked on the 844×390 touch layout. Bot references also with keyboard-quantised steering: every corner drivable
  within ~5 % of analog (S, tracks).
- **Leaving mid-race (S):** car removed at once, DNF, back to the lobby on rejoin.
- **Track rules (circuits, `TrackRulesTest`):** pole → T1 ≥ 120 b, T1 slow and 14-16 wide; 8-12 corners: 2-3 slow,
  3-4 medium, 2-3 fast; 2 straights ≥ 150 b; an overtaking pair (slow, ≥ 120 b straight, slow, 14+ wide at its braking
  zone's end); widths 9-16; run-off 10+ outside fast corners and at the end of slow corners' braking zones, 2-4
  inside; boards before every slow corner; fastest lap 35-55 s. **Corner classes go by speed, not radius (12-23,
  second look):** the share of their top speed the pace-setters of the track's fastest class (that class's cars with a
  top speed within 90 % of the fastest) keep through the corner, from their measured steady circles
  (`RaceRig.Grip`), averaged: slow < 60 %, medium 60-85 %, fast ≥ 85 % (flat, a lift or a light brake). Why: the
  reviewer's radius bands (slow ≤ 16, medium 20-40, fast 50-110) assumed about 0.8 g; our cars grip more (a sport car
  is flat at its top speed through r55), so a radius said little about the braking it asks for. With the generic
  stand-in cars (no private geometry, CI) the radius bands stand in and the counts are only printed. Sprints: the
  first bend 12+ wide or 120+ b from the pole. Two road stretches side by side keep 3+ blocks of grass between their
  barriers.
- **Pit lane:** no pit rules (no wear/fuel). Keep only if used as the time-trial start/exit. (Tracks, 12-23: Ridgeway's
  pit lane removed; the time trial starts on the grid or flying, so no lane is needed.)
- **Spectating (S, after G4):** lobby players can follow a car in a running race.
- **Later:** night series points, pursuit/handicap start, speed traps/zones with boards, track of the week.
- **Owner answers:** reverse grid, medals yes (§ Owner decisions).

### Leaving a race car asks first (G3.7): what it blocks
`RaceCars.mayLeave` refuses the first sneak out of a race car while its driver is in a running race (sneak again
within 2 s: retire). Bukkit runs teleports and world changes of a seated player through the same dismount, so a
refused dismount blocks those too. Every move Racing makes goes through `CarNet.eject()` (never refused) or
`CarNet.place()` (the car). `/race lobby` ejects first. An op's `/tp` of a driver mid-race silently fails
(race/README.md § Ops notes). G4 e2e: a refused Shift on our client must show no seat or camera flicker, and the car's
input must stay with the driver. If it flickers, it goes to the cars team; we don't patch client car code.

### The start (protocol 7, G5 2026-12-23; replaces the named limit "the launch step")
The grid hold (engine running + brake + handbrake, no jump-start penalty) lives in one adapter, `RaceMods`. The
release is step-stamped (cars protocol 7): `RaceSession.goAt()` knows lights out from the first light on, and
`RaceGame.announce` sends `CarNet.modsAt(car, release, lights out)` to every held car of the grid a lead ahead
(`core/race/RaceStart`: the slowest link's round trip + one retransmission max(200 ms, 1.5 RTT) + 0.15 s, capped at
2 s; the game's ping only moves the announcement, never anyone's release). Every car lets go at the step that is
lights out on its race clock, on its driver's screen and on the server alike. Measured (RaceLaunchTest, NetSim, floored
from before the lights): on the race clock (server view) the car is moving 24.0 ms after lights out at ping 20 (lead 370
ms) and 17.5 ms at ping 250 (lead 775 ms), the same instant within a car step (8.3 ms); was 83 and 217 ms (a 133 ms
difference) with the unstamped release. No creep on the grid, no correction. On the true clock the ping-250 car moved
33 ms before lights out and the ping-20 one 58 ms after: the race clock maps a car's steps by the low edge of its
report timing, so a client's own screen runs up to its one-way latency ahead of it (inherent, CARS-PLAN § Netcode
"Inherent: a true-time early start"); every time racing judges is on the race clock. A car placed after the announcement (none in normal play) is released at GO.

### Track status after T5c (2026-12-23)
Green layouts at the T5c merge: both circuits meet the corner bands by the centerline-grip classes. Known: Ridgeway T2
(R39) is only a lift for the sport class (29.7 → 28.8 b/s), not the reviewer's high-speed braking zone. The try at R31
with corner classes from the racing-line apex speed (branch `racing-t5c-apex-wip`, fd395432) went red: keyboard laps
+6.2 % (sport) / +5.4 % (classic) over the 5 % bar, and the apex window also caught the slow exit of the corner before.
Next try, if wanted: measure the minimum only around the apex, and ease T2's entry for keyboard drivers.

### Timing in server view (G5 2026-12-23; replaces the named limit "the timing clock")
All race timing (start, checkpoints, splits, finish, penalties) is judged in server view: the car's own step (1/120 s)
read on the cars' race clock, `CarNet.serverMs(Body, seq)`, through one seam, `core/race/RaceClock.served`
(RaceRun.time, set with the car in RaceGame.clockOf). The race clock maps a step by the low edge of its driver's report
timing and never reads lower than when the release was stamped, so a client that holds its reports back is never
credited earlier than they imply. A pose whose clock is still unknown (no report from the driver yet) is skipped.
`RaceClockTest.aHeldBackClientGetsNoEarlierTimesInServerView` (polish tests, package cars.net, on the NetSim rig):
an honest driver at ping 60 is moving 16.8 ms after lights out and covers 40 blocks in 3.117 s; one that holds its
reports back 1.5 s until lights out starts 305.7 ms and finishes 3.406 s after it, held back 0.75 s 22.4 ms / 3.122 s:
never earlier, never shorter.

### Known, rare, not fixed: a lapped car can finish a lap early (found 2026-12-30)
A car a lap down that crosses the line just before the winner should drive one more lap. If the report of its crossing arrives after the winner's, `RaceSession.lap`
already has a winner and ends its race there, one lap short. It takes two crossings within the reports' delay (some tenths of a second at most). Found by reading, never
seen in a race. The fix: end a lapped car's race only when its crossing time is not before the winner's (`at >= winnerAt`), with a test first.

### Workarounds (remove when the cause is fixed)
- (Removed in G5, 2026-12-23: the settle wait before the race car, `RaceGame.SETTLE_TICKS`. The cars fix in
  e0e06cfc resends S_DRIVE when the seated driver re-tracks the car after the long teleport. The car spawns on the
  first tick the player stands at the target. The logged seat retry (RaceGame.seatLater, `seat-miss` events) stays as
  a safety net.)
