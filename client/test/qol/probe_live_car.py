"""Not a test: pictures of live activity in a car, driver and passenger (run by name; LIVE_GIFS=<folder>)."""
import json
import os
from pathlib import Path

from qol.test_cars import A, B, X, Z, car, cars, park, build, held_car, seat_in, to_hand   # noqa: F401 (cars: the fixture)
from qol.test_live import body, state, wait
from qol.test_typing import hud

OUT = Path(os.environ.get("LIVE_GIFS", "/tmp/live-gifs"))


def test_car_pictures(cars):
    q = cars
    OUT.mkdir(parents=True, exist_ok=True)
    a, b = q.player(A), q.player(B)
    cid = q.con.test("state", "garage-spawn", A, "cagouille", X, -60, Z)["id"]
    wait(b, lambda: "lx" in car(q, cid), "the car stands")
    c = car(q, cid)
    for p in (a, b):
        hud(p, "live on")
    q.con.test("state", "friends-make", A, B)
    q.con.run(f"item replace entity {A} hotbar.3 with diamond 5")
    for seat, name in ((1, "passenger"), (0, "driver")):
        seat_in(q, A, cid, seat)
        q.con.run(f"gamemode spectator {B}")
        sx, sy, sz = c["seatsAt"][seat]
        q.con.run(f"tp {B} {sx + 3.2:.2f} {sy + 0.4:.2f} {sz + 1.6:.2f} facing {sx:.2f} {sy - 0.6:.2f} {sz:.2f}")
        a.page.wait_for_timeout(1200)
        a.key("e")
        a.page.wait_for_timeout(1300)
        s = body(b)
        print("CAR", name, json.dumps(s), state(b)["activity"]["marks"])
        (OUT / f"car-{name}.png").write_bytes(b.screenshot(f"car-{name}").read_bytes())
        a.close_screen()
        q.con.test("state", "car-bot", A, "off")
        q.con.run(f"ride {A} dismount")
        a.page.wait_for_timeout(1200)
