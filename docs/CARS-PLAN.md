# Cars plan (owner 2026-12-21; post-launch; not built)

Research and the owner's answers: docs/CARS-RESEARCH.md. Models: Immersive Vehicles' official packs, used with the
authors' permission on this private server only (private pack behind the login, never republished, full credit).
Other sections of this file (physics, models, client, server sync) are written by their own workers.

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
