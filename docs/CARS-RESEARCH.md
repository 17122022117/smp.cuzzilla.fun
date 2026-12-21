# Cars — research (2026-12-21)

The owner wants cars after launch. They should be heavily survival-oriented (crafted parts, fuel, upkeep), drive
accurately and smoothly (not clunky) and look good. The ask was "find a ready, credible, popular mod to use, like TaCZ".
This doc compares the candidates, says how each one would fit our setup and ends with a recommendation and questions
for the owner. Read-only research: nothing has been built.

Figures were read on 2026-12-21 from Modrinth (API), CurseForge project pages and GitHub (licence files, source trees).
"CF" means CurseForge and "MR" means Modrinth.

## TL;DR
- **No car mod is a TaCZ.** TaCZ gave us a large asset set under one clear licence (CC BY-NC-ND) plus a plain data
  format. No car mod combines popular, good-looking, survival-heavy, good physics *and* a licence that lets us ship
  its assets. Every mature car mod with good models is **All Rights Reserved** for its assets.
- So cars would be **our own engine**, the way guns already are:
  - a pure-Java vehicle physics core,
  - a survival layer in smp-polish,
  - a car renderer in our client layer,
  - plus **one asset source used with written permission**.
- The best ideas to take from each candidate:
  - **survival loop:** Ultimate Car Mod (parts, workshop, biodiesel chain, battery, repair),
  - **physics:** Kuruma (open source, tyre and suspension simulation) and Automobility (MIT),
  - **models and data format:** Immersive Vehicles packs (OBJ + JSON, animated interiors, rpm-pitched sounds).
- Recommended asset route: ask the **Official Content Pack / Official Automobile Pack** team (fictional, survival-craftable
  cars) or **Ultimate Car Mod**'s author for permission to ship their models and sounds unmodified in our login-gated pack.
  If both say no, the fallback needs no permission: Automobility's MIT assets (kart look), or our own Blockbench models.

## Candidates at a glance
| Mod | Popularity | Maintained / MC | Survival content | Physics | Models | Licence (code / assets) |
|---|---|---|---|---|---|---|
| **Ultimate Car Mod** (henkelmax) | 18.3M CF + 0.47M MR | yes, Dec 2026; **26.1–26.4.1** (NeoForge/Forge) | **best**: parts → car workshop, biodiesel production chain, gas station, battery, temperature-dependent start, damage + repair tools, keys, luggage, roads make cars faster | arcade: one box, grip-only steering, step-up, stops dead on a wall; no suspension or drift | 7 bodies × colours/parts (OBJ), clean low-poly; ~30 sounds (engine idle/high/start per engine type) | **ARR** (no licence file; source on GitHub) |
| **Immersive Vehicles** (ex-MTS) + content packs | core 9.0M CF; OCP 4.9M CF; OAmP ~14.8M CF | yes, Dec 2026; up to **26.1.2** (NeoForge) | rich: fuel pumps and fluids, per-vehicle crafting materials at benches, engines, wheels, keys, damage, blown tyres, trailers | the most simulation-like of the mature mods: wheels as ground devices with friction and skid, several collision boxes, slopes. Sim on both sides, client corrected by server deltas. Feel to verify hands-on | **hundreds** of vehicles across packs; OBJ + JSON with variable-driven animations (doors, steering wheel, gauges, lights), body roll, rpm-driven sounds | core: custom "IV GPL" (not open source); every pack **ARR** by its own author |
| **Automobility** (FoundationGames) | 5.8M MR | last release Apr 2025 (1.21.1); unofficial 26.3 ports of an add-on exist | light: frame + wheels + engine crafted at a mechanic table; **no fuel** | kart racer: drift + boost, slopes, off-road blocks, suspension bounce; driver's client owns its motion | cuboid JSON bones (close to our gun geo path), cute/toy look | **MIT** (code and assets in the repo) |
| **MrCrayfish's Vehicle Mod** | 14.1M CF | **dead**: last file Nov 2020 (1.16.5) | fuel production, engines/wheels, spray paint, trailers, jack, keys | simple | ~20 cartoony vehicles (block-model JSON) | **GPLv3** (repo licence file) |
| **Kuruma** (jdmmc), new | 6.5k MR, 11 followers, 1 GitHub star | yes, Dec 2026; **26.3** (Fabric/Forge/NeoForge) | none found (no fuel or recipes in the source tree): a driving/racing sim | **best physics found**: tyre slip, suspension per wheel, load transfer, engine + gearbox + diff, aero, per-surface grip, rain; tuning screen. Loader-independent `physics/` package; driver's client decides, server relays | 1 built-in car + car packs (OBJ/glTF); some models are replicas of real cars | **GPL-3.0** |
| **Cars: Drive, Drift & Force Feedback** (Pokato), new | 12.6k CF, 1 month old | yes; 26.1.2–26.4.1 | fuel (coal), recipes, crash damage + repair, paint, underglow | claims tyre grip, drift, suspension, leaning bikes | 8 cars + 3 motorcycles | MIT (page label); **no source repo** |
| Create Aeronautics (Sable) / Valkyrien Skies 2 + Clockwork/Trackwork | 10.2M MR / 6.3M MR | 1.21.1 / up to 1.20.1 | build-your-own vehicles from Create blocks | full rigid-body engine on the server | contraptions, not car models | custom licence / LGPL-3.0 |
| Superb Warfare, BlockFront | 3.6M / 1.1M MR | 1.21.1 | military vehicles + guns | — | — | assets explicitly ARR |
| Small Ships | 5.9M MR | 1.21.4 | boats | — | — | ARR |

