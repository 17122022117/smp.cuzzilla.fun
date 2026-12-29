"""A car on a phone (docs/CARS-PLAN.md § Driving client, Controls): a touch-emulated player (a phone-sized page with
touch and no mouse, real touch events through the DevTools protocol) gets in with the Use button, drives with the
pedals and the stick, uses the handbrake, the horn, the lights, the car menu, the camera view from "…", and gets out
with Sneak. What works and what does not is written to the report; pictures go to SMP_CAR_SHOTS.

    SMP_STACK=stack-d2 SMP_GPU=1 SMP_SITE=... SMP_CAR_SHOTS=<private folder> .venv/bin/python -m pytest -q -s cars/test_touch.py

Emulation is Chromium with a phone's screen and touch: not iOS Safari.
"""
import json
import os
import time
from pathlib import Path

import pytest

from fingers import Finger
from qol_fixtures import PLAYERS
from stack import STACK

from .carkit import car_of, place, server_car, shot, spawn, state, wait

SHOTS = Path(os.environ.get("SMP_CAR_SHOTS", ""))
NAME = PLAYERS[2][1]
PHONE = (844, 390)                                        # a phone held sideways, CSS px
REPORT: dict = {}


class Phone:
    """What carkit's helpers need of a player (state, pictures), on the phone's page."""

    def __init__(self, g):
        self.g, self.name = g, NAME

    @property
    def page(self):
        return self.g.page

    def locked(self):
        return True                                         # (no pointer lock on touch: nothing to capture)

    def grab(self):
        pass


def box(g, sel):
    """Centre and size of a control, or None when it is not shown."""
    return g.js("""(s) => { const e = document.querySelector(s); if (!e) return null; const r = e.getBoundingClientRect();
        return r.width > 0 && getComputedStyle(e).display !== 'none' ? [r.left + r.width / 2, r.top + r.height / 2, r.width, r.height] : null; }""", sel)


def item(g, text):
    return g.js("""(t) => { const b = [...document.querySelectorAll('.st-menu .st-item')].find(e => e.textContent.startsWith(t));
        const r = b.getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2]; }""", text)


