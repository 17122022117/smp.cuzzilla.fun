"""Cars: someone dies in a moving car (docs/CARS-PLAN.md § Survival). A passenger killed at speed (fall damage, a bullet
from outside an open car) and a driver shot by their own passenger: the seat is free at once, nobody rides on as a
ghost, the car goes on for whoever still drives it (or brakes as with no driver), what the dead carried is in their
grave where they died (the server's usual rule), they respawn on foot, and no car or car item is made or lost. The
driver's own dying at speed by /kill is test_cars.py's
test_a_driver_who_dies_at_speed_leaves_a_car_that_brakes_and_keeps_their_things_where_they_died.

Same stack and helpers as test_cars.py and test_cars_seats_guns.py (imported). Only an open car's riders can be shot
(a closed car takes the round: test_a_bullet_from_outside_hurts_the_car_and_not_who_sits_in_it), so the bullets here go
at a convertible. Shots go through `state gun-at`: the shooter turned to the victim and their SHOOT, in one tick.
"""
import time

from .test_cars import A, B, C, X, Z, _flat_out, _stop, bot, car, cars, held_car, msgs, seat_in, wait   # noqa: F401
from .test_cars_seats_guns import arm, gun_log, side_of, spawn

EMERALDS = 7


def _carry(q, who):
    q.scene.give(who, "emerald", EMERALDS)
    wait(lambda: any(it["type"] == "emerald" for it in q.con.inv(who)["slots"].values()), f"{who} carries emeralds")


def _seat_empties(q, cid, seat, who, t0):
    """Seconds from t0 until `who` is out of `seat` on the server, and the car then."""
    while time.time() - t0 < 10:
        c = car(q, cid)
        if c["riders"][seat] != who:
            return time.time() - t0, c
        time.sleep(0.03)
    raise AssertionError(f"the dead {who} still sits in seat {seat}: {car(q, cid)['riders']}")


def _grave_where_they_died(q, mark, who, at, end):
    made = wait(lambda: [g for g in q.con.logs("SMPGRAVE", mark) if g.get("event") == "created" and g.get("owner") == who],
                f"{who}'s grave")
    assert len(made) == 1, made
    g = next(g for g in q.con.test("state", "graves") if g["owner"] == who)
    lo, hi = min(at["x"], end["x"]) - 8, max(at["x"], end["x"]) + 1
    assert lo <= g["x"] <= hi and abs(g["z"] - at["z"]) <= 3, f"{who}'s grave is on the road where they died: {g}, the car {at['x']:.0f}..{end['x']:.0f}"
    assert g["stacks"] >= 1, g
    return g


def _respawn_on_foot(q, cid, seat, who):
    assert q.con.player(who).get("dead"), f"{who} is on the death screen"
    q.con.test("state", "garage-respawn", who)
    wait(lambda: not q.con.player(who).get("dead"), f"{who} respawned")
    time.sleep(1.0)
    assert q.con.player(who)["vehicle"] is None, f"{who} respawned on foot"
    assert car(q, cid)["riders"][seat] != who, f"and not back in seat {seat}"
    assert not any(it["type"] == "emerald" for it in q.con.inv(who)["slots"].values()), "without what is in the grave"


def _no_dupe(q, cid):
    cars_ = [c for c in q.con.test("state", "garage")["cars"] if c["id"] == cid]
    assert len(cars_) == 1 and cars_[0]["state"] == "PLACED", cars_
    for n in (A, B, C):
        assert held_car(q, n) == {}, f"no car item appeared with {n}: {held_car(q, n)}"
    assert car(q, cid)["trunk"] == 0, "nothing of theirs went into the car"


def _drives_on(q, cid, what):
    """The driver's pedal still down: over 1.5 s the car keeps (near) its speed and the driver keeps the wheel."""
    a = car(q, cid)
    time.sleep(1.5)
    b = car(q, cid)
    assert b["riders"][0] == A and bot(q, A)["driving"], f"{what}: the driver still drives"
    assert b["speed"] > a["speed"] - 1.5 and b["speed"] > 12, f"{what}: it went on at speed: {a['speed']:.1f} -> {b['speed']:.1f} m/s"
    return b


def test_a_passenger_who_dies_at_speed_frees_the_seat_and_the_car_drives_on(cars):
    q = cars
    cid = spawn(q)
    seat_in(q, A, cid, 0)
    seat_in(q, B, cid, 1)
    _carry(q, B)
    mark = q.con.mark
    _flat_out(q, A, cid)
    q.con.run(f"damage {B} 1000 minecraft:fall")
    noticed, at = _seat_empties(q, cid, 1, B, time.time())
    print(f"PASSENGER DIED AT SPEED: seat empty {noticed:.2f} s after the hit, at {at['speed']:.2f} m/s")
    assert noticed < 0.5, f"the dead passenger sat on for {noticed:.2f} s"
    assert at["speed"] > 12, f"it was fast when the seat emptied: {at['speed']:.2f}"
    end = _drives_on(q, cid, "the passenger's death")
    assert [r for r in end["riders"] if r] == [A], f"no ghost rider: {end['riders']}"
    bot(q, A, "drive", 0, 0, 1)
    stop, _, _ = _stop(q, cid, end, time.time())
    bot(q, A, "drive", 0, 0, 0)
    _grave_where_they_died(q, mark, B, at, end)
    _respawn_on_foot(q, cid, 1, B)
    wait(lambda: [m["key"] for m in msgs(q, mark, B) if m["key"].startswith("death-")] == ["death-grave"],
         f"B reads where the grave is, once ({[m['key'] for m in msgs(q, mark, B)]})")
    bot(q, A, "out")
    wait(lambda: A not in car(q, cid)["riders"], "A out")
    _no_dupe(q, cid)
    q.con.test("reset", "graves")


