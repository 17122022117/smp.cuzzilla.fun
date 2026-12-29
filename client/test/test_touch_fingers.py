"""Several fingers on the touch controls (client/smp-touch.js), on a bare page: no game, no server, a few seconds.

Owner (iPhone): "only one touch at a time: you can't move with the stick and look at the same time". The Chromium tests
use real touch events (DevTools). iPhones run WebKit, whose touch input can't be driven from here, so the same page also
is driven by hand-made events in the shapes WebKit's source allows: that proves our logic, not Safari's own gestures (only
a real iPhone can). In Playwright's WebKit: SMP_BROWSER=webkit ... -m pytest test_touch_fingers.py -k hand_made
"""
import itertools
from pathlib import Path

import pytest

from fingers import Finger

CLIENT = Path(__file__).resolve().parents[1]
W, H = 844, 390                                            # a phone held sideways
STICK, LOOK = (150, 260), (500, 180)
MX, MY, LDX, LDY, JUMP, SNEAK, USE, ATTACK, SPRINT, LIST, GAS, BRAKE, STEER, HB, HORN = range(15)

HTML = """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<style>html,body{margin:0;height:100%%}canvas{position:fixed;inset:0;width:100%%;height:100%%}</style><style>%s</style></head>
<body><canvas id="game_frame"></canvas></body></html>"""


class Hands:
    """The page as the game sees it: read() is what SmpTouch.java polls each frame."""

    def __init__(self, page):
        self.page = page
        self.errors = []
        page.on("pageerror", lambda e: self.errors.append(str(e)))
        page.route("http://touch.test/", lambda r: r.fulfill(content_type="text/html", body=HTML % (CLIENT / "smp-brand.css").read_text()))
        page.goto("http://touch.test/")                      # (an address, so the settings have a localStorage)
        page.evaluate("() => { window.__ends = new Set(); for (const t of ['pointerup', 'pointercancel', 'lostpointercapture', 'touchend', 'touchcancel'])"
                      " { window.addEventListener(t, e => { if (window.__ends.has(t)) { e.stopImmediatePropagation(); } }, true); } }")
        page.add_script_tag(content=(CLIENT / "smp-touch.js").read_text())
        self.mode(True)

    def mode(self, playing, flags="", container=False):
        self.page.evaluate("([p, c, f]) => window.__smpTouch.mode(p, c, 2, f)", [playing, container, flags])

    def read(self):
        """(two frames first: Chromium hands out moves once per frame)"""
        self.page.evaluate("() => new Promise(ok => requestAnimationFrame(() => requestAnimationFrame(ok)))")
        return self.page.evaluate("() => Array.from(window.__smpTouch.state())")

    def events(self):
        self.page.evaluate("() => new Promise(ok => requestAnimationFrame(() => requestAnimationFrame(ok)))")
        return [e for e in self.page.evaluate("() => window.__smpTouch.events()").split("\n") if e]

    def lose(self, *kinds):
        """From now on the page never hears about these."""
        self.page.evaluate("(k) => { window.__ends = new Set(k); }", list(kinds))

    def at(self, sel):
        return tuple(self.page.evaluate("(s) => { const r = document.querySelector(s).getBoundingClientRect();"
                                        " return [r.left + r.width / 2, r.top + r.height / 2]; }", sel))


@pytest.fixture
def h(browser):
    ctx = browser.new_context(viewport={"width": W, "height": H}, is_mobile=True, has_touch=True)
    hands = Hands(ctx.new_page())
    hands.f = Finger(hands.page)
    yield hands
    ctx.close()
    assert hands.errors == []


def still(s):
    return all(s[i] == 0 for i in range(15))


def push(h, i=1, at=STICK):
    h.f.start(i, *at)
    h.f.move(i, at[0], at[1] - 40, steps=2, ms=0)


# ---- together -----------------------------------------------------------------------------------------------------------
@pytest.mark.parametrize("first", ["stick", "look"])
def test_moving_and_looking_at_the_same_time(h, first):
    order = [(1, STICK), (2, LOOK)] if first == "stick" else [(2, LOOK), (1, STICK)]
    for i, at in order:
        h.f.start(i, *at)
    h.f.move_all({1: (150, 220), 2: (600, 200)}, steps=5, ms=0)
    s = h.read()
    assert s[MY] < -0.6 and s[LDX] == pytest.approx(100, abs=1) and s[LDY] == pytest.approx(20, abs=1), s
    h.f.move(2, 560, 200, steps=3, ms=0)                     # only the camera moves on: the stick holds
    s = h.read()
    assert s[MY] < -0.6 and s[LDX] == pytest.approx(-40, abs=1), s


