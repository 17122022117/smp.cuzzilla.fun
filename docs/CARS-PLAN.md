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
A car is assembled at the workshop from 5 kinds of parts. Which IV vehicles sit in which tier is chosen with the models
(another section); the parts are shared per tier so a tier has one price.

| Part | Tier 1 (overworld) | Tier 2 (+ Nether) | Tier 3 (+ diamonds/netherite) |
|---|---|---|---|
| Chassis | 8 iron + 1 iron block | t1 + 4 gold | t1 + 2 diamonds |
| Engine | 1 blast furnace, 1 piston, 4 iron, 4 redstone | t1 + 2 blaze rods + 4 quartz | t2 + 1 netherite ingot |
| Wheels (×4, tyres fitted) | per wheel: 2 iron + 1 tyre | same | same |
| Body | 6 iron + 4 glass panes | t1 + 2 gold | t1 + 1 diamond |
| Seats | per seat: 1 leather + 1 wool | same | same |
| **Raw total (2-seater)** | **≈ 35 iron, 4 redstone, 4 dried-kelp blocks + 4 leather (tyres), 2 leather, 2 wool** | + 6 gold, 2 blaze rods, 4 quartz | + 3 diamonds, 1 netherite ingot |
| Realistic first car | **day 2-4** (one iron-mining trip) | day 3-5 | day 5-8 |

A **tyre** is 4 dried kelp blocks + 1 leather (rubber from kelp, like the TV's plastic). Tiers differ in the car's
numbers (table below), not in what you can do: every tier drives, carries passengers, takes paint and plays the radio.

| Per tier | Tier 1 | Tier 2 | Tier 3 |
|---|---|---|---|
| Top speed on grass / on road (b/s) | 18 / 22 | 22 / 27 | 25 / 30 (see § World loading) |
| 0 → top speed | ~6 s | ~4.5 s | ~3.5 s |
| Car health | 40 | 60 | 80 |
| Fuel tank | 16 units | 24 | 32 |
| Seats | as the model has (2-5) | | |

### Fuel (*owner: simple*)
- **Coal or charcoal straight into the tank:** right-click the car with it (or put it in the fuel slot in the car's
  menu), like feeding a furnace. Coal block = 9 units, blaze rod = 2 units (a "premium" fuel for Nether players, no
  other effect). Nobody can take fuel out (no fuel dupes, no siphoning).
- **Use:** 1 unit = 600 blocks of normal driving (a full tier-1 tank = ~10 km); standing with the engine on costs
  1 unit per 5 minutes, the engine switches off when the driver gets out. Hard acceleration costs up to 1.5×.
- Empty tank: the engine coughs and stops; the car can be pushed (walk into it) at walking pace.
- Coal is common and charcoal is renewable: fuel is a light upkeep. The real upkeep is tyres.

### Tyres (*owner: tyre wear*)
- Each wheel wears by distance and by how it's driven: a set lasts ~25 km of normal driving; wheelspin, skids and
  drifts wear 4× as fast; driving on gravel/sand 1.5×, on road blocks 0.8×.
- Grip falls with wear: full grip down to 60 % wear, then linearly to 60 % grip at 100 %. At 100 % a tyre is **flat**:
  that corner drags, top speed 8 b/s, sparks, a "flat tyre" warning. Never stranded, just slow.
- **Replace** at the workshop (Tyres tab, the car parked within 6 blocks: the worn tyres come off as nothing, the new
  ones go on), or **at the roadside:** right-click a wheel with a tyre in hand replaces that wheel's tyre (a spare tyre in your
  inventory saves the trip). The HUD while driving shows 4 small tyre dots (green/yellow/red).

### Damage and repair (*owner: repairs*)
- Car health per tier (table). **Crashes:** hitting a block or another car above 8 b/s costs
  `(impact speed - 8)² × 0.15` health (a 20 b/s wall hit ≈ 22, a 30 b/s one ≈ 73). Players and mobs can hit cars
  (weapons, guns, explosions) like any entity. Fire and lava hurt it over time.
- At 0 health the car is **wrecked**, never destroyed: it smokes, won't start, keeps everything. Only falling into the
  void removes a car. Wrecks can still be pushed.
- **Repair kit:** crafted at the workshop (3 iron + 1 redstone; any tier);
  right-click the car with it: +50 % health over 3 s (an interruptible animation, like a reload). At the workshop:
  full repair for the tier's price (t1: 4 iron; t2: + 2 quartz; t3: + 1 diamond, the guns' tiered repair).
- Damage below 50 % shows (smoke, a rattling engine sound); under 25 % top speed drops 20 %.

### Anyone can drive (*owner*): what protects a parked car
- No keys, no locks. Any player can get in the driver's seat and drive away: theft is part of the fun.
- **Only the owner (the builder) can pick the car up** into an item (sneak + right-click with an empty hand, out of the
  car). A thief can drive it anywhere and park it, but never pocket it, store it or hide it in a chest.
