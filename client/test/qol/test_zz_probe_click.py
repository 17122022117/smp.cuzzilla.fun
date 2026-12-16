"""TEMPORARY: why don't container clicks land on the 7852f0e trial?"""
from qol_fixtures import PLAYERS

A = PLAYERS[0][1]


def test_probe(qol):
    import conftest
    orig = conftest.Game.open
    conftest.Game.open = lambda self, path="/game/?scale=1": orig(self, path)
    qol.forget(A)
    p = qol.player(A)
    p.close_any_screen()
    qol.scene.clear_inv(A)
    qol.con.run(f"item replace entity {A} hotbar.0 with cobblestone 5")
    print("DESC", p.g.js("""() => { const d = Object.getOwnPropertyDescriptor(Document.prototype, 'exitPointerLock');
        return JSON.stringify({writable: d && d.writable, configurable: d && d.configurable, native: d && /native code/.test(String(d.value)),
          own: Object.getOwnPropertyDescriptor(document, 'exitPointerLock') ? 'own' : 'proto', vault: !!window.__webcraftAuthVault}); }"""))
    p.g.js("() => { window.__smpOwnExitAt = 0; document.exitPointerLock && document.exitPointerLock(); }")
    p.page.wait_for_timeout(300)
    print("STAMP", p.g.js("() => window.__smpOwnExitAt || 0"))
    n = len(p.g.console)
    p.open_screen(lambda: p.key("e"), name="InventoryScreen")
    print("LOCKED_AFTER_OPEN", p.locked())
    print("CANVAS", p.g.js("() => { const c = document.getElementById('game_frame'); return [c.width, c.height, c.clientWidth, c.clientHeight, !!window.__minecraftWebWeakGpuReady]; }"))
    p.g.js("() => window.dispatchEvent(new Event('resize'))")
    p.page.wait_for_timeout(1500)
    xy = p.screen_xy(8, 142)
    print("AT", p.g.js("""([x, y]) => { const e = document.elementFromPoint(x, y); return e ? e.tagName + '#' + e.id + '.' + e.className : null; }""", list(xy)))
    p.g.js("""() => { window.__md = {doc: 0, canvas: 0, prevented: 0, stopped: 0};
        document.addEventListener('mousedown', e => { window.__md.doc++; window.__md.t = e.target.tagName + '#' + e.target.id; }, true);
        document.addEventListener('pointerdown', e => { window.__md.pd = (window.__md.pd || 0) + 1; }, true);
        const c = document.querySelector('canvas'); if (c) c.addEventListener('mousedown', e => { window.__md.canvas++; window.__md.def = e.defaultPrevented; }); }""")
    p.click(xy)
    p.page.wait_for_timeout(600)
    print("DEBUG", [c[-200:] for c in p.g.console[n:] if "smpdebug" in c][:6])
    print("FASTCLICK_CURSOR", qol.con.inv(A)["cursor"])
    p.page.mouse.move(*xy)
    p.page.mouse.down()
    p.page.wait_for_timeout(150)
    p.page.mouse.up()
    p.page.wait_for_timeout(150)
    p.screenshot("probe-click-after")
    p.page.wait_for_timeout(650)
    p.screenshot("probe-click-later")
    print("NET", [c for c in p.g.console[n:] if "net" in c.lower() or "packet" in c.lower() or "container" in c.lower()][:8])
    print("FRAME", p.g._last_frame[-160:], "| overlay flag", p.g.overlay)
    print("MD", p.g.js("() => JSON.stringify(window.__md)"))
    print("CURSOR", qol.con.inv(A)["cursor"], "SCREENS", p.g.screens[-4:])
    print("CONSOLE", [c for c in p.g.console[n:] if "pointer" in c.lower() or "esc" in c.lower() or "mouse" in c.lower()][:10])
    p.close_screen()
