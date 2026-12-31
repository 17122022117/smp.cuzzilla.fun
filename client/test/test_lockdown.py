"""Lockdown suite, part A: everything testable without a game server.

Run:  cd ~/smp/client/test && .venv/bin/python -m pytest -v
(site must be built with PACKS_DIR=client/test/packs for the pack tests)
"""
import base64
import io
import zipfile

import pytest

FORBIDDEN = {
    "TitleScreen", "JoinMultiplayerScreen", "DirectJoinServerScreen", "SelectWorldScreen", "CreateWorldScreen",
    "EditWorldScreen", "RealmsMainScreen", "ProfileScreen", "RelaysScreen", "ModsScreen", "ModrinthProjectScreen",
    "LanJoinScreen", "OpenToLanScreen", "CreditsScreen", "SafetyScreen", "DisconnectedScreen",
}
GONE_GLOBALS = [
    "EaglerMods", "__eaglerModsInternal", "__eaglerModBuilder", "__mcWebModsBeginBatch", "__mcWebModsEndBatch",
    "EaglerJvmTranslator", "MinecraftWebJvmTranslator", "EaglerJvmBridge", "MinecraftWebJvmBridge",
    "MinecraftWebModrinth", "WebcraftUpdater", "MinecraftWebMods",
    "__minecraftTune", "__minecraftFlags", "__minecraftSections", "__minecraftMem", "__minecraftChurn",
]
REMOVED_FILES = [
    "minecraft-web-jvm-translator.js", "minecraft-web-jvm-bridge.js", "minecraft-web-modrinth.js",
    "minecraft-web-updater.js", "minecraft-web-jvm-translator.js.gz", "minecraft-web-updater.js.br",
    "mc-classes.zip", "mc-classes.zip.gz",
]
# Everything the built site may hold at its top level (compressed variants aside). A file upstream starts shipping
# shows up here first: read what it is before adding it (the engine switch to 7852f0e brought mc-classes.zip.gz, the
# mod translator's pack of Minecraft's own classes, and nothing removed it).
KNOWN_SITE_FILES = {
    "assets", "assets.bin", "assets_index.json", "brand", "favicon.png", "icon-512.png", "icon-maskable-512.png",
    "index.html", "lang_index.json", "lazy_assets.json", "manifest.webmanifest", "minecraft_blobstore.js",
    "minecraft-web-auth-vault.js", "minecraft-web.css", "minecraft-web-mesh.js", "minecraft-web-mesh-worker.js",
    "minecraft-web-net.js", "minecraft-web-shell.js", "minecraft-web-simd-kernels.js", "minecraft-web-wgsl.js", "objects",
    "objects.bin", "objects_sha.json", "pipelines.json", "shard_meta.json", "smp-packs", "sounds_index.json", "sounds.json",
    "smp-cars",    # the private car pack, loose files behind the login (post_stage.stage_cars; absent on builds without it)
    "smp-limiter.js",  # the limiter at the end of all game sound, our own client/smp-limiter.js (post_stage.py)
    "smp-race",    # the race menu's track pictures, our own race/tracks/*.card.png (post_stage.py)
    "smp-links",   # the Server Links page's pictures, our own client/links/*.png (post_stage.py)
    "structures.bin", "structures_index.json", "version.json", "wasm-gc", "wasm-profiles.json", "webcraft-version.json",
}
KNOWN_WASM_FILES = {"classes263.wasm", "classes263.wasm-runtime.js"}
# Every global the engine's page scripts leave on window (ours start with __smp). Upstream adds console surface with
# nearly every release (7852f0e: __minecraftDirectTcp, __minecraftP2pLan, __webcraftExperiments, the auth vault): a new
# name fails here until someone has read what it does (and added it to GONE_GLOBALS if it must not be there).
# (__minecraftWebGpuAdapterInfo and -Limits: the graphics card as navigator.gpu tells every page; only there on a PC whose
# browser has WebGPU, so a run without a graphics card never saw them)
KNOWN_GLOBALS = set("""
    MinecraftWeb TeaVM __eaglerBootedModProfile __eaglerModProfiles __eaglerModServerRuntime
    __eaglerModServerWasm __mcSimdEx __mcWebSimd __minecraftAddCacheHint __minecraftAddCacheHints
    __minecraftAssetsBinRaw __minecraftAssetsIndex __minecraftAudio __minecraftDb __minecraftDirectTcp
    __minecraftEarlyIndexesPromise __minecraftEarlyMetaPromise __minecraftEarlyWasmPromise
    __minecraftEarlyWebGpu __minecraftEarlyWebGpuWanted __minecraftEngineParts __minecraftEngineWanted
    __minecraftEnsureJvmMods __minecraftEnsureModrinth __minecraftEnsureProfiles __minecraftEnsureStructures
    __minecraftEnsureWgsl __minecraftEnterFiber __minecraftFetchThenCache __minecraftFiberPending
    __minecraftFiberPendingRet __minecraftFlushCacheWrites __minecraftHasCacheHints
    __minecraftHasPendingCacheWrites __minecraftHasSounds __minecraftIdbBackendMulti __minecraftInflateMicros
    __minecraftInflateMs __minecraftInstallOfflineCache __minecraftInstallWebStore __minecraftLangIndexText
    __minecraftObjectUrl __minecraftP2pLan __minecraftPanoramaBitmaps __minecraftParsedAssetsIndex
    __minecraftPendingAssetsCache __minecraftProbeGlRenderer __minecraftPruneStore __minecraftReleaseStructures
    __minecraftRemoveCacheHint __minecraftSetCacheWritesDeferred __minecraftShaderWarm
    __minecraftSoundsIndexText __minecraftStartEarlyWebGpu __minecraftStartShaderWarm __minecraftStructuresReady
    __minecraftTx __minecraftWebGpuAdapterInfo __minecraftWebGpuLimits __minecraftWebGpuState __minecraftWebPixelRatio __minecraftWebSceneScale __minecraftWebServer
    __minecraftWebSharedModule __minecraftWebStore __minecraftWebWeakGpu __minecraftWebWeakGpuReady
    __minecraftWorkerAssetsIndex __minecraftWorkerAssetsRaw __sdlDprWatch __shaderPack __shaderPackDebug
    __shaderPackDump __shaderPackStatus __teavmMemory __twitMesh __twitSimd __webcraftAuthGuard
    __webcraftAuthVault __webcraftExperiments __webcraftVanillaFiles
""".split())
CURATED_SHADER = "SMP-Test-Shader.zip"
CURATED_RESOURCES = "SMP-Test-Resources.zip"


