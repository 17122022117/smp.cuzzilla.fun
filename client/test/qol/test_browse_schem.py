"""The Browse screen's schematics in a real client: a post with its picture, the look at it (3D, what it takes, what we carry), adding it, a
friend's build that is there only while it is shared. MineMev isn't asked: its answers lie in the gateway's cache already, and the test server's
way out is shut (stack.py, BROWSE_OUTSIDE). Only with SMP_BROWSE_REAL=1 is it open, and only then the test with the real site runs (its pictures: real-*).
Probes (local pages only): window.__smpBrowse (SmpBrowseScreen), window.__smpSchemDetail (SmpSchemDetail). SMP_SCHEM_SHOTS = a folder for the pictures."""
import hashlib
import io
import json
import os
import shutil
import time
from contextlib import contextmanager
from urllib.parse import urlencode

import pytest
from PIL import Image

from qol_fixtures import PLAYERS, VIEW
import schem_files as sf
import stack as stack_mod
from qol.test_schematics_screen import PHONES, button, button_xy, cmd, mine, open_screen, shot, state, to_world, upload, wait, wipe

A, B = PLAYERS[0][1], PLAYERS[1][1]
API = "https://www.minemev.com/api/v2"
FARM, ZIP = "f0000000-5937-4378-b0d8-000000000001", "f0000000-5937-4378-b0d8-000000000002"


def keep(source, key, data):
    d = stack_mod.STACK / "browse" / "cache" / source
    d.mkdir(parents=True, exist_ok=True)
    (d / hashlib.sha256(key.encode()).hexdigest()).write_bytes(data)


def picture(size, colour):
    b = io.BytesIO()
    Image.new("RGB", size, colour).quantize(128).save(b, "PNG")
    return b.getvalue()


def post(uuid, name, **more):
    return {"uuid": uuid, "post_name": name, "User": "somebody", "vendor": "minemev", "versions": ["1.19", "1.20"], "tags": ["mob-farming"], "description": "",
            "images": [f"https://cdn.minemev.com/media/{uuid}.jpg"], **more}


@pytest.fixture
def site(qol):
    farm = post(FARM, "Test farm", description="Stand 30 blocks away.\nIt needs water.")
    archive = post(ZIP, "A zip")
    for sort in ("popular", "newest"):
        keep("minemev", API + "/search/minemev/?" + urlencode({"search": "", "sort": sort, "page": 1, "pagesize": 24}),
             json.dumps({"posts": [farm, archive], "total_pages": 1}).encode())
    for p in (farm, archive):
        u = p["uuid"]
        url = f"https://www.minemev.com/api/minemev/download/{u}/x.litematic"
        keep("minemev", f"{API}/details/minemev/{u}/", json.dumps(p).encode())
        keep("minemev", f"{API}/files/minemev/{u}/", json.dumps([{"id": 1, "file_type": "litematic", "default_file_name": "x.litematic", "file": url,
                                                                 "file_size": 99}]).encode())
        for kind, size in (("card", (320, 180)), ("full", (640, 360))):
            keep("minemevpictures", f"{u}|0|{kind}", picture(size, (200, 60, 60)))
        from smpgate import browse_work
        info, data, problem = browse_work.schematic(sf.litematic("x", sf.showcase()), p["post_name"]) if p is farm else (None, b"", "it's a zip")
        assert (info is None) == (p is archive), problem
        keep("minemev", f"build|{u}|1|{url}|{p['post_name']}", json.dumps({"info": info, "problem": problem}).encode() + b"\n" + data)


def browse(p):
    """What the Browse screen shows. It writes that down in the next frame after it is asked; a closed one never answers: then what it said last."""
    return json.loads(p.g.js("""() => new Promise(done => { let left = 12; window.__smpBrowseAsk = true;
        const look = () => !window.__smpBrowseAsk || --left < 0 ? (window.__smpBrowseAsk = false, done(window.__smpBrowse || '{}')) : setTimeout(look, 16);
        look(); })"""))


def detail(p):
    return json.loads(p.g.js("() => window.__smpSchemDetail || 'null'") or "null") or {}


