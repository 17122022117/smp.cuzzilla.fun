"""Drift mode's first drive and the race cars' slipstream in our own client (docs/DRIFT-PLAN.md, docs/DECISIONS.md § The
slipstream): the drift map The Lot opens with race.drift-trial, its car is held in a long slide with keys, a phone's thumbs and a
gamepad, the client predicts it without a correction, and the view, the smoke and the marks follow. The Proving Ground's car
stays a race car. In a race, a car behind another gets the tow, and sees it.

    SMP_STACK=stack-drift SMP_GPU=1 SMP_SITE=<site> RACE_SHOTS=<folder> .venv/bin/python -m pytest -q -s qol/test_drift.py
"""
import json
import math
import time

import pytest
import yaml

from conftest import Game
from fingers import Finger
from qol_fixtures import RACE_PLAYERS, VIEW, Driver, cap_frames
from race_rival import Rival

from .test_gamepad import LT, RT, STUB, A, Pad
from .test_race import (act, click_menu, client_now, close_dialog, driving_real, events, game, mark, menu_shown, path, played_before, run_of, shot,
                        wait_for)
from .test_race import KeyPursuit

D, R = RACE_PLAYERS[0][1], RACE_PLAYERS[1][1]
LOT = "the_lot"
RESULTS = {}


@pytest.fixture(scope="module")
def race(qol):
    if getattr(qol.stack, "race", None) is not None:
        pytest.skip("this stack's racing server already runs without the drift maps")
    f = qol.stack.race_private
    conf = yaml.safe_load(f.read_text()) or {}
    conf.setdefault("race", {})["drift-trial"] = True
    f.write_text(yaml.safe_dump(conf))
    con = qol.stack.start_race()
    wait_for(lambda: game(con)["built"], "every track built", 900)
    yield con
    print("\nDRIFT " + json.dumps(RESULTS, indent=1))


def join(qol, race, ctx, who, uid):
    ctx.add_cookies([qol.stack.cookie(uid)])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{who} on the smp", 240000)
    # all particles, or the slipstream's lines are the faint ones of Low (the options are read when the game starts)
    g.js("""() => { const k = 'mc:/options.txt', t = (localStorage.getItem(k) || '').split('\\n').filter(l => !/^(particles|graphicsPreset):/.test(l));
        addEventListener('pagehide', () => localStorage.setItem(k, t.concat('graphicsPreset:"custom"', 'particles:0').join('\\n'))); }""")
    g.open()
    g.wait_until(lambda: g.in_world, f"{who} on the smp again", 240000)
    played_before(g, who)
    qol.stack.procs["velocity"].send(f"send {who} race")
    wait_for(lambda: who in race.test("state", "race")["players"], f"{who} on the racing server", 60)
    g.page.wait_for_timeout(2500)
    return Driver(g, who, race)


def by_the_racing_page(qol, race, d):
    """Loads the site's /race/ page, the way players get there. The gateway hands a server the devices (keyboard, phone, controller) of
    those who came by its own page; somebody the proxy sent over from the smp has none on the racing server, and gets the keyboard's words."""
    proxy, before, joined = qol.stack.procs["velocity"], len(qol.stack.procs["velocity"].lines), len(race.proc.lines)
    d.g.open("/race/")
    proxy.wait_for(f"[server connection] {d.name} -> race has connected", 240, before)
    race.proc.wait_for(f"{d.name}[/", 60, joined)
    d.g.wait_until(lambda: d.g.in_world, "in the lobby, by the racing page", 60000)
    d.page.wait_for_timeout(2500)


@pytest.fixture(scope="module")
def driver(qol, race):
    qol.park_all()
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    yield join(qol, race, ctx, D, RACE_PLAYERS[0][0])
    ctx.close()


def car(d):
    return json.loads(d.g.js("() => window.__smpCar || 'null'")) or {}


