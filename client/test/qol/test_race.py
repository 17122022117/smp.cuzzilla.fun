"""Racing (docs/RACING-PLAN.md; smp-polish Racing.java, RaceCars.java): its own server behind the same gateway and
Velocity. Until the client build that knows the /race/ page, a player reaches it the way a Server Link will: logged in
on the smp, then moved by Velocity (`send <player> race`, the console's own command).

G3.2 (cars supervisor's condition): on the racing server CarNet's rules are the race's from the plugin's start, never
CarNet's placeholder (which hurts players on foot by speed), and every rule is safe for a car that isn't a race car
and a player with no race session: a click or a seat is refused, nobody is hurt, nothing throws.
"""
import json
import time

import pytest

from conftest import Game
from qol_fixtures import RACE_PLAYERS, VIEW, Driver, cap_frames

D = RACE_PLAYERS[0][1]


def wait_for(cond, what, timeout=20):
    deadline = time.time() + timeout
    while True:
        v = cond()
        if v:
            return v
        assert time.time() < deadline, f"{what}: {v}"
        time.sleep(0.3)


@pytest.fixture(scope="module")
def race(qol):
    return qol.stack.start_race()


def test_the_race_rules_govern_cars_from_the_start(race):
    """Straight after "Done": nobody has joined and no car exists, and CarNet already asks the race's rules."""
    st = race.test("state", "race-cars")
    assert st["rules"] == "race", st
    assert st["cars"] == {}
    assert race.test("state", "garage")["on"] is False, "no survival cars on the racing server"
    assert race.test("state", "view")["on"] is False, "the view distance stays: every change blanks the road for a moment"


def played_before(g, who):
    """A new browser profile is a first-time player: vanilla's "Move with WASD" toast would sit on the boss bar in every
    picture. Like cars/test_views.py: this profile's options say it played before, and the game loads again with them.
    Nothing in the client changes: a first-time player still gets the toasts."""
    done = g.page.evaluate("""() => { let n = 0; for (let i = 0; i < localStorage.length; i++) { const k = localStorage.key(i);
        if (!k.startsWith('mc:') || !k.endsWith('options.txt')) continue;
        const t = localStorage.getItem(k).split('\\n').filter(l => !l.startsWith('tutorialStep:'));
        while (t.length && t[t.length - 1] === '') t.pop();
        localStorage.setItem(k, t.join('\\n') + '\\ntutorialStep:none\\n'); n++; } return n; }""")
    assert done == 1, f"{who}: the client's options were not found in this profile ({done})"
    g.in_world = False
    g.open()
    g.wait_until(lambda: g.in_world, f"{who} being in the world again", 240000)


@pytest.fixture(scope="module")
def driver(qol, race):
    qol.park_all()
    uid = RACE_PLAYERS[0][0]
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(uid)])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{D} on the smp", 240000)
    played_before(g, D)
    qol.stack.procs["velocity"].send(f"send {D} race")
    wait_for(lambda: D in race.test("state", "race")["players"], f"{D} on the racing server", 60)
    g.page.wait_for_timeout(2500)
    yield Driver(g, D, race)
    ctx.close()


def test_no_session_click_and_seat_are_refused_and_nothing_throws(race, driver):
    """An op's test car (car-spawn: not a race car) and a player with no race session: every rule CarNet can call
    (click, seats, crash, ram with and without a driver, stuck, void, menu, impact, horn) answers without throwing; the
    click was all it did, nobody sits in it, nobody is hurt, and the car never becomes a race car."""
    car = race.test("state", "car-spawn", D)["car"]
    got = race.test("state", "race-cars", "probe", D, car)
    assert got == {"clickWasAll": True, "seated": False, "hurt": False, "raceCar": False}, got
    st = race.test("state", "race-cars")
    assert st["rules"] == "race" and st["cars"] == {}
    assert any(l.startswith("click refused") for l in st["log"]), st["log"]


# ------------------------------------------------------------------------------------------------- G4: the game loop
# The driving comes from CarBot (the net module's own driver side, speaking the car protocol for the player through
# the test hooks), steered here by pure pursuit along the track's centreline: the server judges every pose exactly as
# it would a player's (Rules.moved → Timing, Limits, resets). Track: foundry (a circuit), its one-make car.
import math

R = RACE_PLAYERS[1][1]
TRACK = "foundry"
SHOTS = __import__("pathlib").Path(__import__("os").environ.get("RACE_SHOTS", "/tmp/race-shots"))


def game(race):
    return race.test("state", "race-game")


def act(race, who, *args):
    return race.test("state", "race-do", who, *args)


def bot(race, who, *args):
    return race.test("state", "car-bot", who, *args)


def bot_off(race, who):
    """CarBot off for a player (it answers an error when there's none: already off)."""
    try:
        bot(race, who, "off")
    except Exception as e:                                      # HarnessError "no bot for …"
        assert "no bot" in str(e), e


def run_of(race, who):
    return game(race)["runs"].get(who)


def mark(race):
    return len(race.proc.lines)


def events(race, since, event=None, who=None):
    return [e for e in race.logs("SMPRACE", since)
            if (event is None or e["event"] == event) and (who is None or e.get("player") == who)]


class Pursuit:
    """Steers a CarBot along a list of world points (x, z): a target `ahead` blocks along, speed held near `v`."""

    def __init__(self, race, who, pts, v=12.0, ahead=9.0, gain=2.2, lateral=None):
        self.gain = gain                                         # steering per rad off the target (2.2 weaves when a step takes long)
        self.race, self.who, self.pts, self.v, self.ahead = race, who, pts, v, ahead
        self.lateral = lateral or (lambda p: (p[0], p[2]))
        self.i = 0

    def look(self):
        return run_of(self.race, self.who)

    def step(self):
        r = self.look()
        if r is None:
            return None
        x, z, yaw, v = r["x"], r["z"], r["yaw"], r["speed"]
        n = len(self.pts)
        best, bi = 1e18, self.i
        for k in range(self.i - 5, self.i + 40):                 # nearest point, searching forward
            p = self.pts[k % n]
            d = (p[0] - x) ** 2 + (p[2] - z) ** 2
            if d < best:
                best, bi = d, k % n
        self.i = bi
        k, run = bi, 0.0
        while run < self.ahead:                                  # the target: `ahead` blocks along the line
            a, b = self.pts[k % n], self.pts[(k + 1) % n]
            run += math.hypot(b[0] - a[0], b[2] - a[2])
            k += 1
        tx, tz = self.lateral(self.pts[k % n])
        fx, fz = -math.sin(math.radians(yaw)), math.cos(math.radians(yaw))
        dx, dz = tx - x, tz - z
        left = dx * fz + dz * -fx
        ahead = dx * fx + dz * fz
        ang = math.atan2(left, max(0.1, ahead))
        steer = max(-1.0, min(1.0, -ang * self.gain))           # the car's steer: right +
        throttle = 0.8 if v < self.v - 0.5 else (0.3 if v < self.v + 0.5 else 0.0)
        brake = 0.6 if v > self.v + 2 else 0.0
        self.out(throttle, steer, brake)
        return r

    def out(self, throttle, steer, brake):
        bot(self.race, self.who, "drive", throttle, steer, brake)

    def until(self, cond, what, timeout):
        deadline = time.time() + timeout
        while True:
            r = self.step()
            v = cond(r)
            if v:
                return v
            assert time.time() < deadline, f"{what}: {r}"
            time.sleep(0.08)

    def stop(self):
        bot(self.race, self.who, "drive", 0, 0, 1)


