"""The same drive on three links (docs/CARS-PLAN.md § Driving client): clean, an ordinary internet link, and a bad
one. The delay sits between the gateway and Velocity (cars/lagproxy.py), so the driver and the watcher both have it.
What is measured is what the simulator's table measures: is honest driving ever corrected, how the car moves on the
watcher's screen from frame to frame, and where everybody ends up.

    SMP_CAR_LAG=1 SMP_STACK=stack-d2 SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q -s cars/test_link.py
"""
import json
import math
import time
import os

import pytest

from qol_fixtures import PLAYERS
from stack import STACK

from .carkit import car_of, get_in, get_out, place, server, server_car, smoothness, spawn, state, stop, trace_start, trace_take, wait
from .conftest import LAG

A, B = PLAYERS[0][1], PLAYERS[1][1]
MODEL = os.environ.get("SMP_CAR_MODEL", "diplomat")
REPORT: dict = {}
# name: one-way delay ms, jitter ms, chance of a stall per chunk, stall ms (a lost packet's resend on TCP)
LINKS = {
    "clean (same machine)": (0, 0, 0.0, 0),
    "ping 80 ms, jitter 10": (40, 10, 0.0, 0),
    "ping 250 ms, jitter 30, 2 % stalls of 200 ms": (125, 30, 0.02, 200),
}

pytestmark = pytest.mark.skipif(not LAG, reason="needs the delay relay: SMP_CAR_LAG=1")


@pytest.fixture(scope="module")
def scene(cars):
    env = cars
    a, b = env.player(A), env.player(B)
    for cmd in ("gamerule spawn_mobs false", "time set 6000", "weather clear", f"gamemode survival {A}", f"gamemode survival {B}"):
        env.con.run(cmd)
    for d in (a, b):
        d.close_any_screen()
        wait(lambda: state(d) and state(d)["hello"], why=f"{d.name}: the car channel never came up")
    yield env, a, b
    env.lag.set(0, 0, 0, 0)
    (STACK / "car-link.json").write_text(json.dumps(REPORT, indent=1))
    print("\nCAR LINK " + json.dumps(REPORT, indent=1))


@pytest.mark.parametrize("n,link", list(enumerate(LINKS)))
def test_the_drive_on_this_link(scene, n, link):
    env, a, b = scene
    env.lag.set(0, 0, 0, 0)
    x, z = 9000.5 + 300 * n, 3000.5
    for d in (a, b):
        if state(d)["car"]:
            get_out(d)
    place(env, a, x, z)
    place(env, b, x - 9, z + 62, yaw=-90, pitch=4)        # beside the middle of the drive: the car stays in the range the server shows it in (64 here)
    a.page.wait_for_timeout(1200)
    car = spawn(env, A, MODEL, 4)["car"]
    for d in (a, b):
        wait(lambda: car_of(state(d), car) and car_of(state(d), car)["loaded"], 60, why=f"{d.name}: no car")
    get_in(a, car, 0, env)
    env.lag.set(*LINKS[link])
    a.page.wait_for_timeout(1500)                      # the link's delay is everyone's by now
    s0, c0 = server(env), state(a)["corrections"]
    chunks0, stalls0 = env.lag.chunks, env.lag.stalls
    trace_start(a)
    trace_start(b)
    kb = a.page.keyboard
    log, t0 = [], time.time()

    def note(what):
        """One line of the drive's log: the driver's own car and pedals as their client has them, the server's car."""
        st = state(a)
        c, sv = car_of(st, car), server_car(env, car)
        log.append((round(time.time() - t0, 2), what, [round(c[k], 1) for k in ("x", "z", "speed")], st["input"],
                    [round(sv[k], 1) for k in ("x", "z", "speed")], st["driving"],
                    {k: st[k] for k in ("releases", "corrections", "tows")}))

    def hold(ms, what):
        end = time.time() + ms / 1000
        while True:
            note(what)
            left = end - time.time()
            if left <= 0:
                break
            a.page.wait_for_timeout(min(250, left * 1000))

    kb.down("w")
    hold(2000, "W")
    for key, ms in (("d", 600), ("a", 1200), ("d", 1200), ("a", 600)):      # a slalom at speed
        kb.down(key)
        hold(ms, "W+" + key.upper())
        kb.up(key)
    hold(300, "W")
    top = car_of(state(a), car)["speed"]
    marks = [("slalom done", time.time(), car_of(state(a), car))]
    kb.up("w")
    note("W released")
    try:
        stop(a, car)
    finally:
        note("after the handbrake stop")
    marks.append(("stopped", time.time(), car_of(state(a), car)))
    hold(2500, "nothing held")
    went = math.hypot(log[-1][2][0] - x, log[-1][2][1] - (z + 4))
    assert went < 150, f"the drive on '{link}' went {went:.0f} blocks (about 113 on a clean link). The log (s, held, client x z speed, client input, server x z speed, driving):\n" + "\n".join(map(str, log))
    rows_a, rows_b = trace_take(a, car), trace_take(b, car)
    env.lag.set(0, 0, 0, 0)
    a.page.wait_for_timeout(1500)
    s1 = server(env)
    end, seen, sc = car_of(state(a), car), car_of(state(b), car), server_car(env, car)
    assert seen, (f"the watcher is no longer shown the car; it ended at {[round(end[k], 1) for k in 'xz']}, the watcher stands at {[x - 9, z + 62]}; "
                  f"started at {[x, z + 4]}; {[(n, round(t - marks[0][1], 2), [round(c[k], 1) for k in ('x', 'z', 'speed', 'yaw')]) for n, t, c in marks]}; "
                  f"input now {state(a)['input']}")
    apart = max(abs(sc[k] - end[k]) for k in "xyz")
    watcher_apart = max(abs(sc[k] - seen[k]) for k in "xyz")
    REPORT[link] = {"top speed": round(top, 2), "client corrections": state(a)["corrections"] - c0,
                    "server corrected": s1["corrected"] - s0["corrected"], "server accepted": s1["accepted"] - s0["accepted"],
                    "server dropped": s1["dropped"] - s0["dropped"], "malformed": s1["malformed"],
                    "driver's own car on screen": smoothness(rows_a), "the car on the watcher's screen": smoothness(rows_b),
                    "driver and server apart at rest": apart, "watcher's picture and server apart at rest": watcher_apart,
                    "chunks through the relay": env.lag.chunks - chunks0, "stalls": env.lag.stalls - stalls0}
    get_out(a)
    # an honest driver is right whatever the link: the server re-runs their inputs, however late they come
    assert state(a)["corrections"] == c0 and s1["corrected"] == s0["corrected"], f"honest driving corrected on '{link}': {REPORT[link]}"
    assert s1["dropped"] == s0["dropped"] and s1["malformed"] == 0
    assert apart < 1e-3, f"the driver's car and the server's ended {apart} apart"
    assert watcher_apart < 0.02, f"the watcher's picture rests {watcher_apart} from the server's car"
    # the driver's own car never feels the link: it is their own simulation
    own = REPORT[link]["driver's own car on screen"]["largest velocity change in a frame (m/s)"]
    clean = REPORT.get("clean (same machine)", {}).get("driver's own car on screen", {}).get("largest velocity change in a frame (m/s)")
    if clean is not None and n > 0:
        assert own <= clean * 1.5 + 0.5, f"the driver's own car moved less smoothly on '{link}': {own} against {clean} on the clean link"


