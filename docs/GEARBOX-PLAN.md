# Gearbox: real gears, automatic or manual (LIVE since 2026-12-29 20:55)

Owner, 2026-12-27: "There should be more gears. Why does a [thunderclap] only have like 3 shifts?", the drag strip manual, drift
and the smp with a choice, and "the top speed is 130, but it reaches there so fast, it feels like terminal velocity".
Status: LIVE since 2026-12-29 20:55 with the racing update, acceleration CALM (what changed from the first plan is written in here). The owner's last test drive
was cancelled by the owner; they had chosen CALM in an earlier one. Speeds: 1 block/s = 3.6 km/h; game gravity is 16 m/s².

## 1. What is wrong (measured on the code of 32e6adb3: flat road, full throttle, the pack's geometry)

| race car | upshifts at (km/h) | ends in | rpm there | 50 / 90 / 97 % of top (s) | pull left at 95 % (m/s²) |
|---|---|---|---|---|---|
| thunderclap | 52, 87 | 3rd of 6 | 6010 of 6800 | 1.20 / 2.76 / 3.14 | 6.9 |
| vandal | 52, 87 | 3rd of 6 | 5999 | 1.38 / 3.23 / 3.68 | 5.6 |
| highwayman | 41, 78 | 3rd of 6 | 5980 | 1.78 / 4.18 / 4.84 | 3.3 |
| diplomat | 39, 78 | 3rd of 6 | 5982 | 1.88 / 4.22 / 4.85 | 3.5 |
| diplomat_estate | 31, 72 | 3rd of 6 | 5982 | 1.89 / 4.29 / 4.98 | 2.8 |
| hippo | 27, 67 | 3rd of 6 | 5961 | 2.08 / 4.45 / 5.22 | 2.3 |
| cagouille | 20, 64 | 3rd of 6 | 5930 | 2.44 / 5.67 / 6.88 | 1.4 |
| prospector | 18, 28, 38, 56, 82 | 6th of 8 | 5271 | 1.48 / 4.47 / 5.43 | 2.1 |
| crocodile | 14, 21, 30, 44, 65 | 6th of 8 | 5216 | 1.83 / 5.73 / 7.82 | 0.8 |
| quad | 13, 19, 27, 40, 59 | 6th of 8 | 5128 | 1.61 / 5.33 / never | 0.2 |
| longhauler | 17, 37, 58, 87 | 5th of 7 | 2979 of 4200 | 2.44 / 6.94 / 8.71 | 0.9 |

The smp's cars have the same gears; the road cars end in 3rd too (thunderclap: 108 km/h, 90 % after 2.65 s).

- **Gears nobody reaches.** One ratio spread for every car, and a final drive that puts top speed in the middle of it. `RaceSpec`
  raises the top speed by 1.2 and leaves the final drive.
- **The "terminal velocity" is the governor.** Air drag at 130 km/h costs the race vandal 0.4 m/s² while its engine pushes about 6.
  The governor then takes the whole push away over the last 2 blocks/s: 6.0 m/s² at 3.5 s, 0.9 at 4.0 s.
- **An upshift costs nothing** (the drive is handed over in full), so a manual driver could never gain anything.

## 2. Design

### Gears
Shift speeds as shares of the car's top speed; the last gear meets the limiter at 1.10 × top: room for the
slipstream's 8 % and a descent.

| car | gears | upshifts at (share of top speed) |
|---|---|---|
| thunderclap, vandal | 6 | .33 .47 .61 .75 .88 |
| diplomat, diplomat_estate, highwayman, hippo | 5 | .32 .50 .68 .85 |
| cagouille | 4 | .36 .60 .88 |
| crocodile | 6 | .30 .41 .54 .69 .86 |
| prospector | 6 | .32 .43 .55 .68 .82 |
| quad | 6 | .26 .36 .48 .63 .80 |
| longhauler | 7 | .25 .32 .40 .50 .64 .80 |

