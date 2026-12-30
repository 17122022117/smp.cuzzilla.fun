# Guns — plan (owner, 2026-12-14)

> **Status:** LIVE on the smp and the deathmatch since 2026-12-15, attachments included. This is the plan from before building; some names in it never came to be:
> `tools/guns/import_tacz.py` became `tools/guns_pack.py`; `GunItems`, `GunSpec`, `LagComp`, `docs/CREDITS.md` and `tools/fps_arena.py` don't exist. The code is the truth:
> `Guns`, `Gunsmith`, `GunBench`, `AttachMenu` in smp-polish.

## Context
The owner has had guns on earlier SMPs and always had to remove them. They were clunky, unbalanced (a pistol killed a
wither), needed resource-pack consent, and had silly recipes. Here we control both ends: the Paper server (smp-polish)
and the browser client (webcraft + our overlay). That lets us do what a server-only gun plugin can't:
- real first-person animations,
- client-side predicted firing (instant feel),
- server-authoritative, lag-compensated hits,
- assets built into the client (no prompt).

Owner decisions (2026-12-14):
- Assets: TaCZ default gun pack (CC BY-NC-ND 4.0, unmodified, credited).
- Guns in survival from day 1 of the season: balance has to be signed off on the test server before launch.
- Deathmatch map: the owner picks a downloaded one. A scripted arena stands in until then.
- Grenades: yes (frag, flash, smoke), never breaking blocks. Rocket launcher in deathmatch only.

## Design pillars (each answers one of the owner's old complaints)
1. **Feels like CoD:** animations for draw, fire, tactical vs empty reload, inspect, sprint and holster from the TaCZ
   rigs. Also: ADS with a real sight picture and lower sensitivity, recoil pattern + camera kick that settles,
   hip-fire bloom, sway, punchy layered sounds (close shot + distant tail), muzzle flash light, shell ejection,
   hitmarker/headshot/kill-confirm (server-confirmed), damage direction indicator, kill feed. All predicted
   client-side: the shot happens on click, the server confirms the damage.