def open_browse(p, tab="minemev"):
    open_screen(p)
    button(p, "browse")
    p.g.wait_screen(lambda s: s == "SmpBrowseSchem", 8000)
    b = wait(lambda: (x := browse(p)).get("state") and x, "the browse screen")
    if b["tab"] != tab:
        x, y, w, h = next(t["box"] for t in b["tabs"] if t["id"] == tab)
        p.click(p.gui_xy(x + w // 2, y + h // 2))
        wait(lambda: browse(p).get("tab") == tab, "the tab")


def look(p, title):
    c = wait(lambda: next((c for c in browse(p).get("cards", []) if c["title"] == title), None), f"{title}: {browse(p)}")
    x, y, w, h = c["box"]
    p.click(p.gui_xy(x + w // 2, y + h // 3))
    p.g.wait_screen(lambda s: s == "SmpSchemDetail", 8000)


def press(p, label):
    p.click(p.gui_xy(*wait(lambda: detail(p).get("buttons", {}).get(label), f"the button {label}: {detail(p)}")))


@pytest.fixture
def player(qol, site):
    p = qol.player(A)
    p.base = qol.stack.base
    to_world(p)
    wipe(p)
    yield p
    to_world(p)
    wipe(p)


def test_look_then_add(qol, player):
    p = player
    qol.con.run(f"clear {A}")
    open_browse(p)
    shot(p, "browse")
    look(p, "Test farm")
    d = wait(lambda: (x := detail(p)).get("ready") and x, f"ready: {detail(p)}")
    text = "\n".join(d["rows"])
    assert "by somebody on MineMev" in text and "Made for 1.19 - 1.20" in text and "Stand 30 blocks away." in text and "What it takes" in text, text
    assert text.count("1.19 - 1.20") == 1, f"the version is said once: {text}"
    rows = [r for r in d["rows"] if " | 0 / " in r]
    said = d["rows"]
    assert next(i for i, r in enumerate(said) if r.startswith("What it takes")) < said.index("Stand 30 blocks away."), "what it takes comes before the maker's words"
    assert rows and mine(p) == [], "nothing is ours yet"
    shot(p, "look")
    name, n = rows[-1].split(" | 0 / ")
    qol.con.run(f"give {A} minecraft:{name.lower().replace(' ', '_')} 64")
    wait(lambda: any(r.startswith(name + " | ") and " | 0 / " not in r for r in detail(p)["rows"]), f"what we carry counts at once: {name}")
    press(p, "Add")
    wait(lambda: "in your schematics now" in detail(p).get("said", ""), f"{detail(p).get('said')}")
    got = mine(p)
    assert [(e["name"], e["own"], e["by"]) for e in got] == [("Test farm", False, "somebody")]
    press(p, "Open it")
    p.g.wait_screen(lambda s: s == "SmpSchematicScreen", 8000)
    wait(lambda: state(p).get("selected") == got[0]["id"], f"picked: {state(p)}")
    button(p, "share")
    wait(lambda: "Only who added it" in state(p)["status"], f"{state(p)}")
    assert mine(p)[0]["shared"] is False


def test_one_that_cant_be_added_says_why(player):
    p = player
    open_browse(p)
    look(p, "A zip")
    d = wait(lambda: (x := detail(p)).get("rows") and any("can't be added" in r for r in x["rows"]) and x, f"{detail(p)}")
    assert "Add" not in d["buttons"] and "On MineMev" in d["buttons"]
    shot(p, "look-no")


def test_share_and_take_back(qol, player):
    p = player
    upload(p, "my castle", sf.litematic("my castle", sf.tower()))
    open_screen(p)
    wait(lambda: state(p).get("list"), "the list")
    _, _, w, h = p.gui()
    p.click(p.gui_xy(w // 2 - 200, 38))
    wait(lambda: state(p).get("viewed") == "my castle", f"{state(p)}")
    button(p, "share")
    shot(p, "share")
    assert mine(p)[0]["shared"] is False, "asked first"
    p.page.set_viewport_size({"width": 640, "height": 480})                 # 320 GUI pixels wide: the narrowest there is
    p.page.wait_for_timeout(1200)
    shot(p, "share-320")
    p.page.set_viewport_size({"width": VIEW[0], "height": VIEW[1]})
    p.page.wait_for_timeout(1200)
    p.click(p.gui_xy(w // 2 - 52, h - 18))
    wait(lambda: mine(p)[0]["shared"], "shared")
    open_browse(p, "friends")
    wait(lambda: [c["title"] for c in browse(p)["cards"]] == ["my castle"], f"{browse(p)}")
    shot(p, "friends")
    p.close_screen()
    p.g.wait_screen(lambda s: s == "SmpSchematicScreen", 8000)
    time.sleep(0.6)
    button(p, "share")
    wait(lambda: not mine(p)[0]["shared"], "private again, with one press")
    open_browse(p, "friends")
    wait(lambda: browse(p)["state"] != "loading" and browse(p)["cards"] == [], f"{browse(p)}")


def test_a_controller_looks_and_adds(player):
    from qol.test_gamepad import STUB, Pad, A as PRESS, B as BACK
    p = player
    p.g.js(STUB)
    pad = Pad(p)
    pad.neutral()
    try:
        open_browse(p)
        wait(lambda: len(browse(p)["cards"]) == 2, "the cards")
        pad.tap(13)                                                         # d-pad down: the first card
        wait(lambda: browse(p)["at"] == 0, f"{browse(p)}")
        pad.tap(PRESS)
        p.g.wait_screen(lambda s: s == "SmpSchemDetail", 8000)
        at = wait(lambda: detail(p).get("buttons", {}).get("Add"), f"{detail(p)}")
        pad.axes(lx=0.5)
        p.page.wait_for_timeout(200)
        pad.axes()
        pad.steer_to(p.gui_xy(*at), tol=6)
        pad.tap(PRESS)
        wait(lambda: [e["name"] for e in mine(p)] == ["Test farm"], "added")
        pad.tap(BACK)
        p.g.wait_screen(lambda s: s == "SmpBrowseSchem", 5000)
    finally:
        pad.neutral()
        p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")


@contextmanager
def phone(qol):
    """(player, finger) on a phone's screen in Chromium, not a real phone."""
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
        f.tap(PHONES[0][0] / 2, PHONES[0][1] / 3)
        g.wait_until(lambda: g.js("() => document.getElementById('smp-touch')?.classList.contains('st-on')"), "the touch layer", 10000)
        yield p, f
    finally:
        ctx.close()


def test_fingers_on_a_phone(qol, site):
    with phone(qol) as (p, f):
        cmd(p, "screen")
        p.g.wait_screen(lambda s: s == "SmpSchematicScreen", 8000)
        p.page.wait_for_timeout(800)
        f.tap(*button_xy(p, "browse"))
        p.g.wait_screen(lambda s: s == "SmpBrowseSchem", 8000)
        x, y, w, h = wait(lambda: browse(p).get("cards"), "the cards")[0]["box"]
        p.page.wait_for_timeout(500)
        shot(p, "browse-phone")
        f.tap(*p.gui_xy(x + w // 2, y + h // 3))
        p.g.wait_screen(lambda s: s == "SmpSchemDetail", 8000)
        d = wait(lambda: (x := detail(p)).get("ready") and x, f"{detail(p)}")
        shot(p, "look-phone")
        _, _, gw, gh = p.gui()
        assert "Back" not in d["buttons"], "a phone has its own"
        for label, (bx, by) in d["buttons"].items():
            assert 0 < bx < gw and 0 < by < gh, (label, bx, by, gw, gh)
        f.tap(*p.gui_xy(*d["buttons"]["Add"]))
        wait(lambda: [e["name"] for e in mine(p)] == ["Test farm"], "added with a finger")
        wipe(p)


# ------------------------------------------------------------------ the real site, for pictures to show: SMP_BROWSE_REAL=1
LIKED = ("Playerless Wool Farm", "Villager Breeder", "Iron Farm")           # what to open, if it is on the first page and can be added


def forget_the_site():
    for source in ("minemev", "minemevpictures"):
        shutil.rmtree(stack_mod.STACK / "browse" / "cache" / source, ignore_errors=True)


def real_pictures(p, name):
    """The first page with every picture in sight, then one build in 3D; the keys do the choosing, so it is the same on both screens."""
    b = wait(lambda: (x := browse(p)).get("state") in ("cards", "bad") and x, "the real list", 40)
    assert b["state"] == "cards" and len(b["cards"]) >= 12, b
    top, bottom = b["view"]
    seen = [c for c in b["cards"] if c["box"][1] < bottom and c["box"][1] + c["box"][3] > top]
    wait(lambda: browse(p)["textures"] >= len(seen), f"the pictures of {len(seen)} cards", 60)
    p.page.wait_for_timeout(8000)                                           # the row below, and the line at the bottom goes
    shot(p, "real-browse" + name)
    titles = [c["title"] for c in b["cards"]]
    order = [i for want in LIKED for i, t in enumerate(titles) if want in t] + list(range(6))
    for i in order:
        p.page.keyboard.press("ArrowDown") if browse(p)["at"] < 0 else None
        for _ in range(60):
            at = wait(lambda: browse(p) if browse(p)["at"] >= 0 else None, "a card is chosen")["at"]
            if at == i:
                break
            p.page.keyboard.press("ArrowRight" if at < i else "ArrowLeft")
            p.page.wait_for_timeout(80)
        assert browse(p)["at"] == i, browse(p)["at"]
        p.page.keyboard.press("Enter")
        p.g.wait_screen(lambda s: s == "SmpSchemDetail", 8000)
        d = wait(lambda: (x := detail(p)).get("ready") and x or any("can't be added" in r for r in detail(p).get("rows", [])) and detail(p)
                 or detail(p).get("problem") and detail(p), f"{titles[i]} looked at", 60)
        assert not d["problem"], d
        if "Add" in d["buttons"]:
            p.page.wait_for_timeout(1000)
            shot(p, "real-look" + name)
            return titles[i]
        p.close_screen()
        p.g.wait_screen(lambda s: s == "SmpBrowseSchem", 8000)
    raise AssertionError(f"none of {[titles[i] for i in order]} can be added")


@pytest.mark.skipif(os.environ.get("SMP_BROWSE_REAL") != "1", reason="asks minemev.com: only with SMP_BROWSE_REAL=1")
def test_the_real_site(qol, player):
    p = player
    forget_the_site()                                                       # (the made posts of the other tests)
    try:
        open_browse(p)
        print("desktop:", real_pictures(p, ""))
        to_world(p)
        with phone(qol) as (q, f):
            cmd(q, "screen")
            q.g.wait_screen(lambda s: s == "SmpSchematicScreen", 8000)
            q.page.wait_for_timeout(800)
            f.tap(*button_xy(q, "browse"))
            q.g.wait_screen(lambda s: s == "SmpBrowseSchem", 8000)
            print("phone:", real_pictures(q, "-phone"))
    finally:
        forget_the_site()
