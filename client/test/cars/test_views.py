"""The driver sees their own character at the wheel in the outside views, as in vanilla third person; in first
person only their arms (docs/CARS-PLAN.md § Driving client). Pictures of each view for a closed car and an open one,
and for a passenger's own outside view.

    SMP_STACK=stack-d2 SMP_GPU=1 SMP_SITE=... SMP_CAR_SHOTS=<private folder> .venv/bin/python -m pytest -q -s cars/test_views.py
"""
import json
import os
from pathlib import Path

import pytest

from qol_fixtures import PLAYERS
from stack import STACK

from .carkit import ask, car_of, clicks, get_in, get_out, place, shot, spawn, state, to_door, wait

SHOTS = Path(os.environ.get("SMP_CAR_SHOTS", ""))
A, B = PLAYERS[0][1], PLAYERS[1][1]
REPORT: dict = {}
SPOT = iter(range(100))


@pytest.fixture(scope="module")
def scene(cars):
    env = cars
    a, b = env.player(A), env.player(B)
    for cmd in ("gamerule spawn_mobs false", "time set 6000", "weather clear", f"gamemode survival {A}", f"gamemode survival {B}"):
        env.con.run(cmd)
    for d in (a, b):
        d.close_any_screen()
        wait(lambda: state(d) and state(d)["hello"], why="the car channel never came up")
    yield env, a, b
    (STACK / "car-views.json").write_text(json.dumps(REPORT, indent=1))
    print("\nCAR VIEWS " + json.dumps(REPORT, indent=1))


def views(d, tag: str) -> dict:
    """F5 through the outside views and back, a picture and the camera's and the body's numbers in each."""
    got = {}
    for want in ("chase", "front"):
        d.key("F5")
        wait(lambda: state(d)["cam"]["mode"] == want, why=lambda: f"no {want} view: {state(d)['cam']}")
        d.page.wait_for_timeout(700)
        shot(d, SHOTS, f"views-{tag}-{want}")
        st = state(d)
        got[want] = {"camera": {k: st["cam"][k] for k in ("distance", "height", "yawOff")}, "own body": st.get("self")}
        # the camera's own player is drawn, whole, on the seat
        assert st["self"]["drawn"] and not st["self"]["armsOnly"], f"{d.name}'s own character is not drawn in the {want} view: {st['self']}"
        assert st["self"]["offSeat"] < 1e-3, f"{d.name}'s character is not on its seat in the {want} view: {st['self']}"
    d.key("F5")
    wait(lambda: state(d)["cam"]["mode"] == "seat", why="not back in the seat's view")
    d.page.wait_for_timeout(400)
    shot(d, SHOTS, f"views-{tag}-seat")
    got["seat"] = state(d).get("self")
    return got


@pytest.mark.parametrize("model", ["diplomat", "quad"])
def test_the_driver_sees_themself_in_the_outside_views(scene, model):
    env, a, b = scene
    x, z = 14000.5 + 200 * next(SPOT), 3000.5
    place(env, a, x, z, pitch=18)
    place(env, b, x + 4, z + 2, yaw=60, pitch=10)
    car = spawn(env, A, model, 4)["car"]
    wait(lambda: car_of(state(a), car) and car_of(state(a), car)["loaded"], 60, why="the car never arrived")
    get_in(a, car, 0, env)
    a.page.wait_for_timeout(600)
    shot(b, SHOTS, f"views-{model}-driver-watcher")
    REPORT[f"{model}: driver"] = got = views(a, f"{model}-driver")
    if model == "diplomat":                               # a passenger's own outside views (the seat beside the driver)
        place(env, b, x + 2.3, z + 5.4, yaw=90, pitch=12)
        get_in(b, car, None, env)
        b.page.wait_for_timeout(600)
        REPORT[f"{model}: passenger"] = views(b, f"{model}-passenger")
        get_out(b)
    # in first person the driver has their arms alone (on the wheel), the passenger nothing of themself
    assert got["seat"]["armsOnly"], f"first person shows more than the arms: {got['seat']}"
    get_out(a)