def sit(race, d, track, model):
    close_dialog(d)
    act(race, d.name, "trial", track, model)
    driving_real(race, d.name)
    wait_for(lambda: car(d).get("driving"), f"{d.name}'s client drives", 30)


class Slide:
    """What the client shows while somebody slides: a look every 50 ms or so, the angle from the car's way and its nose."""

    def __init__(self, d):
        self.d, self.rows, self.first = d, [], car(d)

    def look(self):
        c = car(self.d)
        me = next((x for x in c.get("cars", []) if x["id"] == c["driving"]), None)
        if me:
            self.rows.append((time.time(), me["x"], me["z"], me["yaw"], me["speed"], c["cam"]["yawOff"], c["cam"]["slip"], c["skid"]))
        return self.angle()

    def angle(self, i=-1):
        """Degrees between where the car goes and where it points, right-hand slides positive."""
        r = self.rows[i]
        back = next((q for q in reversed(self.rows[:i]) if r[0] - q[0] >= 0.1), None)
        if not back or math.hypot(r[1] - back[1], r[2] - back[2]) < 0.3:
            return 0.0
        way = math.degrees(math.atan2(-(r[1] - back[1]), r[2] - back[2]))
        return (r[3] - way + 180) % 360 - 180

    def report(self, name):
        a = [abs(self.angle(i)) for i in range(3, len(self.rows))]
        t = [self.rows[i][0] for i in range(3, len(self.rows))]
        held = sum(b - c for b, c, x in zip(t[1:], t, a[1:]) if x >= 15)
        last, skid = car(self.d), self.rows[-1][7]
        out = {"held s": round(held, 1), "angle most": round(max(a)), "angle mean of the slide": round(sum(x for x in a if x >= 15) / max(1, len([x for x in a if x >= 15]))),
               "speed at the end": round(self.rows[-1][4], 1), "view off the nose, most": round(max(abs(r[5] or 0) for r in self.rows)),
               "corrections": last["corrections"] - self.first["corrections"], "marks laid": skid["laid"] - self.first["skid"]["laid"],
               "smoke puffs": skid["puffed"] - self.first["skid"]["puffed"], "looks": len(self.rows)}
        RESULTS[name] = out
        print("SLIDE", name, out)
        return out


def slide(d, name, gas, steer, hand, seconds=6.0, speed=16.0, pictures=(1.0, 2.5, 4.5)):
    """Gas until `speed`, turn right and pull the handbrake for 0.35 s, then keep the gas down and hold an angle by eye."""
    s = Slide(d)
    gas(True)
    wait_for(lambda: s.look() is not None and s.rows and s.rows[-1][4] >= speed, f"{name}: up to {speed} b/s", 25)
    steer(1)
    hand(True)
    t0, pics = time.time(), list(pictures)
    while time.time() - t0 < seconds:
        a, t = s.look(), time.time() - t0
        if t > 0.35:
            hand(False)
        if t > 0.6:
            steer(1 if abs(a) < 24 else -1 if abs(a) > 42 else 0)
        if pics and t > pics[0]:
            shot(d, f"{name}-{pics.pop(0)}s")
        d.page.wait_for_timeout(30)
    gas(False)
    steer(0)
    return s.report(name)


def held_well(out, corrections=0):
    assert out["held s"] >= 3.5, out
    assert out["angle most"] < 95, f"spun: {out}"
    assert out["corrections"] <= corrections, out
    assert out["marks laid"] > 0 and out["smoke puffs"] > 0, out


def keys(d):
    down = set()

    def key(k, on):
        if on != (k in down):
            (d.page.keyboard.down if on else d.page.keyboard.up)(k)
            (down.add if on else down.discard)(k)

    def steer(way):
        key("d", way > 0)
        key("a", way < 0)
    return (lambda on: key("w", on)), steer, (lambda on: key("Space", on))