Out of scope, and why:
- **Create Aeronautics, VS2/Trackwork:** block-built contraptions on a server-side rigid-body engine. That is far too
  heavy for the homelab CPU, doesn't fit Paper and has no car models.
- **Superb Warfare, BlockFront:** military, and their assets are explicitly off-limits.
- **Small Ships:** boats, maybe later.
- **Ultimate Cars** (CF, 1.1k downloads, ARR): too small to count.

## Each candidate in more detail

### Ultimate Car Mod: the survival design to copy
- **Loop:**
  - Grow canola, press it to oil, mix it with methanol, then refine it to biodiesel.
  - Craft parts: chassis, engines (3-cyl, 6-cyl, truck), wheels, bodies, bumpers, containers.
  - Assemble them in a multiblock car workshop, and fill up at a gas station.
  - The car has a battery. Starting takes longer when it's cold, the battery is low or the car is damaged.
  - Crash damage shows on the car and is fixed with repair tools. Cars lock with keys and drive faster on road blocks.
- **That is exactly the "heavily survival" feel the owner described.** Game mechanics are ideas, so we can design our
  own version freely. The vanilla-only rule means our fuel chain would use vanilla materials (see questions).
- **Physics** (`EntityCarBase`/`EntityVehicleBase`): an arcade model, not what the owner wants to drive.
  - one bounding box,
  - speed and yaw rate, with turning that gets slower at speed,
  - roll resistance,
  - the car stops on any wall hit (`onCollision` zeroes motion).
- **Assets:** OBJ bodies + wheels, entity textures and good engine loops. Small enough to ship whole. ARR, so they
  need henkelmax's permission. The author is active (a release three days ago) and also maintains other big mods.

### Immersive Vehicles: the richest format, many owners
- The core has **no vehicles**. Everything comes from packs, and each pack has its own author and is ARR.
- **The two official packs are the obvious pick:**
  - Official Content Pack (team lead Mr_Mulle, with artists),
  - Official Automobile Pack (OAmP).

  Their cars are fictional (no brand trademarks) and every vehicle and part is craftable in survival. OAmP advertises
  body roll, clickable interiors, dirt/frost build-up, complex sound design and handmade models.
- Many community packs replicate real brands and models. Skip those: trademarks, and the repo is public.
- **Format:**
  - A pack is JSON definitions + OBJ models + PNG textures + OGG sounds. Each JSON defines parts slots, engine stats,
    and ground devices (diameter, motive and lateral friction).
  - Animations are driven by named variables (rpm, steering, door open, lights…), and sounds are keyed to variables too
    (engine pitch from rpm).
  - It's the closest thing to TaCZ's "data, not code" for cars, so supporting a pack's JSON as-is would let us load
    permitted packs unmodified.
  - But the variable/animation system is large. The no-shortcuts rule says we'd have to support all of it for every
    car we ship, not an approximation.