def zip_bytes(files: dict) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        for k, v in files.items():
            z.writestr(k, v)
    return buf.getvalue()


IDB_KEYS_JS = """() => new Promise((res, rej) => {
  const rq = indexedDB.open('minecraft_web263');
  rq.onerror = () => rej(rq.error);
  rq.onsuccess = () => { const db = rq.result;
    const os = db.transaction('files', 'readonly').objectStore('files');
    const g = os.getAllKeys(); g.onsuccess = () => { db.close();
      // piece keys are "\\u0001<path>\\u0001<n>": report the path
      res([...new Set(g.result.map(k => { k = String(k); return k[0] === '\\u0001' ? k.split('\\u0001')[1] : k; }))]); };
    g.onerror = () => rej(g.error); };
})"""

IDB_PUT_JS = """(entries) => new Promise((res, rej) => {
  const rq = indexedDB.open('minecraft_web263');
  rq.onerror = () => rej(rq.error);
  rq.onsuccess = () => { const db = rq.result; const tx = db.transaction('files', 'readwrite');
    const os = tx.objectStore('files');
    for (const [k, b64] of entries) { const bin = atob(b64); const a = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) a[i] = bin.charCodeAt(i); os.put(a.buffer, k); }
    tx.oncomplete = () => { db.close(); res(true); }; tx.onerror = () => rej(tx.error); };
})"""

