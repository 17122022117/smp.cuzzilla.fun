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
- **Pair push-out split by ground hold**: the pair's positional correction (positions only, 50 % of the overlap per step) is split by each car's
  resistance along the normal: along the ground a parked, empty, still car (below 0.5 m/s, fading out by 1 m/s) counts
  10x its mass (its handbrake holds it to the ground); vertically, mass alone. The quad flat out against the parked
  truck now moves it 0.15 blocks in 10 s (tyre creep; was 1.47). A touching-start steady push (sedan-sedan,
  quad-sedan at 50 %, truck-quad, both pedals) has no sign change in the pusher's acceleration after 0.5 s outside a
  gear change and no jump above maxAccel per tick. OPEN: the quad flat out against a tail above its centre of mass
  rocks in a wheelie (the push ~0.66 up takes ~3.9 kN off a ~1.5 kN front axle): real load transfer, printed by the
  pin, not asserted, until the pair has a tyre-on-face contact.
- **Tyres in car-vs-car**: besides the hull (down to the axles) and the cabin, each tyre is a true cylinder across its
  car (flat sides at the tyre's width). Gap and normal by separating axes: the box's three faces (the cylinder's reach
  along each), the axle (the box's reach over the width), each box edge across the axle (a corner on a side) and the
  radial line to the box's point nearest the axle (a face or edge on the tread, e.g. a tall bumper above the hub
  presses the wheel down and back); the largest separation is the gap, so it never jumps as a box crosses a side. A
  tyre point inside its own hull (the upper half in the arch) is the hull's contact. FIXED (T-bone lock, netcode
  report): the tyre used to be a capsule (distance to the axle segment), whose round end bulged a radius (0.33) past
  the tyre's side, so a nose leaning on a door caught the rear tyre's tread at hub height and held a full-throttle car
  to a 0.25 m/s creep. Pin (`aCarDrivesOutFromANoseLeaningOnItsDoor`, both on full throttle from standstill, nose 0.1
  off the door between the axles, square and 30° either way): diplomat/diplomat 2.3-3.35 s, quad on the truck's door
  2.4-3.45 s, truck on the sedan's door 1.8 s and 5.15 s, and at +30° the truck bulldozes the sedan sideways (55 blocks
  in 8 s, its tyres saturated sideways: honest, not held). OPEN (wave 3): the quad's nose now fits under the parked
  truck's floor between its rear wheels (the capsule ends used to meet the truck's tyres), so it pushes with its rack
  high on the cargo box and wheelies against 10 t it can't move: stick-slip (81 sign changes at 100 %; jump and energy
  bars hold; the truck moves 0.08 blocks in 10 s). The push pin also asserts that the contact never adds energy (0 J in every case). OPEN (wave-3 tuning): quad vs
  parked sedan at 100 % has one tick in gear 1 where the clutch lets go under a steady load (2 sign changes, the
  contact adds 0 J); the clutch's lock rule under steady load is the item. The case stays printed with its reason.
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
- **Real hull from bbox_body**: CarGeometry takes the hull's extent, roof and floor from the pack's `bbox_body`
  (what is drawn at rest, without the road wheels); the floor is the ground clearance (min 0.1). At rest, real
  geometry, clearance / roof (blocks): quad 0.31 / 1.29, cagouille 0.25 / 1.94 (roof was 2.19), crocodile 0.31 / 2.25
  (clearance was 0.56 from the collision boxes), prospector 0.30 / 2.13, diplomat 0.10 / 1.85 (was 0.25 / 2.07; its
  floor is ~0.05 above the ground, so it is clamped to the 0.1 minimum until the pack worker confirms what hangs that
  low on the diplomat and estate; a thin mudflap or exhaust shouldn't define the hull's floor), diplomat_estate 0.10 / 1.85, hippo 0.32 / 2.41, highwayman 0.23 / 1.74,
  thunderclap 0.26 / 1.98 (roof was 2.23), vandal 0.15 / 1.65, longhauler 0.30 / 2.79. Under a 2-block gap: the
  cagouille, diplomat and thunderclap now fit (they didn't); quad, estate, highwayman and vandal fit as before;
  crocodile, prospector, hippo and longhauler don't.
- **Park hold from the braked axle's grip**: a parked (empty, still) car's parking brake locks its handbrake wheels
  at full handbrakeNm, so it holds a push or a slope up to those tyres' grip (the static-friction solve), then slides
  on them; the old flat parkResist (0.1 of the weight) is gone. Per car (generic specs): hold of the locked axle, as
  kN and share of the car's weight, and the pedal from which an equal car shoves it 3 blocks in 10 s:
  quad 3.2 kN (0.53) 33 %, cagouille 8.1 (0.50) 39 %, crocodile 13.5 (0.63) 49 %, prospector 16.3 (0.54) 18 %,
  diplomat 12.8 (0.55) 21 %, diplomat_estate 14.3 (0.58) 22 %, hippo 16.1 (0.50) 25 %, highwayman 12.9 (0.58) 24 %,
  thunderclap 20.0 (0.78) 14 %, vandal 15.4 (0.72) 18 %, longhauler 44.9 (0.54) 43 %. The threshold follows each
  pusher's first-gear torque more than the hold. Pins: no equal car shoves its twin at 10 %, every one does by 50 %;
  the quad flat out moves the parked truck 0.01 blocks.
- **One-block wall at 5 b/s, coasting vs driven**: coasting (engine off, still in gear), the 4x4s stop at the edge
  while the sedans and the truck crawl on. Both ride the front wheels' smoothed ramp up to a belly contact on the
  wall's edge (pitch ~0.35). The diplomat arrives with 1.9 b/s and its momentum carries it over; the crocodile
  arrives with 1.1 and hangs on its belly. The difference is engine drag. The crocodile's crawler first gear (11.0 ×
  7.52 = 82.7, all four wheels locked together) multiplies the engine's 60 Nm drag 3.3× more than the diplomat's
  (24.8) does: on the ramp the crocodile lost more speed than the height it gained, the diplomat less. With the
  crocodile's engine drag set to 0 it mounts at 2.0 b/s like the diplomat. Driven at 5 b/s, every class 1+ car gets
  on top in 1.4-2.3 s, class 0 never; at a 1 b/s crawl only the three 4x4s climb (5.3-6.0 s), every road car and
  the truck needs about 2 b/s: the 4x4s do it most easily (pinned).
- **TCS trim only on a flare (no second regime)**: the traction-control grip cap trims the engine to what the driven
  tyres carry only while the engine runs more than 5 % ahead of the drive line. Trimmed closer in, engine and wheels
  could accelerate together a few % apart for good with the clutch never closing: a nose-to-nose shove (tier-2 sedan,
  100 % against 60 %) went 29.5 blocks in 10 s when both pedals landed on the same substep and 36.5/36.9 one substep
  either way (netcode report). Pin: pedal offset −8..+8 substeps for the tier-2 sedan, diplomat, hippo and truck, no
  result more than 2 blocks off its neighbours' mean (tier-2 now 33.4 … 39.2, monotone within rounding). The quad has
  no traction control and is printed only: whichever quad's tyres break loose at the impact loses (sliding grip 72 %
  of peak) and, at full throttle, keeps spinning (A 23 blocks forward, or 5 back when B launched 3-7 substeps first):
  real wheelspin, one rider has to lift. Goldens moved: launch, drift, jump, crash.
- **Swept car-vs-car (speculative contacts)**: each solve looks as far ahead as the pair can close in the next
  substep (relative speed of the centres + spin × reach, × DT, + 0.01). The real boxes are tested first (their depth
  and normal); apart, boxes grown by that margin say whether they can meet, and every point carries its true gap to
  the other car's face: a point still apart may close by its gap within the step and no more, a touching one bounces
  or stops as before. Tyres do the same with their cylinders. Stateless, CarSim untouched (no sub-stepping, DT fixed).
  The leftover overlap is taken out 50 % per step (was 20 %), positions only. Pin, 5 cars × 5 targets × 4 angles × 2
  offsets × 10/20/30/40 m/s closing (800 crashes, 3 s each): deepest overlap 0.122, above 0.1 for at most 2
  substeps, no solve adds energy beyond rounding or changes the pair's momentum; 3.6-4.9 µs per solve (≈ 25 µs per
  tick per touching pair, with the cylinder SAT).
  Found on the way: the depth of grown boxes minus twice the margin isn't the real depth (inflation grows up to √3 ×
  along the edge axes, and the grown pair's shallowest axis need not separate the real pair): a tipping car's cabin
  read 0.50 deep against a hull it didn't touch. The old crash grid's allowance (1.5 deep, side-on at 30 m/s was
  1.32) is now 0.15.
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
| 1 | `C_STATE` | driver → server | car, epoch, last correction answered, mods version, car touched, seq, the inputs since the last report (run-length), exact state, then the pushed cars (car, the input it held, exact state) | every 6 steps moving (20/s), every 30 at rest, at once on stop/start and on a hit |
| 2 | `C_ENTER` | client → server | car, seat (255 = any) | the player asks to get in |
| 3 | `C_EXIT` | client → server | | the player asks to get out |
| 4 | `C_MENU` | client → server | nothing | a rider asks for the car menu (fuel, radio dial, seats, trunk); answered at most every 250 ms, ignored on foot |
| 5 | `C_WHEEL` | pushed driver → server | car, input | while its car is being pushed (after `S_PUSHED`): on every change, a wheel at most 20/s, a pedal at once |
| 0 | `S_HELLO` | server → client | version | answer to hello |
| 1 | `S_SNAP` | server → watchers | car, track, flags, seq, input, compact view (+ the pushing car and its step when `PUSHED`) | each accepted report; each tick for a car the server simulates |
| 2 | `S_CORRECT` | server → driver | car, epoch, correction id, why, seq, exact state, then the pushed cars (car, step, input, exact state) | a report was wrong; a crash was judged; the server moved the car |
| 3 | `S_ADD` | server → client | car, root entity id, model, paint, hull and limits, track, compact view, the physics spec's exact bytes, the body boxes | the car's root entity enters the client's view |
| 4 | `S_REMOVE` | server → client | car | it leaves the view |
| 5 | `S_SEAT` | server → watchers | car, seat, player entity id (0 = empty) | someone gets in or out |
| 6 | `S_DRIVE` | server → new driver | car, epoch, seq, input, exact state | you have the wheel, from exactly this state |
| 7 | `S_RELEASE` | server → old driver | car | you no longer have it |
| 8 | `S_FX` | server → watchers | car, kind (crash, horn, ram), strength | once per event |
| 9 | `S_MODS` | server → driver | car, version (1–255), field mask (u8: 1 = fuel; u16: bit i = wheel i's wear), `CarModifiers.encode()`; fuel and wear the mask leaves out stay as they are | a server-owned value changed |
| 10 | `S_STATUS` | server → watchers | car, health and full health (f32), flags (1 wrecked), radio channel (0 off), flat-tyre mask, paint, fuel (1/255 of the tank) | after `S_ADD`, then only when it changes (health in steps of 1 %) |
| 12 | `S_TOW` | server → driver | car, the driver's car, the car's step, its held input, exact state | a driverless car is about to be touched: simulate it with yours |
| 13 | `S_UNTOW` | server → driver | car | the pushed car is left behind, or its own driver took it back |
| 14 | `S_PUSHED` | server → the pushed car's driver | car | you have no pedal down and another driver pushes your car: it is simulated over there now; watch it, send `C_WHEEL` |
| 15 | `S_WHEEL` | server → pushing driver | car, input | the pushed car's own driver steers: its input from your next report boundary on |

The horn: the server sends `S_FX` horn on the rising edge of the driver's horn bit in accepted input, at most once a
second, to everyone but the driver, whose client plays its own at the key press and keeps the same second.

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

**Car against car.** The box test is the core's `Terrain.obbObb` over the spec's real body boxes, on every side. Each driver's client answers a touch at once on its own car (an impulse against the drawn other
car, which is shown yielding). The server decides what really happened: on the first overlap it computes the two-body
impulse from the velocities before contact; a car the server simulates takes its share at once, a driver has 250 ms to
report a state that shows it, otherwise gets a `crash` correction. Claims of contact are checked against where the other
car was in the last 350 ms.

