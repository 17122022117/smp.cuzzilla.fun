# Status
_Short current state, overwritten each session (not appended). The dated history is in docs/HISTORY.md (newest first);
why things are the way they are: docs/DECISIONS.md._

## NEXT SESSION
Where the work stands on 2027-01-01. Older "live" notes and decisions that used to sit here: HISTORY, 2026-12-30 "the status page was cleaned up".

**Live now: main 01790367** (client `hop-full-real`, wasm 067f6474, unchanged; plugin 2dc25e6d on the five Paper servers that are always up, and on Brawl and the plots). The last releases, newest first:
| When | What | Rollback (homelab) |
|---|---|---|
| 01-02 07:31-07:36 UTC | small plugin update: Save build button in the plot world, seats and the race hotbar items name the phone's / controller's button; the switch that keeps Brawl and the plots awake (off) | `smp/polish/build/rollback-30eed9cc.jar` over `smp/plugins/smp-polish.jar`, restart smp + museum, then `tools/race-move.sh sync <main> <second> --restart --go`; no data involved |
| 01-01 02:57 | update 2: drifting with up to 8 on one map, race menu gold/green, Practice tab, time limit for drift runs, Long Mile, scope fix, F11, controller cursor, KitPvP edge at a high ping, name servers for the containers + watchdog check, plots and Brawl start without the internet | the WHOLE repo to 1f3d16ed, not the jar alone (`rollback-e8fc9ae4.jar` doesn't know `race.tracks-off` and would open both long maps), client `week-release-real`; docker-compose.yml may stay. Drift run times get lost (never tried) |
| 12-31 22:57 | week release: Brawl and the plot world open, browse skins + schematics, cars in sync at a high ping, trades that survive a crash, shop and base fixes, KitPvP spawn edge, sound limiter, TV and menu fixes | HISTORY 12-31. One thing alone: `BRAWL_LIVE=0`, `PLOTS_LIVE=0`, `BROWSE_OUTSIDE=0`, `kitpvp.spawn-edge: false`. All of it: `rollback-2d96f82a.jar`, code from 4bd47cb8, client `tv-release5-real` |
| 12-31 13:08 | TVs, switched on (YouTube on a screen you build, five sizes); a raider can't squeeze into the base next door any more | `tvs.enabled: false` in the private polish.yml + restart of smp, on the new jar. Last resort: `rollback-9fcf6521.jar` + client `menu-prod` (that jar takes TVs for plain trapdoors) |
| 12-30 08:45 | racing server: Tab list, fixed view distance (the world vanished for a moment while driving), no server stop for drift cars | `rollback-1b3f3efc.jar` + compose and TAB config from 4d0b0e57, race recreated, no data involved |
| 12-30 06:45 | controllers and phones keep their frame rate, held buttons at the wheel, our picture on the reconnect screen | client `race-release8real`, no data involved |
| 12-29 20:55 | racing update: calmer cars with real gears, drift mode, new tracks, picture menus (main 9ec97b09) | all together: `rollback-c4d8a1f0.jar`, `~/rollback-racing/`, client `release5-prod` |
| 12-29 13:50 | base turrets (main c4d8a1f0) | `rollback-053f2c72.jar` + client `release4-prod`; no turret item may be placed on the old jar. In trouble: `bases.turret.enabled: false` + `/smppolish reload` |
| 12-29 10:50 | small server update 2 (raid digging speeds up after 90 s, wolves, bases.yml) | `rollback-01591e36.jar` |
| 12-29 09:50 | what players are doing shown live, base alarm, forced packs, 70 monsters | `rollback-5a8bcaa7.jar`, client `release3-prod`; alarms come down first |
| 12-28 13:35 | bases that protect + raids, lucky reel, animal stacking, plot server installed but closed | not a plain jar swap, see HISTORY 12-28 |
Jars are in `smp/polish/build/` there. Before any older rollback read that release's HISTORY entry.

**Second Discord server** (01-02, DECISIONS.md § A second Discord server): our half is live. Open: that server's own bot goes live, then test roles and chat
both ways, then `DISCORD_HOME_CHAT=0` + `docker compose up -d bot` once the owner says so.

**In work, in the order they go live. Every deploy needs the owner's own yes and nobody online:**
1. **Racing, the shooter, KitPvP, Brawl and the plots all run on the second computer** since 01-01 (done). Brawl and the plots can stay awake: the switch exists (`PLOTS_AWAKE`, `BRAWL_AWAKE`) and is off; it is turned on after an evening with players, with the owner's yes. `race/SECOND-COMPUTER.md`.
2. The world vanishes for a moment on the smp at nearly every change of the view distance: client fix on `client-view-keep`, goes out only once its memory limit is met (peak 700 MB on a PC). The racing server's fixed distance has no such problem.
3. Bayline, the second long drift map, stays closed (`race.tracks-off`): the owner chooses between a wider road and fewer cars.
4. Car sounds: `car-sound` (much less memory on phones), waits for the owner to listen.
Branches of the race work before the squash (`race-release*`, `drift-lazy`, `action-bar`, `links-gallery` and what sits on them) must never be pushed.

**After that:**

Being built side by side since 12-30 (each goes live alone, with the owner's yes):
| What | Branches | State 12-31 |
|---|---|---|
| World boss (engagement wave D) | local branches, see the notes | fight, model and sounds work on test servers; cost being measured again |
| Game console for the TV: docs/CONSOLE-PLAN.md, tank battle first; tried by the owner before anything is announced | `console`, `console-games`, `console-screen`, on top of the TVs | 42 of 44 server tests passed, both faults have a fix (not run); first client built |
| PvP (wave E): duels (in the live version, off until they are within their cost limits), hill, deathmatch killcam | `pvp-next`, `pvp-killcam` | killcam: aim fix not run yet |
| Car culture (wave F): speed traps, police chase, track of the week, night series; the counter store is live | `culture-races` on top of `drift-together` | traps and chase work, being measured |

Notes, tasks, who does what, the owner's decisions and the reviewers' open concerns are on the owner's PC, not in this repo: `../webcraft-sites/`
(`wave1-notes/approvals.md`, `wave1-notes/`, `teams/`, `skeptics/LOG.md`). Read those first when picking up any of this.

Not started:
- The rest of the engagement features, waves A-D: docs/ENGAGEMENT-PLAN.md, docs/ENGAGE-DESIGN.md on branch `engage-design`. The owner wants all of them, before the season where possible.

**Owner decisions that hold until they say otherwise:**
- Drift handling: the MIX stays, but "it'll probably have to be changed later", so keep its values in one config place. Acceleration: CALM on the smp and in racing.
- SMP cars: gears, softer fade to top speed, handbrake halfway (2.5); no race speed, no slipstream; fuel and tyre wear stay.
- Medal times are a first guess and are changed on the running server (race/README.md).
- TVs: YouTube only; Twitch refuses pages on our port.

**To watch or check:** Brawl, the plot world and the Browse pages on the live server with a real login (12-31 only their start, logs and tests were checked): the Tab list and names over heads, a round with several people, a skin "By name"; the first raids against turrets; `paper playermobcaps <name>` ends in /70 with somebody online; after the first real races: could people get past when
close, did leading feel pointless; two players at 250+ ping.

**Known and open:**
- TVs: not tried on a real phone or between two PCs over the internet yet.
- With Brawl and the plots both awake the homelab has about 2.8 GB of memory left (measured 12-31); below 2.5 GB a sleeping server doesn't start.
- Phone: the pickup feed lies partly under the jump and use buttons. LOW AMMO, click-to-play and the schematic arrow share one spot.
- The world map can lose its last change at an F5 within seconds of it (1 of 48 rounds on a busy PC); the game reads the spot again later.
- A driver dropped out of a race once in a test, cause unknown; `drift-together` logs the reason from then on. A car one lap down can finish a lap early in a rare case.
- One client NullPointerException when switching servers from the wheel, seen once. No recovery from a lost GPU context upstream.
- Known red: `test_cars_lean` (the car lands on its wheels instead of leaning; cause not looked for).
- The jar's md5 differs between machines because of the compression: compare the contents (names, CRC, size).
- The headless TEST browser makes 100,000+ mouse moves a second while the mouse is locked, also on a blank page; its memory ran away twice. A real Chromium window makes none.

**How to work:** heavy jobs (gradle, client builds, browser tests) go through `tools/heavy.sh` (first come, first served; `--build` = one client build at a time);
slow suite: `tools/build-sites.sh`, then `tools/test-all.sh --slow`.

## Owner to-do / to-try (tick when confirmed)
All of this is live by now, whatever the old wording says; none of it is urgent.
- [ ] Bolt-action rifles (Kar98, M700): your own arm and hand come right up to the camera while working the bolt and reloading. Owner 12-22: "cool", kept as is; look at it in game and say what you think.
- [ ] **On the test plot:** lucky block spins incl. traps, a mailbox to a friend,
      `/gamemode survival` for gun repair, attachment half-back and frags, `/gamemode creative` back, a thermal sight at night.
- [ ] **12-22 now live** (with the 12-21 list below): 1) first visit on a fresh browser waits for the gun pack; 2) Gunsmith's
      Bench: craft a tier-1 gun, repair one; 3) a lucky block (recipe in the recipe book), a few spins; 4) mailbox: post to a
      friend, they get a ping (and on login); 5) two hand radios on one channel, push-to-talk + the crackle, walk past 24
      blocks; 6) a thermal sight at night; 7) deathmatch: join, touch nothing (no auto-deploy), DEPLOY, rejoin (one-line
      welcome), Esc → Server Links → back to the smp; 8) chat on kitpvp/deathmatch/Season 0 shows on the smp + Discord;
      9) iPhone: a few minutes with guns + radio; 10) Kar98 bolt arm close to the camera: your verdict.