- The final drive follows the car's own top speed, the race car's from its raised one. `fitStartGear` stays: first gear still pulls the
  full car up a 1:2 slab road. The 4x4s and the quad keep the PUSH of their crawler gear, not its ratio: their engines are up to
  1.8 times stronger now, and with the old ratio a prospector climbed the quad in front of it (GroupWedgeTest: 1.05 blocks, was 0.12).
- Limiter 6800 (truck 4200); the automatic shifts at about 93 % of it.

### The pull fades, the governor is never felt
Targets for race cars: 50 % of top as today, 90 % at 1.2 × and 97 % at 1.5 × today's time, same top speed, lifting off at top speed slows by
at most 4 m/s². Smp cars (owner: the softer approach there too): 90 % at 1.1 × and 97 % at about 1.3 × today's, lift-off 0.6 m/s² by the
air alone (crocodile 0.3), 0.9 to 1.9 with the engine. It was 2.25 at first: see "The handbrake" below. The cagouille gets to 90 % at 1.00 × and
the crocodile at 1.05 ×, and both change into their last
gear later than first planned: the last gear can't carry a 1:8 hill, and one gear lower they sat on the limiter, 11 to 14 % slower than before.

**Drag alone can't do all of that** (prototype, spec values only): balancing the engine by drag with the thunderclap at 90 % in 3.3 s needs a
drag of 15.7, and lifting off at top speed then brakes at 10 m/s². So two parts:
1. **Air drag** up to the lift-off limit (race about 3.5 m/s² at top speed, smp about half).
2. **A power fade over the whole upper range** for the rest: push × (1 - k · x^p), x = speed / the speed allowed here, k solved per car so
   that push = drag + rolling exactly at x = 1. It takes the governor's place: no edge, and grass, water, a damaged engine and the slipstream
   (they change the allowed speed) get the same smooth approach. Only beyond x = 1 is the rest faded out, by 1.05: the safety net.
- The slipstream (8 % more allowed speed) divides drag by scale³, and `Slipstream.power` becomes 1: one cause, one effect. Its wake is
  retuned after that on the race-handbrake side.
- `CarSpec.topSpeed` keeps its value: the server's speed check reads it.

### Shifts
| | automatic | manual, at 88 to 97 % of the limiter |
|---|---|---|
| thunderclap, vandal | 0.12 s | 0.06 s |
| the others | 0.18 s | 0.09 s |
| longhauler | 0.35 s | 0.175 s |

The wheels keep about half the push during it. A manual shift outside that window takes the automatic's time.
Truck: 0.22 s by hand. Measured over 400 blocks, shifting at 91 %: 0.05 to 0.2 s gained by class; at 75 % up to 0.2 s lost.
**The automatic on a hill:** it changes up only if the next gear holds the car there (it hunted on nearly every slope before).

### Manual
- **The clutch works by itself; the engine never stalls and nothing breaks.** Too high a gear just pulls weakly.
- **Up / down:** one gear per press. At the limiter it bounces (that costs push) and stays: it never shifts by itself.
- **A downshift that would over-rev is refused** with a short sound, but the press is remembered for 0.25 s and done if the revs fit by then.
- **Standing still it drops to first.** Reverse as today, automatic or not: hold the brake at a standstill, the throttle to go forward
  again. No neutral to land in by accident; on the held grid the throttle revs the engine freely.
- **Launch:** no clutch key. Throttle on the held grid; the revs follow the pedal (up in 1.2 s), let go
  at 55 to 75 % of the limiter (the green mark under the revs bar): 0.13 to 0.17 s better than flat out, which spins the tyres. The drag
  strip holds the car for 3 s with a count for it; the same rule holds in both gearboxes and after a reset's 1 s hold.

### Drift cars
Their own table (gears, final drive, shift revs, drag, torque) with exactly today's race values, so slides don't move when race cars do.
Behind a spec switch, off until the drift side turns it on: no upshift above 10° of slide, while the car turns 0.35 rad/s more than its path
needs, or for 0.5 s after. In manual the gears next to the right one must keep at least 60 % of the push at `Drift.pace`.