CONTROLS = {1: "stick", 2: "look", 3: ".st-jump", 4: ".st-attack"}


def works(h, down):
    """Each finger's control does its thing exactly while that finger is down."""
    h.read()
    if 2 in down:
        x, y = h.f.down[2]
        h.f.move(2, x + (30 if x < 600 else -30), y, steps=1, ms=0)
    s = h.read()
    got = {i for i, on in ((1, s[MY] < -0.5), (2, abs(s[LDX]) > 20), (3, s[JUMP] == 1), (4, s[ATTACK] == 1)) if on}
    assert got == set(down), f"down {sorted(down)}, working {sorted(got)}: {s}"


@pytest.mark.parametrize("order", list(itertools.permutations(CONTROLS)), ids=lambda o: "".join(map(str, o)))
def test_four_fingers_lifted_in_every_order(h, order):
    push(h)
    h.f.start(2, *LOOK)
    h.f.start(3, *h.at(".st-jump"))
    h.f.start(4, *h.at(".st-attack"))
    down = set(CONTROLS)
    works(h, down)
    for i in order:
        h.f.end(i)
        down.discard(i)
        works(h, down) if down else None
    h.read()
    assert still(h.read())


def test_steering_throttle_and_looking_in_a_car(h):
    h.mode(True, "car")
    h.f.start(1, *STICK)
    h.f.start(3, *h.at(".st-gas"))
    h.f.start(2, 420, 120)
    h.f.move_all({1: (190, 260), 2: (470, 120)}, steps=4, ms=0)
    s = h.read()
    assert s[STEER] > 0.6 and s[GAS] == 1 and s[LDX] == pytest.approx(50, abs=1), s
    h.f.end(2)
    s = h.read()
    assert s[STEER] > 0.6 and s[GAS] == 1, s
    h.f.end(1)
    s = h.read()
    assert s[STEER] == 0 and s[GAS] == 1, s
    h.f.end(3)
    assert still(h.read())


def seen(h, sel):
    """Its box when it is on screen and the topmost thing at its middle (a finger there reaches it), else None."""
    return h.page.evaluate("""(s) => { const e = document.querySelector(s), r = e.getBoundingClientRect();
        return r.width > 0 && document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2)?.closest(s) === e
            ? [r.left, r.top, r.right, r.bottom] : null; }""", sel)


UP, DOWN = 15, 16


def test_changing_gear_by_hand_with_the_throttle_held(h):
    h.mode(True, "car")
    assert seen(h, ".st-shiftup") is None and seen(h, ".st-shiftdown") is None, "an automatic has no shift buttons"
    h.mode(True, "car man")
    gas = seen(h, ".st-gas")
    boxes = [seen(h, ".st-shiftup"), seen(h, ".st-shiftdown"), gas, seen(h, ".st-brake")]
    assert None not in boxes, boxes
    for a, b in itertools.combinations(boxes, 2):
        assert a[2] <= b[0] or b[2] <= a[0] or a[3] <= b[1] or b[3] <= a[1], ("two controls overlap", a, b)
    h.f.start(1, *h.at(".st-gas"))
    for sel, k in ((".st-shiftup", UP), (".st-shiftdown", DOWN)):
        h.f.start(2, *h.at(sel))
        s = h.read()
        assert s[k] == 1 and s[GAS] == 1, s
        h.f.end(2)
        h.read()
        s = h.read()
        assert s[k] == 0 and s[GAS] == 1, s
    h.f.end(1)
    h.mode(False, "", container=True)
    assert seen(h, ".st-shiftup") is None and seen(h, ".st-shiftdown") is None, "none in a chest"


def test_the_drag_strip_has_one_big_shift_button(h):
    h.mode(True, "car man strip")
    up, gas = seen(h, ".st-shiftup"), seen(h, ".st-gas")
    assert up and gas and seen(h, ".st-shiftdown") is None
    assert up[2] - up[0] >= 150 and up[3] - up[1] >= 80 and up[2] < W / 2 < gas[0], (up, gas)
    h.f.start(1, *h.at(".st-gas"))
    h.f.tap(*h.at(".st-shiftup"), ms=10)                      # a tap shorter than a frame still counts
    assert h.read()[UP] == 1
    assert h.read()[UP] == 0
    h.f.end(1)