class KeyPursuit(Pursuit):
    """The same line, driven by OUR client with the keys a player presses (W/S, A/D held or let go): the car protocol,
    the client's prediction and the camera are the real thing, so the pictures show the car and the driver's view."""

    def __init__(self, race, who, page, pts, **kw):
        super().__init__(race, who, pts, **kw)
        self.page, self.held = page, set()

    def key(self, k, down):
        if down and k not in self.held:
            self.page.keyboard.down(k)
            self.held.add(k)
        elif not down and k in self.held:
            self.page.keyboard.up(k)
            self.held.discard(k)

    def out(self, throttle, steer, brake):
        self.key("w", throttle > 0.25)
        self.key("s", brake > 0.2)
        self.key("d", steer > 0.15)
        self.key("a", steer < -0.15)

    def stop(self):
        for k in list(self.held):
            self.key(k, False)
        self.key("s", True)
        self.page.wait_for_timeout(1500)
        self.key("s", False)


def driving_real(race, who):
    """Our client drives its race car: the server knows the car and the player is its driver (no CarBot)."""
    cid = wait_for(lambda: (run_of(race, who) or {}).get("carId", -1) >= 0 and run_of(race, who)["carId"], f"{who}'s race car", 30)
    wait_for(lambda: any(c["car"] == cid and c["driver"] != 0 for c in race.test("state", "cars")["cars"]),
             f"{who}'s client has the wheel of car {cid}", 30)


def path(race, copy=0, every=2.0, track=TRACK):
    return race.test("state", "race-path", track, copy, every)


def seated(race, who):
    """The race put them in its car; CarBot has the wheel. (A seat the server had to retry shows as seat-miss in the
    log: RaceGame.seatLater; the test reports it but the player must end up driving.)"""
    wait_for(lambda: (run_of(race, who) or {}).get("carId", -1) >= 0, f"{who}'s race car", 30)
    wait_for(lambda: bot(race, who).get("driving"), f"{who} has the wheel", 30)
    bot(race, who, "drive", 0, 0, 0)


@pytest.fixture(scope="module")
def built(race):
    wait_for(lambda: game(race)["built"], "every track built", 900)
    return game(race)


def test_every_track_is_built_with_its_reference_and_line(built):
    for tid, t in built["tracks"].items():
        assert t["ready"], tid
        if t["kind"] != "PROVING":
            assert t["ref"], f"{tid}: ref.json for this layout"
            assert t["cars"], f"{tid}: no cars (race.classes didn't come through the merged config)"
            assert t["oneMake"] in t["cars"], (tid, t["oneMake"], t["cars"])


@pytest.fixture
def trialist(race, driver, built):
    bot(race, D, "on")
    act(race, D, "trial", TRACK)
    seated(race, D)
    yield D
    close_dialog(driver)
    bot(race, D, "drive", 0, 0, 0)
    act(race, D, "lobby")
    bot(race, D, "off")


def test_the_menus_are_dialogs_with_text_buttons(race, driver, trialist):
    """The car menu (what R / the car button / gamepad X open) is a vanilla dialog while seated too (S2:
    race.menus.seated-dialogs on; G5's "held until they leave the car" was the harness's late console read), restart
    and reset the first two buttons, leaving last, "drive on" in the footer; a real click on "Reset to checkpoint"
    resets the car. On foot the lobby is a vanilla dialog with text buttons (car-nerd review G4 item 1), the last
    track's time trial and quick race first (alone: a race needs somebody else, 12-27); a real click on a track opens the track dialog (a second dialog: its delay is
    noted too), its footer goes back."""
    deadline = time.time() + 4                      # it comes back once the car has stood for 1.75 s, and is filled twice a second
    while len(side := run_of(race, D)["sidebar"]) < 3 and time.time() < deadline:
        time.sleep(0.1)
    assert len(side) >= 3, f"the time-trial sidebar: car, best, record (+ medals): {side}"
    since, csince = mark(race), client_now(driver)
    act(race, D, "carmenu")
    car = menu_shown(race, driver, since, csince, "car-trial")
    assert not car.get("chest"), f"seated: a dialog (race.menus.seated-dialogs) {car}"
    assert car["buttons"] == ["restart_flying", "reset", "restart_standing", "gearbox", "change_car", "other_track", "lobby"], car
    assert car["exit"] == "drive", car
    shot(driver, "menu-car")
    since = mark(race)
    click_menu(race, driver, car, "reset")
    wait_for(lambda: events(race, since, "reset", D), "the reset from the clicked button", 10)
    wait_for(lambda: not menu_up(screen_now(driver)), f"the car menu closed after the click ({screen_now(driver)})", 10)
    assert run_of(race, D)["carId"] >= 0, "still in the car"
    bot(race, D, "drive", 0, 0, 0)
    act(race, D, "lobby")                                         # on foot in the lobby
    wait_for(lambda: run_of(race, D) is None or run_of(race, D).get("carId", -1) < 0, "out of the car", 15)
    since, csince = mark(race), client_now(driver)
    act(race, D, "menu")
    lobby = menu_shown(race, driver, since, csince, "lobby")
    assert not lobby.get("chest"), f"on foot: a dialog {lobby}"
    assert lobby["buttons"][:2] == ["trial_last", "quick"], f"alone on the server: the time trial first {lobby}"
    assert "proving" in lobby["buttons"] and any(b.startswith("track:") for b in lobby["buttons"]), lobby
    shot(driver, "menu-lobby")
    since, csince = mark(race), client_now(driver)
    click_menu(race, driver, lobby, "track:" + TRACK)
    track = menu_shown(race, driver, since, csince, "track")
    shot(driver, "menu-track")
    click_menu(race, driver, track, track["exit"])                # back: the lobby again
    close_dialog(driver)


def test_the_boss_bar_carries_the_lap_clock_and_seating_says_what_shift_does(race, trialist):
    """The time trial's per-frame numbers are in the boss bar's title (car-nerd review G4 item 3); right after seating
    the action bar says what Shift does here, over vanilla's "Press Left Shift to dismount" (item 5)."""
    import re

    def this_seats_lines():
        logs = race.logs("SMPRACE")
        seat = max(i for i, e in enumerate(logs) if e["event"] == "trial" and e.get("player") == D)
        return [e for e in logs[seat + 1:] if e["event"] == "seated-line" and e.get("player") == D]
    # the line follows any one-time hints on the action bar (RaceGame.seatedLine: 3 s each, queued; it waits up to 8 s):
    # a first trial queues race-trial, race-reset, race-menu, race-limits (S2 run: still holding at the next seat)
    seated_lines = wait_for(this_seats_lines, "the seated line for this seat (after any queued hints)", 12)
    assert seated_lines[-1]["key"] == "race-seated-trial", seated_lines
    bar = wait_for(lambda: (run_of(race, D) or {}).get("bar"), "the time-trial boss bar", 10)
    assert "foundry" in bar.lower() or "lap" in bar.lower(), bar
    assert re.search(r"lap \d", bar), f"the lap in the boss bar: {bar}"


def test_the_long_controller_greeting_waits_until_the_race_is_over(race, driver, built):
    """Standing in a race car isn't a break (the grid, a reset): the greeting would lie over the road when it goes."""
    import json
    from qol.test_gamepad import RS, STUB, Pad
    from qol_fixtures import chat_lines
    g = driver.g
    greeted = lambda: [l for l in chat_lines(g, n) if "Controller connected." in l]
    n = len(g.console)
    assert not g.js("() => localStorage.getItem('smp.gamepad.greeted')"), "no pad used in this browser before"
    bot_off(race, D)                                              # (CarBot would stand in for the real client)
    act(race, D, "trial", TRACK)
    driving_real(race, D)
    g.wait_until(lambda: json.loads(g.js("() => window.__smpCar || '{}'")).get("car"), "the client is in the race car", 10000)
    pad = Pad(driver)
    g.js(STUB)
    try:
        pad.tap(RS)
        g.page.wait_for_timeout(6000)                             # (an ordinary car standing: 3 s)
        assert greeted() == []
        act(race, D, "lobby")
        g.wait_until(lambda: greeted(), "the greeting, out of the car", 20000)
        assert len(greeted()) == 1
    finally:
        pad.neutral()
        g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")