def test_the_lot_is_in_the_lobby_and_its_car_says_what_it_is(race, driver):
    t = game(race)["tracks"][LOT]
    assert t["ready"] and t["kind"] == "PROVING", t
    since = mark(race)
    act(race, D, "menu")
    lobby = wait_for(lambda: events(race, since, "screen", D), "the lobby", 10)[-1]
    assert "drift:" + LOT in lobby["buttons"] and "proving" in lobby["buttons"], lobby
    driver.page.wait_for_timeout(1200)
    shot(driver, "drift-lobby")
    close_dialog(driver)
    sit(race, driver, LOT, "diplomat")
    r = wait_for(lambda: (lambda r: r if r and r["bar"] else None)(run_of(race, D)), "the boss bar", 10)
    assert r["bar"].startswith("PRACTICE"), r["bar"]
    driver.page.wait_for_timeout(1500)
    shot(driver, "drift-seated")


@pytest.mark.parametrize("model", ["diplomat", "quad", "longhauler"])
def test_a_long_slide_with_keys(race, driver, model):
    sit(race, driver, LOT, model)
    driver.grab()
    held_well(slide(driver, f"keys-{model}", *keys(driver)))


def swings_over(race, driver, name):
    """Up to speed, a tap of the handbrake to the right, then the left key and the right one: how long each swing takes
    from 15 degrees on one side to 15 on the other, on average, by the server's poses, and the corrections. (From the key on it was no
    measure: a slower car slides less wide, so its way over is shorter and its time nearly the same. Two swings: a third ends in The Lot's
    wall. And only at 10 blocks/s and more: a standing car's angle is any angle.)"""
    driver.grab()
    gas, steer, hand = keys(driver)
    s, since = Slide(driver), mark(race)
    gas(True)
    wait_for(lambda: s.look() is not None and s.rows and s.rows[-1][4] >= 16, "up to speed", 25)
    steer(1)
    hand(True)
    driver.page.wait_for_timeout(350)
    hand(False)
    for way in (-1, 1):
        wait_for(lambda: -way * s.look() > 20, f"a slide the other way than {way}", 4)
        steer(way)
        wait_for(lambda: way * s.look() > 20, f"a slide {way}", 4)
    steer(0)
    shot(driver, "swing-" + name)
    gas(False)
    poses, each, left = [(e["t"], e["angle"]) for e in events(race, since, "drift", D) if e["v"] >= 10], [], None
    for (t0, a0), (t1, a1) in zip(poses, poses[1:]):
        for line in (15, -15):
            if (a0 - line) * (a1 - line) < 0 or a1 == line:
                at = t0 + (t1 - t0) * (line - a0) / (a1 - a0) if a1 != a0 else t1
                if left and left[1] == -line:
                    each.append(round(at - left[0], 2))
                left = (at, line)
    assert len(each) == 2, f"two swings: {each} of {poses}"
    out = {"s": round(sum(each) / 2, 2), "each": each, "corrections": car(driver)["corrections"] - s.first["corrections"]}
    RESULTS["swing, " + name] = out
    print("SWING", name, out)
    return out


def test_a_value_changed_on_the_server_reaches_the_client(qol, race, driver):
    """race.tuning.drift edited, `smppolish reload`, a new car: the same client swings the slide slower, still without a correction."""
    f = qol.stack.race_private
    before = f.read_text()
    sit(race, driver, LOT, "diplomat")
    shipped = swings_over(race, driver, "shipped")
    try:
        conf = yaml.safe_load(before) or {}
        conf["race"]["tuning"] = {"drift": {"swing-speed": 0.6}}
        f.write_text(yaml.safe_dump(conf))
        race.run("smppolish reload", expect=r"(?i)reload", timeout=20)
        sit(race, driver, LOT, "diplomat")
        slow = swings_over(race, driver, "slower")
    finally:
        f.write_text(before)
        race.run("smppolish reload", expect=r"(?i)reload", timeout=20)
    assert shipped["corrections"] == slow["corrections"] == 0
    assert slow["s"] > shipped["s"] + 0.3, (shipped, slow)                                  # (about 0.5 and 0.9 s)


