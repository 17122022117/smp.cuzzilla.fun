#!/usr/bin/env python3
"""Apply the SMP lockdown on top of a CLEAN upstream webcraft checkout (client/build.sh resets it first).

1. Copy client/overlay/ into the tree (our own new files).
2. Anchored text edits to webcraft-owned files: each edit must match its anchor EXACTLY ONCE, or we stop.
   When upstream changes an anchor, this fails loudly; see client/UPSTREAM.md.
3. Edits to Mojang-class patches (patches/port263/*.json): we generate the patched source, edit it by anchor,
   and recompute the edit list + manifest sha256 with webcraft's own tooling (scripts/source_edits.py).

Usage: apply_smp.py <webcraft-build dir>
"""
import hashlib
import json
import re
import shutil
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
SMP = "net.minecraft.client.web.smp.SmpLock"
REMOTE_SKINS = "target_teavm_263/src/main/java/net/minecraft/client/web/WebRemoteSkins.java"
SKINS = "net.minecraft.client.web.smp.SmpSkins"
SHADERS = "target_teavm_263/src/main/java/net/minecraft/client/web/shaderpack/ShaderPacks.java"
SHADER_SCREEN = "target_teavm_263/src/main/java/net/minecraft/client/web/shaderpack/ShaderPackScreen.java"
PACK_RUNTIME = "target_teavm_263/src/main/java/net/minecraft/client/web/shaderpack/ShaderPackRuntime.java"
PACK_OPTIONS = "target_teavm_263/src/main/java/net/minecraft/client/web/shaderpack/PackOptions.java"
PACK_GLSL = "target_teavm_263/src/main/java/net/minecraft/client/web/shaderpack/GlslTranslator.java"
SMP_TEXMAT = ('uniform int smp_NoTexMat;\\n'
              'mat4 iris_smpTexMat() { return smp_NoTexMat != 0 ? mat4(1.0) : iris_DynTextureMat; }\\n')