2. **Balanced by numbers, not vibes:** every weapon has a TTK target against bare / iron / diamond / netherite+Prot
   IV. Bosses take a fraction of the damage. All numbers live in one config, sent to clients on join, so tuning
   needs no client rebuild. Pure math in `core/` with tests that pin the targets (e.g. "a pistol can't kill a
   wither with less than N stacks of ammo").
3. **No consent prompt:** assets ship with the client, the way `client/icons` already works (SmpPacks forces it on).
   They're too big for base64-in-wasm, so they go in a separate lazy pack (below).
4. **Survival-shaped crafting:** a Gunsmith's Bench, parts and ammo gated by real progression
   (iron → Nether → netherite/End). Ammo costs gunpowder, so a gun is a resource commitment, not a free win.
5. **Not clunky:** fire on LMB and ADS on RMB with a gun held. Reload on R, inspect on a key. Touch buttons and
   gamepad RT/LT. An ammo HUD that only shows when a gun is held.

## Architecture

### Assets (client)
- `tools/guns/import_tacz.py`: pulls a pinned TaCZ release from Modrinth (sha1-pinned like `client/packs.json`) and
  extracts the chosen guns' geo models, textures, animations, sounds and display configs. The files go to
  `client/guns/` (gitignored build input) and are copied unmodified; ND allows format conversion only.
- `post_stage.py` writes them into `site/smp-guns/` (behind auth like the rest of `/game/`), precompressed.
- `SmpGuns` loads them in the background after join. A gun drawn before the load finishes falls back to its
  `item_model` icon. Measure the total size; target ≤ 15 MB for the chosen roster.
- Credits: TaCZ authors + licence link on /help guns, in the site credits and in `docs/CREDITS.md`.
- Phase 0 checks exactly which formats the pack uses (Bedrock `.geo.json` cubes; `.animation.json` vs glTF) before
  committing to the renderer.

### Client (overlay; new classes in `client/overlay/.../web/smp/`)
| Piece | What it does |
|---|---|
| `SmpGunNet` | `smp:gun` custom payload both ways. PATCH_EDIT in `ClientPacketListener` captures unknown-channel payload bytes; the client registers the channel and sends `ServerboundCustomPayload`. |
| `SmpGunSpec` | Gun table received from the server on join: stats, ammo, recoil, ADS FOV, sounds, anim names. |
| `SmpGunModel` | Bedrock geo → bone tree of cuboids; draws them with vanilla's ModelPart/PoseStack path. |
| `SmpGunAnim` | Bedrock animation player: keyframes, linear/catmull-rom, layered with procedural sway/bob/recoil. |
| `SmpGuns` | State machine: idle/fire/reload/ADS/sprint/draw. Input capture, prediction, sounds, muzzle light (reuses SmpClouds' dynamic-light hand pattern), tracers, ammo HUD, hitmarkers via the `Hud` fingerprint hook (not always-rebuild). |

New hooks, all in `client/apply_smp.py` PATCH_EDITS + `client/UPSTREAM.md`:
- `ItemInHandRenderer` (`webHandRender`: render our model instead of the item when a gun is held),
- `GameRenderer` (`webFov` for ADS, `webCameraKick` for recoil),
- `MouseHandler` (`webSensitivity` while aiming),
- `Minecraft` (`webAttackFilter`/`webUseFilter`: LMB/RMB with a gun go to SmpGuns, not vanilla attack/use).

Also:
- Third person: other players' guns render through the same model in the player renderer (`webItemInHandLayer`
  hook) with a simple hold pose; `item_model` icons stay the fallback.
- Touch: fire button (hold = auto), ADS toggle, reload (`smp-touch.js`, a `SmpTouch` case, shown only with a gun).
  Gamepad: RT fire, LT ADS, X reload (in a gun context X stays free by `mode()`). Light aim slowdown on touch/pad
  only, against players and mobs, so phones aren't hopeless.
- Keyboard: `Options.webExtraKeys` adds Reload (R), Inspect (Y), Fire mode (V) in Controls. Lang in `client/icons/.../lang`.

### Server (smp-polish; follows `Combat.java`/`KitPvp.java` patterns)
- `Guns.java` (listener + payload handler), `GunItems.java` (items on a vanilla base with `item_model smp:gun/<id>`, PDC
  ammo/durability, lore that tells the truth like Combat's components), `Gunsmith.java` (bench + recipes), `Grenades.java`.
- `core/GunMath.java`, `core/GunSpec.java`, `core/LagComp.java`: pure, ≥ 90% covered per the jacoco rule.
- **Hits:** the client sends `shoot(seq, tick, eye, dir, spreadSeed)`. The server checks:
  - fire rate, ammo, held item,
  - `dir` within a tolerance of the server-side rotation,
  - eye within a tolerance of the player's position.

  Then it raytraces blocks plus entity hitboxes rewound by the shooter's ping (ring buffer of 20 ticks of player
  boxes, rewind capped at 200 ms). Mobs aren't rewound. Spread comes from the shared seed, so client and server
  agree. Headshot = the hit point is in the top 25% of the box (eye band).
- **Damage:**
  `base × falloff(dist) × (head ? headMult : 1) × armour(pen) × protection × targetClass`.
  - Armour uses its own formula with per-weapon penetration, so netherite still matters.
  - Projectile Protection counts more than Protection.
  - `targetClass`: player 1.0, mobs 1.0, bosses (wither, dragon, warden, elder guardian) 0.15. The wither's
    armour phase blocks bullets like arrows.
  - Damage goes through a custom DamageType so deaths read well ("was shot by X with an M4") and totems work.
  - Applied through the normal damage pipeline: it stacks with Combat's PvP armour rules, not duplicated.
- **Server → client:** `confirm(seq, hit|head|kill)`, `spec table`, `ammo sync`, `remote fire FX` (others' shots: sound +
  flash + tracer, sent only to players within audible range).
- **Budget:** raytraces plus a 20-entry history per player in the same world. Stays inside LagWatch's 2 ms tick budget
  (perf test). Shots go into a queue processed on the main thread once per tick.
- **Noise:** a shot wakes and draws hostile mobs within ~24 blocks and scares passive mobs (cheap: nearby entities
  once per burst, not per bullet).
- **Rules:** no shooting in spawn protection; museum off; guns only on `smp` and `fps`, not kitpvp (keeps its 1.8
  identity). `SpecialItems` guards guns/ammo/parts from vanilla recipe abuse. Config `guns:` section with `enabled`.
- Discovery (owner rule): a one-time hint on first holding a gun / the bench / first reload via `Hints`, plus `/help guns`
  in `smp/config/help.yml`. Not in the first-join welcome beyond what fits.

### Roster (about 12 guns + grenades; final picks after Phase 0 based on asset quality/size)
| Tier (gate) | Weapons |
|---|---|
| T1 Iron (early game) | Pistol (Glock), Revolver, Pump shotgun |
| T2 Nether (quartz + redstone + blaze) | SMG (MP5/Uzi), AR (M4), AK, Semi-auto DMR, Frag/Flash/Smoke grenades |
| T3 Netherite/End | Bolt sniper (+ spyglass scope), LMG, Auto shotgun |
| Deathmatch only | Rocket launcher |

Starting balance targets (tuned on the deathmatch server, pinned in tests):
| Target | TTK |
|---|---|
| Unarmoured | pistol 4 body / 2 head; AR ≈ 0.4 s; sniper 1 body |
| Full diamond Prot IV | AR ≈ 1.2 s; pistol ≈ 10 shots; sniper 2 body / 1 head |
| Netherite Prot IV | ~15% slower than diamond |
| Wither (pistol, all hits) | ≥ 4 stacks of pistol ammo — "ever easier than a bow" is a failing test |

- PvE stays sane: a zombie dies to 3-4 pistol shots, roughly an iron sword's effort.
- Durability: guns wear, and are repaired at the bench with parts.
- Ammo: pistol/rifle/shell/sniper rounds = copper casing + gunpowder + iron nugget (+ diamond for sniper).
  1 gunpowder ≈ 6 pistol / 4 rifle / 2 shells / 1 sniper round. Ammo stacks to 64.
- Bench: crafted from a smithing table + iron blocks + a crossbow (vanilla grid). It opens a GUI showing each recipe's
  parts and what you're missing (Menu pattern from KitPvp's kit picker). Parts:
  - Barrel (iron),
  - Receiver (iron/gold → T2: quartz + redstone),
  - Stock (wood),
  - Precision parts (T2: blaze rod + quartz; T3: netherite scrap + echo shard for the sniper only).

