# brawl: the Brawl server

SethBling's "Super Craft Bros: Brawl" (January 2013, Minecraft 1.4.7) on its own small Paper server, for up to four; everybody
else watches (docs/BRAWL-PLAN.md). smp-polish runs in Brawl mode here (`brawl.server: true` in `polish.yml`; Brawl, BrawlHits and
the pure logic in core/brawl/).

- Reached from the pause menu's Server Links ("brawl" → `/brawl/`); Velocity's forced host `brawl.arena`.
- The map isn't in this repo. `./ops.sh brawl-install <map.zip>` takes its command blocks and redstone out, converts it and
  installs it as `data/brawl/brawl-map`, which nothing writes to. Every start plays on a new copy of it (`data/brawl/brawl`,
  `plots/run.sh`), so nothing a fight did can last, even if smp-polish, which drops the world unsaved, wasn't there at a stop. Without the map the server doesn't start.
- Wins and the rest: `data/brawl/plugins/SmpPolish/brawl-stats.json` (/stats shows them, the gateway keeps copies).
- `brawl.hits` in `polish.yml`: `"1.4.7"` (default, the original's) or `"kitpvp"`; `brawl.soften-push: true` = the weaker push
  half of the original's players got. Then restart it.
  (With "1.4.7" standing close pushes nobody, with "kitpvp" as everywhere: `BrawlPushing`.)

## Asleep and awake
Like the plots (plots/README.md § Asleep and awake), with the same script: the container is always up, Minecraft in it only runs
while somebody is there. The gateway rings `plots/bell.py` in its container (with `BRAWL_EVENT_SECRET`), `plots/run.sh` (SLEEPER=brawl) starts the server, smp-polish
stops it after 10 minutes without players. What it is doing: `cat data/brawl-run/state` (`full` = less than
2.5 GB of memory left on the computer: it waits, and the waiting page says so). It may use 2 GB at most, and if Linux ever has to end a server it takes this one before
the season's; the 2.5 GB check is what keeps it from coming to that (plots/README.md). `docker compose exec brawl rcon-cli` only
answers while it is awake.

`BRAWL_AWAKE=1` keeps it awake: plots/README.md § Staying awake. Its arenas are put right after every round, and unloaded parts come back from the
clean copy, so days without a new start do no harm to the map; the start anew each night is there so that nothing else can pile up.

After each stop it packs `backups-brawl/brawl-*.tar.gz` (the last 14): wins and settings, never the world, which is made new at every start
anyway. It can run on a second computer: race/SECOND-COMPUTER.md.

## Open since 2026-12-31: `BRAWL_LIVE=1` (.env, default 0)
While it is 0 (that is also how to close it: set it, then recreate the services of step 3) nobody sees or wakes anything: no Server Link, no /help words, no stats tab, `/brawl/` says "not open yet".

Order: how it was opened (steps 1-3 and 5 done 12-31; step 4 and the pictures of step 3 still wait for somebody with a login):
1. A client build with the /brawl/ page (smp-guard.js, smp-voice.js are inlined at build time), pushed.
   That build also has to hide the minimap on Brawl (`SmpHud.minimapShown`, the server's `F_NO_MAP`). Not working yet: that half passes javac,
   but was never in a client build. Check it by picture in a fight; until then the minimap shows where everybody is.
   The same build keeps a name close by small (`SubmitNodeCollection.webNear`, `F_NEAR_NAMES`): look at one at arm's length, the voice icon beside it
   and the typing bubble over it. Until then a name can cover half the screen.
2. `./ops.sh build-polish && ./ops.sh build-return && ./ops.sh secrets && ./ops.sh brawl-install <map.zip>`, nginx synced.
3. `BRAWL_LIVE=1` in .env, then `docker compose up -d --build gateway bot` and
   `docker compose up -d velocity brawl smp museum kitpvp fps race plots`.
   The new smp-polish has to run on every server before the new TAB `groups.yml` gets there: its name tags ask for
   `%smppolish_tag%`, and an older smp-polish leaves those words standing over everybody's head. Look at the Tab list and the names over the heads on the smp and
   on one arena, by picture: exactly as before (never checked that way until now).
4. Open /brawl/ yourself: waiting page, a colour, a fighter, an arena alone (practice), the fall into the void.
5. The public README gets its line about Brawl (done 12-31, the exception in test_side_servers.py is gone).