- [ ] **12-21** (scopes, actions, fixes): 1) a scoped gun at the hip: the spot under the crosshair is in
      the middle of the glass; 2) aim in/out, reload, run with a few scopes, red dots stay on the sight; 3) HAMR/Vudu: Z
      switches sights; 4) remove an attachment in survival: half the materials back; 5) shoot while running, reload while
      running; 6) deathmatch: a round to the end (10 s results), change the loadout after dying; 7) a frag right next to
      someone at full health kills; 8) push-to-talk with the inventory open; 9) elytra + chestplate at a smithing table,
      split at a grindstone; 10) a scope on the phone still runs smoothly
- [x] 12-15 new food bar look: saturation = gold outlines hugging the drumsticks (owner 12-16 on phone: "way better")
- [x] 12-15 iPhone (owner, 2026-12-15): loads fast, guns work as on PC (incl. the first-visit gun pack). Still worth
      noticing in longer play: does Safari ever reload the page ("a problem repeatedly occurred") after ~10 min of
      switching guns + attachments?
- [ ] 12-15 owner test fixes: recoil +30 % (feel right?), scope at the hip is see-through, no LOW AMMO on RPG/M320
      and their rounds explode on walls/floors, MK14 / AA-12 / UMP / Uzi reload sounds, a gun won't go in the off-hand