### Deathmatch server `fps` (kitpvp pattern, see its wiring list)
- Compose service `fps` (adventure mode, no mobs, world never saves); `fps/` with `polish.yml` (`fps.server: true`,
  `guns.enabled: true`) + `config/config/paper-global.yml`.
- Velocity `fps = "fps:25565"` + forced host `fps.arena`; nginx `/fps/` + `/connect/fps`.
- Hardcoded server lists to extend: `smp-guard.js` + `smp-voice.js` path regexes, gateway `bridge.py` (side_host/server_of),
  `config.py`, `app.py` (connect route, stats tab), `stats.py`, `velocity-return` ReturnState/SmpReturn, bot config/commands
  (RCON, `/online`), `watchdog.py`, `ops.sh secrets` + loops, `.env.example`, backup.
  - Cleanup while there: turn the museum/kitpvp/fps special cases into one `SIDE_SERVERS` table where cheap (gateway + guard).
- `./ops.sh fps-install <map.zip>`: reuses kitpvp-install's steps (box from schematic or `FPS_BOX`, throwaway Paper
  upgrade, void generator, marker). Placeholder: `tools/fps_arena.py` generates a compact 3-lane arena until the owner
  picks a map.
- `Deathmatch.java` (mode class like KitPvp):
  - free-for-all, 10-minute rounds or first to 30;
  - loadout menu (any gun, infinite reserve ammo);
  - spawn points chosen farthest from enemies, 2 s spawn protection, instant respawn;
  - respawn screen (owner 2026-12-21, DECISIONS § Deathmatch respawn screen): after a death, on joining and between
    rounds you wait unseen (and out of proximity voice) with the loadout menu and appear only on its green DEPLOY row
    (or after `fps.deploy-seconds`, only once they touched something: idle players stay out, DECISIONS 12-22); the
    spawn is picked when you deploy;
  - kill feed, streak callouts, per-player sidebar, round results in chat;
  - stats via the existing stats export.
- Owner tuning loop: `/gun set <id> <stat> <value>` (op only, hidden per the tab-complete rule) + `/gun reload`
  hot-reloads `guns.yml` and re-sends the spec table to everyone online. Changes take effect without a restart or a
  client push. `/gun dump` prints current values to paste back to me.
- Server Links: add "fps deathmatch" → `https://play.smp.cuzzilla.fun:8443/fps/` (`config.yml` server-links;
  `ConfigTest` count 8 → 9).

## Phases
- **0. Spike (go/no-go, ~2 sessions):**
  - Import 2 guns (pistol + AR).
  - Render the geo model in first person with draw/fire/reload animations.
  - Custom payload round trip through gateway → Velocity → Paper (check that Velocity passes the unregistered
    channel; else register it in velocity-return).
  - Measure asset size and phone FPS/memory (iPhone ~1.5 GB limit).
  - If the TaCZ renderer is not viable, fall back to item-model guns + procedural animation (and tell the owner).
- **1. Core:** protocol, server hit/damage math + tests, client state machine/prediction/HUD/ADS/recoil/sounds, the full roster.
- **2. Deathmatch server** live + server link; the owner plays and we iterate (stats hot-reload).
- **3. Survival:** bench, parts, ammo, grenades, noise, durability, hints, /help, credits, docs (`docs/GUNS-PLAN.md`,
  DECISIONS § Guns, STATUS, HISTORY).
- **4. Sign-off:** the owner approves the balance on fps → enabled on smp before launch (well before launch, leaving
  launch-checklist time).

## Verification
- `smp/polish` gradle: `GunMathTest`. Pins the TTK table, boss multiplier, wither ammo minimum, falloff, armour/pen,
  headshot band, lag-comp rewind cap, fire-rate validation, spread-seed agreement.
- e2e (`client/test/qol/test_guns.py`, two real browsers via `qol_fixtures.py`):
  - shooting a player deals the expected damage (SMPTEST log),
  - headshot, kill feed, reload consumes ammo, an empty gun doesn't fire,
  - spawn protection,
  - no consent prompt, assets load behind auth only (lockdown test: `/game/smp-guns/` 401 without a session),
  - touch fire button.
