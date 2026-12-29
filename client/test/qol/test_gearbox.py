"""Changing gear by hand (docs/GEARBOX-PLAN.md) with real clicks, keys, a pad and a phone in a survival car: the choice
in the car menu and that it is remembered, one press one gear, the click that takes the cursor back, the shift light and
its words, the engine's sound through a shift, the wind and the light shake near top speed with its switch.
"""
import json
import time

import pytest

from .test_cars import A, X, Z, build, car, cars, events, msgs, park, wait   # noqa: F401
from .test_gamepad import DOWN, LB, LT, RB, RIGHT, RT, STUB, UP, X_BTN, Pad

GEARBOX_SLOT = 3


def st(p):
    s = p.page.evaluate("window.__smpCar || ''")
    return json.loads(s) if s else None


def gear(p):
    s = st(p)
    return s["own"]["gear"] if s and s.get("own") else None


@pytest.fixture
def seated(cars, request):
    q = cars
    p = q.player(A)
    p.page.evaluate("() => localStorage.removeItem('smp.car.manual')")
    p.g.in_world = False
    p.g.open()                                                   # (the client reads the choice once: a fresh page)
    p.g.wait_until(lambda: p.g.in_world, "in the world again", 240000)
    p.page.wait_for_timeout(1500)
    cid = build(q, model=getattr(request, "param", "diplomat"))
    park(q)
    q.con.test("state", "garage-set", cid, "fuel", 24)
    q.con.test("state", "garage-seat", A, cid, 0)
    wait(lambda: car(q, cid)["riders"][0] == A and gear(p) is not None, "A at the wheel", 20)
    p.close_any_screen()
    p.grab()
    yield q, p, cid
    for k in ("w", "s", "x", "z", "Space"):
        p.page.keyboard.up(k)
    p.close_any_screen()
    q.con.run(f"ride {A} dismount")


def choose(q, p, manual):
    """The car menu's button, clicked for real."""
    if st(p)["input"]["manual"] == manual:
        return
    p.open_screen(lambda: p.page.keyboard.press("r"))
    p.click(p.container_slot_xy(3, GEARBOX_SLOT))
    wait(lambda: st(p)["input"]["manual"] == manual, f"the choice reached the client: manual {manual}")
    p.close_screen()
    p.grab()
    p.page.wait_for_timeout(300)


def standing(p):
    p.page.keyboard.up("w")
    p.page.keyboard.down("Space")
    wait(lambda: st(p)["hud"]["speed"] == 0, "standing", 15)
    p.page.keyboard.up("Space")
    p.page.wait_for_timeout(400)


def test_the_choice_is_in_the_car_menu_says_so_and_is_remembered(seated):
    q, p, cid = seated
    assert st(p)["input"]["manual"] is False, "automatic until somebody chooses"
    mark = q.con.mark
    choose(q, p, True)
    assert msgs(q, mark, A, "car-box-manual"), "a line says what changed"
    p.page.keyboard.down("w")                                     # the first drive by hand says how to change up
    note = wait(lambda: (n := st(p)["hud"]["note"]) and "shift up" in n and n, "the words for changing up", 5)
    assert "click" in note and "X" in note, note
    wait(lambda: st(p)["own"]["rpm"] > 6000, "first gear at its end", 10)
    assert gear(p) == 1, "nobody changes gear but the driver"
    p.page.keyboard.up("w")
    p.g.in_world = False
    p.g.open()                                                   # another visit: still manual
    p.g.wait_until(lambda: p.g.in_world, "in the world again", 240000)
    q.con.test("state", "garage-seat", A, cid, 0)
    wait(lambda: gear(p) is not None, "at the wheel again", 30)
    assert st(p)["input"]["manual"] is True, "remembered by the browser"
    p.close_any_screen()
    p.grab()
    choose(q, p, False)
    p.page.keyboard.down("w")
    wait(lambda: gear(p) >= 3, "automatic: it changes gear by itself", 15)


