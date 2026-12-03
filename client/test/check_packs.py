"""Load every curated shader pack (client/packs.json, from Modrinth) in-game and print webcraft's shader status.
Re-run after a webcraft update or a pack change:  cd client/test && .venv/bin/python check_packs.py"""
import json, os, sys, time
from pathlib import Path
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
pins = json.loads((HERE.parent / "packs.json").read_text())
(HERE / "stack").mkdir(exist_ok=True)
(HERE / "stack" / "real-manifest.json").write_text(json.dumps(
    {k: [{"file": e["file"], "url": e["url"], "sha1": e["sha1"], "size": e["size"]} for e in v] for k, v in pins.items()}))
os.environ["SMP_MANIFEST"] = str(HERE / "stack" / "real-manifest.json")
from playwright.sync_api import sync_playwright
import stack as S
from conftest import Game, SITE
st = S.Stack(SITE)
st.start()
try:
    with sync_playwright() as p:
        b = p.chromium.launch(args=["--enable-unsafe-swiftshader", "--use-angle=swiftshader", "--ignore-gpu-blocklist"])
        ctx = b.new_context(viewport={"width": 960, "height": 540}); ctx.add_cookies([st.cookie()])
        g = Game(ctx.new_page(), st.base).open()
        g.wait_until(lambda: g.in_world, "in world", 240000)
        g.page.wait_for_timeout(20000)  # packs download at boot; let world settle
        stored = g.js("() => window.__shaderPackStatus().split('\\n').pop()")
        print("STORED:", stored)
        rp = g.js("""() => new Promise(r => { const q = indexedDB.open('minecraft_web263'); q.onsuccess = () => {
          const k = q.result.transaction('files').objectStore('files').getAllKeys(); k.onsuccess = () =>
          r([...new Set(k.result.map(x => String(x).split('\\u0001').filter(Boolean)[0]))].filter(x => x.startsWith('/resourcepacks/'))); }; })""")
        print("RESOURCEPACKS:", rp)
        for e in pins["shaderpacks"]:
            mark = len(g.console)
            g.js("(n) => window.__shaderPack(n)", e["file"])
            g.page.wait_for_timeout(45000)
            status = g.js("() => window.__shaderPackStatus()")
            errs = [c for c in g.console[mark:] if "[shaderpack]" in c and any(w in c.lower() for w in ("error", "fail", "could not", "unsupported"))]
            print(f"\n=== {e['project']} ===\n{status[:600]}\nERRORS({len(errs)}): " + "\n".join(x[:200] for x in errs[:6]))
        g.js("() => window.__shaderPack(null)")
        b.close()
finally:
    st.stop()