- `qol/test_fps.py`: join via `/fps/` (respawn screen, Deploy click, timer), loadout, kill, waiting unseen + unhittable,
  respawn, round end (no deploying, everyone in at the start), a closed menu back on a key, picks applied on deploy, no voice
  while waiting, a phone-size picture. `test_configs.py`: fps wiring like kitpvp.
- Cheat checks: a fake `shoot` with an off-angle direction / too-fast rate / no ammo is rejected.
- `qol/test_zy_perf.py`: 4 bots firing LMGs keep the tick under budget.
- Visual checks with `SMP_GPU=1` (memory: GPU for visual tests): animations, ADS, muzzle flash under the curated shader packs.
- Manual on the owner's iPhone (memory: iOS beacon to the access log if something is phone-only).
- `tools/test-all.sh` then `--slow` before deploying; deploy fps first, smp after sign-off.

## Spike findings (2026-12-14)
- TaCZ 1.2.0-hotfix2 (NeoForge 1.21.1 jar, Modrinth sha1 8237c346cb4c4f5ef34e489d11fca1c4deae0753): default pack at
  `assets/tacz/custom/tacz_default_gun/` (109 MB for all ~70 guns), `gunpack_info.json` licence "CC BY-NC-ND 4.0",
  authors "TACZ Dev Team".
- Models: Bedrock `minecraft:geometry` cubes (glock_17: 57 bones / 264 cubes, 1024² texture; m4a1: 81 / 1367, 128²).
  Hands are bones (`lefthand`/`righthand` + `_pos`), plus `muzzle_pos`, `shell`, `camera`, `iron_view`, `idle_view`.
- Animations: Bedrock animation 1.8.0, keyframes baked at 60 fps with catmullrom, no Molang. Per gun: `draw`, `put_away`,
  `shoot`, `reload_tactical`, `reload_empty`, `inspect`, `inspect_empty`, `static_idle`, `static_bolt_caught` (+ auto/semi
  switch on rifles). Reload/inspect sounds are `sound_effects` keyed by time inside the animation.
- Display JSON per gun: model/texture/animation ids, `iron_zoom`, `model_fov`/`zoom_model_fov`, shell ejection and muzzle
  flash parameters, `shoot` / `shoot_3p` / `draw` sounds.
- Roster size (geo + anim + texture + sounds): 11 guns ≈ 15 MB, the JSON gzips to ≈ 0.7 MB; the rest is ogg/png.
- No hand grenades in TaCZ (only the 40 mm round): grenade models are ours.
- 26.3 `DiscardedPayload` drops unknown payload bytes (decode skips them, encode writes nothing): `smp:gun` needs a patch
  there. Only classes in webcraft's `patches/manifest.json` can be patched (292 of them; `ItemInHandRenderer`,
  `DiscardedPayload` are not). webcraft's build supports "isolated" families (decompiled on their own so the others'
  text and checksums don't change), so apply_smp can add new families that way.

## Progress checkpoint (2026-12-14, end of session 1)
Owner update mid-session: arsenal = **38 guns from TaCZ's default pack** (client/guns.json = config.yml guns.list);
bar = "no cutting corners", CoD-style look and feel (clean bottom-right HUD; players must feel the weight of shots).

**Done (committed, NOT deployed):**
- apply_smp adds *isolated* Mojang families (`NEW_FAMILIES`: DiscardedPayload, FirstPersonHandsAndItemsRenderer);
  patches: smp:* payload bytes both ways, `webGunHands`, `Minecraft.webGunHeld/webGunClicks` (LMB fire, RMB aim).
  ADS uses webcraft's `Camera.webFovModifier` + `MouseHandler.webTurnSensitivityHook` (re-set every frame).
- `tools/guns_pack.py`: reproducible smp-guns.zip (32.9 MB, 38 guns, 966 sounds) from the sha1-pinned TaCZ jar;
  post_stage ships it same-origin; SmpPacks forces it on and hot-loads it after download (`enableGunsNow`).
- Overlay: SmpGunModel (Bedrock geo in TaCZ's space), SmpGunAnim, SmpGuns (draw/shoot/reload/inspect, movement layer
  idle/walk/run, sprint-to-fire, skin arms, muzzle flash), SmpGunNet (protocol), SmpGunFx (recoil, view kick,
  hitmarker + sounds, ammo panel). Keys R reload / I inspect.
- Verified in a real browser (e2e screenshot): Glock renders with the player's arms, inventory icon, ammo 17 / 999.
- Server: Guns.java (items, ammo sync, rate bucket, aim/eye checks, server spread, lag-compensated hitscan ≤ 200 ms,
  GunMath damage, Combat skips bullets, 3p sound, reloads, `/gun give|set|dump|reload`); GunMathTest (20: TTK table,
  class bands, netherite +15 %, Projectile Protection counters guns, bosses ×0.15); Deathmatch.java +
  DeathmatchRules (+ tests): placeholder arena, spawns, protection, CoD regen, kill feed, rounds, loadout compass, stats.
