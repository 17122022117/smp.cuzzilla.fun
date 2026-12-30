# Status
_Short current state, overwritten each session (not appended). The dated history is in docs/HISTORY.md (newest first);
why things are the way they are: docs/DECISIONS.md._

## NEXT SESSION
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

## Owner to-do / to-try (tick when confirmed)
- [ ] Bolt-action rifles (Kar98, M700): your own arm and hand come right up to the camera while working the bolt and reloading. Owner 12-22: "cool", kept as is; look at it in game and say what you think.
- [ ] **After the testplot-everything deploy, all on the test plot:** lucky block spins incl. traps, a mailbox to a friend,
      `/gamemode survival` for gun repair, attachment half-back and frags, `/gamemode creative` back, a thermal sight at night.
- [ ] **12-22 now live** (with the 12-21 list below): 1) first visit on a fresh browser waits for the gun pack; 2) Gunsmith's
      Bench: craft a tier-1 gun, repair one; 3) a lucky block (recipe in the recipe book), a few spins; 4) mailbox: post to a
      friend, they get a ping (and on login); 5) two hand radios on one channel, push-to-talk + the crackle, walk past 24
      blocks; 6) a thermal sight at night; 7) deathmatch: join, touch nothing (no auto-deploy), DEPLOY, rejoin (one-line
      welcome), Esc → Server Links → back to the smp; 8) chat on kitpvp/deathmatch/Season 0 shows on the smp + Discord;
      9) iPhone: a few minutes with guns + radio; 10) Kar98 bolt arm close to the camera: your verdict.
- [ ] **12-21 after the next deploy** (scopes, actions, fixes): 1) a scoped gun at the hip: the spot under the crosshair is in
      the middle of the glass; 2) aim in/out, reload, run with a few scopes, red dots stay on the sight; 3) HAMR/Vudu: Z
      switches sights; 4) remove an attachment in survival: half the materials back; 5) shoot while running, reload while
      running; 6) deathmatch: a round to the end (10 s results), change the loadout after dying; 7) a frag right next to
      someone at full health kills; 8) push-to-talk with the inventory open; 9) elytra + chestplate at a smithing table,
      split at a grindstone; 10) a scope on the phone still runs smoothly
- [x] 12-15 new food bar look: saturation = gold outlines hugging the drumsticks (owner 12-16 on phone: "way better")
- Slow suite 12-21 (full order, one stack, site `glass`, software rendering, machine load 12-36): **414 passed / 8 failed**.
  The four old order-dependent failures are gone: `test_season0` x3, `test_signal_drops` sealed pod and `test_mods` felled
  tree passed in two full-order runs (the 12-20 condition waits / parked pages / chat helper hold); `test_kitpvp` phone hop
  measured wall time (4.7 s under load although the game did the switch) → now checks the 4 s fallback didn't fire
  (mutation-checked). New in that run: SmpLens on software rendering logs WebGL errors (`getParameter` INVALID_ENUM for
  DRAW_BUFFERi beyond MAX_DRAW_BUFFERS, and a blit from a missing colour attachment) → 2 attachments tests fail without
  SMP_GPU; plus load-timing failures (2 guns reload, 2 touch, veinminer cap 13/64, crash-tip "backgrounded") to recheck
  on a quiet machine.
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
