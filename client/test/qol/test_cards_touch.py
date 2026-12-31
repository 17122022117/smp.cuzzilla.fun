"""The picture-card menus on a phone (client overlay SmpCards): the page's own touch buttons (back, keyboard, "move stacks") never lie
over something of the menu that can be pressed, on small and large phones, lying and standing. (The keyboard lay on "Close" and the arrow
on "Join": the race menu's own test only tapped the middle of "Join".)

    SMP_STACK=stack-links SMP_GPU=1 SMP_SITE=<site> RACE_SHOTS=<folder> .venv/bin/python -m pytest -q -s qol/test_cards_touch.py
"""
import pytest

from fingers import Finger, between_two_frames
from qol_fixtures import RACE_PLAYERS

from .test_drift import R, join
from .test_race import act, shot, wait_for
from .test_race_cards import cards, opened, race                                                             # noqa: F401 (fixture)

LYING = [(844, 390), (932, 430), (740, 360), (667, 375), (568, 320)]
STANDING = [(390, 844), (360, 640), (768, 1024)]

BUTTONS = """() => [...document.querySelectorAll('#smp-touch.st-on .st-b')].map(b => { const r = b.getBoundingClientRect(), s = getComputedStyle(b);
    return [b.className, r.left, r.top, r.right, r.bottom, s.display !== 'none' && s.visibility !== 'hidden' && r.width > 0]; })
    .filter(b => b[5]).map(b => b.slice(0, 5))"""


def pressable(c):
    """Everything on the menu a finger presses, GUI px (x0, y0, x1, y1): SmpCards' own geometry around the middles it reports."""
    w, h = c["size"]
    out = {"close": box(c["close"], 80, 26), "go": box(c["go"], min(200, w // 2 - 12), 26)}
    out |= {f"tab {k}": box(v, 48, 24) for k, v in c["tabs"].items()}
    half = c["cardW"] * 360 / 640 / 2
    out |= {f"card {k}": (v[0] - c["cardW"] / 2, v[1] - half, v[0] + c["cardW"] / 2, v[1] + half + 36) for k, v in c["cards"].items()}
    out |= {k: box(v, 112, 34) for k, v in c["items"].items()}
    return {k: (max(0, r[0]), r[1], min(w, r[2]), r[3]) for k, r in out.items() if r[2] > 0 and r[0] < w}


def box(at, w, h):
    return at[0] - w / 2, at[1] - h / 2, at[0] + w / 2, at[1] + h / 2


def covered(d):
    """[(touch button, what of the menu it lies on)] right now."""
    bad = []
    for name, *b in d.g.js(BUTTONS):
        for what, r in pressable(cards(d)).items():
            (x0, y0), (x1, y1) = d.gui_xy(r[0], r[1]), d.gui_xy(r[2], r[3])
            if min(x1, b[2]) - max(x0, b[0]) > 1 and min(y1, b[3]) - max(y0, b[1]) > 1:
                bad.append((name, what))
    return bad


@pytest.fixture(scope="module")
def phone(qol, race):                                                                                       # noqa: F811
    qol.park_all()
    ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, device_scale_factor=2, is_mobile=True, has_touch=True)
    d = join(qol, race, ctx, R, RACE_PLAYERS[1][0])
    if d.g.js("() => !!document.getElementById('smp-voice-choice')"):
        x, y = d.g.js("() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();"
                      " return [b.left + b.width / 2, b.top + b.height / 2]; }")
        d.page.touchscreen.tap(x, y)
    yield d
    ctx.close()


def test_no_touch_button_lies_on_the_race_menu(race, phone):                                                 # noqa: F811
    d, bad = phone, {}
    opened(race, d, R)
    for size in LYING + STANDING:
        d.page.set_viewport_size({"width": size[0], "height": size[1]})
        d.page.wait_for_timeout(1500)                              # (the game lays itself out again)
        assert any("st-back" in b[0] for b in d.g.js(BUTTONS)), "the touch buttons are there at all"
        for tab in cards(d)["tabs"]:
            d.page.touchscreen.tap(*d.gui_xy(*cards(d)["tabs"][tab]))
            d.page.wait_for_timeout(500)
            c = cards(d)
            if c["tab"] != tab:
                bad.setdefault(size, []).append(("a tap never reached", f"tab {tab}"))
            bad.setdefault(size, []).extend(covered(d))
        shot(d, f"cards-touch-{size[0]}x{size[1]}")
    bad = {k: sorted(set(v)) for k, v in bad.items() if v}
    assert not bad, bad


def test_close_can_be_tapped_on_its_edge(race, phone):                                                       # noqa: F811
    """What a thumb does: "Close" at its outer end, where the keyboard button lay."""
    d = phone
    d.page.set_viewport_size({"width": 844, "height": 390})
    d.page.wait_for_timeout(1500)
    _, c = opened(race, d, R)
    x, y = c["close"]
    d.page.touchscreen.tap(*d.gui_xy(x - 32, y))
    wait_for(lambda: d.page.wait_for_timeout(100) or cards(d) is None, "the menu is gone", 5)
    act(race, R, "lobby")


def test_a_flick_between_two_frames_picks_no_card(race, phone):                                              # noqa: F811
    """The game hands on a finger's way once a frame, but its lifting at once: on a slow phone a fast flick picked the card it ended on."""
    d, f = phone, Finger(phone.page)
    d.page.set_viewport_size({"width": 844, "height": 390})
    d.page.wait_for_timeout(1500)
    _, c = opened(race, d, R)
    d.page.wait_for_timeout(1000)
    c = cards(d)
    wide = c["size"][0]
    other = next((k, v) for k, v in c["cards"].items() if k != c["card"] and 0 < v[0] < wide)              # one beside the chosen one, in sight
    x, y = d.gui_xy(*other[1][:2])
    x = min(max(x, 40), 804)
    back = -1 if x > 422 else 1                                    # the finger ends on it, coming from the middle
    with between_two_frames(d.page):
        f.start(0, x + back * 120, y)
        f.move(0, x, y, steps=6, ms=90)
        f.end(0)
    d.page.wait_for_timeout(1200)
    after = cards(d)
    assert after["card"] == c["card"], f"a flick that ends on {other[0]} picks nothing"
    way, went = abs(d.gui_xy(120, 0)[0] - d.gui_xy(0, 0)[0]), abs(after["cards"][c["card"]][0] - c["cards"][c["card"]][0])
    way = 120 * 120 / way                                          # the finger's 120 px in the menu's own
    print("FLICK", {"finger": round(way, 1), "list": round(went, 1), "wide": wide})
    assert way / 2 < went <= way + wide / 2, f"the list goes with the finger and glides on a little: {went:.0f}, finger {way:.0f}, screen {wide}"      # (518 with the whole way in 4 ms)
    half = after["cardW"] / 2
    to = next(k for k, v in after["cards"].items() if k != after["card"] and half + 16 < v[0] < wide - half - 16)      # whole, beside the arrows at the edges
    f.tap(*d.gui_xy(*after["cards"][to][:2]))                      # and a tap is still a tap
    wait_for(lambda: d.page.wait_for_timeout(100) or cards(d)["card"] == to, f"{to} is chosen", 5)
    act(race, R, "lobby")