@pytest.mark.parametrize("model", ["diplomat", "thunderclap"])
def test_pictures_of_the_chase_view_at_three_angles(scene, model):
    """For choosing the chase camera's angle: 8, 10 and 14 degrees down, a closed car's driver through the rear window."""
    env, a, b = scene
    x, z = 14000.5 + 200 * next(SPOT), 3000.5
    place(env, a, x, z, pitch=18)
    car = spawn(env, A, model, 4)["car"]
    wait(lambda: car_of(state(a), car) and car_of(state(a), car)["loaded"], 60, why="the car never arrived")
    get_in(a, car, 0, env)
    a.key("F5")
    wait(lambda: state(a)["cam"]["mode"] == "chase", why="no chase view")
    for pitch in (8, 10, 14):
        ask(a, f"pitch {pitch}")
        a.page.wait_for_timeout(700)
        shot(a, SHOTS, f"views-{model}-chase-pitch-{pitch}")
        REPORT[f"{model}: chase at {pitch}"] = {k: round(state(a)["cam"][k], 2) for k in ("distance", "height")}
    a.key("F5")
    a.key("F5")
    get_out(a)


def test_a_second_player_clicks_the_door_beside_a_seated_driver_many_times(scene):
    """One click by the driver's door with the driver in their seat, twelve times over: every one must seat the
    second player (the nearest free seat). A miss keeps the picture and what the server saw of the click."""
    env, a, b = scene
    x, z = 14000.5 + 200 * next(SPOT), 3000.5
    place(env, a, x, z, pitch=18)
    place(env, b, x + 4, z + 2, yaw=60, pitch=10)
    car = spawn(env, A, "diplomat", 4)["car"]
    for d in (a, b):
        wait(lambda: car_of(state(d), car) and car_of(state(d), car)["loaded"], 60, why="the car never arrived")
    get_in(a, car, 0, env)
    rows, missed = [], []
    for i in range(12):
        place(env, b, x + 2.3, z + 5.4, yaw=90, pitch=12)
        b.grab()
        hud = b.g.js("() => window.__smpHud || null")
        looking = json.loads(hud).get("lookat") if hud else None
        clicks(env)
        b.use()
        try:
            wait(lambda: state(b)["car"] == car, 3.0, why="not seated")
            rows.append({"try": i, "seat": state(b)["seat"], "looking at": (looking or {}).get("title")})
            get_out(b)
        except AssertionError:
            shot(b, SHOTS, f"fail-door-click-{i}")
            missed.append({"try": i, "looking at": looking, "the server saw": clicks(env), "mouse captured": b.locked()})
    REPORT["door clicks beside a seated driver"] = {"seated": len(rows), "missed": missed, "rows": rows}
    get_out(a)
    assert not missed, f"{len(missed)} of 12 clicks seated nobody: {missed}"


def test_riders_eat_in_their_seats_and_the_panel_names_nothing_of_their_own_car(scene):
    """Seated, a right-click is the held item's: the driver and a passenger each eat (a golden apple: edible on a
    full stomach), and neither gets out, changes seat or is told about the car they sit in by the look-at panel."""
    env, a, b = scene
    x, z = 14000.5 + 200 * next(SPOT), 3000.5
    place(env, a, x, z, pitch=18)
    place(env, b, x + 4, z + 2, yaw=60, pitch=10)
    car = spawn(env, A, "diplomat", 4)["car"]
    for d in (a, b):
        wait(lambda: car_of(state(d), car) and car_of(state(d), car)["loaded"], 60, why="the car never arrived")
    get_in(a, car, 0, env)
    to_door(env, b, car, 1)
    b.page.wait_for_timeout(500)
    named = (json.loads(b.g.js("() => window.__smpHud || null")).get("lookat") or {}).get("title", "")
    assert named, "from outside the look-at panel does not name the car"
    get_in(b, car, 1, env)
    got = {"the car's name on the panel from outside": named}
    for d, name in ((a, A), (b, B)):
        env.con.run(f"effect clear {name}")
        env.con.run(f"item replace entity {name} weapon.mainhand with golden_apple 2")
        d.page.wait_for_timeout(600)
        seat, panels = state(d)["seat"], []
        for pitch in (0, 35, 70):                          # ahead, at the dashboard or the seat in front, at the floor
            ask(d, f"pitch {pitch}")
            d.page.wait_for_timeout(400)
            hud = d.g.js("() => window.__smpHud || null")
            panels.append((json.loads(hud).get("lookat") or {}).get("title", "") if hud else "")
        ask(d, "pitch 10")
        d.grab()
        clicks(env)
        d.page.mouse.down(button="right")
        d.page.wait_for_timeout(2300)                      # (eating takes 1.6 s)
        d.page.mouse.up(button="right")
        d.page.wait_for_timeout(500)
        left = env.con.run(f"data get entity {name} SelectedItem.count", expect=r"entity data: (\d+)|no elements")
        left = left.group(1) or "0"
        st = state(d)
        got[name] = {"seat": st["seat"], "look-at panel at three pitches": panels, "apples left of 2": left,
                     "clicks on the car the server saw": clicks(env)}
        shot(d, SHOTS, f"views-eating-{'driver' if d is a else 'passenger'}")
        assert st["car"] == car and st["seat"] == seat, f"{name} ate and is now {st['car']}/{st['seat']}"
        assert left == "1", f"{name} held use for 2.3 s with a golden apple and has {left} of 2 left"
        assert named not in panels, f"{name}, seated, is shown their own car by the look-at panel: {panels}"   # (the ground through the floor is fine)
    REPORT["eating in a seat"] = got
    get_out(b)
    get_out(a)


