"""The world border and parked cars, and a car on its way back to its owner while the disk is full (SurvivalCars.border,
CarReturn). A border closing in on a car: back inside when that is near and there is ground to stand on, else out of the
world and back to its owner, whole, with its trunk. Never two copies and never none, also when cars.yml can't be written
and the server is killed right then. (Driving into the border: cars/test_border.py, with the real client.)
"""
import contextlib
import time

import pytest

from qol_fixtures import GROUND
from stack import STACK

from .test_cars import A, B, C, X, Z, car, cars, events, garage, held_car, look_at_car, seat_in, settled, wait   # noqa: F401
from .test_mailbox import mail, place_box

OPEN = 59999968


def edge_at(q, max_x, size=80):
    """The border: its +x side at max_x, its other sides far enough from everyone here."""
    q.con.run(f"worldborder center {max_x - size / 2} {Z}")
    q.con.run(f"worldborder set {size}")


@pytest.fixture
def border(cars):
    q = cars
    # A's mailbox from the mail test: its block is cleared, but until its chunk loads again it still counts, and the next
    # test's car went into it instead of A's hands
    q.con.test("reset", "mailboxes")
    # A inside every border these tests set: left where the last test ended (1400 blocks off), the border itself killed
    # them, and a dead owner is given their car at the respawn, not now
    q.con.run(f"tp {A} {X - 30.5} {GROUND} {Z + 5.5}")
    q.con.test("reset", "mailboxes")       # no mailbox from another test: a car that comes back would go in there
    time.sleep(0.5)
    try:
        yield q
        for w in (A, B, C):
            assert not q.con.player(w).get("dead"), f"{w} died in this test (outside the border?)"
    finally:
        q.con.test("reset", "mailboxes")
        q.con.run("worldborder center 0 0")
        q.con.run(f"worldborder set {OPEN}")


def spawn(q, x, z=Z, model="quad"):
    cid = q.con.test("state", "garage-spawn", A, model, x, GROUND, z)["id"]
    settled(q, cid, f"car {cid} parked")
    time.sleep(1)                                             # (asleep)
    return cid


def reach_x(c):
    """The farthest +x of the car's body (parked along x: garage-spawn faces it +x)."""
    cx, cy, cz, hx, hy, hz = c["body"]
    return c["x"] + max(abs(cz + hz), abs(cz - hz))


def valid(q, cid, *who):
    """Copies of this car that are the car: standing, or an item of its generation with one of these players."""
    c = car(q, cid)
    n = 1 if c["state"] == "PLACED" and c["live"] else 0
    for w in who:
        n += sum(1 for i, g in held_car(q, w).values() if i == cid and c["state"] == "ITEM" and g == c["gen"])
    return n


@contextlib.contextmanager
def cars_yml_unwritable():
    """As a full disk: nothing can be written (a folder sits where SafeYaml's temp file goes)."""
    d = STACK / "paper" / "plugins" / "SmpPolish"
    yml = next(d.glob("cars-*.yml"))
    tmp = d / (yml.name + ".tmp")
    tmp.unlink(missing_ok=True)
    tmp.mkdir()
    try:
        yield
    finally:
        tmp.rmdir()


def test_a_border_closing_in_on_parked_cars_puts_them_back_inside(border):
    """Two sleeping cars side by side, one with a passenger, one with things in its trunk: the border jumps past them.
    Both stand inside again, apart, on the ground, the same cars (generation, trunk), the passenger still seated."""
    q = border
    one, two = spawn(q, X + 8, model="cagouille"), spawn(q, X + 8, Z + 4)
    q.con.test("state", "garage-set", two, "trunk", 5)
    seat_in(q, B, one, 1)
    gens = {i: car(q, i)["gen"] for i in (one, two)}
    y0 = car(q, one)["y"]
    health = {i: car(q, i)["health"] for i in (one, two)}
    mark = q.con.mark
    edge = X + 4
    edge_at(q, edge)
    for i in (one, two):
        wait(lambda: [e for e in events(q, mark, "border-in") if e["car"] == i], f"car {i} put back inside", timeout=5)
    for i in (one, two):
        c = settled(q, i, "inside the border")
        assert reach_x(c) < edge + 0.01, f"car {i} reaches {reach_x(c)}, the border is at {edge}"
        assert c["state"] == "PLACED" and c["live"] and c["gen"] == gens[i], c
        assert abs(c["y"] - y0) < 0.15 and c["upY"] > 0.99, f"on its wheels on the ground: {c}"
        assert c["health"] == health[i], "not hurt by the move"
    assert car(q, one)["riders"][1] == B, "its passenger came along"
    assert car(q, two)["trunk"] == 1
    a, b = car(q, one), car(q, two)
    assert abs(a["z"] - b["z"]) > 1.5 or abs(a["x"] - b["x"]) > 2.5, "not in each other"
    n = len(events(q, mark, "border-in"))
    time.sleep(3)
    assert len(events(q, mark, "border-in")) == n, "and that was that: they stay where they were put"
    assert not events(q, mark, "given-back")


