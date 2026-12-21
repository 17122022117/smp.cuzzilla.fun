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