# (file relative to repo, anchor, replacement). A re-run is detected by RERUN_MARKER in EDITS[0]'s file (main()).
EDITS = [
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebScreenshot.java",
     "\t\tfinal int width = image.getWidth();\n",
     "\t\tif (net.minecraft.client.web.smp.SmpGallery.capture(name, image, callback)) { // SmpGallery: next frame\n"
     "\t\t\treturn;\n\t\t}\n"
     "\t\tfinal int width = image.getWidth();\n"),
    # (7852f0e trial) mods are locked out: WebMods never installs its click hooks (it re-installed them every frame
    # after SmpLock.frame cleared them; one of them ate every GUI click)
    ("target_teavm_263/src/main/java/net/minecraft/client/web/mods/WebMods.java",
     "\t\tnet.minecraft.client.MouseHandler.webMouseButtonHook = (driveMouseBtn || virtualScreenOpen) ? WebMods::onMouseButton : null;\n",
     "\t\tnet.minecraft.client.MouseHandler.webMouseButtonHook = !net.minecraft.client.web.smp.SmpLock.ENABLED && (driveMouseBtn || virtualScreenOpen) ? WebMods::onMouseButton : null;\n"),
    ("target_teavm_263/src/main/java/net/minecraft/client/web/mods/WebMods.java",
     "\t\tnet.minecraft.client.MouseHandler.webModOverlayMouseButtonHook = hasNativeScreenOverlays ? WebMods::onModOverlayMouseButton : null;\n",
     "\t\tnet.minecraft.client.MouseHandler.webModOverlayMouseButtonHook = !net.minecraft.client.web.smp.SmpLock.ENABLED && hasNativeScreenOverlays ? WebMods::onModOverlayMouseButton : null;\n"),
    # --- screenshot gallery (owner, 2026-12-07): F2 still downloads the PNG; in a world it also asks "post this to the
    #     gallery?" (overlay SmpGallery / SmpGalleryScreen). Nothing leaves the browser unless they press Post.
    #     F2 itself was broken upstream (always black: the main target is invalidated after present), so the save is
    #     redirected to SmpGallery.capture and presentTexture hands the next finished frame over before invalidating.
    # upstream's auth vault (7852f0e) blocks every same-origin window.open (a fresh realm of the game would slip past its
    # guards). Our server links are same-origin pages (map, season 0, stats, gallery, arenas): only a popup
    # of the game itself (/game/) stays blocked.
    ("target_teavm_263/wasm-gc/minecraft-web-auth-vault.js",
     '\t\t\t\t\t\tif (root.location && root.location.origin && root.location.origin !== "null" && parsedOrigin === root.location.origin) {\n',
     '\t\t\t\t\t\tif (root.location && root.location.origin && root.location.origin !== "null" && parsedOrigin === root.location.origin\n'
     '\t\t\t\t\t\t\t\t&& callReTest(/^https?:\\/\\/[^\\/]+\\/game(?:[\\/?#]|$)/i, parsedHref)) { // SmpLock: our own pages may open\n'),
    # --- gun optics (SmpStencil): the browser GL binding has no stencil calls
    ("game263-teavm/src/main/java/com/mojang/renderpearl/backend/opengl/GlApi.java",
     "\tpublic static void glDepthFunc(int func) {\n",
     "\tpublic static void glStencilFunc(int func, int ref, int mask) { gl.stencilFunc(func, ref, mask); } // SmpStencil\n"
     "\tpublic static void glStencilOp(int sfail, int dpfail, int dppass) { gl.stencilOp(sfail, dpfail, dppass); }\n"
     "\tpublic static void glStencilMask(int mask) { gl.stencilMask(mask); }\n"
     "\tpublic static void glClearStencil(int s) { gl.clearStencil(s); }\n"
     "\tpublic static WebGL2RenderingContext smpGl() { return gl; } // SmpLens\n"
     "\tpublic static WebGLTexture smpTexture(int id) { return id > 0 && id < textures.size() ? textures.get(id) : null; } // SmpThermal, SmpTv\n"
     "\tpublic static void glBlendColor(float r, float g, float b, float a) { gl.blendColor(r, g, b, a); }\n"
     "\tpublic static void glDepthFunc(int func) {\n"),
    ("game263-teavm/src/main/java/com/mojang/blaze3d/webgl/WebGL2RenderingContext.java",
     "\tvoid depthFunc(int func);\n",
     "\tvoid depthFunc(int func);\n\tvoid stencilFunc(int func, int ref, int mask);\n\tvoid stencilOp(int sfail, int dpfail, int dppass);\n"
     "\tvoid stencilMask(int mask);\n\tvoid clearStencil(int s);\n"
     "\tvoid blendColor(float red, float green, float blue, float alpha);\n"),
    # --- clouds on WebGL: the texture-buffer emulation's one explicit `(ArrayBufferView) null` cast compiles to a JS
    #     instanceof check against a global `ArrayBufferView`, which browsers don't have ("ArrayBufferView is not
    #     defined"). Clouds are the only texture-buffer user: turning them on threw mid-frame, the render pass stayed
    #     open and every later frame failed (picture frozen, sound + clicks still working). A plain null is enough
    #     (one texImage2D overload), like every other call. Upstream works around it by forcing clouds off at EVERY
    #     boot on WebGL; with the fix only a fresh browser starts with them off (cost), and turning them on sticks.
    ("game263-teavm/src/main/java/com/mojang/renderpearl/backend/opengl/GlApi.java",
     "\t\t\t\t\tgl.texImage2D(3553, 0, 33329, width, height, 0, 36244, 5120, (org.teavm.jso.typedarrays.ArrayBufferView) null);\n",
     "\t\t\t\t\tgl.texImage2D(3553, 0, 33329, width, height, 0, 36244, 5120, null); // SmpLock: no JS cast check (clouds)\n"),
    # (the cached-memory-view backport of main is upstream in 7852f0e: 08457c1 "retargetable linear views")
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\t\tif (!com.mojang.blaze3d.webgpu.WebGpuBackend.live()) {\n"
     "\t\t\t\tminecraft.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);\n\t\t\t}\n",
     "\t\t\tif (firstRun && !com.mojang.blaze3d.webgpu.WebGpuBackend.live()) { // SmpLock: off by default on WebGL (cost),\n"
     "\t\t\t\tminecraft.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF); // but a player's choice now sticks\n\t\t\t}\n"),
    # --- sound starts at a controller button too (client/smp-sound.js sends this event when the browser allows it)
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebAudio.java",
     "\t\t+ \"  document.removeEventListener('pointerdown', f, true);\"\n",
     "\t\t+ \"  document.removeEventListener('pointerdown', f, true);\"\n"
     "\t\t+ \"  document.removeEventListener('smpsound', f, true);\" // smp-sound.js\n"),
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebAudio.java",
     "\t\t+ \"document.addEventListener('pointerdown', f, true);\")\n",
     "\t\t+ \"document.addEventListener('smpsound', f, true);\" // smp-sound.js\n"
     "\t\t+ \"document.addEventListener('pointerdown', f, true);\")\n"),
    # --- settings safety (owner 12-23): webcraft forces chunk-update priority at every boot, which turned the Fast
    #     preset into "Custom" on every reload; forced quietly now (and kept under every preset: SmpLock.forced)
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\t\tminecraft.options.prioritizeChunkUpdates().set(net.minecraft.client.PrioritizeChunkUpdates.PLAYER_AFFECTED);\n",
     "\t\t\tminecraft.options.webQuietly(() -> minecraft.options.prioritizeChunkUpdates().set(net.minecraft.client.PrioritizeChunkUpdates.PLAYER_AFFECTED)); // SmpLock\n"),
    #     a new player starts on the Low preset (SmpPresets: exactly these fast defaults), not "Custom"
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\t\t+ \"weatherRadius:5\\n\";\n",
     "\t\t\t+ \"weatherRadius:5\\n\"\n\t\t\t+ \"graphicsPreset:\\\"fast\\\"\\n\"; // SmpLock: the Low preset\n"),
    #     the frame loop's safety net: SmpRecover rolls back what broke rendering instead of a frozen picture
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\t\tconsecutiveFrameFailures = 0;\n\t\t} catch (Throwable e) {\n",
     "\t\t\tconsecutiveFrameFailures = 0;\n\t\t\tnet.minecraft.client.web.smp.SmpRecover.frameOk(); // SmpLock\n\t\t} catch (Throwable e) {\n"),
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\t\tif (inWindow >= MAX_FAILURES_PER_WINDOW) {\n",
     "\t\t\tnet.minecraft.client.web.smp.SmpRecover.frameFailed(consecutiveFrameFailures, e); // SmpLock\n"
     "\t\t\tif (inWindow >= MAX_FAILURES_PER_WINDOW) {\n"),
    # --- boot: install the lock before any webcraft feature installs itself
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\t\tWebProfile.install();\n\t\t\tWebRelayAuth.restore();\n\t\t\tWebPacks.install();\n",
     f"\t\t\t{SMP}.install();\n\t\t\tWebProfile.install();\n\t\t\tWebRelayAuth.restore();\n\t\t\tWebPacks.install();\n"),
    # --- no integrated (singleplayer) server worker
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\tensureWorkerStarted();\n\t\tWebSaves.prefetchRestore();\n",
     f"\t\tif (!{SMP}.ENABLED) {{\n\t\t\tensureWorkerStarted();\n\t\t}}\n\t\tWebSaves.prefetchRestore();\n"),
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\tnet.minecraft.client.Minecraft.workerWorldHost = WebWorkerLifecycle.HOST;\n\t\tensureWorkerStarted();\n",
     f"\t\tif (!{SMP}.ENABLED) {{\n\t\t\tnet.minecraft.client.Minecraft.workerWorldHost = WebWorkerLifecycle.HOST;\n"
     "\t\t\tensureWorkerStarted();\n\t\t}\n"),
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "if ((++savesReconcileFrames & 15) == 0 &&",
     f"if (!{SMP}.ENABLED && (++savesReconcileFrames & 15) == 0 &&"),
    # --- no debug/tuning globals (__minecraftTune, __minecraftFlags, ...)
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\tWebMemProbe.install();\n",
     f"\t\tif (!{SMP}.ENABLED) {{\n\t\t\tWebMemProbe.install();\n\t\t}}\n"),
    # --- memory: a whole-file write gets an array of the file's size. TeaVM's in-memory file grows by 1.5x on every
    # resize, so writing 35 MB into an empty file kept a 53 MB array (the gun pack: 18 MB of nothing, for the whole
    # session). Asking first for the size whose 1.5x is just enough leaves the array exactly as big as the file.
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebSaves.java",
     "\t\t\taccessor.resize(0);\n\t\t\taccessor.seek(0);\n\t\t\taccessor.write(bytes, 0, bytes.length);\n",
     "\t\t\taccessor.resize(0);\n\t\t\tint first = (int) ((bytes.length * 2L + 2) / 3);\n"
     "\t\t\twhile (first > 0 && (first - 1) * 3 / 2 >= bytes.length) {\n\t\t\t\tfirst--;\n\t\t\t}\n"
     "\t\t\tif (bytes.length > 0) {\n\t\t\t\taccessor.resize(first);\n\t\t\t}\n"
     "\t\t\taccessor.seek(0);\n\t\t\taccessor.write(bytes, 0, bytes.length);\n"),
    # --- profile/skin upload, relays (+ Open to LAN hook), LAN discovery: none
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebProfile.java",
     "\tpublic static void install() {\n\t\tTitleScreen.profileScreen = ProfileScreen::new;\n",
     f"\tpublic static void install() {{\n\t\tif ({SMP}.ENABLED) {{\n\t\t\treturn;\n\t\t}}\n"
     "\t\tTitleScreen.profileScreen = ProfileScreen::new;\n"),
    # --- packs: no file inputs/drop listener, no worlds import, no mods, no Mods button
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebPacks.java",
     "\tpublic static void install() {\n\t\tinstallFileInput(WebPacks::accept,",
     f"\tpublic static void install() {{\n\t\tif ({SMP}.ENABLED) {{\n\t\t\t{SMP}.installPacks();\n\t\t\treturn;\n\t\t}}\n"
     "\t\tinstallFileInput(WebPacks::accept,"),
    # --- mods: belt and braces, in case anything else ever calls WebMods.install()
    ("target_teavm_263/src/main/java/net/minecraft/client/web/mods/WebMods.java",
     "\t\tinstalled = true;\n\t\tbootedProfile = readBootedProfile();\n",
     f"\t\tinstalled = true;\n\t\tif ({SMP}.ENABLED) {{\n\t\t\treturn;\n\t\t}}\n\t\tbootedProfile = readBootedProfile();\n"),
    # --- curated packs + storage purge, before `new Minecraft(...)` scans /resourcepacks
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\t\tFile optionsFile = new File(\"/options.txt\");\n",
     f"\t\t\t{SMP}.early();\n\t\t\tFile optionsFile = new File(\"/options.txt\");\n"),
    # --- shader packs: no file input, no imports by any route, only curated packs selectable
    (SHADERS, "\t\tinstallFileInput(ShaderPacks::accept);\n",
     f"\t\tif (!{SMP}.ENABLED) {{\n\t\t\tinstallFileInput(ShaderPacks::accept);\n\t\t}}\n"),
    (SHADERS, "\tpublic static String accept(final String filename, final byte[] bytes) {\n",
     f"\tpublic static String accept(final String filename, final byte[] bytes) {{\n\t\tif ({SMP}.ENABLED) {{\n"
     "\t\t\treturn \"shader packs are provided by the server\";\n\t\t}\n"),
    (SHADERS, "\tpublic static void select(final String name) {\n",
     "\t/** SmpHeavy: a phone asks before a shader pack goes on (owner 12-24: a pack ran Safari out of memory). The gate gets\n"
     "\t *  the pack and what to run once the player says yes; false = not now (it asks, next frame). */\n"
     "\tpublic static java.util.function.BiPredicate<String, Runnable> webSelectGate;\n\n"
     f"\tpublic static void select(final String name) {{\n\t\tif ({SMP}.ENABLED && name != null"
     " && !net.minecraft.client.web.smp.SmpPacks.isShaderAllowed(name)) {\n\t\t\treturn;\n\t\t}\n"
     "\t\tif (name != null && webSelectGate != null && !name.equals(selected()) && !webSelectGate.test(name, () -> select(name))) {\n"
     "\t\t\treturn; // SmpHeavy\n\t\t}\n"),
    #     Apply & Reload (a pack on the other graphics backend) asks first too, or the page reloads without the pack
    (SHADER_SCREEN, "\t\tthis.reloading = true;\n\t\tif (this.packList != null && this.packList.getSelected() != null && !this.packList.getSelected().isHint) {\n"
     "\t\t\tShaderPacks.select(this.packList.getSelected().file);\n\t\t}\n\t\tWebSaves.flush();\n",
     "\t\tthis.reloading = true;\n\t\tif (this.packList != null && this.packList.getSelected() != null && !this.packList.getSelected().isHint) {\n"
     "\t\t\tString file = this.packList.getSelected().file;\n"
     "\t\t\tif (ShaderPacks.webSelectGate != null && !file.equals(ShaderPacks.selected())\n"
     "\t\t\t\t\t&& !ShaderPacks.webSelectGate.test(file, this::onApplyAndReload)) { // SmpHeavy: asks first\n"
     "\t\t\t\tthis.reloading = false;\n\t\t\t\treturn;\n\t\t\t}\n"
     "\t\t\tShaderPacks.select(file);\n\t\t}\n\t\tWebSaves.flush();\n"),
    # --- shader screen: installed tab only; no Browse Modrinth / Add / Remove / multi-select
    (SHADER_SCREEN, "\t\t\"No shader packs installed - switch to Browse Modrinth or drop a .zip\";",
     "\t\t\"No shader packs are available yet\"; // SmpLock"),
    (SHADER_SCREEN, "\t\tif (this.activeTab == TAB_INSTALLED) {\n\t\t\tthis.initInstalledTab();\n",
     f"\t\tif ({SMP}.ENABLED) {{\n\t\t\tthis.activeTab = TAB_INSTALLED;\n\t\t}}\n"
     "\t\tif (this.activeTab == TAB_INSTALLED) {\n\t\t\tthis.initInstalledTab();\n"),
    # (7852f0e: tabs are a MenuTabBar now) no Browse Modrinth tab at all
    (SHADER_SCREEN, "\t\t\t.addTabs(this.installedTabDef, this.modrinthTabDef)\n",
     f"\t\t\t.addTabs({SMP}.ENABLED ? new Tab[] {{this.installedTabDef}} : new Tab[] {{this.installedTabDef, this.modrinthTabDef}})\n"),
    # (select-all / clear buttons: gone upstream in 7852f0e's layout rework)
    (SHADER_SCREEN, "\t\t\t\t.width(bw3).build());\n\t\tthis.optionsButton = row1.addChild(\n",
     f"\t\t\t\t.width(bw3).build());\n\t\tif ({SMP}.ENABLED) {{ // curated packs only: no Add Pack\n"
     "\t\t\tthis.addPackButton.visible = false;\n\t\t\tthis.addPackButton.active = false;\n\t\t}\n"
     "\t\tthis.optionsButton = row1.addChild(\n"),
    (SHADER_SCREEN, "\t\tthis.updateSelectionState();\n\t}\n\n\tprivate void initModrinthTab() {\n",
     f"\t\tif ({SMP}.ENABLED && this.removeButton != null) {{\n\t\t\tthis.removeButton.visible = false;\n\t\t}}\n"
     "\t\tthis.updateSelectionState();\n\t}\n\n\tprivate void initModrinthTab() {\n"),
    (SHADER_SCREEN, "\tprivate void switchTab(final int tab) {\n",
     f"\tprivate void switchTab(final int tab) {{\n\t\tif ({SMP}.ENABLED && tab != TAB_INSTALLED) {{\n\t\t\treturn;\n\t\t}}\n"),
    (SHADER_SCREEN, "\tprivate void removeSelected() {\n",
     f"\tprivate void removeSelected() {{\n\t\tif ({SMP}.ENABLED) {{\n\t\t\treturn;\n\t\t}}\n"),
    # --- SmpGlint (owner 2026-12-10): under a WebGL shader pack, enchanted armor drew solid white / black (the mace
    #     kit's Feather Falling boots with MakeUp UltraFast). 26.3 draws armor/items WITH their glint in one pipeline
    #     (armor_cutout_no_cull_glint, item_cutout_glint, ...: core/entity + core/item with an inline glint); webcraft
    #     sent every "glint" pipeline to the pack's gbuffers_armor_glint, a glint-overlay program, so the whole boot was
    #     drawn by it (opaque, its exposure divide: white or black). They go to the pack's entity programs like the same
    #     pipeline without glint (the shimmer is lost under a pack; Iris's inline-glint API isn't in webcraft), and the
    #     cutout ones keep their alpha test. Only core/glint (a real overlay pass) stays on gbuffers_armor_glint.
    (PACK_RUNTIME, "\t\t\t\tif (loc.contains(\"eyes\")) {\n\t\t\t\t\treturn \"gbuffers_spidereyes\";\n\t\t\t\t}\n"
                   "\t\t\t\tif (loc.contains(\"glint\")) {\n\t\t\t\t\treturn \"gbuffers_armor_glint\";\n\t\t\t\t}\n",
     "\t\t\t\tif (loc.contains(\"eyes\")) {\n\t\t\t\t\treturn \"gbuffers_spidereyes\";\n\t\t\t\t}\n"
     "\t\t\t\t// SmpGlint: 26.3 *_glint pipelines here are the armor itself with an inline glint\n"),
    (PACK_RUNTIME, "\t\t\tcase \"core/item\":\n\t\t\t\tif (loc.contains(\"glint\")) {\n\t\t\t\t\treturn \"gbuffers_armor_glint\";\n\t\t\t\t}\n",
     "\t\t\tcase \"core/item\":\n\t\t\t\t// SmpGlint: the item itself with an inline glint\n"),
    #     Glint pipelines carry an extra vanilla sampler (GlintSampler; unit 1 on armor_cutout_no_cull_glint, which has
    #     no overlay sampler): units 0..3 stay vanilla's and packs start at 4, so a glint pipeline with every vanilla
    #     sampler can never land on a pack sampler.
    (PACK_RUNTIME, "\t\tint unit = world ? 3 : 0;\n",
     "\t\tint unit = world ? 4 : 0; // SmpGlint: unit 3 is vanilla's GlintSampler on 26.3 glint pipelines\n"),
    (PACK_RUNTIME, "\t\t\t\t\tfor (int u = 1; u < 3; u++) {\n",
     "\t\t\t\t\tfor (int u = 1; u < 4; u++) { // SmpGlint: units 0..3 are vanilla's\n"),
    #     And the boots still vanished / went flat grey: on those pipelines vanilla's DynamicTransforms.TextureMat is
    #     the glint's scroll matrix (for its inline glint UV), and entity programs read gl_TextureMatrix[0] from it, so
    #     the armor texture itself scrolled. Entity programs get smp_NoTexMat; set on *_glint pipelines = identity.
    (PACK_GLSL, '\t\t\tfinal String texMat0 = dynTex0 ? "iris_DynTextureMat" : "iris_TextureMatrix0";\n'
                '\t\t\tfinal String texMat0Decl = dynTex0 ? DYNAMIC_TRANSFORMS_UBO : "uniform mat4 iris_TextureMatrix0;\\n";\n',
     '\t\t\tfinal String texMat0 = dynTex0 ? "iris_smpTexMat()" : "iris_TextureMatrix0"; // SmpGlint\n'
     f'\t\t\tfinal String texMat0Decl = dynTex0 ? DYNAMIC_TRANSFORMS_UBO + "{SMP_TEXMAT}" : "uniform mat4 iris_TextureMatrix0;\\n";\n'),
    (PACK_GLSL, '\t\t\t\t\t\ts = replaceBareIfPresent(s, "textureMatrix", "iris_DynTextureMat", decls, DYNAMIC_TRANSFORMS_UBO);\n',
     f'\t\t\t\t\t\ts = replaceBareIfPresent(s, "textureMatrix", "iris_smpTexMat()", decls, DYNAMIC_TRANSFORMS_UBO + "{SMP_TEXMAT}"); // SmpGlint\n'),
    #     Then the shimmer itself (owner: "there needs to be some indication that it's enchanted"): vanilla's inline
    #     glint (GlintSampler + the scroll in TextureMat, Glint Strength option) added on top in the pack's entity
    #     programs, only on *_glint pipelines.
    (PACK_RUNTIME, '\tprivate boolean alphaTestNext;\n',
     '\tprivate boolean alphaTestNext;\n\tprivate final java.util.Map<Object, Integer> smpGlintPipes = new java.util.IdentityHashMap<>(); // SmpGlint: pipeline -> GlintSampler unit\n\tprivate final java.util.Map<Integer, int[]> smpGlintLocs = new java.util.HashMap<>(); // program -> {flag loc, last, sampler loc, last, strength loc, last}\n'),
    (PACK_RUNTIME, '\t\t\tboolean keepVanillaSampler = !vsPath.equals("core/block");\n',
     '\t\t\tboolean keepVanillaSampler = !vsPath.equals("core/block");\n\t\t\tif (loc.contains("glint") && !vsPath.equals("core/glint")) { // SmpGlint: 26.3 inline glint (TextureMat = the glint scroll)\n\t\t\t\tthis.smpGlintPipes.put(be, be instanceof com.mojang.renderpearl.backend.opengl.GlRenderPipeline smpGl\n\t\t\t\t\t? samplerSlot(f.uniformIndices(), smpGl.program(), "GlintSampler") : -1);\n\t\t\t}\n'),
    (PACK_RUNTIME, '\t\t\tthis.useWorldProgram(run, keepVanillaSampler);\n',
     '\t\t\tthis.useWorldProgram(run, keepVanillaSampler);\n\t\t\tint[] smpNt = this.smpGlintLocs.computeIfAbsent(run.program, pr -> new int[] { // SmpGlint\n\t\t\t\tGlApi.glGetUniformLocation(pr, "smp_NoTexMat"), 0, GlApi.glGetUniformLocation(pr, "smp_GlintSampler"), -1,\n\t\t\t\tGlApi.glGetUniformLocation(pr, "smp_GlintAlpha"), -1});\n\t\t\tInteger smpUnit = this.smpGlintPipes.get(pipeline);\n\t\t\tint smpV = smpUnit != null ? 1 : 0;\n\t\t\tif (smpNt[0] >= 0 && smpV != smpNt[1]) {\n\t\t\t\tGlApi.glUniform1i(smpNt[0], smpV);\n\t\t\t\tsmpNt[1] = smpV;\n\t\t\t}\n\t\t\tif (smpUnit != null) {\n\t\t\t\tif (smpNt[2] >= 0 && smpUnit >= 0 && smpUnit != smpNt[3]) {\n\t\t\t\t\tGlApi.glUniform1i(smpNt[2], smpUnit);\n\t\t\t\t\tsmpNt[3] = smpUnit;\n\t\t\t\t}\n\t\t\t\tint smpA = smpUnit < 0 ? 0 : (int) Math.round(net.minecraft.client.Minecraft.getInstance().options.glintStrength().get() * 1000.0);\n\t\t\t\tif (smpNt[4] >= 0 && smpA != smpNt[5]) {\n\t\t\t\t\tGlApi.glUniform1f(smpNt[4], smpA / 1000.0F);\n\t\t\t\t\tsmpNt[5] = smpA;\n\t\t\t\t}\n\t\t\t}\n'),
    (PACK_RUNTIME, '\t\tboolean isShadow = name.startsWith("shadow");\n\t\tString finalFrag = own && !isShadow ? this.emulateFixedPoint(frag, drawBuffers, outputs, outputTypes) : frag;\n\t\tint program = this.startLink(vs, finalFrag, name);\n',
     '\t\tboolean isShadow = name.startsWith("shadow");\n\t\tString smpVs = vs;\n\t\tif (own && !isShadow && this.linkingEntity && outputs != null && outputs.get(0) != null\n\t\t\t&& vs.contains("iris_UV0") && vs.contains("iris_smpTexMat")) { // SmpGlint: vanilla\'s inline glint, added on top\n\t\t\tString[] smpG = smpGlint(vs, frag, outputs.get(0));\n\t\t\tif (smpG != null) {\n\t\t\t\tsmpVs = smpG[0];\n\t\t\t\tfrag = smpG[1];\n\t\t\t}\n\t\t}\n\t\tString finalFrag = own && !isShadow ? this.emulateFixedPoint(frag, drawBuffers, outputs, outputTypes) : frag;\n\t\tint program = this.startLink(smpVs, finalFrag, name);\n'),
    (PACK_RUNTIME, '\tprivate static String alphaTest(final String fs, final String out0, final String directive) {\n',
     '\t/** SmpGlint: vanilla 26.3 entity.fsh\'s GLINT branch (glint = GlintAlpha * texture(GlintSampler, TextureMat * UV0);\n\t *  color.rgb += glint.rgb * glint.rgb), appended to a pack\'s entity program; on only while smp_NoTexMat is set.\n\t *  Linear x1.2 instead of squared: squared all but vanished in a pack\'s tone-mapped scene. */\n\tprivate static String[] smpGlint(final String vs, final String fs, final String out0) {\n\t\tMatcher mv = MAIN_DECL.matcher(vs);\n\t\tMatcher mf = MAIN_DECL.matcher(fs);\n\t\tif (!mv.find() || !mf.find()) {\n\t\t\treturn null;\n\t\t}\n\t\tString v = vs.substring(0, mv.start()) + "void smp_glintVMain()" + vs.substring(mv.end())\n\t\t\t+ "\\nout vec2 smp_glintUV;\\n"\n\t\t\t+ "void main() { smp_glintVMain(); smp_glintUV = (iris_DynTextureMat * vec4(iris_UV0, 0.0, 1.0)).xy; }\\n";\n\t\tString f = fs.substring(0, mf.start()) + "void smp_glintFMain()" + fs.substring(mf.end())\n\t\t\t+ "\\nin vec2 smp_glintUV;\\nuniform highp int smp_NoTexMat;\\nuniform sampler2D smp_GlintSampler;\\nuniform float smp_GlintAlpha;\\n"\n\t\t\t+ "void main() { smp_glintFMain(); if (smp_NoTexMat != 0) { vec3 smpG = smp_GlintAlpha * texture(smp_GlintSampler, smp_glintUV).rgb; "\n\t\t\t+ out0 + ".rgb += smpG * 1.2; } }\\n";\n\t\treturn new String[] {v, f};\n\t}\n\n\tprivate static String alphaTest(final String fs, final String out0, final String directive) {\n'),
    (PACK_RUNTIME, '\t\t\tif (isSampler(type) && world && (uname.equals("gtexture") || uname.equals("texture") || uname.equals("tex") || uname.equals("lightmap"))) {\n',
     '\t\t\tif (uname.startsWith("smp_")) {\n\t\t\t\tcontinue; // SmpGlint: ours, set per draw\n\t\t\t}\n\t\t\tif (isSampler(type) && world && (uname.equals("gtexture") || uname.equals("texture") || uname.equals("tex") || uname.equals("lightmap"))) {\n'),
    #     Translated packs are cached in the browser (IndexedDB) under the translator's schema version: bump it so
    #     caches from before these edits are never reused (bump the -smpN suffix whenever an edit changes translation).
    (SHADERS, '\tprivate static final String TRANSLATOR_SCHEMA_VERSION = "mw-sp-v8";\n',
     '\tprivate static final String TRANSLATOR_SCHEMA_VERSION = "mw-sp-v8-smp3"; // SmpGlint: our translator edits\n'),
    (PACK_RUNTIME, "\t\tif (loc.contains(\"solid\") || loc.contains(\"eyes\") || loc.contains(\"glint\") || loc.contains(\"beacon_beam\")\n",
     "\t\tif (loc.contains(\"solid\") || loc.contains(\"eyes\") || (loc.contains(\"glint\") && !loc.contains(\"cutout\")) || loc.contains(\"beacon_beam\") // SmpGlint\n"),
    # --- Complementary's coloured lighting and world-space reflections need Iris's custom images, which no browser has:
    #     with either on, the pack prints "Important Error: Colored Lighting is not supported on Optifine..." over the
    #     world (owner 2026-12-26). Its VERYHIGH profile and up turn them on. Both options are pinned to off: saved
    #     values are dropped (also for the compiled-shader cache key, or the old programs with the text would come
    #     back), the profiles keep them off, and their menu entries are gone.
    (PACK_OPTIONS, "\t\tout.readMenu(menuProps);\n",
     "\t\tout.readMenu(menuProps);\n\t\tout.smpPinOff(); // SmpLock\n"),
    (PACK_OPTIONS, "\tprivate static void scanPropertiesReferences(",
     "\t// SmpLock: options that can't work in a browser, and their off value (Complementary, Euphoria Patches)\n"
     "\tprivate static final Map<String, String> SMP_OFF = Map.of(\"COLORED_LIGHTING\", \"0\", \"WORLD_SPACE_REFLECTIONS\", \"-1\");\n\n"
     "\tprivate void smpPinOff() {\n"
     "\t\tfor (Map.Entry<String, String> e : SMP_OFF.entrySet()) {\n"
     "\t\t\tOption o = this.options.get(e.getKey());\n"
     "\t\t\tif (o != null) {\n"
     "\t\t\t\tif (!valuesEqual(o.defaultValue, e.getValue())) {\n\t\t\t\t\tthis.smpForced.put(o.name, e.getValue());\n\t\t\t\t}\n"
     "\t\t\t\tthis.options.put(o.name, new Option(o.name, o.bool, o.isConst, e.getValue(), List.of(e.getValue()), o.sourceComment, o.file));\n"
     "\t\t\t}\n"
     "\t\t\tfor (Profile p : this.profiles.values()) {\n\t\t\t\tp.values.computeIfPresent(e.getKey(), (k, v) -> e.getValue());\n\t\t\t}\n"
     "\t\t}\n\t}\n\n"
     "\t/** Off although the pack's own default is on: told to the pack like a changed option. */\n"
     "\tprivate final Map<String, String> smpForced = new TreeMap<>();\n\n"
     "\t/** A saved options file without the pinned options. */\n"
     "\tstatic byte[] smpUnpinned(final byte[] saved) {\n"
     "\t\tif (saved == null) {\n\t\t\treturn null;\n\t\t}\n"
     "\t\tString text = new String(saved, java.nio.charset.StandardCharsets.UTF_8);\n"
     "\t\tStringBuilder out = new StringBuilder(text.length());\n\t\tboolean cut = false;\n"
     "\t\tfor (String line : text.split(\"\\n\")) {\n"
     "\t\t\tint eq = line.indexOf('=');\n"
     "\t\t\tif (eq > 0 && SMP_OFF.containsKey(line.substring(0, eq).trim())) {\n\t\t\t\tcut = true;\n\t\t\t} else {\n"
     "\t\t\t\tout.append(line).append('\\n');\n\t\t\t}\n\t\t}\n"
     "\t\treturn cut ? out.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8) : saved;\n\t}\n\n"
     "\tprivate static void scanPropertiesReferences("),
    (PACK_OPTIONS, "\t\t\t} else if (t.length() > 2 && t.startsWith(\"[\") && t.endsWith(\"]\")) {\n",
     "\t\t\t} else if (SMP_OFF.containsKey(t) || t.equals(\"[ACT_FEATURES_SETTINGS]\")) { // SmpLock\n"
     "\t\t\t\tplaced.add(t);\n\t\t\t\tout.add(new Element(Element.Kind.EMPTY, \"\"));\n"
     "\t\t\t} else if (t.length() > 2 && t.startsWith(\"[\") && t.endsWith(\"]\")) {\n"),
    (PACK_OPTIONS, "\t\t\tif (match != null && !valuesEqual(match, o.defaultValue)) {\n\t\t\t\tout.put(o.name, match);\n\t\t\t}\n\t\t}\n\t\treturn out;\n",
     "\t\t\tif (match != null && !valuesEqual(match, o.defaultValue)) {\n\t\t\t\tout.put(o.name, match);\n\t\t\t}\n\t\t}\n"
     "\t\tout.putAll(this.smpForced); // SmpLock\n\t\treturn out;\n"),
    (SHADERS, "\t\tbyte[] b = WebSaves.readFile(optionsFile(name));\n",
     "\t\tbyte[] b = PackOptions.smpUnpinned(WebSaves.readFile(optionsFile(name))); // SmpLock\n"),
    (SHADERS, "\t\tbyte[] optBytes = WebSaves.readFile(optionsFile(name));\n",
     "\t\tbyte[] optBytes = PackOptions.smpUnpinned(WebSaves.readFile(optionsFile(name))); // SmpLock\n"),
    # --- the page keeps its own title (SMP.CUZZILLA.FUN): every window-title path (GLFW + SDL) ends in this one sink,
    #     which would rename the tab to "Minecraft 26.3". Vendored LWJGL can't see SmpLock, so the sink just does nothing.
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     '\t@JSBody(params = {"title"}, script = "document.title = title;")\n\tpublic static native void setDocumentTitle(String title);\n',
     '\t// SmpLock: the page keeps its own title (smp.cuzzilla.fun)\n'
     '\t@JSBody(params = {"title"}, script = "")\n\tpublic static native void setDocumentTitle(String title);\n'),
    # --- a pointer lock the browser grants AFTER the game left relative mode (a screen opened while the request was
    #     pending) is dropped at once; otherwise GUI clicks land outside the window (server slot -999).
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\t\tif (pointerLocked && !wasLocked) {\n\t\t\tskipLockedMoves = 1;\n",
     "\t\tif (pointerLocked && !relativeMode) { // SmpLock: late grant after a screen opened\n"
     "\t\t\texitPointerLock();\n\t\t\treturn;\n\t\t}\n"
     "\t\tif (pointerLocked && !wasLocked) {\n\t\t\tskipLockedMoves = 1;\n"),
    # --- pointer lock on Chromium (Brave report, owner 2026-12-09): upstream's #8 (in since the 7852f0e pin move) does
    #     the synthetic Esc, the Esc de-dupe and the 350 ms re-grab we used to port. We add our two guards to its
    #     "the lock dropped = Esc" test: not for a lock taken back within 300 ms of the grant, and not when the page
    #     lost focus or released the lock itself (smp-guard.js stamps document.exitPointerLock).
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\t\t\tdroppedLast = false;\n"
     "\t\t} else if (wasLocked && !pointerLocked && relativeMode && active && now() - realEscapeAt > ESC_GRACE_MS) {\n",
     "\t\t\tdroppedLast = false;\n"
     "\t\t\tsmpLockedAt = now(); // SmpLock\n"
     "\t\t} else if (wasLocked && !pointerLocked && relativeMode && active && now() - realEscapeAt > ESC_GRACE_MS\n"
     "\t\t\t\t&& now() - smpLockedAt > 300 && smpPageFocused()) { // SmpLock: our two guards\n"),
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\tprivate static final double ESC_RELOCK_DELAY_MS = 350;\n",
     "\tprivate static final double ESC_RELOCK_DELAY_MS = 350;\n\n"
     "\tprivate static double smpLockedAt = -1e9; // SmpLock: when the browser last granted the lock\n\n"
     "\t@JSBody(script = \"return document.hasFocus() && document.visibilityState === 'visible'\"\n"
     "\t\t+ \" && !(window.__smpOwnExitAt && performance.now() - window.__smpOwnExitAt < 1000);\") // smp-guard.js stamps own releases\n"
     "\tprivate static native boolean smpPageFocused();\n"),
    # --- requestPointerLock: retry without unadjustedMovement on ANY refusal or throw (upstream only retried on
    #     NotSupportedError, and a synchronous throw skipped the retry); the plain request may still be refused.
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\t\t+ \" if (p && p.catch) { p.catch(function (e) { if (e && e.name === 'NotSupportedError') { plain(); } }); } } catch (e) {} }\")\n",
     "\t\t+ \" if (p && p.catch) { p.catch(function (e) { if (document.pointerLockElement !== canvas) { plain(); } }); } } catch (e) { plain(); } }\") // SmpLock\n"),
    # --- the click that hands the cursor to the game does nothing else (owner 2026-12-27: people broke blocks on the
    #     creative test plot with it). While the game wants the mouse and the browser hasn't given it, a real mouse press
    #     only asks for it; its release is dropped too (buttonMask never had it). Touch and controller don't come
    #     through here. A browser that never gives the lock (3 presses over 3 s) still gets its clicks: playable, not dead.
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\t\tif (!pointerLocked) {\n\t\t\tmouseX = event.getOffsetX();\n\t\t\tmouseY = event.getOffsetY();\n\t\t}\n"
     "\t\tbuttonMask |= 1 << (button - 1);\n\t\tSDLEventQueue.pushButton(true,",
     "\t\tif (smpTakesCursor()) { // SmpLock\n\t\t\trequestPointerLock(canvas);\n\t\t\treturn;\n\t\t}\n"
     "\t\tif (!pointerLocked) {\n\t\t\tmouseX = event.getOffsetX();\n\t\t\tmouseY = event.getOffsetY();\n\t\t}\n"
     "\t\tbuttonMask |= 1 << (button - 1);\n\t\tSDLEventQueue.pushButton(true,"),
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\tprivate static void onMouseDown(MouseEvent event) {\n",
     "\tprivate static int smpTaken; // SmpLock: presses that only asked for the cursor, since it was last given\n"
     "\tprivate static double smpTakenAt;\n\n"
     "\t/** The game wants the mouse and doesn't have it: the next click only takes it (SmpClick shows that). */\n"
     "\tpublic static boolean smpWantsCursor() {\n"
     "\t\treturn active && relativeMode && !pointerLocked && canvas != null && !smpNoLock()\n"
     "\t\t\t&& !(smpTaken >= 3 && now() - smpTakenAt > 3000);\n\t}\n\n"
     "\tprivate static boolean smpTakesCursor() {\n"
     "\t\tif (!smpWantsCursor()) {\n\t\t\treturn false;\n\t\t}\n"
     "\t\tif (smpTaken++ == 0) {\n\t\t\tsmpTakenAt = now();\n\t\t}\n\t\treturn true;\n\t}\n\n"
     "\t// no lock to wait for: the browser has none, or our touch controls are on (smp-touch.js refuses it then)\n"
     "\t@JSBody(script = \"return !Element.prototype.requestPointerLock || !!document.querySelector('.st-on');\")\n"
     "\tprivate static native boolean smpNoLock();\n\n"
     "\tprivate static void onMouseDown(MouseEvent event) {\n"),
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\t\t\tsmpLockedAt = now(); // SmpLock\n",
     "\t\t\tsmpLockedAt = now(); // SmpLock\n\t\t\tsmpTaken = 0;\n"),
    # --- and moving the mouse before that click doesn't turn the view (measured 12-27: 320 px on a fresh page = 48 degrees;
    #     taking the lock can also send one jump to the page's corner BEFORE pointerlockchange = 96 degrees). For 600 ms after
    #     the game starts wanting the mouse small moves still count: closing a menu with Esc gets the lock ~350 ms later.
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\t\t} else {\n\t\t\tmouseX = event.getOffsetX();\n\t\t\tmouseY = event.getOffsetY();\n\t\t}\n"
     "\t\tSDLEventQueue.pushMotion(canvasWindowId(), buttonMask, mouseX, mouseY, dx, dy);",
     "\t\t} else {\n\t\t\tif (smpDropsMove(dx, dy)) { // SmpLock\n\t\t\t\treturn;\n\t\t\t}\n"
     "\t\t\tmouseX = event.getOffsetX();\n\t\t\tmouseY = event.getOffsetY();\n\t\t}\n"
     "\t\tSDLEventQueue.pushMotion(canvasWindowId(), buttonMask, mouseX, mouseY, dx, dy);"),
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\tprivate static void onMouseMove(MouseEvent event) {\n",
     "\tprivate static double smpWantedAt = -1e9; // SmpLock: when the game last started wanting the mouse\n\n"
     "\t/** A move without the lock while the game wants the mouse: not a look. */\n"
     "\tprivate static boolean smpDropsMove(float dx, float dy) {\n"
     "\t\tif (!relativeMode) {\n\t\t\treturn false;\n\t\t}\n"
     "\t\tif (canvas != null && isPointerLocked(canvas)) {\n\t\t\treturn true; // the lock's own jump, just before pointerlockchange\n\t\t}\n"
     "\t\treturn smpWantsCursor() && (now() - smpWantedAt > 600 || Math.max(Math.abs(dx), Math.abs(dy)) > SPIKE_FLOOR);\n\t}\n\n"
     "\tprivate static void onMouseMove(MouseEvent event) {\n"),
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\t\trelativeMode = enabled;\n",
     "\t\tif (enabled && !relativeMode) { // SmpLock\n\t\t\tsmpWantedAt = now();\n\t\t}\n\t\trelativeMode = enabled;\n"),
    # --- controller (overlay SmpGamepad): one public way in for synthetic input, the same path upstream's touch
    #     buttons use (kinds 0 key, 1 mouse button, 2 absolute move, 3 relative move, 4 text) + 5 = wheel. Vendored
    #     LWJGL can't see our classes, so the overlay calls in.
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\tprivate static void onTouchInput(int kind, double x, double y) {\n",
     "\tpublic static void smpInput(int kind, double x, double y) { // SmpGamepad / smp-touch\n"
     "\t\tif (kind == 5) {\n\t\t\tif (active) {\n"
     "\t\t\t\tSDLEventQueue.pushWheel(canvasWindowId(), 0f, (float) y, mouseX, mouseY, 0, (int) Math.signum(y));\n"
     "\t\t\t}\n\t\t\treturn;\n\t\t}\n\t\tonTouchInput(kind, x, y);\n\t}\n\n"
     # (Caps Lock aside: a Mac says "down" when it is switched on and "up" only when it is switched off)
     "\t/** A key or a mouse button is held right now. */\n"
     "\tpublic static boolean smpHeld() { // SmpPresent\n\t\tif (buttonMask != 0) {\n\t\t\treturn true;\n\t\t}\n"
     "\t\tfor (int scancode = 1; scancode < SDLKeymap.SCANCODE_COUNT; scancode++) {\n"
     "\t\t\tif (scancode != SDLKeymap.SC_CAPSLOCK && held(scancode)) {\n\t\t\t\treturn true;\n\t\t\t}\n\t\t}\n\t\treturn false;\n\t}\n\n"
     "\tprivate static void onTouchInput(int kind, double x, double y) {\n"),
    # --- synthetic keys: upstream's GLFW → SDL table (built for its touch keys) has no arrows / Delete / Home / End /
    #     Page / F-keys, so smpInput dropped them silently: the gamepad's d-pad menu focus and chat cursor need arrows
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLKeymap.java",
     "\t\t\tcase 342: return SC_LALT;\n",
     "\t\t\tcase 342: return SC_LALT;\n"
     "\t\t\tcase 261: return SC_DELETE; // SmpLock: synthetic keys (SmpGamepad / SmpTouch)\n"
     "\t\t\tcase 262: return SC_RIGHT;\n\t\t\tcase 263: return SC_LEFT;\n"
     "\t\t\tcase 264: return SC_DOWN;\n\t\t\tcase 265: return SC_UP;\n"
     "\t\t\tcase 266: return SC_PAGEUP;\n\t\t\tcase 267: return SC_PAGEDOWN;\n"
     "\t\t\tcase 268: return SC_HOME;\n\t\t\tcase 269: return SC_END;\n"),
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLKeymap.java",
     "\t\tif (glfwKey >= '1' && glfwKey <= '9') {\n",
     "\t\tif (glfwKey >= 290 && glfwKey <= 301) { // SmpLock: F1-F12\n\t\t\treturn SC_F1 + glfwKey - 290;\n\t\t}\n"
     "\t\tif (glfwKey >= '1' && glfwKey <= '9') {\n"),
    # --- touch look (owner, 2026-12-07, iPhone): a finger drag in the world went through vanilla's mouse path 1:1, so
    #     a full-width swipe turned ~120 degrees at default sensitivity. 2.5x until phase 3's own touch slider.
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\t\t\tif (kind == 3) {\n\t\t\t\tmouseX = clamp(mouseX + (float) x, cssWidth());\n",
     "\t\t\tif (kind == 3) {\n\t\t\t\tif (relativeMode) { // SmpLock: touch look sensitivity\n"
     "\t\t\t\t\tx *= 2.5;\n\t\t\t\t\ty *= 2.5;\n\t\t\t\t}\n"
     "\t\t\t\tmouseX = clamp(mouseX + (float) x, cssWidth());\n"),
    # --- one output with a limiter for the game, the guns and the cars (overlay SmpOut, client/smp-limiter.js)
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebAudio.java",
     "\t\t\tctx = new AudioContext();\n",
     "\t\t\tctx = net.minecraft.client.web.smp.SmpOut.context(); // SmpOut\n"),
    # --- links (smp-guard.js section 9): iOS blocks window.open from the game loop; our opener switches game pages in
    #     the same tab (every device), opens other links in a new tab on a PC and offers a "tap to open" button on touch. (Upstream's
    #     'noopener' also made window.open return null, so it always copied the URL as if blocked.)
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t@JSBody(params = { \"url\" }, script = \"try { return !!window.open(url, '_blank', 'noopener,noreferrer'); }\"\n",
     "\t@JSBody(params = { \"url\" }, script = \"try { if (window.__smpOpen) { return !!window.__smpOpen(url); }\" // SmpLock\n"
     "\t\t+ \" return !!window.open(url, '_blank', 'noopener,noreferrer'); }\"\n"),
    # --- links, second path: Server Links and chat links go through SDL_OpenURL → SDLBrowser.openWindow, not
    #     WebMain.openUri (owner, iPhone: links still did nothing after the WebMain hook). Same opener.
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\t@JSBody(params = {\"url\"}, script = \"try { var w = window.open(url, '_blank');",
     "\t@JSBody(params = {\"url\"}, script = \"try { if (window.__smpOpen) { return !!window.__smpOpen(url); }\" // SmpLock\n"
     "\t\t+ \" var w = window.open(url, '_blank');"),
    # --- fullscreen keyboard lock (owner 12-22: "the windows button is disabled in fullscreen, just make it disable the
    #     browser hotkeys"): upstream's lock() takes EVERY key, the Windows key included. Every key but the Windows keys
    #     (and Print Screen, the system's screenshot key; F2 is the game's): browser shortcuts (Ctrl+W/T/N, Ctrl+Tab, F5,
    #     F11, the browser back key...) still go to the game, and Escape stays in, so holding it still leaves fullscreen.
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\t\t+ \"  var p = navigator.keyboard.lock(); if (p && p.catch) { p.catch(function () {}); }\"\n",
     "\t\t+ \"  var k = ['Escape', 'Tab', 'CapsLock', 'ShiftLeft', 'ShiftRight', 'ControlLeft', 'ControlRight', 'AltLeft',\" // SmpLock\n"
     "\t\t+ \"   'AltRight', 'Space', 'Enter', 'Backspace', 'Delete', 'Insert', 'Home', 'End', 'PageUp', 'PageDown',\"\n"
     "\t\t+ \"   'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight', 'Backquote', 'Minus', 'Equal', 'BracketLeft',\"\n"
     "\t\t+ \"   'BracketRight', 'Backslash', 'Semicolon', 'Quote', 'Comma', 'Period', 'Slash', 'IntlBackslash', 'IntlRo',\"\n"
     "\t\t+ \"   'IntlYen', 'ContextMenu', 'NumLock', 'ScrollLock', 'Pause', 'NumpadAdd', 'NumpadSubtract',\"\n"
     "\t\t+ \"   'NumpadMultiply', 'NumpadDivide', 'NumpadDecimal', 'NumpadEnter', 'NumpadEqual', 'NumpadComma',\"\n"
     "\t\t+ \"   'BrowserBack', 'BrowserForward', 'BrowserRefresh', 'BrowserHome', 'BrowserSearch', 'BrowserFavorites',\"\n"
     "\t\t+ \"   'BrowserStop'], i;\"\n"
     "\t\t+ \"  for (i = 0; i < 26; i++) { k.push('Key' + String.fromCharCode(65 + i)); }\"\n"
     "\t\t+ \"  for (i = 0; i < 10; i++) { k.push('Digit' + i, 'Numpad' + i); }\"\n"
     "\t\t+ \"  for (i = 1; i <= 24; i++) { k.push('F' + i); }\"\n"
     "\t\t+ \"  var p = navigator.keyboard.lock(k); if (p && p.catch) { p.catch(function () {}); }\"\n"),
    # --- F11 while the game loaded (smp-guard.js section 14): it finds the page in fullscreen already, and locks the keys then too
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/sdl/SDLBrowser.java",
     "\t\tdocumentFullscreen = isDocumentFullscreen();\n\t\trecordGeometry();\n",
     "\t\tdocumentFullscreen = isDocumentFullscreen();\n\t\tif (documentFullscreen) {\n\t\t\tlockKeyboard();\n\t\t}\n\t\trecordGeometry();\n"),
    # --- first visit (owner 2026-12-21): the game starts once the gun pack is stored, so resources load once (the pack
    #     arriving in the world reloaded everything: ~1 GB peak on a phone). SmpPacks.beforeBoot shows the progress on
    #     the boot screen and gives up after 60 s or a failed download (then the pack loads in the world, as before).
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\tWebSaves.restore(() -> boot(canvas));\n",
     "\t\tWebSaves.restore(() -> net.minecraft.client.web.smp.SmpPacks.beforeBoot(() -> boot(canvas))); // SmpLock: first visit\n"),
    # --- input badges: the embedded icon pack (SmpPacks.writeIcons, run by SmpLock.early above) is switched on in
    #     options.txt before Minecraft reads it: on from the first frame, no resource reload
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\t\t\tnet.minecraft.client.OptionsStorage.write(optionsFile, seedFastOptions());\n\t\t\t}\n",
     "\t\t\t\tnet.minecraft.client.OptionsStorage.write(optionsFile, seedFastOptions());\n\t\t\t}\n"
     "\t\t\tnet.minecraft.client.web.smp.SmpPacks.enableIcons(optionsFile); // SmpLock: input-badge icons\n"
     "\t\t\tnet.minecraft.client.web.smp.SmpToasts.bootOptions(optionsFile); // SmpLock: no beginner pop-ups\n"
     "\t\t\tnet.minecraft.client.web.smp.SmpHud.bootOptions(optionsFile); // SmpLock: our keys + zoom on C\n"),
    # --- touch controls are ours (client/smp-touch.js + overlay SmpTouch): upstream's Java touch grid never installs
    #     (its JS overlay isn't loaded either: INDEX_EDITS)
    ("target_teavm_263/vendor/lwjgl/org/lwjgl/glfw/BrowserTouch.java",
     "        if (!canvas || !navigator.maxTouchPoints) return null;\n",
     "        return null; // SmpLock: client/smp-touch.js replaces this layer\n"),
    # --- proximity voice: camera pose + nearby players to client/smp-voice.js every frame
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\t\tminecraft.runFrame();\n\t\t\tnet.minecraft.client.renderer.texture.CubeMapTexture.tickDeferredWorldEvict(minecraft);\n",
     "\t\t\tminecraft.runFrame();\n\t\t\tnet.minecraft.client.web.smp.SmpLock.frame(); // SmpLock: voice pose, packs\n"
     "\t\t\tnet.minecraft.client.renderer.texture.CubeMapTexture.tickDeferredWorldEvict(minecraft);\n"),
    # --- V-Sync always on (SmpLock.enforceOptions also keeps the option itself on)
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\t\t: FRAME_PACER.nextDelayMs(minecraft.options.enableVsync().get(),\n",
     f"\t\t\t: FRAME_PACER.nextDelayMs({SMP}.ENABLED || minecraft.options.enableVsync().get(),\n"),
    # --- splash: webcraft hides the page splash on the first game frame, which is when vanilla's red Mojang loading
    #     overlay takes over. Keep the smp.cuzzilla.fun splash up until the first resource reload is done and that
    #     overlay has faded (~1 s), with a longer safety timeout for slow machines.
    ("target_teavm_263/wasm-gc/minecraft-web-shell.js",
     '\t\t\tT.mark("firstFrame");\n\t\t\thideSplash();\n',
     '\t\t\tT.mark("firstFrame"); // SmpLock: splash stays until the loading overlay is gone (below)\n'),
    ("target_teavm_263/wasm-gc/minecraft-web-shell.js",
     '\t\t\tT.mark("resourcesLoaded");\n\t\t\tT.emit("reloaded");\n',
     '\t\t\tT.mark("resourcesLoaded");\n\t\t\tT.emit("reloaded");\n'
     '\t\t\tsetTimeout(hideSplash, 1100); // SmpLock: after vanilla LoadingOverlay\'s 1 s fade-out\n'),
    ("target_teavm_263/wasm-gc/minecraft-web-shell.js",
     "\t\tsplashTimer = setTimeout(hideSplash, 20000);\n",
     "\t\tsplashTimer = setTimeout(hideSplash, 90000); // SmpLock: was 20 s; the splash now also covers the resource load\n"),
    # --- skins: every player's skin comes from our own /skins (offline UUIDs are v3: don't skip them)
    (REMOTE_SKINS, "if (url.isEmpty() && id.version() != 4) {",
     f"if (url.isEmpty() && id.version() != 4 && !{SMP}.ENABLED) {{"),
    (REMOTE_SKINS, 'fetchDirectPngJs("https://mc-heads.net/skin/" + rawId, "https://minotar.net/skin/" + rawId, (ok, pngBytes) -> {',
     f'fetchDirectPngJs({SMP}.ENABLED ? {SKINS}.url(rawId) : "https://mc-heads.net/skin/" + rawId,'
     f' {SMP}.ENABLED ? {SKINS}.url(rawId) : "https://minotar.net/skin/" + rawId, (ok, pngBytes) -> {{'),
    (REMOTE_SKINS, 'PlayerModelType model = PlayerModelType.byLegacyServicesName(knownModel.isEmpty() ? "classic" : knownModel);',
     f'PlayerModelType model = PlayerModelType.byLegacyServicesName({SMP}.ENABLED ? {SKINS}.model(rawId)'
     ' : (knownModel.isEmpty() ? "classic" : knownModel));'),
]

