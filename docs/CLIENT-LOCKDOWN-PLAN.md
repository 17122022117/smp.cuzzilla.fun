# SMP-only locked-down webcraft client

(The deployment plan is done and lives in ~/smp/docs/PLAN.md. This plan only covers the client lockdown.)

## Context
The client builds and runs (tested in Chromium on 2026-12-03). The owner wants a client that can do one thing: play this SMP.
1. No mods except what we ship.
2. No title screen, singleplayer or server list. Opening the URL goes straight through auth into the SMP. Players may only change settings.
3. Shaders and resource packs come from a curated list only.
4. Nit-picky: test every angle.
5. Our changes must re-apply cleanly when upstream webcraft gets new commits. We have plenty of time before launch.

**Decisions (owner):**
- **Enforcement:** client lockdown only. No server anticheat; anti-xray stays.
- **Packs:** owner curates every shader and resource pack. No imports.
- **Mods:** the mod system is off entirely. Real Fabric performance mods can't work in webcraft: its translator only maps mixins onto about 54 event hooks, so engine mixins fail to attach. Webcraft's built-in optimisations take their place (sodiumChunks, entity/fog/tick culling, fastGui, hudCache, …, `WebMain.java:105-119`).

**Honest limit (owner accepted):** anything in the browser can be bypassed with devtools or a self-built client. The goal is that no route through the game UI, the URL, drag-and-drop, file pickers or casual console use gets past, and that anything injected into browser storage is wiped at the next boot.

## Design principles
- **Allowlist over blocklist** where possible: out-of-world screens, URL parameters, and pack lists all come from a manifest.
- **One switch:** a single `SmpLock` class owns all the policy. Hooks into existing code are as few as possible and each one is tiny.
- **Remove, not just hide:** code paths are disabled at install time and the mod translator, Modrinth and updater JS files aren't shipped, so they can't be called from the console.
- **Upstream-friendly:** our own code lives in new files. Edits to existing files are applied by anchor-based scripts that fail loudly when upstream changes the anchor. The repo never holds a pre-patched copy of webcraft.

## Layout in ~/smp/client/
```
build.sh                 pinned upstream → fix_teavm.py → apply_smp.py → build.py → post-stage → site/
fix_teavm.py             (existing) TeaVM fixes
apply_smp.py             copies overlay/ into the tree + all anchored edits (fails loudly on a missing anchor)
overlay/                 our new source files, copied verbatim
  target_teavm_263/src/main/java/net/minecraft/client/web/smp/SmpLock.java    policy + install()
  target_teavm_263/src/main/java/net/minecraft/client/web/smp/SmpScreen.java  replaces TitleScreen etc.
  target_teavm_263/src/main/java/net/minecraft/client/web/smp/SmpPacks.java   curated shader/resource-pack sync
  target_teavm_263/wasm-gc/smp-guard.js                                       page-level guards (first script in index.html)
packs/                   owner's curated packs: shaderpacks/*.zip, resourcepacks/*.zip, plus manifests (sha1, pinned in client/packs.json)
test/                    Playwright lockdown suite + local dev stack (see Verification)
UPSTREAM.md              how to bump the pin and fix conflicting anchors
```
Pin: `WEBCRAFT_COMMIT` in build.sh (currently 7852f0e; see client/UPSTREAM.md). build.sh does `git reset --hard <pin> && git clean -fd -e mc-official/ -e '*.log'`, keeping the build cache, so every build starts from clean upstream.

## Changes

### A. Screen gate (the core)
- **Gui.java change (Mojang-class patch):** add `public static UnaryOperator<Screen> webScreenFilter;` and, just before `this.screen = screen;` in `Gui.setScreen` (`port263/java/.../gui/Gui.java:313`, after the null→TitleScreen fallback), `if (webScreenFilter != null) screen = webScreenFilter.apply(screen);`.
  - This is a Mojang-class patch, so `apply_smp.py` regenerates `patches/port263/.../Gui.json` with `scripts/verify_patches_composition.compose_edits(e1, before, after)` from `build/raw` and updates the output sha256 in `patches/manifest.json`.
  - Then it runs `scripts/verify_patches_composition.py`.
  - The edit is anchored on the line `this.screen = screen;`, so it survives upstream changes to Gui.json.