- **Core licence** (read in full, `LICENCE.md`):
  - Private (non-public-web) copies and private derivatives are allowed.
  - But §6 forbids using its code in another work that performs the same function. So we **don't copy IV code**, even
    for a reimplementation; we implement against its documented pack format.
  - Update 2026-12-21: the pack worker read IV's source for a few exact animation and gauge rules the wiki leaves open.
    The owner asked the authors (DonBruce64, Mr_Mulle), who allowed it for this private server. What we have is our own
    Python written after reading it, no copied code. See docs/CARS-PLAN.md § Pack.
- **Physics** (`AEntityVehicleD_Moving`): both client and server simulate. The server sends accumulated movement deltas
  and the client blends towards them, which keeps everyone in agreement at the cost of some correction. Ground handling
  comes from per-wheel friction, skid factor, liquid contact and how many wheels touch the ground. Whether it feels
  "not clunky" must be judged hands-on (singleplayer test before deciding).

### Automobility: the permission-free option
- MIT for everything in the repo, so models, textures, sounds and code can be reused with a notice.
- Models are JSON cuboid bones (`models/entity/automobile/**/main.json`), very close to the TaCZ geo path our
  `SmpGunModel` already draws.
- **The catch:** it's a kart racer (drift button, boost pads, ramps) with toy-like frames and no fuel. It isn't the
  "cool cars, accurate physics" brief.
- The upstream release is from April 2025. Its 1.21 rewrite branch is still unreleased.

### Kuruma: the physics reference
- **Physics:** the only open-source mod with real vehicle dynamics:
  - a tyre slip model,
  - suspension length per wheel,
  - load transfer (nose dives on braking, rear steps out on lift-off),
  - gearbox and diff,
  - aero, turbo,
  - per-surface grip including rain.

  The `physics/` package (CarPhysics, Tire, Wheel, GroundContact, CarCollision…) is loader-independent Java, the
  same shape as our `core/` classes.
- **Credibility is low:** four months old, one developer, tiny numbers. No survival layer.
- **Licence:** GPL-3.0. Reading it to learn the model is fine. Copying code would put GPL duties on smp-polish and,
  worse, on our client build, which links Mojang code. So we **reimplement from the physics** (textbook raycast-wheel
  + slip-curve tyre model), using Kuruma as a reference, not a source.
- Several bundled models are recognisable real cars, so we don't ship those either.

### "Cars: Drive, Drift & Force Feedback": watch list
- On paper it matches the brief almost word for word, and it's MIT.
- But it's one month old with 12.6k downloads, from an author with 56 projects, and has no source repository. Its
  credibility can't be judged yet.
- If the owner is curious, try it in singleplayer. We won't take code or assets from a jar without published source
  and a clear licence for the assets.

### MrCrayfish's Vehicle Mod: popular but dead
- GPLv3 and 14M downloads, but its last release was for 1.16.5 in 2020.
- Cartoon block-model vehicles and simple physics. Its fuel/engine/spray-paint ideas are covered by Ultimate Car Mod.

## How cars would work in our setup
Paper runs no client mods, so the server side is smp-polish and the client side is our webcraft layer, like guns.

**Who owns the car's motion: the driver's client, checked by the server.** Every good mod here does it this way:
- vanilla boats and horses, Ultimate Car Mod, Automobility and Kuruma all let the driving client move the vehicle,
- Immersive Vehicles simulates on both sides and corrects towards the server.

A purely server-side simulation would add one round trip of input lag (homelab ping) and step at 20 Hz. That is
exactly the "clunky" feel to avoid.

- **Physics core:** a pure-Java package (`core/VehiclePhysics` etc.) with a fixed timestep (e.g. 60 Hz) and per-wheel
  raycast suspension, a slip-based tyre model, load transfer, a simple engine/gear model and per-block grip
  (ice/snow/sand/dirt/road). New infrastructure: compile that **same source** into the client (TeaVM) and smp-polish,
  so prediction and checking agree bit-for-bit. Guns duplicate their math today.
- **Driver client:** simulates every frame and renders with no input delay. It sends state (position, rotation,
  velocity, wheel/suspension state, rpm, inputs) at ~20 Hz on a custom payload, like `SmpGunNet`.