def test_a_passenger_shot_dead_at_speed_from_outside_an_open_car(cars):
    q = cars
    cid = spawn(q, "highwayman")
    seat_in(q, A, cid, 0)
    seat_in(q, B, cid, 1)
    _carry(q, B)
    rounds = arm(q, C)
    assert rounds > 0
    q.con.run(f"damage {B} 16 minecraft:generic")            # one round of the pistol is enough now (5.5 at 6 blocks)
    mark = q.con.mark
    _flat_out(q, A, cid)
    c = car(q, cid)
    side = side_of(c, 1)
    gx = c["x"] + 25                                         # C waits by the road ahead, on the passenger's side
    q.con.run(f"tp {C} {gx:.2f} {c['y']:.2f} {c['z'] + side * 5:.2f}")
    wait(lambda: car(q, cid)["x"] >= gx - 1.0, "the car comes abreast of C", timeout=8, step=0.02)
    shot = q.con.test("state", "gun-at", C, B, 5001)
    t0 = time.time()
    hit = wait(lambda: gun_log(q, mark, C, "hit", "miss", "refused", "hit-car"), "C's shot is answered")[0]
    assert hit["event"] == "hit" and hit.get("victim") == B, f"the round hits the passenger of the open car: {hit} ({shot})"
    noticed, at = _seat_empties(q, cid, 1, B, t0)
    print(f"PASSENGER SHOT AT SPEED: {hit}, seat empty {noticed:.2f} s later, at {at['speed']:.2f} m/s")
    assert noticed < 0.5, f"the dead passenger sat on for {noticed:.2f} s"
    end = _drives_on(q, cid, "the passenger shot")
    assert [r for r in end["riders"] if r] == [A], f"no ghost rider: {end['riders']}"
    bot(q, A, "drive", 0, 0, 1)
    _stop(q, cid, end, time.time())
    bot(q, A, "drive", 0, 0, 0)
    _grave_where_they_died(q, mark, B, at, end)
    _respawn_on_foot(q, cid, 1, B)
    bot(q, A, "out")
    wait(lambda: A not in car(q, cid)["riders"], "A out")
    q.con.run(f"clear {C}")
    _no_dupe(q, cid)
    q.con.test("reset", "graves")


def test_a_driver_shot_dead_at_speed_by_their_passenger(cars):
    """The shooter rule is unchanged at speed (the driver's shot is refused, the passenger's goes off); the driver shot
    dead leaves the wheel at once, the car brakes as with no driver, the passenger stays in their seat."""
    q = cars
    cid = spawn(q, "highwayman")
    seat_in(q, A, cid, 0)
    seat_in(q, B, cid, 1)
    arm(q, A)
    _flat_out(q, A, cid)
    mark = q.con.mark
    q.con.test("state", "gun-at", A, B, 6001)
    no = wait(lambda: gun_log(q, mark, A, "hit", "miss", "refused", "hit-car"), "the driver's shot is answered")[0]
    assert no["event"] == "refused" and no["why"] == "not-allowed", f"the driver may not shoot, at speed too: {no}"
    bot(q, A, "drive", 0, 0, 1)
    _stop(q, cid, car(q, cid), time.time())
    bot(q, A, "drive", 0, 0, 0)
    q.con.run(f"clear {A}")
    _carry(q, A)
    arm(q, B)
    q.con.run(f"damage {A} 16 minecraft:generic")
    _flat_out(q, A, cid)
    mark = q.con.mark
    q.con.test("state", "gun-at", B, A, 6002)
    t0 = time.time()
    hit = wait(lambda: gun_log(q, mark, B, "hit", "miss", "refused", "hit-car"), "B's shot is answered")[0]
    assert hit["event"] == "hit" and hit.get("victim") == A, f"the passenger's round hits the driver: {hit}"
    noticed, at = _seat_empties(q, cid, 0, A, t0)
    end, way, trace = _stop(q, cid, at, time.time())
    print(f"DRIVER SHOT AT SPEED: seat empty {noticed:.2f} s after the shot, at {at['speed']:.2f} m/s; "
          f"stopped {way:.2f} blocks on; trace {trace[::4]}")
    assert noticed < 0.5, f"the dead driver held the wheel for {noticed:.2f} s"
    assert at["speed"] > 12, f"it was fast when the wheel emptied: {at['speed']:.2f}"
    assert way < 25, f"it braked with nobody at the wheel: {way:.2f} blocks from {at['speed']:.2f} m/s"
    assert not end["overturned"] and end["upY"] > 0.95, "and stayed on its wheels"
    assert end["riders"][1] == B and [r for r in end["riders"] if r] == [B], f"the passenger rides on, nobody else: {end['riders']}"
    _grave_where_they_died(q, mark, A, at, end)
    _respawn_on_foot(q, cid, 0, A)
    bot(q, B, "out")
    wait(lambda: B not in car(q, cid)["riders"], "B out")
    q.con.run(f"clear {B}")
    _no_dupe(q, cid)
    q.con.test("reset", "graves")