- fps server wired everywhere (compose, velocity, nginx, gateway, guard/voice, velocity-return, bot, watchdog, ops
  `fps-install`, Server Link #9). Fast suite green.

**Next session (in order):**
1. DONE (same session): `qol/test_guns.py` 4/4 green. The "hang" was a dead target slowing the shared browser
   (now kept alive with Resistance) + timing-sensitive asserts. Verified: pistol 5.5 damage server-side, semi-auto one
   shot per click, empty mag stops the client, R reloads, full auto never beats 750 rpm, ADS sight picture lines up
   (screenshot guns-m4-ads), HUD panel, no block mining. Next small fix: hide the vanilla crosshair while aiming
   (Gui crosshair hook) and show a blooming hip crosshair. Client needs a rebuild for the bare-sound-name fix.
2. Visual pass (SMP_GPU=1): ADS sight picture, arms, HUD, flash, reload/inspect on m4a1/ak47/ai_awp.
3. Feel: `camera` bone shake (GameRenderer hook), impacts + blood, tracers/remote flash (REMOTE_SHOT stubbed), whizz,
   damage direction, shells, blooming crosshair, shell-by-shell shotgun reload, fire-mode key, 3rd-person gun model.
4. Touch + gamepad buttons; 5. deathmatch e2e (fps server in the test stack); 6. survival: bench, parts, ammo items
   (Guns.reserve/takeReserve are stubs), grenades, durability, noise, hints, /help, TaCZ credits;
7. iPhone memory check, deploy fps (`./ops.sh fps-install`, restart velocity), owner tunes with /gun set, then smp.

## Progress checkpoint (2026-12-15, session 2)
Live on fps (test round 2): pack sounds, no looping draws, CoD loadout swap, branded reload screen. Since then:
- DONE: 3rd-person gun models (rifle pose); survival ammo (items, recipes, inventory reserve); /help guns + credits;
  the Gunsmith's Bench (any fletching table then; its own craftable block since 2026-12-21, DECISIONS.md: parts → guns by tier, GunsmithRules + test, e2e qol/test_gunsmith.py,
  hints `gunsmith` on the first gunpowder, `gun` on first holding one); bolt/pump cycle after each shot; tube reloads
  round by round on both ends (now core/ReloadPlan, § Actions; interrupt by firing); ejected cases (TaCZ shell models, pack meta.json);
  near-miss crack/whizz; camera-bone shake (GameRenderer.webCameraShake in bobHurt); stale-reload fix (a reload no
  longer blocks the next gun put in the same slot); raw translation keys fixed (adac51e backport).
- DONE later the same session: wear (vanilla durability bar, 800/1200/1600 shots by tier, a worn gun dry-clicks until
  the bench repairs it; no anvil/grindstone/enchanting), gunfire draws idle monsters (24 blocks), grenades (Grenades +
  GrenadeMath: frag / flash with a client white-out + ringing, protocol 6 FLASH / smoke; own 3D models
  client/icons/make_grenades.py; bench slots 51-53; one frag + one flash per deathmatch life), right-click with a gun
  still opens chests/doors/the bench (SmpGuns.interact).
- Still open: fire-mode key, attachments (below), the owner's tuning rounds, then guns on the smp.
- DONE (2026-12-21) phone memory check with the 33 MB pack (`qol/test_zz_memory.py`, SMP_MEMORY=1; iPhone-sized
  Chromium, real packs, GPU and software). Joining peaks at ~1 GB renderer (heap ~430 MB) on the FIRST visit only,
  because the pack arrives after the first resource load and a second full reload follows; the second visit peaks
  ~760 MB. In the world: heap ~270 MB, GL textures 76 MB, then 135 MB once every gun and optic was drawn (gun skins,
  attachments and the HUD pictures stay: by design), 209 MB with a shader pack. Ten minutes of play: flat, no leak.
  Fixed: gun sounds were kept by count (160 sounds, could be 167 MB decoded), now by bytes (48 MB); the background
  pack check copied the whole stored file twice (~70 MB at once on a phone), now hashes it in pieces, a few ms per
  frame; a whole-file write kept an array 1.5x the file (the gun pack: 53 MB for 35 MB), now exactly its size (heap in the world 269 → 244 MB).
  DONE (owner 2026-12-21): the first visit waits for the gun pack before the first resource load (one load instead
  of two; DECISIONS.md § First visit waits for the gun pack). iPhone checks for the owner: docs/HISTORY.md 2026-12-21.