def test_a_dead_line_for_five_seconds_with_the_pedal_down(scene):
    """The line goes dead for 5 s at speed with W held all the way through. The server stands in, takes the car and
    brakes it; when the line is back the driver's client takes the server's car as it is now (one correction, the
    held pedal drove nothing meanwhile: no replay of the stall), and the same held pedal then drives on from there."""
    env, a, b = scene
    env.lag.set(0, 0, 0, 0)
    x, z = 9000.5 + 300 * 7, 3000.5
    for d in (a, b):
        if state(d)["car"]:
            get_out(d)
    place(env, a, x, z)
    place(env, b, x - 9, z + 62, yaw=-90, pitch=4)
    a.page.wait_for_timeout(1200)
    car = spawn(env, A, MODEL, 4)["car"]
    wait(lambda: car_of(state(a), car) and car_of(state(a), car)["loaded"], 60, why="no car")
    get_in(a, car, 0, env)
    kb, log, t0 = a.page.keyboard, [], time.time()

    def note(what):
        st = state(a)
        c, sv = car_of(st, car), server_car(env, car)
        log.append((round(time.time() - t0, 2), what, [round(c[k], 1) for k in ("x", "z", "speed")],
                    [round(sv[k], 1) for k in ("x", "z", "speed")], st["driving"], {k: st[k] for k in ("releases", "corrections", "moved", "confirmed", "tows")}))
        return c, sv

    def hold(ms, what):
        end = time.time() + ms / 1000
        while time.time() < end:
            note(what)
            a.page.wait_for_timeout(250)
        return note(what)

    c0, m0 = state(a)["corrections"], state(a)["moved"]
    kb.down("w")
    try:
        before, sv_before = hold(3000, "W")
        env.lag.set(0, 0, 1.0, 5000)                       # every chunk now waits 5 s: nothing arrives either way
        a.page.wait_for_timeout(200)
        env.lag.set(0, 0, 0, 0)                            # (what is already held stays held; the queue behind it too)
        hold(4500, "W, dead line")
        mid, sv_mid = note("W, dead line, 4.7 s in")       # (the console is not on the dead line: the server's car is true)
        hold(2500, "W, line back")
        after, sv_after = hold(2500, "W, driving on")
    finally:
        kb.up("w")
    stop(a, car)
    a.page.wait_for_timeout(1500)
    end, sc = car_of(state(a), car), server_car(env, car)
    apart = max(abs(sc[k] - end[k]) for k in "xyz")
    text = "\n".join(map(str, log))
    moved = state(a)["moved"] - m0                          # (read while still at the wheel: the count is the drive's)
    REPORT["a dead line for 5 s with W held"] = {
        "speed when the line died": round(before["speed"], 1),
        "the server's car 4.7 s into the dead line (speed, blocks past where the line died)": [round(sv_mid["speed"], 2), round(sv_mid["z"] - sv_before["z"], 1)],
        "the driver's own picture then (speed, blocks past)": [round(mid["speed"], 2), round(mid["z"] - before["z"], 1)],
        "corrections received": state(a)["corrections"] - c0, "corrections that moved the picture": moved,
        "furthest behind the server's car once the line is back (blocks)": None, "driving again (speed 2.5 s after)": round(after["speed"], 1),
        "driver and server apart at rest": apart, "log": log}
    get_out(a)
    assert sv_mid["speed"] < 0.5, f"the server did not park the silent car within 4.7 s: {sv_mid['speed']} m/s\n{text}"
    assert sv_mid["z"] - sv_before["z"] < 110, f"the silent car ran {sv_mid['z'] - sv_before['z']:.0f} blocks on\n{text}"
    # the driver's picture does not run on with a pedal the server no longer hears: after the first second of the
    # dead line it stays within 5 blocks of the server's car
    t_dead = next(r[0] for r in log if r[1].startswith("W, dead line"))
    ahead = max(abs(r[2][1] - r[3][1]) for r in log if r[1].startswith("W, dead line") and r[0] - t_dead >= 1.0)
    REPORT["a dead line for 5 s with W held"]["the picture's furthest from the server's car after the first second (blocks)"] = round(ahead, 1)
    assert moved == 1, f"{moved} corrections moved the picture, not the one takeover\n{text}"
    # once the line is back the car is never shown BEHIND where the server parked it (it was: at full speed)
    behind = max((r[3][1] - r[2][1] for r in log if r[1] in ("W, line back", "W, driving on")), default=0)
    REPORT["a dead line for 5 s with W held"]["furthest behind the server's car once the line is back (blocks)"] = round(behind, 1)
    assert behind <= 3.0, f"after the line came back the picture was {behind:.1f} blocks behind the server's car\n{text}"
    assert after["speed"] > 3 and state(a)["driving"] in (car, 0), f"the held pedal did not drive on after the line came back\n{text}"
    assert abs(sv_after["z"] - after["z"]) < 3, f"driving on, the driver and the server are {abs(sv_after['z'] - after['z']):.1f} blocks apart\n{text}"
    assert apart < 1e-3, f"at rest the driver's car and the server's are {apart} apart\n{text}"
    assert ahead <= 5, f"during the dead line the driver's picture was {ahead:.1f} blocks from the server's car\n{text}"