- **`SmpLock.filter(screen)`:**
  - **Out of world (`level == null`), allowlist only:** SmpScreen, ConnectScreen, ReceivingLevelScreen, LevelLoadingScreen, ProgressScreen, GenericMessageScreen, OptionsScreen and every `OptionsSubScreen`, the resource-pack PackSelectionScreen, ShaderPackScreen, ShaderOptionsScreen, accessibility onboarding, ConfirmLinkScreen, and the SMP's own disconnect info.
  - **Anything else out of world becomes SmpScreen.** That covers TitleScreen, JoinMultiplayerScreen, DisconnectedScreen (its reason is carried into SmpScreen), worlds, Realms, LAN, Profile, Relays, Mods and Credits.
  - **In world, blocklist via `instanceof`:** the same escape screens (Title, JoinMultiplayer, Direct/EditServer, Select/Create/EditWorld, Realms*, ShareToLan/OpenToLan, LanJoin, Relays, Profile, Mods, Modrinth*, CreditsScreen) plus PackSelectionScreen whose packDir isn't `/resourcepacks` (data packs).
  - `instanceof` is used, not class names, because TeaVM minimal metadata strips names.
- **`SmpScreen`:**
  - Title "SMP" plus a status line: Connecting… / Disconnected: <reason> / Can't reach server.
  - Buttons: **Reconnect**, **Options**, plus a small "Powered by webcraft" attribution line (Apache-2.0 NOTICE).
  - No Quit, no Esc close.
  - Auto-connects on first show, then auto-retries every 10 s with a countdown after network failures (SMP restarting). No auto-retry after a server kick (ban, not in Discord).
  - The address is always `wss://<location.host>/connect`, from the page origin. The `?server=` parameter is ignored.
- **QuickPlay boot path is kept:** `window.__minecraftWebServer` is set by smp-guard.js from the origin.
- Pause menu: Disconnect lands on SmpScreen through the filter, so no change is needed.

### B. Mods off entirely (webcraft-owned files, anchored edits)
- `WebPacks.java:27`: don't set `TitleScreen.modsScreen`.
- `WebMods.install()` (`WebMods.java:255`): return immediately when `SmpLock.ENABLED`. This means no file input, no `window.EaglerMods` / `__eaglerModsInternal` / `__eaglerModBuilder` / batch globals, no scanStorage, and no activation.
- `WebPacks.accept`: drop the mod branch (`:83-86`).
- `index.html`: remove the `hasJavaMods` preload (`:910-912`) and the profile selection (`:216-231`, `:779-906`), so the engine is always vanilla `wasm-gc/classes263.wasm`. `__minecraftEnsureJvmMods` and `__minecraftEnsureModrinth` (`:676-703`) become no-ops.
- **Post-stage:** delete `minecraft-web-jvm-translator.js*`, `minecraft-web-jvm-bridge.js*`, `minecraft-web-modrinth.js*`, `minecraft-web-updater.js*` (all compressed variants) and `wasm-profiles.json`, then write a vanilla-only `wasm-profiles.json`.
- **Boot purge:** SmpLock deletes `/config/mods/**` and the localStorage keys `minecraft.modprofile.selected`, `minecraft.webmods.hasJavaMods`, `minecraft.modbuilder.url`, `minecraft_web:modrinth.installed`, `eagler.mod.*`.

### C. Curated shader and resource packs
- **Staging:** `packs/` is copied to `site/smp-packs/` with `manifest.json`: `{"shaderpacks":[{file,sha256,name}], "resourcepacks":[…]}`.
- **`SmpPacks.sync()`** runs early in boot, before `WebPacks.install()` and `ShaderPacks.install()`:
  - Sync-fetches the manifest (pattern: `WebPackResources.getSync`, `J/WebPackResources.java:387`).
  - Writes any missing or mismatched zips to `/config/shaderpacks` and `/resourcepacks` with `WebSaves.writeFile`.
  - **Deletes every zip not in the manifest** from both folders. That removes anything injected into IndexedDB. `/downloads` (server-pushed packs) is left alone.
  - Resets `selected.txt` and localStorage `minecraft.shaderpack.selected` if they name a non-manifest pack.