## Attachments: build log (2026-12-15, started)
- DONE (step 1, data): tools/guns_pack.py ships 100 attachments (scope 47 incl. sights, muzzle, grip, laser,
  extended_mag, stock; +1.5 MB): geo/attachment/<id>.json, textures/attachment/<id>.png, slot icons + item models
  smp:attachment/<id>, attachments.json (type, sort, zoom, scope, fov, muzzle_flash_offset, idle_scope_height_adjust),
  and each gun's allow list in meta.json (TaCZ tags opened up; e.g. m4a1 64, kar98 1, db_short 0).
- Mounting (TaCZ AttachmentRender, decompiled): at the gun's `<type>_pos` bone (scope_pos, muzzle_pos, grip_pos,
  laser_pos, stock_pos; extended mags swap mag_standard for mag_extended_N), translate(0, -1.5, 0), draw the model
  (same as the shells). Slot adapters (rail risers) skipped for v1.
- DONE (step 2, 2026-12-15): the gun item's PDC `smppolish:attachments` ("type=id;...", test hook `gun-attach`) reaches
  the client in custom_data; SmpGuns draws mounted attachments first + third person, hides/shows the gun's parts by
  TaCZ's rules (sight/sight_folded/carry/mount, handguard_default/tactical, mag_standard/mag_extended_N,
  <type>_default) and hides optics' stencil bones (ocular*, division*, scope_view*) until step 3. e2e
  qol/test_attachments.py (screenshots attach-m4-kit / -3p).
- DONE (step 3, 2026-12-15): aiming through an optic follows TaCZ's path (gun scope_pos + the optic's scope_view,
  idle_scope_height_adjust), zoom = the optic's. Red dots / holos stay 3D with their reticle (division bones). TaCZ's
  magnified scopes need a stencil pass (eyepiece disc + ring masks) we don't have, so sighted in through a scope the
  gun isn't drawn and the HUD draws the sight picture (black outside a circle, reticle posts, lit dot): screenshot
  attach-m4-acog-ads. Later polish: per-scope reticle textures, lens tint.
- DONE (steps 4 + 5, 2026-12-15): server attachments.yml (generated by guns_pack, committed: types + allow lists, no
  art); stats = config guns.attachments.kinds (scope/sight/silencer/brake/bayonet/grip/laser/stock/mag1-3) or .ids,
  multiplied by GunMath.withMods (tested), silencers shrink the hearing range; protocol 7 HELD sends the held gun's
  numbers (recoil, mag, spreads) to the client. AttachMenu: slot overview -> everything that fits; deathmatch compass
  buttons (primary / sidearm, free, kept per player per gun, applied every spawn); the bench's Attachments button for
  the gun in hand (config guns.attachments.cost per type; removing or swapping gives back `refund`, half, rounded down). e2e: bench fits a grip for its cost.
- DONE: laser beams (TaCZ laser colour/length, additive line from the laser_beam bone).
- Memory (2026-12-15, desktop Chromium, software GL, measured step by step once the world had loaded): the page's
  renderer is ~1.29-1.36 GB idle in the world (the base client: world, chunks, vanilla assets), and drawing a gun,
  firing + reloading, switching through 4 guns and fitting 4 attachments moves it by < ±60 MB (JS heap ~250-260 MB
  throughout). A first reading of "+400 MB" was the world still loading 5 s after joining. So guns are not what an
  iPhone would choke on; the base client is (a known webcraft question, not a gun one). Owner to-try keeps the check.
