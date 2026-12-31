# New race tracks for the faster cars

Asked for by the owner (2026-12-27): the race cars got 1.2 times faster, so racing needs new tracks "scaled kind of bigger to
accommodate for the increased speed". The fastest two now do 130 km/h (36 blocks/s).

**State:** live since 2026-12-29 with the calm acceleration, medals on (DECISIONS § Race medals). Night Shift and Rust Canyon have corners made for that
acceleration. The lap times below are the key search's quickest flying laps on it (12-28, a keyboard's keys only, solo;
`race/tracks/<id>.keys.json`; Rust Canyon from the lights). Not all cars are searched yet.

## The tracks

| Track | For | Length | Lap, thunderclap / vandal | Longest time at top speed | What it is |
|---|---|---|---|---|---|
| **Coldlight Circuit** | sport, road | 2346 | 70.9 / 72.1 s | 8.1-8.7 s | The showpiece: an island circuit, 400-block straight along the sea, a lighthouse, a left-right by the boathouse, a tunnel through a hill |
| **Night Shift** | sport, road | 2297 | 73.5 / 74.9 s | 7.8-8.7 s | A street circuit through a city at night: walls close, green lights along the edge, long avenues with a tower at the end, and three real braking corners: a hairpin, a street corner and the last right |
| **Rust Canyon** | off-road | 2249 | prospector 94.2, crocodile 114.6, quad 121.5 s | (hills: 1-2 s) | Point to point through red buttes, two jumps, one left that asks for a hard stop, home under a rock arch |
| **The Cauldron** | sport, road | 976 | 26.9 / 27.1 s | 6.7-7.0 s | A bowl for pack racing, 22 wide, four corners of three sizes, a glowing pool in the middle, at dusk |

Laps are the lap bot's references, recorded with the spin catcher and without a tow. Race length: 2 laps on Coldlight
and Night Shift, 6 on The Cauldron.

Maps from above: `race/tracks/<id>.map.png`. More pictures: `webcraft-sites/wave1-notes/race-maps-pictures/` (not in the repo).

All are our own designs. Foundry Loop and the Proving Ground are unchanged; Ridgeway and Quarry Dash are wider in places (below).

### Why they are laid out like this
- **Braking zones are short in our physics** (a sport car stops from 130 km/h in 23 blocks), and it corners flat out from radius 47 up. So size
  alone makes a boring track: speed has to come from long straights, and difficulty from corners of radius 16-25 after them.
- **Overtaking** needs a slow corner, a long straight and another slow corner, 14-18 wide where cars brake. Coldlight's last corner
  was fast at first; it is slow now for exactly this reason.
- **Boards and chevrons** used to stand only at the tightest corners. At 36 blocks/s a radius-25 corner needs them too. They stand 48, 32
  and 16 blocks out on the new tracks: the bot brakes 5-26 blocks before slow corners.
- **Corners that close past a square** (owner: Night Shift was nearly flat out, so no medal could be hard there). With the calm acceleration a sport car
  brakes from 33-35 to 18-20 blocks/s at each of Night Shift's three, for 0.6-0.7 s. What makes cars brake is the angle (122-135 degrees); what lets
  them pass is the width: with the street corner 13 wide there were 7 place changes in the bots' 8-car races, with 15 wide and 16 before it 34
  in five races. All cars finished in all ten races, and also with a parked car in the corner. Rust Canyon has one such corner (pickup 25 to 17 blocks/s).
- **Lamps keep clear of the boards**: no lamp post within 20 blocks before a braking board on its side, or it hides the number.
- **Height** changes only on straights, with 40 level blocks after a climb, so no corner hides behind a crest.
- **Jumps**, measured with a hump 4 blocks high: the pickup flies for 1 s, lands straight (4° of roll at most, 3 blocks/s lost); the quad
  and the crocodile just drive over it. Safe, so Rust Canyon has two, both on straights.
- **After the racing review** (2026-12-27): nothing long without a decision any more. Coldlight's lake straight has a left-right at 60-71 % of
  top speed 240 blocks before the hairpin; Night Shift swapped two of its many square corners; Rust Canyon has one bend that opens and
  one that is tight and then fast, and 150 blocks before the first one.
- **The Cauldron is level** (our builder has no banking). A pack stays together there because everybody is nearly flat out; the slipstream
  for races (owner: yes) helps it a little (docs/DECISIONS.md § The slipstream has the numbers).

### Slipstream on them (12-28/29, with the racing reviewer)

- **Catching up works:** a car 10 blocks behind at the exit of the last corner is on the bumper before the braking boards on Coldlight, Night Shift
  and The Cauldron (`TowOnTrackTest`); from 30 blocks it never gets alongside.
