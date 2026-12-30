# Status
_Short current state, overwritten each session (not appended). The dated history is in docs/HISTORY.md (newest first);
why things are the way they are: docs/DECISIONS.md._

## NEXT SESSION
Where the work stands on 2026-12-30. Older "live" notes and decisions that used to sit here: HISTORY, 2026-12-30 "the status page was cleaned up".

**Live now: main f2aab076** (client `menu-prod`, wasm 0c884e5b; plugin 9fcf6521 on the five Paper servers). The last releases, newest first:
| When | What | Rollback (homelab) |
|---|---|---|
| 12-30 08:45 | racing server: Tab list, fixed view distance (the world vanished for a moment while driving), no server stop for drift cars | `rollback-1b3f3efc.jar` + compose and TAB config from 4d0b0e57, race recreated, no data involved |
| 12-30 06:45 | controllers and phones keep their frame rate, held buttons at the wheel, our picture on the reconnect screen | client `race-release8real`, no data involved |
| 12-29 20:55 | racing update: calmer cars with real gears, drift mode, new tracks, picture menus (main 9ec97b09) | all together: `rollback-c4d8a1f0.jar`, `~/rollback-racing/`, client `release5-prod` |
| 12-29 13:50 | base turrets (main c4d8a1f0) | `rollback-053f2c72.jar` + client `release4-prod`; no turret item may be placed on the old jar. In trouble: `bases.turret.enabled: false` + `/smppolish reload` |
| 12-29 10:50 | small server update 2 (raid digging speeds up after 90 s, wolves, bases.yml) | `rollback-01591e36.jar` |
| 12-29 09:50 | what players are doing shown live, base alarm, forced packs, 70 monsters | `rollback-5a8bcaa7.jar`, client `release3-prod`; alarms come down first |
| 12-28 13:35 | bases that protect + raids, lucky reel, animal stacking, plot server installed but closed | not a plain jar swap, see HISTORY 12-28 |
Jars are in `smp/polish/build/` there. Before any older rollback read that release's HISTORY entry.

**In work, in the order they go live. Every deploy needs the owner's own yes and nobody online:**
1. `tv-release-merge2`: TVs (docs/TV-PLAN.md). YouTube only, five sizes, everybody sees the same moment; 3 per player; the builder decides whether viewers may vote to skip. Off until `tvs.enabled: true` (needs a restart); help.yml goes
   up with the switch; nginx must be synced or every TV stays black. Waits for (12-30 evening): blocks left behind beside power (fix tested, not committed), the server cost (over its limits),
   and a season night measured again with and without TVs: the earlier measurements were too low.
2. `drift-together`: drifting with up to 8 on one map (cars pass through each other), race menu with gold = with others and green = solo (look approved by the owner),
   a Practice tab, The Lot also with others without records, a time limit for drift runs, places at a photo finish only once they are certain.
   Goes live together with 3, as one release.
3. `drift-highway`: two long drift maps, a straight one and a coast road (Long Mile and Bayline, names final). Left out for easy points: Cagouille on both, Hippo and Diplomat Estate on Bayline.
   Only Long Mile goes out for now. Bayline is closed by config (`race.tracks-off`): too few cars passed its test drives; the owner chooses between a wider road and fewer cars.
4. `car-lag`: other cars are always drawn where they are now, instead of switching between past and present (seen as "boosting" at 250-300 ping).
Also: the world vanishes for a moment on the smp too, at nearly every change of the view distance (19 times in 15 min in a test, never at a fixed distance): client fix on `client-view-keep`,
proven standing still (0 of 1,973 frames without ground, before 197 of 1,967), but it holds far more graphics memory after
travelling (PC 699 MB against 251, 12-30): not going out until that is solved. Today's client levels off at the racing server's fixed distance: no live problem there.
Car sounds: `car-sound` (much less memory on phones; a car that ran for long no longer comes back silent), a small client release of its own after the TVs, not measured in the game yet.
Branches of the race work before the squash (`race-release*`, `drift-lazy`, `action-bar`, `links-gallery` and what sits on them) must never be pushed.