- **Optics = TaCZ's stencil lens (2026-12-20; replaces our windows, tints, per-optic exceptions and HUD sight picture).**
  `SmpOptic` draws every optic in TaCZ's order (BedrockAttachmentModel.renderScope / renderSight / renderBoth), one
  submit order per step, all before the gun:
  - scope: eyepiece ring → eyepieces into the stencil → body outside them → a circle that opens with the aim (radius
    80 · aim at 90 in front of the eye) flips their bits → dark glass where it hasn't opened → reticle inside it → rest.
    The gun and the arms stay out of the open lens (stencil > 127). Sighted in it shows
    the (really zoomed) world, and the reticle can't leave the glass.
  - sight: eyepiece into the stencil → reticle inside it, depth test off → body → rest. Both kinds in one: both.
  - Ours: a scope's glass is a 22 % tint instead of TaCZ's solid dark glass, and shows where the gun points (owner
    2026-12-20): `SmpLens` copies the world around the crosshair before the hand is drawn and paints it into the eyepiece,
    magnified up to 2x (it is the screen's own picture; more would be mush, a second world pass too dear on phones),
    blending into plain see-through as you sight in, so the reticle stays true. Under a shader pack every colour target
    is copied and painted, integer ones aside. The tint writes depth: the gun behind the glass stays out of the view, a hand in
    front covers it (`SmpStencil` step `glass`).
  - Ours on top: a sight's dot is drawn once more after the gun where nothing covers its glass, so a front post that
    doesn't fold (the M4's) stands behind the dot; in TaCZ it hides it (owner's complaint).
  - Render types named `smp_stencil/<step>/<ref>` (SmpRenderTypes) carry the state; `SmpStencil` applies it after
    GlCommandEncoder bound the pipeline, only during the hand pass, which gets its own depth+stencil target then
    (client/UPSTREAM.md § Guns).
  - Guns and parts draw with back faces culled (`entityCutoutCull`), as 1.21.1's entityCutout did: 26.3's doesn't cull.
  - `SmpGunParts`: TaCZ's visibility rules (iron sights fold or go under an optic, covers, adapters, magazine sizes,
    the parts a gun comes with), lasers, the ammo / range displays on an optic. Optics with several zoom levels or two
    sights: Z steps through TaCZ's `views` / `views_fov` / `zoom`, the view swings over.
  - A gun's built-in sight (the AUG's scope) comes from TaCZ's `display_attachment` and gives way to a fitted optic.
  - The zoom is the optic's own; without one, the snipers' iron sights have TaCZ's values (kar98 2x, m700 / ai_awp /
    m107 1.5x; they were 3-4x while the optic's zoom didn't apply).
  - The 8x (`scope_standard_8x`) is half done in TaCZ's release: a removed second sight left its glass, dot and ammo
    readout, and its eyepiece has a name only two-sight optics mark, so it is black. `client/guns.json`
    `attachment_fixes` finishes it when the pack is built.
  - TaCZ's lens effect (ScopeLensRenderer + ScopeLensContour, on by default there), ported 2026-12-21 in `SmpLens`: each
    optic's `scope_lens` (or its defaults: every scope has them) bends the picture inward near the eyepiece's outline,
    splits it into colour fringes, darkens the outline and tints the glass; the reticle comes after, unbent. The outline
    is the eyepiece as it shows on screen (its stencil → a mask → a jump flood, at most 512 cells a side; 256 on a GPU
    the page calls weak, measured with `SMP_LENS_BENCH=1 qol/test_lens_bench.py`). Ours: over the whole see-through
    glass, not only the part the aim circle opened. Under a shader pack every target is bent alike; tint and vignette go
    on the colour target only. Night-vision modes come with it; thermal sights (below) keep the edge bend and vignette and, as TaCZ's
    shader does for a digital display, drop the colour fringes and the tint for their palette.
  - Thermal sights (2026-12-21, `SmpThermal`): TaCZ's REAP-IR and XL50 (white hot) and FMP13 (ironbow), ported from its
    ScopeThermalRenderer + the sensor half of `scope_lens.fsh` (palettes, `vision_gain`, `vision_noise` grain at 30 fps;
    the night-vision modes come along, no optic of ours uses them). Heat sources = TaCZ's ThermalImagingHelper: living,
    alive, visible, not an armour stand, not yourself. They are drawn as white silhouettes over the world's depth (walls
    hide them) on 26.3's outline path: EntityRenderer marks a heat source in its outline colour's alpha byte (0x01 hot,
    0xFE glowing + hot; vanilla's glow is always opaque), SubmitNodeCollection gives those their own phase, LevelRenderer
    draws it into a screen mask right after the glow outlines. SmpLens paints the eyepiece with the palette (the mask read
    at the same shifted point as the picture), before the reticle, so a reticle keeps its colour; the glass tint is off.
    Ours: the sensor picture shows at the hip too (TaCZ: dark glass, mask only while aiming). Cost: one more draw of the
    visible living things into an RGBA8 screen target, only while a thermal optic is held. Measured (desktop GPU,
    headless, 30 villagers in view, sighted in): 33.6 → 36.9 ms a frame vs an ACOG (+3.3 ms), JS heap flat; the 4x
    CPU-throttled numbers weren't usable (machine under load). Not yet measured on a real phone.
    Discovery: the menu shows TaCZ's tooltip ("+ White Hot Thermal Imaging"; `attachments.yml` `vision:`, generated)
    plus "thermal: shows living things"; one-time hint `thermal` the first time one is fitted, switched to or fired
    (the server never hears about aiming alone); /help features → guns.
    Test: `qol/test_thermal.py` (the villager under the crosshair hot, beside it cold, day and night, all three shader
    packs; sheets for the rest; the hint once; `SMP_PERF=1 -k cost` frame time vs an ACOG with 30 villagers in view).
  - Sheets: `SMP_SHEETS=all qol/test_optic_sheets.py` (every optic, also mid-animation), `qol/test_gun_sheets.py` (every
    gun in first person through all actions, and in the world from eight sides, bare and fitted, framed, dropped).

## Actions (2026-12-20: TaCZ's own, ported whole)
What a gun does when is no longer our guess at TaCZ's animations: it runs TaCZ's animation scripts.
- `SmpLua` (a small Lua runner) + `SmpGunMachine` (their animation engine: tracks, blending, transitions) play the
  pack's `lua/*.lua` state machines; `SmpGunAnim` the keyframes; `SmpGunView` their first-person transform (idle / iron /
  optic view with the "renew" sight-in curves, springs, turn / jump / shot sway, the constraint that keeps a sight on the
  target while an animation plays, model and world field of view).