# ---- fingers the browser loses -------------------------------------------------------------------------------------------
HELD = {"stick": (STICK, MY), "look": (LOOK, None), "attack": (".st-attack", ATTACK), "jump": (".st-jump", JUMP)}


def spot(h, what):
    at = HELD[what][0]
    return h.at(at) if isinstance(at, str) else at


@pytest.mark.parametrize("what", ["stick", "look", "attack", "jump"])
def test_a_lost_pointerup_leaves_nothing_held(h, what):
    x, y = spot(h, what)
    h.f.start(1, x, y)
    h.f.move(1, x, y - 8, steps=1, ms=0)
    h.lose("pointerup", "pointercancel", "lostpointercapture")     # iOS 27 reportedly ends some touches without one
    h.f.end(1)
    h.lose()
    h.read()
    assert still(h.read())
    h.f.start(2, x, y)                                       # and the control isn't dead
    h.f.move(2, x, y - 40, steps=2, ms=0)
    s = h.read()
    assert (s[LDY] < -30) if what == "look" else s[HELD[what][1]] != 0, s
    h.f.end(2)
    h.read()
    assert still(h.read())


@pytest.mark.parametrize("what", ["stick", "look", "attack", "jump"])
def test_a_finger_that_vanished_completely_is_replaced_by_the_next_touch(h, what):
    x, y = spot(h, what)
    h.f.start(1, x, y)
    h.f.move(1, x, y - 30, steps=1, ms=0)
    h.lose("pointerup", "pointercancel", "lostpointercapture", "touchend", "touchcancel")
    h.f.end(1)
    h.lose()
    h.read()
    h.f.start(2, x, y)
    h.f.move(2, x, y - 20, steps=2, ms=0)
    s = h.read()
    assert (s[LDY] == pytest.approx(-20, abs=1)) if what == "look" else s[HELD[what][1]] != 0, s
    if what == "stick":
        assert s[MY] == pytest.approx(-20 / 56, abs=0.03), "measured from the new finger, not the lost one"
    h.f.end(2)
    h.read()
    assert still(h.read())


def test_a_vanished_finger_lets_go_at_the_next_touch_anywhere(h):
    push(h)
    h.f.start(3, *h.at(".st-attack"))
    h.lose("pointerup", "pointercancel", "lostpointercapture", "touchend", "touchcancel")
    h.f.end(3)
    h.f.end(1)
    h.lose()
    h.f.start(2, *LOOK)
    h.read()                                                 # (the press itself still counts once: a tap is a click)
    s = h.read()
    assert s[MY] == 0 and s[ATTACK] == 0, s


CANCEL = """() => { for (const [id, el] of window.__down) { el.dispatchEvent(new PointerEvent('pointercancel',
    { pointerId: id, pointerType: 'touch', bubbles: true })); } }"""


def test_the_browser_cancelling_the_pointers_does_not_stop_fingers_that_are_still_down(h):
    """WebKit cancels the pointers of EVERY finger once it takes two of them for a pinch (cancelPointersForGestureRecognizer):
    both controls died with the fingers still on the glass. The touch events go on, and so do the controls."""
    h.page.evaluate("() => { window.__down = []; window.addEventListener('pointerdown', e => window.__down.push([e.pointerId, e.target]), true); }")
    push(h)
    h.f.start(2, *LOOK)
    h.f.start(3, *h.at(".st-attack"))
    h.read()
    h.page.evaluate(CANCEL)
    h.f.move_all({1: (180, 260), 2: (560, 180)}, steps=4, ms=0)
    s = h.read()
    assert s[MX] > 0.4 and s[LDX] == pytest.approx(60, abs=1) and s[ATTACK] == 1, s
    for i in (3, 2, 1):
        h.f.end(i)
    assert still(h.read())


def test_a_cancelled_pointer_without_any_more_touch_events_lets_go_by_itself(h):
    h.page.evaluate("() => { window.__down = []; window.addEventListener('pointerdown', e => window.__down.push([e.pointerId, e.target]), true); }")
    push(h)
    h.f.start(3, *h.at(".st-attack"))
    h.read()
    h.page.evaluate(CANCEL)
    h.page.wait_for_timeout(1000)
    assert still(h.read())