def test_one_press_is_one_gear_by_mouse_and_by_key(seated):
    q, p, cid = seated
    choose(q, p, True)
    standing(p)
    p.page.keyboard.down("w")
    wait(lambda: st(p)["hud"]["light"] == 1, "the shift light", 10)
    p.page.mouse.down(button="left")                             # held: still one gear
    wait(lambda: gear(p) == 2, "left click: second", 3)
    p.page.wait_for_timeout(700)
    assert gear(p) == 2, "a held button changes one gear"
    p.page.mouse.up(button="left")
    wait(lambda: st(p)["hud"]["light"] == 1, "the light again", 10)
    p.page.keyboard.press("x", delay=60)
    wait(lambda: gear(p) == 3, "X: third", 3)
    p.page.wait_for_timeout(500)
    p.page.keyboard.up("w")
    p.page.wait_for_timeout(1500)                                 # slower: second fits again
    p.page.mouse.click(*p.g.js("() => [innerWidth / 2, innerHeight / 2]"), button="right", delay=60)
    wait(lambda: gear(p) == 2, "right click: down", 3)
    p.page.wait_for_timeout(150)                                  # the button is up for some frames before the key goes down: the
    p.page.keyboard.down("w")                                     # controls are read once a frame, and 8 ms apart the two were one press
    wait(lambda: st(p)["own"]["rpm"] > 5200, "second, at high revs", 10)
    before, grinds = st(p)["input"]["downs"], st(p)["sound"]["grinds"]
    p.page.keyboard.press("z", delay=60)                         # far too fast for first: refused, and heard
    seen, end = [], time.time() + 3
    while time.time() < end and st(p)["sound"]["grinds"] == grinds:
        x = st(p)
        seen.append((x["own"]["gear"], round(x["own"]["rpm"]), x["input"]["downs"] - before, x["hud"]["light"]))
        p.page.wait_for_timeout(30)
    assert st(p)["sound"]["grinds"] == grinds + 1, f"the refused change grinds once; gear, revs, presses, light: {seen[:40]}"
    assert st(p)["input"]["downs"] == before + 1 and gear(p) == 2, "it stays in second"
    standing(p)
    assert gear(p) == 1, "standing still it is in first, whatever was forgotten"


def test_the_click_that_takes_the_cursor_back_does_not_shift(seated):
    q, p, cid = seated
    choose(q, p, True)
    standing(p)
    p.page.keyboard.down("w")
    p.page.wait_for_timeout(700)
    ups = st(p)["input"]["ups"]
    p.page.evaluate("() => document.exitPointerLock()")
    p.page.wait_for_timeout(500)
    p.close_any_screen()                                         # (losing the cursor opens the pause menu)
    p.page.wait_for_timeout(300)
    if not p.locked():
        p.page.mouse.click(*p.g.js("() => [innerWidth / 2, innerHeight / 2]"), delay=60)
    wait(p.locked, "the cursor taken again", 5)
    p.page.wait_for_timeout(300)
    assert st(p)["input"]["ups"] == ups, "the click that took the cursor counted as a shift"
    p.page.mouse.click(*p.g.js("() => [innerWidth / 2, innerHeight / 2]"), delay=60)
    wait(lambda: st(p)["input"]["ups"] == ups + 1, "the next click is one", 3)


def test_the_limiter_says_what_to_do_and_strands_nobody(seated):
    q, p, cid = seated
    choose(q, p, True)
    standing(p)
    p.page.keyboard.down("w")
    note = wait(lambda: (n := st(p)["hud"]["note"]) and n.startswith("on the limiter") and n, "the limiter's words", 15)
    assert "X" in note, note
    assert gear(p) == 1 and st(p)["hud"]["speed"] > 20, "it stays in first and keeps rolling"
    before = st(p)["sound"]
    p.page.keyboard.press("x", delay=60)
    wait(lambda: gear(p) == 2, "second", 3)
    p.page.wait_for_timeout(250)
    after = st(p)["sound"]
    assert after["engine"] != before["engine"] or after["rate"] < before["rate"], f"the engine is heard dropping its revs: {before} {after}"


def test_a_pad_changes_gear_with_its_bumpers_and_the_hotbar_stays(seated):
    q, p, cid = seated
    choose(q, p, True)
    standing(p)
    p.g.js(STUB)
    pad = Pad(p)
    try:
        slot = q.con.inv(A)["held"]
        pad.button(RT, 1)
        wait(lambda: st(p)["hud"]["light"] == 1, "the shift light", 12)
        pad.tap(RB)
        wait(lambda: gear(p) == 2, "RB: up", 3)
        pad.button(RT, 0)
        p.page.wait_for_timeout(1500)
        pad.tap(LB)
        wait(lambda: gear(p) == 1, "LB: down", 3)
        assert q.con.inv(A)["held"] == slot, "the bumpers left the hotbar alone"
    finally:
        pad.neutral()
        p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")


CHANGES = """([path, ms]) => new Promise(done => { const seen = []; const at = () => { const c = JSON.parse(window.__smpCar || 'null');
    const v = c && path.reduce((o, k) => o && o[k], c); if (v !== undefined && v !== null && v !== seen[seen.length - 1]) seen.push(v); };
  at(); const timer = setInterval(at, 8); setTimeout(() => { clearInterval(timer); done(seen); }, ms); })"""