### State, input, network
- `CarInput` flags: bit 4 = manual, bit 5 = shift up held, bit 6 = shift down held; bit 7 stays 0. The server steps with the same bits;
  both shift bits at once do nothing.
- `CarState` (new format): the shift bits of the last step (a held key shifts once), the remembered press and its time, whether this shift was
  timed well, and server-owned `manualOnly` (the drag strip), sent with `CarModifiers`.
- `CarSpec`: format 4 or higher (1 to 3 are taken). `Net.VERSION` 8: a browser with an older client gets no car messages until it reloads,
  the existing rule. Client and server go out together.

### Choosing it
One switch for smp, racing and drift: in the car menu (R) everywhere. Remembered by the browser (`smp.car.manual`), so a phone can stay
automatic while the PC is manual; the server only tells the client what was clicked (`S_BOX`) and reads the choice off the controls. Default
automatic. On the drag strip the car is manual whatever the choice, and the line there says so.

### Controls (manual only; in automatic nothing changes)
Taken at the wheel today: W A S D, Space, Shift, H, K, R, F5, E, T, 1-9 and the wheel (hotbar, for eating), right-click with food in hand; C is zoom.

| | up | down | why |
|---|---|---|---|
| mouse | left click | right click (with food in hand it still eats; the racing menu's item opens it while standing) | a driver's clicks do nothing today, and that hand is free |
| keyboard | X | Z | next to each other; X is only creative's "load hotbar", Z a gun key (a driver's guns are off, as with R) |
| controller | RB | LB | what racing games use; the hotbar moves to d-pad down (tap) |
| phone | a button above the throttle | a button above the brake | only shown in manual; the drag strip has one big "up" for the other thumb |