# ---- a second finger in the same place --------------------------------------------------------------------------------------
def test_a_second_finger_on_the_look_side_does_not_steal_and_takes_over_without_a_jump(h):
    h.f.start(1, 500, 200)
    h.f.start(2, 620, 120)
    h.f.move(2, 660, 120, steps=2, ms=0)
    assert h.read()[LDX] == 0, "the second finger turned the camera while the first one had it"
    h.f.move(1, 530, 200, steps=2, ms=0)
    assert h.read()[LDX] == pytest.approx(30, abs=1)
    h.f.end(1)
    assert h.read()[LDX] == 0
    h.f.move(2, 680, 120, steps=2, ms=0)
    assert h.read()[LDX] == pytest.approx(20, abs=1)


def test_a_second_finger_in_the_stick_zone_looks_and_leaves_the_stick_alone(h):
    push(h)
    h.f.start(2, 370, 200)                                   # still inside the stick zone: the other thumb, near the middle
    h.f.move(2, 420, 200, steps=2, ms=0)
    s = h.read()
    assert s[MX] == 0 and s[MY] < -0.6 and s[LDX] == pytest.approx(50, abs=1), s
    h.f.end(1)
    s = h.read()
    assert s[MY] == 0, "the stick let go with its own finger"


def test_a_thumb_above_the_stick_zone_still_moves_while_the_other_one_looks(h):
    h.f.start(2, *LOOK)
    push(h, 1, (120, 80))
    h.f.move(2, 540, 180, steps=2, ms=0)
    s = h.read()
    assert s[MY] < -0.6 and s[LDX] == pytest.approx(40, abs=1), s


def test_two_fingers_on_one_button_press_it_once_and_the_last_one_lets_go(h):
    x, y = h.at(".st-attack")
    h.f.start(1, x - 8, y)
    h.f.start(2, x + 8, y)
    h.f.end(1)
    assert h.read()[ATTACK] == 1
    h.f.end(2)
    h.read()
    assert h.read()[ATTACK] == 0
    x, y = h.at(".st-sneak")
    h.f.start(1, x - 8, y)
    h.f.start(2, x + 8, y)
    assert h.read()[SNEAK] == 1, "the second finger toggled sneak back off"


@pytest.mark.parametrize("left_handed", [False, True])
def test_the_stick_works_beside_the_notch(h, left_handed):
    """An iPhone held sideways has 59 px of safe area on each side. The stick zone started 16 px after it: a thumb near
    the edge turned the camera instead, and the finger that should look was then ignored."""
    h.f.cdp.send("Emulation.setSafeAreaInsetsOverride", {"insets": {"left": 59, "right": 59, "bottom": 21}})
    if left_handed:
        h.page.evaluate("() => document.getElementById('smp-touch').classList.add('st-left')")
    x = W - 45 if left_handed else 45
    push(h, 1, (x, 240))
    s = h.read()
    assert s[MY] < -0.6 and s[LDY] == 0, s
    zone = h.page.evaluate("() => { const r = document.querySelector('.st-joyzone').getBoundingClientRect(); return [r.left, r.right]; }")
    assert (zone[0] >= W / 2) if left_handed else (zone[1] <= W / 2), f"the stick zone reaches into the look half: {zone}"


# ---- interrupted -------------------------------------------------------------------------------------------------------------
INTERRUPT = {
    "menu": lambda h: h.mode(False),
    "blur": lambda h: h.page.evaluate("() => window.dispatchEvent(new Event('blur'))"),
    "hidden": lambda h: h.page.evaluate("() => { Object.defineProperty(document, 'hidden', { get: () => true, configurable: true });"
                                        " document.dispatchEvent(new Event('visibilitychange')); delete document.hidden; }"),
    "rotation": lambda h: h.page.set_viewport_size({"width": H, "height": W}),
}


@pytest.mark.parametrize("why", list(INTERRUPT))
def test_nothing_stays_held_when_play_is_interrupted(h, why):
    h.mode(True, "fly")
    push(h)
    h.f.start(2, *LOOK)
    h.f.start(3, *h.at(".st-attack"))
    h.f.start(4, *h.at(".st-sneak"))
    assert h.read()[SNEAK] == 1
    INTERRUPT[why](h)
    h.page.wait_for_timeout(100)
    h.read()
    assert still(h.read())
    if why == "menu":
        h.mode(True, "fly")
    h.f.move_all({1: (150, 180), 2: (560, 180)}, steps=2, ms=0)     # the old fingers, still on the glass
    assert still(h.read()), "a finger from before came back to life"
    for i in (4, 3, 2, 1):
        h.f.end(i)
    assert still(h.read())
    if why == "rotation":
        h.page.set_viewport_size({"width": W, "height": H})
        h.page.wait_for_timeout(100)
    push(h)
    h.f.start(2, *LOOK)
    h.f.move(2, 560, 180, steps=2, ms=0)
    s = h.read()
    assert s[MY] < -0.6 and s[LDX] == pytest.approx(60, abs=1), s


