# Status
_Short current state, overwritten each session (not appended). The dated history is in docs/HISTORY.md (newest first);
why things are the way they are: docs/DECISIONS.md._

## NEXT SESSION
- **GUNS in progress** (2026-12-14, not deployed): docs/GUNS-PLAN.md § Progress checkpoint = done + ordered next
  steps. Gun e2e green (4 tests); next: visual pass + feel effects. Arsenal: 38 TaCZ default guns.
- **Batches A-F are LIVE** (deployed 2026-12-14 with nobody online: smp-polish on smp/kitpvp/museum, bot, gateway, backup,
  client; watchdog all ok). Gateway data now lives on the data disk (`$SMP_DATA_DIR/gateway`, OPS-5); the old docker
  volume `smp_gateway-data` is kept for rollback: remove it (`docker volume rm smp_gateway-data`) after a quiet week.
- Full slow run 2026-12-14: 358 + 7 packs passed, 7 failures all fixed (one real: help topic headers printed a stray tag).
- **Batch G LIVE** (2026-12-14): world map storage (CMAP-3/4/19), look-at readouts (CMAP-8), key hints (CMAP-16),
  waypoints (CMAP-18), screen focus / schematic refresh / gallery timeout (COVL-8/9/10), apply_smp re-run guard
  (COVL-12), Android install icons (CIN-14), Notch apples stack (COMBAT-10).
- **Batch H LIVE** (2026-12-14, client perf): HUD cache no longer defeated by the look-at panel (CMAP-11), map key /
  sweep / minimap allocations (CMAP-10), deep-zoom repaints (CMAP-12), packs re-checked off the boot path (COVL-13),
  season-end veil without a canvas filter (EVENTS-13), Deafen in the touch menu (CIN-25).
- **Batch I LIVE** (2026-12-14): the rest of the review list (REG-3/13, EVENTS-14, MODS-11..15, BOT-15, COMBAT-11,
  CMAP-15/17/20, COVL-14/15, CIN-9/15/20/22/26, REV-020 partly). museum + kitpvp now have their own RCON passwords.
- COMBAT-12 LIVE (2026-12-14): touch/pad held attack re-hits every 500 ms (owner: yes).
- **Batch J LIVE** (2026-12-14, owner said yes to every leftover idea): smp ↔ arena chat in game, /stats autocomplete,
  schematic outline / next-missing arrow / still-to-place + stacks, waypoint share / range / nearest first, world map
  forget + size, look-at note names + horse stats, Paper 26.3 #277 on all three servers. Phone fixes from the owner's
  testing: Screenshot (it pressed ; instead of F2) and d-pad left capture directly, Coordinates toggles F3, one finger
  scrolls menus. Owner to try on the phone: Screenshot, Coordinates, scrolling Video Settings.
- **iPhone screenshot fix LIVE** (client, 2026-12-14): Safari's download preview dropped the connection. On iOS no
  download now; the post window has Post / Save to Photos (share sheet) / Close. Owner: works, stays connected.
  Follow-up LIVE: touch controls are drawn into the picture; no "taking a screenshot…" line in it; tapping a game
  text box (caption, waypoint name, …) brings up the phone keyboard; the "To leave…" toast no longer eats taps.
  Caption keyboard confirmed on the iPhone (the field shows as the chat-style bar; the invisible one was ignored).
- **Watch:** right after the first client push the owner's home-screen app crashed on join twice ("A problem repeatedly
  occurred"); removing and re-adding it to the home screen fixed it. If it happens again after a push, investigate
  (stale cache in the home-screen app? first compile of the new wasm over the memory limit?): friends would hit it.
- **Crash tip LIVE** (client/smp-crash.js, 2026-12-14): a game page that died in front of the player (record left
  without pagehide, not hidden, no answer on BroadcastChannel) gets a card on the next load: out of memory + close
  tabs/apps, lower Render Distance, re-add the home-screen app (iOS) / restart the phone. Client-side only: the owner
  doesn't hear about crashes (possible next step: count them in the gateway/watchdog).
- Random-order run (once, 2026-12-14): 156 passed, 4 failed (2 stale tests fixed, 2 flakes), then a browser wait hung.
- Nothing open from the review. Remove the old volume `smp_gateway-data` on/after 2026-12-21.
- Next session (small): give the slow e2e run a per-test timeout (the random-order run hung ~50 min in a browser wait,
  test unknown); Velocity is 6 builds behind (betas incl. 26.4 support): leave until we move past 26.3.
- Known flakes (pass alone, fail under a full run's load): `qol/test_gamepad.py::test_holding_y_spreads_one_item_per_slot`;
  `qol/test_client_options.py` before `qol/test_season0.py`; 2026-12-14 run: season0 tab swap, two signal-drop timers,
  three touch taps.

- **Later (owner, 2026-12-14):** creative search shows raw keys like `item.minecraft.coast_armor_trim_smithing_template`
  (trim templates); probably upstream webcraft `adac51e` (translation keys vanishing under a non-en_us language,
  client/UPSTREAM.md): check the owner's language setting, cherry-pick, add a lockdown test.

## Owner to-do / to-try (tick when confirmed)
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
