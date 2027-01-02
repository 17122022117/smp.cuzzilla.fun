# History (append-only, newest first)
Moved out of docs/STATUS.md on 2026-12-13 (review DOC-14), verbatim: the dated session paragraphs and the Phase 0-8
checklists. New entries go on top. docs/STATUS.md is the short current state.
Titles and "not deployed" notes give the state on that day; most of it went live later.

## 2027-01-02: the hidden channels are live, on another server than first planned (09:30 UTC)
- The owner moved the community to an older server of theirs, the hidden channels with it: new webhooks in the homelab .env, bot restarted, nobody online.
- Checked: three webhooks post, that server's bot gave the role to the 10 people who are in both servers, and only they and that bot see the channels.
- A voice channel for the friends came along; leaving the friends' server ends the call too (not tried with a real call). Not tried: a real chat line to the game.

## 2027-01-02: hidden channels on a second Discord server, our half live (08:27 UTC, main 09ed2f72)
- Bot rebuilt, nobody online, nothing else touched. Checked live: the three webhooks post into the hidden channels, the gallery link keeps its preview,
  `/hub/members` answers 37 people and refuses without the secret. Why it is built like this: DECISIONS.md § A second Discord server.
- Not live yet: that server's own bot (roles, chat to the game, its mod log leaving our channels out). Until then nobody has the access role.
- Game chat is in both servers (`DISCORD_HOME_CHAT=1`); the owner says when it leaves the friends' server. Way back: empty the four `HUB_*`, bot up again.
- Tests: `bot/tests/test_hub.py`.