def test_a_lost_finger_on_the_hotbar_does_not_drop_the_item(h):
    x, y = h.at(".st-hotbar")
    h.f.start(1, x, y)
    h.lose("pointerup", "pointercancel", "lostpointercapture")
    h.f.end(1)
    h.lose()
    h.page.wait_for_timeout(700)
    assert h.events() == ["slot:4"]
    h.f.hold(x, y, 600)                                      # the real long-press still drops
    assert h.events() == ["slot:4", "drop"]


# ---- the browser's own gestures -----------------------------------------------------------------------------------------------
def test_the_page_keeps_the_browsers_gestures_off_the_world_controls_only(h):
    """A prevented touchstart / touchmove is what stops Safari from starting a pinch or a swipe with these fingers. Menus
    and panels keep theirs (scrolling, the keyboard's focus in the tap)."""
    prevented = h.page.evaluate("""() => { const out = {};
        for (const s of ['.st-look', '.st-joyzone', '.st-jump', '.st-attack', '.st-use', '.st-sneak', '.st-hotbar', '.st-talk',
                         '.st-aim', '.st-gas', '.st-brake', '.st-screen', '.st-kb', '.tc-t', '.st-menu .st-item']) {
            const go = (t) => { const e = new Event(t, { bubbles: true, cancelable: true });
                e.touches = e.changedTouches = []; document.querySelector(s).dispatchEvent(e); return e.defaultPrevented; };
            out[s] = go('touchstart') && go('touchmove'); }
        return out; }""")
    free = {k for k, v in prevented.items() if not v}
    assert free == {".st-screen", ".st-kb", ".tc-t", ".st-menu .st-item"}, prevented


def test_two_fingers_still_scroll_a_menu(h):
    h.mode(False, container=True)
    h.events()
    h.f.start(1, 300, 200)
    h.f.start(2, 400, 200)
    h.f.move(2, 400, 100, steps=5, ms=0)
    ev = h.events()
    assert len(ev) >= 3 and len(set(ev)) == 1 and ev[0].startswith("scroll:"), ev
    h.f.end(2)
    h.f.end(1)
    h.f.tap(300, 200)
    assert h.events() == ["click:300:200"]


def test_a_lost_finger_in_a_menu_does_not_turn_the_next_tap_into_a_scroll(h):
    h.mode(False)
    h.f.start(1, 300, 200)
    h.lose("pointerup", "pointercancel", "lostpointercapture")
    h.f.end(1)
    h.lose()
    h.events()
    h.f.tap(420, 220)
    assert h.events() == ["click:420:220"]


# ---- the shapes WebKit may send -------------------------------------------------------------------------------------------------
HAND = """() => { const down = new Map(); let order = 'pointer-first';
    const fire = (el, type, props) => { const C = type.startsWith('pointer') ? PointerEvent : Event;
        const e = new C(type, { bubbles: true, cancelable: true, pointerId: props.id, pointerType: 'touch', clientX: props.x, clientY: props.y });
        if (!type.startsWith('pointer')) { const T = (p) => ({ identifier: p.id, target: p.el, clientX: p.x, clientY: p.y });
            Object.defineProperty(e, 'touches', { value: [...down.values()].map(T) });
            Object.defineProperty(e, 'changedTouches', { value: [T(props)] }); }
        el.dispatchEvent(e); };
    const both = (p, a, b) => (order === 'pointer-first' ? [a, b] : [b, a]).forEach(t => t && fire(p.el, t, p));
    window.hand = { order: (o) => { order = o; },
        start: (id, x, y) => { const p = { id, x, y, el: document.elementFromPoint(x, y) }; down.set(id, p); both(p, 'pointerdown', 'touchstart'); },
        move: (id, x, y, silent) => { const p = down.get(id); p.x = x; p.y = y; both(p, silent ? null : 'pointermove', 'touchmove'); },
        cancel: (id) => fire(down.get(id).el, 'pointercancel', down.get(id)),
        end: (id, silent) => { const p = down.get(id); down.delete(id); both(p, silent ? null : 'pointerup', 'touchend'); } }; }"""