# Hidden settings (owner 2026-12-23, overlay SmpOptions): webcraft's options list asks SmpOptions which options to drop,
# its exclusive-fullscreen check gets 26.3's key name, the Skin screen's Cape button goes, and a section never ends on a
# half row with a gap: a lone option at a section's end becomes full width, and a button whose partner was hidden waits
# for the next row's option (Accessibility: Controls... pairs up instead of standing alone).
WEB_OPTIONS = "target_teavm_263/src/main/java/net/minecraft/client/web/WebOptionsList.java"
EDITS += [
    (WEB_OPTIONS, "\t\treturn option == options.exclusiveFullscreen()\n",
     "\t\treturn net.minecraft.client.web.smp.SmpOptions.hidden(option) // SmpOptions: hidden + pinned settings\n"
     "\t\t\t|| option == options.exclusiveFullscreen()\n"),
    (WEB_OPTIONS, 'Component.translatable("options.fullscreen.resolution")',
     'Component.translatable("options.fullscreen.exclusive.mode")'),
    (WEB_OPTIONS, "\tprivate Component pendingHeader;\n",
     "\tprivate Component pendingHeader;\n"
     "\tprivate @Nullable AbstractWidget smpPendingWidget; // SmpOptions: a button whose partner was hidden\n"
     "\tprivate @Nullable OptionInstance<?> smpPendingOption; // SmpOptions: the odd one out of a group, for the next group\n\n"
     "\t/** SmpOptions: what's still waiting goes in as a row of its own, full width (end of a section / the list). */\n"
     "\tpublic void smpFlush() {\n"
     "\t\tif (this.smpPendingOption != null) {\n\t\t\tOptionInstance<?> o = this.smpPendingOption;\n\t\t\tthis.smpPendingOption = null;\n"
     "\t\t\tflushHeader();\n\t\t\tsuper.addBig(o);\n\t\t}\n"
     "\t\tif (this.smpPendingWidget != null) {\n\t\t\tAbstractWidget w = this.smpPendingWidget;\n\t\t\tthis.smpPendingWidget = null;\n"
     "\t\t\tflushHeader();\n\t\t\tsuper.addBig(w);\n\t\t}\n\t}\n\n"
     "\t@Override\n\tpublic void addSmall(java.util.List<AbstractWidget> widgets) { // SmpOptions: Skin Customization (Cape)\n"
     "\t\tList<AbstractWidget> kept = new ArrayList<>(widgets.size());\n"
     "\t\tfor (AbstractWidget w : widgets) {\n\t\t\tif (!net.minecraft.client.web.smp.SmpOptions.hiddenWidget(w)) {\n\t\t\t\tkept.add(w);\n\t\t\t}\n\t\t}\n"
     "\t\tif (kept.size() % 2 == 1 && this.smpPendingOption != null) { // an odd row takes the waiting option (Controls: Controller...)\n"
     "\t\t\tOptionInstance<?> o = this.smpPendingOption;\n\t\t\tthis.smpPendingOption = null;\n"
     "\t\t\tkept.add(0, o.createButton(Minecraft.getInstance().options));\n"
     "\t\t} else if (kept.size() % 2 == 1 && this.smpPendingWidget != null) {\n"
     "\t\t\tkept.add(0, this.smpPendingWidget);\n\t\t\tthis.smpPendingWidget = null;\n\t\t}\n"
     "\t\tAbstractWidget smpLast = null; // a hidden one made the row odd (Skin: Cape gone): the last goes full width\n"
     "\t\tif (kept.size() % 2 == 1 && kept.size() < widgets.size()) {\n\t\t\tsmpLast = kept.remove(kept.size() - 1);\n\t\t}\n"
     "\t\tif (!kept.isEmpty()) {\n\t\t\tsmpFlush();\n\t\t\tflushHeader();\n\t\t\tsuper.addSmall(kept);\n\t\t}\n"
     "\t\tif (smpLast != null) {\n\t\t\taddBig(smpLast);\n\t\t}\n\t}\n"),
    # a group of options: the odd one left from the last group joins it first; this group's odd one waits for the next
    (WEB_OPTIONS, "\t\tif (!kept.isEmpty()) {\n\t\t\tflushHeader();\n\t\t\tsuper.addSmall(kept.toArray(new OptionInstance<?>[0]));\n\t\t}\n",
     "\t\tif (this.smpPendingOption != null && !kept.isEmpty()) { // SmpOptions: no half rows\n"
     "\t\t\tkept.add(0, this.smpPendingOption);\n\t\t\tthis.smpPendingOption = null;\n\t\t}\n"
     "\t\tif (this.smpPendingWidget != null && !kept.isEmpty()) {\n"
     "\t\t\tAbstractWidget w = this.smpPendingWidget;\n\t\t\tthis.smpPendingWidget = null;\n\t\t\tOptionInstance<?> first = kept.remove(0);\n"
     "\t\t\tflushHeader();\n\t\t\tsuper.addSmall(first.createButton(Minecraft.getInstance().options), first, w);\n\t\t}\n"
     "\t\tif (kept.size() % 2 == 1) {\n\t\t\tthis.smpPendingOption = kept.remove(kept.size() - 1);\n\t\t}\n"
     "\t\tif (!kept.isEmpty()) {\n\t\t\tflushHeader();\n\t\t\tsuper.addSmall(kept.toArray(new OptionInstance<?>[0]));\n\t\t}\n"),
    (WEB_OPTIONS, "\t\t} else if (secondOption != null) {\n\t\t\taddSmall(secondOption, null);\n\t\t}\n",
     "\t\t} else if (secondOption != null) {\n\t\t\tsmpFlush();\n\t\t\tthis.smpPendingWidget = secondOption; // SmpOptions: pairs with the next option\n\t\t}\n"),
    (WEB_OPTIONS, "\tpublic void addHeader(Component text) {\n\t\tthis.pendingHeader = text;\n",
     "\tpublic void addHeader(Component text) {\n\t\tsmpFlush(); // SmpOptions: the last section's odd one ends it, full width\n\t\tthis.pendingHeader = text;\n"),
    # anything else added first lets the waiting option in, in order
    (WEB_OPTIONS, "\t\tif (!hidden(option)) {\n\t\t\tflushHeader();\n\t\t\tsuper.addBig(option);\n",
     "\t\tif (!hidden(option)) {\n\t\t\tsmpFlush(); // SmpOptions\n\t\t\tflushHeader();\n\t\t\tsuper.addBig(option);\n"),
    (WEB_OPTIONS, "\tpublic void addBig(AbstractWidget widget) {\n\t\tflushHeader();\n",
     "\tpublic void addBig(AbstractWidget widget) {\n\t\tsmpFlush(); // SmpOptions\n\t\tflushHeader();\n"),
    (WEB_OPTIONS, "@Nullable AbstractWidget secondOption) {\n\t\tflushHeader();\n",
     "@Nullable AbstractWidget secondOption) {\n\t\tsmpFlush(); // SmpOptions\n\t\tflushHeader();\n"),
    (WEB_OPTIONS, "\t\tif (!hidden(firstOptionInstance)) {\n\t\t\tflushHeader();\n",
     "\t\tif (!hidden(firstOptionInstance)) {\n\t\t\tsmpFlush(); // SmpOptions\n\t\t\tflushHeader();\n"),
    # the chunk-mesh budget per frame followed Max Framerate, which is pinned to Unlimited now: the measured display rate
    ("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
     "\t\tint limit = minecraft.options.framerateLimit().get();\n",
     f"\t\tint limit = {SMP}.ENABLED ? net.minecraft.client.web.smp.SmpOptions.presentedFps() : minecraft.options.framerateLimit().get();\n"),
]

# TV spike: a transparent canvas, so a player behind it shows through the screen's hole (?noalpha=1: as before).
# The game leaves alpha below 1 in ordinary frames (the world is cleared with the fog colour at alpha 0, which stays between
# the sky's edge and the end of the ground), and a transparent canvas showed the page there: a dark band along the horizon.
# So the copy to the canvas writes alpha 1; only a frame with a TV's hole keeps its own (SmpTvHole, GlCommandEncoder below).
_GL_API = "game263-teavm/src/main/java/com/mojang/renderpearl/backend/opengl/GlApi.java"
EDITS += [
    (_GL_API, "\t\t\"gl\", \"tex\", \"copyW\", \"copyH\", \"destY\", \"needClear\",\n",
     "\t\t\"gl\", \"tex\", \"copyW\", \"copyH\", \"destY\", \"needClear\", \"keepAlpha\",\n"),
    (_GL_API, "\t\tWebGL2RenderingContext gl, WebGLTexture tex, int copyW, int copyH, int destY, boolean needClear,\n",
     "\t\tWebGL2RenderingContext gl, WebGLTexture tex, int copyW, int copyH, int destY, boolean needClear, boolean keepAlpha,\n"),
    (_GL_API, "\t\t\tgl, tex, copyW, copyH, destY, needClear,\n", "\t\t\tgl, tex, copyW, copyH, destY, needClear, smpHole,\n"),
    (_GL_API, "uniform ivec2 uOff;out vec4 oCol;void main(){oCol=texelFetch(uTex,ivec2(gl_FragCoord.xy)-uOff,0);}",
     "uniform ivec2 uOff;uniform bool uKeep;out vec4 oCol;void main(){oCol=texelFetch(uTex,ivec2(gl_FragCoord.xy)-uOff,0);if(!uKeep)oCol.a=1.0;}"),
    (_GL_API, "uOff: gl.getUniformLocation(prog, 'uOff'), vao:", "uOff: gl.getUniformLocation(prog, 'uOff'), uKeep: gl.getUniformLocation(prog, 'uKeep'), vao:"),
    (_GL_API, "\t\t+ \" gl.uniform2i(p.uOff, 0, destY);\"\n",
     "\t\t+ \" gl.uniform2i(p.uOff, 0, destY); gl.uniform1i(p.uKeep, keepAlpha ? 1 : 0);\"\n"),
    # What SmpTvHole changed with raw GL goes back to what the engine's books say. Never gl.getParameter in a frame: it waits until the
    # card has done all that is queued (up to 1 s a call on a busy one, 2026-12-30). webcraft's own copy to the canvas does it this way too.
    (_GL_API, "\tprivate static int drawFramebuffer;\n",
     "\t/** SmpTvHole: program, vertex array, framebuffers and this texture unit as the engine has them (unit -1: not touched). */\n"
     "\tpublic static void smpRebind(final int unit) {\n"
     "\t\tgl.useProgram(currentProgram > 0 && currentProgram < programs.size() ? programs.get(currentProgram) : null);\n"
     "\t\tgl.bindVertexArray(currentVertexArray > 0 && currentVertexArray < vertexArrays.size() ? vertexArrays.get(currentVertexArray) : null);\n"
     "\t\tgl.bindFramebuffer(36009, drawFramebuffer > 0 && drawFramebuffer < framebuffers.size() ? framebuffers.get(drawFramebuffer) : null);\n"
     "\t\tgl.bindFramebuffer(36008, readFramebuffer > 0 && readFramebuffer < framebuffers.size() ? framebuffers.get(readFramebuffer) : null);\n"
     "\t\tsmpRebindUnit(unit);\n\t}\n"
     "\t/** This texture unit's texture and sampler as the engine has them, and its active unit (unit -1: nothing). */\n"
     "\tpublic static void smpRebindUnit(final int unit) {\n"
     "\t\tif (unit >= 0) {\n"
     "\t\t\tint t = boundTexture2D[unit], s = samplerByUnit[unit];\n"
     "\t\t\tgl.activeTexture(33984 + unit);\n"
     "\t\t\tgl.bindTexture(3553, t > 0 && t < textures.size() ? textures.get(t) : null);\n"
     "\t\t\tgl.bindSampler(unit, s > 0 && s < samplers.size() ? samplers.get(s) : null);\n"
     "\t\t\tif (activeUnit < 0 || activeUnit >= TEXTURE_UNITS) {\n\t\t\t\tactiveUnit = 0;\n\t\t\t}\n"
     "\t\t\tgl.activeTexture(33984 + activeUnit);\n"
     "\t\t}\n"
     "\t}\n"
     "\t/** Viewport and scissor box as last set, x y w h each (w -1: not yet). */\n"
     "\tpublic static void smpRects(final int[] to) {\n"
     "\t\tSystem.arraycopy(viewportShadow, 0, to, 0, 4);\n"
     "\t\tSystem.arraycopy(scissorShadow, 0, to, 4, 4);\n"
     "\t}\n"
     "\t/** The bound framebuffer's draw buffers as last set, null = never (a new one draws to its first). */\n"
     "\tpublic static int[] smpDrawBuffers() {\n"
     "\t\treturn drawFramebuffer < drawBuffersByFramebuffer.length ? drawBuffersByFramebuffer[drawFramebuffer] : null;\n"
     "\t}\n"
     "\tpublic static void smpDrawBuffersAgain() {\n\t\tsubmitDrawBuffers(smpDrawBuffers());\n\t}\n"
     # SmpLens: what hangs on each framebuffer (webcraft keeps no book of it). Only ever changed through this class; packs swap textures
     # under the same framebuffer every frame, so it is noted at the attaching, never remembered from an earlier look.
     "\t/** Viewport and scissor box again, after raw GL moved them. */\n"
     "\tpublic static void smpRectsAgain() {\n"
     "\t\tif (viewportShadow[2] >= 0) {\n\t\t\tgl.viewport(viewportShadow[0], viewportShadow[1], viewportShadow[2], viewportShadow[3]);\n\t\t}\n"
     "\t\tif (scissorShadow[2] >= 0) {\n\t\t\tgl.scissor(scissorShadow[0], scissorShadow[1], scissorShadow[2], scissorShadow[3]);\n\t\t}\n"
     "\t}\n"
     "\tpublic static WebGLFramebuffer smpFramebuffer(final int id) { return id > 0 && id < framebuffers.size() ? framebuffers.get(id) : null; }\n"
     "\t/** By framebuffer: the textures on its colour attachments 0-7, on its stencil (8), and its read buffer (9). */\n"
     "\tprivate static int[][] smpHung = new int[64][];\n"
     "\tprivate static boolean[] smpInteger = new boolean[256]; // by texture: an integer format\n"
     "\tprivate static int[] smpHung(final int fb) {\n"
     "\t\tif (fb >= smpHung.length) {\n\t\t\tsmpHung = java.util.Arrays.copyOf(smpHung, Math.max(fb + 1, smpHung.length * 2));\n\t\t}\n"
     "\t\tif (smpHung[fb] == null) {\n\t\t\tsmpHung[fb] = new int[10];\n\t\t\tsmpHung[fb][9] = 36064;\n\t\t}\n"
     "\t\treturn smpHung[fb];\n\t}\n"
     "\tprivate static void smpHang(final int target, final int attachment, final int texture) {\n"
     "\t\tint fb = target == 36008 ? readFramebuffer : drawFramebuffer;\n"
     "\t\tint slot = attachment >= 36064 && attachment < 36072 ? attachment - 36064 : attachment == 36128 || attachment == 33306 ? 8 : -1;\n"
     "\t\tif (fb > 0 && slot >= 0) {\n\t\t\tsmpHung(fb)[slot] = texture;\n\t\t}\n\t}\n"
     "\tprivate static void smpForgetTexture(final int texture) { // made or deleted: its number may have been another's\n"
     "\t\tif (texture <= 0) {\n\t\t\treturn;\n\t\t}\n"
     "\t\tif (texture < smpInteger.length) {\n\t\t\tsmpInteger[texture] = false;\n\t\t}\n"
     "\t\tfor (int[] hung : smpHung) {\n\t\t\tfor (int i = 0; hung != null && i < 9; i++) {\n\t\t\t\tif (hung[i] == texture) {\n\t\t\t\t\thung[i] = 0;\n\t\t\t\t}\n\t\t\t}\n\t\t}\n\t}\n"
     "\tprivate static void smpFormat(final int target, final int internal) {\n"
     "\t\tif (target == 3553 && activeUnit >= 0 && activeUnit < TEXTURE_UNITS) {\n"
     "\t\t\tint t = boundTexture2D[activeUnit];\n"
     "\t\t\tif (t >= smpInteger.length) {\n\t\t\t\tsmpInteger = java.util.Arrays.copyOf(smpInteger, Math.max(t + 1, smpInteger.length * 2));\n\t\t\t}\n"
     # R8I .. RG32UI, RGBA32UI .. RGB8I, RGB10_A2UI
     "\t\t\tsmpInteger[Math.max(0, t)] = internal >= 33329 && internal <= 33340 || internal >= 36208 && internal <= 36239 || internal == 36975;\n"
     "\t\t}\n\t}\n"
     "\t/** The bound framebuffer's draw buffers: how many << 8 | a bit for each that has a texture our shaders can write (not an integer one). */\n"
     "\tpublic static int smpPaintable() {\n"
     "\t\tif (drawFramebuffer <= 0) {\n\t\t\treturn 0;\n\t\t}\n"
     "\t\tint[] bufs = smpDrawBuffers(), hung = smpHung(drawFramebuffer);\n"
     "\t\tint n = 0, bits = 0;\n"
     "\t\tfor (int i = 0; i < (bufs == null ? 1 : Math.min(8, bufs.length)); i++) {\n"
     "\t\t\tif (bufs == null || bufs[i] != 0) {\n"
     "\t\t\t\tn = i + 1;\n"
     "\t\t\t\tif (hung[i] > 0 && !(hung[i] < smpInteger.length && smpInteger[hung[i]])) {\n\t\t\t\t\tbits |= 1 << i;\n\t\t\t\t}\n"
     "\t\t\t}\n\t\t}\n"
     "\t\treturn n << 8 | bits;\n\t}\n"
     "\t/** The bound framebuffer's stencil texture (0: none) / its read buffer. */\n"
     "\tpublic static int smpStencilTexture() { return drawFramebuffer > 0 ? smpHung(drawFramebuffer)[8] : 0; }\n"
     "\tpublic static int smpReadBuffer() { return drawFramebuffer > 0 ? smpHung(drawFramebuffer)[9] : 36064; }\n"
     "\tprivate static int drawFramebuffer;\n"),
    (_GL_API, "\tprivate static void forgetMipRange(final int texture) {\n",
     "\tprivate static void forgetMipRange(final int texture) {\n\t\tsmpForgetTexture(texture);\n"),
    (_GL_API, "\tprivate static void forgetDrawBuffers(final int framebuffer) {\n",
     "\tprivate static void forgetDrawBuffers(final int framebuffer) {\n"
     "\t\tif (framebuffer > 0 && framebuffer < smpHung.length) {\n\t\t\tsmpHung[framebuffer] = null;\n\t\t}\n"),
    (_GL_API, "\tpublic static void glReadBuffer(int mode) { gl.readBuffer(mode); }\n",
     "\tpublic static void glReadBuffer(int mode) {\n\t\tif (readFramebuffer > 0) {\n\t\t\tsmpHung(readFramebuffer)[9] = mode;\n\t\t}\n\t\tgl.readBuffer(mode);\n\t}\n"),
    (_GL_API, "\t\tgl.framebufferTexture2D(target, attachment, textarget, texture == 0 ? null : textures.get(texture), level);\n",
     "\t\tsmpHang(target, attachment, texture);\n"
     "\t\tgl.framebufferTexture2D(target, attachment, textarget, texture == 0 ? null : textures.get(texture), level);\n"),
    (_GL_API, "\t\tjsTexStorage2D(gl, target, levels, internalFormat, width, height);\n",
     "\t\tsmpFormat(target, internalFormat);\n\t\tjsTexStorage2D(gl, target, levels, internalFormat, width, height);\n"),
    (_GL_API, "\t\tif (target == 32868) {\n\t\t\tproxyProbeWidth = width;\n\t\t\treturn;\n\t\t}\n",
     "\t\tif (target == 32868) {\n\t\t\tproxyProbeWidth = width;\n\t\t\treturn;\n\t\t}\n\t\tsmpFormat(target, internalformat);\n"),
    (_GL_API, "\tprivate static boolean loggedSameFboBlit;\n",
     "\tpublic static boolean smpHole; // this frame has a TV's hole: the canvas keeps its alpha (GlCommandEncoder.presentTexture)\n"
     "\tprivate static boolean loggedSameFboBlit;\n"),
]
EDITS.append(("target_teavm_263/src/main/java/net/minecraft/client/web/WebMain.java",
              "getContext('webgl2', {alpha:false,",
              "getContext('webgl2', {alpha:!/[?&]noalpha=1/.test(location.search) && !window.__smpNoAlpha,"))