- **Shaders:**
  - `ShaderPacks.install()`: skip `installFileInput` (`ShaderPacks.java:83`).
  - `ShaderPacks.accept`: reject unless called by SmpPacks (a package-private token).
  - `list()` / `selected()` / `select()` are filtered by the manifest, so `window.__shaderPack` can only pick curated packs.
  - `ShaderPackScreen`: remove the Browse Modrinth tab and button (`:123-125`, `:142-146`), "Add Pack..." (`:184-186`) and "Remove" (`:190-192`), and change the empty hint (`:33-34`).
- **Resource packs:**
  - `WebPacks.install()`: skip `installFileInput` (`WebPacks.java:19`). This also removes the global drag-and-drop listener.
  - Remove the "Add Pack..." override (`:20-22`) and hide the footer folder button. The footer branch at `PackSelectionScreen.java:124-134` falls back to `Blaze3D.openPath`, so instead of patching that Mojang class, set `openPackFolderOverride` to a no-op and the title to an empty-safe label "Packs are provided by the server".
  - `installResourcePack`: return an error.
  - Our own two (`smp-icons.zip`, `smp-guns.zip`) are forced: always on, on top, not in the menu (docs/DECISIONS.md § Our own resource packs).
- **Built-in pack:** the build already produces `MakeUp-UltraFast-Web.zip` (`scripts/shaderpack/make_makeup_web.py`). It's the first test entry, and the owner replaces or extends the list. The owner checks each pack's licence before we redistribute it.

### D. Other routes in (anchored edits)
- **Profile and skins:** `WebProfile.install()` stops setting `TitleScreen.profileScreen` and skips `installSkinInput` (`WebProfile.java:121-125`). The username is forced by the gateway anyway.
- **Relays and LAN:** don't call `RelaysScreen.install()` (`WebProfile.java:123`). That removes the Relays button and the Open-to-LAN hook.
- **Worlds:** WebWorlds import/export hooks are unreachable through the gate. Also skip their install so `#minecraft-world-file` doesn't exist.
- **Integrated server:** skip `ensureWorkerStarted()`, `workerWorldHost` and `WebSavesIpc.reconcile` (`WebMain.java:134,168-169,554-556`). There's no singleplayer engine, and it saves RAM and CPU. If something depends on it, keep it and note why.
- **Debug and console hooks:** don't install the WebMemProbe globals (`__minecraftTune`, `__minecraftFlags`, …, `WebMemProbe.java:393-415`).

### E. Page-level guard: `smp-guard.js`, the first `<script>` in `index.html`
- **Kill the query string:** `history.replaceState(null, "", "/game/")` before anything reads `location.search`. This neutralises every URL parameter at once: `modprofile`, `wipe`, `updateurl`, `testupdate`, `world`, `/play/`, `/r/`, `deobf`, and all perf and debug flags. Built-in optimisations therefore can't be switched off.
  - The gateway redirect becomes plain `/game/`; the `noupdate` and `server` parameters are no longer needed.
