# plots: the plot server

Everyone's own creative plot, with WorldEdit, on its own small Paper server (docs/PLOTWORLD-PLAN.md). smp-polish runs in plots
mode here (`plots.server: true` in `polish.yml`; Plots, PlotGuard, PlotWorldEdit, FaweEngine and the pure logic in core/plot/).

- Reached from the pause menu's Server Links ("plots" → `/plots/`); Velocity's forced host `plots.build`.
- The world: flat, grass at 63, 128 x 128 plots with 16 wide roads between them. A plot on arrival, a second one with
  `/plot claim`, friends with `/plot add`. The list is `data/plots/plugins/SmpPolish/plots.json`.
- It shares nothing with the season: no seed, no password, no folder. Its RCON password and event secret are its own.

## Asleep and awake
The container is always up, but Minecraft in it only runs while somebody is there. `run.sh` waits until the gateway rings `bell.py`
beside it (over Docker's network, port 8099, not published; with `PLOTS_EVENT_SECRET`, without which nobody can wake it; the gateway has no
access to Docker), starts the server, and packs `backups-plots/plots-*.tar.gz` (the last 14) once it has stopped again: smp-polish stops it after 10 minutes
without players. `docker compose exec plots rcon-cli` therefore only answers while it is awake.
What it is doing: `cat data/plots-run/state` (asleep, starting, running, backup, full, broken + why). `full` = less than 2.5 GB of memory left on the computer, so nothing starts; the waiting page says so and it starts by itself once there is room (`ROOM_MB` in run.sh).
That check is the real protection: short of memory, the computer swaps first, so every server gets slow long before Linux ends
one. If it comes to that, `run.sh` has given its Java (and only that) the points to go first (`OOM_POINTS`), before the season's server.
A server that was killed leaves the time and the exit code in `data/plots-run/crashed` (the watchdog reports it for an hour, also when it is up again), and its backup is called
`crashed-plots-*` and kept apart (the last 3): its world may be cut off in the middle. The watchdog reads the same file.

A start needs no internet when the files are there (since 2026-12-31): `run.sh` doesn't let the image ask Modrinth when all of `MODRINTH_PROJECTS` lies in `data/plots` in those versions
(`.modrinth-manifest.json`), nor Mojang when everybody in `OPS` is in `ops.json`. A new version or a missing file still needs it.

FastAsyncWorldEdit is pinned by hash in docker-compose.yml. `./ops.sh plots-install` downloads it; `run.sh` never starts with
another file. A new version means: the hash and file name there, in `run.sh` and `ops.sh`, the version in
smp/polish/build.gradle.kts, and `client/test/test_plots_live.py` green against it.

It can run on a second computer, asleep or awake: race/SECOND-COMPUTER.md. Then `data/plots-run` and the newest backups are there, and the
main computer has copies of the backups.

## Open since 2026-12-31: `PLOTS_LIVE=1` (.env, default 0)
While it is 0 (that is also how to close it: set it, then recreate the services of step 4) nobody sees or wakes anything: no Server Link, no /help words, no hint, `/plots/` says "not open yet".

Order: how it was opened (steps 1-4 done 12-31, step 5 still waits for somebody with a login):
1. A client build with the /plots/ page (smp-guard.js, smp-voice.js are inlined at build time), pushed.
2. `./ops.sh build-polish && ./ops.sh build-return && ./ops.sh secrets && ./ops.sh plots-install`, nginx synced.
3. `./ops.sh plots-measure` (start time, memory, edit speed here; throwaway).
4. `PLOTS_LIVE=1` in .env, then `docker compose up -d --build gateway bot` and
   `docker compose up -d velocity plots smp museum kitpvp fps race`.
5. Open /plots/ yourself: waiting page, your plot, `//wand`, `//set stone`, `//undo`, `/build save test`.

## When something is wrong
- **"the list of plots can't be read"**: nobody can build, nothing is overwritten. Stop it (`docker compose stop plots`), look at
  `plots.json` (it is JSON; a copy from the newest backup:
  `tar xzf backups-plots/plots-….tar.gz -O ./plugins/SmpPolish/plots.json`), put it right, `docker compose start plots`.
- **a wrecked world**: `./ops.sh plots-restore backups-plots/plots-….tar.gz` (asks first, keeps the replaced one aside).
- **"three starts in a row failed"**: `docker compose logs plots`. It tries again ten minutes later when somebody wants in.