INDEX = "target_teavm_263/wasm-gc/index.html"
# index.html: (kind, args...). "between" replaces from start-marker through end-marker (both must be unique).
INDEX_EDITS = [
    # guard first: inlined from client/smp-guard.js (see apply_index_edits)
    # (7852f0e: after upstream's auth vault, which snapshots browser natives first, still before any upstream code)
    ("once", '\t<script src="minecraft-web-auth-vault.js"></script>\n\t<script>\n',
     # (and before the vault, which takes frames away from all later code: the one maker of the TVs' player, client/smp-tv-player.js)
     '\t<script>/*Smp TV player*/\n@@TVPLAYER@@\n\t</script>\n\t<script src="minecraft-web-auth-vault.js"></script>\n\t<script>/*SmpLock guard*/\n@@GUARD@@\n\t</script>\n\t<script>\n'),
    # no upstream update feed / download links
    ("once", '\t<meta name="webcraft-update-feed" content="https://raw.githubusercontent.com/chiikabu/webcraft/main/webcraft-version.json" />\n', ""),
    ("once", '\t<meta name="webcraft-download-url" content="https://github.com/chiikabu/webcraft/releases/latest" />\n', ""),
    ("once", '\t<meta name="webcraft-offline-url" content="https://github.com/chiikabu/webcraft/releases/latest/download/webcraft-26.3.html" />\n', ""),
    # mod translator / Modrinth loaders become inert no-ops
    ("between", "\t\t\tvar jvmModsPromise = null;\n", "\t\t\t\treturn modrinthPromise;\n\t\t\t};\n",
     "\t\t\t// SmpLock: mods and Modrinth are not part of this client\n"
     "\t\t\twindow.__minecraftEnsureJvmMods = function () { return Promise.resolve(false); };\n"
     "\t\t\twindow.__minecraftEnsureModrinth = function () { return Promise.resolve(false); };\n"),
    ("once", "var modScripts = hasSavedJavaMods ? window.__minecraftEnsureJvmMods() : Promise.resolve(true);",
     "var modScripts = Promise.resolve(true); // SmpLock"),
    # --- smp.cuzzilla.fun branding (docs/BRANDING.md): page identity, splash wordmark, brand CSS (client/smp-brand.css)
    ("once", '<html lang="en" style="width:100%;height:100%;background:#ef323d;">',
     '<html lang="en" style="width:100%;height:100%;background:#050607;">'),
    ("once", "\t<title>webcraft</title>\n", "\t<title>SMP.CUZZILLA.FUN</title>\n"),
    ("once", '\t<meta name="theme-color" content="#ef323d" />\n', '\t<meta name="theme-color" content="#050607" />\n'),
    ("once", '\t<meta name="description" content="webcraft — Minecraft: Java Edition 26.3 in your browser." />\n',
     '\t<meta name="description" content="smp.cuzzilla.fun: a month-long Minecraft season, played in the browser. Built on webcraft." />\n'),
    ("once", '\t<link rel="stylesheet" href="minecraft-web.css" />\n',
     '\t<link rel="stylesheet" href="minecraft-web.css" />\n\t<style>/*smp.cuzzilla.fun brand*/\n@@BRAND@@\n\t</style>\n'),
    ("once", 'aria-label="Loading webcraft"', 'aria-label="Loading smp.cuzzilla.fun"'),
    ("once", '\t\t<img id="logo" src="boot-logo.png" alt="Mojang Studios" />\n',
     '\t\t<div id="logo" class="smp-wordmark" role="img" aria-label="smp.cuzzilla.fun"><i>SMP.</i>CUZZILLA<span>.FUN</span></div>\n'),
    # touch controls are ours (client/smp-touch.js): upstream's overlay script isn't loaded
    ("between", '\t\t\t\t\tif ((typeof navigator !== "undefined" && navigator.maxTouchPoints > 0) || /[?&]touch=1(?:&|$)/.test(location.search)) {\n',
     '\t\t\t\t\t\t(document.head || document.documentElement).appendChild(touchScript);\n\t\t\t\t\t}\n',
     "\t\t\t\t\t// SmpLock: touch controls come from client/smp-touch.js\n"),
    # home-screen app (iPhone: no browser bars): Apple's meta tags (the manifest link: post_stage, which writes the file;
    # stage_site refuses an index.html that links a file it didn't stage)
    ("once", '\t<meta name="theme-color" content="#050607" />\n',
     '\t<meta name="theme-color" content="#050607" />\n'
     '\t<meta name="apple-mobile-web-app-capable" content="yes" />\n'
     '\t<meta name="mobile-web-app-capable" content="yes" />\n'
     '\t<meta name="apple-mobile-web-app-status-bar-style" content="black" />\n'
     '\t<meta name="apple-mobile-web-app-title" content="smp.cuzzilla.fun" />\n'
     '\t<link rel="apple-touch-icon" href="favicon.png" />\n'),
    # no updater
    ("between", '\t\t\t\t\t\tloadScriptsOrdered(["minecraft-web-updater.js"]).then(function () {\n', "\t\t\t\t\t\t}).catch(function () {});\n",
     "\t\t\t\t\t\t// SmpLock: no updater\n"),
]