- **Fixed server:** set `window.__minecraftWebServer = "wss://" + location.host + "/connect"`, frozen with `Object.defineProperty`, `writable:false`.
- **Files dropped on the page do nothing:** capture-phase `dragover`/`drop` listeners call `preventDefault` and `stopImmediatePropagation`. That also stops the browser opening the dropped file.
- **Remove upstream links from `index.html`:** delete the updater meta tags (`:12-14`) and the updater loader (`:1022-1026`). Remove the shell drop overlay (`shell.js:448-530`).
- **nginx extra layer:** a Content-Security-Policy on the game pages; the exact policy lives in `nginx/smp-csp.conf` (it needs `'unsafe-eval'` for TeaVM's runtime and allows `cdn.modrinth.com` for the curated packs).
  - This blocks Modrinth, GitHub and any external fetch or exfiltration even if some path survives.
  - The final policy is tuned against the console in testing.

### F. Gateway and docs
- `gateway/smpgate/app.py` `game_url`: redirect to plain `/game/` (update the e2e test).
- Update CLAUDE.md, STATUS.md, DECISIONS.md, and write `client/UPSTREAM.md` (bump the pin, run build.sh; on an anchor failure, read upstream's change and fix that anchor; re-run the tests).

## Verification ("every angle")
**Local dev stack** (`client/test/devstack.py`, test-only):
- One aiohttp process serves `site/` at `/game/` and proxies `/` and `/connect` to the real gateway.
- The gateway's `DISCORD_API` base can point at a tiny stub, through a new config option that defaults to discord.com.
- Velocity and Paper 26.3 run as local java processes (JDK 25 is installed), with NanoLimbo optional.

**Automated Playwright suite** (`client/test/test_lockdown.py`, headless Chromium with WebGL via SwiftShader). Each check is a test:
1. Boot with no server → SmpScreen "Can't reach server". Title, Singleplayer and Multiplayer never appear. The shell status hook (`screen=` log lines) never reports a forbidden screen class.
2. Boot with the stack up → straight into the SMP. Pause → Disconnect → SmpScreen. Kill Paper → limbo or SmpScreen auto-retry. Restart → Reconnect works.
3. URL attacks are all ignored and the address bar ends up `/game/`:
   - `?server=wss://evil`, `/play/evil`
   - `?modprofile=x`, `?wipe=1`, `?updateurl=https://x`, `?testupdate=1`, `?world=x`, `?nosodiumchunks`, `?deobf=1`
4. Console surface: these are `undefined`:
   - `EaglerMods`, `__eaglerModsInternal`, `__eaglerModBuilder`, `EaglerJvmTranslator`, `EaglerJvmBridge`, `MinecraftWebModrinth`, `WebcraftUpdater`, `__minecraftTune`, `__minecraftFlags`
   - `__minecraftEnsureJvmMods()` and `__minecraftEnsureModrinth()` load nothing.
   - `__shaderPack('not-curated.zip')` is refused.
5. Removed files return 404: `minecraft-web-jvm-translator.js`, `-bridge.js`, `-modrinth.js`, `-updater.js`.
6. Drag-and-drop of a `.jar`, a shader `.zip` and a resource `.zip`: nothing gets written to IndexedDB `minecraft_web263` and no page navigation happens.
7. IndexedDB injection: write a fake mod into `/config/mods`, a shader zip and a resource zip, plus `selected.txt` pointing at the fake, then reload → all purged, and the shader selection is reset to curated or off.
8. CSP: `fetch('https://api.modrinth.com')` from the console is blocked.
9. Pack lists contain exactly the manifest entries. Selecting a curated shader renders; selecting a curated resource pack applies.

**Manual checklist** (owner, real browser, in game): Esc/Pause menu, every Options sub-screen, the Controls rebind, Video → Shader Packs (curated list, no Add/Browse/Remove), Resource Packs (no Add, curated only), the `P` social screen, F3, death → respawn, a kick message, chat links (ConfirmLinkScreen opens in a new tab only).

**Regression:** `pytest gateway/tests` and `verify_patches_composition.py` pass, and a clean rebuild from pin through `build.sh` reproduces the site.

## Order of work
1. Restructure `build.sh` (pin reset, apply step, post-stage), add the `apply_smp.py` skeleton, and get a clean rebuild with no edits.
2. A (screen gate + SmpScreen), build, quick manual check.
3. B + D (mods, profile, relays, worker, debug hooks).
4. E (smp-guard.js, query kill, drop guard, updater removal) + post-stage deletions.
5. C (curated packs).
6. Dev stack + Playwright suite. Fix whatever it finds. Then CSP tuning.
7. Docs, UPSTREAM.md, gateway redirect, commit after each step.