def test_a_bot_lap_in_time_trial_gives_a_valid_time(race, trialist):
    since = mark(race)
    pts = path(race, game(race)["runs"][D]["copy"])["points"]
    drv = Pursuit(race, D, pts, v=12.0)
    drv.until(lambda r: events(race, since, "lap", D), "a lap", 240)
    drv.stop()
    lap = events(race, since, "lap", D)[0]
    assert lap["valid"], lap
    assert 40 < lap["time"] < 200, lap
    assert lap["pb"], "the first lap is a personal best"
    r = run_of(race, D)
    assert r["best"] == pytest.approx(lap["time"], abs=0.001)


CUT_TRACK, CUT_CAR, CUT_FROM, CUT_TO = "quarry_dash", "quad", 372, 445


def test_a_corner_cut_over_the_runoff_is_caught(race, trialist):
    """All four wheels on the inside run-off through a long corner, saving time: the lap doesn't count.

    Quarry Dash's bend at s 372-445 in the quad: the one place where a bot can hold a cut. Its inside run-off is 4
    blocks deep for a car one block wide, and the road turns through some 130 degrees. (Until 2026-12-27 this drove
    Foundry's sharpest corner in a road
    car: 2-3 blocks of run-off between kerb and barrier, narrower than the line needed, so the line jumped between
    run-off and centreline ten times in 70 blocks and the car never had all four wheels off for more than half a second.
    Nothing was cut, and nothing was reported.)"""
    act(race, D, "trial", CUT_TRACK, CUT_CAR)
    wait_for(lambda: events(race, 0, "trial", D)[-1]["track"] == CUT_TRACK, "the sprint's time trial", 30)
    seated(race, D)
    pts = path(race, game(race)["runs"][D]["copy"], track=CUT_TRACK)["points"]
    span = [p for p in pts if CUT_FROM <= p[3] <= CUT_TO]
    side = 1 if sum(p[4] for p in span) >= 0 else -1
    deep = [p for p in span if CUT_FROM + 20 <= p[3] <= CUT_TO - 20]
    INSIDE = 7.0                                                  # blocks inside the centreline, eased in and out over 20
    assert deep and all(p[5] + 1 <= INSIDE <= p[6] - 1.5 for p in deep), \
        f"the bend's inside run-off no longer has room for the line: {[(p[3], p[5], p[6]) for p in deep]}"

    def inside(i):                                                # the line: one smooth curve, never back on the road half way
        p, a, b = pts[i], pts[max(0, i - 1)], pts[min(len(pts) - 1, i + 1)]
        d = side * INSIDE * max(0.0, min(1.0, (p[3] - CUT_FROM) / 20, (CUT_TO - p[3]) / 20))
        hx, hz = b[0] - a[0], b[2] - a[2]
        h = math.hypot(hx, hz)
        return [p[0] + hz / h * d, p[1], p[2] - hx / h * d, *p[3:]]

    line = [inside(i) for i in range(len(pts))]
    a, b = line[-4], line[-1]                                     # a sprint: straight on past the finish
    h = math.hypot(b[0] - a[0], b[2] - a[2])
    line += [[b[0] + (b[0] - a[0]) / h * 2 * k, b[1], b[2] + (b[2] - a[2]) / h * 2 * k, b[3] + 2 * k, 0, 0, 0] for k in range(1, 30)]

    def pace(i):                                                  # slowly onto the whole-block steps, else 8 b/s
        return 5.0 if any(line[j + 1][1] - line[j][1] > 0.6 for j in range(i, min(i + 8, len(line) - 1))) else 8.0

    since, steps = mark(race), [time.time()]
    # (simulated on the physics core with steering steps of 150-400 ms and up to 250 ms on the way: one cut, no wall)
    drv = Pursuit(race, D, line, v=8.0, ahead=11.0, gain=1.1)

    def judged(r):
        steps.append(time.time())
        drv.v = pace(drv.i)
        return events(race, since, "lap", D)

    try:
        lap = drv.until(judged, "the finish line", 300)[0]
    finally:
        drv.stop()
    cuts = events(race, since, "cut", D)
    print(f"CUT {cuts}; lap {lap}; {(steps[-1] - steps[0]) / len(steps) * 1000:.0f} ms a steering step")
    assert not events(race, since, "reset", D), "driven in one go: no reset"
    assert len(cuts) == 1 and cuts[0]["saved"] > 0.2, f"one cut, over the limit: {cuts}"
    assert not lap["valid"] and lap.get("why") == "track limits", f"the lap with the cut: {lap}"


def test_reset_from_the_car_menu_puts_the_car_back_and_holds_it(race, trialist):
    pts = path(race, game(race)["runs"][D]["copy"])["points"]
    drv = Pursuit(race, D, pts, v=10.0)
    drv.until(lambda r: r and r["along"] > 120, "120 blocks along", 90)
    drv.stop()
    since = mark(race)
    act(race, D, "reset")
    done = wait_for(lambda: events(race, since, "reset", D), "the reset", 10)[0]
    r = wait_for(lambda: (lambda r: r if math.hypot(r["x"] - done["x"], r["z"] - done["z"]) < 1.5 else None)(run_of(race, D)),
                 f"the car at the reset pose {done}", 3)
    rel = wait_for(lambda: events(race, since, "release", D), "released after the hold", 5)[0]
    assert 0.9 <= rel["at"] - done["at"] <= 2.0, f"held about a second after the reset: {rel['at'] - done['at']:.2f} s"
    assert not run_of(race, D)["held"]
    assert run_of(race, D)["resetPending"] is False
    assert not events(race, since, "seat-miss", D)


@pytest.fixture(scope="module")
def rival(qol, race):
    uid = RACE_PLAYERS[1][0]
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(uid)])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{R} on the smp", 240000)
    played_before(g, R)
    qol.stack.procs["velocity"].send(f"send {R} race")
    wait_for(lambda: R in race.test("state", "race")["players"], f"{R} on the racing server", 60)
    g.page.wait_for_timeout(2500)
    yield Driver(g, R, race)
    ctx.close()


def shot(g, name):
    SHOTS.mkdir(parents=True, exist_ok=True)
    g.page.screenshot(path=str(SHOTS / f"{name}.png"))


# ---------------------------------------------------------------------------------- G5: racing menus as vanilla dialogs
DIALOG_HEADER, DIALOG_FOOTER = 33, 33     # GUI px: vanilla's HeaderAndFooterLayout (test_mailbox.dialog_xy)