# Mojang-class patch edits: (manifest family, [(anchor, replacement), ...]) applied to the generated source.
TWIN = "target_teavm_263/"   # an edit for a class's browser twin only (it can reference our classes)
PATCH_EDITS = [
    # --- menu background: plain dark, made here, and one of our pictures when SmpMenu asks for it (client/smp-menu.js). No
    #     panorama is read from a file, so a resource pack's own (Faithful 32x has one) is never decoded, uploaded or seen.
    ("net/minecraft/client/renderer/texture/CubeMapTexture", [
        ("   private static boolean isVanillaPanoramaLocation(final Identifier location) {\n",
         "   private boolean smpPlain; // SmpMenu: the plain dark cube is in the texture, a picture may take its place\n\n"
         "   public static boolean smpWantsPicture() {\n"
         "      CubeMapTexture inst = vanillaInstance;\n"
         "      return inst != null && inst.smpPlain && !inst.evictedForWorld && inst.texture != null && canUploadExternalCubemap();\n   }\n\n"
         "   public static boolean smpShowPicture(final int size) {\n"
         "      CubeMapTexture inst = vanillaInstance;\n"
         "      if (inst.doLoadPredecodedPanorama(size)) {\n"
         "         inst.smpPlain = false;\n         return true;\n      }\n"
         "      releasePanoramaBitmaps();\n"
         "      inst.smpDark();\n"
         "      return false;\n   }\n\n"
         "   /** Six faces of one pixel in the splash colour. */\n"
         "   private void smpDark() {\n"
         "      this.installDummyCubemap();\n"
         "      if (this.texture == null) {\n         return;\n      }\n"
         "      GpuDevice device = RenderSystem.getDevice();\n"
         "      try (NativeImage dot = new NativeImage(1, 1, false)) {\n"
         "         dot.setPixel(0, 0, 0xFF000000 | net.minecraft.client.web.smp.SmpMenu.DARK);\n"
         "         for (int face = 0; face < 6; face++) {\n"
         "            GpuBufferSlice staging = device.createCommandEncoder().transientMemory().uploadStaging(dot.getPixelBytes(), 1L, 16);\n"
         "            device.createCommandEncoder().copyBufferToTexture(staging, 0, 0, 1, 1, this.texture, 0, 0, 1, 1, 0, face);\n"
         "         }\n      }\n"
         "      this.evictedForWorld = false;\n"
         "      this.smpPlain = true;\n   }\n\n"
         "   /** The game starts, or its resources are read again (a pack switched on or off, F3+T). */\n"
         "   private void smpReload() {\n"
         "      Minecraft mc = Minecraft.getInstance();\n"
         "      if (mc != null && mc.level != null) {\n"
         "         if (!isWorldLoadScreenOpen(mc)) {\n"
         "            this.installDummyCubemap(); // in a world nobody sees it\n            return;\n         }\n"
         "         this.pendingEvictForWorld = true;\n      }\n"
         "      if (this.texture == null || this.evictedForWorld || this.smpPlain) {\n"
         "         this.smpDark();\n"
         "      } // else one of our pictures is there: no pack changes it, it stays\n   }\n\n"
         "   private static boolean isVanillaPanoramaLocation(final Identifier location) {\n"),
        ("      if (!this.evictedForWorld || resourceManager == null || RenderSystem.tryGetDevice() == null) {\n         return;\n      }\n",
         "      if (!this.evictedForWorld || resourceManager == null || RenderSystem.tryGetDevice() == null) {\n         return;\n      }\n"
         "      if (isVanillaPanoramaLocation(this.resourceId())) { // SmpMenu\n         this.smpDark();\n         return;\n      }\n"),
        ("   public TextureContents loadContents(final ResourceManager resourceManager) throws IOException {\n",
         "   public TextureContents loadContents(final ResourceManager resourceManager) throws IOException {\n"
         "      if (isVanillaPanoramaLocation(this.resourceId())) { // SmpMenu: nothing to read, doLoad knows what to do\n"
         "         return new TextureContents(new NativeImage(1, 1, false), new TextureMetadataSection(true, false, MipmapStrategy.MEAN, 0.0F));\n      }\n"),
        ("   protected void doLoad(final NativeImage image) {\n",
         "   protected void doLoad(final NativeImage image) {\n"
         "      if (isVanillaPanoramaLocation(this.resourceId())) { // SmpMenu\n         this.smpReload();\n         return;\n      }\n"),
    ]),
    # Cars (SmpCarPick): the moment a mouse button goes down (between frames), the car picture on screen is noted, so the
    # click on a passing car is judged on what the player saw, not on the tick that runs it up to 50 ms later.
    ("net/minecraft/client/MouseHandler", [
        ("public class MouseHandler {\n",
         "public class MouseHandler {\n"
         "   public static java.util.function.@Nullable Consumer<Key> webKeyClick; // SmpCarPick\n"),
        ("            if (pressed) {\n               KeyMapping.click(mouseKey);\n            }\n",
         "            if (pressed) {\n               KeyMapping.click(mouseKey);\n"
         "               if (webKeyClick != null) { // SmpCarPick\n                  webKeyClick.accept(mouseKey);\n               }\n            }\n"),
    ]),
    # --- Fabulous! froze the game (owner 12-23): with Improved Transparency (Fabulous!, F3+X) and water or stained glass
    #     in view, webcraft's OIT terrain pass reached DrawSeparate's lazy section-info upload (a buffer write) inside the
    #     open render pass: FrontendCommandEncoder threw "Close the existing render pass before performing additional
    #     commands". The section infos are uploaded before the pass now. (Upstream bug: its multidraw path, used for the
    #     classic passes, never needs them; OIT's pipeline override skips multidraw.)
    ("net/minecraft/client/renderer/chunk/ChunkSectionsToRender", [
        ("   public void setShadowSections(final @Nullable ChunkSectionsToRender shadowSections) {\n"
         "      this.shadowSections = shadowSections;\n   }\n",
         "   public void setShadowSections(final @Nullable ChunkSectionsToRender shadowSections) {\n"
         "      this.shadowSections = shadowSections;\n   }\n\n"
         "   /** SmpLock: uploads what the draws will need, while no render pass is open (OIT, wireframe, shader packs:\n"
         "    *  their shadow pass draws the shadow sections). */\n"
         "   public void web263PrepareSectionInfos() {\n"
         "      if (this.shadowSections != null && this.shadowSections != this) {\n"
         "         this.shadowSections.web263PrepareSectionInfos();\n      }\n   }\n", TWIN),
        ("      private GpuBufferSlice[] ensureChunkSectionInfos() {\n",
         "      @Override\n      public void web263PrepareSectionInfos() { // SmpLock\n"
         "         super.web263PrepareSectionInfos();\n"
         "         if (this.web263SecX != null || this.web263SectionInfos != null) {\n"
         "            this.ensureChunkSectionInfos();\n         }\n      }\n\n"
         "      private GpuBufferSlice[] ensureChunkSectionInfos() {\n", TWIN),
    ]),
    #     ... and why it never came back: the exception skipped popDebugGroup, so RenderPass.close() threw "debug groups
    #     left open" BEFORE releasing the encoder, which then believed a pass was open forever: every later frame failed
    #     (picture frozen, sound and clicks still working). Close releases the encoder first now, so an exception inside
    #     any render pass costs that one frame (SmpRecover handles a cause that repeats).
    ("com/mojang/renderpearl/frontend/FrontendRenderPass", [
        ("         if (this.pushedDebugGroups > 0) {\n"
         "            throw new IllegalStateException(\"Render pass had debug groups left open!\");\n         }\n",
         "         if (this.pushedDebugGroups > 0) {\n"
         "            this.pushedDebugGroups = 0; // SmpLock: release the encoder first, or every later frame fails\n"
         "            this.onFinish.run();\n"
         "            throw new IllegalStateException(\"Render pass had debug groups left open!\");\n         }\n"),
    ]),
    # thermal sights (SmpThermal): a heat source's outline colour carries a mark in its alpha byte (vanilla's glow is always
    # opaque): 0x01 = only hot, 0xFE = glowing and hot. SubmitNodeCollection sends hot submits to their own phase (white),
    # glowing ones to the outline phase as before; LevelRenderer has that phase drawn into SmpThermal's mask.
    ("net/minecraft/client/renderer/entity/EntityRenderer", [
        ("      state.outlineColor = appearsGlowing ? ARGB.opaque(entity.getTeamColor()) : 0;\n",
         "      state.outlineColor = appearsGlowing ? ARGB.opaque(entity.getTeamColor()) : 0;\n"
         "      if (webHeat != null && webHeat.test(entity)) { // SmpThermal\n"
         "         state.outlineColor = state.outlineColor == 0 ? 0x01FFFFFF : state.outlineColor & 0xFFFFFF | 0xFE000000;\n      }\n"),
        ("   protected void extractNameTags(final T entity, final S state, final float partialTicks) {\n",
         "   public static java.util.function.Predicate<Entity> webHeat; // SmpThermal: is this a heat source right now\n\n"
         "   protected void extractNameTags(final T entity, final S state, final float partialTicks) {\n"),
        # a car's click boxes are Interaction entities named "smp-car <id>" for SmpCarPick (CarNet.BOX_NAME): never a
        # floating name over one, other plugins' named Interactions keep theirs (vanilla shows a named entity's name under the crosshair; racing saw "smp-car 21", 2026-12-24)
        ("      return entity.shouldShowName() || entity.hasCustomName() && entity == this.entityRenderDispatcher.crosshairPickEntity;\n",
         "      if (entity instanceof net.minecraft.world.entity.Interaction && entity.getCustomName() != null\n"
         "         && entity.getCustomName().getString().startsWith(\"smp-car \")) { // SmpCarPick: a car box's name is data\n"
         "         return false;\n      }\n"
         "      return entity.shouldShowName() || entity.hasCustomName() && entity == this.entityRenderDispatcher.crosshairPickEntity;\n"),
        ("            state.nameTag = this.getNameTag(entity);\n",
         "            state.nameTag = this.getNameTag(entity);\n"
         "            if (webNameShown != null) { // SmpCarDebug: the tests' record of names drawn (null outside the car lab)\n"
         "               webNameShown.accept(entity);\n            }\n"),
        ("   public static java.util.function.Predicate<Entity> webHeat; // SmpThermal: is this a heat source right now\n",
         "   public static java.util.function.Predicate<Entity> webHeat; // SmpThermal: is this a heat source right now\n"
         "   public static java.util.function.Consumer<Entity> webNameShown; // SmpCarDebug\n"),
        # the voice mic beside other players' name tags (SmpVoiceTags, owner 2026-12-23): asked only while vanilla shows
        # the tag, drawn one box to its right with the tag's own plane, light and see-through rules
        ("   public Font getFont() {\n",
         "   public static java.util.function.Function<EntityRenderState, Component> webNameMark; // SmpVoiceTags\n"
         "   public static String webNameMarkMissed = \"\";\n"
         "   public static WebNameBubble webNameBubble; // SmpTyping: the live chat line above the tag\n\n"
         "   public interface WebNameBubble {\n"
         "      void draw(net.minecraft.client.renderer.SubmitNodeCollection to, PoseStack pose, EntityRenderState state, int offset, CameraRenderState camera);\n"
         "   }\n\n"
         "   public Font getFont() {\n"),
        ("      if (state.nameTag != null) {\n"
         "         submitNodeCollector.submitNameTag(poseStack, state.nameTagAttachment, offset, state.nameTag, !state.isDiscrete, state.lightCoords, camera);\n"
         "      }\n",
         "      if (state.nameTag != null) {\n"
         "         submitNodeCollector.submitNameTag(poseStack, state.nameTagAttachment, offset, state.nameTag, !state.isDiscrete, state.lightCoords, camera);\n"
         # the collector is the storage in the plain pipeline, one of its order collections under a shader pack
         "         net.minecraft.client.renderer.SubmitNodeCollection webTo = submitNodeCollector instanceof net.minecraft.client.renderer.SubmitNodeStorage webStorage\n"
         "            ? webStorage.order(0) : submitNodeCollector instanceof net.minecraft.client.renderer.SubmitNodeCollection webCollection ? webCollection : null;\n"
         "         if (webTo == null && webNameMark != null) {\n            webNameMarkMissed = submitNodeCollector.getClass().getName(); // tests: a collector we don't know\n         }\n"
         "         if (webNameMark != null && webTo != null) { // SmpVoiceTags / SmpNameMarks\n"
         "            Component webMark = webNameMark.apply(state);\n"
         "            if (webMark != null) {\n"
         "               webTo.webSubmitNameMark(poseStack, state.nameTagAttachment, offset, state.nameTag, webMark, !state.isDiscrete, state.lightCoords, camera);\n"
         "            }\n"
         "         }\n"
         "         if (webNameBubble != null && webTo != null) {\n"
         "            webNameBubble.draw(webTo, poseStack, state, offset, camera);\n"
         "         }\n"
         "      }\n"),
    ]),
    ("net/minecraft/client/renderer/SubmitNodeCollection", [
        # SmpWalls: a base border's walls don't hide the water behind them (improved transparency sorts that by itself)
        ("      this.submitTextPart(poseStack, displayMode, lightCoords, new StandaloneBackground(x0, y0, x1, y1, color));\n",
         "      if (webWall != null && displayMode != DisplayMode.SEE_THROUGH && this.texts != this.oitTranslucent\n"
         "         && webWall.draw(this, poseStack, x0, y0, x1, y1, color, lightCoords)) { // SmpWalls\n"
         "         return;\n      }\n\n"
         "      this.submitTextPart(poseStack, displayMode, lightCoords, new StandaloneBackground(x0, y0, x1, y1, color));\n"),
        # a name at arm's length (Brawl): the tag itself; the mark below and SmpTyping's bubble call webNear too
        ("         poseStack.scale(0.025F, -0.025F, 0.025F);\n"
         "         Matrix4f pose = new Matrix4f(poseStack.last().pose());\n"
         "         float x = -minecraft.font.width(name) / 2.0F;\n",
         "         webNear(poseStack);\n"
         "         poseStack.scale(0.025F, -0.025F, 0.025F);\n"
         "         Matrix4f pose = new Matrix4f(poseStack.last().pose());\n"
         "         float x = -minecraft.font.width(name) / 2.0F;\n"),
        # SmpVoiceTags: a second text right of a name tag (the voice mic), built exactly like the tag itself
        ("   private static net.minecraft.client.renderer.feature.TextFeatureRenderer.Submit nameTag(\n",
         "   public static @Nullable WebWall webWall; // SmpWalls\n\n"
         "   public static java.util.function.@Nullable BooleanSupplier webNearNames; // SmpHud: names close by stay small\n\n"
         "   /** Closer than 4 blocks a name shrinks with the distance: never wider on the screen than it is at 4. The pose is at the name already. */\n"
         "   public static void webNear(final PoseStack pose) {\n"
         "      if (webNearNames != null && webNearNames.getAsBoolean()) {\n"
         "         Matrix4f at = pose.last().pose();\n"
         "         float near = (float)Math.sqrt(at.m30() * at.m30() + at.m31() * at.m31() + at.m32() * at.m32()) / 4.0F;\n"
         "         if (near < 1.0F) {\n"
         "            pose.scale(Math.max(near, 0.05F), Math.max(near, 0.05F), Math.max(near, 0.05F));\n"
         "         }\n"
         "      }\n"
         "   }\n\n"
         "   public interface WebWall {\n"
         "      boolean draw(SubmitNodeCollection to, PoseStack pose, float x0, float y0, float x1, float y1, int color, int light);\n"
         "   }\n\n"
         "   public void webSubmitNameMark(\n"
         "      final PoseStack poseStack, final @Nullable Vec3 nameTagAttachment, final int offset, final Component name, final Component mark,\n"
         "      final boolean seeThrough, final int lightCoords, final CameraRenderState camera\n"
         "   ) {\n"
         "      if (nameTagAttachment != null) {\n"
         "         Minecraft minecraft = Minecraft.getInstance();\n"
         "         poseStack.pushPose();\n"
         "         poseStack.translate(nameTagAttachment.x, nameTagAttachment.y + 0.5, nameTagAttachment.z);\n"
         "         poseStack.rotate(camera.orientation);\n"
         "         webNear(poseStack);\n"
         "         poseStack.scale(0.025F, -0.025F, 0.025F);\n"
         "         Matrix4f pose = new Matrix4f(poseStack.last().pose());\n"
         "         float x = minecraft.font.width(name) / 2.0F + 3.0F;\n"
         "         float backgroundAlpha = minecraft.gameRenderer.gameRenderState().optionsRenderState.getBackgroundOpacity(0.25F);\n"
         "         int backgroundColor = ARGB.color(backgroundAlpha, -16777216);\n"
         "         float textAlpha = Math.max((backgroundAlpha + 0.75F) * 0.5F, 0.5F);\n"
         "         int textColor = ARGB.color(textAlpha, -1);\n"
         "         FormattedCharSequence visualOrderMark = mark.getVisualOrderText();\n"
         "         if (seeThrough) {\n"
         "            this.submitNameTagPart(\n"
         "               nameTag(pose, x, offset, visualOrderMark, LightCoordsUtil.lightCoordsWithEmission(lightCoords, 2), -1, 0, DisplayMode.NORMAL)\n"
         "            );\n"
         "            this.seeThrough\n"
         "               .submit((TranslucentSubmit)nameTag(pose, x, offset, visualOrderMark, lightCoords, textColor, backgroundColor, DisplayMode.SEE_THROUGH));\n"
         "         } else {\n"
         "            this.submitNameTagPart(nameTag(pose, x, offset, visualOrderMark, lightCoords, textColor, backgroundColor, DisplayMode.NORMAL));\n"
         "         }\n\n"
         "         poseStack.popPose();\n"
         "      }\n"
         "   }\n\n"
         "   private static net.minecraft.client.renderer.feature.TextFeatureRenderer.Submit nameTag(\n"),
        ("   public final SimpleFeatureRenderPhase outline = new SimpleFeatureRenderPhase();\n",
         "   public final SimpleFeatureRenderPhase outline = new SimpleFeatureRenderPhase();\n"
         "   public final SimpleFeatureRenderPhase webThermal = new SimpleFeatureRenderPhase(); // SmpThermal\n"),
        ("this.allPhases = List.of(this.solid, this.waterMask, this.outline, this.alwaysOnTopGizmos, this.oitTranslucent);",
         "this.allPhases = List.of(this.solid, this.waterMask, this.outline, this.alwaysOnTopGizmos, this.oitTranslucent, this.webThermal);"),
        ("            this.alwaysOnTopGizmos,\n            this.outline\n         );",
         "            this.alwaysOnTopGizmos,\n            this.outline,\n            this.webThermal\n         );"),
        ("            this.outline.submit(new Submit<>(outlineRenderType, pose, model, state, 15728880, OverlayTexture.NO_OVERLAY, outlineColor, uvMapping, null));\n",
         "            if (webGlow(outlineColor) != 0) { // SmpThermal\n"
         "               this.outline.submit(new Submit<>(outlineRenderType, pose, model, state, 15728880, OverlayTexture.NO_OVERLAY, webGlow(outlineColor), uvMapping, null));\n"
         "            }\n"
         "            if (webHot(outlineColor)) {\n"
         "               this.webThermal.submit(new Submit<>(outlineRenderType, pose, model, state, 15728880, OverlayTexture.NO_OVERLAY, -1, uvMapping, null));\n"
         "            }\n"),
        ("      if (outlineColor != 0) {\n         RenderType outlineRenderType = getOutlineRenderType(renderType);\n         if (outlineRenderType != null) {\n"
         "            this.outline\n               .submit(\n                  new net.minecraft.client.renderer.feature.BlockModelFeatureRenderer.Submit(\n"
         "                     pose, outlineRenderType, modelParts, BlockModelRenderState.EMPTY_TINTS, 15728880, OverlayTexture.NO_OVERLAY, outlineColor, null\n"
         "                  )\n               );\n",
         "      if (outlineColor != 0) {\n         RenderType outlineRenderType = getOutlineRenderType(renderType);\n         if (outlineRenderType != null) {\n"
         "            if (webGlow(outlineColor) != 0) {\n"
         "            this.outline\n               .submit(\n                  new net.minecraft.client.renderer.feature.BlockModelFeatureRenderer.Submit(\n"
         "                     pose, outlineRenderType, modelParts, BlockModelRenderState.EMPTY_TINTS, 15728880, OverlayTexture.NO_OVERLAY, webGlow(outlineColor), null\n"
         "                  )\n               );\n            }\n"
         "            if (webHot(outlineColor)) {\n"
         "               this.webThermal.submit(new net.minecraft.client.renderer.feature.BlockModelFeatureRenderer.Submit(\n"
         "                  pose, outlineRenderType, modelParts, BlockModelRenderState.EMPTY_TINTS, 15728880, OverlayTexture.NO_OVERLAY, -1, null));\n"
         "            }\n"),
        ("      if (outlineColor != 0) {\n         this.outline\n            .submit(\n               new net.minecraft.client.renderer.feature.ItemFeatureRenderer.Submit(\n"
         "                  pose, displayContext, 15728880, OverlayTexture.NO_OVERLAY, outlineColor, LayerRenderState.EMPTY_TINTS, quads.all(), FoilType.NONE\n"
         "               )\n            );\n      }\n",
         "      if (webGlow(outlineColor) != 0) {\n         this.outline\n            .submit(\n               new net.minecraft.client.renderer.feature.ItemFeatureRenderer.Submit(\n"
         "                  pose, displayContext, 15728880, OverlayTexture.NO_OVERLAY, webGlow(outlineColor), LayerRenderState.EMPTY_TINTS, quads.all(), FoilType.NONE\n"
         "               )\n            );\n      }\n"
         "      if (webHot(outlineColor)) {\n"
         "         this.webThermal.submit(new net.minecraft.client.renderer.feature.ItemFeatureRenderer.Submit(pose, displayContext, 15728880, OverlayTexture.NO_OVERLAY, -1, LayerRenderState.EMPTY_TINTS, quads.all(), FoilType.NONE));\n"
         "      }\n"),
        ("   private static @Nullable RenderType getOutlineRenderType(final RenderType renderType) {\n",
         "   /** SmpThermal: the glow colour without the heat mark (0: not glowing) / whether the mark says hot. */\n"
         "   public static int webGlow(final int outlineColor) {\n      int a = outlineColor >>> 24;\n"
         "      return a == 0x01 ? 0 : a == 0xFE ? outlineColor | 0xFF000000 : outlineColor;\n   }\n\n"
         "   public static boolean webHot(final int outlineColor) {\n      int a = outlineColor >>> 24;\n      return outlineColor != 0 && (a == 0x01 || a == 0xFE);\n   }\n\n"
         "   private static @Nullable RenderType getOutlineRenderType(final RenderType renderType) {\n"),
    ]),
    ("net/minecraft/client/renderer/feature/FeatureRenderDispatcher", [
        ("      public void executeTranslucentAfterTerrain(final RenderPass renderPass) {\n",
         "      public void webExecuteThermal(final RenderPass renderPass) { // SmpThermal: the heat sources' silhouettes\n"
         "         FeatureFrameContext context = Objects.requireNonNull(this.context);\n"
         "         SubmitNodeStorage submitNodeStorage = Objects.requireNonNull(this.submitNodeStorage);\n\n"
         "         for (SubmitNodeCollection collection : submitNodeStorage.getSubmitsPerOrder().values()) {\n"
         "            this.executePhase(collection.webThermal, context, renderPass);\n         }\n      }\n\n"
         "      public void executeTranslucentAfterTerrain(final RenderPass renderPass) {\n"),
    ]),
    ("net/minecraft/client/renderer/LevelRenderer", [
        # Fabulous! freeze (see ChunkSectionsToRender above)
        ("            this.prepareTranslucents();\n"
         "            this.gameRenderer.lighting().setupFor(com.mojang.blaze3d.platform.Lighting.Entry.LEVEL);\n",
         "            this.prepareTranslucents();\n"
         # every path that can fall back to per-section draws inside an open pass: OIT, wireframe, and a shader pack
         # whose world programs aren't multidraw-ready (a pack without its own terrain programs: same freeze)
         "            if (useImprovedTransparency || this.levelRenderState.renderWireframeTerrain\n"
         "               || net.minecraft.client.web.shaderpack.ShaderPacks.isActive()) { // SmpLock: no upload inside a pass\n"
         "               chunkSectionsToRender.web263PrepareSectionInfos();\n            }\n"
         "            this.gameRenderer.lighting().setupFor(com.mojang.blaze3d.platform.Lighting.Entry.LEVEL);\n", TWIN),
        ("            this.executeOutline(featureFrame);\n",
         "            this.executeOutline(featureFrame);\n"
         "            net.minecraft.client.web.smp.SmpThermal.drawMask(featureFrame, mainTarget); // thermal sights\n", TWIN),
        # TV (docs/TV-PLAN.md): world geometry submitted with the entities (SmpTv: a screen's hole)
        ("   private final SubmitNodeStorage submitNodeStorage = new SubmitNodeStorage();\n",
         "   private final SubmitNodeStorage submitNodeStorage = new SubmitNodeStorage();\n"
         "   public static java.util.function.@Nullable BiConsumer<SubmitNodeCollector, CameraRenderState> webWorldSubmit; // SmpTv\n"),
        ("      this.submitEntities(poseStack, levelRenderState, submitNodeCollector);\n",
         "      this.submitEntities(poseStack, levelRenderState, submitNodeCollector);\n"
         "      if (webWorldSubmit != null) { // SmpTv\n         webWorldSubmit.accept(submitNodeCollector, levelRenderState.cameraRenderState);\n      }\n"),
    ]),
    # which sound is about to ask for a slot (SmpSounds ranks it)
    ("net/minecraft/client/sounds/SoundEngine", [
        ("            CompletableFuture<ChannelHandle> handleFuture = this.channelAccess.createHandle(",
         "            if (webBeforePlay != null) { // SmpSounds\n               webBeforePlay.rank(instance, volume, attenuationDistance);\n            }\n\n"
         "            CompletableFuture<ChannelHandle> handleFuture = this.channelAccess.createHandle("),
        ("   public SoundEngine.PlayResult play(final SoundInstance instance) {\n",
         "   public interface WebRanker { // SmpSounds\n      void rank(SoundInstance instance, float volume, float range);\n   }\n\n"
         "   public static WebRanker webBeforePlay;\n\n"
         "   public SoundEngine.PlayResult play(final SoundInstance instance) {\n"),
    ]),
    # firing and reloading hold a sprint off, also with the sprint key held
    ("net/minecraft/client/player/LocalPlayer", [
        ("   private boolean canStartSprinting() {\n",
         "   public static java.util.function.BooleanSupplier webNoSprint; // SmpGuns\n\n"
         "   private boolean canStartSprinting() {\n      if (webNoSprint != null && webNoSprint.getAsBoolean()) {\n         return false;\n      }\n\n"),
    ]),
    ("net/minecraft/client/gui/Gui", [
        ("   public static java.util.function.@Nullable Consumer<Screen> webScreenChangeHook;\n",
         "   public static java.util.function.@Nullable Consumer<Screen> webScreenChangeHook;\n"
         "   public static java.util.function.@Nullable UnaryOperator<Screen> webScreenFilter; // SmpLock\n"
         "   public static java.util.function.@Nullable BiConsumer<GuiGraphicsExtractor, Screen> webScreenUnder; // SmpMenu\n"
         "   public static java.util.function.@Nullable BiConsumer<GuiGraphicsExtractor, Screen> webScreenOver; // SmpActionBar\n"),
        ("            this.screen.extractRenderStateWithTooltipAndSubtitles(graphics, xMouse, yMouse, deltaTracker.getGameTimeDeltaTicks());\n",
         "            if (webScreenUnder != null) { // SmpMenu\n               webScreenUnder.accept(graphics, this.screen);\n            }\n\n"
         "            this.screen.extractRenderStateWithTooltipAndSubtitles(graphics, xMouse, yMouse, deltaTracker.getGameTimeDeltaTicks());\n"
         "            if (webScreenOver != null) { // SmpActionBar\n               webScreenOver.accept(graphics, this.screen);\n            }\n"),
        ("      this.screen = screen;\n      if (this.screen != null) {\n         this.screen.added();\n",
         "      if (webScreenFilter != null) { // SmpLock\n         screen = webScreenFilter.apply(screen);\n      }\n\n"
         "      this.screen = screen;\n      if (this.screen != null) {\n         this.screen.added();\n"),
    ]),    ("net/minecraft/client/gui/screens/options/OptionsScreen", [
        ("      subHeader.addChild(this.createOnlineButton());\n",
         "      subHeader.addChild(webOnlineButtonOverride != null ? webOnlineButtonOverride.apply(this) : this.createOnlineButton()); // SmpLock\n"),
        ("   @Override\n   protected void init() {\n",
         "   public static java.util.function.Function<Screen, net.minecraft.client.gui.layouts.LayoutElement> webOnlineButtonOverride; // SmpLock\n\n"
         "   @Override\n   protected void init() {\n"),
    ]),
    # offline-mode server: the "Chat messages can't be verified" toast means nothing to players
    # 1.8 combat (SmpCombat, set by SmpLock.install): no modern swing sounds; sweeps only from Sweeping Edge swords
    ("net/minecraft/client/multiplayer/ClientPacketListener", [
        ("      if (this.serverData != null && !this.seenInsecureChatWarning && !this.enforcesSecureChat()) {\n",
         "      if (false && this.serverData != null && !this.seenInsecureChatWarning && !this.enforcesSecureChat()) { // SmpLock: no unverified-chat toast\n"),
        # "New Recipes Unlocked!" with nearly every item of the first hours: the recipe book marks them itself (SmpToasts)
        ("         if (entry.notification()) {\n            RecipeToast.addOrUpdate(",
         "         if (false && entry.notification()) { // SmpToasts\n            RecipeToast.addOrUpdate("),
        ("   @Override\n   public void handleSoundEvent(final ClientboundSoundPacket packet) {\n      PacketUtils.ensureRunningOnSameThread(packet, this, this.minecraft.packetProcessor());\n",
         "   public static java.util.function.Predicate<Object[]> webEffectFilter; // SmpLock: SmpCombat.drop\n\n"
         "   @Override\n   public void handleSoundEvent(final ClientboundSoundPacket packet) {\n      PacketUtils.ensureRunningOnSameThread(packet, this, this.minecraft.packetProcessor());\n"
         "      if (webEffectFilter != null && webEffectFilter.test(new Object[]{packet.getSound().value().location().getPath(), packet.getX(), packet.getY(), packet.getZ()})) {\n"
         "         return; // SmpLock\n      }\n"),
        ("   public void handleParticleEvent(final ClientboundLevelParticlesPacket packet) {\n      PacketUtils.ensureRunningOnSameThread(packet, this, this.minecraft.packetProcessor());\n",
         "   public void handleParticleEvent(final ClientboundLevelParticlesPacket packet) {\n      PacketUtils.ensureRunningOnSameThread(packet, this, this.minecraft.packetProcessor());\n"
         "      if (webEffectFilter != null && webEffectFilter.test(new Object[]{\n"
         "            String.valueOf(net.minecraft.core.registries.BuiltInRegistries.PARTICLE_TYPE.getKey(packet.particle().getType())), packet.x(), packet.y(), packet.z()})) {\n"
         "         return; // SmpLock\n      }\n"),
        # world map (SmpWorldMap): the hashed seed vanilla sends tells one world from another on the same server
        # address (test plot vs season world), so a remembered map never shows another world's terrain
        ("      this.levelData = levelData;\n      this.level = new ClientLevel(\n",
         "      this.levelData = levelData;\n      webSeed = spawnInfo.seed(); // SmpLock: SmpWorldMap\n      this.level = new ClientLevel(\n"),
        ("         this.levelData = levelData;\n         this.level = new ClientLevel(\n",
         "         this.levelData = levelData;\n         webSeed = spawnInfo.seed(); // SmpLock: SmpWorldMap\n         this.level = new ClientLevel(\n"),
        ("   public static java.util.function.Predicate<Object[]> webEffectFilter; // SmpLock: SmpCombat.drop\n",
         "   public static java.util.function.Predicate<Object[]> webEffectFilter; // SmpLock: SmpCombat.drop\n"
         "   public static long webSeed; // SmpLock: SmpWorldMap (the world's hashed seed, as sent to every client)\n"
         "   public static java.util.function.Consumer<ItemStack> webPickup; // SmpPickupFeed (QoL batch 4 #11)\n"
         "   public static java.util.function.IntPredicate webMapSkip; // SmpPictures: a moving picture the client plays itself\n"),
        ("      packet.applyToMap(data);\n      this.minecraft.getMapTextureManager().update(id, data);\n",
         "      if (webMapSkip != null && webMapSkip.test(id.id())) {\n         return; // SmpPictures\n      }\n\n"
         "      packet.applyToMap(data);\n      this.minecraft.getMapTextureManager().update(id, data);\n"),
        # pickup feed: what our own player just collected from the ground (the server's take-item packet, with its count)
        ("         if (from instanceof ItemEntity itemEntity) {\n            ItemStack itemStack = itemEntity.getItem();\n",
         "         if (from instanceof ItemEntity itemEntity) {\n            ItemStack itemStack = itemEntity.getItem();\n"
         "            if (webPickup != null && to == this.minecraft.player && !itemStack.isEmpty() && packet.getAmount() > 0) {\n"
         "               webPickup.accept(itemStack.copyWithCount(packet.getAmount()));\n            }\n"),
    ]),
    # V-Sync is forced on (SmpLock.enforceOptions), so its button is gone
    ("net/minecraft/client/gui/screens/options/VideoSettingsScreen", [
        ("         options.enableVsync(),\n", ""),
        # no "Exclusive Fullscreen Mode" slider (owner 12-23): a browser can't switch the monitor's video mode, and it
        # showed a made-up 1920x1080@60 on a 240 Hz screen. The Fullscreen ON/OFF button stays (browser fullscreen works).
        ("      this.list.addBig(exclusiveFullscreenModeOption);\n", ""),
    ]),
    # --- clouds under a shader pack (WebGL): 26.3 clouds are a vertex-less pipeline, so webcraft's WebGL shader
    #     runtime can't route them through the pack's gbuffers_clouds (which packs use to hide or restyle them) and
    #     lets vanilla draw them raw into the pack's buffers: a flat grey, flickering cloud plane on top of the pack's
    #     own clouds, plus the cost (owner, Season 0, MakeUp + fast clouds). The frame's copy of the option reads
    #     OFF while a pack is active; the player's saved setting is untouched (SmpClouds).
    # --- vanilla clouds on WebGL: the cloud faces live in a texture buffer, which WebGL emulates with an INTEGER 2D
    #     texture (GlApi). Binding it never unbinds the unit's sampler object (desktop GL ignores samplers on buffer
    #     textures), so a LINEAR sampler left by an earlier draw makes the integer texture incomplete: every texelFetch
    #     reads 0, all ~25k faces collapse onto the bottom face of the camera's cell = one grey tile above the player
    #     that follows them, drawn thousands of times (fps drop close to it). Owner recording, 2026-12-05.
    # --- gun optics with a real stencil (overlay SmpStencil / SmpOptic, docs/GUNS-PLAN.md): the hand is drawn into its
    #     own depth+stencil target while an optic is held (the world's targets don't change), the framebuffer gets the
    #     stencil attached, and each render type's name tells SmpStencil what to set after the pipeline bind.
    ("com/mojang/renderpearl/backend/opengl/FrameBufferCache", [
        ("      return fbo;\n   }\n\n   public void destroyFbo(",
         "      GlTexture smpDepth = depthAttachment instanceof GlTexture t ? t : depthAttachment instanceof GlTextureView v ? v.texture() : null;\n"
         "      if (smpDepth != null && smpDepth.getFormat() == com.mojang.renderpearl.api.GpuFormat.D24_UNORM_S8_UINT) { // SmpStencil\n"
         "         int smpOld = GlStateManager.getFrameBuffer(36009);\n"
         "         GlStateManager._glBindFramebuffer(36009, fbo);\n"
         "         GlStateManager._glFramebufferTexture2D(36009, 36128, 3553, smpDepth.glId(), depthAttachment.fboMipLevel());\n"
         "         GlStateManager._glBindFramebuffer(36009, smpOld);\n"
         "      }\n"
         "      return fbo;\n   }\n\n   public void destroyFbo("),
    ]),
    ("net/minecraft/client/renderer/rendertype/PreparedRenderType", [
        ("   public void drawFromBuffer(final StagedVertexBuffer.ExecuteInfo info, final RenderPass renderPass) {\n"
         "      this.draw(info, renderPass, this.pipeline);\n",
         "   public static @Nullable String webDrawing; // SmpStencil: the render type being drawn\n\n"
         "   public void drawFromBuffer(final StagedVertexBuffer.ExecuteInfo info, final RenderPass renderPass) {\n"
         "      webDrawing = this.name;\n"
         "      this.draw(info, renderPass, this.pipeline);\n"
         "      webDrawing = null;\n"),
    ]),
    ("net/minecraft/client/Camera", [
        ("   public static @Nullable DoubleUnaryOperator webFovModifier;\n",
         "   public static @Nullable DoubleUnaryOperator webFovModifier;\n"
         "   public static @Nullable DoubleUnaryOperator webHudFov; // SmpGuns: the gun model's own FOV\n"),
        ("      return this.modifyFovBasedOnDeathOrFluid(partialTicks, 70.0F);\n",
         "      float hudFov = this.modifyFovBasedOnDeathOrFluid(partialTicks, 70.0F);\n"
         "      return webHudFov == null ? hudFov : (float)webHudFov.applyAsDouble(hudFov);\n"),
        # cars (SmpCarNet, SmpCarCam): once a frame, after vanilla placed the camera and before the world is drawn, the
        # driving client steps its car and puts the camera on the seat or behind the car (any rotation: a car leans)
        ("   public static @Nullable DoubleUnaryOperator webHudFov; // SmpGuns: the gun model's own FOV\n",
         "   public static @Nullable DoubleUnaryOperator webHudFov; // SmpGuns: the gun model's own FOV\n"
         "   public static java.util.function.@Nullable BiConsumer<Camera, Float> webCar; // SmpCarNet\n\n"
         "   public void webPlace(final double x, final double y, final double z, final Quaternionf turn, final float yRot, final float xRot) { // SmpCarCam\n"
         "      this.xRot = xRot;\n      this.yRot = yRot;\n      this.rotation.set(turn);\n"
         "      FORWARDS.rotate(this.rotation, this.forwards);\n      UP.rotate(this.rotation, this.up);\n      LEFT.rotate(this.rotation, this.left);\n"
         "      this.matrixPropertiesDirty |= 3;\n      this.setPosition(x, y, z);\n   }\n"),
        ("         this.alignWithEntity(partialTicks);\n",
         "         this.alignWithEntity(partialTicks);\n"
         "         if (webCar != null) { // SmpCarNet\n            webCar.accept(this, partialTicks);\n         }\n"),
    ]),
    # a TV's hole (SmpTvHole): what the engine set, read from its own books
    ("com/mojang/renderpearl/backend/opengl/GlStateManager", [
        ("   public static void _disableScissorTest() {\n",
         "   static final class SmpState { // SmpTvHole\n"
         "      final int[] masks = new int[8];\n"
         "      boolean depth, cull, scissor, offset, depthMask;\n"
         "      int depthFunc;\n\n"
         "      void keep() {\n"
         "         System.arraycopy(COLOR_MASK, 0, this.masks, 0, 8);\n"
         "         this.depth = DEPTH.mode.enabled;\n"
         "         this.cull = CULL.enable.enabled;\n"
         "         this.scissor = SCISSOR.mode.enabled;\n"
         "         this.offset = POLY_OFFSET.fill.enabled;\n"
         "         this.depthMask = DEPTH.mask;\n"
         "         this.depthFunc = DEPTH.func;\n"
         "      }\n\n"
         "      void putBack() {\n"
         "         DEPTH.mode.setEnabled(this.depth);\n"
         "         CULL.enable.setEnabled(this.cull);\n"
         "         SCISSOR.mode.setEnabled(this.scissor);\n"
         "         POLY_OFFSET.fill.setEnabled(this.offset);\n"
         "         _depthMask(this.depthMask);\n"
         "         _depthFunc(this.depthFunc);\n"
         "         int last = this.masks[7]; // (past what the card has, every entry is from the last call for all)\n"
         "         _colorMaskAll((last & 1) != 0, (last & 2) != 0, (last & 4) != 0, (last & 8) != 0);\n"
         "         for (int i = 0; i < 7; i++) {\n"
         "            _colorMask(i, this.masks[i]);\n"
         "         }\n"
         "      }\n"
         "   }\n\n"
         "   public static void _disableScissorTest() {\n"),
    ]),
    ("com/mojang/renderpearl/backend/opengl/GlCommandEncoder", [
        ("                  GlApi.glTexBuffer(35882, GlConst.toGlInternalId(utb.format()), ((GlBuffer)slice.buffer()).handle());\n",
         "                  GlApi.glTexBuffer(35882, GlConst.toGlInternalId(utb.format()), ((GlBuffer)slice.buffer()).handle());\n"
         "                  GlApi.glBindSampler(utb.samplerIndex(), 0); // SmpLock: no sampler object on the emulated integer texture\n"),
        # screenshot gallery: F2 reads the finished frame before it's invalidated (SmpGallery; set by SmpLock.install)
        ("   void presentTexture(final long windowHandle, final GpuTextureView textureView, final int swapchainWidth, final int swapchainHeight) {\n",
         "   public static java.util.function.BooleanSupplier webFrameWanted; // SmpGallery (set via overlay SmpFrameHook)\n"
         "   public static java.util.function.BiConsumer<Integer, Integer> webFrameGrab; // SmpGallery\n\n"
         "   void presentTexture(final long windowHandle, final GpuTextureView textureView, final int swapchainWidth, final int swapchainHeight) {\n"),
        # gun optics: a draw that only changes the stencil step still binds (the bind resets masks), then sets it
        ("      if (this.lastPipeline != renderPass.pipeline || net.minecraft.client.web.shaderpack.ShaderPacks.rebind) {\n",
         "      if (this.lastPipeline != renderPass.pipeline || net.minecraft.client.web.shaderpack.ShaderPacks.rebind || SmpStencil.changed()) {\n", TWIN),
        ("         net.minecraft.client.web.shaderpack.ShaderPacks.onPipelineBound(renderPass.pipeline);\n",
         "         net.minecraft.client.web.shaderpack.ShaderPacks.onPipelineBound(renderPass.pipeline);\n"
         "         SmpStencil.apply();\n", TWIN),
        ("      GlStateManager._viewport(0, 0, textureView.getWidth(0), textureView.getHeight(0));\n"
         "      GlStateManager._depthMask(true);\n      GlStateManager._colorMask(15);\n",
         "      GlStateManager._viewport(0, 0, textureView.getWidth(0), textureView.getHeight(0));\n"
         "      GlStateManager._depthMask(true);\n      GlStateManager._colorMask(15);\n"
         "      if (webFrameWanted != null && webFrameGrab != null && webFrameWanted.getAsBoolean()) { // SmpGallery: F2\n"
         "         int smpFbo = this.device.frameBufferCache()\n"
         "            .getFbo(this.device.directStateAccess(), Collections.singletonList((GlTexture)textureView.texture()), null, 0);\n"
         "         GlStateManager._glBindFramebuffer(36008, smpFbo);\n"
         "         webFrameGrab.accept(copyWidth, copyHeight);\n"
         "         GlStateManager._glBindFramebuffer(36008, 0);\n"
         "      }\n"),
        # the canvas shows the page only through a TV's hole (see GlApi.smpHole)
        ("      int colorTexId = ((GlTexture)textureView.texture()).glId();\n",
         "      GlApi.smpHole = SmpTvHole.take(textureView.texture());\n"
         "      int colorTexId = ((GlTexture)textureView.texture()).glId();\n", TWIN),
        #   and the plain blit, for a browser where the copy's program doesn't build
        ("         GlApi.glBlitFramebuffer(0, 0, copyWidth, copyHeight, 0, destY, copyWidth, copyHeight + destY, 16384, 9728);\n",
         "         GlApi.glBlitFramebuffer(0, 0, copyWidth, copyHeight, 0, destY, copyWidth, copyHeight + destY, 16384, 9728);\n"
         "         SmpTvHole.opaqueCanvas(GlApi.smpHole);\n", TWIN),
        ("      this.device.directStateAccess().blitFrameBuffers(this.drawFbo, 0, 0, 0, copyWidth, copyHeight, 0, destY, copyWidth, copyHeight + destY, 16384, 9728);\n",
         "      this.device.directStateAccess().blitFrameBuffers(this.drawFbo, 0, 0, 0, copyWidth, copyHeight, 0, destY, copyWidth, copyHeight + destY, 16384, 9728);\n"
         "      SmpTvHole.opaqueCanvas(GlApi.smpHole);\n", TWIN),
    ]),
    # --- shulker previews (SmpTooltips, owner 2026-12-10): an item may bring its own ready-made tooltip component (the
    #     slot grid) in place of its tooltip image; the hook may also take vanilla's matching text lines out.
    # --- client mods round (owner 2026-12-10): minimap + waypoints, look-at panel, AppleSkin (SmpHud); our keys in
    #     Options › Controls (webExtraKeys). Hud is webcraft-patched with a rebuild cache: our hook says when it moves.
    # 1.8 block-hit (SmpCombat, review COMBAT-11): vanilla drops attack clicks while an item is in use; with a blocking
    # sword the click lets go of the block, hits, and the held use key blocks again in the same tick
    ("net/minecraft/client/Minecraft", [
        # A start broken off while loading (F5) made the next one leave fullscreen, for the sake of monitors stuck in another video
        # mode. A browser has no such mode (SmpFullscreen, F11 while loading).
        ("      if (!lastStartWasClean) {\n         displayData = displayData.withFullscreen(false);\n",
         "      if (!lastStartWasClean && this.options.fullscreenVideoModeString != null) {\n         displayData = displayData.withFullscreen(false);\n"),
        # Forced packs (SmpPacks): a resource load that failed drops the player's packs and keeps ours. When it fails again
        # with only ours on, one of them is the broken one: this session goes on without them (vanilla would throw the
        # player out to the title screen).
        ("         if (this.resourcePackRepository.getSelectedIds().size() <= 1) {\n"
         "            LOGGER.error(LogUtils.FATAL_MARKER, \"Failed to recover from resource pack error\", (Throwable)exception);\n",
         "         if (webDropPacks != null && webDropPacks.getAsBoolean()) {\n"
         "            this.clearResourcePacksOnError(exception, Component.translatable(\"resourcePack.runtime_failure\"), null);\n"
         "         } else if (this.resourcePackRepository.getSelectedIds().size() <= 1) {\n"
         "            LOGGER.error(LogUtils.FATAL_MARKER, \"Failed to recover from resource pack error\", (Throwable)exception);\n"),
        ("                        if (isRecovery) {\n                           this.downloadedPackSource.onRecoveryFailure();\n",
         "                        if (isRecovery && webDropPacks != null && webDropPacks.getAsBoolean()) {\n"
         "                           this.clearResourcePacksOnError(t, null, loadCookie);\n"
         "                        } else if (isRecovery) {\n                           this.downloadedPackSource.onRecoveryFailure();\n"),
        ("      this.options.resourcePacks.clear();\n      this.options.incompatibleResourcePacks.clear();\n",
         "      this.options.resourcePacks.clear();\n"
         "      this.options.resourcePacks.addAll(this.resourcePackRepository.getSelectedIds()); // what is on now: the next Done in the pack menu changes nothing\n"
         "      this.options.incompatibleResourcePacks.clear();\n"),
        ("   private void rollbackResourcePacks(final Throwable t, final @Nullable GameLoadCookie loadCookie) {\n",
         "   public static java.util.function.@Nullable BooleanSupplier webDropPacks; // SmpPacks: true = ours are off now, try once more\n\n"
         "   private void rollbackResourcePacks(final Throwable t, final @Nullable GameLoadCookie loadCookie) {\n"),
        # Cars (docs/CARS-PLAN.md § Driving client, "Clicking a car that drives past"): a passing car is picked as it is
        # DRAWN (SmpCarPick, after vanilla's pick), not by its click boxes (vanilla moves those every third tick, no
        # interpolation); a use or attack click on such a car goes to the server as C_PICK instead of an entity click,
        # judged on the picture that was on screen when the button went down (the tick that runs the click comes later).
        ("   private void pick(final float partialTicks) {\n",
         "   public static java.util.function.@Nullable BiFunction<HitResult, Float, HitResult> webPick; // SmpCarPick\n"
         "   public static java.util.function.@Nullable UnaryOperator<HitResult> webCarUse; // SmpCarPick: null = sent as C_PICK\n"
         "   public static java.util.function.@Nullable UnaryOperator<HitResult> webCarAttack; // SmpCarPick: the hit the click meant\n"
         "   public static java.util.function.@Nullable Predicate<HitResult> webCarAttackSent; // SmpCarPick: true = sent as C_PICK\n\n"
         "   private void pick(final float partialTicks) {\n"),
        ("            this.hitResult = this.player.raycastHitResult(partialTicks, cameraEntity);\n",
         "            this.hitResult = this.player.raycastHitResult(partialTicks, cameraEntity);\n"
         "            if (webPick != null) { // SmpCarPick\n               this.hitResult = webPick.apply(this.hitResult, partialTicks);\n            }\n"),
        ("         this.rightClickDelay = 4;\n         if (!this.player.isHandsBusy()) {\n",
         "         this.rightClickDelay = 4;\n         if (!this.player.isHandsBusy()) {\n"
         "            if (webCarUse != null) { // SmpCarPick\n"
         "               HitResult smpHit = webCarUse.apply(this.hitResult);\n"
         "               if (smpHit == null) {\n                  return;\n               }\n\n"
         "               this.hitResult = smpHit;\n            }\n\n"),
        ("               switch (this.hitResult.getType()) {\n                  case ENTITY:\n                     AttackRange customItemRange",
         "               if (webCarAttack != null) { // SmpCarPick\n                  this.hitResult = webCarAttack.apply(this.hitResult);\n               }\n\n"
         "               switch (this.hitResult.getType()) {\n                  case ENTITY:\n                     AttackRange customItemRange"),
        ("                        this.gameMode.attack(this.player, ((EntityHitResult)this.hitResult).getEntity());\n",
         "                        if (webCarAttackSent == null || !webCarAttackSent.test(this.hitResult)) { // SmpCarPick\n"
         "                           this.gameMode.attack(this.player, ((EntityHitResult)this.hitResult).getEntity());\n"
         "                        }\n"),
        ("   private void handleKeybinds() {\n",
         "   public static java.util.function.@Nullable BooleanSupplier webBlockHit; // SmpCombat: 1.8 block-hit\n\n"
         "   private void handleKeybinds() {\n"),
        ("         while (this.options.keyAttack.consumeClick()) {\n         }\n",
         "         if (webBlockHit != null && webBlockHit.getAsBoolean() && this.options.keyAttack.consumeClick()) { // SmpCombat\n"
         "            this.gameMode.releaseUsingItem(this.player);\n"
         "            instantAttack |= this.startAttack();\n"
         "         }\n\n"
         "         while (this.options.keyAttack.consumeClick()) {\n         }\n"),
        # Cars (docs/CARS-PLAN.md § Driving client): whoever has the wheel attacks and uses nothing (owner: passengers
        # may shoot and use items, the driver may not); the clicks are swallowed before guns or vanilla see them.
        # Guns (docs/GUNS-PLAN.md): with a gun in hand, attack = fire and use = aim; vanilla never sees those clicks
        # (no swing, no block breaking, no item use). SmpGuns gets the click counts and reads isDown() for full auto.
        ("      if (this.player.isUsingItem()) {\n         if (!this.options.keyUse.isDown()) {\n",
         "      if (webCarDriver != null && webCarDriver.getAsBoolean()) { // SmpCarNet: both hands on the wheel\n"
         "         boolean smpClicked = false;\n"
         "         while (this.options.keyAttack.consumeClick()) {\n            smpClicked = true;\n         }\n"
         "         int smpUses = 0;\n"
         "         while (this.options.keyUse.consumeClick()) {\n            smpClicked = true;\n            smpUses++;\n         }\n"
         "         while (this.options.keyPickItem.consumeClick()) {\n         }\n"
         "         if (this.player.isUsingItem()) {\n            this.gameMode.releaseUsingItem(this.player);\n         }\n"
         "         if (smpUses > 0 && webCarWheelUse != null && webCarWheelUse.getAsBoolean()) { // SmpCarNet: an item for the wheel (race menu)\n"
         "            this.gameMode.useItem(this.player, net.minecraft.world.InteractionHand.MAIN_HAND);\n         }\n"
         "         if (smpClicked && webCarArmedClick != null && webGunHeld != null && webGunHeld.getAsBoolean()) {\n"
         "            webCarArmedClick.run(); // the server says why nothing fired\n         }\n"
         "         return;\n      }\n\n"
         "      if (webGunHeld != null && webGunHeld.getAsBoolean()) { // SmpGuns\n"
         "         int smpAttacks = 0;\n         int smpUses = 0;\n"
         "         while (this.options.keyAttack.consumeClick()) {\n            smpAttacks++;\n         }\n"
         "         while (this.options.keyUse.consumeClick()) {\n            smpUses++;\n         }\n"
         "         while (this.options.keyPickItem.consumeClick()) {\n         }\n"
         "         if (webGunClicks != null) {\n            webGunClicks.accept(smpAttacks, smpUses);\n         }\n"
         "         return;\n      }\n\n"
         "      if (this.player.isUsingItem()) {\n         if (!this.options.keyUse.isDown()) {\n"),
        ("   private void handleKeybinds() {\n",
         "   public static java.util.function.@Nullable BooleanSupplier webGunHeld; // SmpGuns: a gun owns attack/use\n"
         "   public static java.util.function.@Nullable BiConsumer<Integer, Integer> webGunClicks; // SmpGuns\n"
         "   public static java.util.function.@Nullable BooleanSupplier webCarDriver; // SmpCarNet: the driver uses nothing\n"
         "   public static @Nullable Runnable webCarArmedClick; // SmpCarNet: a driver's click with a weapon in hand, swallowed\n"
         "   public static java.util.function.@Nullable BooleanSupplier webCarWheelUse; // SmpCarNet: the held item may be used at the wheel\n\n"
         "   private void handleKeybinds() {\n"),
    ]),
    ("net/minecraft/client/gui/components/ChatComponent", [
        ('   public void extractRenderState(\n      final GuiGraphicsExtractor graphics,\n      final Font font,\n',
         '   /** SmpHud: where the lines on screen now begin, GUI px; the screen\'s height without any. */\n'
         '   public int webTop(final int guiHeight, final int ticks) {\n      int[] top = {-1};\n'
         '      this.forEachLine(this.isChatFocused() ? ChatComponent.AlphaCalculator.FULLY_VISIBLE : ChatComponent.AlphaCalculator.timeBased(ticks),\n'
         '         (line, index, alpha) -> top[0] = Math.max(top[0], index));\n      double scale = this.getScale();\n'
         '      return top[0] < 0 ? guiHeight : Mth.floor((Mth.floor((guiHeight - 40) / scale) - (top[0] + 1) * this.getLineHeight()) * scale);\n   }\n\n'
         '   /** SmpHud: the right edge of the lines\' background, GUI px. */\n'
         '   public int webRight() {\n      return Mth.ceil(this.getWidth() + 12 * this.getScale());\n   }\n\n'
         '   public void extractRenderState(\n      final GuiGraphicsExtractor graphics,\n      final Font font,\n'),
    ]),
    ("net/minecraft/client/gui/Hud", [
        # the race menu's item at the wheel of a manual car: its name says when it takes a click (SmpCarNet)
        ("   private void extractSelectedItemName(final GuiGraphicsExtractor graphics) {\n",
         "   public static java.util.function.@Nullable UnaryOperator<Component> webItemName; // SmpCarNet\n\n"
         "   private void extractSelectedItemName(final GuiGraphicsExtractor graphics) {\n"),
        ("Component.empty().append(this.lastToolHighlight.getHoverName())",
         "Component.empty().append(webItemName == null ? this.lastToolHighlight.getHoverName() : webItemName.apply(this.lastToolHighlight.getHoverName()))"),
        ('   private boolean web263LastBuildHadDynamicOverlay;\n',
         '   private boolean web263LastBuildHadDynamicOverlay;\n   public static java.util.function.@Nullable Predicate<GuiGraphicsExtractor> webHudExtra; // SmpLock: minimap, look-at panel, waypoints (true = moving)\n   public static @Nullable WebFoodOverlay webFoodOverlay; // SmpLock: AppleSkin-style preview of the held food\n   public static java.util.function.@Nullable BooleanSupplier webHudAlwaysRebuild; // SmpLock: waypoint markers follow the camera\n   public static java.util.function.@Nullable LongSupplier webHudFingerprintExtra; // SmpLock: look-at panel content (no per-tick rebuild)\n   public static java.util.function.@Nullable Predicate<GuiGraphicsExtractor> webHudLate; // SmpVoiceHud: voice badge + radio label + hints\n   public static java.util.function.@Nullable IntUnaryOperator webBossDown; // SmpTouch: GUI width -> how far down the boss bars go\n   public static @Nullable WebSidebar webSidebar; // SmpHud: clear of the minimap and the touch buttons\n   public static java.util.function.@Nullable BiFunction<Scoreboard, java.util.List<PlayerScoreEntry>, java.util.List<PlayerScoreEntry>> webSidebarRows; // SmpHud: those that fit on a phone\n   public interface WebSidebar { int bottom(GuiGraphicsExtractor graphics, int left, int bottom, int rows); }\n   public static @Nullable WebOverlay webOverlay; // SmpHud: moves the action bar clear of the chat and the touch buttons\n   public interface WebOverlay { void place(GuiGraphicsExtractor graphics, Component text, int ticks, int alpha); }\n   public interface WebFoodOverlay { boolean draw(GuiGraphicsExtractor graphics, Player player, int yLineBase, int xRight); }\n'),
        # phones: the page's row of buttons sits at the top middle, right on the boss bars (12-27: a race's lap, place and
        # gaps are only there): they start under it
        ('      this.bossOverlay.extractRenderState(graphics);\n',
         '      int smpDown = webBossDown == null ? 0 : webBossDown.applyAsInt(graphics.guiWidth()); // SmpTouch\n      graphics.pose().pushMatrix();\n      graphics.pose().translate(0.0F, smpDown);\n'
         '      this.bossOverlay.extractRenderState(graphics);\n      graphics.pose().popMatrix();\n'),
        # the sidebar's title lay on the minimap's coordinates (12-27: on a race's grid both are read)
        ('      int bottom = graphics.guiHeight() / 2 + height / 3;\n',
         '      int bottom = graphics.guiHeight() / 2 + height / 3;\n      graphics.pose().pushMatrix();\n'),
        ('      DisplayEntry[] entriesToDisplay = scoreboard.listPlayerScores(objective)\n         .stream()\n',
         '      java.util.List<PlayerScoreEntry> smpRows = scoreboard.listPlayerScores(objective)\n         .stream()\n'),
        ('         .limit(15L)\n         .map(score -> {\n            PlayerTeam team',
         '         .limit(15L)\n         .toList();\n      if (webSidebarRows != null) smpRows = webSidebarRows.apply(scoreboard, smpRows); // SmpHud\n      DisplayEntry[] entriesToDisplay = smpRows.stream()\n         .map(score -> {\n            PlayerTeam team'),
        ('      int left = graphics.guiWidth() - biggestWidth - 3;\n',
         '      int left = graphics.guiWidth() - biggestWidth - 3;\n      if (webSidebar != null) bottom = webSidebar.bottom(graphics, left - 2, bottom, entriesCount); // SmpHud\n'),
        ('         graphics.text(this.getFont(), e.score, right - e.scoreWidth, y, -1, false);\n      }\n',
         '         graphics.text(this.getFont(), e.score, right - e.scoreWidth, y, -1, false);\n      }\n\n      graphics.pose().popMatrix(); // SmpHud\n'),
        ('   private void extractTitle(final GuiGraphicsExtractor graphics, final DeltaTracker deltaTracker) {\n',
         '   /** SmpHud: a big title is on screen. */\n   public boolean webTitle() {\n      return this.title != null && this.titleTime > 0;\n   }\n\n'
         '   private void extractTitle(final GuiGraphicsExtractor graphics, final DeltaTracker deltaTracker) {\n'),
        # the action bar was drawn on the chat's lines on small GUIs (12-27: "Press Left Shift to Dismount" on the welcome)
        ('            graphics.pose().translate(graphics.guiWidth() / 2, graphics.guiHeight() - 68);\n',
         '            if (webOverlay == null) {\n               graphics.pose().translate(graphics.guiWidth() / 2, graphics.guiHeight() - 68);\n            } else {\n'
         '               webOverlay.place(graphics, this.overlayMessageString, this.tickCount, alpha); // SmpActionBar\n            }\n'),
        # ... and it is drawn after the chat: where there is no room above the lines it lies on them, on a dark ground (SmpActionBar)
        ('            this.extractOverlayMessage(graphics, deltaTracker);\n            this.extractTitle(graphics, deltaTracker);\n            this.extractChat(graphics, deltaTracker);\n',
         '            this.extractTitle(graphics, deltaTracker);\n            this.extractChat(graphics, deltaTracker);\n            this.extractOverlayMessage(graphics, deltaTracker);\n'),
        ('   private void extractOverlayMessage(final GuiGraphicsExtractor graphics, final DeltaTracker deltaTracker) {\n',
         '   /** SmpActionBar: once more, over the open chat. */\n   public void webOverlayAgain(final GuiGraphicsExtractor graphics) {\n'
         '      this.extractOverlayMessage(graphics, this.minecraft.getDeltaTracker());\n   }\n\n'
         '   private void extractOverlayMessage(final GuiGraphicsExtractor graphics, final DeltaTracker deltaTracker) {\n'),
        # voice badge, radio label, voice hints (SmpVoiceHud): after the chat (a hint is never under chat lines), before
        # the tab list; its elements don't count as the block's dynamic ones (they are in the fingerprint instead)
        ('            this.extractChat(graphics, deltaTracker);\n',
         '            this.extractChat(graphics, deltaTracker);\n            if (webHudLate != null) { // SmpVoiceHud\n'
         '               int smpN = grs.web263ElementAddedCount;\n'
         '               if (webHudLate.test(graphics)) {\n                  this.web263LastBuildHadDynamicOverlay = true;\n               }\n'
         '               beforeDyn2 += grs.web263ElementAddedCount - smpN;\n            }\n'),
        ('            this.extractDemoOverlay(graphics, deltaTracker);\n',
         '            if (webHudExtra != null && webHudExtra.test(graphics)) { // SmpLock\n               this.web263LastBuildHadDynamicOverlay = true;\n            }\n            this.extractDemoOverlay(graphics, deltaTracker);\n'),
        ('            this.extractFood(graphics, player, yLineBase, xRight);\n',
         '            this.extractFood(graphics, player, yLineBase, xRight);\n            if (webFoodOverlay != null && webFoodOverlay.draw(graphics, player, yLineBase, xRight)) { // SmpLock\n               this.web263LastBuildHadDynamicOverlay = true;\n            }\n'),
        ('         || this.minecraft.isDemo()) {\n         return -1L;\n      }\n',
         '         || this.minecraft.isDemo()) {\n         return -1L;\n      }\n      if (webHudAlwaysRebuild != null && webHudAlwaysRebuild.getAsBoolean()) { // SmpLock\n         return -1L;\n      }\n'),
        # Guns: a held gun draws its own crosshair (four lines that bloom with recoil/movement, gone while aiming)
        ("   private void extractCrosshair(final GuiGraphicsExtractor graphics, final DeltaTracker deltaTracker) {\n",
         "   public static java.util.function.@Nullable Predicate<GuiGraphicsExtractor> webCrosshair; // SmpGunFx\n\n"
         "   private void extractCrosshair(final GuiGraphicsExtractor graphics, final DeltaTracker deltaTracker) {\n"
         "      if (webCrosshair != null && webCrosshair.test(graphics)) {\n         return;\n      }\n"),
        # the boss bars' names, for whatever must not lie on them (SmpLookAt): the overlay's own list is private
        ('      this.bossOverlay = new BossHealthOverlay(minecraft);\n',
         '      this.bossOverlay = new BossHealthOverlay(minecraft) { // SmpLookAt\n'
         '         @Override\n         public void update(final net.minecraft.network.protocol.game.ClientboundBossEventPacket packet) {\n'
         '            super.update(packet);\n            if (webBossBars != null) {\n               webBossBars.accept(packet);\n            }\n         }\n\n'
         '         @Override\n         public void reset() {\n            super.reset();\n            if (webBossBars != null) {\n               webBossBars.accept(null);\n            }\n         }\n'
         '      };\n'),
        ('   public BossHealthOverlay getBossOverlay() {\n',
         '   public static java.util.function.@Nullable Consumer<net.minecraft.network.protocol.game.ClientboundBossEventPacket> webBossBars; // SmpLookAt (null = all gone)\n\n'
         '   public BossHealthOverlay getBossOverlay() {\n'),
        # review CMAP-11: the look-at panel changes what's drawn, not every tick: its hash joins the fingerprint
        ('      boolean canHurt = this.minecraft.gameMode.canHurtPlayer();\n',
         '      if (webHudFingerprintExtra != null) { // SmpLock\n         h = mix64(h, webHudFingerprintExtra.getAsLong());\n      }\n'
         '      boolean canHurt = this.minecraft.gameMode.canHurtPlayer();\n'),
    ]),
    ("net/minecraft/client/Options", [
        # Forced packs (SmpPacks): vanilla leaves fixed packs out of options.txt. SmpPacks writes ours in before every
        # start, so without this the list differed at every Done in the pack menu: all resources loaded again for nothing.
        ("      for (Pack entry : packRepository.getSelectedPacks()) {\n         if (!entry.isFixedPosition()) {\n",
         "      for (Pack entry : packRepository.getSelectedPacks()) {\n         if (!entry.isFixedPosition() || PackRepository.webForced(entry)) {\n"),  # Done in the menu
        ("      for (Pack entry : repository.getSelectedPacks()) {\n         if (!entry.isFixedPosition()) {\n",
         "      for (Pack entry : repository.getSelectedPacks()) {\n         if (!entry.isFixedPosition() || PackRepository.webForced(entry)) {\n"),  # the start
        # the Fullscreen button names its key: "Fullscreen: OFF (F11)" (owner 12-26)
        ('   private final OptionInstance<Boolean> fullscreen = OptionInstance.createBoolean("options.fullscreen", false, value -> {\n',
         '   private final OptionInstance<Boolean> fullscreen = OptionInstance.createBoolean("options.fullscreen", OptionInstance.noTooltip(),\n'
         '      (caption, value) -> webFullscreenLabel != null ? webFullscreenLabel.apply(value) // SmpFullscreen\n'
         '         : value ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF, false, value -> {\n'),
        # settings safety (owner 12-23): values we force (V-Sync, chunk priority) must not flip the player's preset to
        # Custom, a preset must not undo them, and SmpRecover rolls back the video options that broke rendering
        ("   public void applyGraphicsPreset(final GraphicsPreset value) {\n"
         "      this.isApplyingGraphicsPreset = true;\n      value.apply(this.minecraft);\n",
         "   public static java.util.function.@Nullable Function<Boolean, Component> webFullscreenLabel; // SmpFullscreen: the bound key\n"
         "   public static @Nullable Consumer<Options> webAfterPreset; // SmpLock: forced values, kept under every preset\n\n"
         "   /** SmpLock: change options without turning the graphics preset to Custom (values we force, not the player). */\n"
         "   public void webQuietly(final Runnable change) {\n"
         "      boolean was = this.isApplyingGraphicsPreset;\n      this.isApplyingGraphicsPreset = true;\n"
         "      try {\n         change.run();\n      } finally {\n         this.isApplyingGraphicsPreset = was;\n      }\n   }\n\n"
         "   /** SmpRecover: every video option by its options.txt name. */\n"
         "   public void webVisitVideo(final java.util.function.BiConsumer<String, OptionInstance<?>> visitor) {\n"
         "      this.processDumpedOptions(new Options.OptionAccess() {\n"
         "         @Override\n         public <T> void process(final String name, final OptionInstance<T> option) {\n"
         "            visitor.accept(name, option);\n         }\n      });\n   }\n\n"
         "   /** SmpHeavy: false = don't apply (a phone asks before High; the gate puts the label back). */\n"
         "   public static java.util.function.@Nullable Predicate<GraphicsPreset> webPresetGate;\n\n"
         "   public void applyGraphicsPreset(final GraphicsPreset value) {\n"
         "      if (webPresetGate != null && !webPresetGate.test(value)) {\n         return;\n      }\n"
         "      this.isApplyingGraphicsPreset = true;\n      value.apply(this.minecraft);\n"
         "      if (webAfterPreset != null) {\n         webAfterPreset.accept(this);\n      }\n"),
        # browser-tuned presets (SmpPresets): the slider's Fast / Fancy / Fabulous! slots read Low / Medium / High
        ("      (caption, value) -> genericValueLabel(caption, Component.translatable(value.getKey())),\n"
         "      new SliderableEnum<>(List.of(GraphicsPreset.values()), GraphicsPreset.CODEC),\n",
         "      (caption, value) -> genericValueLabel(caption, switch (value) { // SmpLock: browser-tuned presets\n"
         "         case FAST -> Component.literal(\"Low\");\n         case FANCY -> Component.literal(\"Medium\");\n"
         "         case FABULOUS -> Component.literal(\"High\");\n         default -> Component.translatable(value.getKey());\n      }),\n"
         "      new SliderableEnum<>(List.of(GraphicsPreset.values()), GraphicsPreset.CODEC),\n"),
        ('   public final KeyMapping[] keyMappings = Stream.of(',
         '   public static KeyMapping[] webExtraKeys = new KeyMapping[0]; // SmpLock: our keys (set before Options is built)\n   public final KeyMapping[] keyMappings = Stream.of('),
        ('         this.keyHotbarSlots,\n         this.debugKeys\n      )\n',
         '         this.keyHotbarSlots,\n         this.debugKeys,\n         webExtraKeys\n      )\n'),
        # dynamic view distance (smp-polish ViewDistance): the Render Distance caption adds what the server gives now,
        # "(actual: 12)", when that is less (overlay SmpViewLabel; vanilla already keeps the server's radius here)
        ('   private int serverRenderDistance = 0;\n',
         '   private int serverRenderDistance = 0;\n'
         '   public static java.util.function.@Nullable BiFunction<Component, Integer, Component> webRenderDistanceLabel; // SmpViewLabel\n\n'
         '   public int webServerRenderDistance() { // SmpViewLabel\n      return this.serverRenderDistance;\n   }\n'),
        ('         (caption, value) -> genericValueLabel(caption, Component.translatable("options.chunks", value)),\n'
         '         new DynamicRenderDistanceRange(',
         '         (caption, value) -> webRenderDistanceLabel != null ? webRenderDistanceLabel.apply(caption, value) // SmpViewLabel\n'
         '            : genericValueLabel(caption, Component.translatable("options.chunks", value)),\n'
         '         new DynamicRenderDistanceRange('),
    ]),
    ("net/minecraft/client/gui/GuiGraphicsExtractor", [
        ("   public static @Nullable WebTooltipHook webTooltipHook;\n",
         "   public static @Nullable WebTooltipHook webTooltipHook;\n"
         "   public static java.util.function.@Nullable BiFunction<ItemStack, List<Component>, ClientTooltipComponent> webItemTooltipImage; // SmpLock\n"
         "   public static java.util.function.@Nullable Supplier<ItemStack> webHoveredStack; // SmpLock: a container screen's hovered item\n"),
        # container screens pass lines + image, not the stack: the hovered slot's stack comes from the screen
        ("      List<ClientTooltipComponent> components = texts.stream()\n         .map(Component::getVisualOrderText)\n",
         "      if (webItemTooltipImage != null && webHoveredStack != null && optionalImage.isEmpty()) { // SmpLock: shulker previews\n"
         "         ItemStack smpStack = webHoveredStack.get();\n"
         "         if (smpStack != null && !smpStack.isEmpty()) {\n"
         "            List<Component> smpLines = new ArrayList<>(texts);\n"
         "            ClientTooltipComponent smpImage = webItemTooltipImage.apply(smpStack, smpLines);\n"
         "            if (smpImage != null) {\n"
         "               List<ClientTooltipComponent> smpComponents = smpLines.stream().map(Component::getVisualOrderText)\n"
         "                  .map(ClientTooltipComponent::create).collect(Util.toMutableList());\n"
         "               smpComponents.add(smpComponents.isEmpty() ? 0 : 1, smpImage);\n"
         "               this.setTooltipForNextFrameInternal(font, smpComponents, xo, yo, DefaultTooltipPositioner.INSTANCE, style, false,\n"
         "                  extraSpaceAfterFirstLine);\n"
         "               return;\n"
         "            }\n"
         "         }\n"
         "      }\n"
         "      List<ClientTooltipComponent> components = texts.stream()\n         .map(Component::getVisualOrderText)\n"),
        ("         webTooltipHook.onTooltip(itemStack, lines, xo, yo);\n      }\n",
         "         webTooltipHook.onTooltip(itemStack, lines, xo, yo);\n      }\n"
         "      if (webItemTooltipImage != null) { // SmpLock: shulker previews\n"
         "         lines = new ArrayList<>(lines);\n"
         "         ClientTooltipComponent smpImage = webItemTooltipImage.apply(itemStack, lines);\n"
         "         if (smpImage != null) {\n"
         "            List<ClientTooltipComponent> smpComponents = lines.stream().map(Component::getVisualOrderText)\n"
         "               .map(ClientTooltipComponent::create).collect(Util.toMutableList());\n"
         "            smpComponents.add(smpComponents.isEmpty() ? 0 : 1, smpImage);\n"
         "            this.setTooltipForNextFrameInternal(font, smpComponents, xo, yo, DefaultTooltipPositioner.INSTANCE,\n"
         "               itemStack.get(DataComponents.TOOLTIP_STYLE), false, true);\n"
         "            return;\n"
         "         }\n"
         "      }\n"),
    ]),
    # Guns (docs/GUNS-PLAN.md): vanilla drops an unknown channel's bytes both ways. smp:* payloads keep them: incoming
    # ones go to a hook (decoded on the network side; SmpGunNet queues them for the frame), outgoing ones carry webData.
    # ClientCommonPacketListenerImpl ignores DiscardedPayloads, so the decoder is the only place that sees them.
    ("net/minecraft/network/protocol/common/custom/DiscardedPayload", [
        # upstream (7852f0e) now keeps the bytes (`data`) and writes them, so sending needs nothing from us; reading an
        # smp: channel still has to reach SmpGunNet before the listener drops the payload
        ("public record DiscardedPayload(Identifier id, byte[] data) implements CustomPacketPayload {\n",
         "public record DiscardedPayload(Identifier id, byte[] data) implements CustomPacketPayload {\n"
         "   public static java.util.function.BiConsumer<Identifier, byte[]> webIncoming; // SmpGunNet\n"),
        ("            buf.skipBytes(length);\n            return new DiscardedPayload(id, EMPTY);\n",
         "            if (\"smp\".equals(id.getNamespace()) && length > 0) { // SmpGunNet\n"
         "               byte[] smpData = new byte[length];\n               buf.readBytes(smpData);\n"
         "               if (webIncoming != null) {\n                  webIncoming.accept(id, smpData);\n               }\n"
         "               return new DiscardedPayload(id, smpData);\n            }\n"
         "            buf.skipBytes(length);\n            return new DiscardedPayload(id, EMPTY);\n"),
    ]),
    # Guns: a held gun is drawn by SmpGuns (TaCZ model + animations + arms) instead of vanilla's arm and item
    ("net/minecraft/client/renderer/FirstPersonHandsAndItemsRenderer", [
        ("   private final Minecraft minecraft;\n",
         "   private final Minecraft minecraft;\n"
         "   public static WebGunHands webGunHands; // SmpGuns\n\n"
         "   public interface WebGunHands {\n"
         "      boolean submit(float partialTicks, PoseStack poseStack, SubmitNodeCollector collector, PlayerRenderState playerState,\n"
         "         FirstPersonHandsAndItemsRenderState state);\n   }\n"),
        ("      AvatarRenderState avatarRenderState = playerState.avatarRenderState;\n"
         "      if (avatarRenderState != null && state.handRenderSelection != null) {\n"
         "         float attackValue = avatarRenderState.swingAnimation;\n",
         "      AvatarRenderState avatarRenderState = playerState.avatarRenderState;\n"
         "      if (webGunHands != null && avatarRenderState != null && webGunHands.submit(partialTicks, poseStack, submitNodeCollector, playerState, state)) {\n"
         "         return; // SmpGuns\n      }\n"
         "      if (avatarRenderState != null && state.handRenderSelection != null) {\n"
         "         float attackValue = avatarRenderState.swingAnimation;\n"),
    ]),
    # pack sounds (guns, owner 2026-12-14: "no gunshot noises"): upstream plays only vanilla sounds (hash lookup in
    # Mojang's asset index + fetch from the site); a sound that isn't in the index is read from the resource packs and
    # decoded by overlay SmpAudio instead of failing silently. (A webcraft "twin": its output is in target_teavm_263.)
    ("net/minecraft/client/sounds/SoundBufferLibrary", [
        ("\tpublic SoundBufferLibrary(final ResourceProvider resourceProvider) {\n\t}\n",
     "\tprivate final ResourceProvider smpResources; // SmpAudio: pack sounds\n\n"
     "\tpublic SoundBufferLibrary(final ResourceProvider resourceProvider) {\n\t\tthis.smpResources = resourceProvider;\n\t}\n"),
        ("\t\tWebAudio.load(key(location), buffer -> {\n",
     "\t\tjava.util.function.Consumer<AudioBuffer> smpDone = buffer -> { // SmpAudio: shared by both loaders\n"),
        ("\t\t\t\tfuture.completeExceptionally(error);\n\t\t\t}\n\t\t});\n\t\treturn future;\n",
     "\t\t\t\tfuture.completeExceptionally(error);\n\t\t\t}\n\t\t};\n"
     "\t\tif (WebAudio.url(key(location)) != null\n"
     "\t\t\t|| !net.minecraft.client.web.smp.SmpAudio.load(this.smpResources, location, smpDone)) { // SmpAudio\n"
     "\t\t\tWebAudio.load(key(location), smpDone);\n\t\t}\n\t\treturn future;\n"),
        ("\t\tthis.inFlight.clear();\n\t\tWebAudio.forget();\n",
     "\t\tthis.inFlight.clear();\n\t\tWebAudio.forget();\n\t\tnet.minecraft.client.web.smp.SmpAudio.forget(); // SmpAudio\n"),
    ]),
    # the resource-reload screen (owner 2026-12-14: "make the mojang loading resource pack screen match"): brand void
    # instead of Mojang red, our wordmark instead of the Mojang Studios logo (drawn by SmpScreen), a glow-green bar
    ("net/minecraft/client/gui/screens/LoadingOverlay", [
        ("   private static final IntSupplier BRAND_BACKGROUND = () -> Minecraft.getInstance().options.darkMojangStudiosBackground().get()\n"
         "      ? LOGO_BACKGROUND_COLOR_DARK\n      : LOGO_BACKGROUND_COLOR;\n",
         "   private static final IntSupplier BRAND_BACKGROUND = () -> 0xFF050607; // SmpLock: brand void (docs/BRANDING.md)\n"
         "   public static WebLogo webLogo; // SmpScreen: our wordmark instead of the Mojang Studios logo\n\n"
         "   public interface WebLogo {\n      void draw(GuiGraphicsExtractor graphics, int centerX, int centerY, int height, float alpha);\n   }\n"),
        ("      int color = ARGB.white(logoAlpha);\n",
         "      int color = ARGB.white(webLogo != null ? 0.0F : logoAlpha); // SmpScreen draws the wordmark instead\n"
         "      if (webLogo != null) {\n         webLogo.draw(graphics, contentX, logoY, (int)logoHeight, logoAlpha);\n      }\n"),
        ("      int white = ARGB.color(alpha, 255, 255, 255);\n",
         "      int white = ARGB.color(alpha, 143, 209, 158); // SmpLock: glow green bar\n"),
    ]),
    # guns in someone's hand (other players, F5): the TaCZ model instead of the carrot-on-a-stick base item
    ("net/minecraft/client/renderer/entity/layers/ItemInHandLayer", [
        ("         item.submit(poseStack, submitNodeCollector, lightCoords, OverlayTexture.NO_OVERLAY, state.outlineColor);\n",
         "         if (webGunItem == null || !webGunItem.submit(itemStack, poseStack, submitNodeCollector, lightCoords)) { // SmpGuns\n"
         "            item.submit(poseStack, submitNodeCollector, lightCoords, OverlayTexture.NO_OVERLAY, state.outlineColor);\n"
         "         }\n"),
        ("   protected void submitArmWithItem(\n",
         "   public static WebGunItem webGunItem; // SmpGuns\n\n"
         "   public interface WebGunItem {\n"
         "      boolean submit(ItemStack itemStack, PoseStack poseStack, SubmitNodeCollector collector, int lightCoords);\n   }\n\n"
         "   protected void submitArmWithItem(\n"),
    ]),
    # guns lying around and in item frames: the same model (TaCZ's ground / fixed transforms)
    ("net/minecraft/client/renderer/entity/state/ItemClusterRenderState", [
        ("   public int count;\n", "   public int count;\n   public ItemStack webStack = ItemStack.EMPTY; // SmpGuns\n"),
        ("      itemModelResolver.updateForNonLiving(this.item, stack, ItemDisplayContext.GROUND, entity);\n",
         "      itemModelResolver.updateForNonLiving(this.item, stack, ItemDisplayContext.GROUND, entity);\n      this.webStack = stack; // SmpGuns\n"),
    ]),
    ("net/minecraft/client/renderer/entity/ItemEntityRenderer", [
        ("   private static final float ITEM_BUNDLE_OFFSET_SCALE = 0.15F;\n",
         "   public static net.minecraft.client.renderer.entity.layers.ItemInHandLayer.WebGunItem webGunItem; // SmpGuns\n"
         "   private static final float ITEM_BUNDLE_OFFSET_SCALE = 0.15F;\n"),
        ("         float minOffsetY = -((float)boundingBox.minY) + 0.0625F;\n",
         "         boolean gun = webGunItem != null && webGunItem.submit(state.webStack, null, null, 0); // SmpGuns\n"
         "         float minOffsetY = gun ? 0.25F : -((float)boundingBox.minY) + 0.0625F;\n"),
        ("         submitMultipleFromCount(poseStack, submitNodeCollector, state.lightCoords, state, this.random, boundingBox);\n         poseStack.popPose();\n",
         "         if (!gun || !webGunItem.submit(state.webStack, poseStack, submitNodeCollector, state.lightCoords)) {\n"
         "            submitMultipleFromCount(poseStack, submitNodeCollector, state.lightCoords, state, this.random, boundingBox);\n         }\n\n"
         "         poseStack.popPose();\n"),
    ]),
    ("net/minecraft/client/renderer/entity/state/ItemFrameRenderState", [
        ("   public int rotation;\n", "   public int rotation;\n   public net.minecraft.world.item.ItemStack webStack = net.minecraft.world.item.ItemStack.EMPTY; // SmpGuns\n"),
    ]),
    ("net/minecraft/client/renderer/entity/ItemFrameRenderer", [
        ("         state.item.submit(poseStack, submitNodeCollector, lightVal, OverlayTexture.NO_OVERLAY, state.outlineColor);\n",
         "         if (webGunItem == null || !webGunItem.submit(state.webStack, poseStack, submitNodeCollector, lightVal)) { // SmpGuns\n"
         "            state.item.submit(poseStack, submitNodeCollector, lightVal, OverlayTexture.NO_OVERLAY, state.outlineColor);\n         }\n"),
        ("      state.rotation = entity.getRotation();\n", "      state.rotation = entity.getRotation();\n      state.webStack = itemStack; // SmpGuns\n"),
        ("   public ItemFrameRenderState createRenderState() {\n",
         "   public static net.minecraft.client.renderer.entity.layers.ItemInHandLayer.WebGunItem webGunItem; // SmpGuns\n\n"
         "   public ItemFrameRenderState createRenderState() {\n"),
    ]),
    # someone holding a gun holds it up, both hands forward (vanilla's charged-crossbow pose), not hanging like a sword
    ("net/minecraft/client/renderer/entity/player/AvatarRenderer", [
        ("      } else if (!avatar.isSwinging() && itemInHand.is(Items.CROSSBOW) && CrossbowItem.isCharged(itemInHand)) {\n",
         "      } else if (webGunPose != null && webGunPose.test(itemInHand) // SmpGuns\n"
         "         || !avatar.isSwinging() && itemInHand.is(Items.CROSSBOW) && CrossbowItem.isCharged(itemInHand)) {\n"),
        ("   private static ArmPose getArmPose(final Avatar avatar, final ItemStack itemInHand, final InteractionHand hand) {\n",
         "   public static java.util.function.Predicate<ItemStack> webGunPose; // SmpGuns: guns are held up\n\n"
         "   private static ArmPose getArmPose(final Avatar avatar, final ItemStack itemInHand, final InteractionHand hand) {\n"),
        # cars: whoever sits in one is drawn on its seat and turns with the car (SmpCarRiders)
        ("   protected boolean shouldRenderLayers(final AvatarRenderState state) {\n",
         "   public interface WebRide { // SmpCarRiders\n      void extract(Avatar who, AvatarRenderState state, float partialTicks);\n\n"
         "      boolean turn(AvatarRenderState state, PoseStack poseStack);\n   }\n\n   public static WebRide webRide;\n\n"
         "   protected boolean shouldRenderLayers(final AvatarRenderState state) {\n"),
        # live activity: a layer of ours round every player's body (SmpLivePanel: the menu they have open)
        ("      this.addLayer(new BeeStingerLayer<>(this, context));\n",
         "      this.addLayer(new BeeStingerLayer<>(this, context));\n      this.addLayer(new WebBodyLayer(this)); // SmpLivePanel\n"),
        ("   protected boolean shouldRenderLayers(final AvatarRenderState state) {\n",
         "   public interface WebBody { // SmpLivePanel\n"
         "      void draw(PoseStack poseStack, SubmitNodeCollector collector, int lightCoords, AvatarRenderState state);\n   }\n\n"
         "   public static WebBody webBody;\n\n"
         "   private static final class WebBodyLayer extends net.minecraft.client.renderer.entity.layers.RenderLayer<AvatarRenderState, PlayerModel> {\n"
         "      WebBodyLayer(final net.minecraft.client.renderer.entity.RenderLayerParent<AvatarRenderState, PlayerModel> parent) {\n         super(parent);\n      }\n\n"
         "      public void submit(final PoseStack poseStack, final SubmitNodeCollector collector, final int lightCoords, final AvatarRenderState state, final float yRot, final float xRot) {\n"
         "         if (webBody != null) {\n            webBody.draw(poseStack, collector, lightCoords, state);\n         }\n      }\n   }\n\n"
         "   protected boolean shouldRenderLayers(final AvatarRenderState state) {\n"),
        ("            this.itemModelResolver.updateForLiving(state.heldOnHead, useItem, ItemDisplayContext.HEAD, entity);\n         }\n      }\n",
         "            this.itemModelResolver.updateForLiving(state.heldOnHead, useItem, ItemDisplayContext.HEAD, entity);\n         }\n      }\n\n"
         "      if (webRide != null) { // SmpCarRiders\n         webRide.extract(entity, state, partialTicks);\n      }\n"),
        ("      float swimAmount = state.swimAmount;\n      float xRot = state.xRot;\n",
         "      if (webRide != null && webRide.turn(state, poseStack)) { // SmpCarRiders\n         return;\n      }\n\n"
         "      float swimAmount = state.swimAmount;\n      float xRot = state.xRot;\n"),
    ]),
    # cars: the driver's hands on the wheel (SmpCarRiders), after vanilla's pose
    ("net/minecraft/client/model/player/PlayerModel", [
        ("      super.setupAnim(state);\n",
         "      super.setupAnim(state);\n      if (webPose != null) { // SmpCarRiders\n         webPose.accept(this, state);\n      }\n"),
        ("   public void setupAnim(final AvatarRenderState state) {\n",
         "   public static java.util.function.BiConsumer<PlayerModel, AvatarRenderState> webPose; // SmpCarRiders\n\n"
         "   public void setupAnim(final AvatarRenderState state) {\n"),
    ]),
    # cars: a driver in first person sees their own arms on the wheel, not vanilla's hand (SmpCarRiders)
    ("net/minecraft/client/renderer/extract/LevelExtractor", [
        ("         if ((entity == cameraEntity && !cameraEntityVisible) || (entity instanceof LocalPlayer && cameraEntity != entity)) {\n",
         "         if ((entity == cameraEntity && !cameraEntityVisible) || (entity instanceof LocalPlayer && cameraEntity != entity)\n"
         "            || net.minecraft.client.web.smp.SmpCarRiders.hidden(entity)) { // SmpCarRiders: a stowaway in a closed trunk\n", TWIN),
        # cars: the item display that stands in for a car on clients without our overlay isn't drawn here (SmpCarNet)
        ("            || net.minecraft.client.web.smp.SmpCarRiders.hidden(entity)) { // SmpCarRiders: a stowaway in a closed trunk\n",
         "            || net.minecraft.client.web.smp.SmpCarRiders.hidden(entity) // SmpCarRiders: a stowaway in a closed trunk\n"
         "            || net.minecraft.client.web.smp.SmpCarNet.hidden(entity)) { // SmpCarNet: the car's vanilla stand-in\n", TWIN),
        ("      boolean cameraEntityVisible = camera.isDetached() || cameraEntity instanceof LivingEntity living && living.isSleeping();\n",
         "      boolean cameraEntityVisible = camera.isDetached() || cameraEntity instanceof LivingEntity living && living.isSleeping()\n"
         "         || net.minecraft.client.web.smp.SmpCarRiders.drawSelf(cameraEntity); // SmpCarRiders: the driver's own arms\n", TWIN),
        # the driver's own arms are drawn on the seat, round the camera: never culled by where the vanilla entity is. It
        # rides the car's stand-in, which follows the server's updates behind the predicted car the camera sits in: at
        # speed that is behind the eye (out of the frustum) or past webcraft's occlusion culling (moved over a block a
        # tick), and the arms went (owner 12-24)
        ("         float entityPartialTicks = runsNormally || !tickRateManager.isEntityFrozen(entity) ? normalPartialTicks : frozenPartialTicks;\n"
         "         if (this.isEntityVisible(\n",
         "         float entityPartialTicks = runsNormally || !tickRateManager.isEntityFrozen(entity) ? normalPartialTicks : frozenPartialTicks;\n"
         "         if (entity == cameraEntity && cameraEntityVisible && net.minecraft.client.web.smp.SmpCarRiders.drawSelf(entity) // SmpCarRiders\n"
         "            || this.isEntityVisible(\n", TWIN),
    ]),
    # The Colossus (SmpTv): lamps and torches go down while the biggest TV plays and you are in its hall; daylight stays
    ("net/minecraft/client/renderer/LightmapRenderStateExtractor", [
        ("            renderState.blockFactor = this.blockLightFlicker + 1.4F;\n",
         "            renderState.blockFactor = (this.blockLightFlicker + 1.4F) * net.minecraft.client.web.smp.SmpTv.houseLights(); // SmpTv\n", TWIN),
    ]),
    ("net/minecraft/client/renderer/GameRenderer", [
        # the Schematics screen's 3D preview draws its own mesh into a picture-in-picture (SmpSchemView)
        ("            new GuiProfilerChartRenderer()\n",
         "            new GuiProfilerChartRenderer(),\n"
         "            net.minecraft.client.web.smp.SmpSchematics.previewRenderer(),\n"
         "            net.minecraft.client.web.smp.SmpBrowseSkins.shelfRenderer()\n", TWIN),
        # TV spike: after a shader pack's post passes, before the hand (SmpTv punches the screen's hole again)
        ("public class GameRenderer implements AutoCloseable, Projector, ResourceManagerReloadListener {\n",
         "public class GameRenderer implements AutoCloseable, Projector, ResourceManagerReloadListener {\n"
         "   public static @Nullable Runnable webAfterPostPasses; // SmpTv\n"
         "   public static @Nullable Runnable webBeforePostPasses; // SmpTv\n", TWIN),
        ("      net.minecraft.client.web.shaderpack.ShaderPacks.afterLevel(this, projectionMatrix, this.gameRenderState);\n",
         "      if (webBeforePostPasses != null) { // SmpTv\n         webBeforePostPasses.run();\n      }\n"
         "      net.minecraft.client.web.shaderpack.ShaderPacks.afterLevel(this, projectionMatrix, this.gameRenderState);\n"
         "      if (webAfterPostPasses != null) { // SmpTv\n         webAfterPostPasses.run();\n      }\n", TWIN),
        # the projection the world is really drawn with (view shake and nausea warp included): SmpTv places its player by it
        ("public class GameRenderer implements AutoCloseable, Projector, ResourceManagerReloadListener {\n",
         "public class GameRenderer implements AutoCloseable, Projector, ResourceManagerReloadListener {\n"
         "   public static final Matrix4f webLevelProjection = new Matrix4f(); // SmpTv\n", TWIN),
        ("      RenderSystem.setProjectionMatrix(this.levelProjectionMatrixBuffer.getBuffer(projectionMatrix), ProjectionType.PERSPECTIVE);\n"
         "      profiler.popPush(\"fog\");\n",
         "      webLevelProjection.set(projectionMatrix); // SmpTv\n"
         "      RenderSystem.setProjectionMatrix(this.levelProjectionMatrixBuffer.getBuffer(projectionMatrix), ProjectionType.PERSPECTIVE);\n"
         "      profiler.popPush(\"fog\");\n", TWIN),
        ("public class GameRenderer implements AutoCloseable, Projector, ResourceManagerReloadListener {\n",
         "public class GameRenderer implements AutoCloseable, Projector, ResourceManagerReloadListener {\n"
         "   public static java.util.function.@Nullable UnaryOperator<net.minecraft.client.CloudStatus> webCloudFilter; // SmpLock\n"
         "   public static java.util.function.@Nullable Consumer<PoseStack> webCameraShake; // SmpGuns: the animation's camera bone\n"),
        # world and hand both go through bobHurt: the gun animation's camera shake (TaCZ "camera" bone) moves both
        ("   private void bobHurt(final CameraRenderState cameraState, final PoseStack poseStack) {\n",
         "   private void bobHurt(final CameraRenderState cameraState, final PoseStack poseStack) {\n"
         "      if (webCameraShake != null) {\n         webCameraShake.accept(poseStack);\n      }\n\n"),
        # gun optics: SmpStencil (see FrameBufferCache above). TaCZ draws no view bobbing with a gun in hand either.
        ("public class GameRenderer implements AutoCloseable, Projector, ResourceManagerReloadListener {\n",
         "public class GameRenderer implements AutoCloseable, Projector, ResourceManagerReloadListener {\n"
         "   public static java.util.function.@Nullable IntSupplier webHandStencil; // SmpGuns: 0 no, 1 sight, 2 scope\n"
         "   public static java.util.function.@Nullable IntConsumer webHandPass; // SmpGuns: > 0 begins, 0 ends\n"
         "   public static java.util.function.@Nullable BooleanSupplier webNoBob; // SmpGuns\n", TWIN),
        ("   private void bobView(final CameraRenderState cameraState, final PoseStack poseStack) {\n",
         "   private void bobView(final CameraRenderState cameraState, final PoseStack poseStack) {\n"
         "      if (webNoBob != null && webNoBob.getAsBoolean()) {\n         return; // SmpGuns\n      }\n\n", TWIN),
        ('new TextureTarget("hud_3d_depth", width, height, null, GpuFormat.D32_FLOAT)',
         'new TextureTarget("hud_3d_depth", width, height, null, GpuFormat.D24_UNORM_S8_UINT)', TWIN),
        ("      RenderTarget depthTarget = consistentDepthRequired ? this.getOrCreateHud3DTarget() : this.mainRenderTarget;\n",
         "      int smpStencil = webHandStencil == null ? 0 : webHandStencil.getAsInt(); // SmpGuns\n"
         "      boolean ownDepth = consistentDepthRequired || smpStencil > 0;\n"
         "      RenderTarget depthTarget = ownDepth ? this.getOrCreateHud3DTarget() : this.mainRenderTarget;\n", TWIN),
        ("      boolean fuseClear = Web263RenderFlags.TBDR_FUSE && !consistentDepthRequired;\n",
         "      boolean fuseClear = Web263RenderFlags.TBDR_FUSE && !ownDepth;\n", TWIN),
        ("      this.renderItemInHand(cameraState, playerState, depthTextureView);\n",
         "      if (smpStencil > 0) {\n         webHandPass.accept(smpStencil);\n      }\n"
         "      try {\n"
         "         this.renderItemInHand(cameraState, playerState, depthTextureView);\n"
         "      } finally {\n"
         "         if (smpStencil > 0) {\n            webHandPass.accept(0);\n         }\n      }\n", TWIN),
        ("               if (playerState.firstPersonHandsAndItems != null) {\n",
         "               if (playerState.firstPersonHandsAndItems != null && !net.minecraft.client.web.smp.SmpCarRiders.noHands()) { // SmpCarRiders\n", TWIN),
        ("      optionsState.cloudStatus = options.getCloudStatus();\n",
         "      optionsState.cloudStatus = webCloudFilter != null ? webCloudFilter.apply(options.getCloudStatus()) : options.getCloudStatus(); // SmpLock\n"),
    ]),
    # Backport of upstream adac51e (#10, after our pin): with any pack adding lang entries (our icons/guns packs always
    # do) the default storage, which already has deprecated.json applied, got it applied again: every renamed key found
    # no old key and was dropped, so items showed raw keys (e.g. coast_armor_trim_smithing_template in creative search,
    # owner screenshot 2026-12-14). Only rename when the old key exists. Drop when the pin moves past adac51e.
    # (ClientLanguage: our adac51e backport is upstream now, 7852f0e includes it)
    # QoL batch 4 (docs/QOL4-PLAN.md): the inventory button bar (SmpInvBar: sort, quick-stack, crafting grid, trash) is
    # drawn on every container screen and takes its clicks before the slots do. A click on it never reaches the slot
    # logic, and neither does its release (a release outside the panel with an item on the cursor would throw it).
    # QoL batch 4 #21 (SmpLadders): the local player climbs a ladder faster while not sneaking. Up: the climb impulse
    # 0.2 -> 0.26 (after gravity and drag 0.118 -> 0.176 blocks/tick); down: the slide cap 0.15 -> 0.225 blocks/tick.
    ("net/minecraft/world/entity/LivingEntity", [
        ("   private Vec3 handleOnClimbable(Vec3 delta) {\n      if (this.onClimbable()) {\n         this.resetFallDistance();\n"
         "         float max = 0.15F;\n         double xd = Mth.clamp(delta.x, -0.15F, 0.15F);\n"
         "         double zd = Mth.clamp(delta.z, -0.15F, 0.15F);\n         double yd = Math.max(delta.y, -0.15F);\n",
         "   public static java.util.function.Predicate<LivingEntity> webFastLadder; // SmpLadders (QoL batch 4)\n\n"
         "   private Vec3 handleOnClimbable(Vec3 delta) {\n      if (this.onClimbable()) {\n         this.resetFallDistance();\n"
         "         float max = 0.15F;\n         double xd = Mth.clamp(delta.x, -0.15F, 0.15F);\n"
         "         double zd = Mth.clamp(delta.z, -0.15F, 0.15F);\n"
         "         double yd = Math.max(delta.y, webFastLadder != null && webFastLadder.test(this) ? -0.225 : -0.15F);\n"),
        ("      if ((this.horizontalCollision || this.jumping) && (this.onClimbable() || this.wasInPowderSnow && PowderSnowBlock.canEntityWalkOnPowderSnow(this))) {\n"
         "         movement = new Vec3(movement.x, 0.2, movement.z);\n",
         "      if ((this.horizontalCollision || this.jumping) && (this.onClimbable() || this.wasInPowderSnow && PowderSnowBlock.canEntityWalkOnPowderSnow(this))) {\n"
         "         movement = new Vec3(movement.x, webFastLadder != null && webFastLadder.test(this) ? 0.26 : 0.2, movement.z);\n"),
    ]),
    ("net/minecraft/client/gui/screens/inventory/AbstractContainerScreen", [
        ("public abstract class AbstractContainerScreen<T extends AbstractContainerMenu> extends Screen implements MenuAccess<T> {\n",
         "public abstract class AbstractContainerScreen<T extends AbstractContainerMenu> extends Screen implements MenuAccess<T> {\n"
         "   /** SmpInvBar: buttons on container screens (smp overlay). */\n"
         "   public interface WebBar {\n"
         "      void render(AbstractContainerScreen<?> screen, GuiGraphicsExtractor graphics, int mouseX, int mouseY);\n\n"
         "      boolean click(AbstractContainerScreen<?> screen, MouseButtonEvent event);\n\n"
         "      boolean over(AbstractContainerScreen<?> screen, double x, double y);\n"
         "   }\n\n"
         "   public static WebBar webBar;\n\n"
         "   /** SmpMouseTweaks: scroll a stack across, shift-drag to quick-move (made of plain vanilla clicks). */\n"
         "   public interface WebMouse {\n"
         "      boolean scrolled(AbstractContainerScreen<?> screen, Slot slot, double scrollY);\n\n"
         "      void pressed(AbstractContainerScreen<?> screen, MouseButtonEvent event, Slot slot);\n\n"
         "      boolean dragged(AbstractContainerScreen<?> screen, MouseButtonEvent event, Slot slot);\n\n"
         "      void released();\n"
         "   }\n\n"
         "   public static WebMouse webMouse;\n"),
        ("      graphics.pose().popMatrix();\n   }\n\n   public void extractCarriedItem(",
         "      graphics.pose().popMatrix();\n"
         "      if (webBar != null) { // SmpInvBar\n         webBar.render(this, graphics, mouseX, mouseY);\n      }\n"
         "   }\n\n   public void extractCarriedItem("),
        ("   public boolean mouseClicked(final MouseButtonEvent event, final boolean doubleClick) {\n      if (super.mouseClicked(event, doubleClick)) {\n",
         "   public boolean mouseClicked(final MouseButtonEvent event, final boolean doubleClick) {\n"
         "      if (webBar != null && webBar.click(this, event)) { // SmpInvBar\n"
         "         this.skipNextRelease = true;\n         return true;\n      }\n\n"
         "      if (webMouse != null) { // SmpMouseTweaks: a shift-drag starts here (vanilla quick-moves this first slot)\n"
         "         webMouse.pressed(this, event, this.getHoveredSlot(event.x(), event.y()));\n      }\n\n"
         "      if (super.mouseClicked(event, doubleClick)) {\n"),
        ("   public boolean mouseReleased(final MouseButtonEvent event) {\n",
         "   public boolean mouseReleased(final MouseButtonEvent event) {\n"
         "      if (webMouse != null) { // SmpMouseTweaks\n         webMouse.released();\n      }\n\n"
         "      if (webBar != null && webBar.over(this, event.x(), event.y())) { // SmpInvBar\n"
         "         this.isQuickCrafting = false;\n         this.quickCraftSlots.clear();\n         this.skipNextRelease = false;\n"
         "         this.doubleclick = false;\n         return super.mouseReleased(event);\n      }\n\n"),
        # after the bundle's own scrolling, which wins over ours
        ("this.hoveredSlot.index, this.hoveredSlot.getItem())) {\n               return true;\n            }\n         }\n      }\n\n      return false;\n   }\n",
         "this.hoveredSlot.index, this.hoveredSlot.getItem())) {\n               return true;\n            }\n         }\n      }\n\n"
         "      if (webMouse != null && this.hoveredSlot != null && webMouse.scrolled(this, this.hoveredSlot, scrollY)) { // SmpMouseTweaks\n"
         "         return true;\n      }\n\n      return false;\n   }\n"),
        ("      Slot slot = this.getHoveredSlot(event.x(), event.y());\n      ItemStack carried = this.menu.getCarried();\n"
         "      if (slot != null && this.shouldAddSlotToQuickCraft(slot, carried)",
         "      Slot slot = this.getHoveredSlot(event.x(), event.y());\n"
         "      if (webMouse != null && webMouse.dragged(this, event, slot)) { // SmpMouseTweaks\n         return true;\n      }\n\n"
         "      ItemStack carried = this.menu.getCarried();\n"
         "      if (slot != null && this.shouldAddSlotToQuickCraft(slot, carried)"),
    ]),
    # Our own two packs (icons, guns and cars) are forced on, above the player's packs (SmpPacks, "forced packs"). Not in EDITS:
    # this file is generated again from its patch after them, plain edits to it are lost without a word.
    ("net/minecraft/server/packs/repository/FolderRepositorySource", [
        ("\t\t\t\tPackLocationInfo location = new PackLocationInfo(\"file/\" + name,",
         "\t\t\t\tif (net.minecraft.client.web.smp.SmpPacks.leftOut(name)) {\n\t\t\t\t\treturn;\n\t\t\t\t}\n"
         "\t\t\t\tPackLocationInfo location = new PackLocationInfo(\"file/\" + name,"),
        ("resources, this.packType, DISCOVERED_PACK_SELECTION_CONFIG);",
         "resources, this.packType,\n\t\t\t\t\tnet.minecraft.client.web.smp.SmpPacks.isForced(name) ? FORCED : DISCOVERED_PACK_SELECTION_CONFIG);"),
        ("\tprivate final Path folder;\n",
         "\tprivate static final PackSelectionConfig FORCED = new PackSelectionConfig(true, Pack.Position.TOP, true); // SmpPacks\n\n"
         "\tprivate final Path folder;\n"),
    ]),
    # Forced packs (SmpPacks): a pack from the folder that is required AND fixed is one of ours. Vanilla adds a missing
    # required pack back by itself; here they also stay on top (icons above guns), whatever order options.txt or a
    # screen asks for.
    ("net/minecraft/server/packs/repository/PackRepository", [
        ("      return ImmutableList.copyOf(selectedAndPresent);\n   }\n",
         "      return ImmutableList.copyOf(webForcedOnTop(selectedAndPresent));\n   }\n\n"
         "   public static boolean webForced(final Pack pack) { // SmpPacks\n"
         "      return pack.isRequired() && pack.isFixedPosition() && pack.getId().startsWith(\"file/\");\n   }\n\n"
         "   private static List<Pack> webForcedOnTop(final List<Pack> packs) {\n"
         "      List<Pack> out = Lists.newArrayList();\n      List<Pack> forced = Lists.newArrayList();\n\n"
         "      for (Pack pack : packs) {\n         (webForced(pack) ? forced : out).add(pack);\n      }\n\n"
         "      forced.sort(java.util.Comparator.comparing(Pack::getId)); // smp-guns, smp-icons\n"
         "      out.addAll(forced);\n      return out;\n   }\n"),
        ("         selectedCopy.add(pack);\n         this.selected = selectedCopy;\n",
         "         selectedCopy.add(pack);\n         this.selected = webForcedOnTop(selectedCopy);\n"),
    ]),
    # ... and not in the menu's two lists (nothing a player can do with them)
    ("net/minecraft/client/gui/screens/packs/PackSelectionScreen", [
        ("      if (id.startsWith(\"file/__mcweb_mod_\")) {\n         return true;\n      }\n",
         "      if (id.startsWith(\"file/__mcweb_mod_\")) {\n         return true;\n      }\n"
         "      if (id.startsWith(\"file/\") && packEntry.isRequired() && packEntry.isFixedPosition()) { // SmpPacks: forced\n"
         "         return true;\n      }\n"),
    ]),
    # The next three are generated files: as EDITS they were overwritten by the build without a word, until 2026-12-28.
    # Sounds: when every slot is taken, a new sound that matters more takes the least important one (SmpSounds).
    ("com/mojang/blaze3d/audio/Library", [
        ("		if (this.used(pool) >= limit(pool)) {\n			return null;\n		}\n		Channel channel = Channel.create();\n",
         "		net.minecraft.client.web.smp.SmpSounds.Rank rank = net.minecraft.client.web.smp.SmpSounds.take();\n"
         "		if (this.used(pool) >= limit(pool) && !(pool == Library.Pool.STATIC && this.webSteal(rank))) {\n			return null;\n		}\n"
         "		Channel channel = Channel.create();\n		channel.webRank = rank;\n"),
        ("	private int used(final Library.Pool pool) {\n		int count = 0;\n		for (Library.Pool value : this.liveChannels.values()) {\n			if (value == pool) {\n",
         "	private boolean webSteal(final net.minecraft.client.web.smp.SmpSounds.Rank rank) {\n"
         "		Channel worst = null;\n"
         "		for (Map.Entry<Channel, Library.Pool> e : this.liveChannels.entrySet()) {\n"
         "			if (e.getValue() == Library.Pool.STATIC && !e.getKey().stopped() && !e.getKey().webRank.loop()\n"
         "					&& (worst == null || e.getKey().webRank.now() < worst.webRank.now())) {\n"
         "				worst = e.getKey();\n			}\n		}\n"
         "		if (worst == null || worst.webRank.now() >= rank.now()) {\n			return false;\n		}\n"
         "		worst.webStolen = true;   // the sound engine lets go of it on its next tick\n		worst.stop();\n"
         "		net.minecraft.client.web.smp.SmpSounds.stolen++;\n		return true;\n	}\n\n"
         "	private int used(final Library.Pool pool) {\n		int count = 0;\n		for (Map.Entry<Channel, Library.Pool> e : this.liveChannels.entrySet()) {\n"
         "			if (e.getValue() == pool && !e.getKey().webStolen) {\n"),
    ]),
    ("com/mojang/blaze3d/audio/Channel", [
        ("\t\tthis.panner.connect(ctx.getDestination());\n",
         "\t\tthis.panner.connect(net.minecraft.client.web.smp.SmpOut.input(ctx)); // SmpOut: through the limiter\n"),
        ("\t\tthis.gain.connect(relative ? this.ctx.getDestination() : this.panner);\n",
         "\t\tthis.gain.connect(relative ? net.minecraft.client.web.smp.SmpOut.input(this.ctx) : this.panner); // SmpOut\n"),
        ("	public void play() {\n",
         "	net.minecraft.client.web.smp.SmpSounds.Rank webRank = net.minecraft.client.web.smp.SmpSounds.PLAIN;\n"
         "	boolean webStolen;   // its slot went to a more important sound (Library.webSteal)\n\n"
         "	public void play() {\n		if (this.webStolen) {\n			return;\n		}\n"),
    ]),
    # Settings pages: whatever still waits for a partner at the end of the list goes in (SmpOptions, WebOptionsList.smpFlush)
    ("net/minecraft/client/gui/screens/options/OptionsSubScreen", [
        ("      this.addOptions();\n",
         "      this.addOptions();\n      if (this.list instanceof WebOptionsList smpList) {\n         smpList.smpFlush(); // SmpOptions\n      }\n"),
    ]),
    # server dialogs (menus, cards, Server Links): no "this is a custom screen" button beside the title (owner 12-27: "just
    # there for no reason"). It was also vanilla's way out of a dialog that can't be closed: every one of ours closes with
    # Esc (test_configs), and the wait for an answer has its own Back after 5 s. It used to take the keyboard's first
    # focus too; now nothing has it, or a jump pressed while a dialog comes up would press the dialog's first button
    ("net/minecraft/client/gui/screens/dialog/DialogScreen", [
        ("      this.warningButton = this.createWarningButton();\n      this.warningButton.setTabOrderGroup(-10);\n", ""),
        ("      this.layout.addToHeader(this.createTitleWithWarningButton());\n",
         "      this.layout.addToHeader(new StringWidget(this.title, this.font)); // SMP: the title alone\n"),
        ("      this.addRenderableWidget(this.warningButton);\n", ""),
        ("      this.layout.arrangeElements();\n      this.makeSureWarningButtonIsInBounds();\n",
         "      this.layout.arrangeElements();\n"),
        ("   protected LayoutElement createTitleWithWarningButton() {\n",
         "   @Override\n   protected void setInitialFocus() { // SMP: Tab goes to the first button, nothing has the focus before\n   }\n\n"
         "   protected LayoutElement createTitleWithWarningButton() {\n"),
    ]),
]