@pytest.fixture(scope="module")
def scene(cars, browser):
    from conftest import Game
    env = cars
    uid = next(u for u, n in PLAYERS if n == NAME)
    env.forget(NAME)
    ctx = browser.new_context(viewport={"width": PHONE[0], "height": PHONE[1]}, device_scale_factor=2, is_mobile=True, has_touch=True)
    ctx.add_cookies([env.stack.cookie(uid)])
    g = Game(ctx.new_page(), env.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{NAME} in the world")
    g.page.wait_for_timeout(2500)
    if g.js("() => !!document.getElementById('smp-voice-choice')"):      # a phone's first visit: how voice should work
        r = g.js("""() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();
            return [b.left + b.width / 2, b.top + b.height / 2]; }""")
        g.page.touchscreen.tap(r[0], r[1])
        g.page.wait_for_timeout(600)
    for cmd in ("gamerule spawn_mobs false", "time set 6000", "weather clear", f"gamemode survival {NAME}", f"clear {NAME}"):
        env.con.run(cmd)
    d = Phone(g)
    wait(lambda: state(d) and state(d)["hello"], why="the car channel never came up on the phone")
    yield env, d, Finger(g)
    (STACK / "car-touch.json").write_text(json.dumps(REPORT, indent=1))
    print("\nCAR TOUCH " + json.dumps(REPORT, indent=1))
    ctx.close()


def test_a_phone_gets_in_drives_brakes_and_gets_out(scene):
    env, d, f = scene
    g = d.g
    x, z = 26000.5, 3000.5
    place(env, d, x, z, pitch=18)
    car = spawn(env, NAME, "diplomat", 4)["car"]
    wait(lambda: car_of(state(d), car) and car_of(state(d), car)["loaded"], 90, why="the car never arrived on the phone")
    g.page.wait_for_timeout(600)
    shot(d, SHOTS, "70-touch-01-at-the-car")
    hud = g.js("() => window.__smpHud || null")
    REPORT["on foot, looking at the car"] = {
        "look-at panel": (json.loads(hud).get("lookat") if hud else None),
        "controls shown": {k: bool(box(g, s)) for k, s in (("use", ".st-use"), ("attack", ".st-attack"), ("jump", ".st-jump"), ("sneak", ".st-sneak"))}}

    # get in: the Use button, once
    use = box(g, ".st-use")
    assert use, "no Use button on the phone"
    t0 = time.time()
    f.tap(use[0], use[1], ms=120)
    wait(lambda: state(d)["car"] == car and state(d)["driving"] == car, 5, why=lambda: f"one tap on Use did not seat the phone's player: {state(d)}")
    took = time.time() - t0
    g.wait_until(lambda: box(g, ".st-gas[data-name=gas]") and box(g, ".st-sneak[data-name='get out']"),
                 "the pedals say what they are, the first time", 8000)
    shot(d, SHOTS, "70-touch-02-seated")
    drive = {k: box(g, s) for k, s in (("throttle", ".st-gas"), ("brake", ".st-brake"), ("handbrake", ".st-handbrake"), ("horn", ".st-horn"),
                                        ("lights", ".st-lights"), ("car menu", ".st-carmenu"), ("sneak (get out)", ".st-sneak"),
                                        ("use (eat)", ".st-use"), ("attack", ".st-attack"), ("jump", ".st-jump"))}
    REPORT["seated at the wheel"] = {"seconds from the tap to the seat": round(took, 2),
                                     "controls shown, with their size in CSS px": {k: (None if v is None else [round(v[2]), round(v[3])]) for k, v in drive.items()},
                                     "screen": list(PHONE)}
    for k in ("throttle", "brake", "handbrake", "horn", "lights", "car menu", "sneak (get out)"):
        assert drive[k], f"no {k} control while driving on a phone: {REPORT['seated at the wheel']}"

    # throttle held 3 s
    gas, brake = drive["throttle"], drive["brake"]
    f.start(1, gas[0], gas[1])
    g.page.wait_for_timeout(3000)
    fast = car_of(state(d), car)["speed"]
    shot(d, SHOTS, "70-touch-03-throttle")
    assert fast > 6, f"3 s of the throttle button gave {fast} blocks/s: {state(d)['input']}"
    # the stick steers, with the throttle still held (two fingers): a little, then all the way
    yaw0 = car_of(state(d), car)["yaw"]
    f.start(2, 140, 280)
    f.move(2, 165, 280)
    g.page.wait_for_timeout(700)
    part = state(d)["input"]
    f.move(2, 230, 280)
    g.page.wait_for_timeout(1200)
    full = state(d)["input"]
    shot(d, SHOTS, "70-touch-04-steering")
    turned = car_of(state(d), car)["yaw"] - yaw0
    # a third finger looks around while the other two drive (the look zone), then lifts: the car is still driven
    look0 = env.con.player(d.name)["yaw"], state(d)["input"]
    f.start(3, 420, 120)
    f.move(3, 560, 120, steps=8, ms=300)
    g.page.wait_for_timeout(300)
    look1 = env.con.player(d.name)["yaw"], state(d)["input"]
    f.end(3)
    g.page.wait_for_timeout(200)
    after3 = state(d)["input"]
    f.end(2)                                                # the stick lifts, the throttle stays
    g.page.wait_for_timeout(300)
    after2 = state(d)["input"]
    f.end(1)
    g.page.wait_for_timeout(300)
    none = state(d)["input"]
    REPORT["three fingers"] = {"steering + throttle + look, before/after the drag": [look0, look1], "look finger lifted": after3,
                               "stick lifted": after2, "all lifted": none}
    three = REPORT["three fingers"]
    assert abs((look1[0] - look0[0] + 180) % 360 - 180) > 10, f"the third finger did not look around while driving: {three}"
    assert all(i["throttle"] == 1.0 and abs(i["steer"]) > 0.9 for i in (look0[1], look1[1], after3)), f"looking around let go of the car: {three}"
    assert after2["throttle"] == 1.0 and after2["steer"] == 0, f"lifting the stick: {three}"
    assert none["throttle"] == 0 and none["steer"] == 0, f"something is held with no finger down: {three}"
    REPORT["driving"] = {"speed after 3 s of throttle": round(fast, 1), "input with the stick a little right": part,
                         "input with the stick far right": full, "turned (degrees) in 1.9 s": round(turned, 1)}
    assert abs(turned) > 10, f"the stick did not steer: {REPORT['driving']}"
    # brake to a stop
    f.start(1, brake[0], brake[1])
    t0 = time.time()
    wait(lambda: abs(car_of(state(d), car)["speed"]) < 0.5, 12, why=lambda: f"the brake button did not stop the car: {car_of(state(d), car)['speed']}")
    stopped = time.time() - t0
    f.end(1)
    REPORT["driving"]["seconds of the brake button to stop"] = round(stopped, 1)
    # handbrake together with the throttle: two buttons at once
    hb = drive["handbrake"]
    f.start(1, gas[0], gas[1])
    g.page.wait_for_timeout(1500)
    f.start(2, hb[0], hb[1])
    g.page.wait_for_timeout(300)
    both = state(d)["input"]
    g.page.wait_for_timeout(900)
    f.end(2)
    f.end(1)
    REPORT["driving"]["input with throttle and handbrake held together"] = both
    # food in a hand at the wheel: Use comes back, left of the brake; eating with the throttle held (two fingers)
    assert box(g, ".st-use") is None, "Use is shown at the wheel with an empty hand (it would do nothing)"
    env.con.food(NAME, 8)
    env.con.run(f"item replace entity {NAME} weapon.mainhand with cooked_beef 4")
    wait(lambda: box(g, ".st-use"), 5, why="no Use button at the wheel with food in the hand")
    use = box(g, ".st-use")
    apart = (gas[0] - gas[2] / 2) - (use[0] + use[2] / 2)                # from Use's right edge to the throttle's left edge
    assert box(g, ".st-attack") is None and box(g, ".st-jump") is None, "attack or jump is shown at the wheel"
    assert apart > 60, f"Use sits {apart:.0f} px from the throttle: a thumb on the pedal could hit it"
    f.start(1, gas[0], gas[1])
    g.page.wait_for_timeout(700)
    v0 = car_of(state(d), car)["speed"]
    f.start(2, use[0], use[1])
    g.page.wait_for_timeout(1000)
    mid = state(d)["input"]
    shot(d, SHOTS, "70-touch-045-eating")
    wait(lambda: env.con.player(NAME)["food"] > 8, 6, why=lambda: f"holding Use with food did not feed the driver: {env.con.player(NAME)['food']}")
    f.end(2)
    v1, fed = car_of(state(d), car)["speed"], env.con.player(NAME)["food"]
    f.end(1)
    env.con.run(f"item replace entity {NAME} weapon.mainhand with air")
    wait(lambda: box(g, ".st-use") is None, 5, why="Use stayed at the wheel after the food left the hand")
    REPORT["eating at the wheel"] = {"Use button, centre and size (CSS px)": [round(v) for v in use], "px between Use and the throttle": round(apart),
                                     "food level before/after": [8, fed], "input while eating": mid, "speed before/after eating (m/s)": [round(v0, 1), round(v1, 1)]}
    assert mid["throttle"] == 1.0 and v1 > v0 and v1 > 6, f"the car did not keep driving while its driver ate: {REPORT['eating at the wheel']}"
    f.start(1, brake[0], brake[1])
    wait(lambda: abs(car_of(state(d), car)["speed"]) < 0.5, 12, why="the brake button did not stop the car after the meal")
    f.end(1)
    # horn (held), lights (tap), car menu (tap)
    fx0 = state(d)["fx"]
    horn = drive["horn"]
    f.start(1, horn[0], horn[1])
    g.page.wait_for_timeout(500)
    horn_on = car_of(state(d), car)["horn"]
    f.end(1)
    f.tap(drive["lights"][0], drive["lights"][1])
    g.page.wait_for_timeout(500)
    lights_on = car_of(state(d), car)["lights"]
    shot(d, SHOTS, "70-touch-05-lights")
    f.tap(drive["lights"][0], drive["lights"][1])
    sent0 = state(d)["sent"]
    f.tap(drive["car menu"][0], drive["car menu"][1])
    g.page.wait_for_timeout(500)
    REPORT["buttons"] = {"horn sounds while held": horn_on, "lights toggle": lights_on, "horn count before/after": [fx0["horn"], state(d)["fx"]["horn"]],
                         "car menu asked of the server (payloads sent by the tap)": state(d)["sent"] - sent0}
    assert horn_on and lights_on, f"horn or lights did nothing: {REPORT['buttons']}"
    for _ in range(3):                                      # (a menu the server opened: close it)
        if g.screens and g.screens[-1] != "-":
            g.page.keyboard.press("Escape")
            g.page.wait_for_timeout(300)
    # the camera view from "…"
    views = [state(d)["cam"]["mode"]]
    for _ in range(3):
        more = box(g, ".st-top [aria-label='More']")
        assert more, "no … button while driving"
        f.tap(more[0], more[1])
        f.tap(*item(g, "Camera view"))
        g.page.wait_for_timeout(700)
        views.append(state(d)["cam"]["mode"])
        shot(d, SHOTS, f"70-touch-06-view-{views[-1] or 'none'}")
    REPORT["views from … > Camera view"] = views
    assert set(views) >= {"seat", "chase", "front"}, f"the camera view item does not go through the three views: {views}"
    # a drag on the free part of the screen looks around (the look zone): where the server says the player looks
    def looks():
        me = env.con.player(d.name)
        return {"yaw": round(me["yaw"], 1), "pitch": round(me["pitch"], 1), "view": state(d)["cam"]["mode"]}
    before = looks()
    f.start(3, 420, 150)
    f.move(3, 540, 190, steps=12, ms=400)
    f.end(3)
    g.page.wait_for_timeout(600)
    after = looks()
    turned = abs((after["yaw"] - before["yaw"] + 180) % 360 - 180)
    REPORT["look drag while driving (120 px right, 40 px down)"] = {"before": before, "after": after, "looks around": turned > 2}
    # get out: Sneak
    sneak = box(g, ".st-sneak")
    f.tap(sneak[0], sneak[1], ms=150)
    wait(lambda: state(d)["car"] == 0, 5, why=lambda: f"Sneak did not get the phone's player out: {state(d)}")
    g.page.wait_for_timeout(600)
    shot(d, SHOTS, "70-touch-07-out")
    sc = server_car(env, car)
    REPORT["after getting out"] = {"walking controls back": {k: bool(box(g, s)) for k, s in (("use", ".st-use"), ("attack", ".st-attack"), ("jump", ".st-jump"))},
                                   "driving controls gone": not box(g, ".st-gas"), "the server's car speed": round(sc["speed"], 2),
                                   "corrections": state(d)["corrections"]}
    assert box(g, ".st-use") and not box(g, ".st-gas"), f"the controls did not go back to walking: {REPORT['after getting out']}"
