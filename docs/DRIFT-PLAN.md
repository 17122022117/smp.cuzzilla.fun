# Drift mode: plan

Asked for by the owner (2026-12-27): the handbrake is "unusable" in racing, so make a mode that is about drifting. The smp's cars
stay as they are. **Status: the handling, the spin catcher for normal racing and four maps are built (The Lot is in the first drive). Next: the owner
drives them (§ First drive). Points and the menu are planned here; the points wait for that drive.**

**In short**
- You can now hold a slide with plain keys, in every car, as long as you like. The computer's test drivers never spun out of one.
- Next step is you: `client/test/drive.sh drift`, then drive The Lot. If the feel is right, points and a new race menu follow.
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
**Built on branch `drift-points` (2026-12-28), not driven by the owner yet.** Code: `DriftScore` (rules), `DriftRecords` (boards), `DriftTip`,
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
- **No farming:** every stretch of road pays once per run, and only forwards. Circles earn the first lap round and then nothing.
- **The Lot** pays the same ground again (practice), so there one side pays less over time: in full for 4 s, then fading to 37 % every 15 s,
  in full again after a real swing (20° held for half a second on the other side). The number never falls. Simulated over all eleven cars, a
  circle with the key held levels off at 45,000-62,000, on the gas alone at 38,000 at most; good linked slides can go beyond 600,000 (after
  48 s at the earliest).
  Values: `race.drift-points.one-side`.
- **A run** is one lap (or start to finish), 45-75 s, with its own total. Medals from a reference run like in racing.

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

All four are built, each run from start to finish (`race/tracks/<id>.yml`, the layouts in `race/layouts/`; `<id>.map.png` shows them from above).
Dockyard and Old Town were planned as loops; a run is one go anyway, and it ends close to where it began.

1. **Cedar Pass** (mountain at night's end, 960 blocks, 45-52 s). Down a wooded slope, 16 blocks in all: four linked hairpins (radius 22, 18 wide), then
   fast bends (24-26) with a tunnel between them. Zones: every hairpin's inside kerb, the rail after hairpin 3 (wall bonus).
2. **Dockyard** (harbour at night, 790 blocks, 36-44 s). Concrete 20-22 wide, bends of 22-26 round the container stacks, a 90-block quay with
   its wall 4 blocks away. Zones: four container corners, the quay wall. The easy points map.
3. **Old Town** (tight streets by day, 790 blocks, ~42 s). Right angles of radius 18, 18 wide, and half way round a fountain (24). The hard
   one. The corners were 16 at first with 4 blocks inside: phone players turned too far and hit the inner wall, so 18, with 8 inside.
4. **The Lot** (an open car park, 140 × 190, and a road of 450). Painted circles (26 and 14) and an eight; the road has a right, a left and a
   hairpin of radius 24 that comes out on the lot again. No board. Where everybody's first drift happens.

| | The Lot | Dockyard | Cedar Pass | Old Town |
|---|---|---|---|---|
| Difficulty | learn | 1 | 2 | 3 |
| Blocks a copy | 68k | 203k | 892k | 269k |

Cedar Pass is far over the 90k first planned: that is the wooded hillside (the new race tracks are 0.3 to 1.8 million).

**Format:** the race track files and their builder stay. `mode: drift` (built) gives a map's cars the drift handling; until the points exist such a
map is of kind `proving`: no laps, no boards. To come: `zones:` (from-to along the road, side, depth: a clipping zone); `walls:` (stretches that
count for the wall bonus); `links:` marked bends for the judging line that is drawn on the road. Bends no tighter than 14 and widths as above;
25+ blocks between opposite bends. `DriftMapTest` drives every map in cars of every size with scripted people (keys and a phone, late fingers, some of
their choices wrong): sideways for at least 60 % of the bends, no spin, no wall.

## Race menu
**Built on branch `drift-points` (2026-12-28)** as described, except: no class filter chips (no mode has eight tracks yet), a class race asks for the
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
