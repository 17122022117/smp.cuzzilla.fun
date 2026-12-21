# Status
_Short current state, overwritten each session (not appended). The dated history is in docs/HISTORY.md (newest first);
why things are the way they are: docs/DECISIONS.md._

## NEXT SESSION
- **In the repo, NOT deployed (2026-12-20):** the owner's play-test fixes, armored elytra, TaCZ's stencil optics for every
  scope and sight, and TaCZ's own gun actions (draw, reload, inspect, run, put away and what may interrupt what:
  docs/GUNS-PLAN.md § Actions), scope glass that shows where the gun points (`SmpLens`), half the materials back for a
  removed attachment. Full suite on this build: 429 browser tests passed, 0 failed
  (12-21, sharded over three stacks), plus the sheets of every gun and optic. Next: the owner's OK on the pictures, then
  deploy with nobody online (client with the real packs, gun pack, smp-polish).
- **Waiting for the owner:** the gun + optic sheets; `docs/LUCKY-PLAN.md` (recipe + drop table); `docs/TV-PLAN.md`.
- **Guns LIVE on the smp (2026-12-15 23:4x, deployed with nobody online, watchdog 37/37; `/gun dump` answers on smp +
  fps, unknown on museum + kitpvp).** Owner signed off the balance; "on from day 1". Same deploy: ammo-panel labels
  (mode under the digits, name under the picture), saturation outlines, crash-tip per-tab keys, scope glass. Next for
  the owner: try the survival side (the Gunsmith's Bench block, craft it from the recipe book, parts by tier, ammo + grenades, wear + repair,
  gunfire draws monsters) and say what to change.
- **Webcraft 7852f0e trial (2026-12-16, branch `webcraft-7852f0e`, not deployed):** ports cleanly, **~105 MB less memory
  per page** (−14 %). The "click bug" was our test harness (fixed scale; the game is right). Full e2e on the trial:
  361 passed / 30 failed / 24 errors, mostly a cascade from the book-size guard test. Both leftovers (that guard, the
  cloud setting at boot) were the tests, fixed 12-20 (client/UPSTREAM.md § Trial). Next: a full slow suite, an iPhone round, and the owner decides.
- **Guns, where they stand** (rounds 2-5 and every fix: docs/HISTORY.md 12-14 to 12-16; plan + build logs:
  docs/GUNS-PLAN.md): 38 TaCZ guns with attachments, grenades and launchers (deathmatch only), balance signed off.
  The fps deathmatch (Server Links, /fps/) stays the testing ground; ops tune live there with `/gun set|dump|reload`.
  Survival audit 12-16: one hole fixed (the redstone Crafter ate special items), qol/test_guns_survival.py added.
  Next: the owner's survival feedback (recipes, costs, tiers).
- **When the swarm's work is merged (owner 2026-12-21):** skeptic testers on every new feature + guns + a confused
  new player pass; then every doc current (STATUS, HISTORY, DECISIONS, plans, CLAUDE.md) and the README gets a few cool,
  teasing screenshots (moody crops, no feature lists, no player names/coords/chat/HUD details that reveal too much;
  README stays a low-key teaser per CLAUDE.md). Owner sees the README pictures before they're pushed.
- **Planned later (owner 2026-12-21): cars.** Heavily survival-oriented (crafted parts, fuel, upkeep), driving physics
  that feel accurate and smooth (not clunky), cool car models. First step: find a credible, popular car mod to port the
  way TaCZ was ported for guns (licence, models, physics), then a plan for the owner. Not started.
- **Slow suite:** `tools/build-sites.sh` first, then `tools/test-all.sh --slow`. Latest: 407 passed / 7 failed; the
  failures are order-dependent (pass alone), listed under Owner to-do below.

## Owner to-do / to-try (tick when confirmed)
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
