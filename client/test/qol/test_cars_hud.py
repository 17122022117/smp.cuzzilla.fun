"""The car HUD on the HUD kit (SmpHudKit, Slot.CAR): its panel stays in the car slot, its chips (the note, the radio)
in the car slot or the feed's bottom, and with a gun in hand while seated the ammo panel stacks above the car slot,
the chips then inside the car slot (a passenger) or inside the panel (a driver). Nothing of it reaches the voice,
map, look-at or race slots, on the test viewport and on a phone-size one (844x390).
"""
import json
import time

from .test_cars import A, X, Z, build, car, cars, park, wait   # noqa: F401
from .test_cars_seats_guns import arm

PHONE = (844, 390)


def _hud(p):
    s = p.page.evaluate("window.__smpCar || ''")
    return json.loads(s)["hud"] if s else None


def _inside(r, s, what):
    assert s[0] <= r[0] and s[1] <= r[1] and r[2] <= s[2] and r[3] <= s[3], f"{what}: {r} outside {s}"


def _apart(r, s, what):
    assert r[2] <= s[0] or s[2] <= r[0] or r[3] <= s[1] or s[3] <= r[1], f"{what}: {r} overlaps {s}"


def _check(h, where):
    slots, rects = h["slots"], h["rects"]
    assert rects, f"{where}: nothing drawn: {h}"
    car_slot, feed = slots["CAR"], slots["FEED"]
    _inside(rects[0], car_slot, f"{where}: the gauge panel")
    for r in rects[1:]:
        if slots["stacked"]:
            _inside(r, car_slot, f"{where}: a chip with the ammo panel above")
        else:
            union = [min(car_slot[0], feed[0]), feed[1], car_slot[2], car_slot[3]]
            _inside(r, union, f"{where}: a chip (car slot or the feed's bottom)")
    for r in rects:
        for other in ("VOICE", "MAP", "LOOK_AT", "RACE"):
            _apart(r, slots[other], f"{where}: car HUD vs {other}")
        if slots["stacked"]:
            _apart(r, slots["AMMO"], f"{where}: car HUD vs the ammo panel")


def _settle(p, cond, what):
    return wait(lambda: (h := _hud(p)) and cond(h) and h, what, timeout=8)


def test_the_car_hud_keeps_to_its_slot_with_notes_a_gun_and_on_a_phone(cars):
    q = cars
    p = q.player(A)
    cid = build(q, model="diplomat")
    park(q)
    seen = {}
    try:
        for size in ((1280, 720), PHONE):
            p.page.set_viewport_size({"width": size[0], "height": size[1]})
            time.sleep(1.5)
            q.con.run(f"ride {A} dismount")
            q.con.run(f"clear {A}")
            q.con.test("state", "garage-set", cid, "fuel", 2)
            q.con.test("state", "garage-set", cid, "radio", 0)
            q.con.test("state", "garage-seat", A, cid, 0)
            wait(lambda: car(q, cid)["riders"][0] == A, "A at the wheel")
            h = _settle(p, lambda h: h["speed"] >= 0 and h["gear"], "the driver's HUD")
            _check(h, f"{size} driver")
            q.con.test("state", "garage-set", cid, "fuel", 0)       # a long note: out of fuel
            h = _settle(p, lambda h: h["note"].startswith("out of fuel"), "the out-of-fuel note")
            _check(h, f"{size} driver, note")
            assert len(h["rects"]) == 2, f"{size}: the note as a chip above the panel: {h['rects']}"
            seen[f"{size} driver note"] = h["rects"]
            arm(q, A)                                               # a driver holding a gun: no room above
            h = _settle(p, lambda h: h["slots"]["stacked"], "stacked with a gun in hand")
            _check(h, f"{size} driver with a gun, note")
            assert len(h["rects"]) == 1, f"{size}: the driver's note inside the panel: {h['rects']}"
            q.con.test("state", "garage-seat", A, cid, 1)           # a passenger with a gun, the radio on: its chip
            wait(lambda: car(q, cid)["riders"][1] == A, "A in the passenger seat")
            q.con.test("state", "garage-set", cid, "radio", 7)
            h = _settle(p, lambda h: h["radio"] == 7 and h["slots"]["stacked"], "the radio chip, stacked")
            _check(h, f"{size} passenger with a gun, radio")
            assert len(h["rects"]) == 2, f"{size}: the radio chip inside the car slot: {h['rects']}"
            seen[f"{size} passenger radio"] = h["rects"]
            q.con.test("state", "garage-set", cid, "radio", 0)
            q.con.test("state", "garage-set", cid, "fuel", 2)
    finally:
        p.page.set_viewport_size({"width": 1280, "height": 720})
        q.con.run(f"ride {A} dismount")
    print(f"CAR HUD rects: {seen}")