**Car against player.** The server decides, each tick, with the authoritative car: a player on foot inside the hull of
a car faster than `cars.ram.min-speed` takes `(speed − min) × damage-per-speed + 1`, at most `max-damage`, credited to
the driver, once per 0.5 s. The car does not slow: a player is 80 kg against 1200.

### What a car is on the server (Paper)

- **Root: one `ItemDisplay`.** No physics, no ticking, no collision, persistent. Its data holds the model id, the spec
  and the exact state, so a car survives chunk unloads and restarts. The state is written when the car falls asleep,
  once a second while it is awake, and when the plugin stops (by the time `EntitiesUnloadEvent` fires the entity no
  longer takes data: found on the first live run); `EntitiesLoadEvent` restores it, parked, engine off. It shows a scaled minecart item with a 2-tick teleport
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
| ping 20 ms, loss 0 % | 0 | 92 | 0.000 / 0.018 | 0.078 / 0.138 | 0.54 / 0.75 | 0.85 | 13.32 / 13.40 / 0.05 | 0.000 | 0.0 % | 0.000 |
| ping 20 ms, loss 2 % | 0 | 264 | 0.001 / 0.301 | 2.872 / 3.078 | 16.51 / 20.96 | 0.89 | 14.50 / 14.37 / 0.96 | 0.000 | 1.1 % | 0.000 |
| ping 20 ms, loss 5 % | 0 | 268 | 0.000 / 0.024 | 1.022 / 1.450 | 1.90 / 3.24 | 0.82 | 12.71 / 16.65 / 0.29 | 0.000 | 1.1 % | 0.000 |
| ping 60 ms, loss 0 % | 0 | 136 | 0.000 / 0.018 | 0.093 / 0.120 | 0.33 / 0.99 | 0.99 | 15.38 / 15.79 / 0.08 | 0.000 | 0.0 % | 0.000 |
| ping 60 ms, loss 2 % | 0 | 296 | 0.001 / 0.278 | 2.676 / 2.858 | 15.63 / 19.90 | 0.92 | 13.45 / 12.79 / 0.91 | 0.000 | 1.0 % | 0.000 |
| ping 60 ms, loss 5 % | 0 | 300 | 0.001 / 0.025 | 0.924 / 1.369 | 2.05 / 3.52 | 0.74 | 12.55 / 17.53 / 0.30 | 0.000 | 1.4 % | 0.000 |
| ping 120 ms, loss 0 % | 0 | 212 | 0.000 / 0.023 | 0.102 / 0.122 | 0.75 / 1.04 | 0.78 | 13.79 / 12.00 / 0.07 | 0.000 | 0.0 % | 0.000 |
| ping 120 ms, loss 2 % | 0 | 340 | 0.002 / 0.137 | 2.265 / 2.440 | 13.51 / 17.13 | 0.75 | 12.66 / 13.39 / 0.45 | 0.000 | 1.3 % | 0.000 |
| ping 120 ms, loss 5 % | 0 | 344 | 0.001 / 0.026 | 0.676 / 1.103 | 2.35 / 3.84 | 0.76 | 11.59 / 11.81 / 0.87 | 0.004 | 1.4 % | 0.000 |
| ping 250 ms, loss 0 % | 0 | 368 | 0.000 / 0.020 | 0.377 / 0.470 | 0.94 / 1.68 | 1.03 | 19.59 / 16.66 / 0.08 | 0.000 | 0.0 % | 0.000 |
| ping 250 ms, loss 2 % | 0 | 452 | 0.231 / 0.882 | 1.470 / 1.548 | 10.09 / 16.05 | 0.83 | 13.06 / 16.23 / 2.08 | 0.000 | 11.1 % | 0.000 |
| ping 250 ms, loss 5 % | 0 | 452 | 0.166 / 0.787 | 1.321 / 3.049 | 3.01 / 5.53 | 0.90 | 13.97 / 16.23 / 7.11 | 0.000 | 20.6 % | 0.000 |
| ping 120, 300 ms outages every 4 s | 0 | 324 | 0.003 / 0.213 | 1.956 / 2.160 | 7.83 / 10.22 | 0.89 | 14.59 / 13.02 / 0.23 | 0.000 | 2.3 % | 0.000 |
| ping 120, 5 % loss, datagrams (drops + reordering) | 0 | 236 | 0.001 / 0.021 | 0.592 / 0.807 | 1.86 / 2.74 | 0.98 | 17.70 / 15.78 / 0.13 | 0.000 | 0.5 % | 0.000 |
| ping 60, driver at 30 fps | 0 | 140 | 0.000 / 0.027 | 0.079 / 0.191 | 0.26 / 0.49 | 0.47 | 12.52 / 13.10 / 0.06 | 0.000 | 0.0 % | 0.000 |
| ping 60, driver at 144 fps | 0 | 140 | 0.000 / 0.006 | 0.082 / 0.137 | 0.23 / 0.45 | 0.05 | 12.47 / 16.27 / 0.01 | 0.000 | 0.6 % | 0.000 |
| ping 60, watcher at 30 fps | 0 | 136 | 0.000 / 0.007 | 0.093 / 0.120 | 0.32 / 1.00 | 1.04 | 17.43 / 17.70 / 0.05 | 0.000 | 0.0 % | 0.000 |
| ping 60, watcher at 144 fps | 0 | 136 | 0.000 / 0.025 | 0.093 / 0.120 | 0.33 / 0.88 | 0.48 | 13.47 / 14.94 / 0.03 | 0.000 | 0.0 % | 0.000 |
| ping 60, driver hitches 500 ms | 0 | 136 | 0.000 / 0.058 | 0.097 / 0.122 | 0.46 / 3.07 | 0.96 | 20.31 / 17.17 / 0.20 | 0.000 | 0.2 % | 0.000 |
| ping 60, watcher hitches 500 ms | 0 | 136 | 0.000 / 0.018 | 0.094 / 0.120 | 0.33 / 0.99 | 0.99 | 15.38 / 15.79 / 0.08 | 0.000 | 0.0 % | 0.000 |
| ping 60, server stalls 200 ms | 0 | 220 | 0.000 / 0.110 | 1.375 / 1.467 | 8.48 / 10.39 | 0.87 | 13.63 / 15.36 / 0.34 | 0.000 | 0.5 % | 0.000 |
| ping 120, 2 % loss, server handles messages on ticks only | 0 | 376 | 0.001 / 0.169 | 2.033 / 2.192 | 12.09 / 15.35 | 0.73 | 12.40 / 12.87 / 0.56 | 0.000 | 1.0 % | 0.000 |

Thresholds: 0 corrections everywhere. Clean link: off the true line p95 ≤ 0.01 / max ≤ 0.1 blocks, frame Δv excess ≤ 0.5 m/s, backtrack ≤ 0.02, past the wall ≤ 0.02, heading p95 ≤ 2°, guessed frames ≤ 3 % (10 % at ping 250). Loss, outages, hitches, stalls: p95 ≤ 0.1 / max ≤ 1.0, Δv excess ≤ 2.5, backtrack ≤ 0.25, past the wall ≤ 1.0. Ping 250 with 5 % loss: p95 ≤ 0.2 / max ≤ 2.5, Δv excess ≤ 6, past the wall ≤ 2.5. Jerk ratio ≤ 1.5 and lag ≤ ping + 260 ms everywhere.

