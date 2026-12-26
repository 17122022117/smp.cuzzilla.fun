"""Owner 12-24: the Skins screen's library lives only in the browser (WebSaves /config/smp-skins in IndexedDB), so a
cookie / site-data reset or a new device lost it while the skin they wear stayed on the server. On opening the screen
the client brings the worn skin back into the library (SmpSkins.recoverWorn: /skins/<own uuid>.png + its model,
compared by decoded pixels, never twice) and marks it worn; every library write is flushed at once.
Probe (local pages only): window.__smpSkins = {"worn": file|null, "files": [...]}; window.__smpCarAsk = "skins"
opens the screen."""
import base64
import io
import json
import os
import time

from qol_fixtures import PLAYERS

A, B = PLAYERS[0][1], PLAYERS[1][1]


def skin_png() -> bytes:
    from PIL import Image
    im = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    for x in range(8, 16):
        for y in range(8, 16):
            im.putpixel((x, y), (200, 40, 160, 255))       # a face nobody else has
    out = io.BytesIO()
    im.save(out, "PNG", compress_level=1)                  # (not the gateway's own encoding: bytes will differ)
    return out.getvalue()


def wait(cond, what, timeout=30):
    end = time.time() + timeout
    while True:
        v = cond()
        if v:
            return v
        assert time.time() < end, f"{what}: {v}"
        time.sleep(0.3)


def skins_screen(d) -> dict:
    """Opens the Skins screen and waits for its worn-skin check: what the library holds and which entry is worn."""
    d.g.js("() => { window.__smpSkins = null; window.__smpCarAsk = 'skins'; }")
    s = wait(lambda: d.g.js("() => window.__smpSkins || null"), "the Skins screen's worn-skin check", 20)
    return json.loads(s)


def leave_skins(d):
    """Closes the Skins screen. The server never knows about it, so close_any_screen() (which asks the server) does
    nothing here and the screen stayed open for the next file: test_sorting's clicks went into it."""
    d.close_screen()
    wait(lambda: d.g.screens[-1] == "-", "the Skins screen closed", 5)


def post(d, method, png=None, model="slim"):
    return d.g.js("""async ([m, b64, model]) => { const body = b64 ? Uint8Array.from(atob(b64), c => c.charCodeAt(0)) : undefined;
        const r = await fetch('/skin', { method: m, credentials: 'same-origin', headers: b64 ? { 'Content-Type': 'image/png', 'X-Skin-Model': model } : {}, body });
        return r.status; }""", [method, base64.b64encode(png).decode() if png else "", model])


def test_the_worn_skin_comes_back_after_the_browser_forgot_it(qol):
    a = qol.player(A)
    a.close_any_screen()
    assert post(a, "POST", skin_png()) == 200
    # the browser forgets everything of this site (a site-data reset), then the game loads again
    cdp = a.page.context.new_cdp_session(a.page)
    origin = a.page.evaluate("location.origin")
    cdp.send("Storage.clearDataForOrigin", {"origin": origin, "storageTypes": "indexeddb,local_storage"})
    cdp.detach()
    a.g.in_world = False
    a.g.open()
    a.g.wait_until(lambda: a.g.in_world, f"{A} in the world again", 240000)
    a.page.wait_for_timeout(2000)
    got = skins_screen(a)
    assert got["worn"] and got["worn"] in got["files"], f"the worn skin is back in the library and marked worn: {got}"
    assert len(got["files"]) == 1, got
    if os.environ.get("SMP_SKIN_SHOTS"):
        a.page.screenshot(path=os.path.join(os.environ["SMP_SKIN_SHOTS"], "skins-recovered.png"))
    leave_skins(a)
    again = skins_screen(a)                                 # opened again: found, not added twice
    assert again["files"] == got["files"] and again["worn"] == got["worn"], (got, again)
    leave_skins(a)
    # durable: the entry survives a reload right away (flushed, not left to the 2 s save timer)
    a.g.in_world = False
    a.g.open()
    a.g.wait_until(lambda: a.g.in_world, f"{A} in the world again", 240000)
    post(a, "DELETE")                                       # (no worn skin now: the entry must still be in the library)
    kept = skins_screen(a)
    assert got["worn"] in kept["files"] and kept["worn"] is None, kept
    leave_skins(a)


def test_no_worn_skin_no_phantom_entry(qol):
    b = qol.player(B)
    b.close_any_screen()
    post(b, "DELETE")
    got = skins_screen(b)
    assert got == {"worn": None, "files": []}, got
    leave_skins(b)
