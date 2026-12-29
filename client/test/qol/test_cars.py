"""Cars in survival (docs/CARS-PLAN.md § Survival; smp-polish SurvivalCars, CarNet). Real server, real browser players
for the clicks (park, get in, refuel, pickup, the workshop screen); the driving itself comes from CarBot, the net
module's own driver side (Predictor + PhysCar) speaking the car protocol for a player through the test hooks, because the
browser build under test may not drive cars yet. The geometry is the invented test file (tools/cars_test_geometry.py).

Every exchange that moves items checks the ledger (players, ground, trunks): nothing appears or vanishes.
"""
import math
import re
import time

import pytest

from qol_fixtures import GROUND, Box

X, Z = 1400, -900                    # its own chunks: nothing else in the suite is out here
A, B, C = "smptester", "smpalt", "smpthird"        # A builds, B borrows/steals, C watches
AREA = Box(X - 40, GROUND - 3, Z - 40, X + 40, GROUND + 12, Z + 40)


@pytest.fixture
def cars(qol):
    for n in (A, B, C):
        qol.player(n)
    qol.con.test("reset", "car-bot")
    qol.con.test("reset", "garage")
    qol.scene.clear_area(X, Z, r=40, h=14)
    for n in (A, B, C):
        p = qol.player(n)
        p.sneak(False)
        p.close_any_screen()
        qol.con.run(f"ride {n} dismount")
        qol.scene.clear_inv(n)
        qol.con.food(n, 20)
        qol.con.run(f"effect clear {n}")                   # (the lucky tests leave Resistance V: a shot driver didn't die, 12-27)
        qol.con.run(f"gamemode survival {n}")
    qol.con.run(f"tp {C} {X - 30.5} {GROUND} {Z + 0.5}")
    # B too: a passenger who got out in the last test stands beside the car's door (since getting out puts you there),
    # which is where this test's car stands, between A and it: A's click on the car hit B (e2e 2026-12-22)
    qol.con.run(f"tp {B} {X - 30.5} {GROUND} {Z - 3.5}")
    unsound0 = qol.con.test("state", "car-unsound")["unsound"]
    yield qol
    u = qol.con.test("state", "car-unsound")                 # (netcode: a state the server handed a driver failed its own check)
    assert u["unsound"] == unsound0, f"unsound state handed to a driver: {u['why']} {u['exact']}"
    qol.con.test("reset", "car-bot")
    for n in (A, B, C):
        qol.player(n).sneak(False)
        qol.con.run(f"ride {n} dismount")
    qol.con.test("reset", "garage")


# ---------------------------------------------------------------------------------------------- helpers

def garage(qol):
    return qol.con.test("state", "garage")


def car(qol, cid):
    """The registry's entry; x y z = where a standing car is now (the saved position stays in saved_x/y/z)."""
    c = next(c for c in garage(qol)["cars"] if c["id"] == cid)
    if "lx" in c:
        c["saved_x"], c["saved_y"], c["saved_z"] = c["x"], c["y"], c["z"]
        c["x"], c["y"], c["z"] = c["lx"], c["ly"], c["lz"]
    return c


def events(qol, mark, ev=None):
    return [l for l in qol.con.logs("SMPCAR", mark) if ev is None or l.get("event") == ev]


def msgs(qol, mark, to=None, key=None):
    return [m for m in qol.con.logs("SMPMSG", mark) if (to is None or m["to"] == to) and (key is None or m["key"] == key)]


def wait(cond, what, timeout=8.0, step=0.2):
    deadline = time.time() + timeout
    while time.time() < deadline:
        v = cond()
        if v:
            return v
        time.sleep(step)
    raise AssertionError(f"timed out: {what}")


def build(qol, who=A, model="quad"):
    e = qol.con.test("state", "garage-build", who, model)
    assert e["state"] == "ITEM" and not e["owed"], e
    return e["id"]


def held_car(qol, who):
    """{slot: (id, gen)} of the car items in a player's inventory."""
    out = {}
    for slot, it in qol.con.inv(who)["slots"].items():
        i, g = re.search(r"car-id\W*(\d+)", it["components"]), re.search(r"car-gen\W*(\d+)", it["components"])
        if it["type"] == "paper" and i and g:
            out[int(slot)] = (int(i.group(1)), int(g.group(1)))
    return out


def to_hand(qol, who, pick=None):
    """A car item (the first, or `pick`'s slot) into hotbar 0, the selected slot."""
    held = held_car(qol, who)
    src = pick if pick is not None else next(iter(held))
    if src != 0:
        qol.con.run(f"item replace entity {who} hotbar.0 from entity {who} container.{src}")
        qol.con.run(f"item replace entity {who} container.{src} with air")


def park(qol, who=A, at=(X, Z), timeout=6):
    """The car item in hotbar 0, right-click the ground two blocks ahead. Returns the SMPCAR 'placed' line."""
    p = qol.player(who)
    to_hand(qol, who)
    p.aim(at[0] - 4, GROUND, at[1], at=(at[0], GROUND - 1, at[1]), dy=1.0)
    mark = qol.con.mark
    for _ in range(2):                    # a slow software frame can swallow a click: one retry, logged
        p.use()
        try:
            placed = wait(lambda: events(qol, mark, "placed") or None, "placed", timeout)[0]
            time.sleep(0.6)               # (the held click that parked it: the placer's clicks on it count again after 0.45 s)
            return placed
        except AssertionError:
            if events(qol, mark, "stale") or msgs(qol, mark, who):
                raise
            print(f"park: {who}'s click did nothing, once more")
    raise AssertionError(f"not placed: {qol.con.logs('SMPMSG', mark)[-3:]}")