- [ ] 12-15 silencers: fit one (compass → Attachments → Muzzle) and fire: quieter suppressed shot, no flash; a friend
      ~30+ blocks away hears nothing
- [ ] 12-15 round 4 fixes: throw a grenade on the ground: big can + blinking light? Attachment menu icons custom now?
- [ ] 12-15 fps round 4: compass → Attachments buttons → put an ACOG / red dot / silencer / grip / long mag on your gun,
      aim through the ACOG (sniper-style view), G switches auto/single
- [ ] 12-15 fps round 3: grenades (right-click; frag never breaks blocks, look away from a flashbang), Kar98 / M870 bolt +
      pump, shotgun reload round by round (fire to stop it), shells flying out, bullets whizzing past your head, the
      view kick on shots; others see your gun in your hands
- [ ] 12-14 fps deathmatch round 2: gunshots + reload sounds now play; kar98 / Rhino / FAL no longer re-draw; compass
      loadout (right after spawning = at once, later = next spawn); the pack-reload screen in our colours
- [ ] 12-13 phone: clear the site's data once → the voice choice; the Screenshot button; type `/ms` in chat → suggestion chips
- [ ] 12-13 a 1v1 (victims lift again with 1.8 knockback), a bow boost, an elevator column that includes a friend's elevator
- [ ] 12-13 #general while someone is in game: a reply, a `||spoiler||`, a forward; `/online` while someone is in the arena
- [ ] 12-10 /help; craft a hang glider + elevators; sit on stairs; a torch in a cave (with/without Complementary); upload a
      .litematic in Options › SMP Settings › Schematics…