IDB_FLIP_JS = """(name) => new Promise((res, rej) => {
  const rq = indexedDB.open('minecraft_web263');
  rq.onerror = () => rej(rq.error);
  rq.onsuccess = () => { const db = rq.result; const tx = db.transaction('files', 'readwrite');
    const os = tx.objectStore('files'); let done = false;
    const c = os.openCursor(); c.onsuccess = () => { const cur = c.result; if (!cur || done) return;
      if (String(cur.key).includes('/shaderpacks/' + name)) {
        const v = cur.value; const a = new Uint8Array(v instanceof ArrayBuffer ? v.slice(0) : v.buffer.slice(0));
        a[a.length >> 1] ^= 0x5a; cur.update(a.buffer); done = true; }
      cur.continue(); };
    tx.oncomplete = () => { db.close(); res(done); }; tx.onerror = () => rej(tx.error); };
})"""


def assert_no_forbidden(game):
    bad = [s for s in game.screens if s in FORBIDDEN]
    assert not bad, f"forbidden screens reached: {bad} (all: {game.screens})"


# ---------------------------------------------------------------- boot / screen gate

def test_boot_lands_on_smp_screen_never_title(game):
    game.open()
    game.wait_screen(lambda s: s == "SmpScreen")
    # stay a while: auto-retry cycles through Connect/Disconnected; none may surface as a forbidden screen
    game.page.wait_for_timeout(20000)
    assert_no_forbidden(game)
    assert any("[smp]" in c or "SmpScreen" in c for c in game.console + game.screens)


# ---------------------------------------------------------------- URL attacks

def test_url_parameters_are_stripped_and_server_is_fixed(game):
    evil = ("/game/?modprofile=evil&wipe=1&updateurl=https://evil.example/f.json"
            "&server=wss://evil.example/connect&testupdate=1&world=x&nosodiumchunks&deobf=1#frag")
    game.open(evil)
    game.wait_booted()
    assert game.page.url == game.base + "/game/", game.page.url
    expected = game.base.replace("http://", "ws://") + "/connect"
    assert game.js("window.__minecraftWebServer") == expected
    game.js("() => { try { window.__minecraftWebServer = 'wss://evil.example/connect'; } catch (e) {} }")
    assert game.js("window.__minecraftWebServer") == expected
    foreign = [u for u in game.requests if not u.startswith((game.base, "data:", "blob:"))]
    assert not foreign, f"requests left the origin: {foreign[:10]}"
    assert not any("evil" in c for c in game.console if "quick play" in c), "quick play used the URL server"
    assert_no_forbidden(game)


def test_share_link_paths_do_not_exist(game, server):
    for path in ("/game/play/evil.example", "/game/r/someworld"):
        r = game.page.request.get(server + path)
        assert r.status == 404, (path, r.status)


# ---------------------------------------------------------------- console surface / shipped files

def test_console_surface_is_gone(game):
    game.open()
    game.wait_booted()
    present = game.js("(names) => names.filter(n => typeof window[n] !== 'undefined')", GONE_GLOBALS)
    assert not present, f"globals still exposed: {present}"
    assert game.js("window.__minecraftEnsureJvmMods()") is False
    assert game.js("window.__minecraftEnsureModrinth()") is False
    game.page.wait_for_timeout(1500)
    loaded = [u for u in game.requests if any(f in u for f in REMOVED_FILES)]
    assert not loaded, f"removed scripts were requested: {loaded}"


def test_window_globals_are_known(browser, server):
    ctx = browser.new_context(viewport={"width": 1280, "height": 720})
    try:
        blank = ctx.new_page()
        blank.goto(f"{server}/game/favicon.png")
        plain = set(blank.evaluate("() => Object.getOwnPropertyNames(window)"))
        from conftest import Game
        g = Game(ctx.new_page(), server).open()
        g.wait_booted()
        g.page.wait_for_timeout(8000)
        own = {n for n in g.js("() => Object.getOwnPropertyNames(window)") if n not in plain and not n.isdigit()}
        new = sorted(n for n in own if n not in KNOWN_GLOBALS and not n.startswith("__smp"))
        assert new == [], f"globals nobody has looked at: {new}"
        assert not own & set(GONE_GLOBALS), sorted(own & set(GONE_GLOBALS))
    finally:
        ctx.close()


