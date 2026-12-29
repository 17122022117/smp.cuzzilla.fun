"""Cars: a driver never loses the wheel because their client lost (or never had) the car (docs/CARS-PLAN.md § Netcode,
"A driver the client did not know the car of"). Racing's e2e (2026-12-23) seated a player in a car placed ~1100 blocks
away in the same tick it teleported them there: the S_DRIVE went out before Paper tracked the car for them, their client
dropped it (a car it did not know), and they sat at the wheel with no wheel while the server kept them as the driver.

Same stack and helpers as test_cars.py (imported). The driver's client is CarBot, which takes S_DRIVE only for a car it
was shown (as the browser's CarClient does).
"""
import math
import time

from qol_fixtures import GROUND

from .test_cars import A, C, X, Z, bot, car, cars, seat_in, wait   # noqa: F401 (cars: the fixture)

FX, FZ = X + 1500, Z                   # far away: no chunk of it is near anyone


def _far(q):
    q.con.run(f"forceload add {FX - 48} {FZ - 48} {FX + 48} {FZ + 48}")
    q.scene.clear_area(FX, FZ, r=40, h=14)


def _gone_far(q):
    q.con.run(f"forceload remove {FX - 48} {FZ - 48} {FX + 48} {FZ + 48}")


def _drives_on(q, cid, what):
    """Flat out for 3.5 s (the calm acceleration needs about 3) from a standstill (or near one): the server's car goes with the pedal."""
    a = car(q, cid)
    bot(q, C, "drive", 1, 0, 0)
    time.sleep(3.5)
    b = car(q, cid)
    bot(q, C, "drive", 0, 0, 1)
    way = math.hypot(b["x"] - a["x"], b["z"] - a["z"])
    print(f"{what}: {way:.1f} blocks in 3.5 s, {b['speed']:.1f} m/s; bot {bot(q, C)}")
    assert way > 10, f"{what}: the pedal moved the car {way:.1f} blocks in 3.5 s"
    wait(lambda: car(q, cid)["speed"] < 0.3, f"{what}: the car stops", timeout=10, step=0.05)
    bot(q, C, "drive", 0, 0, 0)                          # (a brake held at a standstill is reverse)
    time.sleep(0.5)


def test_a_driver_seated_in_a_car_placed_far_away_gets_the_wheel(cars):
    """The racing case: a car built far from the player, the player taken to it and seated in one tick."""
    q = cars
    _far(q)
    try:
        cid = q.con.test("state", "garage-spawn", A, "cagouille", FX, GROUND, FZ)["id"]
        bot(q, C, "on")
        time.sleep(0.5)
        q.con.test("state", "garage-seat", C, cid, 0)
        wait(lambda: car(q, cid)["riders"][0] == C, "C at the wheel on the server")
        try:
            wait(lambda: bot(q, C)["driving"], "C's client has the wheel", timeout=8)
        except AssertionError:
            raise AssertionError(f"seated, no wheel: the client heard {bot(q, C)['got']}")
        _drives_on(q, cid, "far car")
    finally:
        bot(q, C, "out")
        _gone_far(q)


def test_a_driver_whose_car_jumps_far_keeps_the_wheel(cars):
    """A seated driver taken ~1500 blocks with the car in one jump (Paper untracks and tracks again around such a move):
    the client is never told the car is gone (no S_REMOVE to its own riders), keeps the wheel and drives on."""
    q = cars
    _far(q)
    try:
        cid = q.con.test("state", "garage-spawn", A, "cagouille", X + 2, GROUND, Z)["id"]
        seat_in(q, C, cid)
        _drives_on(q, cid, "before the jump")
        removes = bot(q, C)["removes"]
        q.con.test("state", "garage-jump", cid, FX, GROUND + 0.05, FZ)
        wait(lambda: abs(car(q, cid)["x"] - FX) < 20, "the car far away")
        wait(lambda: abs(q.con.player(C)["x"] - FX) < 20, "C with it")
        time.sleep(1.5)                                      # (Paper's tracking catches up within a few ticks)
        heard = bot(q, C)
        assert car(q, cid)["riders"][0] == C, "C still at the wheel on the server"
        assert heard["driving"], f"C's client lost the wheel: it heard {heard['got']}"
        assert heard["removes"] == removes, f"no S_REMOVE to the car's own driver: {heard['got']}"
        _drives_on(q, cid, "after the jump")
    finally:
        bot(q, C, "out")
        _gone_far(q)


def _watched(q, net):
    row = next(r for r in q.con.test("state", "cars")["cars"] if r["car"] == net)
    return row["watchedBy"], row["serverWatchedBy"]


def test_a_driver_taken_to_another_world_leaves_the_car_and_no_watcher_is_left(cars):
    """The riders-never-unwatched rule ends where the ride does: a seated driver teleported to the nether is put out of
    the seat (vanilla), the car rolls on with nobody at the wheel, and neither CarNet nor the netcode still counts
    them as a watcher of it; back beside the car, they see it again."""
    q = cars
    cid = q.con.test("state", "garage-spawn", A, "cagouille", X + 2, GROUND, Z)["id"]
    seat_in(q, C, cid)
    net = car(q, cid)["net"]
    assert C in _watched(q, net)[0] and C in _watched(q, net)[1], _watched(q, net)
    bot(q, C, "drive", 1, 0, 0)
    time.sleep(1.5)
    q.con.run(f"execute in minecraft:the_nether run tp {C} 20.5 70 20.5")
    wait(lambda: q.con.player(C)["world"].endswith("_nether"), "C in the nether")
    wait(lambda: car(q, cid)["riders"][0] == "", "C out of the seat (vanilla puts a rider out on a world change)")
    seen = []

    def left_behind():
        w = _watched(q, net)
        seen.append((round(time.time() - t0, 2), w))
        return C not in w[0] and C not in w[1]
    t0 = time.time()
    try:
        wait(left_behind, "no watcher left behind", timeout=5)
    except AssertionError:
        raise AssertionError(f"C is still counted as a watcher: {seen[::3]}; C {q.con.player(C)}") from None
    wait(lambda: not bot(q, C)["driving"], "C's client let go of the wheel")
    wait(lambda: car(q, cid)["speed"] < 0.3, "the car stops by itself", timeout=15, step=0.1)
    c = car(q, cid)
    q.con.run(f"execute in minecraft:overworld run tp {C} {c['x']:.2f} {GROUND} {c['z'] + 3:.2f}")
    wait(lambda: C in _watched(q, net)[0] and C in _watched(q, net)[1], f"back beside it, C sees it again: {_watched(q, net)}")
    bot(q, C, "drive", 0, 0, 0)
