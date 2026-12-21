# Cars — plan (post-launch work)

The why and the candidates are in `docs/CARS-RESEARCH.md`. This file covers how cars are built. Owner decisions
(2026-12-21): the detailed Immersive Vehicles look (its authors allowed private-server use: assets stay in a private,
gitignored pack behind the login, never republished, always credited); simple fuel; tyre wear and repairs as the
only upkeep; top speed near elytra cruise; roads make cars faster. Tracked files use neutral car ids only (quad,
classic-sedan, jeep, offroad-pickup, sedan, station-wagon, van, convertible, muscle-car, sports-car, heavy-truck).

## Architecture

```
driver's client (webcraft overlay)            server (smp-polish)                       other players
  CarSim.substep every 1/120 s  ── inputs + exact state ──▶  CarValidator: re-simulate     ◀── snapshots, drawn
  with its own sampled input                                  from the last authoritative       100-150 ms behind
  (no input lag: client owns motion)  ◀── accept / correct ── state; accept or correct          (interpolated)
```

- **Shared core**: `cars/physics` (package `fun.cuzzilla.smp.cars.physics`): pure Java, no Minecraft or Bukkit
  classes, compiled into smp-polish (server) and into the webcraft overlay (client, via TeaVM).
- **The client owns its car's motion**: it steps the same simulation in real time and draws the newest step.
- **The server validates**: it re-runs the inputs from its authoritative state (`CarValidator.check`). It accepts a
  plausible claim, or answers with a correction, which is its exact re-simulated state; the client adopts it and
  replays its newer inputs. Fuel, tyre wear, engine state and modifiers always come from the server.
- **Everyone else** sees snapshots (`CarState.snapshot()`, 1 + 49 + wheels bytes), interpolated 100-150 ms behind.
- Driverless cars are simulated by the server only (rolling to rest, pushed by players), and sleep when still.

## § Physics (worker A)

### Determinism

The client (TeaVM → WasmGC) and the server (HotSpot) must reach bit-identical states, so the step uses only
IEEE-exact operations: `+ - * /`, `Math.sqrt`, `abs`, `min`, `max`, `floor`, `signum`. No `sin/cos/tan/atan/exp/log/pow`
(a source-scan test enforces it), no `fma`, no `float`, no `HashMap` iteration in the step, no threads, no reflection.
Setup-only trigonometry (`Quat.fromYawDegrees`) uses `StrictMath` and runs on one side; the resulting state travels
as exact bits. Specs travel as exact bits too (`CarSpec.encode()`), so both sides hold identical numbers.

### Frames