@pytest.mark.parametrize("model", ["diplomat", "quad"])
def test_the_chase_view_in_a_long_slide(race, driver, model):
    """From outside (F5): the view stays behind the car's way, not swinging round its nose, and the smoke and marks are there to see."""
    sit(race, driver, LOT, model)
    driver.grab()
    mode = car(driver)["cam"]["mode"]
    driver.key("F5")
    wait_for(lambda: car(driver)["cam"]["mode"] != mode, "the chase view", 5)
    try:
        out = slide(driver, f"chase-{model}", *keys(driver), pictures=(0.8, 1.6, 2.4, 3.2, 4.0, 5.0))
        held_well(out)
        assert 5 < out["view off the nose, most"] <= 29, out
    finally:
        driver.key("F5")
        driver.key("F5")


def test_a_long_slide_with_a_gamepad(race, driver):
    sit(race, driver, LOT, "diplomat")
    driver.g.js(STUB)
    pad = Pad(driver)
    try:
        held_well(slide(driver, "pad-diplomat", lambda on: pad.button(RT, 1.0 if on else 0.0), lambda way: pad.axes(lx=0.8 * way),
                        lambda on: pad.button(A, 1.0 if on else 0.0)))
    finally:
        pad.neutral()
        pad.connected(False)


def test_a_long_slide_with_a_phones_thumbs(qol, race):
    ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, device_scale_factor=2, is_mobile=True, has_touch=True)
    try:
        d = join(qol, race, ctx, R, RACE_PLAYERS[1][0])
        if d.g.js("() => !!document.getElementById('smp-voice-choice')"):
            x, y = d.g.js("() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();"
                          " return [b.left + b.width / 2, b.top + b.height / 2]; }")
            d.page.touchscreen.tap(x, y)
        sit(race, d, LOT, "diplomat")
        d.page.wait_for_timeout(1500)
        f = Finger(d.g)
        at = {s: d.g.js("(s) => { const r = document.querySelector(s).getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2]; }", s)
              for s in (".st-gas", ".st-handbrake")}

        def press(i, sel):
            def go(on):
                if on and i not in f.down:
                    f.start(i, *at[sel])
                elif not on and i in f.down:
                    f.end(i)
            return go

        def steer(way):
            if 2 not in f.down:
                f.start(2, 140, 280)
            f.move(2, 140 + 80 * way, 280, steps=1, ms=0)
        held_well(slide(d, "phone-diplomat", press(1, ".st-gas"), steer, press(3, ".st-handbrake")))
    finally:
        act(race, R, "lobby")
        ctx.close()


def test_the_proving_grounds_car_stays_a_race_car(race, driver):
    """The same hands in the same model on the Proving Ground: a race car, whose slide ends by itself."""
    sit(race, driver, "proving", "diplomat")
    since, csince = mark(race), client_now(driver)                 # (from the braking box: the drag strip is by hand)
    act(race, D, "carmenu")
    click_menu(race, driver, menu_shown(race, driver, since, csince, "car-proving"), "braking")
    wait_for(lambda: car(driver).get("driving"), "back in the car", 10)
    driver.page.wait_for_timeout(1500)
    driver.grab()
    out = slide(driver, "race-car-diplomat", *keys(driver), pictures=(1.0,))
    assert out["held s"] < 2.5, f"a race car held a drift: {out}"
    assert out["corrections"] == 0, out
    assert not run_of(race, D)["bar"].startswith("PRACTICE")