def dialog_xy(p, scr, button):
    """Page position of a button of a racing dialog (RaceMenus.show), from what the server logged for it: the body's
    line count, the columns and the buttons in order. Like test_mailbox.dialog_xy: the column hangs from the top (30 px
    under the 33 px header, higher when the screen is too short) and the exit button sits in the 33 px footer. The body
    (plain lines, never wrapped at its 300 px) is 9 px a line; the text widget may pad it by up to 4 px top and bottom,
    so the aim takes the middle (+4): a 20 px button is hit either way. Buttons: 20 px rows, 2 px apart; 220 px wide in
    one column, 150 px in two."""
    _, _, w, h = p.gui()
    cx = w / 2
    if button == scr["exit"]:
        return p.gui_xy(cx, h - 22)
    i, cols = scr["buttons"].index(button), scr["columns"]
    rows = (len(scr["buttons"]) + cols - 1) // cols
    body = scr["bodyLines"] * 9 + 4 + 10 if scr["bodyLines"] else 0
    top = max(DIALOG_HEADER, min(DIALOG_HEADER + 30, h - DIALOG_FOOTER - (body + rows * 22 - 2)))      # (longer than the screen: it scrolls, from the header down)
    y = top + body + (i // cols) * 22 + 10
    alone = i == len(scr["buttons"]) - 1 and i % cols == 0         # (a last row of one button is centred)
    x = cx if cols == 1 or alone else cx - (cols * 150 + (cols - 1) * 2) / 2 + (i % cols) * 152 + 75
    return p.gui_xy(x, y)


# The client's screens: window.__smpScreens (SmpCarDebug.screenRow, every Gui.setScreen, local test pages only), rows
# [performance.now() ms, screen class ("-" = none), mouse grabbed before, riding, JS stack]. Never the console's
# "frame … screen=" line (drv.g.screens): it reached the page late or only at the next input, which made G5 runs 1-3
# report seated dialogs and chests as broken.
SCREEN_ROWS_MAX = 2000                    # SmpCarDebug stops recording at this many rows


def client_now(drv):
    """The client page's clock (performance.now() ms), the time base of window.__smpScreens."""
    return drv.page.evaluate("performance.now()")


def screen_rows(drv, since=0.0):
    """The client's screen changes since a client_now() time, oldest first."""
    return drv.page.evaluate("(t) => (window.__smpScreens || []).filter(r => r[0] >= t)", since)


def screen_now(drv):
    """The screen the client has up now ("-" = none, also before the first change)."""
    n, last = drv.page.evaluate("() => { const r = window.__smpScreens || []; return [r.length, r.length ? r[r.length - 1][1] : '-']; }")
    assert n < SCREEN_ROWS_MAX, f"window.__smpScreens is full ({n} rows): the screen read is no longer current"
    return last


def is_dialog(screen):
    return "Dialog" in screen


def is_chest(screen):
    return screen == "ContainerScreen"


def menu_up(screen):
    """A racing menu or its wait for the server (a dialog button with WAIT_FOR_RESPONSE) is up."""
    return is_dialog(screen) or is_chest(screen) or screen == "WaitingForResponseScreen"


def dump_screens(drv, name, since=0.0):
    """Every screen row since `since` (with the JS stacks: who opened and who closed) to SHOTS/screens-<name>.json."""
    import json
    SHOTS.mkdir(parents=True, exist_ok=True)
    path = SHOTS / f"screens-{name}-{time.strftime('%H%M%S')}.json"
    path.write_text(json.dumps({"since": since, "rows": screen_rows(drv, since)}, indent=1))
    return path


def client_shows(drv, csince, kind, want, what):
    """The client opened a `want` screen (is_dialog / is_chest) since csince, and it is still up 500 ms later. A screen
    that opens and closes again is dumped with its stacks (for the cars team) and fails."""
    # (40 s like test_mailbox.open_dialog: a freshly booted headless client under load took > 20 s for its FIRST
    # dialog there)
    row = wait_for(lambda: next((r for r in screen_rows(drv, csince) if want(r[1])), None),
                   f"{drv.name}'s client shows the {kind} {what} (screen changes "
                   f"{[r[:4] for r in screen_rows(drv, csince)]})", 40)
    drv.page.wait_for_timeout(500)
    after = [r for r in screen_rows(drv, row[0]) if r[0] > row[0] or r[1] != row[1]]
    if after and not want(after[-1][1]):
        path = dump_screens(drv, f"{kind}-closed", csince)
        raise AssertionError(f"{drv.name}'s {kind} {what} ({row[1]}) opened and closed again: "
                             f"{[r[:4] for r in after]}; rows with stacks in {path}")
    return row


def dialog_shown(race, drv, since, csince, kind):
    """The server showed `kind` to the driver since `since` (its log), and the client opened a dialog screen since
    csince (client_now() taken with `since`) that stays up."""
    scr = wait_for(lambda: ([e for e in events(race, since, "screen", drv.name) if e["kind"] == kind] or [None])[-1],
                   f"the {kind} dialog for {drv.name}", 15)
    seen = client_now(drv)                                        # the server has opened it (its log line is in)
    row = client_shows(drv, csince, kind, is_dialog, "dialog")
    note_delay(kind, (row[0] - seen) / 1000)
    return scr


def note_delay(kind, s):
    """From the test seeing the server's open (its log line) to the client's dialog screen (its __smpScreens row),
    per dialog in order; below 0 = the client was first. Kept beside the shots: dialog-delays.txt."""
    SHOTS.mkdir(parents=True, exist_ok=True)
    with open(SHOTS / "dialog-delays.txt", "a") as f:
        f.write(f"{time.strftime('%H:%M:%S')} {kind} {s:.2f} s\n")
    print(f"DIALOG {kind}: the client showed it {s:.2f} s after the server opened it")


def close_dialog(drv):
    """A dialog is no inventory, so close_any_screen (which asks the server) can't see one: Escape runs its exit
    button (the server dismisses it). G5 run 1: a lobby dialog that showed late stayed up into the race test, and
    grab()'s click landed on one of its buttons."""
    for _ in range(3):
        cur = screen_now(drv)
        if not (is_dialog(cur) or cur == "WaitingForResponseScreen"):
            return
        drv.close_screen()
        drv.page.wait_for_timeout(600)


def menu_shown(race, drv, since, csince, kind):
    """A racing menu, as the server logged it: a dialog, or the chest form (RaceMenus.showChest: a seated player with
    race.menus.seated-dialogs off)."""
    scr = wait_for(lambda: ([e for e in events(race, since, "screen", drv.name) if e["kind"] == kind] or [None])[-1],
                   f"the {kind} menu for {drv.name}", 15)
    if not scr.get("chest"):
        return dialog_shown(race, drv, since, csince, kind)
    client_shows(drv, csince, kind, is_chest, "chest")
    return scr


def click_menu(race, drv, scr, button):
    """A real click on a racing menu's button: an item of the chest form, or a dialog button."""
    if not scr.get("chest"):
        return click_dialog(race, drv, scr, button)
    since = mark(race)
    slot = scr["exitSlot"] if button == scr["exit"] else scr["slots"][scr["buttons"].index(button)]
    drv.click(drv.container_slot_xy(scr["rows"], slot))
    got = wait_for(lambda: events(race, since, "choose", drv.name), f"{drv.name}'s click on {button} ({scr['kind']})", 10)[0]
    assert got["button"] == button and got["kind"] == scr["kind"], f"clicked {button} on {scr}, the server heard {got}"
    return got


def dialog_button(drv, scr, button):
    """The client's own rect of a racing dialog's button (GUI px, by its place in what the server logged) and whether all of it
    lies between the title and the footer, where it can be pressed."""
    raw = drv.g.js("() => window.__smpHud || '{}'")
    ws = [w for w in (json.loads(raw).get("widgets") or []) if w["h"] == 20 and w["w"] >= 150]
    assert len(ws) == len(scr["buttons"]) + 1, f"{len(scr['buttons'])} buttons and the exit: {ws}"
    w = ws[scr["buttons"].index(button)]
    return w, w["y"] >= DIALOG_HEADER and w["y"] + w["h"] <= drv.gui()[3] - DIALOG_FOOTER


def bring_button(drv, scr, button, scroll):
    """Scrolls a list longer than the screen, as a player would, until the button is whole and at rest: its page position.
    scroll(down) is one turn of the wheel, a swipe, a push of the stick."""
    for _ in range(40):
        a, _in = dialog_button(drv, scr, button)
        drv.page.wait_for_timeout(300)                            # (the client's list of rects is some frames old)
        b, whole = dialog_button(drv, scr, button)
        if a == b and whole:
            return drv.gui_xy(b["x"] + b["w"] / 2, b["y"] + b["h"] / 2)
        if a == b:
            scroll(b["y"] >= DIALOG_HEADER)
            drv.page.wait_for_timeout(200)
    raise AssertionError(f"{button} never came onto the screen: {b}")


def click_dialog(race, drv, scr, button):
    """A real click on the button in the driver's client, scrolled to when the list is longer than the screen; the server must
    hear exactly that button."""
    since = mark(race)
    x, y = dialog_xy(drv, scr, button)
    if button != scr["exit"] and y > drv.gui_xy(0, drv.gui()[3] - DIALOG_FOOTER - 10)[1]:
        def wheel(down):
            drv.page.mouse.move(*drv.gui_xy(drv.gui()[2] / 2, drv.gui()[3] / 2))
            drv.page.mouse.wheel(0, 60 if down else -60)
        x, y = bring_button(drv, scr, button, wheel)
    drv.click((x, y))
    got = wait_for(lambda: events(race, since, "choose", drv.name), f"{drv.name}'s click on {button} ({scr['kind']})", 10)[0]
    assert got["button"] == button and got["kind"] == scr["kind"], f"clicked {button} on {scr}, the server heard {got}"
    return got


def test_a_two_player_race_counts_down_and_gives_results(race, driver, rival, built):
    driver.close_any_screen()
    close_dialog(driver)
    since = mark(race)
    bot_off(race, D)                                              # D: our real client drives (keys); R: CarBot
    bot(race, R, "on")
    act(race, D, "open", TRACK, built["tracks"][TRACK]["oneMake"], 1)
    # (after a one-time hint when one comes with the seat: the line follows it, RaceGame.seatedLine)
    def line(who):
        return wait_for(lambda: [e for e in events(race, since, "seated-line") if e.get("player") == who], f"{who}'s seated line", 12)[0]["key"]
    assert line(D) == "race-seated-warm-up", "alone in the race: a warm-up"
    act(race, R, "open", TRACK)
    driving_real(race, D)
    seated(race, R)
    driver.grab()
    driver.page.wait_for_timeout(1500)
    shot(driver, "race-forming")
    assert line(R) == "race-seated-forming", "seated in a forming race"
    told = [m["to"] for m in race.logs("SMPMSG", since) if m["key"] == "race-gather"]
    assert told == [D], f"the one who warmed up is told why they are back on the grid: {told}"
    bar = run_of(race, D)["bar"]
    assert bar.startswith("forming · ") and " ready · " in bar, f"the forming boss bar, short (item 4): {bar}"
    side = run_of(race, D)["sidebar"]
    assert len(side) >= 2 and any(D in l for l in side) and any(R in l for l in side), f"on the grid the sidebar lists both drivers: {side}"
    for who in (D, R):
        act(race, who, "ready")
    wait_for(lambda: events(race, since, "grid"), "the grid", 40)
    at_grid = mark(race)
    lights = wait_for(lambda: events(race, since, "light"), "the start lights", 30)
    shot(driver, "race-lights")
    assert all(run_of(race, w)["held"] for w in (D, R)), "held on the grid"
    wait_for(lambda: events(race, since, "go"), "lights out", 30)
    loud = [m for m in race.logs("SMPMSG", at_grid) if m["channel"] == "CHAT" and m["key"].startswith("race-")]
    assert not loud, f"chat from racing between the grid and GO (the screen stays clean): {loud}"
    lit = [e for e in events(race, since, "light") if e["on"] > 0]
    assert [e["on"] for e in lit][:5] == [1, 2, 3, 4, 5], lit
    pts = path(race, 0)["points"]
    # R slower than D, so both finish inside the race's 60 s after the first finisher whatever our client's keys do
    # (D's keys are taps of a whole steering step, 150-300 ms: aimed further ahead and steered gently, or a race car, faster
    # since 2026-12-27, weaves into the barriers. Simulated on the physics core: no wall up to 300 ms a step; as it was, one a lap)
    drivers = [KeyPursuit(race, D, driver.page, pts, v=10.0, ahead=11.0, gain=1.5), Pursuit(race, R, pts, v=9.0)]
    deadline, shotted, off = time.time() + 300, False, None
    while not events(race, since, "results"):
        assert time.time() < deadline, game(race)["races"]
        first = events(race, since, "finished")
        if off is None and first:
            who = first[0]["player"]
            off = finished_off(race, driver, rival, since, who)
            d = next(x for x in drivers if x.who == who)
            if isinstance(d, KeyPursuit):                         # on foot in the lobby now: hands off the keys
                for k in list(d.held):
                    d.key(k, False)
            drivers = [x for x in drivers if x is not d]
        for d in drivers:
            d.step()
        mine = run_of(race, D) or {}
        if not shotted and mine.get("passed", 0) >= 3:               # (along wraps: ~1070 on the grid before the line)
            assert mine["sidebar"] == [], f"nothing over the windscreen while driving (owner 12-27, option D): {mine['sidebar']}"
            bar = mine["bar"]
            assert __import__("re").match(r"(Lap \d+/\d+|FINAL LAP) · P\d · \d+:\d\d\.\d", bar), f"the per-frame boss bar (item 3): {bar}"
            shot(driver, "race-hud-mid-lap")
            shotted = True
        time.sleep(0.05)
    for d in drivers:
        d.stop()
    assert shotted, "the mid-lap HUD check ran"
    assert off is not None, "the winner left the track"
    assert len(events(race, since, "finished")) == 2, "the other driver, still racing, finished after the winner's car left the track"
    res = events(race, since, "results")[0]
    assert sorted(res["order"]) == sorted([D, R]), res
    fin = events(race, since, "place")
    assert [f["place"] for f in fin] == [1, 2] and [f["player"] for f in fin] == res["order"], (fin, res)
    print("PLACES said after the line:", [round(f["after"], 2) for f in fin])
    assert res["fastest"] > 0
    at_results, c_results = mark(race), client_now(driver)
    t_results = time.time()
    driver.page.wait_for_timeout(1500)
    shot(driver, "race-results")                                 # results first: the place title and the chat table
    assert not events(race, at_results, "vote-open"), "the race-again dialog waits until the results were seen"
    wait_for(lambda: events(race, at_results, "vote-open"), "the race-again dialog", 15)
    after = time.time() - t_results
    assert after >= 5.0, f"the vote opened {after:.1f} s after the results (item 2: ~6-8 s)"
    vote = menu_shown(race, driver, at_results, c_results, "vote")
    # (the results are in the dialog's body, seated too: race.menus.seated-dialogs)
    assert not vote.get("chest") and vote["buttons"] == ["vote_same", "vote_next", "lobby"] and vote["bodyLines"] >= 3, vote
    shot(driver, "race-vote")
    click_menu(race, driver, vote, vote["exit"])
    wait_for(lambda: not menu_up(screen_now(driver)), f"the vote menu closed ({screen_now(driver)})", 10)
    for who in (D, R):                                            # else the vote runs out and they race again (test_race_session)
        act(race, who, "lobby")
    race.test("state", "race-do", R, "menu")
    assert race.test("state", "race")["players"][R]["buttons"][:2] == ["quick", "trial_last"], "with company: quick race first"


def finished_off(race, driver, rival, since, who):
    """Owner 12-24: a winner kept driving and rammed the cars still racing. A finished car leaves the track at once (no
    collision groups yet, RaceGame.finishedOff): the car is gone from the world, its driver stands in the lobby on foot,
    the run (boss bar "finished", sidebar standings, results) is kept. Nobody not racing has a car on the track."""
    fin = events(race, since, "finished", who)[0]
    gone = wait_for(lambda: events(race, since, "finished-off", who), f"{who}'s car taken off the track after the finish", 5)[0]
    cid = gone["car"]
    assert not any(c["car"] == cid for c in race.test("state", "cars")["cars"]), "the finished car is gone from the world"
    me = race.test("state", "race-game")["players"][who]
    assert not me["seated"], f"the finished driver is out of the car: {me}"
    r = run_of(race, who)
    assert r is not None and r["carId"] < 0, f"the run is kept (results to come), without a car: {r}"
    assert r["bar"].startswith("finished"), f"the boss bar says finished: {r['bar']}"
    other = D if who == R else R
    o = run_of(race, other)
    assert o is not None and o["carId"] >= 0, f"the other driver still races in their car: {o}"
    cars = race.test("state", "cars")["cars"]
    assert o["carId"] in [c["car"] for c in cars] and cid not in [c["car"] for c in cars], f"the racer's car drives on, the winner's is gone: {cars}"
    (driver if who == D else rival).page.wait_for_timeout(1200)
    shot(driver if who == D else rival, "finished-off-winner-view")
    shot(driver if who == R else rival, "finished-off-racer-view")
    print(f"FINISHED-OFF car {cid} after finish {fin}")
    assert set(items(race, who)) == {MENU_KEY}, f"waiting for the results: the race menu and nothing else: {items(race, who)}"
    if who == D:                                                  # (R is a CarBot at a page nobody clicks)
        menu_item_works(race, driver, "finished")
    return mark(race)


@pytest.mark.parametrize("ping", [20, 250])
def test_the_grid_holds_still_under_throttle_taps(race, driver, rival, built, ping):
    """Owner 12-24 (live): during the countdown, throttling and letting go pushed the car forward a bit (the idle creep
    the grid hold's governor didn't cap, CarSim). OUR client at a ping of `ping` ms (Chromium's network emulation on the
    page) taps W and S (a quarter second, then let go) through the grid and the lights; the rival's CarBot taps the
    throttle too. Neither car may move by a millimetre: not on the server, not on our client's screen (its predicted
    car, window.__smpCarTrace), and nothing snaps back."""
    wait_for(lambda: not [r for r in game(race)["races"] if r["track"] == TRACK and r["phase"] != "CLOSED"],
             "the last race on the track closed (results and the vote take 25 s)", 90)
    driver.close_any_screen()
    close_dialog(driver)
    cdp = driver.page.context.new_cdp_session(driver.page)
    cdp.send("Network.enable")
    cdp.send("Network.emulateNetworkConditions", {"offline": False, "latency": ping, "downloadThroughput": -1, "uploadThroughput": -1})
    try:
        since = mark(race)
        bot_off(race, D)
        bot(race, R, "on")
        act(race, D, "open", TRACK, built["tracks"][TRACK]["oneMake"], 1)
        act(race, R, "open", TRACK)
        driving_real(race, D)
        seated(race, R)
        driver.grab()
        for who in (D, R):
            act(race, who, "ready")
        wait_for(lambda: events(race, since, "grid"), "the grid", 40)
        driver.page.wait_for_timeout(1500)                        # placed on the grid (one correction) and settled
        cid = run_of(race, D)["carId"]
        s0 = {w: (run_of(race, w)["x"], run_of(race, w)["z"]) for w in (D, R)}
        driver.g.js("() => { window.__smpCarTrace = []; }")
        server_most = {D: 0.0, R: 0.0}
        last_press, taps, k = None, 0, 0
        while not events(race, since, "go"):
            key = "w" if k % 3 != 2 else "s"                      # mostly throttle, now and then the brake (reverse)
            last_press = driver.page.evaluate("performance.now()")
            driver.page.keyboard.down(key)
            bot(race, R, "drive", 1, 0, 0)
            driver.page.wait_for_timeout(250)
            driver.page.keyboard.up(key)
            bot(race, R, "drive", 0, 0, 0)
            taps, k = taps + 1, k + 1
            for _ in range(5):                                    # let go: 0.5 s, where the creep showed
                if events(race, since, "go"):
                    break
                for w in (D, R):
                    r = run_of(race, w)
                    if events(race, since, "go"):         # lights out while we asked: from here on a car may roll
                        break
                    server_most[w] = max(server_most[w], math.hypot(r["x"] - s0[w][0], r["z"] - s0[w][1]))
                driver.page.wait_for_timeout(100)
        rows = driver.g.js("() => { const t = window.__smpCarTrace || []; window.__smpCarTrace = null; return t; }")
        mine = [r for r in rows if r[1] == cid and r[0] < last_press]  # (the last tap may already be after lights out)
        x0, z0 = (mine[0][2], mine[0][4]) if mine else (0, 0)
        client_most = max((math.hypot(r[2] - x0, r[4] - z0) for r in mine), default=-1)
        print(f"GRID-HOLD ping {ping}: taps {taps}, client rows {len(mine)}, client most {client_most:.4f}, "
              f"server most D {server_most[D]:.4f} R {server_most[R]:.4f}")
        assert taps >= 3 and len(mine) > 100, f"taps {taps}, client rows {len(mine)}"
        assert server_most[D] < 0.01 and server_most[R] < 0.01, f"the server's cars moved on the grid: {server_most}"
        assert client_most < 0.01, f"our client's car moved on the grid (prediction): {client_most:.4f} blocks"
        shot(driver, f"grid-hold-ping{ping}")
    finally:
        cdp.send("Network.emulateNetworkConditions", {"offline": False, "latency": 0, "downloadThroughput": -1, "uploadThroughput": -1})
        cdp.detach()
        for who in (D, R):
            if run_of(race, who):
                act(race, who, "lobby")
        bot_off(race, R)


def test_shift_in_a_race_is_refused_without_flicker_and_twice_retires(race, driver, rival, built):
    """OUR client, in a running race (forming lets anyone leave freely): one Shift is refused (the seat never empties on
    the server, our client keeps the wheel), a second Shift within the window retires. Screenshots before/after the
    refused Shift go to RACE_SHOTS for the eye."""
    wait_for(lambda: not [r for r in game(race)["races"] if r["track"] == TRACK and r["phase"] != "CLOSED"],
             "the last race on the track closed (results and the vote take 25 s)", 70)
    driver.close_any_screen()
    close_dialog(driver)                                          # the race-again vote: grab() must not click into it
    since = mark(race)
    bot_off(race, D)
    bot(race, R, "on")
    act(race, D, "open", TRACK, built["tracks"][TRACK]["oneMake"], 1)
    act(race, R, "open", TRACK)
    driving_real(race, D)
    seated(race, R)
    for who in (D, R):
        act(race, who, "ready")
    wait_for(lambda: events(race, since, "go"), "lights out", 60)
    driver.grab()
    driver.page.wait_for_timeout(800)
    shot(driver, "shift-before")
    cid = run_of(race, D)["carId"]

    def wheel():
        return any(c["car"] == cid and c["driver"] != 0 for c in race.test("state", "cars")["cars"])

    driver.page.keyboard.down("Shift")
    seen = []
    for _ in range(12):                                           # 1.2 s: never out of the seat, never off the wheel
        r = run_of(race, D)
        seen.append((None if r is None else r["carId"], wheel()))
        time.sleep(0.1)
    shot(driver, "shift-held")                                   # the eye while Shift is still down (refused)
    driver.page.keyboard.up("Shift")
    shot(driver, "shift-after")
    driver.page.wait_for_timeout(500)
    shot(driver, "shift-released")                               # 0.5 s after letting go: the eye back up?
    assert all(c == cid and w for c, w in seen), f"one Shift in a running race: {seen}"
    driver.page.wait_for_timeout(600)
    for _ in range(2):
        driver.page.keyboard.down("Shift")
        driver.page.wait_for_timeout(150)
        driver.page.keyboard.up("Shift")
        driver.page.wait_for_timeout(150)
    wait_for(lambda: run_of(race, D) is None or run_of(race, D)["carId"] < 0, "retired by Shift twice", 10)
    # retiring clears the race at once (supervisor 12-23): the race's car gone, out of the seat, no race boss bar or
    # standings on the server's side ("shift-after" above is the refused FIRST press: the race HUD is meant to be up)
    time.sleep(0.5)
    st = race.test("state", "race-game")
    me = st["players"][D]
    assert not me["seated"] and me["bossbars"] == 0 and me["sidebar"] == 0, f"after retiring: {me}"
    assert not any(c["car"] == cid for c in race.test("state", "cars")["cars"]), "the retired car is gone"
    driver.page.wait_for_timeout(700)
    shot(driver, "shift-retired")
    for who in (D, R):
        if run_of(race, who):
            act(race, who, "lobby")
    bot_off(race, R)


# ------------------------------------------------------------------------------- owner 12-24: the driver's arms (bug 1)
def car_state(drv):
    import json
    s = drv.g.js("() => window.__smpCar || null")
    return json.loads(s) if s else {}


def arms_ratio(drv, ms):
    """The share of the game's frames in `ms` in which this client put its own driver's body (the arms on the wheel, in
    first person) into the picture: SmpCarDebug's self.times (AvatarRenderer turn calls for the local player) over its
    car frames."""
    a = car_state(drv)
    drv.page.wait_for_timeout(ms)
    b = car_state(drv)
    frames = b["frames"] - a["frames"]
    return (b["self"]["times"] - a["self"]["times"]) / max(1, frames), frames, b["self"]


def level(drv, pitch=12):
    """Look ahead and a little down, over the wheel (the pictures; the measure doesn't depend on it)."""
    drv.g.js("(w) => { window.__smpCarAsk = w; }", f"pitch {pitch}")
    drv.page.wait_for_timeout(200)


def test_the_drivers_arms_are_drawn_in_first_person_on_every_path(race, driver, built):
    """Owner 12-24 (live): the driver's hands/arms on the wheel sometimes didn't draw in first person. Our client drives
    a time trial (real keys) and the share of frames that draw the driver's own arms is measured on every path: seated,
    driving at speed, after F5 round the views, holding an item, and in a new car after the lobby. Every one: every frame."""
    driver.close_any_screen()
    close_dialog(driver)
    bot_off(race, D)
    act(race, D, "trial", TRACK)
    driving_real(race, D)
    driver.grab()
    level(driver)
    driver.page.wait_for_timeout(2000)
    got = {}

    def measure(name, ms=2500):
        r, frames, me = arms_ratio(driver, ms)
        got[name] = (round(r, 3), frames, me.get("armsOnly"))
        shot(driver, f"arms-{name}")

    measure("seated")
    copy = run_of(race, D)["copy"]
    kp = KeyPursuit(race, D, driver.page, path(race, copy)["points"], v=22.0)
    end = time.time() + 6
    while time.time() < end:                                      # up to speed
        kp.step()
        time.sleep(0.05)
    for i in range(3):                                            # at speed, three windows
        a = car_state(driver)
        stop = time.time() + 2.0
        while time.time() < stop:
            kp.step()
            time.sleep(0.05)
        b = car_state(driver)
        got[f"speed{i}"] = (round((b["self"]["times"] - a["self"]["times"]) / max(1, b["frames"] - a["frames"]), 3),
                            b["frames"] - a["frames"], b["self"].get("armsOnly"), round(run_of(race, D)["speed"], 1))
        shot(driver, f"arms-speed{i}")
    kp.stop()
    for _ in range(3):                                            # F5 round all three views, back in first person
        driver.page.keyboard.press("F5")
        driver.page.wait_for_timeout(500)
    level(driver)
    measure("after-f5")
    driver.page.keyboard.press("5")                               # the race menu item in the hand (slot 5)
    driver.page.wait_for_timeout(300)
    measure("held-item")
    driver.page.keyboard.press("1")
    act(race, D, "lobby")
    driver.page.wait_for_timeout(1500)
    act(race, D, "trial", TRACK)
    driving_real(race, D)
    driver.grab()
    level(driver)
    driver.page.wait_for_timeout(2000)
    measure("re-entry")
    print("ARMS", got)
    act(race, D, "lobby")
    bad = {k: v for k, v in got.items() if v[0] < 0.95 or v[1] < 20}
    assert not bad, f"the driver's arms were not drawn in every first-person frame: {bad} (all: {got})"


# ------------------------------------------------------------------------------- owner 12-24: invisible on one's own screen
def my_id(drv):
    return car_state(drv)["me"]


def posed(drv):
    """The player models this client posed in the last frames: entity id → drawn as the arms alone."""
    return {int(k): v for k, v in car_state(drv)["self"]["posed"].items()}


def whole_in_front_view(drv, name, watcher=None):
    """F5 to the front view (the camera looks at the player): their own model must be posed WHOLE on their own screen
    (and on the watcher's), never as the driver's two first-person arms. Back to first person after."""
    me = my_id(drv)
    drv.key("F5")
    drv.page.wait_for_timeout(300)
    drv.key("F5")
    drv.page.wait_for_timeout(900)
    got = posed(drv)
    shot(drv, f"own-body-{name}-front")
    seen = posed(watcher) if watcher is not None else {}
    drv.key("F5")
    drv.page.wait_for_timeout(400)
    assert me in got, f"{name}: our own model wasn't drawn in the front view: {got}"
    assert got[me] is False, f"{name}: our own model was drawn as the arms alone (head, body, legs hidden): {got}"
    if watcher is not None:
        assert seen.get(me) is not True, f"{name}: the watcher drew us as arms alone: {seen}"
    return got


def test_the_own_body_is_whole_after_every_way_out_of_a_car(race, driver, rival, built):
    """Owner 12-24 (test plot screenshot): on their own screen a player was drawn as two floating arms, the rest
    hidden, while the other player saw them whole. The first-person "arms only" mark of a driver was only ever cleared
    while seated, so getting out (or the car going) left it on. Each way out of a car, then the front view: whole."""
    driver.close_any_screen()
    close_dialog(driver)
    bot_off(race, D)
    for way in ("lobby-removes-the-car", "shift-out"):
        act(race, D, "trial", TRACK)
        driving_real(race, D)
        driver.grab()
        driver.page.wait_for_timeout(1500)
        me = my_id(driver)
        got = posed(driver)
        assert got.get(me) is True, f"{way}: first person at the wheel shows the arms alone: {got}"
        shot(driver, f"own-body-{way}-seated")
        if way == "lobby-removes-the-car":
            act(race, D, "lobby")                                 # ejected and the car removed in one go (RaceGame.end)
        elif way == "shift-out":
            driver.sneak(True)                                    # a time trial lets the driver out at once
            driver.page.wait_for_timeout(600)
            driver.sneak(False)
        wait_for(lambda: not race.test("state", "race-game")["players"][D]["seated"], f"{way}: out of the car", 10)
        driver.page.wait_for_timeout(1200)
        whole_in_front_view(driver, way, rival)
    act(race, D, "lobby")


# ------------------------------------------------------------------- owner 12-24: the race menu item at the wheel
def test_the_race_menu_item_works_at_the_wheel(race, driver, built):
    """Owner 12-24 (live): right-clicking the race menu item (and the restart item) did nothing while seated: our client
    swallows every use click of whoever has the wheel. Items the server marks smppolish:wheel-use are used as a plain
    item use at the wheel. Seated in a time trial: the restart item restarts, the menu item opens the race menu."""
    driver.close_any_screen()
    close_dialog(driver)
    bot_off(race, D)
    act(race, D, "trial", TRACK)
    driving_real(race, D)
    driver.grab()
    level(driver)
    driver.page.wait_for_timeout(1000)
    driver.page.keyboard.press("4")                               # the restart item (slot 4)
    driver.page.wait_for_timeout(300)
    since = mark(race)
    driver.use()
    wait_for(lambda: events(race, since, "restart-item", D), "the restart item used at the wheel", 8)
    driver.page.keyboard.press("5")                               # the race menu item (slot 5)
    driver.page.wait_for_timeout(300)
    since, csince = mark(race), client_now(driver)
    driver.use()
    wait_for(lambda: events(race, since, "menu", D), "the race menu item used at the wheel", 8)
    scr = menu_shown(race, driver, since, csince, "lobby")
    shot(driver, "menu-item-at-the-wheel")
    assert run_of(race, D)["carId"] >= 0, "still in the car"
    close_dialog(driver)
    act(race, D, "lobby")


# ------------------------------------------------------------------------------------------------- the hotbar, every phase
# Owner 12-26: "can't use compass in racing while in car". No item here is a compass: the race menu is a clock (slot 5),
# the time trial's restart a second clock (slot 4). What is really held in each phase is read from the server.

MENU_KEY, RESTART_KEY = "5", "4"


def items(race, who):
    """{hotbar key: material} of everything the player holds, off hand and armour included (another slot: its number + 'x')."""
    return {(str(int(k) + 1) if int(k) < 9 else f"{k}x"): v["type"] for k, v in race.inv(who)["slots"].items()}


def menu_item_works(race, drv, phase):
    """The race menu item, right-clicked for real: the menu opens on the client, and closes again."""
    drv.grab()
    drv.page.keyboard.press(MENU_KEY)
    drv.page.wait_for_timeout(300)
    since, csince = mark(race), client_now(drv)
    drv.use()
    wait_for(lambda: events(race, since, "menu", drv.name), f"{phase}: the race menu item used", 8)
    menu_shown(race, drv, since, csince, "lobby")
    shot(drv, f"menu-item-{phase}")
    close_dialog(drv)
    wait_for(lambda: not menu_up(screen_now(drv)), f"{phase}: the menu closed ({screen_now(drv)})", 10)


def test_every_item_a_racer_holds_works_in_every_phase(race, driver, rival, built):
    wait_for(lambda: not [r for r in game(race)["races"] if r["track"] == TRACK and r["phase"] != "CLOSED"],
             "the last race on the track closed", 90)
    driver.close_any_screen()
    close_dialog(driver)
    bot_off(race, D)
    if run_of(race, D):
        act(race, D, "lobby")
    seen = {}

    def held(phase, want):
        seen[phase] = items(race, D)
        assert set(seen[phase]) == want, f"{phase}: {seen[phase]}"

    try:
        wait_for(lambda: not race.test("state", "race-game")["players"][D]["seated"], "on foot in the lobby")
        driver.page.wait_for_timeout(1000)
        held("lobby", {MENU_KEY})
        menu_item_works(race, driver, "lobby")

        for phase, track in (("trial", TRACK), ("proving", "proving")):   # at the wheel, the trial rolling
            act(race, D, "trial", track)
            driving_real(race, D)
            driver.grab()
            level(driver)
            held(phase, {MENU_KEY, RESTART_KEY} if phase == "trial" else set(items(race, D)))
            # (the drag strip is manual: there the item opens the menu only standing, rolling it is a shift down:
            # test_race_menu_rolling.py. Clicked at some moment after the gas went down, this test depended on the lights)
            if phase == "trial":
                driver.page.keyboard.down("w")
                driver.page.wait_for_timeout(1500)
            try:
                if RESTART_KEY in seen[phase]:
                    driver.page.keyboard.press(RESTART_KEY)
                    driver.page.wait_for_timeout(300)
                    since = mark(race)
                    driver.use()
                    wait_for(lambda: events(race, since, "restart-item", D), f"{phase}: the restart item used at the wheel", 8)
                menu_item_works(race, driver, phase)
            finally:
                driver.page.keyboard.up("w")
            assert run_of(race, D)["carId"] >= 0, "still in the car"
            act(race, D, "lobby")
            driver.page.wait_for_timeout(1500)

        since = mark(race)
        bot(race, R, "on")
        act(race, D, "open", TRACK, built["tracks"][TRACK]["oneMake"], 1)
        act(race, R, "open", TRACK)
        driving_real(race, D)
        seated(race, R)
        driver.grab()
        level(driver)
        held("forming", {MENU_KEY})
        menu_item_works(race, driver, "forming")
        for who in (D, R):
            act(race, who, "ready")
        wait_for(lambda: events(race, since, "grid"), "the grid", 40)
        driver.page.wait_for_timeout(500)
        held("grid", {MENU_KEY})
        menu_item_works(race, driver, "grid")
        wait_for(lambda: events(race, since, "go"), "lights out", 30)
        driver.grab()
        driver.page.keyboard.down("w")
        driver.page.wait_for_timeout(1500)
        held("racing", {MENU_KEY})
        menu_item_works(race, driver, "racing")
        driver.page.keyboard.up("w")
        assert run_of(race, D)["carId"] >= 0, "still in the race"
    finally:
        driver.page.keyboard.up("w")
        print("RACE ITEMS", seen)
        for who in (D, R):
            if run_of(race, who):
                act(race, who, "lobby")
        bot_off(race, R)


def test_a_driver_at_a_wall_reads_how_to_get_off_it(race, driver, trialist):
    """The gas held with the nose at a barrier: "hold S to back out", before the 3 s after which a stuck car is reset.
    Never at the drag strip's start, however long the gas is held."""
    said = lambda since: [m for m in race.logs("SMPMSG", since) if m["key"].startswith("hint-car-wall") and m["to"] == D]
    since = mark(race)
    bot(race, D, "drive", 0.6, 1.0, 0)                            # hard to one side, into the barrier
    wait_for(lambda: said(since), "the hint at the barrier", 25)
    shot(driver, "hint-wall-race")
    bot(race, D, "drive", 0, 0, 0)
    act(race, D, "lobby")
    wait_for(lambda: not run_of(race, D), "in the lobby", 20)
    since = mark(race)
    act(race, D, "trial", "proving")
    seated(race, D)
    bot(race, D, "drive", 1.0, 0, 0)
    time.sleep(5)
    assert not said(since), said(since)


def test_the_hotbar_items_name_the_button_this_player_has(race, driver, built):
    """Handed out before the device is known, so they are renamed when it is; at the wheel a phone and a controller only have the car menu."""
    def says(slot, text):
        race.run(f"data get entity {D} Inventory[{{Slot:{slot}b}}].components", expect=text)
    # in through the page, as players come: the gateway tells a server only about those who did (last here: it loads the game anew)
    driver.g.in_world = False
    driver.g.open("/race/")
    driver.g.wait_until(lambda: driver.g.in_world, "on the racing server through its page", 240000)
    wait_for(lambda: D in race.test("state", "race")["players"], "the racing server has them", 60)
    driver.page.wait_for_timeout(2500)
    bot_off(race, D)
    act(race, D, "lobby")
    try:
        for device, foot, wheel in (("touch", "use button", "car menu button"), ("pad", "· LT", "· X"), ("kbm", "right-click", "right-click")):
            driver.plays_with(device)
            time.sleep(0.3)
            says(4, foot)
            act(race, D, "trial", TRACK)
            driving_real(race, D)
            says(4, wheel)
            says(3, wheel)
            act(race, D, "lobby")
            time.sleep(0.5)
    finally:
        driver.plays_with("kbm")
        act(race, D, "lobby")