- [ ] 12-10 reload the page, MakeUp on, mace kit (enchant shimmer under shader packs)
- [ ] 12-10 the season-end preview (docs/FINALE.local.md); `/smppolish drop now` near you, then `/smppolish drop cancel`;
      voice in a cave / underwater / behind a wall with a friend
- [ ] 12-09 a friend on Brave (Esc, rejoin); craft + place a chunk loader; kitpvp kills counting
- [ ] 12-09 **KitPvP: mark the spawn platform's corners** (`/kitpvp zone pos1` + `pos2`); the live arena still uses the r=9 circle
- [ ] 12-05 voice test with a friend; the bot role's "Mention @everyone" permission in the bot channel (launch ping); see a
      live SMP → Season 0 tab swap once (velocity log "replaced by a new tab")
- [ ] Friends test in their own browsers (Chromium/Safari, no Firefox), one on mobile data; `/mspt` with a few players on

## Live now (details: DECISIONS.md section, plan doc, tests)
| Feature | Where | Doc | Tests |
|---|---|---|---|
| Discord login → browser client → auto-join, offline-mode identity | gateway, nginx, client | PLAN.md, DECISIONS | gateway/tests, client/test/test_lockdown.py |
| Client lockdown, branding, packs, skins, voice (proximity, acoustics) | client | CLIENT-LOCKDOWN-PLAN, QOL3-PLAN | test_lockdown/branding, qol/test_voice.py |
| Touch + controller (phone voice choice, chat suggestions, screenshot) | client | TOUCH-GAMEPAD-PLAN | test_touch_fingers.py, qol/test_touch_*.py, cars/test_touch.py, qol/test_gamepad.py |
| Minimap, world map (J), waypoints, zoom, look-at, food bar, chat heads | client | DECISIONS § Client mods round | qol/test_client_mods.py |
| QoL batches 1-3 (graves, vein mine, crops, sorting, vaults, warps, /image, trade, AFK…) | smp | QOL-PLAN, QOL2-PLAN, QOL3-PLAN | qol/ |
| Mod-style pack (sit, gliders, elevators, dynamic lights, schematics…) | smp + client | DECISIONS § Mod-style gameplay pack | qol/test_mods*.py |
| 1.8 combat | smp, kitpvp, museum, client | COMBAT-PLAN | qol/test_combat.py, CombatMathTest |
| Signal Drops, season-end surprise | smp, bot | DECISIONS, FINALE.local.md | qol/test_signal_drops.py, test_finale.py |
| KitPvP arena, Season 0 museum | kitpvp, museum | KITPVP-PLAN, QOL3-PLAN | qol/test_kitpvp.py, test_season0.py |
| Discord bot (bridge on all servers, recaps, drops, gallery, slash commands) | bot | DECISIONS | bot/tests |
| Gallery, schematics uploads, stats page | gateway | DECISIONS § Member uploads | gateway/tests |
| Launch automation, watchdog + outside heartbeat, backups + restore drill | homelab | LAUNCH-PLAN, DEPLOY § 7 | test_launch.py, test_watchdog.py |
| Guns on the smp, deathmatch server | smp, fps, client | GUNS-PLAN, fps/README.md | qol/test_guns*.py, test_gunsmith.py, test_attachments.py, test_fps*.py |
| Cars on the smp (fuel, repairs, gears) | smp, client | CARS-PLAN, GEARBOX-PLAN | cars/, qol/test_cars*.py, test_gearbox.py |
| Racing server: races, time trials, drift, picture menus | race, client | race/README.md, RACING-PLAN, DRIFT-PLAN | qol/test_race*.py, test_drift*.py |
| Friends, bases with raids, alarm, Signal Jammer, turrets | smp, client, bot | FRIENDS-BASES-PLAN, BASE-PROTECTION, BASE-TURRETS | qol/test_friends*.py, test_bases*.py |
| Chest shops, mailboxes, hand radios, animal stacking | smp, client | CHEST-SHOPS-PLAN, QOL4-PLAN | qol/test_shops*.py and neighbours |
| Brawl (up to four) | brawl, client | brawl/README.md, BRAWL-PLAN | test_brawl_*.py |
| Plot world: own plot, WorldEdit, saving builds | plots, client | plots/README.md, PLOTWORLD-PLAN | test_plots_*.py |
| Browse skins and schematics | gateway, client | BROWSE-PLAN | gateway/tests/test_browse*.py, qol/test_browse*.py |
| Lucky blocks with the reel | smp, client | LUCKY-PLAN | qol/test_lucky*.py, test_reel*.py |
| What players are doing, shown live (typing, inventory, AFK) | smp, client | DECISIONS | qol/test_activity*.py |
| Teaser site | Cloudflare Worker | teaser/README.md | `cd teaser && npm test` |

