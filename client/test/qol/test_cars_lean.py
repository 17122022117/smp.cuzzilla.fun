"""Cars: a car lying on its side against a block (docs/CARS-PLAN.md § Driving client, the course check's finding).

The determinism course showed a car that rode one side up a block and stayed leaning on it at about 60 degrees: not
"overturned" (its up axis is above 0.3), two wheels in the air, going nowhere under its own power. The course now puts
such a car back itself; this pins that a player can, with what the game gives them: the righting sneak-click that
test_cars.py pins for a car on its roof also takes a car that leans.

Same stack and helpers as test_cars.py (imported, not copied).
"""
import math

from qol_fixtures import GROUND

from .test_cars import A, C, X, Z, car, cars, msgs, settled, sneak_click, wait   # noqa: F401 (cars: the fixture)


def test_a_car_leaning_on_its_side_against_a_wall_is_set_upright_by_anyone(cars):
    q = cars
    wall = f"{X + 4} {GROUND} {Z + 2} {X + 16} {GROUND + 2} {Z + 2}"
    q.con.run(f"fill {wall} stone")
    try:
        cid = q.con.test("state", "garage-spawn", A, "diplomat_estate", X + 2, GROUND, Z - 6)["id"]
        # nose along +x, its right side towards the wall (+z), rolled 60 degrees onto that side with the roof's edge at the wall
        q.con.test("state", "garage-pose", cid, X + 10, GROUND + 1.2, Z + 0.3, -90, 0, 60)
        c = settled(q, cid, "the car leaning on the wall")
        print(f"LEAN REST: up {c['upY']:.3f}, off its wheels {c['offWheels']}, centre {c['x']:.2f} {c['y']:.2f} {c['z']:.2f}")
        assert c["offWheels"], f"the car is not off its wheels: {c}"
        assert 0.3 < c["upY"] < 0.8, f"the car does not lean on its side (up axis {c['upY']:.2f}; below 0.3 is the roof case, above 0.8 it stands): {c}"

        mark = q.con.mark
        sneak_click(q, C, (c["x"], GROUND, Z - 2.5), (c["x"], c["y"], c["z"]))        # C (not the owner), from the open side
        wait(lambda: msgs(q, mark, C, "car-righted"), "C set the leaning car upright")
        r = settled(q, cid, "the righted car")
        print(f"LEAN RIGHTED: up {r['upY']:.3f}, centre {r['x']:.2f} {r['y']:.2f} {r['z']:.2f}")
        assert not r["offWheels"] and r["upY"] > 0.9, r
        assert math.hypot(r["x"] - c["x"], r["z"] - c["z"]) < 1.5, f"where it lay: {c['x']:.2f} {c['z']:.2f} → {r['x']:.2f} {r['z']:.2f}"
        assert r["parked"] and r["state"] == "PLACED", r
    finally:
        q.con.run(f"fill {wall} air")
