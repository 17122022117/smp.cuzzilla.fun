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
PHONE = (844, 390)


def to_world(p):
    """Close whatever the CLIENT shows (close_any_screen only knows screens the server opened)."""
    for _ in range(5):
        if not p.g.screens or p.g.screens[-1] == "-":
            return
        p.close_screen()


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


def post(d, method, png=None, model="slim"):
    return d.g.js("""async ([m, b64, model]) => { const body = b64 ? Uint8Array.from(atob(b64), c => c.charCodeAt(0)) : undefined;
        const r = await fetch('/skin', { method: m, credentials: 'same-origin', headers: b64 ? { 'Content-Type': 'image/png', 'X-Skin-Model': model } : {}, body });
        return r.status; }""", [method, base64.b64encode(png).decode() if png else "", model])


def test_the_worn_skin_comes_back_after_the_browser_forgot_it(qol):
    a = qol.player(A)
    to_world(a)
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
    to_world(a)
    again = skins_screen(a)                                 # opened again: found, not added twice
    assert again["files"] == got["files"] and again["worn"] == got["worn"], (got, again)
    to_world(a)
    # durable: the entry survives a reload right away (flushed, not left to the 2 s save timer)
    a.g.in_world = False
    a.g.open()
    a.g.wait_until(lambda: a.g.in_world, f"{A} in the world again", 240000)
    post(a, "DELETE")                                       # (no worn skin now: the entry must still be in the library)
    kept = skins_screen(a)
    assert got["worn"] in kept["files"] and kept["worn"] is None, kept
    to_world(a)


def test_no_worn_skin_no_phantom_entry(qol):
    b = qol.player(B)
    to_world(b)
    post(b, "DELETE")
    got = skins_screen(b)
    assert got == {"worn": None, "files": []}, got
    to_world(b)


# ---------------------------------------------------------------------------------------------- the turning player beside the list

def full_skin(body, sleeve) -> bytes:
    """Every part painted, the outer layer's sleeves and jacket in their own colour."""
    from PIL import Image, ImageDraw
    im = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    for box in ((0, 0, 31, 15), (0, 16, 55, 31), (16, 48, 47, 63)):          # head, legs + body + right arm, left leg + arm
        d.rectangle(box, fill=body)
    for box in ((40, 32, 55, 47), (48, 48, 63, 63), (16, 32, 39, 47)):       # outer: right sleeve, left sleeve, jacket
        d.rectangle(box, fill=sleeve)
    out = io.BytesIO()
    im.save(out, "PNG")
    return out.getvalue()


def view(p) -> dict:
    return json.loads(p.g.js("() => window.__smpSkinView || '{}'"))