Cells that miss their threshold:
- **ping 250 ms, loss 2 %, off the true line p95: 0.231, threshold 0.100 (MISSED).** a lost packet stalls the stream for longer than the 250 ms the picture may run behind, so 17 % of the frames are guesses, and a guess holds the turn rate while the slalom changes it. Held to ≤ 0.25.
- **ping 250 ms, loss 5 %, frame Δv excess: 7.113, threshold 6.000 (MISSED).** a stall of over 0.45 s at top speed leaves the picture more than 12 blocks behind: past what a blend slides, so part of it is a jump. Held to ≤ 9.0.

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
| 250 ms | 1 | 0.99 | 0.089 | 282 | 1.13 | 1.13 |

### A wall appears in front of a car at ~27 m/s (the server knows first; the client learns ping/2 + 50 ms later)

| ping | wall ahead (blocks) | corrections | biggest (blocks) | blend gone after ms | the driver's own picture |
|---|---|---|---|---|---|
| 60 ms | 3 | 0 | 0.00 | 0 | drawn at most 0.01 past the wall face |
| 60 ms | 6 | 0 | 0.00 | 0 | drawn at most 0.01 past the wall face |
| 60 ms | 40 | 0 | 0.00 | 0 | drawn at most 0.01 past the wall face |
| 120 ms | 3 | 1 | 0.29 | 257 | drawn at most 0.73 past the wall face |
| 120 ms | 6 | 0 | 0.00 | 0 | drawn at most 0.01 past the wall face |
| 120 ms | 40 | 0 | 0.00 | 0 | drawn at most 0.01 past the wall face |
| 250 ms | 3 | 1 | 8.66 | 656 | drawn at most 8.08 past the wall face |
| 250 ms | 6 | 1 | 31.94 | 17 | drawn at most 7.47 past the wall face |
| 250 ms | 40 | 0 | 0.00 | 0 | drawn at most 0.01 past the wall face |

### Terrain (flat out over a slab, onto a one-block platform and off it, into a line of fence posts or the edge of the loaded world)

| ping, loss, what ends the road | corrections | highest the car got (blocks above the road) | where it stopped (z) | watcher: off the true line p95 / max | frame Δv excess (m/s) | height error p95 (blocks) |
|---|---|---|---|---|---|---|
| 60 ms, 0 %, fence posts at z = 80 | 0 | 1.37 | 78.3 | 0.000 / 0.010 | 0.03 | 0.004 |
| 120 ms, 2 %, fence posts at z = 80 | 0 | 1.37 | 78.3 | 0.000 / 0.010 | 0.11 | 0.006 |
| 250 ms, 0 %, fence posts at z = 80 | 0 | 1.37 | 78.3 | 0.000 / 0.007 | 0.03 | 0.003 |
| 120 ms, 2 %, no fence: the loaded world ends at z = 121 | 0 | 1.37 | 118.9 | 0.000 / 0.000 | 0.30 | 0.010 |

### Crash: a driven car rear-ends a parked one (server-simulated) at ~19 m/s

| ping | hits the server saw | crash corrections | hitter 0.25 s after / before (m/s) | parked car, fastest after (m/s) | settled ms after the last hit | overlap left (blocks) |
|---|---|---|---|---|---|---|
| 20 ms | 2 | 0 | 8.5 / 19.2 | 10.9 | 0 | 0.01 |
| 60 ms | 2 | 0 | 8.5 / 19.2 | 10.9 | 0 | 0.01 |
| 120 ms | 2 | 0 | 8.5 / 19.2 | 10.9 | 0 | 0.01 |
| 250 ms | 2 | 0 | 8.5 / 19.2 | 10.9 | 0 | 0.01 |

### Crash: a driven car rear-ends another driver's standing car at ~19 m/s, its driver on the brake (both clients predict, the server judges; with no pedal down it would be pushed in the hitter's simulation, see "Pushing a car whose driver has no pedal down")

| ping | hits the server saw | crash corrections | hitter 0.25 s after / before (m/s) | other car, fastest after (m/s) | settled ms after the last hit | overlap left (blocks) |
|---|---|---|---|---|---|---|
| 20 ms | 1 | 0 | 2.0 / 19.2 | 7.3 | 309 | 0.00 |
| 60 ms | 1 | 0 | 2.5 / 19.2 | 7.3 | 335 | 0.00 |
| 120 ms | 1 | 1 | 2.9 / 19.2 | 10.2 | 670 | 0.00 |
| 250 ms | 1 | 1 | 2.5 / 19.2 | 10.2 | 806 | 0.00 |

### Handover: the driver gets out at ~25 m/s (the server rolls the car on), someone else gets in while it still rolls

| ping | first driver's worst frame Δv (m/s) | second driver's | a third watcher's | corrections |
|---|---|---|---|---|
| 20 ms | 0.36 | 0.14 | 0.25 | 0 |
| 60 ms | 0.42 | 0.15 | 0.38 | 0 |
| 120 ms | 0.52 | 0.15 | 0.39 | 0 |
| 250 ms | 0.88 | 0.25 | 0.32 | 0 |

### A modified client (the server's car is what everyone else sees and what counts)

| cheat | honest reach in 8 s (blocks) | server's car with the cheat | fastest the server's car went (m/s) | corrections sent |
|---|---|---|---|---|
| engine ×2.5 | 161 | 162 | 26.7 | 80 |
| engine ×2.5, ignores corrections | 161 | 14 | 5.8 | 1 |
| car clock ×1.5 | 161 | 0 | 0.0 | 122 |
| drives through a wall at z = 30 | 161 | 27 | 18.9 | 1 |
| drives on with an empty tank (honest: rolls out at 90) | 161 | 99 | 19.5 | 1 |

### Flood

100 000 reports in one instant: 25 ms on the server, 0 re-simulated steps (the rest dropped unread).

### Cost (one car driven for 20 s; the exact state of a four-wheel car is 307 bytes)

- driver → server: 6610 bytes/s in 20.1 messages/s (payload; the exact state dominates)
- server → each watcher: 1243 bytes/s
- server → driver: 0 bytes/s (nothing while it is not corrected)
- server time per report, re-simulation included: 52.1 µs (6 physics steps per report)

### Riders

A passenger's seat position against the drawn car over 10 s at ping 120, 5 % loss: moves by at most 3.7e-15 blocks (it is computed from the same pose the car is drawn with).

### The chunk-ahead governor ramps the top speed (a new S_MODS every tick for a second, down and up, four times)

| ping, loss | corrections | mods sent | fastest / slowest while held (m/s) | versions still waiting at the end |
|---|---|---|---|---|
| 60 ms, 0 % | 0 | 160 | 26.7 / 17.9 | 0 |
| 250 ms, 0 % | 0 | 160 | 26.7 / 17.9 | 0 |
| 120 ms, 5 % | 0 | 160 | 26.7 / 17.7 | 0 |
| 250 ms, 5 % | 0 | 160 | 26.7 / 18.0 | 0 |

### The launch cars: the honest drive (same 25 s script as the sedan's grid)

| car | wheels | exact state (bytes) | watcher view (bytes) | driver → server (bytes/s) | server → watcher (bytes/s) | link | corrections | off the true line p95 / max (blocks) | frame Δv excess (m/s) | guessed frames |
|---|---|---|---|---|---|---|---|---|---|---|
| longhauler | 6 | 355 | 56 | 8286 | 1570 | ping 60, loss 0 % | 0 | 0.001 / 0.002 | 0.27 | 0.0 % |
| longhauler | 6 | 355 | 56 | 7720 | 1526 | ping 120, loss 2 % | 0 | 0.008 / 0.541 | 7.62 | 1.2 % |
| prospector | 4 | 307 | 50 | 6083 | 1221 | ping 60, loss 0 % | 0 | 0.000 / 0.012 | 0.48 | 0.0 % |
| prospector | 4 | 307 | 50 | 6083 | 1280 | ping 120, loss 2 % | 0 | 0.001 / 0.012 | 0.14 | 0.7 % |
| crocodile | 4 | 307 | 50 | 6383 | 1275 | ping 60, loss 0 % | 0 | 0.000 / 0.040 | 0.24 | 0.0 % |
| crocodile | 4 | 307 | 50 | 6383 | 1333 | ping 120, loss 2 % | 0 | 0.005 / 0.063 | 0.58 | 1.1 % |
| quad | 4 | 307 | 50 | 6396 | 1280 | ping 60, loss 0 % | 0 | 0.000 / 0.005 | 0.18 | 0.0 % |
| quad | 4 | 307 | 50 | 6343 | 1325 | ping 120, loss 2 % | 0 | 0.001 / 0.018 | 0.22 | 0.5 % |
| thunderclap | 4 | 307 | 50 | 6263 | 1255 | ping 60, loss 0 % | 0 | 0.000 / 0.019 | 0.08 | 0.0 % |
| thunderclap | 4 | 307 | 50 | 6263 | 1305 | ping 120, loss 2 % | 0 | 0.004 / 0.064 | 11.46 | 0.9 % |

### The launch cars against a 45° flight of 8 stairs (pedal held for 14 s; stairs stay real: some climb, some stall)

| car | link | corrections | highest the car got (blocks) | climb blocked seen | watcher: off the true line p95 / max | height error p95 at one fixed lag | frame Δv excess (m/s) |
|---|---|---|---|---|---|---|---|
| longhauler | ping 60, loss 0 % | 0 | 4.33 | yes | 0.000 / 0.000 | 0.002 | 0.04 |
| longhauler | ping 120, loss 2 % | 0 | 4.34 | yes | 0.000 / 0.000 | 0.007 | 0.21 |
| prospector | ping 60, loss 0 % | 0 | 8.07 | no | 0.000 / 0.000 | 0.020 | 0.04 |
| prospector | ping 120, loss 2 % | 0 | 8.07 | no | 0.000 / 0.000 | 0.021 | 0.25 |
| crocodile | ping 60, loss 0 % | 0 | 8.02 | yes | 0.000 / 0.001 | 0.015 | 0.14 |
| crocodile | ping 120, loss 2 % | 0 | 8.02 | yes | 0.000 / 0.169 | 0.051 | 2.32 |
| quad | ping 60, loss 0 % | 0 | 8.02 | no | 0.000 / 0.000 | 0.015 | 0.06 |
| quad | ping 120, loss 2 % | 0 | 8.02 | no | 0.000 / 0.000 | 0.019 | 0.43 |
| thunderclap | ping 60, loss 0 % | 0 | 8.36 | no | 0.000 / 0.004 | 0.026 | 0.94 |
| thunderclap | ping 120, loss 2 % | 0 | 8.36 | no | 0.000 / 0.002 | 0.021 | 0.06 |