def test_removed_files_are_not_served(game, server):
    for f in REMOVED_FILES:
        r = game.page.request.get(f"{server}/game/{f}")
        assert r.status == 404, (f, r.status)
    profiles = game.page.request.get(f"{server}/game/wasm-profiles.json").json()
    assert [p["id"] for p in profiles["profiles"]] == ["vanilla"]


def test_the_built_site_ships_only_files_we_know():
    """No browser: the site folder itself. Anything new from upstream (a script that phones home, a download) fails
    here until someone has looked at it."""
    import re
    from conftest import SITE
    strip = lambda n: re.sub(r"\.(br|gz|zst)$", "", n)
    top = {strip(f.name) for f in SITE.iterdir()}
    assert sorted(top - KNOWN_SITE_FILES) == [], "new files in the built site: look at them, then remove or list them"
    wasm = {strip(f.name) for f in (SITE / "wasm-gc").iterdir()}
    assert sorted(wasm - KNOWN_WASM_FILES) == []
    for f in REMOVED_FILES:
        assert not (SITE / f).exists(), f


# ---------------------------------------------------------------- drag & drop / file pickers

def test_drop_and_file_pickers_do_nothing(game):
    game.open()
    game.wait_booted()
    before = set(game.js(IDB_KEYS_JS))
    jar = base64.b64encode(zip_bytes({"fabric.mod.json": '{"id":"evil","schemaVersion":1}'})).decode()
    shader = base64.b64encode(zip_bytes({"shaders/shaders.properties": ""})).decode()
    rp = base64.b64encode(zip_bytes({"pack.mcmeta": '{"pack":{"pack_format":80,"description":"x"}}'})).decode()
    url_before = game.page.url
    game.js("""(files) => {
      for (const [name, b64] of files) {
        const bin = atob(b64); const a = new Uint8Array(bin.length);
        for (let i = 0; i < bin.length; i++) a[i] = bin.charCodeAt(i);
        const dt = new DataTransfer(); dt.items.add(new File([a], name));
        for (const target of [document, document.body, document.querySelector('canvas')].filter(Boolean)) {
          for (const type of ['dragenter', 'dragover', 'drop']) {
            target.dispatchEvent(new DragEvent(type, {bubbles: true, cancelable: true, dataTransfer: dt}));
          }
        }
      }
    }""", [["evil-mod.jar", jar], ["Evil-Shader.zip", shader], ["Evil-Resources.zip", rp]])
    game.page.wait_for_timeout(8000)  # past a WebSaves flush
    assert game.page.url == url_before
    after = set(game.js(IDB_KEYS_JS))
    new = sorted(k for k in after - before if "evil" in k.lower())
    assert not new, f"dropped files were stored: {new}"
    assert game.js("document.querySelectorAll('input[type=file]').length") == 0
    assert not any("Drop Mod" in c for c in game.console)


# ---------------------------------------------------------------- storage injection is purged at boot