def add_skin(p, name, png):
    """Through the screen's own file picker."""
    _, _, w, h = p.gui()
    with p.page.expect_file_chooser(timeout=8000) as fc:
        p.click(p.gui_xy(w // 2 - 104, h - 42))
    fc.value.set_files({"name": name, "mimeType": "image/png", "buffer": png})


def test_the_selected_skin_turns_beside_the_list(qol):
    a = qol.player(A)
    to_world(a)
    red, blue = full_skin((200, 30, 30, 255), (240, 220, 40, 255)), full_skin((30, 60, 210, 255), (40, 230, 200, 255))
    assert post(a, "POST", red, "slim") == 200
    try:
        got = skins_screen(a)
        v = wait(lambda: (x := view(a)).get("file") == got["worn"] and x, "opens on the worn skin")
        assert v["slim"] is True and v["textures"] == 1, v
        time.sleep(1.0)
        later = view(a)
        turned = (later["rotY"] - v["rotY"]) % 360
        assert 10 < turned < 120, f"slowly spinning: {turned} degrees in a second"
        # drawn: the skin's colours, the outer layer's too, inside the preview box
        shot = a.screenshot("skins-preview")
        from PIL import Image
        x, y, w, h = later["box"]
        (x0, y0), (x1, y1) = a.gui_xy(x, y), a.gui_xy(x + w, y + h)
        px = list(Image.open(shot).convert("RGB").crop((int(x0), int(y0), int(x1), int(y1))).get_flattened_data())
        reds = sum(1 for r, g, b in px if r > 90 and g < r / 3 and b < r / 3)
        yellows = sum(1 for r, g, b in px if r > 110 and g > 100 and b < r / 2)
        assert reds > 300 and yellows > 300, f"red body {reds}, yellow outer layer {yellows} of {len(px)}"
        # a drag turns it by hand, and it rests before it goes on
        cx, cy = a.gui_xy(x + w / 2, y + h / 2)
        a.page.mouse.move(cx, cy)
        a.page.mouse.down()
        before = view(a)
        a.page.mouse.move(cx + 90, cy + 30, steps=6)
        a.page.wait_for_timeout(200)
        after = view(a)
        a.page.mouse.up()
        assert after["rotY"] - before["rotY"] > 40 and after["rotX"] != before["rotX"], (before, after)
        assert view(a)["rotY"] == after["rotY"], "rests under the hand"
        # another skin: picked at once, one texture only, the arms follow the button
        add_skin(a, "deep ocean.png", blue)                         # (the space stays: the list and the message say the same)
        v = wait(lambda: (x := view(a)).get("file") == "deep ocean.png" and x, "the added skin is shown")
        a.screenshot("skins-added")
        assert v["textures"] == 1 and v["slim"] is False, v
        _, _, gw, gh = a.gui()
        a.click(a.gui_xy(gw // 2 + 104, gh - 42))
        wait(lambda: view(a).get("slim") is True, "Arms: Slim on the model")
        # a phone-size window: everything still fits, the list is still clickable
        a.page.set_viewport_size({"width": PHONE[0], "height": PHONE[1]})
        a.page.wait_for_timeout(1500)
        a.screenshot("skins-preview-phone")
        _, _, gw, gh = a.gui()
        x, y, w, h = view(a)["box"]
        assert x >= 0 and x + w <= gw and y >= 30 and y + h <= gh - 66 and h >= 60, (view(a), gw, gh)
        first = [f for f in json.loads(a.g.js("() => window.__smpSkins"))["files"]][0]
        a.click(a.gui_xy(x - 60, 34 + 22 + 10))                 # (the added one, ocean, sorts above it)
        wait(lambda: view(a).get("file") == first, "a tap on the second row")
        a.page.set_viewport_size({"width": 1280, "height": 720})
        a.page.wait_for_timeout(1000)
        to_world(a)
        assert view(a) == {"file": None, "textures": 0}, "the texture goes with the screen"
    finally:
        a.page.set_viewport_size({"width": 1280, "height": 720})
        to_world(a)
        post(a, "DELETE")


def test_a_finger_turns_the_skin_only_as_far_as_it_moves(qol):
    """Found 2026-12-27 with the schematic preview: a finger's first drag step counted the whole way from the last tap
    (a button at the bottom), so the model jumped before it followed."""
    from conftest import Game
    from fingers import Finger
    from qol_fixtures import Driver
    name = PLAYERS[2][1]
    qol.forget(name)
    ctx = qol.browser.new_context(viewport={"width": PHONE[0], "height": PHONE[1]}, is_mobile=True, has_touch=True)
    try:
        ctx.add_cookies([qol.stack.cookie(PLAYERS[2][0])])
        ctx.add_init_script("try { localStorage.setItem('smp.voice', JSON.stringify({mode: 'vad'})) } catch (e) {}")
        g = Game(ctx.new_page(), qol.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{name} in the world")
        g.page.wait_for_timeout(2000)
        p = Driver(g, name, qol.con)
        assert post(p, "POST", skin_png()) == 200
        f = Finger(g)
        f.tap(PHONE[0] / 2, PHONE[1] / 3)
        skins_screen(p)
        x, y, w, h = wait(lambda: (v := view(p)).get("file") and v, "the worn skin")["box"]
        _, _, _, gh = p.gui()
        f.tap(*p.gui_xy(20, gh - 5))                              # a tap at the bottom edge, on nothing
        a, b = p.gui_xy(x + 20, y + h / 2), p.gui_xy(x + 60, y + h / 2)
        f.start(1, *a)
        p.page.wait_for_timeout(100)
        before = view(p)
        f.move(1, *b)
        p.page.wait_for_timeout(200)
        after = view(p)
        f.end(1)
        assert abs(after["rotX"] - before["rotX"]) < 3, f"straight across: no tilt: {before} {after}"
        assert abs(after["rotY"] - before["rotY"] - 100) < 10, f"40 px = 100 degrees: {before} {after}"
        post(p, "DELETE")
    finally:
        ctx.close()