# Mojang classes webcraft doesn't patch itself (so they're not in its manifest yet): added as "isolated" families, the
# way webcraft's build supports (decompiled on their own, so the other families' text and checksums don't move), with
# an empty upstream patch; PATCH_EDITS then edits them like any other family. Guns (docs/GUNS-PLAN.md).
NEW_FAMILIES = [
    "net/minecraft/network/protocol/common/custom/DiscardedPayload",   # smp:gun payload bytes, both ways
    "net/minecraft/client/gui/screens/LoadingOverlay",                 # the resource-reload screen in our brand
    "net/minecraft/client/renderer/entity/layers/ItemInHandLayer",     # guns in other players' hands
    "net/minecraft/client/renderer/entity/player/AvatarRenderer",      # ... held up like a rifle
    "net/minecraft/client/model/player/PlayerModel",                   # cars: the driver's hands on the wheel
    "net/minecraft/client/renderer/entity/ItemEntityRenderer",         # guns on the ground
    "net/minecraft/client/renderer/entity/state/ItemClusterRenderState",
    "net/minecraft/client/renderer/entity/ItemFrameRenderer",          # guns in item frames
    "net/minecraft/client/renderer/entity/state/ItemFrameRenderState",
    "net/minecraft/client/renderer/FirstPersonHandsAndItemsRenderer",  # first-person gun model + animations
    "net/minecraft/client/player/LocalPlayer",                         # firing / reloading holds a sprint off
    "net/minecraft/client/renderer/entity/EntityRenderer",             # thermal sights: heat sources marked ...
    "net/minecraft/client/renderer/SubmitNodeCollection",              # ... and drawn into their own phase
    "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen",  # QoL batch 4: the inventory button bar
    "net/minecraft/server/packs/repository/PackRepository",            # our own packs stay on, and on top
    "net/minecraft/client/gui/screens/dialog/DialogScreen",            # server dialogs without vanilla's warning button
]