@pytest.fixture
def held_pad(seated):
    q, p, cid = seated
    p.g.js(STUB)
    pad = Pad(p)
    yield q, p, cid, pad
    pad.neutral()
    p.page.keyboard.press("1")                                    # (parking the next test's car wants the first slot)
    p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")


@pytest.mark.parametrize("button,what,path", [(UP, "the headlights", ["input", "lights"]), (RIGHT, "the view", ["cam", "mode"])])
def test_a_button_held_at_the_wheel_acts_once(held_pad, button, what, path):
    """A press lasts many frames, and it is one press (12-29: the lights went on and off on every frame while d-pad up was held)."""
    q, p, cid, pad = held_pad
    p.page.wait_for_timeout(500)
    for _ in range(2):                                            # (and the next press counts again)
        pad.button(button, 1)
        seen = p.g.js(CHANGES, [path, 1500])
        pad.button(button, 0)
        after = p.g.js(CHANGES, [path, 400])
        print(f"HELD {what}: {seen}, let go: {after}")
        assert len(seen) == 2, f"{what} while held: {seen}"
        assert after == seen[-1:], f"letting go changed {what}: {after}"


def test_the_car_menu_opens_once_while_its_button_is_held(held_pad):
    q, p, cid, pad = held_pad
    mark = q.con.mark
    pad.button(X_BTN, 1)
    p.page.wait_for_timeout(1500)
    assert len(events(q, mark, "menu")) == 1 and q.con.player(A)["open"] == "CHEST", events(q, mark)
    p.close_any_screen()                                          # still held: it doesn't come back
    p.page.wait_for_timeout(1000)
    assert len(events(q, mark, "menu")) == 1, events(q, mark)
    pad.button(X_BTN, 0)
    p.page.wait_for_timeout(300)
    pad.tap(X_BTN)
    wait(lambda: len(events(q, mark, "menu")) == 2, "the next press opens it again", 5)


def test_the_hotbar_moves_one_slot_a_press_when_changing_gear_by_hand(held_pad):
    q, p, cid, pad = held_pad
    choose(q, p, True)
    slot = q.con.inv(A)["held"]
    for n in (1, 2):
        pad.button(DOWN, 1)
        p.page.wait_for_timeout(1200)
        pad.button(DOWN, 0)
        p.page.wait_for_timeout(300)
        assert q.con.inv(A)["held"] == (slot + n) % 9, f"press {n}"


def test_what_is_held_on_getting_out_belonged_to_the_car(held_pad):
    """The brake is "use" on foot, X drops: neither happens to somebody who gets out with them held."""
    q, p, cid, pad = held_pad
    for i in range(9):
        q.con.run(f"item replace entity {A} hotbar.{i} with snowball 16")
    pad.button(LT, 1)
    p.page.wait_for_timeout(500)
    q.con.run(f"ride {A} dismount")
    wait(lambda: car(q, cid)["riders"][0] != A, "A out")
    p.page.wait_for_timeout(1200)
    pad.button(LT, 0)
    p.page.wait_for_timeout(500)
    balls = lambda: sum(s["amount"] for s in q.con.inv(A)["slots"].values() if s["type"] == "snowball")
    assert balls() == 144, "the brake threw snowballs"
    pad.tap(LT)
    wait(lambda: balls() < 144, "on foot it throws", 4)


# Every 16 ms (the game keeps requestAnimationFrame to itself): gear, needle, lever sounds, and what really leaves the mixer (its spectrum, before the browser's mute).
RECORD = """() => { const A = window.__smpCarAudio; const n = A.ctx.createAnalyser(); n.fftSize = 4096; n.smoothingTimeConstant = 0;
  A.out.connect(n); const f = new Float32Array(n.frequencyBinCount), hz = A.ctx.sampleRate / n.fftSize; const rows = window.__shiftRows = [];
  const tick = () => { if (window.__shiftRows !== rows) { clearInterval(timer); A.out.disconnect(n); return; }
    const c = JSON.parse(window.__smpCar || 'null');
    if (c && c.own) { n.getFloatFrequencyData(f); let p = 0, m = 0;
      for (let i = 2; i * hz < 3000; i++) { const e = Math.pow(10, f[i] / 10); p += e; m += e * i * hz; }
      rows.push([performance.now() / 1000, c.own.gear, c.hud.revs, c.sound.shifts, c.sound.rate, p > 0 ? m / p : 0, 10 * Math.log10(p + 1e-12), c.hud.speed]); }
    }; const timer = setInterval(tick, 16); return A.ctx.state; }"""


