# Status
_Short current state, overwritten each session (not appended). The dated history is in docs/HISTORY.md (newest first);
why things are the way they are: docs/DECISIONS.md._

## NEXT SESSION
- **Guns LIVE on the smp (2026-12-15 23:4x, deployed with nobody online, watchdog 37/37; `/gun dump` answers on smp +
  fps, unknown on museum + kitpvp).** Owner signed off the balance; "on from day 1". Same deploy: ammo-panel labels
  (mode under the digits, name under the picture), saturation outlines, crash-tip per-tab keys, scope glass. Next for
  the owner: try the survival side (fletching table = Gunsmith's Bench, parts by tier, ammo + grenades, wear + repair,
  gunfire draws monsters) and say what to change.
- **Webcraft 7852f0e trial (2026-12-16, branch `webcraft-7852f0e`, not deployed):** our layer ports cleanly (re-anchored,
  builds), the page uses **~105 MB less memory** (734 → 629 MB renderer, −14 %), 79/83 key e2e pass; **blocker: clicks
  in inventory/menu screens don't land** (4 tests, one cause). 12-16: narrowed down: the click reaches
  MouseHandler.onButton as `button=1` and the screen ignores it; vault, overlay, timing, mod hooks ruled out
  (client/UPSTREAM.md § Trial). Fix that, full slow suite,
  iPhone round, then the owner decides on moving the pin.
- **GUNS: fps deathmatch LIVE for owner testing** (2026-12-14, deployed with nobody online, watchdog all ok): Server
  Links → "fps deathmatch" (/fps/), placeholder arena, 38 TaCZ guns, loadout compass. (Guns are on on the smp
  too since 2026-12-15, see above.) Tune live as an op on fps: `/gun set <id> <key> <value>`, `/gun dump`, `/gun reload`.
  e2e green: qol/test_guns.py (4), test_guns_touch.py (1), test_fps.py (3). Next: owner feedback loop, then
  docs/GUNS-PLAN.md § Progress checkpoint items 2-7 (visual pass, more feel, 3rd-person models, survival crafting).
- **Round 4 fixes LIVE (2026-12-15, nobody online, watchdog 37/37 ok), from the owner's first test:** thrown grenades
  were near-invisible (small dark can) → ~0.6 block tall on the ground (owner: the first fix was too big) + a blinking marker light (frag red, flash white, smoke
  grey; forced, so Minimal particles still show it) + a trail in flight; attachment type tiles and the Attachments
  buttons now use TaCZ icons (were spyglass etc.); a shot cuts the pump-closing animation after a reload. Slow suite:
  ran against a stale test site twice (run `tools/build-sites.sh` first); harness now waits out the first-visit gun
  pack reload, re-boots a dropped player and parks the smp players during the deathmatch tests. CI was red since the
  bench commit (guns /help page 11 lines > 9), fixed.
- **Guns test round 4 LIVE (2026-12-15, nobody online, watchdog ok): attachments** (deathmatch compass → the two
  spyglass buttons: optics with zoom + scope view, silencers, grips, lasers, stocks, longer mags; free there, costed at
  the bench in survival), fire-mode key G, laser beams, scope reticles by type (client pushed again, nobody online).
  docs/GUNS-PLAN.md § Attachments: build log.
- **Guns test round 3 LIVE (2026-12-15, deployed with nobody online, watchdog 37/37 ok):** grenades (1 frag + 1 flash per
  deathmatch life), bolt/pump cycles, round-by-round shotgun/Kar98 reloads, ejected cases, near-miss whizz, camera
  shake, 3rd-person gun models, raw item names fixed. Survival side (bench, wear, ammo, noise) is in the plugin but guns
  stay OFF on the smp until the owner signs off. e2e: 19 gun/fps tests green. Next: owner feedback, fire-mode key,
  attachments (docs/GUNS-PLAN.md), phone memory check, then guns on the smp.

## Owner to-do / to-try (tick when confirmed)
- [ ] 12-15 new food bar look: saturation = gold outlines hugging the drumsticks (owner picked it over the boxes)
- Slow suite 12-16 morning (fresh sites): **407 passed / 7 failed**. Still failing in full-run order only (pass alone):
  `test_season0` x3 (after the first `/go`, the visitor's chat commands aren't processed: leftover state, not time:
  30 s waits + a re-send didn't help; look at what the earlier modules leave in the museum / that page),
  `test_signal_drops` sealed pod (re-clicks for 12 s don't open it), `test_kitpvp` phone hop (a count 4 vs 3),
  `test_mods` felled tree (51 of 52 leaves). Fixed: `test_guns_survival` (my aim was half a block off; 4/4 green).
  `qol/test_clouds.py::...cloud_field...[true]` (fancy clouds): REAL, not order: at a 960x540 window no clouds are drawn
  (0 patches, any direction), at 1280x720 they are (17); fast clouds fine at both. Reproduced alone 12-16. Nothing of
  ours is size-dependent (SmpClouds only hides clouds under a shader pack); it passed at 960x540 before the gun pack, so
  suspect the first-visit resource reload x small viewport, or upstream. Cosmetic (fancy clouds, small windows,
  i.e. phones in landscape); next: boot a 960x540 page twice in one profile (with / without the reload).
- Known cosmetic (12-15): the C79 scope keeps a thin star of lines in its eyepiece at the hip (two bone guesses
  didn't find it; `client/guns.json` optic_hide_bones takes a per-optic fix once the bone is known). 43 of the 47
  optics are clean at the hip; 3 (scope_1866_4x, scope_1873_6x, scope_pso_1) fit no gun we ship.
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
      .litematic at /schematics → Options › Skins & Voice › Schematics…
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
| Touch + controller (phone voice choice, chat suggestions, screenshot) | client | TOUCH-GAMEPAD-PLAN | qol/test_touch_*.py, qol/test_gamepad.py |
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
- `~/webcraft-build/site` holds whichever build ran last. The production build is `client/build.sh` WITHOUT PACKS_DIR;
  the lockdown/QoL e2e need `PACKS_DIR=~/smp/client/test/packs client/build.sh`. Rebuild production before `push-client`.
- 26.x gamerules are snake_case (`advance_time`, `spawn_mobs`, …). `rcon()` in ops.sh sends one command per argument.
- Restarting `smp` kicks everyone for ~30 s; restarting `velocity` kicks everyone. Check `rcon-cli list` first.
- The homelab's `/` is small (Docker images live there): world + backups go on the data disk.
- Never write the homelab's LAN address/user/other services, player data, the season date, the Discord server's name or
  the bridge channel ID into tracked files (public repo). The pre-push hook scans pushes (leak patterns + player names).
- Handy: teaser preview `cd teaser && npm run preview` (TEASER_NOW=<iso> fakes the clock); redeploy `npm run deploy`.
  Manual game test stack: `cd client/test && .venv/bin/python stack.py` → http://127.0.0.1:8770/dev-login.
