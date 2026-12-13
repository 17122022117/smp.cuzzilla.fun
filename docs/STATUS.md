# Status
_Short current state, overwritten each session (not appended). The dated history is in docs/HISTORY.md (newest first);
why things are the way they are: docs/DECISIONS.md._

## NEXT SESSION
- **Batches E + F are CODED, TESTED (fast suite + targeted e2e) and PUSHED, but NOT DEPLOYED** (stopped at the usage
  limit, 2026-12-13, last commit 4b99696). The full slow run was stopped before it finished; run it first:
  `tools/build-sites.sh && tools/test-all.sh --slow` (the test site now lives in ~/webcraft-sites/test).
- **Deploy, with nobody online** (rcon list on smp/kitpvp/museum): `git pull` on the homelab; `./ops.sh build-polish`;
  restart smp, kitpvp, museum (help.yml split into topics, new hints/strings, pod/elevator/seat/light/map fixes);
  `docker compose up -d --build bot`; **gateway data move (OPS-5)**: `docker compose stop gateway bot`, then
  `docker compose run --rm --no-deps --user 0 -v smp_gateway-data:/from --entrypoint sh gateway -c 'cp -a /from/. /data/ && chown -R 10001:10001 /data'`,
  then `docker compose up -d --build gateway bot` (check login, `players list`, bot healthy; keep the old volume a while);
  `docker compose up -d backup` (map tiles excluded); production client build + `./ops.sh push-client` (menus: World map /
  Waypoint here, voice screen, schematic errors). Then verify live, tick the batch E/F items in docs/REVIEW.local.md.
- Still open after that (LOW/POLISH/IDEA): CMAP-3/4/8/10-12/15-20, COVL-8/10/12-15, CIN-9/13-15/20/22/24-26, EVENTS-13/14,
  MODS-11..15, COMBAT-10..12, REV-020 (more fixed sleeps), TEST-6 (validate the new module baseline fixture in a full run).
- Known flakes: `qol/test_gamepad.py::test_holding_y_spreads_one_item_per_slot`; `qol/test_client_options.py` before
  `qol/test_season0.py`.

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
