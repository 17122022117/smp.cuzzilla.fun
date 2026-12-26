"""Cars: what a new player finds (docs/CARS-PLAN.md § Survival, the discovery path): the recipe book shows the Car
Workshop, and the tyre and the repair kit once a workshop was made; the workshop's own tabs (parts, cars, paint);
/help cars, /help driving and /help upkeep each fit the closed chat; painting at the workshop with a dye in the hand.
The pictures (the book, the workshop, each help page in the closed chat) are for a person to look at: they go to
<stack>/shots and stay private (never committed). The hints' once-each rule and the keys they name are
test_cars_seats_guns.py; the loop of fuel, tyres, repair, trunk, the three-car limit and owner pickup is test_cars.py.

Same stack and helpers as test_cars.py (imported).
"""
import time

from .test_cars import A, GROUND, X, Z, build, car, cars, events, msgs, park, wait   # noqa: F401
from .test_cars_seats_guns import fresh

X2, Z2 = X + 12, Z + 10                 # the paint test's own spot (the book test leaves a table and a workshop)


def _chest_slot(p, i):
    """The middle of slot i of a 54-slot chest screen (176 x 222)."""
    return p.screen_xy(8 + (i % 9) * 18 - 8, 18 + (i // 9) * 18 - 8, 176, 222)


def _book(p, search, name):
    """The crafting table's recipe book, opened, searched, as a picture, closed."""
    _, _, gw, gh = p.gui()
    p.click(p.gui_xy((gw - 176) // 2 + 5 + 10, gh // 2 - 49 + 9))     # the book button
    p.page.wait_for_timeout(800)
    bleft, btop = (gw - 147) // 2 - 86, (gh - 166) // 2
    p.click(p.gui_xy(bleft + 25 + 30, btop + 13 + 6))                 # the search box
    p.page.keyboard.type(search)
    p.page.wait_for_timeout(1000)
    shot = p.screenshot(name)
    # closed again (its button moved 77 to the right): the player's data remembers an open book, which shifts every slot
    # of the inventory and the crafting table for whatever file runs next on this stack
    p.click(p.gui_xy((gw - 176) // 2 + 77 + 5 + 10, gh // 2 - 49 + 9))
    p.page.wait_for_timeout(500)
    return shot


def test_the_recipe_book_shows_the_workshop_then_its_parts(cars):
    q = cars
    fresh(q, A)
    p = q.player(A)
    q.con.run(f"clear {A}")
    q.scene.set(X - 2, GROUND, Z, "crafting_table")
    p.aim(X, GROUND, Z, at=(X - 2, GROUND, Z), stand_y=GROUND, dy=0.6)
    p.open_screen(p.use, name="CraftingScreen")
    shots = [_book(p, "workshop", "disc-book-workshop")]
    p.close_any_screen()
    # a workshop made (placed): the tyre and the kit join the book
    q.con.test("state", "car-workshop-item", A)
    slot = wait(lambda: next(iter(q.con.inv(A)["slots"]), None), "the workshop item")
    if slot != "0":
        q.con.run(f"item replace entity {A} hotbar.0 from entity {A} container.{slot}")
        q.con.run(f"item replace entity {A} container.{slot} with air")
    p.aim(X - 6, GROUND, Z, at=(X - 4, GROUND - 1, Z), dy=1.0)
    mark = q.con.mark
    p.use()
    wait(lambda: events(q, mark, "workshop-placed"), "the workshop placed")
    p.close_any_screen()
    p.aim(X, GROUND, Z, at=(X - 2, GROUND, Z), stand_y=GROUND, dy=0.6)
    p.open_screen(p.use, name="CraftingScreen")
    # the server's word on what the player knows: /recipe give unlocks nothing that is already known
    known = {r: q.con.run(f"recipe give {A} smppolish:{r}", expect=r"Unlocked \d+ recipes?|No new recipes[^\n]*|Unknown recipe[^\n]*").group(0)
             for r in ("car_tyre", "car_repair_kit", "car_workshop")}
    print(f"DISCOVERY RECIPES KNOWN (recipe give answers): {known}")
    shots.append(_book(p, "tyre", "disc-book-tyre"))
    p.close_any_screen()
    p.open_screen(p.use, name="CraftingScreen")
    shots.append(_book(p, "repair", "disc-book-repair-kit"))
    p.close_any_screen()
    print(f"DISCOVERY BOOK pictures: {[str(s) for s in shots]}")
    for r, said in known.items():
        assert said.startswith("No new recipes"), f"{r} was not known to the player yet (it is now): {said}"


def test_painting_at_the_workshop_takes_one_dye_and_changes_the_colour(cars):
    """The Paint tab: one dye from the hand picks the model's colour nearest to it; the dye is used up, the car's
    paint is the new one, and a dye nearest to the colour it already has is refused with a line, nothing taken."""
    q = cars
    p = q.player(A)
    q.con.test("reset", "garage")
    q.con.run(f"clear {A}")
    q.con.test("state", "car-workshop-item", A)                       # a workshop placed as a player does it
    slot = wait(lambda: next(iter(q.con.inv(A)["slots"]), None), "the workshop item")
    if slot != "0":
        q.con.run(f"item replace entity {A} hotbar.0 from entity {A} container.{slot}")
        q.con.run(f"item replace entity {A} container.{slot} with air")
    p.aim(X2 - 4, GROUND, Z2, at=(X2 - 2, GROUND - 1, Z2), dy=1.0)
    m0 = q.con.mark
    p.use()
    wait(lambda: events(q, m0, "workshop-placed"), "the workshop placed")
    p.close_any_screen()
    cid = build(q, model="diplomat")
    park(q, at=(X2 + 2, Z2 + 4))                                      # within the workshop's reach
    before = car(q, cid)["paint"]
    p.aim(X2 - 4, GROUND, Z2, at=(X2 - 2, GROUND, Z2))
    tried = []
    for dye in ("red_dye", "blue_dye", "lime_dye", "white_dye", "black_dye", "yellow_dye"):
        q.con.run(f"item replace entity {A} hotbar.0 with {dye} 2")
        p.open_screen(p.use)
        p.click(_chest_slot(p, 4))                                     # the Paint tab
        p.page.wait_for_timeout(600)
        if not tried:
            print(f"DISCOVERY PAINT TAB picture: {p.screenshot('disc-workshop-paint')}")
        mark = q.con.mark
        p.click(_chest_slot(p, 9))                                     # a colour (the dye in the hand decides which)
        got = wait(lambda: events(q, mark, "painted") or msgs(q, mark, A, "car-paint-same") or msgs(q, mark, A, "car-paint-none"),
                   f"an answer to the {dye}")
        p.close_any_screen()
        left = sum(it["amount"] for it in q.con.inv(A)["slots"].values() if it["type"] == dye)
        if events(q, mark, "painted"):
            ev = events(q, mark, "painted")[0]
            tried.append((dye, "painted", ev["paint"], left))
            assert left == 1, f"one {dye} used: {left} left"
            assert car(q, cid)["paint"] == ev["paint"] != before, f"the car's paint {car(q, cid)['paint']}, was {before}, event {ev}"
            break
        tried.append((dye, got[0].get("key", got[0].get("event")), None, left))
        assert left == 2, f"a refused {dye} is not taken: {left} left"
    print(f"DISCOVERY PAINT: was {before}; tried {tried}")
    assert tried and tried[-1][1] == "painted", f"no dye changed the colour: {tried}"


def test_help_cars_driving_upkeep_fit_the_closed_chat(cars):
    """Each page at most 9 lines (main's closed-chat rule), as a picture of the closed chat a moment after."""
    q = cars
    p = q.player(A)
    p.close_any_screen()
    out = {}
    for page in ("cars", "driving", "upkeep"):
        mark = q.con.mark
        p.chat(f"/help {page}")
        wait(lambda: [l for l in q.con.logs("SMPHELP", mark) if l["key"] == "help-topic-line"], f"the {page} page")
        time.sleep(0.8)
        lines = [l["plain"] for l in q.con.logs("SMPHELP", mark) if l["key"] == "help-topic-line"]
        out[page] = (len(lines), max(len(l) for l in lines), str(p.screenshot(f"disc-help-{page}")))
        print(f"HELP {page.upper()} ({len(lines)} lines):\n" + "\n".join(lines))
        time.sleep(10.5)                                               # (the closed chat fades the old lines: the next page alone)
    print(f"DISCOVERY HELP (lines, longest line in characters, picture): {out}")
    assert all(n <= 9 for n, _, _ in out.values()), out