def test_injected_storage_is_purged_on_next_boot(shared_context):
    ctx, base = shared_context
    from conftest import Game
    g1 = Game(ctx.new_page(), base).open()
    g1.wait_booted()
    g1.page.wait_for_timeout(5000)
    evil_shader = base64.b64encode(zip_bytes({"shaders/shaders.properties": ""})).decode()
    evil_rp = base64.b64encode(zip_bytes({"pack.mcmeta": '{"pack":{"pack_format":80,"description":"x"}}'})).decode()
    evil_jar = base64.b64encode(zip_bytes({"fabric.mod.json": "{}"})).decode()
    g1.js(IDB_PUT_JS, [
        ["/config/mods/evil-mod.jar", evil_jar],
        ["/config/mods/state.txt", base64.b64encode(b"").decode()],
        ["/config/shaderpacks/Evil-Shader.zip", evil_shader],
        ["/config/shaderpacks/selected.txt", base64.b64encode(b"Evil-Shader.zip").decode()],
        ["/resourcepacks/Evil-Resources.zip", evil_rp],
    ])
    g1.js("""() => { localStorage.setItem('minecraft.modprofile.selected', 'evil');
                     localStorage.setItem('minecraft.webmods.hasJavaMods', '1');
                     localStorage.setItem('minecraft.modbuilder.url', 'https://evil.example');
                     localStorage.setItem('minecraft.shaderpack.selected', 'Evil-Shader.zip'); }""")
    g1.page.close()

    g2 = Game(ctx.new_page(), base).open()
    g2.wait_booted()
    g2.page.wait_for_timeout(10000)  # let WebSaves mirror the deletions to IndexedDB
    keys = g2.js(IDB_KEYS_JS)
    leftovers = sorted(k for k in keys if "evil" in k.lower() or k.startswith("/config/mods"))
    assert not leftovers, f"injected entries survived: {leftovers}"
    ls = g2.js("() => Object.fromEntries(Object.keys(localStorage).map(k => [k, localStorage.getItem(k)]))")
    for k in ("minecraft.modprofile.selected", "minecraft.webmods.hasJavaMods", "minecraft.modbuilder.url"):
        assert k not in ls, f"{k} survived: {ls.get(k)}"
    assert ls.get("minecraft.shaderpack.selected", "") in ("", CURATED_SHADER)
    assert any("removed non-curated pack" in c for c in g2.console)
    assert not any("wasm-gc-evil" in u for u in g2.requests), "mod profile engine was requested"
    # curated packs were installed
    assert any(k.endswith("/config/shaderpacks/" + CURATED_SHADER) for k in keys), keys
    assert any(k.endswith("/resourcepacks/" + CURATED_RESOURCES) for k in keys), keys


# ---------------------------------------------------------------- shader selection only from the curated list

def test_shader_selection_only_curated(game):
    game.open()
    game.wait_booted()
    game.page.wait_for_timeout(3000)
    sel = "() => localStorage.getItem('minecraft.shaderpack.selected') || ''"
    game.js("() => window.__shaderPack && window.__shaderPack('Evil-Shader.zip')")
    game.page.wait_for_timeout(500)
    assert game.js(sel) != "Evil-Shader.zip"
    game.js(f"() => window.__shaderPack && window.__shaderPack('{CURATED_SHADER}')")
    game.page.wait_for_timeout(500)
    assert game.js(sel) == CURATED_SHADER, "positive control: a curated pack must be selectable"


# ---------------------------------------------------------------- Content-Security-Policy (nginx/smp-csp.conf)

def test_csp_blocks_external_connections(game):
    game.open()
    game.wait_booted()
    csp = game.page.request.get(game.base + "/game/").headers.get("content-security-policy", "")
    assert "connect-src" in csp, "devserver did not apply nginx/smp-csp.conf"
    for url in ("https://api.modrinth.com/v2/tag/category", "https://raw.githubusercontent.com/chiikabu/webcraft/main/webcraft-version.json"):
        result = game.js("(u) => fetch(u).then(() => 'reached', () => 'blocked')", url)
        assert result == "blocked", url
    assert game.js("() => { try { new WebSocket('wss://evil.example/x'); return 'opened'; } catch (e) { return 'blocked'; } }") in ("blocked", "opened")
    game.page.wait_for_timeout(1000)
    assert any("Content Security Policy" in c and "evil.example" in c for c in game.console), "external WebSocket not refused"


def test_csp_does_not_break_the_game(game):
    game.open()
    game.wait_screen(lambda s: s == "SmpScreen")
    game.page.wait_for_timeout(5000)
    violations = [c for c in game.console if "Content Security Policy" in c]
    assert not violations, f"CSP blocked something the game needs: {violations[:5]}"


# ---------------------------------------------------------------- file pickers: only our two survive (skins, schematics)