def add_families(root: Path, build_args: list[str]) -> None:
    import argparse
    import os
    import tempfile
    import zipfile
    manifest_path = root / "patches" / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    todo = [f for f in NEW_FAMILIES if f not in manifest["classes"]]
    if not todo:
        return
    sys.path.insert(0, str(root))
    import build as wc  # webcraft's build.py: same decompiler, JDK and library context as its own sources step
    ap = argparse.ArgumentParser()
    for flag in ("--minecraft-dir", "--jar", "--jdk17", "--jdk25"):
        ap.add_argument(flag)
    args, _ = ap.parse_known_args(build_args)
    inputs = wc.Inputs(args)
    inputs.check_jar()
    vineflower = wc.download(manifest["decompiler"], os.path.join(wc.BUILD, "tools"))
    context = ["-e=" + inputs.jar] + ["-e=" + lib for lib in inputs.libraries()]
    for family in todo:
        with tempfile.TemporaryDirectory() as tmp:
            subset, out = os.path.join(tmp, "subset.jar"), os.path.join(tmp, "out")
            os.makedirs(out)
            with zipfile.ZipFile(inputs.jar) as source, zipfile.ZipFile(subset, "w", zipfile.ZIP_STORED) as target:
                for name in sorted(source.namelist()):
                    if name.endswith(".class") and name[:-6].split("$")[0] == family:
                        target.writestr(zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0)), source.read(name))
            with open(os.path.join(tmp, "log"), "w") as log:
                wc.run([wc.java(inputs.need("jdk25")), "-Xmx4g", "-jar", vineflower, *context, subset, out],
                       stdout=log, stderr=subprocess.STDOUT)
            raw = (Path(out) / (family + ".java")).read_text(encoding="utf-8")
        raw_path = root / "build" / "raw" / (family + ".java")
        raw_path.parent.mkdir(parents=True, exist_ok=True)
        raw_path.write_text(raw, encoding="utf-8")
        src = root / "port263" / "java" / (family + ".java")
        src.parent.mkdir(parents=True, exist_ok=True)
        src.write_text(raw, encoding="utf-8")
        edits = root / "patches" / "port263" / (family + ".json")
        edits.parent.mkdir(parents=True, exist_ok=True)
        edits.write_text("[]", encoding="utf-8")
        digest = hashlib.sha256(raw.encode("utf-8")).hexdigest()
        manifest["classes"][family] = {"raw": digest, "isolated": True, "outputs": [
            {"path": f"port263/java/{family}.java", "edits": f"port263/{family}.json", "sha256": digest}]}
        manifest["jar_sources"] += 1
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"apply_smp: {len(todo)} Mojang class(es) added as isolated families")


