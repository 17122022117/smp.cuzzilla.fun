# Drift mode: plan

Asked for by the owner (2026-12-27): the handbrake is "unusable" in racing, so make a mode that is about drifting. The smp's cars
stay as they are. **Status: LIVE since 2026-12-29 20:55 (main 9ec97b09) with points, boards
and the picture menu. The owner drove it: the MIX of the handling stays for now, but "it'll probably have to be changed later".** In work on branches:
drifting with others and a time limit (`drift-together`), two highways (`drift-highway`).

**In short**
- You can now hold a slide with plain keys, in every car, as long as you like. The computer's test drivers never spun out of one.
- (Done: the owner's drives, the points, the race menu.)
- The handbrake in normal racing has its spin catcher, and races (only races) a slipstream. Both are in the same drive.

**Decided by the owner (2026-12-27)**
1. Everybody drives a map at the same time, as ghosts. Tandem later.
2. A crash costs only the combo that isn't banked yet, never the run.
3. The spin catcher for normal race cars: yes. The race boards start again once.
4. Leaderboards both ways, all cars together shown first, then per car.
5. Slipstream: yes, in races only; races and time trials get separate boards.
   - **Changed by the coordinator (2026-12-28):** the first instruction was no lines of air with few particles. Now Low, which every new player
     starts with, keeps short, faint ones: without them a new player would never see the slipstream. Reduced motion stays at none.

## How it feels
- **You ask for an angle with the keys, and the car keeps it.** Hold W: the slide stays. Key into the bend: more angle, tighter.
  Key against it: less angle, and held on, it swings over to the other side. Let everything go: straight again in under a second.
- **Three ways in:** key + a flick of the handbrake (quickest), key + lift off, or just hold the key with W down. A short tap is
  only a correction, so you can still drive straight.
- **Every car slides on the same natural circle** (about 26 blocks, no key), 13-15 blocks with the key held in, at 13-22 blocks
  a second. So every bend of a map suits every car; they differ in weight, speed and how fast they swing.

## Why the earlier tries failed
They only trimmed the engine's push, and never steered the angle. Three things worked against a slide: past 8.5° a tyre loses
28 % of its grip, so the back snaps between "grips" and "gone"; traction control takes the power away as soon as the car is
sideways; and keys are all or nothing, seen a quarter of a second late. No human can balance that. The drift handling steers the
angle itself and leaves the player the decisions.

## Proof (headless physics, all 11 cars, scripted people)
| | smp car | race car | drift car |
|---|---|---|---|
| Handbrake entries that become a slide (15°+) | 36 % | 22 % | **100 %** |
| Slide held | ~0.4 s | ~0.25 s | **5 s, then stopped by the test**, at 26-28° |
| Speed left afterwards | 23-35 % | 20-26 % | **121-128 %** of the entry speed (W is down) |
| Swung to the other side | 0 % | 0 % | **100 %**, in 1.2-1.5 s |
| Spins in these runs | 0 % | 0 % | **0 %** |

- Drivers: normal keys, good keys, late (0.45 s), tapping (a third of the keys wrong), gamepad, phone. A seventh, who holds the
  counter key half a second at a time, loses the slide after ~1.7 s (and links 9 %), but never spins.
- The weak spot is a long bend for the *late* driver: from radius 22 up they can run about 20 blocks wide, a phone player now and then too. Maps need run-off, not walls,
  outside their long bends.
- On grass and sand the slide holds too. On ice most cars spin: no ice on drift maps.
- The smp's cars and the race cars are bit for bit what they were (`UntouchedCarsTest`: hashes recorded on the code before).
- Tests: `DriftCarsTest`, `NetSimDriftCarsTest` (20, 120 and 250 ms with loss, no corrections).

## The handbrake in normal racing (built)
The complaint was real. Key + handbrake with W down, let go after 0.1 to 1 s and caught by a driver 0.25 s late, in all 11 cars, **with
the plain race cars 854 of 2310 pulls spun**, and in the fast cars there was a window of a tenth of a second between "nothing" and "spun".
A weaker handbrake doesn't fix it: the spins go, but so does the turn at low speed.
- **The spin catcher:** the handbrake bites as before; from 35° of slide the car resists turning further, fully at 55°, with a limit, and
  less on loose ground. Only after a pull of the handbrake, until that slide is over: without one a race car is the same to the last bit.
- **Now:** of the same 2310 pulls 1019 help, 1291 do nothing, **none spins** (before: 527 / 929 / 854). On grass 1 of 2310 does (the hippo, key held).
- It makes nobody faster: the handbrake through every bend or every hairpin gains no lap time by it, with a pad or with keys (`HandbrakeLapTest`).
- Details, numbers and tests: docs/DECISIONS.md § The spin catcher; the slipstream: § The slipstream.

## First drive
`client/test/drive.sh drift` starts a small test server on this PC and prints the address to open. Ctrl-C ends it.
1. **Drift car:** lobby → "Drift · The Lot": an open car park with circles and an eight, and a short road with a right, a left and a long
   hairpin, all with 12 blocks of level run-off. `race.drift-trial: true` opens it (off by default). The bar on top says DRIFT.
2. Diplomat, W to about 60 km/h, D + Space for a moment, then keep W down and only tap. Then the quad and the longhauler.
3. **Race car with the spin catcher:** the Proving Ground, or any race. **Slipstream:** start a race, a computer driver joins.
4. What to say afterwards: too easy or too wild, enough angle, fast enough into the swing.

Drift cars need the client and the race server from the same code: the physics is compiled into the browser.

## The swing
The first drive (2026-12-27): "when it switches over to the other side, it's like there's a magnet holding me, and then it goes suddenly".
- **Cause:** the first handling remembered which side the slide was on. It let the angle fall slowly, slowest between 17° and 9°, and steered
  back out as long as it counted as the old side. Past straight ahead the side flipped, and the turning jumped from 28° to 73° a second.
- **New (`CarSpec.Free`):** a key asks for a swing, on one line from full lock left to full lock right. No side is remembered and nothing is
  switched at straight ahead. Without a key the slide roughly keeps its angle, and a small one settles straight.
- **What it must do (`DriftSwingTest`, all cars, 50 / 70 / 90 km/h):** move within 0.3 s, be at 25° on the other side within 1.35 s, swing
  evenly (slowest / fastest near the middle at least 0.6; the loose quad 0.5), stay under 100° a second and 45°, end straight when the key is let go.
- **The second drive (2026-12-27):** feel 1 (direct) was "complete garbage", feel 2 (as it was) drives right but slides badly, feel 3 (loose)
  slides best: "driving of feel 2, but drifting of feel 3". **Cause of the bad driving:** the free swing also helped in ordinary bends. A light
  key at 30 km/h turned feel 3 by 115° in 1.5 s, feel 2 by 14°. Pull and top speed in a straight line are the same in all of them.
- **The mix (`CarSpec.Free.start`):** the first handling, bit for bit, until the handbrake is pulled or the angle passes 12°. Then feel 3's
  within 0.15 s, until the car has gone under 6° for half a second (0.3 s to change back). A swing through straight ahead takes less than
  that, so it never changes in the middle of one. The foot brake ends a dying slide at once (braking with a key would turn the car round),
  but not one that a held key swings through straight ahead. `CarState.slide` carries it, in the exact record only while it isn't 0.
- **The third drive (2026-12-27, the mix):** "just stick to the mixed drifting physics that you made, but it'll probably have to be changed
  later". Feels 2 and 3 "just felt off", the mix "was like the kind of only decent one". **So: decent, not great. Expect changes once
  friends have played it**, and collect what they say. See § Turning it.
- **Gone from the game:** the feel button in R's menu. The numbers, should one be wanted back: feel 1 (direct) `hands 8, swing 1.2, wide .68, help 10,
  most 12, firm .8, settle 3, keep .6, calm 2.5, carry 0, ahead .08, front .7`; feel 2 = no `CarSpec.Free` at all; feel 3 (loose) `hands 6, swing 1.1,
  wide .70, help 4, most 8, firm .6, settle 3, keep 1, calm 2, carry .1, ahead .11, front 1`, `start 0`. The mix = feel 3 with `start .20`.
  `DriftSpec.Feel` stays for the tests until the gears are in and tuned.
- **Gears:** the smp and racing got the calm acceleration, the drift cars didn't: they are built on the classic car (`CarGeometry.classic`), so the automatic
  drives to the bit as in the owner's drive (`DriftGearsTest`). By hand there are three or four tall gears, shown as 1, 2, 3 (4): the truck and the
  4x4s leave out their short first ones (`Drift.handLow`), and none goes past the one that reaches the top speed. A change of gear
  moves a slide by 6 degrees at most.
- **A car nobody steers stops (`CarSpec.Free.rest`):** in that drive the thunderclap circled for 11 s with no key pressed. The helping moment and the
  self-steering wheels fed each other. Under 10 blocks/s and off the gas the help may only hold the turning back, and the wheels go straight.
  Faster, or with the gas down, nothing changed, bit for bit (`DriftSwingTest`).
- **What is worse than before:** a wrong counter tap can end the slide, and the car then runs wide. Simulated, over 330 bends per kind of driver,
  one who presses random wrong keys misses 26-30 % (before 9-11 %). Normal keys miss 3-9 % (before 2-4 %) if the driver allows for
  the car's movement, and 35 % (before 12 %) if not. If the drive shows lost slides, the first thing to try: with W down and the key into the
  bend, let the angle build faster between 4° and 15°, fading out towards zero.

### Turning it
All in `race.tuning.drift` (smp/polish config.yml, each value explained there; privately in race/polish.yml). Edit, `smppolish reload`, new car: no new client.
One value at a time, about a quarter of the way to its limit, then drive again. Measured, mean of five cars (thunderclap, both road cars, vandal, quad):

| They say | Turn first | What it did when turned to the limit | Then |
|---|---|---|---|
| **too loose** (slides when I only want to turn) | `turn-in` 0.6 → 0.5 | at 0.3 a held key at 50 km/h ends 10° sideways, not 36° | `rear-grip` up to 0.90 |
| **too loose** (the slide gets too wide) | `widest` 0.70 → 0.65 | at 0.55: 31° held, not 43°, and 18 blocks/s, not 15 | `evens-out` up |
| **too stiff** (on rails, a magnet) | `help` 4 → 3 | at 1 the slide is 3° smaller and the car has more of its own weight; at 12, 3° wider | `swing-speed` up |
| **too stiff** (slow to the other side) | `swing-speed` 1.1 → 1.3 | at 1.8 over in 0.9 s, not 1.2; a wrong key costs 14°, not 10° | |
| **too hard** (a wrong key ends it) | `swing-speed` 1.1 → 0.95 | at 0.6 a wrong 0.3 s key costs 6°, not 10°; but 1.9 s to the other side | `widest` down |
| **too hard** (goes on sliding after I let go) | `lift-straightens` 2 → 3 | at 5 straight in 0.5 s, not 0.65 | |
| **too fast off the line** (next to the racing cars) | `pull` 1.0 → 0.85 | at 0.6 20-90 km/h takes 3.5 s, not 2.1; the slide stays the same within 2° | |

Feel 1 had a high `help` and was the "complete garbage" one (its free swing in ordinary bends had a part in that too): be careful upwards.
If "magnet" comes back, ask first whether it is in the swing (`help`, `swing-speed`) or on the way in (`turn-in`).

## Points
**LIVE since 2026-12-29.** Code: `DriftScore` (rules), `DriftRecords` (boards), `DriftTip`,
`DriftRuns` (server), `SmpDriftHud` (client). What changed against the plan below while building:
- **Depth pays later:** nothing up to 20°, 1.4 at 25°, 3 at 30°, 4 at 35°, 5 from 43° (owner, 2026-12-29;
  docs/DECISIONS.md § Drift points). With the first numbers holding only the throttle earned 55 % of a good run in the quad on Cedar Pass.
- **A swing** counts from 20° on both sides (planned: 15°): who only holds the throttle weaves over at 18 to 21° without meaning to.
- **Entry pay** counts only the degrees over 22, so a car that merely steps out earns nothing for it.
- **Banked = running points × combo.** Losing the slide loses both.
- **Clipping zones** are painted yellow on the road (`zones:` in the map file) on the inside of a corner; the wheel deepest in counts.
- **All points × 40** (`race.drift-points.scale`, a reload is enough), so the hype lines' scores feel as in the game they come from. The most at
  stake in a run, 396 simulated runs of a driver who drives for points, on the three road maps: 14,000 in the middle, a quarter over 25,000,
  a tenth over 40,000, the best one 279,000. So 400,000 and more are for something insane. The numbers in the rules below are before the scale.
- **No medals yet:** they need reference runs, and those only make sense once the feel is final.
(Reworked after an independent review, 2026-12-27: angle × speed per second, each stretch paid once, comes to angle × distance. Then the speed
cancels out, crawling at full angle wins, and holding W alone is nearly a good run.)
- **Per block of new road: depth × pace.** Pace = speed / this car's own drift speed, at most 1.25, so the all-cars board stays fair.
  Depth: see above (between the angles in a straight line). Nothing under 8 blocks/s.
  W alone holds 26-28°, less than half of what a deep slide pays. For 100 blocks: 27° at full pace 204, 43° at three quarters of it 375,
  43° at half of it 250. **Committing pays, crawling doesn't.**
- **Entry bonus:** speed at the start of the slide × the degrees over 22 reached within 0.7 s.
- **Combo:** ×1 to a ceiling (×8 on the roads, ×5 on The Lot: `race.drift-points.combo-most`; another ceiling starts new boards;
  at it the word is "combo full"). A link to the other side adds 0.5, but only with 15° or more held for 0.5 s on both sides and 30 blocks since the last one,
  so weaving on a straight earns nothing. A clipping zone adds up to 0.5, by how deep the slide is in it. Dips under 10° shorter than 0.8 s
  don't break the combo (the counter key does that). Ending clean **banks** it.
- **The test for all of this:** a scripted driver who only holds W and turns in scores **under 35 %** of a good scripted run, on every map and in
  every car: the middle run of each, the same number of tries, walls included. It takes many tries: with 3 the quad came out anywhere from 23 to
  57 % on Cedar Pass. With 48 there (2026-12-29): quad 28 % (34 % in its built-in stand-in shape, which GitHub tests with), longhauler 17 %.
  With 12 tries every car on every map is under 35 %.
- **Lost:** a hit over a small speed, a spin (over 100°), or all wheels off the road. Only the unbanked part is lost.
- **Near a wall:** the tail within 1.5 blocks of a wall, without touching: ×1.5 while it lasts.
- **No farming:** every stretch of road pays once per run, and only forwards. And there is a time limit (§ The time limit). Circles earn the first lap round and then nothing.
- **The Lot** pays the same ground again (practice), so there one side pays less over time: in full for 4 s, then fading to 37 % every 15 s,
  in full again after a real swing (20° held for half a second on the other side). The number never falls. Simulated over all eleven cars, a
  circle with the key held levels off at 45,000-62,000, on the gas alone at 38,000 at most; good linked slides can go beyond 600,000 (after
  48 s at the earliest).
  Values: `race.drift-points.one-side`.
- **A run** is one lap (or start to finish), 45-75 s, with its own total. Medals from a reference run like in racing.

### The two highways' own rules (Long Mile, Bayline; 2026-12-30)
A long straight has no bends that ask for a slide, so weaving with the key held down earned too much there. Rules per map: `race.drift-points.maps.<id>`.
- **Combo** climbs by 0.25 a swing (ceiling x8 as on the roads), and a swing counts from 25 degrees on both sides. The word when it isn't deep
  enough: "go deeper to count as a swing".
- **All wheels on the grass** doesn't end the slide: 10 % of what isn't banked at once, 10 % a second after that, the combo down by 2 and by 2 a second.
  Two wheels over the edge cost nothing. For the good simulated driver one full trip cost 16 % of the run in the middle (a quarter of the cases under 5 %,
  a quarter over 41 %). The screen says "off the road, -N", then "points running out". Also while the first
  lessons are still on the screen, and however small the loss.
- **`pay`** (0.35, 0.45): every point there is times this too, the running number as well as the sum. Without it a good run's middle on Long Mile was
  1,058,000, far past the last hype line (600,000). The best simulated runs so far land near 540,000 and 570,000. Maps without `pay` have exactly 1.
- **`without`**: cars the map doesn't offer. Long Mile: cagouille. Bayline: cagouille, hippo, diplomat_estate (owner, 2026-12-30). A change of the config and a
  reload is enough either way; their old scores stay on the board and in the file. The card says "no <car> here"; whoever comes with one of
  them reads in chat why, which car they drive now and which ones they can take.
- **After a run** there is no "corners 0 of 0", and the tips speak of the other side and the edge, not of bends (`-straight` lines; every road without scoring corners).

**How the 35 % rule was judged there.** Rule, driver, settings, seeds and tries were written down first, then one run (24 tries a side, 48 for a car between
25 and 45 %). It is **another good driver** than on the older maps: theirs earns 27,000-39,000 there (before `pay`) where others earn several 100,000. One driver,
one setting for all cars, picked by points and clean finishes only. The rule itself came out of about 80 variants, compared on seeds 1000-1007.
Middle run of the worst of 19 lazy ways against the good driver's:

| Car | Long Mile | was | Bayline | was |
|---|---|---|---|---|
| cagouille | **45.7 %, left out** | 45.2 | **139.5 %, left out** | 139.7 |
| hippo | 25.7 % | 25.7 | **165.5 %, left out** | 139.8 |
| diplomat_estate | 19.9 % | 30.2 | **36.7 %, left out** | 34.99 |
| crocodile | 11.7 % | 11.7 | 32.1 % (close) | 33.9 |
| prospector | 6.9 % | 8.0 | 30.7 % (close) | 30.7 |
| longhauler | 20.2 % | 20.7 | 29.1 % (close) | 29.7 |
| highwayman | 14.8 % | 16.3 | 9.0 % | 8.8 |
| vandal | 19.2 % | 19.2 | 6.7 % | 6.7 |
| diplomat | 10.1 % | 9.2 | 6.6 % | 6.5 |
| quad | 10.9 % | 10.9 | 4.3 % | 4.3 |
| thunderclap | 6.6 % | 6.6 | 3.0 % | 3.0 |

**"was" = the first count of the same runs, which was slightly wrong.** The runs were driven once, recorded, and scored from the recording. The recording
kept the time as a rounded number, a hair beside the real tick, and the score asks for "half a second": now and then the answer came a tick late, and a
slide counted or didn't. Of 264 runs scored both ways 40 were off by more than 0.5 %, a few by a lot; with the exact tick none is (the largest rest is about
0.2 %, from rounded positions). Same runs, no new ones: **the correction moved the estate on Bayline over the limit**, from 34.99 to 36.7 %. The limit
was set before the results, so it is left out. Players never saw such a score: the display, the boards and the medals use the live one. `HighwayTest` holds a
recorded run to its live points.

**On Bayline five cars pass clearly, three are close (crocodile, prospector, longhauler), three are left out.** Close means: drawing the same runs again at
random put those three over 35 % in 38 to 61 % of the draws (counted with the first scoring), and on the choosing seeds, eight tries each and also the first scoring,
prospector (55 %) and longhauler (45 %) were over it. On Long Mile crocodile (41 %) and highwayman (51 %) were over it on those seeds. A quarter of the lazy runs in the crocodile
and the prospector beat the good driver's middle run on Bayline. The good driver is weak in the longhauler and the prospector there (67 and 73 % clean), so
the number may say more about it than about the rule. If players find that weaving pays in one of them, `without` takes it out.

**On screen** (owner 12-28, after a classic drift server's display): two centred lines at the very top. The hype line, and under it the points at stake
(running × combo) with thousands commas. The line changes at once at its score; when the slide ends it goes back to the start line and the number
stays for four seconds. Lines, scores and seconds: `race.drift-points` in the config. One line is only in the private config
(race/README.md § The private hype line); the public one stands in for it. The bar with the map's name is hidden while the points are up.
Under the car stays the small arc with the angle, without a number. Under the points one short word says why they move. On a phone the lines sit
below the button row; no new buttons.

**Leaderboard:** best run per map, over all (shown first) and per car; the medal shows on the card. Same storage and rules as race records, own
key (map, car handling, scoring version).

**Cheating:** the server counts from its own simulation of the car, never from what a browser says; the same input checks as
racing. Resets end the run's combo; a corrected car gets no points for that moment.

## The time limit
**Built on branch `drift-time` (2026-12-29).** On a map with a finish a run counts only if the car is at the finish in time (owner: against
farming points). The Lot has no finish and no limit. Code: `DriftTime` (clock and limit), `DriftRuns` (the run), `SmpDriftHud` (client).
- **The limit** = 1.6 × the road from the start to the finish at the car's own drift speed + 10 s, rounded up to 5 s; no car is asked for more
  than 16.5 blocks/s. Values: `race.drift-points.time`; factor 0 turns it off. A new map needs no entry. `DriftRuns.limit(track, car)` gives it to menus.
- **Crawling misses it:** no limit lets a car through that averages 8 blocks/s, the speed under which nothing is paid.
- **The clock** starts when the car first moves (half a block) and counts the car's own steps, so standing at the start costs nothing and neither does a page that
  freezes. When the server stands still the car drives on in the browser, and so does the clock: 4 s of a stopped server cost those 4 s of driving and no more
  (browser test). The line counts at the moment it is crossed, also between two poses; a slide still at stake there is banked. A pause in the middle of the road counts.
- **Leaving or losing the connection** ends the run, as before: nothing goes on the board, a new run starts from the beginning with the whole time.
- **On screen:** before the car moves "reach the finish in 1:25 or it doesn't count" under the points' place; then time and blocks to the finish in the bar,
  and right of the points while they are up; red in the last ten seconds, with a tick at 10, 3, 2, 1.
- **Out of time:** the big title says "out of time, this run doesn't count" (only there, no small line under the bar as well), the points go, banked ones too, and the result opens at the start with "again" first.
- **Boards stay.** The rule needs no other way to drive: runs near the top take about 50 s on Cedar Pass, the limit is 1:45 or more. `seconds` is stored with a new
  best from now on; records from before have none.

Measured with scripted drivers (good run, middle / slow honest run, middle (slowest) / limit, in seconds). Good: keys, drives for points. Slow honest: late hands, one choice in
five wrong, 17 blocks/s at most, one wall for certain, 5 s lost at every wall. 8 tries a car on the first three maps, 4 on the last two:

| Car | Dockyard | Cedar Pass | Old Town | Bayline | Long Mile |
|---|---|---|---|---|---|
| quad | 44 / 53 (61) / **90** | 54 / 67 (70) / **105** | 50 / 59 (68) / **100** | 123 / 142 (142) / **230** | 124 / 142 (142) / **230** |
| cagouille | 45 / 55 (62) / **90** | 54 / 65 (74) / **105** | 51 / 65 (76) / **100** | 122 / 127 (129) / **230** | 124 / 126 (127) / **235** |
| crocodile | 45 / 61 (68) / **90** | 54 / 65 (70) / **105** | 51 / 60 (68) / **100** | 123 / 139 (141) / **230** | 124 / 137 (141) / **230** |
| prospector | 44 / 54 (72) / **90** | 54 / 66 (71) / **105** | 51 / 59 (66) / **100** | 123 / 138 (144) / **230** | 124 / 137 (146) / **230** |
| diplomat | 43 / 53 (74) / **90** | 53 / 76 (99) / **105** | 49 / 65 (73) / **100** | 121 / 135 (140) / **230** | 122 / 132 (141) / **230** |
| diplomat estate | 44 / 66 (78) / **90** | 54 / 73 (94) / **105** | 49 / 60 (116) / **100** | 122 / 130 (134) / **230** | 123 / 133 (135) / **230** |
| hippo | 56 / 63 (65) / **95** | 64 / 72 (83) / **115** | 57 / 63 (77) / **105** | 130 / 139 (147) / **245** | 130 / 140 (140) / **250** |
| highwayman | 42 / 60 (93) / **90** | 52 / 70 (98) / **105** | 48 / 66 (86) / **100** | 120 / 130 (137) / **230** | 121 / 128 (134) / **230** |
| thunderclap | 38 / 53 (76) / **90** | 46 / 69 (82) / **105** | 42 / 65 (113) / **100** | 109 / 121 (122) / **230** | 112 / 112 (119) / **230** |
| vandal | 40 / 61 (70) / **90** | 47 / 60 (77) / **105** | 45 / 74 (79) / **100** | 113 / 120 (125) / **230** | 115 / 115 (122) / **230** |
| longhauler | 46 / 54 (64) / **95** | 55 / 71 (99) / **110** | 54 / 59 (68) / **105** | 124 / 134 (134) / **235** | 125 / 134 (134) / **240** |

Fast cars are not quicker in late hands, on the short maps rather slower: hence the 16.5. With 1.5 × and no such ceiling 10 of 264 slow runs on the three short maps were late, with these numbers 4.
The numbers were then checked on 264 new slow runs (3 maps, other seeds): 2 were late (diplomat on Cedar Pass 125 s of 105, highwayman on Dockyard 94 of 90), so about 1 in 100.
Good runs: 2 of 352 late (a longhauler on Dockyard, a hippo on Long Mile, 299 s). Neat runs on a phone: none of 352. Drivers slower still (14 blocks/s, 8 s lost
at every wall) are late in 50 of 264 on the short maps, never on the long ones.

## The game explains it (for a player who reads nothing)
Rule: shown at the moment it's needed, short, never in the way. The card is the shared how-it-works card (`HowTo`, branch `explain`).

**Before the first run.** They tap Drive on a drift map, still on foot: the card opens once, "got it" puts them in the car
(`howTo().first(p, "drift", …)`). Read again: "How it works" in the drift tab and the car menu, `/help cards`.

| `card-drift-` | Keys | Touch | Controller |
|---|---|---|---|
| `title` | drifting | | |
| `1` start | hold gas and turn, tap Space: the car slides | hold gas and turn, tap the handbrake: it slides | hold RT and turn, tap A: the car slides |
| `2` hold | keep the gas down. steer in: more angle, out: less | | |
| `3` score | longer and faster scores more. swing over for combo | | |
| `next` | drive | | |

Then in the car, only until they have done each once, one line over the speed: "gas + turn, tap Space" → (sliding) "keep the gas down"
→ (3 s held) "now steer the other way" → (linked) "that's it". A player who can already do it sees it go by in seconds. Stuck for
10 s without a slide: the first line comes back. With our client these lines stand where the word under the points is, the first one until
the first slide: there is one word at a time, chat never covers it on a phone, and it is there while the sidebar is hidden. The first run
goes to The Lot, with nothing to hit.

**While scoring.** The combo always says why it changed, next to the number, for a second:
- Up: "swing +0.5", "zone +0.4", "wall x1.5"; "deep" while the angle is in the well-paid part.
- Banked: "+12,400 banked".
- Lost, big enough to notice: "hit the wall, 8,600 lost", "spun out, 8,600 lost", "off the road, 8,600 lost".
- Nothing coming in although they slide: "too slow", or "already scored here" when they circle. On The Lot, held to one side for about ten seconds: "swing over for more".
- The first loss ever adds one line: "straighten up to bank before it gets risky".

**After the run.** The result shows the total, the best slide, and **one tip**, chosen by what cost the most in this run:

| What happened | Tip |
|---|---|
| Most points lost in hits or spins | you lost 21,000 to walls. bank before the tight ones |
| Few links | swing straight into the next bend, it keeps the combo |
| Small angle | steer in a bit longer for more angle |
| Low speed | stay on the gas, slow slides pay less |
| Zones missed | brush the painted corners for combo (2 of 6 hit) |
| Nothing stands out | next medal in 13,000 points |

Then "Again" as the first button. The same tip never twice in a row. All texts go through `Messenger`, with `-touch` and `-pad` versions
where a key is named. **For the owner's first drive** none of this exists yet: the steps under First drive are the explanation.

## Drift maps (their own, not the race tracks)
Sizes come from the measurements: how far the car's middle strays from the road's, over all cars at 65-85 km/h.

| Bend (blocks off the middle: half the runs / 9 of 10) | radius 14 | 18 | 22 | 26 | 30 |
|---|---|---|---|---|---|
| 90°, normal keys | 4 / 8 | 2 / 6 | 2 / 4 | 3 / 6 | 5 / 7 |
| 90°, phone | 4 / 9 | 2 / 8 | 3 / 5 | 4 / 6 | 5 / 7 |
| 180°, normal keys | 5 / 22 | 4 / 6 | 3 / 5 | 3 / 7 | 5 / 21 |
| 180°, gamepad | 16 / 24 | 5 / 22 | 4 / 6 | 3 / 5 | 6 / 16 |
| 180°, phone | 16 / 26 | 9 / 29 | 6 / 10 | 4 / 18 | 15 / 33 |
| 180°, late driver | 5 / 21 | 5 / 7 | 8 / 22 | 17 / 21 | 20 / 27 |

So: the sweet spot is radius 22-24. Main bends 20-26 and 16 wide, hairpins 22 and 18 wide, 14-18 only for a quarter turn, nothing
over 26 that should be one slide. Phones and late drivers still run wide now and then, so 6+ blocks of flat run-off outside, and walls only on short stretches that are a clipping point. 40-60 blocks between opposite bends: a link takes 1.2-1.5 s, 25-30 blocks, plus room to settle.

All six are built, each run from start to finish (`race/tracks/<id>.yml`, the layouts in `race/layouts/`; `<id>.map.png` shows them from above).
Dockyard and Old Town were planned as loops; a run is one go anyway, and it ends close to where it began.

1. **Cedar Pass** (mountain at night's end, 960 blocks, 45-52 s). Down a wooded slope, 16 blocks in all: four linked hairpins (radius 22, 18 wide), then
   fast bends (24-26) with a tunnel between them. Zones: every hairpin's inside kerb, the rail after hairpin 3 (wall bonus).
2. **Dockyard** (harbour at night, 790 blocks, 36-44 s). Concrete 20-22 wide, bends of 22-26 round the container stacks, a 90-block quay with
   its wall 4 blocks away. Zones: four container corners, the quay wall. The easy points map.
3. **Old Town** (tight streets by day, 790 blocks, ~42 s). Right angles of radius 18, 18 wide, and half way round a fountain (24). The hard
   one. The corners were 16 at first with 4 blocks inside: phone players turned too far and hit the inner wall, so 18, with 8 inside.
4. **The Lot** (an open car park, 140 × 190, and a road of 450). Painted circles (26 and 14) and an eight; the road has a right, a left and a
   hairpin of radius 24 that comes out on the lot again. No board. Where everybody's first drift happens.
5. **Long Mile** (a highway by day, 2,240 blocks). Dead straight and level, 40 wide, then 20 of level grass before a low hedge. For swinging from side
   to side at speed; own points rules (above).
6. **Bayline** (a coast road by day, 2,224 blocks; **closed**: `race.tracks-off`, see below). Level, 36 wide with its pale shoulders, 11 of grass before the rail, no bend under radius 220.
   Same kind of driving, same own rules.

| | The Lot | Dockyard | Cedar Pass | Old Town | Long Mile | Bayline |
|---|---|---|---|---|---|---|
| Difficulty | learn | 1 | 2 | 3 | 2 | 2 |
| Blocks a copy | 68k | 203k | 892k | 269k | 737k | 951k |

**Can people drive the highways?** (`HighwayTest`, simulated drivers, 2026-12-30; the shapes of the bendy maps' test: keys without a wall or a spin, phones clean in four
runs of five over all cars, every car sideways on 60 % of the way or more, with keys and with a thumb.) Settings are the driver's: turn, daring, room to the edge.

| | Keys clean | Phones clean | Under 60 % sideways | |
|---|---|---|---|---|
| Long Mile, one setting for ten cars, new seeds | 30 of 30 | 97 of 100 | none | **passes** |
| Bayline, five shared settings, six cars, first driver | 12 of 12 (one setting tried) | 24, 22, 20, 23, 26 of 30 | quad or vandal in each | fails |
| Bayline, one shared setting, eight cars, corrected driver | not driven | 99 of 160 | thunderclap | fails |
| Bayline, a setting for each car, new seeds | 22 of 24 | 65 of 80 | thunderclap, crocodile (keys), diplomat and highwayman (just) | **fails** |

- The settings per car were chosen from four candidates on other seeds, by a rule written down before. A pass would have said "there is a way to drive it in each car", which is less than on the bendy maps.
- All of this is about the cars players drive (the private shapes). GitHub's run has only the built-in stand-ins: there the quad must be sideways on 50 % of Long Mile, not 60, because the stand-in quad is
  another car than the real one (55 % with keys, 54 % with a thumb, the same in every run; the real one 63 and 63). Walls, spins and the finish count as always.
- The thunderclap is the clearest: 42 % sideways with keys, 46 % with a thumb. Longhauler (6 of 10) and prospector (7 of 10) hit the rail most on phones.
- The hits don't gather in a bend (160 runs, 20 seeds). The road is less forgiving everywhere: its rail stands 29 blocks from the middle, Long Mile's hedge 40.
- The first driver only held the throttle for 3.5 s after the start; now it steers and swings once it is up to speed. 40 runs on 5 seeds are fewer independent tries than they look: a seed presses the same wrong key at the same
  moment in every car.
- So Bayline stays closed until the road or its cars change and it passes on seeds nobody has used. `HighwayTest` skips a closed map (`-Ddrift.closed=true` drives it), and asks for it again as soon as it is open.

Cedar Pass is far over the 90k first planned: that is the wooded hillside (the new race tracks are 0.3 to 1.8 million).

**Format:** the race track files and their builder stay. `mode: drift` (built) gives a map's cars the drift handling; until the points exist such a
map is of kind `proving`: no laps, no boards. To come: `zones:` (from-to along the road, side, depth: a clipping zone); `walls:` (stretches that
count for the wall bonus); `links:` marked bends for the judging line that is drawn on the road. Bends no tighter than 14 and widths as above;
25+ blocks between opposite bends. `DriftMapTest` drives every map in cars of every size with scripted people (keys and a phone, late fingers, some of
their choices wrong): sideways for at least 60 % of the bends, no spin, no wall.

## Drift together
**Built on branch `drift-together` (2026-12-30).** Owner 12-29: drifting with others too, and before pressing it must be obvious whether one goes in alone.
- **One shared copy per drift map:** copy 0 is everybody's, copies 1 and up are for solo runs (`RaceGame.shared`, `core/race/DriftTogether`). Up to 8 drivers
  (`race.drift-together.most`); a full map is a locked card that says so. With a single copy it is lent to a solo driver while nobody is on it.
- **Come and go any time:** no countdown, everybody starts at the same place, with a run and a time limit of their own. A finished run counts exactly like
  one alone, on the same boards.
- **Cars go through each other** (`CarSpec.apart`, asked in one place, `Collide.overlap`, on the server and in every client). So nobody can ruin a run, a spun or
  parked car is in nobody's way, and the points can be compared. A car close to one's own is see-through. There is no slipstream on drift maps.
- **What one sees of the others:** the car, the name, and over it the points of the slide it is in (`smp:qol` 24, `DriftRuns.overs`), gold for a moment
  when they are banked. Never the hype line. The list at the side has everybody who is there with their best finished run of this visit, best first.
- **Smoke and marks:** one's own car keeps half of all marks and puffs, the others share the rest, less with distance, none beyond 80 blocks.
- **Nothing done for `away` seconds** (180): back to the lobby. One chat line to everybody else when somebody opens a map, at most every `quiet` seconds (300) per map.
- **The finish** has a sign over it: a layout's own (scenery `sign`, "FINISH"), else `FinishSign`, made of display entities because a block more would be another
  layout and start the boards over. The bar has the way and the time that are left.
- **The Lot and the Proving Ground** are the menu's Practice tab: no finish, no records, and the bar says PRACTICE. The Lot is open with others too (owner, 2026-12-30):
  the last card under With others → Drift, "practice · no records", first when somebody is there. The same rules (8 drivers, no contact, away = back to the lobby), no time
  limit; the list at the side has who is there, without points. The Proving Ground stays solo.

## Race menu
**The tabs since 2026-12-30** (branch `drift-together`): two groups, each with a colour, an icon and a word. With others (gold, two people): Race, Drift. Solo (green, one
person): Time trial, Drift, Practice. The line under them starts with "with others" or "solo", the button says it too ("Start a race", "Join · 2 there", "Drift
solo"), and so does the first chat line after entering. A row that goes on has an arrow at that edge; an upright phone shows up to three lines of cards. No text may be cut: the
tests read `cut` from the client on every tab.

**LIVE since 2026-12-29**, as described, except: no class filter chips (no mode has eight tracks yet), a class race asks for the
car in the old dialog after Drive, and on a phone the car row leaves room for smaller cards, so more of them are in sight than one and a half.
Server: `RaceCards`, client: `SmpCards`, `race.menus.cards: false` brings the dialogs back. Server Links uses the same cards since 2026-12-29.
Today: buttons in a list, a new one per track, and the modes a level further down. At 15 tracks that is a wall of text.

**New: one screen, three steps, always the same place.**
1. **Top row, the mode:** Race · Time trial · Drift (later ones join the row). It remembers the last one.
2. **Below it, a gallery of cards you scroll sideways.** Picture, name, `1.2 km · ●●○`, your best (or medal), and a mark when somebody
   is on it: "2 waiting". Race and Time trial show the race tracks, Drift the drift maps. Small filter chips for the class (road,
   sport, off-road) appear from 8 cards on.
3. **Tap a card: the car row slides in under it,** with class, bars and your best; the last car is already chosen. One big button:
   **Drive**. So a returning player needs two taps.

First card, always: **Continue** (last mode, track and car), or **Join** when a race is forming. That keeps today's one-tap starts.

**Phone:** one and a half cards wide, swipe, the button at the thumb. **Mouse:** wheel or drag, hover lifts the card. **Controller:** stick
or d-pad between cards, LB/RB for the mode, A drives, B back.

### One gallery for the menu and for Server Links
Built (2026-12-29, branch `links-gallery`): `SmpCardScreen` is the shared part (how a card looks, sliding by drag, flick and wheel, the pictures,
the phone's own buttons), `SmpCards` the race menu on it, `SmpLinks` the Server Links page (swapped in through `SmpLock.filter`).
- **Server Links** is a page of cards that scrolls down; a card runs vanilla's own click. Its lines, pictures and "3 playing": config
  `server-links` → `card`, sent by `LinkCards` (`smp:qol` 23). Pictures: `client/links/<name>.png`; racing uses a track's.
- If the page can't be built or drawn, vanilla's list opens; a link without a picture or a line is a card with its name.
- Pictures: 640 × 360 PNG, `race/tracks/<id>.card.png`, with `<id>.card.json` for the mode, difficulty, one line of text and order.
  They ship behind the login with the client.
- Old client, or a test without it: today's dialogs stay as the fallback. Nothing is lost while it is being built.

### Everything there is today, and where it goes
| Today | Goes to |
|---|---|
| **Lobby** (clock in the hotbar): Quick race / Join, Time trial on the last track | First card: Join, or Continue |
| Lobby: Proving Ground | A card at the end of Time trial, and The Lot's neighbour in Drift |
| Lobby: one button per track | Cards |
| **Track:** Time trial | The mode row |
| Track: Race with the track's own car; Race by class | Race mode, second row: "everyone in a diplomat" first, then the classes |
| Track: Join | The card's live mark; its button says Join |
| Track: Back | Not needed: same screen |
| **Cars:** one button per car, bars and best in the tooltip; Back | The car row, bars visible (a phone has no tooltip) |
| **In the car** (R): Restart flying, Reset, Restart standing | Stay a short list, first in it |
| In the car: Drag strip, Braking box (Proving Ground) | Stay |
| In the car: Change car, Other track | One button, "Change", opens the gallery on this card |
| In the car: Lobby, Leave the race, Retire, Drive on | Stay, last |
| **Forming:** Ready / Not ready, Leave | Stay |
| **After a race:** Race again, Next track, Lobby | Stay; Next track shows its card |

The car menu stays a list on purpose: you open it while driving and want the same button in the same place.

## Order
1. Owner drives (`client/test/drive.sh drift`). 2. Tuning from what they say. 3. Points, HUD, board and the explanations above on The Lot and
Dockyard, then the other two. 4. `SmpCards`, Server Links on it, then the race menu.