def test_a_border_that_shrinks_over_time_never_leaves_a_car_behind(border):
    q = border
    cid = spawn(q, X + 14)
    edge_at(q, X + 20)
    whole = car(q, cid)["health"]
    mark = q.con.mark
    q.con.run("worldborder set 50 15s")                        # the +x side moves 15 blocks in 15 s
    t0, worst = time.time(), -99
    while time.time() - t0 < 18:
        c = car(q, cid)
        assert c["state"] == "PLACED", c
        now = X + 20 - min(15.0, max(0.0, time.time() - t0))
        worst = max(worst, reach_x(c) - now)
        time.sleep(0.1)
    print(f"SHRINK: at most {worst:.2f} past the moving border, moved in {len(events(q, mark, 'border-in'))} times")
    assert worst < 1.0, f"never far behind the border (a console answer at its pace of 1 block/s): {worst:.2f}"
    # (how it comes along depends on whether it sleeps: asleep it is put back inside, 1.5 blocks at a time; still awake from the
    # last time, the border pushes it like any wall. Seen both ways, so the car is looked at and not the number of steps.)
    assert events(q, mark, "border-in"), "it slept at first: the first step is the server's"
    c = settled(q, cid, "after the border stopped")
    assert X + 5 - 2.5 < reach_x(c) < X + 5 + 0.26 and not events(q, mark, "given-back"), c
    assert c["health"] == whole and abs(c["z"] - Z) < 0.5, f"taken along whole and straight: {c}"


def test_a_car_far_outside_goes_back_to_its_owner_whole(border):
    """Too far to carry back in: into the owner's inventory (no mailbox), its passenger put out, nothing lost."""
    q = border
    cid = spawn(q, X + 30, model="cagouille")
    q.con.test("state", "garage-set", cid, "trunk", 5)
    q.con.test("state", "garage-set", cid, "fuel", 7)
    seat_in(q, B, cid, 1)
    health = car(q, cid)["health"]
    mark = q.con.mark
    edge_at(q, X + 2)
    ev = wait(lambda: events(q, mark, "given-back"), "given back", timeout=5)[0]
    st = q.con.player(B)
    q.con.run(f"tp {B} {X - 30.5} {GROUND} {Z - 3.5}")         # (out there the border itself hurts: that part is vanilla's)
    assert abs(st["y"] - GROUND) < 3 and abs(st["x"] - X - 30) < 8, f"put out beside it, not thrown: {st}"
    assert ev["why"] == "border" and ev["owner"] == A, ev
    wait(lambda: held_car(q, A), "A has it")
    c = car(q, cid)
    assert c["state"] == "ITEM" and not c["owed"] and c["health"] == health and c["trunk"] == 1 and round(c["fuel"]) == 7, c
    assert valid(q, cid, A, B, C) == 1 and len(held_car(q, A)) == 1
    assert q.con.player(B)["vehicle"] is None


def test_a_car_with_only_the_void_inside_goes_back_to_its_owner(border):
    q = border
    hole = (X - 14, Z - 9, X + 3, Z + 9)
    cid = spawn(q, X + 8)
    health = car(q, cid)["health"]
    q.scene.fill(hole[0], GROUND - 4, hole[1], hole[2], GROUND - 1, hole[3], "air")
    try:
        mark = q.con.mark
        edge_at(q, X + 3)
        ev = wait(lambda: events(q, mark, "given-back"), "given back", timeout=5)[0]
        assert ev["why"] == "border", "never dropped into the void"
        assert not events(q, mark, "border-in")
        wait(lambda: held_car(q, A), "A has it")
        assert car(q, cid)["health"] == health and valid(q, cid, A, B, C) == 1
    finally:
        q.scene.fill(hole[0], GROUND - 4, hole[1], hole[2], GROUND - 4, hole[3], "bedrock")
        q.scene.fill(hole[0], GROUND - 3, hole[1], hole[2], GROUND - 2, hole[3], "dirt")
        q.scene.fill(hole[0], GROUND - 1, hole[1], hole[2], GROUND - 1, hole[3], "grass_block")


