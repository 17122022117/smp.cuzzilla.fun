"""Cars: a server dialog (Paper's Dialog API: the race server's menus, the mailbox letter) shows at once wherever the
player is: on foot, in a passenger seat, at the wheel. Found by racing's e2e (2026-12-24): sent to a seated player, it
showed only after they got out, minutes later; chest menus opened while seated.

Same stack and helpers as test_cars.py (imported).
"""
import time

from .test_cars import A, X, Z, build, car, cars, park, seat_in, wait   # noqa: F401


def _timeline(p, since):
    """The client's screen changes since a performance.now() time: [ms after, screen, grabbed, riding, stack]. The
    truth for these tests (window.__smpScreens, SmpCarDebug: every Gui.setScreen): the console's "frame … screen="
    line, which p.g.screens reads, reached the page seconds late or only at the next input (build 9, 2026-12-24)."""
    rows = p.page.evaluate("(t) => (window.__smpScreens || []).filter(r => r[0] >= t)", since)
    return [[round(r[0] - since), r[1], r[2], r[3], r[4][:300]] for r in rows]


def _dialog_shows(q, p, where, timeout=8.0):
    """The server's dialog to A: seconds until A's client opens a dialog screen (None: not within timeout). Closed after."""
    p.close_any_screen()
    time.sleep(0.5)
    n = len(p.g.screens)
    t0 = time.time()
    p.page.evaluate("window.__smpGf = window.__smpGf || []")
    since = p.page.evaluate("performance.now()")
    said = q.con.test("state", "car-dialog", A)
    try:
        wait(lambda: any("Dialog" in r[1] for r in _timeline(p, since)), f"a dialog screen {where}", timeout=timeout, step=0.05)
        return round([r for r in _timeline(p, since) if "Dialog" in r[1]][0][0] / 1000, 3)
    except AssertionError:
        print(f"DIALOG {where}: none within {timeout} s; screens since {p.g.screens[n:]}; the server {said}; "
              f"the client's screen changes {_timeline(p, since)}")
        late = p.page.evaluate("performance.now()")             # (does input let it through? a mouse move only)
        p.page.mouse.move(400, 300)
        p.page.mouse.move(420, 310)
        time.sleep(2.0)
        print(f"DIALOG {where}: after a mouse move at +{round(late - since)} ms: {_timeline(p, since)}; "
              f"game frames in the last 2 s {p.page.evaluate('(t) => (window.__smpGf || []).filter(f => f >= t).length', late)}")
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


def _chest_stays(q, p, where, hold=3.0):
    """A server-opened chest: the client opens a container screen and it is still open hold seconds later, and the
    server still has the chest open (no close from the client)."""
    p.close_any_screen()
    time.sleep(0.5)
    n = len(p.g.screens)
    since = p.page.evaluate("performance.now()")
    said = q.con.test("state", "car-chest", A)
    t0 = time.time()
    try:
        wait(lambda: any("Container" in r[1] for r in _timeline(p, since)), f"a chest screen {where}", timeout=5.0, step=0.05)
    except AssertionError:
        raise AssertionError(f"{where}: no chest screen; screens since {p.g.screens[n:]}; the server {said}; "
                             f"the client's screen changes {_timeline(p, since)}") from None
    opened = [r for r in _timeline(p, since) if "Container" in r[1]][0][0] / 1000
    time.sleep(hold)
    server = q.con.player(A).get("open")
    changes = _timeline(p, since)
    print(f"CHEST {where}: the client's screen changes {[r[:4] for r in changes]}")
    p.close_any_screen()
    assert "Container" in changes[-1][1], f"{where}: the chest closed again on the client: {changes}"
    assert server not in (None, "CRAFTING"), f"{where}: the server's chest was closed (by the client): open {server}; screens {shown}"
    return opened


def test_a_server_chest_opens_and_stays_open_at_the_wheel_and_in_a_seat(cars):
    """Racing (2026-12-24): a chest opened by the server for a seated player closed again at once (the real client
    at the wheel), or never showed (CarBot at the wheel). Seated by the server here (garage-seat), so the player's own
    browser drives: no CarBot."""
    q = cars
    p = q.player(A)
    q.con.test("reset", "garage")
    wait(lambda: p.g.in_world, "A in the world", timeout=60)
    took = {"on foot": _chest_stays(q, p, "on foot")}
    cid = build(q, model="diplomat")
    park(q)
    q.con.test("state", "garage-seat", A, cid, 0)
    wait(lambda: car(q, cid)["riders"][0] == A, "A at the wheel")
    time.sleep(2.0)
    took["at the wheel"] = _chest_stays(q, p, "at the wheel")
    q.con.test("state", "garage-seat", A, cid, 1)
    wait(lambda: car(q, cid)["riders"][1] == A, "A in the passenger seat")
    time.sleep(2.0)
    took["in a passenger seat"] = _chest_stays(q, p, "in a passenger seat")
    print(f"CHEST seconds to the screen (each then open 3 s): {took}")


def test_a_cars_click_boxes_never_show_their_name_other_named_boxes_do(cars):
    """Racing (2026-12-24): "smp-car 21" floated over a car. A car's click boxes are Interaction entities named
    "smp-car <id>" for the driving client's pick (SmpCarPick); vanilla draws a named entity's name under the crosshair.
    Ours never; another plugin's named Interaction keeps its name (the control: proves the record works)."""
    from .test_cars import GROUND, aim_exact, look_at_car
    q = cars
    p = q.player(A)
    q.con.test("reset", "garage")
    wait(lambda: p.g.in_world, "A in the world", timeout=60)
    cid = build(q, model="diplomat")
    park(q)
    p.page.evaluate("window.__smpNames = []; window.__smpNamesLast = {}")
    for side in (-1, 1):
        look_at_car(q, A, cid, side=side)
        time.sleep(1.5)
    look_at_car(q, A, cid, back=True)
    time.sleep(1.5)
    car_names = p.page.evaluate("(window.__smpNames || []).filter(r => r[2].startsWith('smp-car'))")
    c = car(q, cid)
    bx, bz = c["x"], c["z"] - 6
    q.con.run(f"summon interaction {bx:.2f} {GROUND} {bz:.2f} {{CustomName:\"a named box\",width:1f,height:1f}}")
    aim_exact(q, A, (bx + 2.5, GROUND, bz), (bx, GROUND + 0.5, bz))
    time.sleep(1.5)
    names = p.page.evaluate("window.__smpNames || []")
    q.con.run("kill @e[type=interaction,name=\"a named box\"]")
    print(f"NAMES drawn: {names}")
    assert any(r[2] == "a named box" for r in names), f"the control: another named box shows its name: {names}"
    assert not car_names, f"a car's click box showed its name: {car_names}"