def look_at_car(qol, who, cid, side=-1, back=False, sneaking=False):
    """Stand next to the car (its left side, or behind it) and look at its middle."""
    c = car(qol, cid)
    x, y, z = c["x"], c["y"], c["z"]
    if back:
        # placed facing +x (yaw -90): its back is towards -x. A block's middle 0.1 to 1.1 behind the tail, never on its line:
        # at x - 3.6 the parked cagouille's tail and the player were both at 1400.5, and rounding chose trunk or wheel
        cx, _, _, _, hz, _ = c["outline"]
        sx, sz = cx - hz - 0.6, z
    else:
        sx, sz = x, z + side * 2.4
    p = qol.player(who)
    p.aim(int(sx // 1), GROUND, int(sz // 1), at=(int(x // 1), GROUND, int(z // 1)), dy=0.6, sneaking=sneaking)
    return p


def assert_beside(qol, who, cid, what):
    """Out of the car (supervisor ruling 2026-12-22): feet on the ground, outside the car's box seen from above, not on its roof."""
    st = qol.con.player(who)
    assert st["vehicle"] is None, f"{what}: {who} still rides"
    cx, cz, yaw, hx, hz, floor = car(qol, cid)["outline"]
    r = math.radians(yaw)
    dx, dz = st["x"] - cx, st["z"] - cz
    along, across = dx * -math.sin(r) + dz * math.cos(r), dx * math.cos(r) + dz * math.sin(r)
    assert abs(along) >= hz + 0.3 or abs(across) >= hx + 0.3, f"{what}: {who} inside the car's box ({along:.2f}, {across:.2f})"
    assert abs(st["y"] - floor) <= 1.01, f"{what}: {who}'s feet at {st['y']}, the car's floor at {floor}"
    below = qol.con.block(math.floor(st["x"]), math.floor(st["y"] - 0.01), math.floor(st["z"]))["type"]
    assert not below.endswith("air"), f"{what}: {who} stands on {below}"


def bot(qol, who, *args):
    return qol.con.test("state", "car-bot", who, *args)


def drive(qol, who, cid, throttle, steer=0.0, seconds=3.0, brake=0.0):
    bot(qol, who, "drive", throttle, steer, brake)
    time.sleep(seconds)
    bot(qol, who, "drive", 0, 0, 1)
    time.sleep(1.0)
    return car(qol, cid)


def seat_in(qol, who, cid, seat=0):
    c = car(qol, cid)
    net = c["net"]
    if c["riders"].count(who) == 0:                          # (a seat is only taken from within 6 blocks)
        qol.con.run(f"tp {who} {c['x']:.2f} {GROUND} {c['z'] + 2.5:.2f}")
        time.sleep(0.3)
    bot(qol, who, "on")
    bot(qol, who, "in", net, seat)
    wait(lambda: car(qol, cid)["riders"][seat] == who, f"{who} in seat {seat}")
    if seat == 0:
        wait(lambda: bot(qol, who)["driving"], f"{who} has the wheel")
        bot(qol, who, "drive", 0, 0, 0)                      # hands off: drive() leaves the brake held, and a held
        #                                                      brake at a standstill is reverse (the wall test reversed
        #                                                      at 7 m/s for its first second: e2e 2026-12-22)


# ---------------------------------------------------------------------------------------------- the loop

def test_cars_are_on_with_every_launch_model_and_its_recipes(cars):
    g = garage(cars)
    assert g["on"], g["why"]
    assert sorted(g["models"]) == sorted(["quad", "cagouille", "crocodile", "prospector", "diplomat", "diplomat_estate", "hippo",
                                          "highwayman", "thunderclap", "vandal", "longhauler"])
    assert g["recipes"], "tyre + repair kit recipes registered in the season world"
    assert g["unknown"] == [], f"cost keys that are no item: {g['unknown']}"


def test_build_park_drive_burn_fuel_wear_tyres_crash_repair_pickup(cars):
    q = cars
    led = q.ledger(AREA)
    cid = build(q)
    before = led.totals()
    placed = park(q)
    assert placed["car"] == cid and placed["gen"] == 2
    c = car(q, cid)
    assert c["state"] == "PLACED" and c["live"] and held_car(q, A) == {}
    led.assert_conserved(before, {"paper": -1})              # the item became the car

    seat_in(q, A, cid)
    fuel0, x0 = car(q, cid)["fuel"], car(q, cid)["x"]
    lx0 = car(q, cid)["lx"]
    bot(q, A, "drive", 1.0, 0, 0)                            # the first launch after getting in, traced (feel: W must pull at once)
    t0, trace = time.time(), []
    while time.time() - t0 < 4:
        cc = car(q, cid)
        trace.append(f"{time.time() - t0:.2f}s thr {cc['throttle']:.2f} run {cc['running']} parked {cc['parked']} step {cc['steps']} {cc['speed']:.2f}m/s {cc['lx'] - lx0:.2f}m")
        time.sleep(0.1)
    print("FIRST LAUNCH", " | ".join(trace))
    bot(q, A, "drive", 0, 0, 1)
    time.sleep(1.0)
    c = car(q, cid)
    assert abs(c["x"] - x0) > 15, f"it drove: {x0} → {c['x']}"
    assert c["fuel"] < fuel0, "driving burns fuel"
    assert max(c["wear"]) > 0, "driving wears tyres"
    assert bot(q, A)["corrections"] <= 2, "an honest driver is (almost) never corrected"

    # empty tank: the engine won't pull
    q.con.test("state", "garage-set", cid, "fuel", 0)
    time.sleep(1)
    x1 = car(q, cid)["x"]
    c = drive(q, A, cid, 1.0, 0, 3)
    assert abs(c["x"] - x1) < 2.5, f"no fuel, no driving ({x1} → {c['x']})"

    # refuel from outside with coal: whole stack as fits
    bot(q, A, "out")
    wait(lambda: car(q, cid)["riders"][0] == "", "A out")
    q.scene.give(A, "coal", 5)
    q.con.run(f"item replace entity {A} weapon.mainhand with coal 5")
    mark = q.con.mark
    p = look_at_car(q, A, cid)
    p.use()
    ev = wait(lambda: events(q, mark, "refuelled"), "refuelled")[0]
    assert ev["items"] >= 1 and car(q, cid)["fuel"] > 0

    # a crash into a wall hurts the car
    seat_in(q, A, cid)
    c = car(q, cid)
    wx = int(c["x"]) + 14
    q.scene.fill(wx, GROUND, int(c["z"]) - 4, wx, GROUND + 3, int(c["z"]) + 4, "stone")
    h0 = c["health"]
    bot(q, C, "on")                                          # a watcher: hears the wall crash too (FX_CRASH for block hits)
    q.con.run(f"tp {C} {c['x']:.1f} {GROUND} {c['z'] + 8:.1f}")
    t0, trace = time.time(), []
    while time.time() - t0 < 1:                              # (before the throttle: the launch trace starts here)
        cc = car(q, cid)
        trace.append(f"{time.time() - t0 - 1:.2f}s thr {cc['throttle']:.2f} step {cc['steps']} {cc['speed']:.2f}m/s {cc['lx'] - c['lx']:.2f}m")
        time.sleep(0.2)
    fx0 = bot(q, C)["crashFx"]
    mark = q.con.mark
    bot(q, A, "drive", 1.0, 0, 0)                            # full throttle until it meets the wall 14 m ahead
    t0, hurt = time.time(), []                               # (4 s of throttle only just got there: the launch, printed)
    while not hurt and time.time() - t0 < 10:
        cc = car(q, cid)
        trace.append(f"{time.time() - t0:.2f}s thr {cc['throttle']:.2f} step {cc['steps']} {cc['speed']:.2f}m/s {cc['lx'] - c['lx']:.2f}m")
        hurt = events(q, mark, "hurt")
        time.sleep(0.2)
    print("LAUNCH", " | ".join(trace))
    assert hurt, "the wall crash hurts the car"
    bot(q, A, "drive", 0, 0, 1)
    time.sleep(1.0)
    assert hurt and car(q, cid)["health"] < h0, f"crash damage: {hurt}"
    assert bot(q, C)["crashFx"] > fx0, "the watcher was told of the wall crash"
    bot(q, A, "out")
    wait(lambda: car(q, cid)["speed"] < 0.3, "it stopped rolling after the bounce", timeout=15)

    # repair kit: 3 s, interruptible, used up only on completion
    q.con.run(f"item replace entity {A} weapon.mainhand with air")      # (before the kit: it may land in the hand)
    q.con.run(f"clear {A} coal")
    q.con.test("state", "garage-part", A, "repair_kit", 1)
    slot = next(int(s) for s, it in q.con.inv(A)["slots"].items() if it["type"] == "iron_nugget")
    q.con.run(f"item replace entity {A} hotbar.0 from entity {A} container.{slot}")
    q.con.run(f"item replace entity {A} container.{slot} with air") if slot != 0 else None
    q.scene.fill(wx, GROUND, int(c["z"]) - 4, wx, GROUND + 3, int(c["z"]) + 4, "air")
    mark = q.con.mark
    p = look_at_car(q, A, cid)
    p.use()
    wait(lambda: events(q, mark, "repaired"), "repaired", timeout=8)
    assert car(q, cid)["health"] > h0 - 0.01 or car(q, cid)["health"] >= h0
    assert not any(it["type"] == "iron_nugget" for it in q.con.inv(A)["slots"].values()), "the kit is used up"

    # pickup: sneak + empty hand, owner only
    q.con.run(f"item replace entity {A} hotbar.0 with air")
    before = led.totals()
    mark = q.con.mark
    p = look_at_car(q, A, cid, sneaking=True)
    p.sneak(True)
    p.use()
    p.sneak(False)
    wait(lambda: events(q, mark, "picked-up"), "picked up")
    c = car(q, cid)
    assert c["state"] == "ITEM" and not c["owed"] and list(held_car(q, A).values()) == [(cid, c["gen"])]
    led.assert_conserved(before, {"paper": 1})


def test_only_the_owner_picks_up_and_hears_when_someone_else_drives(cars):
    q = cars
    cid = build(q)
    park(q)
    mark = q.con.mark
    p = look_at_car(q, B, cid, side=1, sneaking=True)
    p.sneak(True)
    p.use()
    p.sneak(False)
    time.sleep(1)
    assert car(q, cid)["state"] == "PLACED", "B can't pocket A's car"
    # (main's Hints take turns, 2140c36: when B's car-enter hint has just shown, this one follows it about 3 s later)
    wait(lambda: msgs(q, mark, B, "hint-car-not-yours") or msgs(q, mark, B, "car-not-yours"), "B told whose car it is")
    mark = q.con.mark
    seat_in(q, B, cid)                                       # but B can drive it away
    wait(lambda: msgs(q, mark, A, "car-stolen"), "A told who drives it")
    drive(q, B, cid, 1.0, 0, 2)
    bot(q, B, "out")
    wait(lambda: msgs(q, mark, A, "car-left"), "A told where it was left")
    assert len(msgs(q, mark, A, "car-stolen")) == 1


def test_a_car_given_away_belongs_to_whoever_parks_it(cars):
    """Supervisor ruling 2026-12-22: the item is tradeable and carries no owner; placing makes the car yours."""
    q = cars
    cid = build(q)                                           # A builds it...
    src = next(iter(held_car(q, A)))
    q.con.run(f"item replace entity {B} hotbar.0 from entity {A} container.{src}")   # ...and hands the item to B
    q.con.run(f"item replace entity {A} container.{src} with air")
    assert held_car(q, A) == {} and len(held_car(q, B)) == 1
    bot(q, B, "on")
    park(q, who=B)
    c = car(q, cid)
    assert c["owner"] == B, c
    wait(lambda: any(o["id"] == cid for o in bot(q, B)["own"]), "B's map has the car")
    bot(q, A, "on")
    time.sleep(0.5)
    assert all(o["id"] != cid for o in bot(q, A)["own"]), "A's map doesn't"
    # A may drive it (anyone can), B hears of it; A can't pocket it
    mark = q.con.mark
    seat_in(q, A, cid)
    wait(lambda: msgs(q, mark, B, "car-stolen"), "B told who drives it")
    assert not msgs(q, mark, A, "car-stolen")
    bot(q, A, "out")
    wait(lambda: car(q, cid)["riders"][0] == "", "A out")
    mark = q.con.mark
    p = look_at_car(q, A, cid, side=1, sneaking=True)
    p.sneak(True)
    p.use()
    p.sneak(False)
    time.sleep(1)
    assert car(q, cid)["state"] == "PLACED", "A built it but can't pocket B's car"
    assert msgs(q, mark, A, "hint-car-not-yours") or msgs(q, mark, A, "car-not-yours")
    # it counts against B's three: with two more of B's own, B has 3 out
    for _ in range(2):
        q.con.test("state", "garage-build", B, "quad")
    held = held_car(q, B)
    assert len(held) == 2
    park(q, who=B, at=(X - 10, Z + 10))
    park(q, who=B, at=(X - 10, Z - 10))
    assert sum(1 for c in garage(q)["cars"] if c["owner"] == B and c["state"] == "PLACED") == 3
    q.con.test("state", "garage-build", B, "quad")
    to_hand(q, B)
    mark = q.con.mark
    pb = q.player(B)
    pb.aim(X - 14, GROUND, Z + 20, at=(X - 10, GROUND - 1, Z + 20), dy=1.0)
    pb.use()
    wait(lambda: msgs(q, mark, B, "car-limit"), "B's 4th refused")
    q.con.test("state", "garage-build", A, "quad")
    assert len(held_car(q, A)) == 1
    park(q, who=A, at=(X + 12, Z + 12))                     # A's own count is untouched by the car A built for B


def test_a_click_at_a_rear_door_takes_that_seat(cars):
    """Supervisor ruling: the seat is the free one nearest to where the car was clicked (here a four-seater's rear door
    on the far side from the driver), never the first free seat by number."""
    q = cars
    cid = build(q, model="cagouille")
    park(q)
    c = car(q, cid)
    seat = 3                                                 # the rear seat on the passenger side
    sx, sy, sz = c["seatsAt"][seat]
    side = 1 if sz > c["z"] else -1                          # placed facing +x: the doors face ±z
    fx, fy, fz = sx, GROUND, sz + side * 2.4                 # straight out from that seat (exact, not block centres:
    eye = fy + 1.62                                          # front and rear seats are less than a block apart)
    dx, dy, dz = sx - fx, sy + 0.4 - eye, sz - fz
    yaw = -math.degrees(math.atan2(dx, dz))
    pitch = -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
    p = q.player(B)
    p.grab()
    q.con.run(f"tp {B} {fx:.3f} {fy} {fz:.3f} {yaw:.3f} {pitch:.3f}")
    p.page.wait_for_timeout(500)
    p.use()
    wait(lambda: car(q, cid)["riders"][seat] == B, f"B sits in seat {seat}: {car(q, cid)['riders']}")
    assert car(q, cid)["riders"][0] == "", "not the driver's seat, though it was free"
    # sneak out: beside that door (not on the roof, as vanilla would), on the ground
    p.sneak(True)
    wait(lambda: car(q, cid)["riders"][seat] == "", "B is out")
    p.sneak(False)
    time.sleep(0.4)
    assert_beside(q, B, cid, "out of a rear seat")
    st = q.con.player(B)
    assert (st["z"] - c["z"]) * side > 0, f"on that seat's side of the car: z {st['z']} vs the car's {c['z']}"
    assert abs(st["x"] - sx) < 0.6, f"level with the seat it left: x {st['x']} vs {sx}"


def test_a_click_on_the_bonnet_drives_and_with_the_wheel_taken_rides(cars):
    """Supervisor ruling 2026-12-22 (core/CarSeats): only a door picks a seat; a click on the front (or the back, the
    roof, the bonnet) takes the wheel if it is free, else the nearest free seat. Here the bonnet, from in front, on the
    passenger's side: B drives; then C, the same click, gets the front passenger seat (nearest to that spot)."""
    q = cars
    cid = build(q, model="cagouille")
    park(q)
    c = car(q, cid)
    ox, oy, oz, yaw0, hx, hz = c["outline"][0], c["outline"][5], c["outline"][1], c["outline"][2], c["outline"][3], c["outline"][4]
    px, py, pz = c["seatsAt"][1]                             # the front passenger seat: aim at the bonnet ahead of it
    fx = ox + (hz + 2.2)                                      # placed facing +x: the front is +x
    tx, ty, tz = ox + hz - 0.3, oy + 0.9, pz
    for who, seat in ((B, 0), (C, 1)):
        eye = GROUND + 1.62
        dx, dy, dz = tx - fx, ty - eye, tz - pz
        yaw = -math.degrees(math.atan2(dx, dz))
        pitch = -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
        p = q.player(who)
        p.grab()
        q.con.run(f"tp {who} {fx:.3f} {GROUND} {pz:.3f} {yaw:.3f} {pitch:.3f}")
        p.page.wait_for_timeout(500)
        m3 = q.con.mark
        p.use()
        try:
            wait(lambda: car(q, cid)["riders"][seat] == who, f"{who} in seat {seat}")
        except AssertionError:
            st = q.con.player(who)
            raise AssertionError(f"{who} not in seat {seat}: riders {car(q, cid)['riders']}; stood at {st['x']:.2f} {st['y']:.2f} "
                                 f"{st['z']:.2f}, looked {st.get('yaw')} {st.get('pitch')} (sent {yaw:.1f} {pitch:.1f}), aimed at "
                                 f"{tx:.2f} {ty:.2f} {tz:.2f}; outline {c['outline']}; car at {c['x']:.2f} {c['y']:.2f} {c['z']:.2f}; "
                                 f"clicks that reached the server {events(q, m3, 'entity-click')}; click boxes {car(q, cid).get('clickBoxes')}") from None
        assert car(q, cid)["riders"].count(who) == 1


def test_a_passenger_moves_seats_and_takes_the_wheel_from_inside(cars):
    """C_ENTER from a rider of that car (supervisor 2026-12-22): a free seat → they move, the driver's seat too (the
    owner hears someone drives it, once); a taken seat → the line; the trunk place is never reached from a seat."""
    q = cars
    cid = q.con.test("state", "garage-spawn", A, "cagouille", X + 2, GROUND, Z)["id"]
    seat_in(q, B, cid, seat=1)
    seat_in(q, C, cid, seat=2)
    net = car(q, cid)["net"]
    mark = q.con.mark
    bot(q, B, "in", net, 2)                                    # taken by C
    wait(lambda: msgs(q, mark, B, "car-seat-taken"), "B told the seat is taken")
    assert car(q, cid)["riders"][1] == B
    bot(q, B, "in", net, car(q, cid)["seats"])                 # the trunk place: not from a seat
    time.sleep(1)
    assert car(q, cid)["riders"][1] == B and car(q, cid)["riders"][car(q, cid)["seats"]] == ""
    bot(q, B, "in", net, 0)                                    # the wheel, from inside
    wait(lambda: car(q, cid)["riders"][0] == B, "B took the wheel from the passenger seat")
    assert car(q, cid)["riders"][1] == ""
    wait(lambda: bot(q, B)["driving"], "B has the wheel")
    wait(lambda: msgs(q, mark, A, "car-stolen"), "A hears B drives it")
    time.sleep(0.5)
    assert len(msgs(q, mark, A, "car-stolen")) == 1, "once"


def test_owner_markers_go_to_the_owner_and_nobody_else(cars):
    q = cars
    bot(q, A, "on")
    bot(q, B, "on")
    cid = build(q)
    park(q)
    wait(lambda: any(o["id"] == cid for o in bot(q, A)["own"]), "A's map has the car")
    mine = next(o for o in bot(q, A)["own"] if o["id"] == cid)
    assert mine["world"] == "minecraft:overworld", f"the dimension key, not the world's folder name: {mine['world']}"
    seat_in(q, B, cid)
    wait(lambda: any(o["id"] == cid and o["flags"] & 1 for o in bot(q, A)["own"]), "A sees someone else drives it")
    assert bot(q, B)["owns"] == 0 or all(o["id"] != cid for o in bot(q, B)["own"]), "B never gets A's S_OWN"
    bot(q, C, "on")                                          # (a hello is answered with your own list: empty for C)
    time.sleep(0.5)
    assert bot(q, C)["own"] == [], "C never gets A's S_OWN"


def test_three_cars_out_at_most(cars):
    q = cars
    ids = [build(q) for _ in range(4)]
    for i, cid in enumerate(ids[:3]):
        park(q, at=(X + 8 * i, Z))
    to_hand(q, A)
    mark = q.con.mark
    p = q.player(A)
    p.aim(X - 14, GROUND, Z + 10, at=(X - 10, GROUND - 1, Z + 10), dy=1.0)
    p.use()
    wait(lambda: msgs(q, mark, A, "car-limit"), "4th refused")
    assert car(q, ids[3])["state"] == "ITEM" and len(held_car(q, A)) == 1


def test_two_players_fight_for_the_wheel(cars):
    q = cars
    cid = build(q, model="cagouille")
    park(q)
    net = car(q, cid)["net"]
    bot(q, A, "on")
    bot(q, B, "on")
    bot(q, A, "in", net, 0)
    bot(q, B, "in", net, 0)
    time.sleep(1.5)
    r = car(q, cid)["riders"]
    assert r.count(A) + r.count(B) >= 1 and r[0] in (A, B)
    driving = [n for n in (A, B) if bot(q, n)["driving"]]
    assert len(driving) == 1, f"exactly one has the wheel: {driving}, riders {r}"


# ---------------------------------------------------------------------------------------------- dupes

def test_a_stale_copy_turns_to_wreckage(cars):
    q = cars
    cid = build(q)
    gen = car(q, cid)["gen"]
    q.con.test("state", "garage-copy", A, cid, gen)          # a clone of the real item (same id + gen)
    assert len(held_car(q, A)) == 2
    park(q)
    mark = q.con.mark
    park_again = q.player(A)
    src = next(iter(held_car(q, A)))
    q.con.run(f"item replace entity {A} hotbar.0 from entity {A} container.{src}")
    if src != 0:
        q.con.run(f"item replace entity {A} container.{src} with air")
    park_again.aim(X - 14, GROUND, Z + 10, at=(X - 10, GROUND - 1, Z + 10), dy=1.0)
    park_again.use()
    wait(lambda: events(q, mark, "stale"), "the clone is refused")
    assert held_car(q, A) == {}, "the clone became wreckage"
    assert sum(1 for c in garage(q)["cars"] if c["state"] == "PLACED") == 1


def test_an_old_generation_item_is_worthless(cars):
    q = cars
    cid = build(q)
    q.con.test("state", "garage-copy", A, cid, 0)            # a forged/old generation
    slots = held_car(q, A)
    old = next(s for s, (i, g) in slots.items() if g == 0)
    q.con.run(f"item replace entity {A} hotbar.0 from entity {A} container.{old}")
    if old != 0:
        q.con.run(f"item replace entity {A} container.{old} with air")
    mark = q.con.mark
    p = q.player(A)
    p.aim(X - 4, GROUND, Z, at=(X, GROUND - 1, Z), dy=1.0)
    p.use()
    wait(lambda: events(q, mark, "stale"), "old gen refused")
    assert car(q, cid)["state"] == "ITEM"


def test_restore_gives_one_item_and_makes_the_parked_car_vanish(cars):
    q = cars
    cid = build(q)
    park(q)
    said = q.con.test("state", "garage-restore", cid)["said"]
    assert "goes back" in said
    wait(lambda: held_car(q, A), "the item back")
    c = car(q, cid)
    assert c["state"] == "ITEM" and not c["live"]
    assert list(held_car(q, A).values()) == [(cid, c["gen"])]


def test_trunk_travels_with_the_car_and_nothing_doubles(cars):
    q = cars
    led = q.ledger(AREA)
    cid = build(q, model="cagouille")
    park(q)
    q.scene.give(A, "diamond", 7)
    before = led.totals()
    p = look_at_car(q, A, cid, back=True)
    p.open_screen(p.use)
    # shift-click the diamonds into the trunk (2 rows: 9 storage slots, then the trunk-place row; hotbar from 18 + 27)
    slot = next(int(s) for s, it in q.con.inv(A)["slots"].items() if it["type"] == "diamond")
    p.click(p.container_slot_xy(2, 18 + 27 + slot if slot < 9 else 18 + slot - 9))   # pick the stack up...
    time.sleep(0.3)
    p.click(p.container_slot_xy(2, 0))                       # ...and put it in the trunk's first slot
    time.sleep(0.6)
    p.close_screen()
    wait(lambda: car(q, cid)["trunk"] == 1, "the diamonds are in the trunk")
    led.assert_conserved(before)
    # pickup and park again: the diamonds come along, once
    mark = q.con.mark
    p = look_at_car(q, A, cid, sneaking=True)
    p.sneak(True)
    p.use()
    p.sneak(False)
    wait(lambda: events(q, mark, "picked-up"), "picked up")
    led.assert_conserved(before, {"paper": 1})               # the car is an item again; the diamonds are in it
    park(q)
    assert car(q, cid)["trunk"] == 1
    led.assert_conserved(before)


def test_a_second_click_on_an_open_trunk_neither_doubles_nor_loses(cars):
    """Audit hole 1 (2026-12-22): a second entity click on the car's back while the trunk screen is open (a modified
    client at will, a held right-click on a slow link) reopened the trunk on top of itself; the close of the first view
    let go of the trunk, and the screen left open was an orphan: what was taken from it stayed in the trunk (a dupe),
    what was put in was lost. Take the diamonds out after the second click: they leave the trunk; put one back in: it is
    there."""
    q = cars
    led = q.ledger(AREA)
    cid = build(q, model="cagouille")
    park(q)
    q.con.test("state", "garage-set", cid, "trunk", 5)       # 5 diamonds in the trunk's first slot
    before = led.totals()
    p = look_at_car(q, A, cid, back=True)
    p.open_screen(p.use)
    time.sleep(0.5)                                          # (past the 250 ms click guard)
    q.con.test("state", "garage-click", A, cid)              # the second click, the screen still open
    time.sleep(0.5)
    p.click(p.container_slot_xy(2, 0), shift=True)          # the diamonds into A's inventory
    time.sleep(0.6)
    p.close_screen()
    time.sleep(0.5)
    led.assert_conserved(before)
    assert car(q, cid)["trunk"] == 0, "taken out: no longer in the trunk"
    # put one back: it is there
    p = look_at_car(q, A, cid, back=True)
    p.open_screen(p.use)
    time.sleep(0.5)
    q.con.test("state", "garage-click", A, cid)
    time.sleep(0.5)
    slot = next(int(s) for s, it in q.con.inv(A)["slots"].items() if it["type"] == "diamond")
    p.click(p.container_slot_xy(2, 18 + 27 + slot if slot < 9 else 18 + slot - 9), shift=True)
    time.sleep(0.6)
    p.close_screen()
    wait(lambda: car(q, cid)["trunk"] == 1, "put back: in the trunk")
    led.assert_conserved(before)


def test_a_killed_car_entity_takes_its_open_trunk_screen_with_it(cars):
    """Audit hole 2 (2026-12-22): an op's /kill of the car's root entity: the car stands up again from the registry, and
    the trunk screen someone had open closes with it (it was left open on the old car: a second inventory on the same
    trunk, so what was taken from it stayed in the new one)."""
    q = cars
    led = q.ledger(AREA)
    cid = build(q, model="cagouille")
    park(q)
    q.con.test("state", "garage-set", cid, "trunk", 5)
    before = led.totals()
    p = look_at_car(q, A, cid, back=True)
    p.open_screen(p.use)
    time.sleep(0.5)
    mark = q.con.mark
    q.con.run(f"kill {q.con.test('state', 'garage-root', cid)['uuid']}")
    wait(lambda: events(q, mark, "entity-gone"), "the car's entity is gone")
    wait(lambda: car(q, cid)["live"], "it stands again", timeout=10)
    c = car(q, cid)
    q.con.run(f"tp {A} {c['x'] - 3.6:.2f} {GROUND} {c['z'] + 1.5:.2f}")   # (aside: B opens the car that stood up)
    pb = look_at_car(q, B, cid, back=True)
    pb.open_screen(pb.use)
    time.sleep(0.5)
    p.click(p.container_slot_xy(2, 0), shift=True)          # A takes from the old screen, if it is still open,
    time.sleep(0.6)
    pb.click(pb.container_slot_xy(2, 0), shift=True)        # B from the new one
    time.sleep(0.6)
    p.close_any_screen()
    pb.close_any_screen()
    time.sleep(0.5)
    led.assert_conserved(before)                             # (two screens on one trunk: the diamonds twice)


def test_a_car_given_back_while_its_owner_is_dead_arrives_at_respawn(cars):
    """Audit hole 3 (2026-12-22): a car that fell out of the world while its owner (no mailbox) was on the death screen
    stayed owed, with no word, until their next login. Now it arrives when they respawn, with its line."""
    q = cars
    hx, hz = X + 10, Z
    q.scene.fill(hx - 2, GROUND - 4, hz - 3, hx + 3, GROUND - 1, hz + 3, "air")   # through the world's floor
    try:
        cid = q.con.test("state", "garage-spawn", A, "cagouille", X + 2, GROUND, Z)["id"]
        q.con.run(f"kill {A}")
        wait(lambda: q.con.player(A).get("dead"), "A is on the death screen")
        mark = q.con.mark
        q.con.test("state", "garage-pose", cid, hx + 0.5, GROUND + 0.5, hz + 0.5, -90, 0, 0)
        wait(lambda: events(q, mark, "given-back"), "the car is given back", timeout=15)
        assert car(q, cid)["owed"], "owed while its owner is dead"
        q.con.test("state", "garage-respawn", A)
        wait(lambda: cid in [i for i, _ in held_car(q, A).values()], "A has it after respawning", timeout=10)
        assert msgs(q, mark, A, "car-returned"), "with its line"
        assert not car(q, cid)["owed"]
    finally:
        q.scene.fill(hx - 2, GROUND - 4, hz - 3, hx + 3, GROUND - 4, hz + 3, "bedrock")
        q.scene.fill(hx - 2, GROUND - 3, hz - 3, hx + 3, GROUND - 2, hz + 3, "dirt")
        q.scene.fill(hx - 2, GROUND - 1, hz - 3, hx + 3, GROUND - 1, hz + 3, "grass_block")
        q.con.run(f"tp {A} {X - 30.5} {GROUND} {Z + 0.5}")


def test_an_owed_car_a_hopper_collects_is_no_longer_owed_and_no_mob_takes_one(cars):
    """Audit hole 4 (2026-12-22): a car handed back to a full inventory lies on the ground, owed until someone takes it.
    A hopper that collected it left it owed: the owner's next login gave it again and the hopper's copy turned to
    wreckage. A hopper taking it settles it like a player does; a mob (here an allay, which takes paper) never takes
    a car item, or the car would leave with the mob."""
    q = cars
    hx, hz = X + 10, Z
    q.con.run(f"setblock {hx} {GROUND} {hz} hopper")
    q.scene.fill(hx - 2, GROUND - 4, hz + 3, hx + 3, GROUND - 1, hz + 8, "air")   # a hole for the car to fall out of
    try:
        cid = q.con.test("state", "garage-spawn", A, "cagouille", X + 2, GROUND, Z)["id"]
        q.con.run(f"tp {A} {hx + 0.5} {GROUND + 1} {hz + 0.5}")                    # on the hopper,
        q.con.run(f"give {A} dirt {36 * 64}")                                     # a full inventory
        time.sleep(0.5)
        mark = q.con.mark
        q.con.test("state", "garage-pose", cid, hx + 0.5, GROUND + 0.5, hz + 5.5, -90, 0, 0)
        wait(lambda: events(q, mark, "given-back"), "the car is given back", timeout=15)
        hopper = lambda: [it for it in q.con.container(hx, GROUND, hz)["slots"].values() if it["type"] == "paper"]
        wait(hopper, "the hopper took the car item", timeout=10)
        gen = car(q, cid)["gen"]
        wait(lambda: not car(q, cid)["owed"], "no longer owed once the hopper has it", timeout=5)
        q.con.run(f"kill {A}")                                # a respawn (and a login) asks what is still owed
        wait(lambda: q.con.player(A).get("dead"), "A is dead")
        q.con.test("state", "garage-respawn", A)
        time.sleep(1.5)
        assert car(q, cid)["gen"] == gen, "the hopper's copy is still the car"
        # a mob: an allay holding paper flies to paper on the ground; never to a car item
        q.con.run(f"setblock {hx} {GROUND} {hz} grass_block")
        q.con.run(f"clear {A}")
        c2 = q.con.test("state", "garage-spawn", A, "quad", X + 2, GROUND, Z + 6)["id"]
        q.con.run(f"give {A} dirt {36 * 64}")
        q.con.run(f"tp {A} {hx + 0.5} {GROUND} {hz + 0.5}")
        time.sleep(0.5)
        q.con.run(f"summon allay {hx + 0.5} {GROUND + 1} {hz + 2.5} {{equipment:{{mainhand:{{id:\"minecraft:paper\",count:1}}}}}}")
        mark = q.con.mark
        q.con.test("state", "garage-pose", c2, hx + 0.5, GROUND + 0.5, hz + 5.5, -90, 0, 0)
        wait(lambda: events(q, mark, "given-back"), "the quad is given back", timeout=15)
        time.sleep(4)
        assert car(q, c2)["owed"], "still owed: on the ground, not taken by the allay"
    finally:
        q.con.run("kill @e[type=allay]")
        q.con.run(f"setblock {hx} {GROUND} {hz} grass_block")
        q.scene.fill(hx - 2, GROUND - 4, hz + 3, hx + 3, GROUND - 4, hz + 8, "bedrock")
        q.scene.fill(hx - 2, GROUND - 3, hz + 3, hx + 3, GROUND - 2, hz + 8, "dirt")
        q.scene.fill(hx - 2, GROUND - 1, hz + 3, hx + 3, GROUND - 1, hz + 8, "grass_block")
        q.con.run(f"clear {A}")
        q.con.run(f"tp {A} {X - 30.5} {GROUND} {Z + 0.5}")


def _hover(p, xy):
    """The mouse over a slot, and two of the game's own frames drawn since: a container screen takes the hovered slot
    from the mouse position when it draws, so a key pressed at once went to the slot under the last click (hotbar 0:
    the off-hand key swapped the box back there, a move no trunk rule sees; e2e 2026-12-23 under load)."""
    p.g.js("() => { if (!window.__smpGf) window.__smpGf = []; }")
    p.page.mouse.move(*xy)
    n = p.g.js("() => window.__smpGf.length")
    wait(lambda: p.g.js("() => window.__smpGf.length") >= n + 2, "two frames drawn with the mouse over the slot", timeout=10, step=0.02)


def test_saves_are_one_a_tick_and_a_trunk_takes_a_megabyte_at_most(cars):
    """Audit hole 5 (2026-12-22): every trunk click and every hit wrote the whole cars.yml (a click: synchronously, with
    an fsync, on the main thread). Changes now mark, and the next tick writes once: 40 hits in one tick are one write.
    And every trunk rides in cars.yml whole (and in one packet when opened): a shulker of full written books is megabytes
    (27 such books: 6 MB, which no client can even hold), so a trunk holds 1 MB at most; the rest is refused with a line."""
    q = cars
    cid = build(q, model="cagouille")
    park(q)
    w0 = q.con.test("state", "garage-writes")["writes"]
    r = q.con.test("state", "garage-hurt", cid, 40, 0.1)
    assert r["writesNow"] == 0, "nothing written in the tick of the hits"
    time.sleep(0.5)
    assert q.con.test("state", "garage-writes")["writes"] - w0 == 1, "one write for 40 hits"
    # the heavy shulker
    q.con.run(f"clear {A}")
    sizes = q.con.test("state", "garage-heavy", A, 7)        # (27 such books: 6 MB, and the player was kicked: packet too large)
    print("HEAVY", sizes)
    assert sizes["box"] > 1 << 20, f"the test shulker is over the trunk's megabyte: {sizes}"
    led = q.ledger(AREA)
    before = led.totals()
    p = look_at_car(q, A, cid, back=True)
    mark = q.con.mark
    p.open_screen(p.use)
    time.sleep(0.5)
    slot = next(int(s) for s, it in q.con.inv(A)["slots"].items() if it["type"] == "shulker_box")
    assert slot == 0, f"the box is in the first hotbar slot (the number key below): {slot}"
    box_xy, trunk0 = p.container_slot_xy(2, 18 + 27), p.container_slot_xy(2, 0)

    def refused(how, n):
        wait(lambda: len(msgs(q, mark, A, "car-trunk-heavy")) >= n, f"too much for the trunk ({how}): the line")
        led.assert_conserved(before)
        assert car(q, cid)["trunk"] == 0, f"{how}: nothing went in"
        assert q.con.inv(A)["slots"].get("0", {}).get("type") == "shulker_box", f"{how}: the box is still A's, where it was"
    p.click(box_xy, shift=True)                              # shift-click
    refused("shift-click", 1)
    _hover(p, trunk0)                                        # the number key over a trunk slot
    p.key("1")
    refused("number key", 2)
    p.click(box_xy)                                          # picked up, put down on a trunk slot
    p.click(trunk0)
    wait(lambda: len(msgs(q, mark, A, "car-trunk-heavy")) >= 3, "too much for the trunk (a click): the line")
    p.click(box_xy)                                          # (back where it was: the cursor kept it)
    refused("click", 3)
    hows = lambda: [e["how"] for e in events(q, mark, "trunk-heavy")]       # noqa: E731 (which path refused it)
    assert hows() == ["SHIFT_LEFT", "NUMBER_KEY", "LEFT"], hows()
    # the off-hand key over a trunk slot, the box in the off hand
    q.con.run(f"item replace entity {A} weapon.offhand from entity {A} hotbar.0")
    q.con.run(f"item replace entity {A} hotbar.0 with air")
    wait(lambda: q.con.inv(A)["slots"].get("40", {}).get("type") == "shulker_box", f"the box in A's off hand ({list(q.con.inv(A)['slots'])})")
    _hover(p, trunk0)
    p.key("f")
    try:
        wait(lambda: len(hows()) >= 4, "the off-hand key is answered")
    except AssertionError:
        raise AssertionError(f"the off-hand key was not refused: paths {hows()}, trunk {car(q, cid)['trunk']}, A's slots "
                             f"{ {k: v['type'] for k, v in q.con.inv(A)['slots'].items()} }") from None
    assert hows()[3:] == ["SWAP_OFFHAND"], f"refused as the off-hand key: {hows()}"
    wait(lambda: len(msgs(q, mark, A, "car-trunk-heavy")) >= 4, "too much for the trunk (the off-hand key): the line")
    led.assert_conserved(before)
    assert car(q, cid)["trunk"] == 0, "off-hand key: nothing went in"
    assert q.con.inv(A)["slots"].get("40", {}).get("type") == "shulker_box", "off-hand key: the box is still in A's off hand"
    p.close_screen()
    q.con.run(f"clear {A}")
    # a drag. One item can't be dragged (held over one slot and moved, this client sends a plain click: the path above),
    # so: a box of four of the books goes in (under the megabyte), then two more of the books are dragged over two trunk
    # slots, one each: together over the megabyte, refused as a drag, both still on the cursor
    sizes = q.con.test("state", "garage-heavy", A, 4, 2)
    assert sizes["box"] < 1 << 20 < sizes["box"] + sizes["book"], sizes
    wait(lambda: {q.con.inv(A)["slots"].get(k, {}).get("type") for k in ("0", "1")} == {"shulker_box", "written_book"},
         f"the box and the two books in A's first slots ({ {k: v['type'] for k, v in q.con.inv(A)['slots'].items()} })")
    assert q.con.inv(A)["slots"]["1"]["amount"] == 2
    before = led.totals()
    mark = q.con.mark
    p = look_at_car(q, A, cid, back=True)
    p.open_screen(p.use)
    time.sleep(0.5)
    p.click(p.container_slot_xy(2, 18 + 27), shift=True)
    wait(lambda: car(q, cid)["trunk"] == 1, "the lighter box went in")
    assert hows() == [], hows()
    one, two = p.container_slot_xy(2, 1), p.container_slot_xy(2, 2)
    p.click(p.container_slot_xy(2, 18 + 27 + 1))             # the two books on the cursor
    wait(lambda: (q.con.inv(A).get("cursor") or {}).get("amount") == 2, "the two books on A's cursor")
    p.page.mouse.move(*one)
    p.page.mouse.down()
    for i in range(1, 7):
        p.page.mouse.move(one[0] + (two[0] - one[0]) * i / 6, one[1] + (two[1] - one[1]) * i / 6)
        p.page.wait_for_timeout(60)
    p.page.mouse.up()
    try:
        wait(lambda: len(hows()) >= 1, "the drag is answered")
    except AssertionError:
        raise AssertionError(f"the drag was not refused: paths {hows()}, trunk {car(q, cid)['trunk']}, A's cursor "
                             f"{q.con.inv(A).get("cursor")}, lines {len(msgs(q, mark, A, 'car-trunk-heavy'))}") from None
    assert hows() == ["DRAG"], f"refused as a drag: {hows()}"
    wait(lambda: msgs(q, mark, A, "car-trunk-heavy"), "too much for the trunk (a drag): the line")
    assert car(q, cid)["trunk"] == 1, "a drag: nothing more went in"
    assert (q.con.inv(A).get("cursor") or {}).get("amount") == 2, f"both books still on the cursor: {q.con.inv(A).get("cursor")}"
    p.click(p.container_slot_xy(2, 18 + 27 + 1))             # (back into A's slot)
    led.assert_conserved(before)
    p.click(p.container_slot_xy(2, 0), shift=True)           # the box out again
    wait(lambda: car(q, cid)["trunk"] == 0, "the box is out")
    p.close_screen()
    q.con.run(f"clear {A}")

    # a trunk filled before the cap was the rule: it opens, it empties, and nothing more goes in while it is over
    over = q.con.test("state", "garage-overfull", cid, 7)
    assert over["box"] > 1 << 20, over
    assert car(q, cid)["trunk"] == 1
    q.con.run(f"give {A} dirt 1")
    wait(lambda: any(it["type"] == "dirt" for it in q.con.inv(A)["slots"].values()), "A has a dirt block")
    mark = q.con.mark
    p = look_at_car(q, A, cid, back=True)
    p.open_screen(p.use)
    time.sleep(0.5)
    dirt = next(int(s) for s, it in q.con.inv(A)["slots"].items() if it["type"] == "dirt")
    p.click(p.container_slot_xy(2, 18 + 27 + dirt if dirt < 9 else 18 + dirt - 9), shift=True)
    wait(lambda: msgs(q, mark, A, "car-trunk-heavy"), "over the cap already: the dirt is refused")
    p.click(p.container_slot_xy(2, 0), shift=True)           # the box out
    wait(lambda: car(q, cid)["trunk"] == 0, "the over-full trunk emptied")
    assert any(it["type"] == "shulker_box" for it in q.con.inv(A)["slots"].values()), "the box is A's now"
    p.close_screen()
    q.con.run(f"clear {A}")


def test_a_car_the_chunk_wont_take_stays_an_item(cars):
    """Audit nit (2026-12-22): a car is 6 to 9 display entities; where the world refuses them (the test plot's per-chunk
    cap) half a car stood up and vanished every 10 ticks. Now nothing stands: the item stays in the hand, with a line,
    and nothing is left in the world."""
    q = cars
    cid = build(q, model="cagouille")
    q.con.test("state", "garage-refuse", "on")
    try:
        p = q.player(A)
        to_hand(q, A)
        p.aim(X - 4, GROUND, Z, at=(X, GROUND - 1, Z), dy=1.0)
        mark = q.con.mark
        p.use()
        wait(lambda: msgs(q, mark, A, "car-no-room-entities"), "the line: it can't stand here")
        assert events(q, mark, "entities-refused")
        c = car(q, cid)
        assert c["state"] == "ITEM" and not c["live"], c
        assert cid in [i for i, _ in held_car(q, A).values()], "still in A's inventory"
        time.sleep(1.0)
        assert not events(q, mark, "stands"), "nothing stood up"
    finally:
        q.con.test("state", "garage-refuse", "off")
    park(q)                                                  # and where it can stand, it parks as ever
    assert car(q, cid)["live"]


def test_the_saloons_trunk_place_climb_in_store_sneak_out_pickup(cars):
    """The joke seat (owner 2026-12-22): never by seat choice, in through the trunk menu's tenth slot, no items in
    there, the lid bit while the trunk is open, the storage still works with someone inside, sneak out behind the car,
    a pickup puts the rider out and nothing doubles."""
    q = cars
    led = q.ledger(AREA)
    cid = build(q, model="cagouille")
    park(q)
    c = car(q, cid)
    net = c["net"]
    assert c["seats"] == 4 and len(c["riders"]) == 5
    # seat choice never reaches it, even asked for by number
    q.con.run(f"tp {C} {c['x']:.2f} {GROUND} {c['z'] + 2.5:.2f}")
    bot(q, C, "on")
    bot(q, C, "in", net, 4)
    time.sleep(1.0)
    assert car(q, cid)["riders"][4] == "" and C not in car(q, cid)["riders"]
    # B climbs in from the trunk menu
    mark = q.con.mark
    p = look_at_car(q, B, cid, back=True)
    p.open_screen(p.use)
    p.click(p.container_slot_xy(2, 9))
    wait(lambda: car(q, cid)["riders"][4] == B, "B lies in the trunk")
    assert car(q, cid)["inTrunk"]
    wait(lambda: msgs(q, mark, B, "hint-car-trunk-seat"), "the trunk-place hint")
    # no items in there: a snowball stays in the hand
    q.scene.give(B, "snowball", 4)
    bp = q.player(B)
    bp.use()
    time.sleep(0.8)
    assert sum(it["amount"] for it in q.con.inv(B)["slots"].values() if it["type"] == "snowball") == 4
    # A opens the trunk: the lid is open for everyone who sees the car (C's client), and storage works with B inside
    q.scene.give(A, "diamond", 7)
    before = led.totals()
    p = look_at_car(q, A, cid, back=True)
    p.open_screen(p.use)
    wait(lambda: car(q, cid)["lid"], "lid open")
    wait(lambda: bot(q, C)["flags"].get(str(net), 0) & 2, "a watcher has the lid bit")
    slot = next(int(s) for s, it in q.con.inv(A)["slots"].items() if it["type"] == "diamond")
    p.click(p.container_slot_xy(2, 18 + 27 + slot if slot < 9 else 18 + slot - 9))   # pick the stack up...
    time.sleep(0.3)
    p.click(p.container_slot_xy(2, 0))                       # ...and put it in the trunk's first slot
    time.sleep(0.6)
    p.close_screen()
    wait(lambda: car(q, cid)["trunk"] == 1, "the diamonds are in the trunk, B too")
    wait(lambda: not car(q, cid)["lid"], "lid closed")
    wait(lambda: not bot(q, C)["flags"].get(str(net), 0) & 2, "the watcher has it closed")
    led.assert_conserved(before)
    assert car(q, cid)["riders"][4] == B
    # sneak out: behind the car, on the ground
    bp.sneak(True)
    wait(lambda: car(q, cid)["riders"][4] == "", "B is out")
    bp.sneak(False)
    time.sleep(0.4)
    st = q.con.player(B)
    assert st["vehicle"] is None
    assert st["x"] < c["x"] - 1.5, f"put down behind the car (it faces +x): {st['x']} vs {c['x']}"
    assert_beside(q, B, cid, "out of the trunk")
    # in again, then A picks the car up: B is put out, one car item, the diamonds once
    q.con.run(f"tp {A} {c['x']:.2f} {GROUND} {c['z'] - 4:.2f}")   # (A stood where B clicks from: B's click met A, not the car)
    p = look_at_car(q, B, cid, back=True)
    p.open_screen(p.use)
    p.click(p.container_slot_xy(2, 9))
    wait(lambda: car(q, cid)["riders"][4] == B, "B is back in")
    mark = q.con.mark
    p = look_at_car(q, A, cid, sneaking=True)
    p.sneak(True)
    p.use()
    p.sneak(False)
    wait(lambda: events(q, mark, "picked-up"), "picked up with B inside")
    wait(lambda: q.con.player(B)["vehicle"] is None, "B is out")
    time.sleep(0.4)
    st = q.con.player(B)
    assert abs(st["y"] - GROUND) <= 1.01 and not q.con.block(math.floor(st["x"]), math.floor(st["y"] - 0.01), math.floor(st["z"]))["type"].endswith("air"), \
        f"the car was picked up with B inside: B on the ground, not in the air ({st})"
    assert len(held_car(q, A)) == 1
    led.assert_conserved(before, {"paper": 1})
    park(q)
    assert car(q, cid)["trunk"] == 1
    led.assert_conserved(before)


def test_a_power_cut_mid_drive_leaves_one_car_and_the_trunk_once(cars):
    q = cars
    cid = build(q, model="cagouille")
    park(q)
    q.scene.give(A, "emerald", 5)
    p = look_at_car(q, A, cid, back=True)
    p.open_screen(p.use)
    slot = next(int(s) for s, it in q.con.inv(A)["slots"].items() if it["type"] == "emerald")
    p.click(p.container_slot_xy(2, 18 + 27 + slot if slot < 9 else 18 + slot - 9))   # pick the stack up...
    time.sleep(0.3)
    p.click(p.container_slot_xy(2, 0))                       # ...and put it in the trunk's first slot
    time.sleep(0.6)
    p.close_screen()
    wait(lambda: car(q, cid)["trunk"] == 1, "in the trunk")
    seat_in(q, B, cid)
    bot(q, B, "drive", 1.0, 0)
    time.sleep(2)
    q.restart_server(hard=True)                              # kill -9 while it drives
    q.con.run(f"forceload add {X - 60} {Z - 60} {X + 60} {Z + 60}", expect=r"(?i)chunk|force")
    wait(lambda: car(q, cid)["live"], "stood up again from cars.yml", timeout=20)
    g = garage(q)
    assert len([c for c in g["cars"] if c["id"] == cid]) == 1
    assert car(q, cid)["trunk"] == 1, "the trunk's stack is there once"
    emeralds = sum(it["amount"] for it in q.con.inv(A)["slots"].values() if it["type"] == "emerald")
    assert emeralds == 0, "and not also back in the player's inventory"


def _forged_shot(qol, who, seq):
    """A smp:gun shot as `who`'s client sends it (test_guns_forged.shoot), from where the server has their eye."""
    import struct
    st = qol.con.player(who)
    gun = "glock_17".encode()
    data = (b"\x01" + struct.pack(">i", seq) + struct.pack(">H", len(gun)) + gun        # (where they look: the aim check)
            + struct.pack(">dddffbi", st["x"], st["y"] + 1.62, st["z"], st["yaw"], st["pitch"], 0, 0))
    return qol.con.test("state", "gun-raw", f"{who} {data.hex()}")


def _held_mag(qol, who):
    held = qol.con.inv(who)["slots"].get("0")
    m = re.search(r'gun-mag"?\s*:\s*(\d+)', str(held["components"])) if held else None
    return int(m.group(1)) if m else -1


def test_guns_in_a_car_passengers_only(cars):
    """Owner: passengers may shoot, the driver never, the trunk rider never (Guns.mayShoot; Grenades ask the same
    predicate, but a real grenade right-click from a seat did not reach the server in this harness: not covered here)."""
    q = cars
    cid = build(q, model="cagouille")
    park(q)
    for who in (A, B, C):
        q.con.run(f"clear {who}")
    seat_in(q, A, cid, 0)
    seat_in(q, B, cid, 1)
    p = look_at_car(q, C, cid, back=True)
    p.open_screen(p.use)
    p.click(p.container_slot_xy(2, 9))
    wait(lambda: car(q, cid)["riders"][4] == C, "C lies in the trunk")
    for who in (A, B, C):
        q.con.run(f"item replace entity {who} hotbar.8 with stone")
        assert q.con.test("state", "gun-give", f"{who} glock_17")["given"]
        q.con.run(f"item replace entity {who} hotbar.1 with air")
    time.sleep(0.5)
    mags = {who: _held_mag(q, who) for who in (A, B, C)}
    assert all(m > 0 for m in mags.values()), mags
    mark = q.con.mark
    for i, who in enumerate((A, B, C)):
        _forged_shot(q, who, 1000 + i)
    time.sleep(0.6)
    refused = {l["player"]: l["why"] for l in q.con.logs("SMPGUN", mark) if l.get("event") == "refused"}
    assert refused.get(A) == "not-allowed", refused
    assert refused.get(C) == "not-allowed", refused
    assert B not in refused, refused
    assert _held_mag(q, B) == mags[B] - 1, "the passenger's shot went off"
    assert _held_mag(q, A) == mags[A] and _held_mag(q, C) == mags[C]


def _push(q, pusher_cid, target_cid, seconds=6.0, throttle=0.6, brake=False):
    """A drives its car into the target from a standstill a block and a half behind it; returns the target before/after."""
    before = car(q, target_cid)
    mark = q.con.mark
    bot(q, A, "drive", throttle, 0)
    time.sleep(seconds)
    bot(q, A, "drive", 0, 0, 0)                               # coast (a held brake at a standstill is reverse)
    if brake:
        # An automatic in gear creeps until its driver brakes, and a creeping car pushes an unbraked car along (a driver
        # with no pedal down only holds against a slope): letting go is not stopping. The pusher brakes, then holds
        # the car on the handbrake (a brake pedal held at a standstill is reverse).
        bot(q, A, "drive", 0, 0, 1)
        wait(lambda: car(q, pusher_cid)["speed"] < 0.5, "the pusher braked", timeout=10)
        bot(q, A, "drive", 0, 0, 0, 1)
    wait(lambda: car(q, target_cid)["speed"] < 0.3 and car(q, pusher_cid)["speed"] < 0.3, "both stopped", timeout=20)
    return before, car(q, target_cid), mark


@pytest.mark.parametrize("mode", ["empty", "joint"])
def test_a_gentle_push_hurts_nothing_burns_nothing_and_counts_the_miles_once(cars, mode):
    """§ Netcode "Pushing" against the survival rules: an empty car (or one whose driver has no pedal down) pushed in
    the pusher's simulation takes no crash or ram damage at a walking pace, burns no fuel of its own (empty) and its
    odometer counts the way it really went, once."""
    q = cars
    pusher = build(q)                                         # the quad
    park(q, at=(X, Z))
    target = build(q, model="cagouille")
    park(q, at=(X + 6, Z))                                    # nose to tail, a block and a half apart
    if mode == "joint":
        seat_in(q, B, target)                                 # its driver sits there, no pedal
        bot(q, B, "drive", 0, 0)
    seat_in(q, A, pusher)
    before, after, mark = _push(q, pusher, target, brake=mode == "joint")
    moved = math.hypot(after["lx"] - before["lx"], after["lz"] - before["lz"])
    assert moved > 2, f"it was pushed: {moved:.2f} blocks"
    hurt = [e for e in events(q, mark, "hurt") if e["car"] in (pusher, target)]
    assert hurt == [], f"a gentle push is no crash: {hurt}"
    ran = [m for m in q.con.logs("SMPCAR", mark) if m.get("event") == "ram"]
    assert ran == [], ran
    od = after["odometer"] - before["odometer"]
    assert 0.8 * moved <= od <= 1.25 * moved + 0.3, f"odometer {od:.2f} for {moved:.2f} blocks (counted once)"
    if mode == "empty":
        assert after["fuel"] == before["fuel"], "an empty car's engine is off: it burns nothing while pushed"
        assert bot(q, A)["tows"] >= 1
    else:
        assert after["fuel"] <= before["fuel"]
        st = bot(q, A)
        print("PUSH JOINT:", {k: st[k] for k in ("tows", "joints")}, "pushed driver:", {k: bot(q, B)[k] for k in ("joints",)})
        assert st["tows"] + st["joints"] >= 1


def _pace(q, who, cid, lo, hi, what, throttle=1.0, timeout=25.0):
    """The pusher's pedal worked until the car `cid` moves between lo and hi m/s for half a second (a bot has no cruise
    control: more pedal under lo, none over hi)."""
    deadline, since = time.time() + timeout, None
    seen = []
    while time.time() < deadline:
        v = car(q, cid)["speed"]
        seen.append(round(v, 2))
        if lo <= v <= hi:
            since = since or time.time()
            if time.time() - since >= 0.5:
                return v
        else:
            since = None
        # from rest the pushed car's handbrake is on (nobody controls it): full pedal breaks it loose, then little
        bot(q, who, "drive", throttle if v < lo else 0.4 * throttle if v < (lo + hi) / 2 else 0, 0)
        time.sleep(0.1)
    raise AssertionError(f"timed out: {what}; speeds {seen[-30:]}")


def test_a_car_left_while_another_pushes_it_exit_owner_note_trunk_pickup(cars):
    """Protocol 5: a driver who gets out of a car that leans on another driver's car leaves a car that the other goes
    on pushing (the net layer's TOWED, not FREE). The survival rules on such a car: whoever got out stands beside it,
    its owner is told where it was left, its trunk opens while it rolls, and its owner picks it up only under 1.5 m/s
    (`car-rolling` above), which takes it out from under the pusher without a trace."""
    q = cars
    pusher = build(q)                                         # A's quad
    park(q, at=(X, Z))
    target = build(q, who=C, model="cagouille")               # C's car, B drives it
    q.con.run(f"tp {C} {X + 2.5} {GROUND} {Z + 0.5}")
    park(q, who=C, at=(X + 8, Z))
    q.con.run(f"tp {C} {X - 30.5} {GROUND} {Z + 0.5}")
    c = car(q, target)                                        # turned to face the pusher: nose to nose, its trunk away
    q.con.test("state", "garage-pose", target, c["x"], c["y"] + 0.05, c["z"], 90, 0, 0)
    settled(q, target, "the target facing the pusher")
    mark = q.con.mark
    seat_in(q, B, target)
    bot(q, B, "drive", 0, 0)
    wait(lambda: msgs(q, mark, C, "car-stolen"), "C told who drives their car")
    seat_in(q, A, pusher)
    bot(q, A, "drive", 0.6, 0)
    wait(lambda: car(q, target)["speed"] > 0.5 and car(q, target)["mode"] == "JOINT", "the two lean on each other (one simulation)", timeout=15)
    # --- its driver gets out while it is pushed
    bot(q, B, "out")
    wait(lambda: B not in car(q, target)["riders"], "B is out")
    c = car(q, target)
    print(f"LEFT IN A JOINT: mode {c['mode']} at {c['speed']:.2f} m/s; the pusher: {car(q, pusher)['mode']}")
    assert c["mode"] == "TOWED", f"the emptied car goes on in the pusher's simulation: {c['mode']}"
    assert_beside(q, B, target, "out of a pushed car")
    left = wait(lambda: msgs(q, mark, C, "car-left"), "C told where it was left")
    assert len(left) == 1 and len(msgs(q, mark, C, "car-stolen")) == 1, (left, msgs(q, mark, C, "car-stolen"))
    # --- over 1.5 m/s its owner can't pocket it
    pc = q.player(C)
    fast = _pace(q, A, target, 2.0, 6.0, "the pushed car over 2 m/s", throttle=1.0)
    c = car(q, target)
    q.con.run(f"tp {C} {c['x']:.2f} {GROUND} {c['z'] + 2.6:.2f}")
    pc.sneak(True)
    wait(lambda: q.con.player(C)["sneaking"], "C sneaks")
    m2 = q.con.mark
    q.con.test("state", "garage-click", C, target)
    wait(lambda: msgs(q, m2, C, "car-rolling"), f"refused while it rolls at {fast:.2f} m/s")
    assert car(q, target)["state"] == "PLACED" and car(q, target)["mode"] == "TOWED", car(q, target)["mode"]
    pc.sneak(False)
    wait(lambda: not q.con.player(C)["sneaking"], "C stands up")
    # --- its trunk opens while it rolls slowly (anyone, from behind it)
    slow = _pace(q, A, target, 0.3, 1.4, "the pushed car at a walking pace")
    c = car(q, target)
    q.con.run(f"tp {B} {c['x'] + 3.9:.2f} {GROUND} {c['z']:.2f}")       # (it faces -x: behind it, where it rolls to)
    time.sleep(0.3)
    pb = q.player(B)
    q.con.test("state", "garage-click", B, target)
    wait(lambda: car(q, target)["lid"], f"the trunk opens at {car(q, target)['speed']:.2f} m/s")
    assert car(q, target)["mode"] == "TOWED"
    pb.close_any_screen()
    wait(lambda: not car(q, target)["lid"], "and shuts")
    # --- under 1.5 m/s its owner pockets it from under the pusher
    slow = _pace(q, A, target, 0.3, 1.4, "the pushed car at a walking pace again")
    c = car(q, target)
    q.con.run(f"tp {C} {c['x']:.2f} {GROUND} {c['z'] + 2.6:.2f}")
    pc.sneak(True)
    wait(lambda: q.con.player(C)["sneaking"], "C sneaks again")
    untows = bot(q, A)["untows"]
    q.con.test("state", "garage-click", C, target)
    pc.sneak(False)
    wait(lambda: car(q, target)["state"] == "ITEM", f"picked up at {slow:.2f} m/s")
    assert held_car(q, C), "the car item is in C's inventory"
    print(f"PICKUP WHILE TOWED: at {slow:.2f} m/s; the pusher's untows {untows} → {bot(q, A)['untows']}, mode {car(q, pusher)['mode']}")
    # the pusher drives on as if nothing had been there
    x0 = car(q, pusher)["x"]
    bot(q, A, "drive", 1.0, 0)
    wait(lambda: car(q, pusher)["x"] > x0 + 6, "the pusher drives on through where it was")
    assert car(q, pusher)["mode"] == "DRIVEN"
    bot(q, A, "drive", 0, 0, 1)


def _flat_out(q, who, cid):
    """The pedal down until the test saloon is flat out (it tops out at 15.4 m/s)."""
    fastest = [0.0]

    def at_speed():
        v = car(q, cid)["speed"]
        fastest[0] = max(fastest[0], v)
        return v >= 15
    bot(q, who, "drive", 1.0, 0)
    try:
        wait(at_speed, "15 m/s", timeout=20, step=0.05)
    except AssertionError:
        raise AssertionError(f"never 15 m/s: fastest {fastest[0]:.2f}, now {car(q, cid)}") from None


def _stop(q, cid, at, t0):
    """Watch the car from `at` (its state at t0) until it stands: (its state then, blocks gone, the speeds seen)."""
    trace = [(0.0, round(at["speed"], 2))]

    def stopped():
        c = car(q, cid)
        trace.append((round(time.time() - t0, 2), round(c["speed"], 2)))
        return c["speed"] < 0.3 and c
    end = wait(stopped, "the car stops", timeout=15, step=0.05)
    return end, math.hypot(end["x"] - at["x"], end["z"] - at["z"]), trace


def test_a_driver_who_disconnects_at_speed_leaves_a_car_that_brakes_and_is_saved_there(cars):
    """Netcode § "A car nobody controls": a moving car whose driver is gone brakes with the foot brake (it used to roll
    out on the handbrake alone: 3 times the way, and it spun in a bend). On the real server: first the driver's own
    full foot brake from flat out (15 m/s), as the measure; then the same again and the driver's browser is closed
    instead. The car stops as it did under the driver's foot, on its wheels, straight, and is saved where it stopped."""
    q = cars
    cid = build(q, model="cagouille")
    park(q)
    start = car(q, cid)
    seat_in(q, C, cid)
    _flat_out(q, C, cid)
    at = car(q, cid)
    t0 = time.time()
    bot(q, C, "drive", 0, 0, 1)                              # the driver's foot brake, full
    end, foot, trace = _stop(q, cid, at, t0)
    bot(q, C, "drive", 0, 0, 0)                              # (a held brake at a standstill is reverse)
    print(f"FOOT BRAKE: from {at['speed']:.2f} m/s in {foot:.2f} blocks, {trace[-1][0]:.2f} s; trace {trace[::4]}")
    bot(q, C, "out")
    wait(lambda: C not in car(q, cid)["riders"], "C out")
    q.con.test("state", "garage-pose", cid, start["x"], start["y"] + 0.05, start["z"], -90, 0, 0)     # back to the start
    settled(q, cid, "the car back at the start")
    seat_in(q, C, cid)
    _flat_out(q, C, cid)
    q.forget(C)                                              # the browser closes: a real disconnect
    t0 = time.time()
    at = None
    while time.time() - t0 < 10:
        c = car(q, cid)
        if C not in c["riders"]:
            at = c
            break
        time.sleep(0.03)
    assert at, "the server never lost the driver"
    noticed = time.time() - t0
    end, way, trace = _stop(q, cid, at, time.time())
    print(f"DRIVER GONE AT SPEED: the server lost them {noticed:.2f} s after the browser closed, at {at['speed']:.2f} m/s; "
          f"stopped {way:.2f} blocks on, {trace[-1][0]:.2f} s later; mode {end['mode']}; trace {trace[::4]}")
    assert at["speed"] > 12, f"it was still fast when the server lost them: {at['speed']:.2f}"
    # as under the driver's foot (both ways are measured from a look that is up to 0.1 s late: 1.5 blocks at this speed)
    assert way <= foot + 2.0, f"it braked as a driver would: {way:.2f} blocks from {at['speed']:.2f} m/s (the driver's foot: {foot:.2f})"
    assert not end["overturned"] and end["upY"] > 0.95, "and stayed on its wheels"
    assert abs(end["z"] - at["z"]) < 1.0, f"and straight: {end['z'] - at['z']:.2f} blocks sideways"
    wait(lambda: car(q, cid)["mode"] == "ASLEEP", "it sleeps", timeout=15)
    wait(lambda: abs(car(q, cid)["saved_x"] - car(q, cid)["x"]) < 0.05 and abs(car(q, cid)["saved_z"] - car(q, cid)["z"]) < 0.05,
         "saved where it stopped", timeout=10)
    rest = car(q, cid)
    assert math.hypot(rest["x"] - end["x"], rest["z"] - end["z"]) < 0.5, "it stayed there"
    q.player(C)                                              # (back in for the tests after this one)
    assert car(q, cid)["riders"][0] == "", "C comes back on foot, not at the wheel"


def test_a_driver_who_gets_out_of_a_group_of_three_leaves_the_car_in_it(cars):
    """§ Netcode Open, "A driver gets out of a group of three or four": three driven cars pushed along nose to tail are
    one simulation on the server; when the middle driver gets out, the emptied car stays a member (driver 0, mode
    JOINT, CarServer.jointsStayed) while anyone in the group still drives, and every car is the server's once the last
    driver is out. Nothing is handed a state its own simulation refuses."""
    q = cars
    JOINT = 6                                                 # CarServer.JOINT
    # Parked from the far end back: whoever parks stands 4 blocks before the spot (park), and that must not be inside
    # the car parked just before (parked front to back, the third placer stood at X + 8 in the cagouille at X + 6 and
    # the click met that car, not the ground: "not placed", and the test never reached its subject).
    last = build(q)
    park(q, at=(X + 12, Z))
    mid = build(q, model="cagouille")
    park(q, at=(X + 6, Z))                                    # nose to tail, a block and a half apart
    first = build(q)                                          # the quad pushes
    park(q, at=(X, Z))
    seat_in(q, C, last)
    bot(q, C, "drive", 0, 0)                                  # their drivers sit there, no pedal
    seat_in(q, B, mid)
    bot(q, B, "drive", 0, 0)
    seat_in(q, A, first)
    net = {cid: car(q, cid)["net"] for cid in (first, mid, last)}

    def state():
        s = q.con.test("state", "cars")
        return {c["car"]: c for c in s["cars"]}, s["net"]

    stayed0 = state()[1]["jointsStayed"]
    bot(q, A, "drive", 0.6, 0)
    try:
        wait(lambda: all(state()[0][net[c]]["mode"] == JOINT for c in (first, mid, last)), "the three cars are one simulation", timeout=20)
        bot(q, B, "out")
        wait(lambda: state()[0][net[mid]]["driver"] == 0, "the middle driver is out", timeout=5)
        cs, n = state()
        assert n["jointsStayed"] == stayed0 + 1, f"the emptied car stayed in the group: {n}"
        assert cs[net[mid]]["mode"] == JOINT, f"driver 0 and still a member while the others drive: {cs[net[mid]]}"
        assert cs[net[first]]["mode"] == JOINT and cs[net[last]]["mode"] == JOINT, cs
    finally:
        bot(q, A, "drive", 0, 0, 1)                           # the pusher brakes, then holds on the handbrake
    wait(lambda: car(q, first)["speed"] < 0.5, "the pusher braked", timeout=10)
    bot(q, A, "drive", 0, 0, 0, 1)
    bot(q, C, "drive", 0, 0, 0, 1)
    wait(lambda: all(car(q, c)["speed"] < 0.3 for c in (first, mid, last)), "all three stopped", timeout=20)
    bot(q, A, "out")                                          # the last drivers get out: the group is over
    bot(q, C, "out")
    wait(lambda: all(state()[0][net[c]]["mode"] != JOINT for c in (first, mid, last)), "every car is the server's once the group is over", timeout=20)
    assert q.con.test("state", "car-unsound")["unsound"] == 0


def test_a_driver_who_dies_at_speed_leaves_a_car_that_brakes_and_keeps_their_things_where_they_died(cars):
    """As the disconnect, for a driver killed at the wheel (someone else's car, flat out): the seat is empty at once, the
    car brakes as under a driver's foot and is saved where it stops, what the driver carried is in their grave where they died (the
    usual rule, not in the car or back with them), they respawn on foot, and the owner reads `car-left` once."""
    q = cars
    cid = build(q, model="cagouille")                        # A's car, C drives it
    park(q)
    start = car(q, cid)
    mark = q.con.mark
    seat_in(q, C, cid)
    wait(lambda: msgs(q, mark, A, "car-stolen"), "A told who drives it")
    _flat_out(q, C, cid)
    at = car(q, cid)
    t0 = time.time()
    bot(q, C, "drive", 0, 0, 1)                              # the measure: the driver's own foot brake
    end, foot, trace = _stop(q, cid, at, t0)
    bot(q, C, "drive", 0, 0, 0)
    bot(q, C, "out")
    wait(lambda: C not in car(q, cid)["riders"], "C out")
    q.con.test("state", "garage-pose", cid, start["x"], start["y"] + 0.05, start["z"], -90, 0, 0)
    settled(q, cid, "the car back at the start")
    q.scene.give(C, "emerald", 7)
    wait(lambda: any(it["type"] == "emerald" for it in q.con.inv(C)["slots"].values()), "C carries emeralds")
    mark = q.con.mark
    seat_in(q, C, cid)
    _flat_out(q, C, cid)
    mark = q.con.mark
    q.con.run(f"kill {C}")
    t0 = time.time()
    at = None
    while time.time() - t0 < 10:
        c = car(q, cid)
        if C not in c["riders"]:
            at = c
            break
        time.sleep(0.03)
    assert at, "the dead driver still sits at the wheel"
    noticed = time.time() - t0
    # the bar is the server's: its death tick to the tick that took them out of the seat (supervisor 12-24: the RCON
    # poll above adds a round trip per look, 0.51 s once on a loaded machine, so it is information only)
    died = [l for l in events(q, mark, "rider-death") if l["player"] == C]
    out = [l for l in events(q, mark, "seat") if l["player"] == C and not l["in"]]
    assert died and out, f"the server's death and out-of-seat lines: {died} {out}"
    gap = out[0]["tick"] - died[0]["tick"]
    print(f"DEAD DRIVER: out of the seat {gap} ticks after the death tick (RCON-polled: {noticed:.2f} s, information only)")
    assert 0 <= gap <= 10, f"the dead driver held the wheel for {gap} ticks (bar 10 = 0.5 s; vanilla keeps the dead seated for a second)"
    end, way, trace = _stop(q, cid, at, time.time())
    print(f"DRIVER DIED AT SPEED: seat empty {noticed:.2f} s after the kill, at {at['speed']:.2f} m/s; "
          f"stopped {way:.2f} blocks on, {trace[-1][0]:.2f} s later (the driver's foot: {foot:.2f}); mode {end['mode']}; trace {trace[::4]}")
    assert at["speed"] > 12, f"it was still fast when the seat emptied: {at['speed']:.2f}"
    assert way <= foot + 2.0, f"it braked as a driver would: {way:.2f} blocks from {at['speed']:.2f} m/s (the driver's foot: {foot:.2f})"
    assert not end["overturned"] and end["upY"] > 0.95, "and stayed on its wheels"
    assert abs(end["z"] - at["z"]) < 1.0, f"and straight: {end['z'] - at['z']:.2f} blocks sideways"
    assert q.con.player(C).get("dead"), "C is on the death screen"
    assert all(r == "" for r in car(q, cid)["riders"]), car(q, cid)["riders"]
    # their things: the usual grave, where they died (on the road, between where they were killed and where the car
    # stopped), with the one stack they carried
    made = wait(lambda: [g for g in q.con.logs("SMPGRAVE", mark) if g.get("event") == "created" and g.get("owner") == C], "C's grave")
    assert len(made) == 1, made
    g = next(g for g in q.con.test("state", "graves") if g["owner"] == C)
    assert at["x"] - 8 <= g["x"] <= end["x"] + 1 and abs(g["z"] - at["z"]) <= 2, f"the grave is on the road where C died: {g}, the car {at['x']:.0f}..{end['x']:.0f}"
    assert g["stacks"] == 1, g
    assert car(q, cid)["trunk"] == 0, "none of it went into the car"
    wait(lambda: car(q, cid)["mode"] == "ASLEEP", "it sleeps", timeout=15)
    wait(lambda: abs(car(q, cid)["saved_x"] - car(q, cid)["x"]) < 0.05 and abs(car(q, cid)["saved_z"] - car(q, cid)["z"]) < 0.05,
         "saved where it stopped", timeout=10)
    assert car(q, cid)["state"] == "PLACED"
    q.con.test("state", "garage-respawn", C)
    wait(lambda: not q.con.player(C).get("dead"), "C respawned")
    time.sleep(1.0)
    assert q.con.player(C)["vehicle"] is None and car(q, cid)["riders"][0] == "", "on foot, not back at the wheel"
    assert not any(it["type"] == "emerald" for it in q.con.inv(C)["slots"].values()), "and without what is in the grave"
    wait(lambda: [m["key"] for m in msgs(q, mark, C) if m["key"].startswith("death-")] == ["death-grave"],
         f"C reads where the grave is, once ({[m['key'] for m in msgs(q, mark, C)]})")
    left = msgs(q, mark, A, "car-left")
    assert len(left) == 1, f"the owner reads where it was left, once: {len(left)} lines"
    assert len(msgs(q, mark, A, "car-stolen")) <= 1
    q.con.test("reset", "graves")


def test_the_click_boxes_are_placed_from_the_pose_of_the_same_tick(cars):
    """Are the click boxes behind a moving car? Measured inside the server's tick: before placing, the boxes stand
    where the last tick put them (one tick of travel behind the pose: speed / 20); after placing, on the pose. At 5, 10
    and 15 m/s and in a turn. (Read between ticks, as the garage state is, the pose has run on by what the driver
    reported since: that is the reader's moment, not the boxes'.)"""
    q = cars
    cid = build(q, model="cagouille")
    park(q)
    seat_in(q, C, cid)
    rows = []
    for want, steer in ((5, 0), (10, 0), (15, 0), (8, 0.6)):
        deadline = time.time() + 25
        while time.time() < deadline:                        # a bot has no cruise control: pedal under, none over
            v = car(q, cid)["speed"]
            if abs(v - want) < 0.6:
                break
            bot(q, C, "drive", 1.0 if v < want else 0, steer, 0 if v < want + 1.5 else 0.3)
            time.sleep(0.05)
        worst_after, befores, nows = 0.0, [], []
        for _ in range(20):
            before, after, speed, now = car(q, cid)["boxLag"]
            worst_after = max(worst_after, abs(after))
            befores.append(before * 20 / max(speed, 0.1))    # in ticks of travel
            nows.append(now * 20 / max(speed, 0.1))
            bot(q, C, "drive", 1.0 if speed < want else 0, steer)
            time.sleep(0.05)
        rows.append((want, steer, worst_after, min(befores), max(befores), min(nows), max(nows)))
        assert worst_after < 0.01, f"at {want} m/s (steer {steer}) the boxes are {worst_after:.3f} blocks off the tick's own pose"
        assert -2.5 <= min(befores) and max(befores) <= 0.05, f"before placing they are the last tick's: {befores}"
    bot(q, C, "drive", 0, 0, 1)
    for want, steer, after, b0, b1, n0, n1 in rows:
        print(f"BOX LAG at {want} m/s steer {steer}: after placing {after:.4f} blocks; before placing {b0:.2f}..{b1:.2f} ticks of travel; "
              f"read between ticks {n0:.2f}..{n1:.2f} ticks")
    wait(lambda: car(q, cid)["speed"] < 0.3, "stopped", timeout=20)
    bot(q, C, "drive", 0, 0, 0)


def test_a_held_click_at_a_car_passing_at_ten_lands_on_it(cars):
    """Someone at the roadside holds right-click with the crosshair on the road, at the height of a car's middle; a car
    passes at 10 m/s. The click lands on the car: the watcher's client picks the car as it draws it and sends where on it
    (C_PICK; docs/CARS-PLAN.md § Driving client, "Clicking a car that drives past"), the server finds that point in the
    car's body and within reach, and they ride. (A click on a standing car's boxes, where the server's own ray decides,
    counts the same: either event.)"""
    q = cars
    cid = build(q, model="cagouille")
    park(q)
    c0 = car(q, cid)
    seat_in(q, A, cid)
    px = c0["x"] + 70
    p = aim_exact(q, C, (px, GROUND, c0["z"] + 2.6), (px, c0["y"], c0["z"]))
    net = c0["net"]
    mark = q.con.mark
    held = False
    deadline = time.time() + 40
    try:
        while time.time() < deadline:
            c = car(q, cid)
            if C in c["riders"] or c["x"] > px + 12:
                break
            if not held and c["x"] > px - 25:                # the button goes down well before the car is there
                p.grab()
                p.page.mouse.down(button="right")
                held = True
            bot(q, A, "drive", 1.0 if c["speed"] < 10 else 0, 0)
            time.sleep(0.05)
    finally:
        if held:
            p.page.mouse.up(button="right")
        bot(q, A, "drive", 0, 0, 1)
    clicks = [e for e in events(q, mark) if e.get("player") == C and e.get("car") == net
              and (e["event"] == "entity-click" or e["event"] == "pick" and e["verdict"] == "OK" and e["first"])]
    half = car(q, cid)["outline"][4]
    print(f"PASSING CLICK: {[(round(e['along'], 2), round(e['speed'], 1)) for e in clicks]} (blocks from the body's middle towards the nose, m/s; "
          f"the body is {half:.2f} either way); riders {car(q, cid)['riders']}")
    assert clicks, "the held click never landed on the passing car"
    first = clicks[0]
    assert 8 <= first["speed"] <= 12, f"it passed at about 10 m/s: {first['speed']:.1f}"
    assert abs(first["along"]) <= half, f"the click met the body: {first['along']:.2f} ({first['event']})"
    wait(lambda: C in car(q, cid)["riders"], "C rides")
    wait(lambda: car(q, cid)["speed"] < 0.3, "stopped", timeout=20)
    bot(q, A, "drive", 0, 0, 0)


@pytest.mark.parametrize("server", ["museum", "kitpvp"])
def test_cars_are_off_on_the_side_servers(cars, server):
    """Owner: survival only. The side servers run the same plugin (with the geometry file next to their private config
    in this stack), so this is the plugin refusing on its own: no seasonal worlds there, no cars."""
    con = getattr(cars.stack, server)
    if con is None:
        pytest.skip(f"no {server} server in this stack (its fixture is not here)")
    g = con.test("state", "garage")
    assert g["on"] is False and g["cars"] == [] and not g["recipes"], g


# ---------------------------------------------------------------------------------------------- cheating clients

def test_a_speed_cheat_is_corrected(cars):
    q = cars
    cid = build(q)
    park(q)
    bot(q, A, "on")
    bot(q, A, "cheat", "speed")
    seat_in(q, A, cid)
    x0 = car(q, cid)["x"]
    c = drive(q, A, cid, 1.0, 0, 4)
    honest_most = 4 * 22 + 6
    assert bot(q, A)["corrections"] >= 1, "the server noticed"
    assert abs(c["x"] - x0) <= honest_most, f"no further than an honest quad could ({abs(c['x'] - x0):.1f})"


def test_driving_through_a_wall_is_corrected(cars):
    q = cars
    cid = build(q)
    park(q)
    c = car(q, cid)
    wx = int(c["x"]) + 8
    q.scene.fill(wx, GROUND, int(c["z"]) - 4, wx + 1, GROUND + 4, int(c["z"]) + 4, "stone")
    bot(q, A, "on")
    bot(q, A, "cheat", "ghost")
    seat_in(q, A, cid)
    c = drive(q, A, cid, 1.0, 0, 4)
    assert c["x"] < wx, f"still on this side of the wall ({c['x']:.1f} vs {wx})"


def test_ignoring_an_empty_tank_gets_nowhere(cars):
    q = cars
    cid = build(q)
    park(q)
    q.con.test("state", "garage-set", cid, "fuel", 0)
    bot(q, A, "on")
    bot(q, A, "cheat", "nomods")
    seat_in(q, A, cid)
    x0 = car(q, cid)["x"]
    c = drive(q, A, cid, 1.0, 0, 3)
    assert abs(c["x"] - x0) < 3, f"no fuel on the server's side: {abs(c['x'] - x0):.1f} blocks"


def test_floods_and_malformed_messages_change_nothing(cars):
    q = cars
    cid = build(q)
    park(q)
    bot(q, B, "on")
    net = car(q, cid)["net"]
    bot(q, B, "raw", "ff")                                   # unknown type
    bot(q, B, "raw", "01")                                   # a report cut short
    bot(q, B, "raw", "02" + "ff" * 8)                         # enter with a garbage varint
    bot(q, B, "flood", 500, "04")                            # C_MENU spam on foot
    bot(q, B, "flood", 200, "02%02x00" % net)                # enter spam
    time.sleep(1)
    assert q.con.player(B)                                   # still online
    r = car(q, cid)["riders"]
    assert r.count(B) <= 1, "at most one seat however often you ask"
    assert car(q, cid)["state"] == "PLACED"


def test_what_throws_while_a_message_is_handled_is_in_the_log_once(cars):
    """Every report of this driver throws in the physics core: all are counted, the log has the player and the stack trace
    once (one entry a minute per kind), and the server goes on."""
    q = cars
    cid = build(q)
    park(q)
    bot(q, A, "on")
    seat_in(q, A, cid)
    malformed = lambda: q.con.test("state", "cars")["malformed"]
    before, mark = malformed(), q.con.mark
    bot(q, A, "cheat", "badstate")
    wait(lambda: malformed() >= before + 5, f"each one counted: {before} -> {malformed()}", 15)
    time.sleep(1)
    log = [l.rstrip() for l in q.con.proc.lines[mark:]]
    at = [i for i, l in enumerate(log) if "smp:car 1 from " in l and " failed" in l]
    assert len(at) == 1, [log[i] for i in at]
    entry = log[at[0]:at[0] + 6]
    print("counted", malformed() - before, *entry, sep="\n")
    assert "WARN" in entry[0] and f"from {A} failed" in entry[0], entry
    assert "IllegalArgumentException: not a car state" in entry[1], entry
    assert "CarState.decode" in "".join(entry[2:]), entry
    bot(q, A, "cheat", "")
    assert q.con.player(A) and car(q, cid)["state"] == "PLACED"


def test_someone_elses_parked_car_cant_be_moved_by_a_report(cars):
    q = cars
    cid = build(q)
    park(q)
    x0 = car(q, cid)["x"]
    bot(q, B, "on")
    # a hand-made C_STATE for a car B doesn't drive (type 1, car id, epoch 0 ...): refused
    bot(q, B, "raw", "01%02x" % car(q, cid)["net"] + "00" * 24)
    time.sleep(1)
    assert abs(car(q, cid)["x"] - x0) < 0.01


# ---------------------------------------------------------------------------------------------- hints

def test_driving_hints_come_once(cars):
    q = cars
    cid = build(q)
    park(q)
    mark = q.con.mark
    for _ in range(2):
        seat_in(q, A, cid)
        bot(q, A, "out")
        wait(lambda: car(q, cid)["riders"][0] == "", "out")
    keys = msgs(q, mark, A, "hint-car-keys")
    assert len(keys) <= 1, "the keys hint at most once"


# ---------------------------------------------------------------------------------------------- stuck cars

def aim_exact(qol, who, feet, target, sneaking=False):
    """Stand exactly at `feet` (x, y, z) and look exactly at `target` (no block centres: car parts are small)."""
    p = qol.player(who)
    p.grab()
    eye = feet[1] + (1.27 if sneaking else 1.62)
    dx, dy, dz = target[0] - feet[0], target[1] - eye, target[2] - feet[2]
    yaw = -math.degrees(math.atan2(dx, dz))
    pitch = -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
    qol.con.run(f"tp {who} {feet[0]:.3f} {feet[1]:.3f} {feet[2]:.3f} {yaw:.3f} {pitch:.3f}")
    p.page.wait_for_timeout(500)
    return p


def sneak_click(qol, who, feet, target):
    p = aim_exact(qol, who, feet, target, sneaking=True)
    p.sneak(True)
    p.use()
    p.sneak(False)
    return p


def settled(qol, cid, what, timeout=30.0):
    """Wait until the car lies still (2 s below 0.05 m/s); prints how long it took (the stuck-car pins compare)."""
    t0, deadline, still = time.time(), time.time() + timeout, None
    while time.time() < deadline:
        if car(qol, cid)["speed"] < 0.05:
            still = still or time.time()
            if time.time() - still > 2:
                print(f"SETTLED {what}: {still - t0:.1f} s")
                return car(qol, cid)
        else:
            still = None
        time.sleep(0.2)
    raise AssertionError(f"timed out: {what} never comes to rest in {timeout:.0f} s ({car(qol, cid)})")


def on_top_ground(qol, who, what):
    st = qol.con.player(who)
    assert st["vehicle"] is None, f"{what}: {who} still rides"
    assert abs(st["y"] - GROUND) < 0.01, f"{what}: {who} up on the ground, not down in the hole ({st})"
    below = qol.con.block(math.floor(st["x"]), GROUND - 1, math.floor(st["z"]))["type"]
    assert not below.endswith("air"), f"{what}: {who} stands on {below}"
    return st


def dig(qol, x1, z1, x2, z2, depth):
    """A hole from the ground down; returns how to fill it back (later tests expect the ground whole)."""
    under = qol.con.block(x1, GROUND - 2, z1)["type"].split(":")[-1]
    qol.scene.fill(x1, GROUND - depth, z1, x2, GROUND - 1, z2, "air")
    return lambda: (qol.scene.fill(x1, GROUND - depth, z1, x2, GROUND - 2, z2, under),
                    qol.scene.fill(x1, GROUND - 1, z1, x2, GROUND - 1, z2, "grass_block"))


def test_a_car_nose_down_in_a_ravine(cars):
    """The owner's question "what if someone drives their car into a ravine" (coordinator 2026-12-22): a car wedged nose
    down in a ravine. Its passenger gets out up on the ground (beside is blocked: the next free spot). The same drop has
    rested at up 0.38 (not overturned in the core's terms, below 0.3) and at 0.13 (overturned): someone else's sneak-click
    never pockets it (overturned: the righting is tried and there's no room; else the pickup refusal); its owner picks it
    up from the rim with everything it had."""
    q = cars
    # the ravine: across the car's way (it faces +x), two blocks wide in x. One block wide was tried first: the car's
    # body (1.4 thick) can't go into it nose first, it tipped back out onto its wheels beside the slot
    rx = X + 10
    refill = dig(q, rx, Z - 4, rx + 1, Z + 4, 3)              # (three deep: its tail within reach of the rim; the layer
                                                              #  below is the world's floor, the void under it)
    try:
        cid = q.con.test("state", "garage-spawn", A, "cagouille", X + 4, GROUND, Z)["id"]
        for k, v in (("fuel", 9), ("health", 55), ("paint", 1), ("trunk", 5)):
            q.con.test("state", "garage-set", cid, k, v)
        before = car(q, cid)
        seat_in(q, B, cid, seat=3)
        q.con.test("state", "garage-pose", cid, rx + 1.0, GROUND + 1.0, Z + 0.5, -90, 80, 0)
        c = settled(q, cid, "the car in the ravine")
        low = min(b[1] for b in c["boxesAt"])
        assert low < GROUND - 0.5 and c["upY"] < 0.5, f"wedged nose down in the ravine: {c}"
        print(f"RAVINE REST: up {c['upY']:.3f}, off its wheels {c['offWheels']}, centre {c['x']:.3f} {c['y']:.3f} {c['z']:.3f}")
        assert c["riders"][3] == B

        # the passenger gets out: not into the ravine, not on the car: up on the ground beside it
        bot(q, B, "out")
        wait(lambda: car(q, cid)["riders"][3] == "", "B is out")
        time.sleep(0.4)
        st = on_top_ground(q, B, "out of the car in the ravine")
        assert st["x"] < rx - 0.3 or st["x"] > rx + 2.3, f"beside the ravine, not over it: {st}"

        # someone else's sneak-click never pockets it: overturned (up axis below 0.3), the righting is tried (no room
        # down there); leaning steeper than that, it's the pickup refusal (the same drop has rested both ways)
        top = max(car(q, cid)["boxesAt"], key=lambda b: b[1])
        target = (top[0], top[1] + top[3] - 0.1, top[2])    # (its highest point: lower, the look hits the rim first)
        mark = q.con.mark
        q.con.run(f"tp {B} {X - 20.5} {GROUND} {Z + 0.5}")    # (out of the way of the clicks)
        sneak_click(q, C, (rx - 0.35, GROUND, top[2]), target)
        if c["offWheels"]:
            wait(lambda: msgs(q, mark, C, "car-right-no-room"), "C told there's no room to set it upright")
        else:
            wait(lambda: msgs(q, mark, C, "car-not-yours") or msgs(q, mark, C, "hint-car-not-yours"), "C told it isn't theirs")
        assert car(q, cid)["state"] == "PLACED" and not held_car(q, C)
        q.con.run(f"tp {C} {X - 30.5} {GROUND} {Z + 0.5}")    # (A clicks from the same spot next)

        # its owner, from the rim, empty-handed: picked up, everything as it was
        mark = q.con.mark
        sneak_click(q, A, (rx - 0.35, GROUND, top[2]), target)
        wait(lambda: events(q, mark, "picked-up"), "A picks the car up from the ravine")
        after = car(q, cid)
        assert after["state"] == "ITEM" and cid in [i for i, _ in held_car(q, A).values()]
        for k in ("fuel", "health", "paint", "trunk"):
            assert after[k] == before[k], f"{k}: {before[k]} → {after[k]}"
    finally:
        refill()


def car_fields(b):
    """CarState.encode() decoded by name (big-endian; FORMAT 2), for messages that say which field differs."""
    import struct
    w = b[1]
    names = ["px", "py", "pz", "qw", "qx", "qy", "qz", "vx", "vy", "vz", "wx", "wy", "wz"]
    names += [f"spin{i}" for i in range(w)] + [f"compression{i}" for i in range(w)] + [f"wear{i}" for i in range(w)]
    names += ["steer", "engineSpeed", "shiftTimer", "reverseTimer", "fuel", "crankTimer", "powerScale", "topSpeedScale",
              "sleepTimer", "offWheels", "spare"]
    at, out = 2, {}
    for n in names:
        out[n] = struct.unpack(">d", b[at:at + 8])[0]
        at += 8
    out["gear"], out["flatMask"] = struct.unpack(">ii", b[at:at + 8])
    fl = b[at + 8]
    out.update(running=bool(fl & 1), engineEnabled=bool(fl & 2), asleep=bool(fl & 4), clutchLocked=bool(fl & 8),
               occupied=bool(fl & 16), parked=bool(fl & 32))
    out["steps"] = struct.unpack(">q", b[at + 9:at + 17])[0]
    return out


def test_the_same_drop_into_a_ravine_rests_the_same_way(cars):
    """The core is deterministic, so the same car dropped the same way rests the same way, bit for bit (supervisor
    2026-12-22, after the ravine car rested once at up 0.38 and once at 0.13). Five drops; the exact state when posed and
    at rest (all but the step clock, the last 8 bytes) are compared."""
    import base64
    q = cars
    rx = X + 10
    refill = dig(q, rx, Z - 4, rx + 1, Z + 4, 3)
    starts, rests = [], []
    try:
        for k in range(5):
            cid = q.con.test("state", "garage-spawn", A, "cagouille", X + 4, GROUND, Z)["id"]
            settled(q, cid, f"drop {k}: the car where it was spawned")
            posed = q.con.test("state", "garage-pose", cid, rx + 1.0, GROUND + 1.0, Z + 0.5, -90, 80, 0)
            c = settled(q, cid, f"drop {k}: the car in the ravine")
            starts.append(base64.b64decode(posed["exact"])[:-8])
            rests.append(base64.b64decode(c["exact"])[:-8])
            st = car_fields(base64.b64decode(c["exact"]))
            print(f"DROP {k}: start {hash(starts[-1]) & 0xffffffff:08x} rest {hash(rests[-1]) & 0xffffffff:08x} up {c['upY']:.4f} off {c['offWheels']}"
                  f" steps {st['steps']} asleep {st['asleep']} sleepTimer {st['sleepTimer']!r} offWheels {st['offWheels']!r}")
            q.con.test("reset", "garage")
        def diff(a, b):
            return [i for i in range(len(a)) if a[i] != b[i]]
        for k in range(1, 5):
            assert starts[k] == starts[0], f"drop {k} starts differently: bytes {diff(starts[k], starts[0])}"
        for k in range(1, 5):
            if rests[k] != rests[0]:
                fa, fb = car_fields(rests[k] + bytes(8)), car_fields(rests[0] + bytes(8))
                print(f"DROP {k} vs 0, fields that differ:", {n: (fa[n], fb[n]) for n in fa if fa[n] != fb[n]})
            assert rests[k] == rests[0], f"drop {k} rests differently from the same start: bytes {diff(rests[k], rests[0])}"
    finally:
        refill()


def test_a_car_that_falls_out_of_the_world_comes_back_to_its_owner(cars):
    """The void rule (docs/CARS-PLAN.md § The void): a car that falls below the world is taken out and returned to its
    owner, wrecked, with its fuel and paint: mailbox if they have one, else their inventory. Its passenger is put out
    like any rider and falls on (vanilla's void, not ours); taken back up here before the void hurts."""
    q = cars
    hx, hz = X + 10, Z
    q.scene.fill(hx - 2, GROUND - 4, hz - 3, hx + 3, GROUND - 1, hz + 3, "air")   # through the world's floor
    try:
        cid = q.con.test("state", "garage-spawn", A, "cagouille", X + 2, GROUND, Z)["id"]
        for k, v in (("fuel", 7), ("paint", 1)):
            q.con.test("state", "garage-set", cid, k, v)
        seat_in(q, B, cid, seat=1)
        mark = q.con.mark
        q.con.test("state", "garage-pose", cid, hx + 0.5, GROUND + 0.5, hz + 0.5, -90, 0, 0)
        ev = wait(lambda: events(q, mark, "given-back"), "the car is given back", timeout=15)[0]
        assert ev["why"] == "void" and ev["owner"] == A, ev
        st = q.con.player(B)
        q.con.run(f"tp {B} {X - 20.5} {GROUND} {Z + 0.5}")    # (out before the void hurts: that part is vanilla's)
        assert st["vehicle"] is None and st["y"] < GROUND - 10, f"B was put out and fell on: {st}"
        c = car(q, cid)
        assert c["state"] == "ITEM" and not c["live"] and c["health"] == 0, c
        assert c["fuel"] == 7 and c["paint"] == 1, c
        wait(lambda: cid in [i for i, _ in held_car(q, A).values()], "A has it back in the inventory (no mailbox in the test world)")
        assert not car(q, cid)["owed"]
    finally:
        q.scene.fill(hx - 2, GROUND - 4, hz - 3, hx + 3, GROUND - 4, hz + 3, "bedrock")
        q.scene.fill(hx - 2, GROUND - 3, hz - 3, hx + 3, GROUND - 2, hz + 3, "dirt")
        q.scene.fill(hx - 2, GROUND - 1, hz - 3, hx + 3, GROUND - 1, hz + 3, "grass_block")


def test_a_car_on_its_roof_in_a_gap_is_set_upright_by_anyone(cars):
    """A car on its roof down a two-block gap: anyone may set an overturned, still, empty car back on its wheels with a
    sneak-click (coordinator's default 2026-12-22): same spot and heading, at rest and parked, damage kept. Refused while
    someone is in it; the passenger who climbs out stands up on the ground."""
    q = cars
    refill = dig(q, X + 6, Z - 1, X + 14, Z, 2)                 # two wide (z), along the car (x), two deep
    try:
        cid = q.con.test("state", "garage-spawn", A, "cagouille", X + 2, GROUND, Z)["id"]
        q.con.test("state", "garage-set", cid, "health", 30)
        seat_in(q, B, cid, seat=1)                           # (a passenger: nobody drives it)
        q.con.test("state", "garage-pose", cid, X + 10, GROUND - 1.0, Z, -90, 0, 180)   # (roof down, just above the gap's floor)
        c = settled(q, cid, "the car on its roof")
        assert c["offWheels"] and c["upY"] < -0.5, f"on its roof: {c}"
        assert c["y"] < GROUND, f"down in the gap: {c}"
        seat = c["riders"].index(B)

        # refused while someone is in it
        target = (c["x"], c["y"], c["z"])
        mark = q.con.mark
        sneak_click(q, C, (c["x"], GROUND, Z + 2.5), target)
        wait(lambda: msgs(q, mark, C, "car-right-occupied"), "C told someone is in it")
        assert car(q, cid)["offWheels"]

        bot(q, B, "out")
        wait(lambda: car(q, cid)["riders"][seat] == "", "B is out")
        time.sleep(0.4)
        on_top_ground(q, B, "out of the car on its roof")
        q.con.run(f"tp {B} {X - 20.5} {GROUND} {Z + 0.5}")    # (out of C's line: B got out on that side, and a click hits B first)

        # now anyone (C, not the owner) sets it back on its wheels, where it was, facing the same way
        mark = q.con.mark
        sneak_click(q, C, (c["x"], GROUND, Z + 2.5), target)
        wait(lambda: msgs(q, mark, C, "car-righted"), "C set it upright")
        health = car(q, cid)["health"]                         # (the fall itself did some damage)
        r = settled(q, cid, "the righted car")
        assert not r["offWheels"] and r["upY"] > 0.9, r
        assert math.hypot(r["x"] - c["x"], r["z"] - c["z"]) < 0.6, f"where it lay: {c['x']:.2f} {c['z']:.2f} → {r['x']:.2f} {r['z']:.2f}"
        turn = (r["outline"][2] - -90 + 180) % 360 - 180
        assert abs(turn) < 5, f"facing the way it was dropped (yaw -90, its nose's direction): {r['outline'][2]}"
        assert r["health"] == health and r["parked"] and r["state"] == "PLACED", r
        assert not held_car(q, C)
    finally:
        refill()


# ---------------------------------------------------------------------------------------------- cost

def test_main_thread_cost_of_twelve_cars_three_driven(cars):
    """Item 1 of the brief: what cars cost the server per tick. Printed for the report; bounded loosely (a shared PC)."""
    q = cars
    ids = []
    for i in range(12):
        e = q.con.test("state", "garage-spawn", A, "cagouille" if i % 2 else "quad", X - 30 + 6 * (i % 6), GROUND, Z - 12 + 12 * (i // 6))
        ids.append(e["id"])
    time.sleep(2)
    for who, cid in zip((A, B, C), ids[:3]):
        seat_in(q, who, cid)
        bot(q, who, "drive", 0.8, 0.3)
    time.sleep(2)
    q.con.test("state", "garage-cost", "reset")
    time.sleep(10)
    cost = q.con.test("state", "garage-cost")
    print(f"CARS COST: {cost}")
    for who in (A, B, C):
        bot(q, who, "drive", 0, 0, 1)
    assert cost["cars"] == 12 and cost["driven"] == 3
    assert cost["netUsPerTick"] + cost["survivalUsPerTick"] < 10000, "under 10 ms a tick for 12 cars (a fifth of a tick)"