- `SmpGunActions` = the rules between actions, one place: what may start, what ends what. A reload never loses to a
  sprint (it ends the sprint; sprinting again waits for it), a shot out of a sprint waits for the gun to come up once, a
  press during a busy moment is kept and happens right after, a shot cuts a shell-by-shell reload and keeps its rounds,
  aiming survives what TaCZ lets it survive, a switch puts the old gun away first.
- `SmpGunHold` = one gun in hand (rules + animation + server + sounds). `SmpGunParts` / `SmpOptic` = what hangs on it.
- Timings come from TaCZ's data (`gun-actions.yml`, generated by tools/guns_pack.py; the server sends them to the client
  in the spec); balance (damage, rpm, magazine sizes, recoil) stays ours in config.yml. `ReloadPlan` (which rounds go in
  when) is the same file on both ends (test_configs checks). AMMO carries the last shot and the rounds fed the server
  counted, so the client's own count never jumps back.
- `client/test/gunlab` (test_gunlab.py, in tools/test-all.sh): every gun without a browser: our Lua runner against TaCZ's
  own, and every action followed by every other at several moments.
- Guns lie on the ground and hang in item frames as their models too (TaCZ's `ground` / `fixed` transforms).

## Attachments: still open
- Still open: validation on every write path is by construction (menus only offer what fits); attachments as items
  you can trade. DONE since: per-scope reticles, laser beams, silenced sounds, e2e for silencer range + mag size.
- Next, in order: (2, done above) client draws attachments from the held gun's item data (server puts `smp:attachments` in a custom
  data component the client can read: a short "type=id;..." string), first + third person, and hides the default
  parts they replace (TaCZ BedrockGunModel visibility rules: check before coding); (3) ADS through an optic: aim at
  the attachment's `scope_view` bone instead of iron_view, its zoom/fov, reticle (`division`) drawn through the
  ocular (stencil in TaCZ; a depth-off draw is the cheap first version); (4) server: Guns stores attachments in PDC +
  the client-visible component, validates against the allow list (committed copy of the lists for the server, ids
  only), stat modifiers in config per type (+ per-id overrides; our own numbers, TaCZ data as a guide: silencer =
  shorter hearing range + 3p silence sound, extended mag = +mag, slower reload, grips = less recoil, scopes = slower ADS);
  (5) Gunsmith screen: in the deathmatch compass menu everything is free; in survival at the bench (craft cost per
  type); (6) e2e: mounted model visible (screenshot diff), scope zoom, silencer range, mag size.

## Attachments plan (owner asked 2026-12-14; built, `attachments:` in config.yml, `qol/test_attachments.py`)
TaCZ's default pack has 129 attachments with their own models (5.4 MB geo + 2.6 MB textures): optics (red dots,
holos, ACOGs, sniper scopes with a real zoomed sight picture), muzzles (silencers, brakes, compensators, chokes),
grips (vertical/angled), lasers, extended mags (3 sizes), stocks, ammo mods (FMJ/HP/HE), bayonets. Each gun's model has
the mounting bones (scope_pos, muzzle_pos, grip/laser/stock positions, mag_extended_1..3, sight_folded/carry/handguard
alternatives) and an allow-list of which attachments fit (data/tacz/tacz_tags/attachments/allow_attachments).
- **Client:** render the attachment's own geo model at the gun's mount bone (TaCZ BedrockAttachmentModel); hide/show the
  gun's alternative bones (folded iron sight under a scope, handguard_tactical, the right mag); ADS through a scope's
  view bone (scope_view + zoom levels, the scope texture/reticle); a silencer swaps to the *_silence sounds.
- **Stats (server, GunMath):** each attachment = small modifiers, all in config `guns.attachments` and pinned by tests:
  optic zoom; grip −recoil/+ADS time; brake −vertical recoil; compensator −horizontal; silencer −range/−damage falloff,
  no 3p shot sound beyond ~20 blocks, no tracer, hidden from the minimap; extended mag +rounds/+reload time/+ADS time;
  laser −hip spread; stock −sway; ammo mods: FMJ +penetration, HP +damage vs unarmoured / −vs armour.
- **Items:** attachments are items (item_model smp:attachment/<id>, TaCZ slot icons). The gun's PDC lists what's on it;
  the lore and HUD show it.
- **UI:** a Gunsmith screen like CoD's (gun preview, slot list, stat bars before/after), opened from the deathmatch
  compass (every attachment unlocked there) and, in survival, from the Gunsmith's Bench (attachments crafted there:
  optics need glass + copper + redstone/amethyst, silencers iron + wool, grips iron + wood ...).
- **Order:** optics + silencers + grips + extended mags first (they change how a gun feels most), then the rest.
