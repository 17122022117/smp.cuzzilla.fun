"""Owner 2026-12-27: schematics are handled in the game, like skins: Options > SMP Settings > Schematics lists your
.litematic files, adds one through the browser's file picker, turns the picked one in 3D beside the list, places it as
the building guide, saves it as a real .litematic again and deletes it. No website page.
Probes (local pages only): window.__smpSchemView (SmpSchemView), window.__smpSchematic; SMP_SCHEM_SHOTS = a folder that
also gets the pictures, SMP_SCHEM_REPORT = a file that gets the measurements."""
import json
import os
import shutil
import sys
import time
from pathlib import Path
from types import SimpleNamespace

import pytest

from qol_fixtures import GROUND, PLAYERS, VIEW
import schem_files as sf
import stack as stack_mod

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "gateway"))
from smpgate import schematics as gate  # noqa: E402  (the gateway's own strict parser)

A = PLAYERS[0][1]
X, Z = 3560, 260
PHONES = ((844, 390), (667, 375), (422, 195))              # the last: a phone at GUI scale 2


def wait(cond, what, timeout=30):
    end = time.time() + timeout
    while True:
        v = cond()
        if v:
            return v
        assert time.time() < end, f"{what}: {v}"
        time.sleep(0.15)


def state(p):
    return json.loads(p.g.js("() => window.__smpSchematic || '{}'"))


def view(p):
    return json.loads(p.g.js("() => window.__smpSchemView || '{}'"))


def cmd(p, c):
    p.g.js(f"() => {{ window.__smpSchemCmd = {json.dumps(c)}; }}")
    time.sleep(0.4)


def shot(p, name):
    path = p.screenshot("schem-" + name)
    if os.environ.get("SMP_SCHEM_SHOTS"):
        shutil.copy(path, Path(os.environ["SMP_SCHEM_SHOTS"]) / f"{name}.png")
    return path


def report(line):
    print(line)
    if os.environ.get("SMP_SCHEM_REPORT"):
        with open(os.environ["SMP_SCHEM_REPORT"], "a") as f:
            f.write(line + "\n")


def upload(p, name, data):
    """Straight into the gateway's folder: these tests need more files than a player may upload in an hour."""
    s, bad = gate.parse(data, name)
    assert bad is None, bad
    s["name"] = name
    upload.n += 1
    app = {"cfg": SimpleNamespace(db_path=str(stack_mod.STACK / "gateway.db"))}
    return gate.store(app, next(u for u, n in PLAYERS if n == p.name), s, gate.encode(s), int(time.time()) + upload.n)


upload.n = 0


def mine(p):
    return p.page.request.get(p.base + "/schematics/mine.json").json()


def wipe(p):
    for e in mine(p):
        assert p.page.request.delete(p.base + "/schematics/" + e["id"], headers={"Origin": p.base}).status == 200


def to_world(p):
    for _ in range(6):
        if not p.g.screens or p.g.screens[-1] == "-":
            return
        p.close_screen()


def open_screen(p):
    to_world(p)
    cmd(p, "screen")
    p.g.wait_screen(lambda s: s == "SmpSchematicScreen", 8000)
    time.sleep(0.6)


# the eight buttons (SmpSchematicScreen.libraryView): four columns of up to 100 around the middle, rows at h - 42 and h - 18
BUTTONS = ("browse", "add", "place", "share", "save", "delete", "guide", "done")