### Pushing a car nobody drives, 10 s (an empty, parked sedan; one simulation owns both, see "Pushing")

| ping, loss | pedal, start | hand-overs (given / taken back) | corrections | pushed car moved (blocks) | deepest overlap on the server (blocks) | pusher's own car: frame Δv excess (m/s) | pusher sees the pushed car: worst frame Δv (m/s) | a watcher sees the pushed car: worst frame Δv | drawn inside the pusher, deepest (blocks) |
|---|---|---|---|---|---|---|---|---|---|
| 20 ms, 0 % | 60 %, leaning | 1 / 0 | 0 | 103.06 | 0.008 | 0.00 | 0.05 | 0.05 | 0.01 |
| 60 ms, 0 % | 60 %, leaning | 1 / 0 | 0 | 102.75 | 0.008 | 0.00 | 0.05 | 0.05 | 0.01 |
| 120 ms, 0 % | 60 %, leaning | 1 / 0 | 0 | 102.79 | 0.008 | 0.00 | 0.05 | 0.06 | 0.01 |
| 250 ms, 0 % | 60 %, leaning | 1 / 0 | 0 | 102.39 | 0.008 | 0.00 | 0.05 | 0.07 | 0.01 |
| 120 ms, 2 % | 60 %, leaning | 1 / 0 | 0 | 102.85 | 0.008 | 0.00 | 0.05 | 0.11 | 0.01 |
| 250 ms, 2 % | 60 %, leaning | 1 / 0 | 0 | 100.77 | 0.008 | 0.00 | 0.05 | 0.36 | 0.01 |
| 20 ms, 0 % | 100 %, leaning | 1 / 0 | 0 | 163.61 | 0.009 | 0.00 | 0.05 | 0.06 | 0.01 |
| 60 ms, 0 % | 100 %, leaning | 1 / 0 | 0 | 163.06 | 0.009 | 0.01 | 0.05 | 0.06 | 0.01 |
| 120 ms, 0 % | 100 %, leaning | 1 / 0 | 0 | 163.13 | 0.009 | 0.01 | 0.05 | 0.06 | 0.01 |
| 250 ms, 0 % | 100 %, leaning | 1 / 0 | 0 | 161.76 | 0.008 | 0.00 | 0.05 | 0.08 | 0.01 |
| 120 ms, 2 % | 100 %, leaning | 1 / 0 | 0 | 163.32 | 0.009 | 0.01 | 0.05 | 0.15 | 0.01 |
| 250 ms, 2 % | 100 %, leaning | 1 / 0 | 0 | 158.48 | 0.010 | 0.01 | 0.05 | 0.57 | 0.01 |
| 20 ms, 0 % | 60 %, 8 blocks back | 1 / 0 | 0 | 110.05 | 0.008 | 0.00 | 2.63 | 4.16 | 0.01 |
| 60 ms, 0 % | 60 %, 8 blocks back | 1 / 0 | 0 | 111.32 | 0.008 | 0.00 | 2.63 | 3.47 | 0.01 |
| 120 ms, 0 % | 60 %, 8 blocks back | 1 / 0 | 0 | 109.65 | 0.008 | 0.00 | 2.63 | 2.95 | 0.01 |
| 250 ms, 0 % | 60 %, 8 blocks back | 1 / 0 | 0 | 109.29 | 0.008 | 0.00 | 2.63 | 3.81 | 0.01 |
| 120 ms, 2 % | 60 %, 8 blocks back | 1 / 0 | 0 | 110.94 | 0.008 | 0.00 | 2.63 | 2.79 | 0.01 |
| 250 ms, 2 % | 60 %, 8 blocks back | 1 / 0 | 0 | 107.91 | 0.008 | 0.00 | 2.63 | 5.89 | 0.01 |
| 20 ms, 0 % | 100 %, 8 blocks back | 1 / 0 | 0 | 175.43 | 0.068 | 0.01 | 6.63 | 4.14 | 0.07 |
| 60 ms, 0 % | 100 %, 8 blocks back | 1 / 0 | 0 | 175.34 | 0.068 | 0.00 | 6.63 | 6.53 | 0.07 |
| 120 ms, 0 % | 100 %, 8 blocks back | 1 / 0 | 0 | 175.77 | 0.068 | 0.00 | 6.63 | 4.75 | 0.07 |
| 250 ms, 0 % | 100 %, 8 blocks back | 1 / 0 | 0 | 174.11 | 0.069 | 0.00 | 6.63 | 5.61 | 0.07 |
| 120 ms, 2 % | 100 %, 8 blocks back | 1 / 0 | 0 | 175.47 | 0.009 | 0.00 | 6.63 | 2.02 | 0.07 |
| 250 ms, 2 % | 100 %, 8 blocks back | 1 / 0 | 0 | 171.18 | 0.072 | 0.01 | 6.64 | 2.68 | 0.08 |

### Pushing, then backing away; and pushing one empty car into a second one

| what | ping, loss | hand-overs (given / taken back) | corrections | car 2 moved, car 3 moved (blocks) | the pusher sees car 2: worst frame Δv after letting go (m/s) | a watcher sees car 2: worst frame Δv | car 2 where the server has it vs the pusher's last picture (blocks) |
|---|---|---|---|---|---|---|---|
| one empty car | 20 ms, 0 % | 1 / 1 | 0 | 54.46, 0.00 | 0.47 | 0.12 | 0.000 |
| one empty car | 120 ms, 0 % | 1 / 1 | 0 | 55.08, 0.00 | 0.38 | 0.27 | 0.000 |
| one empty car | 250 ms, 0 % | 1 / 1 | 0 | 55.61, 0.00 | 1.06 | 0.53 | 0.000 |
| one empty car | 120 ms, 2 % | 1 / 1 | 0 | 55.17, 0.00 | 0.42 | 0.68 | 0.000 |
| two empty cars in a row | 20 ms, 0 % | 2 / 2 | 0 | 30.68, 24.77 | 0.20 | 0.12 | 0.000 |
| two empty cars in a row | 120 ms, 0 % | 2 / 2 | 0 | 30.21, 24.33 | 0.20 | 0.14 | 0.000 |
| two empty cars in a row | 250 ms, 0 % | 2 / 2 | 0 | 30.65, 24.74 | 0.44 | 0.28 | 0.000 |
| two empty cars in a row | 120 ms, 2 % | 2 / 2 | 0 | 30.30, 24.39 | 0.20 | 0.17 | 0.000 |

### A modified client and the car it pushes

The empty car after 6 s of full pedal behind it: honest client 75.2 blocks on, 0 corrections; a client with a ×2.5 engine and a feather-light copy of the pushed car: 75.5 blocks on, 117 corrections (the server keeps its own run of both cars).

### Pushing a car whose driver has no pedal down, 10 s (the pusher's simulation owns both; the pushed driver keeps the wheel and watches)