@pytest.fixture
def made(browser):
    """The page driven by hand-made events (same ids for pointer and touch, as in WebKit's PointerEventIOS.cpp)."""
    ctx = browser.new_context(viewport={"width": W, "height": H}, has_touch=True)
    ctx.add_init_script("Object.defineProperty(Navigator.prototype, 'maxTouchPoints', { get: () => 5 });"
                        "{ const mm = window.matchMedia.bind(window);"
                        " window.matchMedia = (q) => /pointer/.test(q) ? { matches: q === '(pointer: coarse)' } : mm(q); }")
    page = ctx.new_page()
    hands = Hands(page)
    page.evaluate(HAND)
    yield hands
    ctx.close()
    assert hands.errors == []


@pytest.mark.parametrize("order", ["pointer-first", "touch-first"])
def test_hand_made_webkit_shapes(made, order):
    js = made.page.evaluate
    js("(o) => hand.order(o)", order)
    jx, jy = made.at(".st-attack")
    js("([x, y]) => { hand.start(11, 150, 260); hand.start(12, 500, 180); hand.start(13, x, y); hand.move(11, 150, 220); hand.move(12, 540, 180); }", [jx, jy])
    s = made.read()
    assert s[MY] < -0.6 and s[LDX] == 40 and s[ATTACK] == 1, s
    js("() => { hand.cancel(11); hand.cancel(12); hand.cancel(13); hand.move(11, 190, 260, true); hand.move(12, 520, 180, true); }")
    s = made.read()
    assert s[MX] > 0.6 and s[LDX] == -20 and s[ATTACK] == 1, s        # a pinch cancelled the pointers; the fingers are still there
    js("() => { hand.end(12, true); hand.end(13, true); }")
    s = made.read()
    assert s[MX] > 0.6 and s[ATTACK] == 0, s
    js("() => hand.end(11, true)")
    assert still(made.read())
    js("() => { hand.start(14, 150, 260); hand.move(14, 150, 220); }")
    assert made.read()[MY] < -0.6
    js("() => hand.end(14)")
    assert still(made.read())


# ---- the touch test panel ----------------------------------------------------------------------------------------------------------
def test_the_touch_test_is_off_until_asked_for_and_sends_nothing(h):
    h.mode(True)
    assert h.page.evaluate("() => !document.querySelector('.st-test')"), "it shows without being asked for"
    # the buttons' names show themselves once and remember it, a second after the world is there: not the panel's doing
    h.page.wait_for_function("() => localStorage.getItem('smp.touch.names.world') === '1'")
    asked = []
    h.page.on("request", lambda r: asked.append(r.url))
    before = h.page.evaluate("() => JSON.stringify(localStorage)")
    h.page.evaluate("() => document.querySelector('.st-settings').classList.add('open')")
    h.page.evaluate("() => document.querySelector('.st-testrow').scrollIntoView()")
    h.f.tap(*h.at(".st-testrow"))
    h.page.evaluate("() => document.querySelector('.st-settings').classList.remove('open')")
    h.f.start(1, *STICK)
    h.f.start(2, *LOOK)
    for k in range(4):
        h.f.move_all({1: (150, 215 + k), 2: (520 + 40 * k, 180)}, steps=4, ms=400)
    text = h.page.evaluate("() => document.querySelector('.st-test').textContent")
    assert "together: YES" in text and "> stick" in text and "> look" in text and "fingers now 2" in text, text
    for i in (1, 2):
        h.f.end(i)
    assert h.page.evaluate("() => getComputedStyle(document.querySelector('.st-test')).pointerEvents") == "none"
    h.page.evaluate("() => document.querySelector('.st-settings').classList.add('open')")
    h.f.tap(*h.at(".st-testrow"))
    assert h.page.evaluate("() => !document.querySelector('.st-test')")
    assert asked == [] and h.page.evaluate("() => JSON.stringify(localStorage)") == before


def test_a_changed_setting_says_so_and_is_remembered(h):
    h.page.evaluate("() => document.querySelector('.st-settings').classList.add('open')")
    row = "() => { const e = [...document.querySelectorAll('.st-settings .st-item')].find(e => e.textContent.startsWith('Screen taps'))," \
          " r = e.getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2, e.textContent]; }"
    x, y, was = h.page.evaluate(row)
    h.f.tap(x, y)
    assert was.endswith("look only") and h.page.evaluate(row)[2].endswith("tap use, hold break")
    assert h.page.evaluate("() => localStorage.getItem('smp.touch.taps')") == "1"
