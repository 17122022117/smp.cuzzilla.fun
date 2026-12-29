# Dynamic view distance (owner, 2026-12-23)

> "A view distance slider that goes up to 32 when you only get 10 due to the server limits seems misleading. I'm aware
> the server won't handle showing 32 chunks to everyone, but 10 is too low. Find a balance, maybe even make it dynamic
> depending on server performance. And if possible the slider should show the actual amount loading beside the number
> you set, like '32 (Actual: 18)'; this number changes with the server's limits at that time."

**Status:** branch `view-distance`, not deployed (waits for the owner's yes). Decision record: DECISIONS.md § Dynamic
view distance.

## What a player sees
- The Render Distance slider keeps its range (2-32; webcraft's LOD can extend it). While in a world, and only when the
  server gives less than the setting, the caption says so: **`Render Dist.: 32 (actual: 12)`**. Vanilla's
  "Render Distance: 32 chunks" is 139 GUI pixels in a 150-pixel button (146 for text), so the "(actual: N)" version
  uses the longest wording that fits, measured with the game font each time: "Render Distance: …" (fits with the
  Unicode font), else "Render Dist.: …" (141 px with the default font), else "Render: …". The button is 150 GUI pixels
  at every GUI scale, so this holds on phones too.
- It is live: when the server changes the player's distance, an open Video Settings screen updates within a frame, and
  a new slider value reaches the server at once (vanilla only tells the server when the options screen closes), so
  "actual" follows the slider within a round trip.
- `/help hud`: "render distance: 8-16 chunks by server load (Video Settings)". `/stats` (this season): "Render distance
  lately: 12 chunks (more when the server is quiet)."
- Setting it below the cap: no "actual" (the player gets exactly their setting).

## How it works
### Server: smp-polish `ViewDistance` + `core/ViewCap`
- Paper 26.3 (Moonrise chunk system) has three per-player distances: **load** (`Player#setViewDistance(d)`: chunks
  loaded, i.e. generated if new, around the player at radius d + 1), **send** (`setSendViewDistance`: default = min(load
  − 1, client's own render distance + 1)) and **tick** (`setSimulationDistance`: default = min(server's simulation
  distance, load − 1)). The client is told the send radius (vanilla `ClientboundSetChunkCacheRadiusPacket`).
- We set only the load distance: `min(client's render distance, cap)`. Then send = that value exactly, nothing is
  loaded that isn't sent, and nobody ever gets more than they asked for (a phone on 6 chunks costs 6). The simulation
  distance stays 6 (entities, crops, redstone only tick near players: the expensive part of a loaded chunk).
- The cap, sampled every 5 s from Paper's average tick time (`getAverageTickTime`, itself a 5 s average):
  - starts at **normal** (12); never below **floor** (8), never above **ceiling** (16);
  - **down fast**: over 40 ms for 10 s → −1 (over 50 ms, i.e. under 20 TPS: −2); each further step needs another
    full window;
  - **up slow**: under 25 ms (below normal) / under 15 ms (above normal) for 60 s → +1; never within 300 s of a step
    down (no pumping);
  - between those thresholds nothing moves (hysteresis band);
  - **above normal only while it is cheap**: at most 8 players online and fewer than 20 newly generated chunks per
    second server-wide (20 s average, Paper's `ChunkLoadEvent#isNewChunk`). Otherwise straight back to normal.
    Rationale: each extra ring costs per player, and generation costs far more than loading (measurements below).
- **A player generating terrain fast gets the floor** (each new chunk is counted for the nearest player; 15 new
  chunks/s near them, 10 s average: an elytra or a car leaving the pre-generated area). Measured: at speed, a bigger
  radius makes the generator spread out and the flier sees *less*. Everyone else keeps the cap; it ends by itself once
  they are back in known terrain.
- Applied on join, when a client changes its render distance (`PlayerClientOptionsChangeEvent`), and to everyone at
  every sample. A reload that switches it off puts everyone back on server.properties' value (`setViewDistance(-1)`).
- `view-distance.enabled: auto` = on for the smp (season world, nether, end, test plot), off on racing, kitpvp, the fps
  deathmatch and the Season 0 museum (they keep their fixed server.properties value).
- The old lag watch's world-wide view step-down (−1 per 20 s over 45 ms, min 6) is gone: per-player overrides beat the
  world value anyway. The lag watch keeps its owner alert (busiest chunk).
- server.properties (`VIEW_DISTANCE` in docker-compose.yml) = normal (12): what a player has for the moment between
  joining and smp-polish setting them, and everyone's value if smp-polish were off.

### Client: overlay `SmpViewLabel` + one Options patch
- `Options.serverRenderDistance` already holds the server's radius (vanilla sets it from the chunk-radius packet and
  the login packet); the patch exposes it (`webServerRenderDistance()`) and lets the Render Distance caption go
  through a static hook (`Options.webRenderDistanceLabel`, port263 classes can't reference ours).
- `SmpViewLabel.frame()` (from SmpLock.frame): refreshes the slider's caption on an open options screen when the
  server radius or the connection changes, sends the new setting to the server (`Options.broadcastOptions`) when the
  slider applies a new value, and publishes `window.__smpView` (caption, setting, server radius, pixel width) for tests.

### Ops
- `/smppolish view` (console / ops with smppolish.admin; players can't see or tab-complete it): cap, floor/normal/
  ceiling, why it last changed, tick time, new chunks/s, every player's given/asked.
- `./ops.sh watchdog-show` prints the same two lines after the checks (info, never an alert).
- Paper's log: `view distance cap 12 -> 11 (lag, 43 ms/tick, 9 online, 3 new chunks/s)`.

## Measurements
Tool: `client/test/view_bench.py` (raw protocol bots, no browser: they ask for render distance 32, ack chunk batches,
count bytes). A bare Paper 26.3 (the test stack's pinned jar) with our `paper-world-defaults.yml` (anti-xray mode 2),
normal generation, simulation distance 6, pinned to 4 logical CPUs (`taskset -c 12-15`: the homelab has 4 cores),
6 GB heap. The server's view-distance is set per run, so Paper's own per-player rules decide what is loaded and sent.
Scenarios (60 s each, after an 8 s settle; machine load 2-7 from other jobs during the runs, so tick times are noisy):
- **fresh**: 4 bots at 30 blocks/s (elytra with rockets, a fast car) on their own lanes of never-generated terrain;
- **known**: the same 4 at 30 blocks/s inside corridors pre-generated beforehand (the season world after pregen);
- **walk**: 8 bots sprinting (5.6 blocks/s) into never-generated terrain (explorers on foot).

| view | scenario | tick ms median / p90 / max | server CPU (cores) | chunks/s received per bot | KiB/s per bot | terrain ahead of the bot (chunks) |
|---|---|---|---|---|---|---|
| 8 | fresh | 5.3 / 8.1 / 11.2 | 1.41 | 8.8 | 207 | 2 |
| 8 | known | 7.9 / 9.8 / 9.8 | 0.52 | 35.7 | 714 | 9 |
| 8 | walk | 10.8 / 12.0 / 12.7 | 1.20 | 8.2 | 202 | 8 |
| 10 | fresh | 9.7 / 23.8 / 24.6 | 1.44 | 4.6 | 101 | 1-2 |
| 10 | known | 12.1 / 12.6 / 12.6 | 0.59 | 43.1 | 860 | 11 |
| 10 | walk | 8.1 / 12.7 / 13.1 | 1.34 | 8.4 | 201 | 9 |
| 12 | fresh | 22.3 / 24.7 / 24.9 | 1.42 | 0.2 | 5 | 0 |
| 12 | known | 10.3 / 13.2 / 13.2 | 0.55 | 52.6 | 1053 | 13 |
| 12 | walk | 9.1 / 15.4 / 16.2 | 1.38 | 7.3 | 165 | 8-9 |
| 14 | fresh | 22.4 / 24.9 / 26.2 | 1.43 | 0.1 | 3 | 0 |
| 14 | known | 14.9 / 17.8 / 17.8 | 1.08 | 63.6 | 1276 | 15 |
| 14 | walk | 5.2 / 11.8 / 13.0 | 1.36 | 4.9 | 114 | 7-8 |
| 16 | fresh | 22.1 / 26.1 / 26.7 | 1.46 | 0.0 | 2 | 0 |
| 16 | known | 14.9 / 16.7 / 16.7 | 1.63 | 50.7 | 1013 | 12 |
| 16 | walk | 5.3 / 12.8 / 13.4 | 1.28 | 5.2 | 122 | 7-8 |

Pre-generation throughput on the same 4 CPUs (forceload, no players): **94 chunks/s**.

What it says:
1. **Fresh terrain at speed is the problem, and a bigger radius makes it worse, not just costlier.** Four fliers into
   never-generated terrain saturate generation at every radius. At 8 they still get a little (terrain 2 chunks ahead).
   From 12 up they get *nothing* (0 chunks ahead), because the generator spreads over far chunks and no chunk near
   the player gets finished before they move on. The tick time goes to ~22 ms (here) from the chunk system's
   bookkeeping. So: **pre-generate**, and anyone generating fast gets the floor (`player-gen-per-second`), not the cap.
2. **Known terrain is fine up to ~14.** In the pre-generated corridors the fliers have their full radius ahead (lead =
   view distance up to 14). At 16 the server falls behind (lead 12, chunks/s drops). That is Paper's send pacing plus
   load at 4 × 30 blocks/s. The tick time grows roughly with the radius (8-12 ms at 8-12, ~15 ms at 14-16).
3. **Walking explorers are cheap at any radius**: 5-11 ms, ~5-8 new chunks/s each. Generation keeps up at walking
   speed (lead 7-9).
4. **Bandwidth**: a flier in known terrain is sent ~0.7 MiB/s at 8, ~1.0 at 12, ~1.25 at 14 (6-10 Mbit/s each). A walker
   ~0.1-0.2 MiB/s. 20 players at 12 mostly building or walking ≈ 20-30 Mbit/s upstream; four fliers at once add ~35. The
   homelab's upload is the owner's number to check (not measured here).

### Homelab estimate
The homelab CPU is ~4× slower per core than this machine and has 4 cores (model in docs/HOMELAB.local.md). Tick time
scales roughly with per-core speed (×4); generation throughput with total CPU (~94 → **~25 chunks/s**). Its real
history: the 12-05 load test (5 browser bots, view 10, flat creative plot) measured **2.5 ms median** tick time, 10 %
of one core; the watchdog keeps no tick-time history (it only checks that RCON answers).
- known terrain, four fliers: ~30-40 ms at 8-12, ~60 ms at 14-16 → the controller would step a 16 down within 10 s;
- walkers / builders: ~20-45 ms (noisy) for 8 explorers at once; normal play (building, mining, a few walking): low.
- fresh terrain at speed: ~90 ms with four fliers (lag) at any radius → generation must stay inside the pregen.
  `./ops.sh pregen` defaults to radius 5000 (LAUNCH_PREGEN_RADIUS): see the pregen note below.

**Pregen note:** radius 5000 blocks = 625 × 625 chunks ≈ 390,000 chunks ≈ 4.3 h at 25 chunks/s on the homelab (+ the
nether/end only if pregenerated too). That fits the launch plan's 24 h window. Terrain within a view distance of the
pregen edge is still generated when someone stands at the edge, so the effective "no generation" area is radius
5000 − 16 × 16 = ~4750 blocks at the ceiling.

### Defaults, and why
- **normal 12**: known terrain at 12 keeps the full radius ahead even for fast fliers, at ~10 ms here (~35-40 ms
  homelab estimate with four fliers at once, far less in normal play), and it is +44 % area over today's 10 for the owner's
  "10 is too low".
- **ceiling 16**: only with ≤ 8 players and no terrain being generated, and only after 60 s under 15 ms. 16 is where
  Paper started falling behind for fast fliers here (lead 12), so it is a quiet-server bonus, not a promise.
- **floor 8**: the measured sweet spot for anyone generating terrain at speed (they still see something), and the
  most the server sheds before the tick time is the players' own doing (farms, entities: the lag watch's alert).
- **thresholds**: down at 40 ms (80 % of a tick: the server is close to dropping below 20 TPS), −2 at 50 ms (it is
  already below); up under 25 ms back to normal, under 15 ms above it (a wide band so it never pumps), 60 s windows up,
  10 s down, 5 min hold after a step down.
- **gen-per-second 20** (server-wide, 20 s average): one walking explorer makes ~5-8/s, so a couple are fine; at ~20/s
  most of the homelab's ~25/s generation budget is in use, so no bonus radius on top of it.
- **player-gen-per-second 15** (10 s average, near that player): above any walker (≤ 8-11/s), below what a flier or a
  car needs (30 blocks/s at radius 8 needs ~32/s).

## Config (smp-polish config.yml `view-distance`)
| key | default | meaning |
|---|---|---|
| enabled | auto | auto = smp only; true / false force it (a private config can) |
| sample-seconds | 5 | how often the cap is reconsidered |
| floor / normal / ceiling | 8 / 12 / 16 | never below / start + healthy / never above |
| down-ms, down-seconds | 40, 10 | over this long enough: −1 |
| hard-ms | 50 | ... −2 when over this (under 20 TPS) |
| up-ms / boost-ms, up-seconds | 25 / 15, 60 | under this long enough: +1 (boost-ms above normal) |
| hold-seconds | 300 | no step up this soon after a step down |
| crowd | 8 | more players than this: at most normal |
| gen-per-second | 20 | this many new chunks per second server-wide (20 s average): at most normal |
| player-gen-per-second | 15 | a player generating this many new chunks/s near them (10 s average): the floor for them |

## Tests
- `smp/polish` ViewCapTest (start, band, floor/ceiling, fast down / slow up, −2 on hard lag, spikes ignored, no pumping,
  crowd + terrain → normal, per-player min, config clamp); GuardCoreTest (the lag alert alone).
- `client/test/qol/test_view_distance.py` (real browsers): the per-player distance follows faked tick times through the
  test hook, never more than asked, a player faked as generating terrain gets the floor alone, the open slider shows "(actual: N)" live and fits, no "actual" within the cap,
  `/smppolish view` and the stats export; screenshots `stack/shots/view-*.png`.
- `test_configs.py` (shipped config sane, compose VIEW_DISTANCE = normal, side servers off, /help fits),
  `test_watchdog.py` (info line), gateway `test_stats_snapshots_and_page` (/stats line).
- `client/test/view_bench.py`: the measuring tool (not part of any suite).

## Every change blanks the client's world
Measured 2026-12-30 (racing, Coldlight flat out on ground nobody had been on; the driver went 12 / 8 / 12 with every few new chunks):
at each change the client throws its drawn world away, nothing but sky for about a third of a second, then it fades back in. 46 of 496
pictures had no road; with the distance held 0 of 500. The racing server is out of `auto` since and keeps its 10 (docker-compose.yml).
On the smp the same must happen to anyone whose distance changes, most often on never-generated ground; not measured there yet.

## Open (owner's call)
- **Numbers:** floor 8 / normal 12 / ceiling 16 as above, or another balance (e.g. normal 10 if the homelab's real
  tick times after launch say so: `/smppolish view` and the watchdog show them).
- **Museum:** fixed (today, `auto` leaves it alone: nobody generates terrain there, it's a small build) or dynamic too.
- **Upload bandwidth:** fast fliers in known terrain take ~1 MiB/s each at 12; check the homelab's upstream.
- **Deploy order:** the server part works without the new client (players just see no "actual"); the client label
  only appears once both are live.