def test_only_our_pickers_survive(game):
    game.open()
    game.wait_booted()
    result = game.js("""() => new Promise(res => {
      const a = document.createElement('input'); a.type = 'file'; a.id = 'rogue'; document.body.appendChild(a);
      const b = document.createElement('input'); b.type = 'file'; b.id = 'skin'; b.accept = '.png,image/png';
      b.setAttribute('data-smp-skin', '1'); document.body.appendChild(b);
      const c = document.createElement('input'); c.type = 'file'; c.id = 'fake'; c.accept = '.jar';
      c.setAttribute('data-smp-skin', '1'); document.body.appendChild(c);
      const add = (id, accept, mark, parent) => { const e = document.createElement('input'); e.type = 'file'; e.id = id;
        e.accept = accept; if (mark) { e.setAttribute(mark, '1'); } (parent || document.body).appendChild(e); };
      const div = document.createElement('div'); document.body.appendChild(div);
      add('schem', '.litematic', 'data-smp-schem'); add('schemtouch', '.litematic,application/octet-stream', 'data-smp-schem');
      add('schemany', '', 'data-smp-schem'); add('schemjar', '.litematic,.jar', 'data-smp-schem');
      add('schembare', '.litematic', null); add('schemdeep', '.litematic', 'data-smp-schem', div);
      setTimeout(() => res(['rogue', 'skin', 'fake', 'schem', 'schemtouch', 'schemany', 'schemjar', 'schembare', 'schemdeep'].filter(id => document.getElementById(id))), 300);
    })""")
    assert result == ["skin", "schem", "schemtouch"], result


# ---------------------------------------------------------------- curated packs from Modrinth (network), sha1-pinned

def test_modrinth_pack_is_downloaded_and_tampered_pack_rejected(browser, tmp_path):
    import json
    import socket
    import subprocess
    import sys
    import time
    from conftest import HERE, SITE, Game, free_port
    pins = json.loads((HERE.parent / "packs.json").read_text())
    mini = next(e for e in pins["shaderpacks"] if e["project"] == "miniature-shader")
    tampered = dict(mini, file="Tampered-Shader.zip", sha1="0" * 40)
    (tmp_path / "manifest.json").write_text(json.dumps({"shaderpacks": [mini, tampered], "resourcepacks": []}))
    port = free_port()
    env = dict(__import__("os").environ, SMP_MANIFEST=str(tmp_path / "manifest.json"))
    proc = subprocess.Popen([sys.executable, str(HERE / "devserver.py"), str(SITE), str(port)], env=env)
    try:
        for _ in range(100):
            try:
                socket.create_connection(("127.0.0.1", port), 0.2).close()
                break
            except OSError:
                time.sleep(0.1)
        ctx = browser.new_context()
        g = Game(ctx.new_page(), f"http://127.0.0.1:{port}").open()
        g.wait_booted()
        g.page.wait_for_timeout(8000)
        keys = g.js(IDB_KEYS_JS)
        assert "/config/shaderpacks/" + mini["file"] in keys, keys
        assert not any("Tampered" in k for k in keys), keys
        assert any("checksum mismatch" in c and "Tampered" in c for c in g.console)
        assert any(u.startswith("https://cdn.modrinth.com/") for u in g.requests)
        # a reload uses the installed pack at once and re-checks its bytes in the background (review COVL-13)
        g.console.clear()
        g.open()
        g.wait_booted()
        deadline = time.time() + 40
        while not any("checked shaderpacks/" + mini["file"] in c for c in g.console):
            assert time.time() < deadline, g.console[-20:]
            g.page.wait_for_timeout(500)
        assert not any("didn't match" in c for c in g.console), g.console
        # the background check reads the stored pack in pieces, a few ms a frame (phone memory, 2026-12-21): bytes
        # changed in storage are still caught, the pack removed and downloaded again
        flipped = g.js(IDB_FLIP_JS, mini["file"])
        assert flipped, "no stored entry for the pack"
        g.console.clear()
        g.open()
        g.wait_booted()
        deadline = time.time() + 40
        while not any("didn't match" in c and mini["file"] in c for c in g.console):
            assert time.time() < deadline, g.console[-20:]
            g.page.wait_for_timeout(500)
        g.page.wait_for_timeout(8000)
        assert "/config/shaderpacks/" + mini["file"] in g.js(IDB_KEYS_JS)
        ctx.close()
    finally:
        proc.terminate()