- **Server (smp-polish):** the authority on everything that must hold. The client lockdown is UX, not enforcement.
  - Fuel use (from distance and throttle, worked out server-side), damage, ownership and keys, crafting, despawning.
  - Plausibility checks against the car's spec: top speed and acceleration, no passing through blocks (swept-box test
    against the server world), continuity, a dead engine without fuel. A car that breaks a rule is snapped back,
    like Paper's "moved too quickly".
  - The server re-runs the core now and then to check (cheap: four raycasts per car per step), within LagWatch's
    budget.
  - Hitting mobs and players: the server decides, from the car's speed.
- **Other players:** they see an interpolated copy about 100–150 ms in the past (a snapshot buffer, like other
  players' guns).
  - At 25 m/s that's ~3 m behind the truth. That's fine for traffic.
  - **Car vs car** collisions are the hard case. The server decides who hit whom, and the driver who loses the call
    gets a soft correction (blended over a few frames, never a teleport). Immersive Vehicles' delta-blend is a good
    model for that.
  - Racing at close range will always show a little disagreement. Every multiplayer car mod has that.
- **Representing the car on Paper:** Paper has no custom entities.
  - A vanilla carrier entity the driver rides (non-rendering), with ItemDisplay parts as the fallback look.
  - Our client draws the real car model instead, the same split as guns (item_model icon fallback, our model on top).
  - Persistence in PDC (parts, fuel, damage, owner, paint).
- **Rendering:** car models are triangle meshes (OBJ). Guns are cuboids, so this needs a new mesh path in the overlay.
  On top of that:
  - wheel and steering transforms, body roll from suspension, lights (the SmpClouds dynamic-light pattern),
  - engine loops pitched by rpm (SmpAudio),
  - skid sounds and marks, a speedometer and fuel HUD only while driving,
  - touch and gamepad controls (SmpTouch/SmpGamepad).
- **Performance risks:**
  - **Chunk generation is the real limit on the homelab.** A car at 30 m/s outruns world generation the way elytras do.
    Cap top speeds near elytra cruise, and/or pre-generate the season world's driving area.
  - Browser cost is small: a few raycasts per car per frame. Mesh size per car must be budgeted (target ≤ 1–2 MB per
    car in the lazy pack, like the guns' ≤ 15 MB total).
- **Discovery (owner rule):** a one-time hint at the first workshop, the first fuel and the first drive, plus
  `/help cars` and recipe-book entries.

## Rough effort
"G" = the size of the guns core (protocol, server rules, client state machine, renderer, assets pipeline).

| Route | Effort | Notes |
|---|---|---|
| Our physics core + prediction + server checks (needed by every route) | ~0.6 G | the biggest share; a feel-tuning pass on the test server is part of it |
| Survival layer modelled on Ultimate Car Mod (workshop, parts, fuel chain, gas station, battery, repair, keys) | ~0.4 G | Gunsmith/KitPvp menu patterns reuse |
| Assets: **Immersive Vehicles pack format** (OBJ + variable animations + sounds), with permission | ~0.6 G | the biggest renderer; loads permitted packs unmodified; best-looking result |
| Assets: **Ultimate Car Mod** OBJs + sounds, with permission | ~0.25 G | small, fixed set; few animations to support |
| Assets: **Automobility** (MIT) | ~0.2 G | cuboid path close to guns; kart look |
| Own Blockbench models | open-ended | full control, no permission needed; quality depends on who models |

All in, cars are roughly **1.3–1.6× the guns work**. That's a post-launch project, as already planned.

## Recommendation
1. **Build our own car engine; don't port one mod.** For cars, a mod that does all of it (popular, survival,
   good physics and a usable licence) doesn't exist.
2. **Survival design after Ultimate Car Mod:**
   - parts → workshop assembly,
   - a fuel chain made of vanilla items,
   - battery/start, damage + repair, keys, faster on roads.

   This is the most survival-shaped of all the candidates, and the ideas are free to reuse.
3. **Physics: our own pure-Java core**, informed by Kuruma (GPL, read-only) and Automobility (MIT):
   - raycast suspension, a slip-based tyre model, load transfer, per-block grip,
   - shared bit-for-bit between client and server,
   - the driver predicts locally and the server checks.
4. **Models: ask before building.**
   - First choice: the Official Content Pack / OAmP team, for a handful of their fictional, survival-craftable cars,
     shipped unmodified in the login-gated pack with credits. We implement IV's pack format against their docs and
     never copy IV core code.
   - Second choice: henkelmax, for Ultimate Car Mod's bodies and sounds.
   - No-permission fallbacks: Automobility's MIT assets, or our own models.
5. **Phase 0 (cheap, before any code):**
   - try Immersive Vehicles + OCP/OAmP, Ultimate Car Mod and Kuruma in singleplayer, to judge feel and looks,
   - send the permission requests,
   - measure model sizes,
   - check how fast the homelab generates chunks at driving speed.

## Questions for the owner
1. **Look vs. effort:** which look do you want?
   - Immersive Vehicles-style detailed cars (animated interiors, body roll; the biggest renderer and needs a pack
     team's OK),
   - Ultimate Car Mod's simpler low-poly cars (smaller job, needs its author's OK),
   - or toy-like Automobility karts (no permission needed)?
2. **Fuel:** should fuel be a real production chain like Ultimate Car Mod's biodiesel (crops → press → refine, using
   vanilla items only), or something simple like coal/blaze powder in a tank? Also, how much should upkeep cost:
   tyre wear, repairs, battery?
