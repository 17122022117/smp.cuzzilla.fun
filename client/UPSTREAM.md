# Updating webcraft (upstream) under the SMP lockdown

Our client is **upstream webcraft at a pinned commit + our layer**, applied fresh on every build by `client/build.sh`:

| Layer | Files | How it's applied |
|---|---|---|
| TeaVM compiler fixes | `client/fix_teavm.py` | anchored text edits in `build/teavm/source`, then the compiler is republished |
| New SMP code | `client/overlay/**` (SmpLock, SmpScreen, SmpPacks) | copied verbatim into the tree |
| Hooks in webcraft code | `EDITS` / `INDEX_EDITS` in `client/apply_smp.py` (+ `client/smp-guard.js`, inlined) | anchored replace, each anchor must match **exactly once** |
| Hook in a Mojang class (Gui.setScreen) | `PATCH_EDITS` in `client/apply_smp.py` | regenerates `patches/port263/.../Gui.json` and its manifest sha256 with webcraft's own `scripts/source_edits.py` |
| Shipped-file cleanup + curated packs | `client/post_stage.py` | runs on `site/` after the build |

Nothing is a pre-patched copy of webcraft, so an upstream change can only break us in one way: **an anchor no longer
matches**, and the build stops with `apply_smp: anchor found 0x ...` (or `fix_teavm: anchor not found`).

## Bumping to a newer upstream commit
1. Read what changed upstream: `cd <workdir>/webcraft-build && git fetch origin && git log --oneline <old>..origin/main`.
   Look especially for new features that add screens, URL parameters, globals, file inputs or network access.
2. Set `WEBCRAFT_COMMIT` in `client/build.sh` to the new commit.
3. If upstream changed `patches/manifest.json` → `compiler`, the TeaVM compiler is rebuilt; `fix_teavm.py` may need
   new anchors (or may no longer be needed: check whether upstream fixed the annotations/reflection crash).