def test_a_hiccup_of_300_ms_shows_nothing(scene):
    """The line holds everything for 0.3 s at speed, pedal down: no correction, and the driver's own car moves from
    frame to frame as it does on a clean line."""
    env, a, b = scene
    env.lag.set(0, 0, 0, 0)
    x, z = 9000.5 + 300 * 8, 3000.5
    for d in (a, b):
        if state(d)["car"]:
            get_out(d)
    place(env, a, x, z)
    place(env, b, x - 9, z + 62, yaw=-90, pitch=4)
    a.page.wait_for_timeout(1200)
    car = spawn(env, A, MODEL, 4)["car"]
    wait(lambda: car_of(state(a), car) and car_of(state(a), car)["loaded"], 60, why="no car")
    get_in(a, car, 0, env)
    kb = a.page.keyboard
    c0, s0 = state(a)["corrections"], server(env)
    kb.down("w")
    try:
        a.page.wait_for_timeout(2500)
        trace_start(a)
        a.page.wait_for_timeout(1000)
        clean = smoothness(trace_take(a, car))
        trace_start(a)
        env.lag.set(0, 0, 1.0, 300)
        a.page.wait_for_timeout(120)
        env.lag.set(0, 0, 0, 0)
        a.page.wait_for_timeout(1400)
        hiccup = smoothness(trace_take(a, car))
    finally:
        kb.up("w")
    stop(a, car)
    a.page.wait_for_timeout(1000)
    s1 = server(env)
    end, sc = car_of(state(a), car), server_car(env, car)
    apart = max(abs(sc[k] - end[k]) for k in "xyz")
    REPORT["a hiccup of 300 ms with W held"] = {"client corrections": state(a)["corrections"] - c0, "server corrected": s1["corrected"] - s0["corrected"],
                                                "driver's own car, the second before": clean, "through the hiccup": hiccup, "apart at rest": apart}
    get_out(a)
    key = "largest velocity change in a frame (m/s)"
    assert state(a)["corrections"] == c0 and s1["corrected"] == s0["corrected"], f"a 300 ms hiccup was corrected: {REPORT['a hiccup of 300 ms with W held']}"
    assert hiccup[key] <= clean[key] * 1.5 + 0.5, f"the hiccup showed on the driver's own car: {hiccup[key]} against {clean[key]}"
    assert apart < 1e-3, f"at rest the driver's car and the server's are {apart} apart"