- **72 races of 8 equal bots:** the car in front at the start of the main straight is still in front at the board in 66 of 99 cases with 0-6 blocks
  between them, 70 of 77 with 6-10, 272 of 273 with 10-20. The race leader always was, but was hardly ever that close.
- **That leading is no disadvantage is NOT SHOWN:** the bots catch up well and pass badly. The tow stays as it is until people have raced. Then: pairs under
  10 blocks, at least 30 of them; the front car should stay ahead in 35-65 %. And ask: could you get past when you were close? Did leading feel pointless?

### How long at top speed (2026-12-30, rule fixed with the racing reviewer before measuring)

A track for speed keeps its pace-setters at 97 % of their top speed for 5.5 s in one go, without a tow (`TrackRulesTest`). How the 5.5 came about: the key search
drove the full tracks and the same with a third of the longest straight cut out, thunderclap and vandal, three searches each. A search whose lap was
more than 1 % slower than the best of its three was replaced once by a new one, whatever came out. Limit = midway between the lowest full and
the highest cut value, to the nearest half second.

| Seconds in one go | Thunderclap | Vandal |
|---|---|---|
| Coldlight, full | 8.80, 8.90, 8.80 | 6.80, 8.15, 7.55 |
| Night Shift, full | 8.05, 8.10, 7.75 | 7.15, 7.10, 7.30 → **6.30** |
| Coldlight, cut | **4.85**, 2.70, 3.20 | 2.30 → 3.90, 3.25, 2.05 |
| Night Shift, cut | 2.40, 2.40, 2.90 | 1.30, 2.20, 2.35 → 2.75 |
| The Cauldron, cut | 3.90, 3.95, 2.65 → 4.05 | 2.95, 2.75, 3.20 |
| The Cauldron, full (not in the group) | 6.25, 6.90, 6.30 | 6.55, 6.00, 5.85 |