The racing menu's item and the restart item (always in the hand while racing) take a right-click or a tap only while the car stands;
rolling, the right-click is a shift down (a phone's tap does nothing). A phone's taps on the picture only look unless "Screen taps" is set
to use; as it comes, its way to the race menu at the wheel is the car menu button. The client then tells the server (C_NOTE, NOTE_WHEEL_CLICK), which
says it once per player (`hint-race-menu-rolling`): R, X on a controller or the car menu button. The car menu has "Race menu" in time
trials, on drift maps and in the proving ground. The item's name over the hotbar ends in "when stopped" there: the client only draws it
so, the item isn't changed (a changed item would swap in the hand). In automatic the item works at any speed.

### Screen, sound, feel
- HUD: the gear large, the revs bar with a shift light from 88 % of the limiter, red at it and on a refused change; no light in the last gear.
  One line when needed: how to change up on the first drive, on the limiter, in too high a gear.
- Sound: the engine loops already follow the revs; the limiter's bounce, the refused downshift and the shift itself need checking by ear.
- Feel, no physics: wind that grows until top speed in both views, a small widening in first person, a very light shake above 85 % with
  an off switch in the settings.

### Words (Messenger / Hints)
First time on the drag strip, first manual drive, the menu's own line, one hint after 2 s in too high a gear or on the limiter
("shift down: Z"), `/help driving`. Each names the key of the device in use.

## 3. Boards
Owner: automatic and manual share one board, with an "M" beside a manual time (any of the lap driven by hand). The aimed gain is under 1 %, about what one clean corner
is worth. Every race board restarts once anyway (the spec's bytes are in the layout key).

### The handbrake (found 2026-12-27, measured at the same start speeds)
With the first values most smp cars turned less in a handbrake turn than before the gearbox. Two causes, both fixed in the cars:
- Air drag slowed the car in the turn. Hence 0.6 instead of 2.25 m/s² on the smp.
- The automatic's clutch may carry 1.25 × what the engine could make. Coasting, that stronger engine held the wheels the handbrake had just let
  go, and with them the rear. While the driven wheels are slower than the road it now carries at most twice the engine's braking.
Rule (`handbrakeTurnsAsFarAsBefore`, mean of 13 start speeds, road and grass, 0.8 and 0.6 s): every smp car turns at least 95 % as far as before.
The lower drag also made the per-car fuel setting unnecessary: one setting again, every range within 5 % (cruise, flat out, stop and go).

## 4. Risks
- Every recorded hash with a car in it moves (`DeterminismTest`, `PileBitsTest`, `UntouchedCarsTest`): each new number gets its reason.
- More drag means less coasting and more fuel per throttle at speed on the smp: measure blocks per fuel unit before and after.
- Corners taken with a lift, the lap bot and the medals change: reference laps are made once, at the end, by the race-maps side.
- Hills: the fade must not take the pull a car needs to climb at speed; the stair, step and laden-start tests stay as they are.
- Netcode: a shift press must survive a correction and a replay without shifting twice.

## 5. Tests
1. Red first: every car uses every gear on the way to top speed; no 0.1 s step of the pull above 1.5 m/s² outside a shift; lift-off at top speed ≤ 4 m/s².
2. The three times per car (race and smp), top speed within 1 % of today, no gear hunting on a 1:2 slope and at steady part throttle.
3. Existing tests unchanged: steps, stairs, crawler gear, shifts under power, kick-down, launch slip.
4. Manual: one press one gear, held key, refused and remembered downshift, limiter, standstill, reverse, perfect / late / no shifting timed.
5. Network: presses under loss and correction, old client, both bits at once, a client that claims automatic on the drag strip.
6. Drift: the table equals today's race cars; the push at `Drift.pace` per gear.
7. Browser: keys, mouse, pad, touch, HUD, hint texts, the choice remembered across a rejoin and between servers.

## 6. Settled: the ravine drops
Two fixed drops of `CarsTest#aCarStuckInARavine...` were red after the gear change (the quad never asleep, the longhauler 0.158 block in a
wall for one tick). The cause was the push-out between two walls that both touch, not the gearbox; the wall fix (fb2d7d6c) cured them.
`StuckProbe` (cars/physics, test classes; a tool, no test) does the same drops from 900 heights.

## 7. Also red (nothing ships before they are green)
The limits stay as they are.
- `SlipstreamTest`, `NetSimSlipstreamTest`: a car in the tow draws level only after 290 to 330 blocks, the small ones never. To be retuned
  for calm by the drift worker.
- `SpinCatchTest`: 4 spins on grass, estate and highwayman at half their top speed (none on the road).
  Both belong to the drift worker's retuning after their merge; everything else of the cars' tests is green.

- `TrackRulesTest` ridgeway.yml: its 37-block right-hander is taken at 82 % of the fastest cars' top speed (87 % before) and counts as
  medium, so one fast corner is left where two are asked. Fixed on race-maps (fbf64d84, the bend widened); red here until that is merged.

Browser tests: run them WITHOUT `SMP_CARS_GEOMETRY`, they are written for the test shapes. With the real ones the quad cannot shove an empty
cagouille (`test_a_car_left_while_another_pushes_it...`), the same before the gearbox. Two controls within one frame are one press: the client
reads them once a frame (a hand never does that; the test did, 8 ms apart).

Settled 2026-12-27: the wall fix is in, the pinned hashes were renewed once (reasons in the tests; the contact solver moves all 16,000 test
pairs exactly as before). Three cars shoving a quad against a wall lifted one over it at calm (20 of 22 starts, none at full): shoving at
a crawl is now at full pull, as against a block step.

## 8. Acceleration: calm (the owner's choice, 2026-12-27)
With every gear in use the shifts went by too fast to be felt, on the smp and in races. The owner drove two calmer strengths and chose the
stronger one for both: "Calm is perfect, for both SMP and racing". `CalmFeelTest` holds it: no gear's time, 0-60 or 0-100 may move by more
than 3 % without asking again. The strength is a value per server (`cars.acceleration`, `race.acceleration`: calm, or full = the engine as
calibrated); the numbers per car are in `Pull`.
- The engine stays as strong as it was. What rolling, the slope, the air, a block step or a shoved car takes is met in full; only
  a share of the push left over speeds the car up. So top speeds, block steps, shoving, braking and reversing stay as they were;
  a 1 in 8 hill is climbed 2 to 10 % slower.
- Lifting off is the same at 90 % of top speed; at half speed up to 0.4 blocks/s in the first second differs (race quad 0.7),
  because another gear is in.
- Fuel goes by the pedal. An uphill shift keeps the drive. `CarState.against` is how much another car stands in the way.
- quad, crocodile, prospector (changed after the owner's drive): they pull away in second on level ground and take the crawler at once on
  a hill, against a block step, in deep ground or shoving a car. By hand too: standing the right one is in, rolling the driver changes.
- Coasting far sideways (30 to 45 degrees) the clutch lets go: the engine's braking brought more handbrake turns to a stop halfway.
- The automatic also changes up under full load when the car has all but stopped gaining (under 0.25 b/s2 left) near the shift point and the
  next gear pulls at least 1 % harder (`CarSim.stuckGear`): on grass the quad sat in 5th at 15.6 b/s where 6th by hand did 16.3.
- Full throttle downhill is never slower than coasting: `CalmFeelTest#fullThrottleDownhillIsNeverSlowerThanCoasting`, all 11 cars, smp and
  race, automatic and every gear by hand. Past top speed, where the engine is off, up to 3 % is allowed.
- Server cost on the Celeron (pc3), us per tick, main -> gearbox: eight cars driving 2,210 -> 1,530; two piles of four 2,560 -> 2,840.
  (Measured on 22a5dea4, before `stuckGear`.)
- A start with too many revs loses its drive for 0.28 s: 0.07 to 0.17 s over 30 blocks (race cars).

Seconds 0-60 / 0-100 km/h / shortest gear from the one it pulls away in up to the last but one (full throttle, automatic, flat road, the
pack's geometry; for the three 4x4s the gears from second on):

| car | smp full | smp calm | race full | race calm |
|---|---|---|---|---|
| quad | 5.6 / - / 0.3 | 8.3 / - / 1.5 | 3.7 / - / 0.4 | 5.2 / - / 1.5 |
| cagouille | 3.4 / - / 1.0 | 10.6 / - / 3.7 | 2.8 / - / 1.1 | 5.0 / - / 2.9 |
| crocodile | 4.0 / - / 0.4 | 11.9 / - / 2.7 | 3.0 / - / 0.4 | 5.8 / - / 1.7 |
| prospector | 1.9 / - / 0.3 | 8.2 / - / 2.7 | 1.6 / 5.4 / 0.4 | 4.2 / 12.2 / 2.0 |
| diplomat | 2.3 / - / 0.6 | 6.0 / - / 2.4 | 1.9 / 4.4 / 0.6 | 2.9 / 8.1 / 1.8 |
| diplomat_estate | 2.3 / - / 0.5 | 7.0 / - / 2.4 | 2.0 / 5.7 / 0.6 | 3.1 / 9.8 / 1.6 |
| hippo | 2.7 / - / 0.5 | 10.0 / - / 3.0 | 2.4 / - / 0.6 | 5.1 / - / 2.1 |
| highwayman | 2.3 / - / 0.6 | 5.6 / - / 2.2 | 1.8 / 4.3 / 0.6 | 2.7 / 7.6 / 1.5 |
| thunderclap | 1.5 / 3.1 / 0.3 | 4.4 / 12.3 / 1.7 | 1.1 / 2.3 / 0.3 | 2.2 / 5.4 / 1.3 |
| vandal | 1.7 / 3.6 / 0.4 | 4.6 / 12.8 / 1.8 | 1.3 / 2.6 / 0.4 | 2.3 / 5.7 / 1.4 |
| longhauler | 4.1 / - / 0.4 | 13.0 / - / 1.6 | 3.2 / - / 0.4 | 5.7 / - / 1.5 |

Not changed yet: medal times, records and reference laps belong to the old cars. Drift: the driving is to stay as in the owner's drift drive
(never on the calm engine); its handling is expected to change again later.