LAUNCH = [c["id"] for c in json.loads((Path(__file__).resolve().parents[2] / "cars.json").read_text())["launch"]]

PLAYED_BEFORE: list = []


@pytest.mark.parametrize("model", LAUNCH)
def test_pictures_of_what_the_driver_sees_at_rest_and_on_full_lock(scene, model):
    """The seat's view as a player has it (the game's own FOV, 70; looking where the car points), every launch car:
    standing, and with the wheel held hard right. For eyes: how much of the picture the arms, the wheel and the
    pillars take."""
    env, a, b = scene
    if not PLAYED_BEFORE:
        # a new browser profile is a first-time player: vanilla's "Look around" / "Move" toasts would sit in every
        # picture. These are for judging arms and pillars, so this profile has played before (its options say so) and
        # the game is loaded again with them. Nothing in the client changes: a first-time player still gets the toasts.
        g = a.g
        done = g.page.evaluate("""() => { let n = 0; for (let i = 0; i < localStorage.length; i++) { const k = localStorage.key(i);
            if (!k.startsWith('mc:') || !k.endsWith('options.txt')) continue;
            const t = localStorage.getItem(k).split('\\n').filter(l => !l.startsWith('tutorialStep:'));
            while (t.length && t[t.length - 1] === '') t.pop();
            localStorage.setItem(k, t.join('\\n') + '\\ntutorialStep:none\\n'); n++; } return n; }""")
        assert done == 1, f"the client's options were not found in this profile ({done})"
        g.in_world = False
        g.open()
        g.wait_until(lambda: g.in_world, f"{A} being in the world again")
        a.page.wait_for_timeout(2500)
        a.close_any_screen()
        wait(lambda: state(a) and state(a)["hello"], why=f"{A}: the car channel never came back")
        PLAYED_BEFORE.append(True)
    env.con.run(f"clear {A}")
    x, z = 14000.5 + 200 * next(SPOT), 3000.5
    place(env, a, x, z, pitch=18)
    car = spawn(env, A, model, 6)["car"]
    wait(lambda: car_of(state(a), car) and car_of(state(a), car)["loaded"], 90, why="the car never arrived")
    get_in(a, car, 0, env)
    wait(lambda: state(a)["cam"]["mode"] == "seat", 3, why=lambda: f"not the seat's view: {state(a)['cam']}")
    ask(a, "pitch 0")
    a.page.wait_for_timeout(4200)                           # (vanilla's "Press … to dismount" line has faded)
    shot(a, SHOTS, f"80-driver-view-{model}-rest")
    fov = a.g.js("() => (window.__smpHud ? JSON.parse(window.__smpHud).fov : null)")
    a.page.keyboard.down("d")
    try:
        a.page.wait_for_timeout(1600)
        lock = car_of(state(a), car)["wheelSteer"]
        shot(a, SHOTS, f"80-driver-view-{model}-lock")
    finally:
        a.page.keyboard.up("d")
    REPORT[f"{model}: the driver's view"] = {"fov": fov, "front wheels drawn at (degrees) on full lock": [w for w in lock if w is not None],
                                           "own body": state(a).get("self")}
    get_out(a)
