"""No hunger row over the car (owner 2026-12-26: "hunger saturation bar shows while in car?"). Seated in a car, driver or
passenger, the food icons and their gold saturation outlines are gone; low hunger or food in hand brings them back, and so
does getting out. Checked by the client's state and by the pixels of the row."""
import json

from PIL import Image

from .test_cars import A, B, build, car, cars, park, wait   # noqa: F401


def state(p) -> dict:
    return json.loads(p.g.js("() => window.__smpHud"))["food"]


def row_colours(p, name) -> int:
    """Meat browns and saturation gold in the food row (right half above the hotbar): many colourful pixels, or none."""
    im = Image.open(p.screenshot(f"food-row-{name.replace(' ', '-').replace(',', '')}")).convert("RGB")
    _, _, w, h = p.gui()
    (x0, y0), (x1, y1) = p.gui_xy(w / 2 + 11, h - 39), p.gui_xy(w / 2 + 91, h - 30)
    px = im.crop((int(x0), int(y0), int(x1), int(y1))).get_flattened_data()
    return sum(1 for r, g, b in px if r > 120 and r - b > 95)      # (the arms on the wheel: up to 85)


def shown(q, p, want, name):
    wait(lambda: state(p)["hidden"] is not want, f"{name}: the food row {'shown' if want else 'hidden'}", timeout=8)
    p.page.wait_for_timeout(400)
    n = row_colours(p, name)
    assert (n > 200) if want else (n < 60), f"{name}: {n} food-coloured pixels in the row"


def test_the_food_row_hides_in_a_car_and_comes_back_when_it_matters(cars):
    q = cars
    a, b = q.player(A), q.player(B)
    cid = build(q, model="diplomat")
    park(q)
    try:
        shown(q, a, True, "on foot")
        for who, seat in ((A, 0), (B, 1)):
            q.con.test("state", "garage-seat", who, cid, seat)
            wait(lambda: car(q, cid)["riders"][seat] == who, f"{who} in seat {seat}")
        shown(q, a, False, "driver")
        shown(q, b, False, "passenger")
        q.con.run(f"item replace entity {B} weapon.mainhand with minecraft:bread 3")
        shown(q, b, True, "passenger holding bread")
        q.con.run(f"item replace entity {B} weapon.mainhand with minecraft:stick")
        shown(q, b, False, "passenger holding a stick")
        q.con.food(A, 7)
        shown(q, a, True, "driver, hungry")
        q.con.food(A, 20)
        shown(q, a, False, "driver, fed")
        q.con.run(f"ride {A} dismount")
        shown(q, a, True, "out of the car")
    finally:
        for n in (A, B):
            q.con.run(f"ride {n} dismount")
            q.con.food(n, 20)
            q.con.run(f"clear {n}")