- World: Minecraft's (x east, y up, z south). Yaw 0 faces +z.
- Car-local: z = forward, y = up, **x = left** (Minecraft's handedness: facing +z, +x is on your left). Origin = centre
  of mass. The car's right is -x (`Vec3.RIGHT`).
- Pack model space (worker B's geometry file): same axes (+x left, +y up, +z forward), origin near the rear axle on the
  ground. `CarSpec.comX/Y/Z` = model origin → centre of mass, so local = model − comOffset. `CarState.spawn` takes the
  model origin's world position.

### API (all in `cars/physics/src/main/java/fun/cuzzilla/smp/cars/physics/`)

| Class | What |
|---|---|
| `CarSim(spec, surfaces)` | `substep(state, input, world[, push])` = one 1/120 s step (the primitive; each step may have its own input); `tick(...)` = 6 steps; `maxPenetration(state, world)`; `terrain(world)`. One instance per thread, any number of cars of one spec. |
| `CarState` | Full state, sized for the spec's wheel count. `encode()/decode()` are exact and hold every field the next step reads (body, wheels, engine speed, clutch lock, gear, timers, fuel, wear, modifiers, sleep, `steps` clock). `snapshot()/fromSnapshot()` give the compact form for watchers. Outputs (not encoded): `impact` (closing speed m/s, plus normal, point and the car's velocity there), per wheel `grounded/slip/surface/steerTan/spinAngle`, `appliedThrottle/Brake`, `clutchSlip`, `shifting`, `airborne`, `fluidKind/fluidDepth/inLava`, `rpm()`. |
| `CarInput` | Quantised controls: throttle and brake 0-255, steer ±127, flags (bit 0 handbrake; bits 1-3 reserved for the net layer: horn, lights, doors). `pack()` gives 4 bytes. |
| `CarSpec` | One car model: wheel list (mount, radius, inertia, steer ratio, drive share, brake, handbrake, suspension, tyres = 2 for duals), axles (anti-roll, LSD), body boxes, comOffset, engine and clutch, gearbox, brakes, ABS, traction control, speed, fuel, wear, fluids, collisions. `load(Map)` reads plain data (JSON/YAML) over the defaults; `encode()/decode()` are exact. `tier(1..3)` gives tuned sedans. Envelope getters: `maxSpeed()`, `maxAccel()`, `maxAngular()`. |
| `CarModifiers` | Server-owned values (engine enabled, power and top-speed scale, flat flags, fuel, wear) with exact bytes; `applyTo(state)` from step N on. |
| `CarValidator` | `check(authoritative, inputs[], claimed, world)` gives a `Verdict` (accepted, reason SPEED/TELEPORT/WALL/DIVERGED, the state to hold). |
| `World` | What the caller provides: `shape(x,y,z,out)` = the cell's real collision boxes (cell-local, up to 1.5 high), `surface`, `fluid`, `fluidHeight`. `UNKNOWN` = not loaded; the car treats it as a wall (never load a chunk for a car). |
| `Terrain` | Geometry on a World: DDA raycast over real boxes, box gathering, oriented box vs block box SAT with a contact point, static `obbObb` (car vs car), fluid depth. |
| `Surfaces` | Surface table (grip, rolling resistance, top-speed factor, tyre wear factor). The caller maps blocks to ids; roads have factor 1. |
| `GridWorld`, `Shapes` | In-memory World and reference block shapes for tests and tools. |
| `Trajectory` | CSV of a scripted run, for tuning (`./gradlew -p cars/physics trajectory --args="corner 400"`). |

### Model

- **Body**: a rigid body with quaternion orientation and diagonal inertia (derived from the body boxes unless given).
  Semi-implicit Euler at 120 Hz.
- **Suspension**: one raycast spring-damper per wheel, with a bump stop, anti-roll bars per axle, and tyre forces
  applied at the roll centre height.
- **Steps (Minecraft terrain)**: each wheel also probes ahead and behind for step faces. It rides a straight ramp onto
  a step that starts `climbReach·(h/climbMax)²` before the face: a 1-block step over about 2.2 blocks (the belly
  clears the edge), a slab or stair over about 0.5 (stairs drive like their slope). Up to 3 faces in a row count. Two
  blocks high is a wall.
- **Tyres**: slip ratio and slip angle combined on a friction ellipse (peak at 1, falling to `slideRatio` by 3). Wheel
  spin is implicit in the linear region and bounded when saturated. Clamps stop the force from overshooting zero slip
  within a step, and a static hold works below `lowSpeed` (parked on slopes). Grip = mu × surface × wear.
- **Engine**: its own inertia behind an automated clutch. The clutch slips at a launch, with its capacity modulated
  just above the engine's torque, and locks once the speeds meet: then the engine inertia joins the driven wheels in
  the implicit solve. It opens in shifts, which are rev-matched. There is a rev limiter. The automatic gearbox decides
  from road speed (wheelspin can't make it flap); kick-down under full throttle. Holding the brake at a standstill
  engages reverse, and the pedals swap in reverse.
- **Brakes**: per wheel, ABS (holds peak slip), handbrake on the flagged wheels; a stopped car nobody drives parks.
  Traction control (`tcsSlip`, per car; 0 = off) cuts drive above a driven-wheel slip ratio.
- **Speed**: a governor near `topSpeed × the average surface factor under the wheels × topSpeedScale`; extra drag
  above 108 % (downhills); aero drag; rolling resistance; a flat tyre caps the car at `flatTopSpeed`.
- **Fluids**: buoyancy and drag by depth. The engine stalls when fluid at the wheel hub is deeper than `stallDepth`.
  Out of it, cranking (holding a pedal for `restartTime`) restarts it. Lava sets `inLava` (the server applies damage).
- **Collisions**: the body's oriented boxes against the blocks' real boxes (SAT, least-depth axis, a contact point).
  A swept guard checks the move in 0.1-block steps, so nothing tunnels through a pane. Up to 3 resolution rounds
  apply push-out and an impulse with restitution and friction. `impact` = the hardest closing speed of the tick.
- **Sleep**: a car with its engine off, no input, no push and at rest for `sleepTime` sleeps (costs nothing). Input,
  a push, `wake()` or `CarModifiers.applyTo` wake it. **The server switches a driverless car's engine off**
  (`state.running = false` when the driver leaves); a running engine never sleeps.

### Tuning defaults (sedan, tier 2)

| | |
|---|---|
| Mass, gravity | 1200 kg, 16 blocks/s² (Minecraft drops players at about 32; 9.81 looks floaty next to them) |
| Top speed | tier 1 / 2 / 3: 22 / 27 / 30 blocks/s on roads, about 0.82× on grass and dirt (18 / 22 / 25). Tier 3 sits at rocket-boosted elytra cruise (about 30-34 blocks/s), so cars never outrun chunk generation more than elytras already do. |
| 0 → top | about 6 / 4.5 / 4 s (torque scale 0.85 / 1.7 / 2.5) |
| Braking from top | under 30 blocks, straight (ABS) |
| Fuel | tank 8 units (1 unit = 1 coal ≈ 600-700 blocks of cruising); idle 1 unit per 5 min; full throttle +50 % per block |
| Tyres | a set lasts about 25 km of normal driving; sliding wears 4×, gravel and sand 1.5×, roads 0.8×; grip is full to 60 % wear, then falls linearly to 60 % at 100 % (flat: extra drag, 8 blocks/s cap) |
| Surfaces | `Surfaces.standard()`: road 1.0 grip / 1.0 speed, grass 0.85 / 0.82, sand 0.65 / 0.55, ice 0.18 / 0.85, … |

All of these are spec or config values, never constants (they may move after C0's chunk-loading measurement).

### Client wiring (later worker D)

The overlay build adds `cars/physics/src/main/java` as an extra source directory of the overlay's TeaVM compile (in
`client/build.sh` / `apply_smp`, like the other overlay sources), so the browser runs the very same classes. Nothing is
copied. The sources target Java 17 (`options.release = 17`) for TeaVM. smp-polish compiles them through a `sourceSets`
srcDir (`smp/polish/build.gradle.kts`), and its `./gradlew test` runs these tests too.

## § Netcode (the wire, prediction, what others see)

Code: `cars/net/src/main/java/fun/cuzzilla/smp/cars/net/` (pure Java 17, no threads, no reflection; compiled into
smp-polish and into the client, like `cars/physics`). Server glue: `smp/polish/.../CarNet.java`, behind
`cars.enabled` (**off**). Tests: `cars/net/src/test` (run by smp-polish's `./gradlew test`).

### The idea

- **The driver's client moves the car.** It runs the physics core itself, 120 steps a second, with the controls sampled
  every step, and draws the newest state every frame. Nothing waits for the server, so a key press shows within one
  frame plus one step.
- **The server checks by doing the same sum.** A report carries the exact state (`CarState.encode()`) and the controls
  of every step since the last report. The server re-runs those steps from its own last state, in its own world. The
  core is deterministic, so an honest report matches bit for bit. The server then **keeps its own result**, never the
  claim: whatever a modified client adds never enters what the server holds, and so never reaches anyone else.
- **A wrong report costs a correction**: the server's exact state at a step, sent to the driver. The client rewinds to
  that step, replays its controls since, and the *simulated* car snaps. The *drawn* car keeps an error offset that eases
  to zero (0.28 s for a block, 0.05 s more per further block, 0.7 s at most), so the driver sees a short smooth shift.
- **Everyone else sees the car a little in the past** (ping + 75 to 250 ms, by how late that link's packets run),
  played back from 20 snapshots a second. Between snapshots: a Hermite curve that cannot overshoot. A velocity change no
  tyre can make is drawn as the instant it was (a hit), not as a curve. Past the newest snapshot the car runs on for
  0.25 s, eases to a stop over 0.4 s, and never into a block the watcher can see.
- **Server-owned values** (fuel, wear, flat tyres, engine allowed, power and top-speed scale) never come from a client.
  The server sends them (`S_MODS`), the driver switches at its next report and says which version each report used.
- The transport is the game's own connection (WebSocket → gateway → Velocity → Paper, TCP): nothing is lost or
  reordered, loss shows as a stall and then a burst. The simulator models that.

### Units and frames

Blocks, seconds, radians. A car's position is its **centre of mass**. Car axes: x = **left**, y = up, z = forward (the
physics core's and the packs'; `CarCodecTest` and `PhysCarTest` pin it). Steering is right-positive. `seq` counts
physics steps (1/120 s): it is the car's clock. One input per step: `throttle<<24 | brake<<16 | steer<<8 | flags`
(flag 1 handbrake, the core's; 2 horn, 4 lights, 8 doors, ours: the core never sees them).

### Messages (plugin channel `smp:car`, first byte = type)

Driver's reports and corrections carry the core's exact bytes (307 for four wheels). Watchers get the compact view
(38 + 3 per wheel bytes: position 1/4096 block, quaternion smallest-three in 48 bits, velocity 1/256, per wheel
suspension and spin, rpm, gear, flags).

| | Type | From → to | Carries | When |
|---|---|---|---|---|
| 0 | `C_HELLO` | client → server | protocol version | once, after the channel registers |
| 1 | `C_STATE` | driver → server | car, epoch, last correction answered, mods version, car touched, seq, the inputs since the last report (run-length), exact state | every 6 steps moving (20/s), every 30 at rest, at once on stop/start and on a hit |
| 2 | `C_ENTER` | client → server | car, seat (255 = any) | the player asks to get in |
| 3 | `C_EXIT` | client → server | | the player asks to get out |
| 0 | `S_HELLO` | server → client | version | answer to hello |
| 1 | `S_SNAP` | server → watchers | car, track, flags, seq, input, compact view | each accepted report; each tick for a car the server simulates |
| 2 | `S_CORRECT` | server → driver | car, epoch, correction id, why, seq, exact state | a report was wrong; a crash was judged; the server moved the car |
| 3 | `S_ADD` | server → client | car, root entity id, model, paint, hull and limits, track, compact view, the physics spec's exact bytes | the car's root entity enters the client's view |
| 4 | `S_REMOVE` | server → client | car | it leaves the view |
| 5 | `S_SEAT` | server → watchers | car, seat, player entity id (0 = empty) | someone gets in or out |
| 6 | `S_DRIVE` | server → new driver | car, epoch, seq, input, exact state | you have the wheel, from exactly this state |
| 7 | `S_RELEASE` | server → old driver | car | you no longer have it |
| 8 | `S_FX` | server → watchers | car, kind (crash, horn, ram), strength | once per event |
| 9 | `S_MODS` | server → driver | car, version, `CarModifiers.encode()` | a server-owned value changed |

Snapshot flags: `SERVER` (the server's own line, not the driver's), `JUMP` (a teleport: do not blend), `RESYNC` (the
car's clock stood still: a new time zero), `GUESS` (the server stands in for a silent driver; dropped when the driver
speaks again). `track` changes when the timeline changes hands. Correction reasons: motion, rate, crash, takeover,
teleport.

### The server's rules (`CarServer`)

| Rule | Value | Why |
|---|---|---|
| Re-simulate every report | on (`cars.net.resim`) | the real check; 104 µs per report with the real core |
| Agreement | 0.05 block, 0.3 m/s, 0.03 rad | only decides when a drifted client is put back; the server keeps its own state either way |
| Clock | a report may be 0.1 s ahead of real time, the allowance grows 2 %/s; time not used is lost after 1.5 s | a client cannot run its car faster than time, nor save time up |
| Reports | 45 a second, bank of 150 | a flood is dropped unread |
| Silent driver | after 150 ms while moving the server stands in (held controls 500 ms, then coasting); after 2.5 s it takes the car | watchers never see a car freeze in mid-air |
| Correction not answered | repeated every 500 ms while moving | a client that ignores corrections drives a car nobody else sees |
| New server-owned values | applied at the first report that names the new version, or after 500 ms | an honest client is never corrected for running dry |
| State bytes | every number within a car's range, or refused | a finite but absurd value (a wheel at 1e300 rad/s) must never reach the step |
| Unloaded chunks | a wall, on both sides; the server never loads a chunk for a car | cars cannot be used to load the world |

A car is `DRIVEN` (reports decide), `SILENT` (stand-in), `TAKEN` (correction pending), `FREE` (nobody drives: the
server simulates it with the engine off until it rests) or `ASLEEP` (costs nothing). Getting in hands the new driver the
exact state of that instant, moving or not. Getting out lets the car roll on from the driver's last report.

**Car against car.** Each driver's client answers a touch at once on its own car (an impulse against the drawn other
car, which is shown yielding). The server decides what really happened: on the first overlap it computes the two-body
impulse from the velocities before contact; a car the server simulates takes its share at once, a driver has 250 ms to
report a state that shows it, otherwise gets a `crash` correction. Claims of contact are checked against where the other
car was in the last 350 ms.

**Car against player.** The server decides, each tick, with the authoritative car: a player on foot inside the hull of
a car faster than `cars.ram.min-speed` takes `(speed − min) × damage-per-speed + 1`, at most `max-damage`, credited to
the driver, once per 0.5 s. The car does not slow: a player is 80 kg against 1200.

### What a car is on the server (Paper)

- **Root: one `ItemDisplay`.** No physics, no ticking, no collision, persistent. Its data holds the model id, the spec
  and the exact state, so a car survives chunk unloads and restarts (`EntitiesUnloadEvent` saves, `EntitiesLoadEvent`
  restores; the car comes back parked, engine off). It shows a scaled minecart item with a 2-tick teleport
  interpolation: that is all a client without our overlay sees. Our client hides it and draws the model from `smp:car`.
- **Seats: one `ItemDisplay` per seat**, players are its passengers. **Three `Interaction` boxes** along the body take
  the right-click.
- **Nothing moves by itself.** Every tick `CarNet` teleports root, seats (`RETAIN_PASSENGERS`) and boxes to the
  session's pose. So the players' server positions follow the car within a tick (hits, mobs, chunk loading are right).
- **Why vanilla does not fight it.** A display entity has no controlling passenger, so the client never sends vehicle
  moves and Paper's "moved too quickly / moved wrongly" checks never run; a riding player's own move packets are
  ignored by vanilla. Boats and minecarts are the opposite (client-moved, server-checked, 20 Hz): that is the jitter we
  avoid. Sneak is vanilla's dismount: `EntityDismountEvent` frees the seat and, for the driver, the wheel.
- **Who sees it.** `PlayerTrackEntityEvent` / `PlayerUntrackEntityEvent` on the root add and remove the watcher
  (`S_ADD` / `S_REMOVE`), so the car's reach is vanilla's entity tracking.
- **Passengers.** The client places every rider (camera included) with `Seat.place` from the *drawn* car pose, the same
  one the model is drawn with: zero relative jitter (measured: 4e-15 blocks). The vanilla riding position is ignored on
  our client.

### Edges

- **Chunk borders and the view edge.** Unloaded = solid for the physics on both sides, so a car stops at the edge of
  what its driver's client has loaded, and the server agrees without loading anything.
- **Dimension change, death, teleport of the driver.** Vanilla dismounts; the car stays, rolls out, sleeps.
- **Disconnect mid-drive.** `quit` frees the wheel: the server rolls the car on from the last report with the engine
  off. A frozen browser: stand-in after 150 ms, takeover after 2.5 s.
- **Server restart.** `onDisable` writes every car's exact state to its root. Mid-drive players reconnect on foot.
- **A block changes in front of the car.** The server knows first. Up to the ping's worth of driving the client may be
  wrong and get one correction (table below).

### Simulator results (the real physics core, tier-2 sedan)

`NetSimTest` and `NetSimMoreTest` run a real `CarServer`, real `Predictor`s and `RemoteCar`s and the real core over a
simulated network (latency, ±30 % jitter, loss as TCP stalls, outages, datagram mode), with clients at their own frame
rates. "True" is the driver's simulated car at every step. Regenerate: `cd smp/polish && ./gradlew test`, then
`build/reports/cars-netsim*.md`.

### Honest drive (25 s: launch, slalom, full stop, handbrake turn, flat out into a wall)

| condition | corrections | watcher lag ms | off the true line p95 / max (blocks) | at fixed lag: pos p95 / max (blocks) | heading p95 / max (°) | jerk ratio | frame Δv: drawn / true / excess (m/s) | backtrack (blocks) | frames guessed > 50 ms ahead | drawn past the wall (blocks) |
|---|---|---|---|---|---|---|---|---|---|---|
| ping 20 ms, loss 0 % | 0 | 92 | 0.000 / 0.009 | 0.078 / 0.145 | 0.51 / 0.80 | 0.75 | 14.60 / 15.38 / 0.08 | 0.000 | 0.0 % | 0.000 |
| ping 20 ms, loss 2 % | 0 | 264 | 0.004 / 0.225 | 2.890 / 3.098 | 15.49 / 18.90 | 1.12 | 25.24 / 21.31 / 0.83 | 0.000 | 1.1 % | 0.004 |
| ping 20 ms, loss 5 % | 0 | 268 | 0.001 / 0.012 | 0.976 / 1.394 | 1.82 / 2.73 | 1.01 | 24.60 / 22.36 / 0.27 | 0.000 | 1.1 % | 0.001 |
| ping 60 ms, loss 0 % | 0 | 136 | 0.000 / 0.009 | 0.108 / 0.162 | 0.32 / 0.67 | 0.72 | 17.63 / 20.29 / 0.09 | 0.000 | 0.0 % | 0.000 |
| ping 60 ms, loss 2 % | 0 | 296 | 0.005 / 0.207 | 2.691 / 2.881 | 14.62 / 17.83 | 1.16 | 24.55 / 19.77 / 0.80 | 0.000 | 1.0 % | 0.006 |
| ping 60 ms, loss 5 % | 0 | 300 | 0.002 / 0.018 | 1.019 / 1.455 | 1.91 / 2.96 | 0.96 | 25.49 / 24.44 / 0.28 | 0.000 | 2.0 % | 0.007 |
| ping 120 ms, loss 0 % | 0 | 212 | 0.000 / 0.006 | 0.293 / 0.586 | 0.71 / 0.86 | 0.74 | 16.84 / 19.02 / 0.10 | 0.000 | 1.7 % | 0.000 |
| ping 120 ms, loss 2 % | 0 | 340 | 0.004 / 0.119 | 2.246 / 2.450 | 12.53 / 15.16 | 1.23 | 23.36 / 14.08 / 0.40 | 0.000 | 2.3 % | 0.003 |
| ping 120 ms, loss 5 % | 0 | 344 | 0.002 / 0.024 | 1.453 / 1.937 | 2.36 / 3.21 | 1.31 | 25.21 / 17.53 / 0.87 | 0.004 | 2.8 % | 0.007 |
| ping 250 ms, loss 0 % | 0 | 368 | 0.000 / 0.013 | 1.495 / 1.893 | 1.22 / 2.80 | 0.58 | 15.09 / 22.36 / 0.11 | 0.000 | 6.7 % | 0.000 |
| ping 250 ms, loss 2 % | 0 | 452 | 0.172 / 0.800 | 2.607 / 2.936 | 9.53 / 13.78 | 0.79 | 20.01 / 21.32 / 1.80 | 0.000 | 17.2 % | 0.000 |
| ping 250 ms, loss 5 % | 0 | 456 | 0.116 / 0.627 | 2.681 / 2.986 | 4.36 / 7.38 | 1.04 | 19.36 / 15.11 / 7.12 | 0.000 | 25.9 % | 0.019 |
| ping 120, 300 ms outages every 4 s | 0 | 324 | 0.020 / 0.459 | 1.908 / 2.179 | 8.32 / 19.25 | 1.44 | 26.20 / 13.48 / 0.87 | 0.000 | 4.0 % | 0.023 |
| ping 120, 5 % loss, datagrams (drops + reordering) | 0 | 240 | 0.001 / 0.027 | 0.635 / 0.768 | 1.45 / 2.26 | 0.89 | 18.46 / 14.08 / 0.23 | 0.000 | 1.7 % | 0.000 |
| ping 60, driver at 30 fps | 0 | 140 | 0.001 / 0.005 | 0.101 / 0.164 | 0.26 / 0.46 | 0.58 | 19.41 / 20.03 / 0.14 | 0.000 | 0.0 % | 0.001 |
| ping 60, driver at 144 fps | 0 | 140 | 0.000 / 0.004 | 0.090 / 0.167 | 0.26 / 0.88 | 0.08 | 21.58 / 28.79 / 0.05 | 0.000 | 0.0 % | 0.000 |
| ping 60, watcher at 30 fps | 0 | 136 | 0.000 / 0.005 | 0.104 / 0.127 | 0.32 / 0.68 | 0.89 | 21.87 / 23.13 / 0.27 | 0.000 | 0.0 % | 0.000 |
| ping 60, watcher at 144 fps | 0 | 136 | 0.000 / 0.020 | 0.118 / 0.188 | 0.32 / 0.67 | 0.88 | 26.20 / 15.70 / 0.15 | 0.000 | 0.0 % | 0.000 |
| ping 60, driver hitches 500 ms | 0 | 136 | 0.000 / 0.041 | 0.111 / 0.162 | 0.37 / 1.35 | 0.70 | 16.29 / 19.11 / 1.37 | 0.000 | 0.2 % | 0.000 |
| ping 60, watcher hitches 500 ms | 0 | 136 | 0.000 / 0.009 | 0.109 / 0.162 | 0.32 / 0.67 | 0.72 | 17.63 / 20.29 / 0.08 | 0.000 | 0.0 % | 0.000 |
| ping 60, server stalls 200 ms | 0 | 224 | 0.000 / 0.098 | 1.453 / 1.554 | 7.83 / 9.69 | 0.97 | 19.58 / 13.48 / 0.32 | 0.000 | 0.5 % | 0.000 |
| ping 120, 2 % loss, server handles messages on ticks only | 0 | 372 | 0.006 / 0.137 | 2.039 / 2.192 | 10.65 / 13.20 | 1.15 | 22.77 / 16.14 / 0.48 | 0.000 | 3.5 % | 0.006 |

Thresholds: 0 corrections everywhere. Clean link: off the true line p95 ≤ 0.01 / max ≤ 0.1 blocks, frame Δv excess ≤ 0.5 m/s, backtrack ≤ 0.02, past the wall ≤ 0.02, heading p95 ≤ 2°, guessed frames ≤ 3 % (10 % at ping 250). Loss, outages, hitches, stalls: p95 ≤ 0.1 / max ≤ 1.0, Δv excess ≤ 2.5, backtrack ≤ 0.25, past the wall ≤ 1.0. Ping 250 with 5 % loss: p95 ≤ 0.2 / max ≤ 2.5, Δv excess ≤ 6, past the wall ≤ 2.5. Jerk ratio ≤ 1.5 and lag ≤ ping + 260 ms everywhere.

Cells that miss their threshold:
- **ping 250 ms, loss 2 %, off the true line p95: 0.172, threshold 0.100 (MISSED).** a lost packet stalls the stream for longer than the 250 ms the picture may run behind, so 17 % of the frames are guesses, and a guess holds the turn rate while the slalom changes it. Held to ≤ 0.25.
- **ping 250 ms, loss 5 %, frame Δv excess: 7.116, threshold 6.000 (MISSED).** a stall of over 0.45 s at top speed leaves the picture more than 12 blocks behind: past what a blend slides, so part of it is a jump. Held to ≤ 9.0.

### Input latency (key press to the first frame that draws its effect)

| frame rate | worst ms | mean ms | bound: one frame + one 120 Hz step |
|---|---|---|---|
| 30 fps | 33.3 | 16.7 | 41.7 |
| 60 fps | 16.6 | 8.5 | 25.0 |
| 144 fps | 13.7 | 4.4 | 15.3 |

### A forced 1-block correction (the server shoves a car sideways at ~25 m/s)

| ping | corrections | driver: offset at start | worst offset change per frame (60 fps) | gone after ms | driver's worst frame Δv (m/s) | watcher's worst frame Δv (m/s) |
|---|---|---|---|---|---|---|
| 20 ms | 1 | 0.99 | 0.089 | 277 | 1.13 | 1.13 |
| 60 ms | 1 | 0.99 | 0.089 | 281 | 1.13 | 1.06 |
| 120 ms | 1 | 0.99 | 0.089 | 275 | 1.13 | 1.12 |
| 250 ms | 1 | 0.99 | 0.089 | 282 | 1.13 | 1.12 |

### A wall appears in front of a car at ~27 m/s (the server knows first; the client learns ping/2 + 50 ms later)

| ping | wall ahead (blocks) | corrections | biggest (blocks) | blend gone after ms | the driver's own picture |
|---|---|---|---|---|---|
| 60 ms | 3 | 0 | 0.00 | 0 | drawn at most 0.00 past the wall face |
| 60 ms | 6 | 0 | 0.00 | 0 | drawn at most 0.00 past the wall face |
| 60 ms | 40 | 0 | 0.00 | 0 | drawn at most 0.00 past the wall face |
| 120 ms | 3 | 1 | 0.10 | 257 | drawn at most 0.76 past the wall face |
| 120 ms | 6 | 0 | 0.00 | 0 | drawn at most 0.00 past the wall face |
| 120 ms | 40 | 0 | 0.00 | 0 | drawn at most 0.00 past the wall face |
| 250 ms | 3 | 1 | 8.32 | 639 | drawn at most 8.13 past the wall face |
| 250 ms | 6 | 1 | 5.96 | 532 | drawn at most 4.43 past the wall face |
| 250 ms | 40 | 0 | 0.00 | 0 | drawn at most 0.00 past the wall face |

### Terrain (flat out over a slab, onto a one-block platform and off it, into a line of fence posts or the edge of the loaded world)

| ping, loss, what ends the road | corrections | highest the car got (blocks above the road) | where it stopped (z) | watcher: off the true line p95 / max | frame Δv excess (m/s) | height error p95 (blocks) |
|---|---|---|---|---|---|---|
| 60 ms, 0 %, fence posts at z = 80 | 0 | 1.95 | 78.3 | 0.000 / 0.007 | 0.06 | 0.008 |
| 120 ms, 2 %, fence posts at z = 80 | 0 | 1.95 | 78.3 | 0.000 / 0.007 | 0.14 | 0.006 |
| 250 ms, 0 %, fence posts at z = 80 | 0 | 1.95 | 78.3 | 0.000 / 0.006 | 0.05 | 0.006 |
| 120 ms, 2 %, no fence: the loaded world ends at z = 121 | 0 | 1.95 | 118.7 | 0.000 / 0.039 | 0.13 | 0.009 |

### Crash: a driven car rear-ends a parked one (server-simulated) at ~19 m/s

| ping | hits the server saw | crash corrections | hitter 0.25 s after / before (m/s) | parked car, fastest after (m/s) | settled ms after the last hit | overlap left (blocks) |
|---|---|---|---|---|---|---|
| 20 ms | 2 | 0 | 4.6 / 19.2 | 10.0 | 121 | 0.00 |
| 60 ms | 1 | 0 | 1.2 / 19.2 | 10.0 | 541 | 0.00 |
| 120 ms | 1 | 0 | 3.0 / 19.2 | 10.0 | 523 | 0.00 |
| 250 ms | 1 | 0 | 3.2 / 19.2 | 10.0 | 602 | 0.00 |

### Crash: a driven car rear-ends another driver's standing car at ~19 m/s (both clients predict, the server judges)

| ping | hits the server saw | crash corrections | hitter 0.25 s after / before (m/s) | other car, fastest after (m/s) | settled ms after the last hit | overlap left (blocks) |
|---|---|---|---|---|---|---|
| 20 ms | 1 | 1 | 2.8 / 19.2 | 10.2 | 559 | 0.00 |
| 60 ms | 1 | 1 | 3.2 / 19.2 | 10.2 | 569 | 0.00 |
| 120 ms | 1 | 0 | 3.2 / 19.2 | 7.0 | 354 | 0.00 |
| 250 ms | 1 | 1 | 3.3 / 19.2 | 10.2 | 773 | 0.00 |

### Handover: the driver gets out at ~25 m/s (the server rolls the car on), someone else gets in while it still rolls

| ping | first driver's worst frame Δv (m/s) | second driver's | a third watcher's | corrections |
|---|---|---|---|---|
| 20 ms | 0.36 | 0.14 | 0.23 | 0 |
| 60 ms | 0.42 | 0.15 | 0.36 | 0 |
| 120 ms | 0.52 | 0.16 | 0.36 | 0 |
| 250 ms | 0.88 | 0.25 | 0.30 | 0 |

### A modified client (the server's car is what everyone else sees and what counts)

| cheat | honest reach in 8 s (blocks) | server's car with the cheat | fastest the server's car went (m/s) | corrections sent |
|---|---|---|---|---|
| engine ×2.5 | 161 | 162 | 26.7 | 74 |
| engine ×2.5, ignores corrections | 161 | 73 | 16.9 | 1 |
| car clock ×1.5 | 161 | 0 | 0.0 | 122 |
| drives through a wall at z = 30 | 161 | 28 | 18.9 | 1 |
| drives on with an empty tank (honest: rolls out at 90) | 161 | 83 | 17.3 | 1 |

### Flood

100 000 reports in one instant: 25 ms on the server, 0 re-simulated steps (the rest dropped unread).

### Cost (one car driven for 20 s; the exact state of a four-wheel car is 307 bytes)

- driver → server: 6606 bytes/s in 20.2 messages/s (payload; the exact state dominates)
- server → each watcher: 1246 bytes/s
- server → driver: 0 bytes/s (nothing while it is not corrected)
- server time per report, re-simulation included: 94.3 µs (6 physics steps per report)

### Riders

A passenger's seat position against the drawn car over 10 s at ping 120, 5 % loss: moves by at most 3.7e-15 blocks (it is computed from the same pose the car is drawn with).

### Open

- The two missed cells above (ping 250 with loss).
- `Collide` (car against car) is its own box test; the core has `Terrain.obbObb`. One routine is the goal.
- The hull is one box around the spec's body boxes.
- A report is 330 bytes (6.6 kB/s per driver); the server-owned fields in it are not needed and could go.
- Pushing or towing one car with another for a long time is not measured; only hits are.
- First seconds after a car appears on a jittery link: short guesses until that link's lateness is known.
- Not run in a browser yet: the determinism of the core in TeaVM/WasmGC is A's wave-2 check; everything here rests on it.
- `CarNet` compiles and its session is tested, but it has not run on a live Paper server.

### For the client-rendering worker

1. **Build**: add `cars/physics/src/main/java` and `cars/net/src/main/java` to the overlay's sources (`client/apply_smp.py`).
2. **Channel**: register `smp:car` like `smp:gun` (`SmpGunNet`: `minecraft:register`, then `DiscardedPayload.webIncoming`,
   which is one hook: dispatch by channel). Send `CarCodec.hello()` once. Queue incoming payloads, handle them at the
   start of a frame.
3. **World**: implement the core's `World` over the client level with `CollisionContext.empty()` shapes,
   `CarBlocks.surface(blockId)` and `CarBlocks.fluidHeight(level)`; an unloaded chunk returns `UNKNOWN`. It must answer
   exactly as `CarNet.PaperWorld` does.
4. **`S_ADD`**: `new RemoteCar(a.car, a.spec, a.state, a.track, now)`; keep `a.physSpec`, `a.entity` (hide that
   entity), `a.model`, `a.paint`. Set `remote.way` to a raycast on your `World` (`Terrain.raycast`).
5. **`S_SNAP`** → `remote.snap(msg, now)`. **`S_REMOVE`** → drop it.
6. **`S_DRIVE`**: `sim = new PhysCar(new CarSim(CarSpec.decode(physSpec), Surfaces.standard()), world, CarState.decode(d.exact))`,
   `pred = new Predictor(d.car, d.epoch, sim, PhysCar.netSpec(spec), d.seq, d.input, d.exact)`, then
   `pred.startFrom(remotePose, lastFrameTime)` so the picture does not jump.
7. **Every frame** (`now` in seconds, one monotonic clock for everything): `pred.others(remotes)`;
   `pred.advance(now, CarInput.pack(throttle, brake, steer, flags))`; send every `pred.poll()`; `pred.view(out)` is the
   car to draw. For every other car `remote.view(now, out)`. Wheel angles: `remote.wheelAngle[]`, or the core's
   `spinAngle` through `sim.state()` for your own car.
8. **`S_CORRECT`** → `pred.correct(msg)`. **`S_MODS`** → `pred.mods(version, blob)`. **`S_RELEASE`** →
   `remote.handedOver(drawnPose, lastFrameTime)` and drop the predictor.
9. **Riders**: `Seat.place(drawnPose, left, up, forward, out)` for every rider and the camera; `Seat.yawDegrees` turns
   the view with the car. Seat offsets here are from the centre of mass (model seat − `comOffset`).
10. **Model origin** = drawn position − rotation × `spec.comOffset()`.
11. **View flags** (`PhysCar`): `AIRBORNE`, `SHIFTING`, `RUNNING`, `SKID_FRONT`, `SKID_REAR`, `IN_FLUID`, `IN_LAVA`;
    plus `rpm`, `gear`, `steer`, per-wheel compression and spin; horn, lights and doors are bits of `view.input`.
    For your own car read the core's richer outputs from `sim.state()` (slip and surface per wheel, impact, fuel, wear).

## Phase plan

- **A — physics core** (this): the above, tests, tuning tool. Next: golden determinism hashes inside the real
  TeaVM/WasmGC build (wave 2).
- **B — pack pipeline**: the private IV pack (gitignored, behind the login, credits), `tools/cars_pack.py` writes
  `smp/private/cars-geometry.json` (wheels, body boxes, mass, seats), which loads into `CarSpec` together with the
  tracked tuning config keyed by car id.
- **C — server entity and survival**: the car entity, seats, the validator in the tick loop, damage from `impact`,
  fuel items, tyre wear and repairs, the workshop, driverless cars (engine off, push, sleep), discovery hints and
  `/help` cars.
- **D — client rendering and driving**: the overlay drives `CarSim.substep` at 120 Hz with keyboard, touch and gamepad;
  IV models and animations from the outputs; HUD (speed, gear, fuel, tyres); sounds from rpm, slip and surface;
  interpolated watchers.