| ping (both), loss | pedal, start | given / handed back | corrections: pusher / pushed driver / server total | pushed car moved (blocks) | deepest overlap on the server (blocks) | pusher's own car: frame Δv excess (m/s) | pusher sees the pushed car: worst frame Δv (m/s) | the pushed driver sees its own car: worst frame Δv | drawn inside the pusher, deepest (blocks) |
|---|---|---|---|---|---|---|---|---|---|
| 20 ms, 0 % | 60 %, leaning | 1 / 0 | 0 / 0 / 0 | 143.97 | 0.009 | 0.00 | 0.13 | 0.11 | 0.01 |
| 60 ms, 0 % | 60 %, leaning | 1 / 0 | 0 / 0 / 0 | 138.77 | 0.036 | 0.00 | 0.06 | 0.06 | 0.01 |
| 120 ms, 0 % | 60 %, leaning | 1 / 0 | 0 / 0 / 0 | 136.27 | 0.036 | 0.01 | 0.07 | 0.06 | 0.01 |
| 250 ms, 0 % | 60 %, leaning | 1 / 0 | 0 / 0 / 0 | 130.53 | 0.036 | 0.01 | 0.07 | 0.21 | 0.01 |
| 120 ms, 2 % | 60 %, leaning | 1 / 0 | 0 / 0 / 0 | 136.80 | 0.036 | 0.00 | 0.06 | 0.15 | 0.01 |
| 250 ms, 2 % | 60 %, leaning | 1 / 0 | 0 / 0 / 0 | 131.12 | 0.032 | 0.04 | 0.06 | 0.35 | 0.01 |
| | | | | 130.5 to 144.0: 9 % apart | | | | | |
| 20 ms, 0 % | 100 %, leaning | 1 / 0 | 0 / 0 / 0 | 219.92 | 0.036 | 0.00 | 0.08 | 0.08 | 0.01 |
| 60 ms, 0 % | 100 %, leaning | 1 / 0 | 0 / 0 / 0 | 216.19 | 0.045 | 0.00 | 0.08 | 0.10 | 0.01 |
| 120 ms, 0 % | 100 %, leaning | 1 / 0 | 0 / 0 / 0 | 212.54 | 0.036 | 0.00 | 0.09 | 0.10 | 0.01 |
| 250 ms, 0 % | 100 %, leaning | 1 / 0 | 0 / 0 / 0 | 203.02 | 0.042 | 0.00 | 0.08 | 0.17 | 0.01 |
| 120 ms, 2 % | 100 %, leaning | 1 / 0 | 0 / 0 / 0 | 212.55 | 0.043 | 0.00 | 0.09 | 0.23 | 0.01 |
| 250 ms, 2 % | 100 %, leaning | 1 / 0 | 0 / 0 / 0 | 206.65 | 0.039 | 0.03 | 0.09 | 0.64 | 0.01 |
| | | | | 203.0 to 219.9: 8 % apart | | | | | |
| 20 ms, 0 % | 60 %, 8 blocks back | 1 / 0 | 0 / 0 / 0 | 147.42 | 0.008 | 0.00 | 2.64 | 4.21 | 0.01 |
| 60 ms, 0 % | 60 %, 8 blocks back | 1 / 0 | 0 / 0 / 0 | 146.62 | 0.008 | 0.00 | 2.64 | 3.21 | 0.01 |
| 120 ms, 0 % | 60 %, 8 blocks back | 1 / 0 | 0 / 0 / 0 | 146.62 | 0.008 | 0.00 | 2.64 | 2.79 | 0.01 |
| 250 ms, 0 % | 60 %, 8 blocks back | 1 / 0 | 0 / 0 / 0 | 145.82 | 0.008 | 0.00 | 2.64 | 3.04 | 0.01 |
| 120 ms, 2 % | 60 %, 8 blocks back | 1 / 0 | 0 / 0 / 0 | 146.70 | 0.008 | 0.00 | 2.64 | 4.24 | 0.01 |
| 250 ms, 2 % | 60 %, 8 blocks back | 1 / 0 | 0 / 0 / 0 | 141.99 | 0.008 | 0.00 | 2.64 | 4.50 | 0.01 |
| | | | | 142.0 to 147.4: 4 % apart | | | | | |
| 20 ms, 0 % | 100 %, 8 blocks back | 1 / 0 | 0 / 0 / 0 | 225.16 | 0.068 | 0.07 | 6.66 | 4.30 | 0.07 |
| 60 ms, 0 % | 100 %, 8 blocks back | 1 / 0 | 0 / 0 / 0 | 223.92 | 0.068 | 0.07 | 6.66 | 6.65 | 0.07 |
| 120 ms, 0 % | 100 %, 8 blocks back | 1 / 0 | 0 / 0 / 0 | 223.91 | 0.068 | 0.07 | 6.66 | 3.44 | 0.07 |
| 250 ms, 0 % | 100 %, 8 blocks back | 1 / 0 | 0 / 0 / 0 | 222.66 | 0.009 | 0.07 | 6.66 | 5.99 | 0.07 |
| 120 ms, 2 % | 100 %, 8 blocks back | 1 / 0 | 0 / 0 / 0 | 222.67 | 0.069 | 0.07 | 6.66 | 6.12 | 0.07 |
| 250 ms, 2 % | 100 %, 8 blocks back | 1 / 0 | 0 / 0 / 0 | 218.54 | 0.072 | 0.07 | 6.67 | 4.10 | 0.08 |
| | | | | 218.5 to 225.2: 3 % apart | | | | | |

### "You steer, I push": the pushed driver turns the wheel half right from 4 s to 7 s of a 60 % push, then both stop

| ping (both), loss | corrections: pusher / pushed driver / server | wheel turned → the car turns on the server (ms) | → on the pushed driver's own screen (ms) | → on the pusher's screen (ms) | car turned (degrees) | the car at the end: pusher's picture vs server (blocks) | pushed driver's picture vs server (blocks) | pushed driver sees its own car: worst frame Δv (m/s) |
|---|---|---|---|---|---|---|---|---|
| 20 ms, 0 % | 0 / 0 / 0 | 145 | 217 | 117 | 104 | 0.000 | 0.000 | 0.22 |
| 60 ms, 0 % | 0 / 0 / 0 | 211 | 317 | 167 | 102 | 0.000 | 0.000 | 0.29 |
| 120 ms, 0 % | 0 / 0 / 0 | 304 | 433 | 217 | 102 | 0.000 | 0.000 | 0.24 |
| 250 ms, 0 % | 0 / 0 / 0 | 465 | 717 | 350 | 99 | 0.000 | 0.000 | 0.30 |
| 120 ms, 2 % | 0 / 0 / 0 | 341 | 617 | 250 | 101 | 0.000 | 0.000 | 0.22 |
| 250 ms, 2 % | 0 / 0 / 0 | 650 | 817 | 750 | 91 | 0.000 | 0.000 | 1.25 |

### A pedal goes down in the pushed car at 5 s of a 60 % push (full throttle: it drives off; the pusher keeps its pedal)

| ping (both), loss | pedal → the car is the driver's again (ms) | corrections: pusher / pushed driver | hits judged afterwards | the pushed driver sees its own car, 4.5 to 7 s: worst frame Δv (m/s) | the pusher sees it: worst frame Δv | the pusher's own car: frame Δv excess |
|---|---|---|---|---|---|---|
| 20 ms, 0 % | 32 | 0 / 0 | 1 | 0.21 | 0.72 | 0.00 |
| 60 ms, 0 % | 86 | 0 / 0 | 1 | 0.22 | 0.46 | 0.00 |
| 120 ms, 0 % | 111 | 0 / 0 | 2 | 0.25 | 0.46 | 0.00 |
| 250 ms, 0 % | 239 | 0 / 0 | 2 | 0.31 | 0.46 | 0.00 |
| 120 ms, 2 % | 113 | 0 / 0 | 2 | 0.35 | 0.46 | 0.00 |

### Two drivers, both on the pedal, nose to nose for 8 s (the judged case: each client owns its own car)

| ping (both) | pedals, start | hits judged | corrections: one / the other | where the two cars' midpoint ended, along the line (blocks) | sideways, the car that went furthest (blocks) | fastest either car was 1.5 s after they met or later (m/s) | deepest overlap on the server (blocks) | each driver's own car: worst frame Δv (m/s) |
|---|---|---|---|---|---|---|---|---|
| 20 ms | 100 % against 100 %, touching | 1 | 0 / 0 | -0.04 | 0.0 | 0.9 | 0.122 | 0.82, 0.91 |
| 60 ms | 100 % against 100 %, touching | 7 | 0 / 0 | -0.52 | 0.0 | 4.8 | 0.588 | 4.25, 5.16 |
| 120 ms | 100 % against 100 %, touching | 6 | 0 / 0 | 1.40 | 0.3 | 8.5 | 0.967 | 5.61, 6.71 |
| 250 ms | 100 % against 100 %, touching | 2 | 0 / 0 | -0.76 | 0.0 | 3.8 | 0.656 | 2.16, 2.29 |
| 20 ms | 100 % against 60 %, touching | 1 | 0 / 0 | 0.16 | 0.0 | 0.7 | 0.106 | 0.48, 0.64 |
| 60 ms | 100 % against 60 %, touching | 7 | 0 / 0 | 2.65 | 0.0 | 3.8 | 0.372 | 2.65, 2.89 |
| 120 ms | 100 % against 60 %, touching | 7 | 0 / 0 | 9.68 | 0.2 | 6.4 | 0.557 | 4.07, 4.73 |
| 250 ms | 100 % against 60 %, touching | 4 | 0 / 1 | 6.80 | 0.3 | 7.7 | 0.653 | 4.04, 4.51 |
| 20 ms | 100 % against 100 %, 8 blocks apart each | 6 | 0 / 0 | 4.54 | 0.8 | 4.7 | 0.657 | 9.66, 10.86 |
| 60 ms | 100 % against 100 %, 8 blocks apart each | 3 | 0 / 0 | -11.45 | 7.6 | 14.1 | 1.128 | 12.18, 15.64 |
| 120 ms | 100 % against 100 %, 8 blocks apart each | 3 | 0 / 0 | 13.99 | 11.4 | 15.6 | 1.802 | 11.34, 15.66 |
| 250 ms | 100 % against 100 %, 8 blocks apart each | 2 | 0 / 0 | -3.01 | 0.5 | 15.8 | 1.800 | 17.72, 14.97 |

### Live: the real CarNet on Paper behind Velocity (`client/test/test_carnet_live.py`)

No browser: two bare protocol clients (`client/test/mcclient.py`) join through the real Velocity; one is plain vanilla,
the other's `smp:car` messages come from the real `Predictor` and physics core in a JVM beside the test (`LiveDriver`).

| Step | Result |
|---|---|
| a car is placed | the vanilla client is told 6 entities (3 item displays: root and two seats; 3 interactions), nothing at rest, and not one `smp:car` message |
| it leaves and re-enters view | vanilla: 6 removed, 6 added; the car client: `S_REMOVE`, then `S_ADD` |
| a 95-block scripted drive | 179 reports, 179 accepted, 0 corrections; client and server 0.00005 block apart at rest |
| what vanilla sees of the drive | the driver as passenger of the seat entity; ordinary relative entity moves, about 50 packets a second for the car's 6 entities |
| the chunk unloads and comes back | the 307 bytes saved = the bytes restored before any step, bit for bit, and the same bytes 4 s later (the car stays asleep) |
| the server restarts | the same, then a second drive: 91 reports, 0 corrections |

