"""The food row in a car is the same as on foot (owner 2026-12-26): vanilla's icons, and gold only as a preview of what the
food in hand would give back. Driver and passenger."""
from PIL import Image

from .test_cars import A, B, build, car, cars, park, wait   # noqa: F401
from .test_client_mods import gold_pixels, hud


def meat(p, name) -> int:
    """Coloured pixels of the hunger icons in their row (right half above the hotbar)."""
    im = Image.open(p.screenshot(f"food-row-{name}")).convert("RGB")
    _, _, w, h = p.gui()
    (x0, y0), (x1, y1) = p.gui_xy(w / 2 + 11, h - 39), p.gui_xy(w / 2 + 91, h - 30)
    px = im.crop((int(x0), int(y0), int(x1), int(y1))).get_flattened_data()
    return sum(1 for r, g, b in px if r > 120 and r - b > 95)      # (the arms on the wheel: up to 85)


def test_the_food_row_stays_in_a_car_without_gold_until_food_is_held(cars):
    q = cars
    players = {A: q.player(A), B: q.player(B)}
    cid = build(q, model="diplomat")
    park(q)
    try:
        for seat, (who, p) in enumerate(players.items()):
            q.con.food(who, 20, 20)
            q.con.test("state", "garage-seat", who, cid, seat)
            wait(lambda: car(q, cid)["riders"][seat] == who, f"{who} in seat {seat}")
        for who, p in players.items():
            role = "driver" if who == A else "passenger"
            wait(lambda: hud(p)["food"]["sat"] == 20, f"{role}: saturation 20")
            p.page.wait_for_timeout(500)
            assert hud(p)["food"]["gold"] is None, hud(p)["food"]
            assert meat(p, role) > 200, f"{role}: no food row"
            assert gold_pixels(p, f"car-{role}") == 0, role
        q.con.food(B, 10, 0)
        q.con.run(f"item replace entity {B} weapon.mainhand with minecraft:bread 3")
        wait(lambda: (hud(players[B])["food"]["gold"] or {}).get("to") == 6.0, f"bread previews: {hud(players[B])['food']}")
    finally:
        for n in (A, B):
            q.con.run(f"ride {n} dismount")
            q.con.food(n, 20)
            q.con.run(f"clear {n}")