4. Run `PACKS_DIR=$PWD/client/test/packs client/build.sh` (from the repo root).
   - Anchor failure: open the named file at the new commit, find the equivalent code, update the anchor (and the
     replacement) in `apply_smp.py`. Keep each edit a few lines; put logic in `overlay/` instead.
   - `SDLBrowser.smpInput` (controller: a public way into upstream's touch-input path, + kind 5 = wheel; overlay
     `SmpGamepad` + `net.minecraft.client.SmpKeys`, which presses bindings through the protected `KeyMapping.key`).
     If upstream renames `onTouchInput` or adds its own gamepad mapping, revisit both.
   - Touch is ours (client/smp-touch.js + overlay `SmpTouch`): `BrowserTouch.install` returns null, the index.html
     loader for `minecraft-web-touch.js` is cut out (INDEX_EDITS "between"), post_stage deletes the file. If upstream
     improves its touch layer, compare before keeping ours. `SDLKeymap.scancodeForGlfwKey` gets arrows, Delete,
     Home/End, Page Up/Down and F1-F12 (upstream's table only had what its touch keys needed: synthetic arrows were
     dropped silently). post_stage also adds the web app manifest link to index.html (stage_site refuses links to files
     it didn't stage).
   - Files we touch: `WebScreenshot` + `GlCommandEncoder.presentTexture` (screenshot gallery: F2 reads the frame at
     present time, because upstream's capture reads the main target after it was invalidated and came out black; check
     whether upstream fixed it), `ShaderPackScreen`, `ShaderPacks`, `WebMain`, `WebPacks`, `WebProfile`, `WebMods`,
     `WebRemoteSkins`, `GlApi` (clouds on WebGL: an `(ArrayBufferView) null` cast threw "ArrayBufferView is not
     defined" and froze every frame; check whether upstream fixed it), `index.html`, and the Mojang-class patches
     `Gui` (`webScreenFilter`; a dark ground under server dialogs), `OptionsScreen`, `ClientPacketListener` (no
     unverified-chat and no "New Recipes" toast; the tutorial and Social Interactions toasts are switched off through
     options.txt, `SmpToasts.bootOptions`) and `VideoSettingsScreen` (no V-Sync
     button; it's forced on). `GlApi` (two uploads left webcraft's other cached memory views dead after the memory
     grew, so later uploads sent nothing: the clouds bug; backport, upstream fixed it by 7852f0e). `GlCommandEncoder` (unbind the sampler object on the emulated texture-buffer unit, else vanilla
     clouds read all zeros on WebGL: check whether upstream fixed it), `GameRenderer` (`webCloudFilter`, set by overlay `SmpClouds`: no raw vanilla clouds
     under a shader pack on WebGL; drop it if upstream routes the vertex-less clouds pipeline through gbuffers_clouds;
     and `webCameraShake`, called at the start of `bobHurt` so world and hand both get the gun animation's camera bone),
     `ClientLanguage` (backport of upstream adac51e: renamed translation keys survive a pack's lang entries).
   - Cars (docs/CARS-PLAN.md § Client): the overlay `SmpCar*` classes draw through `LevelRenderer.webWorldSubmit` and need
     two hooks in Mojang classes, `AvatarRenderer.webRide` (a rider sits where the car's seat is and turns with it) and
     `PlayerModel.webPose` (the driver's hands on the wheel, set after vanilla's own pose). `SmpRenderTypes.car` clones
     vanilla's entity_cutout_cull / entity_translucent_cull / eyes pipelines with a depth offset: compare them after a
     game update. webcraft's pack runtime picks the pack's program by the pipeline's name (translucent, eyes). It draws only
     terrain into the shadow map, so cars cast no shadow under packs: if upstream adds entities, revisit `SmpCarShadow`.
   - Driving (docs/CARS-PLAN.md § Driving client): `cars/physics`, `cars/net` and `cars/check` are compiled into the
     client as they are (apply_smp.py `CAR_SOURCES`; the same classes the server runs, proven bit-equal in the browser by
     `client/test/test_car_determinism.py`: rerun it after any TeaVM or webcraft bump, its list of the compiler's known
     arithmetic differences must still match). Hooks in Mojang classes: `Camera.webCar` (called in `Camera.update` right
     after `alignWithEntity`: the car frame runs there, so the keys are sampled in the frame they are drawn) and
     `Camera.webPlace` (puts the camera where the car's seat or the chase view is), `Minecraft.webCarDriver` (the
     driver's attack/use clicks are swallowed in `handleKeybinds`), and in the browser twin `LevelExtractor` skips the
     server's stand-in entity for a car we draw ourselves (`SmpCarNet.hidden`, beside D1's `SmpCarRiders.hidden`).
   - Settings safety (owner 12-23, "no setting may freeze the game"): `ChunkSectionsToRender` + `LevelRenderer`
     (upstream bug: with Improved Transparency and translucent terrain in view, DrawSeparate's lazy section-info upload
     ran inside the open OIT render pass and threw; same under a shader pack whose world programs aren't multidraw-ready,
     e.g. one without terrain programs; we upload before the pass, shadow sections too: check whether upstream fixed it),
     `FrontendRenderPass.close` (releases the encoder before its "debug groups left open" throw, so an exception inside
     a pass costs one frame instead of every later one), `WebMain` (frame loop → overlay `SmpRecover`, which rolls back
     what broke rendering; chunk priority forced quietly; first run seeded on the Low preset) and `Options`
     (`webQuietly`, `webVisitVideo`, `webAfterPreset` = overlay `SmpPresets`, the preset slider reads Low/Medium/High).
     A memory kill (owner 12-24, no failed frames): overlay `SmpCrashRecover` (from `SmpRecover.frameOk`) undoes a heavy
     change at the next boot from `smp-crash.js`'s verdict; `Options.webPresetGate`, `ShaderPacks.webSelectGate` and
     `ShaderPackScreen.onApplyAndReload` let overlay `SmpHeavy` ask a phone before High or a shader pack.
   - One output with a limiter for all game sound (`SmpOut`, `client/smp-limiter.js`, shipped by post_stage): `WebAudio` takes its
     context from it, `Channel` connects to it instead of the destination (2 places). Values of the original's sound library:
     1 ms look-ahead, 2 ms hold, 200 ms release. Tests: `test_sound_limiter.py` (samples), `qol/test_sound_limiter.py` (game).
   - Menu background (owner 12-27, 12-29): `CubeMapTexture` (never reads a panorama file, the bundle's or a pack's: `smpDark`
     makes a plain one, `smpReload` keeps our picture through a resource reload; `smpWantsPicture`/`smpShowPicture` use upstream's
     own predecoded-bitmap upload, `window.__minecraftPanoramaBitmaps`), `Gui.webScreenUnder` (fade and shade between panorama and screen), overlay
     `SmpMenu`, `client/smp-menu.js`; `client/menu_background.py` rewrites the asset bundle, so a new bundle format stops the
     build there. Tests: `test_panorama.py` (fast), `test_menu_background.py` (browser).
   - Sound with only a controller: `WebAudio.armGesture` also starts at our page event `smpsound` (`client/smp-sound.js`, sent
     from `SmpGamepad` at a button when `navigator.userActivation` allows it; else one note). Upstream listens to mouse, key
     and touch only. Tests: `test_pad_sound.py` (page), `qol/test_pad_sound.py` (game). Not testable here: iPhone Safari.
   - Branding touch points (docs/BRANDING.md): `index.html` (title, meta, wordmark instead of the Mojang boot logo,
     inlined `client/smp-brand.css`), `vendor/lwjgl/.../sdl/SDLBrowser.setDocumentTitle` (made a no-op so the tab keeps
     its title), `wasm-gc/minecraft-web-shell.js` (splash stays up until the vanilla loading overlay is gone), and
     `post_stage.py` (favicon, `brand/` fonts, no `boot-logo.png`). Tests: `client/test/test_branding.py`.
   - The pause menu must keep showing server links ("Server Links…"): that is how the GitHub link reaches players
     (smp-polish `server-links`; test: `test_polish.py::test_github_repo_is_the_one_link_via_pause_server_links`).
5. Run the lockdown suite: `cd client/test && .venv/bin/python -m pytest -v`. All must pass.
   New shipped files fail `test_lockdown::test_the_built_site_ships_only_files_we_know` until looked at (7852f0e brought
   `mc-classes.zip.gz`, the mod translator's class pack: removed by post_stage).
   Then add tests for anything new upstream added (new globals → `GONE_GLOBALS`, new screens → `SmpLock.isEscape`
   and `FORBIDDEN`, new URL params are already stripped).
6. Re-check the curated shader packs in webcraft's shader engine: `cd client/test && .venv/bin/python check_packs.py`
   (Photon was dropped for failing; re-test it if upstream improves the GLSL translator).
7. Do the manual checklist in `docs/CLIENT-LOCKDOWN-PLAN.md` (Verification → Manual checklist).
8. Rebuild without `PACKS_DIR` (real curated packs) and deploy: `./ops.sh push-client <workdir>/webcraft-build/site <user@homelab>`.

## Checking a new screen against the gate
`SmpLock.filter` allowlists screens while not in a world and blocklists escape screens in-world. A new upstream
screen that is only reachable from a blocked screen is unreachable. A new screen reachable in-world (pause menu,
options) is allowed unless added to `isEscape`. Decide per screen.

## Held back upstream commits
- **Reviewed 2026-12-26 (the 417 after 7852f0e, up to b3cfa40, 26.3.3-beta.87; titles of all, descriptions/diffs of
  about 20, nothing built or tried): don't move the pin now.** Most of it is running Fabric/Forge mods in singleplayer,
  their test evidence and releases (locked out here). It is changing daily, with fixes for its own regressions.
  - **Look at as single backports:** `226333a` + `2aed3b6` (Escape in fullscreen; test ours first; `f749e3a`, sprint shortcuts
    in fullscreen, isn't needed: the owner confirms ours already work),
    `0d3bb3f` (no pointer lock on touch; webkit fullscreen), `9a3c346` + `8452e9c` (WebGL frame pacing), `2c14af2`,
    `f77c699`, `d3adb6d` (shader packs: armour glint, clouds, held light; compare with our own fixes first).
  - **Better with a pin move:** `789f831` + `46e63b0` (chunk packet pacing, Nether frame drops), `22f2918` (recovery from
    frame traps and context loss; we have our own out-of-memory recovery), `267f284` (CJK typing), `9f1de18` (touches
    WebRemoteSkins, which our skins hook into), `3d7a767` (TeaVM compares NaN floats wrongly; changes the compiler, so
    test_car_determinism must be rerun).
  - **Next:** a trial on its own branch once upstream calms down, well before launch, with the whole e2e suite.
- **Reviewed 2026-12-15 (the 25 after 0c5fe1c, up to 7852f0e; owner asked): worth taking, as one pin move.** Mostly
  upstream's performance "waves" (236 files, ~108k lines). Verdicts:
  - **Worthwhile (phones, joins, memory):** `6d9fc07` + `68825f8` + `7817f73` (loading: batched IndexedDB, lower peak
    RAM while loading, zero-copy asset transfer: the iPhone memory headroom we care most about); `c11eefe` + `38680ff`
    + `b8a7b11` (chunk meshing: faster, less garbage: multiplayer meshes every chunk the server sends); `08457c1`
    (zero-allocation WebGL2 uploads: GC pauses); `9f4fd4d` (paces heavy packet bursts on join, low-end tick cap);
    `aea045b` + `a3988d7` (SIMD inflate/PNG decode: packet decompression, pack textures); `638dc2f` + `51f0916`
    (WebSaves: SmpPacks stores the packs and the gun pack through it); `7852f0e` (fixes regressions those caused:
    required if we take any of them).
  - **Skip (not shipped / locked out):** `ff699e4`, `1459ad0` (singleplayer mod engine), `784e1e4`, `a159d19` (integrated
    server worldgen), `2d1a01a`, `c4983ed` (LOD terrain / WebGPU), `779a0aa` (singleplayer saves), bench + docs
    (`6245aeb`, `629be24`, `ddcf221`, `de264dd`, `6de5024`). They come along with a pin move anyway; harmless while
    locked out (check the lockdown tests).
  - **Trial 2026-12-16 (branch `webcraft-7852f0e`, adopted 2026-12-21 by the owner, now the pin):**
    - Our layer re-anchored (tools/check_anchors.py: 0 broken of 57 edits / 16 index / 16 patch families):
      DiscardedPayload keeps only our smp: read hook (upstream keeps + writes the bytes now), the ClientLanguage
      backport dropped (adac51e is in), F2 frame grab + frame hook moved, our guard placed after upstream's new
      auth-vault script, our #8 port replaced by two guards on upstream's #8, shader screen edits for its MenuTabBar
      rework (no Modrinth tab), translator schema v8. Builds with `WEBCRAFT_COMMIT=7852f0e client/build.sh
      ~/webcraft-next`.
    - e2e on the trial site: **79/83**: lockdown, branding, the three #8 tests (warps, kitpvp compass, perf
      setup), guns, attachments drawing, touch all pass. **4 fail, one cause: clicks in container/menu screens don't
      land** (pointer moves, tooltips follow): `test_zy_perf` chest sort, `test_attachments` bench button,
      `test_touch_controls` inventory tap + caption box. Lead: upstream's auth vault snapshots browser natives
      before our guard runs, so smp-guard.js may no longer stamp the page's own `exitPointerLock` (our #8 guard), or
      upstream's #8 / input changes eat GUI clicks.
    - **Click diagnosis (2026-12-16, unattended queue 2):** the canvas gets the mousedown (webcraft calls
      preventDefault: handled) and `MouseHandler.onButton` IS called, on the right window handle, as `button=1
      action=1` then `action=0` (a TEMPORARY log patch on the branch shows it), yet the screen never acts: neither a
      pickup nor half a stack (server: cursor empty, client: the slot unchanged). Ruled out: the auth vault (our
      exitPointerLock wrapper + own-exit stamp still work), an overlay (`overlay=-`), click timing (a 150 ms hold
      fails too), WebMods' click hooks (never installed now, branch commit; they were re-installed every frame after
      SmpLock.frame cleared them, so that first try couldn't work). Next leads: the button numbering (`button=1` for
      a left click: GLFW left is 0; check what MouseButtonInfo means in 26.x and what upstream's SDL→MouseButtonInfo
      path produces), then `screen.mouseClicked` itself (a log in AbstractContainerScreen.mouseClicked). Probe:
      `scratchpad` copy of qol/test_zz_probe_click.py (not committed).
    - Memory (one page in the world, test site, renderer RSS after 60 s): **734 MB → 629 MB (−105 MB, −14 %)**, JS
      heap 290 → 257 MB. The phone headroom this update is for.
    - **Resolved 2026-12-16: there was no click bug.** Upstream now caps a weak GPU's canvas pixels harder
      (WEAK_GPU_PIXEL_BUDGET 921600 → 786432): a 1280x720 page draws at 1182x665, vanilla then picks GUI scale 2,
      and our test harness assumed scale 3 (the game was right: the click landed exactly where scale 2 puts it).
      Harness fixed on main (gui_geometry / Driver.gui / gui_xy from the live canvas). The live client handles a
      scaled canvas too (checked: 1920x1080 on a weak GPU = a 1280x720 canvas, clicks land).
    - Full e2e on the trial (12-16, from ~/smp with SMP_SITE=~/webcraft-sites/next): 361 passed / 30 failed / 24
      errors, mostly one cascade: `test_guard::test_an_oversized_book_is_not_saved` fails on the trial and leaves the
      book editor open, then 47 "didn't capture the mouse". Real trial items left: the book guard, and the player's
      cloud setting reset at boot (`test_client_options`: upstream's option defaults).
      **2026-12-20: both were the tests.** The book test clicked "Done" at a fixed GUI scale; the options test used a
      profile without webcraft's `minecraft_web:defaults` mark, so the one-time starting defaults ran (clouds off on weak
      GPUs since 7852f0e). Real players have the mark. Next: rerun the whole suite on the trial.
    - Owner decision after that: move the pin (full slow suite + an iPhone round first).
  - **How:** every one sits on top of #8 (below), and they interleave, so cherry-picking is impractical. Plan: a branch
    with the pin at 7852f0e, our #8 port dropped for upstream's but our two guards kept, apply_smp anchors re-checked
    (upstream touched 5 files we edit: WebMain, WebProfile, WebMods, ShaderPackRuntime, index.html; and the Minecraft
    + GameRenderer patches), then the full slow suite (`tools/build-sites.sh` first; the three #8 tests below), a
    memory A/B on the page, and an iPhone round. A session of its own; not before the guns settle.
    - **2026-12-21, main merged (scopes + SmpLens, gun actions, fixes), rebuilt, full slow suite: all 429 pass.**
      Re-anchored for 7852f0e: the stencil GlApi calls (glDepthFunc is a cached multi-line method upstream now), the
      hand-pass hook (renderItemInHand returns nothing; web263HandDrawn tells), main's cached-memory-view backport
      dropped (upstream 08457c1 has it); check_anchors skips twin-only edits for the other output (its 3 remaining
      reports are generated audio files, checked on disk: each anchor once). **One real breakage found + fixed:**
      upstream's auth vault blocks every same-origin `window.open`, and on the live site our map, season 0, stats,
      gallery, schematics and arena links are same-origin, so they silently fell back to a prompt; the vault's rule now
      only blocks a popup of `/game/` itself (EDITS on minecraft-web-auth-vault.js). The vault also makes `window.open`
      unwritable, so `test_polish` server-links catches the real tab now (passes on both engines).
      First run (398 passed) had 14 failures/errors during a machine-wide memory squeeze (kernel OOM-killed headless
      tabs, load ~45): every one passes on a rerun at load < 20. Real-pack tests 7/7, `test_client_qol` 10/10.
      Looks: optic sheets (ACOG, C79, HAMR, 8x, RMR, EXP3; ACOG under Complementary) and gun sheets (M4, Kar98, SPAS-12,
      Glock, RPG) match main's frame for frame; SmpLens works on the new engine.
      Memory, one page in the world after 60 s, two runs each (test site; noisy: load ~17 from other jobs): JS heap
      **273 → 228 MB (−45 MB, −16 %)** both runs; renderer RSS 556/557 → 552/443 MB; GPU process 357/366 → 422/362 MB.
      Left: an iPhone round (the owner, on the trial site) and the owner's decision.
- **19bc3ef (#8, "Open the pause menu on the first Esc…") and everything after it** (pinned at c892cb0, 2026-12-07).
  It injects a synthetic Esc whenever the browser drops pointer lock while the game wants it. In our e2e suite that
  broke warps set right after a dimension change, the kitpvp compass GUI, and the chest-sort perf test (mouse not
  captured). #9–#12 (panorama, translation keys under non-en_us, Fabric chat, worldgen worker with mod data packs) sit
  on top of it. Re-test when upstream changes that logic: bisect with `qol/test_warps.py`,
  `qol/test_kitpvp.py::test_spawn_gives_the_compass_and_a_kit_is_needed_to_leave` and `qol/test_zy_perf.py`.
  **We carry our own port of #8** (2026-12-09, a friend on Brave): SDLBrowser edits in apply_smp.py (Esc lock loss =
  pause menu, re-grab 350 ms after Esc, key press retries a refused lock, plain retry on any refusal), plus two guards
  upstream lacks: a lock lost within 300 ms of its grant, or while the page has no focus, is not treated as Esc. When
  the pin moves past #8, drop our edits for upstream's (keep the guards if the three tests above need them).
- **Reviewed 2026-12-13 (21 commits after c892cb0, up to 0c5fe1c): nothing necessary.** Most are the singleplayer
  mod runtime, LOD terrain, WebGPU and compression (we lock those out or don't ship them). Candidates if a need shows up:
  `adac51e` (translation keys vanishing under a non-en_us language: **backported 2026-12-15** as a ClientLanguage PATCH_EDIT,
  it also hit us since our packs add lang entries: raw keys like coast_armor_trim_smithing_template) and the chat
  part of `9d941f1` (chat not redrawn while webcraft's HUD cache holds; our HUD panels rebuild the HUD most frames, which
  hides it). Their touch-chat fix is in upstream's touch layer, which we replace. `25f3ee0`'s "Auth Vault & LAN" hardening is
  singleplayer/LAN only.

## Shader packs: enchanted gear (SmpGlint, 2026-12-10)
Our edits to `shaderpack/ShaderPackRuntime.java`, `GlslTranslator.java` and `ShaderPacks.java` (client/apply_smp.py,
"SmpGlint"): 26.3 draws armor/items together with their glint (`*_glint` pipelines on core/entity + core/item: an extra
`GlintSampler`, the glint scroll in DynamicTransforms.TextureMat, entity.fsh adds it inline). Upstream's WebGL pack runtime
sent them to the pack's gbuffers_armor_glint (a glint-overlay program: enchanted armor came out solid white/black under
MakeUp) and fed the scroll to gl_TextureMatrix[0]. Now: those pipelines use the pack's entity programs with an identity
texture matrix (`smp_NoTexMat`), and vanilla's inline glint is appended to the pack's entity fragment shader
(`smpGlint()`: GlintSampler at the scroll UV x Glint Strength, added linearly x1.2 so it survives the pack's tone mapping).
Pack samplers start at unit 4 (0..3 left to vanilla). The translator cache key is `mw-sp-v6-smp3` (bump it whenever an
edit changes translated/linked sources). Test: `qol/test_shader_glint.py`. Drop these edits if a webcraft bump fixes 26.3
glint upstream.

## Shulker previews + schematics (2026-12-10)
`GuiGraphicsExtractor` (webcraft-patched already) gets two static hooks from client/apply_smp.py: `webItemTooltipImage`
(an item may bring a ready ClientTooltipComponent: SmpTooltips' slot grid) and `webHoveredStack` (container screens pass
lines + image, not the stack). New overlay classes: SmpTooltips, SmpSchematics, SmpSchematicScreen; SmpSlots.hovered().
SmpLock.frame() drives SmpSchematics (commands from the Schematics screen or window.__smpSchemCmd in tests).
2026-12-27: the screen's 3D preview (SmpSchemView) is a PictureInPictureRenderer of our own, added to GameRenderer's list (twin-only
edit in apply_smp.py); it draws its own vertex buffers with the game's moving-block render types. No upstream class changed.

## Client mods round (2026-12-10)
`Hud` (webcraft-patched, with its HUD rebuild cache) gets `webHudExtra` (minimap, waypoint markers, look-at panel;
true = moving), `webFoodOverlay` (after extractFood) and `webHudAlwaysRebuild`; `Options` gets `webExtraKeys` (our
KeyMappings in Controls); WebMain's boot calls SmpHud.bootOptions (keys + zoom on C). New overlay classes: SmpHud,
SmpLookAt, SmpFood, SmpMinimap, SmpWaypoints, SmpHudScreen. Lang for the key names: client/icons/assets/smp/lang.

## Voice HUD (2026-12-23)
`Hud` also gets `webHudLate` (after `extractChat`, before the tab list; its elements are taken out of that block's
dynamic-overlay count, and `SmpVoiceHud.hash()` joins `webHudFingerprintExtra` instead): your own voice badge (pixel-art
mic / headset from grids in SmpVoiceHud), the hand radio's label and the voice hints, bottom left. smp-voice.js returns
what to show from every frame's `pose()` call; phones get "" (talk button + top radio pill stay page elements).
`VideoSettingsScreen` loses the "Exclusive Fullscreen Mode" slider (a browser can't pick the monitor's video mode).
`Options.webFullscreenLabel` (SmpFullscreen) puts the bound key on the Fullscreen button. Looked at and left out (2026-12-26):
upstream f749e3a, 226333a and 2aed3b6 (sprint shortcuts and Escape in fullscreen). Our keyboard lock already holds Escape
and every browser shortcut for as long as fullscreen lasts, menus included (checked in a real Chromium: an Esc tap toggles the
pause menu and stays fullscreen, holding Esc leaves, Ctrl+W reaches the game), and smp-guard.js section 12 keeps the Ctrl shortcuts
a tab lets a page keep. When the pin moves past them, one of the two has to go: they lock and hint on their own.
 `shaderpack/PackOptions` pins
`COLORED_LIGHTING` and `WORLD_SPACE_REFLECTIONS` to off (`smpPinOff`), and `ShaderPacks` reads saved options without them
(`smpUnpinned`, for the compiled-shader cache key too): drop these if upstream ever gets custom images.

## Shared waypoints (2026-12-14)
No patch: SmpLock.frame sets upstream's `ClientPacketListener.webChatReceiveHook` (meant for mods, which we lock out) to
a predicate that hands every chat line to SmpWaypoints.onChat and returns false (never swallows). It's re-set every
frame in case WebMods resets its hooks. If upstream drops or renames that hook, add a PATCH_EDIT on the three chat
handlers instead.

## Guns: stencil lens, sprint hold, sound slots (2026-12-20)
- Stencil for the hand pass: `FrameBufferCache` (attach depth + stencil for D24_UNORM_S8_UINT), `PreparedRenderType`
  (`webDrawing`), `Camera` (`webHudFov`), and in the browser twin only (`TWIN` in apply_smp.py) `GlCommandEncoder`
  (`SmpStencil`) and `GameRenderer` (`webHandStencil`, `webHandPass`, `webNoBob`); `GlApi` + `WebGL2RenderingContext` get
  the stencil calls.
- `LocalPlayer` (new isolated family): `webNoSprint`.
- Guns on the ground and in item frames are drawn as the real model: `ItemEntityRenderer` and `ItemFrameRenderer`
  (`webGunItem`), with the stack carried in `ItemClusterRenderState` / `ItemFrameRenderState` (`webStack`).
- `SoundEngine` `webBeforePlay` + `Library.webSteal` + `Channel.webRank/webStolen` (`SmpSounds`): when all 30 slots are
  taken, the least important sound gives way.

### Voice mic beside name tags (2026-12-23)
PATCH_EDITS on the isolated families EntityRenderer (`webNameMark` hook, asked right after the name tag is submitted) and
SubmitNodeCollection (`webSubmitNameMark`: the tag's own submit code, x shifted right of the name). Overlay SmpVoiceTags.

### Typing bubble and moving pictures (2026-12-26)
EntityRenderer: `webNameBubble`, right after `webNameMark` (overlay SmpTyping; draws with the collection's public text calls).
ClientPacketListener.handleMapItemData: `webMapSkip` (overlay SmpPictures), so a map the client animates ignores map packets.

## webcraft gaps

- **Sidebar rows with per-score display names don't render** (found 2026-12-23): a sidebar objective whose rows are
  set with `Score.customName(...)` (the score display-name field) shows only its title in the webcraft client, no rows.
  Plain entry names and team prefixes on invisible entries do render (KitPvp's sidebar, the racing sidebar
  `RaceHud.sidebar`). Evidence: racing e2e run 6 (customName rows: title only, while the server held the rows) against
  run 7 (team prefixes: every row visible; the objective's blank number format is fine). Don't build a customName
  sidebar for this client.
- **Not a gap: screens while seated** (2026-12-24, corrected the same day). Racing e2e G5 seemed to show dialogs and
  chests failing for a player seated in a car. That came from the harness, which read the screen from the console line
  "frame … screen=": the line reaches the page late, or only at the next input. On cars' build 10, dialogs open in
  0.02-0.06 s and chests in 0.03-0.05 s, and they stay open when seated (at the wheel or as a passenger). Tests read
  `window.__smpScreens` (local test pages only; rows [ms, screen, grabbed, riding, js stack]).
