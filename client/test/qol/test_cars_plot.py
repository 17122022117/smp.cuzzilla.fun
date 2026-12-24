"""Cars on the live test plot (owner 12-24: cars go to main at once, the owner tries them on the creative test plot).

The qol world becomes the plot (`plot()`: not a season world, TestGuard watches it), the player is in creative. A car
is built, parked, driven; a second car item, the workshop, tyres and a repair kit stay in the inventory; then the player
logs out and in again (TestGuard's join sweep, the creative-inventory guard): the parked car still stands where it was
driven to, and every car item keeps its data (car id + generation, part markers). The season world's own loop is
test_cars.py (the qol world is a season world there).
"""
import re
import time

from qol.test_test_plot import plot
from .test_cars import A, GROUND, X, Z, build, car, cars, events, garage, held_car, park, seat_in, drive, wait   # noqa: F401

WX, WZ = X + 12, Z - 12                 # the workshop's spot


def _chest_slot(p, i):
    return p.screen_xy(8 + (i % 9) * 18 - 8, 18 + (i // 9) * 18 - 8, 176, 222)


def _creative_hotbar(p, i):
    """Hotbar slot i in the creative inventory screen (195 x 136; the hotbar row at y 112 in every tab)."""
    return p.screen_xy(9 + i * 18, 112, 195, 136)


def _workshop_quad(q, p):
    """The way a plot player gets a car: a workshop (crafted from the recipe book, here given), the parts made at it
    (here given: what the workshop takes for a quad), then Cars tab, the quad. Returns the new car's id."""
    q.con.run(f"clear {A}")
    q.con.test("state", "car-workshop-item", A)
    slot = wait(lambda: next(iter(q.con.inv(A)["slots"]), None), "the workshop item")
    if slot != "0":
        q.con.run(f"item replace entity {A} hotbar.0 from entity {A} container.{slot}")
        q.con.run(f"item replace entity {A} container.{slot} with air")
    p.key("1")
    p.aim(WX - 4, GROUND, WZ, at=(WX - 2, GROUND - 1, WZ), dy=1.0)
    m0 = q.con.mark
    p.use()
    wait(lambda: events(q, m0, "workshop-placed"), "the workshop placed in creative")
    p.close_any_screen()
    kit = q.con.test("state", "garage-kit", A, "quad")
    assert "slot" in kit, kit
    p.aim(WX - 4, GROUND, WZ, at=(WX - 2, GROUND, WZ))
    p.open_screen(p.use)
    p.click(_chest_slot(p, 1))                                    # the Cars tab
    p.page.wait_for_timeout(600)
    mark = q.con.mark
    p.click(_chest_slot(p, kit["slot"]))                          # the quad
    wait(lambda: held_car(q, A), "the quad built at the workshop in creative", timeout=8)
    p.close_any_screen()
    return next(iter(held_car(q, A).values()))[0]


def _creative_move(q, p, src, dst):
    """Pick an item up from hotbar slot src and put it into dst in the creative inventory screen (both clicks go to
    the server as creative-mode slot sets: TestGuard's creative guard sees them)."""
    p.open_screen(lambda: p.key("e"), name="CreativeModeInventoryScreen")
    p.click(_creative_hotbar(p, src))
    p.page.wait_for_timeout(300)
    p.click(_creative_hotbar(p, dst))
    p.page.wait_for_timeout(500)
    p.close_screen()                                              # (the server sees no screen of its own: Escape)


def _specials(q, who):
    """{slot: components} of the items carrying our data (car items, parts, the workshop)."""
    out = {}
    for slot, it in q.con.inv(who)["slots"].items():
        c = it["components"]
        if re.search(r"car-id|car-part-item|car-workshop", c):
            out[int(slot)] = (it["type"], it.get("amount", 1), c)
    return out


def test_a_car_on_the_creative_test_plot_parks_drives_and_survives_a_relog(cars):
    q = cars
    with plot(q):
        q.con.run(f"gamemode creative {A}")
        wait(lambda: q.con.player(A)["gamemode"].lower() == "creative", "A in creative on the plot")
        assert garage(q)["on"], garage(q)["why"]
        cid = _workshop_quad(q, p := q.player(A))
        cs = next(k for k, v in held_car(q, A).items() if v[0] == cid)
        assert cs < 9, f"the new car item in the hotbar: slot {cs}"
        before_move = _specials(q, A)
        _creative_move(q, p, cs, 5)                                # moved in the creative screen: data kept
        moved_items = _specials(q, A)
        assert sorted(moved_items.values()) == sorted(before_move.values()) and 5 in moved_items, \
            f"the car item moved in the creative screen lost data: {before_move} -> {moved_items}"
        placed = park(q)
        assert placed["car"] == cid, placed
        spare = build(q, model="diplomat")                         # a second car, kept as an item
        ss = next(k for k, v in held_car(q, A).items() if v[0] == spare)
        if ss < 9 and ss != 7:
            _creative_move(q, p, ss, 7)
        q.con.test("state", "car-workshop-item", A)
        q.con.test("state", "garage-part", A, "tyre", 2)
        q.con.test("state", "garage-part", A, "repair_kit", 1)
        before = _specials(q, A)
        cars_held = held_car(q, A)
        assert any(i == spare for i, _ in cars_held.values()), cars_held
        assert len(before) >= 4, f"car item, workshop, tyres, kit in the inventory: {before}"
        start = car(q, cid)
        seat_in(q, A, cid, 0)
        moved = drive(q, A, cid, 1.0, seconds=2.5)
        dist = ((moved["x"] - start["x"]) ** 2 + (moved["z"] - start["z"]) ** 2) ** 0.5
        assert dist > 4, f"driven on the plot: {dist:.1f} blocks"
        q.con.run(f"ride {A} dismount")
        wait(lambda: car(q, cid)["riders"][0] != A, "A out")
        time.sleep(1.0)
        at = car(q, cid)
        q.forget(A)                                                # log out ...
        time.sleep(3.0)
        p = q.player(A)                                            # ... and in again
        wait(lambda: p.g.in_world, "A back in the world", timeout=90)
        time.sleep(2.0)
        after = _specials(q, A)
        assert after == before, f"items changed over the relog: before {before}, after {after}"
        assert held_car(q, A) == cars_held, (cars_held, held_car(q, A))
        back = wait(lambda: (c := car(q, cid))["state"] == "PLACED" and "lx" in c and c, "the car stands again", timeout=20)
        moved_since = ((back["x"] - at["x"]) ** 2 + (back["z"] - at["z"]) ** 2) ** 0.5
        assert moved_since < 0.5, f"the car stands where it was driven to: {at['x']:.1f},{at['z']:.1f} -> {back['x']:.1f},{back['z']:.1f}"
        q.con.run(f"gamemode survival {A}")
