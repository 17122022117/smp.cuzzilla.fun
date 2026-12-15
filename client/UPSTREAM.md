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
1. Read what changed upstream: `cd ~/webcraft-build && git fetch origin && git log --oneline <old>..origin/main`.
   Look especially for new features that add screens, URL parameters, globals, file inputs or network access.
2. Set `WEBCRAFT_COMMIT` in `client/build.sh` to the new commit.
3. If upstream changed `patches/manifest.json` → `compiler`, the TeaVM compiler is rebuilt; `fix_teavm.py` may need
   new anchors (or may no longer be needed: check whether upstream fixed the annotations/reflection crash).
4. Run `PACKS_DIR=~/smp/client/test/packs client/build.sh`.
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
     `Gui`, `OptionsScreen`, `ClientPacketListener` (no unverified-chat toast) and `VideoSettingsScreen` (no V-Sync
     button; it's forced on). `GlCommandEncoder` (unbind the sampler object on the emulated texture-buffer unit, else vanilla
     clouds read all zeros on WebGL: check whether upstream fixed it), `GameRenderer` (`webCloudFilter`, set by overlay `SmpClouds`: no raw vanilla clouds
     under a shader pack on WebGL; drop it if upstream routes the vertex-less clouds pipeline through gbuffers_clouds;
     and `webCameraShake`, called at the start of `bobHurt` so world and hand both get the gun animation's camera bone),
     `ClientLanguage` (backport of upstream adac51e: renamed translation keys survive a pack's lang entries).
   - Branding touch points (docs/BRANDING.md): `index.html` (title, meta, wordmark instead of the Mojang boot logo,
     inlined `client/smp-brand.css`), `vendor/lwjgl/.../sdl/SDLBrowser.setDocumentTitle` (made a no-op so the tab keeps
     its title), `wasm-gc/minecraft-web-shell.js` (splash stays up until the vanilla loading overlay is gone), and
     `post_stage.py` (favicon, `brand/` fonts, no `boot-logo.png`). Tests: `client/test/test_branding.py`.
   - The pause menu must keep showing server links ("Server Links…"): that is how the GitHub link reaches players
     (smp-polish `server-links`; test: `test_polish.py::test_github_repo_is_the_one_link_via_pause_server_links`).
5. Run the lockdown suite: `cd client/test && .venv/bin/python -m pytest -v`. All must pass.
   Then add tests for anything new upstream added (new globals → `GONE_GLOBALS`, new screens → `SmpLock.isEscape`
   and `FORBIDDEN`, new URL params are already stripped).
6. Re-check the curated shader packs in webcraft's shader engine: `cd client/test && .venv/bin/python check_packs.py`
   (Photon was dropped for failing; re-test it if upstream improves the GLSL translator).
7. Do the manual checklist in `docs/CLIENT-LOCKDOWN-PLAN.md` (Verification → Manual checklist).
8. Rebuild without `PACKS_DIR` (real curated packs) and deploy: `./ops.sh push-client ~/webcraft-build/site <user@homelab>`.

## Checking a new screen against the gate
`SmpLock.filter` allowlists screens while not in a world and blocklists escape screens in-world. A new upstream
screen that is only reachable from a blocked screen is unreachable. A new screen reachable in-world (pause menu,
options) is allowed unless added to `isEscape`. Decide per screen.

## Held back upstream commits
- **TODO (owner 2026-12-15): upstream moved on a lot** (46 commits past c892cb0 as of 7852f0e; the 12-13 review below
  covered the first 21). Review the rest and take what's necessary; verdicts go here.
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

## Client mods round (2026-12-10)
`Hud` (webcraft-patched, with its HUD rebuild cache) gets `webHudExtra` (minimap, waypoint markers, look-at panel;
true = moving), `webFoodOverlay` (after extractFood) and `webHudAlwaysRebuild`; `Options` gets `webExtraKeys` (our
KeyMappings in Controls); WebMain's boot calls SmpHud.bootOptions (keys + zoom on C). New overlay classes: SmpHud,
SmpLookAt, SmpFood, SmpMinimap, SmpWaypoints, SmpHudScreen. Lang for the key names: client/icons/assets/smp/lang.

## Shared waypoints (2026-12-14)
No patch: SmpLock.frame sets upstream's `ClientPacketListener.webChatReceiveHook` (meant for mods, which we lock out) to
a predicate that hands every chat line to SmpWaypoints.onChat and returns false (never swallows). It's re-set every
frame in case WebMods resets its hooks. If upstream drops or renames that hook, add a PATCH_EDIT on the three chat
handlers instead.
