# Launch day, automatic (owner, 2026-12-05)

The owner wants launch day to need nobody. A user cron job on the homelab runs `./ops.sh launch-tick` every 5 minutes;
`tools/launch.py` decides what's due from the season start in the PRIVATE config (`smp/private/polish.yml`
`season.start`, re-read every tick, so a one-day shift for the moon sighting just works) and records finished steps in
`$SMP_DATA_DIR/launch/state.json`, so every step runs once, in order, and a failed step is retried next tick.
Tracked files never say when or why (public repo).

Owner decisions: the test plot closes when preparation starts (pregen runs on the live server, joins gated);
everything from the test phase is wiped (archived first; chat flairs are kept: they aren't test-phase content);
smp.cuzzilla.fun switches from the teaser to the game by itself at launch (time-based in the Worker).

## Timeline (T0 = season.start)
**Prepare, T0 − `launch.prepare-hours` (default 24 h):**
1. Preflight: secret seeds set, season start in the future, disk space, bot reachable, a backup in the last 7 h.
   Fails → owner DM, nothing touched, retried next tick.
2. Tell players (in game + Discord): the test plot closes now, the season opens at T0.
3. Gate: the gateway refuses the SMP until T0 (login page shows "the season opens in …"; Season 0 stays open; the
   owner gets through). `SMP_OPENS_AT` in .env, gateway recreated.
4. Backup now; stop the smp.
5. Archive + wipe the test-phase plugin data (vaults, graves, warps, /image pictures, hints, firsts, daily snapshot;
   flairs kept) into `$SMP_DATA_DIR/launch/archive-<stamp>/`.
6. Wipe the season world (`world`; Season 0 is its own server, the test plot `testworld` stays untouched).
7. `./ops.sh phase season` (secret seeds, survival, map on).
8. Pregen with Chunky (radius `launch.pregen-radius`, default 5000) → then render the web map once.
**Open, T0:**
9. Check the smp is healthy (rcon answers, no errors since start).
10. Lift the gate (clear `SMP_OPENS_AT`, gateway recreated).
11. Announce (in-game title + Discord post); owner DM "live".
After T0 + 1 h: the schedule removes itself from cron.

Failure: any step that throws → owner DM with the step and the error, retried next tick (steps are idempotent). If
the open step can't verify health, the gate stays shut and the owner is told (no half-open launch).

## Tools
- `./ops.sh launch-plan`: dry run: the times, what would happen, all preflight checks (changes nothing).
- `./ops.sh launch-schedule` / `launch-unschedule`: install/remove the cron line.
- `./ops.sh launch-status`: state.json + the log tail.
- Teaser: at/after its countdown target (= the season start, from the private build) the Worker's front page
  redirects to the game. Deploy once beforehand from the build PC; if the date moves, update BOTH the private
  season.start (server) and the teaser schedule, then redeploy the teaser.

## Checklist
- [x] tools/launch.py (steps, state, clock + runner injected) + tests (time travel, idempotence, retry, failure DM,
      date shift, gate never lifted on an unhealthy server)
- [x] gateway: SMP_OPENS_AT gate (index page + /connect refused, Season 0 + owner allowed) + tests
- [x] bot: "announce" event (public channel) + tests
- [x] ops.sh: launch-plan / launch-tick / launch-schedule / launch-unschedule / launch-status; map-render by dimension
- [x] teaser: time-based redirect at the countdown target + tests
- [x] rehearsal with a fake clock + fake docker side (client/test/test_launch.py, 8 tests: early, once/in order, wipe
      scope, preflight, retry, date shift, open, unhealthy server)
- [x] deploy (2026-12-05): gateway + bot rebuilt, teaser deployed (inert until its target; live site unchanged),
      `launch-plan` on the homelab clean (prepare in ~63 d, seeds ok, backup fresh, disk ok), the real owner-DM path
      tested (rehearsal DM), `launch-schedule` installed (user cron, every 5 min).