3. **Speed and where to drive:** cars faster than elytra will outrun chunk generation on the homelab. Are you OK with
   a top speed near elytra cruise and/or pre-generating a driving radius in the season world? Do you want roads
   (faster on path/concrete) to be part of it?

## Sources
- Modrinth API, project records (downloads, licence, versions):
  - `ultimate-car-mod`, `immersive-vehicles`, `immersive-vehicles-official-content-pack`,
    `immersive-vehicles-official-automobile-pack`,
  - `automobility`, `kuruma`, `valkyrien-skies`, `trackwork`, `create-aeronautics`, `superb-warfare`, `small-ships`.
- CurseForge:
  - [Ultimate Car Mod](https://www.curseforge.com/minecraft/mc-mods/ultimate-car-mod),
  - [Immersive Vehicles](https://www.curseforge.com/minecraft/mc-mods/minecraft-transport-simulator),
  - [IV Official Content Pack](https://www.curseforge.com/minecraft/mc-mods/transport-simulator-official-vehicle-set),
  - [OAmP](https://www.curseforge.com/minecraft/mc-mods/mts-iv-official-automobile-pack),
  - [MrCrayfish's Vehicle Mod](https://www.curseforge.com/minecraft/mc-mods/mrcrayfishs-vehicle-mod),
  - [Cars: Drive, Drift & Force Feedback](https://www.curseforge.com/minecraft/mc-mods/cars-drive-drift-force-feedback),
  - [Ultimate Cars](https://www.curseforge.com/minecraft/mc-mods/ultimate-cars).
- GitHub:
  - [henkelmax/ultimate-car-mod](https://github.com/henkelmax/ultimate-car-mod) (readme, `EntityCarBase`, assets),
  - [DonBruce64/MinecraftTransportSimulator](https://github.com/DonBruce64/MinecraftTransportSimulator) (`LICENCE.md`,
    `AEntityVehicleD_Moving`),
  - [FoundationGames/Automobility](https://github.com/FoundationGames/Automobility) (MIT, `AutomobileEntity`, models),
  - [jdmmc/kuruma](https://github.com/jdmmc/kuruma) (GPL-3.0, `physics/`, `CarSync`),
  - [MrCrayfish/MrCrayfishVehicleMod](https://github.com/MrCrayfish/MrCrayfishVehicleMod) (`MOD-LICENSE.txt`, GPLv3).

## Owner answers (2026-12-21)
- Look: **detailed, Immersive Vehicles' official packs.** The owner asked the pack authors, who allowed use on this private
  server (models stay in a private pack behind the login, never republished as a mod, full credit to them).
- Fuel: **simple** (a fuel item in a tank, no production chain); upkeep = **tyre wear + repairs** (no battery).
- Top speed **near elytra cruise: yes**; **roads make cars faster: yes**.