**After that:**

Being built side by side since 12-30 (each goes live alone, with the owner's yes):
| What | Branches | State 12-30, 18:08 |
|---|---|---|
| Brawl: remake of SethBling's 1.4.7 Super Craft Bros map as its own mode; the map files never go into this repo | `brawl`, `brawl-arenas`, `brawl-player` | arenas, items and fighters done; 200 rounds in a row, phone and controller tests and a test evening come next |
| World boss (engagement wave D) | local branches, see the notes | fight, model and sounds work on test servers; cost being measured again |
| Browse skins and schematics: docs/BROWSE-PLAN.md | `browse`, `browse-schem` | both screens work in the client on PC and phone size; five timing tests open |
| Game console for the TV: docs/CONSOLE-PLAN.md, tank battle first; tried by the owner before anything is announced | `console`, `console-games`, `console-screen`, on top of the TVs | 42 of 44 server tests passed, both faults have a fix (not run); first client built |
| PvP (wave E): KitPvP spawn-edge bug, duels and more; deathmatch killcam | `pvp`, `pvp-killcam` | `pvp` (spawn edge, duels) ready to merge after the TVs; killcam being built and measured |
| Car culture (wave F): counter store, speed traps, km, deliveries; chase races, track of the week, night series | `culture`; `culture-races` on top of `drift-together` | counter store ready to merge after the TVs; traps and chase work, being measured |

Notes, tasks, who does what, the owner's decisions and the reviewers' open concerns are on the owner's PC, not in this repo: `../webcraft-sites/`
(`wave1-notes/approvals.md`, `wave1-notes/`, `teams/`, `skeptics/LOG.md`). Read those first when picking up any of this.

Not started:
- The rest of the engagement features, waves A-D: docs/ENGAGEMENT-PLAN.md, docs/ENGAGE-DESIGN.md on branch `engage-design`. The owner wants all of them, before the season where possible.
- Plot server: installed, closed until `PLOTS_LIVE=1`; first `./ops.sh plots-measure` with the owner's yes (plots/README.md "Order:").

**Owner decisions that hold until they say otherwise:**
- Drift handling: the MIX stays, but "it'll probably have to be changed later", so keep its values in one config place. Acceleration: CALM on the smp and in racing.
- SMP cars: gears, softer fade to top speed, handbrake halfway (2.5); no race speed, no slipstream; fuel and tyre wear stay.
- Medal times are a first guess and are changed on the running server (race/README.md).
- TVs: YouTube only; Twitch refuses pages on our port.

**To watch or check:** the first raids against turrets; `paper playermobcaps <name>` ends in /70 with somebody online; after the first real races: could people get past when
close, did leading feel pointless; two players at 250+ ping.

**Known and open:**
- Raids: where two bases touch, a raider squeezing past blocks in the raided one can end up in the other (found by reading, 12-30); fixed on `tv-release-merge2`.
- Mailboxes under a base that was set up later, and gun scopes asking the graphics card in the middle of a frame (can stutter while aiming): both live, fixes planned right after the TVs.
- KitPvP: somebody on the very edge of the spawn can get stuck between spawn and arena; fixed on `pvp`.
- Phone: the pickup feed lies partly under the jump and use buttons. LOW AMMO, click-to-play and the schematic arrow share one spot.
- The world map can lose its last change at an F5 within seconds of it (1 of 48 rounds on a busy PC); the game reads the spot again later.
- A driver dropped out of a race once in a test, cause unknown; `drift-together` logs the reason from then on. A car one lap down can finish a lap early in a rare case.
- One client NullPointerException when switching servers from the wheel, seen once. No recovery from a lost GPU context upstream.
- Known red on main: TrackRulesTest on The Cauldron with the private car shapes (6.7 s at top speed, the test wants 7; new measured limit 5.5 s on `drift-highway`, 2c115e3e, comes with that release), so `./ops.sh build-polish` stops without a jar:
  build with the `jar` task alone and compare the contents (names, CRC, size): the md5 differs between machines because of the compression. `test_cars_lean` is red too.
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
