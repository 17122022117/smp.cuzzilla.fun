# Cars — plan (post-launch work)

The why and the candidates are in `docs/CARS-RESEARCH.md`. This file covers how cars are built. Owner decisions
(2026-12-21): the detailed Immersive Vehicles look (its authors allowed private-server use: assets stay in a private,
gitignored pack behind the login, never republished, always credited); simple fuel; tyre wear and repairs as the
only upkeep; top speed near elytra cruise; roads make cars faster. Tracked files use neutral car ids only: the ids
in `client/cars.json` (quad, prospector, crocodile, cagouille, diplomat, diplomat_estate, hippo, thunderclap, vandal,
highwayman, longhauler). Players see the packs' own names from private files only (owner 2026-12-21).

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
- Pack model space (worker B's geometry file): same axes, origin = the rear axle's centre at **hub height** (the ground
  is at y = −wheel radius). `CarSpec.comX/Y/Z` = model origin → centre of mass; `CarSpec.originHeight` = the model
  origin's height above the ground at rest (0 for the generic specs, the wheel radius for pack specs).
  `CarState.spawn(spec, groundPoint, yaw, fuel)` takes the **ground point** under the model origin.

### API (all in `cars/physics/src/main/java/fun/cuzzilla/smp/cars/physics/`)

| Class | What |
|---|---|
| `CarSim(spec, surfaces)` | `substep(state, input, world[, push])` = one 1/120 s step (the primitive; each step may have its own input); `tick(...)` = 6 steps; `maxPenetration(state, world)`; `terrain(world)`. One instance per thread, any number of cars of one spec. Every step starts by bounding the state (no claim can make a step slow or blow up). |
| `CarPair(specA, specB)` | Car against car. `solve(a, b)` after both cars stepped, or `tick(simA, a, inA, simB, b, inB, world)`; always the same order (lower car id first). More cars: per substep step all, then solve each pair in id order; `near(a, b)` is the broad phase. Outputs `closing`, `overlap`, `impulse*` (on A), `point*`; it writes both cars' impact fields and wakes a sleeper it pushes. Two cars that both have drivers meet as pictures in the net layer (each client owns its car), not here. |
| `CarState` | Full state, sized for the spec's wheel count. `encode()` is exact and holds every field the next step reads (body, wheels, engine speed, clutch lock, gear, timers, fuel, wear, modifiers, `occupied`, sleep, the `steps` clock). **Decode claims with `decode(bytes, spec)`**, which throws unless `sane(spec)`; plain `decode(bytes)` only for bytes we wrote. `snapshot()/fromSnapshot()` give the compact form for watchers. Outputs (not encoded): `impact` (closing speed m/s, normal, point, the car's velocity there; a crash), `jolt` (m/s lost mounting a step with the body: wear, not a crash), per wheel `grounded/slip/surface/steerTan/spinAngle`, `appliedThrottle/Brake`, `clutchSlip`, `shifting`, `airborne`, `climbBlocked`, `fluidKind/fluidDepth/inLava`, `rpm()`. |
| `CarState.occupied` | Server-owned: someone sits at the wheel. Empty = parked (see Model). Set it when the driver gets in or out; spawned cars are empty. |
| `CarInput` | Quantised controls: throttle and brake 0-255, steer ±127, flags (bit 0 handbrake; bits 1-3 reserved for the net layer: horn, lights, doors). `pack()` gives 4 bytes. |
| `CarSpec` | One car model: wheels, axles, `driveLock` (0 open centre diff .. 1 torque follows load), body boxes, comOffset, originHeight, engine, clutch, gearbox, brakes, ABS, TCS, speeds, fuel, wear, fluids, collisions, parking, ground rules. `load(Map)` reads plain data over the defaults; `encode()/decode()` are exact. |
| `CarSpec.with(Map)` | **Per-car config overrides.** Keys = the spec's field names (every scalar, e.g. `mass`, `topSpeed`, `torqueScale`, `mu`, `parkResist`, `skidHeight`, `edgeGrip`, `seats`, `startGrade`; and the lists `wheels`, `axles`, `body`, `gears`, `torqueRpm`, `torqueNm` replaced whole). An **unknown key or a value of the wrong type throws** (a typo never silently does nothing). A new `mass` or `body` derives the inertia again. Returns a validated copy. |
| `Cars` | The 11 launch cars by `client/cars.json` id: `IDS`, `spec(id)` (generic dimensions, calibrated, a copy), `raw(id)`, `zeroToTop(id)`, `climbClass(id)`. The generic dimensions are placeholders for tests; players drive the pack geometry. |
| `CarGeometry.forCar(id, pack, overrides)` | **The one way a playable spec is built (server):** `Cars.raw(id)` → the pack's geometry (`apply`: mass, wheels with duals merged and axles mirrored, hub-height origin, hull from the real extent, suspension from the real mass) → `with(overrides)` → `calibrate` (torque scale solved on the simulation for the 0→top target; skipped when the overrides set `torqueScale`). Clients get the finished spec's exact bytes. |
| `CarModifiers` | Server-owned values (engine enabled, power and top-speed scale, flat flags, fuel, wear) with exact bytes; `applyTo(state)` from step N on. |
| `CarValidator` | `check(authoritative, inputs[], claimed, world)` gives a `Verdict` (accepted, reason INSANE/SPEED/TELEPORT/WALL/DIVERGED, the state to hold). Re-simulates once, compares position (tolerance shared out over short batches, so many small claims can't add up to free speed) and velocity; server-owned fields always come from the re-simulation. |
| `World` | What the caller provides: `shape(x,y,z,out)` = the cell's real collision boxes (cell-local, up to 1.5 high), `surface`, `fluid`, `fluidHeight`. `UNKNOWN` = not loaded; the car treats it as a wall (never load a chunk for a car). |
| `Terrain` | Geometry on a World: DDA raycast, box gathering (bounded), the wheel ground `profile`, oriented box vs block box SAT (world axes first, allocation-free), static `obbObb`, fluid depth. |
| `Surfaces` | `new Surface(name, road, grip, rolling, topSpeedFactor, wear)`. `road` = the owner's road bonus (topSpeed instead of offRoadTopSpeed); the caller maps blocks to ids. |
| `GridWorld`, `Shapes` | In-memory World and reference block shapes for tests and tools. |
| `Trajectory` | CSV of a scripted run, for tuning (`./gradlew -p cars/physics trajectory --args="corner 400"`). |

### Model

- **Body**: a rigid body with quaternion orientation and diagonal inertia (derived from the body boxes unless given).
  Semi-implicit Euler at 120 Hz.
- **Ground (Minecraft terrain)**: a wheel rides the block tops along its path, each top widened by `stepReach` (0.5:
  a tyre rolls onto an edge, not through it) and averaged over ±`stepWindow` (1 block) around its foot
  (`Terrain.profile`, exact, so the level is continuous as the car moves). A slab road is a smooth 1:2 slope, a stair
  flight a smooth 45° one, a lone block a 2-block ramp. Steps taller than `climbMax` (1.05) are walls (up) or edges
  (down). The normal is the profile's real slope and the wheel load is the spring force over the axis·normal cosine,
  so riding up costs exactly the height gained. A wheel's compression rises at most as fast as the car's approach plus
  its forward speed × the ground's slope (+ a margin): a wheel sliding sideways past an edge rises gently instead of
  loading its spring for nothing. **Fast tyres bridge small rises:** above `stepWindowSpeed` (8 m/s) the window widens
  in proportion (×speed/8), only while the car is near level (|pitch| < 17°), and while widened a step taller than a
  slab is a wall: a half-block kerb under one wheel at 30 b/s doesn't kick a corner up
  and roll the car; a fast car never ramps up a full block.
- **Half-block rule (supervisor):** a rise of up to a slab (0.52 above the wheels' ground line) is never a wall for
  any car at any speed while it is pitched under 32° (slab roads are 26.6°). The wheels mount it; the body collides
  with it only above `skidHeight` (0.3 over the wheels' ground: a low skid, so a low car straddling a slab edge
  doesn't sit on it); a face it would hit lifts the body straight up instead and the lift is paid from the speed (the
  height gained plus a jolt growing with speed and height, reported as `jolt`, not `impact`). Steeper than 32° (a 45°
  stair flight) the body collides with everything: road cars ground out on stairs. A full block stays a wall.
- **Suspension**: a spring-damper per wheel (damper rate capped to what the body's motion can make), an inelastic
  bump stop, anti-roll bars per axle, tyre forces at the roll centre height.
- **Tyres**: slip ratio and slip angle combined on a friction ellipse (peak at 1, falling to `slideRatio` by 3). Wheel
  spin is implicit in the linear region and bounded when saturated; sideways force clamped by the contact's true
  effective mass. **Standing still** (below `lowSpeed`) static friction takes over: one joint solve over the standing
  wheels on the integrated velocity, each contact with its true effective mass, at most its grip, along the car at most
  what its brake holds (beyond that the wheel turns). It only takes speed out, so it can't shake a car of any inertia.
- **Engine**: its own inertia behind an automated clutch (slips at a launch, capacity just above the engine's torque,
  locks once the speeds meet; a slipping clutch never spins a light wheel past the engine; no lock past the limiter).
  Rev-matched shifts, rev limiter, automatic gearbox from road speed with kick-down. Holding the brake at a standstill
  engages reverse; the pedals swap in reverse. The three 4×4s have an 11:1 crawler first gear and `driveLock` 1; the
  truck's two rear axles are locked together.
- **Edge grip** (tyre class, `edgeGrip`): where a tyre's ground is steeper than a slab road the patch sits on step
  noses; full grip up to a ground slope of 0.6 (1:2 slab roads are 0.5: every car drives them), then down linearly to
  `edgeGrip` × grip at 0.9 and steeper (a 45° flight is 1.0). Road tread 0.3, off-road tread (the 4×4s) 0.95.
- **Solid tyres against walls**: each wheel has a box at its hub (0.6 r below the hub to r above, 0.9 r fore and aft)
  that meets only blocks taller than the wheel's ground + the current step limit (what its suspension can't ride), and
  only their faces; the tyres are solved before the body. A wall is met at hub height, the push of a face contact acts
  at the middle of the overlap's height (not the deepest corner), and a wheel's spring only rises onto ground it moves
  toward (a car rolling back off a wall doesn't climb the block it left). Steps, slabs and stair flights the suspension
  rides never touch the tyre boxes.
- **Pair push-out split by ground hold**: the pair's positional correction (positions only) is split by each car's
  resistance along the normal: along the ground a parked, empty, still car (below 0.5 m/s, fading out by 1 m/s) counts
  10x its mass (its handbrake holds it to the ground); vertically, mass alone. The quad flat out against the parked
  truck now moves it 0.15 blocks in 10 s (tyre creep; was 1.47). A touching-start steady push (sedan-sedan,
  quad-sedan at 50 %, truck-quad, both pedals) has no sign change in the pusher's acceleration after 0.5 s outside a
  gear change and no jump above maxAccel per tick. OPEN: the quad flat out against a tail above its centre of mass
  rocks in a wheelie (the push ~0.66 up takes ~3.9 kN off a ~1.5 kN front axle): real load transfer, printed by the
  pin, not asserted, until the pair has a tyre-on-face contact.
- **Tyres in car-vs-car**: besides the hull (down to the axles) and the cabin, each tyre is a cylinder across its car.
  It meets the other car's box at the box's point nearest its axle, pushed along the line from that point to the
  axle: a face at hub height pushes straight back, an edge above the hub (a tall car's bumper) presses the wheel down
  and back. The quad flat out against the parked truck no longer wheelies (0 sign changes, the truck moves 0.01-0.02
  blocks in 10 s). The push pin also asserts that the contact never adds energy (0 J in every case). OPEN: quad vs
  parked sedan at 100 % has one tick in gear 1 where the clutch lets go under the load (printed, not asserted).
- **Ghost edges**: a block contact pushed out through a side face that another gathered block covers (two ground
  blocks side by side) is no surface: a body box meets that block's open top instead (as deep as its deepest corner
  over it), a tyre ignores it. Found with a real-geometry vandal high-centred at the foot of a stair flight, its rear
  bumper pinned by the seam between two ground blocks so it couldn't reverse off.
- **Traction control on upshifts**: with TCS, a fully engaged clutch still slipping while the driven wheels grip (the
  take-up after an upshift, the engine above the new gear's revs) passes at most what the driven tyres carry at
  their peak (sum of mu·N·r through the gearing), and the engine is trimmed to it, so the flare falls away through
  the engine's own friction instead of breaking the tyres loose. Once they slip, the slip-based cut decides. Launch
  slip over 6 s at full throttle for every car with TCS: 0.26-1.55 m/s (the generic tier-3 upshift was 5.9).
- **Climb class 0**: low sports cars get climbMax 0.6, so a full block is a wall at any speed (their raised bumper
  was lifted over a one-block wall at 5 b/s by the front wheels' smoothed profile before it reached the face).
- **Overturned**: `CarState.overturned()` = up axis within ~17° of the ground or below (on its side or roof), for the
  server's "right the car" action (with the car still). A quad straddling a slab strip along its edge leans past its
  tip angle and goes over gently (2.1 rad/s, supervisor: accepted as real): it ends `overturned()` and still.
- **Brakes and parking**: per wheel, ABS, handbrake on the flagged wheels, TCS per car (`tcsSlip`, 0 = off).
  - Empty car (`occupied` false): parked. Its handbrake wheels hold what the slope pulls (×1.1) plus `parkResist`
    (0.1) × its weight, never more than their grip or `handbrakeNm`, fading out between 0.5 and 1 m/s. So an equal car
    shoves it from about 30-40 % pedal, a quad can't move the truck, and it never creeps on a 1:2 road. Rolling with
    the engine off it coasts like a car in neutral with a gentle brake (`coastBrake`, stronger on slopes), then parks.
  - Driver, no input: rolls freely when pushed (engine on or off); a hold stops it only against the slope it stands on
    (hill hold: someone who stops on a hill to type doesn't roll away; any push moves it). The slope is the steeper of
    the body's pitch and the ground under any tyre (a wheel against a block step pulls harder than the tilt shows); the
    hold is an impulse along the car after the static friction, at most that slope's pull ×1.1 + 1 % of the weight.
  - Driver pulling away nose-up on a slope (below 1 m/s, no brake pedal): a ratchet like a hill holder. The car can't
    roll back (up to the slope's pull ×1.1) but nothing resists it going forward, so it pulls away the moment the drive
    is strong enough, and a pedal too weak for the slope holds instead of rolling back.
  - Pulling away (`startGrade`, default 0.5 = a 1:2 slab road): `finish()` raises each car's first-gear ratio (never
    lowers it; the designed one is kept in `designFirst`) until 70 % of the torque at the clutch's take-up speed lifts
    the car with every seat full (`seats` × `seatMass` 80 kg, seats from the pack) up that grade, +3 % rolling drag.
    Calibration refits it at every trial power. A running engine is never locked to a drive line slower than its idle
    (the automated clutch slips there: no stall, no chatter).
- **Tyre spin**: the wheel's spin is solved implicitly against the tyre's linear slope, then re-solved (up to 3 times)
  with the curve's secant stiffness (2 − ρ)/2 while it stays below the peak, so the spin settles where the real force
  ρ(2 − ρ) balances the torque. Before, a fifth of the drive torque vanished at a standstill (found on the loaded hill
  starts).
- **Speed**: a governor near `topSpeed` on road blocks and `offRoadTopSpeed × surface factor` elsewhere (averaged over
  the wheels), × `wadingTopSpeed` wading, × `topSpeedScale`; extra drag above 108 % (downhills); aero drag; rolling
  resistance; a flat tyre caps the car at `flatTopSpeed`. Steering lock shrinks with speed but returns in a slide; cars
  that would roll before they slide (the quad) get a lock limit from their stability factor.
- **Fluids**: buoyancy and drag by depth. The engine stalls when fluid at the hub is deeper than `stallDepth`; out of
  it, cranking (holding a pedal for `restartTime`) restarts it. Lava sets `inLava` (the server applies damage).
- **Collisions (blocks)**: the body's oriented boxes against the blocks' real boxes; a swept guard checks the move in
  0.1-block steps (nothing tunnels through a pane). Push-out to a 5 mm overlap (a resting contact stays a contact),
  then all contact points solved together (accumulated, clamped impulses, friction cone; `floorFriction` 0.1 for the
  underbody). Slow contacts (under 1.5 m/s) don't bounce.
- **Collisions (cars)**: `CarPair`. Each car is two boxes, its hull (reaching down to the axles: the wheels are solid,
  nothing low slides under a truck) and its cabin. Every corner inside the other box is a contact point; joint
  sequential impulses with friction; a fifth of the overlap removed per step (positions only).
- **Outputs for hints**: `climbBlocked` = throttle held, forward gear, hardly moving, and nose up, against something or
  high-centred: the caller debounces it into the one-time hint "build hill roads from slabs".
- **Sleep**: a car with the engine off, nobody in it, no input or push, still for `sleepTime` sleeps (costs nothing),
  whatever it stands on. Input, a push, a car contact, `wake()` or `CarModifiers.applyTo` wake it. **The server
  switches a driverless car's engine off** (`running = false`) and clears `occupied` when the driver leaves.

### Launch cars and results (pinned in `CarsTest`, and in `RealCarsTest` on the private pack geometry)

- Top speeds road/grass and 0→top: see § Survival "Numbers the physics must hit"; every car hits them (calibrated).
- Half-block rises (single slab up and down, at 30° and 60°, × 5 / 15 / top): never a wall. The real cars keep at least
  92 % of their speed, rise at most 0.18 above the road, jolt at most 0.3 m/s, never crash. One side on a slab strip for
  20 blocks: no snag, yaw < 8°, sideways < 1.5; the quad (track 0.76: a 41° lean past its 35° tip angle) goes over
  gently (2.1 rad/s), as any quad would.
- Slab roads (1:2), up and down at 5 / 15 / top: every car.
- 45° stair flight (owner: keep it real): the three 4×4s climb 10 stairs in 9.1-10.1 s; every road car (generic and
  real) stops within the first block (y 0.1-1.0) at a 45-50° nose-up, reports `climbBlocked`, never flips or enters
  the stairs (edge grip). Slab roads unchanged.
- One-block wall (all 11 cars, generic and real, at 5 / 15 / top, coasting): fast, every car crashes (delta-v 14-30
  b/s), stays in front of it, upright (lowest "up" 0.74, the quad), leaving the ground by at most 0.15; at 5 b/s the
  climb class 1+ cars may crawl onto it as designed, class 0 never.
- A slab then a block is the foot of a 1:2 slab road (0.5, 1.0, 1.5 …), so every car mounts it like that road; at top
  speed nothing flies more than 0.67 above the plateau, nobody flips, the slab is never a wall (pinned for the 11 real
  cars at 5 / 15 / top). The earlier "vault" list measured height above the road, i.e. sitting on the block.
- Loaded hill starts (every seat full, pinned for all 11 cars, generic and real): from a standstill half way up a 1:2
  slab road, +3 blocks in 1.1-3.3 s (real diplomat 3.3 s, generic cagouille 2.0 s), rolling back 0.000. On the grass
  hill (a 1-block step every 3), the cars that crawl up it at 1 b/s (quad, crocodile, prospector; the real
  thunderclap too) restart on its 4th step, +3 blocks in 1.2-6.9 s, rolling back ≤ 0.001; road cars and the loaded
  truck don't crawl it (edge grip, traction) and aren't asked to.
- Parking: an equal car shoves a parked twin 4.6-104 blocks in 10 s at 30 %, more at 40 %; parked on a 1:2 road
  nothing moves in a minute. Hill hold never rolls back and releases without a lurch beyond the tyres' grip (all 11
  cars at 30 and 100 % pedal). OPEN (red pin): a quad flat out moves the parked truck 1.5 blocks (was 0.28 before
  the tyre-spin fix gave every car its full drive). A steady 16 kN on the truck moves it 0.006 in 5 s, so the
  handbrake holds; the quad rams, rebounds and rams again through the pair contact, and the truck creeps under its
  steady push. Splitting the pair's push-out by approach speed made it worse (1.5) and broke energy conservation,
  so it was reverted.
- Car against car at 30 m/s side-on: the bodies overlap up to 1.32 blocks for a few ticks (the pair resolves a fifth
  per step), then separate, never through (OPEN, bound 1.5 in `crashesNeverGainEnergyOrTunnel`).
- Validator: honest driving accepted bit for bit in batches of 1-10 ticks; speed, teleport, hover, NaN, through-wall
  and inside-wall claims corrected to the exact re-simulation; many small claims don't add up.
- Determinism: golden hashes for 7 scenarios (`DeterminismTest.GOLDEN`, re-record on purpose after any arithmetic
  change); the client worker runs the same table in the browser.
- Stability: 10 simulated minutes of wild driving per car on rough generated ground (no NaN, never inside a block,
  speed ≤ cap × 1.25); random finite states step in bounded time and come out sane; every car × mass 0.4-3× × inertia
  0.3-3× sleeps on the flat and on a 1:2 slope without shaking.
- **Cost** (test JVM, warmed up, this shared machine): 10 driven cars wandering on rough generated ground take about
  0.94-1.0 ms per server tick (16-17 µs per car-substep), on flat ground 0.39 ms; one car on rough ground 83 µs per
  tick. What dominates: the wheel ground profiles (gathering the cells along each wheel's path: about 35 %), the body's
  block contacts (about 40 %, mostly the gather and the SAT), and in the test world its HashMap lookups (about 10 %: the
  server's chunk snapshot will be cheaper). The world-axes pre-test, bounding the gather to the body boxes and caching
  the solve's effective masses took it from 3-4 ms to this, with the same bits.
- Open: a holdable drift (handbrake turn then countersteer) on the rear-drive cars (`HandlingTest`, disabled).

### Tuning defaults (sedan, tier 2)

| | |
|---|---|
| Mass, gravity | 1200 kg, 16 blocks/s² (Minecraft drops players at about 32; 9.81 looks floaty next to them) |
| Top speed | per car (§ Survival); the generic tiers 22 / 27 / 30 blocks/s on roads. Tier 3 sits at rocket-boosted elytra cruise (about 30-34 blocks/s), so cars never outrun chunk generation more than elytras already do. |
| 0 → top | per car, calibrated (6 s tier 1, 4.5 s tier 2, 3-3.5 s tier 3, 7 s truck) |
| Braking from top | under 30 blocks, straight (ABS) |
| Fuel | 1 unit = 1 coal ≈ 600-700 blocks of cruising; idle 1 unit per 5 min; full throttle +50 % per block |
| Tyres | a set lasts about 25 km of normal driving; sliding wears 4×, gravel and sand 1.5×, roads 0.8×; grip is full to 60 % wear, then falls linearly to 60 % at 100 % (flat: extra drag, 8 blocks/s cap) |
| Ground | stepWindow 1.0, stepReach 0.5, climbMax 1.05, stepWindowSpeed 8 m/s, skidHeight 0.3; floorFriction 0.1, contactFriction 0.4, restitution 0.15 above 1.5 m/s |
| Tyre class | edgeGrip: road 0.3, off-road (4×4s) 0.95 |
| Load, start | seats per car (pack), seatMass 80 kg, startGrade 0.5 (first gear fitted, `designFirst` keeps the designed ratio) |
| Parking | handbrakeNm 4000 (cap), parkResist 0.1, coastBrake 0.05; sleep after 1 s still |

All of these are spec or config values (`with(Map)`), never constants.

### Client wiring (later worker D)

The overlay build adds `cars/physics/src/main/java` as an extra source directory of the overlay's TeaVM compile (in
`client/build.sh` / `apply_smp`, like the other overlay sources), so the browser runs the very same classes. Nothing is
copied. The sources target Java 17 (`options.release = 17`) for TeaVM. smp-polish compiles them through a `sourceSets`
srcDir (`smp/polish/build.gradle.kts`), and its `./gradlew test` runs these tests too.

## § Pack (worker B)
**What:** `tools/cars_pack.py` builds `client/cars/smp-cars.zip` (gitignored) and the server's private
`smp/private/cars-geometry.json` (gitignored) from the two pinned Immersive Vehicles (IV) packs.

**Files:**

| file | tracked? | holds |
|---|---|---|
| `client/cars.json` | yes | the pins (Modrinth version id, URL, sha512, credit), our car ids and neutral names, default parts, the budget |
| `client/cars.local.json` | **no** | which IV vehicle each id is built from (`source`), the wheel and seat parts we fit, the road list for the survey. Shape: `client/cars.example.json` |
| `client/cars/smp-cars.zip` | **no** | the pack (served behind the Discord login only, like the gun pack) |
| `smp/private/cars-geometry.json` | **no** | geometry and figures for the server's physics (below) |

The build stops with a clear message when the private file is missing.

**Names (owner ruling 2026-12-21):** players see the packs' own names, but only from private files: `index.json`
`display` in the pack and `display` in the geometry file. Every tracked file (code, tests, docs, `client/cars.json`) uses
our neutral ids and names. `name` is the fallback when there is no private name. A test that always runs
(`test_no_tracked_file_names_a_real_car_brand`) hashes every word of every tracked file against sha256 prefixes of
the packs' real brand and model words, so the test itself doesn't spell them. The same words are in the gitignored
`docs/leak-patterns.local.md` for the pre-push scan.

**Permission (binding):** the IV packs are all rights reserved. Their authors allowed use on this private server only.
So:
- nothing from them is ever committed: a test fails if any IV file, the source map or the geometry file is tracked;
- the pack is only served behind the login;
- it is never published as a mod or pack;
- `CREDITS.txt` inside it credits the authors.

Textures, geometry and sounds are copied unmodified. The IV format is read from the packs' data and the public wiki
(Pack-Making-JSON-*), never from IV's code.

**Credit wording** (use it everywhere: `CREDITS.txt`, the README line and `/help cars` in wave 2):
> Cars: Immersive Vehicles Official Content Pack by DonBruce64 and the Immersive Vehicles team, and Official Automobile
> Pack by Mr_Mulle and the Immersive Vehicles team. Used with the authors' permission on this private server only.

**Commands** (`python3 -I`; the jars are read in-process as zips, nothing is extracted or run):
- `tools/cars_pack.py` → the pack and the geometry file. Reproducible (fixed order and timestamps); fails when the
  up-front part is over `budget_upfront_mb`.
- `tools/cars_pack.py survey` → every road vehicle in both packs.
- `tools/cars_pack.py preview <dir> [--quick]` → depth-buffered, textured pictures (numpy software rasteriser):
  - `cars-pack-preview-v2.jpg`: 3 angles per car
  - `cars-pack-closeups.jpg`: the worst visible overlap per car
  - `sheets/<id>.jpg`: 8 yaws, top, underside, driver's eye, doors open, lights on
  - `sheets/<id>-paints.jpg`: every paint with its index colour

  They contain the authors' assets: private.
- Tests: `client/test/test_cars_pack.py`, in CI and in `tools/test-all.sh`. The format, assembly, decal, leak and
  brand tests always run. The pack tests need `~/.cache/smp-cars` and the private map.

**Sources:** Official Content Pack V30 (`mtsofficialpack`) + Official Automobile Pack V4 (`oamp`). The second reuses
the first's engines, wheels and seats.

**Launch set (11):**

| id | name | kind | seats | paints |
|---|---|---|---|---|
| quad | Quad | ATV | 1 | 8 |
| prospector | Prospector | off-road pickup | 2 | 17 |
| crocodile | Crocodile | jeep | 2 | 12 |
| cagouille | Cagouille | classic saloon | 5 | 18 |
| diplomat | Diplomat | saloon | 5 | 15 |
| diplomat_estate | Diplomat Estate | estate | 6 | 14 |
| hippo | Hippo | van | 6 | 27 |
| thunderclap | Thunderclap | muscle car | 2 | 12 |
| vandal | Vandal | sports car | 4 | 14 |
| highwayman | Highwayman | convertible | 2 | 22 |
| longhauler | Longhauler | heavy truck (dual rear axles) | 2 | 11 |

- Every colour ships except police variants (their `is_police` constant drives lightbars and sirens).
- Left out: a joke van (loose parts, missing textures), two saloons close to the Cagouille, the fire truck and the bus.

**Sizes:**
- Up front: **0.9 MB** zipped (car.json, binary meshes, part textures, sounds.json).
- On demand, one file each: paints 12.4 MB (53–332 KB per paint) and sounds 27.3 MB.
- `index.json` lists each car's paint files with their sizes and `sound_bytes`.
- A car's sound set is about 12 MB, but most of it is shared ambient and ground sounds (rain, gravel, wind), so later
  cars need less.
- The client should load a paint when a car wearing it comes into view, and a car's sounds when it comes into hearing
  range. Prefetching sounds after login also works.

### Pack layout (`assets/smpcars/`)
```
index.json                   {format, upfront_bytes, sound_bytes, cars: [{id, name, display, car, sound_bytes,
                              variants: [{paint, rgb, textures, bytes}]}]}
cars/<id>/car.json           our description of the car (below)
cars/<id>/body.bin           the body's geometry (binary, below)
cars/<id>/paint/<k>.png      paint k's texture; <k>_<j>.png its extra textures (burnt...), shared files written once
parts/<type>_<hash>.bin/.png an installed part (wheel, seat, engine...), shared between cars. Neutral name: <hash> =
                             sha1 of the IV part ref; the ref is in car.json `parts[key].ref` (private pack)
sounds/<pack>/<path>.ogg + sounds.json (event smpcars:<pack>/<path>)
pack.mcmeta, CREDITS.txt
```
`rgb` = a representative colour per paint: the average of the paint area, which is the opaque texels that differ
between the car's paints. The server maps a dye to the nearest paint without reading textures.

### Geometry (binary)
`car.json` `mesh` = `{bin, objects: {name: {verts, tris, pos, uv, n, i, layers?}}}`, and each part's `mesh` has the
same shape.
- `pos`/`uv`/`n`/`i` are byte offsets into the .bin:
  - positions: little-endian float32 xyz
  - uvs: float32 uv, OBJ convention (v up: row = (1 - v) × height)
  - normals: float32 xyz, the OBJ's own: flat per face, hard edges kept
  - indices: uint16 triangles
  - every block is 4-byte aligned
- Polygons are fanned into triangles, and vertices are shared per object by (position, uv, normal).
- Size: the bodies' meshes are 0.41 MB brotli as binary against 0.43 MB as JSON, about the same. Binary is chosen
  because it needs no number parsing (TeaVM has no fast JSON).
- **`layers`** (decals): the object's triangles are stored layer by layer, and `layers` = triangles per layer. Draw
  layer k with polygon offset (-k, -k).

**Frame:** blocks, **+x = the car's left**, +y up, +z forward. The origin is **the rear axle's centre at hub height**:
IV puts it at the rear differential, and the front-most rear axle on multi-axle trucks. The ground is at y = −wheel
radius at rest. A test pins the handedness:
the driver's seat and the steering wheel are at x > 0 on these left-hand-drive cars, and the steering wheels are at z > 0.

**Assembly** (`cars_pack.scene` does it; the client must match):
- Body objects get their ops, after their `after` (IV applyAfter) parent's ops.
- A part in a slot: parent object's matrix (slot `after`) · slot ops · translate(`pos`) · rotY · rotX · rotZ (`rot`,
  degrees; the launch set only uses single-axis rotations) · scale(`scale`) · the part's `movement` ops · the part
  object's ops.
- **`mirrored` never flips geometry** (wiki Part-Slots: it only sets `part_ismirrored`). The right-side wheels are
  turned by `rot [0, 180, 0]`. One pack quirk: on the crocodile, two right-side wheels have no rot, so their hub
  faces inward exactly as in IV.
- `part_ismirrored` = (x < 0 or `mirrored`) xor `inverse_mirroring`. With `part_isonfront` and `part_isspare` it is
  computed per slot.
- `texture: "paint"` = the part is drawn with the car's paint texture (IV `useVehicleTexture`: the pickup's bed).
- Rendering:
  - Back faces are culled. IV does it: the packs model glass seen from inside as separate faces wound the other way.
  - Solid objects use alpha cut-out (alpha < 0.1 discarded), no blending.
  - `translucent` objects (mud and frost overlays, faded in by `blend`) use a blended pass.
  - `glass` = the packs' own textured glass, named "wlndow" so that IV doesn't replace it with its own glass. It is
    opaque solid texture, drawn in the solid pass.
  - `window` = IV's auto-mapped glass (none in the launch set).

### `car.json`
- `id`, `name`, `display` (private), `description`, `credit`, `source`, `format`, `units`, `mesh`.
- `variants`: `[{sub, paint, rgb, textures, bytes}]`.
- `physics`: IV's `motorized` figures and `health`. These are reference inputs; the tuning is ours (worker A's
  config). The engine figures (gear ratios, rpm, automatic or manual) are references too.
- `objects`: `[{name, kind: solid|glass|window|light|translucent, mesh, after?, blend?, ops?}]`.
- `lights`: `[{object, color, emissive, covered, isElectric, after?, brightness: ops, components}]`. Brightness
  follows the wiki: it starts at 0, `move` y adds, x multiplies, z sets, `show` gates, `rot` sets the colour.
- `slots`: `{slot, type, pos, rot?, scale?, mirrored?, inverse_mirroring?, steers?, driver?, after?, spare?, min?, max?,
  part?, ops?}`.
- `parts`: `{key: {ref, type, name, mesh, texture, objects, lights, movement?, ground?, engine?, seat?, sounds,
  modifiers?, folded?}}`.
- `wheels`: `[{slot, pos, part, steers, side, mirrored, radius, width, axle (0 = front-most), dual?: inner|outer}]`.
  The truck's 8 rear wheels are two dual pairs per axle.
- `seats`: driver first.
- `collisions`: `[{boxes, interior?, types?, after?, ops?}]`.
- `sounds`: `[{owner, sounds, active, volume, pitch, looping, ...}]`.
- **`initial`**: the variables set to 1 when IV places a car (deduplicated). For doors and the hood, **1 = open**: a
  door's op is `rot door_l axis [0, -60, 0]`, so at 1 the door is turned 60°. A freshly spawned IV car has its doors
  open. Our client keeps doors at 0 (closed) while driving and animates them when someone gets in or out. The previews
  show the rest pose: every variable at 0.
- **`modifiers`**: IV's variableModifiers, in order. The client evaluates them every tick: start from the variable's
  current value (`set` replaces, `add` adds), then the ops (`move`: axis x multiplies by xV, y adds yV, z sets zV,
  x+y gives C·(xV)^y, y+z gives C+(yV)^z; `rot`: C ×= x·sin(V+X) + y·cos(V+Y) + z·tan(V+Z), `inverted` uses the
  inverse functions; a false `show` skips the modifier for that tick), then clamp to `min`/`max`. These modifiers
  compute body roll and pitch, mud/frost build-up, `hasOpenTop`, the odometer and the engines' `engine_revpitch`.
- `folded`: every variable fixed at build time, with its value.

### Animation ops (IV semantics, wiki Pack-Making-JSON-Animations)
Each op is `{"op": rot|move|scale|show|stop|go, "var" | "const", inv?, abs?, center?, axis, offset?, min?, max?,
cycle?, piston?, inverted?, dur?, fdelay?, rdelay?, ease_f?, ease_r?, skip_f?, skip_r?, snd_fs/fe/rs/re?}`. Ops apply
in order, composing like a matrix stack (the first op is the outermost).
- `rot`/`move`: amount = value × |axis| + offset, clamped to min/max unless both are 0. `rot` turns around `center`
  by the right-hand rule; `move` goes along the axis.
- `scale`: per axis, axis × value + offset (an axis of 0 = scale 1), around `center`.
- `show`: visible when min ≤ value ≤ max (`blend` objects fade between them). `stop`: when active, skip the following
  ops until an active `go`.

**Run-time variables** (the client or server provides them; `cars_pack.RUNTIME`):
- driving: speed, velocity, rudder, throttle, brake, p_brake, horn, headlight, turn signals, body_roll, body_pitch,
  acceleration, lateral_acceleration, slip_degrees, turn_indicator, vertical_speed, terrain_distance
- weather and ground: rain_strength, snowfall_strength, (terrain_|ground_)blockmaterial_*
- engines: engines_running, engine_* (running, powered, rpm and percents, gear and shift, h-pattern, reversed, sin/cos,
  starter, magneto, rotation, driveshaft, clutch shifts, backfire and revlimit, badshift, temp, temp_ambient), with
  `engine_piston` (`piston: [X, Y, offset, crank|cam]`: 1 while the crank is in sector X of Y)
- wheels: ground_rotation(_normalized), ground_onground
- per slot: part_ismirrored, part_isonfront, part_isspare, seat_occupied
- doors: door_X(_N)
- other: damage_totaled, electric_power, fuel(_percent), random, tick, `cycle` (`[off, on, offset]` ticks), and the
  car's own modifier variables
- A part's `parent_X` is the vehicle's X.

**Folded to `const`:**
- `part_present_N`, from what we install
- `config_innerwindows` = 1: the packs' inner glass is on
- everything else = 0: other config switches, cursor and interaction outlines, sirens, the packs' custom switches

### Near-coplanar faces and decals
`cars_pack.coplanar_pairs` finds same-facing faces that overlap with a gap under 0.01 blocks. It works per triangle
and compares the texture colours where the faces overlap. Opposite-facing pairs never fight because of culling.

**Results on the launch set:**
- 5–18 object pairs per car would fight.
- Typical gaps:
  - 0: the packs' boxy models, where several boxes' sides share a plane
  - 1/640 block = 0.00156: the authors' standard offset for lamp lenses and trim over the body
  - 0.0007–0.0015: tyre treads over tyres, seat layers
- 30 blocks away, a 24-bit depth buffer (near plane 0.05) resolves about 0.0011, so a gap under 0.002 fights at play
  range.

**Classification:**
- `same_look`: the same colour where they overlap. A fight can't show. No action.
- `decal`: different look, gap < 0.002. Its top triangles get a layer.
- `near`: gap ≥ 0.002. It holds.

**On top:** the face further out along the normal. At gap 0 (equal planes), the smaller triangle (a detail on a
panel). Layer = 1 + the layer of what it sits on (at most 3). Examples:
- the sports wheel's rim: 148 triangles of rim spokes on the rim disc
- the truck's rims over the axle ends (gap 0)
- lamp lenses over the body (1/640)

**Why polygon offset in the client, not a build-time push:** a push changes the authors' geometry. A push big enough
for 100 blocks (about 0.012) would visibly float the lenses close up, and it would break seams where a decal meets a
panel edge. Polygon offset is slope-scaled and costs nothing.

**What the client must do:**
- Draw every object's triangles by layer ranges, with `glPolygonOffset(-k, -k)` for layer k (depth test LEQUAL, depth
  written).
- A per-triangle layer range is enough for every pair found: every decal pair has its top triangles in a higher layer
  than what they sit on (a test checks this per car). Overlaps that cross objects get the same treatment because
  layers are per triangle.

The close-up sheet's left image emulates a GPU (float32 depth per triangle, 24-bit steps for 32 blocks, LESS):
- it shows ties resolved by draw order;
- it does not reproduce a real GPU's pixel-by-pixel flicker, so the left and right images mostly look alike.

The real check is the client's GPU screenshots in wave 2.

Some overlaps are only inside the body (an exhaust pipe end inside the bumper, an engine block inside the bay). The
close-up sheet says so instead of showing them.

### Private geometry for the server (`smp/private/cars-geometry.json`)
The fields were agreed with worker A (physics, CarSpec). `{"format": 1, "cars": {<id>: {...}}}`:
- `name`, `display` (private), `frame`
- `mass` (kg, IV emptyMass), `fuel_capacity` (IV mB), `health`, `drive` (null: the packs don't say), `axle_ratio`,
  `braking_factor`, `drag`, `max_steering_angle`
- `engine`: IV engine figures (maxRPM, gearRatios, isAutomatic, fuelConsumption...); tuning starting points only
- `bbox {min, max}`: rest pose, body plus parts
- `centre_offset`: model origin → bbox centre
- `wheels`: `[{slot, pos (hub centre), radius (= IV ground height × scale / 2), width, steers, steer_ratio (wheel angle
  per unit of rudder, from the slot's rudder op; −1 = rear steer the other way), side, axle, dual?}]`. A dual pair
  becomes one physics wheel with tyres = 2 (A).
- `seats`: `[{slot, pos, driver, eye, dismountPos?, seat_part?}]`, driver first.
  - `eye` = pos + (0, 0.87, 0). Minecraft's player has eyes at 1.62 of 1.8 with 0.75-long legs, and IV seats the
    rider on the slot point. The wiki gives no number; the driver's-eye pictures check it.
- `collisions`: `[{boxes: [{pos, width, height, min, max}], interior?, moves_with?, animated?}]`. A doesn't use
  interior or moving boxes for the body shape.
- The packs give no suspension figures (travel and stiffness are A's tuning).

### Sounds (roles per car; `cars_pack.sound_roles`, a test requires every role)

| car | engine loops | starter | horn | door | skid | crash |
|---|---|---|---|---|---|---|
| quad | 5 | 2 | 1 | 2 | 2 | 29 |
| prospector | 12 | 2 | 1 | 7 | 2 | 33 |
| crocodile | 12 | 2 | 1 | 10 | 2 | 33 |
| cagouille | 20 | 3 | 1 | 10 | 2 | 33 |
| diplomat | 18 | 4 | 1 | 14 | 2 | 33 |
| diplomat_estate | 18 | 4 | 1 | 14 | 2 | 33 |
| hippo | 12 | 2 | 1 | 7 | 2 | 29 |
| thunderclap | 11 | 1 | 1 | 5 | 2 | 37 |
| vandal | 16 | 2 | 1 | 20 | 2 | 37 |
| highwayman | 14 | 2 | 1 | 11 | 2 | 37 |
| longhauler | 6 | 2 | 1 | 5 | 2 | 33 |

- Engine loops are rpm bands (with `pitch`/`volume` ops on engine_rpm and the modifier `engine_revpitch`), plus
  inside variants.
- None of the cars has a hole.
- Missing from the packs (IV core `mts:*` sounds, not ours): the truck's air brake and reversing beeper. There is
  also a placeholder sound and a typo'd wind sound on the quad.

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

## Survival
Everything below is a proposal for the owner unless marked *owner*. It follows the guns' survival style
(docs/GUNS-SURVIVAL-REVIEW.md): a craftable workshop block, parts first, tiers tied to progression, upkeep that matters
but never blocks play, nothing dupeable, and a light discovery path.

**Owner's answers (2026-12-21):** detailed IV look; *simple* fuel; tyre wear + repairs (no battery); top speed near
elytra cruise; roads are faster; **anyone can drive any car** (no keys: car theft is part of the fun); ramming a player
does damage that scales with speed (a fast hit can kill) plus knockback; cars never break blocks; extras: passengers,
horn + working headlights, a car radio on a hand-radio channel, paint colours; **survival only** (not the deathmatch,
KitPvP or the museum).

### The Car Workshop (the "Gunsmith's Bench" of cars)
- Its own block, built exactly like the bench (`GunBench`): an original look on an item display around a base block
  that no other feature uses (e.g. polished tuff), placed and broken like a block, drops itself, immune to explosions,
  pistons, fire and endermen, refused by the Crafter/stonecutter (`SpecialItems`), recipe in the recipe book from join.
- **Recipe:** `I P I / I C I / S S S`: 4 iron, 1 piston, 1 crafting table, 3 smooth stone. About 5 iron and a redstone:
  a first step anyone can take on day 1-2, so the car itself is the goal, not the workshop.
- Right-click opens the workshop menu (same pattern as the bench menu: rows by tier, every click cancelled, a recipe
  shows what's missing with the counts you have): **parts**, **cars** (assemble), **tyres**, **repair**, **paint**.

### Parts and tiers (first car day 2-4, like the gun tiers)
A car is assembled at the workshop from 5 kinds of parts, shared per tier so a tier has one price (the quad is cheaper).

| Part | Tier 1 (overworld) | Tier 2 (+ Nether) | Tier 3 (+ diamonds/netherite) |
|---|---|---|---|
| Chassis | 8 iron + 1 iron block | t1 + 4 gold | t1 + 2 diamonds |
| Engine | 1 blast furnace, 1 piston, 4 iron, 4 redstone | t1 + 2 blaze rods + 4 quartz | t2 + 1 netherite ingot |
| Wheels (×4, tyres fitted) | per wheel: 2 iron + 1 tyre | same | same |
| Body | 6 iron + 4 glass panes | t1 + 2 gold | t1 + 1 diamond |
| Seats | per seat: 1 leather + 1 wool | same | same |
| **Raw total (2-seater)** | **≈ 35 iron, 4 redstone, 16 dried-kelp blocks + 4 leather (tyres), 2 leather, 2 wool** | + 6 gold, 2 blaze rods, 4 quartz | + 3 diamonds, 1 netherite ingot |
| Realistic first car | **day 2-4** (one iron-mining trip) | day 3-5 | day 5-8 |

A **tyre** is 4 dried kelp blocks + 1 leather (rubber from kelp, like the TV's plastic). The workshop's car list shows
every car with "what's missing" (the bench pattern: each part, have/need counts); cars aren't crafting-table recipes, so
the recipe book carries the workshop, the tyre and the repair kit only.

### The launch cars (B's set of 11; ids and seats from `client/cars.json` and the models)
Every car does everything (drives, passengers, paint, radio); they differ in character. **Obvious first car:** the
classic sedan `cagouille` (5 seats: the whole group rides; the quad if iron is short). **Obvious dream cars:** the
sports car `vandal` and the muscle car `thunderclap`. Seat counts are the models' own (B's survey); seats are priced
per seat, so bigger cars cost a little more leather and wool.

| Car (id, `client/cars.json`) | Kind | Tier | Price vs tier | Seats | Road / grass top speed (b/s) | Climb | Health | Ram × | Character |
|---|---|---|---|---|---|---|---|---|---|
| `quad` | quad (ATV) | 1 | chassis + body at half price | 1 | 18 / 17 | best | 30 | 0.7 | cheapest first vehicle, nearly as fast off-road as on |
| `cagouille` | classic sedan | 1 | t1 | 5 | 22 / 16 | normal | 40 | 1.0 | **the first car**: the whole group fits, fine on roads |
| `crocodile` | jeep | 1 | t1 + 2 iron | 2 | 20 / 18 | good | 45 | 1.0 | the off-road starter |
| `prospector` | off-road pickup | 2 | t2 | 2 | 25 / 22 | best | 65 | 1.2 | goes anywhere fast |
| `diplomat` | sedan | 2 | t2 | 5 | 27 / 19 | normal | 60 | 1.0 | quick road car for a group |
| `diplomat_estate` | station wagon | 2 | t2 | 6 | 25 / 18 | normal | 60 | 1.0 | the most seats on a road car |
| `hippo` | van | 2 | t2 | 6 | 23 / 18 | normal | 70 | 1.2 | the party bus |
| `highwayman` | convertible | 2 | t2 | 2 | 27 / 18 | normal | 50 | 1.0 | open top: its occupants can be hit (and shot) |
| `thunderclap` | muscle car | 3 | t3 | 2 | 30 / 17 | poor | 80 | 1.1 | fastest off the line (0→top 3.0 s) |
| `vandal` | sports car | 3 | t3 | 4 | 30 / 16 | poor | 75 | 0.9 | fastest through corners (best grip) |
| `longhauler` | heavy truck | 3 | t3 + 1 iron block | 2 | 22 / 19 | good | 120 | 1.5 | slow to speed up, toughest, rams hardest |

Climb: best = takes 1-block steps and 45° slopes at speed; good = 1-block steps; normal = slabs/stairs and 30° slopes;
poor = slabs/stairs only. Grass/dirt are "off-road"; sand, gravel, snow ×0.85 of that; road blocks (below) give the road speed.

### Numbers the physics must hit (one source; worker A pins them in tests)
| What | Target |
|---|---|
| Top speed | per car (table above); road = road blocks, otherwise the grass figure |
| Road blocks | concrete, smooth stone (+slabs), stone bricks (+slabs), polished andesite/diorite/granite/blackstone/deepslate/tuff, dirt path, deepslate tiles, bricks, mud bricks |
| 0 → top speed | tier 1 ~6 s, tier 2 ~4.5 s, tier 3 ~3.5 s (`thunderclap` 3.0 s, `longhauler` 7 s) |
| Fuel | 1 unit = 1 coal/charcoal ≈ 600 blocks; coal block 9 units; blaze rod 2; idle 1 unit / 5 min; up to 1.5× use under hard acceleration |
| Tank | tier 1: 16 units, tier 2: 24, tier 3: 32 |
| Tyres | a set lasts ~25 km; wheelspin/skids/drifts 4×; sand/gravel 1.5×; road 0.8×; full grip to 60 % wear, then linear to 60 % grip at 100 %; 100 % = flat: that wheel drags, car capped at 8 b/s |
| Health | per car (table); < 50 %: smoke + rattle; < 25 %: top speed −20 % |
| Disabled engine | wrecked (0 health), empty tank, engine under water |
| Crash damage | from the worst impact per tick as delta-v (b/s): `(Δv − 8)² × 0.15` health when Δv > 8 |
| Occupants in a crash | nothing below Δv 15; above: `(Δv − 15) × 0.5` damage, never below 1 heart (a crash can't kill) |
| Ramming | `max(0, v − 5)² × 0.05 × ram multiplier` (v = speed relative to the target), knockback ∝ speed |
| Pushing by hand | walking pace (≈ 1.5 b/s) on flat ground; a parked car holds on slopes (never rolls on its own) |
| Water | shallow (wheels wet): top speed ×0.5; engine under water: stalls, the car sinks at 0.5 b/s |
| Top speed cap | 30 b/s on roads (§ World loading), and the chunk-ahead governor below |

### Fuel (*owner: simple*)
- **Coal or charcoal straight into the tank:** right-click the car with it (or the fuel slot in the car's menu), like
  feeding a furnace. Coal block = 9 units, blaze rod = 2 (a "premium" fuel for Nether players, no other effect).
  Nobody can take fuel out (no fuel dupes, no siphoning). Anyone can refuel any car (a gift).
- Empty tank: the engine coughs and stops; the car can be pushed at walking pace.
- Coal is common and charcoal renewable: fuel is a light upkeep. The real upkeep is tyres.

### Tyres (*owner: tyre wear*)
- Wear per wheel, numbers above. Never stranded: a flat tyre just caps the car at 8 b/s, with sparks and a warning.
- **Replace** at the workshop (Tyres tab, the car within 6 blocks; the old tyres are gone) or **at the roadside**:
  right-click a wheel with a tyre replaces that wheel's tyre. The driving HUD shows 4 tyre dots (green/yellow/red).

### Damage and repair (*owner: repairs*)
- Crashes (formula above), hits from players and mobs (weapons, guns, explosions) like any entity, fire and lava over
  time. At 0 health the car is **wrecked**: it smokes, won't start, keeps everything, can still be pushed.
- **Repair kit:** crafted at the workshop (3 iron + 1 redstone); right-click the car: +50 % health over 3 s (an
  interruptible animation like a reload; the kit is used up only when it completes; one repair per car at a time).
  At the workshop: full repair for the tier's price (t1: 4 iron; t2: + 2 quartz; t3: + 1 diamond, as the guns' repair).

### No car is ever lost
- **Water:** shallow water slows it; deep water stalls the engine and the car sinks slowly. Always recoverable: push or
  drive it out once the engine is above water, or the owner picks it up.
- **Lava:** damage over time until wrecked; the car stays (it doesn't burn away). The owner can pick it up; the item
  goes straight into their inventory, never dropped into the lava.
- **The void:** a car falling below the world is taken out and returned to its owner, wrecked, with its fuel and
  paint: into their mailbox if they have one (smp-polish `Mailboxes`, with a letter "your car fell out of the world"),
  otherwise into their inventory at their next login (dropped at their feet if full). Days of work are never deleted.
- **Portals:** cars don't use portals. A car driving into a portal block stops at its edge, pushed back one block, and
  the driver reads "cars can't go through portals: pick it up and carry it". Cars reach the Nether/End as items.

### Anyone can drive (*owner*): what protects a parked car
- No keys, no locks. Any player can drive any car away: theft is part of the fun.
- **Only the owner (the builder) can pick the car up** (sneak + right-click with an empty hand, from outside), only
  from where it stands: no remote recall. A thief can drive it anywhere, but never pocket or hide it.
- **The owner can always find it:** a marker on their minimap and world map, and a one-line chat note when someone
  else starts driving it ("⚠ <name> is driving your car") with where it was left once they get out. No Discord.
- A car parked in someone's base or blocking a door is fine: anyone can drive it away.
- **Limit:** 3 placed cars per owner (config); placing a 4th is refused ("you have 3 cars out: pick one up first").
- Cars can't be placed inside spawn protection (driving through it is fine).

### Ramming, PvP and passengers (*owner: damage by speed + knockback*)
- Ramming damage is the formula above; armour and Protection reduce it like any hit (Projectile Protection doesn't).
  Death message: "X was run over by Y"; kill credit and combat tag go to the driver, as a melee hit would.
- **It obeys the PvP rules guns obey:** no damage to players inside spawn protection (the guns' "no shooting in spawn
  protection" check), nothing on players in creative/spectator, and it never hurts the car's own occupants.
- **Players inside another car:** that car takes the hit, not them (except in the open-top `highwayman`).
- **Pets and villagers:** a car hurts them only above 12 b/s and then exactly like a player's sword hit (no more), so
  griefing a friend's villagers with a car is no easier than with a sword. Hostile mobs: the formula, from 5 b/s.
- **Cars never break or change blocks:** no trampling farmland, no breaking crops, glass or leaves; they collide.
- **Passengers:** right-click a free seat; sneak to get out; the driver's seat fills first. Passengers can't steer. If
  the driver leaves, the car brakes to a stop. **No mob passengers:** mobs can't ride, can't be led into a seat; cars
  push mobs (collision) but never carry them.

### Driving controls (all free keys; checked against our bindings: B U Y J R I G Z, V voice, vanilla L/P)
| Action | Keyboard | Touch | Controller |
|---|---|---|---|
| Throttle / brake + reverse | W / S | right-side pedals | RT / LT |
| Steer | A / D | the movement stick | left stick |
| Handbrake | Space | button | A |
| Get out | Shift (vanilla dismount) | the existing sneak button | B |
| Horn | H (1 s cooldown) | button | L3 |
| Headlights | K | button | D-pad up |
| Car menu (fuel, radio dial, seats) | R (guns are off in a car) | button | X |
| Camera | F5 (vanilla) | the existing camera button | right stick click |

### Extras (*owner*)
- **Horn** and **headlights** (real light ahead through `DynamicLights`, the model's light texture on, no fuel cost).
- **Car radio:** a dial in the car menu tunes a hand-radio channel (1-99, `Radios`); everyone inside hears it as if
  carrying a radio. Talking needs a hand radio in hand (no new transmit path).
- **Paint:** at the workshop (Paint tab): the car + one dye (one per paint, even from a stack) picks the model's colour
  variant nearest to the dye (colour distance in Lab). If no variant is close (ΔE > 40) the workshop says "this model
  doesn't come in that colour" and keeps the dye; painting the colour it already has is refused (no dye used).
  Every colour variant the models have ships (textures load on demand).

### Picking up, parking, persistence
- A car item keeps everything in its components: car id + generation (below), model, paint, fuel, tyre wear per wheel,
  health, owner. Placing it (right-click the ground, room checked) spawns the car with those values.
- Cars never despawn; they stay parked through chunk unloads and restarts (entity data).
- **Driver disconnects or dies:** the car brakes to a stop and stays; passengers are let out safely. A car in a chunk
  that unloads while moving is stopped first. Dying in a car never drops the car.

### No dupes (the guns', mailbox's and /vault's patterns; each rule gets a test later)
- **A car registry** (`cars.yml`, written right after every change like the mailbox file): car id → owner, state
  (`item` or `placed`), **generation** (bumped on every place and pickup). Items and entities carry id + generation.
- **Place:** the registry flips to `placed`/gen+1 and is written, the entity spawns, the item is removed, all in one
  tick. **Pickup:** passengers are let out first (refused while someone else drives: "someone is driving it"); the
  registry flips to `item`/gen+1 and is written, the entity is removed, the item given (full inventory: dropped at the
  car, never lost). The registry is the authority after a crash: on chunk load an entity whose generation isn't the
  registry's is removed (logged); placing an item whose generation isn't current is refused and the item turns into
  "car wreckage" (no value). A crash between the two steps therefore leaves exactly one valid copy (the newer one).
- **Restored chunks (backup) or `/kill`:** an old entity from a backup has an old generation and is removed; a car whose
  entity vanished (an op's `/kill`) stays `placed` in the registry and `/smppolish cars restore <id>` gives the owner
  its item back (current generation).
- **Exactly once under packet spam:** fuel, tyres, repair kits and dye are taken in the same tick the effect applies,
  one interaction per player per 250 ms; a repair kit only on completion.
- **Containers:** car items are single, unstackable items: chests, shulkers, bundles, ender chests, item frames and
  allays hold them like any item (the registry doesn't care where an `item` is). Dispensers/droppers never place a
  car (they drop the item). Creative middle-click copies share id + generation: whichever is placed first is valid and
  the other becomes wreckage when placed.
- Car items and parts are refused by the Crafter, stonecutter, anvil, grindstone, enchanting table and crafting
  recipes other than ours (`SpecialItems` + the gun guards); the workshop menu cancels every click into it and takes a
  cost only when the result is given, in the same tick. Graves and /vault keep car items whole.

### Discovery for lazy friends (DECISIONS § Season QoL; never in their face, each hint once, one line)
- Recipe book: the Car Workshop from join; the tyre and repair kit once the workshop is crafted. The workshop's car
  list shows what's missing for every car.
- Item lore on every part ("goes into a car at the Car Workshop") and on the car item ("right-click the ground to park
  it · anyone can drive it · only you can pick it up").
- One-time hints: first iron block or blast furnace → "cars are built at a Car Workshop: it's in your recipe book";
  workshop crafted → "place it and right-click it"; first car nearby → "right-click a car to get in"; first drive →
  "W/S drive · A/D steer · Space handbrake · H horn · K lights · R car menu · Shift gets out"; low fuel → "feed it
  coal or charcoal: right-click the car with it"; first worn tyre → "swap tyres at the workshop or right-click the
  wheel with a tyre"; first wreck → "a repair kit from the workshop gets it going"; a non-owner trying to pick a car
  up → "only <owner> can pick this car up; you can drive it".
- The driving HUD: speed, fuel bar, tyre dots, health (information, not a hint).
- `/help cars` (≤ 9 lines, fits closed chat) and a line in `/help features`.

### Survival only (*owner*)
- Only in the season worlds (`qol.worlds`); the deathmatch, KitPvP and the museum never register the recipes or let a
  car be placed.
- **Names (owner ruling):** players see the pack's real car names in game; those come only from the private config
  (gitignored, like `smp/private/polish.yml`) as a display-name override per car id. Tracked files (docs, config,
  tests, help text) use the ids above (`client/cars.json`) and their kinds, which are also the fallback when no override is set.

## World loading and top speed (measured 2026-12-21)
A car must never outrun the terrain. Two things can fall behind: the server **making** new terrain (world generation)
and the client **receiving and drawing** it.

**Server generation** (`tools/chunkgen_bench.py`, a standalone Paper with the season's world settings: normal terrain,
structures, view distance 10, our paper-*.yml; Chunky generates a 336-block-wide strip on a fresh world; run it through
`heavy.sh`). A car needs a new row of 21 chunks every 16 blocks: 26 / 33 / 39 / 46 chunks/s at 20 / 25 / 30 / 35 b/s
in a straight line, ×1.41 diagonally (37 / 46 / 56 / 65).

| Host | Fresh chunks/s (Chunky) | Machine load at the time |
|---|---|---|
| This PC (8-core desktop CPU), whole machine | **334** | 15 (shared) |
| Stand-in for the homelab: 4 cores, one fast core's worth of CPU time (`--cores 0-3 --quota 100%`) | **68** | 8-10 |
| Pessimistic stand-in: half that (`--quota 50%`) | **24** | 9-10 |

The homelab's low-power 4-core CPU is roughly 5× slower per core than this PC and ~8-9× slower in total (public
single/multi-core benchmark ratios), which is about the first stand-in; the second stands for a busy server (other
players exploring, ticking farms). So on the homelab **one** car exploring fresh land at 30 b/s in a straight line
(39/s) fits, diagonally (56/s) it barely does, and two explorers at once or a busy server don't. Elytra players already
push the same limit today.

**Client side** (`client/test/carspeed.py`: the real stack with the season's world settings and a real browser player
on the new engine build, software rendering; the server moves the player 20× a second at 20/25/30/35 b/s in a straight
line, 20 blocks above the land and looking 45° down, over terrain Chunky made beforehand and over never-generated
terrain; a screenshot a second). Run through `heavy.sh`; the machine was shared (load 19-28 during the runs).

| Terrain | Speeds | Frames with ground missing inside the view | Server tick (ms, 5 s avg / max) | "Can't keep up" |
|---|---|---|---|---|
| pre-generated | 20, 25, 30, 35 b/s | **none** (53 frames) | 6.3-9.0 / up to 66 | 0 |
| fresh | 20, 25, 30, 35 b/s | **none** (67 frames) | 2.5-7.5 / up to 31 | 0 |

The test client draws ~5 chunks (~80 blocks) and the server sends 10, so the server had ~5 chunks of slack ahead of
what's drawn: a lag shorter than ~2.3 s at 35 b/s can't show. The script's colour reading is only indicative (oceans
and dark biomes fool it); the frames were checked by eye and with a per-frame check of the near ground. So on this PC
neither the server nor the browser falls behind a car at 35 b/s. On the homelab the generation numbers above are the
limit, not the client: pre-generated land costs it only disk reads.

**Recommendation**
1. **Top speed 30 b/s on roads** (owner: "near elytra cruise"; elytra glide is ~30-35 b/s), 16-22 b/s off-road as
   per the car table. Roads are built by players, so the fastest driving is where terrain already exists.
2. **A chunk-ahead governor, decided by the server only:** the server checks the chunks up to 48 blocks ahead of a
   moving car along its heading; if one isn't fully generated and loaded, it sends the car a **`topSpeedScale`**
   modifier (like fuel or tyre state) that lowers the cap towards 12 b/s, and raises it back once they are. The
   physics on both sides reads only that modifier, never its own view of loaded chunks, so client and server stay
   deterministic. It's a smooth cap (eased over ~1 s, like running out of power), never a brake: the car stops
   accelerating rather than slowing hard. The first time, a one-line hint: "new land ahead: the world is still being
   made, cars slow down here". On land that exists it never triggers.
3. **Pre-generate a driving area** (an owner question below) with Chunky before the season (Chunky is already on the server): a radius of
   **3,000 blocks** around spawn = ~141,000 chunks ≈ 0.8-1 GB of region files (~6 KB per chunk) and, at the stand-in's
   ~65 chunks/s, **~35-40 minutes** on the homelab with nobody online (Chunky pauses for players anyway). Inside it,
   cars (and elytras) only ever load terrain from disk. It needs no code; an ops step (`./ops.sh` task) before launch.
4. **Road speed bonus:** the road figures in the car table (+20-80 % over grass, the larger for road cars) are the
   reason to build roads; dirt paths count as road, so a shovel makes a cheap one.

## Questions for the owner (survival)
1. **Trunk storage:** should cars have a small trunk (9 slots, dupe-safe like the mailbox's parcel), or is that too
   much (a thief could empty it)?
2. **3 cars per owner:** OK, or more/fewer?
3. **Owner-only pickup** (so a thief can drive but not pocket it) and the "X is driving your car" ping: OK?
4. **Car radio:** listen only (talk with a hand radio, as proposed), or should push-to-talk inside a car transmit too?
5. **Pre-generating 3,000 blocks around spawn** before the season (~35-40 min on the homelab with nobody online,
   ~1 GB): recommended (cars and elytras then never wait for new land inside it; the governor covers the rest). OK?
6. **Shooting from cars:** guns are off for the driver. May passengers shoot (drive-bys)? Options: nobody shoots from
   cars (simplest) / **passengers can shoot, the driver can't** (recommended if it's cheap for the guns code: fun, and
   fits "theft is part of the fun") / only from the open-top `highwayman`.