def test_it_comes_by_mail_with_a_letter_when_there_is_a_mailbox(border):
    q = border
    place_box(q, q.player(A), at=(X - 20, GROUND, Z + 6))
    q.con.run(f"tp {A} {X - 30.5} {GROUND} {Z + 6.5}")
    cid = spawn(q, X + 30)
    mark = q.con.mark
    edge_at(q, X + 2)
    wait(lambda: events(q, mark, "given-back"), "given back", timeout=5)
    wait(lambda: "border closed in" in str(mail(q)), "the letter says why")
    c = car(q, cid)
    assert c["state"] == "ITEM" and not c["owed"] and held_car(q, A) == {}, c
    assert str(mail(q)).count("car_quad") <= 1 and "car" in str(mail(q)).lower(), mail(q)


def test_cars_the_border_passed_while_their_land_was_unloaded(border):
    """Unloaded when the border came: the near one stands up inside once its land loads, the far one goes back to its
    owner without waiting for land nobody can reach any more."""
    q = border
    near, far = spawn(q, X + 8), spawn(q, X + 34)
    q.con.run("forceload remove all")
    for w in (A, B, C):
        q.con.run(f"tp {w} {X - 700.5} {GROUND} {Z + 0.5}")
    wait(lambda: not car(q, near)["live"] and not car(q, far)["live"], "both unloaded", timeout=90)
    mark = q.con.mark
    edge_at(q, X + 4, size=2000)
    ev = wait(lambda: events(q, mark, "given-back"), "the far one", timeout=5)[0]
    assert ev["car"] == far and ev["why"] == "border", ev
    assert car(q, near)["state"] == "PLACED"
    q.con.run(f"tp {A} {X - 20.5} {GROUND} {Z + 0.5}")
    wait(lambda: car(q, near)["live"], "the near one stands again", timeout=60)
    c = settled(q, near, "stood up inside")
    assert reach_x(c) < X + 4.01, c
    try:
        wait(lambda: held_car(q, A), "A has the far one")
    except AssertionError as e:
        raise AssertionError(f"{e}; car: {car(q, far)}; mailboxes: {q.con.test('state', 'mailboxes')}; A's mail: {mail(q)}") from e
    assert valid(q, near, A, B, C) == 1 and valid(q, far, A, B, C) == 1


def test_a_give_back_that_cannot_be_saved_changes_nothing_and_comes_later(border):
    q = border
    cid = spawn(q, X + 30)
    gen = car(q, cid)["gen"]
    with cars_yml_unwritable():
        mark = q.con.mark
        q.con.run(f"smppolish cars restore {cid}", expect="couldn't be saved")
        c = car(q, cid)
        assert c["state"] == "PLACED" and c["live"] and c["gen"] == gen and not c["owed"] and held_car(q, A) == {}, c
        edge_at(q, X + 2)
        wait(lambda: events(q, mark, "give-back-failed"), "the border's try fails", timeout=15)
        c = car(q, cid)
        assert c["state"] == "PLACED" and c["live"] and c["gen"] == gen and held_car(q, A) == {}, c
    wait(lambda: held_car(q, A), "given back once it can be saved", timeout=15)
    assert valid(q, cid, A, B, C) == 1 and not car(q, cid)["owed"]


def test_no_second_car_when_the_disk_is_full_and_the_server_dies(border):
    """The dupe this closes: the item was handed out though the registry could not be written; after a crash the old
    file stood the car up again, and picking it up made the same generation, so the item was valid too."""
    q = border
    cid = spawn(q, X + 2)
    with cars_yml_unwritable():
        q.con.run(f"smppolish cars restore {cid}")
        time.sleep(1)
        q.con.run("save-all flush", expect="(?i)saved")
        q.restart_server(hard=True)
    q.con.run(f"forceload add {X - 40} {Z - 40} {X + 40} {Z + 40}", expect=r"(?i)chunk|force")
    wait(lambda: car(q, cid)["live"], "stood up from cars.yml", timeout=30)
    assert valid(q, cid, A, B, C) == 1
    q.scene.clear_inv(B)
    slot = next((s for s, v in held_car(q, A).items() if v[0] == cid), None)
    if slot is not None:                                      # (kept aside: the pickup needs an empty hand)
        q.con.run(f"item replace entity {A} container.20 from entity {A} container.{slot}")
        q.con.run(f"item replace entity {A} container.{slot} with air")
    mark = q.con.mark
    p = look_at_car(q, A, cid, sneaking=True)
    p.sneak(True)
    p.use()
    p.sneak(False)
    wait(lambda: events(q, mark, "picked-up"), "picked up")
    assert valid(q, cid, A, B, C) == 1, f"{held_car(q, A)}, the car is gen {car(q, cid)['gen']}"
