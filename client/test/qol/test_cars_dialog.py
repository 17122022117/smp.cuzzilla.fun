"""Cars: a server dialog (Paper's Dialog API: the race server's menus, the mailbox letter) shows at once wherever the
player is: on foot, in a passenger seat, at the wheel. Found by racing's e2e (2026-12-24): sent to a seated player, it
showed only after they got out, minutes later; chest menus opened while seated.

Same stack and helpers as test_cars.py (imported).
"""
import time

from .test_cars import A, X, Z, build, car, cars, park, seat_in, wait   # noqa: F401


def _dialog_shows(q, p, where, timeout=8.0):
    """The server's dialog to A: seconds until A's client opens a dialog screen (None: not within timeout). Closed after."""
    p.close_any_screen()
    time.sleep(0.5)
    n = len(p.g.screens)
    t0 = time.time()
    said = q.con.test("state", "car-dialog", A)
    try:
        wait(lambda: any("Dialog" in s for s in p.g.screens[n:]), f"a dialog screen {where}", timeout=timeout, step=0.05)
        return round(time.time() - t0, 2)
    except AssertionError:
        print(f"DIALOG {where}: none within {timeout} s; screens since {p.g.screens[n:]}; the server {said}")
        return None
    finally:
        p.page.keyboard.press("Escape")                       # (the dialog closes with Escape)
        time.sleep(0.5)
        p.close_any_screen()


def test_a_server_dialog_shows_at_once_on_foot_in_a_seat_and_at_the_wheel(cars):
    q = cars
    p = q.player(A)
    q.con.test("reset", "garage")
    wait(lambda: p.g.in_world, "A in the world", timeout=60)
    time.sleep(3)                                             # (just joined: the first dialog came late on foot too)
    took = {"on foot": _dialog_shows(q, p, "on foot")}
    cid = build(q, model="diplomat")
    park(q)
    seat_in(q, A, cid, 1)                                     # a passenger seat
    wait(lambda: car(q, cid)["riders"][1] == A, "A in the passenger seat")
    time.sleep(1.0)
    took["in a passenger seat"] = _dialog_shows(q, p, "in a passenger seat")
    seat_in(q, A, cid, 0)                                     # the wheel
    time.sleep(1.0)
    took["at the wheel"] = _dialog_shows(q, p, "at the wheel")
    print(f"DIALOG seconds from the server's send to the screen: {took}")
    assert took["on foot"] is not None, took
    for where in ("in a passenger seat", "at the wheel"):
        assert took[where] is not None and took[where] <= took["on foot"] + 1.0, f"{where}: {took}"


def test_seated_the_moment_the_car_appears_the_camera_is_the_seats_from_the_first_frames(cars):
    """Racing seats each driver in the tick their car appears to them (taken there from far away). Seen twice: the
    view inside the car's body (brown polygons), vanilla's "Press Left Shift to dismount" over it. While the server
    has the player in the seat, the client's camera must be the car's (seat eyes) within a few frames, never vanilla's
    passenger camera at the seat entity for longer."""
    import json
    q = cars
    p = q.player(A)
    q.con.test("reset", "garage")
    cid = build(q, model="diplomat")
    park(q)
    q.con.run(f"tp {A} {X + 900} -60 {Z}")                    # far away: the client drops the car
    time.sleep(4)
    net = car(q, cid)["net"]
    rows, t0 = [], time.time()
    q.con.test("state", "garage-seat", A, cid, 0)             # beside it and into the driver's seat, one tick
    while time.time() - t0 < 5:
        s = p.g.js("() => window.__smpCar || null")
        st = json.loads(s) if s else {}
        c = next((c for c in st.get("cars", []) if c.get("id") == net), None) if st else None
        rows.append((round(time.time() - t0, 2), st.get("car"), st.get("seat"), (st.get("cam") or {}).get("mode"),
                     c is not None, c.get("loaded") if c else None))
        time.sleep(0.03)
    seen = [r for r in rows if r[4]]                          # from the first frame the client knows the car (seated
    not_seat = [r for r in seen if r[3] != "seat"]            # on the server by then): any camera but the seat's
    print(f"FIRST FRAMES (s, client car, seat, cam mode, car known, model loaded): {seen[:12]} ... {rows[-2:]}")
    print(f"FIRST FRAMES: car known from {seen[0][0] if seen else None} s; not the seat's camera: {len(not_seat)} samples, "
          f"{not_seat[:6]} ... {not_seat[-2:]}")
    assert seen and seen[-1][3] == "seat", f"the client never took the seat's camera: {rows[-3:]}"
    span = (not_seat[-1][0] - seen[0][0]) if not_seat else 0
    assert span <= 0.25, f"not the seat's camera for {span:.2f} s after the car appeared: {not_seat[:8]}"
    assert q.con.player(A)["vehicle"] is not None, "(still seated on the server)"