def fail(msg: str) -> None:
    sys.exit(f"apply_smp: {msg}\n(see client/UPSTREAM.md)")


def replace_once(text: str, anchor: str, new: str, where: str) -> str:
    n = text.count(anchor)
    if n != 1:
        fail(f"anchor found {n}x (need exactly 1) in {where}:\n---\n{anchor}---")
    return text.replace(anchor, new)


CAR_SOURCES = ("physics", "net", "check")


def copy_overlay(root: Path) -> None:
    src = HERE / "overlay"
    count = 0
    for f in src.rglob("*"):
        if f.is_file():
            dest = root / f.relative_to(src)
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(f, dest)
            count += 1
    print(f"apply_smp: overlay copied ({count} files)")
    # cars (docs/CARS-PLAN.md): the physics core, the netcode and the determinism checker are the very sources
    # smp-polish compiles; nothing is copied into the repo twice
    count = 0
    for part in CAR_SOURCES:
        src = HERE.parent / "cars" / part / "src" / "main" / "java"
        if not src.is_dir():
            fail(f"cars sources missing: {src}")
        for f in src.rglob("*.java"):
            dest = root / "target_teavm_263" / "src" / "main" / "java" / f.relative_to(src)
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(f, dest)
            count += 1
    print(f"apply_smp: cars sources copied ({count} files)")


EXPECTED = Path("build") / "smp-expected.json"      # path -> sha256 of every file we wrote or edited, as it must be compiled


def generated(root: Path) -> set[str]:
    """What webcraft's build writes itself, from its patches: it does so again after us."""
    manifest = json.loads((root / "patches" / "manifest.json").read_text(encoding="utf-8"))
    return {o["path"] for c in manifest["classes"].values() for o in c["outputs"]}


def check_plain_edits(edits, made: set[str]) -> None:
    lost = sorted({rel for rel, _, _ in edits} & made)
    if lost:
        fail("the build generates these files again, so plain EDITS to them would be lost. Use PATCH_EDITS:\n  " + "\n  ".join(lost))


def file_sha(p: Path) -> str:
    return hashlib.sha256(p.read_bytes()).hexdigest() if p.is_file() else "missing"


def remember(root: Path) -> None:
    """For `apply_smp.py --verify` after the build: overlay, plain edits, index.html, and what the patches must produce."""
    ours = {str(f.relative_to(HERE / "overlay")) for f in (HERE / "overlay").rglob("*") if f.is_file()}
    want = {rel: file_sha(root / rel) for rel in sorted(ours | {rel for rel, _, _ in EDITS} | {INDEX})}
    manifest = json.loads((root / "patches" / "manifest.json").read_text(encoding="utf-8"))
    for family in [f for f, _ in PATCH_EDITS]:
        want.update({o["path"]: o["sha256"] for o in manifest["classes"][family]["outputs"]})
    (root / EXPECTED).parent.mkdir(exist_ok=True)
    (root / EXPECTED).write_text(json.dumps(want, indent=1) + "\n", encoding="utf-8")


def verify(root: Path) -> None:
    """Are our edits in the sources that were compiled? Something after us may have written a file again."""
    want = json.loads((root / EXPECTED).read_text(encoding="utf-8"))
    bad = [f"{rel} ({'missing' if not (root / rel).is_file() else 'changed'})" for rel, sha in want.items() if file_sha(root / rel) != sha]
    if bad:
        fail(f"{len(bad)} file(s) aren't as we left them, so edits of ours may be missing from this client:\n  " + "\n  ".join(bad))
    print(f"apply_smp: all {len(want)} edited files were compiled as we left them")


def apply_text_edits(root: Path) -> None:
    for rel, anchor, new in EDITS:
        p = root / rel
        p.write_text(replace_once(p.read_text(encoding="utf-8"), anchor, new, rel), encoding="utf-8")
    print(f"apply_smp: {len(EDITS)} source edits applied")


_REGEX_AFTER = set("(,=:[!&|?{};+-*%<>~^")
_REGEX_KEYWORDS = ("return", "typeof", "case", "do", "else", "in", "of", "void", "delete", "throw", "new")


def strip_js_comments(src: str) -> str:
    """Our inlined scripts without their comments (view-source on /game/ shows the page; the comments are notes for us).
    A small tokenizer: strings, template literals and regex literals are copied as they are; a line comment becomes the
    newline it ends with (no automatic-semicolon surprises), a block comment a space or a newline."""
    out, i, n = [], 0, len(src)
    last = ""                                    # the last significant (non-space) text written

    def regex_allowed() -> bool:
        t = last.rstrip()
        if not t or t[-1] in _REGEX_AFTER:
            return True
        word = re.search(r"[A-Za-z_$][\w$]*$", t)
        return bool(word) and word.group(0) in _REGEX_KEYWORDS

    while i < n:
        c = src[i]
        if c in "\"'`":
            j = i + 1
            while j < n and src[j] != c:
                if src[j] == "\\":
                    j += 1
                elif c != "`" and src[j] == "\n":
                    fail(f"unterminated string in inlined JS near: {src[i:i + 40]!r}")
                j += 1
            out.append(src[i:j + 1])
            last = src[i:j + 1]
            i = j + 1
        elif src.startswith("//", i):
            j = src.find("\n", i)
            i = n if j < 0 else j               # keep the newline
        elif src.startswith("/*", i):
            j = src.find("*/", i + 2)
            if j < 0:
                fail("unterminated block comment in inlined JS")
            out.append("\n" if "\n" in src[i:j] else " ")
            i = j + 2
        elif c == "/" and regex_allowed():
            j, in_class = i + 1, False
            while j < n:
                if src[j] == "\\":
                    j += 2
                    continue
                if src[j] == "[":
                    in_class = True
                elif src[j] == "]":
                    in_class = False
                elif src[j] == "/" and not in_class:
                    break
                elif src[j] == "\n":
                    fail(f"unterminated regex in inlined JS near: {src[i:i + 40]!r}")
                j += 1
            j += 1
            while j < n and src[j].isalpha():    # flags
                j += 1
            out.append(src[i:j])
            last = src[i:j]
            i = j
        else:
            out.append(c)
            if not c.isspace():
                last = (last + c)[-32:]
            i += 1
    text = "".join(out)
    return re.sub(r"[ \t]+\n", "\n", re.sub(r"\n\s*\n+", "\n", text))


def apply_index_edits(root: Path) -> None:
    p = root / INDEX
    text = p.read_text(encoding="utf-8")
    guard = (HERE / "smp-guard.js").read_text(encoding="utf-8")
    voice = (HERE / "smp-voice.js").read_text(encoding="utf-8")   # proximity voice (after the guard, same block)
    touch = (HERE / "smp-touch.js").read_text(encoding="utf-8")   # touch controls (phase 3), same block
    perf = (HERE / "smp-perf.js").read_text(encoding="utf-8")     # browser settings check (owner 2026-12-09), same block
    signal = (HERE / "smp-signal.js").read_text(encoding="utf-8") # season finale on screen (owner 2026-12-10), same block
    crash = (HERE / "smp-crash.js").read_text(encoding="utf-8")   # "the game closed by itself" tip (owner 2026-12-14)
    tv = (HERE / "smp-tv-player.js").read_text(encoding="utf-8")  # the TVs' player frame (a script of its own, before all others)
    menu = (HERE / "smp-menu.js").read_text(encoding="utf-8")     # the pictures behind the menus (owner 2026-12-27)
    sound = (HERE / "smp-sound.js").read_text(encoding="utf-8")   # sound for whoever only uses a controller
    if "</script" in (tv + guard + voice + touch + perf + signal + crash + menu + sound).lower():
        fail("smp-tv-player.js / smp-guard.js / smp-voice.js / smp-touch.js / smp-perf.js / smp-signal.js / smp-crash.js / smp-menu.js / smp-sound.js must not contain a closing script tag")
    guard = "\n".join(strip_js_comments(js).strip() for js in (guard, voice, touch, perf, signal, crash, menu, sound))
    brand = (HERE / "smp-brand.css").read_text(encoding="utf-8")
    if "</style" in brand.lower():
        fail("smp-brand.css must not contain a closing style tag")
    for kind, *args in INDEX_EDITS:
        if kind == "once":
            anchor, new = args
            text = replace_once(text, anchor, new.replace("@@TVPLAYER@@", strip_js_comments(tv).strip()).replace("@@GUARD@@", guard.rstrip()).replace("@@BRAND@@", brand.rstrip()), INDEX)
        else:
            start, end, new = args
            if text.count(start) != 1:
                fail(f"start marker found {text.count(start)}x in {INDEX}:\n{start}")
            i = text.index(start)
            j = text.find(end, i)
            if j < 0:
                fail(f"end marker not found after start in {INDEX}:\n{end}")
            text = text[:i] + new + text[j + len(end):]
    p.write_text(text, encoding="utf-8")
    print(f"apply_smp: {len(INDEX_EDITS)} index.html edits applied")


def apply_patch_edits(root: Path) -> None:
    sys.path.insert(0, str(root / "scripts"))
    from source_edits import apply_edits, make_edits  # webcraft's own tooling

    def sha(text: str) -> str:
        return hashlib.sha256(text.encode("utf-8")).hexdigest()

    manifest_path = root / "patches" / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    for family, edits in PATCH_EDITS:
        entry = manifest["classes"][family]
        raw_path = root / "build" / "raw" / (family + ".java")
        if not raw_path.is_file():
            fail(f"{raw_path} missing; run 'python build.py sources' first")
        raw = raw_path.read_text(encoding="utf-8")
        if sha(raw) != entry["raw"]:
            fail(f"decompiled {family} doesn't match the manifest (stale build/raw?)")
        for output in entry["outputs"]:
            edits_path = root / "patches" / output["edits"]
            before = apply_edits(raw, json.loads(edits_path.read_text(encoding="utf-8")))
            if sha(before) != output["sha256"]:
                fail(f"upstream patch for {output['path']} doesn't produce its manifest sha (unexpected)")
            after = before
            for anchor, new, *only in edits:      # a third item: only the output under that folder
                if not only or output["path"].startswith(only[0]):
                    after = replace_once(after, anchor, new, output["path"])
            new_edits = make_edits(raw, after)
            if apply_edits(raw, new_edits) != after:
                fail(f"regenerated edits for {output['path']} don't reproduce the edited source")
            edits_path.write_text(json.dumps(new_edits, separators=(",", ":"), ensure_ascii=False), encoding="utf-8")
            output["sha256"] = sha(after)
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"apply_smp: {len(PATCH_EDITS)} Mojang-class patch(es) regenerated")


ICONS = HERE / "icons"           # the input-badge icon pack (client/icons), embedded in the client


def icons_zip() -> bytes:
    """client/icons as a resource pack zip, byte-for-byte reproducible (fixed order and timestamps)."""
    import io
    import zipfile
    files = sorted(p for p in ICONS.rglob("*") if p.is_file() and (p.name == "pack.mcmeta" or "assets" in p.parts))
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for p in files:
            info = zipfile.ZipInfo(p.relative_to(ICONS).as_posix(), date_time=(2026, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(info, p.read_bytes())
    return buf.getvalue()


def write_icons_class(root: Path) -> None:
    """SmpIconsPack.java: the zip as base64 (SmpPacks writes it to /resourcepacks before Minecraft scans packs)."""
    import base64
    data = icons_zip()
    out = root / "target_teavm_263/src/main/java/net/minecraft/client/web/smp/SmpIconsPack.java"
    b64 = base64.b64encode(data).decode()
    # one Java string constant holds 65,535 bytes at most: an array of 50,000-character pieces
    pieces = ",\n".join('\t\t""\n' + "\n".join(f'\t\t+ "{b64[i:i + 100]}"' for i in range(start, min(start + 50000, len(b64)), 100))
                        for start in range(0, len(b64), 50000))
    out.write_text("// GENERATED by client/apply_smp.py from client/icons (the input-badge font pack). Do not edit.\n\n"
                   "package net.minecraft.client.web.smp;\n\n"
                   "final class SmpIconsPack {\n\tprivate SmpIconsPack() {\n\t}\n\n"
                   f"\tstatic final String SHA1 = \"{hashlib.sha1(data).hexdigest()}\";\n"
                   f"\tprivate static final String[] DATA = {{\n{pieces}}};\n\n"
                   "\tstatic String data() {\n\t\treturn String.join(\"\", DATA);\n\t}\n}\n", encoding="utf-8")
    print(f"apply_smp: icon pack embedded ({len(data)} bytes)")


# what EDITS[0] adds: its presence means the tree already went through apply_smp (review COVL-12: the old "SmpLock"
# check looked in WebScreenshot.java, which never contains it, so a second run doubled the edit and failed later)
RERUN_MARKER = "SmpGallery.capture("


def main() -> None:
    if sys.argv[1] == "--verify":
        return verify(Path(sys.argv[2]).resolve())
    root = Path(sys.argv[1]).resolve()
    if RERUN_MARKER in (root / EDITS[0][0]).read_text(encoding="utf-8"):
        fail("tree already has SMP edits; client/build.sh resets to clean upstream first")
    check_plain_edits(EDITS, generated(root))
    copy_overlay(root)
    write_icons_class(root)
    apply_text_edits(root)
    apply_index_edits(root)
    sys.path.insert(0, str(root / "scripts"))
    add_families(root, sys.argv[2:])
    apply_patch_edits(root)
    remember(root)


if __name__ == "__main__":
    main()