class PadPursuit(KeyPursuit):
    """The line driven by our client with a gamepad: a steady hand, where keys snake (the slipstream is a thing of driving straight)."""

    def __init__(self, race, who, d, pts, **kw):
        super().__init__(race, who, d.page, pts, **kw)
        d.g.js(STUB)
        self.pad = Pad(d)

    def out(self, throttle, steer, brake):
        self.pad.axes(lx=round(max(-1.0, min(1.0, steer)), 3))
        self.pad.button(RT, throttle)
        self.pad.button(LT, brake)

    def stop(self):
        self.pad.neutral()
        self.pad.connected(False)


def test_the_slipstream_works_and_shows(qol, race, driver):
    """On Night Shift's avenue (230 straight blocks from the grid): the rival keeps a steady speed, our pad closes up behind it."""
    if "night_shift" not in game(race)["tracks"]:
        pytest.skip("needs a long straight from the grid: Night Shift (branch race-maps)")
    rival = Rival(race, qol.stack.procs["velocity"], qol.stack.ports["velocity"], R)
    keyed = None
    try:
        act(race, D, "lobby")
        since = mark(race)
        act(race, D, "open", "night_shift", game(race)["tracks"]["night_shift"]["oneMake"], 1)
        driving_real(race, D)
        rival.join("night_shift")
        rival.limit = 17.0
        driver.grab()
        driver.key("F5")
        act(race, D, "ready")
        wait_for(lambda: events(race, since, "go"), "lights out", 90)
        before = car(driver)["corrections"]
        copy = run_of(race, D).get("copy", 0)
        keyed = PadPursuit(race, D, driver, path(race, copy, track="night_shift")["points"], v=8.0, ahead=16.0, gain=1.5)
        end, best, lines, shown, log, said = time.time() + 25, 0, 0, False, [], 0
        while time.time() < end:
            runs = game(race)["runs"]
            rival.step(runs.get(R))
            mine, his = runs.get(D), runs.get(R)
            if not mine or not his:
                break
            gap = 2.0 * (rival.along(his) - rival.along(mine))
            keyed.v = min(24.0, his["speed"] + (gap - 11) * 0.6) if gap > 7 else 7.0          # lets it by, then follows 11 blocks behind
            keyed.step()
            own = car(driver).get("own") or {}
            best, lines = max(best, own.get("wake") or 0), max(lines, own.get("lines") or 0)
            if own.get("mark") and (own.get("wake") or 0) > 0.8 and not shown:
                shown = True
                keyed.out(1.0, 0.0, 0.0)                               # on the gas and straight while the pictures are taken
                shot(driver, "slipstream")
                driver.page.wait_for_timeout(150)
                shot(driver, "slipstream-2")
                driver.key("F5")
                driver.key("F5")
                keyed.out(1.0, 0.0, 0.0)
                driver.page.wait_for_timeout(200)
                shot(driver, "slipstream-inside")
                print("speed in the last picture:", car(driver)["own"], [c["speed"] for c in car(driver)["cars"]])
            h = math.radians(his["yaw"])
            fx, fz, dx, dz = -math.sin(h), math.cos(h), his["x"] - mine["x"], his["z"] - mine["z"]
            aside, bent = abs(dx * fz - dz * fx), abs((mine["yaw"] - his["yaw"] + 180) % 360 - 180)
            if time.time() > said + 0.3:
                said = time.time()
                log.append((round(dx * fx + dz * fz, 1), round(aside, 1), round(bent), round(mine["speed"], 1), round(his["speed"], 1), mine.get("tow"), own.get("wake"), car(driver)["corrections"] - before))
        RESULTS["slipstream"] = {"most": best, "shown": shown, "corrections": car(driver)["corrections"] - before}
        print("SLIPSTREAM", RESULTS["slipstream"], "three times a second: behind, aside, degrees apart, my speed, its speed, the server's tow, the client's, corrections:", log)
        assert shown, f"never saw the slipstream: {RESULTS['slipstream']}"
        assert lines == 2, f"the lines of air: {lines}"
    finally:
        if keyed:
            keyed.stop()
        rival.close()
        act(race, D, "lobby")