Found by it and fixed: a car placed next to players had no watchers (the track events came before the car was in
`CarNet`'s tables); a chunk unload saved nothing (see "What a car is on the server"). Pushing is not in the live run yet.

### Open

- The two missed cells above (ping 250 with loss): accepted as documented limits, held to their bounds.
- **Two drivers both on the pedal, nose to nose** (table above) stays the judged case: each client owns its own car
  and meets the other as a picture. At ping 20 it is a firm standoff (one hit, nobody moves). From ping 60 up it is a
  shoving match in jolts: several judged hits in 8 s, each driver's own picture jolts by several m/s, the two drift
  and not always towards the weaker pedal; a head-on at 18 m/s with both pedals held ends with the cars sliding off
  each other. Nothing explodes, nobody gets more than one correction, but it is not smooth and only fair at low
  ping. The way to make it both would be the same one simulation with both drivers' pedals in it (the lag of the
  second driver's pedal is the price); not built.
- From a standstill with the bumpers already touching, the first ping of a push of an idle driver's car is spent
  against that car's picture (the hand-over is on its way), so the push covers a few per cent less ground at ping
  250 than at ping 20 (table); with a run-up the hand-over is there before the bumpers.
- The pushed driver's wheel reaches the car a ping and a half later and its own screen two pings and a playback delay
  later (table): fine up to about ping 120 at pushing speeds, sluggish at 250. The steering wheel in the cabin turns
  at once.
- A pushed car someone gets into, that a third car hits, or whose server-owned values change, is taken back at once;
  reports still naming it are taken like a touch (limits, not re-simulation) until one comes without it.
- A report is 330 to 380 bytes (6 to 7 kB/s per driver, about twice that while pushing a car); the server-owned fields
  in it are not needed and could go.
- First seconds after a car appears on a jittery link: short guesses until that link's lateness is known.
- Not run in a browser yet: the determinism of the core in TeaVM/WasmGC is A's wave-2 check; everything here rests on it.
- Outcomes on stairs are sensitive to timing (the same script reaches different heights on different links, every one
  of them with 0 corrections): the physics is chaotic there, not the netcode.
- Protocol version 2 (with the survival layer's messages). Client → server 4 and server → client 10, 11 are theirs.

### Pushing a car nobody drives (`Push`, `S_TOW` / `S_UNTOW`)

Every touch used to be a judged hit, so a push was a row of knocks whose outcome depended on the ping. Now one
simulation owns both cars while they are together.

1. **Attach.** Once a tick the server looks, for every driven car, for cars with no driver (FREE or ASLEEP, seen by
   that driver) within `towMargin` 0.5 block plus `towLook` 0.6 s of the car's speed (at most 12 blocks), measured on
   the real body boxes. Such a car becomes TOWED and frozen, and the driver gets `S_TOW` (car, its step, the input it
   holds, exact state). The margin is in time so the hand-over is there before the bumpers are, at any ping. At most
   `MAX_PUSHED` 2 per driver; a pushed car about to touch a third free one attaches that too.
2. **One loop** (`Push.step`, the same class on both sides): the driver's car steps with the driver's input, each
   pushed car with nothing pressed (the core parks an empty car itself), then every pair is solved inside the same
   120 Hz step by the core's `CarPair.solve`: every corner a contact point, solved together with friction, no
   bounce on slow contacts, a fifth of the overlap out per step. A bumper pressed flat carries a steady force.
3. **Reports** end with the pushed cars' exact states. The set changes only at a report boundary, so the list in a
   report holds for its whole span. The server re-simulates the group from its own states with the report's inputs,
   compares every claim with the same tolerances and keeps its own result for every car. A report whose list is not
   what the server gave (a car dropped or added on its own) is corrected.
4. **Corrections** name the whole group: exactly these cars, at these states, from this step. The client replays the
   group. While the driver is silent or being corrected, the server steps the group itself.
5. **Watchers** get the pushed car's snapshots from the pusher's reports (`SNAP_PUSHED`: who pushes it and that car's
   step at the same instant) and show it on the pusher's playback clock (`RemoteCar.follow`), so both are drawn as
   they were together. The pusher's own client draws it from its simulation (`Predictor.pushedView`).
6. **Release.** Further than the margin from the group for `towApartMs` 500: `S_UNTOW`; the client's next report is
   the last with the car, then it is FREE from the server's state. The pusher's picture goes back to snapshots through
   `Predictor.handoff` → `RemoteCar.handedBack`. A driver getting in, the pusher leaving, a teleport, new server-owned
   values: released at once; the pusher's reports still on their way name the car, and are taken like a touch (the
   car's limits instead of the re-simulation) until one comes without it (at most `ghostMs` 1500).
7. If the line stalls so long that the bumpers meet before `S_TOW` arrives, the old path answers (the client bumps
   off the picture, the server judges the hit and takes the car back for it); it is given again at the next tick.

### Pushing a car whose driver has no pedal down (`S_PUSHED`, `C_WHEEL`, `S_WHEEL`, `Towed`)

"You steer, I push": a friend's stuck car. The same one simulation, with the pushed car's own driver at its wheel.

1. **Who.** A driven car whose driver has had no throttle, brake or handbrake down for `towIdleMs` 300 is given, like
   an empty one, to a driver within the same margin who is *driving at it*: the pedal that moves the car in its gear
   is down (throttle forwards, brake in reverse) and the other car lies on that side. Two idle drivers, or two on
   the pedal, are never given to each other.
2. **Hand-over.** The server rolls the car on from its driver's last report to this instant, bumps its epoch (reports
   still on their way are for the old one), tells its driver `S_PUSHED` and the pusher `S_TOW`. Physically it is an
   occupied car (the core's rule: rolls when pushed, holds only against the slope), not a parked one.
3. **The wheel.** The pushed driver's client sends `C_WHEEL` (class `Towed`: on change, a wheel at most 20 a second).
   The server keeps the steering, drops pedals, and passes it to the pusher as `S_WHEEL`; the pusher's client holds it
   as that car's input from its next report boundary, and every report says which input each pushed car held. The
   server accepts only a wheel position the pushed driver did send (the last 16, each until `wheelGraceMs` 2 s after
   the next one), re-simulates with it and keeps its own result as always. At most `wheelsPerSec` 30.
4. **What the pushed driver sees**: its own car from snapshots like any watcher, on the pusher's playback clock, so
   the two cars are drawn as they were together. Its steering wheel turns at once (local input).
5. **Taking it back.** A pedal, the brake or the handbrake in `C_WHEEL`: the car is its driver's again at once.
   The server rolls its state on, alone, by the age of the pusher's last report plus the time `S_DRIVE` takes to
   arrive (`Host.latencyMs`, half the vanilla ping), so the driver starts where the car is by then; the pusher gets
   `S_UNTOW`, and its reports on the way are taken like a touch. Measured: back within one ping, no correction on
   either side.
6. **The pusher's picture after that.** A moment ago the car was on its bumper in the present; as a picture it is a
   playback delay in the past, which is inside the pusher's own car. So after `RemoteCar.handedBack` the playback goes
   onto the real line with the first snapshot (one blend, no long run of guesses), and until that line is clear of our
   car (`clearing()`): our car does not collide with the picture (the car is ahead of it; a real hit is the server's
   to judge from the true states), and `Predictor.keepOff` draws it no deeper than touching us, easing onto its own
   speed when it comes free.
7. Left behind for `towApartMs`, the pusher gone, a teleport: handed back the same way with `S_DRIVE`.

### The survival layer's hook (`CarNet.Rules`, worker C)

`CarNet` owns the transport and the car's body on Paper. Everything survival goes through three calls and one
interface. C sets its rules with `carNet.rules(...)`; until then a placeholder hurts players on foot by speed.

| C calls | For |
|---|---|
| `spawn(Location, yaw, CarSpec, model, seats)` → `Body` | a new car (model origin on the ground; seats are left / up / forward from the model origin, seat 0 drives) |
| `remove(Body)` | picked up, destroyed |
| `mods(Body, CarModifiers.encode())` | fuel, wear, flats, engine allowed, power and top-speed scale changed |

| C gets (`Rules`, all on the main thread, all from the server's own car) | When |
|---|---|
| `crash(a, b, impulse N·s, closing m/s)` | two cars hit, once per hit; Δv of a car = impulse ÷ its mass |
| `impact(car, closing m/s, normal)` | the car hit blocks, at most once a tick |
| `ram(car, victim, driver, velocity)` | a part of the car moving faster than `cars.ram.min-speed` towards a living thing that is not in a car is on it; once per 0.5 s per pair; `velocity` = the car's at the victim (v + ω × r). The rule applies the formula, PvP, pets, knockback |
| `seat(car, seat, player, in)` | someone took or left a seat |
| `stuck(car, pitch°)` | driven, pedal down, going nowhere for 1.5 s (and every 1.5 s while it lasts); `PhysCar.CLIMB_BLOCKED` in the view flags is the core's own "too steep" |
| `fluid(car, lava, entered)` | into or out of water or lava |
| `voided(car)` | below the world |
| `portal(car, material)` | the car's middle is in a portal block (each tick) |

`Body` gives the car's id, world, spec, the simulation (`sim.state()` for fuel, wear, impact), the root entity, the
riders and the newest authoritative view (`at`).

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
11. **Pushed cars**: `S_TOW` → build a second simulation for that car (as in 6, from its own `physSpec` and
    `w.exact`) and `pred.tow(w.car, sim, remote.spec, w.seq, w.input, w.exact, remotePose)`. `S_UNTOW` →
    `pred.untow(car)`. `S_WHEEL` → `pred.wheel(car, input)`. Set
    `pred.handoff = (car, drawn) -> remote(car).handedBack(drawn, lastFrameTime)`. Each frame
    draw cars `pred.pushedCar(i)` from `pred.pushedView(i, out)` instead of their `RemoteCar` (`pred.pushes(id)`).
    On every `S_SNAP`, before `snap`: `remote.follow(s.by != 0 ? remote(s.by) : null, s.state.seq - s.bySeq)`.
12. **Your car being pushed**: `S_PUSHED` → `remote(car).handedOver(pred.view, lastFrameTime)`, drop the predictor,
    `towed = new Towed(car)`; every frame send `towed.poll(now, input)` when it is not null; draw the car from its
    `RemoteCar`, turn the cabin's steering wheel from the local input. `S_DRIVE` (step 6) or `S_RELEASE` ends it.
13. **After every `remote.view(now, out)`**: `pred.keepOff(remote, out)` (a car just handed back is drawn no deeper
    than touching ours; a no-op otherwise).
14. **View flags** (`PhysCar`): `AIRBORNE`, `SHIFTING`, `RUNNING`, `SKID_FRONT`, `SKID_REAR`, `IN_FLUID`, `IN_LAVA`, `CLIMB_BLOCKED`;
    plus `rpm`, `gear`, `steer`, per-wheel compression and spin; horn, lights and doors are bits of `view.input`.
    For your own car read the core's richer outputs from `sim.state()` (slip and surface per wheel, impact, fuel, wear).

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
(Pack-Making-JSON-*). Where the wiki leaves an exact rule open (blink-cycle edges, clamps and scaling, the order inside
variable modifiers, gauge layout and lighting, ambient temperature), the rule was taken from reading IV's source: those
parts of `tools/cars_pack.py` are our own Python written after reading it, with the permission of IV's authors
DonBruce64 and Mr_Mulle (asked by the owner, 2026-12-21; private server only). None of their code is copied. Nobody
reads more of IV's source without asking the owner first.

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
  - `sheets/<id>.jpg`: 8 yaws, top, underside, driver's eye, doors open, lights on, and 8 night tiles (front with
    headlights, rear with lights on, braking, reversing, hazards from the front, and from the
    rear at ticks 2, 7, 12), each labelled with the light kinds that
    are on and their brightness. Night tiles draw IV's flares (camera-facing glow, `flareWidth` × `flareHeight`,
    added on top, faded by how much the flare's axis faces the camera, hidden behind nearer faces).
    Gauge tiles: the dash straight on at idle, at 95 % of the safe rpm and 30 blocks/s, and at night with the
    headlights on (steering wheel cut away; the driver's-eye tile keeps it). Gauges away from the driver (clocks) get
    their own three.
  - `lights.json`: every car's lights by kind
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
| cagouille | Cagouille | classic saloon | 4 + trunk | 18 |
| diplomat | Diplomat | saloon | 4 + trunk | 15 |
| diplomat_estate | Diplomat Estate | estate | 6 | 14 |
| hippo | Hippo | van | 6 | 27 |
| thunderclap | Thunderclap | muscle car | 2 | 12 |
| vandal | Vandal | sports car | 4 | 14 |
| highwayman | Highwayman | convertible | 2 | 22 |
| longhauler | Longhauler | heavy truck (dual rear axles) | 2 | 11 |

- Every colour ships except police variants (their `is_police` constant drives lightbars and sirens).
- Left out: a joke van (loose parts, missing textures), two saloons close to the Cagouille, the fire truck and the bus.

**Sizes:**
- Up front: **1.0 MB** zipped (car.json, binary meshes, part textures, the instrument sheet, sounds.json).
- On demand, one file each: paints 12.4 MB (53–332 KB per paint) and sounds 28.0 MB.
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
instruments/<hash>.png       the gauges' texture sheet (1024 x 1024, one for all of today's cars)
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
  turned by `rot [0, 180, 0]` and mirrored (IV negates a mirrored ground device's rotation, so it still rolls
  forward). Wheel models have their hub on +x.
- **Road wheels are normalised to that convention at build time** (`hub_out`, slot marked `hub_fixed`). Only the
  crocodile breaks it:

  | slot | position | pack data | in IV |
  |---|---|---|---|
  | 1 | rear left | yaw 180, mirrored | back face out |
  | 2 | rear right | no yaw, not flagged | back face out, rolls backwards |
  | 3 | front right | no yaw, not flagged | back face out, rolls backwards |
  | 4 | front left | no yaw, mirrored | hub out, rolls backwards |

  The wiki is the evidence: `isMirrored` only sets the flag and negates the ground device's rotation; there is no
  automatic turn or flip. The wheel parts have no ops keyed on `part_ismirrored` either (checked for all 4 wheel
  types in the launch set). The off-road wheel's rim is the same on both sides (identical UVs), so in IV it barely
  shows. The spin direction does show, and our client must not copy it.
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
  follows the wiki: it starts at 0, `move` y adds, x multiplies, z sets (each amount clamped like an animation),
  `show` gates, `rot` sets the colour. **A light with no active `move` is on at 100 %**. Before this fix the preview
  left such lights dark, which is why tail lights looked off. A part's lights (the pickup bed's brake, reverse and
  rear indicator lamps) read the car's variables.
- Light kinds come from what switches a lamp, not from its name:

  | kind | switched by |
  |---|---|
  | head | `headlight` |
  | tail | the ignition (`engine_magneto`) |
  | tail+brake | dim with the ignition or lights, full when braking |
  | brake | `brake` only |
  | reverse | `engine_reversed` |
  | indicator | turn signals (the thunderclap's tail lamps too: 3 per side, lit one after another in 5-tick steps, then 5 ticks dark) |
  | interior | glovebox and buttons |

  | car | head | tail | tail+brake | brake | reverse | indicator | interior |
  |---|---|---|---|---|---|---|---|
  | quad | 1 | 1 | 1 | | | 2 | |
  | prospector | 2 | | 1 (bed) | | 1 (bed) | 8 (4 on the bed) | 1 |
  | crocodile | 2 | | 1 | 1 | 1 | 2 | 1 |
  | cagouille | 2 | | 1 | | 1 | 2 | 1 |
  | diplomat | 2 | 1 | 1 | | 1 | 2 | 1 |
  | diplomat_estate | 2 | | 2 | | 1 | 2 | 1 |
  | hippo | 2 | | 1 | | 1 | 2 | |
  | thunderclap | 2 | 1 | 1 | | 1 | 8 | 1 |
  | vandal | 2 | | 1 | | 1 | 2 | 1 |
  | highwayman | 2 | | 1 | | | 2 | |
  | longhauler | 3 (roof bar) | 1 | 1 | | 1 | 4 | 1 |

  Two cars have no reverse lamp in their pack: the quad and the highwayman.
- `slots`: `{slot, type, pos, rot?, scale?, mirrored?, inverse_mirroring?, steers?, driver?, after?, spare?, min?, max?,
  part?, ops?}`.
- `parts`: `{key: {ref, type, name, mesh, texture, objects, lights, movement?, ground?, engine?, seat?, sounds,
  modifiers?, folded?}}`.
- `wheels`: `[{slot, pos, part, steers, side, mirrored, radius, width, axle (0 = front-most), dual?: inner|outer}]`.
  The truck's 8 rear wheels are two dual pairs per axle.
- `seats`: driver first. Only slots someone can ride in (`cars_pack.is_seat`): a seat slot with a part (a seat model,
  or IV's built-in invisible seat: the quad's only seat) that stands upright. The Cagouille's and the Diplomat's slot 10
  is not in `seats`: it is the `trunk_seat` below.
- **`trunk_seat`** (cagouille and diplomat only, else null): `{slot, pos, rot, part, lid, lid_var, scale?, after?}`.
  The owner's joke seat (Later owner decisions, item 8). In the packs it is a permanent built-in standing seat
  (`part`, IV's `mts:invisible_standing`) turned by `rot` (-90, 0, -90) so the rider lies in the trunk: `pos` and `rot`
  are the lying pose's frame exactly as the pack gives the slot (slot order Y·X·Z, as for every slot). `lid` is the
  object that opens it and `lid_var` the door variable that turns it (`door_trunk`, 0 closed, 1 open), so the client
  can open the lid while the trunk menu is open. It is never counted as a seat (`cars_pack.is_trunk_seat`: a seat slot
  with a part that isn't upright); the private geometry carries the same object.
- `collisions`: `[{boxes, interior?, types?, after?, ops?}]`.
- `instruments`, `instrument_defs`, `instruments_lit_by`: the dashboard, see "Instruments" below.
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
- **Clamps** (as IV applies them, `cars_pack.clamp_amount`): amount = value × factor + offset. `min` and `max` apply on their
  own, and one that is 0 or missing does not apply: `min: 0, max: 1` only caps at 1, and the amount can go below 0. The
  same rule holds for lights, sound volume and pitch, modifiers and instruments. A modifier's own `min`/`max` (the
  result's range) is a pair: both apply unless both are 0.
- `rot`/`move`: amount with factor |axis|. `rot` turns around `center`
  by the right-hand rule; `move` goes along the axis.
- `scale`: axis direction × amount (factor |axis|), around `center`; a component that comes out 0 counts as 1.
- `show`: visible when min ≤ value ≤ max (`blend` objects fade between them). `stop`: when active, skip the following
  ops until an active `go`.

**Run-time variables** (the client or server provides them; `cars_pack.RUNTIME`):
- driving: speed, velocity, rudder, throttle, brake, p_brake, horn, headlight, turn signals, body_roll, body_pitch,
  acceleration, lateral_acceleration, slip_degrees, turn_indicator, vertical_speed, terrain_distance,
  pitch, roll (degrees), slip (-75 to 75, 75 × the sideways part of the direction of travel: skid sounds start at 2)
- weather and ground: rain_strength, snowfall_strength, (terrain_|ground_)blockmaterial_*
- engines: engines_running, engine_* (running, powered, rpm and percents, gear and shift, h-pattern, reversed, sin/cos,
  starter, magneto, rotation, driveshaft, clutch shifts, backfire and revlimit, badshift, temp, temp_ambient, hours, rpm_safe), with
  `engine_piston` (`piston: [X, Y, offset, crank|cam]`: 1 while the crank is in sector X of Y)
- **engine_temp_ambient must be real** (°C, IV: 25 × biome temperature + 5). Frost builds up below about 6 °C while the
  engine is off and melts above it. The packs read it as `temp_ambient`, a name IV never defines (0 there, so in IV
  every parked car frosts over in 4 minutes, in a desert too); the build points it at the real variable. Unset = 25.
- wheels: ground_rotation(_normalized), ground_angular_velocity (degrees per tick), ground_onground
- per slot: part_ismirrored, part_isonfront, part_isspare, seat_occupied
- doors: door_X(_N)
- other: damage_totaled, electric_power, fuel (0 to 1, the share of a full tank), random, time (the
  world's time of day in ticks), tick, `cycle` (`[x, y, z]`: x ticks off, y on, z off, then again; exactly as IV computes it, on while `x < tick % (x+y+z) < x+y`), and the
  car's own modifier variables
- A part's `parent_X` is the vehicle's X.

**Folded to `const`:**
- `part_present_N`, from what we install
- `config_innerwindows` = 1: the packs' inner glass is on
- everything else = 0: other config switches, cursor and interaction outlines, sirens, the packs' custom switches

### Instruments (dashboard gauges, laid out as IV does)
```
instruments: [{slot, pos, rot, scale, after?, ops?, engine?, instrument: key | null,
               hud: {x, y, scale, panel}}]
instrument_defs: {key: {name, texture, components: [{center: [x, y], scale, tex: [cx, cy, w, h],
               ops?, rotate_window?, extend_window?, move_component?, lights_up?, always_lit?, overlay?,
               text?: {var, factor, offset, format, pos, scale, align, color}}]}}      (`tex` or `text`, never both)
instruments_lit_by: "headlight"
```
- 44 slots on the 11 cars, 42 filled, 8 different gauges (speedometer, fuel, rpm, clock, temperature in C and in F,
  gear, volts). Two of the Prospector's slots ship empty (`instrument: null`). None of the installed parts has gauges.
- **Slot transform:** `after` object · slot `ops` · T(pos) · R(rot) · RotY(180) · S(scale / 16). After it, 1 unit is a
  gauge pixel, x right and y **up**.
- **A component** is a w x h quad centred on (`center.x`, -`center.y`), scaled by its `scale`, textured with the w x h
  pixels around (cx, cy) of the sheet (y down). Draw components in list order. IV puts them only 0.001 / 16 blocks
  apart, which z-fights: use the decal offset with layer = component index.
- **ops:** `show`/`stop`/`go` as everywhere.
  - `rot`: angle = -(value · axis.z + offset, clamped) degrees about the axis towards the viewer (growing = clockwise),
    around `center` + the op's `center`. With `rotate_window` the texture window turns, not the quad.
  - `move`: in sheet pixels. Shifts the texture window; with `extend_window` it moves only the window's edge on the
    axis' side; with `move_component` (and for text) it moves the drawn thing.
- **text:** `value · factor + offset` through the Java `format`, 1 unit = 1 font pixel, top of the glyphs at `pos.y`,
  `align` around `pos.x`.
- **Light:** `lights_up` components are full bright while `instruments_lit_by` is on and `electric_power` > 3;
  `always_lit` always; the rest take the world's light. `overlay` = a blended pass (none today).
- `engine`: the engine number the gauge reads (`engine_rpm_2`...); absent = 1 (no car of ours sets it). `hud` is IV's flat HUD, unused by us.
- **Variables the driving code must supply for the gauges:**

| variable | unit | dial |
|---|---|---|
| `speed` | blocks/s | 0-40, 6 degrees each |
| `engine_rpm`, `engine_rpm_safe` | rpm (safe = the engine's `maxSafeRPM`, start of the red zone) | 0-6000 |
| `fuel` | 0-1 | E to F |
| `engine_temp` | C, also for the F gauge (only its printed scale differs) | 0.5625 degrees each |
| `electric_power` | volts (12 = full; over 3 lights the dash) | |
| `engine_gear` | -1 R, 0 N, 1... | window shift, 40 px per gear |
| `time` | world time in ticks | both clock hands |
| `engine_hours` | hours | text |
| `odometer` | computed by the car's own `modifiers` from `speed`; **persist it** per car | text |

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
- `bbox {min, max}`: what is really drawn at rest, body plus every installed part (wheels included). Rest = every
  variable 0: doors, hood and trunk closed, nothing animated in. Counted triangle by triangle
  (`cars_pack.drawn_triangles`): an object hidden by a visibility op at those values is left out, and so is every
  triangle whose texture is transparent there (alpha < 26, the cut-out) in **all** the paints we ship. That removes
  the parts that only show on the police variants we leave out (light bars and their roof mounts, the siren button)
  and the snow chains, which stay transparent until a part changes their texture. Untextured windows count.
- `bbox_body`, `bbox_wheels`: the same, split into everything but the road wheels, and the road wheels alone.
- `centre_offset`: model origin → `bbox` centre
- `wheels`: `[{slot, pos (hub centre), radius (= IV ground height × scale / 2), width, steers, steer_ratio (wheel angle
  per unit of rudder, from the slot's rudder op; −1 = rear steer the other way), side, axle, dual?}]`. A dual pair
  becomes one physics wheel with tyres = 2 (A).
- `seats`: `[{slot, pos, driver, eye, dismountPos?, seat_part?}]`, driver first.
- `trunk_seat`: car.json's `trunk_seat` unchanged (null on cars without one).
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
classic sedan `cagouille` (4 seats; the quad if iron is short). **Obvious dream cars:** the
sports car `vandal` and the muscle car `thunderclap`. Seat counts are the models' own (B's survey); seats are priced
per seat, so bigger cars cost a little more leather and wool.

| Car (id, `client/cars.json`) | Kind | Tier | Price vs tier | Seats | Road / grass top speed (b/s) | Climb | Health | Ram × | Character |
|---|---|---|---|---|---|---|---|---|---|
| `quad` | quad (ATV) | 1 | chassis + body at half price | 1 | 18 / 17 | best | 30 | 0.7 | cheapest first vehicle, nearly as fast off-road as on |
| `cagouille` | classic sedan | 1 | t1 | 4 + trunk | 22 / 16 | normal | 40 | 1.0 | **the first car**: four ride, fine on roads |
| `crocodile` | jeep | 1 | t1 + 2 iron | 2 | 20 / 18 | best | 45 | 1.0 | the off-road starter |
| `prospector` | off-road pickup | 2 | t2 | 2 | 25 / 22 | best | 65 | 1.2 | goes anywhere fast |
| `diplomat` | sedan | 2 | t2 | 4 + trunk | 27 / 19 | normal | 60 | 1.0 | quick road car for a group |
| `diplomat_estate` | station wagon | 2 | t2 | 6 | 25 / 18 | normal | 60 | 1.0 | the most seats on a road car |
| `hippo` | van | 2 | t2 | 6 | 23 / 18 | normal | 70 | 1.2 | the party bus |
| `highwayman` | convertible | 2 | t2 | 2 | 27 / 18 | normal | 50 | 1.0 | open top: its occupants can be hit (and shot) |
| `thunderclap` | muscle car | 3 | t3 | 2 | 30 / 17 | poor | 80 | 1.1 | fastest off the line (0→top 3.0 s) |
| `vandal` | sports car | 3 | t3 | 4 | 30 / 16 | poor | 75 | 0.9 | fastest through corners (best grip) |
| `longhauler` | heavy truck | 3 | t3 + 1 iron block | 2 | 22 / 19 | good | 120 | 1.5 | slow to speed up, toughest, rams hardest |

Climb: best = takes 1-block steps and 45° slopes (stair flights), slowly; good = 1-block steps; normal = slab roads and 30° slopes;
poor = slab roads only. Stair flights: only "best" (owner: keep it real). Grass/dirt are "off-road"; sand, gravel, snow ×0.85 of that; road blocks (below) give the road speed.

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
| Car menu (fuel, radio dial, seats, trunk) | R (the driver's guns are off; passengers can shoot) | button | X |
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

## Owner decisions on the survival design (2026-12-21)
All seven questions were answered by the owner; these are decided, not proposals.
1. **Stairs: keep it real.** No stair assist. Only the three 4×4 off-roaders (`quad`, `prospector`, `crocodile`) climb a
   45° stair flight, slowly; every car drives slab roads (1 up per 2 blocks). Road cars stall or ground out on stairs,
   safely. One-time hint when a car stalls on a slope too steep for it: "build hill roads from slabs".
2. **Pre-generate 3,000 blocks around spawn before cars go live: yes.** An ops step run by the owner on the homelab
   (Chunky, ~1 GB, ~35-40 min with nobody online); it goes on the cars go-live checklist. Workers never run it. The
   chunk-ahead governor still covers land beyond it.
3. **Shooting from cars: passengers only, never the driver.**
4. **Trunk: yes, 9 slots, anyone can open it** (a thief can empty it). Dupe-safe like the mailbox's parcel; its
   contents travel with the car item on pickup and are part of the registry's generation rules.
5. **Up to 3 placed cars per owner.**
6. **Owner-only pickup**, and the owner gets a one-line note when someone else starts driving their car.
7. **Car radio: listen only.** Talking needs a hand radio, as before.

### Later owner decisions (2026-12-22)
8. **The trunk seat stays, as a joke seat** ("trunk seat is funny keep it"). The two sedans `cagouille` and `diplomat`
   have a hidden place in the original packs where a rider lies in the closed trunk. They are **4 seats + trunk**.
   - The pack lists it apart from `seats` (`trunk_seat`), so seat counts, seat choice by click and "is the car full"
     never include it.
   - Getting in: a "Climb in" button in the trunk menu (the tenth slot), for anyone, when it is free. Getting out:
     sneak, always, by oneself; the rider is put down behind the car (or the nearest free spot). Nobody is ever
     trapped: pickup, a wreck, the void rule and a server stop all put the rider out like any passenger.
   - Inside: the rider lies down, first person only, and sees the dark trunk. No items, no shooting. While anyone has
     the trunk menu open the lid is open: light comes in, and everyone sees the rider. With the lid closed the rider
     and their name tag are not drawn for others (a stowaway).
   - The 9 storage slots and the rider coexist; the menu shows who is in there.
   - One-time hint the first time someone climbs in.
9. **A car's ground shadow is always drawn** ("car shadows are fine"), whatever the Entity Shadows option says (the
   client's fast defaults turn that option off for everyone).
10. **Real car names** (2026-12-21): players see the packs' real names in game only, from private (gitignored)
    files; every tracked file uses the neutral ids and names. A test enforces it.
11. **Reading the mod's source** (2026-12-21): the authors allowed our own reimplementation of a few exact animation
    and gauge rules after reading their source (§ Pack). No further source reading without asking the owner first.