## 2027-01-02: small plugin update, live (07:31-07:36 UTC, main 01790367)
- Nobody online. Backup world-20270102-073048. All seven Paper servers on jar 2dc25e6d (the tested file itself was copied); the plots and Brawl woken once to see them start. Java 2024 tests, 2 skipped, 0 failed.
- Went along: the switch that keeps Brawl and the plots awake (plots/README.md), off.
- **Save build** on the plot server (owner's yes 01-01): `[Save build]` on the line with the box's size, sneak + use with the wand, or `/build save` alone; a window asks for the name.
  Not a command click: for our commands the client first asks "requires elevated permissions, are you sure?". PLOTWORLD-PLAN.md § 5.
- **Seats:** vanilla's "Press Left Shift to Dismount" names the sneak button on a phone and B on a controller (`SeatLine`), in every seat on every server but racing, which has its own line.
- **Racing's two hotbar items** name the player's own button, renamed once the device is known. At the wheel a phone and a controller are sent to the car menu: LT brakes and the use button isn't there.
- Plugin jar + `plots/config/help.yml` only, no client build. Tests: `test_plots_save_button.py` (browser: mouse, phone, controller), `test_plots_live.py`, `test_builds_live.py`, `qol/test_mods.py`, `qol/test_race.py`.

## 2027-01-01: switching servers in fullscreen (branch hop-fullscreen, not deployed)
- Owner: "can you make it so switching servers doesnt exit fullscreen". The browser ends fullscreen with every page and gives it to the next one only for a press. The old page leaves a note in the tab,
  the next game page takes it: its first click, key or controller button brings fullscreen back, already while it loads, and the loading screen says so in one line (`smp-guard.js` section 14 c). Client only.
- Every direction, and the waiting pages in between. Not for a page opened by hand, not after leaving fullscreen on purpose, not on touch screens.
- Tests with presses the browser itself believes: `client/test/x11/screen.py` (Playwright lends the page a click with every question it asks), `test_hop_fullscreen.py`, `qol/test_hop_fullscreen_game.py`
  (docker; one such container at a time, they share the screen's name). The controller test needs `/dev/uinput`.
- Fullscreen without any break was tried and not built: DECISIONS.md § Fullscreen across servers.

## 2027-01-01: update 2 is live (02:51-02:57, main 370025a1)
- What is in it: the entry below. Nobody online; backup world-20261231-224857 + `pre-release-20270101/` on the homelab (side servers with the race and drift records, gateway, bot volume, compose file).
- The homelab's own build compared with the tested jar: 1087 entries, 0 different. Client `drift-week-c-real` (wasm 067f6474, 718 car files). `dns:` recreated the ten containers.
- Checked afterwards: all services healthy, outside names found in all ten, watchdog `net:names` ok, race records identical, the drift file only got Long Mile's empty boards, `bayline.yml is switched off` in the log, every page answers.
- The race server built Long Mile in its first minutes (up to 100 ms a tick, 600 ms at worst; about 1 ms afterwards), once. Brawl and the plots, woken together beside that, took 135 and 140 s instead of under a minute.
- Not checked on the live server: anything inside the game.

## 2026-12-31: update 2, drift together and Long Mile (live since 01-01)
- Drifting with up to 8 on one map (docs/DRIFT-PLAN.md § Drift together), a time limit for drift runs, the race menu with gold = with others and green = solo, Long Mile. Bayline is
  built but closed (`race.tracks-off`). Words for keys follow the device: phone and controller read their own.
- Our car, put aside by another car's picture, is drawn easing there (PutAsideTest).
- Card menus: a flick that fits between two frames counted as its whole way in 4 ms. It is timed from the frame before the last one now: `SmpTouch` reads the fingers in one frame,
  the game hears of them in the next, so the last frame alone was still too near (479 pixels instead of 518, the test allows 338).
- F11 gave the BROWSER's fullscreen instead of the game's in two cases: while the game loads, and with the focus in the address bar (`smp-guard.js` section 14). In the browser's own fullscreen the page never hears F11 again and
  the keys are not locked (Ctrl+W closes the tab). While loading F11 is the page's now, and the game starts in the fullscreen it finds. From the address bar nothing can stop it: the next click or key in the game makes it the
  game's fullscreen, once each time. After that takeover leaving needs F11 twice. `qol/test_fullscreen_keys.py` presses real keys on a real window manager (needs docker); `test_fullscreen.py` can't see this fault.
- Controller: a tap on Y that was over before the inventory was there opened it without the pad's cursor, until the stick moved. A screen that comes within half a second of the pad gets it now.
- Name servers of their own (`dns:`) for every container that talks to somebody outside, and a watchdog check (`net:names`) that looks a name up in each. On 12-31 the homelab started without its
  network; Docker gave every container a DNS server nobody reaches, and they kept it after the network was back, until they were restarted. Built again with the same image: that server = no name found, these two = found, the
  services' own names either way. The owner's message goes from the homelab itself, so it needs no container; with the homelab's own network down it goes out once that is back and the fault is still there.
- The plots and Brawl start without the internet when their files are there: `plots/run.sh` leaves out the image's question to Modrinth (all plugins there in the versions asked for) and to Mojang (everybody in OPS already on
  the list). Paper itself never stopped a start. Shown with the real image and no network: before, given up; now up after 27 s.
- The race server's /help pages modes, drifting and driving were longer than closed chat shows (11, 13 and 11 lines, 10 fit): shortened.
- Tests that were wrong, not the game: the leap check took a leap's own speed for its limit; the one who waited on Long Mile lost their place after 100 s, as set in that test.
- A client built in a fresh worktree has no cars unless the gitignored `client/cars.local.json` is there, and the build doesn't fail: look for 718 files in `smp-cars/`.

## 2026-12-31: the scope's glass asks the graphics card nothing (branch scope-fix, not deployed)
- With a scope or thermal sight in hand, also at the hip, the game asked the graphics card 30-32 things in every frame, and each answer waits until the card has done what
  is queued (the TV's fault of 12-30). `SmpLens` takes all of it from the engine's books now; new there (apply_smp.py, GlApi): which textures hang on which framebuffer, its read
  buffer, and which textures have an integer format. `qol/test_lens_waits.py` counts, and compares the books with the card at every draw of the lens.
- Every pack tried (test pack, MakeUp, Complementary) gives the hand pass ONE colour target. The code for several is there, but no run has used it.
- `test_lens_bench.py` reads about 0 ms since then, most likely because `gl.finish` alone doesn't wait in Chromium and the questions did. Its numbers from before and after don't compare.

## 2026-12-31: first small TV update (on branches, not deployed)
## 2026-12-31: the week release is live (22:51-22:57, main a348a367)
- **New for players:** Brawl and the plot world are open (Server Links), Browse on the skins and schematics pages, other cars drawn where they are now (no more jumping ahead at a high ping),
  trades that survive a crash, the counter store and shop menus on a phone, base fixes, the KitPvP spawn edge, a controller button starts the sound, a limiter for sudden loud noises, the
  first small TV update below. Duels are in it but switched off.
- **How:** nobody online on the five servers. Backup world-20261231-184506, plus the side servers, gateway and bot in `pre-release-20261231/` on the homelab (Season 0's world left out, it never changes).
  The homelab's own build compared with the tested jar: 1077 entries, 0 different. smp first, then the rest with gateway and bot, nginx, then client `week-release-real` (wasm 9d40f67f, 718 car files).
- **Checked afterwards:** all services healthy, the plugin the same on all five, no errors in the logs, every page answers, the watchdog is green. Brawl (42 s) and the plots (49 s) were woken together once: both came up
  without errors, 2.8 GB of memory left, Brawl's processor share is 35.
- **Not checked on the live server:** anything inside the game (it needs a player's login): the Tab list and names over heads, a Brawl round, a plot, the Browse pages with the real sites. The tests before the release covered them on test servers.
- `./ops.sh push-client` refuses a client that was built without the cars (it nearly happened: a new worktree lacks `client/cars.local.json`).

## 2026-12-31: first small TV update (live since that evening)
- The TV page's buttons keep their places: the film's row has its room without a film too. A press in the first half second after a film or the list changed does nothing,
  and a skip or vote names its film, so one meant for the film before can't end the new one.
- The full picture says "the TV is gone" or "the TV has no power" instead of always "that was the last one". With fingers a button's explanation goes after 4 seconds.
- A TV's blocks are known by a mark in their chunk's data, not by their looks: what somebody pastes on an old TV's place stays. That also closes the crash in a take-down
  followed by a full disk, which left iron to mine.
- A film that loads for more than 8 seconds says "YouTube is loading ..." (page, full screen, above the hotbar): with its film servers gone YouTube's player says "loading" once and
  then nothing. The line goes when the film runs; nothing is asked again. An error 5 in a running film was fine already, it has a test now.
- Whoever watches a running film counts as there: the game around it dropped to 30 frames a second after a minute without input and to 10 after ten. Paused or looking away saves as before.

## 2026-12-31: TVs are live (13:08, main 34eed880, `tvs.enabled` on)
- Went up together, nobody online: plugin 2d96f82a on the five Paper servers (homelab's build compared with the tested jar: 954 entries, 0 different), client
  `tv-release5-real` (wasm 8c723458), gateway, nginx (`smp-csp.conf` allows YouTube's frame and thumbnails), help.yml, the switch in the private polish.yml. Backup world-20261231-090024.
- Fixed on the last day: a TV taken down before its chunk was loaded left blocks behind; a film cut off by a lost connection comes back by itself.
- The last run used exactly the final jar and client: 25 of 25 (ways out of the world, real packs, a TV taken down while somebody watches). One of them was red
  once because the test looked too early (the closing card stays 3 s on purpose). Not run on that jar: the full browser files, shader packs, real YouTube and the season night (they
  ran on the build before, which differs in one class and the config).
- Not checked yet: a real TV on the live server, a real phone, two PCs over the internet.

## 2026-12-30: TVs, last changes before the release (not deployed, `tvs.enabled` off)
- The builder decides on the TV's page whether viewers may vote to skip (owner's wish). On at first, two thirds. Off: the builder skips anything, a viewer only
  their own running video, nobody votes; the others read who can skip.
- A TV that reaches into a base counts as in that base with all its cells: for breaking, explosions and raids, also when the base comes or grows later. Two bases:
  a player needs the right in each. The tests for it were red on the code before.
- Raid digging never goes through or into somebody else's base that isn't being raided. This one works with the TVs off too.
- Found by reading, then a test that was red: with the TVs off, clearing leftovers of broken TVs also took players' own trapdoors (18 in the test). A TV remembers now
  which blocks it put up.
- The cable test failed once in a full run. Most likely the click came before the client had answered a teleport: the server ignores such a click (10 of 10 tries, all
  pieces still in the pocket; 20 of 20 laid once it had answered). Not proven for that run; the test says now whether a click or a piece was lost.
- Frame cost on a quiet PC before the fix below, 60 fps: held with a film at all five sizes, without a pack and with Complementary (slowest 1 % of frames 19.1 / 19.8 ms,
  TV dark 18.6 / 18.9).
- Found by measuring without a frame limit: with a film in view the game asked the graphics card about 20 things in every frame, and each answer waits until the card has
  done what is queued. On a busy card (two game pages) it stood still ten times in a row, 1.2 to 2.2 s each, and didn't follow a jump. SmpTvHole knows the old values from the engine's
  books now and asks nothing; `test_nothing_waits_for_the_card` counts it. Before and after, longest standstill at a film's start and 15 jumps: 4401 -> 57 ms without
  a frame limit, 1175 -> 162 ms on an overloaded card. Left: one gap of 0.6-0.8 s at a film's start where YouTube's frame shares the game's process (not in desktop
  Chromium, possibly on phones); the call is in YouTube's own code.
- The TVs' sizes and prices are read once per loaded config, not for every player and TV again; a reload still changes them at once. What all TVs cost the server per
  tick: `client/test/tv_bench.py`.
- A TV taken away beside redstone left one of its blocks behind, an iron trapdoor for whoever mined it, and no TV fitted there again: the first block that went made the
  game switch the next one to "powered", and then it no longer looked like ours. A TV's block is now known by its place and the record, in any state, and all of them are
  noted before the first goes. What a crash leaves behind drops nothing and is cleared only where our record says a TV stood; a player's own iron trapdoors stay.
- If tvs.yml can't be read, nobody knows whose the TVs' blocks are: they can't be mined, blown up or switched by redstone until the file is back, and whoever tries is told
  (`tv-unreadable`). Before, anybody could mine them as iron trapdoors.
- Two tripwire hooks around a line of our cable turned it into another kind (the game marks the string between them): the TV went dark. Whatever would close such a line
  is refused with a word (`tv-cable-hook`). A line that is closed already (by command, WorldEdit) isn't undone.
- A TV put up in flowing water no longer leaves a water source when it goes. Where the foot of a TV has no room it now says what is in the way; the game itself said nothing.
- What the TVs cost the server: the power check asks the game only where something stands that could give power, and does a tenth of the TVs each tick; who is near is
  worked out once a round (once for everything if a player is far from all TVs), and a TV's message is written again only when something in it changes; the switches are read
  once per loaded config; the once-a-minute look at a TV's blocks is spread over the minute instead of all TVs in one tick. Measured with `client/test/tv_bench.py` on a PC as
  weak as the server's, 20 TVs, 8 players, average ms a tick: 3 films 0.37 -> 0.15, no film 0.11 (the mark was 0.1: missed by a little), nobody near 0.04.
- On a phone the explanation of a button stays until the next touch, over part of the TV's volume slider. Known, left as it is.
- The gate's reds were faults in tests: seven files corrected (warps, nudges, friends_client, reel_client, twerk, signal_drops, tv_client), each shown to go red on a fault built in
  on purpose. Still open and older than the TVs: a change on the world map is lost now and then when F5 comes right after it (test_client_mods).
- Seen on the way, main has it too: the test browser sometimes reports a jump of the captured mouse; the client drops one, a second one right after it turns the view (SDLBrowser
  `isMotionSpike`). Not known whether a real mouse ever does that.
- A film that ran could fall back to "not started" without an error (seen once with real YouTube); the TV then stayed black until F5. Now: after 8 s the line above the hotbar
  says so and "Try again" is on the TV's page and in the full screen's bar (never over the picture: it may be an ad, which may look the same); after 45 s a new player comes by
  itself. Presses and automatic tries share four growing pauses, then it gives up. Whether ads really report "not started" is not known. One possible cause, not proven: we ask
  YouTube for its error messages only until its player first answers.
- On a phone the TV said "tap", but a tap on the picture only looks around unless "Screen taps" is on. Its lines now name what works (`SmpInput.use()`: press Use / tap / LT /
  right-click), and the server's hint after a TV gets power has a phone and a controller version.
- On a phone no finger reached the picture in full screen: the touch controls' menu layer (`.st-screen`) lay over YouTube's frame, so "tap the picture" and an ad's Skip did nothing.
  The layer now has a hole exactly there (`__smpTouch.hole`, set every frame from `SmpTv.jsFull`, only while a film shows; the flag "tv" going away closes it). Links in the player may
  open a new tab, never navigate the game's (the frame's sandbox).
- After a kick or a lost connection the film went on, in full screen over the "connection lost" screen and its Reconnect button: the client's TV code only runs in a world. Leaving
  the world now takes the player away (`SmpTv.gone`).
- A TV its builder took down in the moment after a teleport, before its chunk was loaded, left all its blocks standing (144 for the biggest), each worth an iron trapdoor, and the TV was
  back in the bag. The place of a TV that goes is now known and in the file at once (`Tvs.gone`): blocks in a chunk that comes later go with it and drop nothing until then.
- The TV page's buttons change places when a film starts or ends, so a press in that moment can hit "Skip". For the first small update after the release.
## 2026-12-31: the first death after a start is no slow tick any more (server only, NOT live yet, branch `first-hit-warmup`)
- The first death after every server start took a tick of 105 ms on the test PC (as slow as the homelab), the later ones about 20. Half of it was our own grave: its head is
  the first block state anybody asks for, and then the server loads its table of every kind of block. The table of every kind of entity is the same thing, about
  650 ms, in the tick of the first entity that any plugin makes.
- `Warmup.java` does both once while the server starts, on the server's thread, before it says "Done" and lets anybody in; and an invisible figure takes 36 blows and
  dies, so that the way of a hit through the game and the plugins is loaded too. Never saved, no drops, no name, no player's record. The racing server and the Season 0 museum only
  get the entities.
- Measured (pc3, 5 fresh starts each, 8 players, 05:56-06:15): first death 105.0 ms before (91.7 to 116.5), 42.8 with it (41.1 to 46.0). Later deaths are the same (18.2 and 21.0,
  they scatter from 10 to 24). The start takes about 0.75 s longer.
- What is left of the first death is a real player's own part (their client, their statistics, their inventory); only a real player could warm that, so it stays.
- The clean-up test is green (92 checks, 07:10-07:19 on pc3), also killed 0.9 to 0 s before the end of the warm-up. `client/test/warmup_check.py` looks on a real server for anything left of it: a normal start, somebody who knocks from the first moment, told to stop and killed in the middle, and
  each of the side servers.

## 2026-12-30: moved here from the status page (a test result of 12-21)
- Slow suite 12-21 (full order, one stack, site `glass`, software rendering, machine load 12-36): **414 passed / 8 failed**.
  The four old order-dependent failures are gone: `test_season0` x3, `test_signal_drops` sealed pod and `test_mods` felled
  tree passed in two full-order runs (the 12-20 condition waits / parked pages / chat helper hold); `test_kitpvp` phone hop
  measured wall time (4.7 s under load although the game did the switch) → now checks the 4 s fallback didn't fire
  (mutation-checked). New in that run: SmpLens on software rendering logs WebGL errors (`getParameter` INVALID_ENUM for
  DRAW_BUFFERi beyond MAX_DRAW_BUFFERS, and a blit from a missing colour attachment) → 2 attachments tests fail without
  SMP_GPU; plus load-timing failures (2 guns reload, 2 touch, veinminer cap 13/64, crash-tip "backgrounded") to recheck
  on a quiet machine.

## 2026-12-30: Brawl, the rules and the wiring (branch `brawl`, NOT live, nothing pushed)
- Rules, hit feel and the converted world, then the wiring as a side server that sleeps like the plots, behind `BRAWL_LIVE=0`. docs/BRAWL-PLAN.md, brawl/README.md.
- Both sleeping servers (plots, Brawl): no start with less than 2.5 GB of memory available (state `full`, the waiting page says why and lets people in once there is room), first to go when memory runs out (`oom_score_adj` 500 for their Java), Brawl 2 GB at most.
- Hits in the air looked slightly off against the original. It was the test's timing: compared by the server's own tick, all ten measured blows match.
- Two finds from reading the code, both fixed with a test that failed before: the quickest player shut beginners out of a whole match, and a colour's door stayed shut
  when its owner lost the connection on the last life or everybody did.
- Test bots on 26.3: "release the bow" is action 6 now, 5 drops the item. An empty result from a bot proves nothing until the bot is seen doing it once.
## 2026-12-27/28: TVs built (branch `tv`, not deployed, off by default)
- Plastic, screen panels, TV cable, TVs in five sizes up to The Colossus, YouTube videos on the screen, everybody at the same moment, queue and votes,
  full screen, sound cut by walls. Rules and why: DECISIONS.md § TVs. The check with normal browsers: `client/test/tv_check.py`.
- The real YouTube player was proven in the game with a film's first 60 s, vanilla and Complementary: YouTube gives an automated browser no more than
  that. The owner's own browser played past it.
- Found by the tests on the way: a second blast took parts the first had knocked out; a film moved while the last jump settled was followed late; the
  line that says why a video doesn't play could lie under its still. All fixed, each with a test.

## 2026-12-30: the racing server has the tab list (server only, LIVE ~08:45, main f2aab076)
- It was the only player server without TAB: forgotten when racing opened, no reason written down anywhere. test_configs now asks every player server for it.
- Its own numbers: wins after each name (on a drift map the best run), in the footer the track you are on with your best there, in the lobby races, wins and podiums.
  Nothing under the names over the cars.
- Measured with two cars racing: about 4 MB more memory, no difference in start time, tick 1.2-1.4 ms with and 1.1-1.2 ms without.
- Also in this release: the dynamic view distance leaves the racing server alone. At speed on new ground it went 12 -> 8 -> 12 and the client drew its whole world again
  each time, sky only for about a third of a second. Coldlight: 48 of 576 pictures without a road before, 0 of 588 after (docs/VIEW-DISTANCE-PLAN.md).
- And: each drift car's engine is worked out once and kept. It was worked out again at every spawn of a drift car and at the end of every drift run, on the main thread:
  220 to 1465 ms a call on the test PC (as slow as the homelab), under 1 ms now. The cars' values are the same to the byte.

## 2026-12-30: the status page was cleaned up
STATUS.md had grown to a pile of old notes, some of them long overtaken ("TVs not started", "racing: idea only"). Its "NEXT SESSION" part was written anew.
What stood there until then, verbatim and NOT current any more:

<details><summary>Old text of STATUS.md, NEXT SESSION, as of 2026-12-30</summary>

- **Local files moved 2026-12-24:** the repo, every smp-* worktree and all webcraft-* folders now live in one work folder
  (CLAUDE.md § Work folder; path in CLAUDE.local.md), no longer in `~`. Start Claude Code there.
- **LIVE 2026-12-30 ~06:45: main 1b3f3efc: controllers, phones and the reconnect picture** (nobody online; client only, `menu-prod` wasm 0c884e5b, no restart):
  controllers and phones keep their frame rate, held buttons at the wheel act once, button names stay off the raid bar, our menu picture shows on the reconnect screen only
  and over every resource pack. Not tried on a real phone or controller. Rollback: `push-client race-release8real`, no data involved.
  Known: the headless TEST browser makes 100,000+ mouse moves a second while the mouse is locked, also on a blank page; twice its memory ran away (cause of that step unknown).
  A real Chromium window makes none. Next: race Tab list + view distance + drift stutter (`race-tab`), then TVs, drift together, the highways.
- **LIVE 2026-12-29 ~20:55: main 9ec97b09: the RACING UPDATE with DRIFT MODE** (nobody online at the restarts, backup world-20261229-163430; plugin bc6fd672 on the
  five Paper servers, race container recreated, bot, gateway, help.yml, client `race-release8real` wasm 210967bb). Lap boards start over, old times archived, medals kept.
  It first went up without the drift maps (`race.drift-trial` was missing in race/polish.yml), fixed ten minutes later, test_configs asks for it now.
  Rollback on the homelab: `smp/polish/build/rollback-c4d8a1f0.jar`, `~/rollback-racing/` (race-records.json, private config and help.yml from before), client `release5-prod`; all together.
- **LIVE 2026-12-29 ~13:50: main c4d8a1f0: release 5, the BASE TURRETS** (nobody online, backup world-20261229-094233; plugin 8df05a30 on the five Paper servers,
  help.yml, client `release5-prod` wasm cbdd2007). Trouble with them: `bases.turret.enabled: false` in the private config + `/smppolish reload`. Rollback on the homelab:
  `smp/polish/build/rollback-053f2c72.jar` + client `release4-prod`; while the old jar runs nobody may place a turret item, and never further back with turrets standing
  (docs/BASE-TURRETS.md, HISTORY 12-29). To watch: the first raids against turrets.
- **LIVE 2026-12-29 ~10:50: main 053f2c72: small server update 2** (nobody online, backup world-20261229-064235; plugin e9dfe337 on the five Paper servers
  and help.yml, client unchanged): raid digging gets faster after 90 s, an outsider's wolves leave a base's animals alone, bases.yml keeps what a newer version
  wrote, config.yml is parsed on a reload only. Rollback on the homelab: `smp/polish/build/rollback-01591e36.jar`, a plain jar swap.
- **LIVE 2026-12-29 ~09:50: main 01591e36: release 4** (nobody online, backup world-20261229-054053; plugin e32f63bc on the five Paper servers, bot, help pages,
  client `release4-prod` wasm 96c7bf6b): what players are doing is shown live (menus, typing, AFK), the base alarm, our resource packs forced, gunshots heard again +
  "Chunk Fade", monster limit 70 (set by hand in data/smp/config). Check still open: `paper playermobcaps <name>` ends in /70 with somebody online. Rollback on
  the homelab: `smp/polish/build/rollback-5a8bcaa7.jar`, client `release3-prod`; ALARMS COME DOWN FIRST (HISTORY 12-29).
- **Known, not a blocker: the world map can lose its last change at an F5** made within seconds of it: 1 of 48 rounds on release 4's client (live) and 1 of 48 on release 5's,
  on a busy PC (12-29; same map code). The game reads the spot again once you are near it. Test: qol/test_client_mods.py `test_an_f5_right_after_a_change_keeps_it_on_the_map`.
- **Next (owner's OK given 12-29): the racing/drift update.** Its complete gate has passed (HISTORY 12-29); server and client go out together, one squashed commit, the
  racing branches are never pushed. In it: calmer cars with real gears, drift mode, new tracks, race menu + Server Links as picture cards, our own car names, border
  water, new record boards (they start empty). The medal times are a first guess and are changed on the running server (race/README.md).
  Known red with the private car shapes: TrackRulesTest on The Cauldron (6.7 s at top speed, provisional limit 7). So `./ops.sh build-polish`, which runs the suite first,
  stops on the homelab without a jar until that limit is settled: build with the `jar` task alone and compare the md5.
- **LIVE 2026-12-28 ~21:20: main 5a8bcaa7: small server update** (owner's ok, nobody online, backup first; plugin only on the five Paper servers, client
  unchanged): the Signal Jammer's sign, the car card's `<n>`, no freeze at the first bullet. Rollback: `smp/polish/build/rollback-02a4fd29.jar`, plain swap.
  **Next, each with the owner's OK:** (1) client release: branch `release4` (`forced-packs`, `activity`, `base-alarm`, `client-edits-check`, 70 monsters per player); (2) racing update: `race-release`
  (also has `explain`); (3) `base-turrets`. TVs stay off until the owner's check.
- **LIVE 2026-12-28 ~13:35: main 02a4fd29: RELEASE 3** (owner's yes, nobody online, backup first): bases that protect + raids + breach charge + Signal
  Jammer, the lucky block reel, animal stacking, 50 monsters per player (set by hand in paper-world-defaults.yml), no black band at the horizon, no warning
  triangle on our cards, the map saved before an F5, the plot server installed but closed (`PLOTS_LIVE` absent = 0). Plugin on the five Paper servers,
  velocity-return, gateway, bot, nginx, client `release3-prod` (index md5 5c79f383). Open: the owner looks at the horizon on their PC.
  Rollback on the homelab: `smp/polish/build/rollback-2ac26e47.jar`, `velocity-return/build/rollback-return-2ac26e47.jar`, `smp/polish/build/paper-world-defaults-2ac26e47.yml`;
  client before: `hotfix-prod2`. NOT a plain jar swap: `animal-stacking.enabled: false` first, keep the new jar until every farm was loaded once, bases taken down first.
- **LIVE 2026-12-28 ~06:40: main 2ac26e47: small server update** (nobody online, backup first; plugin only, on the five Paper
  servers, client unchanged): a race cut that clips the road's edge is caught, a failed player message leaves a log line. Rollback on
  the homelab: `smp/polish/build/rollback-8246129f.jar`.
- **LIVE 2026-12-27 ~18:40: main 8246129f: menu backgrounds, first click only takes the cursor, map saves before an F5, "race again" fixes** (nobody online,
  backup first; plugin on the five Paper servers, client `hotfix-prod2`). Open: a look at the menu on an iPhone.
- **LIVE 2026-12-27 ~11:20: main e89fbc70: typing bubble, smooth GIFs, race cars x1.2, schematics in SMP Settings** (nobody
  online, backup first; plugin on the five Paper servers, race tracks, gateway, client `wave2-next-prod`, help pages, nginx).
  Old race boards archived in `race-records.json`. Rollback on the homelab: `smp/polish/build/rollback-103909a5.jar`; client before:
  site `wave2-prod`. Owner to try: braking and corners at the new race speed, the typing bubble (on by default).
- **LIVE 2026-12-27 ~09:50: main 103909a5: FRIENDS + the playtest menu fixes** (nobody online, backup first; plugin on the five
  Paper servers, velocity-return, client `wave2-prod`, help pages). Friends: /friend, sneak + right-click, the Friends page in
  SMP Settings, heads on the maps, no friendly fire, join pings, linked elevators. Rollback on the homelab:
  `smp/polish/build/rollback-07220af5.jar`, `velocity-return/build/rollback-return-07220af5.jar`; client before: site `shops-prod`.
- **LIVE 2026-12-27 ~04:00: main 07220af5: CHEST SHOPS** (plugin, gateway, bot, client and the backup container's shop
  pause). Hoppers feed shops (`disable-move-event: false`). The plugin before `fd00e536` doesn't know shops: empty them first
  if you ever roll back that far.
- **Small update 2 (branch `small-update-2`, not deployed; plugin + help.yml only):** faster digging after 90 s of a raid, outsiders' wolves leave a base's animals alone, bases.yml keeps
  what a newer version wrote (must be live before the turrets), config.yml parsed on a reload only.
- **Base alarm: live since release 4** (docs/BASE-PROTECTION.md § 3b).
- **In a base, new in `release3`:** an outsider's lucky trap waits until they are out; stacks don't come apart; an empty car there can't be hurt,
  entered or opened by outsiders (**P**, the owner hasn't been asked). Tests: qol/test_bases_pairs.py.
- **Menu background, owner 12-27: all three (Harbour, Ruins, Skyline), a random one each time.** Branch `panorama`; only the chosen one is downloaded.
- **The game explains itself:** audit + fixes on branch `explain` (docs/EXPLAIN-AUDIT.md there): fewer, spaced hints, device texts, a "how it works" card.
- **Drift mode (branch `drift`, docs/DRIFT-PLAN.md there), owner 12-27:** handling holds a slide in the headless physics; the owner drives it before points
  are built. Yes to: everyone together as ghosts, a crash costs only the unbanked combo, boards for all cars + per car, and a spin catcher for the
  handbrake in normal RACING (branch `race-handbrake`, race cars only), released with the new race tracks (boards restart once).
- **TVs (branch `tv`, off):** YouTube seeking works in a normal browser (owner checked 12-27; automated browsers only get the first 60 s). Owner accepts that
  blocks and players can cover the player, against YouTube's embed rule. Next: tests without YouTube, a real video in the world, then a try-out with a friend.
- **From the owner's test drive (12-27), all before the big racing update:** (1) drift side-switch feels like a magnet, then snaps: two new variants to drive
  (handbrake worker); (2) real gears, manual + automatic in racing, drift AND on the SMP, drag strip manual: branch `gearbox` (cars stop in 3rd at the
  governor today); (3) gold is far too easy (owner beat it by 6-8 s on lap one): better bot, new medal times LAST, after the physics is final; target: first
  laps bronze at most, gold 5-10 s ahead of them; (4) slipstream more forgiving for keyboards; (5) race physics for the SMP, confirmed by the owner: gears + manual/automatic, softer fade to top speed, wind/view, wall fix; NOT speed, power, grip, slower
  steering, slipstream; fuel and tyre wear stay. SMP cars are slower by nature (own gearing and drag, all gears used), never by a limiter one can feel.
  Night Shift gets 2-3 real braking corners (owner yes 12-27; it's nearly flat out today, so no medal can be hard there); The Cauldron stays flat out.
  Decided 12-27: shift on left/right click or X/Z, RB/LB, phone buttons; one board with an "M" for manual; drag strip manual on phones too; slower approach to
  top speed; SMP handbrake gets a spin catcher HALFWAY between today's and the racing one.
- **Drift handling: the MIX stays (owner, third drive 12-27 ~19:35):** "just stick to the mixed drifting physics", feel 2 and 3 "just felt off", the mix was the "only decent
  one". Drives like the first handling until a slide starts, slides like the loose one (drift-next 90ea20a1). **The owner expects to change it later,** after
  friends have played it: keep the values in one config place. Still to come: the new gears for drift cars, phones, every car on every map.
- **Acceleration: CALM, for the smp and racing (owner, 12-27 ~21:10): "Calm is like, it's perfect."** gearbox dae38e95: thunderclap 0-100 in 12 s on the smp, 5.4 s in
  racing, every gear lasts; top speeds unchanged; drift cars keep their own pull. Protected feel: later fixes may not change it. They like the wind effect.
  Next: the open tests for calm, collision fix, merge, then track checks, and the medals last (set by the owner's laps; old gold is too easy).
- **SMP handbrake:** halfway = strength 2.5 (spins on flat ground 22 % -> 10 %), reviewer agreed; built on top of the gearbox.
- **Racing HUD: D** (owner): minimap and sidebar hidden while driving, back on the grid, standing still and at the results. At the results
  the sidebar follows once the big time has gone (branch race-session-4).
- [ ] **Phone, open (not racing, live today):** the pickup feed ("+3 Dirt") lies partly under the jump and use buttons. Moving it up would put it where the
  sidebar is. Picture: `webcraft-sites/race-session-lab/shots-hud7/hud-all-at-once-390x844.png`.
- **Night Shift draft A** (hairpin, tight street corner, last corner) is being built; the owner has seen the map.
- **Bases with protection, raids and Signal Jammer: DONE on branch `bases` (cf87cfa8).** Owner (12-27): no bases on strongholds, fortresses, bastions, monuments, ancient
  cities, trial chambers (villages allowed); raiders who die also come back 400-500 blocks away; jammer prices fine. Being merged with reel, stacking, friends and the plot
  world on `release3`; still to test there: guns, grenades and cars inside a base.
- **GitHub's Java job is red since release 2:** 4 race tests on Ridgeway and Quarry Dash, only with the stand-in cars (GitHub has no private car shapes); goes with the new tracks.
- **Lucky block reel round 2: DONE on branch `reel` (4131ef7f). Owner saw the recordings (12-27): "i love the result".** Length and loudness stay as they are. Ships with release 3; jar and client only together (the START
  message has a new field); check that no live config overrides `reel-ticks`. Details: `docs/LUCKY-PLAN.md`.
- **Animal stacking + fewer monsters: DONE on branch `stacking` (71252656), approved by the owner 12-27, in `release3`.** 24 per stack. The monster limit is 70 again (owner 12-28, live since release 4). Deploy: jar, help.yml, `tools/`, restart smp, and BY HAND `entities.spawning.spawn-limits.monster: 50` in data/smp/config/paper-world-defaults.yml
  (the sync skips it). Rolling back: `animal-stacking.enabled: false` first and keep the jar until every farm was loaded once, or stacked animals are lost.
- **Browse skins / schematics in the game:** approved, `docs/BROWSE-PLAN.md`; starts after the small update and bases.
- **Slipstream (owner yes 12-27):** races only, about +6 % close behind a car; race records and time trial records become separate boards.
- **Being built (branches):** `reel` (CS2 lucky reel, second round after the review), `stacking`, `panorama`, `activity` (menus and
  AFK shown live), `tv`, `drift`, `engage-design` (docs/ENGAGE-DESIGN.md with the owner's answers § 9a).
- **Bases: live since release 3** (FRIENDS-BASES-PLAN §§ 3-6; DECISIONS § Bases):
  base block, 97 / 129 / 193 blocks, border, only you + friends put up shops and mailboxes, strangers' go back to them with everything,
  8-minute raids. A deploy needs the polish jar, `help.yml`, the client (the block's model) and the bot (the raid DM). Wave 4's
  alarm and turrets plug into `Bases.listen(Events)`, `baseAt`, `allowed`.
  Same branch, second part: a base protects (outsiders can't break, place or open), raids need a breach charge and put every wall back
  when they fail, the Signal Jammer stops raids for days: docs/BASE-PROTECTION.md. Needs a client build (two icons).
- **Plot server: installed with release 3, asleep and closed until `PLOTS_LIVE=1`** (docs/PLOTWORLD-PLAN.md; how to open it: plots/README.md
  "Order:"). Before that: a real client build and `./ops.sh plots-measure` on the homelab (owner's yes first).
- **Resumed 2026-12-26.** Owner-approved order: **wave 1** race-fix leftovers (cars left outside a
  shrinking border, border + creative-copy e2e, full gate), chest shops (gate, owner review, deploy), 4-car pile cost (done),
  touch move + look (done); **wave 2** playtest fixes (food bar gold only as an eating preview, inventory buttons, typing bubble, smooth GIFs, F11 + a Ctrl-sprint fullscreen tip,
  install as app, race cars x1.2, menu background, Complementary error text); **wave 3** friends + bases (plan doc for
  the owner first); **wave 4** alarm, turrets, vein preview, lucky reel, animal stacking, Server Links gallery;
  **wave 5** drift mode, plotworld. The owner approves every deploy.
- Heavy jobs (gradle, client builds, browser tests) go through `tools/heavy.sh` (4 slots while 7 GB are free; `--build` = client builds only, one at a time; gradle runs without it).
- Deploys: `up -d --build gateway bot` when they change; homelab plugin jar via `gradlew jar` after the local gate
  (a homelab test run takes ~1 h).
- **LIVE 2026-12-24 ~15:15 (main ad58ee1 + nginx fix, nobody online): RACING** (RACE_LIVE=1). Race server up, 4 tracks
  x 4 copies built; Server Link "racing" on every server -> /race/; velocity-return rebuilt; watchdog 40/40.
  test_race 9/10 (corner-cut e2e known open). Race HUD on vanilla bars (SmpHudKit RACE slot = phase 2).
  Note: the homelab build-polish runs the plugin tests single-threaded (~1 h); NetSimGroupTest's 4-car pile budget
  (5 ms) measured 7.1 ms on the homelab CPU -> jars were built with `gradlew jar` after the local gate; perf follow-up open.
- **LIVE 2026-12-24 (afternoon, main 70cf487, nobody online, backup first):** CARS on the creative test plot and the
  season world (owner 12-24: merge as soon as ready, test now). Car Workshop from the recipe book -> parts -> car; HUD on
  SmpHudKit; netcode protocol 7 + push-through/pile-gap fixes; gate 802/0/0. Plus phone memory-crash recovery
  (SmpCrashRecover: undo the heavier change -> pack off -> Low, one line) and the low-memory High/pack warning (SmpHeavy).
  Owner judge list after the drive: power slide, 60 % truck shove, quad wall-stop jolt, lean at rest, iPhone. Racing next.
- **LIVE 2026-12-24 ~05:55 (main b635947, nobody online, backup first, watchdog 37/37):** next2 = QoL batch 4 (both stages),
  voice/HUD in the game HUD (SmpHudKit, mic beside name tags, 18 browser settings hidden), the settings-freeze fix + safety
  net + Low/Medium/High presets, dynamic view distance 8/12/16 (owner OK 12-24), test plot relog fix + animals + test nether.
  Deployed: polish jar on all four, gateway rebuilt, production client pushed, TAB re-synced, `phase test` re-run.
  Owner 12-24: pre-generate the season world (radius 5000, ~4.3 h) before launch: already a launch-automation step (LAUNCH-PLAN § 8);
  museum stays at a fixed 8.
- **LIVE 2026-12-23 ~16:00:** the same tab menu on every server (network counts line, own stats per server; main cf58689, watchdog 37/37).
- **LIVE 2026-12-23 ~07:40:** wind charges throw other players x1.6 (main 4330c6e, watchdog 37/37).
- **LIVE 2026-12-23 ~05:50 (main e124130, nobody online, backup first, watchdog 37/37):** test plot = everything testable + /gamemode, Server Links/Windows key/Ctrl sprint, wind charge self-launch, mace kit, elytra fixes (HISTORY 12-23).
- **Before: LIVE 2026-12-22 ~16:40 (main 230b758 deployed with nobody online, backup first, watchdog 37/37):** everything from the
  `integrate` branch: TaCZ-style scopes + thermal sights, gun actions + balance, Gunsmith's Bench, lucky blocks, hand radios,
  mailboxes, armored elytra, deathmatch pick-before-spawning (+ welcome once, idle never auto-deployed, Server Links back),
  cross chat on every server, engine webcraft 7852f0e, the skeptic swarm's fixes. Production client pushed, smp-polish on
  smp/fps/kitpvp/museum, smp-return rebuilt, gateway + bot rebuilt. `/gun dump` answers on smp + fps only (as intended).
  README teaser pictures + numbers pushed (owner approved).
- **Next:** owner test list (below), cars (branch `cars`, supervisor + workers), the 15 engagement features in waves
  (docs/ENGAGEMENT-PLAN.md), chest shops brainstorm, TV step 2 (needs the vault iframe exception).
- **Known open (skeptics):** no GPU context-loss handling upstream; aiming flag trusted by the server; eye tolerance 1.5 vs
  passengers shooting from fast cars (revisit with cars); iPhone/Safari, real lag and real mics untested by agents.
- **TVs, owner 12-27: YouTube only for now, and it must play on the TV itself.** Twitch refuses pages that aren't on port 443 (ours is 8443);
  parked, look for a legitimate way later. A Twitch tab next to the game is not wanted.
  Watching TOGETHER is the point: everyone at a TV sees the same video at the same moment. Inspiration: Garry's Mod Cinema (link requests,
  queue, vote-skip, server clock) and Metastream; behaviour only, no code copied (GPL / no licence found).
  Decided 12-27: craftable TV sizes in tiers, proposed 3x2, 5x3, 7x4, 9x5 (2x1 was "a monitor"; bigger = prestige, same videos), plus a last one that needs its own
  cinema: 16x9, working name "The Colossus" (nether star, 4 netherite ingots, 8 diamond blocks proposed), fullscreen while watching without
  a restart, sound that fades with distance and is cut by walls and doors.
- **Race restart bug (found 12-27, maybe live on Quarry Dash):** a restart from far away can leave the car stuck before the chunks load; separate
  fix coming from branch `race-maps`. Owner yes 12-27: widen Ridgeway's S to 12 and Quarry Dash to 11, with the new tracks.
- **New bigger race tracks (owner 12-27):** branch `race-maps`, for the x1.2 cars; drift maps and the card race menu are on `drift`.
- **Game console for the TV (owner's idea 12-27):** docs/CONSOLE-PLAN.md; brainstorm with the owner, built after the TV's blocks.
- **TV:** spike works without shader packs (docs/TV-PLAN.md § Steps); step 2a (shader packs, leaks, edge cases)
  done and in main, switched off; the full build (plastic, screens, cable, YouTube/Twitch) not started, needs the
  owner's go-ahead (vault iframe exception + CSP).
- **Cars (owner 12-21, later):** research done (docs/CARS-RESEARCH.md): no mod can be reused like TaCZ (all assets reserved), so our own engine with Ultimate Car Mod-style survival; owner chose the detailed Immersive Vehicles look (permission granted, private pack only), simple fuel, tyre wear + repairs, elytra-cruise top speed, faster on roads.
- **Racing mode (owner 12-22, after the cars are finished):** a side server with tracks, a car selection menu, time trials,
  sprints and circuits. Also a proving ground for tuning the cars. Not started; idea only.
- **Owner 12-27: build ALL of docs/ENGAGEMENT-PLAN.md + the small parked ideas, before the season where possible** (waves A-F there; designs first).
- **Engagement features (owner 12-22, after launch):** 15 picked from a research list (advancements, records, weekly paper,
  gun kill counters, trophies + shiny mobs, Field Log, Saturday event night, radio hunts, ...): docs/ENGAGEMENT-PLAN.md.
- **KitPvP bug (owner 12-23, to fix):** a player standing on the very edge of the spawn can get stuck between spawn
  and arena: the arena counts them as entered (so the spawn's movement rules no longer apply the way they should), but
  they are still on the spawn, and they can't move. Reproduce at the spawn edge; the entered-arena check and the spawn
  boundary must agree (one shared line, no gap/overlap).
- **Deathmatch killcam (owner 12-23, to do; judged doable without jank):** after a death, ~4 s replay from the killer's
  eyes before the loadout menu opens (any key skips; the deploy clock starts after it). Smooth only if the SERVER sends
  the track: it keeps the last ~6 s of every player's exact look (floats from their movement packets, not the 1.4 deg
  entity bytes), aim-down-sights, shots, reloads and gun/attachments at 20 Hz, and sends the killer's track to the
  victim on death (~4 KB). The client plays it with a client-side camera entity, the killer's gun drawn in first person
  by our gun renderer (fire/reload/scope from the track), other players from its own recent entity buffer. Deathmatch
  only (static map); the smp gets none. Check every gun/scope in it (owner rule).
- **Chest shops (owner 12-22, to do):** players sell items from chests to each other. Implementation to be brainstormed with
  the owner first.
- **Guns LIVE on the smp (2026-12-15 23:4x, deployed with nobody online, watchdog 37/37; `/gun dump` answers on smp +
  fps, unknown on museum + kitpvp).** Owner signed off the balance; "on from day 1". Same deploy: ammo-panel labels
  (mode under the digits, name under the picture), saturation outlines, crash-tip per-tab keys, scope glass. Survival
  side: play-through + balance decided 12-21 (see above).
- **Guns, where they stand** (rounds 2-5 and every fix: docs/HISTORY.md 12-14 to 12-16; plan + build logs:
  docs/GUNS-PLAN.md): 38 TaCZ guns with attachments, grenades and launchers (deathmatch only), balance signed off.
  The fps deathmatch (Server Links, /fps/) stays the testing ground; ops tune live there with `/gun set|dump|reload`.
  Survival audit 12-16: one hole fixed (the redstone Crafter ate special items), qol/test_guns_survival.py added.
- **Slow suite:** `tools/build-sites.sh` first, then `tools/test-all.sh --slow`. Latest (12-21, main + glass site): 414
  passed / 8 failed: 2 scope-glass WebGL errors on software rendering (fixed on the lens branch), 6 load-timing (recheck quietly).

</details>

## 2026-12-30: other cars are drawn where they are now (branch `car-lag`, NOT live)
- Owner, after a race with somebody at 250-300 ms: "he kept rubberbanding boosting in front of me and the same for me on his screen". Measured cause: the shared simulation of two close cars
  switched on and off about ten times a minute; on = the other car in the present, off = 10 to 17 blocks in the past.
- Drivers now see the others in the present all the time (docs/CARS-PLAN.md § Netcode, "The others in the present"; DECISIONS.md). `Net.VERSION` stays 8, old and new pages mix.
- Two real browsers at 300/300 ms, 95 % of the frames, along the road: door to door 9.8 blocks off before, 0.9-1.3 now; half a second apart 11.9-12.4 before, 0.8-1.0 now. At 20/20 5.1-5.3 and 0.4.
- Found only in the browser: TeaVM's `Math.IEEEremainder` cuts off instead of rounding, so other cars left the road at every bend across 180 degrees. All library functions in use are now compared
  between Java and the browser, and a recorded race is played in both (test_car_determinism.py, `LibCheckTest`).
- The server waits longer for a late driver's keys while nobody can be reached: no more shoves with nobody near.
- A driver whose line dies: the car brakes on the others' screens when the server stops it (2.5 s), instead of driving on 10 blocks and rolling back.

## 2026-12-29: the menu picture only on the reconnect screen, and under every resource pack (client only, live 2026-12-30 06:45)
- Owner: only when a player left or lost the connection. Loading and the first connecting are plain dark and fetch nothing any more.
- With Faithful 32x (it has a panorama of its own) nobody ever saw ours. No panorama file is read any more, the plain dark one is made in the client.
- A resource reload (pack switch, F3+T) on that screen keeps the picture that is there; it was thrown away and another one fetched.
- Tests: test_menu_background.py. Also: with the drift maps open the race menu's plain list is longer than the screen, and test_race.py pressed where
  the button would have been; it scrolls now, and qol/test_race_list.py presses every map with a thumb and a controller.

## 2026-12-29: controllers and phones keep their frame rate (client only, live 2026-12-30 06:45)
- The game draws 30 frames a second after a minute without input and 10 after ten (pinned on in SmpOptions), and it only heard key and button events and
  the mouse. Playing with a controller or on a phone, or holding one key down, counted as away. `SmpPresent` tells it every frame. Really away still
  saves; so does a worn stick at rest or Caps Lock.
- At the wheel d-pad up (lights), d-pad right (view) and, by hand, d-pad down (hotbar) acted on every frame while held: once a press now. What is still
  held on getting out of the car does nothing on foot.
- A phone's top button names stay inside their buttons; they hung over the first boss bar's text.
- Tests: qol/test_present.py (puts the page's clock ahead instead of waiting), qol/test_gearbox.py (held buttons).

## 2026-12-29: the racing update passed its complete gate (one squashed commit, live 20:55)
- Code of the gate = the released code; after it only tests, docs, a comment in docker-compose.yml and one line in tools/launch.py (the race server's medal times file is kept at
  a season start) changed.
- Browser and server tests: 212 files, 2627 passed, 7 failed, 1 error, 61 skipped (tests for the real packs, measurements, one set-up miss). Of the reds one is known on main (cars_lean) and one
  is the brand check, which needs other files in its session; the rest were faults in five tests and the missing line in tools/launch.py. All fixed, rerun green.
- With the production packs: glint 3, shader messages 3, alarm 50, turrets 14, settings 7, clouds 4, guns 35, border water 3 passed.
- Java: with the private car shapes 1918 run, 1 failed: TrackRulesTest, The Cauldron holds top speed for 6.7 s, provisional limit 7, still being measured. It ships red by decision, not
  skipped and not loosened. With the built-in shapes (as on GitHub) 1912 run, 0 failed.
- Records: every board starts empty, the old times are in the archive, counts and medals stay. Rollback run with the two real jars, live -> release -> live -> release: with the copied
  race-records.json put back everything is as before; without it the old times stay in the archive and the medals are gone at the old jar's first start.

## 2026-12-29: one name per car, ours (branch car-names, goes out with racing, not deployed)
- The game showed the private pack's names, the Discord bot and the stats page the car id. Now everything a player sees says our name, and its kind where
  there is room ("Diplomat (sedan)"). One table for server and client: `CarNames` (cars/physics); neither a new geometry nor a private config can
  change a name. Ids are untouched (configs, records, ghosts, medals, logs). The record message carries `carName` beside the id.
- Items from before carry the old name: `CarItemNames` puts them right at login, when they move, when a container opens, when a chunk loads, in shulker
  boxes and bundles, and in the letters of returned cars. A name from an anvil stays. Chest shops see old and new as one item.
- The old names are read from the private geometry at runtime, so that file has to stay beside the private config.
- Tests: CarNamesTest, CarItemNamesTest, qol/test_car_names.py (with a search of the tracked files for the private names).

## 2026-12-29: the action bar stays readable beside the chat (branch action-bar on race-release, not deployed)
- "base block: 28 blocks" lay under the chat's lines on every GUI narrower than about 800 px. Now it sits just above them (`SmpActionBar`, DECISIONS § The action bar and the chat).
  Client only, needs a build. Tests: qol/test_action_bar.py, and the drift arc in qol/test_drift_points.py.
- Second look the same day: on a desktop the raised line lay on "LOW AMMO", "click to play", a schematic's arrow and the lucky block reel, and a long one on a passenger's ammo.
  All five shown by a failing test first, then fixed; phones were clear already. Tests: qol/test_action_bar_hud.py.

## 2026-12-29: Server Links as picture cards (branch links-gallery, goes out with racing, not deployed)
- Esc → Server Links… is a page of cards that scrolls: a picture of the place, its name, one short line, and "3 playing" (the tab list's counts). Links
  open exactly as before (a card runs vanilla's own click); if the page fails, vanilla's list opens. Mouse, wheel, keys, controller, touch.
- One look with the race menu: `SmpCardScreen` under both (docs/DRIFT-PLAN.md § One gallery). `smp:qol` 23, feature bit 1 << 20, `LinkCards`.
- Fixed in the race menu: on a phone the page's keyboard button lay on "Close" and the "move stacks" arrow on "Join" (on small ones "back" on the
  first card too). Both stay away on card menus now, and tabs and cards begin under "back".
- Pictures: `client/links/` (640 x 360), from test servers with invented worlds and players; season 0 and the deathmatch map are the real ones, no names.
- Tests: qol/test_links_page.py, qol/test_cards_touch.py (red before the fix), ConfigTest.everyLinkHasACard.
## 2026-12-27: drift handling, headless (branch drift, not deployed)
- A slide a keyboard, gamepad or phone player can hold, in all 11 cars; smp and race cars unchanged. No points, maps or menu yet: plan in
  docs/DRIFT-PLAN.md. `race.drift-trial` (off) gives the Proving Ground's cars the handling for the owner's first drive; needs a new client.
## 2026-12-28: the Signal Jammer's sign can be read (branch jammer-sign, not deployed)
## 2026-12-29: water shows through a base's border (branch border-water-main, not deployed; client only)
- The border's walls are text displays; the client drew them before the water and let them write depth, so water, ice, stained glass and the
  backgrounds of texts behind a wall were missing, with and without a shader pack. Now text backgrounds 64 blocks high or more (only the border has
  any) tint without writing depth (SmpWalls, SmpRenderTypes.wall). qol/test_border_water.py, test_configs `comes_near_a_walls_size`.
- Tests, on a client built before the merge with release 4: without a pack 5 passed; with Complementary 3 passed (two others measure without a pack only), and its
  clouds, fog and reflections look right. The client this ships in needs both runs again (Complementary needs a site with the real packs).
- Cost of a border that fills the picture, median of 24 stretches of 5 s, no frame limit: 0.58 -> 0.76 ms a frame, with the old drawing 0.76 -> 0.90 ms. The very first
  measurement had one stretch of 4 frames in 5 s with the border off; it didn't come back in 48 more stretches, cause unknown.
## 2026-12-29 ~13:50: release 5 live, base turrets (main c4d8a1f0)
- Owner's ok, 0 players on all five servers, backup world-20261229-094233. Plugin 8df05a30 (the md5 the worker predicted), help.yml, client `release5-prod` (cbdd2007). smp healthy after
  71 s, client, race + fps 84 s, kitpvp + museum 99 s; 0 errors, no test hooks. No bases on the live server yet.
- Tests: Java 1,578 of 1,580 (2 skipped), browser 858 passed, 1 failed (an F5 right after a change can lose it on the world map; release 4 has it too, 1 in 48), rollback 3 of 3.

## 2026-12-29: release 5 put together: the base turrets (branch release5, not deployed)
- On main 053f2c72: base-turrets + the fix for hidden admins + the turret's line in `/help base`. Plugin, help.yml and client; no bot, gateway, nginx or config change.
- Rolled back to the live jar and forward again with the real jars: no turret, round or owed turret lost or doubled, bases stay on. Meanwhile turrets stand as invisible blocks, and
  a turret ITEM placed under the old jar is lost (it becomes a plain barrier): tell players, or use `bases.turret.enabled: false` instead of a rollback.
- The 69 and 78 ms ticks of the big case didn't come back in three more pairs; what they were can't be said any more (docs/BASE-TURRETS.md § 6).
- Tests: Java 1580 (0 failed, 2 skipped); browser 858 passed, 1 failed (the F5 one below), 12 skipped: turrets, bases, raids, alarm, friends, guns, herds, race, kitpvp, museum, fps,
  client, and the production client with the real packs. test_configs 70.
- Found, not new: an F5 within seconds of a change can still lose that change on the world map, 1 of 48 rounds on release 4's client and 1 of 48 on release 5's, on a busy PC
  (same map code). The game reads the spot again once you are near it. Not fixed here.

## 2026-12-28: base turrets (branch base-turrets, not deployed)
- Up to four guns in one's own base: monsters and raiders, strangers after a warning if the owner wants it. BaseTurrets, core/Turrets, core/TurretRules; docs/BASE-TURRETS.md § 0.
  Hit by a raider it shoots back, up to 48 blocks (`back-range`, `back-seconds`, `back-lead`).
  12-29: a hidden admin is no target and doesn't stop a shot, whichever way they hide (Paper's own, from each player as vanish plugins do, or their "vanished" sign).
  Before, one who was alone in that world was shot at, and a turret held its fire when one stood in the line.
  Cost on the slow test PC: 0.4 ms a tick in the big case (80 turrets, night, a raid), 0.7 with three raids at once (known deviation, docs/BASE-TURRETS.md § 6).
  New models (client/icons/make_turret.py): needs a client build. Tests: TurretRulesTest, TurretBalanceTest (raids played out), qol/test_bases_turrets.py.
## 2026-12-28: bases.yml keeps what a newer version wrote (branch bases-keep-unknown, not deployed)
- Found by running a rollback for real (alarm jar a603f7ee -> 5a8bcaa7 -> a603f7ee): one owed item the old jar doesn't know and ALL bases were off, unprotected (the file itself
  stayed untouched); with nothing owed, its first write dropped every alarm. 5a8bcaa7 can't be helped: keep a copy of bases.yml before going back to it.
- From this jar on: unknown sections, details and owed items are kept and written back as they were, with one warning in the log (core/BaseKept, DECISIONS). Must be live before the turrets.
## 2026-12-29 ~10:50: small server update 2 live (main 053f2c72)
- Owner's ok, 0 players on all five servers, backup world-20261229-064235. Plugin e9dfe337 + help.yml only. smp healthy after 69 s, race + fps 84 s, kitpvp + museum
  100 s; 0 errors, no test hooks.
- Tests: Java 1564 (0 failed, 2 skipped), base/raid/alarm/friends + config reads 257 passed, 2 skipped, rollback with the real jars passed. Not repeated: herds, guns,
  race, kitpvp, museum (only config-reread reaches them); they run with the turret release.

## 2026-12-29: small update 2 put together (branch small-update-2, not deployed)
- On the live release 4: bases-keep-unknown + config-reread + raid-dig + base-pets. Plugin and help.yml only, no client, bot or gateway change.
- Tests: Java 1564, 0 failed, 2 skipped; all base, raid, alarm and friends tests + config reads 257 passed, 0 failed, 2 skipped (one only takes pictures, one needs the real packs).
- Rolled back to release 4 and forward again with the real jars, one alarm standing and one owed: nothing lost, doubled or changed in bases.yml. A plain jar swap.
- Found while merging: git's rerere replayed an earlier wrong resolution of SiegeTest and dropped anAlarmDecidesNoRaid without a word. It is back, and also asks the new digging
  rule. Merge raid-dig with `git -c rerere.enabled=false`.

## 2026-12-29 ~09:50: release 4 live (main 01591e36)
- Owner's ok, 0 players on all five servers, backup world-20261229-054053. Order: bot, monster limit 50 -> 70 in data/smp/config/paper-world-defaults.yml, jar
  (e32f63bc; smp healthy after 63 s, then race + fps, then kitpvp + museum), client `release4-prod` (wasm 96c7bf6b). 0 errors in the logs.
- No bases.yml on the live server yet: nobody has placed a base, so the alarm's rollback trap has nothing to hit today.
- Rollback: `rollback-5a8bcaa7.jar` + client `release3-prod`. As soon as alarms stand: owners take them down first, copy bases.yml with the server stopped, and
  `grep "kind: ALARM" bases.yml` must find nothing, or the old jar switches all bases off. Gentler: keep the jar, `bases.alarm.enabled: false`.
- Discord: the Signal Jammer + alarm message is posted.
- The PC froze 03:48 the same night (USB4 controller didn't wake up, memory nearly full from our tests); no damage found, only running tests lost. `tools/heavy.sh`
  now wants 10 GB free and a quarter of the swap before a test starts.

## 2026-12-29: release 4 put together (branch release4)
- forced-packs + activity + base-alarm + client-edits-check on main d102e9ab, and the monster limit back to 70 (owner). No text conflicts except two additions at one spot.
- Found while merging: the new check in apply_smp ran before the "already edited" guard, so a second run said something about a missing file. Order swapped.
- release 3's check of the monster limit (`/paper mobcaps`) says 0/0 for any limit while nobody is online. `paper playermobcaps <name>` tells it;
  qol/test_herds.py asks that now.
- Menu picture test, "2.84 off" now and then: the test looked in half-degree steps, and a perfect skyline picture between two steps measures up to 4.56.
  It looks to 0.02 degrees now, same limit (2.5): 12 of 12 passed on the old and the new client, at most 0.96 off.
- Clouds test (`renderClouds: fast`), 9 patches instead of 10: the clouds drift with the game time. Measured at the same 30 moments on the live and the
  new client: 4 of 30 have fewer than 10 in all four directions, on both. The test is still like that (a fixed game time would cure it).

## 2026-12-28: thick walls buy less time in a raid (branch raid-dig, not deployed)
- Owner's rule: after 90 s of digging (all raiders together) no block takes longer than 1 s; what defenders put back always takes its full time. Numbers in
  config `bases.raid.dig-warm-seconds`, `dig-fast-seconds`. Both sides get a line when it switches. docs/BASE-PROTECTION.md § 2.
- One simulation for walls, alarm and turrets (`SiegeSim`, with the game's own clocks), results as ranges over the guesses.
- Two reds in the full browser run of d509b1b7 (155 passed):
  - test_an_empty_car_in_a_base[peace], one block of soil too many: the test's fault, proven. It counted dirt, then grass; grass that spread in between was
    counted twice (21 of 60 such counts too high, never when both are counted in one tick). It counts in one tick now.
  - test_a_base_in_another_dimension[nether], C collecting the sent-back shop's items: CAUSE UNKNOWN. Not seen again in 38 repeats. Ruled out: the raid
    rule (no raid in that step), items lost before it (`conserved` had just passed). NOT ruled out, as first said here: mobs. These
    tests run on normal difficulty, and `spawn_mobs false` only held in the overworld; the test now switches it off in its own dimension too. Another guess: "one moment · tap again"
    (a save still pending) on a busy PC. The assertion now shows the refusal or the inventory, so a next time will tell.
## 2026-12-29: an outsider's wolves leave a base's animals alone (branch base-pets, not deployed)
- They never could bite one, but an arrow that did no harm still sent them after it: the game notes who was shot before the damage is refused. Now they don't
  go for it at all (BaseGuard.onLure), and one that was after it before it came onto the land gives up at the first refused bite. Owners' and friends'
  wolves, wolves that defend their owner, and raids: as before. Found by a red run of test_bases_pairs in the race release; the new case "arrow-wolf" hits it every time.
- The same test once had a cow burn "from an outsider's sword" (base-turrets). It was fire on the ground: a friend's lightning leaves it, and it outlasts the next few hits. The
  outsider's fire sword did nothing 40 times out of 40 in a clean pen. The test puts the fire out before each hit now, and says "burn-fire" when a block did it.

## 2026-12-28 ~21:20: small server update live (main 5a8bcaa7)
- Owner's ok, 0 players on all five servers, backup world-20261228-171011. Plugin only (md5 9c5bfda8): the Signal Jammer's sign, the car card's text, the
  block state table at the start. smp first (healthy after 69 s), then race + fps, then kitpvp + museum. 0 errors; the table takes 418-1090 ms there.
- Rollback: `smp/polish/build/rollback-02a4fd29.jar` (homelab), a plain jar swap. Java 1527 tests, 0 failed, 2 skipped.
- Next client release: forced-packs, activity, base-alarm. Then racing (race-release: all of it + explain).

## 2026-12-28: the Signal Jammer's sign can be read (live, see above)
- It was almost black with the antenna through its middle: both stood inside the solid block, where there is no light, at the same height. And it was
  gone from 4 blocks on: our default graphics preset halves how far entities are drawn. Now above the antenna, bright, drawn from 8 blocks with
  that preset (16 at 100 %). Displays aren't saved with the world, so signs that already stand get the new look with the restart.
- With it: `card-text-fix` (the car card's "get in" text).
- Found, not changed: water behind the border wall isn't drawn, with and without shaders. The wall is made of text displays, which the game draws before water
  and into the depth picture. A fix is a client edit: draw the border's walls after the water.
## 2026-12-28: block state table at the start (plugin only, live, see above)
- The first bullet that hit a block after a server start made Paper build its table of every block state on the main
  thread (`CraftBlockData`'s static block: any first use builds all of it). On a test server some 9 minutes old the server
  stood still 250-335 ms, and the shots of that time were refused as too fast. Found with a flight recording.
- Now asked for first thing in `onEnable`, on every Paper server; the log says `block state table ready in N ms`.
- On the third PC (nearly the homelab's CPU, busy with another job): 349-600 ms, mean 491, 6 boots; the whole boot didn't get
  measurably longer (21.1 s with, 21.4 s without, 6 each).
- Tests: qol/test_guns_skeptic.py, the first burst into the ground (it needs the 9 minutes of tests above it) and the log line.

## 2026-12-28: our own resource packs are forced (branch forced-packs, not deployed)
- Owner: the "server icon" packs showed in the Resource Packs menu and could be switched off. It was `smp-icons.zip` and `smp-guns.zip`
  (the signs in texts, guns, cars). Off until the next page load, by mouse, touch and keyboard. Also found: a curated pack switched on landed ABOVE ours.
- Now required, fixed, always on top and not listed (docs/DECISIONS.md § Our own resource packs). client/test/test_forced_packs.py reads
  what the game itself says it loads, in which order.
## 2026-12-27: live activity built (branch activity, not deployed)
- Open menus float in front of players, items fly, arms type, AFK players sleep, "name is typing" over the chat line. The why and the
  privacy rules: DECISIONS.md § Live activity. Server `LiveNet` + core `LiveLook`, `ItemFlow`, `LiveMenus`; client `SmpLive*`.
  smp:qol type 12 both ways, feature bits 16384, 32768.
- Tests: LiveActivityTest, qol/test_live_net.py (raw clients: what each player is sent), qol/test_live.py (two browsers, a controller, a
  phone). By hand: probe_live_gifs.py (GIFs + pictures), probe_live_cost.py, probe_live_car.py.
- Found on the way and fixed: a controller's cursor was drawn on a slot when a menu opened, but the game's own mouse stood in the corner
  until the stick moved, so a first press missed the slot.
## 2026-12-28: bases.yml keeps what a newer version wrote (branch bases-keep-unknown, not deployed)
- Found by running a rollback for real (alarm jar a603f7ee -> 5a8bcaa7 -> a603f7ee): one owed item the old jar doesn't know and ALL bases were off, unprotected (the file itself
  stayed untouched); with nothing owed, its first write dropped every alarm. 5a8bcaa7 can't be helped: keep a copy of bases.yml before going back to it.
- From this jar on: unknown sections, details and owed items are kept and written back as they were, with one warning in the log (core/BaseKept, DECISIONS). Must be live before the turrets.

## 2026-12-28: base alarm (branch base-alarm, not deployed)
- A block for your own base: a stranger on the land = one private Discord message to its owner and one line in the game (docs/BASE-PROTECTION.md § 3b).
  The owner and their friends see strangers in there through walls (PrivateGlow) and on their maps, until raiders break the alarm.
  BaseAlarm, core/Alarm, core/AlarmWatch; bot event `base-alarm`, awaited; `dm_player` now tells closed messages from a Discord that is down.
  New block pictures (client/icons/make_base.py): needs a client build. Tests: AlarmWatchTest, qol/test_bases_alarm.py.
  Intruders are a red diamond with a "!" on the maps, no face; an older client still shows a head (needs the client build for the diamond). Somebody in a car glows like on foot.
- Seen once and never again: test_friends' bed-and-anchor test went red one time (15 of fire damage in the nether instead of the blast's). Ten runs alone were all green
  and nobody burned in them, so the guess that the blast's fire did it is neither confirmed nor ruled out.
- docs/BASE-TURRETS.md: how turrets would fit in (design only) and what the owner has to decide.

## 2026-12-28: client edits that never reached the game (branch client-edits-check, not deployed)
- `client/apply_smp.py` changed three files as plain text (EDITS) that webcraft's build generates again from its patches right afterwards. The build
  stayed green and four edits were missing: a new sound taking the slot of a less important one (since 12-20) and a settings page's last single option
  (Video Settings: "Chunk Fade", since 12-23). They are PATCH_EDITS now.
- Two checks stop the build: a plain edit to a generated file (before anything is built), and `apply_smp.py --verify` after `build.py all`: every file we
  wrote or edited must be compiled as we left it (test_configs `lost_client_edit`).
- Sounds: with all 30 slots taken a gunshot or horn plays and the least important sound ends. Never cut: repeating sounds (the engine wouldn't start them
  again), and a long sound no longer loses rank just for being long. qol/test_sound_slots.py.
## 2026-12-28: config.yml is parsed on a reload only (branch `config-reread`, plugin only, not live)
- The test plot's timer asked every 5 s whether the test nether should exist, and that parsed the bundled config.yml (170 KB) again, on the
  main thread, on every server without a test nether loaded. Every command tree sent to a player (a join) parsed it too.
- Now `SmpPolish.publicConfig()` hands out the copy the last reload read; `/smppolish reload` reads the file again as before.
- Third PC, nobody online, busy with another job, 3 runs of 3 minutes each: 36 parses before, 0 after; longest tick per minute (first minute
  left out) 34-64 ms before, 8-33 ms after; 39-48 % of the main thread's samples before, 0 after. One parse there: 17-37 ms.
- No other repeating task reads a config or yml. `/help` parses help.yml per use and per key typed after it (about 4 ms there): left alone.
- Tests: qol/test_config_reads.py (counts the parses).

## 2026-12-28 ~13:35: release 3 live (main 02a4fd29)
- Owner's yes, 0 players on all five servers, backup world-20261228-093049. Jar, velocity-return, nginx (/plots/), gateway, bot, plot server (asleep,
  closed), then the client `release3-prod`. Monster limit 50 set by hand in the live paper-world-defaults.yml.
- `docker compose up -d` recreated all Paper servers at once: on the homelab they needed 86 to 140 s and showed "unhealthy" for a while. Nothing was wrong; next time
  start smp first, then the others. After that: 0 errors in every log, watchdog ok, 1.4 ms a tick with nobody on.
- Found after the deploy: `car-none-near` was twice in config.yml, so the car card says "within <n> blocks". Fixed on branch `card-text-fix`.
## 2026-12-28: release 3 put together (branch release3, not deployed)
- bases + server-fixes + reel + stacking (with friends and the plot server, off) + lucky-car-fix on one branch. New test file for where they
  meet: qol/test_bases_pairs.py. It found, all fixed: a stranger's lucky trap dug inside a base; splashes, clouds and piercing arrows took a stack
  apart; bait, boats, pushes, poison, called lightning and mace smashes reached a base's animals; empty cars there could be wrecked, opened, driven off.
- **A bug that was live** (branch lucky-car-fix): a lucky cage near a parked car took 30 of its 40 health, a pit wrecked it. The trap's question to the
  other features is an explosion event, and cars took it for a blast. It has its own type now (LuckyBlocks.MayChange); test_lucky_cars.py.
- With map-save (the map is saved every 5 s), no-dialog-warning (no warning triangle on our cards and menus, no beginner pop-ups) and
  horizon-fix (no black band at the horizon).
- Tried and taken out: building the first how-it-works card at boot. The first base after a start still cost the slow PC one tick of 0.12 s.
- QolNumbersTest: no two features may claim the same smp:qol number or bit. client/test/base_bench.py: what bases cost on a slow PC.
## 2026-12-27: bases protect, raids, Signal Jammer (branch bases, not deployed)
- docs/BASE-PROTECTION.md: BaseGuard (who may do what), BaseRaids (breach charge, digging, squeezing past, both sides' bars, where the dead come
  back), BaseWalls (the list of dug blocks and putting them back), BaseJammer, BaseSpots (land nobody may claim, safe ground), three cards.
  Two new items (icons in client/icons: a client build is needed). Tests: SiegeTest, qol/test_bases_guard.py, qol/test_bases_raid.py.
- The owner of a shop or mailbox that was sent back is told for sure, also when the server dies right then (said first, then written down).
- Gate: Java on pc2 1416 (0 failed, 2 skipped), browser: all six bases files, shops, mailboxes, friends, graves, warps, Signal Drops, new
  player, configs, launch. Found on the way: a refusal was silent while a tip was on the action bar; Signal Drops could land in a base.
## 2026-12-27: the lucky block reel (branch reel, not deployed)
- A CS2-style strip for the opener (server LuckyReelNet + core/LuckyReel, client SmpReel), results owed in lucky.yml until paid
  (core/LuckyDebts): leaving mid-opening no longer skips a trap, and loot waits for its opener. DECISIONS.md § Lucky block reel.
- Second round (review + owner): 0.5 s still + 6 s roll, the whole result rolled at once (core/LuckyPick: the card showed a pickaxe, the block
  paid a shovel), jackpot and epic cards, hazard tape on traps, soft lens edges, bigger on phones, the minimap makes room, loudness measured.
- Tests: LuckyReelTest, LuckyPickTest, LuckyDebtsTest, qol/test_reel.py (items counted through quit, switch, death, stop, kill -9), test_reel_client.py.
## 2026-12-27: animals that stand together (branch stacking, not deployed)
- Penned cows, pigs, sheep and chickens of one kind are one entity with a "×12" tag; everybody else in it is kept whole in the front's
  own data. Why, what counts as a pen, and every difference from vanilla: DECISIONS.md § Animals that stand together.
- Monster limit 50 per player instead of 70 (measured; DECISIONS.md § Fewer monsters per player).
- The world download lets them out in its copy (tools/unstack_herds.py). Bench: client/test/herd_bench.py.
- Tests: HerdCoreTest, qol/test_herds.py (every action, counted), test_herds_crash.py (kill -9, no plugin, download), test_herds_client.py.

## 2026-12-27: bases built (branch bases, not deployed)
- docs/FRIENDS-BASES-PLAN.md § 3-6: the base block (craft, place, grow, take down), its border, the menus, who may open shops and put up
  mailboxes inside, sending strangers' shops and mailboxes back, raids with the alarm line and the owner's DM, `/help base`.
  Why and the readings of the spec: DECISIONS.md § Bases.
- Shops: `evict` (a shop goes back to its owner whole, collected from "My shops").
- Tests: BaseBookTest, BaseRulesTest, BaseRaidTest, ShopTxnTest (evict), qol/test_bases.py, test_bases_client.py, test_bases_crash.py
  (kill -9 at each step), bot test for the DM.
- Gate on 7149a269: Java 1141 (0 failed, 2 skipped), fast suites green, browser 247 passed, 1 known red (test_test_plot_world
  no-nether when it runs after test_test_plot). The crash tests found one bug on the way: a place left during a crash kept its dead block.
- Gaps closed afterwards: qol/test_bases_hard.py (a shop sent back in the same tick as a trade, changes during a backup, AFK defenders,
  pistons, crystal, wither, dragon, the Nether and the End, a raid at its real 8 minutes), kill -9 inside a shop's send-back, raids by
  touch and controller. No new bug. `state together <ticks> a ;; b` (test hook) runs two hooks in one tick.
## 2026-12-28: the dark band at the horizon (branch `horizon-fix`, not live)
- Since the TV spike (7a2317ad) the canvas is transparent. Vanilla clears the world with the fog colour at alpha 0, so whatever only that
  clear paints let the page show through: the strip between the sky's edge and the end of the ground, most of the End's sky, blindness,
  the view down from above the clouds. The copy to the canvas writes alpha 1 now; in a frame with a TV everything outside its screen (before, the translucent HUD parts let the page through there).

## 2026-12-28 (morning): small server update LIVE
- Deployed main 2ac26e47 ~06:40 with the owner's yes, nobody online: backup, pull, `gradlew jar`, smp, race, fps, kitpvp and museum restarted.
  All healthy, plugin md5 37188e6e on all five, watchdog ok, site 200. No client push.
- In it: a wheel that clips the road's edge for a tick no longer hides a cut; a bug while a player's message is handled is logged with the
  player and the stack trace; GitHub names the failed Java tests.
- Tests on the branch: Java 1,234, 0 failed, 2 skipped; 24 browser tests passed; the corner cut was caught in all 4 finished runs of 5.
- GitHub's Java job is still expected red: it has no private car shapes, so four race tests fail there (since release 2).

## 2026-12-27 (evening): menu backgrounds, first click, map saves, race again LIVE
- Deployed main 8246129f ~18:40 with the owner's yes, nobody online: backup, pull, `gradlew jar`, smp, race, fps, kitpvp and museum
  restarted, client `hotfix-prod2` pushed (index md5 08a49ebb). All healthy, no errors in the logs, checksums match, watchdog ok.
- In it: three night scenes behind the menu (one at random), the click that takes the cursor does nothing else ("click to play"), no jump of the
  view at the lock, an F5 keeps the last map changes, "race again" with 3+ players, slow drivers, grid order, no car in the air or creeping back.
- Tests on the final build: 69 browser tests, 7 more on the production client with the real packs, 0 failed. Java 1,220, 0 failed, 2 skipped (before the map
  merge, which touches only client code). Racing e2e 24 of 24, mouse set 157 of 157 on the build before it.
- Not tried by anyone yet: the menu background in Safari (iPhone).
- Correction: commit 130420bf says the map's F5 rounds also passed "on slow frames". Not proven: the helper didn't always slow the frames down. 60 of 60
  at normal speed stands (old client 5 of 20). The slow rounds are being repeated.
- Rollback: `smp/polish/build/rollback-e89fbc70.jar` on the homelab, client `wave2-next-prod`.

## 2026-12-27 (late morning): typing bubble, GIFs, faster race cars, schematics LIVE
- Deployed main e89fbc70 ~11:20 with the owner's yes, nobody online: backup, pull, `gradlew jar`, smp, race, fps, kitpvp and
  museum restarted, client pushed, nginx synced, gateway rebuilt. Checksums match, watchdog ok.
- Tests: Java 1161, 0 failed, 2 skipped. Browser gate 1,177 passed, 19 failed or errored: 15 from one test web server that didn't answer
  (probably a port clash; ports are now reserved), 1 timeout in the same session, `test_cars_lean` (known, was red before), mace smash and
  gear lever sound once each (cause not found). All but the known one passed when rerun; mace + gear lever 3 of 3 more times.
- Harness: test stacks now stop their race server too (leftovers had filled the PC's swap).
- Not tried by anyone yet: the new race speed by hand, the typing bubble between two real players on the live server.

## 2026-12-27 (morning): friends and the menu fixes LIVE
- Deployed main 103909a5 ~09:50 with the owner's yes, nobody online: backup, pull, `gradlew jar`, `build-return`, velocity, smp,
  race, fps, kitpvp and museum restarted, client pushed. All healthy, no errors in the logs, checksums match, watchdog ok.
- Tests: Java 1118, 0 failed, 2 skipped. Browser gate 1,145 passed, 12 failed: 2 known (`test_race` corner cut, a wrong test, fixed
  on `race-speed`; `test_cars_lean` wall), 4 wrong tests fixed (`/shops` missing in two command lists, a vein read too early, the
  grid measured after the start), 6 passed 3 of 3 reruns, cause not found.
- Not tried by anyone yet: friends with two real players on the live server, and a real iPhone or controller.

## 2026-12-26: friends built (branch friends, not deployed)
- docs/FRIENDS-BASES-PLAN.md § 1-2: requests, the Friends page (desktop, phone, controller), `/friend`, heads on the minimap
  and world map, no friendly fire, join pings (side servers too: needs the rebuilt smp-return), shared elevators.
  DECISIONS.md § Friends. Tests: FriendBookTest, FriendPingsTest, qol/test_friends.py, qol/test_friends_client.py.
## 2026-12-27: the plot server (branch `plotworld`, not live, `PLOTS_LIVE=0`)
- The owner approved the plan; built: plots, guard, WorldEdit (FAWE as a library), the sleeping container, the gateway's waiting
  page, backups, watchdog, `./ops.sh plots-install|plots-restore|plots-measure`. Runbook: plots/README.md.

## 2026-12-27: plotworld plan, saving a build (branch `plotworld`, not live)
- docs/PLOTWORLD-PLAN.md for the owner: FastAsyncWorldEdit and our own plots, both checked on a throwaway Paper 26.3.
- Built, off everywhere: `/build corner1|corner2|save`, the .litematic writer, `/internal/schematics/save`. Tests:
  `core/schem` (Java), gateway `test_builds.py`, `client/test/test_builds_live.py` (real Paper, Velocity and gateway code).
## 2026-12-27: schematics moved into the game (schem-ui, not deployed)
- Options › SMP Settings › Schematics: add, pick, see in 3D, place, save as a real .litematic, delete. The website page and its Server
  Link are gone. Why and how: DECISIONS.md § Schematics in the game.
- Found on the way, both on phones: a finger's first drag step turned the skin preview by the whole way from the last tap; jump,
  attack, use, sneak and "move stacks" lay over every menu and took its taps (CSS order in smp-brand.css).
- Tests: measure frames with the client's own record (`window.__smpGf`) and `SMP_UNCAP=2`; a page requestAnimationFrame loop and
  the game's starve each other under `cap_frames`.

## 2026-12-26: the client UI fixes from the owner's playtest (wave2-ui, not deployed)
- Gold in the food bar only previews what eating would give back; inventory buttons on one grid with our own sprites; the skins screen
  shows the selected skin on a turning player; Video Settings names the fullscreen key; a Ctrl-sprint tip; "Install app..." in
  SMP Settings; Complementary no longer prints "Important Error". Why: DECISIONS.md § Playtest fixes in the client's UI.
- Found on the way: F11 already worked everywhere, Chromium already found the game installable, and Ctrl+W closes the installed
  app's window too, whatever the page prevents.

## 2026-12-27 (night): chest shops LIVE
- Deployed main 07220af5 ~04:00 with the owner's yes, nobody online: backup, pull, `gradlew jar`, the five Paper servers
  restarted, client pushed, gateway + bot rebuilt, backup container with its two hooks. All healthy, no errors in the logs,
  watchdog ok; one backup by hand: shops paused, copied, running again.
- Owner: shops before bases (only the test world is live); closing with a full inventory leaves the rest in the shop.
- Tests on the merge: Java 1098, 0 failed, 2 skipped. Browser: 3 reds, all test setup, fixed: a mailbox left standing took
  the car of the next test; the new shops hint (30 min of playtime) stood in line before two tests' hints. `test_lockdown`
  needs the test-pack build. Glint and cloud tests skip silently without `<stack>/fixtures` (copy them in first).

## 2026-12-27 (night): race leftovers and lucky blocks LIVE
- Deployed main fd00e536 ~02:03 with the owner's yes, nobody online: backup, pull, `gradlew jar`, bot rebuilt, smp, race,
  fps, kitpvp and museum restarted; all healthy, no errors in the logs, watchdog ok. No client change.
- Cars outside the world border move to a free spot inside, or go back to their owner by mail; a failed save can't make a
  second car (`CarBorder`, `CarReturn`).
- Lucky blocks: traps 45 %, common 31, uncommon 15, rare 5, epic 1, jackpot 3; new: car parts, gadgets, chunk loader.
- Tests: Java 1022, 0 failed, 1 skipped. Browser: car, border and lucky files green; `test_race` still has its known red
  (corner cut), the time-trial sidebar test now waits for the sidebar.
## 2026-12-27: typing bubble and smooth GIFs (bubble-gifs, not deployed)
- What you type in chat shows live above your head within 32 blocks, never commands; ON / READ / OFF in SMP Settings.
- GIFs on image maps are sent once and played by the browser. Before and after, a 2x2 GIF at 10 fps on the dev PC:
  6.0 -> 10.0 frame changes a second, longest standstill 506 -> 116-163 ms, tiles on different frames 79 % -> 0 % of the time.
  Memory, worst-case GIFs (2x2, 64 frames of noise): PC full with 6 of them 198 -> 222 MB heap, phone profile with 2 197 -> 205 MB,
  textures unchanged; freed again after deleting. Up to 2.5 MB each to send, once. What doesn't fit: 6 whole frames a second.
- Why and how: DECISIONS.md § Typing bubble, § Moving pictures play in the browser. Tests: qol/test_typing.py, qol/test_gifs.py.

## 2026-12-27: race cars 1.2 times faster (race-speed, not deployed)
- Every car on the racing server ×1.2 (fastest 130 km/h), with grip, brakes and steering to match; the smp's cars unchanged. New
  reference laps and medal times; old boards archived on the first start. Why and the numbers: DECISIONS.md § Race cars ×1.2.
- New tests: every race car against its smp twin, 2874 runs at the tracks' barriers at top speed (none gets through), honest race drivers through the
  netcode, the browser's bits on the race specs, the archiving. The corner-cut e2e, red since racing went live, drove a line
  that never left the road for long; it now cuts a corner that can be cut.
## 2026-12-26: the client UI fixes from the owner's playtest (wave2-ui, not deployed)
- Gold in the food bar only previews what eating would give back; inventory buttons on one grid with our own sprites; the skins screen
  shows the selected skin on a turning player; Video Settings names the fullscreen key; a Ctrl-sprint tip; "Install app..." in
  SMP Settings; Complementary no longer prints "Important Error". Why: DECISIONS.md § Playtest fixes in the client's UI.
- Found on the way: F11 already worked everywhere, Chromium already found the game installable, and Ctrl+W closes the installed
  app's window too, whatever the page prevents.
## 2026-12-26 (evening): touch and 4-car pile LIVE
- Deployed main 20cd9d93 ~22:07 with the owner's yes, nobody online: backup, pull, `gradlew jar`, client pushed, smp, race,
  fps, kitpvp and museum restarted; all healthy, watchdog ok.
- Touch: every finger tracked on its own, Safari's pinch kept off the controls, the stick zone clear of the notch, a
  "Touch test" readout. The bug never reproduced in Chromium; the owner's iPhone confirms: move + look YES 4.8 s, 6 pinch
  starts seen, no finger cancelled.
- 4-car pile: a pair's contact geometry once per pose; 4734 -> 1849 us a tick on the homelab, bits unchanged (10,000 random
  piles, browser = JVM).
- Tests: Java suite 29 -> 8-10 min here, also on the second PC; cars/ and qol/ no longer leak the car geometry into each other.
- Lucky block odds redone by the owner's wish (traps 24 -> 45 %, diamonds and better 21 -> 8 %): branch `lucky-odds`, not live.

## 2026-12-24 (night): local files moved into one work folder
- Owner asked to declutter `~`: the main checkout, its 25 smp-* worktrees (+ agent worktrees), 29 webcraft clones,
  webcraft-sites and two loose files (misc/) moved into one work folder (path: CLAUDE.local.md). `git worktree repair`,
  227 absolute symlinks (worktree venvs/node_modules) and the venv shebangs rewritten. Scripts and tests no longer
  assume `$HOME/webcraft-build`: `tools/workdir.sh` / `client/test/workdir.py` find the folder from git. Older entries
  below that say `~/webcraft-build`, `~/webcraft-sites` or `~/smp-*` mean the same folders, now in the work folder.

## 2026-12-24 (evening): owner-found race fixes LIVE, session paused
- Grid countdown creep: the automatic's idle creep bypassed the race-hold governor (client and server run the same
  CarSim); the governor now scales the creep. e2e: 0.000 blocks at ping 20 and 250.
- Post-finish griefing: a finished car is removed at the line, the driver waits in the lobby; results/vote unchanged.
- Driver arms: the self model was frustum/occlusion-culled by the vanilla stand-in position trailing the car; the
  first-person self body now skips culling. Own body as "arms only" after leaving a car: the mark is derived per frame.
- /connect/race 404 after the racing deploy: gateway/bot images had not been rebuilt (fixed with --build).

## 2026-12-24 (~15:15): racing LIVE
- Racing head ad58ee19 (racing G5 + S2: seated dialogs, __smpScreens probe, tab list "race", /help Rules page, bot race
  RCON only when live) merged to main. nginx: @race_closed fixed (nginx -t refused a URI in a named location's proxy_pass).
- Deploy: production client with racing pushed, race secrets created, nginx synced, race server built 16 track copies,
  RACE_LIVE=1, gateway/bot/velocity/smp/museum/kitpvp/fps/race recreated, smp-return rebuilt. Watchdog 40/40.

## 2026-12-24 (afternoon): cars + memory-crash recovery LIVE
- Cars head 72e56695 (main + cars 5f11e106 with P3 netcode + D4 integration: car HUD on SmpHudKit, cars on the test plot,
  nameplate fix, workshop recipes on place, build-polish mounts the repo root). Gate 802/0/0; live stale push 4/4.
- oom-recover a7dada65: crash-after-heavy-change recovery + phone warning; home-screen tip waits for no card, never over a menu.
- Combined next3 70cf4878: fast suite green after the H-key test update; e2e on a test-packs build with cars 53/0 (2 skip).
- Slow-suite notes from D4: test_cars_lean red (owner judge list); test_test_plot_world no-nether order-dependent after
  test_test_plot lucky (main's own tests).

## 2026-12-22: cars, the survival layer (worker C, not deployed)
- smp-polish `SurvivalCars` on top of `CarNet`: the Car Workshop block (polished tuff + our own art, `client/icons/make_cars.py`),
  its menu (parts, cars with what's missing, tyres, repair, paint), car items checked against a registry with generations
  (`cars.yml`, the only save path; cars are never saved with their chunk), owner-only pickup, 3 out per owner, fuel,
  tyre wear and roadside swaps, crash/ram/bullet/explosion damage, wrecks, repair kits, paint by dye, a shared 9-slot
  trunk, the chunk-ahead governor, portals, the void (back to the owner by mail), owner notes + map markers (`S_OWN`),
  hand pushing, the car radio (listen only), headlights through DynamicLights, `/help cars`, every § Discovery hint.
- Tests: gradle Car* unit tests; real-server e2e `client/test/qol/test_cars.py` driving through `CarBot` (the net module's
  driver side, test hooks only). Go-live checklist: docs/CARS-PLAN.md § Cars go-live checklist (`cars.enabled` stays false).
- Later the same day: merged the netcode branch and `cars` (A's core 8a32789, pushing, protocol 2); specs now come only
  from `CarGeometry.forCar` (CarFit keeps seats/paints/ground; the quad roll-inertia stopgap is gone, its sleep test
  stays); odometer in `S_ADD`; the saloons' trunk place (owner decision 8, `S_STATUS` lid bit); a held right-click no
  longer opens the trunk of the car it just parked nor re-parks the car it just picked up; e2e 18 of 19 green (the
  kill -9 test lost a player once under load: smp-return disconnects on Velocity's internal-error kick). Main-thread
  cost, 12 cars with 3 driven on the loaded dev box: CarNet ~1.0-1.4 ms/tick + survival rules ~0.03-0.06 ms/tick.
- Then: merged `cars` cc2fd43; a car belongs to whoever places it (tradeable items); `car-client-mismatch` for the
  C_HELLO version refusal; e2e for guns in a car (passengers only), a gentle push in both modes (no damage, no fuel
  burnt, odometer once), a given-away car, side-server refusal (skips without those servers). e2e 23 passed, 2 skipped;
  the kill -9 test passed 3 of 3 with the fixed smp-return; gradle check 425 tests, 0 failed.
## 2026-12-24: next2 LIVE (qol4 + voice-hud + shader-switch-fix + view-distance + testguard-relog)
- Deployed ~05:55 with the owner's yes, nobody online: backup, pull, build-polish, gateway rebuilt, smp/kitpvp/fps/museum
  restarted (TAB copies re-synced: tagsuffix "", no voice refresh), production client pushed, `./ops.sh phase test` (spawn_mobs
  true, spawn_monsters false), view cap 12, watchdog 37/37.
- Merged in order: qol4 stage 1 (8d27e2b7), voice-hud (ce61de7d), shader-switch-fix (13294f7f), view-distance (d2a91625),
  qol4 stage 2 (qol4-b 410ea291, built on the HUD kit + name marks), testguard-relog (2433cb6c). Glue: SmpLock.forced runs
  SmpOptions.video (framerate Unlimited, Improved Transparency off) instead of the framerate<60 rule, and SmpOptions'
  pins run inside Options.webQuietly (a pin never turns the preset into Custom).
- Tests adjusted at merge: the preset clicks find the Preset slider through __smpHud.widgets (the Video list is repacked);
  the clouds test seeds a Custom-preset player (a named preset re-applies its values at boot); the safety-net tests skip
  on the test pack when its own render guard catches the fault (no frame fails); the key test checks F3+X stays unbound.
- Green: tools/test-all.sh (gateway 188, bot 55, tools 111, teaser 9 + 4 skipped, heartbeat 5, polish 321, return 19);
  browser suites with a GPU on a test-packs build 290 passed / 6 skipped (26 files), and settings_safety + shader_glint
  on a real-packs build 10 passed.

## 2026-12-23: voice badge drawn in the game's HUD, pixel-art icons; no exclusive-fullscreen slider (branch voice-hud, not live)
- Owner: the bottom-left voice icon "doesn't draw in the in-game HUD, it's like an overlay on top of the game", and should
  look Minecraft-themed (a popular voice mod's pixel mic as the style reference; our own icons, drawn from grids).
- SmpVoiceHud (overlay) draws your own badge (16x16 GUI px: talking mic with the voice level lit in the capsule, muted =
  red strike, deafened = struck headset, no mic = grey strike) and the hand radio's label in the HUD through a new Hud
  hook `webHudLate`; it scales with the GUI scale, hides with F1, sits under screens, hides while the chat is open, and
  keeps clear of the hotbar/offhand slot (the label wraps to two lines at " | " when the strip is narrow). The first-time
  "hold V to talk" hint and the mic-blocked notice became a tutorial-style toast with the same mic. smp-voice.js no
  longer adds a canvas or the desktop radio pill: what to show comes back from every frame's pose() call. Phones unchanged
  (talk button shows the state, radio pill at the top).
- Video Settings: the "Exclusive Fullscreen Mode" slider is gone (a browser can't set the monitor's mode; it showed
  1920x1080@60 on a 240 Hz screen). Fullscreen ON/OFF stays.
- The owner's ticked settings are hidden and pinned (DECISIONS "Hidden settings"; overlay SmpOptions + WebOptionsList
  edits; rows still pair up).
- HUD kit (overlay SmpHudKit: pixel grids, brand panel, text, layout slots; docs/BRANDING.md "HUD"): every overlay of our
  features in the game's HUD. The finale's static is drawn by the game now (SmpSignal; smp-signal.js is a state shim),
  the look-at panel uses the kit frame, the gun ammo panel sits in the AMMO slot (above the car HUD for a seated passenger).
- Other players' voice mic is drawn beside their name tag in the game's name-tag pass (SmpVoiceTags), no longer a glyph in
  the name (it showed in chat); follows every vanilla tag rule. Gateway: late-comers learn a speaker's state
  (state_sync). DECISIONS "Voice mic beside the name tag".
## 2026-12-23: settings can't freeze the game (branch shader-switch-fix)
Owner: switching shader packs in game froze the picture (clicks + sounds alive), Fabulous! alone froze it, reloading
showed "Custom", "the player should not be able to crash the game just by changing their settings".
- Root cause (upstream webcraft 7852f0e, client/UPSTREAM.md § Settings safety): with Improved Transparency (Fabulous!,
  F3+X) and translucent terrain in view, ChunkSectionsToRender.DrawSeparate uploaded its section infos lazily from inside
  the open OIT render pass; the encoder threw, the exception skipped popDebugGroup, and FrontendRenderPass.close() threw
  before releasing the encoder, so every later frame failed ("frame attempt N failed"), for good, and after a reload too
  (saved). Shader packs hide OIT, so switching a pack off under Fabulous! hit it; a pack without multidraw-ready
  world programs (the test pack) took the same per-section path. Fixed: section infos (and a pack's shadow sections)
  uploaded before the pass; close() releases the encoder before it reports.
- Safety net `SmpRecover` (WebMain's frame loop): 3 failed frames in a row roll back the video options + shader pack to
  the last state that drew 90 frames, then pack off, then Low; persisted; one calm chat line; first cause logged.
- Browser presets `SmpPresets` (owner pick): Low / Medium / High (4 / 6 / 12 chunks; High follows the smp's per-player
  normal cap from the view-distance branch), never Improved Transparency; new players start on Low; forced values
  (V-Sync, chunk priority) applied under the preset guard, so the label stays (Fast became Custom on every reload).
- e2e `qol/test_settings_safety.py`: every option at its extremes after a reload, every preset switch live + GUI scale +
  F3+X, every shader pack x preset, presets survive a reload, first run = Low, the safety net live and at boot.
## 2026-12-23: dynamic view distance per player (branch view-distance, not deployed)
- Owner: a slider to 32 when the server gives 10 is misleading, 10 is too low; make it dynamic, show "32 (Actual: 18)".
- smp-polish `ViewDistance` (+ pure `core/ViewCap`, unit tests): a server-wide cap between floor 8 / normal 12 /
  ceiling 16 from the tick time (down fast, up slow, 5 min hold), above normal only with ≤ 8 online and little new
  terrain; per player min(asked, cap), the floor for whoever generates fresh terrain fast. Paper's per-player view
  distance: the client is told through the vanilla radius packet, no plugin channel. LagWatch keeps only the owner alert.
- Client: the Render Distance slider shows "Render Dist.: 16 (actual: 12)" in a world when the server sends less
  (overlay SmpViewLabel + one Options hook in apply_smp.py); the client re-sends its setting when it changes in-world.
- Measured (client/test/view_bench.py, protocol bots, 4 pinned CPUs): fast fliers into fresh terrain see LESS at larger
  radii (0 chunks ahead from 12 up), known terrain is fine to 14; numbers + homelab estimate in the plan.
- Ops: `/smppolish view`, the watchdog's `show` prints it, /stats says the recent render distance.

## 2026-12-23: deployed the same tab menu on every server (main cf58689)
- ~16:00 (GMT+4), nobody online, backup first: build-return + build-polish, old data/smp/plugins/TAB/{config,groups}.yml
  removed (the shared mount now feeds every server), kitpvp/fps/museum recreated (TAB + PlaceholderAPI downloaded),
  smp + velocity restarted. TAB enabled on all four, watchdog 37/37.
- Before the deploy: the full browser run timed out at 75 % with mailbox fails; root cause was the test run, not the branch:
  without SMP_GPU the client ran on SwiftShader, the weak-GPU pixel cap gave GUI scale 2, and test_mailbox's dialog
  clicks only fit scale 3 (main failed the same way). Fixed in the tests (5ea96973: dialog_xy measured from the top,
  controller cursor woken by a nudge). The unreached last quarter then passed on the GPU: 200 passed, 11 skipped.
  Lesson: run the slow suite with SMP_GPU=1, and rerun dependent tests with their whole file.

## 2026-12-23: the same tab menu on every server (branch tab-everywhere)
Owner: the test plot's tab menu (ping etc.) on every server; own stats per server; a network line with counts per server.
- TAB 6.2.1 + PlaceholderAPI 2.12.3 now on kitpvp, fps and museum too (same pinned Modrinth versions), all four with ONE
  config: `smp/plugins/TAB/` mounted on each (`./smp/plugins/TAB:/plugins/TAB:ro`). Shared: header (wordmark + brand
  line), ping column, input badge, voice mic tag, AFK mark. Per server through smp-polish placeholders (`TabLines`,
  `core/TabText`): footer `%smppolish_tab_info%` (smp: DAY n / 14; kitpvp: ⚔ kitpvp · kills · K/D · best streak; deathmatch:
  m:ss left · you n · leader / you lead / nobody yet, between rounds "round over, next in"; Season 0: last year's world ·
  n visitors so far, a new count in `season0/visitors.txt`), after names `%smppolish_tab_suffix%` (smp ☠ ⏱, arenas ⚔ ☠),
  under name tags `%smppolish_below%` (smp deaths, arenas kills, off on Season 0 by `%smppolish_server%=museum`).
- Network line `%smppolish_network%` on every server ("5 online: 3 smp · 1 kitpvp · 1 deathmatch", own server in glow,
  waiting room = "reconnecting"): smp-return (Velocity) pushes the counts per server over plugin messaging (channel
  `smp:network`, `NetworkCounts`) after every join/hop/leave (300 ms settle) and every 5 s; it swallows the channel from
  clients (no forged counts). smp-polish decodes + renders (`core/NetworkLine`, config `tab.network`); no counts for 20 s =
  "N online" (this server).
- TAB refresh: default 1000 ms (was 500), ours 1000 ms (voice 100 ms, day 10 s, server 60 s); TabLines works the numbers
  out on the main thread twice a second and TAB's threads read a cache. belowname title "" (1.20.3+ clients drew the
  title after the fancy value).
- Test-only `TabTap` (`smppolish test tab <id> <player>`): a Netty handler records the tab-list packets each client is sent
  (header/footer, names, scores, teams). The QoL stack runs TAB/PAPI + the shared config on every side server.
- Tests: `qol/test_tab_everywhere.py` (each server's header/footer/names/below-name, network counts across servers and
  following a hop, screenshots `client/test/<stack>/shots/tab-*.png`); `qol/test_hidden_commands.py` now types the hidden
  list (TAB/PAPI commands added) on all four servers and pins kitpvp's and Season 0's trees; `test_kitpvp` badge + mic tests
  read TAB's output. JUnit: NetworkLineTest, TabTextTest, NetworkCountsTest. /help servers: "hold Tab on any server: how many are on each one" (its "way back" line shortened to fit closed chat).

## 2026-12-23: wind charge push on others live (main 4330c6e, owner yes, nobody online)
- Backup first; smp-polish rebuilt; smp, kitpvp, fps, museum restarted; watchdog 37 ok. `wind-charge.push-others: 1.6`.

## 2026-12-23: deployed main e124130 (owner yes, nobody online)
- Backup world-20261223-014623 first; client pushed (production build of `next`); smp-polish rebuilt; `./ops.sh phase test`
  (test plot: hard, TNT on, day and night); smp, kitpvp, fps, museum restarted; watchdog 37 ok / 0 not ok.
- Live with it: Server Links same tab + Windows key + Ctrl sprint, test plot = everything testable (+ /gamemode self),
  armored elytra creative fix + how-to hint, display cap 64, /help devices fullscreen tip, wind charge self-launch,
  KitPvP mace Wind Burst I + Density III, owner-only mailbox drop, menu reopen e2e.
- Next: wind charges push other players harder (owner 12-23, branch wind-push), then its own restart.

## 2026-12-23: wind charges throw other players harder (branch wind-push, not deployed)
Owner: a player hit by someone else's wind charge should fly about as hard as a self-launch.
- smp-polish `Combat`: a player's wind charge bursting near ANOTHER player multiplies the burst's push by
  `wind-charge.push-others` (config.yml, 1.6; its own section, not legacy-combat, so it holds with 1.8 off and on every
  server running smp-polish). Same direction and fall-off with distance (the vanilla vector, scaled). Paper names the
  thrower as the knockback's source (the burst's damage source), not the charge, so the burst is recognised by the
  charge's own ExplosionPrimeEvent just before it (same tick, same thrower, victim within reach). The thrower's own
  launch, Wind Burst (no by-entity knockback), breezes, dispensers, TNT/creepers and frags stay vanilla. Fall damage is
  vanilla's rule untouched (ServerPlayer.onExplosionHit: after a WIND_CHARGE impulse only the fall below the hit counts).
- Measured (qol/test_wind_charge.py, real throws): direct hit burst 0.64 → 0.99 (hit push 0.40 + 0.44 unchanged),
  3.95 → 7.4 up, 2.6 → 6.1 back; at the feet 0.67 → 1.11, 1.4 → 4.1 up, 2.2 → 4.2 back; self-launch 1.09 / 6.07 up
  both ways; TNT push identical (0.472, 0.736). The test fails on main (0.61 vs 0.97 wanted, 0.67 vs 1.08).
  New: TNT unchanged, no fall damage landing after a harder throw (no resistance). KitPvP mace test: the rival's burst
  must be 0.9-1.3.
## 2026-12-22: Server Links back to the smp, Windows key in fullscreen, sprint on Ctrl (branch fix-server-links)
- **Server Links (owner, live test):** "back to the smp" from the deathmatch opened a NEW tab every click (which then
  kicked the old one) and a PC got the phone's "open" button too. Cause, smp-guard.js `__smpOpen`: only touch screens
  switched game pages in place, and the root `/` (the side servers' link) wasn't counted as a game page anyway; on a PC
  window.open's null result was read as "blocked", but the auth vault forces noopener on every popup and a noopener
  window.open always returns null, so the button appeared on top of every new tab. Now our own game pages (`/`,
  `/game/`, `/kitpvp/`, `/fps/`, `/season0/`, same origin) switch this tab on every device (SmpHop disconnects first);
  other links: a plain new tab on a PC, the button only on touch. e2e `qol/test_server_links.py` runs the page on the
  real origin (local TLS proxy on :8443 + Chromium host mapping) and clicks the real link: on the deployed build
  (final5) it fails exactly like the owner saw (second tab, "open" box, old tab kicked: "the smp opened in another
  tab"), on this branch it passes (same tab, history replaced, back on the smp, GitHub link = new tab, no box).
- **Fullscreen keyboard lock (owner):** upstream's `navigator.keyboard.lock()` took every key, the Windows key too.
  apply_smp.py now locks a list of every key except MetaLeft/MetaRight (and Print Screen): browser shortcuts still go
  to the game, Escape stays in (hold to leave fullscreen).
- **Sprint key (owner):** Ctrl everywhere like vanilla; X clashed with vanilla's Load Hotbar Activator / Improved
  Transparency. Players our code moved to R or X go back to Ctrl once; their own picks stay. The per-frame fullscreen
  switch is gone. DECISIONS.md updated. Client build ~/webcraft-sites/links2 (test packs): 24 targeted e2e passed
  (test_client_qol, test_touch_page, leave-page prompt in a world, test_polish server links, test_server_links, gun
  sprint), tools/test-all.sh green.
## 2026-12-22: the test plot = everything testable (branch testplot-everything, not deployed)
Owner: "the 'test plot' is a TEST plot, that is its purpose, anything you ask me to test should be testable there" and
"add an accessible command to the test plot to switch gamemode". Lucky blocks, mailboxes, vault, trade, warps, /image,
radios, graves, vein mining, crops, sit, elevators, chunk loaders and the rest said "only in the season worlds" there.
- smp-polish `Settings.play()` (season worlds or the test plot) for every player feature; season-only systems keep
  `qol()` (scheduled drops, finale, welcome, SeasonGuard, LagWatch, museum).
- Lucky traps on the plot: `TestGuard.trusted(type, spawn)` lets exactly the trap's own zombies/creeper/TNT/sheep
  through; the sheep leave there too. Console/player spawns stay blocked (e2e).
- `/gamemode` (vanilla) for non-ops on the plot only, own mode only (`TestPlotModes`, permission attachment;
  core/GamemodeSelf + unit test); /help `Testplot` page (only listed/opened there) + one-time hint.
- `./ops.sh phase test`: hard + TNT on + day/night (frags did 0 damage in peaceful, trap mobs need > peaceful, nights
  for thermal sights/sleep). An op's `/smppolish drop now` on the plot lands a test pod near them, never on Discord.
- Launch wipe already covered mailboxes/vaults/warps/lucky... (TEST_DATA); explicit test added.
- Tests: qol/test_test_plot.py (new), test_configs (phase test hard/TNT/nights), test_launch (wipe list).
- Live test plot without re-running the phase: `SMP_DIFFICULTY=hard` in .env (or `./ops.sh phase test`, which recreates
  the smp) and the rcon lines `difficulty hard`, `gamerule tnt_explodes true`, `gamerule advance_time true`.
## 2026-12-22: menus opened again while open: no live dupe (branch fix-menu-reopen)
A cars audit found that the car trunk (cars branch, not live) loses its holder when it is opened again while it is open.
That happens because Paper closes the view before it reopens it. Every live menu was checked for the same thing:
Vault, Mailboxes (owner view + parcel), Graves, Trade, AttachMenu, Gunsmith, Radios, Deathmatch loadout, KitPvp. No live
dupe. The three with bookkeeping (vault, mailbox owner view, graves) decide "last viewer left" one tick later with
`getViewers().isEmpty()`, so the reopened view keeps writing back. Trade settles on any close and is never reopened. The
parcel builds a new holder every time. The rest are button menus that cancel every click. LuckyBlocks and GunBench have
no custom inventory. New test hook `smppolish test reopen <player>` (exactly what Paper does on the re-click) and the e2e
`client/test/qol/test_menu_reopen.py`: take out and put in after 3 reopens, ledger conserved, stored copy right, holder
let go once closed. It passes. Mutants that drop the holder in the close event fail it: the vault loses what is put in, and the mailbox never shows mail that arrives in the reopened view. The grave test can't fail on a mutant, because an orphaned grave or mail screen still can't dupe a take: `getContents()` copies are CraftItemStack mirrors and a take shrinks the original stack. Rule in
DECISIONS.md § Custom menus survive being opened again while open. Runs on final5: test_menu_reopen 3/3 (twice). Vault + mailbox + mailbox_hard + graves + trade + trade_stop: 53 passed, 1 failed, `test_mailbox::test_placed_it_wears_its_look_a_label_and_hints_once`, which fails the same way on its own (the broken mailbox's drop never reaches the owner's inventory; this branch changes no game code, so it isn't from this branch; still open). gradle test green.
## 2026-12-22: mace kit Wind Burst I + Density III; wind charge launches work again (branch kitpvp-mace-wind)
- **Owner: "wind charges barely push players, why".** Measured with real throws (`qol/test_wind_charge.py`, legacy-combat
  off vs on): the thrower's own launch was **6.1 blocks up in vanilla and 0 under 1.8**. Paper names the thrower as the
  attacker of a wind charge's burst, so Combat's bow-boost rule ("your own projectile hitting you: no push") cancelled
  the burst's push on the thrower. Blasts are now left to vanilla entirely (Combat.onKnockback returns on EXPLOSION).
  Pushes on OTHER players were never changed by our layer: same server vectors with 1.8 on and off (direct hit: hurt
  push 0.40 back + 0.44 up, burst ~0.36 back + ~0.50 up → ~4 blocks back, ~4 up; landing at the feet: ~0.41 + ~0.57 →
  ~2.3 back, ~1.6 up), the spread between throws is the throw's own inaccuracy. Vanilla gives others a weaker push than
  the self-launch (1.09 straight up) because the burst is further from their feet; left vanilla, owner can ask for more.
- **Mace kit (owner):** `"mace wind_burst:1 density:3"`, about line "mace: wind burst + density III, 8 wind charges";
  kit menu icons no longer show "When in Main Hand" lines (a plain mace icon read "36.6 Attack Speed" under 1.8).
  Wind Burst's bounce was never touched (Paper raises it without an attacker): smash from 7 blocks bounced 8.3 up, the
  rival took 33 (a plain mace tops out at 26 from there). e2e `qol/test_kitpvp_mace.py`; ConfigTest pins the enchants.
- Deploy (not done): `./ops.sh build-polish`, restart kitpvp + smp (+ museum, fps: same jar).

## 2026-12-22: the integrate branch is LIVE
Owner said yes to the README pictures and to merge + deploy. main fast-forwarded to integrate (708bc43), README numbers
refreshed, the committed `client/test/.venv` symlink untracked (230b758; it had turned the real venv into a self-link).
Deploy with nobody online on any server: backup, production client (webcraft 7852f0e, gun pack 38 guns), smp-polish built
on the homelab (smp, fps, kitpvp, museum), smp-return built, gateway + bot rebuilt, proxy + 4 servers restarted; all healthy,
watchdog 37/37 ok, `/gun dump` on smp + fps only. The frag test's order fault was test-only (e587bfa: a Resistance V effect
leaked from the near-miss test).

## 2026-12-22: owner answers after the hard-test phase + the last launch fixes (integrate)
- **Kept (owner):** hints too wide for the action bar go to chat (2140c36); the radio takes over at 24 blocks, 28 back
  (567ac26). Both marked owner-confirmed in DECISIONS.md.
- **Lucky pit + lava ring delete again (owner: "delete like before").** The hard-test pass had them drop built blocks
  as items (sl #4); reverted, harsh traps anywhere is the design. `test_lucky_hard.py`
  `test_the_pit_deletes_what_is_built_into_the_floor` (fails on the dropping code). The shutdown payout and the
  re-register after a crash stay.
- **Deathmatch welcome:** the 5-line welcome on the first join ever, one short line after (`fps-welcome-short`,
  `Hints.firstTime`); the fps server has a help.yml now (`/help deathmatch`, `/help guns`). e2e: a rejoin in
  `test_new_player.py`; `test_configs.py` checks the page the short line names exists.
- **Idle players stay out of the deathmatch (AFK free kills)** and **the phone's voice question no longer eats the
  deploy time**: one server rule, the deploy clock only runs for someone who touched the game in this wait (or 30 s
  before it). `DeathmatchRulesTest`, `test_fps.py` (an idle joiner stays out after the time is up, a key starts the
  clock), `test_new_player.py` (phone: no clock under the voice question, the loadout after the answer). No client change.
- **Server Links back to the smp** on the deathmatch, the arena and Season 0 (`side-server-links`, ConfigTest + e2e).
- Proof: each new e2e assertion failed on a mutant (clock always runs / no side-server link / the dropping pit / welcome
  always full). Browser runs on final5: test_lucky + test_lucky_hard + test_new_player 80 passed; test_fps* + crosschat
  + hidden_commands 24 passed, 1 failed: `test_fps_hard::test_a_frag_still_kills_after_its_thrower_died` fails whenever
  it runs right after test_fps.py, **on the old code too** (e8757b8, same order: same failure); alone it passes. **Fixed: test leftover, no product bug.**
- **The order-dependent frag test:** `test_fps.py`'s near-miss test gives S Resistance V (immune) for 30 s; the frag
  test runs ~15 s later, so the frag "hit" S and did nothing (`data get entity` at the blast: resistance, amplifier 4,
  234 ticks left; health 20). No real player gets effects in the deathmatch. The near-miss test now clears it in a
  `finally`, and test_fps_hard's `on_the_map` clears both players' effects (holds in any order). test_fps + test_fps_hard
  on final5: 14 passed twice; test-all green.

## 2026-12-22: hard-test pass "sh" (harness, first visit, phone memory, engine switch, crash → waiting room)
- **Crash → waiting room (smp-return).** `kill -9` of the smp (a crash, the OOM killer) disconnected everyone: Velocity
  makes up the kick reason itself ("An internal server connection error occurred.") and smp-return took it for a real
  kick. A frozen smp (SIGSTOP, a long GC pause) disconnected everyone too: Velocity's 30 s read timeout fires no event a
  plugin could catch. Now a vanished backend keeps the waiting-room redirect (`ReturnState.keepsLimboRedirect`), and
  smp-return pings the smp while players are on it: three unanswered pings in a row (~10 s) move them to the waiting
  room before the read timeout (`ReturnState.Outage`, `SmpReturn.rescue`). e2e: `test_server_flows.py` (crash, a 40 s
  freeze, a kick still waits for Reconnect).
- **First visit, broken downloads** (`test_first_visit_hard.py`, a slow local pack server): 404, corrupt, half a pack, a
  request that never answers, a stall halfway, offline, a reload, two tabs, refused storage: the player always gets in
  (at once, or after 15 s of silence). Fixed: the pack download had a fixed 2 min limit, so below ~2.4 Mbit/s the 35 MB
  pack never arrived on any visit (now: 2 min for an answer, then 30 s without a byte); a failed or corrupt download is
  tried again in the same session (twice, 20 s apart) instead of leaving the player without gun models until a reload;
  a returning player whose pack changed reads "updating the guns… · one time", not "first visit only".
- **Engine switch:** the built site shipped upstream's new `mc-classes.zip.gz` (13.6 MB of Minecraft's own classes for
  the mod translator we delete); post_stage removes it and `test_lockdown` now fails on any top-level file it doesn't
  know. `test_configs`: apply_smp patches each class family once.
- **Tests:** the "order-dependent" failures of the 12-21 smoke run were neither order nor bugs: the kernel's OOM killer
  took a browser tab (`journalctl -k`), the player silently left and four test_fps tests failed with "no such player";
  the harness now names a dead tab in every later failure (`conftest.CRASHES`). The two browser-settings-card tests
  need software rendering and failed under SMP_GPU=1: they bring their own SwiftShader browser. Gun error filter:
  `qol_fixtures.gun_errors`. Why the kernel killed tabs with gigabytes "available": the swap was full, held by test
  stacks whose pytest had been killed 17 hours earlier; every server the harness starts now dies with its test run
  (`stack.die_with_parent`). The splash test still assumed the gun pack arrives after boot (it cut the whole boot away).
- **Phone memory, measured** (`qol/test_sound_cache.py`, `test_file_sizes.py`, `qol/test_zz_memory.py`): 260 of the
  longest gun sounds decode to 171 MB while 48-49 MB stay alive, and a sound pushed out plays again; packs of exactly
  one storage piece, one byte less and one more survive store → next visit → piecewise check.
## 2026-12-22: hard-test phase, what the server trusts a client for
- Read every new feature (guns, bench, attachments, lucky block, mailbox, radio/voice relay, cross chat, commands,
  gateway routes) for fields a modified client controls. Fixed, each with a test that fails on the old code:
  `/trade` lost both offers on a server stop; a claimed eye past a one-block wall shot through it; two sniper shots in
  one tick; a reload cut with an empty hand threw; `/plugins` and `/version` ran on the servers without a permission
  plugin; a side server's chat event carried newlines / NUL / half emoji into the RCON command and into Discord; a
  deeply nested voice control message ended the socket with a traceback (Python 3.12). Deathmatch: waiting from the
  join itself (no repro possible).
- New tests: `qol/test_guns_forged.py` (the plugin's own smp:gun handler fed raw bytes through a test hook),
  `qol/test_hidden_commands.py`, `qol/test_bench_inputs.py` (phone + controller), `qol/test_trade_stop.py`,
  `bot/tests/test_rcon_injection.py` (fuzz against Brigadier quoting + RCON framing), one in `qol/test_crosschat.py`.
- What stays trusted and why: DECISIONS.md "What the server trusts a client for".

## 2026-12-21: the first visit waits for the gun pack (owner decision)
- `SmpPacks.beforeBoot` (WebMain hook in apply_smp.py): on a first visit (or a new gun pack version) the boot screen
  stays up with "downloading the guns… 12 / 34 MB · first visit only" until the pack is stored, so the first resource
  load has the guns and the second full load (the old ~1 GB moment) is gone. A failed download starts the game at once;
  a slow one after 60 s or 15 s without bytes (the pack then loads in the world, as before). Later visits: no wait.
- Measured (`qol/test_zz_memory.py`, SMP_MEMORY=1 SMP_MEMORY_PROFILE=1, iPhone-sized page, GPU, local server, join
  sampled every 0.4 s with the new SMP_MEMORY_JOIN_MS): join peak renderer 933 → 780 MB, JS heap 403 → 280 MB; in
  the world 12.7 → 8.8 s (2 s sampling runs: 930/892 → 701/647 MB renderer). On a slow connection the first entry now
  waits for the 34 MB download on the boot screen instead of the guns appearing later in the world.
- Tests: `test_first_visit.py` (one load, the message, the pack selected, no wait or download on the second visit; a
  blocked download never keeps anyone out), test_client_qol.py + the pack test in test_lockdown.py: 13/13.

## 2026-12-21: launch rehearsal (swarm worker)
- `client/test/test_launch_rehearsal.py` (5 tests, ~30 s, in tools/test-all.sh): the real ops.sh + launch.py run the
  whole launch day against a scratch homelab (fake docker/crontab, real bot handler, real gateway CLI + gate page).
  No bug found in launch.py or ops.sh; LAUNCH-PLAN.md has the readiness walk (automated vs the owner's).
- `test_configs.py`: the anti-xray config check (PLAN.md § Verification 6, config half).
- versions.py: Paper 26.3 newest; Velocity 53→59 (26.4 support, netty 4.2.22), itzg images, LuckPerms, Chunky, TAB,
  webcraft newer; Minecraft 26.4 exists. Nothing bumped.
## 2026-12-21: the XL50's "white specks" are its design
- The light pieces under the XL50 (seen on the M700 in every build) are the scope's two mount clamps: their faces use
  near-white texels (239 on top) in TaCZ's own texture, and TaCZ's own item icon shows them white too. The render
  reproduces the texel exactly (239 on screen at full light), so nothing to fix; no texture or lighting change.
## 2026-12-21
**Deathmatch: pick before spawning (NOT live; owner's choice against spawn-trapping).** Dying, joining or a round's end
now leaves you waiting off the map: hidden from everyone, unhittable, frozen at your death spot facing the killer, the
loadout menu open on the page you had (attachments included). You go in with the green Deploy button or after
`fps.deploy-seconds` (10, countdown on the button and in the action bar); the spawn is chosen then, then 2 s
protection. Any key brings a closed menu back. Round result: Deploy grey, everyone deploys at the next start. Join: the
menu and timer wait for the client to have the world on screen. Not spectator mode (it ignores menu clicks). Tests:
DeathmatchRules (gradle) + `qol/test_fps.py` (join, waiting unseen/unshootable, Deploy, auto-deploy, round end,
accidental close, pick while waiting). Deploy sits in the middle of the bottom row: Minecraft's first-visit
"Move with WASD" toast covered the right edge in the pictures. Follow-up: DEPLOY is a row of six green slots ("▶ DEPLOY · 7 s", seconds as the count), the title says "Pick a gun,
then click DEPLOY", the action bar repeats it while the menu is open (checked at phone size); a waiting player's
proximity voice is off both ways (left out of the voice position feed) until they deploy. Branch
`worktree-agent-af902d63d0a2947b3`.
## 2026-12-21
**Phone memory check with the 33 MB gun pack (done; NOT live, on a branch).** `qol/test_zz_memory.py` (SMP_MEMORY=1)
joins in an iPhone-sized Chromium (844x390 at 3x, touch, 4 cores) with the real packs and measures the renderer and GPU
processes, the JS heap (CDP), wasm memory, GL textures/buffers (WebGL hook, `qol/memhook.js`) and decoded sounds, through
the first visit, every gun, a full attachment kit and 15 optics aimed, a shader pack on/off, ten minutes of play (fire,
reload, inspect, walk, aim, teleports) and a second visit. Numbers (GPU run; software run the same within a few MB, its
textures 188 MB instead of 135): first-visit join peak ~1 GB renderer / heap ~430 MB (the gun pack arrives after the first
resource load, so a second full reload follows); second-visit join peak ~760 MB / heap ~315 MB; in the world heap 269 MB,
textures 76 MB, 135 MB after every gun and optic, 209 MB with a shader pack (back to 135 when off); ten minutes of play
flat (heap 300 MB start to end, textures 135, sounds 25 MB): no leak. The renderer's RSS moves with the machine's memory
pressure (the box was shared), so the heap and GL numbers are the ones to compare. Earlier note: the webcraft trial's
desktop 734 → 629 MB after 60 s (UPSTREAM.md) is the same order as the 650-720 MB settled here with guns.
Fixed: gun sounds were kept by count (160 sounds, up to 167 MB decoded at 48 kHz), now by bytes (48 MB, `SmpAudio`);
the background pack check copied the whole stored pack twice (~70 MB at once, 5 s after boot), now hashes it in 256 KB
pieces, 3 ms a frame (`SmpPacks.verify`; test_lockdown now also flips a stored byte and checks it is caught); a whole-file
write kept an array 1.5x the file (TeaVM's in-memory file grows by 1.5x: the gun pack held 53 MB for 35 MB all session),
now exactly the file's size (apply_smp.py edit on WebSaves.writeFile): heap in the world 269 → 244 MB, join peak
heap ~435 → 417 MB. Left: the first visit could wait for the gun pack
before the first resource load (one load instead of two, the ~1 GB peak gone): a joining-flow change for the owner to
decide. The HUD gun pictures are oversized (up to 1537x512 for a 66x22 slot) but the pack can't be resized (licence).
**iPhone checks for the owner** (iOS Safari can't be tested here): first visit on the phone (does Safari reload the
tab or show "A problem repeatedly occurred" during the gun pack reload?); switch through every gun and fit attachments
for ~10 min; a shader pack on and off; a long deathmatch with many different guns firing (sounds); close the tab and
join again (second visit); leave it in the background a minute and come back.
## 2026-12-21
**Lucky blocks built (NOT live; the owner reads the table in docs/LUCKY-PLAN.md first).** A crafted gamble, "addictive
but not necessarily worth it, like CS2 cases": 22 outcomes in six CS2-coloured tiers, ~63 % average return, a 1.8 s
opening (spin, slowing ticks, near miss, tier title + sound), jackpots heard server-wide and posted to Discord (the bot's
new `lucky` event; odd results throttled), a per-player tally in `/smppolish lucky`, the honest odds on `/help lucky`.
Traps change blocks anywhere but never guarded ones; trap mobs hunt the opener only. Four one-time hints at the moments
they help. Found by the e2e: the look rendered black inside its wool (now lit from its brightest neighbour), the lava
ring at foot level flowed in and closed its own gap (now sunk into the ground, sealed), action-bar hints too long for
the screen (shortened; the recipe goes to chat). Client build needed for the model (`client/icons/make_lucky.py`).
## 2026-12-21
**Hand radios (branch, NOT live).** A craftable radio on channels 1-99 (owner): hold it and push-to-talk to reach
everyone carrying that channel anywhere on the server, other dimensions too; people nearby still hear you normally. Server
side `Radios` (item, recipe, tuner dial, hints) feeds the voice position post; the gateway routes radio frames; the client
plays them with a walkie-talkie filter, squelch clicks, a radio volume slider and a HUD pill. Own 3D model
(`client/icons/make_radio.py`). Tests: `RadioRulesTest`, gateway `test_voice.py` (routing, sanitising, sync),
`qol/test_radio.py` (three browsers: far / other channel / near / nether / spectator / tuner / hints once). Why: DECISIONS.md
§ Hand radios.
## 2026-12-21
**Mailboxes (branch only, NOT live).** smp-polish `Mailboxes` + `core/MailRules`: a crafted mailbox block; friends leave
items + a letter (dialog → written book), the owner is pinged (and told on login) and is the only one who takes mail out.
Look: `client/icons/make_mailbox.py` (needs a client build). Tests: gradle (MailRulesTest, PersistenceTest) and
`client/test/qol/test_mailbox.py`. Why it is built this way: DECISIONS.md § Mailboxes.

## 2026-12-20
**Optics and gun actions are TaCZ's own now (NOT live; the owner looks at the sheets first).** Every optic goes through
the stencil renderer; the eyepiece windows, tints, per-optic exceptions and the HUD sight picture are gone. The guns run
TaCZ's state-machine scripts (`SmpGunMachine`, `SmpLua`, `SmpGunActions`), with the server holding the same reload
timeline (`ReloadPlan`): sprinting, reloading, aiming, firing, inspecting and switching interrupt each other by one set
of rules instead of our special cases. Z switches the sight or zoom of optics that have two. Guns on the ground and in
item frames are the real model. Checked: `test_gunlab.py` (every pair of actions, all 38 guns, no browser) and sheets of
every gun from every side (`qol/test_gun_sheets.py`). Found by them: putting some pistols away mid-action crashed the
script, inspect kept playing while running, the AUG had no scope, two cut-off sound names on the MP7, a black 8x scope
(unfinished in TaCZ: `attachment_fixes`), the M4's front post over the dot (ours: the dot is drawn over it). A second
test stack can run beside the first: `SMP_STACK=stack-b`.
Clouds missing on a first visit: not the window size. When the wasm memory grew (the gun-pack reload), two upload
functions refreshed one cached memory view and marked all as fresh, so the cloud data went up from a dead view: all
zeros, no error shown. Could hit other uploads too; upstream's later fix backported (`GlApi`, apply_smp.py). The
webcraft trial's last two failures were the tests (UPSTREAM.md).
**Owner on the sheets:** scopes must be see-through at the hip (TaCZ's glass is solid) → a light tint, and the glass
shows where the gun points (`SmpLens`), in all three shader packs too; taking an
attachment off in survival gives half its materials back; lucky block later, guns first.

**Stencil lens spike: works (NOT live; waits for the owner's OK before the full port).** The hand pass gets its own depth +
stencil target while an optic is held; the ACOG is drawn in TaCZ's order (`SmpStencil`, `SmpRenderTypes`, `SmpOptic`):
dark glass at the hip, opening with the aim, reticle clipped to the glass. Sheets for every optic come from
`qol/test_optic_sheets.py` (`SMP_SHEETS=all SMP_GPU=1`).

**Owner's play-test list (NOT live yet):** round end stuck (reproduced: `endRound` healed a player who was already dead,
so the server ignored the respawn) → dead players respawn first, then a 10 s result phase without guns or damage;
loadout menu returns after a death; sprint + fire (a held key restarted the delay), reload ends the sprint; sprint key
X, Ctrl in Chromium fullscreen; push-to-talk in inventories; frag 26 damage / 7 blocks; bullet holes, sparks, own
tracer; near-miss streak; gun sounds outrank others when all slots are taken; "Skins & Voice" is now "SMP Settings".
**New:** armored elytra (`ArmoredElytra`). **Designs only:** `docs/LUCKY-PLAN.md`, `docs/TV-PLAN.md`.

## 2026-12-16
**C79 + red dots LIVE (client push, nobody online, watchdog 37/37):** the C79 shows its own glass (optic_own_glass:
our eyepiece window had cut its back half away and the tinted disc floated beside it, from the owner's recording);
the eyepiece window is hip-only, so red-dot reticles stay when aimed (the RMR on the M4 still hides behind the front
post: for the TaCZ stencil port next week).

**Queue 3 (owner away, then back):** the webcraft trial's "click bug" was our test harness (fixed GUI scale vs a weak
GPU's smaller canvas; the game was right) → harness reads the live canvas (main); trial full e2e 361/30/24, mostly a
cascade from the book-size guard test (UPSTREAM.md). C79 scope: its star of lines = five slats, hidden per cube
(client/guns.json optic_hide_bones `scope_body#33-37`), LIVE (client push, nobody online, watchdog 37/37). Lens
reshaping tried (ring-centred, capped, octagon outline from the lens hull, per-optic scale): the owner preferred the
live look, all reverted; the C79 also renders one part rotated wrong (our geo rotation handling: to investigate).
Clouds: fancy clouds vanish after the first-visit gun-pack reload in small windows (0 vs 19 patches, one profile, two
boots); a status-flip rebuild didn't help, removed; documented. Season0 tests: parked smp pages + frame cap + a chat
helper that waits for the chat screen (green).

**Queue 2, steps B + C:** webcraft trial click bug narrowed (the click reaches MouseHandler.onButton as `button=1`, the
screen ignores it; auth vault, overlays, timing and WebMods' click hooks ruled out; WebMods' hooks now never installed
under SmpLock on the branch; details client/UPSTREAM.md). Flaky tests: season0 / signal drops / near miss / clouds got
condition waits; clouds[true] turned out REAL (fancy clouds not drawn in a 960x540 window, drawn at 1280x720; STATUS).
Slow suite on fresh sites: 407 passed / 7 failed (order-dependent leftovers, listed in STATUS); the new survival-guns
kill test's aim fixed (4/4).

**Survival guns audit (queue 2, step A; LIVE, nobody online, watchdog 37/37):** guns vs every smp feature read through.
One real hole, fixed: the redstone Crafter skips PrepareItemCraftEvent, so special items on vanilla bases could be
crafted away (9 rounds of ammo / gun parts = an iron ingot, a grenade into a rocket; elevators, gliders, loaders the
same). SpecialItems now cancels CrafterCraftEvent. Fine as is: graves keep whole items (serializeAsBytes), guns stack
to 1, Combat skips bullets, grenades never break blocks, inventories are per server. Cosmetic: pigs follow a gun holder
(carrot-on-a-stick base). New e2e qol/test_guns_survival.py (ammo from a crafting grid, a pistol kills a husk and the
gunfire draws an idle one, Crafter control + guard): 3/3.

**Webcraft 7852f0e trial (unattended queue, step 6; not deployed):** second checkout ~/webcraft-next, `WEBCRAFT_COMMIT`
override in build.sh (default unchanged), tools/check_anchors.py to dry-run our edits against any commit; 14 broken
anchors ported on branch `webcraft-7852f0e` (details client/UPSTREAM.md). Trial e2e 79/83 (container/menu clicks don't
land: the one blocker), memory −105 MB (−14 %) per page.

## 2026-12-15
**Guns LIVE on the smp (late evening, nobody online, watchdog 37/37):** owner signed off the balance (recoil +30 %,
launchers, iPhone fine) and guns are on from day 1: `guns.enabled: true` default, museum + kitpvp off (checked live:
`/gun dump` answers on smp + fps only). Same deploy: ammo-panel labels split (fire mode under the digits within their
width, gun name under its picture), saturation as gold outlines hugging the drumsticks (make_saturation.py), crash tip
with one localStorage key per page. Before it: all 47 optics screenshotted at the hip (43 clean, 3 fit no gun, the
C79's star of lines left as known), slow suite on fresh sites 405/411 (6 load flakes, all pass alone), test harness
now revives dead / dropped players and parks the smp players during the deathmatch tests.

**Owner iPhone check:** the client loads fast and the guns work as on PC (first visit included, so the gun pack
download + apply didn't time out on the phone). Longer-play memory still to keep an eye on.

**Correction (slow suite):** both full runs today tested a STALE client: `tools/test-all.sh --slow` runs the e2e
against ~/webcraft-sites/test (made by `tools/build-sites.sh`, last 2026-12-14 18:18, before the gun pack was in the
test site), not the ~/webcraft-build/site the single-file reruns used. Most of the "26 failures" were that (no gun
pack: missing-model guns). The in-world wait for the first-visit gun pack reload is still a real fix (the touch hotbar
test failed reproducibly on the current build without it). Always `tools/build-sites.sh` before `--slow`.

**Scopes at the hip look like TaCZ (LIVE, client push, nobody online):** TaCZ makes an optic's eyepiece a window
with a stencil pass the browser engine lacks. Ours: one clean eyepiece shape per optic (a disc inside its ocular_ring
in the lens plane, or a holo's window face) drawn depth-only first (order -1, vanilla waterMask type) so the scope's
insides behind it fail the depth test, then ~45 % dark glass on top (ringed eyepieces only; a holo's own glass
z-fought a tint); faces blocking the eyepiece tunnel dropped (the C79's black cap). Owner-reported along the way: the
ACOG's ocular0 is its rear housing (lens bones now matched exactly), overlapping stencil slices streaked, the retro
2x's oversized mask square floated. Known: the C79 keeps a thin star of lines (internal slats). e2e: the 8x eyepiece
spot shows the world.

**Owner test round 4 fixes LIVE (nobody online, watchdog 37/37):** recoil +30 % on every gun (one knob,
guns.recoil-scale); scope eyepieces are windows at the hip (the eyepiece disc drawn depth-only first, order -1 with
vanilla's waterMask type, so the scope's dark insides behind it fail the depth test: TaCZ's stencil look without a
stencil; e2e checks the spot); guns never stay in the off-hand (F cancelled, any click/drag moves one out); RPG-7 / M320
explode where the round lands (config blast:, Grenades.blast shared with the frag, no block touched; e2e); no LOW AMMO
on 1-2 round guns; the reserve count clear of the digits; silent reloads: TaCZ's release names sounds it never shipped
(aa12, mk14, ump45, uzi, db_short, rpg7, rpk ...), guns_pack aliases each to a similar gun's sound of the same kind
(client/guns.json sound_donors), test_configs checks every reload makes a sound. Owner de-opped, XP 0, items cleared.

**Silencers sound silenced (LIVE, nobody online, watchdog 37/37):** TaCZ's *_silence sounds were in the pack but never
played; now 1st person (no muzzle flash either) and 3rd person (server swaps to *_silence_3p). e2e: silenced shot not
heard at 50 blocks, bare one is; extended_mag_3 = 60 rounds on the M4. test_configs checks every gun's 3p sound against
the pack (kar98 / db_short have no silenced sound and take no silencer). One intermittent fps e2e failure (3 tests,
once, in a guns+fps run; green twice after): watch it in the next full run.

**Round 4 fixes LIVE (owner feedback):** grenades visible (ground model 1.7x, forced blinking marker light by kind,
trail in flight; e2e checks the frag's light on screen), TaCZ icons for attachment type tiles + buttons, a shot cuts a
tube gun's reload_end. Slow suite run: 26 e2e failures, all one cause (every test page is a first visit, so the gun pack
downloads and reloads resources mid-test on a loaded machine); `Game.in_world` now waits for that reload, the
reload-screen test waits on the overlay itself; all green on rerun (packs section needs the production build, as
designed). CI had been red since the bench commit: the guns /help page was 11 lines (max 9). Deployed with nobody
online, watchdog 37/37 ok.

**Guns test round 4 LIVE (attachments):** 112 TaCZ attachments mounted on the guns (first + third person, TaCZ's
part-visibility rules), aiming through optics (scopes: sniper-style sight picture, the browser has no stencil pass),
our stat multipliers per kind (silencers cut hearing range, longer mags, less recoil), attachment screen in the
deathmatch loadout (free) and at the Gunsmith's Bench (costed); fire-mode key G. 22 gun/fps e2e green (3 timing-only
test fixes). Deployed with nobody online, watchdog ok.

**Guns test round 3 LIVE** (deployed with nobody online: production client, smp-polish on smp/kitpvp/museum/fps, watchdog 37/37 ok). Before it: an intermittent e2e hang traced to the test machine (two animating game pages overran headless Chromium's software compositor; test pages now capped at ~30 fps), 19 gun/fps tests green.

**Guns, survival + feel (committed; deployed in round 3 below):** the Gunsmith's Bench (any fletching table: parts → guns by
tier, GunsmithRules pins the progression), gun wear (durability bar, repaired at the bench), gunfire draws monsters,
grenades (frag / flashbang with a white-out + ringing / smoke, never break blocks, own 3D models), bolt/pump cycles,
round-by-round tube reloads (interrupted by firing), ejected cases, near-miss crack + whizz, camera-bone shake,
right-click with a gun still opens chests/doors/the bench. Raw item names (owner screenshot) fixed by backporting
upstream webcraft adac51e. Bugs found by the e2e: a reload blocked the next gun put in the same slot; the bench and the
ammo recipes read nothing once the private config has its own `guns:` (Bukkit defaults quirk: no inline defaults);
taking materials rewrote the inventory and detached the held gun (repair / reload refill lost). Deathmatch + all-guns
rerun: 3/4 green, the 4th found the stale-reload bug (fixed).

**Guns, after test round 2 (committed, NOT deployed yet):** other players see the TaCZ gun in your hands (ItemInHandLayer
hook, TaCZ third-person transform, frozen bone snapshots so first- and third-person poses don't bleed into each other)
and hold it up like a rifle (crossbow-hold arm pose); survival ammo (pistol / rifle / shells / sniper: crafted from
copper + gunpowder + iron, TaCZ icons; a reload takes rounds from the inventory); /help guns (with TaCZ credits).
e2e: desktop + phone gun tests green on this build (7); the deathmatch + 38-gun batch was stopped by Claude Code for
low system memory (not a test failure) and still needs a rerun before deploying.

## 2026-12-14
**Guns: owner's first test round fixed + LIVE (nobody online, watchdog all ok):** gun sounds were silent (webcraft
plays only vanilla sounds from Mojang's index: overlay SmpAudio now reads pack sounds and decodes them); kar98 / rhino357 /
fn_fal kept replaying their draw (TaCZ marks some actions loop: only movement tracks loop now); a loadout picked from
the compass now equips at once within 6 s of spawning, else on the next spawn; the resource-reload screen is ours (void,
wordmark, green bar). New e2e: every one of the 38 guns loads, fires with a sound and settles (qol/test_fps_arsenal.py);
reload screen branded. Attachments plan: docs/GUNS-PLAN.md § Attachments plan.

**FPS deathmatch LIVE (owner testing):** deployed with nobody online: production client (gun pack 33 MB), smp-polish on
smp/kitpvp/museum/fps, smp-return, gateway + bot rebuilt, nginx synced, new secrets (FPS_EVENT_SECRET, RCON_PASSWORD_FPS),
fps started with the placeholder arena, Velocity restarted; watchdog all ok. Fixes found on the way: spawn protection ate
/kill (now only player damage), the server respawns dead players, fps-install died silently without a map, recoil retune
(auto guns −33 %, ADS halves the kick), touch Aim/Reload buttons + pad X reload.

**Guns, session 1 (WIP, not deployed):** TaCZ guns render in the client (model, animations, arms, HUD, recoil,
ADS); server hitscan + GunMath (38 guns, balance tests); fps deathmatch server wired + Deathmatch mode. See
docs/GUNS-PLAN.md § Progress checkpoint.

**Guns: plan approved, Phase 0 spike started.** docs/GUNS-PLAN.md (owner's answers in DECISIONS § Guns). TaCZ's
default pack checked: Bedrock geo + Bedrock animations baked at 60 fps (no Molang), ≈ 15 MB for an 11-gun roster.
26.3 drops unknown payload bytes (DiscardedPayload), so `smp:gun` needs a new isolated patch family.

**Caption keyboard, take 2 (client, LIVE, owner confirmed):** the first fix focused the invisible 2 px field and
iOS didn't open the keyboard. A temporary diagnostic (one access-log line per menu tap, removed again) showed the tap
and the box matched; with the field shown as the chat-style bar the keyboard opens (visual viewport 390 → 142 px).

**Phone keyboard for the game's text boxes (client, LIVE):** the owner couldn't type a screenshot caption on the
iPhone (iOS opens the keyboard only for a page field focused inside the tap). SmpTouch publishes the open screen's
EditBox / MultiLineEditBox rects (window.__smpFields); smp-guard focuses the hidden field in the touchend of a tap on
one and blurs it on a tap elsewhere in that menu. Also: the touch toast (#st-toast) is pointer-events none (it sat
over the top bar for 3 s and ate the Screenshot tap; found by the full touch run). 39 touch/gallery e2e pass.

**Crash tip (client, LIVE, owner's idea):** client/smp-crash.js: each game page keeps a localStorage record (beat
2 s, hidden flag) and removes it on pagehide; a recent visible record nobody answers for on the next load = the page
died (nearly always memory) → a card with what helps ("Nx in 15 min" when repeated). Other open tabs answer on a
BroadcastChannel; pages iOS closed in the background were hidden: neither counts. e2e: live tab, backgrounded, dead,
clean reload.

**Screenshots, follow-up (client, LIVE):** the owner confirmed the iPhone fix (stays connected). The touch controls
are now drawn onto the picture (page elements: box, border, shape, opacity, icon paths via Path2D); the "taking a
screenshot…" line is gone (it was in the captured frame). After the first push the home-screen app crashed on join
twice; re-adding it to the home screen fixed it (noted in STATUS to watch).

**iPhone screenshots (client, LIVE):** the owner's screen recording showed the PNG download opening Safari's
full-screen preview, and the WebSocket was gone on return, so the gallery window was never usable. On iOS (iPhone,
iPad, any iOS browser) nothing is downloaded while connected; the window offers Post to gallery / Save to Photos (Web
Share with the PNG, encoded when the window opens) / Close; a share refused for lack of a gesture arms the next touch.
New e2e with a stubbed share sheet; gallery + touch screenshot tests pass. Awaiting the owner's iPhone test.

**Batch J LIVE (owner said yes to each leftover idea; deployed with nobody online, watchdog all ok):** bot mirrors game
chat smp ↔ arena (`smppolish fromserver`, tagged, no echo; Season 0 stays in Discord) and `/stats` autocompletes;
schematics: footprint outline while hidden, an arrow to the next missing block, "still to place" list in stacks;
waypoints: nearest first in U, a range each, Share in chat ([wp] lines, offered in U via upstream's chat receive hook);
world map forget (here / all) + size readout; look-at note names + horse speed/jump; Paper 26.3 #277 (smp, kitpvp,
museum). From the owner's phone testing: the touch Screenshot button pressed `;` (key bindings hold SDL numbers, our
helper treated them as GLFW) and d-pad left only clicked the binding: both start the capture directly now and say so on
screen; Coordinates toggles the debug screen directly (F3 only reacts to the key event); one finger up/down scrolls
menus. One random-order e2e run (pytest-random-order, module buckets): 156 passed, 4 failed (stale pad push-to-talk
monkeypatch of the frozen voice bridge, a badge test relying on a resting stick that the drift guard rightly ignores;
both fixed; season0 + trade passed alone), then a browser wait hung after 80 min and was stopped.

**COMBAT-12 LIVE:** the owner chose 500 ms for the touch/pad held-attack re-hit (the server's 10-tick hit window), so phone
and pad players match a perfect clicker. Test `qol/test_touch_controls.py::test_holding_attack_on_a_mob_keeps_hitting`
passed; client pushed with nobody online. Owner then said yes to every leftover idea (batch J, see STATUS).

**Batch I LIVE (the rest of the review's LOW/POLISH/IDEA list):** smp-polish: stale chunk-loader / elevator records
(a wiped world) go when their chunk loads or a plain block is placed there, loaders in an unloaded world hold no slot,
`ops.sh wipe` sets the block-keyed plugin files aside (REG-3); `/smppolish finale preview` brings the op's own screen
veil + voice crackle (per-player signal through the gateway), its own bar, the announced pull and SIGNAL RESTORED
(EVENTS-14); horse stats never overwrite a fresh hint, no sitting with something in the off hand, light overlay on top
slabs / upside-down stairs and not rails, special items never feed vanilla recipes or the stonecutter, the loader hint
says "not crops" (MODS-11..15). museum and kitpvp have their own RCON passwords (`./ops.sh secrets`; REG-13, verified:
the shared one is refused there). Bot: player mentions show game names, a missing server is left alone for a minute
(BOT-15). Client: 1.8 block-hit (new Minecraft.handleKeybinds hook `webBlockHit`, COMBAT-11); HUD screen / Skins & Voice
menu fit small GUIs, minimap ≤ a third of the height (CMAP-15, COVL-14); touch: map waypoints ask twice, hotbar slide,
joystick off the edge, back gesture stays in the game, portrait hint, iOS tip stops after three (CMAP-17, CIN-9, CIN-26);
the first mouse click on a touchscreen laptop reaches the game (CIN-22); touch/voice bridges frozen (CIN-15); phone-aware
perf advice (CIN-20); schematic placement remembered per world, Place here at the crosshair (COVL-15); Overworld
waypoints on the Nether map (CMAP-20); schematic JSON escaping, materials for fluids/candles/pickles, tooltip "+N more",
one less full-frame copy per screenshot (COVL-14). Tests: no 21 s gallery wait, furnace by /tick sprint (REV-020).
Full slow run before it (batch H build): 360 + 7 packs passed, 6 load flakes that all passed on a rerun. Open: COMBAT-12
(owner call: touch/pad re-hit 550 ms vs the 500 ms window).

**Batch H LIVE (client performance):** the look-at panel joins webcraft's HUD cache key instead of forcing a rebuild
every tick (new Hud hook `webHudFingerprintExtra`) and is only recomputed when what you look at changes; the world map
builds its key once per level, its sweep skips chunks read in the last 10 s, the minimap reuses one block position, and
the fullscreen map repaints at most once per block at 4:1 / 8:1; installed curated packs load at once and are re-hashed
in the background with WebCrypto (was: ~17 MB hashed in wasm on every page load); the season-end veil darkens with a
black layer (no CSS filter on the WebGL canvas, no blend mode on phones); Deafen in the touch "…" menu.

**Batch G LIVE (client map/overlay LOWs):** the world map no longer overwrites a stored region with a half-read one
after a reload, flushes when the tab closes or you leave a world, and handles a full disk / schema bump; look-at growth
only on crops, composter in any language; hints follow rebound keys; waypoint numbering + a flag for the death point;
Enter can't re-press a removed button; schematic Refresh always redraws; a stuck gallery upload times out (Esc closes,
result to chat); 512 px + maskable install icons; Notch apples stay vanilla (stack) and get the 1.8 effects when eaten.

**Review fix round, batches E + F LIVE (deployed with nobody online, watchdog all ok):** tests/CI/docs (batch E) and the
LOW items of batch F (seats, leaf decay and dynamic lights per world, elevator PvP tag, season-end call for late joiners,
drop pin once, per-player map frame budget, gateway signed schematic messages and single-flight Discord lookups, bot
throttles) are on every server. Gateway data moved from the docker volume to the data disk (old volume kept). The full
slow run found one real bug (/help topic headers showed a stray "</text>": the colour tag and the placeholder shared a
name) and six test-side issues (old help layout, the webcraft tree path, pod break message keys, a pad that started
off-centre counted as drift, two timing races); all fixed.

## Sessions up to 2026-12-13
**Client fix round (batch D, 2026-12-13, LIVE: client pushed with nobody online, watchdog all ok):** phones pick how
voice works the first time (talk when I speak / hold the mic button / off) and the talk button shows mute + talking; mute
and deafen survive a reload; iOS audio wakes on a tap; the touch Screenshot button works (a real F2 press); the touch
hotbar strip sits at the true bottom; Android chat typing no longer garbles; the minimap steps below status-effect icons;
waypoints are kept per world; schematic guides work in slices (no frame spikes) and a wrong block gets a red glass shell
(never visible through walls); Skins & Voice / Controller open before joining; gamepad: buttons held through a closing
screen and stick drift no longer act; the inlined page scripts carry no comments. Ops: the test plot gets its own seed.
Tests: touch 53 e2e + gamepad 26 green (one known flake), fast suite green. **Owner to try:** on a phone, clear the
site's data once to see the voice choice, then the Screenshot button.

**Phone tab-complete (2026-12-13, LIVE client):** command suggestions show as tappable chips under the chat bar at the
top (the game's own list sits under the iOS keyboard); a tap puts it into the line, the keyboard stays up. Same completions
as vanilla (the client's command tree; player names come from the server). Known: Back/Esc first hides the game's own
(invisible) list, the second press closes chat (vanilla behaviour). Test: qol/test_touch_chat.py. **Owner to try:** type
`/ms` on the phone.

**smp-polish fix round (2026-12-13, LIVE: build-polish, smp/kitpvp/museum restarted + gateway rebuilt with nobody
online; watchdog all ok):** exact 1.8 knockback (the hurt push was taking the wrong branch), bow boost at its configured
strength, smithing re-applies 1.8 weapon numbers, flat armour PvP-only, sword block without shield bash, server-side
boost ground check; Signal Drops: none in museum mode, missed evenings carry to the next window, leftover pod displays
swept on chunk load; elevators: same-placer links, safe landings, never through bedrock; launch wipes every smp-polish
data file + archives the test-phase gallery (`smpgate.cli gallery-archive`); short welcome → /help features; side-server
/help index. DECISIONS.md § smp-polish fix round. Tests: polish JUnit 158, gateway 175, tools 69, QoL e2e (combat, drops,
mods, finale, harness) 44 green. **Owner to try:** 1.8 knockback in a 1v1 (victims should lift again), a bow boost,
an elevator column with a friend's elevator in it.

**Gateway hardening round (2026-12-13, LIVE: gateway rebuilt with nobody online):** member uploads (screenshots,
schematics) run on their own worker thread, one at a time per player, with stricter schematic parsing; schematics are
now in the gateway backup and come back with `restore-gateway`; `players forget` removes a player's files itself.
DECISIONS.md § Member uploads. Tests: gateway 174 (was 153). 

**Chat bridge on kitpvp + Season 0 (2026-12-10, LIVE: bot rebuilt, museum + kitpvp recreated when empty):** their chat → #general tagged, #general → all three servers; side secrets = chat + owner notes only (DECISIONS.md § Chat bridge on the side servers).

**Client mods round (2026-12-10, LIVE: client pushed, plugin built, smp/kitpvp/museum restarted with nobody online):** minimap (Y) + waypoints (B, U, death point; not ESP: surface blocks only, no entities), zoom
on C (vanilla's own zoom key), look-at panel (top-left), AppleSkin-style food bar, chat heads; "Map, waypoints & HUD…"
in the Skins & Voice hub. **+ fullscreen world map on J** (2026-12-10, remembers explored surface per browser, waypoints, right-click to add; DECISIONS.md § Client mods round › World map). DECISIONS.md § Client mods round. Tests: qol/test_client_mods.py (7, incl. not-ESP), test_configs.py minimap source check. **Owner to try:** B / U / Y, hold C, look at crops and mobs, hold food, chat.

**Mod-style gameplay pack (2026-12-10, LIVE; deployed with nobody online: plugin + gateway + nginx + client, smp/kitpvp/museum restarted):** owner picked: sit on stairs/slabs, fast leaf
decay, durability warning, horse stats, light level overlay (torch in hand), hang glider (off hand, vanilla glider
component, no rocket boosts), elevators (jump up / sneak down), dynamic lights (server-side fake light blocks), shulker
box previews (client), schematics (Litematica-style guide: upload on /schematics, Options › Skins & Voice ›
Schematics…; ghost + layers + material list only). Details: DECISIONS.md § Mod-style gameplay pack. Tests:
qol/test_mods.py (9), qol/test_mods_client.py (2), gateway test_schematics.py, JUnit ModsCoreTest. Also live: themed /help, dynamic lights skip the holder whose pack (Complementary, Miniature) lights their own hand.
**Owner to try:** /help, craft a hang glider + elevators, sit on stairs, a torch in a cave (with and without Complementary), upload a .litematic at /schematics then Options › Skins & Voice › Schematics…

**Enchanted gear under shader packs (2026-12-10, LIVE client):** the mace kit's Feather Falling boots were solid white/black
with MakeUp (owner's screenshots). Cause + fix in webcraft's WebGL pack runtime (client/UPSTREAM.md § SmpGlint); e2e
qol/test_shader_glint.py (all 3 curated packs). The enchantment shimmer is drawn by us under packs (owner asked for an indication). **Owner to try:** reload the page, MakeUp on, mace kit.

**Overnight 2026-12-10: Signal Drops, voice acoustics, a season-end surprise (owner picked; DECISIONS.md § Making the
server unique) — LIVE 2026-12-10 in the morning, with the test round below.** Deployed with nobody online: production client pushed, smp-polish built, gateway + bot rebuilt, TAB config re-synced, smp + kitpvp + museum restarted; live checks: locator_bar false on all three, `drop status` next slot 2026-12-11 evening, `finale status` CALM, watchdog all ok. Slow suite before deploy: 327 passed, the 2 failures fixed (finale glitch test was luck-based; clouds heuristic flake) and rerun green. (B) Signal Drops: smp-polish
`SignalDrops` + `core/DropSchedule`/`DropPod`: 3/week on evenings (18:00-23:00, owner's zone) while 2+ are online, a pod
lands 500-1500 blocks out (title + chat + Discord @here + squaremap pin + light column), sealed 10 min, first take claims
it (/stats "signal drops claimed"), quiet 30 min after opening; pod + the block under it are unbreakable (the smp runs
with Paper's hopper move event off, so that's what stops hoppers). (C) Voice acoustics (client): muffled underwater and
through walls, cave echo, static near the range edge; "Acoustics" toggle on the Skins & Voice screen. (D) Season-end surprise (details: gitignored docs/FINALE.local.md). Tests: JUnit
(DropSchedule, FinaleCurve), qol/test_signal_drops.py (5), test_finale.py (2), test_voice.py +5 acoustics, bot + gateway.
**Owner to try after deploy:** the season-end preview (docs/FINALE.local.md), `/smppolish drop now` near you (then
`/smppolish drop cancel`), voice in a cave / underwater / behind a wall with a friend. `smppolish drop status` shows the next slot.

**Owner test round with a friend (2026-12-09/10, LIVE 2026-12-10):** (1) kitpvp kills: repeat-kill rule
off (it hid nearly every 1v1 kill); (2) locator bar off on every server (`WorldRules`); (3) voice: mic / struck mic in the
NAME TAG (smp-polish `VoiceTags`, TAB tagsuffix on the smp, teams on kitpvp + museum; the gateway hands marks back with
the positions post), the lagging icons over heads are gone; (4) Brave/Chromium pointer lock: our own port of upstream #8
(first Esc = pause menu, key press grabs a refused lock, re-grab waits for Esc to be up) with guards (page's own release,
300 ms take-back, no focus); (5) chunk loaders (`ChunkLoaders`: crafted lodestone, 2/player, no server cap, asleep after 3 days
offline, one per chunk, season worlds, explosion/piston proof, glowing-rune look + "X's chunk loader" label); (6) browser settings card while the game loads (`client/smp-perf.js`: hardware
acceleration off / 30 fps power cap, address + Copy, "don't show again"; no WebGPU advice: our build is WebGL2 only).
Decisions in DECISIONS.md § Owner test round. Tests: new qol/test_chunk_loader.py (7), voice/kitpvp name tag marks,
3 pointer-lock flows, 2 settings-card tests. **Owner to try after deploy:** friend on Brave (Esc, rejoin), mic beside
names, craft + place a loader, kills counting, no dots on the XP bar. Sorting/QoL never act on the creative test plot (by design).

**KitPvP safe zone box (2026-12-09, LIVE):** `/kitpvp zone pos1` + `pos2` (stand on two opposite corner blocks) replaces the circle; `/kitpvp zone clear` = circle again. **Owner to do:** mark the spawn platform's corners (the live arena still uses the r=9 circle until then).

**1.8 combat (2026-12-09, LIVE on smp + kitpvp + museum + client):** owner-approved plan + every decision in docs/COMBAT-PLAN.md (DECISIONS.md § 1.8 combat). smp-polish `Combat` + `core/CombatMath` (config `legacy-combat`, switch `enabled: false` = back to vanilla incl. items + attack speed), kit retune, /help Combat on all 3 servers, client SmpCombat (no modern swing sounds, touch/pad hold re-hits every 550 ms). Tests: gradle check, qol/test_combat.py (12), touch + pad hold-repeat; full QoL e2e 262 passed; test-all green. Deployed 2026-12-09 with nobody online: build-polish, smp/kitpvp/museum restarted (natural_health_regeneration=false on all three), production client pushed, watchdog all ok. **Owner to try:** PC + phone, sword block (empty off hand), shields vs arrows, rod, bow boost (weak shot at your feet), hold Attack on a phone. Not covered by automated tests: the swing-sound filter, the block pose as others see it, how hold-repeat feels. Tune numbers in `legacy-combat` (private polish.yml overrides work).

**Where we are (end of 2026-12-08):** touch + controller work done and LIVE (details below + docs/TOUCH-GAMEPAD-PLAN.md). Owner tested the iPhone: good. Phone server hops (kitpvp / season 0) no longer reload the page by themselves: the game disconnects first, then location.replace (LIVE 2026-12-08, owner confirmed on iPhone). Scrolling the touch "…" menu no longer presses the button the finger began on (taps cancel after a 10 px slide or a panel scroll; LIVE 2026-12-08, owner to confirm). Touch left/right click are now buttons (owner's idea): Attack (hold = break) beside Use; screen taps are look-only by default, and Touch settings > "Screen taps" brings back tap = use (on a mob: hit) / hold = break. Before that: a tap on a mob/player hit it (still "use" for villagers, armor stands, tamed pets/horses, an animal's food, name tag/lead/shears/bucket/saddle/bowl), and a hold to break tolerates 20 px of thumb wobble (was 10) (LIVE 2026-12-08, owner to confirm). **Next options (owner picks):** (a) never-tried controls on both inputs: riding (boat, horse jump, dismount, elytra), swimming / creative double-tap fly, double-tap collect, hotbar swaps inside inventories, kitpvp on a phone; (b) owner's iPhone checks: skin upload from Photos/Files, tap a name for its hover card, map/stats/gallery links from the home-screen app; DualSense: no tutorial toasts any more; (c) not approved yet: webcraft bump, recap / map pins / digest. Controlify: dropped.

**Owner's away list: ALL DONE + LIVE (2026-12-08, deployed with nobody online: client pushed, gateway rebuilt, smp-polish built, smp + museum + kitpvp restarted).**
(1) review fixes (/input body cap, chat bar lets Esc/Tab/arrows through) · (2) input badges in the kitpvp + museum tab lists · (3) controller polish: Controller page settings (look speed, invert, deadzone), d-pad moves between buttons in menus (A presses), LB/RB creative tabs, LB/RB fly speed in spectator · (4) phase 3 touch controls: our own on-screen layer replaces upstream's (joystick with edge sprint, drag look, tap use / hold break, hold-to-use for bow/food/shield, jump, sneak toggle, tappable hotbar, top bar with chat/inventory/F2/hold-to-talk/"..." menu + settings; menus: tap, long-press right click, drag, two-finger scroll; iPhone "Add to Home Screen" tip + web app manifest; /help + welcome mention phones) · (5) full regression (tools/test-all.sh --slow), flakes fixed (kitpvp logout, keyboard walk) + a harness bug (phone tests left smpthird offline for later modules).
Bug found on the way: synthetic arrow keys never reached the game (upstream key table), so d-pad menu focus and the controller keyboard's LB/RB text cursor had never worked: fixed.
**Owner to try:** iPhone (home-screen app): walk/sprint, look, place/break, eat, bow (hold the use button), inventory taps + long-press, chat button, talk button, "..." settings. DualSense: Options > Controls > Controller settings, d-pad in the pause menu, LB/RB in the creative inventory, chat keyboard LB/RB cursor.
**Rest of the touch plan (2026-12-08, owner asked; LIVE):** chat buttons (complete, older, newer; Backspace edits recalled text), People nearby in "…", sneak held while flying, spectator fly speed − / +, voice-activated by default on phones (mic button mutes). Fixed: pointer lock after a menu closed killed the joystick (Android); touchscreen laptops keep their mouse (layer off until touched). Controlify dropped (owner). Owner tested on iPhone: works; kitpvp / season 0 from the home-screen app now stay in the app (no address bar): the manifest's scope "/" covers them (an existing home-screen icon picks it up: close the app from the app switcher to load a new client, no re-adding). Controller leftovers (2026-12-08, LIVE): hold Back = quick menu (hide HUD, coordinates, advancements, People nearby, mute, deafen), Y-drag spreads one per slot, tutorial off for pad players. Left open: webcraft bump (not approved); hover cards by tap (#21) untested; never-tried rows (riding, swimming, double-tap collect, hotbar swaps in inventories, kitpvp on touch).

**Touch + gamepad controls (2026-12-07, LIVE so far; plan + checklist: docs/TOUCH-GAMEPAD-PLAN.md):** controller works
(owner tested a DualSense: all OK) with a console-style cursor in inventories, a Controller page (Options > Skins &
Voice > Controller), talk on held right stick, X hold = stack, d-pad down = pick block, power-cycled pads.
Phones (owner's iPhone): game loads + joins (home-screen app recommended); no page zoom, chat bar visible above the
keyboard, links open (game pages same tab, "tap to open" otherwise), ghost clicks dropped, 2.5x touch look, .FUN in the
splash + login wordmark. Teaser scroll fix deployed. Gateway rebuilt + smp restarted 2026-12-07 (nobody online).
Later the same day (LIVE): input badges (icon beside every name in chat + tab, emoji in Discord), controller chat keyboard, iOS two-finger right click back, server links on phones, Controller page under Options > Controls, pad toasts. All servers + gateway + bot restarted with nobody online. Next: phase 3 (our own touch controls, from the checklist). Future: Controlify spike.

**Session 10 (2026-12-06): hardening pass continued (owner-approved plan, local file), all LIVE unless noted.**
Names: Discord names that only match after trimming symbols get a suffix. Watchdog: hourly window, container health
and self-restarts, mount/world checks, start-up grace, retries undelivered DMs; outside heartbeat Worker (`heartbeat/`).
Backups: gateway copies kept daily for 14 days and never rotated out by restarts or a big player drop; world backups
gzip-tested once, weekly copies, weekly restore drill from cron, `./ops.sh restore` / `restore-gateway`. Voice: one
outbox per listener. Pins: every image/build/plugin/Python dep pinned to what runs (`tools/versions.py` shows newer
ones); per-server internal secrets. Gateway: login hardening (single-use state, rate limit, `__Host-` cookies, POST
logout, `players logout`), skins re-encoded, bridge caps + login deadline, `/connect-status`, membership cache survives
restarts, browser check on the login page. nginx: unknown hosts refused, Season 0 map protected. Bot: RCON never
resends, loops survive errors. Ops scripts: atomic .env, safe crontab edits, wipe backs up first. Teaser: no media
existence oracle, Range/206, HSTS, page fixes (no spoilers, tap-to-play, finale link). Server config: lighter anti-xray,
branding. Docs: machine specifics moved to gitignored CLAUDE.local.md, `tools/test-all.sh`, CI (GitHub Actions).
Plugin side (all LIVE): combat tag, warp warm-up, End warps after the dragon, trade fix, player-built logs never
vein-mined, season ends cleanly, wither and flair rules, arena repeat-kill rule, graves (expiring graves drop where they
are). Client (LIVE): background pack downloads, voice limiter + socket fixes, refusal reasons, skin screen fixes.
smp-return: no tab ping-pong, a down side server doesn't drop your smp session.
**Webcraft (2026-12-07):** pinned c892cb0; upstream #8 onward held back (breaks e2e, see client/UPSTREAM.md).
**Pregen (2026-12-07 rehearsal):** homelab Chunky ~25 chunks/s, radius 5000 ≈ 4.5 h, fits the 24 h prepare window: stays on the homelab.
**Teaser (2026-12-07, LIVE, owner confirmed on iPhone):** no focus box on load, .FUN shows on iOS (no opacity inside clip-text), tap-to-play has a solid backing.
**Screenshot gallery (2026-12-07, LIVE):** F2 in the game saves the PNG as before and asks "Post to the gallery?" (caption, Esc keeps it); /gallery is members-only (posters + owner delete; `./ops.sh players gallery` / `gallery-delete <id>`); the bot posts "X posted a screenshot in the gallery" + the link in #general; Discord's own link preview shows the picture (the preview fetcher gets a bare card, no attachment). In Server Links. F2 used to save black pictures on WebGL (upstream bug), fixed in our layer. Hint on the first Nether/End trip or after 45 min, welcome line, /help. Owner tested a post: works.
**Moving pictures (2026-12-07):** GIF maps play at their own speed again (vanilla resends item-frame maps only 2×/s; smp-polish now pushes each frame to players within 48 blocks).

**Session 9 (2026-12-06): hardening pass, in batches (owner-approved plan, kept in a local file).** LIVE: stricter
login framing in the gateway + smp-return newest-tab guard; Paper servers fill `${CFG_*}` only in configs synced from
/config (never in place over /data); warp labels refuse `$ { }`; structure salts rotated (`./ops.sh seeds --rotate`).
Next batches: gateway revocation robustness, then launch automation robustness.

**Session 8 (2026-12-05, all LIVE): KitPvP arena.** Its own Paper server (`kitpvp/`, docs/KITPVP-PLAN.md has
everything): owner's map (Simple KitPvP by iHasTechno) installed by `./ops.sh kitpvp-install`, Server Link "kitpvp
arena", kits + safe zone + streaks + bounties, /stats tab "kitpvp". Owner set the spawn + radius in-game. Fixed after
owner testing: no shooting/throwing out of the safe zone (wind charges pushed people from safety), border right on the
outer wall + ceiling y 40 (wind charges got over the wall). Owner now allows client pushes and any kitpvp rcon-cli
without asking (memory). Full regression: 218 passed, 3 load flakes (pass alone); kitpvp e2e 14/14.
**Open from session 8:** owner to decide whether people may stand on the arena's wall tops (y 37, under the ceiling;
an archer perch); `ceiling-y: 36` (feet below the wall top) would keep them off. The smp + museum still run the
previous smp-polish build until their next restart (only kitpvp code changed since; nothing to do). Known flake: under the heavier 3-Paper suite,
`test_clouds` (cloud patches 8 < 10) and `test_veinminer` sneak can fail; both pass alone.

**Where we are (2026-12-05, end of session 7):** everything below is built, tested and LIVE on the homelab; the
pre-season creative test phase is still on. Nothing is half-done or uncommitted. Session 7 = clouds (shader packs +
plain WebGL) and the Season 0 map server link, summary right below. The launch runs itself (cron), and
the watchdog DMs the owner if anything breaks.

**Session 6 (owner testing round, all live):** Season 0 multi-map ImageFrame pictures fixed; newest tab wins (SMP ↔
Season 0 / refresh no longer "already connected"); season difficulty hard; no unverified-chat toast; no V-Sync
button; clouds no longer freeze on WebGL. Details in the batch 3 section below.

**Session 7 (2026-12-05, all LIVE):** (a) vanilla clouds under a shader pack: at
Season 0 267.6 190.9 -2830.0 (warp portal, just under the cloud layer) with MakeUp + fast clouds the vanilla clouds
were a flat grey plane flickering over the screen, on top of the pack's own clouds, with an fps drop. Reproduced in
the owner's own Chromium on the live museum (98-100 % grey in 5/6 frames). Cause: 26.3 clouds are a vertex-less
pipeline; webcraft's WebGL pack runtime (`ShaderPackRuntime` "let vanilla draw it") can't route them through the
pack's gbuffers_clouds, so they're drawn raw. Fix: GameRenderer patch `webCloudFilter` + overlay `SmpClouds`: the
frame's clouds read OFF while a pack is active on WebGL (saved option untouched; WebGPU runtime untouched). Test:
`qol/test_clouds.py` (needs the real curated packs + the Season 0 fixture's r.-1..1/r.-7..-5 regions, now copied
locally). (c) Vanilla clouds without a pack (owner recording): ONE grey 12x12 tile above the player that followed them, fps
dropping close to it. The cloud faces are a texture buffer that WebGL emulates with an integer 2D texture; binding it
never unbound the unit's sampler object, so a LINEAR sampler left by an earlier draw made the integer texture
incomplete: every texelFetch read 0 and all ~25k faces collapsed onto the bottom face of the camera's cell. Fix:
GlCommandEncoder patch (`glBindSampler(unit, 0)` after glTexBuffer). Now a real cloud field, fast and fancy, even in
headless SwiftShader (that's why it "showed nothing" before). Test: `test_vanilla_clouds_are_a_cloud_field_not_one_tile`
(cloud patches in the sky: bug frames 2-4, fixed 18-22, threshold 10). This closes open item (4). Deployed 2026-12-05
(client push only); live check in the owner's Chromium, pack off, fast clouds: a real cloud field, 240 fps.
(b) Server Links: new "season 0 map" (`/season0-map/`) after "season 0" (ConfigTest + test_polish).
Deployed 2026-12-05 (client pushed, smp-polish rebuilt, smp + museum restarted, nobody online); rechecked in the
owner's Chromium on the live museum at the spot: 0 % grey in 6/6 frames, pack clouds still there. Known test flake: `qol/test_client_options.py` right before `qol/test_season0.py` (same test account
`smpmuseum` joins the SMP; test_season0 line 59 reads the SMP log tail) fails test_the_page_lands...; alone it passes.

**Open (owner):** (1) done 2026-12-07: live launch rehearsal (`LAUNCH_REHEARSAL=1`, temporary start): every step ran
for real on the homelab, public posts went to the owner, then everything was put back (test plot, real start, state reset); (2) voice test with a friend; (3) the bot role's "Mention @everyone" permission
in the bot channel (launch ping); (4) done (session 7: vanilla clouds fixed on WebGL);
(5) see a live SMP → Season 0 tab swap once (velocity log line "replaced by a new tab"). **Idea list, not started:** version freshness check ~1 week before launch
(Paper / webcraft / Velocity).

**Shipped this session (2026-12-05):** batch 2 E-H (client options, secret seeds, /image, anti-lag/anti-nuisance, season
end museum mode), batch 3 (Season 0 museum server + web map, proximity voice chat with icons + per-player volume),
animated GIF maps (/image + Season 0), automatic launch day, web map fix, backup restore drill + gateway self-backup,
load test, health watchdog, security pass, stats page, Discord slash commands. Details in the sections below.

**Live features**
- Login: Discord OAuth + server membership → forced MC name; branded login/error pages; client lockdown, curated packs, skins.
- Server polish (smp-polish): `[SMP] ✦flair✦ name » msg` + hover card, /flair, /stats, milestones, season firsts,
  21:00 daily title, `DAY n / <length>` (start + length in the private file). Silent before the season start.
- Test plot lockdown (TestGuard, testworld only): no mobs, banned lag items, per-chunk entity caps, creative items
  sanitised, redstone throttle; `smp/config/testworld/paper-world.yml`. DECISIONS.md § Pre-season test phase.
- Discord bot (`bot/`): online + teasing status, cryptic transmission posts (no names) in #general, #general ⇄ game chat
  bridge with flair, 21:00 day recap (season). DECISIONS.md § Discord bot.
- Limbo auto-return (`velocity-return/`, smp-return): "SIGNAL LOST" → back on the smp by itself, "SIGNAL RESTORED".
- Teaser on https://smp.cuzzilla.fun (SIGNAL TEST panel → the game until launch).

**Done 2026-12-05 (owner picked 1 + 3):**
- Web map fixed: squaremap on 26.x keys worlds by dimension; the season map would have stayed OFF after the phase
  switch (it had saved the test plot's enabled:false under minecraft:*). Config keyed by dimension; `./ops.sh
  map-sync` (also run by `phase`) maps the season world, never the test plot, drops old test tiles. Tests: config,
  a real map-sync run for both phases, map e2e 4/4. Live: test plot unmapped (as intended).
- Backup restore drill: `./ops.sh restore-test` passes (newest world backup boots, plugin data intact). It found that
  the gateway DB (name bindings + skins) was in NO backup: the gateway now backs itself up every 6 h (SQLite online
  backup, keep 20, skins mirrored) into $SMP_BACKUP_DIR-gateway; the drill checks it (integrity ok). DEPLOY.md § 7.

**Done 2026-12-05 (owner picked 1-4):**
- Health watchdog: user cron every 5 min (`./ops.sh watchdog-show` / -schedule / -unschedule): services, site pages,
  smp RCON, TLS days, world + gateway backups, disk; owner DM straight via Discord's API (works with the bot down);
  alerts after 2 failed checks in a row or 3 within an hour (container self-restarts and "unhealthy" count), one
  "recovered" after 2 good checks, reminders every 6 h, failed DMs retried, a crashing check reported; data disk
  mounted (SMP_DATA_MOUNT, recorded by watchdog-schedule) + world level.dat present; cron runs `ops.sh watchdog-cron`,
  which logs/keeps state in the repo when the data dir is gone; world backups gzip-tested once each + size-drop alert,
  weekly copies (backups-weekly, 8 kept), weekly restore drill from cron with its result checked. Tests 19.
- External heartbeat (`heartbeat/`, separate Cloudflare Worker, cron every 5 min, no routes): probes
  play.smp:8443/healthz from outside (3 tries over ~3 min) and DMs the owner when unreachable, every 6 h while down,
  once on recovery; its last tagged DM is its only state. Deploy from the desktop: `heartbeat/deploy.sh`. Tests 5.
- Security pass: animated-GIF memory bomb fixed (every frame's header checked before decoding, 512² canvas, 500
  frames, only kept frames copied; e2e with a crafted 5000×5000-frame GIF), voice state spam capped (10/s), voice needs
  Discord membership. Other surfaces reviewed (DECISIONS).
- Stats page `/stats` (members only): this season + season 0 leaderboards (playtime, deaths, mobs, players, distance,
  diamonds, fish, trades), firsts, your rows highlighted; smp-polish StatsExport → gateway /internal/stats; Season 0
  names from last year's usercache. Pause-menu link + welcome/help. Live: Season 0 shows 14 players.
- Discord slash commands /online /season /stats [player] /map (only the asker sees replies); registered in the guild.

**Load test 2026-12-05 (homelab, real path):** 5 headless browser bots via the real login (time-boxed bot accounts,
`./ops.sh loadtest-start/stop`), 10 min on the creative test plot: walking, jumping, building, chat, 2 talking nonstop
on voice (~30k Opus frames each), teleports to fresh chunks every 3 min. Tick time median 2.5 ms (5 s averages,
worst 9.5; 50 = full speed); smp CPU median 10% of one core; gateway (incl. the voice relay) 5%; velocity 2%. Single
slow ticks only at joins / teleports to new chunks (40-60 ms) and once 348 ms (a pause ~40 s after a teleport,
likely GC or a chunk save). Verdict: lots of headroom for the friends; the season's pre-generated world removes the
chunk-generation spikes. Report: client/test/loadtest.py --help. Per-player voice volume shipped too (People nearby).

**Launch day runs itself (owner, 2026-12-05): built, tested, deployed, SCHEDULED** (docs/LAUNCH-PLAN.md).
User cron on the homelab runs `./ops.sh launch-tick` every 5 min; tools/launch.py prepares at T0 − 24 h (test plot
closes, gate up, backup, test data archived + wiped, season world wiped + regenerated with the secret seeds, pregen)
and opens at T0 (health check, gate lifted, title + Discord post, owner DM). The start is re-read from the private
config every tick. If the date moves: update the private season.start AND the teaser schedule, redeploy the teaser.
Check any time: `./ops.sh launch-plan` (dry run) / `launch-status`; stop: `./ops.sh launch-unschedule`.

**Done: batch 3 (plan: docs/QOL3-PLAN.md): Season 0 museum (old SMP world) + proximity voice chat**
Same rules as batch 2: finish a package fully (unit + e2e + mutation + docs), commit, push, deploy.
- [~] M. Season 0 museum, SEPARATE server: built, tested (`qol/test_season0.py` 7/7, mutation-checked; regression
      180/181, the 1 = perf max-batch spike with two servers on one CPU, passes alone 2/2) and DEPLOYED 2026-12-05
      (client pushed, smp restarted, `./ops.sh season0-install`: 76 landmarks, 56 ImageFrame tiles restored, Velocity
      restarted, nginx synced by Claude via smp-nginx-sync, gateway rebuilt by Claude (new allow rule):
      /connect/season0 answers like /connect (403 bad origin, 401 no login). Web map rendered (overworld 737 regions,
      nether 32, end 4). Owner visited it live: works. Museum restarted by Claude (new allow rule) so
      the squaremap names apply; nether re-rendered with iterate-up.
      Found: squaremap 1.4.4 on 26.x names worlds by dimension key (minecraft:overworld): the SMP's own squaremap
      config sections (world, testworld...) are ignored on the live server (the test plot IS mapped; display names
      are the defaults). Fix with the review session.
- [x] Animated GIF image maps (owner): `/image` GIFs move (frames composited with the GIF disposal rules; caps:
      2×2 maps, ≥ 100 ms per frame (faster ones merged), ≤ 64 frames (thinned, same loop length); `.anim` files per
      map, the renderer picks the frame from the wall clock so tiles stay in sync and only redraws on a change);
      Season 0's ImageFrame animations restored with their frames (per-tick lists collapsed). core/Anim + AnimTest;
      e2e: a 2-frame GIF animates on the wall (renderer seen switching), survives a restart, delete stops it; size/
      speed caps; Season 0 animated picture back (2 frames); mutation (`image.animated: false`) → both fail.
      Full regression 188/189 (the 1 = the animation-observation window too short under load: widened, passes).
      Deployed 2026-12-05 (smp + museum restarted, nobody online; Season 0 restored its 2×1 animated picture).
- [x] Owner test feedback (2026-12-05):
      - Season on **hard**: `./ops.sh phase season` sets SMP_DIFFICULTY=hard and runs `difficulty hard` (the launch
        runs it). test_configs `test_season_phase_is_hard`.
      - Client: no "Chat messages can't be verified" toast (ClientPacketListener patch), no V-Sync button (forced on;
        VideoSettingsScreen patch).
      - Clouds froze the picture on WebGL (sound + clicks kept going): webcraft's texture-buffer emulation (GlApi) had
        an `(ArrayBufferView) null` cast that compiles to a JS check against a global that doesn't exist; the throw
        left a render pass open and every later frame failed. Cast removed; clouds start off on WebGL for a fresh
        browser (upstream default) but a player's choice now sticks (upstream reset it every boot).
      - e2e `qol/test_client_options.py`: no toast at join (screenshots), clouds on keep frames coming + setting kept,
        built tree has all three patches. Regression: qol 170/170 + the other suites 45/45 run separately (one combined
        run had 11 load flakes in voice/warps/perf; those passed alone and in the qol rerun).
- [x] Newest tab wins (owner, 2026-12-05): opening Season 0 from the SMP's Server Links (or a refresh) said "already
      connected to this proxy" (kick-existing-players is online-mode only). smp-return PreLoginEvent now replaces the
      old session with a brand line ("season 0 opened in another tab · your smp spot is saved") and waits for the name
      to free up. Unit (ReturnStateTest) + e2e `test_newest_tab_wins_smp_then_season0_then_back` (SMP → Season 0 →
      SMP → refresh, no ping-pong); mutation (subscriber off) → fails, new tab stuck retrying. DECISIONS.md.
- [x] Season 0 multi-map ImageFrame pictures fixed (owner, 2026-12-05: two 3×3 pictures at warp aufadun showed
      garbage): ImageFrame keeps ONE PNG PER MAP (often > 128²), the importer treated 0.png as the whole picture and
      blew the top-left tile up across every map. Now each map's own PNG → scaled to 128²; marker
      `season0/imageframe-tiles-v2` re-imports every still picture once (repairs the live bins). e2e: 2×1 picture with
      a stale bin → both tiles right; mutation (old importer) → fails. `qol/test_season0.py` 9/9.
- [~] V. Proximity voice chat: DEPLOYED 2026-12-05 on the SMP (client pushed, smp recreated with SMP_VOICE_URL,
      gateway rebuilt, nginx /voice synced; positions flowing, /voice 401 without login, /internal 404 from outside).
      Season 0 voice on too (museum recreated with SMP_VOICE_URL). Left: owner's live test with a second person.
      Server side: gateway `voice.py` (RangeIndex: same world, 48 blocks + 4 hysteresis,
      stale after 3 s, spectators heard only by spectators; Relay: frame/codec/size checks, 75 frames/s cap, 12
      listeners, muted/deafened/off honoured, one socket per player), `/voice` + `/internal/voice/positions`
      (secret, refused through nginx), `tests/test_voice.py` 5 tests incl. real WebSockets; smp-polish
      `VoicePositions` (5 Hz, smp + museum). Client done: client/smp-voice.js (inlined after the page guard): getUserMedia
      (echo/noise/gain) → ScriptProcessor (no blob worklet: CSP) → Opus via WebCodecs (µ-law 16 kHz fallback) → /voice;
      playback per speaker: jitter buffer (80 ms) → HRTF panner at the speaker's head (linear, full ≤ 8, silent at 48)
      → per-player volume; talk modes ptt (V) / voice activation (threshold + 350 ms hangover) / always on; M mute,
      N deafen (rebindable); icons over heads on an overlay canvas projected from SmpVoice.java's per-frame camera pose
      (talking = pulsing speaker, muted = struck mic, deafened = struck headset, off/no-mic = grey; idle = none);
      own badge; one-time hint. Options → "Skins & Voice..." → Voice... (SmpVoiceScreen: on/off, mode, keys, volumes,
      activation level + live meter). `qol/test_voice.py` 5/5 with two real browsers + fake mics (Opus in use):
      near hears + talking icon over A's head, 120 blocks / other dimension silent, PTT only while held, mute/deafen
      + icons, off icon; mutations: positions off → 3 fail, relay range 1000 → far test fails.
      Discovery: welcome line + /help Features ("hold V to talk") + the client's one-time hint. Full regression 185/186
      → the 1 (second wither) was the test: an unverified middle skull and the first wither attacking the second T
      (now NoAI + mob_griefing off, every skull verified); QoL modules up to guard 59/59 in order. Also fixed: the test
      stack never stopped the museum (leaked ~20 servers, a world-lock clash and the load flakiness) and left a stale
      gateway WAL ("disk I/O error"). over wss /voice (no UDP/WebRTC: owner's ISP): gateway relay with server-side range
      gating (positions from smp-polish), client Opus via WebCodecs + HRTF panning, icons over heads (overlay canvas),
      Options → Voice... (push-to-talk / activation / always on)

**Done: season QoL batch 2 (plan + package details: docs/QOL2-PLAN.md; owner decisions: DECISIONS.md § Season QoL batch 2)**
Each session: take the next unchecked package, finish it fully (unit + e2e + exploit/ledger + brand + hint + mutation
check), update this list, commit, push, deploy (restarts: exact allowed forms; nginx = owner).
- [x] 0. Docs + quick fixes (plan, GitHub About, README header, warp delete message)
- [x] A. Grave cap 3 · twerking crops · no anvil "Too Expensive!" · Mending+Infinity bow · fishing treasure anywhere
      (tests: graves 13/13, `qol/test_twerk.py` 6/6, `test_anvil.py` 4/4 real anvil GUI, `test_fishing.py` 3/3 incl. a
      real catch + vanilla odds within 4σ; each mutation-checked)
      Deployed 2026-12-05 (smp restart by Claude via the allowed rule). Full regression before: 114 + 2 fixed (help.yml
      quote bug → /help Features topic; perf assertion now median-based).
- [x] B. /vault (9 slots, anywhere, not in combat): `Vault.java`, `qol/test_vault.py` 7/7 (death, restart, kick and
      death with the vault open, open/close spam, combat lock incl. closing on a hit, own vault only, hint; ledger
      throughout; mutation-checked).
- [x] C. /trade <player> (anywhere, shared GUI, ready + countdown): `Trade.java`, `core/TradeFlow` (property-tested:
      never executes twice or without a full quiet countdown), `qol/test_trade.py` 6/6 with two real players (full trade,
      change mid-countdown, close/kick/death return, read-only mirror, busy/expired/self, hint); mutation-checked.
      B + C deployed 2026-12-05 (regression 130/131 before, the 1 = perf assertion made median-based).
- [x] E. Client: V-Sync forced (pacer + option reset on every screen change), sprint Ctrl → R once per browser,
      late pointer-lock grant dropped (real race, SDLBrowser edit + SmpLock). Leave-page prompt + fullscreen keyboard
      lock turned out to be upstream features already: kept, now guarded by tests. `test_client_qol.py` 4/4 (options
      tests failed on the old build) + 2 in-world tests in `test_server_flows.py` (12/12 together).
- [x] F. Seed protection: `./ops.sh seeds` (secret SMP_SEED + 20 structure salts → private .env, fills only empty),
      spigot.yml `${CFG_SEED_*}` (compose passes them, vanilla fallback for dev/test), Paper random feature seeds,
      `phase season` refuses without them. `test_configs.py` (wiring + ops.sh run on a scratch .env, guard
      mutation-checked). **Owner: the 2026-12-03 `world` predates the salts → `./ops.sh wipe` before `phase season`.**
- [x] D. /image <url> [auto | w h]: `ImageMaps.java` + core ImageSafety/ImageFit/Dither/HttpLite (`ImageCoreTest`
      12 tests: URL rules, private/special IPv4/IPv6 incl. mapped/NAT64/6to4/Teredo, dithering, HTTP parsing + caps).
      Pinned-address fetch (DNS once, every address public, TLS host check), redirects re-checked, 5 MB / 4096² (header
      checked before decoding) / 10 s caps, 1 per player + 2 total at once, 30 s cooldown; pays only when hung.
      `qol/test_image.py` 20/20 (2×2 + auto 4×2 + glow frames, refusals take nothing, items gone mid-download,
      overlap, busy/cooldown, restart, console delete, hint, off-world); mutation: 20/20 fail with image off.
- [x] G. Anti-lag + anti-nuisance: Paper/Spigot tuning (Alternate Current, optimize-explosions, save limits, merge
      radius, hopper move event off), `SeasonGuard.java` (farm limits, entity caps, loose redstone throttle, one wither
      per player, chat/command/sign/book caps, owner notes → bot "admin" event → Discord DM if DISCORD_OWNER_ID),
      `LagWatch.java` + core LagPolicy (alert + dynamic view distance). `GuardCoreTest`, bot tests,
      `qol/test_guard.py` 7/7 (breeding, cap, runaway vs slow clock, second wither, chat flood, 60-page book via the
      real book screen, lag feed → view 4→2→4 + note); mutation: guard off → 6 fail, lag-watch off → 1 fails.
- [x] H. Season end: `Museum.java` (auto after the last day / SMP_MUSEUM=on via `./ops.sh phase museum`): adventure,
      nothing changes, containers read-only, /trade /image /vault closed, chat + warps stay; `./ops.sh archive` →
      tools/archive_world.py → /var/www/mc/download (root script) behind nginx `/download/` + auth. `qol/test_museum.py`
      6/6 (in survival: break/place, chest read-only, drop/pickup/bucket, armor stand/fall/TNT, adventure+chat+closed
      commands, archive contents); mutation (SMP_MUSEUM=off) caught.
      **Owner: re-run deploy/homelab-root.sh (download dir + nginx /download/); optional DISCORD_OWNER_ID in .env.**
      E–H deployed 2026-12-05 by Claude: client pushed (push-client), smp recreated (`up -d smp`), secret seeds
      generated on the homelab (spigot.yml shows the secret salts), Paper tuning live, perms re-run, 0 errors.
      Regression before: 155/156 → the 1 (veinminer starving) was the wither test leaving the world on peaceful;
      fixed, guard + veinminer 21/21. Bot rebuilt (Claude, allow rule), owner ID set via `./ops.sh owner`, test DM
      sent OK; root script re-run by the owner (/var/www/mc/download + nginx /download/ live, 302 to login without a
      session). **Owner still: `./ops.sh wipe` before `./ops.sh phase season`.**

**Done: season QoL batch 1 (docs/QOL-PLAN.md)**

- [x] 0. Discovery rule recorded (DECISIONS, CLAUDE.md)
- [x] 1. Test harness (`client/test/qol_fixtures.py`, suite `client/test/qol/`, self-tests 10/10): fresh survival
      `qolworld` per run, 3 browser players, console test hooks (smp-polish `TestHooks`, SMP_POLISH_TEST=1 only;
      a prod-mode test proves they're absent), scenario builder, test clock, item ledger, brand checker (Messenger
      SMPMSG log), driver (aim from the eyes, mine, sneak, use, exact GUI slot clicks), JaCoCo ≥90% gate on core/.
- [x] 2. Features, tests first, each with its hint (each: unit + e2e + exploit cases + mutation check):
  - [x] crops (`Crops.java`, `core/CropRules`; `qol/test_crops.py` 12/12; mutation-checked)
  - [x] AFK + sleep (`Afk.java`, `core/AfkTracker`, `core/SleepMath`; `qol/test_afk_sleep.py` 10/10 incl. real beds:
        with 1 of 3 AFK at 100%, 1 awake sleeper doesn't skip, 2 do; mutation-checked)
  - [x] veinminer (`Veinminer.java`, `core/Vein`; `qol/test_veinminer.py` 14/14; every block via Player#breakBlock =
        hand-mining cost/yield; mutation-checked). Full QoL suite so far: 47/47 in one run.
  - [x] sorting (`Sorting.java`, `core/Sorter` property-tested; gesture = right-click an empty slot with an empty
        cursor, verified in the real client; `qol/test_sorting.py` 12/12 incl. 2nd viewer + hopper ledger; mutation-checked)
  - [x] graves + death coordinates (`Graves.java`, `core/GraveRules`; `qol/test_graves.py` 12/12: two looters, put-in
        attempts, TNT/creeper/piston/fluids, unloaded-chunk expiry, void + lava deaths, keep_inventory/totem, restart;
        mutation-checked incl. `graves.indestructible`)
  - [x] secret warps (`Warps.java`, `core/WarpCodes`, `core/Throttle`; `qol/test_warps.py` 9/9: leaks (other chat,
        tab-complete, Discord, /help), guess limit, unsafe landings, relog cooldown, riding/pearl/nether, max 3, and the
        full player command tree = vanilla + /flair /stats /warp with prod's LuckPerms negations; mutation-checked)
  - [x] welcome line (once, chat), /help preamble, map link in the pause menu (owner OK'd keeping both links)
  - [x] map (squaremap 1.4.4 pinned; `qol/test_map.py` 4/4: served + branded title, NO player names anywhere (found +
        fixed: squaremap lists online players even with the tracker off → smp-polish hides everyone on join, nginx
        stubs players.json), /squaremap hidden (found + fixed: cloud commands bypass hide-commands → removed from the
        tree in PlayerCommandSendEvent); nginx part checked on the homelab: DEPLOY.md § 6; mutation-checked)
  - [x] performance (`qol/test_zy_perf.py`): found + fixed a 64-block vein = ~100 ms tick even on this PC → vein breaks
        now spread over ticks with a 2 ms/tick budget; double-chest sort < 3 ms
- [x] 3. Deployed 2026-12-05: smp-polish + squaremap live, `./ops.sh perms` re-run (squaremap.*), nginx /map/ installed.
      Live checks: /map/, /map/tiles/players.json, favicon → 302 to login without a session (players.json first
      answered 200: nginx `return` runs before auth_request; fixed with a named location); map port 127.0.0.1 only;
      squaremap players list empty; test-phase worlds unmapped (worlds: []), title branded; no test hooks in prod.
      QoL features only act in the season worlds, so the test plot is unchanged until `./ops.sh phase season`.

**Next, in order**
1. Friends test in their own browsers (Chromium/Safari, no Firefox), ideally one on mobile data. Watch
   `./ops.sh logs gateway smp bot`.
2. `/mspt` via `./ops.sh console` with a few players on (the homelab CPU is weak; lower view/simulation distance if needed).
   Command audit done (S5): non-op tree = vanilla + /flair /stats; /lp, /help plugin list, /server, /velocity were leaking
   and are fixed (hide-commands, smp/config/help.yml, smp-return denies velocity.command.*).
3. Confirm the first live transmission post: `./ops.sh logs bot`.
4. ~2 months out, season: `./ops.sh wipe` (old `world`), optional SMP_SEED, `./ops.sh phase season`, `./ops.sh map-render` after pregen, decide on test-phase
   flairs, `./ops.sh pregen 5000` days before launch. Remove the teaser's SIGNAL TEST panel; launch switch: the Worker
   becomes the entry page → play.smp.cuzzilla.fun:8443. Season start is set in the private polish file.
5. Optional: inside-joke milestone lines (`smp/private/polish.yml`); NanoLimbo waiting-room text in the brand voice.

**Gotchas**
- `~/webcraft-build/site` is currently the PRODUCTION build (real packs). The client lockdown tests need the test-pack
  build: `PACKS_DIR=~/smp/client/test/packs client/build.sh` before `pytest` (test_polish/test_server_flows run either way).
- 26.x gamerules are snake_case (`advance_time`, `spawn_mobs`, …). `rcon()` in ops.sh sends one command per argument.
- Restarting `smp` kicks everyone for ~30 s; restarting `velocity` kicks everyone. Check `rcon-cli list` first.
- The homelab's `/` is small (Docker images live there): world + backups go on the data disk.
- Never write the homelab's LAN address/user/other services, player data, the season date, the Discord server's name or
  the bridge channel ID into tracked files (public repo). Run `cd teaser && npm test` (leak scan of the current tree) before pushing.
Handy: teaser preview `cd teaser && npm run preview` (TEASER_NOW=<iso> fakes the clock); redeploy `npm run deploy`.
Manual game test stack: `cd client/test && .venv/bin/python stack.py` → http://127.0.0.1:8770/dev-login.

**Session log (short)**
- S1-2 (2026-12-02/03): plan, gateway, stack, client build + lockdown, teaser live, public repo.
- S3 (2026-12-03): branding, smp-polish, homelab deploy, test phase.
- S5 (2026-12-04): season length set (private file); command audit + fixes (/lp, /help, Velocity /server).
- S4 (2026-12-04): Discord creds fixed (`./ops.sh discord`), first real login; fixes: /var/www/mc/game perms, Paper
  configs nested too deep (COPY_CONFIG_DEST=/data). Then TestGuard, Discord bot, flair in the bridge, smp-return.

_Last updated: 2026-12-04 session 5_

## Phase 0: Planning ✅
- [x] Viability research (webcraft chosen, see DECISIONS.md)
- [x] Architecture + network design around the ISP blocking 80/443
- [x] Project directory created

## Phase 1: Owner prerequisites (see SETUP.md) ✅
- [x] SSH access to the homelab + Docker/CPU/RAM/nginx info
- [x] Domain: smp.cuzzilla.fun + play.smp.cuzzilla.fun; dynamic home IP, DNS kept current by the owner's own script on the homelab
- [x] Router: forward TCP 8443 → homelab (mobile-data check: Next step 1)
- [x] Cloudflare API token (Zone.DNS:Edit, single zone)
- [x] Discord application + bot invited to the server; client ID/secret, bot token, guild ID
- [x] 26.3 game files on this PC (Prism Launcher instead of the official launcher)

## Phase 2: Gateway (`gateway/`) ✅
- [x] Discord OAuth login + membership check (bot token, optional role) + signed cookie sessions
- [x] Username sanitiser + SQLite binding (locked, case-insensitive unique) + admin CLI (`python -m smpgate.cli`)
- [x] `/_auth` for nginx auth_request (204 + `X-SMP-Player`, else 401)
- [x] `/connect` WS↔TCP bridge: Origin check, Eaglercraft-probe close → raw mode, handshake host rewrite,
      Login Start name/UUID rewrite, PROXY v2 header
- [x] Periodic revocation (leavers/banned are kicked within RECHECK_SECONDS)
- [x] pytest: 41 tests incl. end-to-end with fake Discord + fake Velocity (`cd gateway && .venv/bin/python -m pytest`)
- [x] Verify the Login Start layout against a real 26.3 client (assumed unchanged since 1.20.2: String name + UUID;
      the gateway fails closed with "unexpected login start layout" if it differs)
- [x] Docker image build (on the homelab)

## Phase 3: Server stack ✅
- [x] docker-compose.yml: gateway (127.0.0.1:8765), velocity (itzg/mc-proxy), smp (itzg Paper 26.3),
      limbo (NanoLimbo v1.14.0 image), backup (itzg/mc-backup every 6h, 5-day prune)
- [x] Forwarding secret via compose secret `secrets/forwarding.secret` → Velocity file, Paper `CFG_FORWARDING_SECRET_FILE`, NanoLimbo `@file`
- [x] velocity.toml: offline, modern fwd, haproxy-protocol, try smp→limbo, failover on, announce-proxy-commands=false, kick-existing-players
- [x] Paper partial configs (smp/config/): velocity fwd, anti-xray mode 2 (overworld + nether ores), vanilla-parity unsupported-settings; spigot send-namespaced=false
- [x] Plugins via MODRINTH_PROJECTS: luckperms, chunky (both have 26.3 builds as of 2026-12-03)
- [x] ops.sh: init, perms (LuckPerms negations), pregen, players, backup, logs, console, wipe, push-client
- [x] nginx/mc.conf (8443, auth_request on /game/, gzip_static, WS /connect)
- [x] docs/DEPLOY.md runbook + troubleshooting map
- [x] First real `docker compose up` on homelab
- [x] Command audit as non-op (S5, local stack with prod's plugin jars + `ops.sh perms`; regression test in test_polish)
- [ ] Chunky pre-generation (season world, days before launch)

## Phase 4: Client ✅
- [x] Build webcraft @ 50c8314 on this PC (JDK 17 + 25)
- [x] Disable the update checker (gateway adds `&noupdate=1`)
- [x] Source cloned at `~/webcraft-build` @ 50c8314
- [x] JDKs/deps installed; 26.3 via Prism launched once; missing lwjgl-freetype 3.4.3 supplied
- [x] Fixed missing npm (nodejs/npm installed)
- [x] Fixed TeaVM annotations crash (`client/fix_teavm.py`)
- [x] **Client built** (2026-12-03): `~/webcraft-build/site`, 530 MB on disk (472 MB is lazily-loaded
      sounds/languages in objects/), engine 34.9 MB → 6.8–7.3 MB compressed (.br/.zst/.gz siblings shipped)
- [x] Local smoke test (superseded by the Playwright suite in client/test)
- [ ] Optional: WebGPU shaders need `naga` (build said "no WebGPU shaders"; WebGL2 is the default and works)
- [x] Deploy `site/` to homelab `/var/www/mc/game/`

## Phase 4b: Client lockdown (plan: docs/CLIENT-LOCKDOWN-PLAN.md) ✅
Owner decisions: client-side lockdown only (no anticheat); curated shader/resource packs only; mod system OFF
(real perf mods can't run in webcraft's translator; built-in optimisations are the "performance mods").
- [x] 1. build.sh restructure: pin reset (`WEBCRAFT_COMMIT`), apply_smp.py, post_stage.py
- [x] 2. Screen gate (Gui.webScreenFilter → SmpLock.filter) + SmpScreen (Reconnect/Options, auto-retry backoff)
- [x] 3. Mods off; profile/relays/LAN/skins off; integrated-server worker off; debug globals off
- [x] 4. smp-guard.js (URL params stripped, server frozen to own origin, LS purge, drop block, file-input killer),
      updater + upstream links removed, translator/Modrinth/updater files deleted from site
- [x] 5. Curated packs: SmpPacks.sync at boot (purge non-manifest, install from site/smp-packs), shader gating
- [x] 6a. Playwright suite part A (no server): **10/10 passing** (`client/test`, run per UPSTREAM.md)
- [x] 6b. CSP (nginx/smp-csp.conf, included in mc.conf; needs 'unsafe-eval' for TeaVM runtime)
- [x] 7. Gateway redirects to plain /game/; client/UPSTREAM.md
- [x] 6c. Part B with a real local stack (client/test/stack.py: discord stub → gateway → Velocity 4.3.2-SNAPSHOT
      → Paper 26.3 #273 + NanoLimbo 1.14.0): join with forced name, Pause→Disconnect (no auto-reconnect),
      Discord leave → kicked + can't rejoin, proxy down → auto-reconnect, Paper stop → limbo. **Full suite 15/15.**
      Confirmed for production: Velocity 4.3.2-SNAPSHOT + Paper 26.3 + NanoLimbo 1.14.0 all work with webcraft 26.3,
      and the gateway name rewrite works. Paper 26.3 enables the whitelist by default → keep ENABLE_WHITELIST=FALSE.
- [x] Owner manual check #1 (2026-12-03): loads into world; Pause→Disconnect correct. Feedback implemented:
      no op for owner; Options "Online..." → replaced by "Skins..."; curated packs; skins.
- [x] Curated packs from Modrinth CDN, sha1-pinned (client/packs.json): shaders Complementary Reimagined,
      MakeUp Ultra Fast, Miniature (Photon dropped: fails in webcraft); resource packs Fast Better Grass, Better
      Leaves, Default Dark Mode, Faithful 32x. Check with client/test/check_packs.py.
- [x] Skins: Options → Skins… (per-browser PNG library, Wear uploads to gateway /skin, everyone loads /skins/<uuid>)
- [x] Suite: 18/18 (incl. Modrinth download + tamper rejection, skin upload → client applies it)
- [x] Owner manual check #2 (2026-12-03): skin added + worn, shader pack and resource pack tested, all fine.
- [x] PRODUCTION build: `client/build.sh` WITHOUT PACKS_DIR (uses client/packs.json); test builds use PACKS_DIR

## Phase 5: nginx + TLS (launch switch open)
- [x] certbot DNS-01 cert for `play.smp.cuzzilla.fun` (auto-renew)
- [x] install nginx/mc.conf
- [ ] Launch: smp.cuzzilla.fun Worker sends players to `https://play.smp.cuzzilla.fun:8443/` (replaces the mc. Redirect Rule; mc. is the owner's)

## Phase 6: Verification (see PLAN.md § Verification)
- [ ] All 9 checks pass
- [ ] Every friend has tested in their own browser (Chromium/Safari, no Firefox)

## Phase 7: smp.cuzzilla.fun teaser + public repo (session 2) ✅
- [x] Teaser media downloaded into gitignored teaser/private/ (Discord links expired 2026-12-04)
- [x] Test stack deterministic (peaceful, player state reset per run)
- [x] docker-compose: SMP_VERSION variable, smp/plugins/ mount, persistent ./data/smp documented; MOTD smp.cuzzilla.fun
- [x] Public GitHub repo https://github.com/17122022117/smp.cuzzilla.fun (history rewritten to noreply, teaser README, topics)
- [x] Teaser Worker (teaser/): API + gated media + announcement-style page; 9/9 leak tests (`cd teaser && npm test`);
      visually checked desktop + phone; OG image
      Schedule FROZEN in teaser/private/ (schedule.json; dates in timeline.json)
- [x] **LIVE on https://smp.cuzzilla.fun** (2026-12-03). Verified live: only the owner reveal in /api/state, 27/27 media gated
      correctly, random /m/ guesses 404, CSP on. Redeploy: `cd teaser && npm run deploy` (wrangler logged in on this PC).
- [x] Renamed everything to smp.cuzzilla.fun (site, OG image, README, docs, MOTD, env/nginx templates, GitHub repo)
- [x] Owner approved the live site

## Phase 8: Branding (see docs/BRANDING.md)
- [x] Login/auth page + error pages in the smp.cuzzilla.fun look (`brand/`, gateway tests/test_pages.py)
- [x] Client: title/favicon/loading splash, SmpScreen wordmark, GitHub link via pause → Server Links (smp-polish) +
  client/test/test_branding.py + test_polish GitHub-link test
- [x] Server polish brainstorm with owner (decisions: docs/DECISIONS.md § Server polish)
- [x] smp-polish plugin (`smp/polish/`, Java 25/Gradle, 13 JUnit tests incl. MiniMessage check of every line): chat prefix+flair+hover, /flair, /stats, milestones,
  daily title, day counter, `%smppolish_*%` placeholders, hides /tab + /papi. Verified in the browser client (screenshots).
- [x] TAB 6.2.1 + PlaceholderAPI 2.12.3 pinned in compose + test stack; TAB config in `smp/plugins/TAB/`; e2e `client/test/test_polish.py`
- [x] Generic achievement-style lines as defaults (owner); season start confirmed, set in the private file
- [ ] Optional later: inside-joke overrides in gitignored `smp/private/polish.yml`
- [x] Homelab: `./ops.sh build-polish`, `smp/private/` copied, `./ops.sh perms` (command audit: Next step 2)
- [ ] Launch switch: smp.cuzzilla.fun Worker → launch page pointing to play.smp.cuzzilla.fun:8443

## Blockers / notes
- Nothing blocked. Open: friends' browser tests + /mspt under load (Next steps 1-2), launch switch (Phase 5).