def button_xy(p, name):
    _, _, w, h = p.gui()
    i, bw = BUTTONS.index(name), min(100, (w - 24) // 4)
    return p.gui_xy(w // 2 - 2 * bw - 6 + i % 4 * (bw + 4) + bw // 2, h - 42 + 24 * (i // 4))


def button(p, name):
    p.click(button_xy(p, name))


def add_file(p, name, data):
    with p.page.expect_file_chooser(timeout=8000) as fc:
        button(p, "add")
    fc.value.set_files({"name": name, "mimeType": "application/octet-stream", "buffer": data})


def ready(p, name, timeout=60):
    return wait(lambda: (v := view(p)).get("name") == name and v.get("done") and v, f"the preview of {name}: {view(p)} {state(p).get('status')}", timeout)


def pixels(p, path, box):
    from PIL import Image
    x, y, w, h = box
    (x0, y0), (x1, y1) = p.gui_xy(x + 3, y + 16), p.gui_xy(x + w - 3, y + h - 16)
    return list(Image.open(path).convert("RGB").crop((int(x0), int(y0), int(x1), int(y1))).get_flattened_data())


@pytest.fixture
def player(qol):
    p = qol.player(A)
    p.base = qol.stack.base
    to_world(p)
    cmd(p, "remove")
    wipe(p)
    yield p
    p.page.set_viewport_size({"width": VIEW[0], "height": VIEW[1]})
    p.page.wait_for_timeout(500)
    to_world(p)
    cmd(p, "remove")
    wipe(p)


def test_add_see_place_save_and_delete_a_schematic_without_leaving_the_game(qol, player):
    p = player
    data = sf.litematic("Show Case", sf.showcase())
    open_screen(p)
    shot(p, "empty")
    add_file(p, "Show Case.litematic", data)
    s = wait(lambda: (x := state(p)).get("list") and x.get("selected") and x, "the new file is in the list and picked")
    assert "added Show Case" in s["status"] and s["bad"] is False, s
    assert s["loaded"] is None and s["placed"] is False, "adding (and picking) places nothing"
    v = ready(p, "Show Case")
    assert v["failed"] == 0 and v["detail"] == 1 and v["cut"] is False and v["clear"] >= 1, v
    # it turns by itself
    a = view(p)["yaw"]
    time.sleep(1.0)
    turned = (view(p)["yaw"] - a) % 360
    assert 10 < turned < 120, f"slowly turning: {turned} degrees in a second"
    # a fresh browser's first toasts (hold V, social interactions) lie over the preview for a while (2026-12-27: right
    # over the water): the picture waits until they are gone
    toast = lambda px: sum(1 for c in px if all(215 <= v <= 227 for v in c))
    wait(lambda: toast(pixels(p, shot(p, "showcase"), view(p)["box"])) < 1500, "the toasts leave the preview", 40)
    pic = shot(p, "showcase")
    px = pixels(p, pic, view(p)["box"])
    greens = sum(1 for r, g, b in px if g > r + 25 and g > b + 25)
    reds = sum(1 for r, g, b in px if r > 100 and g < r / 2 and b < r / 2)
    blues = sum(1 for r, g, b in px if b > r + 25 and b > 60)
    assert greens > 800 and reds > 60 and blues > 60, f"grass {greens}, bed/banner {reds}, water {blues} of {len(px)}"
    # a drag turns it by hand, and it rests under the hand
    x, y, w, h = view(p)["box"]
    cx, cy = p.gui_xy(x + w / 2, y + h / 2)
    p.page.mouse.move(cx, cy)
    p.page.mouse.down()
    before = view(p)
    p.page.mouse.move(cx + 90, cy + 40, steps=6)
    p.page.wait_for_timeout(200)
    after = view(p)
    p.page.wait_for_timeout(300)
    assert view(p)["yaw"] == after["yaw"], "rests under the hand"
    p.page.mouse.up()
    assert after["yaw"] - before["yaw"] > 25 and after["pitch"] > before["pitch"] + 10, (before, after)
    shot(p, "showcase-from-above")
    # save as file: a real .litematic, the same blocks
    with p.page.expect_download(timeout=15000) as dl:
        button(p, "save")
    assert dl.value.suggested_filename == "Show Case.litematic", dl.value.suggested_filename
    saved = Path(dl.value.path()).read_bytes()
    (mine_, bad), (theirs, _) = gate.parse(saved, "x"), gate.parse(data, "x")
    cells = lambda s: [s["regions"][0]["palette"][i] for i in gate.unpack(s["regions"][0]["states"], gate.bits_for(len(s["regions"][0]["palette"])), 13 * 6 * 13)]
    assert bad is None and mine_["name"] == "Show Case" and cells(mine_) == cells(theirs), "every block with every property"
    root = sf.nbt.read(sf.nbt.inflate(saved, gate.MAX_INFLATED))[1]
    assert {"Version", "MinecraftDataVersion", "Metadata", "Regions"} <= set(root), "what Litematica asks for"
    again = upload(p, "round trip", saved)
    got = {e["id"]: e for e in mine(p)}
    first = next(e for e in got.values() if e["id"] != again)
    assert got[again]["blocks"] == first["blocks"] and got[again]["size"] == first["size"], got
    # place it: the guide view opens
    qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5)
    button(p, "place")
    wait(lambda: state(p).get("placed") and state(p).get("loaded") == "Show Case", f"placed: {state(p)}")
    wait(lambda: view(p).get("liveBuffers") == 0 and view(p).get("liveBytes") == 0, f"the preview's memory is back: {view(p)}", 5)
    time.sleep(1)
    shot(p, "guide")
    # closed and opened again: the guide first; from there the list, with the placed one picked
    to_world(p)
    open_screen(p)
    _, _, gw, gh = p.gui()
    p.click(p.gui_xy(gw // 2 - 80, gh - 16))
    ready(p, "Show Case")
    # delete asks first
    button(p, "delete")
    shot(p, "delete")
    p.click(p.gui_xy(p.gui()[2] // 2 + 52, p.gui()[3] - 18))                      # Keep it
    assert len(mine(p)) == 2
    button(p, "delete")
    p.click(p.gui_xy(p.gui()[2] // 2 - 52, p.gui()[3] - 18))                      # Delete it
    wait(lambda: len(mine(p)) == 1, "deleted")
    s = wait(lambda: (x := state(p)).get("loaded") is None and len(x["list"]) == 1 and x, f"the guide went with it: {state(p)}")
    assert s["placed"] is False and s["selected"] is None, s
    wait(lambda: view(p).get("liveBuffers") == 0, f"{view(p)}", 5)


def test_refused_files_say_why_and_change_nothing(player):
    p = player
    open_screen(p)
    good = sf.litematic("ok", {(0, 0, 0): sf.b("stone")})
    for name, data, words in (("notes.txt", b"hello", "isn't a .litematic"),
                              ("fake.litematic", b"hello there", "isn't a real .litematic"),
                              ("huge.litematic", b"\x1f\x8b" + os.urandom(4 * 1024 * 1024), "too big"),
                              ("broken.litematic", good[:-20], "can't add broken")):
        add_file(p, name, data)
        s = wait(lambda: (x := state(p)).get("bad") and words in x["status"] and x, f"{name}: {state(p)}", 15)
        assert not s["list"], s
        if name.startswith("huge"):
            shot(p, "refused")
    assert mine(p) == []
    add_file(p, "ok.litematic", good)                                       # and the picker still works after them
    wait(lambda: state(p).get("list") and state(p)["bad"] is False, f"{state(p)}")


def test_progress_while_a_file_uploads(player):
    p = player
    open_screen(p)
    data = sf.grid("noise", (64, 64, 64), [sf.AIR] + [sf.b(n) for n in ("stone", "dirt", "andesite")], [b & 3 for b in os.urandom(64 ** 3)])
    p.g.js("() => { window.__seen = []; window.__t = setInterval(() => { try { const s = JSON.parse(window.__smpSchematic).status;"
           " if (s && window.__seen.at(-1) !== s) window.__seen.push(s); } catch (e) {} }, 20); }")
    hold = []
    p.page.route("**/schematics/upload", lambda r: (hold.append(1), time.sleep(1.5), r.continue_()))
    try:
        add_file(p, "noise.litematic", data)
        wait(lambda: any("added noise" in s for s in p.g.js("() => window.__seen")), "added", 30)
    finally:
        p.page.unroute("**/schematics/upload")
        p.g.js("() => clearInterval(window.__t)")
    seen = p.g.js("() => window.__seen")
    assert hold and any(s.startswith(("uploading noise", "checking noise")) for s in seen), seen


def test_many_files_page_and_picking_frees_the_last_one(player):
    p = player
    for i in range(14):
        upload(p, f"build {i:02d}", sf.litematic(f"build {i:02d}", {(x, y, 0): sf.b("stone") for x in range(2 + i) for y in range(3)}))
    open_screen(p)
    wait(lambda: len(state(p)["list"]) == 14, "the list")
    _, _, w, h = p.gui()
    names = [e.split("|")[1] for e in state(p)["list"]]
    list_x = w // 2 - 200
    seen = []
    for row in (0, 1, 2):
        p.click(p.gui_xy(list_x, 28 + 22 * row + 10))
        v = ready(p, names[row])
        seen.append(v["liveBuffers"])
    assert seen == [1, 1, 1], f"one schematic's buffers at a time: {seen}"
    shot(p, "list")
    # quick changes while files are on their way leave nothing behind
    for row in (3, 4, 0, 2, 1):
        x, y = p.gui_xy(list_x, 28 + 22 * row + 10)
        p.page.mouse.click(x, y)
        p.page.wait_for_timeout(60)
    v = ready(p, names[1])
    assert v["liveBuffers"] == 1, v
    p.page.wait_for_timeout(1000)
    assert p.g.js("() => Object.keys(window.__smpSchemDl || {})") == [], "no dropped download kept"
    to_world(p)
    assert view(p)["liveBuffers"] == 0 and view(p)["liveBytes"] == 0, view(p)


@pytest.mark.parametrize("size", PHONES)
def test_a_phone_window_has_room_for_everything(qol, player, size):
    p = player
    for i in range(6):
        upload(p, f"house {i}", sf.litematic(f"house {i}", sf.showcase()))
    p.page.set_viewport_size({"width": size[0], "height": size[1]})
    p.page.wait_for_timeout(1500)
    open_screen(p)
    _, _, w, h = p.gui()
    names = [e.split("|")[1] for e in wait(lambda: state(p).get("list"), "the list")]
    x0 = max(8, w // 2 - 269) + 40
    p.click(p.gui_xy(x0, 28 + 22 + 10))                                     # the second row
    v = ready(p, names[1])
    x, y, vw, vh = v["box"]
    assert x > x0 and x + vw <= w and y >= 24 and y + vh <= h - 64 and vw >= 120 and vh >= 90, (v["box"], w, h)
    shot(p, f"phone-{size[0]}")
    qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5)
    button(p, "place")
    wait(lambda: state(p).get("placed"), "placed")
    time.sleep(1)
    shot(p, f"phone-{size[0]}-guide")


def test_gui_scales(player):
    p = player
    upload(p, "tower", sf.litematic("tower", sf.tower()))
    for size in ((1920, 1080), (1280, 720), (1024, 600)):
        p.page.set_viewport_size({"width": size[0], "height": size[1]})
        p.page.wait_for_timeout(1200)
        open_screen(p)
        wait(lambda: state(p).get("list"), "the list")
        cmd(p, "select " + state(p)["list"][0].split("|")[0])
        ready(p, "tower")
        time.sleep(0.5)
        shot(p, f"scale-{size[0]}")


def heap(p):
    cdp = p.page.context.new_cdp_session(p.page)
    try:
        cdp.send("HeapProfiler.enable")
        cdp.send("HeapProfiler.collectGarbage")
        return cdp.send("Runtime.getHeapUsage")["usedSize"] / 1048576
    finally:
        cdp.detach()


def frames(p, ms, act=None):
    """The game's own frame gaps over ms, in ms, sorted (window.__smpGf, recorded by the client). Never a page
    requestAnimationFrame loop: with cap_frames' shared clock that one and the game's starve each other. Test pages are
    capped at ~30 fps, so real frame times need SMP_UNCAP=2 (the report says which it was)."""
    p.g.js("() => { window.__smpGf = []; }")
    if act:
        act()
    p.page.wait_for_timeout(ms)
    t = p.g.js("() => { const r = window.__smpGf; window.__smpGf = null; return r; }")
    assert len(t) > 10, f"the game drew {len(t)} frames in {ms} ms"
    return sorted(b - a for a, b in zip(t, t[1:]))


def spread(d):
    return [round(d[len(d) // 2], 1), round(d[int(len(d) * .95)], 1), round(d[-1], 1)]


@pytest.mark.parametrize("name,make,detail", [
    ("small", lambda: sf.litematic("small", sf.showcase()), (1,)),
    ("medium", lambda: sf.litematic("medium", sf.tower()), (1,)),
    ("landscape", lambda: sf.grid("landscape", *sf.landscape()), (1, 2)),
    ("worst", lambda: sf.grid("worst", *sf.worst()), (4, 8)),
])
def test_what_a_preview_costs(player, name, make, detail):
    """No visible freeze, bounded memory, everything given back; the measured numbers go to SMP_SCHEM_REPORT."""
    p = player
    sid = upload(p, name, make())
    open_screen(p)
    wait(lambda: state(p).get("list"), "the list")
    base = heap(p)
    p.page.wait_for_timeout(1000)
    idle = frames(p, 2000)
    during = frames(p, 4000, lambda: cmd(p, "select " + sid))
    v = ready(p, name, 90)
    after = frames(p, 2000)
    held = heap(p)
    shot(p, "size-" + name)
    to_world(p)
    time.sleep(0.5)
    report(json.dumps({"build": name, "detail": v["detail"], "quads": v["quads"], "estimateMB": round(v["estimate"] / 1048576, 1),
                       "gpuMB": round(v["bytes"] / 1048576, 1), "cpuMs": round(v["cpuMs"]), "wallMs": v["wallMs"], "slices": v["slices"],
                       "worstSliceMs": round(v["worstSliceMs"], 1), "drawMs": round(v["drawMs"], 2),
                       "capped": os.environ.get("SMP_UNCAP") not in ("1", "2"), "game frames p50/p95/max ms: idle": spread(idle),
                       "loading + building": spread(during), "turning": spread(after), "heapMB before/shown/closed": [round(base), round(held), round(heap(p))]}))
    assert v["detail"] in detail and v["cut"] is False and v["failed"] == 0, v
    assert v["bytes"] <= 40 << 20, v
    assert v["worstSliceMs"] < 60, v
    assert during[-1] < 250, f"no freeze while it loads and builds: {during[-5:]}"
    assert view(p)["liveBuffers"] == 0 and view(p)["liveBytes"] == 0, view(p)


def test_a_controller_picks_turns_and_places(qol, player):
    from qol.test_gamepad import STUB, Pad, A as PRESS, B as BACK
    p = player
    upload(p, "one", sf.litematic("one", sf.showcase()))
    qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5)
    p.g.js(STUB)
    pad = Pad(p)
    pad.neutral()
    try:
        open_screen(p)
        wait(lambda: state(p).get("list"), "the list")
        pad.axes(lx=0.5)                                                    # the cursor shows once the stick is used
        p.page.wait_for_timeout(200)
        pad.axes()
        p.page.wait_for_timeout(200)
        _, _, w, h = p.gui()
        pad.steer_to(p.gui_xy(w // 2 - 200, 28 + 10), tol=6)
        pad.tap(PRESS)
        v = ready(p, "one")
        x, y, vw, vh = v["box"]
        pad.steer_to(p.gui_xy(x + vw / 3, y + vh / 2), tol=6)
        pad.button(PRESS, 1)                                                # A held + the stick = a drag
        p.page.wait_for_timeout(200)
        before = view(p)["yaw"]
        pad.axes(lx=0.6)
        p.page.wait_for_timeout(350)
        pad.axes()
        p.page.wait_for_timeout(200)
        a = view(p)["yaw"]
        p.page.wait_for_timeout(300)
        assert abs(a - before) > 20 and view(p)["yaw"] == a, (before, a, view(p)["yaw"])
        pad.button(PRESS, 0)
        pad.steer_to(button_xy(p, "place"), tol=6)
        pad.tap(PRESS)
        wait(lambda: state(p).get("placed"), f"placed with the controller: {state(p)}")
        pad.tap(BACK)
        p.g.wait_screen(lambda s: s == "-", 5000)
    finally:
        pad.neutral()
        p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")


def test_fingers_pick_turn_and_add_on_a_phone(qol):
    """A touch-emulated phone of its own (Chromium with a phone's screen: not a real iPhone)."""
    from conftest import Game
    from fingers import Finger
    from qol_fixtures import Driver
    name = "smpthird"
    qol.forget(name)
    ctx = qol.browser.new_context(viewport={"width": PHONES[0][0], "height": PHONES[0][1]}, is_mobile=True, has_touch=True)
    try:
        ctx.add_cookies([qol.stack.cookie(next(u for u, n in PLAYERS if n == name))])
        ctx.add_init_script("try { localStorage.setItem('smp.voice', JSON.stringify({mode: 'vad'})) } catch (e) {}")
        g = Game(ctx.new_page(), qol.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{name} in the world")
        g.page.wait_for_timeout(2000)
        p = Driver(g, name, qol.con)
        p.base = qol.stack.base
        wipe(p)
        f = Finger(g)
        f.tap(PHONES[0][0] / 2, PHONES[0][1] / 3)                          # the touch layer comes with the first touch
        g.wait_until(lambda: g.js("() => document.getElementById('smp-touch')?.classList.contains('st-on')"), "the touch layer", 10000)
        cmd(p, "screen")
        g.wait_screen(lambda s: s == "SmpSchematicScreen", 8000)
        p.page.wait_for_timeout(800)
        _, _, w, h = p.gui()
        with p.page.expect_file_chooser(timeout=8000) as fc:
            f.tap(*button_xy(p, "add"))
        assert g.js("() => document.querySelectorAll('input[type=file]').length") <= 1
        fc.value.set_files({"name": "hut.litematic", "mimeType": "application/octet-stream", "buffer": sf.litematic("hut", sf.showcase())})
        v = ready(p, "hut")
        x, y, vw, vh = v["box"]
        a, b2 = p.gui_xy(x + vw * 0.3, y + vh / 2), p.gui_xy(x + vw * 0.7, y + vh / 2)
        f.start(1, *a)
        p.page.wait_for_timeout(100)
        before = view(p)
        f.move(1, *b2)
        p.page.wait_for_timeout(200)
        after = view(p)
        f.end(1)
        gui_px = (b2[0] - a[0]) / p.gui_xy(1, 0)[0]
        assert abs(after["yaw"] - before["yaw"] - 1.5 * gui_px) < 6, f"a finger turns it as far as it went, {gui_px}: {before} {after}"
        assert abs(after["pitch"] - before["pitch"]) < 3, f"straight across: no tilt from the tap before it: {before} {after}"
        shot(p, "touch")
        over = g.js("""() => [...document.querySelectorAll('#smp-touch .st-w, #smp-touch .st-shift')].filter(e => e.getClientRects().length)
            .map(e => e.getAttribute('aria-label') || e.className)""")
        # the biggest box on a phone: a smaller budget, so half detail, and it says so; the CPU slowed down like a phone's
        sid = upload(p, "landscape", sf.grid("landscape", *sf.landscape()))
        cmd(p, "list")
        wait(lambda: any(sid in e for e in state(p)["list"]), "the big one in the list")
        cdp = p.page.context.new_cdp_session(p.page)
        cdp.send("Emulation.setCPUThrottlingRate", {"rate": 4})
        during = frames(p, 6000, lambda: cmd(p, "select " + sid))
        v = ready(p, "landscape", 90)
        report(json.dumps({"build": "landscape, phone budget, CPU / 4", "detail": v["detail"], "quads": v["quads"], "gpuMB": round(v["bytes"] / 1048576, 1),
                           "cpuMs": round(v["cpuMs"]), "wallMs": v["wallMs"], "worstSliceMs": round(v["worstSliceMs"], 1), "drawMs": round(v["drawMs"], 2),
                           "capped": os.environ.get("SMP_UNCAP") not in ("1", "2"), "game frames p50/p95/max ms: loading + building": spread(during)}))
        cdp.send("Emulation.setCPUThrottlingRate", {"rate": 1})
        shot(p, "touch-landscape")
        assert v["detail"] == 2 and v["cut"] is False and v["bytes"] <= 10 << 20, v
        assert over == [], f"the world buttons and 'move stacks' stay out of a screen without slots: they covered the preview (and took its taps): {over}"
        wipe(p)
    finally:
        ctx.close()