- **The owner can always find it:** their car appears on their minimap/world map as a marker, and they get a short
  chat line when someone else starts driving it ("⚠ smpalt is driving your car") and where it was left. No Discord.
- Fuel and tyres added by anyone stay in the car (feeding someone else's car is a gift).
- **Limit:** 3 placed cars per owner (lag and clutter on a weak host; config). A 4th must be picked up from somewhere.

### Ramming and passengers (*owner*)
- A driven car hitting a player or mob does `max(0, v - 5)² × 0.05` damage (v = relative speed, b/s): 10 b/s ≈ 1.3,
  20 b/s ≈ 11, 30 b/s ≈ 31 (kills an unarmoured player; armour and Protection reduce it as for any hit, Projectile
  Protection doesn't), plus knockback along the car's direction scaled by speed. Death message: "X was run over by Y".
  The car takes a small crash hit too. Only moving, driven cars hurt; a rolling empty car doesn't. Passengers are never hit by their own car.
- **Cars never break or change blocks:** no trampling farmland, no breaking crops, glass or leaves; they collide.
- **Passengers:** right-click a free seat (the model's seats from the IV pack); sneak to get out; the driver's seat
  is taken first. A passenger can't steer. If the driver leaves, the car brakes to a stop.

### Extras (*owner*)
- **Horn:** a key (H; phones: a button; controller: L3), 1 s cooldown so it can't be spammed into noise.
- **Headlights:** a key (L), real light on the road ahead through `DynamicLights`, the model's light texture on; they
  use no fuel (keep it simple).
- **Car radio:** a dial in the car's menu tunes it to a hand-radio channel (1-99, `Radios`); everyone inside hears that
  channel as if carrying a radio. Talking on it needs a hand radio in hand, as now (no new transmit path).
- **Paint:** at the workshop (Paint tab), the car + a dye picks the model's nearest colour variant from the IV pack
  (only the variants a model has; the dye is used up).

### Picking up, parking, persistence
- A car item keeps everything in its components: tier, model, paint, fuel, tyre wear per wheel, health, owner, a car
  id. Placing it (right-click on the ground, room checked) spawns the car with those values.
- Cars never despawn; they stay where they're parked through chunk unloads and restarts (entity data).
- **Driver disconnects or dies:** the car brakes to a stop and stays; passengers are let out safely. A car in a chunk
  that unloads while moving is stopped first. Dying in a car never drops the car (it's not in the inventory).

### No dupes (the patterns from guns, the mailbox and /vault)
- Placing consumes the item in the same tick the entity appears; pickup removes the entity in the same tick the item is
  given (full inventory: the item drops at the car's spot, never lost, never doubled).
- One live car per car id: placing an item whose id is already a live car is refused (and logged).
- Car items and parts are refused by the Crafter, crafting grid recipes other than ours, the stonecutter, anvil,
  grindstone and enchanting table (`SpecialItems` + the gun guards); the workshop menu cancels every click into it and
  takes a recipe's cost only when the result is given, in the same tick.
- Graves and /vault keep car items as full stacks (state included); hoppers and chests move them as plain items.

### Discovery for lazy friends (DECISIONS § Season QoL; never in their face, each hint once)
- Recipe book: the Car Workshop from join, the tyre and repair kit once the workshop is crafted.
- Item lore on every part ("goes into a car at the Car Workshop"), the car item ("right-click the ground to park it ·
  sneak + right-click to pick it up · anyone can drive it").
- One-time hints: first iron block or blast furnace → "cars are built at a Car Workshop: it's in your recipe book";
  workshop crafted → "place it and right-click it"; first car seen nearby → "right-click a car to get in"; first drive
  → "W/S drive · A/D steer · Space brake · H horn · L lights · Shift gets out"; low fuel → "feed it coal: right-click
  the car with it"; first worn tyre → "swap tyres at the workshop or right-click the wheel with a tyre"; first wreck
  → "a repair kit from the workshop gets it going".
- The HUD while driving: speed, fuel bar, tyre dots, health (it's information, not a hint).
- `/help cars` (≤ 9 lines, fits closed chat) and a line in `/help features`.

### Survival only (*owner*)
- Only in the season worlds (`qol.worlds`); the deathmatch, KitPvP and the museum never register the recipes or let a
  car be placed.

### Questions for the owner (taste)
1. **Trunk storage:** should cars have a small trunk (9 slots, dupe-safe like the mailbox's parcel), or is that too
   much (a thief could empty it)?
2. **3 cars per owner:** OK, or more/fewer?
3. **Owner-only pickup** (so a thief can drive but not pocket it) and the "X is driving your car" ping: OK?
4. **Car radio:** listen only (talk with a hand radio, as proposed), or should push-to-talk inside a car transmit too?