6.30 and 4.85 give 5.58, so 5.5. (→: replaced; the first value doesn't count. Without replacements it would be 6.80 and 4.85, so 6.0.) The Cauldron passes with its stored laps
(6.70 and 6.95 s) and would with each of the six searches here. A part of the full values was known when the rule was written, the cut side wasn't.

## Are the old tracks still good at the new speed?

| Track | At top speed | Verdict |
|---|---|---|
| Foundry Loop | 4 s at most | Fine. Small and busy, right for the road cars |
| Ridgeway | 3-5 s | Good, but the middle S (blocks 804-854) is only 10 wide: a sport car that pushes there ends in the wall. **Done: 12 wide, 2 more run-off.** Wall hits of the test drives there 40 -> 23 |
| Quarry Dash | never | The weakest. The whole-block steps make cars crawl at 5 blocks/s, and the 9-wide road leaves the quad and the crocodile no margin. **Done: 11 wide.** Clean test drives 84 -> 113 of 216. Rust Canyon is the off-road track for the new speed |

Both are new layouts, so those two tracks' records are archived. The boards restart anyway with the spin catcher.
Quarry Dash stays in the automatic "next track", for groups of up to 4: its grid has 4 places, and the vote skips tracks with fewer places than the group.

## What it costs the server
Measured 2026-12-27 on the PC, before Night Shift and Rust Canyon grew (they have 1.72 M and 1.12 M blocks per copy now), while other work ran beside it, on a real Paper server with production's settings (view distance 10), all 8 tracks × 4 copies:

| | Coldlight | Night Shift | Rust Canyon | Cauldron | all 8 tracks × 4 |
|---|---|---|---|---|---|
| Blocks per copy | 1.79 M | 1.70 M | 1.15 M | 0.34 M | 22.5 M placed |
| Chunks per copy | 2216 | 1504 | 1221 | 610 | |
| Time to build 4 copies | 54 s | 40 s | 31 s | 16 s | 164 s |

- **Building happens once**: a stamp file remembers it, and later starts skip it. It uses at most 15 ms of each tick. On a test PC with a slow
  processor like the server's: 5 min 7 s for everything (measured before Night Shift and Rust Canyon grew).
- **A full race on that slow PC**: 8 cars lapping Coldlight take 22 ms of the 50 ms a tick has (worst 5 seconds: 24 ms), about half of it the server
  itself; it never fell behind. **To be measured again (2026-12-30):** the eight were bots inside the server, so nothing went over the wire and our own messages
  to the client were missing. The real cost may be higher. If the real server struggles, look at `CarServer.receive` first (26 % of the tick).
- **Disk** 367-389 MB of region files (two builds) for everything. **Memory** 425 MB of heap after a full collection, of 1536 MB; the block lists are
  dropped once the copies stand.
- **Copies**: 4 each stays affordable, no need for fewer. If the homelab's first build turns out too slow, 2 copies of the three
  big tracks save about 62 s of the 164 s and about 9 M blocks.
- **Hard limits**: a track must fit 960 × 960 blocks (Coldlight: 887 × 785) and a ghost ±1024 blocks from the track's origin. A 70 s ghost is
  about 7.5 KB.
- **Road in sight at speed**: what the server has sent ahead of the car while it is fast, over a lap (seconds at 36 blocks/s):

  | Preset | Track | Least | Middle |
  |---|---|---|---|
  | High | Coldlight | 142 blocks, 3.9 s | 242 blocks, 6.7 s |
  | High | Night Shift | 140 blocks, 3.9 s | 216 blocks, 6.0 s |
  | High | Rust Canyon | 126 blocks, 3.5 s | 213 blocks, 5.9 s |
  | High | The Cauldron | 141 blocks, 3.9 s | 161 blocks, 4.5 s |
  | Medium | Coldlight | 110 blocks, 3.0 s | 123 blocks, 3.4 s |
  | Low (what a new player starts with) | Coldlight | 75 blocks, 2.1 s | 88 blocks, 2.4 s |

  A sport car stops from top speed in 23 blocks, so even on Low every corner is in sight before its braking point.

## Cars and walls that run at an angle
A wall that runs at an angle is a stair of blocks. Cars sliding along one could end up inside it, or be lifted onto it. Fixed on the car physics (branch
`race-wedge-gearbox`, goes live with the gears): 0 of 33,264 slides of all 11 cars end inside a wall, 65 did without it. It costs nothing measurable (8 cars on
the slow test PC, three rounds each way: 9.3-10.7 ms with it, 10.8-11.3 without). Still open: tall cars (van, off-road cars) can be lifted a little at such
walls when they start touching them; `StairWallTest` counts the known cases.

**A bumper across a wall's top edge** (fix 925fa73f, 2026-12-28): a tilted car, its bumper's corners just below the top of a wall and its middle deeper,
was lifted those few millimetres every step and stayed inside the wall for as long as the gas was held (crocodile, Quarry Dash, 0.21 deep; now 0.10).
Measured with the fix against without it, invented and real car shapes:
- Slides along walls: 0 of 33,264 end inside, as before. Bumpers set on an edge: 219 of 13,725 stayed deep, now 0.
- Ordinary driving is the same to the last bit: 68 laps of the test driver on the race tracks, 88 runs through the gears, to 100 km/h and braking.
- The drift maps too: 176 runs with the real shapes (all 11 cars on 4 maps, keys and phone, 2 each) and 88 with the invented ones, and the proving
  ground's numbers of all 11 cars with both: identical.
- Cost for the server on the slow test PC, 8 runs each way: 1,770 us a tick for the worst pile of cars, 1,766 without; standing apart 364 and 358.
  Both within what the runs differ by themselves (the limit is 5,000).
- Car piles (400 of 2 to 4 cars on uneven ground): one ends differently, 399 are the same to the last bit. In that one (number 38) a car's body lies
  across the top edge of a block, its corner 5 mm below the top and 0.107 deep sideways. Before, it sank on to 0.141 while it climbed on to the block and
  stood there tilted by 12 degrees, still from 2.9 s on; now it is out in one step (deepest in the whole pile 0.097), stands level beside the block and is
  still from 2.1 s on. The cars never overlap in either. Its speed reads 0.13 blocks/s at rest instead of 0.03, without moving: 317 of the piles' 1,212
  cars read over 0.1 after 22.5 s, 316 before. In the other pile where the line acts (198) nothing changes.
- Trenches (18,150 entries): 34 cars end deeper than 0.05 in a block instead of 42; 1,824 end on their side both ways. Seven end differently: five with
  the invented shapes (cagouille and thunderclap, 2 wide; prospector, 3 wide), two with the real ones (crocodile and hippo, 3 wide), wedged before as well.
  Worse for two of the invented ones: the prospector (free after 13 s before) and the cagouille (14 s) are still stuck after 20 s. Accepted: only 2-deep
  trenches, which trapped cars before too.
- Known, not from this fix: the prospector with the invented shape jumps Quarry Dash's barrier at block 648, thrown at -45 degrees (1 of 6,924 throws;
  none with the real shapes).

## Questions for the owner
1. **Widen Ridgeway's S and Quarry Dash?** Answered 2026-12-27: yes, both. The race boards restart anyway with the handbrake's spin catcher, so
   it goes out together with that. Final medal times for all tracks are recorded after it.
2. **Night Shift always at night, The Cauldron always at dusk?** Recommendation: yes. Only the drivers on that track see it; the rest of the server stays in daylight.
3. **Four new tracks at once, or one per release?** Recommendation: all at once. The menu will show 7 race tracks, which still fits today's dialog.
