# Cars — plan (post-launch work)

The why and the candidates are in `docs/CARS-RESEARCH.md`. This file covers how cars are built. Owner decisions
(2026-12-21): the detailed Immersive Vehicles look (its authors allowed private-server use: assets stay in a private,
gitignored pack behind the login, never republished, always credited); simple fuel; tyre wear and repairs as the
only upkeep; top speed near elytra cruise; roads make cars faster. Tracked files use neutral car ids only: the ids
in `client/cars.json` (quad, prospector, crocodile, cagouille, diplomat, diplomat_estate, hippo, thunderclap, vandal,
highwayman, longhauler). Players see these names too, everywhere (owner 2026-12-29; `CarNames`).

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

**Units: g = 16 m/s² (`CarSpec.gravity`, Minecraft's fall feel), 1 block = 1 m.** Divide accelerations by 16, not
9.8, for "g". Lean, lateral and braking inputs in m/s² reach about 14-20 (a road car's tyres hold 0.95-1.25 g).

**Surface grip (`Surfaces.standard()`, × the car's tyre μ; owner: roads clearly faster, in a corner too; 2026-12-22)**:
road 1.00, ground 0.95, stone and planks 0.90, dirt 0.76, grass 0.72, gravel 0.66, sand 0.58, mud 0.50, snow 0.45,
ice 0.18. Grass, dirt, sand, gravel and mud were 0.85, 0.85, 0.65, 0.75 and 0.55. Grass at 0.65 was tried and dropped:
grass launches got 0.4-0.6 s slower to 10 b/s and turn-in 18 % duller. At 0.75 the prospector still cornered at 0.85 of
its road figure. Rolling resistance (road 0.012, grass/dirt 0.030, gravel 0.045, snow 0.050, sand 0.080, mud 0.090)
only costs coasting and fuel: the off-road governor (`offRoadTopSpeed`, about 0.82 of the road top for every tier,
sand/gravel/snow ×0.85) is what makes roads faster flat out. The block → surface map is `cars/net/CarBlocks`
(grass_block, moss, podzol, mycelium, nylium → grass). The most lateral in a steady turn is measured by holding the
speed and winding to full lock (`CarsTest`/`RealCarsTest.roadsCornerClearlyFasterThanGrass`). Every car whose tyres
limit it on a road is pinned at grass ≤ 0.85 × road. Pack geometry: road 0.99-1.24 g, grass 0.61-0.89 g, ratio
0.62-0.82. Four cars are held below their tyres by something else and corner about the same on both:
- the pack's quad: 15° lock, 0.48 / 0.46 g;
- the crocodile and the hippo: their lock, 0.84 / 0.80 g and 0.57 / 0.55 g;
- the truck: rollover assist 0.84 g, 0.79 / 0.74 g.

At full lock and full throttle every car still turns a clean circle on grass. It runs wider at the grip limit
(understeer), and traction control stops a rear-drive saloon from powering round. The diplomat that pulled 0.90 g on
live grass had grass's old 0.85 grip, so the lookup was right; it now holds 0.79 g at most. On grass, pack diplomat:
- 10 b/s in 1.95 s (1.60 before, 1.30 on a road);
- braking from 18.7 b/s in 12.9 m (11.2 before);
- yaw rate in keyboard full-lock taps at 12 b/s 0.52 rad/s (0.58 before, 0.65 on a road).

### Determinism

The client (TeaVM → WasmGC) and the server (HotSpot) must reach bit-identical states, so the step uses only
IEEE-exact operations: `+ - * /`, `Math.sqrt`, `abs`, `min`, `max`, `floor`, `signum`. No `sin/cos/tan/atan/exp/log/pow`
(a source-scan test enforces it), no `fma`, no `float`, no `HashMap` iteration in the step, no threads, no reflection.
Setup-only trigonometry (`Quat.fromYawDegrees`) uses `StrictMath` and runs on one side; the resulting state travels
as exact bits. Specs travel as exact bits too (`CarSpec.encode()`), so both sides hold identical numbers.

Browser-equal rules (measured JVM against the built client, 31 operations; four differ in TeaVM, so the car code
never uses them; `SourceRules` scans cars/physics main in `DeterminismRulesTest` and cars/net main in the netcode's
tests, and fails on any of them):
1. **No unary minus on a non-literal.** TeaVM emits `0.0 - x`, which is +0.0 for x = +0.0 where Java gives −0.0
   (`Quat.fromYawDegrees(0)` differed in one zero). Write `M.neg(x)` (= `0.0 - x`, overloads for float/int/long) so
   the JVM takes the browser's result. Number literals (`-1.5`) are constants and fine.
2. **No `Math.round`.** TeaVM rounds halves away from zero (−2.5 → −3) and gets 0.49999999999999994 wrong. `M.round`
   is Java's definition computed exactly (floor, then `x − floor(x) >= 0.5`, exact for every finite double; NaN → 0,
   saturating), equal to `Math.round` on every awkward input and 400k random ones (`DeterminismRulesTest`).
3. **No `Double.isInfinite` / `isNaN` / `isFinite`.** TeaVM's isInfinite is true for NaN. `M.finite`, `M.nan`,
   `M.infinite` use only `==` and `!=`, which agree with NaN on both sides.
4. **No NaN reaches a comparison.** javac compiles `a < b ? X : Y` as compare-then-branch and TeaVM folds it into one
   wasm comparison, so with a NaN operand the browser can take the other branch (`<, <=, >, >=`, either direction;
   `==` and `Double.compare` are equal). So non-finite values are refused at the door, with `==`/`!=` only, before
   anything compares them: state (`CarSim.substep` → `finite()`: every NaN/±∞ field back to a safe value, then
   `bound()` clamps finite numbers; `CarState.sane` for decoded states), input (`CarInput.of`: NaN/±∞ → 0, clamped to
   −1..1 before rounding, so a huge value can't wrap), push vectors (ignored when not finite), specs
   (`CarSpec.validate` visits every field). Test: every state field poisoned with NaN/±∞ in turn steps to a sane state,
   identically twice.
5. Trigonometry, exp, log, pow and degree conversions only in the named setup-only methods (`Quat.fromYawDegrees`,
   `Quat.axisAngle`, `CarGeometry`), one side, by design.
6. **No `Math.IEEEremainder`, not even for a picture**: TeaVM cuts its quotient off instead of rounding it, so −0.08 rad asked as 6.2 stays 6.2.
   Other people's cars left the road at every bend that crosses ±180° (found in the first race between two real browsers, 2026-12-30; no JVM
   simulation can show it). `M.halfTurn`; `NetRulesTest#nobodyAsksForTheIeeeRemainder` covers the client overlay too.
What a picture may use differs in value as well: `LibCheck` asks every library function in use about 49 awkward numbers (11,900 answers), and plays a
recorded race at 300 ms through `CarClient`; `test_car_determinism.py` compares browser and JVM (the race: the same to 10⁻¹³ blocks) and holds the
list of differences with the reason each does no harm. `LibCheckTest` fails when a function in use isn't in the table. After a change of the wire or
the netcode's messages, record the race again (`LibCheckTest`, `-Dcars.record=true`; the public car shape only).
Equal and allowed: `+ − × ÷`, multiply-add (no fusing), sqrt, abs, min, max, floor, ceil, signum, casts, `==`,
`Double.compare`, bit conversions, int/long arithmetic. The rewrite (82 unary minuses, 7 rounds) moved no golden: no
golden state ever held a −0.0 (checked with a hash that folds ±0.0 together, before and after: identical).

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
  Upshifts under power hand the drive over (see "Upshifts keep their drive"); other shifts rev-match. Rev limiter,
  automatic gearbox from road speed with kick-down. Holding the brake at a standstill
  engages reverse; the pedals swap in reverse. Once driven, it creeps at walking pace with no pedal (see "Idle creep"). The three 4×4s have an 11:1 crawler first gear under an eight-speed box (see "The 4×4s' gearbox") and `driveLock` 1; the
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
  in 8 s, its tyres saturated sideways: honest, not held). FIXED (quad under the truck's tail): with true cylinders
  the quad's nose fitted under the generic truck's cargo floor (its box body is all cabin, nothing at axle height
  under it), pushed on the cargo box high up and wheelied against it, its hull nose then hitting the underside: two
  contacts taking turns, 81 sign changes of stick-slip. The pair's hull now runs the body's whole length (a chassis
  and rear underride bar; the real geometry's hull already did, from 0.31 up); no other car's hull changes. Pin
  (`aQuadFlatOutIntoAParkedTruckComesToRestAgainstIt`): over the last 5 of 8 s flat out, pitch 0.130..0.131 (the
  front squats up under the push), the push per tick constant (−582 N·s), the quad moves 0.013; the steady-push pin
  asserts 0 sign changes for it again (the truck moves 0.04 blocks in 10 s). The push pin also asserts that the contact never adds energy (0 J in every case). OPEN (wave-3 tuning): quad vs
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
- **Hull floor from the body shell (`floor`)**: the pack's per-car `floor` (how low the lowest 0.25 block² of the body
  object's underside reaches: no engine parts, axles or wheels) is the hull's floor; the 0.1 clamp is gone (nothing
  needs it: the lowest is the vandal at 0.15). Clearance at rest above the tyre bottoms, real geometry: quad 0.375
  (was 0.313), cagouille 0.250, crocodile 0.313, prospector 0.378 (0.300), diplomat and estate 0.253 (0.100: bbox_body's
  min was the engine's sump drawn under the pan), hippo 0.319, highwayman 0.235 (0.226), thunderclap 0.261, vandal
  0.152, longhauler 0.313. Slab road, kerb, slab-edge, wall and stairs tables for all 11: no car changes class (every
  can/can't climb result holds); diplomat on the slab road 1.7 s (1.8), its slab-then-block clearance 0.23 (0.42),
  highwayman into 45° stairs stops at y 0.3 (0.0). The quad into a one-block wall at 15 and 17 b/s now stands on
  its nose (an endo, up 0.42 / 0.30 at the worst) and drops back onto its wheels: allowed for the quad at speed (short
  and tall, real quads do), asserted to end upright; cars keep min up > 0.6. Goldens unchanged (the determinism
  scenarios use the built-in specs).
- **Real hull from bbox_body**: CarGeometry takes the hull's extent and roof from the pack's `bbox_body` (what is
  drawn at rest, without the road wheels); before `floor`, its min was the floor (min 0.1). At rest, real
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
- **Tyres break loose (no torque sink)**: the tyre's secant solve stops at the curve's peak "for the saturated branch",
  but rho stayed below 1, so that branch never ran: drive torque between one and two times the tyre's peak torque simply
  vanished (measured: a rear wheel held 2936 N·m against µN·R 2238 for seconds at slip 0.12, never spinning up).
  Every car's wheelspin was flattened by it. Now the wheel spins up by the excess (explicit, as in the saturated
  branch). The clutch's take-up torque counts the car's mass behind the driven wheels only while their tyres grip
  (faded out between one and two peak slips), so a sliding wheel is never flung past the engine's speed (the quad's
  wheels swung 0.5 ↔ 44 rad/s tick to tick against a parked car). What a player feels: a car without traction
  control (the quad), flat out, chirps its tyres for ~0.1 s as the clutch takes up after the 1-2 shift (peak slip
  5.8 m/s, was 0.4; the pull-away itself barely slips and its speed trace is unchanged); cars with traction control
  launch as before (slip 0.3-1.7 m/s). 0→top times, top speeds (±0.05), grass/sand and
  braking distances are unchanged for all 11 (table below), as are the wall, stairs and slab tables; HandlingTest's
  handbrake-turn and slalom pins hold. Pin: `EngineTest.withoutTractionControlAFullThrottleLaunchSpinsTheWheels`.
- **Traction control caps torque, never cuts to nothing (one rule for every car)**: from the encoded state only, the
  grip estimate (Σ µ·surface·wear·load·R·along of the driven wheels on the ground; along = √(1 − sy²), never under 0.2, is
  what the friction ellipse leaves along the car after the tyre's lateral slip sy, so a cornering tyre gets less) caps the clutch's torque, and once the
  clutch is engaged or locked the engine's torque too (the clutch still closes on time). It goes from the tyres' peak
  at tcsSlip down to half of it at 2 × tcsSlip: below a sliding tyre's force (slideRatio 0.72), so a spinning wheel
  always comes back into grip. (Fading only to the sliding level held a spinning wheel spinning for good: two sedans
  crashing nose to nose from 3 blocks, 100 % against 60 %, stood off on spinning wheels, 1.3-2.3 blocks in 8 s; now
  the stronger car wins 29.4 / 27.8 / 26.9 blocks from touching / 3 / 16 blocks apart,
  `theStrongerPedalWinsANoseToNoseShoveFromAnyStartingGap`. Goldens moved: slalom, drift, jump, crash.) Before: (1) the cap applied only above
  the clutch's full-engage revs, so in a stall shove the car at its stall revs (~1650) passed 403 N·m, above its grip,
  while the other was held at 305: the shove went to whichever car sat below 1800 rpm; (2) the slip cut took the drive
  to zero, the wheel snapped loose again within a substep, and a car shoved sideways into its door stood for seconds,
  the cut chattering. Launch slip, the clutch locking in first gear, and holding slip through the shifts are pinned
  (`EngineTest`).
- **Traction control is no limit cycle (shudder study, 2026-12-22)**: the tier-2 sedan, the diplomat and the truck, per
  substep, flat out from rest to third gear, out of a tight corner, on grass and on sand, and the netcode's 25 s honest
  drive, against the core before the tyre fix (e8140bb). Away from shifts and pedal changes (0.3 s either side), the
  largest 0.5 s peak-to-peak of longitudinal acceleration is 0.9-5.5 m/s² at about 1 Hz in every case on both cores:
  the car settling into its pull, not a cycle. What is left above that, after a 100 ms moving average, is at most
  0.68 m/s² (the diplomat on sand; 0.45 before), the truck 0.03-0.15. No 10 Hz content, no cycle: no hysteresis or lag
  needed. Pinned (EngineTest.fullThrottleNeverShudders): under 1 m/s² for those cases. The study found something else.
  The honest drive's full-throttle slalom spun the tier-2 sedan and the diplomat round (forward speed down to −4.7 and
  −3.1 m/s, 19.5 and 17.9 m/s² swings). Before the tyre fix the torque sink had hidden that: the diplomat already
  stalled to 0.1 m/s there. Traction control now credits each tyre only the grip the ellipse leaves along the car.
  They keep 14.6 and 13.6 m/s through the slalom; pinned, over 8 m/s. Launch, top speed, grass, sand, braking, twin
  and head-on tables unchanged. Diplomat on diplomat, nose on the door at 0°: out in 6.2 s (5.35 s before), the
  door bound now 7 s. New goldens: slalom, drift, jump, crash, truck. Plots: osc-<car>-<case>.png in the work scratch.
- **A car stuck in a ravine or on its roof sleeps, stays still and wakes calmly (stuck-car pins, 2026-12-22)**: the
  saloon, the quad and the truck, on the built-in specs and on the pack's geometry, driven nose first into a trench 1
  block wide and into one a little narrower than the car is long (it wedges), dropped nose down from 3, 10 and 30
  blocks (upright and rolled 90°), and dropped on the roof and on the side into a 2-wide gap (`CarsTest` /
  `RealCarsTest.aCarStuckInARavineOrOnItsRoofInAGapSleepsStillAndWakesCalmly`). Left alone every one sleeps, within
  6.1 s at most (the truck nose down from 30 blocks; bound 8 s). It then holds its exact state, never sits deeper in a
  block than 0.01 at rest or 0.05 at any point, and gains no more than 3.7 J/kg back after its first second down (bound
  5). Floored while stuck it stays within top speed, a 2-block rise and driving's energy. What kept cars moving, all
  fixed in the core (the sleep threshold is unchanged): (1) the push-out took a box out sideways through a block's face
  where its top was open and nearly as shallow, and at the next step took it out upwards: the two pushes alternated and
  the truck, hung over a 1-wide trench, bobbed 3.5 mm at 2 Hz. A body box now leaves over the open top when that is
  within 0.1 of the side. A box pushed back against the first face it met, squeezed between two walls, rides out over
  the open top. (2) A wheel moving away from the ground kept creeping compression in at 0.5 m/s (the gentle rise onto a
  step), so the spring built force as the car rolled away and pushed it on: a quad resting on its side, its tyres
  brushing the floor, rocked forever, gaining 37 J a swing. Creep now falls by the wheel's speed away from the ground.
  (3) Earlier in the work: probes standing on cells inside a block, a grazing axis standing on the ground, phantom
  contacts against blocks under blocks, wheel loads and the anti-roll bar faded from 0.3 to 0.2 of axis-on-ground, and
  push-out run to 6 rounds with a rotational correction. The validator's penetration query leaves the simulation
  bit-identical (pinned). **The righting rule: `CarState.offItsWheels()`**. It holds once the car has been still for a
  second without a loaded wheel on each side, at any angle: on its roof, on its side, or jammed on its side in a gap at
  47° (built-in truck: `overturned()` false), or nose down in a ravine (a wheel whose axis lies 72° or more off the
  ground's normal is fading out and does not count). Asleep it keeps its answer. The server worker's ravine placement
  (cagouille, pitch 80 over a 2×9×3 ravine at x 1410, ground y −60) rests bit-identically over 6 drops, with and
  without the validator's query between ticks, on both geometries (`theServersRavineDropRestsTheSameEveryTime`). A parked or driven car never reads it
  (`offItsWheels` is the spare double in the exact state, so the state is still 307 bytes; pinned by
  `offItsWheelsIsTheRightingRule`). A car off its wheels that is then driven can scrabble back onto them. What
  moved, against e4930a4, across all 11 cars:
  - **Wall crashes:** at 15 b/s and at top speed, min up is now 1.00 for every car. It was 0.71 and 0.76 for the quad, 0.96 to
    0.99 for some others. On the old core the front spring climbed the wall's top as the car bounced back, wheelying the quad
    half a block up. The peak height reached is 0.14 for the prospector at 15 b/s (was 0.03) and 0.07-0.08 for the crocodile
    (was 0.04).
  - **Stairs at full throttle, where each car stops:** cagouille 0.5 (was 0.2), estate 0.2 (0.1), hippo −0.1 (0.0),
    thunderclap 0.5 (0.8), vandal 0.4 (0.8). The highwayman tops a class-1 step in 1.5 s (2.0).
  - **Slab hill:** the truck's nose and belly touches come at 8.2 and 7.9 b/s (8.8 and 8.6).
  - **Slab road:** the hippo's slab-at-60° jolt is 0.0 (0.1), and the shoved truck on the slab road moves 8.42 (8.43).
  - **Unchanged:** car-vs-car (shove, head-on, nose on the door) and the kerb tables. New goldens: jump and truck.
- **A small engine turns a small flywheel (2026-12-22)**: the server's bot reported a quad doing 4.3 m/s after 4 s of
  full throttle. In the core the pack quad did 2.6 m/s at 1 s, 4.5 at 2 s, 7.2 at 3 s, 12.0 at 4 s. Its first gear
  gave 2.1 m/s², less than its third. The cause: `fitStartGear` raises a weak engine's first gear for the start grade
  (the pack quad: 11 × 6.27). Every car carried the saloon's 0.18 kg·m² flywheel, which through that ratio weighed 12
  quads (crocodile 2.0×, prospector 1.6× its mass). The simulation now bounds the flywheel at 0.4 of the car's mass
  reflected through first gear. It bounds engine braking at 0.3 g through first gear: through the quad's ratio the
  saloon's 60 N·m held it on a 45° flight. Pack quad on grass now: 10 b/s in 2.25-2.5 s, 12 b/s at 2.75 s. The rest of
  the bot's gap is outside the core: the core matches the bot's 4.3 m/s at 1.9 s. Diplomat, highwayman, thunderclap
  and vandal are unchanged: under the bound. Goldens: stairs and truck. Tests changed:
  - `withoutTractionControlTorqueBeyondTheTyresSpinsTheWheels`: the quad's wheels spin flat out on ice (4.25 m/s), and
    its 1-2 shift no longer chirps on a road (0.13 m/s; the old 5.8 m/s chirp was the flywheel);
  - the off-roaders' stair coast-down starts with a driver in and the front wheels over the edge (the quad used to
    roll there on the flywheel).
- **Upshifts keep their drive (2026-12-22)**: an upshift opened the clutch for the whole shift time (0.25 s on every
  car), so every full-throttle upshift had 0.2-0.25 s of zero or slightly negative acceleration (-2 to -21 % of the
  gears either side; pack cagouille 1-2: 5.9 m/s² before, 4.0 after, -0.2 in between). Now it works like a
  dual-clutch or an automatic: the new ratio's clutch takes up slipping at the engine's torque, so the wheels keep it,
  and the engine's own torque is cut back just enough that its revs fall to the new gear's by the end of the shift
  (the flywheel never dumps into the tyres as a kick or a chirp). Lifts and downshifts still open the clutch and
  rev-match. Shift time by class: thunderclap and vandal 0.12 s, quad 0.15, the rest 0.20, truck 0.35. Kick-down now
  drops to the lowest gear whose revs stay under 85 % of the upshift point (it only went down below 45 % of it before,
  so a car floored at 3000 rpm in third pulled from third). The generic tier sedans keep their torque and their 0→top
  targets follow them (supervisor's ruling: the netcode's bars hold for the tier-2 sedan as tuned, and fail with its
  torque refitted to 1.65 or less): tier 1 6.0 → 4.9 s (measured 4.85), tier 2 4.5 → 3.6 s (3.55), tier 3 3.5 s
  (3.3). The pack cars are recalibrated to their 0→top anyway. Lowest 50 ms acceleration across each upshift as a share of the mean of the
  gears either side, pack geometry, before → after:
  - cagouille 1-2 -4 % → 74 %, 2-3 -8 % → 89 %; diplomat -3 → 92 %, -6 → 89 %; thunderclap -2 → 93 %, -3 → 92 %;
  - quad -3 → 79 %, -6 → 76 %, -21 → 90 %; truck -3 → 75 %, -6 → 79 %, -10 → 78 %.
  - Feel (pack, 10 b/s road/grass, s): cagouille 2.20/2.80 → 2.10/2.65, diplomat 1.30/1.95 → 1.35/2.05 (its torque
    recalibrated down for the same 0→top), thunderclap 0.85/1.25 both, quad 2.35/2.50 → 2.00/2.10, truck 1.90/2.25 →
    1.85/2.15.
  - Pin `EngineTest.upshiftsUnderPowerKeepTheDriveAndDownshiftsMatchTheRevs` (built-in cagouille, diplomat,
    thunderclap, quad, truck): across every full-throttle upshift the 50 ms acceleration stays ≥ 0.6 of the mean of
    the gears either side (measured 75-114 %), rpm under the redline, driven-tyre slip under max(1, 1.1 × the slip
    before the shift); kick-down from third pulls harder than the cruise within 0.5 s and drops a gear wherever one
    fits; braking to a stop from flat out downshifts under the redline. New goldens: all seven.
- **`climbBlocked` means a climb the car can't make (2026-12-22)**: it was set flat out and stalled on any impact
  or touch, so a plain wall raised the server's "too steep for this car" hint. Narrowed in place (no second flag):
  stalled flat out with the nose up more than 14°, or pressed against a step or high-centred on one; not when
  anything solid stands 1.5 blocks above the car's ground just ahead of its nose (a block and a slab: no car climbs
  that). Pin `TerrainTest.climbBlockedMeansAClimbTheCarCantMakeNotAWall`: thunderclap at a 1-block step 40 of 40
  ticks, at a 2- or 3-high wall 0; the quad at a 2- or 3-high wall 0. The stairs pin still sees it on a flight.
- **Steering lock and the roll-stability cap (2026-12-22)**: the steering lock is the physics' own (`Cars`), not the
  pack's max_steering_angle (its model's); the client draws the front wheels at `CarState.steerTan[i]`, the physics'
  real angle per wheel. Quad, crocodile, hippo and truck: lock tan 0.70 (35°), `steerSpeedRef` 18 (truck and hippo
  too). The rollover assist (for a car whose static tip-over limit, half-track over CoM height, sits below its tyres:
  limit 0.85 of it) capped the lock's kinematic lateral (v² tan / L); the tyres' understeer made that 40 %
  conservative (the pack quad pulled 0.48 g at a 0.81 g cap: an 8.4-block circle at 8 b/s). It now works like a real
  roll-stability control: (1) the kinematic cap divided by the understeer the car has shown in the turn it is making
  (speed × yaw rate over the kinematic lateral, learnt over ~1.5 s once the turn pulls half the limit, forgotten
  when the wheel turns the other way: `CarState.rollLearn`, encoded in the spare slot, still 307 bytes); (2) on what
  it pulls: steering further into the turn slows near the limit, holds at it, eases back above it (a proportional cap
  on the steering rate). `CarState.rollCapped` (output) says it held the lock back.
  - Pack circles at full lock (radius blocks, road / grass): quad 3 b/s 3.9 → 3.3, 8 b/s 8.4 / 8.7 → 4.9 / 4.9
    (0.82 / 0.79 g); crocodile 3 b/s 7.9 → 6.7, 8 b/s 10.2 → 7.9; hippo 9.5 → 8.1, 12.3 → 9.6; truck 8.3 → 7.2,
    10.3 → 8.0.
  - Most lateral, pack road / grass: crocodile 1.21 / 0.87 g (0.72), hippo 1.00 / 0.72 (0.72; was 0.57 / 0.55),
    prospector 1.17 / 0.88 (0.76), truck 0.85 / 0.78 (0.92, at its cap), quad 0.83 / 0.83 (0.99).
  - **The quad corners about the same on road and grass, as intended**: its tip-over cap (0.81 g) sits below its
    grass grip (0.72 × 1.25 = 0.90 g); making road better would mean cornering closer to tipping.
  - Pin `HandlingTest.theRollCapNeverRollsACarOnFlatGroundAndNeverHunts`, every car on road and grass: a step to full
    lock at top speed, full-lock flicks (0.5 s each side) at 8, 14 and top speed, lift-off mid-corner at 14 and top,
    the handbrake mid-corner: never rolls; smallest wheel-load margin (the lighter side's share of half the weight):
    quad 0.40, cagouille 0.33, crocodile 0.26, prospector 0.22, diplomat 0.29, estate 0.27, hippo 0.12 (flick at 14;
    0.13 before, 0.03 with the measured-lateral cap alone), highwayman 0.34, thunderclap 0.28, vandal 0.38, truck
    0.16; no lock reversal over 0.01 while the wheel is held. Kerbs, slabs and car hits may still roll a car.
  - **Slopes, reversing, slides, the wheel loads (2026-12-22, the supervisor's condition for final physics)**: the pin
    now runs on the built-in specs (`HandlingTest`) and on the pack's geometry (`RealCarsTest`, which skips without
    the private file), with a bar of margin > 0.05. It also covers full-lock flicks while braking hard at 14 and top
    speed (the car stops, then reverses at full lock), and, for the tall ones (hippo, truck, crocodile), a step to
    full lock at 8 b/s on a 1-in-6 side slope, turning up it and down it. Four holes showed up, all fixed in the cap:
    (a) a slope's lean: the limit is now a rigid car's tip-over on that slope, (ssf cos φ − sin φ) / (cos φ + ssf
    sin φ) g × 0.85, with φ taken from the wheels' contact heights across the heading (block tops are flat, so the
    normals never show a slope); (b) a soft car's lean and sway: (3) a third cap on this step's wheel loads, so
    steering that would put the light side further inside eases back below 0.3 of its half, holds at 0.3 and is free
    above 0.45 (the steering block now runs after pass 2: steer is read only from the drivetrain and the tyres on);
    (c) reversing: the trailing steered wheels swing the car past the lock's lateral about 2× (a reverse flick at
    7.5 b/s pulled 14 b/s² on a lock good for 8), so the limit falls to 0.4 between 5 and 7.5 b/s backing up, and
    in reverse the understeer is learnt from a quarter of the limit, not half (parking keeps the whole lock: pin
    `parkingInReverseKeepsTheWholeLock`, built-in and pack, ≥ 90 % of the lock at 3 and 4 b/s for the saloon,
    quad and truck; at 6 b/s the pack quad holds 79 %, radius 4.3 blocks, 3.7 before); (d) the slide exemption
    gives full lock only when countersteering going forward: into the turn the cap holds (a tall car sliding down a
    slope steered itself over). Both apply only to the cars with a roll limit; the low cars are untouched. The cap
    is off once the car is on its side. Goldens drift and truck moved.
  - **Handbrake turns (2026-12-22, item 5)**: the handbrake's torque per wheel is the spec's or enough to lock the
    wheel it carries at rest, whichever is more (1.3·µ·N·r, N from the two-axle lever); a fixed 4000 N·m couldn't
    lock the pack's bigger, heavier cars (the thunderclap's rear tyres carry 6100 N·m: it turned 37° on a 0.6 s
    pull at 14 b/s). The parking brake uses the same torque. Pin `theRearHandbrakeTurnsAndRecovers` (built-in and
    pack): thunderclap, vandal, highwayman on road and grass, at 14 b/s: 0.8 s pull ≥ 90° in 2 s, 0.6 s tap ≥ 75°,
    back within 2.5 s on a keyboard recovery (full opposite lock while the slip is over 10° and not falling fast);
    pack 100-154° / 84-146°, back 0.45-1.45 s; built-in 127-160° / 119-163°. Full throttle in a straight line never
    slides (0.0°). The built-in thunderclap's centre of mass is lowered (0.50 → 0.42) so that, like the pack's, it
    has no roll limit. The rear-drive power slide on request is on hold (side branch, supervisor's call). Goldens
    drift and stairs moved.
  - Feel checks (supervisor): the handbrake turn and the power slide of the thunderclap, vandal and highwayman are
    the same to the degree before and after (d) (none of them has a roll limit in the pack). Two gaps found that
    were already there: no car power-slides (full throttle and full lock from 8 b/s reaches 4-6° of slip: the
    drive governor that keeps cornering tyres from breaking loose stops it), and the pack thunderclap and vandal
    turn only 38-43° in a 0.6 s handbrake pull at 14 b/s (the highwayman 111°).
    - Margins, built-in: quad 0.40, cagouille 0.33, crocodile 0.23 (side slope), prospector 0.28, diplomat 0.29,
      estate 0.27, hippo 0.10 (side slope; braking flick > 0.10), highwayman 0.34, thunderclap 0.30, vandal 0.38,
      truck 0.23. Pack: quad 0.11 (handbrake at 14), cagouille 0.43, crocodile 0.30, prospector 0.29, diplomat
      0.42, estate 0.41, hippo 0.25 (side slope), highwayman 0.47, thunderclap 0.47, vandal 0.50, truck 0.12 (side
      slope). On the slope the margin is the lighter side's share over 0.15 s: the test plane is 1-block terraces
      and each crossing knocks a wheel's load to 0 for an instant (an impact, not a roll; the instant minimum is
      printed too).
  - `roadsCornerClearlyFasterThanGrass` now classifies a car as assist-limited when the cap held its lock back where
    it pulled most. Goldens: drift, truck.
- **The 4×4s' gearbox (2026-12-22)**: the quad, crocodile and prospector had {11, 5.2, 2.6, 1.75, 1.3, 1.0, 0.82}:
  a crawler first gear topping out at 3.4-4.7 b/s, then jumps of 2.1 and 2.0 that dropped their small engines to
  about 2800 rpm after each of the first two shifts. The start-grade lever doesn't help: fitted to a 45° start with
  every seat full, the first gear comes out lower still (quad 14.8, crocodile 13.1; their calibrated engines are
  small, the quad's 0.14 of the saloon curve), and the 45° flight stuck the quad there. So 11 stays and the box closes
  the gaps: {11, 7.4, 5.0, 3.4, 2.3, 1.55, 1.1, 0.82}, steps about 1.45. Every upshift now lands at 4100-4200 rpm.
  - 10 b/s road/grass, built-in → pack: quad 2.00/2.15 → 1.85/1.95 (pack 2.00/2.10 → 1.80/1.90), crocodile 1.80/1.90
    → 1.65/1.75 (1.80/1.95 → 1.70/1.80), prospector 0.95/1.10 → 0.90/1.05 (same on the pack).
  - Climbs unchanged in verdict (pack tables): 45° flight quad 9.6 → 9.7 s, crocodile same, prospector 8.8 → 8.9;
    loaded 1:2 slab start +3 blocks quad 1.6 → 1.7 s, crocodile 1.4; class-3 step and 1 b/s crawl within 0.1 s; wall
    crashes all stop in front. The slab hill's nose touches list gains the quad at 15 (6.1 b/s); the prospector's
    comes at 7.4 b/s (8.0).
  - Pin `EngineTest.theFourByFoursKeepTheirCrawlerGearAndPullThroughEveryShift`: first gear ≥ 11, no step over 1.5,
    every full-throttle upshift lands ≥ 60 % of the upshift point, 10 b/s no later than with the old box. Golden: stairs.
- **Idle creep (2026-12-22)**: an automatic with nothing pressed used to coast to a stop within a block (the clutch
  opened below 1800 rpm). Now it creeps like a converter: a pull of `creepGrade` 0.12 of the weight at the wheels from
  the idling engine (its governor holds the revs), tapering to nothing at `creepSpeed` 1.3 b/s, so it settles at 1.26
  b/s on a road, 1.20-1.22 on grass, the same backwards in reverse (cagouille, diplomat, thunderclap, quad, truck). At
  walking pace a converter carries next to no engine braking, so the wheels' coupling fades in only above creepSpeed
  (the start-grade first gears turn an idling engine at 0.4-1.4 b/s; coupled, they held the car there). It is armed
  (`CarState.creep`, flag bit 64 of the exact state, still 307 bytes) by the drive pedal (W, or S in reverse) and
  disarmed by the brake pedal, the handbrake, an empty seat or a dead engine: a stop with the brake stays a stop, so a
  keyboard driver doesn't creep on into the wall they stopped short of, nor back once holding S has found reverse; a
  car never driven, and an empty car (parked), never creep. Creeping, the hill hold is the pulling-away ratchet: up the
  1:2 slab road it can't climb, it holds (rolled back at most 0.002). Pins (`DrivingTest`):
  - `anAutomaticCreepsAtWalkingPaceOnceDrivenUntilTheBrake`: 1.0-1.3 b/s on road and grass and in reverse, stays
    stopped after the brake, an empty car doesn't move (< 1 mm in 20 s), no roll-back on the slab road;
  - `aKeyboardDriverEdgesUpToAWallAndStopsWithinAQuarterBlock`: tap W, creep 6 blocks to a wall, press S when the nose
    is within 0.35 (a tick to react), let go once stopped: 0.15-0.22 short of the wall, 0.125-0.14 blocks from seeing
    the gap to standing, no contact, and it stays there.
  Spec fields `creepSpeed`, `creepGrade` (serialized). Goldens unchanged (their scripts never idle with a driver).
- **Head-on at full throttle is smooth in pedal timing**: tier-2 sedans 16 blocks apart, both flat out, the second
  pedal d substeps late: midpoint after 8 s −0.24, −0.20, −0.11, −0.06, 0.00, +0.06, +0.11, +0.20, +0.24 for d = −4..4
  (it jumped to 4-6.5 blocks at |d| = 2-3 through the two defects above). 100 % against 60 %: the 100 % car wins on
  every timing (22-27 blocks). One discrete event is real and stays: a car that is mid-upshift at the
  moment of impact briefly has only the take-up's drive and loses a little ground. Two equal cars both at their tyres' peak push a
  neutral balance, so leftover momentum coasts out on rolling resistance. Pin:
  `CarPairTest.aHeadOnShoveAtFullThrottleDoesNotDependOnWhichStepThePedalsLand`.
- **Parking brake latches (`CarState.parked`, flag bit 32 of the exact state, still 307 bytes for four wheels; older
  states decode unparked and park again at rest)**: set once an empty, untouched car is at rest, cleared when a driver
  takes the seat (`occupied`; riders don't count) or gives input. Speed never releases it. A hand push (the server's
  push vector: a player leaning on it) takes the parking brake and the empty car's coast brake off while it lasts, as if
  the pusher let them off: it rolls at walking pace (~1.2 m/s), and let go it is held again at once (the latch stays
  set): it stops within half a block, on the 1:2 slab road too (`aParkedCarPushedByHandRollsAtWalkingPaceAndIsHeldAgainWhenLetGo`).
  Car-against-car pushes are contacts, not the push vector, and stay as the latch defines them. Before, it faded out
  between 0.5 and 1 m/s, so a parked car shoved past 1 m/s once became free-rolling: one pedal pushed it 108 blocks
  from one start and not at all from another (netcode sweep). Now a shoved parked car slides on its locked wheels and
  stops. On the 1:2 slab road it never creeps (a minute: 0.000), and shoved downhill for 1 s at 0.8 of its weight it
  slides 4-5 blocks after the shove and stops (it used to roll on 10-13). Pushing an empty parked car (10 s, then the pusher lifts):

  | pusher → parked | start | 40 % | 60 % | 80 % | 100 % |
  |---|---|---|---|---|---|
  | quad → sedan, truck | either | 0 | 0 | 0 | 0 |
  | sedan → sedan | touching | 0.1 | 0.1 | 57.5 (11 m/s) | 57.7 (11 m/s) |
  | sedan → sedan | 1 block | 1.3 | 27.6 (3.7 m/s) | 65.9 | 71.8 |
  | sedan → truck | either | 0 | 0.1 | 0.1 | 0.1 |
  | truck → sedan | either | 43 (5.8 m/s) | 68 | 87 | 104 (15 m/s) |
  | truck → truck | touching | 0.1 | 0.1 | 0.2 | 41.4 (4.8 m/s) |
  | truck → truck | 1 block | 0.4 | 3.0 | 37.9 | 43.2 |

  The jump in a row (sedan → sedan from rest: nothing at 60 %, 57 blocks at 80 %) is the breakaway of static against
  sliding friction (the locked axle holds at µN, slides at 0.72 µN), not a latch: below it nothing moves, above it the
  sliding car keeps going. The parked car's locked handbrake axle holds with the same grip the pusher's driven axle has, so it gives way at a
  breakaway pedal: leaning from rest from 35-85 % (twins), with a block's run-up from 25-65 % (a moving start breaks it
  loose and sliding grip is 72 % of static). That is static against sliding friction, not a second regime; flat out,
  every car shoves its parked twin at a useful pace (18-123 blocks in 10 s). On release the parked car slides to a stop
  on its locked wheels (from 11 m/s about 16 blocks, the coasting pusher behind it included) and stays. Pins:
  `CarPairTest.theParkingBrakeHoldsUntilSomeoneDrivesTheCar`, `anEqualCarShovesAParkedOneFrom40PercentAQuadNeverShovesTheTruck` (now:
  flat out > 10 blocks, 10 % < 1), `aParkedCarOnASlabRoadNeverCreeps`.
- **Drift**: a handbrake entry at 16 m/s and a scripted driver hold the rear-drive sedan (traction control off) at
  29° for the whole 6.7 s window (`HandlingTest.aHandbrakeTurnStartsADriftThatCountersteeringHolds`, enabled again).
  The tyres could always do it: 14 of 162 scripted drivers held over 2 s on the old core, 6 of 162 now; the pinned
  driver failed (countersteer from 5°, half the throttle gain, never fully off the throttle). The pinned one:
  countersteer ∝ (angle − 10°)/35, throttle 0.5 + (30° − angle)/8, 0-1. A player has to work for it, as in a real car.
- **Escaping a nose on the door**: idle nose (leaning, not pushing), every pair and angle: B starts its engine (~1.6 s)
  and is clear within a second (`aCarGetsOutQuicklyFromANoseLeaningIdleOnItsDoor`). Both on full throttle (the nose
  ploughing into the door the whole time): diplomat on diplomat out in 5.35 s (0°), 3.35 s (+30°), carried off at −30°;
  B moves the whole time after its engine starts.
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
  - Empty car (`occupied` false): parked. Along the car its locked handbrake tyres resist with one constant
    `parkGrip` (0.71) × μN, from a standstill through a slide (no static peak, nothing that falls with speed); on a
    slope the rest of their grip (up to μN) holds what the slope pulls ×1.1, the slope taken from the tyre contacts
    (0 on the flat whatever the body's pitch). Sideways the tyres are as before. Rolling with the engine off it coasts
    like a car in neutral with a gentle brake (`coastBrake` 0.175 of its weight plus the ground's slope share, faded in
    from 0.25 to 0.75 m/s: every car 2.9-3.0 m/s² from 5 and 10 m/s), then parks. A passenger-only car is empty.
  - **Where this path runs (do not re-tune `parkGrip` expecting parked cars in the world to change):** on the server
    a FREE driverless car gets `CarInput.stop`/`park` (foot brake above 1 m/s, then the HANDBRAKE input), so it never
    latches `CarState.parked` and its locked tyres take the driver's-handbrake path. The parked path (and `parkGrip`,
    the slope hold, the coast brake) applies to an empty car inside a push group (it gets coast input) and to the
    physics/Bench tests. A dead engine (fuel out, flooded, disabled) is never taken up by the clutch (spun up from rest
    in a step it kicked the car), but left in gear it is turned over by the wheels: its friction at the revs they turn
    it drags through the drive line, faded in from idle to take-up revs, so a car that runs dry stops in about 400
    blocks (sedan from 26 m/s: 385 blocks, 53.5 s; rolling as in neutral it went 1214). An engine only switched off
    (an empty car) is not taken up: the car rolls as in neutral (owner's list, named feel change).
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
| Parking | handbrakeNm 4000 (cap), parkGrip 0.71 (+ slope hold), coastBrake 0.175 of the weight (faded in 0.25-0.75 m/s); sleep after 1 s still |

All of these are spec or config values (`with(Map)`), never constants.

### Client wiring (later worker D)

The overlay build adds `cars/physics/src/main/java` as an extra source directory of the overlay's TeaVM compile (in
`client/build.sh` / `apply_smp`, like the other overlay sources), so the browser runs the very same classes. Nothing is
copied. The sources target Java 17 (`options.release = 17`) for TeaVM. smp-polish compiles them through a `sourceSets`
srcDir (`smp/polish/build.gradle.kts`), and its `./gradlew test` runs these tests too.

### Hand-over at the end of wave 3 (2026-12-22)

Final physics head for wave 3: 1f7abcd. Steering sign: `CarState.steer` and `CarInput` steer are RIGHT positive.
Any change to a golden or to the exact state goes to the netcode worker first; the driving client reads goldens
from `DeterminismTest`.

**After the hand-over (netcode worker, 2026-12-22): the limited-slip coupling is bounded.** An axle's coupling was a
plain torque, `lsd` × the difference of its two wheels' spins. As a plain torque it is only stable while
`lsd × DT / wheel inertia` is under 1: over 1 the difference changes sign and grows every step. `CarGeometry` scales
`lsd` with the car's mass and a wheel's inertia with its radius squared, so nothing ties the two. The number per real
car (front / rear axle): quad 0.53 / 0.70, cagouille 0.33, longhauler 0.33 (both rear axles), diplomat_estate 0.21,
crocodile 0.13 / 0.18, diplomat 0.16, vandal 0.16, highwayman 0.15, thunderclap 0.14, hippo 0.08, prospector
0.06 / 0.08. The quad of the tracked test geometry (`smp/polish/src/test/resources`) has 2.60 / 3.46, and on the real
server its rear wheels went −203 / 91 rad/s, then 92 / −902, then −2245 / 82: a state `CarState.sane` refuses (spin
over 600), which the server handed to a driver whose client then left the seat (`CarServer.unsound`; "2 of 3 driven"
in the twelve-car test). The coupling now never does more in a step than bring the two wheels to one speed
(`CarSim.drivetrain`: the torque is held to `|difference| / (DT × (1/I_left + 1/I_right))`). The goldens are
unchanged; of the real cars only the quad's axles reach the bound (they overshot by 6 % and 41 % of the difference a
step before, and settle without overshoot now). Pins, in cars/net: `StiffDifferentialTest` (a sedan with the number
set to 0.3, 0.7, 1.5, 3.5 and 20; and every car of the test geometry and of the real one through a minute of abuse on
road and ice: after every step the state is one the simulation accepts).

(2026-12-27: a slide keys can hold exists as its own handling for the race server's drift mode, `CarSpec.Drift`, docs/DRIFT-PLAN.md.
The smp's cars don't get it: owner.)

**Open feel item: the rear-drive power slide.** Not in this branch. Three tries are on the local side branch
`cars-power-slide-wip` (0d9cb7b). What is there: a latched `CarState.slide` (flag bit 128), set by full throttle with
|steer| >= 0.7 or rear slip tan >= 0.14, cleared by lift, brake, handbrake, speed outside 2-22 b/s, airborne, or rear
slip tan < 0.09 with yaw rate < 0.3; traction control trimmed on the rear slip (engine free under tan 0.27, peak at
0.40, zero at 0.62); a steering assist that eases the lock INTO the turn past rear slip tan 0.47 and holds it at 0.58,
rate-limited. The latch and the assist work (no lock reversals, countersteer never drops the latch). The band does not:

1. Trimming the drive to zero at 32° hands the rear its grip back, so the slide collapses (full lock and full
   throttle held: the slip swings between 0° and the peak, held 0-0.9 s).
2. On low grip (grass) the free engine torque below 15-22° overshoots to 60-75° before the trim bites: the band is in
   slip, the overshoot is in rotation the trim cannot undo.

Idea for a fourth design: hold the slip by trimming toward a target drive force instead of to zero: drive torque =
r x (the rear's sliding-level force) x (1 + kp x (target - rear slip)), target about tan 0.38 (21°), clamped to
0.6-1.3 of the sliding level, grip-dependent through tyre mu x surface grip, plus a yaw-rate term so grass does not
overshoot. Keep the latch and the steering assist.

Bars (supervisor): power slide >= 15° held 2 s with countersteer, never past 40°, yaw rate under 0.3 within 2 s of
lifting; full lock and full throttle held 6 s stays in 15-35° without a spin; hands-off recovery <= 2.5 s; straight
full throttle under 3°; the slalom, the golden scripts and the honest drives never latch. No extra key for it
(Ctrl+W closes a browser tab; the request is implicit).

**Physics items found from the netcode side (netcode worker 5, 2026-12-23; goldens untouched, bars stay):**

1. *Quads wedge under each other.* Four pack quads, a wall, car 2 facing the other three at full throttle 2 s to 8 s:
   with no network at all car 2 is lifted from 0.375 to 1.20 blocks and car 1 pressed down to 0.20 (the rig: 1.34).
   A sedan stays at 0.0023. Whether a quad's nose should ride under another's (the lip, `PhysCar.contactBoxes`) is
   for the physics side (§ Netcode Open, "The quad's group of four").
2. *Two steady speeds for one pedal (UNCONFIRMED).* A pack quad pushing a parked quad at 60 % settles at 1.51 m/s
   (rpm 2742) or, after a dip to 0.58 m/s at 2.5 s, at 1.75 (rpm 3264), both in first, for 7 s, with the same pedal,
   height and gap on the server. Seen only through the network rig (ping 250, 2 % loss, draw 4); one no-network try in
   a scene unlike the rig's showed one speed. Next: the rig's push scene exactly, no network, with a dip
   (§ Netcode Open, "The quad's 'same push at every ping'").

**Resolved (physics workers P1 + P2, 2026-12-23; goldens re-recorded: `stairs`, then `truck`, the slab hill crossing a pitch of 0.3-0.45 where the ground window now fades).**

- *Knife-edge push of a parked car* (thunderclap / cagouille 60 % leaning: 0.83-49.7 and 4.5-35.9 blocks by
  millimetres of gap): the coast brake was a step at 0.5 m/s and a parked tyre's resistance fell with slide speed.
  Now the coast brake fades in, an empty car's weak brake is a Coulomb torque inside the implicit wheel solve, and
  parked tyres give the constant `parkGrip` × μN. Every push row (12 cars × 60/100 % × leaning / 8 blocks back, 21 gaps
  × 17 pedal starts) is tight. Flat out on a parked twin, vs f4ca41eb: within 20 % for every car except the quad
  (+37 % leaning, +31 % from 8 back) and the prospector (+22 %): both rest nose-down, and the coast brake's slope share
  read the body's pitch, braking 0.92 m/s² (quad) on level ground; its old shoves were inflated by that defect
  (owner's list: a defect correction). Pins: `ParkedPushTest` (knife edge, one pedal one speed, coasting 3.1 ± 10 %,
  passengers), `CarPairTest`, `HandlingTest`.
- *Two steady speeds for one pedal*: reproduced with no network (1.15-1.43 vs 1.75 m/s): the coast brake locked the
  parked quad's free front wheels into a slide that came and went. Now one speed: 2.723-2.770 m/s over dips (1.7 %,
  the driven tyres' slip at the rev limiter), read once steady.
- *Quads wedge under each other* (item 1 above): a push group now solves car-car and car-wall contacts together
  (`Push.JOINT` = 8 rounds: every pair, then each car's own last terrain contacts again, `CarSim.resolveTerrain`), then
  takes the overlap out of the positions in its own pass, which never moves a car into terrain (a car it would push
  deeper is held; the others take the push-out). Group of four against a wall, 12 × 12 pairs, worst ride-height change
  3.01 → 0.125 block (quad × 4: 0.97 → 0.026; hippo among trucks 3.01 → 0.017); no pair more than 0.021 above
  f4ca41eb (supervisor's written bar: +0.025, and 0.10 for a pair that got worse). Pin `GroupWedgeTest` (the
  f4ca41eb matrix inside; no car deeper than 0.05 in the wall: 0.010). Solo cars, climb tables and terrain pins are
  untouched; server time for cars on their own +1.6 % (a pile of four: 5 times as much, found 2026-12-26: § Netcode,
  "What a group of four costs").
- Slopes a parked car holds (smooth plane, nose up / down / across), f4ca41eb → now: every car the same or steeper
  (sedan 30/24/30 → 32/26/32, quad 30/20/26 → 32/22/26, vandal 54/38/50 → 54/48/52), except a chaotic band of the
  cagouille across (old held 22°, not 23°, then 24°; now 22°: it already failed 24° before this change).
- *A slab then a block launched three cars* (the foot of a slab road, what /help tells players to build): at 14-17 m/s
  at the slab the highwayman flew 1.10 blocks above the plateau, the thunderclap 1.45, the vandal 1.51, nose first
  (f4ca41eb had the same band; the dead-engine coast only moved `CarsTest`'s 15 m/s sample into it). Cause: the
  speed-widened ground window was cut at once at a pitch of 0.3, so a car pitched up by the rise had its ground
  steepen under it in a step, pitched further, and its rear axle hit the bump stop at the crest. The widening now fades
  out from 0.3 to 0.45 (unchanged below 0.3; a stair flight at 0.6-0.7 still gets the narrow window). Worst rise per
  car over 12-20 m/s at the slab: prospector 0.66, hippo 0.59, thunderclap 0.58, vandal 0.57, highwayman 0.56,
  crocodile 0.51, quad 0.50, longhauler 0.49, diplomat_estate 0.48, cagouille 0.44, diplomat 0.41, sedan 0.31.
  Kerb, half-block and stair climb tables byte-identical. Pin `CarsTest.aSlabThenABlockNeverLaunchesACarAtAnySpeed`
  (every car, 12-20 m/s at the slab in quarter steps of release speed, < 1.0 block, never tipped past up 0.6).

Pins added in wave 3, green on 1f7abcd, built-in specs and pack geometry (`RealCarsTest`, skipped without the
private geometry file): `HandlingTest.rollPin` (no car rolls, lighter side's load share > 0.05; lowest: built-in
hippo 0.07, pack quad 0.11, pack truck 0.12), `reversePin` (>= 90 % of the lock at 3 and 4 b/s in reverse),
`handbrakePin` (0.8 s pull >= 90° in 2 s, 0.6 s pull >= 75°, recovered within 2.5 s).

How to run: `cd smp/polish && JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew test --continue`, untimed, with
`SMP_CARS_GEOMETRY` pointing at the private geometry file for the pack tests.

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
| 6 | `C_INPUT` | driver → server | car, epoch, seq, the inputs since the last one (run-length); no state | instead of `C_STATE` while the car is in a joint simulation (after `S_JOINT` start): every 6 steps, at once when a pedal changes |
| 7 | `C_TIME` | driver → server | the number from `S_TIME` | straight back, with the next frame |
| 8 | `C_NOTE` | client → server | a reason (u8) | the client swallowed something the server should answer in words. 1 (`NOTE_ARMED_CLICK`): the driver clicked with a weapon in hand (the driving client swallows a driver's attack and use clicks). `CarServer` passes at most one a second per player to `Host.note(player, reason)` and drops the rest and every reason it does not know, silently; nothing of a car changes |
| 9 | `C_PICK` | client → server | car (varint), button (u8: bit 0 set = use, clear = attack; bit 1 = the off hand), the point in the car's own coordinates (3 × i24, 1/4096 block) | the client's own pick against the car as it DRAWS it (a watcher at ping 250 cannot click a passing car otherwise: the vanilla click boxes follow every third tick and the server's ray uses the pose now). **Handled by the plugin (`CarNet.picked`, `core/CarPicks`), not by `CarServer`; built by D3 (see "Clicking a car that drives past").** `CarServer` only passes it on: `Host.pick(player, car, button, x, y, z)` for a car that exists and the player watches, at most one per 50 ms per player (`Tuning.pickMs`), a button it does not know or a car not watched dropped without an error (`picks`, `picksDropped`); reach, line of sight, the hand and what the click does are the host's to check. The client builds it with `CarCodec.pick`. Nothing in cars/net needs touching for it |
| 0 | `S_HELLO` | server → client | version | answer to hello |
| 1 | `S_SNAP` | server → watchers | car, track, flags, seq, input, compact view (+ the pushing car and its step when `PUSHED`) | each accepted report; each tick for a car the server simulates |
| 2 | `S_CORRECT` | server → driver | car, epoch, correction id, why, seq, exact state, then the pushed cars (car, step, input, exact state) | a report was wrong; a crash was judged; the server moved the car |
| 3 | `S_ADD` | server → client | car, root entity id, model, paint, hull and limits, track, compact view, the physics spec's exact bytes, the body boxes, odometer (u32, tenths of a block: the registry's value now; the client counts on from the car's motion, no later sync) | the car's root entity enters the client's view |
| 4 | `S_REMOVE` | server → client | car | it leaves the view |
| 5 | `S_SEAT` | server → watchers | car, seat, player entity id (0 = empty) | someone gets in or out |
| 6 | `S_DRIVE` | server → new driver | car, epoch, seq, input, exact state | you have the wheel, from exactly this state |
| 7 | `S_RELEASE` | server → old driver | car | you no longer have it |
| 8 | `S_FX` | server → watchers | car, kind (crash, horn, ram), strength | once per event |
| 9 | `S_MODS` | server → driver | car, version (1–255), field mask (u8: 1 = fuel; u16: bit i = wheel i's wear), `CarModifiers.encode()`; fuel and wear the mask leaves out stay as they are | a server-owned value changed |
| (FX) | `S_FX` crash for block hits | server → watchers (not the driver) | car, FX_CRASH, the hit's closing speed | wall and block hits too, not only car-to-car (supervisor 2026-12-22): at most one per 250 ms per car, the hardest of the window, above 1.5 m/s (the core's impact threshold; strength capped at 120), `core/CarFx` |
| 10 | `S_STATUS` | server → watchers | car, health and full health (f32), flags (1 wrecked, 2 trunk lid open), radio channel (0 off), flat-tyre mask, paint (an index into car.json `variants`, pack order: the server's geometry file lists the paints in that order, CarFitTest checks every car against the built pack), fuel (1/255 of the tank) | after `S_ADD`, then only when it changes (health in steps of 1 %) |
| 11 | `S_OWN` | server → the owner only | up to 32 of their placed cars: registry id, name (≤ 48 chars), world (the dimension key, e.g. `minecraft:overworld`, as `text`: u8 length + Latin-1 bytes), block x y z, flags (1 someone else drives it, 2 wrecked) | at join, when one is placed/picked up/wrecked, when someone takes or leaves its wheel, when one moved > 4 blocks (checked every 2 s); never sent to anyone else |
| 12 | `S_TOW` | server → driver | car, the driver's car, the car's step, its held input, exact state | a driverless car is about to be touched: simulate it with yours |
| 13 | `S_UNTOW` | server → driver | car | the pushed car is left behind, or its own driver took it back |
| 16 | `S_JOINT` | server → each driver in it | car, epoch, flags, seq; start: the other cars' ids (from your report `seq` on you are in a joint simulation with these); state: your car's exact state at `seq`, the number of other cars (1 to 3) and for each its id, step, input and exact state at the same instant and its driver's inputs known beyond it; end: your car's exact state, it is yours again, then the number of cars (0 to 3) that stay with you as pushed cars from that step (a driver got out of a car the joint held against yours) and for each its id, step, held input and exact state: `S_TOW` in the same message, at the joint's last step | driven cars meet (see "Two driven cars meeting", up to `JOINT_MAX` 4 in one): start once per car, then every tick while they move, end once per car. A state that names one car more or fewer than the last is how the others learn that a car came in or left **`JOINT_FIRST` (flag 4, 2026-12-23, within protocol 6):** sent with the start of a new pair, before the group has stepped: your car at `seq` (your last report, exactly) and the other car as its last report has it, plus for it one i32, the step of yours at which that state holds (the group's own lining-up of the two reports). Your client runs the other car on alone up to its replay's start if that step is earlier, or brings it into the replay at that step if later; the server runs nothing forward. Without it the client had nothing of the other car until the group's first state, a round trip after the start (see Open, "The thunderclap floored..."). A client needs nothing of its own: `CarClient.receive` as for every state |
| 17 | `S_TIME` | server → driver | the server's clock (ms, 32 bits) | while another driven car is within 128 blocks: every tick until 32 answers, then once a second |
| 18 | `S_BEAT` | server → driver | whose the car is (u8): 0 the driver's (its reports decide), 1 the server stands in for a silent driver or waits for the answer to a correction, 2 the server is stopping the car (a takeover, until it is answered); then the round trip the server measured for this driver (u8, steps of 4 ms, the fastest of its samples): the client takes a silence for a dead line after a beat + 2.5 of it + 0.1 s (`Predictor.link`: 0.6 s up to ping 140, 0.8 at 250, at most 1.2) | every 250 ms, and at once (the same tick) when what it says changes. It asks for no answer. A lone driver hears nothing else from the server, so without it silence means nothing (see "A driver's line silent for seconds"); three bytes within protocol 6: no protocol-6 client was built or shipped with the two-byte beat. **A client needs nothing of its own for any of this:** every car message goes to `CarClient.receive(data, now)` with `now` the same clock in seconds that `CarClient.frame` gets; `receive` calls `Predictor.heard(now)` for every message, and `beat` and `link` for this one |
| 19 | `S_CLOCKS` | server → driver | every 250 ms: the server's stamp, the driver's usual round trip, and for each other car it sees (up to 16) the step that car is at right now, in 1/16 steps. For pictures only ("The others in the present"). An older client skips it, an older server never sends it: `Net.VERSION` stays 8 |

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
| Clock | a report may be 0.1 s ahead of real time, the allowance grows 2 %/s; time not used is lost after 1.5 s, except for steps with nothing pressed, which may use up to 1.25 s more of it within 1.5 s (`clockLadder`, `ladderMs`) | a client cannot run its car faster than time, nor save driving up; a client whose line was silent sends what the server's own stand-in ran, and that is no driving saved up |
| One stall, one correction | a `rate` correction puts the client's clock on the server's step: the time it was ahead by is gone with that one correction | replayed to its own step the client stayed ahead and was corrected for every report (55 to 60 times in the 4 s after a 2 s stall, until the 2 % a second had made it up) |
| Reports | 45 a second, bank of 150 | a flood is dropped unread |
| Silent driver | after 150 ms while moving the server stands in (held controls 500 ms, then coasting); after 2.5 s it takes the car and stops it. The driver's client does the same by its own measure of the silence (`S_BEAT`, `Predictor.heard`; a silence that one lost packet explains at the line's round trip is not one: `Predictor.link`), and after a takeover drives nothing until a beat says the car is its own again | watchers never see a car freeze in mid-air; the driver's picture stays with the server's car through a dead line |
| A car nobody controls | `CarInput.stop`: the foot brake, full, above 1 m/s along its gear, then the handbrake (a taken car; a moving car whose driver is gone) | it stops as a careful driver would: sedan from 25 m/s in 17 blocks (53 on the handbrake alone), and straight (the handbrake alone spun every car in a bend, 74° to 199°) |
| A takeover heard late | a takeover over a second old by the client's clock is taken at the client's present step, no replay; the server re-simulates that report over the steps it carries (`clockJumps`) | a pedal held through a dead line drove nothing: replayed, it carried the car 76 blocks on from where the server had parked it |
| Driving nobody reported | a report more than 3 s past the last one, without inputs for it, is refused | the car's limits allow 144 blocks in 3 s; a wall in between would not have been looked at |
| A car at rest | stepped until 120 steps at rest and until the core has every answer it counts towards (`CarSim.settling`) | 120 steps are 0.9999999999999989 s of the second after which a car is "off its wheels" |
| Correction not answered | repeated every 500 ms while moving | a client that ignores corrections drives a car nobody else sees |
| New server-owned values | applied at the first report that names the new version, or after 500 ms | an honest client is never corrected for running dry |
| State bytes | every number within a car's range, or refused | a finite but absurd value (a wheel at 1e300 rad/s) must never reach the step |
| Unloaded chunks | a wall, on both sides; the server never loads a chunk for a car | cars cannot be used to load the world |

A car is `DRIVEN` (reports decide), `SILENT` (stand-in), `TAKEN` (correction pending), `FREE` (nobody drives: the
server simulates it with the engine off until it rests), `ASLEEP` (costs nothing), `TOWED` (in a pushing driver's
simulation) or `JOINT` (two driven cars in one simulation on the server). Getting in hands the new driver the
exact state of that instant, moving or not. Getting out hands the car to the server, which stops it (see the
table). **What a caller of `setDriver(car, 0)` may not assume:** that the car is `FREE` afterwards. A car whose
driver gets out while the joint simulation holds it against one other driven car is `TOWED` at once, in that
driver's simulation (protocol 5, "The end of a joint simulation"); it is `FREE` or `ASLEEP` again when that driver
backs away. In a group of three or four it stays `JOINT` (a member with no driver, see Open) while anyone in
the group still drives. Ask `car.mode`, or wait for `Host.moved`.

**Car against car.** The box test is the core's `Terrain.obbObb` over the shapes the core's own car-against-car
contact is made of (`PhysCar.contactBoxes`: the hull, every body box below the roof as one box, the body's whole
length, down to the hubs; and the cabin), on every side. Until 2026-12-22 it was the raw body boxes: the quad's nose
is a 5 cm lip 26 cm ahead of the box under it, and two pitching quads slipped past each other's lips (0.35 block into
each other in the judged half second before a joint simulation; an honest driver corrected 5 times in 10 draws when
floored 0.2 s after getting in). `S_ADD` carries these contact boxes and the box around them (hx…cz). A host that
wants the body as it is modelled (where a player clicks, where one gets out) asks `PhysCar.bodySpec`. A
driven car and a car nobody drives are one simulation in the driver's client ("Pushing"); two driven cars are one
simulation on the server ("Two driven cars meeting"). What is left is the fallback for the moments neither is in
place yet (a stalled line, a third driven car reaching two that are already joined): each driver's client answers a
touch at once on its own car (an impulse against the drawn other car, which is shown yielding) and the server decides
what really happened: on the first overlap it computes the two-body
impulse from the velocities before contact; a car the server simulates takes its share at once, a driver has 250 ms to
report a state that shows it, otherwise gets a `crash` correction. A claim of contact counts only where the
server's own cars are in contact (the other car's last 350 ms), and only for the speed that contact can give ("A claimed
touch"); otherwise the report is judged like any other.

**Car against player.** The server decides, each tick, with the authoritative car: a player on foot inside the hull of
a car faster than `cars.ram.min-speed` takes `(speed − min) × damage-per-speed + 1`, at most `max-damage`, credited to
the driver, once per 0.5 s. The car does not slow: a player is 80 kg against 1200.

### What a car is on the server (Paper)

- **Root: one `ItemDisplay`.** No physics, no ticking, no collision, persistent. Its data holds the model id, the spec
  and the exact state, so a car survives chunk unloads and restarts. The state is written when the car falls asleep,
  once a second while it is awake, and when the plugin stops (by the time `EntitiesUnloadEvent` fires the entity no
  longer takes data: found on the first live run); `EntitiesLoadEvent` restores it, parked, engine off. It shows a scaled minecart item with a 2-tick teleport
  interpolation: that is all a client without our overlay sees. Our client hides it and draws the model from `smp:car`.
- **Seats: one `ItemDisplay` per seat**, players are its passengers. **A row of `Interaction` boxes** along the body takes
  the right-click (`core/CarClickBoxes`: 4 to 6 by the body's length, upright squares laid along the body however it
  lies and moved out towards its ends the further it stands off the grid, so a look that meets the body meets a box at
  most 0.4 block later; which box means nothing, the seat rule looks at where the look meets the body's own box).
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
- **A state the client's simulation refuses.** The core refuses states no car of that spec can be in
  (`CarState.sane`). If an `S_DRIVE` or `S_CORRECT` carries one, the client never throws: `Predictor.refused` is set
  (with `refusedWhy` and the bytes, for the log), it steps and reports nothing more and sends one `C_EXIT`; the player
  is out of the seat and the next click starts from a fresh `S_DRIVE`. `CarClient` does the same and counts
  `refused`. The server checks every state it hands a driver against its own simulation (`CarServer.unsound`, must
  stay 0; the simulator rig fails on it). An overturned car is a legal state: `OverturnedTest` sets a driven sedan,
  quad and cagouille on the roof, on either side and on nose and tail, at rest and driving, onto flat ground and into
  a trench: one correction each, taken, nothing after it.
- **A block changes in front of the car.** The server knows first. Up to the ping's worth of driving the client may be
  wrong and get one correction (table below).
- **A driver the client did not know the car of** (racing's e2e, 2026-12-23). A client takes `S_DRIVE` only for a car
  it was shown (`S_ADD`). A plugin that places a car far away and seats a player in it in the same tick (racing) sent
  the `S_DRIVE` before Paper tracked the car for them: the client dropped it and the player sat at the wheel with no
  wheel while the server kept them as the driver. Now the host (`CarNet.watch`), when it shows a car to the player
  who drives it, sends the car, its seats, then `CarServer.redrive`: the takeover a new driver gets, with the same
  driver (`S_RELEASE`, a new epoch, `S_DRIVE`; the old run's reports drop by their epoch). And a car is never
  unwatched for one of its own riders (`CarNet.onUntrack`): Paper untracks and tracks again around a long teleport,
  and the `S_REMOVE` would have taken the car (and the seat) from their client; they keep it until they are out of
  it (`onDismount` unwatches then if Paper no longer tracks it for them). Tests: `RedriveTest` (the real `CarClient`
  on the real server: seated before the car was shown, untracked and tracked again at speed, the picture never jumps
  more than a driving frame), `qol/test_cars_retrack.py` (real server: a car placed 1500 blocks away and the driver
  seated in one tick drives; a seated driver taken 1500 blocks in one jump gets no `S_REMOVE` and drives on).

### Simulator results (the real physics core, tier-2 sedan)

`NetSimTest` and `NetSimMoreTest` run a real `CarServer`, real `Predictor`s and `RemoteCar`s and the real core over a
simulated network (latency, ±30 % jitter, loss as TCP stalls, outages, datagram mode), with clients at their own frame
rates. "True" is the driver's simulated car at every step. Regenerate: `cd smp/polish && ./gradlew test`, then
`build/reports/cars-netsim*.md`.

How the numbers are taken (2026-12-22, both changed what is measured): the true car's steps are stamped with the
instant each step stands for, not the frame that ran it (up to 8 ms off: it made the truth look rougher than it is);
and "jerk" leaves out the frames within 0.12 s of a hit (a change no tyre can make). With the wall in it, the one
stop decided the whole RMS, and whether the true stop fell into one frame or two moved a cell from 1.3 to 1.7. Without
it the number showed a real ripple: the core moves a car by the velocity it has after the step, so a snapshot's
velocity is half a step older than its position, and the curve between two snapshots had to make up 1.7 mm every 50 ms
under full throttle (0.07 m/s in a frame, drawn jerk 3.4 times the true). `RemoteCar` now adds the half step to its
tangents: 1.02 to 1.09 on links that lose nothing, frame Δv excess 0.02. Bars: 1.25 on links that lose nothing, 3.5
where snapshots come late (each one guessed past is blended back); hits are judged by the frame Δv excess.

### Seeds (every bar holds on 10 draws of jitter and loss, not on one)

Until 2026-12-22 every table here was one draw of the random network, and the bars were set on it. Ten draws showed
that this hid two netcode defects and made several bars luck. Now:

- **How a draw is made.** Each message's delay is its link's one-way time × (1 + 0.3 × U(−1, 1)), drawn on its own.
  Loss is drawn per message; on the TCP-like link (ours: a WebSocket) a lost message arrives max(200 ms, 3 × one-way)
  late and everything behind it waits in order. On the datagram row only snapshots and state reports are dropped or
  reordered (control messages are reliable there, as a real datagram design would have them). There is no burst
  model in the draws; bursts, hitches, stalls and outages are fixed rows.
- **A new message type draws from its own stream** (`NetSim.OWN_STREAM_FROM`: every type from the beat, 18, on; one
  seeded stream per type). It is delayed, lost and held in order like any message of its link, at the link's rates,
  but the draws of everything else stay what they were. The beat was first drawn from the one stream all links
  share, and every draw of every table became another network (cells moved by up to 0.6 with nothing changed in the
  netcode, one bound was moved for it and is back). Whoever adds a message type gives it a number above the last
  and changes nothing here; a type that reuses an old number must not.
- **The seed is a parameter:** `-Dcars.seed=N` shifts every test's seed (0 = the tables printed here). `./gradlew
  check` runs draws 0, 1 and 2 (`carsNetSeed1`, `carsNetSeed2`); `./gradlew carsNetSweep` runs 1 to 9. With
  `-Dcars.soft=1` a missed bar is listed (`SOFTFAIL`) and the run goes on, to see all of them at once.
- **Bars are the worst of the 10 draws plus about a quarter**, and where a cell misses the bar it was meant to meet it
  is listed with what it is held to. "Worst of 10 draws" below has every column of every table: draw 0 and the worst.
- **Fixed rows for what a draw never lands on** (`NetSimStallTest`): one driver's link silent for 300 ms, both ways,
  exactly when a joint simulation starts, at the impact, when it ends and the cars go back to their drivers, and when
  a third car comes into it; and the pedal floored 0.2 s after the cars appear.

What the draws found (each fixed or bounded; the tables are after the fixes):

| what | on | cause | what was done |
|---|---|---|---|
| a head-on 1.5 s after both drivers appeared was judged as a hit at ping 250: 9 to 15 m/s in one frame on the own car | the new "floored" row, every draw | DEFECT: a joint simulation needs both links timed (16 echoes) and 20 reports from each car; timing began only when two driven cars were near each other | every client is timed once at hello (32 echoes); a new driver reports every frame for its first third of a second. After: ≤ 1.25 |
| a driver hit a parked car like a wall at 9 m/s (pushed it 0.1 block instead of 100) | 4 draws of 10, ping 250 with 2 % loss | DEFECT: the hand-over was given 0.6 s of speed ahead, not counting the trip to the client and back: 0.35 s left at ping 250, less than one message sent again | look-ahead 0.9 s plus the driver's round trip. What is left: a silence of over half a second right before contact; counted in the pushing table |
| "11.7 m/s" in a crash at ping 250 on the other screen | 3 draws | METRIC: the hit, drawn one frame late, was compared with the truth shifted by a lag fitted to the entry ease | the hit is also looked for at the frame's own instant. Real remainder: the picture is up to a block short at impact when its ease ends just then |
| the datagram row threw exceptions | 8 draws | HARNESS: control messages (S_ADD, hello) were dropped like snapshots | only snapshots and reports are lossy there |
| a symmetric head-on ended 4 to 6 blocks to one side on some pings; 100 % against 60 % ended on three plateaus | 6 draws | PHYSICS (found here, fixed by the physics worker in e1d8cef and 64e9622): tyres never broke loose and traction control favoured one car, so 3 steps of pedal timing decided who won | pair rows are now held to what the two cars do with no network and pedals up to 4 steps apart ("The result against the physics alone") |
| "cars 1 and 2 when car 4 comes in" 0.5 to 0.64 | every draw at ping 250 | TEST: the window held the moment the pair learns each other's pedal (2 s + a ping), which is the own-car bar's replay | windows that hold it get the own-car bar; the others stay at 0.25 |
| the tank differed between server and client after the ramps | 1 draw | TEST: compared at different instants (the server's car is at the last report, up to a second old after a lost packet) | compared less what the engine burns in that time |
| a clean link's jerk ratio 1.4 at pings 20 to 120 | every draw, on cores e1d8cef to 64e9622 | PHYSICS (fixed by the physics worker in e4930a4): the sedan spun round in the full-throttle slalom, so the drawn car and the true car were compared through a spin. I had read it as the car shaking against the wall and cut the judged window at the wall + 1.5 s: wrong, and taken back | the whole 25 s are judged again; on e4930a4 the ratio is back under its bar |

The two raised bars, looked at frame by frame (2026-12-22, asked by the supervisor: a bar fitted to the result is not a bar):

- **Lossy link, frame Δv excess 4.43 (draw 4, ping 20 with 5 % loss): a defect, fixed, the bar is back at 2.5.** The
  car hits the arena wall at a glancing angle at 23.60 s and scrapes on along it at 15 m/s. 0.3 s later a lost packet
  stalls the stream for 200 ms; the picture, 0.27 s behind, runs out of snapshots just after it drew the hit and
  guesses. A guess never drives into a block: its ray along the velocity found the wall the car was sliding on and
  stopped the car dead. For three frames (50 ms) the car stood still, then the stream came back and it started again:
  5.0 m/s in one frame, 0.8 block made up over 0.3 s. A person sees the car freeze against the wall and jump on.
  Rule: blocks are square to the axes, so when the way is blocked each axis is asked on its own; the blocked one
  ends, the other goes on (`RemoteCar.guess`, `GuessTest`). The car now slides through the stall (the worst frame of that
  whole drive is 0.18 m/s over the true change); worst lossy cell over 10 draws 1.06 (ping 250 with loss apart, listed).
- **Clean link, jerk ratio 1.48 at ping 250 (draw 5): a limit, bar 1.65.** Nothing is lost or guessed there and the
  picture is on the true line within 0.01 block. Each snapshot's delay is 125 ms × (1 ± 0.3); the playback clock
  follows the fastest path and holds a delay as long as the latest snapshot so far, and slews to it at up to 10 %
  (2.5 × the offset), so the drawn speed wanders around the true one: 26.7 m/s true, 26.7 to 27.2 drawn over a
  second, at most 0.04 m/s from one frame to the next (0.7 mm). On the straight the true jerk is nothing, so the
  ratio of the two RMS values over the whole drive rises; on draw 0 it is 0.55, because there the wall hit falls
  inside the counted frames. Nobody sees 2 % of speed coming and going over a second. One part of it was a kink and
  is gone: a snapshot later than any before raised the delay in one step, 0.07 to 0.14 m/s in one frame at 30 m/s;
  the clock's zero and delay are now followed through a 0.3 s ease (`RemoteCar.view`). That took the frame Δv
  excess at ping 250 from 0.52 to 0.23 (the bar from ping 120 is back at 0.5), not the ratio. What is left has no
  cheap rule: a clock that does not follow the lateness runs out of snapshots (guesses, which leave the line), one
  that follows slower takes longer to come back from a stall.

On the physics core faf5070 (idle creep, upshifts that keep their drive, the roll cap; 2026-12-22) the sedan's 10 draws
miss three cells, none of them loosened and none examined yet (draws 0 to 2, which `check` runs, miss nothing):

| cell | bar | draw 0 | worst of 10 |
|---|---|---|---|
| a faked slow link of 0.45 s, further than an honest driver per governor ramp (blocks); the reference is an honest driver on the same link with no faked lateness (`lateLink(0)`) | ≤ 1 | -16.4 | 7.0 (draw 3), 1.8 (draw 7): a knife edge of whether this cheat's corrections land, not a measure of what delaying is worth (see Open, "Bad news taken late": a cheat that avoids the corrections is 9 blocks ahead per ramp on every draw) |
| three cars at ping 120, car 3 on driver 2's screen (frame Δv excess, m/s) | ≤ 1.25 (a listed miss) | under | 1.27 (draw 4) |
| the creeping ending at pings 20 / 250, the rider's car (m/s) | 0.61 (a pin, see Open) | 0.35 | 0.55 on the core before faf5070 |

Bars that moved because of the draws (bound: old → new; measured worst of 10 and the draw; cause):

| bound | old → new | measured | cause |
|---|---|---|---|
| clean link, frame Δv excess, ping ≥ 120 | 0.5 → 0.85 → back to 0.5 | 0.23 (draw 9, ping 250) | was 0.70: the playback clock took each step of its delay as it came; it eases them now (below) |
| clean link, jerk ratio at ping 250 | 1.25 → 1.65 | 1.48 (draw 5): the worst of 10 + 10 % | a limit of a clock that follows the link, see "The two raised bars" below |
| lossy link, jerk ratio | 3.5 → 3.65 | 3.30 (draw 4, ping 60 with 5 %): the worst of 10 + 10 % | one more guess blended back |
| lossy link, frame Δv excess | 2.5 → 5.5 → back to 2.5 | 1.06 (draw 5, ping 60 with 5 %) | was 4.43: a DEFECT in the guess, fixed (below) |
| ping 250, loss 2 %: line p95 (listed miss) | held 0.25 → 0.1 | 0.064 (draw 7; 0.31 while the sedan still spun in the slalom, cores up to 64e9622) | a sixth of the frames are guesses |
| ping 250, loss 2 %: jerk ratio / Δv excess / line max | 8.5 → 10.5 / 2.5 → 6 / 1.0 → 1.75 | 8.04 / 4.61 / 1.38 (draw 9, 3, 7; 31.3 / 11.1 / 1.40 on cores up to 64e9622) | a lost packet is a stall of 375 ms and more; what it costs depends on whether it falls on the slalom, the stop or the wall |
| ping 250, loss 5 %: jerk ratio / Δv excess / line p95 | 24 → 46 / 9 → 26 / 0.2 → 0.3 | 36.9 / 20.5 / 0.23 (draw 7, 7, 6; 65.6 / 20.9 / 0.71 on cores up to 64e9622) | the same, more often |
| rows at 30 and 144 fps: Δv excess / jerk ratio | 0.5 → 1.2 / 1.25 → 1.75 | 0.85 / 1.48 (draw 4, 7) | frames of another length cut the bumps after the wall differently |
| stairs, watcher's height p95 | 0.1 → 0.15 | 0.106 (draw 1) | compared at one fixed lag |
| 3 blocks apart, pings 250: own car (listed miss) | held 1.25 → 2.25 | 1.87 (draw 7) | they meet 0.4 s after the pedals, each with the other's pedal a ping old |
| backing away, pings 250: own car | 1.0 → listed miss, held 1.25 | 1.02 (draw 9) | the other's brake and reverse a ping old |
| crash from 16 blocks, 100 / 60 %, pings 120: the other car | 0.5 → listed miss, held 0.75 | 0.55 (draw 8) | the hit drawn a frame off |
| idle driver pushed, ping 250: the pushed car on the pusher's screen | 0.75 → 1.25 | 1.10 (draw 3) | the pair bar at ping 250 (it had its own, tighter one from one draw) |
| out of a T-bone at ping 250: the other's picture back on the snapshots | 1.25 → 1.5 | 1.27 (draw 0, core 9d9ac9f) | the pusher drives past at speed as the picture changes hands |
| group, 250: another car on a screen (listed miss) | held 2.5 → 3.25 | 2.94 (draw 2) | another driver's pedal a ping late plus the entry ease |
| group of 4, 250: own car (listed miss) | held 1.0 → 1.9 | 1.53 (draw 6, core 9d9ac9f) | pushed by a car whose driver's pedal is a ping old |
| pushing a parked car on a lossy link: deepest overlap | 0.1 → 0.5 when the hand-over came late (counted) | 0.35 (draw 2) | the remaining late hand-overs |
| "the stronger pedal wins", "the same result at every ping" | 3 % of the first ping's result → inside the physics' own range for ±4 steps | see the lean table's note | pedal timing is part of the result |

### Honest drive (25 s: launch, slalom, full stop, handbrake turn, flat out into a wall)

| condition | corrections | watcher lag ms | off the true line p95 / max (blocks) | at fixed lag: pos p95 / max (blocks) | heading p95 / max (°) | jerk: drawn ÷ true, hits left out | frame Δv: drawn / true / excess (m/s) | backtrack (blocks) | frames guessed > 50 ms ahead | drawn past the wall (blocks) |
|---|---|---|---|---|---|---|---|---|---|---|
| ping 20 ms, loss 0 % | 0 | 92 | 0.000 / 0.036 | 0.333 / 0.341 | 0.56 / 0.64 | 1.13 | 11.04 / 9.68 / 0.02 | 0.000 | 0.0 % | 0.000 |
| ping 20 ms, loss 2 % | 0 | 264 | 0.001 / 0.044 | 1.158 / 1.475 | 0.47 / 1.15 | 0.95 | 16.47 / 14.28 / 0.16 | 0.000 | 0.1 % | 0.000 |
| ping 20 ms, loss 5 % | 0 | 268 | 0.002 / 0.046 | 1.208 / 1.518 | 0.34 / 1.29 | 0.80 | 14.57 / 15.92 / 0.37 | 0.000 | 1.3 % | 0.000 |
| ping 60 ms, loss 0 % | 0 | 140 | 0.000 / 0.038 | 0.204 / 0.210 | 0.37 / 0.80 | 0.28 | 11.07 / 11.27 / 0.01 | 0.000 | 0.0 % | 0.000 |
| ping 60 ms, loss 2 % | 0 | 296 | 0.001 / 0.030 | 0.923 / 1.303 | 0.40 / 0.65 | 0.67 | 13.64 / 12.99 / 0.41 | 0.000 | 0.7 % | 0.000 |
| ping 60 ms, loss 5 % | 0 | 300 | 0.002 / 0.039 | 0.969 / 1.343 | 0.39 / 0.79 | 1.34 | 16.42 / 17.88 / 0.41 | 0.000 | 2.4 % | 0.000 |
| ping 120 ms, loss 0 % | 0 | 212 | 0.000 / 0.028 | 0.136 / 0.190 | 0.25 / 0.70 | 0.42 | 13.73 / 12.22 / 0.02 | 0.000 | 0.0 % | 0.000 |
| ping 120 ms, loss 2 % | 0 | 344 | 0.000 / 0.032 | 0.749 / 1.061 | 0.34 / 0.86 | 0.61 | 9.57 / 10.65 / 0.31 | 0.000 | 0.9 % | 0.000 |
| ping 120 ms, loss 5 % | 0 | 348 | 0.006 / 0.024 | 0.873 / 1.209 | 0.62 / 1.77 | 0.50 | 10.54 / 15.25 / 0.32 | 0.000 | 2.3 % | 0.000 |
| ping 250 ms, loss 0 % | 0 | 372 | 0.000 / 0.042 | 0.284 / 0.313 | 0.34 / 0.86 | 0.48 | 12.75 / 12.26 / 0.03 | 0.000 | 0.0 % | 0.000 |
| ping 250 ms, loss 2 % | 0 | 456 | 0.043 / 0.264 | 0.697 / 1.078 | 1.81 / 8.10 | 1.15 | 14.99 / 11.61 / 0.94 | 0.019 | 10.7 % | 0.000 |
| ping 250 ms, loss 5 % | 0 | 460 | 0.096 / 0.451 | 1.146 / 2.847 | 6.65 / 34.89 | 9.28 | 17.59 / 13.64 / 12.37 | 0.006 | 21.9 % | 0.131 |
| ping 120, 300 ms outages every 4 s | 0 | 332 | 0.006 / 0.089 | 2.250 / 2.448 | 4.41 / 7.07 | 0.50 | 9.80 / 16.54 / 0.21 | 0.000 | 2.1 % | 0.000 |
| ping 120, 5 % loss, datagrams (drops + reordering) | 0 | 244 | 0.002 / 0.038 | 0.821 / 1.077 | 1.53 / 2.97 | 0.41 | 11.09 / 10.77 / 0.17 | 0.000 | 2.9 % | 0.000 |
| ping 60, driver at 30 fps | 0 | 144 | 0.001 / 0.022 | 0.196 / 0.213 | 0.20 / 0.99 | 0.39 | 9.97 / 11.28 / 0.02 | 0.000 | 0.0 % | 0.000 |
| ping 60, driver at 144 fps | 0 | 144 | 0.000 / 0.016 | 0.100 / 0.107 | 0.23 / 0.55 | 0.92 | 15.01 / 14.10 / 0.30 | 0.000 | 0.0 % | 0.000 |
| ping 60, watcher at 30 fps | 0 | 140 | 0.000 / 0.020 | 0.260 / 0.264 | 0.49 / 0.81 | 0.59 | 11.29 / 11.56 / 0.02 | 0.000 | 0.0 % | 0.000 |
| ping 60, watcher at 144 fps | 0 | 140 | 0.000 / 0.043 | 0.247 / 0.252 | 0.50 / 0.79 | 0.46 | 12.99 / 12.36 / 0.01 | 0.000 | 0.0 % | 0.000 |
| ping 60, driver hitches 500 ms | 0 | 140 | 0.000 / 0.056 | 0.287 / 0.321 | 0.49 / 1.35 | 0.62 | 9.61 / 10.50 / 0.06 | 0.000 | 0.2 % | 0.000 |
| ping 60, watcher hitches 500 ms | 0 | 140 | 0.000 / 0.038 | 0.208 / 0.217 | 0.37 / 0.80 | 0.28 | 11.07 / 11.27 / 0.01 | 0.000 | 0.0 % | 0.000 |
| ping 60, server stalls 200 ms | 0 | 216 | 0.000 / 0.042 | 1.888 / 2.267 | 4.02 / 7.38 | 0.75 | 14.72 / 17.03 / 0.07 | 0.000 | 0.5 % | 0.000 |
| ping 120, 2 % loss, server handles messages on ticks only | 0 | 360 | 0.001 / 0.031 | 0.577 / 0.859 | 0.59 / 2.54 | 0.64 | 10.85 / 9.92 / 0.51 | 0.000 | 2.0 % | 0.000 |

Thresholds: 0 corrections everywhere. Clean link: off the true line p95 ≤ 0.01 / max ≤ 0.1 blocks, frame Δv excess ≤ 0.5 m/s (1.2 and jerk 1.75 in the rows at 30 and 144 fps), backtrack ≤ 0.02, past the wall ≤ 0.02, heading p95 ≤ 2°, guessed frames ≤ 3 % (10 % at ping 250). Loss, outages, hitches, stalls: p95 ≤ 0.1 / max ≤ 1.0, Δv excess ≤ 2.5, backtrack ≤ 0.25, past the wall ≤ 1.0. Ping 250 with 5 % loss: p95 ≤ 0.2 / max ≤ 2.5, Δv excess ≤ 6, past the wall ≤ 2.5. Jerk ratio ≤ 1.25 on a link that loses nothing (1.65 at ping 250), ≤ 3.65 elsewhere; lag ≤ ping + 260 ms everywhere.

Cells that miss their threshold:
- **ping 250 ms, loss 5 %, jerk ratio: 9.280, threshold 3.650 (MISSED).** the same stalls of over 0.45 s: the picture slides or jumps back onto the car. Held to ≤ 46.
- **ping 250 ms, loss 5 %, frame Δv excess: 12.366, threshold 6.000 (MISSED).** a stall of over 0.45 s at top speed leaves the picture more than 12 blocks behind: past what a blend slides, so part of it is a jump. Held to ≤ 26.

### Input latency (key press to the first frame that draws its effect)

| frame rate | worst ms | mean ms | bound: one frame + one 120 Hz step |
|---|---|---|---|
| 30 fps | 33.3 | 16.7 | 41.7 |
| 60 fps | 16.6 | 8.5 | 25.0 |
| 144 fps | 13.7 | 4.4 | 15.3 |

### A forced 1-block correction (the server shoves a car sideways at ~25 m/s)

| ping | corrections | driver: offset at start | worst offset change per frame (60 fps) | gone after ms | driver's worst frame Δv (m/s) | watcher's worst frame Δv (m/s) |
|---|---|---|---|---|---|---|
| 20 ms | 1 | 0.99 | 0.089 | 279 | 1.13 | 1.13 |
| 60 ms | 1 | 0.99 | 0.089 | 268 | 1.13 | 1.13 |
| 120 ms | 1 | 0.99 | 0.089 | 281 | 1.13 | 1.12 |
| 250 ms | 1 | 0.99 | 0.089 | 269 | 1.13 | 1.12 |

### A wall appears in front of a car at ~27 m/s (the server knows first; the client learns ping/2 + 50 ms later)

| ping | wall ahead (blocks) | corrections | biggest (blocks) | blend gone after ms | the driver's own picture |
|---|---|---|---|---|---|
| 60 ms | 3 | 1 | 0.02 | 180 | drawn at most 0.19 past the wall face |
| 60 ms | 6 | 0 | 0.00 | 0 | drawn at most 0.01 past the wall face |
| 60 ms | 40 | 0 | 0.00 | 0 | drawn at most 0.01 past the wall face |
| 120 ms | 3 | 1 | 0.53 | 267 | drawn at most 2.08 past the wall face |
| 120 ms | 6 | 0 | 0.00 | 0 | drawn at most 0.01 past the wall face |
| 120 ms | 40 | 0 | 0.00 | 0 | drawn at most 0.01 past the wall face |
| 250 ms | 3 | 1 | 5.77 | 504 | drawn at most 5.72 past the wall face |
| 250 ms | 6 | 1 | 0.55 | 253 | drawn at most 2.86 past the wall face |
| 250 ms | 40 | 0 | 0.00 | 0 | drawn at most 0.01 past the wall face |

### Terrain (flat out over a slab, onto a one-block platform and off it, into a line of fence posts or the edge of the loaded world)

| ping, loss, what ends the road | corrections | highest the car got (blocks above the road) | where it stopped (z) | watcher: off the true line p95 / max | frame Δv excess (m/s) | height error p95 (blocks) |
|---|---|---|---|---|---|---|
| 60 ms, 0 %, fence posts at z = 80 | 0 | 1.40 | 78.3 | 0.001 / 0.003 | 0.73 | 0.004 |
| 120 ms, 2 %, fence posts at z = 80 | 0 | 1.40 | 78.3 | 0.001 / 0.002 | 0.11 | 0.003 |
| 250 ms, 0 %, fence posts at z = 80 | 0 | 1.40 | 78.3 | 0.001 / 0.005 | 0.02 | 0.012 |
| 120 ms, 2 %, no fence: the loaded world ends at z = 121 | 0 | 1.40 | 118.9 | 0.000 / 0.009 | 0.11 | 0.006 |

### Crash: a driven car rear-ends a parked one at ~19 m/s (one simulation in the hitter's client, see "Pushing")

| ping | hits the server saw | crash corrections | hitter 0.25 s after / before (m/s) | parked car, fastest after (m/s) | settled ms after the last hit | overlap left (blocks) |
|---|---|---|---|---|---|---|
| 20 ms | 1 | 0 | 10.4 / 22.4 | 11.5 | 0 | 0.01 |
| 60 ms | 1 | 0 | 10.4 / 22.4 | 11.5 | 0 | 0.01 |
| 120 ms | 1 | 0 | 10.4 / 22.4 | 11.5 | 0 | 0.01 |
| 250 ms | 1 | 0 | 10.5 / 22.4 | 11.5 | 0 | 0.01 |

### Crash: a driven car rear-ends another driver's standing car at ~19 m/s, its driver on the brake (one simulation on the server, see "Two driven cars meeting")

| ping | hits the server saw | crash corrections | hitter 0.25 s after / before (m/s) | other car, fastest after (m/s) | settled ms after the last hit | overlap left (blocks) |
|---|---|---|---|---|---|---|
| 20 ms | 1 | 0 | 10.3 / 22.4 | 11.5 | 0 | 0.01 |
| 60 ms | 1 | 0 | 10.2 / 22.4 | 11.5 | 0 | 0.01 |
| 120 ms | 1 | 0 | 10.5 / 22.4 | 11.5 | 0 | 0.01 |
| 250 ms | 1 | 0 | 10.2 / 22.4 | 11.5 | 0 | 0.01 |

### Handover: the driver gets out at ~25 m/s (the server rolls the car on), someone else gets in while it still rolls

| ping | first driver's worst frame Δv (m/s) | second driver's | a third watcher's | corrections |
|---|---|---|---|---|
| 20 ms | 0.58 | 0.32 | 0.32 | 0 |
| 60 ms | 0.68 | 0.32 | 0.32 | 0 |
| 120 ms | 0.81 | 0.32 | 0.32 | 0 |
| 250 ms | 0.91 | 0.32 | 0.32 | 0 |

### A modified client (the server's car is what everyone else sees and what counts)

| cheat | honest reach in 8 s (blocks) | server's car with the cheat | fastest the server's car went (m/s) | corrections sent |
|---|---|---|---|---|
| engine ×2.5 | 168 | 169 | 26.7 | 83 |
| engine ×2.5, ignores corrections | 168 | 15 | 6.4 | 1 |
| engine ×2.5, for 60 s (honest: 1556) | 168 | 1557 | 26.7 | 844 |
| car clock ×1.5 | 168 | 69 | 26.3 | 4 |
| drives through a wall at z = 30 | 168 | 28 | 20.6 | 1 |
| drives on with an empty tank (honest: rolls out at 103) | 168 | 98 | 22.4 | 1 |

### A modified client that never takes the server's new values and holds its reports back after each (a faked slow link), ping 60

| faked delay | further than an honest driver per governor ramp (blocks) | further with an emptied tank (blocks) | corrections: ramps / tank |
|---|---|---|---|
| 0.00 s | -3.2 | 11.7 | 4 / 1 |
| 0.25 s | -2.4 | 11.5 | 4 / 1 |
| 0.45 s | -46.2 | 11.5 | 3 / 1 |
| 1.00 s | -121.4 | 8.5 | 2 / 1 |
| 2.00 s | -141.7 | -28.6 | 4 / 2 |

### A modified client that takes bad news late, over a minute of seven governor ramps (ping 60; blocks ahead of an honest driver after the minute)

| the cheat | ahead after the minute (blocks) | per ramp | corrections |
|---|---|---|---|
| never takes new values, holds its reports back 0.45 s after each (the row above) | -165.5 | -23.6 | 12 |
| takes each lower limit 0.75 s late, each higher one at once | 63.8 | 9.1 | 0 |
| the same and a claimed lateness: clock 1 s ahead for half a second at 82 s, each lower limit 1.70 s late at first, less as the claim wears off | 74.2 | 10.6 | 32 |
| claimed lateness toggled every 4 s (clock 0.12 s ahead for half a second, as often as the clock rule allows), each lower limit 0.85 s late | 97.3 | 13.9 | 22 |

### Flood

100 000 reports in one instant: 785 ms on the server, 0 re-simulated steps (the rest dropped unread).

### Cost (one car driven for 20 s; the exact state of a four-wheel car is 307 bytes)

- driver → server: 6596 bytes/s in 20.8 messages/s (payload; the exact state dominates)
- server → each watcher: 1243 bytes/s
- server → driver: 15 bytes/s (the beat: three bytes four times a second, so a silent line can be told from a quiet road; nothing else while it is not corrected)
- server time per report, re-simulation included: 60.9 µs (6 physics steps per report)

The server-time bar (`bandwidthAndServerTime`) means a report may cost at most 10 physics steps of the same JVM (timed
against a physics-step yardstick beside every pass, plus 200 µs on a quiet machine); measured 3.8 to 6.7 on every car
and draw, 5.5 to 5.9 under gradle's coverage agent at load 22. The flood line above was read on a machine at load 34;
the same test on aacd7cd at load 7: 33 ms (its bound is 2 s).

### Riders

A passenger's seat position against the drawn car over 10 s at ping 120, 5 % loss: moves by at most 1.5e-14 blocks (it is computed from the same pose the car is drawn with).

### The chunk-ahead governor ramps the top speed (a new S_MODS every tick for a second, down and up, four times)

| ping, loss | corrections | mods sent | fastest / slowest while held (m/s) | versions still waiting at the end |
|---|---|---|---|---|
| 60 ms, 0 % | 0 | 160 | 26.7 / 18.1 | 0 |
| 250 ms, 0 % | 0 | 160 | 26.7 / 18.1 | 0 |
| 120 ms, 5 % | 0 | 160 | 26.7 / 18.3 | 0 |
| 250 ms, 5 % | 0 | 160 | 26.7 / 17.8 | 0 |

### The launch cars: the honest drive (same 25 s script as the sedan's grid)

| car | wheels | exact state (bytes) | watcher view (bytes) | driver → server (bytes/s) | server → watcher (bytes/s) | link | corrections | off the true line p95 / max (blocks) | frame Δv excess (m/s) | guessed frames |
|---|---|---|---|---|---|---|---|---|---|---|
| longhauler | 6 | 355 | 56 | 7125 | 1366 | ping 60, loss 0 % | 0 | 0.000 / 0.002 | 0.03 | 0.0 % |
| longhauler | 6 | 355 | 56 | 7111 | 1405 | ping 120, loss 2 % | 0 | 0.000 / 0.004 | 0.17 | 0.8 % |
| prospector | 4 | 307 | 50 | 6256 | 1258 | ping 60, loss 0 % | 0 | 0.000 / 0.023 | 0.07 | 0.6 % |
| prospector | 4 | 307 | 50 | 6270 | 1306 | ping 120, loss 2 % | 0 | 0.002 / 0.020 | 0.21 | 0.8 % |
| crocodile | 4 | 307 | 50 | 6360 | 1278 | ping 60, loss 0 % | 0 | 0.000 / 0.006 | 0.04 | 0.0 % |
| crocodile | 4 | 307 | 50 | 6348 | 1321 | ping 120, loss 2 % | 0 | 0.000 / 0.006 | 0.19 | 0.8 % |
| quad | 4 | 307 | 50 | 6569 | 1315 | ping 60, loss 0 % | 0 | 0.000 / 0.000 | 0.02 | 0.0 % |
| quad | 4 | 307 | 50 | 6557 | 1353 | ping 120, loss 2 % | 0 | 0.000 / 0.005 | 0.13 | 0.8 % |
| thunderclap | 4 | 307 | 50 | 6598 | 1320 | ping 60, loss 0 % | 0 | 0.000 / 0.015 | 0.08 | 0.0 % |
| thunderclap | 4 | 307 | 50 | 6585 | 1375 | ping 120, loss 2 % | 0 | 0.000 / 0.020 | 0.46 | 0.9 % |

### The launch cars against a 45° flight of 8 stairs (pedal held for 14 s; stairs stay real: some climb, some stall)

| car | link | corrections | highest the car got (blocks) | climb blocked seen | watcher: off the true line p95 / max | height error p95 at one fixed lag | frame Δv excess (m/s) |
|---|---|---|---|---|---|---|---|
| longhauler | ping 60, loss 0 % | 0 | 3.99 | yes | 0.000 / 0.000 | 0.005 | 0.26 |
| longhauler | ping 120, loss 2 % | 0 | 3.99 | yes | 0.000 / 0.000 | 0.005 | 1.36 |
| prospector | ping 60, loss 0 % | 0 | 8.12 | no | 0.000 / 0.000 | 0.069 | 0.01 |
| prospector | ping 120, loss 2 % | 0 | 8.11 | no | 0.000 / 0.000 | 0.038 | 0.27 |
| crocodile | ping 60, loss 0 % | 0 | 8.05 | yes | 0.000 / 0.000 | 0.038 | 0.06 |
| crocodile | ping 120, loss 2 % | 0 | 8.05 | yes | 0.000 / 0.000 | 0.020 | 6.04 |
| quad | ping 60, loss 0 % | 0 | 8.03 | no | 0.000 / 0.000 | 0.040 | 0.10 |
| quad | ping 120, loss 2 % | 0 | 8.03 | no | 0.000 / 0.000 | 0.035 | 0.11 |
| thunderclap | ping 60, loss 0 % | 0 | 8.97 | no | 0.000 / 0.000 | 0.090 | 0.22 |
| thunderclap | ping 120, loss 2 % | 0 | 8.97 | no | 0.000 / 0.000 | 0.064 | 1.43 |

### Pushing a car nobody drives, 10 s (an empty, parked sedan; one simulation owns both, see "Pushing")

| ping, loss | pedal, start | hand-overs (given / taken back) | corrections | pushed car moved (blocks) | deepest overlap on the server (blocks) | pusher's own car: frame Δv excess (m/s) | pusher sees the pushed car: worst frame Δv (m/s) | a watcher sees the pushed car: worst frame Δv | drawn inside the pusher, deepest (blocks) |
|---|---|---|---|---|---|---|---|---|---|
| 20 ms, 0 % | 60 %, leaning | 1 / 0 | 0 | 29.09 | 0.011 | 0.00 | 0.06 | 0.07 | 0.01 |
| 60 ms, 0 % | 60 %, leaning | 1 / 0 | 0 | 29.09 | 0.011 | 0.00 | 0.06 | 0.07 | 0.01 |
| 120 ms, 0 % | 60 %, leaning | 1 / 0 | 0 | 29.09 | 0.011 | 0.00 | 0.06 | 0.07 | 0.01 |
| 250 ms, 0 % | 60 %, leaning | 1 / 0 | 0 | 29.10 | 0.011 | 0.00 | 0.06 | 0.07 | 0.01 |
| 120 ms, 2 % | 60 %, leaning | 1 / 0 | 0 | 29.09 | 0.011 | 0.00 | 0.06 | 0.07 | 0.01 |
| 250 ms, 2 % | 60 %, leaning | 1 / 0 | 0 | 29.09 | 0.011 | 0.00 | 0.06 | 0.75 | 0.01 |
| 20 ms, 0 % | 100 %, leaning | 1 / 0 | 0 | 83.66 | 0.011 | 0.00 | 0.08 | 0.08 | 0.01 |
| 60 ms, 0 % | 100 %, leaning | 1 / 0 | 0 | 83.29 | 0.011 | 0.00 | 0.14 | 0.13 | 0.01 |
| 120 ms, 0 % | 100 %, leaning | 1 / 0 | 0 | 83.24 | 0.011 | 0.00 | 0.15 | 0.14 | 0.01 |
| 250 ms, 0 % | 100 %, leaning | 1 / 0 | 0 | 83.18 | 0.011 | 0.00 | 0.15 | 0.14 | 0.01 |
| 120 ms, 2 % | 100 %, leaning | 1 / 0 | 0 | 83.24 | 0.011 | 0.00 | 0.15 | 0.14 | 0.01 |
| 250 ms, 2 % | 100 %, leaning | 1 / 0 | 0 | 83.12 | 0.011 | 0.00 | 0.14 | 2.04 | 0.01 |
| 20 ms, 0 % | 60 %, 8 blocks back | 1 / 0 | 0 | 72.01 | 0.011 | 0.00 | 3.59 | 4.63 | 0.01 |
| 60 ms, 0 % | 60 %, 8 blocks back | 1 / 0 | 0 | 72.01 | 0.011 | 0.00 | 3.59 | 3.19 | 0.01 |
| 120 ms, 0 % | 60 %, 8 blocks back | 1 / 0 | 0 | 72.01 | 0.011 | 0.00 | 3.59 | 3.85 | 0.01 |
| 250 ms, 0 % | 60 %, 8 blocks back | 1 / 0 | 0 | 72.01 | 0.011 | 0.00 | 3.59 | 3.20 | 0.01 |
| 120 ms, 2 % | 60 %, 8 blocks back | 1 / 0 | 0 | 72.01 | 0.011 | 0.00 | 3.59 | 4.32 | 0.01 |
| 250 ms, 2 % | 60 %, 8 blocks back | 1 / 0 | 0 | 72.01 | 0.011 | 0.00 | 3.59 | 4.26 | 0.01 |
| 20 ms, 0 % | 100 %, 8 blocks back | 1 / 0 | 0 | 109.23 | 0.011 | 0.00 | 4.81 | 4.22 | 0.01 |
| 60 ms, 0 % | 100 %, 8 blocks back | 1 / 0 | 0 | 109.23 | 0.011 | 0.00 | 4.82 | 5.70 | 0.01 |
| 120 ms, 0 % | 100 %, 8 blocks back | 1 / 0 | 0 | 109.10 | 0.011 | 0.00 | 4.82 | 4.06 | 0.01 |
| 250 ms, 0 % | 100 %, 8 blocks back | 1 / 0 | 0 | 108.96 | 0.011 | 0.00 | 4.81 | 3.25 | 0.01 |
| 120 ms, 2 % | 100 %, 8 blocks back | 1 / 0 | 0 | 109.10 | 0.011 | 0.00 | 4.82 | 3.16 | 0.01 |
| 250 ms, 2 % | 100 %, 8 blocks back | 1 / 0 | 0 | 109.03 | 0.011 | 0.00 | 4.81 | 5.54 | 0.01 |

Hand-overs that came after the bumpers (lossy rows only; see "Seeds"): 0 of 8.

### Pushing, then backing away; and pushing one empty car into a second one

| what | ping, loss | hand-overs (given / taken back) | corrections | car 2 moved, car 3 moved (blocks) | the pusher sees car 2: worst frame Δv after letting go (m/s) | a watcher sees car 2: worst frame Δv | car 2 where the server has it vs the pusher's last picture (blocks) |
|---|---|---|---|---|---|---|---|
| one empty car | 20 ms, 0 % | 1 / 1 | 0 | 23.23, 0.00 | 0.00 | 0.01 | 0.000 |
| one empty car | 120 ms, 0 % | 1 / 1 | 0 | 23.23, 0.00 | 0.00 | 0.01 | 0.000 |
| one empty car | 250 ms, 0 % | 1 / 1 | 0 | 23.23, 0.00 | 0.00 | 0.01 | 0.000 |
| one empty car | 120 ms, 2 % | 1 / 1 | 0 | 23.23, 0.00 | 0.00 | 0.01 | 0.000 |
| two empty cars in a row | 20 ms, 0 % | 2 / 2 | 0 | 11.76, 5.85 | 0.00 | 0.00 | 0.000 |
| two empty cars in a row | 120 ms, 0 % | 2 / 2 | 0 | 11.76, 5.85 | 0.00 | 0.00 | 0.000 |
| two empty cars in a row | 250 ms, 0 % | 2 / 2 | 0 | 11.76, 5.85 | 0.00 | 0.00 | 0.000 |
| two empty cars in a row | 120 ms, 2 % | 2 / 2 | 0 | 11.76, 5.85 | 0.00 | 0.00 | 0.000 |

### A modified client and the car it pushes

The empty car after 6 s of full pedal behind it: honest client 39.9 blocks on, 0 corrections; a client with a ×2.5 engine and a feather-light copy of the pushed car: 39.8 blocks on, 121 corrections (the server keeps its own run of both cars).

### Two drivers leaning on each other, pedals down from 2 s to 10 s (one simulation on the server, both clients predict it)

| ping: one / the other | start | pedals | joint began, after the pedals (ms; negative: before) | hits judged before it | corrections: one / other / server | joints begun / ended | joint states as predicted / replayed: one, other | the pair's midpoint at 10 s, along the first car's way (blocks) | steps run on a late driver's last input | deepest overlap in the joint simulation (blocks) | own car on its driver's screen, frame Δv excess (m/s): one, other | the other car on that screen during the joint simulation: one, other | ... and after it (its picture goes back to the snapshots): one, other |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 20 / 20 ms | nose to nose, touching | 100 % / 100 % | -1000 | 0 | 0 / 0 / 0 | 1 / 0 | 18 / 3, 18 / 3 | -0.01 | 0 | 0.011 | 0.04, 0.04 | 0.05, 0.05 | 0.00, 0.00 |
| 60 / 60 ms | nose to nose, touching | 100 % / 100 % | -1000 | 0 | 0 / 0 / 0 | 1 / 0 | 17 / 3, 17 / 3 | -0.01 | 0 | 0.011 | 0.10, 0.10 | 0.07, 0.07 | 0.00, 0.00 |
| 120 / 120 ms | nose to nose, touching | 100 % / 100 % | -900 | 0 | 0 / 0 / 0 | 1 / 0 | 17 / 3, 17 / 3 | 0.01 | 0 | 0.011 | 0.17, 0.20 | 0.16, 0.20 | 0.00, 0.00 |
| 250 / 250 ms | nose to nose, touching | 100 % / 100 % | -650 | 0 | 0 / 0 / 0 | 1 / 0 | 18 / 3, 18 / 3 | -0.01 | 0 | 0.011 | 0.61, 0.45 | 0.61, 0.46 | 0.00, 0.00 |
| 20 / 250 ms | nose to nose, touching | 100 % / 100 % | -750 | 0 | 0 / 0 / 0 | 1 / 0 | 18 / 3, 18 / 3 | -0.04 | 0 | 0.011 | 0.18, 0.58 | 0.15, 0.58 | 0.00, 0.00 |
| 20 / 20 ms | nose to nose, touching | 100 % / 60 % | -1000 | 0 | 0 / 0 / 0 | 1 / 0 | 238 / 3, 238 / 3 | 29.41 | 0 | 0.011 | 0.02, 0.02 | 0.03, 0.03 | 0.00, 0.00 |
| 60 / 60 ms | nose to nose, touching | 100 % / 60 % | -1000 | 0 | 0 / 0 / 0 | 1 / 0 | 236 / 3, 236 / 3 | 29.41 | 0 | 0.011 | 0.03, 0.07 | 0.09, 0.12 | 0.00, 0.00 |
| 120 / 120 ms | nose to nose, touching | 100 % / 60 % | -900 | 0 | 0 / 0 / 0 | 1 / 0 | 221 / 3, 221 / 3 | 29.41 | 0 | 0.011 | 0.11, 0.18 | 0.09, 0.19 | 0.00, 0.00 |
| 250 / 250 ms | nose to nose, touching | 100 % / 60 % | -650 | 0 | 0 / 0 / 0 | 1 / 0 | 196 / 3, 197 / 3 | 29.41 | 0 | 0.011 | 0.30, 0.62 | 0.27, 0.63 | 0.00, 0.00 |
| 20 / 250 ms | nose to nose, touching | 100 % / 60 % | -750 | 0 | 0 / 0 / 0 | 1 / 0 | 168 / 3, 166 / 3 | 28.76 | 0 | 0.011 | 0.13, 0.41 | 0.20, 0.44 | 0.00, 0.00 |
| 20 / 20 ms | nose to nose, touching | 60 % / 100 % | -1000 | 0 | 0 / 0 / 0 | 1 / 0 | 238 / 3, 238 / 3 | -28.66 | 0 | 0.011 | 0.02, 0.02 | 0.02, 0.04 | 0.00, 0.00 |
| 60 / 60 ms | nose to nose, touching | 60 % / 100 % | -1000 | 0 | 0 / 0 / 0 | 1 / 0 | 236 / 3, 236 / 3 | -28.66 | 0 | 0.011 | 0.07, 0.03 | 0.12, 0.09 | 0.00, 0.00 |
| 120 / 120 ms | nose to nose, touching | 60 % / 100 % | -900 | 0 | 0 / 0 / 0 | 1 / 0 | 219 / 3, 219 / 3 | -28.66 | 0 | 0.011 | 0.13, 0.11 | 0.13, 0.10 | 0.00, 0.00 |
| 250 / 250 ms | nose to nose, touching | 60 % / 100 % | -650 | 0 | 0 / 0 / 0 | 1 / 0 | 196 / 3, 197 / 3 | -28.66 | 0 | 0.011 | 0.68, 0.43 | 0.69, 0.42 | 0.00, 0.00 |
| 20 / 250 ms | nose to nose, touching | 60 % / 100 % | -750 | 0 | 0 / 0 / 0 | 1 / 0 | 182 / 3, 180 / 3 | -29.65 | 0 | 0.011 | 0.22, 0.32 | 0.23, 0.29 | 0.00, 0.00 |
| 20 / 20 ms | nose into the other's side, touching | 100 % / brake | -1000 | 0 | 0 / 0 / 0 | 1 / 1 | 71 / 2, 71 / 2 | 56.22 | 0 | 0.012 | 0.00, 0.00 | 0.00, 0.00 | 0.13, 0.22 |
| 60 / 60 ms | nose into the other's side, touching | 100 % / brake | -1000 | 0 | 0 / 0 / 0 | 1 / 1 | 70 / 2, 70 / 2 | 56.22 | 0 | 0.012 | 0.00, 0.00 | 0.00, 0.08 | 0.13, 0.25 |
| 120 / 120 ms | nose into the other's side, touching | 100 % / brake | -900 | 0 | 0 / 0 / 0 | 1 / 1 | 71 / 2, 71 / 2 | 56.22 | 0 | 0.012 | 0.00, 0.00 | 0.00, 0.17 | 0.11, 0.18 |
| 250 / 250 ms | nose into the other's side, touching | 100 % / brake | -650 | 0 | 0 / 0 / 0 | 1 / 1 | 67 / 2, 67 / 2 | 56.22 | 0 | 0.012 | 0.00, 0.03 | 0.01, 0.18 | 0.08, 0.78 |
| 20 / 250 ms | nose into the other's side, touching | 100 % / brake | -750 | 0 | 0 / 0 / 0 | 1 / 1 | 57 / 2, 57 / 2 | 56.25 | 0 | 0.012 | 0.05, 0.05 | 0.37, 0.18 | 0.11, 0.14 |
| 20 / 20 ms | nose into the other's side, touching | 100 % / 60 % | -1000 | 0 | 0 / 0 / 0 | 1 / 0 | 238 / 3, 238 / 3 | 10.12 | 0 | 0.015 | 0.10, 0.08 | 0.03, 0.06 | 0.00, 0.00 |
| 60 / 60 ms | nose into the other's side, touching | 100 % / 60 % | -1000 | 0 | 0 / 0 / 0 | 1 / 0 | 236 / 3, 236 / 3 | 10.12 | 0 | 0.016 | 0.10, 0.08 | 0.05, 0.06 | 0.00, 0.00 |
| 120 / 120 ms | nose into the other's side, touching | 100 % / 60 % | -900 | 0 | 0 / 0 / 0 | 1 / 0 | 221 / 3, 221 / 3 | 10.12 | 0 | 0.016 | 0.10, 0.08 | 0.10, 0.12 | 0.00, 0.00 |
| 250 / 250 ms | nose into the other's side, touching | 100 % / 60 % | -650 | 0 | 0 / 0 / 0 | 1 / 0 | 196 / 3, 197 / 3 | 10.12 | 0 | 0.016 | 0.28, 0.44 | 0.34, 0.47 | 0.00, 0.00 |
| 20 / 250 ms | nose into the other's side, touching | 100 % / 60 % | -750 | 0 | 0 / 0 / 0 | 1 / 0 | 168 / 3, 166 / 3 | 10.34 | 0 | 0.015 | 0.08, 0.47 | 0.11, 0.18 | 0.00, 0.00 |
| 20 / 20 ms | nose to nose, 3 blocks apart | 100 % / 60 % | 150 | 0 | 0 / 0 / 0 | 1 / 0 | 234 / 2, 234 / 2 | 26.38 | 0 | 0.011 | 0.02, 0.02 | 0.01, 0.01 | 0.00, 0.00 |
| 60 / 60 ms | nose to nose, 3 blocks apart | 100 % / 60 % | 150 | 0 | 0 / 0 / 0 | 1 / 0 | 233 / 2, 233 / 2 | 26.38 | 0 | 0.011 | 0.03, 0.04 | 0.15, 0.24 | 0.00, 0.00 |
| 120 / 120 ms | nose to nose, 3 blocks apart | 100 % / 60 % | 200 | 0 | 0 / 0 / 0 | 1 / 0 | 208 / 2, 209 / 2 | 26.86 | 0 | 0.011 | 0.06, 0.19 | 0.26, 0.45 | 0.00, 0.00 |
| 250 / 250 ms | nose to nose, 3 blocks apart | 100 % / 60 % | 250 | 0 | 0 / 0 / 0 | 1 / 0 | 190 / 2, 190 / 2 | 26.38 | 0 | 0.011 | 1.40, 1.06 | 0.32, 0.49 | 0.00, 0.00 |
| 20 / 250 ms | nose to nose, 3 blocks apart | 100 % / 60 % | 150 | 0 | 0 / 0 / 0 | 1 / 0 | 171 / 2, 169 / 2 | 26.38 | 0 | 0.011 | 0.07, 0.24 | 0.35, 0.57 | 0.00, 0.00 |
| 20 / 20 ms | nose to nose, 16 blocks apart (they meet at ~18 m/s each) | 100 % / 100 % | 400 | 0 | 0 / 0 / 0 | 1 / 0 | 35 / 2, 35 / 2 | -0.01 | 0 | 0.011 | 0.04, 0.04 | 0.05, 0.05 | 0.00, 0.00 |
| 60 / 60 ms | nose to nose, 16 blocks apart (they meet at ~18 m/s each) | 100 % / 100 % | 300 | 0 | 0 / 0 / 0 | 1 / 0 | 37 / 2, 37 / 2 | 0.01 | 0 | 0.011 | 0.08, 0.08 | 0.07, 0.07 | 0.00, 0.00 |
| 120 / 120 ms | nose to nose, 16 blocks apart (they meet at ~18 m/s each) | 100 % / 100 % | 200 | 0 | 0 / 0 / 0 | 1 / 0 | 42 / 2, 42 / 2 | 0.05 | 0 | 0.011 | 0.20, 0.20 | 0.25, 0.29 | 0.00, 0.00 |
| 250 / 250 ms | nose to nose, 16 blocks apart (they meet at ~18 m/s each) | 100 % / 100 % | 250 | 0 | 0 / 0 / 0 | 1 / 0 | 31 / 2, 31 / 2 | -0.01 | 0 | 0.011 | 0.47, 0.46 | 0.56, 0.67 | 0.00, 0.00 |
| 20 / 250 ms | nose to nose, 16 blocks apart (they meet at ~18 m/s each) | 100 % / 100 % | 150 | 0 | 0 / 0 / 0 | 1 / 0 | 31 / 2, 31 / 2 | 0.01 | 0 | 0.011 | 0.17, 0.33 | 0.33, 0.57 | 0.00, 0.00 |
| 20 / 20 ms | nose to nose, 16 blocks apart (they meet at ~18 m/s each) | 100 % / 60 % | 400 | 0 | 0 / 0 / 0 | 1 / 0 | 229 / 2, 229 / 2 | 18.91 | 0 | 0.011 | 0.02, 0.04 | 0.03, 0.04 | 0.00, 0.00 |
| 60 / 60 ms | nose to nose, 16 blocks apart (they meet at ~18 m/s each) | 100 % / 60 % | 350 | 0 | 0 / 0 / 0 | 1 / 0 | 192 / 2, 192 / 2 | 18.91 | 0 | 0.011 | 0.03, 0.08 | 0.04, 0.07 | 0.00, 0.00 |
| 120 / 120 ms | nose to nose, 16 blocks apart (they meet at ~18 m/s each) | 100 % / 60 % | 250 | 0 | 0 / 0 / 0 | 1 / 0 | 225 / 2, 225 / 2 | 19.31 | 0 | 0.011 | 0.07, 0.12 | 0.10, 0.21 | 0.00, 0.00 |
| 250 / 250 ms | nose to nose, 16 blocks apart (they meet at ~18 m/s each) | 100 % / 60 % | 250 | 0 | 0 / 0 / 0 | 1 / 0 | 180 / 2, 180 / 2 | 18.91 | 0 | 0.011 | 0.24, 0.67 | 0.74, 0.78 | 0.00, 0.00 |
| 20 / 250 ms | nose to nose, 16 blocks apart (they meet at ~18 m/s each) | 100 % / 60 % | 150 | 0 | 0 / 0 / 0 | 1 / 0 | 168 / 2, 166 / 2 | 18.91 | 0 | 0.011 | 0.07, 0.40 | 0.19, 0.57 | 0.00, 0.00 |

The result against the physics alone (pedal timing; see "Seeds"):
- nose to nose, touching, 100 % / 100 %: the two cars with no network, the second pedal 4 steps early to 4 steps late: the midpoint at 10 s is -0.11 to 0.10 blocks; over the pings here: -0.04 to 0.01.
- nose to nose, touching, 100 % / 60 %: the two cars with no network, the second pedal 4 steps early to 4 steps late: the midpoint at 10 s is 28.14 to 30.58 blocks; over the pings here: 28.76 to 29.41.
- nose to nose, touching, 60 % / 100 %: the two cars with no network, the second pedal 4 steps early to 4 steps late: the midpoint at 10 s is -30.71 to -27.17 blocks; over the pings here: -29.65 to -28.66.
- nose into the other's side, touching, 100 % / brake: the two cars with no network, the second pedal 4 steps early to 4 steps late: the midpoint at 10 s is 55.82 to 56.31 blocks; over the pings here: 56.22 to 56.25.
- nose into the other's side, touching, 100 % / 60 %: the two cars with no network, the second pedal 4 steps early to 4 steps late: the midpoint at 10 s is 9.95 to 16.93 blocks; over the pings here: 10.12 to 10.34.
- nose to nose, 3 blocks apart, 100 % / 60 %: the two cars with no network, the second pedal 4 steps early to 4 steps late: the midpoint at 10 s is 26.04 to 27.14 blocks; over the pings here: 26.38 to 26.86.
- nose to nose, 16 blocks apart (they meet at ~18 m/s each), 100 % / 100 %: the two cars with no network, the second pedal 4 steps early to 4 steps late: the midpoint at 10 s is -0.24 to 0.23 blocks; over the pings here: -0.01 to 0.05.
- nose to nose, 16 blocks apart (they meet at ~18 m/s each), 100 % / 60 %: the two cars with no network, the second pedal 4 steps early to 4 steps late: the midpoint at 10 s is 18.21 to 19.69 blocks; over the pings here: 18.91 to 19.31.

Cells that miss their bar:
- **nose to nose, 3 blocks apart 1.0/0.6 ping 250.0/250.0: own car, first driver: 1.40, bar 1.00 (MISSED).** they meet 0.4 s after the pedals at about 3 m/s each, while each client still has the other's pedal a ping old: one frame of 1.0 to 1.7 m/s on a driver's own car (bar 1.0; held to the worst of 10 draws and a fifth: 1.87 and 2.25. With the beat drawn from the links' one stream it read 2.264 on draws 0 and 7; the beat has its own stream since, NetSim.OWN_STREAM_FROM, and the worst is 1.71, draw 5). Held to < 2.25.
- **nose to nose, 3 blocks apart 1.0/0.6 ping 250.0/250.0: own car, second driver: 1.06, bar 1.00 (MISSED).** they meet 0.4 s after the pedals at about 3 m/s each, while each client still has the other's pedal a ping old: one frame of 1.0 to 1.7 m/s on a driver's own car (bar 1.0; held to the worst of 10 draws and a fifth: 1.87 and 2.25. With the beat drawn from the links' one stream it read 2.264 on draws 0 and 7; the beat has its own stream since, NetSim.OWN_STREAM_FROM, and the worst is 1.71, draw 5). Held to < 2.25.

### One driver has nothing down and the other pushes ("you steer, I push"): 60 % pedal from 2 s to 10 s, the pushed driver turns the wheel half right from 5 s to 8 s

| ping (both) | start | corrections | pushed car moved by 10 s (blocks) | the wheel at 5 s shows on the pushed driver's own screen after (ms) | ... on the pusher's screen after (ms) | car turned by 10 s (°) | own car, frame Δv excess: pusher, pushed | the other car on that screen: pusher, pushed |
|---|---|---|---|---|---|---|---|---|
| 20 ms | touching | 0 | 22.10 | 100 | 150 | 112 | 0.01, 0.00 | 0.14, 0.33 |
| 60 ms | touching | 0 | 22.10 | 100 | 183 | 112 | 0.03, 0.00 | 0.20, 0.40 |
| 120 ms | touching | 0 | 22.10 | 100 | 250 | 112 | 0.04, 0.01 | 0.36, 0.27 |
| 250 ms | touching | 0 | 22.10 | 100 | 433 | 112 | 0.12, 0.22 | 0.99, 0.28 |
| 20 ms | 8 blocks back | 0 | 18.42 | 83 | 117 | 113 | 0.00, 0.00 | 0.08, 0.27 |
| 60 ms | 8 blocks back | 0 | 18.42 | 83 | 167 | 113 | 0.02, 0.00 | 0.17, 0.37 |
| 120 ms | 8 blocks back | 0 | 18.49 | 83 | 200 | 113 | 0.03, 0.00 | 0.22, 0.54 |
| 250 ms | 8 blocks back | 0 | 18.42 | 83 | 383 | 113 | 0.09, 0.00 | 0.83, 0.81 |

### The other driver changes pedal and wheel in the middle of it (first car 100 % from 2 s to 10 s; the other: 60 %, lifts at 5 s, floors it at 6.5 s, half right wheel from 8 s, both lift at 10 s)

| ping: one / the other | corrections | joint states as predicted / replayed: one, other | own car on its driver's screen, frame Δv excess (m/s): one, other | the other car on that screen: one, other | the other's wheel at 8 s shows on its own screen after (ms) | ... on the first driver's screen after (ms) |
|---|---|---|---|---|---|---|
| 20 / 20 ms | 0 | 192 / 6, 195 / 3 | 0.02, 0.00 | 0.03, 0.00 | 133 | 150 |
| 60 / 60 ms | 0 | 190 / 6, 193 / 3 | 0.11, 0.00 | 0.11, 0.12 | 133 | 150 |
| 120 / 120 ms | 0 | 186 / 6, 189 / 3 | 0.13, 0.08 | 0.13, 0.05 | 133 | 233 |
| 250 / 250 ms | 0 | 161 / 6, 164 / 3 | 0.41, 0.59 | 0.40, 0.59 | 133 | 400 |
| 20 / 250 ms | 0 | 134 / 6, 137 / 3 | 0.15, 0.41 | 0.20, 0.44 | 133 | 217 |

### Getting into it and out of it, with a rider in the first car (the rider is a watcher at ping 60; the two drivers' pings as given)

| what | ping: one / the other | joints begun / ended | corrections | reports taken after the end | rider sees its car: frame Δv excess (m/s) | own car on its driver's screen: one, other | the other car's picture after the end: one, other | deepest overlap in the joint simulation | the pinned car past the wall face (blocks) |
|---|---|---|---|---|---|---|---|---|---|
| lean, then the first car backs away at 5 s | 20 / 20 ms | 1 / 1 | 0 | 242 | 0.01 | 0.00, 0.04 | 0.02, 0.10 | 0.011 | - |
| lean, then the first car backs away at 5 s | 60 / 60 ms | 1 / 1 | 0 | 238 | 0.02 | 0.01, 0.10 | 0.02, 0.12 | 0.011 | - |
| lean, then the first car backs away at 5 s | 120 / 120 ms | 1 / 1 | 0 | 236 | 0.03 | 0.09, 0.32 | 0.02, 0.10 | 0.011 | - |
| lean, then the first car backs away at 5 s | 250 / 250 ms | 1 / 1 | 0 | 225 | 0.02 | 0.40, 0.68 | 0.01, 0.05 | 0.011 | - |
| lean, then the first car backs away at 5 s | 20 / 250 ms | 1 / 1 | 0 | 231 | 0.05 | 0.13, 0.37 | 0.02, 0.06 | 0.011 | - |
| the second car pinned against a wall, both brake at 8 s, its driver gets out at 9 s | 20 / 20 ms | 1 / 1 | 0 | 80 | 0.05 | 0.00, 0.01 | 0.00, 0.00 | 0.014 | 0.007 |
| the second car pinned against a wall, both brake at 8 s, its driver gets out at 9 s | 60 / 60 ms | 1 / 1 | 0 | 79 | 0.15 | 0.01, 0.05 | 0.00, 0.00 | 0.014 | 0.007 |
| the second car pinned against a wall, both brake at 8 s, its driver gets out at 9 s | 120 / 120 ms | 1 / 1 | 0 | 78 | 0.08 | 0.09, 0.08 | 0.00, 0.00 | 0.014 | 0.007 |
| the second car pinned against a wall, both brake at 8 s, its driver gets out at 9 s | 250 / 250 ms | 1 / 1 | 0 | 76 | 0.21 | 0.40, 0.51 | 0.00, 0.00 | 0.013 | 0.007 |
| the second car pinned against a wall, both brake at 8 s, its driver gets out at 9 s | 20 / 250 ms | 1 / 1 | 0 | 80 | 0.09 | 0.13, 0.37 | 0.00, 0.00 | 0.014 | 0.007 |
| the same, nobody brakes: its driver gets out of a creeping car at 9 s | 20 / 20 ms | 1 / 1 | 0 | 16 | 0.05 | 0.01, 0.01 | 0.00, 0.00 | 0.014 | 0.001 |
| the same, nobody brakes: its driver gets out of a creeping car at 9 s | 60 / 60 ms | 1 / 1 | 0 | 16 | 0.05 | 0.04, 0.06 | 0.00, 0.00 | 0.014 | 0.001 |
| the same, nobody brakes: its driver gets out of a creeping car at 9 s | 120 / 120 ms | 1 / 1 | 0 | 16 | 0.05 | 0.10, 0.08 | 0.00, 0.00 | 0.014 | 0.001 |
| the same, nobody brakes: its driver gets out of a creeping car at 9 s | 250 / 250 ms | 1 / 1 | 0 | 15 | 0.05 | 0.40, 0.51 | 0.00, 0.00 | 0.013 | 0.001 |
| the same, nobody brakes: its driver gets out of a creeping car at 9 s | 20 / 250 ms | 1 / 1 | 0 | 16 | 0.09 | 0.15, 0.37 | 0.00, 0.00 | 0.014 | 0.001 |

### Stalled and modified clients in a lean (ping 60 both, both on 100 % from 2 s to 10 s nose to nose; the second driver's client misbehaves from 4 s)

| the second client | the pair's midpoint at 10 s, towards the second car (blocks) | steps run on a late driver's last input | longest the first car stood without news on the server (ms) | corrections: first / second | messages dropped | joints begun / ended | deepest the two were into each other on the server, any time (blocks; the 700 ms row: while joined) |
|---|---|---|---|---|---|---|---|
| honest | -0.01 | 0 | 250 | 0 / 0 | 3 | 1 / 0 | 0.01 |
| says nothing more (pedal still down on its screen) | 60.72 | 1195 | 500 | 0 / 0 | 3 | 1 / 0 | 0.01 |
| holds its messages back and sends them every 350 ms | -0.01 | 0 | 500 | 0 / 0 | 3 | 1 / 0 | 0.01 |
| ... every 700 ms (past the wait) | 46.80 | 1165 | 500 | 0 / 0 | 3 | 1 / 0 | 0.01 |
| claims states: its car 30 blocks on, every 100 ms | -0.01 | 0 | 250 | 0 / 0 | 64 | 1 / 0 | 0.01 |
| car clock ×1.5 | 0.46 | 405 | 250 | 0 / 8 | 170 | 1 / 0 | 0.04 |
| engine ×2.5 in its own copy of the physics | -0.01 | 0 | 250 | 0 / 0 | 3 | 1 / 0 | 0.01 |
| its browser hangs for 1.5 s at 4 s | 26.09 | 172 | 500 | 0 / 0 | 3 | 1 / 0 | 0.01 |
| its browser hangs for 0.7 s at 4 s | 9.74 | 82 | 500 | 0 / 0 | 3 | 1 / 0 | 0.01 |

### A third driven car rams a leaning pair from behind (cars 1 and 2 nose to nose, both on 100 % from 2 s: a standoff; car 3 starts 30 blocks behind car 1 at 3 s on 100 % and either lifts when it has hit or keeps pushing; all three at the same ping)

| ping | car 3 | car 3 meets car 1 at (s), closing (m/s) | hits the server judged | corrections: 1 / 2 / 3 | the pair stayed one simulation | own car, frame Δv excess from the hit on (m/s): 1 / 2 / 3 | frames with a jolt over 1 m/s on its own screen in the 4 s from the hit: 1 / 3 | car 3's nose past car 1's tail on the server, deepest (blocks) |
|---|---|---|---|---|---|---|---|---|
| 20 ms | lifts | 5.70, 21.6 | 2 | 0 / 0 / 0 | yes | 0.03 / 0.00 / 0.00 | 1 / 2 | 0.02 |
| 60 ms | lifts | 5.75, 21.6 | 2 | 0 / 0 / 0 | yes | 0.02 / 0.01 / 0.00 | 1 / 2 | 0.02 |
| 120 ms | lifts | 5.80, 21.6 | 2 | 0 / 0 / 0 | yes | 0.10 / 0.10 / 0.00 | 1 / 2 | 0.02 |
| 20 ms | keeps pushing | 5.70, 21.6 | 2 | 0 / 0 / 0 | yes | 0.03 / 0.00 / 0.00 | 1 / 2 | 0.02 |
| 60 ms | keeps pushing | 5.75, 21.6 | 2 | 0 / 0 / 0 | yes | 0.00 / 0.00 / 0.00 | 1 / 2 | 0.02 |
| 120 ms | keeps pushing | 5.80, 21.6 | 2 | 0 / 0 / 0 | yes | 0.03 / 0.00 / 0.00 | 1 / 2 | 0.02 |

### Three and four driven cars in one simulation (cars 1 and 2 nose to nose on 100 % from 2 s; car 3 comes from 30 blocks behind car 1 at 3 s, arrives at about 21 m/s and pushes; car 4 pushes from 8 blocks behind car 2 from 6.5 s; at 9 s car 3 brakes and backs away; all lift at 12 s)

| cars | ping: 1 / 2 / 3 / 4 | joint simulations begun / become one / cars that left | car 3 in at (s) | car 4 in at (s) | car 3 out at (s) | corrections (all clients + server) | deepest overlap (blocks) | own car, frame Δv excess (m/s): 1 / 2 / 3 / 4 | worst other car on a screen | cars 1, 2 around car 3 coming in (±0.5 s): own | ... around car 4 coming in | ... around car 3 going | cars 1, 2 restarted by any of it |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 3 | 20 / 20 / 20 | 1 / 0 / 1 | 4.40 | - | 10.80 | 0 | 0.051 | 0.03 / 0.04 / 0.00 | 0.47 | 0.00 | - | 0.00 | no |
| 3 | 60 / 60 / 60 | 1 / 0 / 1 | 4.30 | - | 10.80 | 0 | 0.051 | 0.06 / 0.05 / 0.00 | 0.53 | 0.00 | - | 0.00 | no |
| 3 | 120 / 120 / 120 | 1 / 0 / 1 | 4.10 | - | 10.85 | 0 | 0.051 | 0.13 / 0.20 / 0.00 | 0.72 | 0.00 | - | 0.00 | no |
| 3 | 250 / 250 / 250 | 1 / 0 / 1 | 3.55 | - | 10.90 | 0 | 0.017 | 0.38 / 0.55 / 0.00 | 2.37 | 0.00 | - | 0.00 | no |
| 3 | 20 / 60 / 120 | 1 / 0 / 1 | 4.15 | - | 10.85 | 0 | 0.051 | 0.03 / 0.08 / 0.00 | 0.56 | 0.00 | - | 0.00 | no |
| 3 | 250 / 120 / 60 | 1 / 0 / 1 | 3.50 | - | 10.90 | 0 | 0.050 | 0.40 / 0.24 / 0.00 | 1.12 | 0.00 | - | 0.00 | no |
| 4 | 20 / 20 / 20 / 20 | 1 / 0 / 2 | 4.40 | 2.30 | 10.90 | 0 | 0.051 | 0.04 / 0.11 / 0.00 / 0.03 | 0.50 | 0.00 | 0.00 | 0.00 | no |
| 4 | 60 / 60 / 60 / 60 | 1 / 0 / 1 | 4.25 | 2.20 | 10.95 | 0 | 0.031 | 0.11 / 0.11 / 0.00 / 0.06 | 0.54 | 0.00 | 0.00 | 0.00 | no |
| 4 | 120 / 120 / 120 / 120 | 1 / 0 / 1 | 4.05 | 2.65 | 10.95 | 0 | 0.050 | 0.27 / 0.13 / 0.04 / 0.20 | 0.71 | 0.00 | 0.21 | 0.00 | no |
| 4 | 250 / 250 / 250 / 250 | 1 / 0 / 1 | 3.55 | 2.30 | 11.00 | 0 | 0.036 | 0.70 / 0.45 / 0.12 / 0.43 | 1.58 | 0.00 | 0.45 | 0.00 | no |
| 4 | 20 / 60 / 120 / 250 | 1 / 0 / 1 | 4.00 | 2.35 | 11.05 | 0 | 0.041 | 0.20 / 0.23 / 0.07 / 0.28 | 0.97 | 0.00 | 0.00 | 0.00 | no |
| 4 | 250 / 120 / 60 / 20 | 1 / 0 / 1 | 3.50 | 2.75 | 10.95 | 0 | 0.027 | 0.46 / 0.17 / 0.00 / 0.03 | 0.86 | 0.00 | 0.38 | 0.00 | no |

### Two pairs meet (car 1 pushes car 2 along +z: 100 % behind 30 %; cars 3 and 4 the same towards them from 50 blocks; pedals from 2 s to 9 s)

| ping (all) | joint simulations begun / become one / cars that left | four in one simulation at (s) | the pairs met at about (s) | corrections | hits judged | deepest overlap | own car: 1 / 2 / 3 / 4 | worst other car on a screen |
|---|---|---|---|---|---|---|---|---|
| 20 ms | 2 / 1 / 0 | 3.95 | 5.05 | 0 | 3 | 0.050 | 0.01 / 0.00 / 0.00 / 0.01 | 0.44 |
| 60 ms | 2 / 1 / 0 | 3.85 | 5.05 | 0 | 3 | 0.109 | 0.02 / 0.00 / 0.00 / 0.02 | 0.48 |
| 120 ms | 2 / 1 / 0 | 3.75 | 5.10 | 0 | 3 | 0.111 | 0.04 / 0.09 / 0.10 / 0.12 | 0.62 |
| 250 ms | 2 / 1 / 0 | 3.40 | 5.20 | 0 | 3 | 0.106 | 0.22 / 0.32 / 0.37 / 0.17 | 0.82 |

### A pile of four at ping 60 where one driver is idle or late (as above; car 4's driver misbehaves)

| car 4's driver | four in one simulation at (s) | cars 1-3 midpoint at 8.9 s, against the honest run (blocks) | steps run on a late driver's last input | longest cars 1, 2, 3 stood without news on the server, 6 s to 9 s (ms) | corrections to cars 1-3 | own car, cars 1 / 2 / 3 (m/s) | joint simulations begun / cars that left |
|---|---|---|---|---|---|---|---|
| honest | 4.25 | +0.00 | 0 | 50 | 0 | 0.11 / 0.11 / 0.00 | 1 / 1 |
| presses nothing at all (sits in a car that stands there) | 4.30 | +3.49 | 0 | 50 | 0 | 0.10 / 0.10 / 0.00 | 1 / 2 |
| holds its messages back and sends them every 700 ms, from 7.5 s | 4.25 | +1.36 | 841 | 300 | 0 | 0.61 / 0.61 / 0.41 | 1 / 1 |
| says nothing more from 7.5 s (pedal down on its screen) | 4.25 | +1.52 | 895 | 300 | 0 | 0.34 / 0.43 / 0.41 | 1 / 1 |
| its browser hangs for 1.5 s at 7.5 s | 4.25 | +1.52 | 173 | 300 | 0 | 0.34 / 0.43 / 0.41 | 1 / 1 |

### A modified client in a group of three (cars 1 and 2 nose to nose on 100 %, car 3 pushes behind car 1 from 3 s to 10 s; ping 60; car 3's client is modified from 5 s)

| car 3's client | cars 1-3 midpoint at 10 s (blocks) | against honest | fastest the server's car 3 went (m/s) | corrections: 1 / 2 / 3 | messages dropped | car 3 still in the simulation at 9 s |
|---|---|---|---|---|---|---|
| honest | 63.03 | +0.00 | 24.5 | 0 / 0 / 0 | 2 | yes |
| claims states: its car 30 blocks on, every 100 ms | 62.72 | -0.31 | 30.6 | 0 / 0 / 0 | 53 | yes |
| car clock ×1.5 | 30.22 | -32.81 | 53.0 | 0 / 0 / 1 | 216 | yes |
| engine ×2.5 in its own copy of the physics | 62.72 | -0.31 | 30.6 | 0 / 0 / 0 | 2 | yes |

### What a group of four costs the server (ping 60, the pile of four; the server's whole car work, messages and ticks, per 50 ms tick)

| what | server time per tick (µs) | physics steps per tick |
|---|---|---|
| four cars driven apart from each other | 197 | 24 |
| four cars in one simulation | 341 | 24 |

**Corrected 2026-12-26.** The table is from before the joint contact solve (e458c18e, 2026-12-23): 8 rounds of every pair,
each finding its contacts again, took the pile from 227 to 1218 µs on this PC, which the "+1.6 %" noted then (cars on
their own) did not show. The homelab's 7.1 ms was therefore real work, about 1.6 times inflated by the JaCoCo agent
gradle runs the tests with; no JIT warm-up, GC or load needed to explain it. Now, same PC, without the agent:

| | pile of four, steady (µs per tick) |
|---|---|
| as it was | 1240 |
| contact geometry, separating axes and normal masses once per pose instead of once per round (`CarPair`) | 551 |
| the push-out's terrain check asks only for blocks around the body boxes (`CarSim.terrainDepth`) | 508 |

Every bit the same (`PileBitsTest`). Tried and dropped: no `Collide.overlap` for the test counters (1.5 %); block
shapes kept per state in `CarNet.PaperWorld` (nothing: Paper keeps them itself, 26 ns a question against 31).
Measure without the suite, here or on another machine: `tools/pile-cost.sh`.

### Cells that miss their bar (groups)

- **two pairs, ping 120.0: worst other car on a screen: 0.62, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **pile of four, car 4's driver holds its messages back and sends them every 700 ms, from 7.5 s: own car 1: 0.61, bar 0.50 (MISSED), held to 1.00.** the late driver's inputs arrive after the group has gone on without them: one replay on every screen when they do.
- **pile of four, car 4's driver holds its messages back and sends them every 700 ms, from 7.5 s: own car 2: 0.61, bar 0.50 (MISSED), held to 1.00.** the late driver's inputs arrive after the group has gone on without them: one replay on every screen when they do.
- **3 cars, ping [60.0, 60.0, 60.0]: car 1 on driver 3's screen: 0.50, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **3 cars, ping [60.0, 60.0, 60.0]: car 2 on driver 3's screen: 0.53, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **3 cars, ping [120.0, 120.0, 120.0]: car 3 on driver 1's screen: 0.72, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **3 cars, ping [120.0, 120.0, 120.0]: car 3 on driver 2's screen: 0.72, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **3 cars, ping [250.0, 250.0, 250.0]: car 3 on driver 1's screen: 2.09, bar 1.25 (MISSED), held to 3.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **3 cars, ping [250.0, 250.0, 250.0]: car 3 on driver 2's screen: 2.37, bar 1.25 (MISSED), held to 3.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **3 cars, ping [20.0, 60.0, 120.0]: car 3 on driver 1's screen: 0.55, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **3 cars, ping [20.0, 60.0, 120.0]: car 3 on driver 2's screen: 0.56, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **3 cars, ping [20.0, 60.0, 120.0]: car 1 on driver 3's screen: 0.52, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **3 cars, ping [250.0, 120.0, 60.0]: car 3 on driver 2's screen: 0.55, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **3 cars, ping [250.0, 120.0, 60.0]: car 2 on driver 3's screen: 0.61, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [20.0, 20.0, 20.0, 20.0]: car 3 on driver 4's screen: 0.50, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [60.0, 60.0, 60.0, 60.0]: car 3 on driver 1's screen: 0.54, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [60.0, 60.0, 60.0, 60.0]: car 3 on driver 2's screen: 0.54, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [60.0, 60.0, 60.0, 60.0]: car 3 on driver 4's screen: 0.54, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [120.0, 120.0, 120.0, 120.0]: car 3 on driver 1's screen: 0.67, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [120.0, 120.0, 120.0, 120.0]: car 3 on driver 2's screen: 0.57, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [120.0, 120.0, 120.0, 120.0]: car 2 on driver 3's screen: 0.51, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [120.0, 120.0, 120.0, 120.0]: car 1 on driver 4's screen: 0.57, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [120.0, 120.0, 120.0, 120.0]: car 2 on driver 4's screen: 0.62, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [120.0, 120.0, 120.0, 120.0]: car 3 on driver 4's screen: 0.71, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [250.0, 250.0, 250.0, 250.0]: car 3 on driver 1's screen: 1.58, bar 1.25 (MISSED), held to 3.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [250.0, 250.0, 250.0, 250.0]: car 3 on driver 2's screen: 1.52, bar 1.25 (MISSED), held to 3.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [250.0, 250.0, 250.0, 250.0]: car 3 on driver 4's screen: 1.46, bar 1.25 (MISSED), held to 3.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [20.0, 60.0, 120.0, 250.0]: car 3 on driver 1's screen: 0.60, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [20.0, 60.0, 120.0, 250.0]: car 3 on driver 2's screen: 0.60, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [20.0, 60.0, 120.0, 250.0]: car 2 on driver 3's screen: 0.51, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.
- **4 cars, ping [250.0, 120.0, 60.0, 20.0]: car 3 on driver 2's screen: 0.55, bar 0.50 (MISSED), held to 1.25.** another driver's pedal is known here a ping after it moved (car 3 braking from full throttle at 9 s, car 4's pedal at 6.5 s), and a car that comes in is eased from its late picture to the present over 0.5 to 0.75 s: the car is drawn through both without a jump, but faster or slower than it truly went for those frames.

### One driver gets out of a group that creeps into each other (car 2 faces car 1, a wall behind it; cars 3 and 4 behind car 1; pedals 2 s to 8 s, then nothing; out at 9 s; a rider at ping 60 in a car that stays)

| cars | ping | who gets out | joints begun / ended / handed over | corrections | rider sees its car: frame Δv excess (m/s) | own car on the screens of those who stay (worst) | the cars that stay, on the server from 8.95 s to 9.4 s: moved on (blocks, worst) | there and back (blocks, worst) | there and back in the half second before (blocks, worst) | the emptied car is |
|---|---|---|---|---|---|---|---|---|---|---|
| 3 | 60/60/60 | car 1 | 1 / 0 / 0 | 0 | 0.02 | 0.01 | 0.001 | 0.0004 | 0.0000 | joint |
| 3 | 60/60/60 | car 2 | 1 / 0 / 0 | 0 | 0.02 | 0.00 | 0.000 | 0.0009 | 0.0000 | joint |
| 3 | 60/60/60 | car 3 | 1 / 0 / 0 | 0 | 0.02 | 0.01 | 0.004 | 0.0000 | 0.0000 | joint |
| 3 | 20/250/20 | car 1 | 1 / 0 / 0 | 0 | 0.06 | 0.03 | 0.001 | 0.0005 | 0.0000 | joint |
| 3 | 20/250/20 | car 2 | 1 / 0 / 0 | 0 | 0.03 | 0.00 | 0.001 | 0.0012 | 0.0000 | joint |
| 3 | 20/250/20 | car 3 | 1 / 0 / 0 | 0 | 0.03 | 0.02 | 0.004 | 0.0000 | 0.0000 | joint |
| 3 | 250/20/250 | car 1 | 1 / 0 / 0 | 0 | 0.02 | 0.04 | 0.001 | 0.0003 | 0.0000 | joint |
| 3 | 250/20/250 | car 2 | 1 / 0 / 0 | 0 | 0.02 | 0.02 | 0.000 | 0.0009 | 0.0000 | joint |
| 3 | 250/20/250 | car 3 | 1 / 0 / 0 | 0 | 0.02 | 0.03 | 0.004 | 0.0000 | 0.0000 | joint |
| 4 | 60/60/60/60 | car 1 | 1 / 0 / 0 | 0 | 0.10 | 0.01 | 0.006 | 0.0003 | 0.0006 | joint |
| 4 | 60/60/60/60 | car 2 | 1 / 0 / 0 | 0 | 0.07 | 0.00 | 0.003 | 0.0005 | 0.0009 | joint |
| 4 | 60/60/60/60 | car 3 | 1 / 0 / 0 | 0 | 0.07 | 0.02 | 0.005 | 0.0009 | 0.0009 | joint |
| 4 | 20/250/20/250 | car 1 | 1 / 0 / 0 | 0 | 0.28 | 0.05 | 0.005 | 0.0006 | 0.0013 | joint |
| 4 | 20/250/20/250 | car 2 | 1 / 0 / 0 | 0 | 0.24 | 0.02 | 0.001 | 0.0023 | 0.0006 | joint |
| 4 | 20/250/20/250 | car 3 | 1 / 0 / 0 | 0 | 0.24 | 0.05 | 0.003 | 0.0017 | 0.0013 | joint |
| 4 | 250/20/250/20 | car 1 | 2 / 0 / 0 | 0 | 0.15 | 0.05 | 0.006 | 0.0004 | 0.0005 | joint |
| 4 | 250/20/250/20 | car 2 | 2 / 0 / 0 | 0 | 0.13 | 0.03 | 0.003 | 0.0006 | 0.0004 | joint |
| 4 | 250/20/250/20 | car 3 | 2 / 0 / 0 | 0 | 0.13 | 0.05 | 0.005 | 0.0006 | 0.0005 | joint |

### A 300 ms stall of one driver's link exactly when it matters (two cars 16 blocks apart nose to nose, 100 % against 60 % from 2 s, they meet at about 17 m/s; at 6 s the first brakes and backs away and the other lifts)

| ping (both) | the stall | on | at (s) | corrections: one / other / server | joints begun / ended | deepest overlap (blocks) | own car, frame Δv excess (m/s): one, other | the other car on that screen: one, other |
|---|---|---|---|---|---|---|---|---|
| 20 ms | none | - | - | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.04 | 0.14, 0.20 |
| 20 ms | when the joint simulation starts | the first driver | 2.35 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.04 | 0.53, 0.72 |
| 20 ms | when the joint simulation starts | the second driver | 2.35 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.04 | 0.62, 0.63 |
| 20 ms | at the impact | the first driver | 3.45 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.04 | 0.14, 0.20 |
| 20 ms | at the impact | the second driver | 3.45 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.04 | 0.14, 0.20 |
| 20 ms | when it ends (the hand-back) | the first driver | 8.00 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.04 | 0.14, 0.20 |
| 20 ms | when it ends (the hand-back) | the second driver | 8.00 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.04 | 0.14, 0.20 |
| 60 ms | none | - | - | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.06 | 0.27, 0.37 |
| 60 ms | when the joint simulation starts | the first driver | 2.30 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.09 | 0.58, 0.82 |
| 60 ms | when the joint simulation starts | the second driver | 2.30 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.09 | 0.64, 0.68 |
| 60 ms | at the impact | the first driver | 3.45 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.09 | 0.27, 0.37 |
| 60 ms | at the impact | the second driver | 3.45 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.09 | 0.27, 0.37 |
| 60 ms | when it ends (the hand-back) | the first driver | 8.05 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.06 | 0.27, 0.37 |
| 60 ms | when it ends (the hand-back) | the second driver | 8.05 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.06 | 0.27, 0.37 |
| 120 ms | none | - | - | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.34 | 0.42, 0.60 |
| 120 ms | when the joint simulation starts | the first driver | 2.20 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.34 | 0.70, 0.80 |
| 120 ms | when the joint simulation starts | the second driver | 2.20 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.30 | 1.00, 0.72 |
| 120 ms | at the impact | the first driver | 3.50 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.30 | 0.42, 0.60 |
| 120 ms | at the impact | the second driver | 3.50 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.34 | 0.42, 0.60 |
| 120 ms | when it ends (the hand-back) | the first driver | 8.05 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.34 | 0.42, 0.60 |
| 120 ms | when it ends (the hand-back) | the second driver | 8.05 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.34 | 0.42, 0.60 |
| 250 ms | none | - | - | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.54 | 0.82, 0.89 |
| 250 ms | when the joint simulation starts | the first driver | 2.20 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.82 | 0.83, 1.20 |
| 250 ms | when the joint simulation starts | the second driver | 2.20 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.82 | 0.79, 1.20 |
| 250 ms | at the impact | the first driver | 3.60 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.65 | 0.82, 0.98 |
| 250 ms | at the impact | the second driver | 3.60 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.82 | 0.82, 1.19 |
| 250 ms | when it ends (the hand-back) | the first driver | 8.10 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.54 | 0.82, 0.88 |
| 250 ms | when it ends (the hand-back) | the second driver | 8.10 | 0 / 0 / 0 | 1 / 1 | 0.011 | 0.00, 0.54 | 0.82, 0.89 |

### A 300 ms stall of one driver's link exactly when a third car comes into the simulation (the pile of three: cars 1 and 2 nose to nose on 100 %, car 3 arrives from 30 blocks at about 21 m/s)

| ping (all) | the stall is on | at (s) | corrections | car 3 in at (s) | deepest overlap | own car: 1 / 2 / 3 | worst other car on a screen | cars 1, 2 restarted |
|---|---|---|---|---|---|---|---|---|
| 20 ms | nobody | - | 0 | 4.40 | 0.051 | 0.03 / 0.04 / 0.00 | 0.47 | no |
| 20 ms | driver 1 (in the pair) | 4.35 | 0 | 4.40 | 0.051 | 0.03 / 0.04 / 0.00 | 0.67 | no |
| 20 ms | driver 3 (coming in) | 4.35 | 0 | 4.40 | 0.051 | 0.03 / 0.04 / 0.00 | 0.68 | no |
| 60 ms | nobody | - | 0 | 4.30 | 0.051 | 0.06 / 0.05 / 0.00 | 0.53 | no |
| 60 ms | driver 1 (in the pair) | 4.25 | 0 | 4.30 | 0.051 | 0.04 / 0.05 / 0.00 | 0.65 | no |
| 60 ms | driver 3 (coming in) | 4.25 | 0 | 4.30 | 0.051 | 0.06 / 0.08 / 0.00 | 0.72 | no |
| 120 ms | nobody | - | 0 | 4.10 | 0.051 | 0.13 / 0.20 / 0.00 | 0.72 | no |
| 120 ms | driver 1 (in the pair) | 4.05 | 0 | 4.10 | 0.051 | 0.18 / 0.20 / 0.00 | 1.12 | no |
| 120 ms | driver 3 (coming in) | 4.05 | 0 | 4.10 | 0.051 | 0.13 / 0.23 / 0.00 | 0.87 | no |
| 250 ms | nobody | - | 0 | 3.55 | 0.017 | 0.38 / 0.55 / 0.00 | 2.37 | no |
| 250 ms | driver 1 (in the pair) | 3.50 | 0 | 3.55 | 0.017 | 0.38 / 0.45 / 0.00 | 2.37 | no |
| 250 ms | driver 3 (coming in) | 3.50 | 0 | 3.55 | 0.017 | 0.38 / 0.55 / 0.00 | 2.37 | no |

### Floored the moment the car is placed (the cars appear at 0 s and get their drivers at 0.3 s; the pedals are down from 0.5 s, while the cars still settle on their springs and before the server knows the drivers' clocks)

| ping: one / the other | start | corrections: one / other / server | hits judged | joint began at (s) | deepest overlap | own car, frame Δv excess (m/s): one, other | the other car on that screen: one, other |
|---|---|---|---|---|---|---|---|
| 20 / 20 ms | nose to nose, touching, 100 % against 60 % | 0 / 0 / 0 | 2 | 1.00 | 0.011 | 0.09, 0.06 | 0.13, 0.10 |
| 60 / 60 ms | nose to nose, touching, 100 % against 60 % | 0 / 0 / 0 | 2 | 1.00 | 0.011 | 0.15, 0.06 | 0.41, 0.31 |
| 120 / 120 ms | nose to nose, touching, 100 % against 60 % | 0 / 0 / 0 | 2 | 1.25 | 0.011 | 0.44, 0.25 | 0.25, 0.21 |
| 250 / 250 ms | nose to nose, touching, 100 % against 60 % | 0 / 0 / 0 | 2 | 1.30 | 0.011 | 0.27, 0.69 | 0.29, 0.52 |
| 20 / 250 ms | nose to nose, touching, 100 % against 60 % | 0 / 0 / 0 | 2 | 1.25 | 0.012 | 0.32, 0.66 | 0.30, 0.24 |
| 20 / 20 ms | nose to nose, 16 blocks apart, 100 % against 60 % | 0 / 0 / 0 | 1 | 1.00 | 0.011 | 0.02, 0.03 | 0.17, 0.25 |
| 60 / 60 ms | nose to nose, 16 blocks apart, 100 % against 60 % | 0 / 0 / 0 | 1 | 1.00 | 0.011 | 0.06, 0.06 | 0.30, 0.45 |
| 120 / 120 ms | nose to nose, 16 blocks apart, 100 % against 60 % | 0 / 0 / 0 | 1 | 1.10 | 0.011 | 0.07, 0.20 | 0.64, 0.68 |
| 250 / 250 ms | nose to nose, 16 blocks apart, 100 % against 60 % | 0 / 0 / 0 | 1 | 1.35 | 0.011 | 0.32, 0.59 | 0.66, 0.80 |
| 20 / 250 ms | nose to nose, 16 blocks apart, 100 % against 60 % | 0 / 0 / 0 | 1 | 1.25 | 0.011 | 0.08, 0.20 | 0.66, 0.68 |
| 20 / 20 ms | one car alone would be the grid: here 40 blocks apart, side by side (never meet) | 0 / 0 / 0 | 0 | - | 0.000 | 0.00, 0.00 | 0.01, 0.01 |
| 60 / 60 ms | one car alone would be the grid: here 40 blocks apart, side by side (never meet) | 0 / 0 / 0 | 0 | - | 0.000 | 0.00, 0.00 | 0.01, 0.02 |
| 120 / 120 ms | one car alone would be the grid: here 40 blocks apart, side by side (never meet) | 0 / 0 / 0 | 0 | - | 0.000 | 0.00, 0.00 | 0.01, 0.01 |
| 250 / 250 ms | one car alone would be the grid: here 40 blocks apart, side by side (never meet) | 0 / 0 / 0 | 0 | - | 0.000 | 0.00, 0.00 | 0.04, 0.03 |
| 20 / 250 ms | one car alone would be the grid: here 40 blocks apart, side by side (never meet) | 0 / 0 / 0 | 0 | - | 0.000 | 0.00, 0.00 | 0.03, 0.02 |

### A driver's line silent for seconds, both ways (ping 60; what the line held comes back in order, 40 ms apart)

| silent from (s), at (m/s) | for (s) | pedal | picture from the server's car during it, after the first second (blocks) | just before the line is back | from then on, worst: at the server's step (position against position) | a second after the last held message is answered | corrections that move the picture (the biggest, blocks) | sendings that change nothing | steps run as the server runs them |
|---|---|---|---|---|---|---|---|---|---|
| 3, 16.7 | 0.3 | held | 0.00 | 1.56 | 0.00 (2.22) | 0.000 (2.22) | 0 (0.000 block) | 0 | 0 |
| 3, 16.7 | 1.0 | held | 0.00 | 1.64 | 0.00 (14.90) | 0.000 (2.22) | 0 (0.000 block) | 0 | 66 |
| 3, 16.7 | 2.0 | held | 1.64 | 1.55 | 0.00 (33.97) | 0.000 (2.22) | 0 (0.000 block) | 0 | 186 |
| 3, 16.7 | 3.2 | held | 2.28 | 0.97 | 0.34 (1.80) | 0.000 (1.80) | 1 (0.278 block) | 2 | 426 |
| 3, 16.7 | 5.0 | held | 2.28 | 0.28 | 0.28 (1.49) | 0.000 (1.49) | 1 (0.282 block) | 5 | 701 |
| 3, 16.7 | 10.0 | held | 2.28 | 0.28 | 0.28 (1.00) | 0.000 (1.00) | 1 (0.282 block) | 5 | 1397 |
| 3, 16.7 | 2.0 | lifted | 1.64 | 1.55 | 0.00 (33.97) | 0.000 (1.43) | 0 (0.000 block) | 0 | 186 |
| 3, 16.7 | 3.2 | lifted | 2.28 | 0.97 | 0.34 (0.88) | 0.000 (0.00) | 1 (0.278 block) | 2 | 426 |
| 3, 16.7 | 5.0 | lifted | 2.28 | 0.28 | 0.28 (0.28) | 0.000 (0.00) | 1 (0.282 block) | 5 | 701 |
| 3, 16.7 | 10.0 | lifted | 2.28 | 0.28 | 0.28 (0.28) | 0.000 (0.00) | 1 (0.282 block) | 5 | 1397 |
| 9, 26.7 | 0.3 | held | 0.00 | 0.89 | 0.00 (1.56) | 0.000 (1.56) | 0 (0.000 block) | 0 | 0 |
| 9, 26.7 | 1.0 | held | 0.00 | 0.87 | 0.00 (1.56) | 0.000 (1.56) | 0 (0.000 block) | 0 | 68 |
| 9, 26.7 | 2.0 | held | 0.87 | 0.83 | 0.01 (1.56) | 0.000 (1.56) | 0 (0.000 block) | 0 | 188 |
| 9, 26.7 | 3.2 | held | 2.02 | 1.34 | 0.81 (1.33) | 0.000 (1.33) | 1 (0.476 block) | 2 | 426 |
| 9, 26.7 | 5.0 | held | 2.02 | 0.56 | 0.56 (1.23) | 0.000 (1.23) | 1 (0.563 block) | 5 | 700 |
| 9, 26.7 | 10.0 | held | 2.02 | 0.56 | 0.56 (0.98) | 0.000 (0.98) | 1 (0.563 block) | 5 | 1396 |

### The rate hold on the driver's screen (ping 60, flat out; the driver's sendings held 6 to 8 s and 9.5 to 11.5 s, the server's word arrives)

| the hold begins (s) | corrections before it (the first stall) | during its 5 s | the biggest shift on the screen (blocks) | the shifts together | after it | the last correction, after the hold began (s) | slowest drawn speed from the hold on (m/s) | at at 0.9 of its top speed again, after the hold began (s) |
|---|---|---|---|---|---|---|---|---|
| 11.55 | 1 | 6 | 12.01 | 13.44 | 0 | 2.53 | -0.04 | 8.42 |

Each correction, seconds after the hold began and the shift it left: 0.03 s: 12.01 0.53 s: 0.22 1.03 s: 0.13 1.53 s: 0.24 2.03 s: 0.36 2.53 s: 0.48

### A stall under the takeover, pedal held (ping 60 driver and watcher)

| held | for (s) | corrections: driver / server (rate) | the biggest (blocks) | the server's car when the reports arrive: moved by (blocks) | on a watcher's screen: furthest in one frame beyond the frame before (blocks), over the second after | a second later: picture from the server's car at its step |
|---|---|---|---|---|---|---|
| both ways | 1.0 | 0 / 0 (0) | 0.00 | 0.38 | 0.00 | 0.000 |
| both ways | 1.6 | 0 / 0 (0) | 0.00 | 0.37 | 0.00 | 0.000 |
| both ways | 2.0 | 0 / 0 (0) | 0.00 | 0.37 | 0.00 | 0.000 |
| both ways | 2.4 | 0 / 0 (0) | 0.00 | 0.36 | 0.00 | 0.000 |
| the driver's sendings only | 1.0 | 0 / 0 (0) | 0.00 | 0.53 | 0.00 | 0.000 |
| the driver's sendings only | 1.6 | 0 / 0 (0) | 0.00 | 1.02 | 0.01 | 0.000 |
| the driver's sendings only | 2.0 | 1 / 1 (1) | 11.12 | -8.71 | 1.01 | 0.000 |
| the driver's sendings only | 2.6 | 1 / 1 (0) | 2.23 | 1.88 | 0.01 | 0.000 |

### Worst of 10 draws (every column of every table above: the worst row on draw 0, and the worst over draws 0 to 9)

| table | column | draw 0, worst row | worst of 10 draws | on draw |
|---|---|---|---|---|
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | watcher lag ms | 460 | 468 | 1 |
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | off the true line p95 / max (blocks) → 1: off the true line p95 | 0.096 | 0.185 | 6 |
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | off the true line p95 / max (blocks) → 2: max (blocks) | 0.451 | 1.28 | 6 |
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | at fixed lag: pos p95 / max (blocks) → 1: at fixed lag: pos p95 | 2.25 | 2.96 | 6 |
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | at fixed lag: pos p95 / max (blocks) → 2: max (blocks) | 2.85 | 3.69 | 7 |
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | heading p95 / max (°) → 1: heading p95 | 6.65 | 6.73 | 6 |
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | heading p95 / max (°) → 2: max (°) | 34.9 | 34.9 | 0 |
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | jerk: drawn ÷ true, hits left out | 9.28 | 14.6 | 1 |
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | frame Δv: drawn / true / excess (m/s) → 1: frame Δv: drawn | 17.6 | 23.1 | 7 |
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | frame Δv: drawn / true / excess (m/s) → 2: true | 17.9 | 17.9 | 3 |
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | frame Δv: drawn / true / excess (m/s) → 3: excess (m/s) | 12.4 | 22.8 | 7 |
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | backtrack (blocks) | 0.019 | 0.124 | 7 |
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | frames guessed > 50 ms ahead | 21.9 | 25.8 | 4 |
| Honest drive (25 s: launch, slalom, full stop, handbrake t… | drawn past the wall (blocks) | 0.131 | 0.131 | 0 |
| A modified client (the server's car is what everyone else… | honest reach in 8 s (blocks) | 168 | 168 | 0 |
| A modified client (the server's car is what everyone else… | server's car with the cheat | 1.56e+03 | 1.56e+03 | 0 |
| A modified client (the server's car is what everyone else… | fastest the server's car went (m/s) | 26.7 | 26.7 | 0 |
| A modified client (the server's car is what everyone else… | corrections sent | 844 | 848 | 8 |
| A modified client that never takes the server's new values… | further than an honest driver per governor ramp (blocks) | 142 | 162 | 6 |
| A modified client that never takes the server's new values… | further with an emptied tank (blocks) | 28.6 | 259 | 5 |
| A modified client that never takes the server's new values… | corrections: ramps / tank → 1: corrections: ramps | 4 | 4 | 0 |
| A modified client that never takes the server's new values… | corrections: ramps / tank → 2: tank | 2 | 2 | 0 |
| Crash: a driven car rear-ends a parked one at ~19 m/s (one… | hits the server saw | 1 | 1 | 0 |
| Crash: a driven car rear-ends a parked one at ~19 m/s (one… | hitter 0.25 s after / before (m/s) → 1: hitter 0.25 s after | 10.5 | 10.6 | 9 |
| Crash: a driven car rear-ends a parked one at ~19 m/s (one… | hitter 0.25 s after / before (m/s) → 2: before (m/s) | 22.4 | 22.4 | 0 |
| Crash: a driven car rear-ends a parked one at ~19 m/s (one… | parked car, fastest after (m/s) | 11.5 | 11.5 | 0 |
| Crash: a driven car rear-ends a parked one at ~19 m/s (one… | overlap left (blocks) | 0.01 | 0.01 | 0 |
| A modified client that takes bad news late, over a minute… | ahead after the minute (blocks) | 166 | 305 | 7 |
| A modified client that takes bad news late, over a minute… | per ramp | 23.6 | 43.5 | 7 |
| A modified client that takes bad news late, over a minute… | corrections | 32 | 33 | 5 |
| Terrain (flat out over a slab, onto a one-block platform a… | highest the car got (blocks above the road) | 1.4 | 1.4 | 0 |
| Terrain (flat out over a slab, onto a one-block platform a… | where it stopped (z) | 119 | 119 | 0 |
| Terrain (flat out over a slab, onto a one-block platform a… | watcher: off the true line p95 / max → 1: watcher: off the true line p95 | 0.001 | 0.001 | 0 |
| Terrain (flat out over a slab, onto a one-block platform a… | watcher: off the true line p95 / max → 2: max | 0.009 | 0.116 | 6 |
| Terrain (flat out over a slab, onto a one-block platform a… | frame Δv excess (m/s) | 0.73 | 1.53 | 2 |
| Terrain (flat out over a slab, onto a one-block platform a… | height error p95 (blocks) | 0.012 | 0.024 | 6 |
| The chunk-ahead governor ramps the top speed (a new S_MODS… | mods sent | 160 | 160 | 0 |
| The chunk-ahead governor ramps the top speed (a new S_MODS… | fastest / slowest while held (m/s) → 1: fastest | 26.7 | 26.7 | 0 |
| The chunk-ahead governor ramps the top speed (a new S_MODS… | fastest / slowest while held (m/s) → 2: slowest while held (m/s) | 18.3 | 18.4 | 6 |
| Crash: a driven car rear-ends another driver's standing ca… | hits the server saw | 1 | 1 | 0 |
| Crash: a driven car rear-ends another driver's standing ca… | hitter 0.25 s after / before (m/s) → 1: hitter 0.25 s after | 10.5 | 10.5 | 0 |
| Crash: a driven car rear-ends another driver's standing ca… | hitter 0.25 s after / before (m/s) → 2: before (m/s) | 22.4 | 22.4 | 0 |
| Crash: a driven car rear-ends another driver's standing ca… | other car, fastest after (m/s) | 11.5 | 11.5 | 0 |
| Crash: a driven car rear-ends another driver's standing ca… | overlap left (blocks) | 0.01 | 0.01 | 0 |
| Handover: the driver gets out at ~25 m/s (the server rolls… | first driver's worst frame Δv (m/s) | 0.91 | 1.32 | 9 |
| Handover: the driver gets out at ~25 m/s (the server rolls… | second driver's | 0.32 | 0.4 | 2 |
| Handover: the driver gets out at ~25 m/s (the server rolls… | a third watcher's | 0.32 | 0.33 | 1 |
| A forced 1-block correction (the server shoves a car sidew… | corrections | 1 | 1 | 0 |
| A forced 1-block correction (the server shoves a car sidew… | driver: offset at start | 0.99 | 0.99 | 0 |
| A forced 1-block correction (the server shoves a car sidew… | worst offset change per frame (60 fps) | 0.089 | 0.089 | 0 |
| A forced 1-block correction (the server shoves a car sidew… | gone after ms | 281 | 283 | 5 |
| A forced 1-block correction (the server shoves a car sidew… | driver's worst frame Δv (m/s) | 1.13 | 1.13 | 0 |
| A forced 1-block correction (the server shoves a car sidew… | watcher's worst frame Δv (m/s) | 1.13 | 1.13 | 0 |
| A wall appears in front of a car at ~27 m/s (the server kn… | wall ahead (blocks) | 40 | 40 | 0 |
| A wall appears in front of a car at ~27 m/s (the server kn… | corrections | 1 | 1 | 0 |
| A wall appears in front of a car at ~27 m/s (the server kn… | biggest (blocks) | 5.77 | 10.1 | 4 |
| A wall appears in front of a car at ~27 m/s (the server kn… | blend gone after ms | 504 | 699 | 4 |
| A wall appears in front of a car at ~27 m/s (the server kn… | the driver's own picture | 5.72 | 10 | 4 |
| Input latency (key press to the first frame that draws its… | worst ms | 33.3 | 33.3 | 0 |
| Input latency (key press to the first frame that draws its… | mean ms | 16.7 | 16.7 | 0 |
| Input latency (key press to the first frame that draws its… | bound: one frame + one 120 Hz step | 41.7 | 41.7 | 0 |
| The launch cars: the honest drive (same 25 s script as the… | wheels | 6 | 6 | 0 |
| The launch cars: the honest drive (same 25 s script as the… | exact state (bytes) | 355 | 355 | 0 |
| The launch cars: the honest drive (same 25 s script as the… | watcher view (bytes) | 56 | 56 | 0 |
| The launch cars: the honest drive (same 25 s script as the… | driver → server (bytes/s) | 7.12e+03 | 7.12e+03 | 0 |
| The launch cars: the honest drive (same 25 s script as the… | server → watcher (bytes/s) | 1.4e+03 | 1.42e+03 | 8 |
| The launch cars: the honest drive (same 25 s script as the… | off the true line p95 / max (blocks) → 1: off the true line p95 | 0.002 | 0.002 | 0 |
| The launch cars: the honest drive (same 25 s script as the… | off the true line p95 / max (blocks) → 2: max (blocks) | 0.023 | 0.128 | 6 |
| The launch cars: the honest drive (same 25 s script as the… | frame Δv excess (m/s) | 0.46 | 0.58 | 2 |
| The launch cars: the honest drive (same 25 s script as the… | guessed frames | 0.9 | 2 | 1 |
| The launch cars against a 45° flight of 8 stairs (pedal he… | highest the car got (blocks) | 8.97 | 8.97 | 0 |
| The launch cars against a 45° flight of 8 stairs (pedal he… | watcher: off the true line p95 / max → 2: max | 0 | 0.005 | 3 |
| The launch cars against a 45° flight of 8 stairs (pedal he… | height error p95 at one fixed lag | 0.09 | 0.156 | 1 |
| The launch cars against a 45° flight of 8 stairs (pedal he… | frame Δv excess (m/s) | 6.04 | 6.7 | 6 |
| Pushing, then backing away; and pushing one empty car into… | hand-overs (given / taken back) → 1: hand-overs (given | 2 | 2 | 0 |
| Pushing, then backing away; and pushing one empty car into… | hand-overs (given / taken back) → 2: taken back) | 2 | 2 | 0 |
| Pushing, then backing away; and pushing one empty car into… | a watcher sees car 2: worst frame Δv | 0.01 | 0.01 | 0 |
| Pushing a car nobody drives, 10 s (an empty, parked sedan;… | hand-overs (given / taken back) → 1: hand-overs (given | 1 | 1 | 0 |
| Pushing a car nobody drives, 10 s (an empty, parked sedan;… | pushed car moved (blocks) | 109 | 109 | 0 |
| Pushing a car nobody drives, 10 s (an empty, parked sedan;… | deepest overlap on the server (blocks) | 0.011 | 0.011 | 0 |
| Pushing a car nobody drives, 10 s (an empty, parked sedan;… | pusher sees the pushed car: worst frame Δv (m/s) | 4.82 | 4.82 | 0 |
| Pushing a car nobody drives, 10 s (an empty, parked sedan;… | a watcher sees the pushed car: worst frame Δv | 5.7 | 5.95 | 4 |
| Pushing a car nobody drives, 10 s (an empty, parked sedan;… | drawn inside the pusher, deepest (blocks) | 0.01 | 0.01 | 0 |
| The other driver changes pedal and wheel in the middle of… | joint states as predicted / replayed: one, other | 195 | 195 | 0 |
| The other driver changes pedal and wheel in the middle of… | own car on its driver's screen, frame Δv excess (m/s): one, other | 0.59 | 0.59 | 0 |
| The other driver changes pedal and wheel in the middle of… | the other car on that screen: one, other | 0.59 | 0.59 | 0 |
| The other driver changes pedal and wheel in the middle of… | the other's wheel at 8 s shows on its own screen after (ms) | 133 | 133 | 0 |
| The other driver changes pedal and wheel in the middle of… | ... on the first driver's screen after (ms) | 400 | 400 | 0 |
| Stalled and modified clients in a lean (ping 60 both, both… | the pair's midpoint at 10 s, towards the second car (blocks) | 60.7 | 61.4 | 3 |
| Stalled and modified clients in a lean (ping 60 both, both… | steps run on a late driver's last input | 1.2e+03 | 1.2e+03 | 0 |
| Stalled and modified clients in a lean (ping 60 both, both… | longest the first car stood without news on the server (ms) | 500 | 500 | 0 |
| Stalled and modified clients in a lean (ping 60 both, both… | corrections: first / second → 2: second | 8 | 8 | 0 |
| Stalled and modified clients in a lean (ping 60 both, both… | messages dropped | 170 | 184 | 2 |
| Stalled and modified clients in a lean (ping 60 both, both… | joints begun / ended → 1: joints begun | 1 | 1 | 0 |
| Stalled and modified clients in a lean (ping 60 both, both… | deepest the two were into each other on the server, any time (blocks; the 700 ms row: while joined) | 0.04 | 0.05 | 1 |
| A third driven car rams a leaning pair from behind (cars 1… | hits the server judged | 2 | 2 | 0 |
| A third driven car rams a leaning pair from behind (cars 1… | own car, frame Δv excess from the hit on (m/s): 1 / 2 / 3 → 1: own car, frame Δv excess from the hit on (m/s): | 0.1 | 0.15 | 1 |
| A third driven car rams a leaning pair from behind (cars 1… | own car, frame Δv excess from the hit on (m/s): 1 / 2 / 3 → 2: 2 | 0.1 | 0.13 | 4 |
| A third driven car rams a leaning pair from behind (cars 1… | frames with a jolt over 1 m/s on its own screen in the 4 s from the hit: 1 / 3 → 1: frames with a jolt over 1  | 1 | 2 | 2 |
| A third driven car rams a leaning pair from behind (cars 1… | frames with a jolt over 1 m/s on its own screen in the 4 s from the hit: 1 / 3 → 2: 3 | 2 | 2 | 0 |
| Two drivers leaning on each other, pedals down from 2 s to… | joint began, after the pedals (ms; negative: before) | 1e+03 | 1e+03 | 0 |
| Two drivers leaning on each other, pedals down from 2 s to… | joints begun / ended → 1: joints begun | 1 | 1 | 0 |
| Two drivers leaning on each other, pedals down from 2 s to… | joints begun / ended → 2: ended | 1 | 1 | 0 |
| Two drivers leaning on each other, pedals down from 2 s to… | joint states as predicted / replayed: one, other | 238 | 238 | 0 |
| Two drivers leaning on each other, pedals down from 2 s to… | the pair's midpoint at 10 s, along the first car's way (blocks) | 56.2 | 56.4 | 6 |
| Two drivers leaning on each other, pedals down from 2 s to… | deepest overlap in the joint simulation (blocks) | 0.016 | 0.016 | 0 |
| Two drivers leaning on each other, pedals down from 2 s to… | own car on its driver's screen, frame Δv excess (m/s): one, other | 1.4 | 1.71 | 5 |
| Two drivers leaning on each other, pedals down from 2 s to… | the other car on that screen during the joint simulation: one, other | 0.78 | 0.91 | 3 |
| Two drivers leaning on each other, pedals down from 2 s to… | ... and after it (its picture goes back to the snapshots): one, other | 0.78 | 0.78 | 0 |
| One driver has nothing down and the other pushes ("you ste… | pushed car moved by 10 s (blocks) | 22.1 | 22.2 | 9 |
| One driver has nothing down and the other pushes ("you ste… | the wheel at 5 s shows on the pushed driver's own screen after (ms) | 100 | 100 | 0 |
| One driver has nothing down and the other pushes ("you ste… | ... on the pusher's screen after (ms) | 433 | 433 | 0 |
| One driver has nothing down and the other pushes ("you ste… | car turned by 10 s (°) | 113 | 114 | 5 |
| One driver has nothing down and the other pushes ("you ste… | own car, frame Δv excess: pusher, pushed | 0.22 | 0.35 | 2 |
| One driver has nothing down and the other pushes ("you ste… | the other car on that screen: pusher, pushed | 0.99 | 0.99 | 0 |
| Getting into it and out of it, with a rider in the first c… | joints begun / ended → 1: joints begun | 1 | 1 | 0 |
| Getting into it and out of it, with a rider in the first c… | joints begun / ended → 2: ended | 1 | 1 | 0 |
| Getting into it and out of it, with a rider in the first c… | reports taken after the end | 242 | 242 | 0 |
| Getting into it and out of it, with a rider in the first c… | rider sees its car: frame Δv excess (m/s) | 0.21 | 0.37 | 9 |
| Getting into it and out of it, with a rider in the first c… | own car on its driver's screen: one, other | 0.68 | 1.05 | 3 |
| Getting into it and out of it, with a rider in the first c… | the other car's picture after the end: one, other | 0.12 | 0.35 | 1 |
| Getting into it and out of it, with a rider in the first c… | deepest overlap in the joint simulation | 0.014 | 0.015 | 1 |
| Getting into it and out of it, with a rider in the first c… | the pinned car past the wall face (blocks) | 0.007 | 0.007 | 0 |
| Two pairs meet (car 1 pushes car 2 along +z: 100 % behind… | joint simulations begun / become one / cars that left → 1: joint simulations begun | 2 | 2 | 0 |
| Two pairs meet (car 1 pushes car 2 along +z: 100 % behind… | joint simulations begun / become one / cars that left → 2: become one | 1 | 1 | 0 |
| Two pairs meet (car 1 pushes car 2 along +z: 100 % behind… | four in one simulation at (s) | 3.95 | 3.95 | 0 |
| Two pairs meet (car 1 pushes car 2 along +z: 100 % behind… | hits judged | 3 | 3 | 0 |
| Two pairs meet (car 1 pushes car 2 along +z: 100 % behind… | deepest overlap | 0.111 | 0.12 | 5 |
| Two pairs meet (car 1 pushes car 2 along +z: 100 % behind… | own car: 1 / 2 / 3 / 4 → 1: own car: 1 | 0.22 | 0.22 | 0 |
| Two pairs meet (car 1 pushes car 2 along +z: 100 % behind… | own car: 1 / 2 / 3 / 4 → 2: 2 | 0.32 | 0.4 | 5 |
| Two pairs meet (car 1 pushes car 2 along +z: 100 % behind… | own car: 1 / 2 / 3 / 4 → 3: 3 | 0.37 | 0.42 | 3 |
| Two pairs meet (car 1 pushes car 2 along +z: 100 % behind… | own car: 1 / 2 / 3 / 4 → 4: 4 | 0.17 | 0.35 | 4 |
| Two pairs meet (car 1 pushes car 2 along +z: 100 % behind… | worst other car on a screen | 0.82 | 0.9 | 3 |
| A modified client in a group of three (cars 1 and 2 nose t… | against honest | 32.8 | 33.4 | 7 |
| A modified client in a group of three (cars 1 and 2 nose t… | fastest the server's car 3 went (m/s) | 53 | 58.8 | 5 |
| A modified client in a group of three (cars 1 and 2 nose t… | corrections: 1 / 2 / 3 → 3: 3 | 1 | 9 | 3 |
| A modified client in a group of three (cars 1 and 2 nose t… | messages dropped | 216 | 218 | 4 |
| A pile of four at ping 60 where one driver is idle or late… | four in one simulation at (s) | 4.3 | 4.35 | 2 |
| A pile of four at ping 60 where one driver is idle or late… | steps run on a late driver's last input | 895 | 897 | 1 |
| A pile of four at ping 60 where one driver is idle or late… | longest cars 1, 2, 3 stood without news on the server, 6 s to 9 s (ms) | 300 | 350 | 1 |
| A pile of four at ping 60 where one driver is idle or late… | own car, cars 1 / 2 / 3 (m/s) → 1: own car, cars 1 | 0.61 | 0.62 | 6 |
| A pile of four at ping 60 where one driver is idle or late… | own car, cars 1 / 2 / 3 (m/s) → 2: 2 | 0.61 | 0.63 | 1 |
| A pile of four at ping 60 where one driver is idle or late… | own car, cars 1 / 2 / 3 (m/s) → 3: 3 (m/s) | 0.41 | 0.41 | 0 |
| A pile of four at ping 60 where one driver is idle or late… | joint simulations begun / cars that left → 1: joint simulations begun | 1 | 1 | 0 |
| A pile of four at ping 60 where one driver is idle or late… | joint simulations begun / cars that left → 2: cars that left | 2 | 2 | 0 |
| What a group of four costs the server (ping 60, the pile o… | server time per tick (µs) | 341 | 341 | 0 |
| What a group of four costs the server (ping 60, the pile o… | physics steps per tick | 24 | 24 | 0 |
| Three and four driven cars in one simulation (cars 1 and 2… | joint simulations begun / become one / cars that left → 1: joint simulations begun | 1 | 1 | 0 |
| Three and four driven cars in one simulation (cars 1 and 2… | joint simulations begun / become one / cars that left → 3: cars that left | 2 | 2 | 0 |
| Three and four driven cars in one simulation (cars 1 and 2… | deepest overlap (blocks) | 0.051 | 0.061 | 2 |
| Three and four driven cars in one simulation (cars 1 and 2… | own car, frame Δv excess (m/s): 1 / 2 / 3 / 4 | 0.55 | 0.65 | 4 |
| Three and four driven cars in one simulation (cars 1 and 2… | own car, frame Δv excess (m/s): 1 / 2 / 3 / 4 → 1: own car, frame Δv excess (m/s): 1 | 0.7 | 0.7 | 0 |
| Three and four driven cars in one simulation (cars 1 and 2… | own car, frame Δv excess (m/s): 1 / 2 / 3 / 4 → 2: 2 | 0.45 | 0.62 | 3 |
| Three and four driven cars in one simulation (cars 1 and 2… | own car, frame Δv excess (m/s): 1 / 2 / 3 / 4 → 3: 3 | 0.12 | 0.29 | 3 |
| Three and four driven cars in one simulation (cars 1 and 2… | own car, frame Δv excess (m/s): 1 / 2 / 3 / 4 → 4: 4 | 0.43 | 0.52 | 1 |
| Three and four driven cars in one simulation (cars 1 and 2… | worst other car on a screen | 2.37 | 2.87 | 2 |
| Three and four driven cars in one simulation (cars 1 and 2… | ... around car 4 coming in | 0.45 | 0.64 | 2 |
| One driver gets out of a group that creeps into each other… | who gets out | 3 | 3 | 0 |
| One driver gets out of a group that creeps into each other… | joints begun / ended / handed over → 1: joints begun | 2 | 2 | 0 |
| One driver gets out of a group that creeps into each other… | rider sees its car: frame Δv excess (m/s) | 0.28 | 0.3 | 1 |
| One driver gets out of a group that creeps into each other… | own car on the screens of those who stay (worst) | 0.05 | 0.05 | 0 |
| One driver gets out of a group that creeps into each other… | the cars that stay, on the server from 8.95 s to 9.4 s: moved on (blocks, worst) | 0.006 | 0.006 | 0 |
| One driver gets out of a group that creeps into each other… | there and back (blocks, worst) | 0.0023 | 0.0023 | 0 |
| One driver gets out of a group that creeps into each other… | there and back in the half second before (blocks, worst) | 0.0013 | 0.0016 | 1 |
| A driver's line silent for seconds, both ways (ping 60; wh… | for (s) | 10 | 10 | 0 |
| A driver's line silent for seconds, both ways (ping 60; wh… | picture from the server's car during it, after the first second (blocks) | 2.28 | 2.59 | 2 |
| A driver's line silent for seconds, both ways (ping 60; wh… | just before the line is back | 1.64 | 1.84 | 4 |
| A driver's line silent for seconds, both ways (ping 60; wh… | from then on, worst: at the server's step (position against position) | 34 | 51.6 | 5 |
| A driver's line silent for seconds, both ways (ping 60; wh… | a second after the last held message is answered | 2.22 | 2.22 | 0 |
| A driver's line silent for seconds, both ways (ping 60; wh… | corrections that move the picture (the biggest, blocks) | 1 | 1.06 | 2 |
| A driver's line silent for seconds, both ways (ping 60; wh… | sendings that change nothing | 5 | 5 | 0 |
| A driver's line silent for seconds, both ways (ping 60; wh… | steps run as the server runs them | 1.4e+03 | 1.4e+03 | 3 |
| Floored the moment the car is placed (the cars appear at 0… | hits judged | 2 | 2 | 0 |
| Floored the moment the car is placed (the cars appear at 0… | deepest overlap | 0.012 | 0.166 | 6 |
| Floored the moment the car is placed (the cars appear at 0… | own car, frame Δv excess (m/s): one, other | 0.69 | 0.91 | 6 |
| Floored the moment the car is placed (the cars appear at 0… | the other car on that screen: one, other | 0.8 | 1.09 | 5 |
| A 300 ms stall of one driver's link exactly when it matter… | joints begun / ended → 1: joints begun | 1 | 1 | 0 |
| A 300 ms stall of one driver's link exactly when it matter… | joints begun / ended → 2: ended | 1 | 1 | 0 |
| A 300 ms stall of one driver's link exactly when it matter… | deepest overlap (blocks) | 0.011 | 0.011 | 0 |
| A 300 ms stall of one driver's link exactly when it matter… | own car, frame Δv excess (m/s): one, other | 0.82 | 0.97 | 8 |
| A 300 ms stall of one driver's link exactly when it matter… | the other car on that screen: one, other | 1.2 | 1.87 | 2 |
| The rate hold on the driver's screen (ping 60, flat out; t… | corrections before it (the first stall) | 1 | 1 | 0 |
| The rate hold on the driver's screen (ping 60, flat out; t… | during its 5 s | 6 | 6 | 0 |
| The rate hold on the driver's screen (ping 60, flat out; t… | the biggest shift on the screen (blocks) | 12 | 12 | 0 |
| The rate hold on the driver's screen (ping 60, flat out; t… | the shifts together | 13.4 | 13.5 | 3 |
| The rate hold on the driver's screen (ping 60, flat out; t… | the last correction, after the hold began (s) | 2.53 | 2.55 | 3 |
| The rate hold on the driver's screen (ping 60, flat out; t… | slowest drawn speed from the hold on (m/s) | 0.04 | 0.04 | 0 |
| The rate hold on the driver's screen (ping 60, flat out; t… | at at 0.9 of its top speed again, after the hold began (s) | 8.42 | 8.43 | 4 |
| A 300 ms stall of one driver's link exactly when a third c… | deepest overlap | 0.051 | 0.061 | 2 |
| A 300 ms stall of one driver's link exactly when a third c… | own car: 1 / 2 / 3 → 1: own car: 1 | 0.38 | 0.61 | 1 |
| A 300 ms stall of one driver's link exactly when a third c… | own car: 1 / 2 / 3 → 2: 2 | 0.55 | 0.65 | 4 |
| A 300 ms stall of one driver's link exactly when a third c… | worst other car on a screen | 2.37 | 2.87 | 2 |
| A stall under the takeover, pedal held (ping 60 driver and… | for (s) | 2.6 | 2.6 | 0 |
| A stall under the takeover, pedal held (ping 60 driver and… | corrections: driver / server (rate) → 1: corrections: driver | 1 | 1 | 0 |
| A stall under the takeover, pedal held (ping 60 driver and… | corrections: driver / server (rate) → 2: server (rate) | 1 | 1 | 0 |
| A stall under the takeover, pedal held (ping 60 driver and… | the biggest (blocks) | 11.1 | 11.6 | 1 |
| A stall under the takeover, pedal held (ping 60 driver and… | the server's car when the reports arrive: moved by (blocks) | 8.71 | 8.93 | 9 |

### Live: the real CarNet on Paper behind Velocity (`client/test/test_carnet_live.py`)

No browser: two bare protocol clients (`client/test/mcclient.py`) join through the real Velocity; one is plain vanilla,
the other's `smp:car` messages come from the real client netcode (`CarClient`: `Predictor`, `RemoteCar` and the physics
core) in a JVM beside the test (`LiveDriver`). In the second test both speak `smp:car`, each with its own `LiveDriver`.

| Step | Result |
|---|---|
| a car is placed | the vanilla client is told 6 entities (3 item displays: root and two seats; 3 interactions), nothing at rest, and not one `smp:car` message |
| it leaves and re-enters view | vanilla: 6 removed, 6 added; the car client: `S_REMOVE`, then `S_ADD` |
| a 98-block scripted drive | 200 reports, 200 accepted, 0 corrections; client and server 0.00005 block apart at rest |
| what vanilla sees of the drive | the driver as passenger of the seat entity; ordinary relative entity moves, about 50 packets a second for the car's 6 entities |
| the chunk unloads and comes back | the 307 bytes saved = the bytes restored before any step, bit for bit, and the same bytes 4 s later (the car stays asleep) |
| the server restarts | the same, then a second drive: 107 reports, 0 corrections |
| **pushing an empty car** (a second car 8 blocks ahead, 3 s of full throttle, then the handbrake) | handed to the pusher once (`S_TOW`), given back once; pusher 12.4 blocks, pushed car 8.6 (it stands parked, on its brake, since core e1d8cef: it is dragged, not rolled); 0 corrections, nothing dropped; at rest the pusher's car is 0.00015 block from the server's and the pushed car, as the pusher drew it, 0.0002 |
| **pushing a car whose driver sits in it and touches nothing** (two clients; 3.5 s of full throttle from the bumper) | one joint simulation begun and ended on the server, 668 steps, 224 `C_INPUT` taken, 0 steps on a late driver's last input; each client predicted the server's states 108 to 109 times and replayed once or twice; pusher 27.3 blocks, pushed car 65.6 (it rolls on); 0 corrections, nothing dropped; both clients 0.00005 block from the server at rest. The sitter is handed the empty car at its bumper (`S_TOW`) until that car gets its own driver: the only hand-over |

A harness note (2026-12-22): each scripted drive is a fresh `LiveDriver` process that is handed the session's `S_ADD`s. For
the second push the pusher is now sent out of sight and back first, so it is told where both cars stand; before, its
picture of the other car was 8 blocks stale, it "touched" it at once and drove off at 16 m/s (accepted as a touch then; corrected
now, see "A claimed touch"). A real client keeps its picture.

Found by it and fixed: a car placed next to players had no watchers (the track events came before the car was in
`CarNet`'s tables); a chunk unload saved nothing (see "What a car is on the server"). Both clients are on the same machine as the server here (ping ≈ 0): the live run shows the real server's ticks and
the real transport agree with the simulator, the pings are the simulator's part.

### The real pack cars in the simulator (`-Dcars.model=<id>`, `RealPack`; work in progress, 2026-12-22)

Every table above is the tier-2 sedan. `-Dcars.model=<id>` makes every rig spawn that car as players get it
(`CarGeometry.forCar` over the private geometry; without the file those runs are skipped) and writes its own report
files. The set, from the physics side: quad (350 kg, no traction control), longhauler (8165 kg, 6 wheels), cagouille
(lowest grip, rear-driven), diplomat (the nearest saloon), thunderclap (the strongest).

Found so far, by running them:

- **A defect in the netcode, fixed:** a car handed back at speed (a joint simulation ends) landed on its playback's past
  with a jump when speed × lag passed 12 blocks, the blend's teleport limit: the thunderclap at 29 m/s on a ping-250
  screen jumped back 13 blocks in one frame. A landing now says how big it may be (`Blend.expect`; `GuessTest`).
- **A defect in the test rig, fixed:** rigs placed a car's model origin where every script means its centre of mass.
  The sedan's are the same point; the thunderclap's are 1.36 blocks apart, so "nose to nose" pairs were spawned 2.6
  blocks into each other (191 missed cells on draw 0, 48 after).
- **Bars that were the sedan's own numbers, now the car's:** the tail is not as long as the nose; a faked slow link is
  held to what the grace is worth for that car (an honest driver whose bad news comes a grace later: 12 blocks for the
  sedan with an emptied tank, 33 for the cagouille, which rolls on for longer); a real engine's idle hunts, so the
  no-jitter proof holds to 0.1 % instead of the last digit; the steering's own time in a lean is the car's (0.35 s for
  the thunderclap) and must be the same at every ping.

**The 10-draw sweep (2026-12-23, netcode worker 4's runs on 5079248 = protocol 6 without `C_PICK`, which changes no
draw; read by netcode worker 5).** Six simulator classes (`NetSimTest`, `NetSimMoreTest`, `NetSimCarsTest`,
`NetSimLeanTest`, `NetSimGroupTest`, `NetSimStallTest`), soft mode, draws 0 to 9: every run 52 tests passed, 0 hard
failures. Soft misses per draw (one `SOFTFAIL` line can hold several cells: the honest-drive grid is one assertion):

| car | misses on draws 0-9 | cells that miss (draws out of 10) |
|---|---|---|
| sedan | 0 0 0 1 1 0 0 1 0 0 | a faked slow link of 0.45 s per ramp 6.97 / 1.79 against 1 (3, 7); three cars at ping 120, car 3 on driver 2's screen 1.267 against the held 1.25 (4) |
| cagouille | 2 3 2 2 3 2 2 2 2 2 | the honest-drive jerk ratio on the clean rows at every ping (10/10: 1.87 at ping 20, 1.44 to 1.77 at 60 and 120, 5.2 to 6.2 at 250 against 1.25 / 1.65; lossy and frame-rate rows 4 to 7 against 3.65 / 1.75): on draw 0 before the beat it missed at ping 60 only (1.47); a watcher of a 2 s uplink-only stall sees one frame of 1.70 to 1.75 (10/10, bar by the car's speed); three cars at ping 120 1.37 (4); the chain at 120 with 2 % loss corrected twice (1) |
| thunderclap | 6 3 12 11 13 12 14 17 11 15 | floored at once, 16 blocks, 100 % against 60 %, own car 2.1 to 4.0 at pings 20/250 and 250/250 (0, 3, 4, 6, 9); the other car on the second driver's screen at ping 20/250, 1.3 to 1.7 against 1.25 (8/10, three rows); three cars at ping 120 against the held 1.25 (car 3 on driver 1's and 2's screens, 6/10 each, up to 1.59); the stall rows at ping 250 (own car 1.02 to 1.17 against 1.0) and as car 3 comes in at ping 60 (the other car 1.02 to 1.25, 6/10); the honest drive at ping 20 and 60 (jerk 1.3 / 2.1, Δv excess 0.55 / 0.71: 7/10 and 4/10); "the same push at every ping" (8/10, and once 79 blocks: draw 2) |
| diplomat | 3 3 4 5 3 3 3 2 6 4 | a head-on of equal cars ends 1.9 to 2.8 blocks off the middle (ping 20/250 10/10; 120/120 and 250/250 6/10 each); a watcher's 500 ms hitch, jerk 3.74 to 3.79 against 3.65 (8/10) |
| quad | 7 9 7 14 7 14 10 7 11 11 | the T-bone "without jitter the same result at every ping" (10/10 at all four ping pairs) and the head-on at 20/250 (8/10); "the fence stops it, and only the fence" (9/10); "the same push at every ping" (10/10, 11.05 to 12.5-14.1 blocks); a group of four, the cars that stay go there and back through a driver's exit 0.011 to 0.029 against 0.01 (draws 3, 5, 6, 8, 9); head-on rows at ping 250, the other car 1.26 to 1.36 against 1.25 |
| longhauler | 8 8 9 7 7 8 7 9 8 8 | on 60 % it does not push a parked truck (0.21 block, 10/10 at every ping: the expectation is the sedan's); a watcher of a 2 s uplink-only stall sees one frame of 2.06 to 2.10 (10/10); the head-on at 20/250 without jitter differs by ping (7/10); a group of four at ping 250 1.09 / 1.11 against 1.0 (2, 7) |

Not misses, printed beside them (each draw): the rate hold (thunderclap: 11.55 s, one 12.4 to 13.4-block jump, 5 to
6 corrections, as the sedan's), the frozen browser (thunderclap: from 2 s after it the watcher's picture within 7.9 to
8.2 blocks of the server's car, never slower than 29.8 m/s, no correction) and the server time per report (3.8 to 5.8
physics steps on every car and draw, bar 10).

So the bars above are evidence for the sedan; on 10 draws the diplomat misses two kinds of cell and the cagouille's
honest drive misses on every draw (new since draw 0 before the beat: not looked at yet). For the strongest, the
lightest and the heaviest car (thunderclap, quad, longhauler) they are not shown yet, and cars are not ready for live
until they are (the coordinator's standing statement).

### Sleep is counted in steps, and where else the wall clock reaches the simulation (`SleepTest`)

A car the server simulates (nobody drives it, or its driver went silent and it was taken over) stops being stepped once
it has ended `restSteps` (120, a second) of its own steps in a row at rest; the count is made step by step inside the
tick's stepping. Until 2026-12-22 the rule was 1000 ms of wall clock at rest: a tick that came late on a loaded machine
owed more steps at once, and the same drop from the same state froze one step apart (the survival layer's ravine test:
233 against 234 steps). `SleepTest` throws an empty car and stalls the server's ticks for 37 ms to 0.95 s at 100 different
moments, the second before it sleeps included: the same number of steps and the same 307 bytes every time (with the old
rule: different bytes).

Every other place where wall-clock time decides something, and whether it reaches what a simulation holds:

| decision | clock | reaches the simulated state? |
|---|---|---|
| how many steps a tick runs (the time since the last tick, at most a second's worth) | wall | when a step happens, never what it does: a stalled server's cars are behind in time, on the same line |
| a silent driver's car: its last input for `holdInputMs`, then no pedal, then the handbrake and the takeover at `takeoverMs` | wall (the link's) | yes, by design: a link timeout. The car's path after its driver vanished depends on when the server noticed |
| a late driver in a joint simulation: its input held, then no pedal | wall (the link's) | yes, the same |
| a hand push: the handbrake is off for 150 ms after each push the survival layer reports | wall (the game tick that reports it) | yes: a push is a player's action in game ticks, like the force itself |
| server-owned values (fuel out, governor) bind a driver's reports after a grace | wall (the link's) | which reports are accepted, not the server's own stepping |
| who simulates: tow handed back after `towApartMs` apart, a joint begun after `shoveMs` and ended after `shoveApartMs` | wall | no: the same contact physics on either side of the handover (one simulation or two) |
| crash judging (250 ms to show a share, 400 ms between hits), corrections renewed, report rate, clock slack | wall | corrections and sounds only |

### A claimed touch (`TouchClaimTest`, `CarServer.inContact` / `kick`)

Two drivers' cars that are not one simulation yet touch on the claimant's word: there is nothing to re-simulate
against, so the report is held to limits instead. Until 2026-12-22 those were the car's own (any speed up to its top
speed). The live test showed what that allows: a client with an 8-block-stale picture of the car at its bumper
"touched" it and left at 16 m/s from rest, accepted, and drove through it. Now:

- **The contact must be the server's.** The claimed state (or the state before it) must overlap the other car's box
  as the server has it, now or anywhere in the last 350 ms (what the claimant can have been drawing: its picture of
  the other car runs behind by the snapshot delay), grown by 0.3 block plus what that car moves in one tick. A claim
  that fails this is not a touch: the report is judged like any other (re-simulated, corrected). Counted
  (`CarServer.touchesRefused`).
- **The speed must be the contact's.** Over the whole touch the car may be no faster than it was before the touch
  began, plus what the engine can add, plus the kick: the two cars' speed against each other before the touch (ours
  then, the other's fastest in those 350 ms) × max(1, 2·m₂ / (m₁ + m₂)): restitution 1 and the masses, and never less
  than once, so a car leaning on ours can bring it up to its own speed. Per report the same kick bounds the gain
  (plus the usual tolerance: engine × 1.5 + 0.5 m/s).

| claim | before the rule | now |
|---|---|---|
| 16 m/s from rest off the car standing at its bumper (also 6 and 3 m/s) | accepted: the server's car went 45 blocks, through the other | corrected; the server's car moves under 0.3 block |
| the same beside a car 10 blocks away | corrected (not near) | not a touch (counted); corrected |
| drives into a standing driver's car at 12.8 m/s and claims 30 m/s out of it (the two never joined) | accepted: 29.5 m/s | corrected; the server's car never above 2 × its arrival speed + 2 |

On the real server (`test_carnet_live.py` with `SMP_CARNET_STALE=1`: the pusher's client is left with its 8-block-stale
picture): 9 corrections, the largest 0.88 block, the car never through the other, and once its picture is right the
two join and the push goes on (62 blocks). The test's "out of sight and back" step is therefore not there for safety;
it stays in the normal run so the driver has the true picture and the run can ask for 0 corrections.

**The correction's own state is never inside another car (P3, 2026-12-24, `CarServer.keepOut`).** A report that is
corrected is re-run from the last base on the driver's inputs, and that run knows only the car and its group. A
driver whose reports keep being corrected while it drives into another driver's car (its client keeps a wrong picture
of that car) was taken into it by those runs: each correction started where the last run ended, inside the other car
(judge pushes apart only the car we step between reports, never the correction's base), and the next run drove on from
there. `NetSimStalePictureTest`, a client that keeps a ghost of the car ahead (frozen where it stood), seed 1 with a
0.4 s hitch: closest centre gap 0.37 blocks against 4.20 nose to nose, 37 corrections. Now the run's end is judged
against every car outside the group like a touch seen here (`hit`), put out of the other car and its speed into it
taken out (`stopInto`) before the correction goes out: closest gap 4.19. (The same row first went red through a fault
of the test rig, not the client: `Rig` kept a car's old picture when it was told about the car again, `CarClient` never
did; the rig now does what the client does, and the ghost is that row's explicit subject.)

Honest pushes, shoves, head-ons and T-bones: 0 corrections on all 10 draws, as before (every table above). In normal
play two driven cars are one simulation before they touch, where no report counts at all; the rule covers the time
before that (links not timed yet, the other driver idle or late).

### Open

- **A one-step wall stop is drawn as a curve on watchers' screens (open, P3, 2026-12-24; after the owner's drive).**
  The quad's leaning pair stops at a wall in one step (1.52 to -0.18 m/s, 0.08 block in 50 ms). `RemoteCar.impulse`
  treats a change as a hit only above maxAccel × span × 1.5 + 1.5 (quad 3.48 m/s), so the rider draws a Hermite curve
  through the two snapshots, which has to speed up past both ends to cover the way (1.48, 2.02, 1.91, 0.53 m/s): rider
  frame Δv excess above 0.5 (quad sweep on 2f928c5e, seeds 0-4: creeping 60/60 seed 0, 0.645, the only one left;
  on 92fb0b16 also wall 60/60 seed 4 and wall 120 seed 0, 0.53-0.59; P2's sweep: seeds 0 and 3). A tried change, not taken (it moves every watcher cell and the client):
  a velocity that turns round by more than maxAccel × span is a hit (a brake stops a car, it never sends it back):
  seed 4 passes, seed 0 0.546 / 0.572 (what is left is the drawn hit instant a frame off the true one). Diff kept
  outside the repo (P3 notes).
- **A car that joins a running group of three or four gets no start state (open, netcode worker 5, 2026-12-23).**
  `JOINT_FIRST` goes out only when a joint begins as a pair (`CarServer.enter`, two cars). A third or fourth car that
  joins a running group, and the drivers already in it, hear `S_JOINT` start and then nothing of the newcomer until
  the group's first state with it, a round trip later: the defect the pair had before 287710d. Where a sweep would
  show it: the three-cars rows at ping 120 (car 3 on driver 1's and 2's screens) and "as car 3 comes in" at ping 60;
  read the 926d79a sweep against net4's before building it (a start state per member, each other car with its own
  step, the same `Body.joinAt`).
- **A driver gets out of a group of three or four: fixed 2026-12-23.** Protocol 5 hands the emptied car over only
  when two cars are left. In a larger group the emptied car left the joint simulation and the cars leaning on it met
  it again as a parked car a few steps on: the server's own cars went 0.03 to 0.058 block there and back through the
  exit (18 rows × 10 draws). Now the car **stays a member** while anyone in the group still drives
  (`CarServer.setDriver`, `jointsStayed`): on the handbrake, engine off, nobody waits for its inputs; its driver's
  client gets `S_RELEASE` and the snapshots its pictures start again from, the others hear the handbrake in the next
  joint state (a replay of a step or two, no new message). It leaves like any member (apart from the others for a
  while), when someone gets in (it is that driver's, and joins again if it still leans), and when the last driver
  gets out (the group is over: every car is the server's, rests and sleeps). There and back now: at most 0.0023
  block on draw 0 (the half second before has 0.0013), bar 0.01; a rider sees at most 0.28 m/s in a frame.
  **For a caller:** such a car has `driver == 0` and mode `JOINT`, not `FREE`
  (`NetSimGroupTest.oneDriverGetsOutOfAGroupThatCreeps`, `aCarThatStayedInItsGroupLeavesItInOrder`).
- **A dead line's burst (2026-12-23).** A real line gives back what it held in order but over several frames.
  A takeover over a second old used to be put at the client's present step as it stood, so the first of the burst
  showed the car of 2.5 s into the stall (still at speed, short of where it was parked) driving on with the held
  pedal until the next came: 5 corrections and 7 blocks behind the truth for 0.7 s in a real browser, 6 corrections
  and 2.1 to 2.3 blocks in the simulator with the held messages 40 ms apart (`Rig.Client.deadSpread`). Now a
  takeover is run on to the present as the server ran it (`CarInput.stop`, ending where the server's stepping ends),
  later sendings of the same takeover are answered and change nothing (`Predictor.confirmed`), and the inputs since
  are reported once the last sending is answered: one correction at 3.2 / 5 / 10 s on 10 draws, except draw 3 at 5 s
  (the car settles as the line comes back: a second correction of 0.146 block, held to 0.2).
  `NetSimStallTest.aLineThatGivesBackWhatItHeldOverSeveralFramesIsOneCorrection`.
- **The driver's picture during a stall: done 2026-12-23 (protocol 6), see "A driver's line silent for seconds".**
  What is left of it: the mirror is not exact (the client knows when it last heard the server, not when the server
  last heard it: half a beat, a trip and a tick, about 0.2 s at ping 60), and a stall of the driver's sendings alone
  is not mirrored (the client hears the server and keeps the pedal): over 1.5 s of it costs one `rate` correction of
  the driving the clock does not credit (11.1 blocks on the driver's screen at 25 m/s after 2 s; 8.7 on the
  server, eased on a watcher's screen, 1.0 block in the worst frame). Known and accepted (supervisor, 2026-12-23):
  the price of not crediting withheld driving.
- **Bad news taken late: OPEN, the bar is not met (2026-12-23).** The supervisor's bar: a client that delays the
  server's new values is at most 1 block ahead of an honest driver after a minute. Measured
  (`NetSimMoreTest.delayingBadNewsOverAMinute`: 80 s of honest driving, then seven governor ramps in a minute, 27 to
  12 m/s over a second, two seconds there, up again; ping 60; against an honest driver on the same link and draws,
  who covers about 1,400 blocks in that minute; draw 0):
  - the cheat of the older row (never takes new values, holds its reports back 0.45 s after each): 155 blocks
    **behind**, 13 corrections. That row's "+6.97 / +1.79 per ramp" on draws 3 and 7 was measured against an honest
    driver with no faked lateness, and was the knife edge of whether its corrections land (the same draws read
    -6.57 and -11.56 since the beat moved every draw);
  - a cheat that takes each **lower** limit 0.75 s late and each higher one at once: **+62.7 blocks** (9 per ramp),
    no correction. This is the grace (`modsGraceMs`, 0.85 s: sized for ping 250 and a packet sent again), which every
    client has at every ping: 0.75 s × 15 m/s per ramp;
  - the same with a claimed lateness (the car clock a second ahead for half a second, once, so that every later
    report looks a second late; the clock rule lets a client that was never late do that once in 75 s): +72.9,
    32 corrections; toggled every 4 s (0.12 s ahead for half a second, as often as the clock rule allows): **+94.0**
    (13.4 per ramp), 23 corrections.
  So the hole is the grace itself. The claim was first read as worth 31 blocks a minute on top of it; that was
  wrong. Tried and taken back (the supervisor's small step): a `lateBase` that falls no faster than the 2 % a
  second it rises by, so a clock run ahead for half a second no longer makes later reports look late. The two
  rows read +72.6 and +93.1 with it, one block less, and an honest driver at ping 250 with 5 % loss was corrected
  3 times in a governor ramp (`aRampOfTheTopSpeedNeverCorrectsAnHonestDriver`: a first report that came late sets
  the base too high and it can no longer come down at once). What the toggling row has over the plain one is that
  it takes each limit 0.85 s late instead of 0.75 and is corrected for it, and a correction costs a client that
  takes it nothing (it replays its own keys from the server's state). A late link
  for good buys nothing (171 / 180 blocks behind per ramp), an honest link that late does worse than either
  (5 to 7 behind per ramp at 0.45 s, 140 at 1 s). The test holds the rows to what the grace is worth, as an
  interim pin and not the ruled bar (7 ramps × 15 m/s × 0.95 s = 99.75 blocks: the 0.85 s and the tick and report it
  is counted in, as `aFakedSlowLinkKeepsOldValuesOnlyBriefly` counts it), so the hole cannot grow unseen; it prints
  the miss against the target and keeps the target as `MINUTE_AHEAD` = 1. **Designed, not built (for a successor;
  the supervisor's ruling, 2026-12-23):** `S_MODS` carries, besides what it carries now, the car step from which the
  values hold: the server's estimate of the client's step when the message arrives (its last accepted step, the
  time since, half the measured round trip) plus a margin of about 0.15 s. The client switches exactly at that
  step (in a replay too: the version belongs to the step, not to the report), the server re-simulates each report
  switching at that step, and `modsGraceMs`, `modsLateMs` and `lateBase`'s part in it go. A client that hears it
  late is inside the agreement for a ramp step (0.75 m/s for 0.1 s: 0.004 block, 0.05 m/s) or gets one correction.
  Left to a cheat: the margin, about 0.15 s and half its claimed ping, about 2 blocks a ramp. Estimate: 150 to 200
  lines and every sweep again; the wire changes, so the protocol number moves.
  **Built (netcode worker 6, 2026-12-23; protocol 7):** `S_MODS` carries `from`, the car step the record holds from;
  the client takes it as it runs that step (in a replay too: `Predictor.modsStep`), the server's every run of the car
  (report re-simulation, its own steps, a joint's steps) takes it at that step, records our base holds are dropped,
  a correction keeps the later ones on both sides. `modsGraceMs`, `modsLateMs` and the naming rule are gone.
  `setMods`: from = the driver's step when it hears it, by its clock's low edge (`lateBase`) and the measured round
  trip, plus one lost segment sent again (TCP's least retransmission timeout, max(200 ms, 1.5 RTT): without it an
  honest driver at ping 250 with 5 % loss was corrected 14 times in a governor ramp, at ping 120 twice) plus 0.15 s.
  The margin is no window for a cheat: whoever hears a record sooner must still take it at its step, or is corrected.
  `setModsAt(car, blob, serverMs)`: for racing, the step that instant is on the car's **race clock**
  (`serverMs(car, seq)` = seq · step + the clock's low edge, and from a setModsAt on never below what it was then;
  `CarNet.modsAt` / `CarNet.serverMs` / `CarNet.seq` in smp-polish). Measured (`NetSimRaceTest`, a grid held by
  topSpeedScale 0 with the engines running, released 2 s after the announcement): pings 20/60/120 (2 %)/250 (5 %)
  move first on the race clock at 8017-8022 ms for a release at 8000, the server sees each move at 8.029-8.062 s, the
  60-block lap reads 3892-3897 ms on the race clock at every ping, no correction; a release announced 0.1 s ahead at
  ping 250: one correction. Bad news: the cheat that takes each lower limit 0.75 s late is now 0.07 blocks behind
  an honest driver after the minute (was 62.7 ahead), the old row's cheat 268 behind: both held to `MINUTE_AHEAD`.
  The claimed-lateness rows read +24.8 and +44.7: what the clock rule lets a car clock run ahead, not the news,
  which was +47 and +49 of their old +73 and +94. Ruled: held to that allowance by its formula + `MINUTE_AHEAD` (each
  claim as far as the rule allows it at its instant, clockLead + (clockSlack − 1) × the seconds since the last, at the
  honest car's speed then: sedan 26.7 and 46.8 blocks, thunderclap 29.8 and 53.0, whose top speed is its own), so the
  news part is held at about nothing.
  **Inherent: a true-time early start.** The server knows a client's step clock only by its reports' arrival. A client
  that holds its reports back by d looks d later than it is, so on its own screen it starts up to d sooner (1.5 s at
  most, the clock rule); one that lets its clock drift ahead within the rule (2 % a second) runs ahead of the race
  clock by 2 % of the lead (40 ms of 2 s). What the server, the watchers and race timing see comes from its reports:
  `NetSimRaceTest.aCheatIsNeverReleasedEarlierInServerView` holds the server's first sight of a held-back, a clock-ahead
  and a drifting cheat to the release (less that drift) and its 60-block lap on the race clock to an honest car's or
  longer (held back 1.5 s until the release: 4220 ms against 3894; held back 0.75 s: 4052).
  **Racing's rule:** race timing (start, splits, finish) uses the car's step on the race clock (`serverMs`), or
  arrival, never a time a client states.
  **Racing's lead:** announce a release with the smallest lead that works, the round trip + one retransmission
  (max(200 ms, 1.5 RTT)) + 0.15 s, capped at 2 s: a clock drifting ahead within the rule runs 2 % of the lead ahead
  of the race clock (held to T − (clockSlack − 1) × lead in the test; ruled).
- **The clock rule's allowance against racing with collisions (open, for a ruling with racing; 2026-12-23).** A car
  whose clock runs ahead within the rule sits ahead in space in server view at the same instant. Lap times on the
  race clock do not change (its steps are stamped that much later), but blocking and contacts do. By the rule
  (clockLead 0.1 s, clockSlack 1.02, clockBehind 1.5 s): 0.1 s ahead at any time = 2.5 m at 25 m/s; the allowance grows
  by 0.02 s for every second since the clock's reference, 0.5 m a second at 25 m/s (after a minute up to 1.3 s, 32.5
  m, if the reference is never reset; the MINUTE rows' 1 s claim was worth 25 blocks); and a client 1.5 s behind may
  catch up in a burst. clockSlack is not changed now.
- **A clock that runs fast (2026-12-23).** A second `rate` correction within 5 s of the last holds the car on the
  server for 5 s whatever the client answers (`rateAgainMs`, `rateHoldMs`). With the client's clock put back by a
  rate correction (see "One stall, one correction" in the rules), a clock running × 1.5 was accepted again for a
  quarter of a second after each and stood 0.17 block into the other car in a lean (pin 0.1); held, under 0.1.
  An honest driver meets the hold only with two stalls of its own sendings of over 1.5 s within 5 s
  (`CarServer.rateHolds`; the stall tests assert 0). **What the driver sees during the hold, as built (not the clean
  stop one would want, not changed):** the server runs the car as it runs a silent driver's (the last controls for
  half a second, nothing pressed until 2.5 s after the last report it took, then `CarInput.stop`) and sends its
  state again every 500 ms while the car moves, as a `motion` correction until it brakes and a `takeover` from
  then; the client takes each and drives on with its own keys in between, so the driver sees a correction every
  half second for 5 s. When the hold ends the answer to the newest of them is taken and the keys bite; if that one
  was a takeover, after the beat that says so. **Measured (2026-12-23,
  `NetSimStallTest.whatADriverSeesWhileTheServerHoldsTheCarForItsClock`: ping 60, flat out, the driver's sendings
  held 6 to 8 s and 9.5 to 11.5 s while the server's word arrives, the one honest way in):** the hold begins with the
  second stall's rate correction, 12.0 blocks, drawn as a jump (over the 12 a blend slides); then 5 corrections half
  a second apart, 0.22, 0.13, 0.26, 0.36 and 0.53 block, while the server runs the car as a silent driver's; 2.6 s
  in the car is braked to a stop and stands, keys dead, until the 5 s are over; then the keys bite and nothing
  further is corrected (at 24 m/s, 0.9 of its top speed, again 8.4 s after the hold began). So for a driver it is: a jump, half-second
  twitches for 2.5 s, a stop, 2.5 s standing. **No run without a clock cheat meets it:** the simulator rig fails any
  run in which `rateHolds` moves unless a client of that run cheats its clock (`Rig.tick`): the honest grid, every
  stall, hang and burst row, every sweep row of all six cars on 10 draws.
- **A watcher's picture through another driver's stall (2026-12-23, two defects older than the beat, fixed in
  `RemoteCar.snap`).** A stall's reports come back oldest first over a frame or two: the first replaced the server's
  stand-in line and the car was drawn where the stall began until the rest were in (40.5 blocks back for one frame
  after 1.6 s at 25 m/s, 46.9 after 2.4 s; nobody corrected). A driver's snapshot older than the picture is now
  passed over while the stand-in line is drawn. And at a takeover the stand-in line was dropped, so the picture
  fell back on the driver's last word, 2.5 s old (52.6 blocks back for a frame); it is kept under the server's own
  word. Both read 0.00 to 0.01 block now (`NetSimStallTest.aStallUnderTheTakeoverCostsAtMostOneCorrection`, the
  watcher's column). Tried first and taken back: blending once per frame instead of once per snapshot (it broke the
  hand-overs of a joint simulation: hundreds of m/s in a frame).
  **The passing-over had no end, fixed 2026-12-23 (netcode worker 4).** It waited until the driver's line came up to
  the picture, and two honest lines never do: a new driver's (its clock starts a round trip after the step it was
  handed, so it is that far behind the stand-in for good) and a driver's whose browser froze for over a second (the
  client makes up one second at most). At a handover at ping 250 the car eased to a stop for 0.4 s on the first
  driver's screen until the playback's clock had slewed over ("no visible kink" 1.97 / 2.63 / 2.55 against 1.5 on
  draws 2, 3, 5: this, not the beat); after a 2 s freeze at 26 m/s the car stood still on a watcher's screen from
  0.6 s after the freeze while it drove on (54 blocks behind 3.5 s later, further every second). Now only while the
  stand-in line still has snapshots to draw (the picture runs `delay()` behind the newest, so for that long passing
  costs nothing). The handover table's 40 cells over 10 draws are what they were before the rule (worst 1.42).
  `NetSimMoreTest.aNewDriversLineIsNotWaitedFor`, `NetSimStallTest.aWatcherFindsACarAgainWhoseDriversBrowserFroze`
  (from 2 s after the freeze the picture is on the car, 7.4 blocks behind the server's: ping + 250 ms of lag).
  That bound brought an older defect out, also fixed: **the blend is made once per frame** (`RemoteCar.settle`),
  from what was drawn to what the news leaves. A line gives back all it held at one instant; blended snapshot by
  snapshot, a guess nobody ever saw (half a second past an old snapshot, the turn rate held, a third of a turn round)
  was taken for a teleport (over 1.6 rad) and dropped the offset: 1.7 to 1.9 blocks in one frame (frame Δv excess
  97 to 113 m/s at ping 250 with 5 % loss on draws 1, 2, 7). This is not the once-per-frame blending that was tried
  and taken back above: every pair, group and stall test holds its bars with it on draws 0 to 2, and the
  sedan's 10 draws have no new miss in them. **Left, older than all of this, not fixed:** after a freeze of over a second the second
  that follows is rough on a watcher's screen (the picture goes back 21 to 25 blocks: a slide if under 12, else a
  jump; its clock needs 20 late snapshots to find the car's new zero and guesses meanwhile).
- **Hand-over of netcode worker 4 (2026-12-23), taken over by netcode worker 5.** Done and tested: the watcher's
  passing-over bounded, the guess against a wall, one blend per frame, the round trip in the beat, the rate hold
  measured and pinned, the beat on its own random stream (the bound 2.25 back), `C_PICK` reserved, the plugin's test
  bot wired to the beat. Protocol 6 is in `cars` (bf035e8; the supervisor's gate: 663 tests, 0 failed). The tables
  under "Honest drive" are regenerated from the final 10-draw sweep (sedan draw 0; "Worst of 10 draws" over 0 to 9),
  and the pack cars' cells from the same sweep are in "The real pack cars in the simulator". **The server-time bar**
  (`bandwidthAndServerTime`): a report may cost at most 10 physics steps (measured 3.8 to 6.7). **Open** (worker 5,
  in this order): the cells never examined frame by frame (the faked slow link on draws 3 and 7, three cars at ping
  120 on draw 4, the quad's T-bone, fence, push and group-exit cells, the thunderclap's floored-at-once and ping-250
  rows, `twoPairsMeet` 6.48, and the cagouille's honest drive, new on 10 draws); the rough second after a frozen
  browser; the real-server tests on a site with a protocol-6 client (none yet); the real-server group-of-three test
  failed once in its set-up after the gentle-push tests (a container screen open at the third park: not found why).
- **The cells never examined, frame by frame (netcode worker 5, 2026-12-23).** Probes were untracked test classes
  (no hook in the rig); each verdict says what was measured.
  - *A faked slow link of 0.45 s, +6.97 / +1.79 blocks per ramp on draws 3 and 7 against the sedan's 1:* **the
    "bad news taken late" hole, not a second defect.** The cheat never takes the new values and claims 0.45 s more
    lateness after each `S_MODS`; the server lets a report use an older record for the grace (0.85 s) plus the
    lateness it can tell (up to 1 s). Draw 0 against draw 3, the server's car every 0.1 s: identical up to 7.7 s; the
    first correction lands on both; on draw 0 the cheat answers it at 8.2 s, on draw 3 the server waits (`TAKEN`)
    until 10.1 s, by when the ramp is going up again, and then accepts a report under the old record (17.5 → 21.9
    m/s in one report: legal, the limit is back up) and the second correction comes 0.6 s later. So whether this
    cheat gains depends on where its corrections land. What the grace is worth per ramp, printed now beside the
    table (`FAKE | the grace is worth`): 11.29 to 11.56 blocks; the general assertion (at most that + 1) holds on
    every draw; the sedan's own "≤ 1" holds only where the corrections land. Not fixable short of the step-stamped
    `S_MODS` closure (Open, "Bad news taken late"), which takes the grace and the lateness credit away. The bar is
    left as it is (a listed knife edge of draws 3 and 7, not in `check`'s draws 0 to 2): **asked**.
  - *Three cars at ping 120, car 3 on driver 2's screen, 1.267 against the held 1.25 (sedan draw 4; thunderclap
    6 draws of 10 up to 1.59, cagouille 1.37):* **the listed reason, at the size the ease gives it.** The worst frame
    is at 9.18 s: car 3 brakes from full throttle at 9.00 s (true −18.6 m/s²); driver 2 holds car 3 at its last
    known pedal until the news is in (9.17 s, a ping and a frame), the replay finds car 3 0.47 block behind where it
    was drawn and 3.6 m/s slower, and `Blend` eases both out over 0.28 s along its cubic. The cubic's first
    acceleration is 6·p/T² + 4·v/T = 36 + 51 = 87 m/s², 1.45 m/s in a 60 fps frame against a true 0.31: the 1.27.
    The same arithmetic with the thunderclap's harder brake gives its 1.59. Not a defect of the replay; a limit of a
    0.28 s ease for a velocity error, and so of every blend after another driver's pedal comes in late. A longer
    ease for a velocity error (an ease that caps its own acceleration) would take it under the bar and leave the
    error on screen longer: a design question, tried below if measured, not taken.
  - *The quad's T-bone, "without jitter the result is the same at every ping" (10 draws of 10, every ping pair;
    −14.4 at 20/20 against −3.7 to −7.1):* **the physics, not the network; the bar does not fit a light car.** No
    network at all, two quads in one simulation from the start, idle 954 to 966 steps, the second pedal 4 steps
    before, with or after the first: the midpoint after 8 s of pedals is −3.6 to −25.9 blocks (4 steps early: −3.6 to
    −4.5; together: −13.1 to −21.6; 4 late: −24.0 to −25.9). The quad slides off the other's side or wedges under it by
    whether a step falls one way. Every rig result lies inside that range. The bar (the result to 0.1 % + 0.01
    block) was made for the sedan, whose idle is steady and whose T-bone is the same to the last digit. Re-derived
    by the written rule (the lean table's own: "held to what the physics gives for pedals up to 4 steps apart"): for a
    real pack car, the no-jitter rows are held to the physics alone, idle ± 12 steps and pedals ± 4 steps, and the
    network may not widen it (**ruled by the supervisor, 2026-12-23; built:** `NetSimLeanTest.idleRange`, the same
    3 % + 0.3 block slack as the lean table's `coreRange`; the sedan keeps the last digit). The head-on at 20/250
    without jitter (quad 8/10, longhauler 7/10) is the same assertion: quad, longhauler and thunderclap pass on draws 0
    and 2 now.
  - *The quad's fence (9 draws of 10, stops at 79.4-79.7):* **a defect of the test scene, fixed.** The posts stood two
    in every three blocks, 1.75 apart; the quad is 0.89 wide and went half into a gap with one corner on a post, its
    nose 0.1 to 0.4 past the posts' face, by the ping. Posts now in every block (0.75 apart: narrower than every
    car); every car stops on the face at every ping (quad 79.3, sedan 78.3; sedan, quad, longhauler, thunderclap,
    cagouille, diplomat on draws 0, 3, 7: passed; red first on the quad draws 0 and 1).
  - *The quad's "same push at every ping" (60 % leaning only: 11.05 to 12.49, 14.1 on draws 4 and 8; the other three
    starts are the same to 0.01):* **mostly the physics.** No network, the parked quad settling for 0 to 60 steps,
    the pedal 3 steps either way: 10.74 to 12.20 blocks. 60 % is at the edge of what moves a quad from leaning; the
    rig's draw-0 spread (1.44) is the physics' (1.46). The 14.1 of draws 4 and 8 is outside the probed range and
    NOT explained yet. Re-derivation as for the T-bone: **asked**; ruled: no bound moves until it is explained.
    Looked at (2026-12-23, two tries, then written down): the 14.1 row is ping 250 with 2 % loss only (draw 4; the
    0-loss rows at 250 read 12.18). On the server the two runs have the same pedal (60 %) from the same step, the
    pushed quad at the same height (0.367) and the same gap (2.289) all the way, yet the lossy run settles at 1.75 m/s
    (rpm 3264) and the lossless one at 1.51 (rpm 2742), both in first, for 7 s; the lossy one dipped to 0.58 m/s at
    2.5 s (an input run lost, then caught up: the car is late, mode 1, at 3.0 s and 9.5 to 10 s). So the speed it
    holds depends on its history, not on its pedal: two steady speeds for one pedal, the engine's or the contact's.
    Try 2, no network, a pushed quad and a pedal let go or floored for 6 to 60 steps at 2.3 s: one speed (3.10 to
    3.11) every time, but that bench scene is not the rig's (it settles at twice the speed), so it neither confirms
    nor clears it. Open: the same with the rig's scene exactly (the pushed car parked as `NetSimCarsTest.push` has
    it), then a physics item if it reproduces. Bar stays.
  - *The quad's group of four, "the cars that stay go there and back through the exit" 0.011 to 0.029 against 0.01
    (rows 20/250/20/250 and 250/20/250/20):* **a physics scene, not the exit.** Frame by frame (draw 3, car 1 gets
    out): from 5.5 s on, three quads on full throttle drive car 1 under car 2 against the wall; car 2's centre is
    lifted from 0.375 to 1.34 blocks and car 1 pressed down to 0.19 by 9 s. Through the exit the wedge settles by a
    few centimetres each way. A sedan has no nose lip and stays at 0.0023. Whether quads should wedge under each other
    at all is a physics question (the lip, `PhysCar.contactBoxes`): **asked**. Ruled: check the physics alone first.
    **Done (2026-12-23): the physics alone lifts it.** Four quads in one simulation, no network, the same scene (wall,
    car 2 facing the three, full throttle 2 s to 8 s): car 2 lifted to 1.20 blocks by 8.5 s (rig 1.34), car 1 pressed
    to 0.20. A physics/contact item for the physics side; goldens untouched, the bar stays.
  - *The thunderclap floored the moment the cars are placed, 16 blocks apart, ping 250/250: own car 2.1 to 4.0
    against 1.25 (draws 0, 4, 6, 9; 20/250 on draws 3 and 6, 2.1 / 2.6):* **a real defect, cause found, NOT fixed
    (two tries).** Frame by frame (draw 9, driver 1's own car): the drawn car runs on at 12 m/s 2.2 blocks past where
    its own simulation met the other car at 1.88 s, and the replay that brings it back at 1.92 s is eased out along
    the cubic: the car is drawn going BACKWARDS at up to 9.7 m/s for 0.2 s (1.6 blocks). A person sees a car bounce
    back off a head-on it never went through. Over the 10 draws the size follows when the joint simulation began on
    the server: 1.25 s → own car 0.43 to 0.50; 1.30 s → 0.3 to 1.2; 1.35 to 1.40 s → 2.1 to 4.0 (contact at about
    1.9 s; the start is gated by the links' timing, 16 echoes from hello). **Cause:** after `S_JOINT` start the
    client has nothing of the other car until the group's first state, and the group first steps only when both
    drivers' inputs since the start are in. Draw 9: started 1.42 s, start heard 1.55 s, the server's group stood
    still until 1.76 s, first state heard 1.90 s, after the contact. So a joint start costs one round trip and a
    tick before the client predicts the other car. Sedan reproduction (red, not committed: scratchpad
    `net5/joint-start-test.patch`, `aJointThatBeginsJustBeforeTheHitIsPredictedFromItsStart`: the links count as
    timed from 24 echoes, the joint begins 1.70 s, contact 1.95 s; own car 3.55 / 3.62 / 7.85 on draws 0 to 2, bar
    1.25). Tried: (1) the server sends each driver a state right with the start, every car at its last report
    (flag `JOINT_FIRST`, drawn from its own stream in the simulator): the reproduction passes (0.27 / 0.21 / 0.05) and
    most floored rows get better (the other car at 120: 0.65 → 0.47; 250: 0.81 → 0.59), but the two reports are of
    different instants and the client takes them as one: on the 20/250 row the 250 driver's car was put where it was
    a lateness ago, 1.28 against 1.25 on draw 2. (2) Only a driver whose own report is the newer gets it, the other car
    brought forward to that instant on its held input: the other driver keeps the defect (scratchpad
    `net5/joint-start-try2.patch`; it also holds a debug print in `Rig`, not for keeping). **Fixed (third try, the
    closure, ruled by the supervisor):** the start state (`JOINT_FIRST`, wire table) carries, for the other car, the
    step of the receiver's at which its state holds; `Predictor` runs that car on alone (on the input it held) up to
    the replay's start if its report is older, or brings it into the replay at that step if newer (`Body.joinAt`);
    the server runs nothing forward and sends every car exactly as its report has it. The simulator draws these from
    their own stream. `NetSimStallTest.aJointThatBeginsJustBeforeTheHitIsPredictedFromItsStart`: own car 3.55 / 3.62
    / 7.85 → 0.01 / 0.00 / 0.00 on draws 0 to 2; the 16 netcode classes hard on draws 0 to 2: 101 passed each.
    Joint groups of three and four (a car joining a running group) still wait for the group's state: not done.
    **Follow-up (option (b), ruled):** the sweep showed the fast driver's picture of the slow driver's car worse on
    "16 blocks apart, 100/100, ping 20/250" (0.33 to 0.42 → 1.14 to 1.36 on 6 draws of 10): the slow driver's last
    report was from before their pedal (input 0, 28 steps before the receiver's step), so the other car was predicted
    coasting and its picture jumped when its real inputs came. Now, while the other car's state in the start is older
    than the receiver's step, it is simulated for the receiver's own contacts but DRAWN from the snapshots
    (`Predictor.draws`, `shownHeld`) until the group's first real state, and eased from there (the newcomer's 0.5 to
    0.75 s). Draws 0, 3, 5, 7, 8: 0.32 to 0.48; the reproduction still 0.01 / 0.00 / 0.00 (own car); the 16 classes
    hard on draws 0 to 2: 101 passed each. *The sedan's draw-7 "idle driver pushed, ping 250, touching" 1.52 (bar
    1.25), traced:* the worst frame is at 8.05 s, right after the joint simulation ENDS (7.9 s), when the pusher's
    picture on the pushed driver's screen goes back to the snapshots with a 10-block ease; it is that frame both
    before and after the start fix (0.98 before), and the two pictures differ there by 9 mm. A hand-back frame that
    loses 1 to 1.5 m/s on a sub-centimetre difference: the joint END's hand-back, not the start, and listed as such
    (named miss on draw 7).
    **Sweep on fd417d2 (6 cars × draws 0 to 9, soft; 0 hard failures in all 60):** soft misses per draw (before
    287710d in brackets): sedan 0 0 0 1 1 0 0 2 0 0 (0 0 0 1 1 0 0 1 0 0); cagouille 2 3 2 2 3 2 2 2 2 2 (the same);
    thunderclap 6 5 13 12 14 13 14 19 13 16 (6 3 12 11 13 12 14 17 11 15); diplomat 3 3 4 6 4 3 3 2 6 4 (3 3 4 5 3 3
    3 2 6 4); quad 2 5 1 9 1 8 5 1 5 6 (7 9 7 14 7 14 10 7 11 11: the T-bone rule and the fence); longhauler 7 7 8 7 7
    7 7 8 7 7 (8 8 9 7 7 8 7 9 8 8). Gone: every floored-at-once own-car row of the thunderclap, the 3-blocks own-car
    rows, the longhauler's head-on without jitter. **New, NAMED (the supervisor's bar "no new soft misses" is not met;
    fallback (a) as ruled):** (1) the late-joint test itself on the thunderclap, own car 1.9 to 3.9: not the defect,
    its touch came at 1.745 s, before the late start; the test now holds its premise for every car (bfaea38, thunderclap
    0.00 / 0.00 on draws 0 and 2); (2) "its browser hung 1.4 s, then both floor it": the cars go 0.16 to 0.17 into each
    other on the server against 0.15 (quad draws 1 and 3, thunderclap 1); (3) the thunderclap's "stall when the joint
    starts on driver 1, ping 60: the other car" 1.33 / 1.33 against 1.25 (draws 3 and 6); (4) the picture going back to
    the snapshots at the END of a side touch: thunderclap draw 7 (0.52 / 2.20 / 1.66 against 0.5 / 1.5 / 1.5), diplomat
    draw 3; (5) "idle driver pushed, ping 250, touching": sedan draw 7 (1.52, traced above: the END hand-back frame),
    diplomat draw 4. (4) and (5) are the joint END's hand-back, which the start only perturbs (sub-centimetre
    differences in the picture at the hand-back frame); (2) and (3) are not traced.
    **The END hand-back, fixed (first try, 2026-12-23):** `RemoteCar.handedOver` set the playback onto the drawn
    picture but kept the playback RATE left from before the joint (the slew's 0.9 or so), so the first frame after a
    hand-back moved a tenth short: 0.324 block instead of 0.35 at 21 m/s, 1.5 m/s lost in one frame (draw 7: rate
    0.926; before the start fix 0.95, hence 0.98 then). The rate now starts at 1 at every hand-over (the slew then
    falls back as before). Sedan draw 7 "idle driver pushed" 1.52 → 0.44 (draw 0: 0.28); thunderclap draw 7's side
    touch hand-back at 250/250 and 20/250 and diplomat draws 3 and 4 (side touch, idle push) gone; the thunderclap's
    60/60 side touch 0.519 against 0.5 stays (it was there before the start fix). 16 classes hard on draws 0 to 2:
    101 passed each.
    *Item (3), the thunderclap's stall at the joint start, ping 60, traced (draw 3):* the stalled driver's car on the
    other screen is held on its snapshots (its report in the start is older), which stall with the link and are
    guessed (1.7 m/s drawn, 1.7 blocks behind the car at 8 m/s); at 2.65 s the group's first real state lets it go
    and the 0.65 s cubic from (−1.7 blocks, −6.3 m/s) opens with 63 m/s² (1.1 m/s a frame; measured 67). Before the
    start fix the same ease came at the group's first state from the same stalled picture (0.86 then). It is the
    cubic ease's first acceleration, the class of "three cars at ping 120" (ruled: a capped ease is a later, separate
    try). Named miss.
    *Item (2), the browser that hung 1.4 s, quad draw 1, first look (not finished):* the overlap is not in the judged
    way: before the start fix the server's least gap was −0.103 at 2.19 s (the judged way, as the pin's comment says);
    now it is −0.164 at 2.70 s, 0.15 s INTO the joint simulation (began 2.55 s; the hung car came in alone for 21
    steps in both), gone by 2.75 s. So the server's group meets the two cars deeper than before, from the reports it
    started from; what in the reports the start state changed is not yet found. **Second look: nothing changed in the
    physics; the measure samples it.** With and without the start state (a switch for the look, removed) the server's
    group starts from the same reports (car 1 base 261, jS0 261; car 2 base 209, jS0 230, both on full throttle) and
    steps the same inputs at the same group steps, so the two cars' path is the same, step for step. Only the wall
    time of the group's steps moves (first step at 2.70 s instead of 2.75: the inputs come sooner), and the test's
    least gap is read from the server's published states (`Rig.authority`, once per 50 ms tick), comparing whatever
    each car was published at: it catches a transient touch of the group's first steps (−0.164 at 2.70, −0.017 by
    2.75) in one timing and misses it in the other. So the pin 0.15 holds the sampling, not the physics; the deepest
    overlap step by step is what it should hold (the lean test's `deepest`). Not changed; **asked**.
    **Re-measured and re-pinned (netcode worker 6, ruled by the supervisor, 2026-12-23).** The server counts, after
    every step of a joint simulation, the deepest any two of its cars stand into each other (`CarServer.jointDeepest`,
    `Collide`'s boxes), how many steps in a row they stay deeper than `CarServer.DEEP` (0.02; `jointDeepSteps`), and how
    far a car ran alone on its way into one (`soloRan`). Frame by frame (thunderclap, draw 2): the hung car's last report
    is step 207; it runs alone 20 steps (inside the 30-step bound: its link's lateness) on full pedal from 1.6 to 3.6
    m/s, 0.42 block, through the car it joins, which its own simulation does not hold; the first group step finds the
    two 0.24 into each other, and the contact pushes them out in 4 steps (0.24, 0.12, 0.065, 0.037, 0.024). The size is
    the solo run, by design. With no network two cars pressed nose to nose rest 0.0112 to 0.0119 into each other (all
    six launch cars, the second pedal 4 steps early to 4 late), and so does the honest rig (no hang). The test now holds
    (`aCarComesIntoAJointSimulationAloneOnlyForItsLinksLateness`): in the joint simulation, step by step, no deeper than
    the hung car ran alone + 0.012 (measured 0.4 to 0.6 of the run), out of each other within 6 steps (measured worst 5,
    + 1); before it (the judged way, where the server never steps the two together) the published states compared at
    the instants their steps stand for, pin 0.15 as before. Worst of 10 draws, old measure (published states at the
    same tick, whole run) → new (in the joint, step by step) / ran alone / steps deeper / judged way: sedan 0.116 →
    0.140 / 0.233 / 4 / 0.116; quad 0.186 → 0.185 / 0.382 / 5 / 0.090; thunderclap 0.202 → 0.240 / 0.451 / 5 / 0.103;
    cagouille 0.110 → 0.075 / 0.199 / 3 / 0.108; diplomat 0.117 → 0.100 / 0.259 / 4 / 0.118; longhauler 0.109 →
    0.112 / 0.265 / 4 / 0.010. 60 of 60 pass (the old pin missed quad draws 1, 3, 9 and thunderclap 1, 5, 8). The
    test prints a `HUNG` line per run.
    **A measurement defect behind it, fixed:** the lean, stall and group tests read "deepest into each other" from the
    server's cars once every 10 ms while both were joint, and `leastGap` from the states published at the same tick.
    Both put a car still running alone into the group, or a report that came late, beside the other car at another
    instant: the sampled deepest read 0.42 where the steps say 0.24 (thunderclap draw 2), and missed touches of a few
    steps elsewhere. `deepest` is now `jointDeepest`; `leastGap` puts each state at the instant its step stands for (the
    group's clock in a joint simulation, else when the driver's client ran it: the server's own estimate, `ranAt`, is
    a hang's lateness off after a browser hung, 0.44 s here). What moved (sedan draw 0, before → after): leaning, side
    touch 0.015 → 0.016; endings with a wall 0.013-0.014 → 0.015-0.016 (bar 0.05); stall table, 20 / 250 nose to nose
    0.012 → 0.084 (bar 0.5); groups 0.017-0.109 → 0.051-0.118 (bar 0.5); "car clock × 1.5" into each other 0.04 → 0.01
    (bar 0.1). No row crosses its bar on sedan draws 0 to 2, quad draw 1, thunderclap draw 2.
  - *The cagouille's 2 to 3 soft misses on every draw (netcode worker 5, first look):* two rows, every draw: (a) the
    honest drive's jerk ratio at every clean ping (1.6 to 1.9 against 1.25) and (b) "the driver's sendings held for
    2 s: a watcher never sees the car jump" (1.7). (a) The drawn path's RMS jerk is about 210 at every ping (sedan 64
    to 129, diplomat 52) against a true 116 to 131: the picture is rougher, not the car smoother. By second of the run
    (ping 20, draw 0) the excess is almost all in 19 to 24 s, after the cagouille's wall hit at 18.08 s (the sedan's
    wall comes at 23.39 s, near the end of the run): what the watcher draws while the small car is against or coming
    off the wall, outside the 0.12 s the hit itself is left out for. Not traced further; (b) not looked at. Next: the
    frames 18.2 to 21 s, drawn against true.
    **Netcode worker 6, frame by frame (2026-12-23).** (b) *A real defect, fixed (`RemoteCar.snap`), every car.* At the
    end of the 2 s the server's rate correction arrives at the watcher as a server snapshot of a new track at step 841
    (7.008 s on the car's clock) while the picture plays 7.30 s on the stand-in line. Such a snapshot is a cut: the
    picture is meant to run on along the old line and blend over when it reaches the cut. But the old line from step
    841 on is dropped first (a new track supersedes it), so the picture was already past the newest snapshot: in one
    frame it went from the old line (z 94.12) to a guess run on 0.3 s from the corrected state (z 96.17), 2.0 blocks
    at 19 m/s with no blend. A cut behind the picture is now blended over at once, as any rewrite. The watcher's worst
    frame after 2 s of held sendings (`aStallUnderTheTakeoverCostsAtMostOneCorrection`, draw 0): sedan 1.01 → 0.015,
    cagouille 1.73 → 0.016, longhauler 2.08 → 0.020, quad 1.33 → 0.013, thunderclap 0.73 → 0.024, diplomat 0.87 →
    0.016 (bar 1.5, not moved). 16 classes in hard mode, draws 0 to 2: 101 passed each.
    **Bar tightened 1.5 → 0.045 (ruled):** 6 cars × 10 draws × 8 rows at four decimals: worst thunderclap 0.0341
    (longhauler 0.0265, diplomat 0.0242, sedan 0.0237, cagouille 0.0229, quad 0.0177; both-ways rows at most 0.0034),
    every worst on a "sendings only" row; worst + a quarter = 0.0426. Frame by frame what is left is the eased rate
    change after the hold (the cut itself is blended at once), a few hundredths of a block in one frame.
    (a) *Not a visible defect; a limit of the cubic, asked.* After its wall hit at 18.08 s the cagouille slides along
    the arena wall at 3 m/s with the pedal down until 23 s (the sedan hits its wall at 23.39 s, as the pedal lifts, so
    it never drives pressed against one). Pressed against the wall, the body's velocity into it (0.43 to 0.51 m/s) is
    not its motion (0.33 m/s: the contact pushes it back every step). The picture draws a cubic through each pair of
    snapshots' positions AND velocities, so between two snapshots it bulges by (va + vb − 2 Δp / span) × span / 8,
    about 1.5 mm, at the snapshot rate: frame Δv alternating +0.08 / −0.10 / 0 m/s every three frames (20 Hz), 0.014
    block from the true line throughout. Its RMS jerk is about 500 against a true 10 from 19.5 to 22.5 s, and that
    alone makes the whole drive's ratio 1.87 (by second: 0.9 to 1.7 before the wall, 42 to 77 against it). Nobody can
    see 1.5 mm. Options: leave it a listed miss with this reason; leave frames out of the jerk ratio while the true car
    is in contact with a wall (as hits are); or take the cubic's end velocities from the positions when a snapshot's
    velocity and its displacement disagree (every car, every sweep again).
    **Ruled (2): built.** On a clean link the honest drive's jerk ratio leaves out the frames in which the true car is
    pressed against a wall (a body corner within 0.1 block of an arena wall face, `NetSimTest.atWall`), and those
    frames get measures of their own that fit them (`Rig.compare`, the table's last column), each held to the worst
    of six cars × 10 draws and a quarter: the picture's distance from the true line (clean 0.044 → bar 0.055; lossy
    1.00 → 1.25; ping 250 with 5 % loss 1.61 → 2.0) and a frame's velocity change against the true one (0.124, the
    ripple → 0.16; 2.31 → 2.9; 5.57 → 7.0), bumps against the wall apart (a true change over 0.25 m/s in a frame,
    `Rig.WALL_BUMP`, within 0.12 s: those are the frame Δv excess's, which may land a frame sooner or later; a 1.5 m/s
    thunderclap bump read 1.18 there). **Not on lossy links:** left out there too, the ratio went UP everywhere (sedan
    ping 250 with 2 % loss 2.86 → 19.6, ping 60 with 5 % 1.59 → 3.81): the sedan's bounce off its wall at 23.4 s is
    big true jerk the picture follows, and it diluted the blends' excess that the lossy bars (3.65, 10.5, 46) were set
    on. So a lossy row keeps those frames in its ratio, as its bars were derived. Clean rows, worst of 10 draws with
    the frames in → out: cagouille 1.77 to 6.19 → 1.03 to 1.20 (every clean miss gone), thunderclap 1.32 to 2.14 →
    1.00 to 1.29 (its clean jerk misses gone: the same ripple, against walls it scrapes at 12 to 17 s), sedan 0.31 to
    1.22 → 0.98 to 1.23, diplomat, longhauler, quad within 0.15 either way. The 6 × 10 honest-drive runs: no soft
    miss that was not there before; the cagouille's lossy jerk misses (with the frames in, as before) stay listed.
    Why the lossy rows keep them (supervisor, accepted): without the bounce the ratio's denominator collapses, so the
    lossy bars keep their meaning only with those frames in.
  - *The longhauler's "pushed along" (60 % from leaning into a parked longhauler, 0.206 to 0.216 blocks in 10 s on
    every draw and every ping, bar > 0.3; netcode worker 6):* **the physics, not the network.** No network, the same
    two trucks, 60 % from 1 to 11 s, the parked one on its handbrake: 0.205 to 0.209 (pedal 0 to 60 steps after it
    settled). At 70 % it shoves it 33 to 34 blocks, at 100 % 42 to 44 (the sedan at 60 %: 69 to 76; the quad: 24 to
    25). So 60 % sits under what moves a parked truck's locked wheels; the rig gives the physics' number at every ping.
    The bar was made for the sedan. **Ruled and built:** a pack car's push distance is held to the physics alone
    (`NetSimCarsTest.pushAloneRange`: the same scene, the pedal 12 steps early to 12 late, the parked car with nothing
    pressed as the server has it; the rig within that range + 3 % + 0.3, the network may not widen it); the sedan
    keeps > 0.3. All five pack cars pass it on draws 0 and 3 at every ping (the quad's and thunderclap's "same push
    at every ping" misses are separate and stay listed). Whether 60 % should move a parked truck: physics list.
    **Open (sweep at b2a18524, 6 cars × 10 draws):** the row misses on the 250 ms, 2 % rows only, the same network
    numbers as N5's fd417d2 sweep (old behaviour newly held): quad 60 % leaning 14.08 / 14.14 (physics 10.71-12.10,
    draws 4, 8); thunderclap 60 % leaning 4.34 (physics 0.955-0.988, draws 4, 6, 8), 8 blocks back 74.16 at 60 %
    (76.96-77.07) and 143.66 at 100 % (138.27-138.85). These are the "same push at every ping" spread (0.71 to 4.34 on
    those draws), a push near the parking brake's grip. Soft red, named, not loosened. **Cause found and ruled
    (option 3):** with no network at all the thunderclap's 60 % push moves its parked twin 0.83 to 49.7 blocks over a
    gap 0-5 cm wider × the pedal ±24 steps (357 runs; clusters near 1, 4.3 and 30-50). A trace of draw 4 against draw 0
    shows the same pusher, the latch held, no correction or replayed contact: the pair settles at 0.50 m/s, where the
    empty car's coast brake (`speed >= 0.5`) steps on and off (applied brake 0.06 ↔ 0): a run falls through it and
    stops, or catches on it and crawls on. The row's reference is now that widened sample (`pushAloneRange`, pack cars
    only: soft sweeps, never the gradle gate, which runs the sedan); a tight range (most ≤ 2 × least + 1 block) is a bar
    (+ 3 % + 0.3), a loose one is **knife-edge physics**, reported (PUSHALONE / PUSHKNIFE lines), not a bar, and so is
    its "same push at every ping". Knife-edge rows (draws 4 and 8 checked, the range does not depend on the draw):
    thunderclap 60 % leaning (0.83-49.7), cagouille 60 % leaning (4.54-35.9); cause: the empty car's coast brake steps
    in at 0.5 m/s. Every other pack-car row is tight and passes (thunderclap 74.16 / 143.66 now inside 74.9-77.3 /
    137.9-144.9). A pack car's tight row holds "the same push at every ping" to the same physics-alone range (+ 3 %
    + 0.3; ruled): the quad's 11.05 to 14.1 at 60 % leaning against 10.71-13.84 passes (that spread is the physics'
    own, wider than the sedan's 5 %). **Physics list:** the coast brake as a smooth fade instead of a
    step at 0.5 m/s (not now: physics goldens change only by the owner's decision). Also open, not netcode:
    NetSimStallTest's late-joint premise ("it begins just before the touch", bfaea38b) misses for the quad, cagouille
    and longhauler (touch 0.48-0.55 s after the start; the loop only moves the pedals later), the same at 3621d94b.
    **Fixed (test only, premise check unchanged):** a slow car's two cars stand a block closer per try (earlier pedals
    move nothing: the driver is set at 0.6 s; from 0 s the cagouille touched only 0.05 s sooner). Quad 1, cagouille
    1-2, longhauler 1-2 blocks closer; every car meets the premise on draws 0 and 4; the sedan's scene is unchanged.
  - *The 5 s dead line in a browser (the driving-client worker's protocol-6 build, site cars-p6, 16.5 m/s, W held)
    against the simulator's row (5.0 s, 16.7 m/s, pedal held):* during the stall the picture at most 1.4 blocks from
    the server's car (simulator 2.28 after the first second; bar 5); once back, furthest behind 1.3 (simulator 1.49 at
    the server's step; bar 2.5); 6 corrections received, 1 that moved the picture (simulator: 1 and 5 that change
    nothing); together again 0.3 block after 0.35 s, 0.0 after 0.7 s (simulator 0.000 a second on). The browser is
    within the simulator's numbers everywhere: no gap to close.
- **What the beat did to the draws, looked at frame by frame (netcode worker 4, 2026-12-23).** Every simulated
  network of a run draws from one random sequence, so four more messages a second to each driver moved every draw
  of every table: the 10 draws after protocol 6 are 10 other networks. Checked by sending the beat outside the drawn
  network (the draws are then the ones from before; a test hook, not kept): the mirror itself explains none of the
  cells below (with `Predictor.heard` never called they read the same).
  - *"No visible kink" 1.97 / 2.63 / 2.55:* a defect of the watcher's passing-over rule, fixed (see "A watcher's
    picture through another driver's stall").
  - *Ping 250, loss 2 %: frame Δv excess 21.6, jerk ratio 42.2 (draw 4):* a defect older than the beat, fixed. The car
    scrapes along the arena wall after the hit; the watcher's stream stalls and the picture guesses along the wall
    (blocked axis ended, the other goes on). The guess is worked out anew each frame in arcs; where the blocked axis
    ended depended on where an arc began, and once the arcs stop growing by a whole frame (the guess eases out after
    0.25 s) the car was drawn 0.13 block back and 0.27 forward in two frames (7.7 m/s back, 16.4 forward). The
    blocked axis now ends where the nose meets the wall (`GuessTest.againstAWallTheGuessDoesNotTwitchSideways`: 60,
    144 and 30 fps). After: 1.02 / 2.71 on that draw.
  - *The mirror on a slow line (worker 3's suspicion):* true, and small. At ping 250 one lost packet holds the
    server's word for up to 0.70 s; the client took 0.6 s for a dead line and lifted the pedal: 8 to 34 steps in the
    25 s drive at 2 and 5 % loss, each a tenth of a second of coasting nobody asked for. Not what moved the cells
    (draw 4 has 0 such steps). Fixed with the round trip in the beat
    (`NetSimStallTest.oneLostPacketNeverLiftsAnHonestDriversPedal`, 26 phases of a held word at five pings).
  - *The cells that were draw shifts and nothing else* (the stall table's clean row at ping 250, own car 1.065; "3
    blocks apart, ping 120 / 120, the other car on the second driver's screen" 0.504 / 0.527; "3 blocks apart, ping
    250 / 250, own car, second driver" 2.264, for which the bound was moved to 2.75; after the fixes also ping 250
    with 5 % loss, off the true line p95 0.350 against 0.3): each looked at frame by frame and found to be a known
    event of its table on another network (a replay of 0.5 to 1 block when the other driver's pedal arrives a ping
    late, a car eased from its late line onto the joint simulation's as it arrives; the joint simulation beginning
    one server tick later by the jitter of one report). **The beat now draws from its own stream ("Seeds"), the
    networks are the ones from before protocol 6, and on the 10 draws:** the stall table has no miss; 3 blocks apart
    at 120 / 120, the other car at most 0.46; at 250 / 250, own car at most 1.71 (draw 5): **the bound is 2.25
    again**; ping 250 with 2 % loss: jerk ratio at most 2.85, frame Δv excess 5.75 (listed 10.5 / 6); with 5 %:
    14.6, 22.8, off the true line p95 0.185 (listed 46 / 26 / 0.3). What a Δv of 5 to 23 there is: on the straight
    at 26.7 m/s the stream stalls for longer than the guess runs on; the picture eases down, the news comes, and a
    blend takes at most 12 m/s of speed difference (`Blend.maxVel`), so the drawn speed rises 5.5 m/s and more in
    one frame.
  - *Over on the old networks, NOT examined frame by frame, for the supervisor:* the modified client that fakes a
    slow link (`aFakedSlowLinkKeepsOldValuesOnlyBriefly`, 0.45 s): further than an honest driver per governor ramp
    6.97 blocks on draw 3 and 1.79 on draw 7 against 1 (−46 to −2 on the other eight draws; −6.6 and −11.6 on
    draws 3 and 7 while the beat shared the links' stream). Not the client's mirror and not the round trip in the
    beat: the same 6.97 and 1.79 with the client ignoring the beat altogether (tried). So the server's side of
    protocol 6, or the beat holding the stream's order on those draws; which, is not known. And "3 cars, ping 120,
    car 3 on driver 2's screen" 1.267 against the 1.25 it is held to (draw 4): the listed miss from before the
    beat, back with its network.
- **Not examined (handed on by netcode worker 3, 2026-12-23; nothing below was looked at frame by frame):** the
  thunderclap's cells (a clock × 1.5 cheat 0.10 into the other car on draws 1 and 3; the hang test 0.21 against the
  0.15 pin on draw 5; clean-link frame Δv 0.52 to 1.03 and jerk 1.3 to 2.1; floored at once, own car up to 4.03;
  the ping-250 stall rows 1.0 to 1.6); the quad's (the T-bone "same at every ping" on all 10 draws, the fence on 9,
  the same push 11.05 against 12.5 to 14.1, the 4-car group exit 0.011 to 0.029 against 0.01); the sedan's three
  cars at ping 120, 1.267 against 1.25 (draw 4); `twoPairsMeet` 6.48 at torque 1.45 (not reproduced; on protocol 6
  not one miss in 6 cars × 10 draws, netcode worker 4's sweep and worker 5's: nothing left to look at). Those numbers
  are from the sweeps before protocol 6. The real-server test for a driver getting out of a group of three is
  written (`qol/test_cars.py::test_a_driver_who_gets_out_of_a_group_of_three_leaves_the_car_in_it`). `CarBot` (the
  plugin's test bot) does not call `Predictor.heard` / `beat`: the mirror is off for it, and it drives through a
  takeover as before.
- **A creeping car pushes an unbraked car along, on purpose.** An automatic in gear creeps until its driver brakes
  (0.98 m/s the quad, 1.12 the cagouille, 1.2 to 1.27 the sedan), and a driver with no pedal down only holds against
  a slope, so the two go on at walking pace until either driver brakes
  (`NetSimGroupTest.aCreepingCarPushesAnUnbrakedCarAlongAndEitherDriversBrakeStopsBoth`).
- The cells listed as missed (ping 250 with loss; pings of 250 in a pair or a group): documented limits, each held
  to a bound set from the worst of 10 draws ("Seeds").
- **Pushing a parked car changed with core e1d8cef / 64e9622:** an empty car at rest is parked for good (a latch in its
  exact state) and slides on locked wheels when shoved: 60 % from a lean now moves it 29 blocks in 10 s (108 before,
  when a shove past 1 m/s let it roll free), 100 % 83; from 8 blocks back 72 and 105. Same at every ping.
- **Two driven cars meeting, what is left of the ping:** one cell misses its bar (3 blocks apart, both pings 250:
  1.06 m/s in one frame on the first driver's own car, bar 1.0). The other car's launch reaches a screen a ping late
  and is folded in at once: the pusher's car on an idle pushed driver's screen takes up to 0.7 / 1.7 / 2.1 m/s in a
  frame at ping 60 / 120 / 250, once, at the launch. The 3.3 m/s jolt of a crash at speed at ping 250 is gone (the
  pair is joined early enough now: 1.1 at most).
- **Out of a T-bone the other car's picture twitched** on the core before e447208: up to 1.8 m/s in a frame on the
  hit driver's screen when the pusher drove on past and its car went back to the snapshot picture. Measured again on
  core 21b11df (the T-bone lock is gone: a car at 100 % shoves a braked car 60 blocks sideways and they part):
  0.11 to 0.23 m/s up to ping 120 and 0.82 at 20 / 250. Two causes went: the lock itself, and the order of the end
  of a joint simulation and the snapshot the picture starts again from (the snapshot came first, was taken for the
  time before, and the picture waited a ping for the next one). Bar now 0.5 up to ping 120 and 1.25 with a 250 link.
  The row with the other car on its pedal (100 % into the side of a car on 60 %) stays pressed for the whole run.
- **The same result at every ping, as far as the physics is the same.** From rest, without jitter, the results are
  the same to the last digit at every ping (`noJitterNoDifference`, bound 1e-9; pedals at 8 s). With jitter the two
  pedals reach the one simulation a step or two apart (each lands on its driver's frame, the clocks are lined up
  within a step), and the result is one the physics gives for pedals that far apart: nose to nose on 100 % against
  60 %, 28.8 to 29.4 blocks over the pings, where the two cars alone give 28.2 to 30.6 for pedals up to 4 steps
  apart. A car is still settling on its springs for about 2 s after it appears; pedals pressed inside that give
  results that differ by ping in the same way (the row "Floored the moment the car is placed": no corrections).
- **Floored 0.2 s after both drivers appeared, at ping 250:** the two links are timed 1.2 s after hello, so a joint
  simulation begins 0.7 s after the pedals; a head-on from 16 blocks is joined 0.8 s before the impact. Own car up
  to 1.25 m/s in a frame (bar for that row). Before the fix it was judged as a hit.
- **A touch, what is left.** A touch is believed only where the server's own cars are in contact and only for what
  that contact can give (see "A claimed touch"). Still the driver's word inside that bound: how the
  speed the contact can give is split between the two cars, and its direction. The 1.5 s in which a driver may go on naming a pushed car
  the server took back are held to the same bound, against that car.
- **The end of a joint simulation, when a driver gets out (protocol 5, done 2026-12-22).** The joint runs behind the
  faster driver's own clock by the slower one's lateness (26 steps at pings 20 / 250). Until protocol 5 `JOINT_END`
  carried that driver's own state only: its client replayed those steps with nothing in front of its car, a car leaning
  on the other (two automatics creeping nose to nose when the other driver gets out) sprang 6 cm into the other's
  place, reported it (accepted inside a touch's bound) and was put back when the emptied car arrived as a pushed car.
  A rider saw 0.35 to 0.55 m/s in a frame with the sedan, 1.5 with the quad, 1.1 with the thunderclap.
  - *What was built.* When `setDriver(car, 0)` finds the car in a joint pair, the server switches its engine off,
    ends the joint, and makes the emptied car the remaining driver's **pushed car at the joint's last step**
    (`CarServer.leaveJoint` / `left`, counted in `jointsHanded`): the `JOINT_END` to that driver names it (id, step,
    the input it holds, exact state) and no `S_TOW` follows. The client (`Predictor.joint0`, the END branch) keeps
    that body, loads both states at the message's step and replays to its present as a pushing group, and its next
    report carries the car from its first step, so the server re-simulates the report with it, as any push.
    Conditions as for a tow (the driver watches the car, has room for a pushed car); otherwise the END names nothing
    and all is as before.
  - *Tried first and taken back:* the plan's sketch (the END names every other car, the client replays with them and
    then drops them). It made every ping worse (the rider's car 0.39 to 0.96 at equal pings): the server re-simulates
    the first report after the end with the car alone and keeps its own result, so the spring moved from the client
    to the server. The replay and the re-simulation have to hold the same cars, which is what a pushed car is.
  - *Numbers* (`NetSimLeanTest.endingsWithARiderAndAWall`, the creeping ending, the rider's car, frame Δv excess,
    worst of 10 draws, physics 1f7abcd for draw 0 and faf5070 for the other draws' pack cars): at pings 20 / 250 the
    sedan 0.09 (was 0.55), quad 0.15 (was 1.50), thunderclap 0.12 (was 1.10), longhauler 0.09, cagouille 0.06,
    diplomat 0.13. At equal pings the same row measures up to 0.13 (sedan), 0.22 (quad), 0.28 (thunderclap), 0.14
    (longhauler), 0.06 (cagouille), 0.20 (diplomat) over the draws: draw 0's 0.05 was not the class's worst. The
    first car on the server moves 0.007 block through the end (its creep; bar 0.01; the spring was 0.058).
    `CREEP_END` is 0.15 for the sedan (from the 0.61 pin) and 0.3 for the pack cars. What is left is the car's line
    changing hands on a watcher's screen (joint → the driver's reports), at every ping.
  - *Not covered:* a group of three or four where one driver gets out: the others stay one simulation and the emptied
    car is outside it (judged the older way) until the group ends. Not measured.
- **The cause of one refused state is not found.** On the server worker's Paper run a driven quad set on its roof by
  the pose hook was refused by its bot ("not a state this car can be in"). Not reproduced in `OverturnedTest` or in
  400 random drops; the client now leaves the seat instead of throwing and both sides keep the bytes
  (`Predictor.refusedExact`, `CarServer.lastUnsound`) for the next time.
- **A hand-over that comes after the bumpers** (a link silent for over half a second right before contact): the car
  meets the parked car as a wall, then pushes it from a standstill. Counted in the pushing table.
- **More than four driven cars in one pile:** a joint simulation holds up to four (`Net.JOINT_MAX`); a fifth is judged
  the older way against each of them, as a third was against a pair until 2026-12-22 (0 corrections, the group stays
  one simulation, a hit with a short shudder on the group's own screens: 0.8 to 1.6 m/s in 4 to 5 frames). Four was
  the supervisor's cap; the cost per tick is in "What a group of four costs the server".
- **Another driver's hard pedal change inside a group** shows on the others' screens a ping late: braking from full
  throttle at speed in a moving pile is 0.5 to 1.4 m/s of frame Δv on the other screens up to ping 120 and 2.2 at
  250 (pair bars: 0.5 / 1.25; listed under "Cells that miss their bar (groups)"). Nobody's own car is touched by it
  beyond its own bar. Not tried: sending pedal changes outside the 20 Hz cadence to the other members.
- **A car coming into a joint simulation is eased from its late picture to the present** over 0.5 to 0.75 s on the
  other screens (longer for a picture further behind). Up to 0.5 to 1.0 m/s of frame Δv for a car arriving at
  21 m/s at ping 60 to 120. A longer ease is gentler but a car still easing when it hits is drawn short of what it
  hits, so 0.75 s is the cap.
- After a joint ends with one client sending in 700 ms bursts, the server's car for that client is up to 700 ms
  old and the two server positions are not of one instant (up to 4.8 blocks "inside each other" on paper at
  19 m/s); hits there are judged against the old position.
- The joint simulation waits up to 400 ms for a driver's inputs (up to 1 s while nobody can be reached): with one driver's line stalled longer, the steps in
  between run on that driver's last input (counted: `jointLateSteps`), and that driver gets a replay when it is back.
- A pushed car someone gets into, that a third car hits, or whose server-owned values change, is taken back at once;
  reports still naming it are taken like a touch (limits, not re-simulation) until one comes without it.
- A report is 330 to 380 bytes (6 to 7 kB/s per driver, about twice that while pushing a car); the server-owned fields
  in it are not needed and could go.
- First seconds after a car appears on a jittery link: short guesses until that link's lateness is known.
- Not run in a browser yet: the determinism of the core in TeaVM/WasmGC is A's wave-2 check; everything here rests on it.
- Outcomes on stairs are sensitive to timing (the same script reaches different heights on different links, every one
  of them with 0 corrections): the physics is chaotic there, not the netcode.
- Protocol version 6 (2: the survival layer's messages; 3: `C_INPUT`, `S_JOINT`, `C_TIME`, `S_TIME`; 4: `S_JOINT` names up to three other cars, the pushed-driver messages 5, 14, 15 are gone, core 21b11df; the core moved on to faf5070 and the survival layer added the odometer to `S_ADD` before anything was deployed, still 4; 5: the end of a joint hands over the emptied car, and the core is 1f7abcd; 6: `S_BEAT`, and the uncovered steps of a report that answers a takeover are run as the server's braking. An older client ignores a message it does not know, but 6 is not optional: a client that counts on the beat would take a quiet road under an older server for a dead line and brake, a client without it never has its car back after a takeover, and what a report computes has changed). **The version must match** (`C_HELLO`): a client with another one (a browser
  still running the cached client from before a deploy) gets no car message at all, nothing it sends is read, it can
  drive nothing, and it is told once per connection (`Host.outdated` → `CarNet.Rules.mismatched`, where the survival layer says its
  line `car-client-mismatch` and logs). Cars are plain entities for it until it reloads. Bump `Net.VERSION` with every
  change to the wire or to what a step computes (the core's goldens changing is such a change). Client → server 4 and server → client 10, 11 are the survival layer's.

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

### The pusher's picture of a car it hands back

A moment ago the pushed car was on the pusher's bumper in the present; as a picture it is a playback delay in the
past, which is inside the pusher's own car. So after `RemoteCar.handedBack` the playback goes onto the real line with
the first snapshot (one blend, no long run of guesses), and until that line is clear of our car (`clearing()`): our
car does not collide with the picture (the car is ahead of it; a real hit is the server's to judge from the true
states), and `Predictor.keepOff` draws it no deeper than touching us, easing onto its own speed when it comes free.

(An older way to push a car whose driver sat in it with no pedal down handed that car to the pusher's client:
`S_PUSHED` 14, `S_WHEEL` 15, `C_WHEEL` 5, class `Towed`. It made the pushed driver steer through a ping and a half of
lag, was superseded by the joint simulation below and is deleted since 2026-12-22; the three ids stay unused.)

### The others in the present (`S_CLOCKS`, 2026-12-30)

**What was wrong.** Another driver's car was drawn from its snapshots: where it was a trip and a half ago. With both at
300 ms that is 0.45 s, 13 to 16 blocks at racing speed, on both screens at once: each saw the other behind. Every time
the two came close enough for one simulation (`S_JOINT`) the picture was pulled from that past to the present, and back
when they parted: the car shot forward, dropped back and shot forward again. On top, one's own car bumped into the late
picture and was put right by the server. Not the line: with the joint simulation and that bump switched off, the same
lines gave no corrections at all.

**Now a driver sees the other cars where they are now**, all the time, so there is nothing to pull when they meet.
- The server says at which step each car is (`S_CLOCKS`), from the middle of the last trip times. The quickest ones, as used
  everywhere else, were up to 34 ms wrong here: a block.
- `RemoteCar` runs the newest snapshot on to that step, along the way the car was going (`Trails`: the road others
  drove, walls and ground by ray), never further than the news allows: old news fades to a stop.
- Every piece of news corrects the guess. `Settle` works the difference off softly: small news softly, sideways faster than
  lengthways (nobody takes that for a boost), and it doesn't carry on with the old sideways speed in a bend.
- **A guess can block, never push.** It isn't drawn inside our own car (`standOff`), and only what the server says moves our car.
- Changing hands (driver, stand-in, parked, pushed, one simulation) eases from the pose last drawn. After a line that hung for a
  second the car is caught up at 22 m/s at most.
- Not known (an old server, the first second, a passenger or somebody on foot): the snapshots' past, as before.

**A lying clock.** The clocks move pictures. Finish times come from arrivals only (`serverMs`), the slipstream from
the server's own poses. RacePresentTest: a client that claims 0.4 s more finishes no earlier, and gains nothing door to door.
Known, and older than this: held-back echoes line that car up earlier in the joint simulation (`ranAt`), and behind another car that was worth 6 %
more slipstream over ten races (level x seconds). It looks like a slow line, so it isn't fought; `S_CLOCKS` adds nothing to it.

**Nobody near, nobody shoved (2026-12-30).** At 300 ms the joint simulation begins some 18 blocks apart (the look-ahead plus what a pedal can add), and one lost
packet made the far driver's keys later than `shoveWaitMs`: the server went on with the old ones and their car was moved by up to 6 blocks with nobody near it (23 times in
50 races half a second apart, 0 now). While no other car can have reached this one since the last steps we have (`CarServer.alone`), it waits up to `shoveRoomMs` 1000 for
them, on the way into the joint too. Meanwhile whoever watches hears a stand-in on the keys we have (`standIn`, `SNAP_GUESS`), void when the driver
speaks, and nobody leaves the waiting group; without these two a car whose line had died rolled back at 9 m/s on the others' screens. A driver unheard of for
longer than that is waited for no more. In reach nothing changed: side by side at 20/300 about one such move a race, as before (82 in 80 races, 76 before the change). Holding packets back on purpose brings no more
A driver unheard of for 2.5 s is stopped by the server (`takeoverMs`). The watcher's guess knows that moment (`RemoteCar.TAKEOVER`, `RunOn.stops`) and brakes with it; before, a car seen at
ping 300 was drawn 10 blocks too far and rolled back for four seconds (PresentHandoverTest#aCarTheServerStopsDoesNotRollBack).
slipstream than driving honestly, no earlier clock, and moves nobody (`holdingPacketsBackGainsNothing`); a line that dies stops its car as before (`aDeadLineStopsItsCarAsBefore`,
one draw of six 0.45 s later). **Known:** a guess at 300 ms can touch us where the real car doesn't: usually under 0.1 blocks deep, once 1.9 (three blocks apart in a bend).

**Known, as before:** a driver changing on a rolling car while a packet is lost, at 300 ms: one jolt of 16 m/s in the watcher's picture. And while a
driver's own line hangs, the server drives on with their last keys: whoever watches sees that, up to 13 blocks off after 0.75 s of braking, then
the car eases back over about 3 s.

**What stays.** Nobody can know what the other does in the last third of a second: after a sudden brake or turn the car is
drawn wrong and eases back. RaceScene measures an ideal guess beside ours. Numbers: `wave1-notes/car-lag.md`; the bars are
`RacePresentTest` and `PresentHandoverTest`.

### Two driven cars meeting (`S_JOINT`, `C_INPUT`: one simulation on the server, both clients predict it)

Two cars that both have a driver: a shoving match, a friend pushing a friend's car with the friend in it, a head-on.
The judged way (each client owns its car and meets the other as a late picture, the server rules on the hit) cannot
hold a steady contact: from ping 60 it shoved in jolts, drifted the wrong way and corrected both. So whenever two
driven cars meet, the two become **one simulation on the server**, and each client predicts that same simulation.

1. **When: every meeting, at any speed.** Two driven cars (neither pushing nor pushed, no correction open, each
   driver's step clock known: `shoveReports` 20 reports, which a new driver sends in its first second even standing
   still, and `shoveEchoes` 16 answers to `S_TIME`) whose hulls are within `shoveMargin` 0.25 of each other at one
   instant, or on course to be within it soon, for `shoveMs` 100. "Soon" is `shoveLook` 0.9 s, plus the age of their
   last reports, plus a round trip and a half of the slower driver (the start out, the first inputs back, the first
   states out); their paths are taken straight at today's speed, looked at every block of the way, with
   `shoveAccel` 12 m/s² of room for a pedal going down meanwhile. So both clients have the pair, and the other car's
   picture has eased from its past into the present, before the bumpers meet, also from a standing start 16 blocks
   apart at ping 250. The two last reports are of different ages, so the older car is carried on to the newer one's
   instant before measuring. It starts while both stand idle too, and before a crash rather than after it: tried
   first with "the first impact stays a judged hit, then join"; that never settled from ping 60 up (the bounce and the
   corrections kept splitting them), so the hit itself is inside the one simulation now.
2. **Start, with nothing guessed.** Each car starts from its last accepted report, bit for bit. The car whose report
   is older first runs alone, on its own driver's inputs, up to the other's instant. When a client ran a step is known from our own echo, not from the
   game's ping (an average in whole ticks, refreshed every 15 s): the quickest of its last 64 reports arrived one
   quickest trip after its step, and the quickest trip is half the quickest of the last 32 `S_TIME` round trips.
   Measured: the two clocks are lined up within a step (8 ms) at every ping pair; without jitter every result is the
   same at every ping (`noJitterNoDifference`).
   Both get `S_JOINT` start (new epoch) and from then send `C_INPUT`: the inputs of every step since that report, no
   state. A `C_STATE` for a car in a joint simulation is dropped unread.
3. **The server steps the pair** (`Push`, the core's `CarPair`; the lower car id first, everywhere) when it has both
   drivers' inputs for the step: every driver's input bites at exactly the step its client used it. It never runs
   more than 50 ms ahead of real time and waits for a late driver at most `shoveWaitMs` 400 behind it (and not before
   the start has reached both and their first inputs are back), then carries on with that driver's last input, which
   coasts after `holdInputMs` 500. After every tick's steps each driver gets `S_JOINT`: both cars' exact states at one
   step, and the other's inputs known beyond it; watchers and riders get ordinary snapshots of both cars. Two cars
   standing pressed together with nothing changing are sent four times a second, the states once a second; the step
   that brings them to rest goes to the watchers at once, like every moving one (until 2026-12-24 a pair that stopped
   in one step, as the joint contact solve stops a heavy pair at a wall, went quiet with a moving frame as its last
   word: every watcher drew the cars driving on for 250 ms and then snapping back; longhauler rider 0.50-0.55 m/s
   against 0.5 and, at 20 / 250, 0.48-0.50 against `CREEP_END` 0.16, now 0.003-0.154 on seed 2; P3,
   `CarServer.shoving`, `Joint.saidQuiet`). The drivers' states keep their once a second: they predict the stop
   themselves, and an extra state there restarted their replays (tried: a longhauler's own car 1.88 m/s at ping 250
   as a third car came in, seed 0).
4. **Each client keeps driving in the present.** Its `Predictor` simulates both cars, its own inputs at once and
   the other's last known. For every `S_JOINT` it compares the server's two states with what it had predicted for
   that step (a hash of the exact bytes, kept per step): equal, and the other's inputs as assumed, means nothing to
   do; otherwise it takes the states, replays its own inputs since and blends the picture over (`Blend`). So a steady
   lean is exact on both screens with no lag on one's own pedal or wheel; the other driver's *changes* arrive a ping
   late and are folded in by a replay (table: what that looks like at each ping). The other car's body takes over
   from its snapshot picture where that picture is drawn, with the speed it had on screen.
5. **A crash inside it** is the core's own contact: the server reports it once (`Rules.crash`, `S_FX`) when the
   closing speed at a contact is above `judgeMin`, at most every 400 ms. On a driver's screen the other car's side of
   a hard hit is drawn up to a ping late (it was predicted with that driver's last known pedal); one's own car is
   exact unless the other driver did something in that last ping.
6. **End.** Apart (`shoveApart` 0.5) and not about to meet again (`shoveStay` 0.5 s) for `shoveApartMs` 1500, or a
   driver gets out, a teleport, the car is removed:
   `S_JOINT` end with the car's exact state at its step and a new epoch. The client replays alone from there and
   reports again; its first report covers the steps since, the server re-simulates them and agrees. No `S_DRIVE`, no
   restart, nothing to jump; the other car goes back to its snapshot picture the way a pushed car does (`handedBack`).
   Server-owned values that change meanwhile (`S_MODS`) apply at once on both sides.
7. **Not trusted.** In the joint simulation a client contributes inputs only, at most real time plus `clockLead`
   ahead (the same clock rule as reports; inputs from further ahead are dropped and its car coasts). A modified client can press
   its own pedals and nothing else; one that stalls or holds its messages back cannot freeze the other car, and gains
   nothing (table "Stalled and modified clients").
8. **A driver who touches nothing is in it like any other** ("you steer, I push"): its car is an occupied car in the
   pair (rolls when pushed), its wheel bites on its own screen at once and a ping later on the pusher's. (The older hand-over of such a car to the pusher's
   client is deleted.)
9. **A frozen frame.** A client frame that owes more than 18 steps (the browser hung) runs all but the last two on the
   controls held before it, coasting after half a second: what the server's stand-in assumed meanwhile, so the two
   agree when the client comes back (`Predictor.advance`). In a joint simulation the server has gone on meanwhile:
   the first `S_JOINT` after the hang is ahead of the client, which starts again from that state, as far ahead of
   the server's word as it usually runs (it keeps that lead as an average), not a hang ahead of it. Measured: a
   0.7 s and a 1.5 s hang in a lean, 0 corrections, the pair stays one simulation, the pedal is back at once.
10. **An absent driver never splits the pair.** A driver who has said nothing for `holdInputMs` 500 is absent:
   nobody waits for it and its car coasts in the pair until it speaks again. The first version took a silent
   driver's car over and ended the joint; two cars pressed together and handed back to separate simulations went
   through each other.
11. **The other driver's snapshots keep coming** to each of the two while they are joined (not drawn), so that
   picture is warm when it takes over again; and going back onto it takes five playback delays (1 to 3 s) instead
   of three: about 0.3 m/s a frame at 25 m/s.

12. **Up to four cars (`Net.JOINT_MAX`).** A joint simulation is a list of cars, stepped in car id order on the
   server and in every member's client (`Push.step` over all of them, `CarPair` pair by pair). Group step k stands
   for server time `tau + k` steps; each member has its own step number for it (`jS0 + k`), from its own clock.
   - **A car comes in** (a driven car that `leans` on any member, same question and dwell as for a pair): it is lined
     up to the group's clock, not the group to it. It runs alone on its own driver's inputs from its last report to
     the first group step at or after that report's instant, and is stepped with the group from there. The members
     are not restarted: same epoch, no start message; their next state names one car more, and each client asks its
     caller for that car's simulation (`jointWants` → `jointBody`), puts it at the state's exact bytes and replays.
     Measured on the members' own cars around the moment (±0.5 s): 0.00 to 0.16 m/s (table "Three and four").
   - **A car leaves** when it has leaned on no member for `shoveApartMs` 1500 (touching within `shoveApart`, or the
     question that brings a car in: a car that came in on the look-ahead stays while it is still on course). It gets
     its end with its exact state; the others get a state without it at once and drop that car's simulation (its
     picture goes back to the snapshots through `handoff`). Each driver hears the end first and then gets the
     snapshot its picture starts again from (the other order cost a ping of jolt). The last car left goes too.
     A driver getting out, a teleport, a removed car: the same, for that car only.
   - **Two joint simulations that meet** (two pairs) become one: the one whose clock is ahead holds still until the
     other is level within half a step (at most the wait for a late driver; given up after 500 ms and tried again),
     then its cars go on in the other at the step they are at. Again no restart for anyone.
   - **More than four:** the fifth car is judged the older way against each member (see Open).
   - The hash a client keeps per step covers its own car and every other member in id order, ids included; a state
     with another set of cars, another hash, or inputs other than the ones the client assumed is a replay.
   - Cost: a group of four is one `Push.step` over four bodies per step: 2.1 to 2.5 times the server time of the same
     four cars driven apart, 0.2 to 0.4 ms per 50 ms tick on the shared dev machine (table "What a group of four
     costs the server"; the absolute numbers move with the machine's load).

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

Survival additions (2026-12-22): `spawn(World, CarState, CarSpec, model, paint, seats)` stands a car up from the
registry with a **non-persistent** root (survival cars are never saved with their chunk; `cars.yml` is the only save path);
`shelved(car)` (the chunk unloads or the plugin stops: write it back), `click(car, player)` (true = the rule used the click:
fuel, tyre, repair kit, pickup, trunk; false = get in), `menu(car, rider)`, `horn(car)`, `lean(car, mob, velocity)` (a mob
against a slow car), `hello(player)` (send `S_OWN`); and `push(car, fx, fz)` / `CarServer.pushed(id, now)` (hand pushing:
a driverless car rolls at walking pace, handbrake off for 150 ms after the last shove), `nudge(car, view)` (portal
back-off, tests), `status(car, S_STATUS)`, `inBlocks(world, spec, state)` (how deep a saved spot sits in blocks).
The old persistent-root path (`spawn(Location, …)` + the PDC restore on entity load) stays for the test phase only.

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
4. **One object does the rest: `CarClient`** (`cars/net`; `new CarClient(world)`; render thread only; every time is
   seconds on one monotonic clock, e.g. `performance.now() / 1000`).

   **What the driving client must call, and nothing else:**

   | When | Call |
   |---|---|
   | once, when `smp:car` is registered | send `client.hello()` |
   | every incoming `smp:car` payload, in order, at the start of a frame | `client.receive(payload, now)`; it throws `Wire.Malformed` on a bad payload: drop that payload |
   | once every rendered frame, after the payloads, before drawing | `for (byte[] m : client.frame(now, CarInput.pack(throttle, brake, steer, flags))) send(m);` Always, driving or not (it answers the server's clock too). On foot pass 0. `flags`: `CarInput.HANDBRAKE`, `HORN`, `LIGHTS`, `DOORS` |
   | the player asks to get in or out | send `CarCodec.enter(car, 255)` / `CarCodec.exit()`; the server answers with `S_SEAT`, and `S_DRIVE` for the driver's seat |

   There is no per-message work beyond `receive`: `S_ADD`, `S_REMOVE`, `S_SNAP`, `S_DRIVE`, `S_RELEASE`,
   `S_CORRECT`, `S_MODS`, `S_TOW`, `S_UNTOW`, `S_JOINT` and `S_TIME` are all handled inside.
   The messages `CarClient` ignores are the client's own to read (first byte = type): `S_SEAT` (who sits where),
   `S_FX` (crash, horn, ram sounds), `S_STATUS` and `S_OWN` (the survival layer's: health, radio, flats, paint, fuel
   of cars you do not drive, whose car it is).

   **What the renderer may read, after `frame`** (read only; nothing here may be written):

   | For | Read |
   |---|---|
   | every car to draw | `client.cars()` → `Known`: `id`, `entity` (the vanilla root entity to hide), `model`, `add.paint`, `add.spec` (hull) |
   | the crash of the car you drive (sound, shake) | `client.takeOwnImpact(normal)`: the hardest hit against blocks since the last call, closing speed in m/s (0 = none), `normal[0..2]` the way the blocks pushed back. Once a frame; the call forgets the hit. Each hit is told once at any frame rate (the core's own record, `CarState.impact`, is cleared 20 times a second: read per frame it misses hits), and not again when a correction re-runs the crash. 0 while you drive nothing or your car is pushed with no pedal down. A hit only the server's version of re-run steps has is told late, after the correction (`OwnImpactTest`) |
   | where and how it stands | `client.view(id)` → `CarView`: `px py pz` (centre of mass), `qx qy qz qw`, the velocity it has on screen (`vx vy vz`, `speed()`) |
   | wheels | `known.wheelAngle[i]` (rolling angle, radians, turned every frame for every car, the one you drive or push included, no jump when a car changes hands), `view.compression[i]` (suspension, m), `view.steer` (front wheels, radians), `view.spin[i]` (rad/s) |
   | engine and gearbox (sound, gauges) | `view.rpm`, `view.gear` (−1 reverse, 1..n), `view.flags & PhysCar.SHIFTING`, `RUNNING` |
   | tyres and body (sound, particles) | `view.flags`: `SKID_FRONT`, `SKID_REAR`, `AIRBORNE`, `IN_FLUID`, `IN_LAVA`, `CLIMB_BLOCKED` |
   | lights, horn, doors, brake lights | bits of `view.input`: `CarInput.LIGHTS`, `HORN`, `DOORS`, `HANDBRAKE`; `CarInput.throttle(view.input)`, `CarInput.brake(view.input)` |
   | the car you drive, in full (dashboard, per-wheel skid sound) | `client.driving()` (its id; 0: none), `client.ownState()` → the core's `CarState`: `slip[i]`, `surface[i]`, `fuel`, `wear[i]`, `rpm()`, `gear`, `shifting`, `impact` and its normal. It is the newest simulated step, up to a step ahead of the picture |
   | debug overlay | `client.corrections`, `tows`, `joints`, `client.predictor()` (`blend.size()`: how far the picture is off the body) |

   The pack's animation variables (§ Pack) map onto exactly these: rpm, gear, speed, steering angle, wheel angle,
   suspension, lights and door bits; fuel from `ownState()` for the driver and from `S_STATUS` for everyone else.
5. **Riders**: `Seat.place(view, left, up, forward, out)` for every rider and the camera; `Seat.yawDegrees` turns
   the view with the car. Seat offsets here are from the centre of mass (model seat − `comOffset`).
6. **Model origin** = drawn position − rotation × `spec.comOffset()`.
7. **What `CarClient` does inside**, for reference only (do not redo it): `S_ADD` → a `RemoteCar` (its `way` =
   `Terrain.raycast` on your `World`); `S_SNAP` → `follow`, `snap`; `S_DRIVE` → a `PhysCar` and a `Predictor`,
   `startFrom` the picture; `S_TOW` / `S_JOINT` → the other cars' simulations inside the predictor (`tow`;
   for every other car of a joint state `jointWants` → `jointBody`, then `joint`), drawn from there (`pushedView`,
   up to `Net.MAX_BODIES` 3 of them), back to their pictures through `handoff` → `handedBack`. Protocol 4 changed
   nothing in `receive` / `frame` / `view`: a renderer built on `CarClient` gets the group of four by merging;
   `S_TIME` → `C_TIME` straight back; every frame `others`, `advance`, `poll`, then every other car's
   `remote.view` and `keepOff`. It is the same wiring the simulator's test client and the live test's `LiveDriver` use.

## § Client (worker D1: drawing the cars)

Written from the pack data, § Pack and the public Immersive Vehicles wiki; IV's source was not read for it. (§ Pack's own
exact rules partly were, with the authors' permission: see there.)
Classes in `client/overlay/.../web/smp/`:

| class | what |
|---|---|
| `SmpCarAnim`, `SmpCarDef`, `SmpCarVars`, `SmpCarScene` | plain Java: ops, clocks, modifiers, lamps; car.json + meshes; the variables; assembly |
| `SmpCarPack` | loads `/game/smp-cars/` in the background, paints on demand |
| `SmpCars` | the public API and drawing |
| `SmpCarGlow`, `SmpCarShadow`, `SmpCarRiders` | flares, beams and light blocks; ground shadow; people in seats |
| `SmpCarLabHook` | the lab: works only on a page served from localhost |

### API (for the channel and the driving client)
```java
SmpCars.Car c = SmpCars.put(id, "diplomat", "Black");  // again = other paint (or car)
c.pose(x, y, z, rotation);        // every frame: the MODEL origin = drawn position - rotation x comOffset
SmpCarVars v = c.vars();          // null until the car's files are here
c.sit(seat, entityId);            // car.json's seat order, driver first; -1 = nobody
c.seat(seat, out, turn);          // the seat's point in the world; the rider's eyes c.eyes(seat) above it
c.health(0.4);                    // smokes below a half
SmpCars.remove(id);               // clear() happens by itself on a world change: put the cars again
```
Fields of `SmpCarVars` to fill each frame (units in the class; `slip` is an angle, IV's 75 x sine comes from it): speed, velocity, verticalSpeed, acceleration, lateral,
yawRate, slip, rudder, throttle, brake, parkingBrake, horn, headlight, signals, `switches` (doors), running, starter,
ignition, rpm (through `rpmFrom`), gear, badShift, backfired, fuel, wrecked; per wheel spin (degrees rolled, forward
positive on both sides), steer (degrees right, NaN = from rudder), travel (blocks above rest), grounded, flat. The
renderer fills weather, temperature, the world's time, pitch and roll, ground materials and occupied seats itself.

**Needed from the server, stored per car** (the client only counts on between two updates):
- `odometer`: thousands of blocks; grows by |speed in blocks/s| x 0.00005 a tick. The server keeps it per car and sends
  it once in S_ADD (u32, tenths of a block): the driving side calls `car.odometerStart(tenths / 10.0)` (blocks; may come
  before the car's files, kept until then), and the client counts on from there by itself while the car is in view.
- engine hours: running ticks / 72000. Set `v.engineHours`.

Send both when a car comes into sight; the client's own count is close enough after that.

### Drawing
- Everything goes through the level's own submits (`LevelRenderer.webWorldSubmit`), so light, fog and shader packs apply.
- Decal layer k has its own pipeline: vanilla's `entity_cutout_cull` with depth bias (k, k). Depth is reversed in 26.3,
  so positive is nearer.
- Pipeline names matter: webcraft's pack runtime picks the pack's program by them ("translucent", "eyes").
- **Gauges** (within 16 blocks): one quad per piece, piece k on decal layer k. The numbers use the game's own digits
  (`textures/font/ascii.png`) as quads too, so they keep their place between the pieces.
- **Riders** sit with their hips on the seat's point, scaled by the seat slot's scale (wiki Part-Slots: a seat's scaling
  applies to its rider), eyes 0.87 x that above the point. The server keeps a rider's entity at its seat (Minecraft only
  draws an entity whose own position is in view). A driver in first person sees their own bare arms on the wheel and no
  vanilla hand or held item (owner: drivers can't use items); passengers keep vanilla's hand. Hooks: `LevelExtractor`
  (draw the camera's own entity) and `GameRenderer` (no first-person hand), both through `SmpCarRiders`.
- Light is sampled at the nose and the tail and blended along the car.
- Headlights put invisible `light` blocks into this client's copy of the world, nearest 6 cars, at most 10 moves a second.
  A block is taken back only if it is still ours.

### Ours, not from the wiki or the pack
The sources are silent here, so these are our own interpretation or design:
- Timed ops run 0..1, commanded by value > 0, and turn round where they are.
- `acceleration` = change of forward speed per tick, derived from how the packs' modifiers use it.
- `lateral_acceleration` is positive in a right turn.
- Flare and beam shapes, their strength, and how daylight washes them out. The pack has no textures for them.
- The engine's temperature: to 90 C in about a minute (15 more under load), back to the air's when off.
- `electric_power`: 14 V running, 12 V off, never flat. `engine_hours`: real hours running.
- `pitch` is positive nose down (the packs' swinging mirror ornament only hangs right that way).
- A flat tyre lowers its rim by half the difference of the wheel's two heights.
- **Seam for the driving side's camera: one pose per frame.** The camera is placed before the cars are drawn. Call
  `car.ready()` first: it steps the car's variables (surroundings, the pack's per-tick modifiers) at the frame's clock
  (`SmpCars.frameClock()`, read once per frame at first use) and poses the scene, once per frame. Then `car.seat(...)`
  / `car.eyes(seat)` answer for the very pose the draw uses: the draw skips those steps for a car already ready this
  frame. A car nobody readies draws as before (the draw does the steps itself, at the same frame clock); calling
  ready() twice in a frame does nothing the second time. The frame counter moves in `SmpCars.frame()`, which SmpLock
  calls after each `runFrame`. (SmpCars depends on the game classes, so CarLab can't test it plain-Java.)
- **First-person arms switch**: `carArms` in this browser's HUD settings (`smp.hud` in localStorage, the HUD command
  `carArms off|on`): off, a driver in first person sees vanilla's hand as on foot, not their own arms on the wheel. On by
  default until the owner has judged them in game. Handlebars (turning no more than twice the rudder, as the quad's 1.25: steering wheels turn 3 to 6.1 times it; the axis's tilt can't tell them apart, bus and truck wheels lie flatter than the quad's bars) keep the
  hands on the grips through the whole steering range; wheels let the hands go with the rim up to 70°.
- **Drawn-triangle masks** (§ Pack): at load, each object with `masks` gets one masked copy of its mesh per mask entry
  (shared by the entry's textures; vertices shared, only the quad list is new), and each frame the object draws the
  copy for the texture it wears now (the paint, the wrecked paint, or its part's texture); no entry = every triangle.
  The lamp glow and the pane over a covered lamp use the same copy, as the pack's preview does. Load cost is in the lab
  state (`maskMs`, `maskQuads`). The lab's `noMasks` draws every triangle (the "before" of the ghost sheet).
  `test_no_invisible_triangle_shows_at_a_distance` (no browser) fails if any triangle the client draws is see-through
  at full size but covers a drawn texel at a coarser mip level; `test_no_ghost_at_a_distance` shows it from 2 to 64 blocks.
- **The trunk seat** (owner, item 8): `car.sitTrunk(entityId)` (-1 = empty) and `car.trunkOpen(bool)` (the server's
  lid bit; it also turns the lid's door variable, `trunk_seat.lid_var`). `SmpCars.TRUNK` (-1) is its seat number for
  `car.seat(...)` and `car.eyes(...)` (a standing player's eyes along the laid-down slot: the lying head). The rider is
  drawn in the standing pose in that frame, scaled by the slot; with the lid closed nobody else draws them or their name
  tag (`SmpCarRiders.hidden`, a LevelExtractor hook). Their own first-person view is covered black (97 %, a faint seam
  of daylight) while the lid is closed, fading in 0.4 s (the body is drawn from outside only, so the world would show
  through it otherwise). Seam for the driving side: the trunk rider's camera is first person only, at `car.eyes(TRUNK)`.
- **First-person arms**: in first person the model's shoulders would sit right beside the eye and fill a third of the
  view, so for our own view only they are moved 6 px lower, 2 back and 1 in (`SmpCarRiders.FP_*`): we look over our
  arms and see forearms and hands low down. The player's own skin and sleeves; no armour or held item.
- The ground shadow lies under the body's box as it is turned (a leaning car's stays under it), from its lowest corner,
  a hair above the ground (more further off) so it never fights the block's face.
- **The driver's hands on the wheel**: the wheel is the body object turned by `rudder`, its rim comes from the mesh, and the
  arms are aimed at it (`SmpCarScene.Wheel.hold`: quarter to three on a wheel, following the rim up to about 70 degrees;
  the grips on handlebars). Third person, the arm is only turned. In first person (only the arms are drawn) the arm's
  fixed length would leave the hands short of a lowered wheel's rim, so the shoulder slides along the line to the grip
  until the hand is on it (`SmpCarRiders.HAND`): on the grip at any reach, steering lock and field of view. The riders
  sheet checks every grip at fov 70/90/110 and three locks (a hand drawn where the grip projects).
- **Steering as drawn**: the front wheels show the driving side's per-wheel `wheelSteer` (degrees, right +: the
  physics' real angle) where it is given, else `rudder` (±45 = full lock) through each wheel's own ratio. A steering
  wheel turns with `rudder` through its ratio. Handlebars are fixed to the fork, so they (and what the pack hangs on
  them: the quad's levers and gauges) turn exactly as far as the front wheels are drawn (`SmpCarVars.frontAngle`;
  the quad's pack turned its bars 1.25 and its wheels 0.65 per degree of rudder). CarLab checks the bars against the
  wheels and the levers' and gauges' own motion on the bars against the pack tool.
- **Springs and shocks follow the suspension** (`SmpCarDef.Strut`): a body object named `spring_*`/`shock_*` whose ops
  read `body_pitch` (the quad's 6) is paired with the nearest wheel. Its lower end (the lower half of its vertices) sits
  on the wheel's hub, moved by the wheel's travel; its upper end on the body object above, as posed; between them it is
  turned and stretched along its own axis, its width kept. CarLab checks both ends and the width in every pose.
- **The lean inputs are true values** (Later owner decisions, item 14): the driving side gives `lateral` (m/s², right
  +), `acceleration` (blocks/tick per tick) and `yawRate` (°/tick); a modifier with `delta` reads those inputs' change
  per tick (`SmpCarAnim.tick`, as `cars_pack.eval_modifiers`: remembered under `<input>~prev` after the list, 0 change
  on the first tick). Ops keep their axes and centres in double, so the car's own values equal the pack tool's (CarLab:
  the tool's synthetic corner and stop, every car and part slot, relative 1e-12). Sheets: `test_body_follows_the_physics`
  (0 at rest, on a straight and back on a straight after a corner) and `test_lean` (the physics' lean from
  `client/test/physprobe/LeanProbe` plus the pack's extra and every reader, the head at the largest seat lean).
- **Flicker bars** (`test_nothing_flickers`): z-fight patches 0. Thin shimmer (pixels jumping between pictures a hair
  apart, per edge pixel of the car) at most **1.15 x vanilla's** over the same views (5 yaws x 4 distances, the vanilla
  blocks placed after each view's empty picture; a view with no reference edges is a test error). Supervisor ruling
  2026-12-22: 1-px trim (lamp frames, chrome lines) aliases a little more than blocks do without multisampling, a true
  limit of the pipeline (the thunderclap's worst place, its tail lamps at 5 blocks, shows edges moving by a pixel and
  nothing a player would call flicker); above the bar a car's places are explained one by one.
  The vanilla baseline (2026-12-23): within one run it is exact (three passes over the 20 views gave the same pixels),
  but between runs its edge count moved (the longhauler's 15088 against 17287 edge pixels, the jumping pixels the
  same), because the reference's pixels were "whatever changed when the blocks went in", and the end rods' light on the
  ground was settled or not when the picture was taken. The reference is now measured inside the blocks' and the
  stand's own box on screen (`_box_mask`); the bar is unchanged.
- **Lattices** (`test_lattices_against_vanilla`): measured against iron bars in front of a black concrete wall (ruling
  2026-12-23: the grille is a light mesh over a dark fan, so the reference has the same light-on-dark contrast in the
  same light; bare iron bars and oak leaves are printed beside it). The longhauler's grille is 1.32 x that reference
  (1.96 x bare iron bars, 1.61 x leaves), over the 1.15 bar: listed for the owner as "the truck's grille shimmers more
  than vanilla lattices at 5-16 blocks", to look at in game; no pack or texture change.
- **Why an exact depth tie barely flickers here** (and how the control copes): the client draws on WebGPU with a
  depth32float buffer, reversed Z and the depth test GREATER_EQUAL. Two coplanar faces with the same corners give the
  same depth at almost every pixel, and on a tie the later draw wins, so the later face shows steadily; only pixels where
  the two triangulations round differently can swap, and reversed-Z float keeps those few. The planted fight
  (`test_a_planted_fight_is_caught`: the left door drawn again over itself, split along the other diagonal) changed
  61 px at 5 blocks, 1 at 16 and none at 40. Ruling (b) 2026-12-23: the detector must flag and name the tie wherever it
  changes any pixel across the five pictures (the jumping pixels with the tied copy and not with the layered one), the
  tie must change some pixels at 5 and 16 blocks (or the control has gone blind), where it changes none 0 may be flagged;
  the copy one decal layer up is the negative control and is never flagged. Real fights would come from coplanar faces
  with different corners (depths from different vertices), which the geometry gate (`_true_fights`) also catches.
- **Reach, three numbers**: the client draws a car out to **192** blocks (`SmpCars.FAR`). The server sends one within
  **128** (its root is an ItemDisplay: Spigot's `entity-tracking-range.display`, default, not set in our spigot.yml;
  supervisor ruling 2026-12-22: stays at the default, the homelab's CPU is weak, 5 s of warning at top speed), capped by
  the view distance, **160** (10 chunks). So cars appear at 128 blocks. The test stack runs view distance 4 (fog ends at
  ~64), so the sheets' far rows stop at what that fog shows.
- Smoke, the ground shadow in the car's shape, light blocks.
- **Headlight glow on the road** (`SmpCarGlow.blocks`): client only. Each client puts invisible `light` blocks into its
  own copy of the world (`ClientLevel.setBlock`, never sent; the server's DynamicLights isn't involved and needs no
  spots), for the 6 nearest lit cars within 96 blocks: three ahead of the headlamps (3, 11 and 20 blocks, levels 13/15/14,
  shortened where the beam hits a wall) and one behind: level 5 for red lamps (block light has no colour, so a red lamp
  only lights the road a little), 9 for a white reversing lamp. Every player computes the
  same from the car's synced state, so all see the same glow. Moved at most every 100 ms and only when a spot has moved
  1.25 blocks, the new block set before the old one goes (never a dark frame). At 30 blocks/s that is a move every
  100 ms of 3 blocks, so the glow trails its true place by up to 3 blocks, plus the client's relight (the next frame).
  Cost: each move relights the area round two blocks (about 15 blocks across), 4 blocks x 10 moves a second per car at
  most. The glow on the ground is vanilla block light: a Manhattan diamond round each block, so it also reaches the sides
  (the night sheet sets the same blocks from the server, no car, for comparison). The beam cone itself is drawn geometry.
- **Mip levels** (`SmpCarTexture`): car textures (paints, decals, gauge faces) have 4 mip levels below the full size
  (vanilla's terrain limit), sampled nearest like terrain: up close a car looks exactly as without them, far off its
  windscreen and grille don't shimmer. A coarser texel is drawn when at least two of its four were (their mean alpha and
  alpha-weighted colour), else it stays under the cut-out (a blended overlay keeps its faint alpha): a plain mean would
  draw where one of four was and bleed a window frame's colour over the see-through pane far away, and the clear gaps
  between the packs' UV islands never darken an island's edge. Gauge digits use vanilla's font texture as is.
- The ground shadow is drawn whatever vanilla's "Entity Shadows" option says (webcraft's fast defaults turn that off for
  everyone and a car without a shadow looks pasted on; supervisor ruling 2026-12-22), out to 48 blocks, fading out
  over 12 blocks before vanilla's terrain fog starts (fog would tint the dark quad pale: never lighter than the ground).

### Open
- **Seam for the driving side (cameras):** vanilla's third-person cameras only stop at blocks, so the front view (F5
  twice) ends up inside the car's own bonnet. The car cameras must keep their distance from the car's geometry.
- A gauge slot for a second engine is refused at load (no car of ours has one).
- webcraft's shader pack runtime draws only terrain into the shadow map: cars cast no shadow under such packs.
- Settled (supervisor ruling 2026-12-22): body roll and pitch come from the physics pose alone. The packs'
  `sideways_movement_math` adds `lateral_acceleration` and `turn_indicator` every tick with nothing taking it back
  (accumulation is the true rule, the odometer has the same shape), and the sources we may use don't give those
  variables' units: fed a steady turn it hit −770 in 10 s and held `body_roll` at its clamp (4–8° of lean) on the
  straight afterwards. So the driving client and the lab feed `lateral_acceleration`, `turn_indicator` and
  `acceleration` as 0; `body_roll`/`body_pitch` stay 0 (sheet check `test_body_follows_the_physics`). Side effect:
  the thunderclap's swinging mirror ornament no longer swings from acceleration or cornering.
- Shimmer on sub-pixel parts (hood ornament, grille and bumper edges, mirrors) when the eye moves a tenth of a pixel:
  geometry aliasing (no MSAA), not z-fighting. Ruling: split the flicker test into z-fighting (car-interior pixels, hard
  0) and thin-feature shimmer measured against a vanilla reference (armour stand, end rod, iron bars); not done yet.
- Night lamp checks still open: thunderclap braking lights a separate `&brakelights` object of the same colour (ask for
  more lit area, not redder); cagouille's reversing lens is small (bar from its projected size); vandal's left signal
  needs a camera that sees the front-left corner.
- crocodile: the dash close-up still reads the same at idle and at 30 blocks/s (the hub objects are now hidden too);
  its width from ahead is 102 px against 103 (0.85 x the box).

## § Driving client (worker D2: driving in the browser)

The browser side of driving: the car you sit in is your own simulation, stepped in the frame it is drawn, with the very
classes the server re-runs. Overlay classes `SmpCarNet` (channel, frame), `SmpCarInput`, `SmpCarCam`, `SmpCarHud`,
`SmpCarSound`, `SmpCarOwn`, `SmpCarWorld`, `SmpCarCheck`, `SmpCarDebug`; the renderer (§ Client) draws what they hand it.

### The core in the browser (the gate)
- `cars/physics`, `cars/net` and `cars/check` are compiled into the client unchanged (`client/apply_smp.py`
  `CAR_SOURCES`). `client/test/test_car_determinism.py` asks the built client (in a real browser) and a JVM the same
  questions through `CarCheck`: the golden scenarios, `Cars.spec` for every car (its calibration runs the simulation),
  36,000 steps per car over the mixed course on the real geometry with a hash every 600 steps, two-car pushes through
  `PhysCar` + `Push`. All equal, bit for bit (Chromium 159, 2026-12-22: 7 goldens, 11 specs, 11 × 61 hashes, 3 pushes;
  18 to 42 µs per step in wasm).
- **What this compiler does differently from Java** (TeaVM's wasm backend and class library; found by the per-operation
  probe, one hash per operation over the awkward numbers): unary minus is compiled as `0.0 - x` (so `-(+0.0)` is
  `+0.0`); `Math.round` rounds halves away from zero and `0.49999999999999994` up; `Double.isInfinite` is true for NaN;
  a `<`/`<=`/`>`/`>=` with a NaN operand can take the true branch (the compare-then-branch is folded into the plain
  comparison). Sines and the like differ too (setup and picture only, one side computes them). The core therefore uses
  none of these forms (its `M.neg`, `M.round`, `M.finite`/`M.nan`/`M.infinite`, no NaN ever reaches a comparison in the
  step). The probe stays as a test in two parts: the operations the core may use must all be equal, and the known
  differences must be exactly this list, so a new one, or one that went away with a compiler bump, both fail.
- The client's `World` (`SmpCarWorld`) answers every block state as the server's does:
  `client/test/cars/test_world_parity.py` compares shape boxes, surface, fluid and fluid height for every block state
  the game has (the server writes its answers with the `car-blocks` test hook).

### The frame
`Camera.update` → `Camera.webCar` → `SmpCarNet.frame`, after vanilla placed the camera and before anything is drawn:
payloads in (`CarClient.receive`), the controls sampled (`SmpCarInput.sample`), `CarClient.frame(now, input)` (its
payloads out), every car's pose and variables to the renderer, then the camera placed from the car as drawn. So a key
shows on the car in the frame that samples it: key to picture is at most one frame plus one 120 Hz step
(`test_a_key_shows_on_the_car_within_a_frame_and_a_step`).

### Controls
As the table in § Survival. Keyboard: the game's own forward/back/left/right/jump bindings (rebinds drive too), H horn,
K lights (our bindings, in Controls), R the car menu (`C_MENU`; a passenger holding a gun reloads with it instead),
sneak gets out, F5 the views. The steering ramp, the lock that shrinks with speed and its return are the core's
(`steerRate`, `steerSpeedRef`): keys feel the same on every client and the server agrees by construction. A screen
open (chat, a menu) releases everything; the lights stay as they are. Gamepad: triggers are the pedals (analog), the
left stick steers (curve 1.6), A handbrake, L3 horn, d-pad up lights, X car menu, d-pad right the view; it shakes on a
crash where the browser can. Touch: the movement stick steers (curve 1.5), pedals under the right thumb, handbrake,
horn, lights and car menu above them; sneak gets out. Measured on a phone-sized touch screen (844×390,
`cars/test_touch.py`): one tap on Use seats in 0.45 s; throttle 74×120 CSS px, brake 87×74, the four round buttons
and sneak 46×46; the stick gives 0.30 a little off centre and 1.0 at its edge; throttle and handbrake hold together
(two fingers); "More → Camera view" goes seat, chase, front; walking controls come back on getting out, 0
corrections; a drag on the free screen looks around from the seat (120 px turned the head 38°). Not there on touch:
attack and jump are hidden at the wheel (both hands on it); Use comes back only while food or a drink is in a hand,
left of the brake with the brake between it and the throttle thumb, and means what a keyboard driver's right-click
means there: eat or drink, nothing else (fuel goes in from outside). Whoever has the wheel attacks and uses nothing (the clicks are
swallowed before guns or vanilla see them), except with food or a drink in a hand: those clicks are vanilla's, a
driver may eat; passengers keep everything (the server hides a car's click boxes from its own riders, so their
right-click is a use of the held item). The front wheels are drawn at the physics' own angle, wheel by wheel (the
inner one turns more; `SmpCarVars.wheelSteer`, from the snapshot's steer and the wheelbase as the core takes it), the
steering wheel and handlebars from the rudder (±45 = full lock); the lean test holds the drawn angles to
`CarState.steerTan` within half a degree at full lock, sign included, on the driver's and a watcher's screen.

### Cameras
Placed from the car as drawn this frame, never from the player entity (20 positions a second, a tick late). First
person: the seat's point and eye height from the renderer, turned with the seat in every axis; the mouse looks around
and the player's yaw is carried with the car. Chase (F5): behind where the car is GOING, not where it points: the
view's target is the heading plus 0.6 × the slide angle (the angle between the nose and the velocity, low-passed
0.12 s, capped at 45°, faded in between 3 and 6 blocks/s so a crawl never swings it, none in reverse), followed by a
critically damped spring of time τ (0.22 s; 0.5 s for the swing behind the tail when reversing) and never more than
28° behind. So a turn shows a little of the car's side (yaw rate × τ), a slide shows more of it and the road it is
sliding toward, and at rest or on a straight the view is exactly still (measured: 0.000° frame to frame). From 60 % of
the car's top speed to all of it the view eases (0.5 s) 0.7 blocks further back and up to 5° wider (times the game's
"FOV effects" setting; chained after the guns' FOV hook). No turn-in lead from the wheel any more. The view goes
round to the car's other end for reversing only once the car has travelled a block backwards (and back once it has
travelled a block forwards: a shunt or a roll back leaves it alone), as a swing on a half-second spring, never a jump.
τ was picked from strips of the same drives at 0.15, 0.22 and 0.30 against the old rigid view (a test switch,
`cam old|<τ>` on the debug hook, keeps all four for pictures; players cannot reach it). Measured on the fastback on
grass, degrees (how far round from behind the view got / the largest move of the view about the car in one frame):

| drive | old view | τ 0.15 | τ 0.22 (shipped) | τ 0.30 |
|---|---|---|---|---|
| at rest, a straight launch to top speed | 0.0 / 0.000 | | 0.0 / 0.000 | |
| a steady bend at 48°/s | | 7.2 | 10.6 | 14.6 |
| slalom | 0.7 / 0.17 | 7.8 / 1.64 | 11.2 / 1.90 | 14.9 / 2.05 |
| handbrake turn (slide followed: 44°) | 7.2 / 0.65 | 28 / 2.3 | 28 / 1.9 | 28 / 2.8 |
| full circle | 0.3 / 0.38 | 8.7 / 0.56 | 11.1 / 0.81 | 15.0 / 0.98 |
| jump, wall crash | 0.0 | 0.0 | 0.0 | 0.0 |

0.15 barely shows the car's side in a plain bend, 0.30 sits far enough round to cover the inside of the bend. At top
speed on a road (29.8 blocks/s) the view is 9.47 blocks back against 8.78 and 4.9° wider. The mouse orbits it and it comes back after 1.5 s of driving; a block pulls it in
at once and lets it out smoothly; it never sits inside the car's own box (it rises over the roof, and with no room at
all the view is the seat's). Front (F5 again): the same from the nose. The trunk place is first person only. Every
view starts square to the car when F5 changes it, whatever the head did before. The camera runs before the frame is
drawn, so it asks the renderer to work this frame's variables and parts out first (`Car.ready()`, once per frame at one
clock value, the draw then uses the same): the tests hold the eyes on the seat as drawn (gap < 1e-6 blocks).
Numbers for a later tuning (all in `SmpCarCam`): chase distance 3.2 + 0.9 × the car's length, around a point at the
middle of the body at 85 % of its height, pitch 8° down at the start from behind (chosen from pictures at 8, 10 and
14°: the most road, and the lowest look through a rear window) and 14° from the front, the game's FOV; a closed car
hides most of its driver from behind (the head sits at the roof line: in the saloon only the top of the head shows in
the rear window, behind the fastback's louvres nothing), so the front view is where players see their character: for
the owner to judge hands-on. The eyes are the renderer's
`eyes(seat)` (the pack's seat point + the rider's sitting eye height, no offset of ours). For the owner's judgement in
game: in the saloon the A-pillar and the door mirror are large at the left of the driver's view, and the steering wheel
and the hotbar cover the lower half of the gauges at FOV 70 (the HUD carries speed, gear, revs and fuel).

**The body's lean: the physics', plus the packs' small motions on true values.** The drawn pose is the state's
quaternion as is (the saloon rolls 2.4° in a turn at 12 m/s, sits 0.2° from upright at rest). On top, the packs move
the body on its springs, sway the riders, whip aerials and swing an ornament through `body_roll` and `body_pitch`,
which their modifiers compute from three variables; the driving client feeds those with true values every frame
(decision 14, § Pack "modifiers"): `lateral_acceleration` = speed × yaw rate in m/s² (positive in a right turn),
`acceleration` = the change of forward speed in blocks per tick per tick (m/s² ÷ 400, smoothed over a pack tick),
`turn_indicator` = yaw rate in degrees per tick. A first attempt showed why the data needs its "delta" mark: one
modifier sums its input for ever, so after one bend the body stayed leaning on the straight and at rest (measured: the
sum at 2.3 standing still); with the mark it takes the change per tick and follows the acceleration. Tests: at rest
and on a straight the packs' roll and pitch are within 0.05 of nothing; in a steady circle the roll is half a unit per
m/s², short of the clamp, the same on the driver's and a watcher's screen; gone a second after straightening; a hard
stop dips the nose a little and never lifts it; wheel travel is the physics' spring compression per wheel.

### HUD
Bottom right, brand colours, hides with F1: speed (km/h), gear, revs bar (gold from 82 %, red from 94 % of the limit),
fuel bar; then the car's health and a dot per tyre (green, gold from 60 % wear, red when flat). A passenger sees the
speed. Above it, only when there is something to say: the radio's channel, and one note (wrecked · out of fuel · the
world ahead isn't loaded yet · too steep for this car: build a slab road · flat tyre).

### Sounds
The pack's own, by its own rules (public wiki semantics): each sound's `active` conditions, volume and pitch from the
car's variables (engine loops cross-fade by revs exactly as the pack defines), inside and outside variants by whether
you ride in first person, volume by distance from the pack's three distances, no doppler (owner). Loops glide, one-shots
play when their conditions become true. Files are fetched and decoded on demand (a car's set is far too big to hold
decoded) with a least-recently-used cache; nothing waits for a sound. Volume follows the game's sound sliders. The packs
have no body-crash sound (the mod plays its own built-in one), so a crash plays the hardest thing they do have, the
wheels' impact sounds by strength; the driver hears their own crash the frame it happens, everyone else on `S_FX`.
The driver's own hit comes from `CarClient.takeOwnImpact` once a frame (every hit against blocks told once: the core's
own `CarState.impact` lives one pack tick, shorter than a frame can be, and a correction that re-runs the crash must
not sound again); a second sound within a quarter of a second of the last is dropped.

### What the server tells beyond the netcode
`S_SEAT` (who sits where; the seat after the model's seats is the trunk place), `S_STATUS` (health, wrecked, trunk lid,
radio, flat tyres, paint = the index into the model's variants, fuel for those who don't drive), `S_OWN` (your own
parked cars: marks on the minimap and the world map, name and state on hover; matched by the dimension key), `S_FX`.
Getting in is vanilla's right-click on the car (a door takes its seat, the nose, the tail and the roof the wheel
if it is free); `C_ENTER(car, seat)` is only a seat change from the car menu. The look-at panel on a car says what
that click does: "right-click to get in", or with fuel in the hand "right-click to refuel · empty hand to get in";
nothing about the car one sits in. A driver's attack or use click with a gun in the hand is swallowed by the client
(no shot, no local effects) and told to the server with `C_NOTE(NOTE_ARMED_CLICK)`, at most one a second; the words
are the server's (`car-hands-full`, once per drive), and the server refuses a driver's shot whatever the client does.

### Clicking a car that drives past (measured 2026-12-23, protocol 5; the fix is ruled, not built)
A watcher's picture of a car is its playback, a little in the past; its click boxes are vanilla Interaction entities.
The client moves those only 6.4 to 6.7 times a second (every third tick) and snaps them, no interpolation: against the
smoothly drawn car they jump ahead and stand still while the picture passes them. Lead of the boxes over the drawn car
(blocks, median and range; one acceleration run per link, about 30 frames a second; `cars/test_click_moving.py`):

| link | 5 m/s | 10 m/s | 15 m/s |
|---|---|---|---|
| no added delay | -0.14 (-0.60 to +0.24) | -0.25 (-0.90 to +0.75) | -0.36 (-1.43 to +0.63) |
| ping 60 ms | -0.10 (-0.45 to +0.44) | -0.23 (-0.95 to +0.87) | -0.35 (-1.29 to +1.13) |
| ping 250 ms | -0.08 (-0.55 to +0.53) | +1.27 (+0.34 to +2.45) | +2.89 (+0.98 to +3.97) |

One use click on the frame the drawn car's spot is on the crosshair, car at 9 to 10 m/s, four goes each (seated / 4):

| link | visible rear door | visible tail | air 0.75 ahead of the nose |
|---|---|---|---|
| no added delay | 4 | 0 | 2 (wrong) |
| ping 60 ms | 4 (once the front seat) | 1 | 0 |
| ping 250 ms | 0 (the server got 3 clicks; its ray missed the car where it is by then) | 0 | 1 (wrong) |

Two errors add up: the client only sends a click when the crosshair is on a snapped box, and the server judges the
look against its pose now (about 1.1 blocks ahead of the picture at 10 m/s on a good link). Ruled fix: the client
picks against the drawn car itself (the server's click boxes in car coordinates) and sends which car and where on it
(`C_PICK`, with protocol 6); the server checks the point lies in the boxes, a reach bound of vanilla's entity reach
plus speed × min(measured delay, 0.5 s), and everything it checks today, and seats by the claimed point. The
Interaction boxes stay for standing cars and other clients. The bars: door, front door, tail 4 of 4 in the right
seat and the air ahead 0 of 4, at 10 and 15 m/s on all three links.

**As built (2026-12-23, driving-client worker D3).** One box for both sides, `cars/net` `CarPick`: the body's box
(`PhysCar.bodySpec`) reaching 0.4 below it (the wheels), in the car's frame about the centre of mass; the server's own
seat ray (`CarNet.clicked`, a standing car's Interaction click) meets the same box. Client (`SmpCarPick`, hooks in
`Minecraft.pick`, `startUseItem`, `startAttack`, `MouseHandler`): after vanilla's pick, every car drawn at 0.5 m/s or
faster (not one's own) is tested against that box at the pose drawn on screen (`CarClient.view`), within the player's
entity reach; a nearer block or entity wins, as in vanilla. Each click box carries its car's id in its name
(`CarNet.BOX_NAME`, "smp-car <id>"; an Interaction is never drawn), so the boxes of a car drawn moving are left out of
vanilla's pick: a look that misses the drawn car clicks nothing there. A use click on the drawn car sends `C_PICK`
(use, main hand, the point) and swings the arm; an attack click sends `C_PICK` (attack) and resets the attack timer as
vanilla's attack does. **When:** vanilla runs a click in the next tick, up to 50 ms and a frame later (most of a block
at 15 m/s), so the moment a use or attack button goes down (`MouseHandler`, and our own presses through `SmpKeys`:
touch, the pad) the look is judged against the picture then on screen (the poses last drawn, the eye and look that frame
was drawn from); the tick that runs the click takes that note (at most 400 ms old): the car and the point then, or, if
no car was under the crosshair then, never a car that drove into it since (the air ahead of the nose). A click without
a note (a held button's repeats, a keyboard-bound use key) is judged in its tick. Slower and standing cars keep their
Interaction boxes exactly as before. Server (`CarNet.picked`, `core/CarPicks`): the netcode passes a pick for a car the
player watches, at most one per 50 ms; the player must be alive, not a spectator, in the car's world, the button the
main hand's (the off hand is ignored, as on the boxes); the point must lie in the box (±0.01, the wire's rounding;
outside = refused, nothing clamped); the reach: eye to the point turned into the world at the server's pose now, at
most the player's entity reach attribute (3 in survival) + speed × min(round trip + 0.25 s (`RemoteCar.MAX_DELAY`, the
longest playback delay) + 0.05 s (a tick), 0.5 s): a standing car 3 blocks, 15 m/s on a good link 7.5, at ping 250
10.5; a pick from 12 blocks of a car at up to 15 m/s is refused (`CarPicksTest`). Then exactly what a click on the
boxes does (`Rules.click` with the claimed point: fuel, tyres by the point, pickup, righting, the trunk; the seat by
the point through `CarSeats`), and an attack is the boxes' punch (`Rules.punched`). One car click per player and
button per tick, whichever way it came (`CarPicks.Once`: a box click and a pick of one press count once). The trunk
opens from behind only on a car slower than 1.5 m/s (a moving car's tail takes the wheel, as its nose does). Tests:
`CarPickTest` (cars/net), `CarPicksTest` (smp-polish core), `cars/test_click_moving.py` (the bars; the tail is clicked
at its end from behind and beside the lane, the driver having got out at speed, since a click on the side near the
tail is a side-door click by the seat rule), `qol/test_cars.py` (a held click on a car passing at 10 m/s seats).

**Changes found by the click_moving runs (2026-12-23, D3).** (1) The speed in the reach is the fastest the car went in
the last 10 ticks (0.5 s = the longest delay; `CarPicks.Recent`): a braking car was clicked on a picture 0.25 s+ old,
and judged at its speed now, every ping-250 tail pick of a driverless car braking from 11 to 4 m/s was refused (5.3-5.7
blocks against 4.7-5.6). Worst case: a car at the top tier's road speed (30 blocks/s; 34 at the very most) with a pick
at ping 250 or worse: 3 + 30 × 0.5 = 18 blocks (20 at 34), and only for a point inside that car's box; the 12-block
refusal (`CarPicksTest`, cars up to 15 m/s: at most 10.5) still holds. (2) A pick the server took seats from as far as
it reaches: `enter()`'s 6 blocks to the car's centre become 6 + the same allowance (`CarPicks.seatRange`), or every
ping-250 door pick was dropped after being judged OK. (3) **UNEXPLAINED, test-only:** with a second page-level
requestAnimationFrame loop (the test's frame recorder) the watcher's game loop stopped after its first seat while rAF
kept running (twice); without it, never. Mechanism not found; the test now takes its frame record from the game
(`SmpCarDebug` pushes each frame's time to `window.__smpGf` on request). If a freeze ever shows without a page loop,
it is a game defect. The runs count only when started at load < 20 with a median of 25 fps or more, each go with its
press frames at most 50 ms apart (supervisor rule).

### Tests (client/test)
`test_car_determinism.py` (the gate), `cars/test_world_parity.py`, `cars/test_first_drive.py` (two browsers: get in,
drive, views, get out; 0 corrections), `cars/test_driving.py` (input latency, passenger and the wheel changing hands
while rolling, pushing a parked car, crashes into a wall and a parked car, the feel strips: launch, slalom, handbrake
turn, slab road, kerb, night; the lean and the drawn wheel angles in a circle on both screens; a driver's click
with a gun: one line from the server, no shot, no round, and the passenger shoots), `cars/test_link.py`
(`SMP_CAR_LAG=1`: the same drive on three links through `cars/lagproxy.py`; a drive past 150 blocks fails with a
quarter-second log of pedals, wheel, both sides' positions and the client's counters; a line dead for 5 s with the
pedal down: the server parks the car, the driver's picture stays within 5 blocks of it, one correction, the held
pedal drives on; a 300 ms hiccup shows nothing; the log and the debug object tell `corrections` (every one
received) from `moved` (those that moved the picture, the core's `Predictor.corrections`) and `confirmed`),
`cars/test_get_in.py` (one click seats, the moment a car appears,
low and tall cars; from the nose, the tail and a corner the wheel, from a side a seat on that side, every passenger
door of an empty car its own seat), `cars/test_views.py` (one's own body in the outside views, the chase angle
pictures, twelve door clicks beside a seated driver, driver and passenger eat in their seats and the panel names
nothing of their own car, and two pictures from every launch car's driver's seat at FOV 70, at rest and on
full lock, for the owner to judge pillars, gauges and arms), `cars/test_touch.py` (a phone-sized touch player: get
in, pedals, stick, handbrake, horn, lights, car menu, the views, out; a report of what is shown and how big),
`cars/test_camera.py` (the chase view still at rest and on a straight, its lag in a
steady bend, strips of eight drives through each view, how often and how fast it goes round to the car's other end),
`cars/test_keep.py` (`SMP_CAR_KEEP=1`: not a test, the stack kept up with a window to
drive by hand; with `SMP_CAR_KEEP_SECONDS` its own headless check). The harness gives the game the mouse BEFORE it
aims a player (a first capture after aiming sometimes turned the view to the sky and the click met nothing: every
"click that never reached the server" on record). They need the private pack and geometry and skip without them. Pictures go to `SMP_CAR_SHOTS`
(private, never committed).

### Open
- State at the handover (2026-12-23), in order: (1) protocol 6 on the client: rebuild once its head is on `cars`
  (every car message already goes to `CarClient.receive`), then the 5 s dead-line and the 300 ms hiccup in the browser
  (the dead line is red on protocol 5: the picture runs about 30 blocks from the server's car; the bar is 5); (2) the
  client's own pick of a passing car (`C_PICK`, above); (3) written and not yet run: the touch driver's meal
  (`cars/test_touch.py`), the determinism test's per-engine list in Firefox, `qol/test_cars_lean.py` (a car leaning on a
  wall is righted by anyone: the course check found that a car on its side at 60 degrees is not "overturned" and frees
  itself by no pedal), the driver's-view pictures from a profile that has played before; (4) never run: an iPhone
  (touch was measured on a phone-sized Chromium), the visible-window hand drive.
- Firefox is used for the car arithmetic only (`SMP_BROWSER=firefox test_car_determinism.py`: a second engine's maths
  library against the JVM's bits; the setup-only list is per engine, every core operation must be equal in each). No
  game test runs there: the project supports Chromium and Safari only (docs/DECISIONS.md), and the game does not stay
  up in Playwright's Firefox (frames fail from the first one in the world, the client leaves within 3 s).
- Safari: Linux WebKit (not iOS Safari either) does not start here: the host lacks libicu74, libharfbuzz-icu0,
  libmanette-0.2-0, libenchant-2-2 and libhyphen0, and no system package was installed. iOS itself: not run; the
  determinism test and the first drive must be run on a real iPhone before go-live.

### Leftovers checked (worker D4, 2026-12-23)
- Test note (12-24, supervisor ruling): the dead driver's "out of the seat within 0.5 s" bar in
  `test_a_driver_who_dies_at_speed…` is measured on the server: the SMPCAR `rider-death` tick to the `seat` (in false)
  tick, at most 10 ticks. The RCON-polled time is printed as information only (each poll is a round trip; build 11
  read 0.51 s once on a loaded machine). SMPCAR lines carry `tick` for this.
- **Gear-lever sound order (both readings, ours kept).** The diplomat's pack plays its lever sound while
  `engine_clutch_upshift` is 1 with `engine_gear` in -1..1 (and `_downshift` with -1..0). The public variable list
  (IV wiki, "Pack Making JSON Animation Variables") says the clutch variables hold for the engine's `clutchTime` but not
  whether `engine_gear` reads the old or the new gear meanwhile. Ours (SmpCarVars): the gear changes first, then the
  clutch window, so the lever clicks on N->1, R->1 and into reverse, not on 1->2 or higher. The other reading (clutch
  first, old gear) would also click 1->2 (and R->N). No public source settles it; we keep ours. Browser check:
  cars/test_leftovers.py (one sound per lever shift, none past first).
- **Race HUD.** A car whose spec (the server's, in S_ADD) has no fuel use has no fuel bar or "out of fuel" note; no
  wear, no tyre dots (unless one is flat). Server hook `car-spawn <player> <model> <ahead> race`.
- **Pad buzz on the roll cap.** One short buzz (0.3 strong, 70 ms) as the cap starts holding the wheel back, at most
  every 0.6 s.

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

**Names (owner 2026-12-29; until then players saw the packs' own):** one name per car, ours, everywhere: the table is `CarNames`
(cars/physics, shared by server and client), with the kind ("sedan"). `display` in `index.json` and in the geometry file is the pack's own
name; it is shown nowhere and only tells `CarItemNames` which car an item from before that day is. Every tracked file (code, tests, docs,
`client/cars.json`) uses our neutral ids and names. A test that always runs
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

### Drawn-triangle masks (`car.json` `masks`, `parts[key].masks`)
The meshes are the packs' own geometry, every triangle kept. Many objects have triangles that a texture leaves fully
see-through: light bars and their roof mounts that only the police paints (not shipped) show, snow chains that only the
wheel's chained variant (not shipped) shows, slivers on blinkers, pedals, door handles, mud overlays over places no
paint has mud. They draw nothing at full resolution, but with mipmaps they pick up the opaque texels around them and
come back as a ghost. Some triangles are see-through in one paint and drawn in another. So the pack says, per object
and per texture it can wear, which triangles are drawn; **the client draws only those, at every distance**, for the
texture the car wears. The level-0 picture is unchanged by construction.
- **Which textures an object can wear:** a body object, every texture of every paint we ship (each paint's `textures`;
  `textureIndex` can swap among them). A part's object, the part's `texture`; a part painted with the car's paint
  (`texture: "paint"`) wears the body's textures. Untextured windows have no mask.
- **Rule (`cars_pack.tri_drawn`):** a triangle is drawn under a texture if any texel whose square overlaps the
  triangle's UV triangle (texel x = u × width, row = (1 − v) × height, both wrapping) has alpha ≥ the cut. The cut is
  26 (0.1, the cut-out) for every kind except `translucent` objects (mud, frost; blended), where it is 1. Any
  level-0 sample inside the triangle lands in one of those texels, so a triangle marked not drawn shows nothing at
  level 0 from any view.
- **Encoding:** `drawn` is the base64 of a bit string, bit k = byte k / 8, bit k % 8 (least significant first) = 1 if
  the object's triangle k is drawn, in the stored order (after the decal `layers` reordering). Padding bits are 0.
- **Omitted:** a texture under which every triangle of the object is drawn; an object with no such texture. Textures
  with the same mask share one entry (the usual case: the paints share their alpha). An object or texture missing
  from `masks` = draw every triangle.
- **Lights:** the masks are for the textured pass. A lit light's glow (IV draws its colour over the light's mesh) is
  the renderer's choice; the preview draws the glow only on drawn texels.
- **Size:** 159 objects carry masks over the 11 cars, 172 entries, 43 KB of JSON (5.3 KB deflated), against the
  1.0 MB up front.
- Tests (`test_cars_pack.py`): every mask equals `tri_drawn` recomputed on the shipped mesh for every car, paint
  and part; no hidden triangle has an opaque texel at any of 256 random points inside it; the union over the paints'
  main textures equals `drawn_triangles` (the bbox rule); the previews at rest and with doors, hood and trunk open,
  first and last paint, are pixel-identical with and without the masks.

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
  modifiers?, folded?, masks}}`. `masks`: the part's drawn-triangle masks, as `masks` below.
- **`masks`**: `{object: [{textures: [pack path...], drawn: base64}]}`, the body's drawn-triangle masks (below).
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
  - **`delta: [input, ...]`** (ours, set by `cars_pack.delta_inputs`): the listed lean inputs reach this modifier's ops
    as their change since the previous tick (the evaluator keeps each one's value from the last tick, 0 before the
    first; Python keeps it in the values under `<input>~prev`), and every other variable as usual. Rule: the modifier
    reads `acceleration`, `lateral_acceleration` or `turn_indicator` and would sum it, because it has no `set`, no term
    of its own and no z-only `move` that sets the result. Today that is `sideways_movement_math` in all 11 cars
    (`["lateral_acceleration", "turn_indicator"]`), nothing else. Why: the client feeds the true values, which the
    direct readers (the mirror ornament) want, and a running sum of a true value never returns to 0. With the change,
    the sum follows −0.5 × the true value, as the pack's coefficients mean. This departs from the pack's letter
    (IV sums whatever the input is) to keep its intent. Other inputs are never deltas: the odometer sums `speed` and
    must accumulate.
  - **Start value, settled:** a modifier with no `set` starts from the variable's current value (last tick's result),
    also for a variable no other modifier sets. Wiki (Pack-Making-JSON-Variable-Modifiers): `setValue` "Overrides the
    current variable value and the addValue portion", and the ops' table works on a running total C. Pack data:
    `odometer` is `+5e-05 × speed` with no set and no self-term, so it can only count by accumulating. Once per tick
    with `speed` in blocks/s, it adds 0.001 × the blocks moved, which is kilometres. Smoothing filters say so in the
    data: `acceleration_modified` = C + 0.75·a − 0.75·C = 0.25·prev + 0.75·a and `body_roll` = 0.75·prev − 0.25·smm
    have a self-term, while `sideways_movement_math` (C − 0.5·`lateral_acceleration` + 0.005·`turn_indicator`) does
    not. Under the packs' own rule it is a running sum, so it stays bounded only if those inputs sum to about zero over
    a turn.
  - **Inputs, not settled:** the wiki (Pack-Making-JSON-Animation-Variables) says only: `lateral_acceleration`
    "Centrifugal acceleration around yaw axis", "Unit is in M/Sec/Sec" (no sign); `acceleration` "Change in velocity
    of the vehicle"; `turn_indicator` "Current change in yaw" (no unit or sign for either). The pack data doesn't fix
    them, and what was read of IV's source (with permission) didn't cover how they're computed. A steady
    centripetal `lateral_acceleration` makes the roll chain run away to its clamp and stay there on a straight road.
    The packs' coefficients point the other way: a once-per-tick value of −0.5 × 5 m/s² gives a 2.5° lean, which is
    plausible. The pitch chain is bounded for any bounded input (body_pitch settles at −8 × acceleration_modified;
    the crocodile's at −12 ×), but its size depends on the unit: 5 m/s² clamps it at 12°, while a change of 0.25
    blocks/s per tick gives 2°.
  - **Ruling ("Later owner decisions" 14): the client feeds the three inputs as TRUE values from our physics.** The
    first drive fed them as 0 as a stopgap, but freezing the readers below (riders swaying, aerials, mud flaps, the
    ornament, the quad's springs) is not acceptable as the final state. Once per tick:
    - `lateral_acceleration` = the car's true lateral acceleration in m/s² (the wiki's unit; sign so that the body
      leans to the outside of the turn);
    - `acceleration` = the change of forward speed per tick, in blocks/tick (m/s² ÷ 400; `cars_pack.LEAN_ACCEL_PER`).
      In blocks/s per tick, an 8 m/s² stop would tip the bodies 13 to 31°, the crocodile's flaps 222° and the aerials
      64°;
    - `turn_indicator` = the yaw rate in degrees per tick (the wiki: "Current change in yaw"). Its coefficient is tiny:
      at 8 m/s² and 10 m/s it is −0.0115 of the 3.99 roll units. In °/s it would be 0.23; the pack data doesn't
      settle the unit.

    The one running sum reads them as `delta` (above). The direct readers get the true values. The ornament's two
    pulls are 0.03 × lateral_acceleration and 10 × acceleration: 0.24 through a steady 8 m/s² corner and 0.2 under an
    8 m/s² stop. That they match is the sign these units are the ones the pack was written for.

    Check (`cars_pack.lean_drive`, test `test_lean_chains_stay_bounded`): each car's own chain runs through the
    modifier evaluator (`delta` honoured), with the true inputs, over a 5 s corner at 8 m/s² and 10 m/s, then straight,
    and a 1 s stop at 8 m/s². Lean units (× the body's degrees per unit):

    | car | body_roll plateau | body °, roll | body_pitch at 1 s of braking | body °, pitch | back within 0.05 (roll / pitch) |
    |---|---|---|---|---|---|
    | quad | 3.989 | 2.0 | 0.159 | 0.72 | 0.75 s / 0.2 s |
    | prospector | 3.989 | 2.0 | 0.159 | 1.11 | 0.75 s / 0.2 s |
    | crocodile | 3.989 | 1.4 | 0.223 | 1.56 | 1.6 s / 0.55 s |
    | cagouille | 3.989 | 1.4 | 0.159 | 1.11 | 0.75 s / 0.2 s |
    | diplomat | 3.989 | 1.4 | 0.159 | 1.11 | 0.75 s / 0.2 s |
    | diplomat_estate | 3.989 | 1.4 | 0.159 | 1.11 | 0.75 s / 0.2 s |
    | hippo | 3.989 | 1.4 | 0.159 | 0.64 | 0.75 s / 0.2 s |
    | thunderclap | 3.989 | 1.5 | 0.159 | 1.11 | 0.75 s / 0.2 s |
    | vandal | 3.989 | 1.4 | 0.159 | 0.80 | 0.75 s / 0.2 s |
    | highwayman | 3.989 | 1.4 | 0.159 | 0.80 | 0.75 s / 0.2 s |
    | longhauler | 3.989 | 2.7 | 0.159 | 1.03 | 0.75 s / 0.2 s |

    Neither value ever reaches its clamp (±12, crocodile roll ±14), and the corner leaves pitch at 0 and the stop
    leaves roll at 0. The crocodile's chain smooths with 0.875 instead of 0.75, so its roll takes 1.6 s, not 1 s, to
    get back within 0.05.

    The wiki's meaning (quoted above) stays recorded for a later revisit. These are the readers that the stopgap's zero
    froze, and that these inputs bring back (`cars_pack.lean_uses`; the test
    `test_nothing_new_reads_the_lean_inputs` fails when a pack revision adds a reader):
    - every seat and every gauge, in all 11 cars: they lean with the body. Most gauges use the body's exact rotation;
      the diplomats' gauges roll a bit more (0.5 against the body's 0.35). The seats roll about twice the body
      (0.6 to 1.1 per unit) and most don't pitch, so the riders sway in their seats;
    - quad: the front shocks and springs turn with the body, and all four springs scale with `body_pitch`
      (front 1 − 0.15 × pitch, rear 1 + 0.135 × pitch: they compress and stretch). Item 14 drives them from our real
      suspension travel per wheel instead;
    - crocodile: the front and rear mud flaps swing against the pitch (−50 × `body_pitch`) so they keep hanging (they
      still swing back with `speed`);
    - cagouille, diplomat, diplomat_estate, hippo: the aerial whips around its base (1.5 × roll, 20 × pitch);
    - thunderclap: the mirror ornament, a damped spring on two axes. Its pull is set each tick (not summed) from the
      true `acceleration` (× 10) and `lateral_acceleration` (× 0.03), plus the real `pitch` and `roll`: 0.24 through a
      steady 8 m/s² corner (it hangs to the outside) and 0.2 under an 8 m/s² stop.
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
- `same_look`: the same colour where they overlap (within 30 summed RGB levels, at the overlap's centre and 0.7 of
  the way to each corner) in every texture both can wear (the body and painted parts: every texture of every paint)
  and at every mip level the client draws, or one of them cut out there. A fight can't show. No action. The mip levels
  are the client's own (`cars_pack.mip_chain` mirrors SmpCarTexture: up to 4 below the full size, each from 2 × 2,
  drawn when 2 of 4 are drawn, alpha-weighted colour; `test_mip_levels_mirror_the_client` pins it against the
  client's code). Pairs that matched only at full size (seats, exhausts, door cards, a glovebox lid, the truck's
  blinker) fought from 16 blocks on, where the client draws a smaller level.
- `decal`: different look, gap < 0.002. Its top triangles get a layer.
- `near`: gap ≥ 0.002. It holds.

**On top:** the face further out along the normal. At gap 0 (equal planes), the smaller triangle (a detail on a
panel). Equal areas (to 1e-6, so rounding in world space can't decide) go by the mesh's own order (source, object,
triangle index), so every instance of a part agrees. Layers are per mesh triangle and shared by a part's instances:
layer = 1 + the highest layer of what it sits on in any instance, repeated until nothing changes, at most
`DECAL_LAYERS_MAX` = 7 (the client clamps at 9 and adds up to 2 for lamps behind glass). The deepest stack today is 6
(the vandal's and the highwayman's sports rims); before, the cap of 3 and per-instance rounding left rim triangles
on the layer of what they sit on, and the truck's rims level with its axles. Examples:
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
  (`cars_pack.drawn_triangles`, the rule of "Drawn-triangle masks" for each paint's main texture): an object hidden
  by a visibility op at those values is left out, and so is every triangle that is not drawn in **any** of the paints
  we ship. That removes
  the parts that only show on the police variants we leave out (light bars and their roof mounts, the siren button)
  and the snow chains, which stay transparent until a part changes their texture. Untextured windows count.
- `bbox_body`, `bbox_wheels`: the same, split into everything but the road wheels, and the road wheels alone.
- **`floor`**: the body's floor for the physics hull's bottom (y, blocks). Rule (`cars_pack.floor_of`): only the
  model's object named `body` (no parts such as engines or seats, no axles or other objects, no wheels, no mud
  overlays), its drawn triangles at rest projected on the ground into a height map of 1/16-block cells (y at each cell
  centre, the lowest surface per cell; vertical faces cover no cell); `floor` is the height the lowest 0.25 block²
  (64 cells) of that map reaches. So a sump, an exhaust or a mudflap below the floor pan doesn't lower the hull.
  `bbox_body` still includes everything.

  | car | floor | bbox_body floor | packs' lowest collision box | tyre bottom | lowest seat |
  |---|---|---|---|---|---|
  | quad | 0.125 | 0.0625 (axles) | 0.112 | -0.2266 | 0.65 |
  | prospector | -0.1094 | -0.1875 (axles) | 0.100 | -0.4744 | 0.43 |
  | crocodile | -0.1875 | -0.1875 | 0.062 | -0.4866 | 0.5625 |
  | cagouille | -0.25 | -0.25 | -0.125 | -0.4688 | 0.1938 |
  | diplomat | -0.1875 | -0.3691 (engine sump) | -0.188 | -0.4125 | 0.18 |
  | diplomat_estate | -0.1875 | -0.3691 (engine sump) | -0.188 | -0.4125 | 0.18 |
  | hippo | -0.1562 | -0.1562 | 0.000 | -0.4453 | 0.5625 |
  | thunderclap | -0.1562 | -0.1562 | -0.062 | -0.3875 | 0.37 |
  | vandal | -0.3125 | -0.3133 | -0.188 | -0.4359 | 0.0937 |
  | highwayman | -0.25 | -0.2587 (engine) | -0.062 | -0.4547 | 0.1094 |
  | longhauler | -0.1867 | -0.1875 (axles) | 0.040 | -0.4688 | 0.7 |

  The quad's lowest body part is its axles (0.0625), 6 cm under the floor the rule gives (0.125, the body shell's
  underside). They sit between the wheels and ride with them, so the shell is the right bottom for the hull. The
  packs' collision boxes (all `interior` groups at floor level) mostly end higher than the drawn floor.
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
- **The world border** (2026-12-26): a wall to a driven car (`cars.physics.Border`, server and prediction). A border that
  closes in on a car (parked, asleep, driven or unloaded; checked before every physics tick, `SurvivalCars.border`:
  a car inside the wall for even one step would be flung): back inside, up
  to 16 blocks, where nothing is in the way and there is ground under it (never the void or a fluid it wasn't in), with
  its riders; otherwise it goes back to its owner like the void's, but whole (letter `car-letter-border`).
- **A write that fails on the way back** (`core/CarReturn`): nothing changes until cars.yml says "item, owed". Not
  written = the car stands as it was and it is tried again every 10 s; no item is handed out that the file doesn't know.
- **Portals:** cars don't use portals. A car driving into a portal block stops at its edge, pushed back one block, and
  the driver reads "cars can't go through portals: pick it up and carry it". Cars reach the Nether/End as items.

### Anyone can drive (*owner*): what protects a parked car
- No keys, no locks. Any player can drive any car away: theft is part of the fun.
- **Only the owner (whoever placed it; supervisor ruling 2026-12-22: the item is tradeable and carries no owner, so a
  friend given or sold a car owns it once they park it) can pick the car up** (sneak + right-click with an empty hand, from outside), only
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
- **Getting in** (rulings 2026-12-22, `core/CarSeats`; the server's own ray from the eye against the car's box gives the point and the face): a click on a **side** face takes the free seat nearest the clicked point, seen from above (the driver's door drives, the passenger's door rides, a rear door rides in the back); a click on the **front, back, roof or bonnet** takes the driver's seat if it is free, else the nearest free seat (a lazy friend who clicks a car expects to drive it). A car without side doors (every seat within 0.2 of the centre line: the quad) treats every click that way: it drives if free, else the pillion. The trunk lid is the trunk's click, as before. A full car says so and nothing else; a click never puts anyone in the trunk place; when the look misses the box, the wheel if free, else the first free seat. Seat changes from inside: the car menu (`C_ENTER` from a rider of that car, `core/CarSeats.change`): a free seat → they move, the driver's seat too (they take the wheel, also while it rolls; the owner's note fires as for any new driver); a taken seat → "someone sits there"; the trunk place is never reached from a seat, nor a seat from it. Sneak to get out. **Getting out** (ruling 2026-12-22, `core/CarExit`): beside the door of the seat you left (from the seat point, out to that side by half the car's width + 0.6, on the ground within a block of the car's floor, facing the way the car faces); blocked (no two free blocks for the whole body, no ground, lava, fire, a harmful block) → the other side, behind, in front, the nearest free spot within 3 blocks; vanilla's roof spot only when nothing fits. Never inside the car's box. The same for every way out (sneak, pickup, wreck, the driver replaced, a server stop: vanilla's dismount teleport is pointed there); the trunk place starts behind the car.
- **Overturned cars** (coordinator's default 2026-12-22, the owner may veto): anyone may set a car that is off its wheels (`CarState.offItsWheels()`: still 1 s or more without a loaded wheel on each side, at any angle: roof, side, jammed in a gap), still and empty, back on its wheels with sneak + right-click: same spot and heading (its nose's direction; nose-down, where its roof points), on the ground under it, at rest and parked, damage and everything else kept. Refused with a line while anyone is in it, while it moves, or with no room to stand it upright (a car nose-down in a narrow ravine: its owner picks it up instead, sneak + right-click with an empty hand, which wins over righting for the owner). One-time hint on clicking an overturned car; /help cars line.
- **Restored cars are parked at once**: a car stood up from cars.yml is empty and at rest, so its parking-brake latch (`CarState.parked`) is set before its first substep (`core/CarRestore`): it never creeps on a slab road. Passengers can't steer. If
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
- Only in the season worlds (`qol.worlds`) and on the creative test plot (`test-guard.worlds`, Settings.play: owner
  12-24, cars are tried there; its own registry `cars-testworld.yml`, archived on launch day; a car's entities are
  TestGuard-trusted, so the plot's display cap never refuses one); the deathmatch, KitPvP and the museum never register
  the recipes or let a car be placed.
- **Names (owner ruling):** players see the pack's real car names in game; those come only from the private config
  (gitignored, like `smp/private/polish.yml`) as a display-name override per car id. Tracked files (docs, config,
  tests, help text) use the ids above (`client/cars.json`) and their kinds, which are also the fallback when no override is set.

### Survival, as built (2026-12-22, smp-polish `SurvivalCars`, `CarStore`, `CarModels`, `CarParts`, `CarMenus`, `CarWorkshop`)
- **One authority:** `cars.yml` (`CarStore`, atomic temp-file + move, fsync). Written in the same tick, before anything is
  handed over, on every structural change: build, place, pickup, trunk click/close, refuel, tyre, repair, paint, return.
  Positions follow every 30 s and with the world's own save, off the main thread; an older background picture never
  lands on a newer one. A file that can't be read turns cars off (admin note, log line) and is never written over.
- **Items owed:** an entry flagged `owed` is an item its owner hasn't surely got (built, picked up, returned). It clears
  once the item is in their inventory and their player data is saved, or the mail with it is on disk. Still set at their
  next login (a crash in between): they get it then, one generation on, so a copy that did make it is wreckage.
- **Trunk crash window:** each trunk click is written (cars.yml + the clicker's player data) in the next tick, as /vault
  does. A hard crash inside that one tick (≤ 50 ms) can repeat or undo that one click; a vanilla chest's window is until
  the next autosave (minutes).
- **Standing up:** every 0.5 s, a placed car whose surroundings are loaded (chunks with their entities) is stood up from
  the registry; a saved spot now inside blocks (> 0.4 deep) moves to the nearest free spot up to 6 up / 4 aside, else the
  car goes back to its owner ("walled in"). Cars whose world isn't a season world here wait untouched (`/smppolish cars`).
- **Faked slow link (cheat):** a client delaying its acks to keep old server values (modsGraceMs 850): measured at ping
  60, extra blocks per governor ramp / with an emptied tank: 0 s −2.8/+10.2, 0.25 s −1.8/+10.7, 0.45 s −15.3/−13.9,
  1 s −57.2/−47.2, 2 s −103/−269 (delay costs more than it gains). Pinned: ≤ 1 block per ramp, ≤ 12 blocks per tank
  (`NetSimMoreTest.aFakedSlowLinkKeepsOldValuesOnlyBriefly`).
- **A held right-click** repeats every 4 ticks: the click that parks a car does not also open its trunk or seat the
  placer, and the click that picks one up does not park it again, for as long as it is held (no gap over 0.45 s; found
  by the e2e).
- **Trunk place** (later owner decision 8): the saloons' `trunk_seat` is one more rider place after the seats
  (`CarFit.Fitted.trunk`, CarNet `Body.normal` = the seat count, so its `S_SEAT` index is the seat count). Seat choice,
  C_SEAT by number and the car menu never reach it; only the trunk menu's tenth slot ("Climb in", or who is in there;
  the second row is one-item buttons, so nothing can be stored there). Out by sneaking, put down behind the car or the
  nearest place a player fits within 3 blocks. Every rule that puts riders out (pickup, wreck, void, portal, stop,
  quit, death) loops over all places, so it covers this one. Inside: no use, attack, drop, eat, place, break, bow,
  throw, guns or car menu; crashes, rams and blasts treat them as an occupant. The lid bit (`S_STATUS` flag 2) is set
  while anyone has the trunk menu open; the client hides the rider with the lid closed, the server sends them as usual.
- **Who a car belongs to (supervisor 2026-12-22):** whoever parks it; until it is first parked, whoever built it. A car
  item traded before it was ever parked goes back to its builder when it is returned (the void, walled in), not to
  whoever held it; nobody tracks holders.
- **Trunk size cap:** a trunk holds at most 1 MB serialized (`CarMenus.TRUNK_BYTES`; cars.yml carries every trunk whole,
  and the open trunk is one packet: a shulker of 27 full random-text books is 6 MB and gets its holder kicked). Anything
  more is refused with `car-trunk-heavy` and stays where it was (click, shift-click, number key, offhand swap, drag); an
  older trunk already over it still opens and can be emptied.
- **Riders and their own car:** its three click boxes are hidden from everyone sitting in it (`CarNet.boxes`, shown again
  on every way out), so a rider's right-click is a right-click in the air: food and drink for all, guns and frags for
  passengers; the driver's weapons are refused with `car-hands-full`, once per drive. A driver's click that the
  driving client swallowed says so with `C_NOTE` (reason 1): the same line, in the same once-per-drive count, only
  when the server sees them driving with a gun, grenade, bow, crossbow or trident in either hand; else nothing.
- **Blasts:** a car is hurt once per explosion, at the explosive's `ExplosionPrimeEvent` (a blast that breaks no block,
  mob_griefing off or TNT in water, sends no explode event); explosion damage to someone in a closed car is cancelled,
  never passed on.
- **Odometer:** `Entry.odometer` (blocks driven, from the server's own motion, saved with the car), sent in `S_ADD`
  (tenths of a block); the client counts on by itself (supervisor 2026-12-22).

### Cars go-live checklist (owner, on the homelab; workers never run these)
1. `./ops.sh pregen 5000` with nobody online, days before (DEPLOY.md § launch; covers the 3,000-block driving area the
   owner chose; Chunky, ~1 GB at 3,000, ~35-40 min; more at 5,000). Check with `./ops.sh console` → `chunky progress`.
2. `smp/private/cars-geometry.json` and the private car pack built (`python3 -I tools/cars_pack.py`), the pack pushed with the client.
3. `cars.enabled: true` in the season config; restart; the log says `cars: 11 models, … cars in the registry`
   (else `cars: OFF here: <why>`).
4. In game: craft a workshop, build a quad, park, drive, pick up; `/smppolish cars` lists it.
5. Back up `data/smp/plugins/smp-polish/cars.yml` with the world (the backup job copies the plugin folder).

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
12. **A car belongs to whoever parks it** (supervisor's default, 2026-12-22): the item carries no owner. Ownership
    (pickup, map marker, the three-car limit, the "someone drove your car" note) starts when the item is placed and
    ends at pickup, so a car that is given away or sold is fully the new holder's.
13. **Browser arithmetic: fix our code, not the compiler** (coordinator, 2026-12-22). The browser proof found four
    operations where TeaVM's output differs from Java's: unary minus on a floating value (compiled as `0.0 - x`, so
    a negated `+0.0` stays `+0.0`), `Math.round` (halves away from zero), `Double.isInfinite` (true for NaN) and the
    ordered comparisons with a NaN operand (the other branch is taken). The car core and the netcode avoid all four
    (helpers in the core's `M` class, non-finite values refused before any comparison, a source-scan test in gradle;
    § Physics "Determinism"), and a browser test holds both lists: the operations the core may use must be equal,
    and the known differences must be exactly these. **Post-launch, possible:** patch TeaVM in `client/fix_teavm.py`
    to Java's semantics for the whole client (a real negate, Java's round, exact isInfinite, NaN-correct branches).
    Not done before launch: the whole client was tested on today's arithmetic and would need re-proving.
14. **The packs' small motions stay alive: lean inputs come from our physics** (coordinator, 2026-12-22; feeding 0 was
    the stopgap for the first drive only). Riders swaying in their seats, aerials whipping, mud flaps hanging, the
    mirror ornament swinging and the quad's springs working are part of why these cars feel alive. The client feeds
    TRUE values: `lateral_acceleration` in m/s² (the body leans to the outside), `acceleration` as the change of
    forward speed per tick in blocks/tick, `turn_indicator` as the yaw rate in degrees per tick. The one modifier that
    would sum a lean input without bound (`sideways_movement_math`) carries `delta` in car.json and reads the inputs'
    change per tick, so it follows the true value and returns to 0 (§ Pack, `modifiers`; the renderer's evaluator
    honours the same flag). The quad's shocks and springs are driven from our real suspension travel per wheel. Proof:
    `test_lean_chains_stay_bounded`, about 4 lean units of roll at 8 m/s², 0.16 of pitch under an 8 m/s² stop, never at
    a clamp, back to 0; § Pack's guard test pins every reader. Still to show: sheets of a steady corner and a hard stop
    for every car.

## § Supervisor hand-over (2026-12-23)

The cars work changed hands on 2026-12-23. What a successor needs that is not in the sections above:

- **State of `cars`.** The last head with the supervisor's own green gate (gradle `check jar` with the pack geometry:
  640 tests, 0 failed, 0 skipped, run once) is d615a2f: physics (wave 3), netcode protocol 5, pack, the survival layer,
  the renderer and the driving client. On top of it sits netcode worker 4's protocol 6 (8a615c2), merged as a
  candidate: its gate result was not in when this was written, the client has not been built or browser-tested with
  protocol 6, and no protocol-6 site exists. The driving client's last commits (after c7231cda5, up to 917cd95 on its
  branch) and `integrate` are not merged.
- **Open, in order.** (1) the gate on the protocol-6 merge; (2) the protocol-6 client build and the 5 s dead-line
  browser test (red on protocol 5: the picture runs ~30 blocks ahead; bars: within 5 blocks during the stall, within
  max(before, 2.5) from the return on, under 0.5 within a second, one stall at most one correction); (3) clicking a
  moving car (below); (4) the driving client's small items (touch Use at the wheel with food in hand, the second-engine
  arithmetic check reading 5 passed, a car on its side against a block recoverable by a player, driver's-seat pictures
  without tutorial toasts, no text promising refuelling from the seat); (5) netcode reruns on a real server with a
  protocol-6 client, the group-of-three exit test's set-up, and the cells never examined (§ Netcode Open); (6) "bad
  news taken late": the step-stamped `S_MODS` of § Netcode Open is designed, not built (interim pin 99.75, target 1
  block a minute); (7) merging `integrate`; (8) a passenger's death and a death by gunshot at speed are untested;
  (9) an end-to-end review of the survival loop and the discovery path, and the credit for the pack's authors;
  (10) the owner's hand drive (chase camera, first-person arms, idle creep, lights, the truck's grille, the power
  slide that was not achieved: § Physics hand-over).
- **Clicking a moving car (ruled, not built).** Measured as a watcher at 10 m/s: the rear door seats 4 of 4 on a good
  link and 0 of 4 at ping 250, the tail 0 to 1 of 4, and air ahead of the nose seats up to 2 of 4. Vanilla moves the
  Interaction boxes on the client every third tick with no interpolation, and the server's seat ray uses the pose now.
  Ruling: the client picks against the car as drawn (the server's click boxes in car coordinates) and sends `C_PICK`
  (9; `CarCodec.pick(car, button, x, y, z)`, delivered to the plugin as `Host.pick`). The server checks that the car is
  watched, that the point lies inside the click boxes, reach (vanilla entity reach plus speed × min(measured delay,
  0.5 s), pinned, with a test that a pick from 12 blocks is refused) and every rule a click meets today; the seat comes
  from the claimed point; an Interaction click and a pick in one tick count once; nearer blocks and entities on the ray
  win; a standing car behaves as before. Bars, at no delay, ping 60 and ping 250, at 10 and 15 m/s, 4 goes each: the
  visible rear door 4 of 4 in that seat, the front door of a two-row car 4 of 4 in the front seat, the visible tail
  4 of 4, air 0.75 ahead of the nose 0 of 4.
- **Browsers.** Chromium and Safari are the supported browsers. Firefox is used only as a second engine for the car
  arithmetic (it matches the JVM bit for bit); no game test runs there. WebKit cannot start on the build machine, so
  Safari on a phone is unverified.
- **Rules of the gate.** A red run is reported red with its cause and run once; no bound moves without the written
  rule and a frame-by-frame reason; a new message type in the simulator draws its loss and jitter from its own stream.