def shifts_seen(rows):
    """Per upshift: how far the needle falls, lever sounds, the engine's playback rate before and after, and the pitch heard."""
    out = []
    for i in range(1, len(rows)):
        if rows[i][1] <= rows[i - 1][1]:
            continue
        t = rows[i][0]
        before = [r for r in rows if t - 0.35 < r[0] < t - 0.02]
        after = [r for r in rows if t + 0.15 < r[0] < t + 0.7]
        if len(before) < 5 or len(after) < 5:
            continue
        mid = lambda rs, k: sorted(r[k] for r in rs)[len(rs) // 2]
        out.append({"to": rows[i][1], "at": round(t - rows[0][0], 2), "kmh": rows[i][7], "needle": round(max(r[2] for r in before) - min(r[2] for r in after), 3),
                    "lever": after[-1][3] - before[0][3], "rate": (round(mid(before, 4), 2), round(mid(after, 4), 2)),
                    "hz": (round(mid(before, 5)), round(mid(after, 5))), "db": (round(mid(before, 6)), round(mid(after, 6)))})
    return out


@pytest.mark.parametrize("seated", ["thunderclap"], indirect=True)
def test_every_shift_is_seen_and_heard_inside_and_outside(seated):
    q, p, cid = seated
    choose(q, p, False)
    for view in ("inside", "outside"):
        if view == "outside":
            p.key("F5")
        standing(p)
        p.page.wait_for_timeout(1500)
        assert p.page.evaluate(RECORD) == "running", "the sound runs (muted at the browser's end)"
        p.page.keyboard.down("w")
        p.page.wait_for_timeout(8000)
        rows = p.page.evaluate("() => { const r = window.__shiftRows; window.__shiftRows = null; return r; }")
        p.page.keyboard.up("w")
        seen = shifts_seen(rows)
        print(view, json.dumps(seen))
        trail = [(round(r[0] - rows[0][0], 1), r[1], r[7]) for r in rows[::30]]     # time, gear, km/h twice a second
        at = car(q, cid)
        print(view, trail, {k: at[k] for k in ("x", "y", "z")})
        assert len(seen) >= 2, f"{view}: second and third (the test world is grass, it never gets fast enough for fourth): {seen} {trail} {at}"
        for x in seen:
            assert x["needle"] > 0.08, f"{view}: the needle drops: {x}"
            assert x["lever"] == (view == "inside"), f"{view}: the lever is heard once, in the cabin only (the pack's own rule): {x}"
            assert x["db"][0] > -100 and x["db"][1] > -100, f"{view}: something is heard at all: {x}"
            assert x["hz"][1] < x["hz"][0], f"{view}: the engine is heard dropping: {x}"
    for _ in range(2):
        p.key("F5")


# (the quad: the test world is grass, where only it comes near its top speed; the diplomat ends at 68 %, before the gearbox too)
@pytest.mark.parametrize("seated", ["quad"], indirect=True)
def test_the_wind_and_the_shake_grow_with_speed_and_the_shake_can_be_off(seated):
    q, p, cid = seated
    choose(q, p, False)
    p.page.keyboard.down("w")
    wait(lambda: st(p)["hud"]["speed"] > 25, "rolling", 10)
    assert st(p)["sound"]["wind"] == 0 and st(p)["cam"]["shake"] == 0, "nothing of it in town"
    wait(lambda: st(p)["cam"]["shake"] > 0.2, "the shake near top speed", 25)
    s = st(p)
    assert s["sound"]["wind"] > 0 and s["cam"]["fovAdd"] > 1, s["sound"]
    assert s["cam"]["relMovedMax"] < 0.02, f"the eye stays in the seat, only the view trembles: {s['cam']}"
    kept = p.page.evaluate("localStorage.getItem('smp.hud')")
    try:
        p.page.keyboard.up("w")
        p.open_screen(lambda: p.page.keyboard.press("u"), name="SmpHudScreen")
        ws = lambda: json.loads(p.page.evaluate("window.__smpHud || '{}'")).get("widgets") or []
        b = wait(lambda: next((w for w in ws() if w["label"] == "Car shake: ON"), None), "the switch in the U screen", 5)
        p.click(p.gui_xy(b["x"] + b["w"] / 2, b["y"] + b["h"] / 2))
        wait(lambda: any(w["label"] == "Car shake: OFF" for w in ws()), "it says so", 5)
        assert json.loads(p.page.evaluate("localStorage.getItem('smp.hud')"))["carShake"] is False, "the switch in the U screen"
        p.close_screen()
        p.grab()
        p.page.keyboard.down("w")
        wait(lambda: st(p)["sound"]["wind"] > 0.03, "fast again", 25)
        assert st(p)["cam"]["shake"] == 0, "off stays off"
    finally:
        p.page.keyboard.up("w")
        p.close_any_screen()                                      # (an open screen would fail the tests after this one too)
        p.page.evaluate("(v) => v === null ? localStorage.removeItem('smp.hud') : localStorage.setItem('smp.hud', v)", kept)


@pytest.mark.parametrize("size", [(844, 390), (667, 375)])
def test_on_a_phone_the_panel_is_clear_of_every_button(cars, size):
    """The pedals sit where the desktop has the car panel: with touch buttons it goes to the top left."""
    from conftest import Game
    from qol_fixtures import PLAYERS
    q = cars
    name = "smpthird"
    cid = build(q, model="diplomat")
    park(q)
    q.con.test("state", "garage-set", cid, "fuel", 24)
    q.forget(name)
    ctx = q.browser.new_context(viewport={"width": size[0], "height": size[1]}, is_mobile=True, has_touch=True, device_scale_factor=2)
    try:
        ctx.add_cookies([q.stack.cookie(next(u for u, n in PLAYERS if n == name))])
        g = Game(ctx.new_page(), q.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{name} in the world", 240000)
        q.con.test("state", "garage-seat", name, cid, 0)
        js = lambda: json.loads(g.js("() => window.__smpCar || 'null'") or "null")
        s = wait(lambda: (x := js()) and x.get("own") and x["hud"]["rects"] and x, "at the wheel", 20)
        g.page.wait_for_timeout(1000)
        s = js()
        buttons = g.js("""() => { const c = document.getElementById('game_frame').getBoundingClientRect();
            const k = %d / c.width; return [...document.querySelectorAll('#smp-touch *')].filter(b => {
              const st = getComputedStyle(b); return st.pointerEvents !== 'none' && st.visibility !== 'hidden' && st.opacity !== '0' &&   // (the invisible 2 px field that opens the keyboard is no button)
                b.offsetParent !== null
                && b.getBoundingClientRect().width > 8 && b.getBoundingClientRect().width < innerWidth / 3; }).map(b => {
              const r = b.getBoundingClientRect();
              return [(r.left - c.left) * k, (r.top - c.top) * k, (r.right - c.left) * k, (r.bottom - c.top) * k, b.className]; }); }""" % s["hud"]["slots"]["gui"][0])
        assert len(buttons) >= 6, f"the pedals and the button row are there: {buttons}"
        for x0, y0, x1, y1 in s["hud"]["rects"]:
            over = [b for b in buttons if b[0] < x1 and b[2] > x0 and b[1] < y1 and b[3] > y0]
            assert not over, f"the panel {(x0, y0, x1, y1)} is under {over}"
            assert x0 >= 0 and y0 >= 0
    finally:
        ctx.close()


def test_a_phones_gear_buttons_say_their_names_the_first_time_they_are_there(cars):
    """The names (test_popups.py) come once per group of buttons. Whoever has seen the pedals' names in an automatic
    and then changes gear by hand has two new buttons: only those say what they are."""
    from conftest import Game
    from qol_fixtures import PLAYERS, Driver
    from .test_popups import names
    q = cars
    name = "smpthird"
    cid = build(q, model="diplomat")
    park(q)
    q.con.test("state", "garage-set", cid, "fuel", 24)
    q.forget(name)
    ctx = q.browser.new_context(viewport={"width": 844, "height": 390}, is_mobile=True, has_touch=True, device_scale_factor=2)
    ctx.add_init_script("""if (localStorage.getItem('smp.car.manual') === null) { localStorage.setItem('smp.car.manual', '1');
        localStorage.setItem('smp.touch.names.world', '1'); localStorage.setItem('smp.touch.names.car', '1'); }""")
    try:
        ctx.add_cookies([q.stack.cookie(next(u for u, n in PLAYERS if n == name))])
        g = Game(ctx.new_page(), q.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{name} in the world", 240000)
        g.js("() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]'); if (b) b.click(); }")
        q.con.test("state", "garage-seat", name, cid, 0)
        wait(lambda: (json.loads(g.js("() => window.__smpCar || 'null'") or "null") or {}).get("input", {}).get("manual") is True, "at the wheel, by hand", 20)
        g.wait_until(lambda: names(g), "the names on the buttons", 15000)
        Driver(g, name, q.con).screenshot("names-phone-gears")
        assert names(g) == {"Shift up": "gear up", "Shift down": "gear down"}
        g.wait_until(lambda: not names(g), "they go again", 12000)
        g.page.wait_for_timeout(2500)
        assert names(g) == {}, "once"
    finally:
        ctx.close()
