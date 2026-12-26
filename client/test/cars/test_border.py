"""The world border with the real client at the wheel (owner 12-24: cars drove past it): flat out into it, neither the
server's car nor the one the client draws (its prediction) ever has any of its body past the border; and a border that
closes in on a driven car takes it along, its driver still at the wheel. The season's rules and the test plot's.

    SMP_STACK=stack-rfc SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q -s cars/test_border.py
"""
import math
import time

import pytest

from qol.test_test_plot import plot
from qol_fixtures import GROUND, PLAYERS

from .carkit import car_of, hands_off, place, state, trace_start, trace_take, wait

A, B = PLAYERS[0][1], PLAYERS[1][1]
RUN = 150                                                    # blocks of run-up
SITES = iter(range(1, 50))


@pytest.fixture
def road(cars):
    env = cars
    a = env.player(A)
    for cmd in ("gamerule spawn_mobs false", "time set 6000", "weather clear", f"gamemode survival {A}"):
        env.con.run(cmd)
    a.close_any_screen()
    wait(lambda: state(a) and state(a)["hello"], why="the car channel never came up")
    try:
        yield env, a, 9000.5 + 600 * next(SITES), -4000.5
    finally:
        hands_off(a)
        env.con.run(f"ride {A} dismount")
        env.con.run("worldborder center 0 0")
        env.con.run("worldborder set 59999968")
        env.con.test("reset", "garage")


def entry(env, cid):
    return next(c for c in env.con.test("state", "garage")["cars"] if c["id"] == cid)


def nose(body, x, yaw_deg):
    """The farthest +x of a body box about the centre of mass at x, heading yaw (Minecraft's: -90 = +x)."""
    cx, cy, cz, hx, hy, hz = body
    r = math.radians(yaw_deg)
    fx, lx = -math.sin(r), math.cos(r)                       # the car's forward and left, along x
    return max(x + fx * (cz + s * hz) + lx * (cx + t * hx) for s in (-1, 1) for t in (-1, 1))


def at_the_wheel(env, a, x, z, model):
    place(env, a, x, z + 3.5, yaw=180, pitch=30)             # (first: a car needs its land loaded)
    a.page.wait_for_timeout(1500)
    cid = env.con.test("state", "garage-spawn", A, model, x, GROUND, z)["id"]
    net = entry(env, cid)["net"]
    wait(lambda: car_of(state(a), net) and car_of(state(a), net)["loaded"], 60, why="the car's files never arrived")
    a.grab()
    env.con.test("state", "garage-seat", A, cid, 0)          # (getting in by a click: test_get_in.py)
    wait(lambda: state(a)["driving"] == net, why=lambda: f"no wheel: {state(a)}")
    return cid, net


@pytest.mark.parametrize("model,on_plot", [("diplomat", True), ("vandal", False), ("quad", False)])
def test_flat_out_into_the_border_neither_side_passes_it(road, model, on_plot):
    env, a, x, z = road
    import contextlib
    with (plot(env) if on_plot else contextlib.nullcontext()):
        cid, net = at_the_wheel(env, a, x, z, model)
        body = entry(env, cid)["body"]
        edge = x + RUN + 0.37                                # (a border through the middle of a block)
        env.con.run(f"worldborder center {edge - 500} {z}")
        env.con.run("worldborder set 1000")
        mark, before = env.con.mark, state(a)["corrections"]
        trace_start(a)
        a.page.keyboard.down("w")
        server_worst, top, t0, still = -1e9, 0, time.time(), None
        while time.time() - t0 < 60:
            c = entry(env, cid)
            yaw = car_of(state(a), net)["yaw"]
            server_worst = max(server_worst, nose(body, c["lx"], yaw) - edge)
            top = max(top, c["speed"])
            if c["lx"] > edge - 12 and c["speed"] < 0.3:
                still = still or time.time()
                if time.time() - still > 3:                  # (3 s of full throttle against it)
                    break
            else:
                still = None
        a.page.keyboard.up("w")
        rows = trace_take(a, net)
        client_worst = max(nose(body, r[2], r[5]) for r in rows) - edge
        print(f"BORDER {model}{' (test plot)' if on_plot else ''}: top {top:.1f} m/s, past the border at most: server {server_worst:+.3f}, "
              f"client {client_worst:+.3f} over {len(rows)} frames, {state(a)['corrections'] - before} corrections")
        assert still, f"it never came to a stop at the border: {entry(env, cid)}"
        assert top > 10, f"at speed: {top:.1f} m/s"
        assert server_worst < 0.05, f"the server's car went {server_worst:.3f} past the border"
        assert client_worst < 0.05, f"the client's car went {client_worst:.3f} past the border"
        assert server_worst > -1.0, "it stopped at the border, not before it"
        log = env.con.logs("SMPCAR", mark)
        assert not [e for e in log if e["event"] in ("border-in", "given-back")], "driving into it is no reason to move or take the car"
        assert state(a)["driving"] == net


def test_a_border_closing_in_takes_a_driven_car_along(road):
    env, a, x, z = road
    cid, net = at_the_wheel(env, a, x, z, "diplomat")
    env.con.run(f"worldborder center {x - 40} {z}")
    env.con.run("worldborder set 100")                       # its +x side 10 blocks ahead
    time.sleep(1)
    mark, health, y0 = env.con.mark, entry(env, cid)["health"], entry(env, cid)["ly"]
    env.con.run("worldborder set 66")                        # jumps to 9 blocks behind the car's middle
    wait(lambda: [e for e in env.con.logs("SMPCAR", mark) if e["event"] == "border-in"], 5, why="never put back inside")
    time.sleep(1.5)
    c, edge = entry(env, cid), x - 7
    assert nose(c["body"], c["lx"], -90) < edge + 0.05, c
    assert c["riders"][0] == A and state(a)["driving"] == net, "the driver came along"
    assert c["health"] == health and abs(c["ly"] - y0) < 0.3, f"not hurt, not thrown: {c}"
    seen = car_of(state(a), net)
    assert abs(seen["x"] - c["lx"]) < 0.3 and abs(seen["z"] - c["lz"]) < 0.3, f"the client drew it elsewhere: {seen} / {c}"
    a.page.keyboard.down("s")                                # and it still drives (away from the border)
    wait(lambda: entry(env, cid)["lx"] < c["lx"] - 3, 10, why="it doesn't drive any more")
    a.page.keyboard.up("s")
    assert entry(env, cid)["state"] == "PLACED"