## Launch checklist
- [ ] Version freshness ~1 week before launch (Paper / webcraft / Velocity): `python3 tools/versions.py`; webcraft review
      notes in client/UPSTREAM.md
- [ ] Launch automation scheduled (`./ops.sh launch-plan`, `launch-status`): it wipes the test data, archives the gallery,
      switches to the season world, pregenerates, opens the gate at T0 (docs/LAUNCH-PLAN.md)
- [ ] Remove the teaser's SIGNAL TEST panel; launch switch: the smp.cuzzilla.fun Worker → `https://play.smp.cuzzilla.fun:8443/`
- [ ] PLAN.md § Verification: all 9 checks
- [ ] Optional: inside-joke lines in `smp/private/polish.yml`; NanoLimbo waiting-room text in the brand voice

## Gotchas
- `<workdir>/webcraft-build/site` (workdir = the main checkout's parent, `tools/workdir.sh`) holds whichever build ran last. The production build is `client/build.sh` WITHOUT PACKS_DIR;
  the lockdown/QoL e2e need `PACKS_DIR=$PWD/client/test/packs client/build.sh`. Rebuild production before `push-client`.
- 26.x gamerules are snake_case (`advance_time`, `spawn_mobs`, …). `rcon()` in ops.sh sends one command per argument.
- Restarting `smp` kicks everyone for ~30 s; restarting `velocity` kicks everyone. Check `rcon-cli list` first.
- The homelab's `/` is small (Docker images live there): world + backups go on the data disk.
- Never write the homelab's LAN address/user/other services, player data, the season date, the Discord server's name or
  the bridge channel ID into tracked files (public repo). The pre-push hook scans pushes (leak patterns + player names).
- Handy: teaser preview `cd teaser && npm run preview` (TEASER_NOW=<iso> fakes the clock); redeploy `npm run deploy`.
  Manual game test stack: `cd client/test && .venv/bin/python stack.py` → http://127.0.0.1:8770/dev-login.
