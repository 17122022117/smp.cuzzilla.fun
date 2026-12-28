"""Server dialogs (shops, bases, races, letters, cards) and the Server Links page: vanilla's "this is a custom screen"
button beside the title is gone (owner 2026-12-27), and every way out works without it, also when the answer to a click
never comes. And their text can be read: a dark ground lies over the world and the chat."""
import io

import pytest
from PIL import Image, ImageStat

from qol_fixtures import GROUND

from .test_gamepad import B as PAD_B, STUB, Pad
from .test_shops import find, wait, widgets
from .test_shops_inputs import phone, widget_xy
from .test_touch_controls import center

A, B = "smptester", "smpalt"
X, Z = 5200, 900


@pytest.fixture
def desk(qol):
    p = qol.player(A)
    p.close_any_screen()
    qol.con.run(f"gamemode survival {A}")
    qol.scene.tp(A, X + 0.5, GROUND, Z + 0.5)
    p.page.wait_for_timeout(800)
    yield p
    for _ in range(3):
        if top(p) == "-":
            break
        p.close_screen()


def top(p):
    return p.g.screens[-1] if p.g.screens else "-"


def wait_screen(p, part, n):
    """(Waits in the page, which reports its screens.)"""
    wait(lambda: p.page.wait_for_timeout(100) or any(part in s for s in p.g.screens[n:]), f"a {part} screen, not {p.g.screens[n:]}", 20)


def dialog(qol, p, *how):
    n = len(p.g.screens)
    assert qol.con.test("state", "car-dialog", p.name, *how).get("shown")
    wait_screen(p, "Dialog", n)
    find(p, lambda s: s == "one")
    p.page.wait_for_timeout(500)


def closed(p, what, timeout=5):
    wait(lambda: p.page.wait_for_timeout(100) or top(p) == "-", f"{what}: back in the world, not {p.g.screens[-3:]}", timeout)


def only_the_title(p, title):
    """Nothing but the title in the title row, and that in the middle."""
    ws = widgets(p)
    t = next(w for w in ws if w["label"] == title)
    row = [w["label"] for w in ws if w is not t and w["y"] < t["y"] + t["h"] and w["y"] + w["h"] > t["y"]]
    assert row == [], f"beside the title: {row}"
    assert not [w["label"] for w in ws if "custom screen" in w["label"].lower()], ws
    _, _, gw, _ = p.gui()
    assert abs(t["x"] + t["w"] / 2 - gw / 2) <= 1, f"the title in the middle of {gw}: {t}"


def links_page(p):
    p.page.keyboard.press("Escape")
    wait(lambda: p.page.wait_for_timeout(100) or top(p) == "PauseScreen", "the pause menu")
    n = len(p.g.screens)
    w = find(p, lambda s: s.startswith("server links"))
    p.click(p.gui_xy(w["x"] + w["w"] / 2, w["y"] + w["h"] / 2))
    wait_screen(p, "Dialog", n)
    p.page.wait_for_timeout(500)


def test_the_title_row_has_only_the_title(qol, desk):
    p = desk
    dialog(qol, p)
    p.screenshot("dialog-desk")
    only_the_title(p, "a test dialog")
    p.close_screen()
    closed(p, "Esc")
    links_page(p)
    p.screenshot("dialog-links-desk")
    only_the_title(p, next(w["label"] for w in widgets(p) if w["label"].lower().startswith("server links")))


def light(p):
    """How bright the picture's left and right edges are (0-255): no dialog writes there."""
    im = Image.open(io.BytesIO(p.page.screenshot())).convert("L")
    w, h = im.size
    return min(ImageStat.Stat(im.crop((x, h // 4, x + w // 20, h * 3 // 4))).mean[0] for x in (0, w - w // 20))


def on_a_dark_ground(p, world):
    assert world > 60, f"a bright world to begin with: {world}"
    assert light(p) < world * 0.3, f"behind the dialog: {light(p)} of the world's {world}"


def test_a_dark_ground_lies_under_every_dialog(qol, desk):
    p = desk
    qol.con.run("time set noon")
    qol.con.run(f"tellraw {A} \"a chat line behind the dialog\"")
    p.page.wait_for_timeout(1500)
    world = light(p)
    dialog(qol, p, "lost")
    p.screenshot("dialog-ground")
    on_a_dark_ground(p, world)
    n = len(p.g.screens)
    p.click(widget_xy(p, "one"))
    wait_screen(p, "WaitingForResponse", n)
    p.page.wait_for_timeout(500)
    on_a_dark_ground(p, world)                                 # no flash of the world between two pages
    p.page.wait_for_timeout(5500)
    p.page.keyboard.press("Escape")
    closed(p, "Esc after 5 s")
    p.page.wait_for_timeout(500)
    assert light(p) > world * 0.8, "bright again"
    links_page(p)
    on_a_dark_ground(p, world)


def test_a_dark_ground_on_a_phone(qol):
    ctx, g, p, f = phone(qol, B, (667, 375))
    try:
        qol.con.run("time set noon")
        p.page.wait_for_timeout(1500)
        world = light(p)
        dialog(qol, p)
        p.screenshot("dialog-ground-phone")
        on_a_dark_ground(p, world)
    finally:
        ctx.close()
        qol.forget(B)


def test_keys_find_the_buttons_and_nothing_else(qol, desk):
    """The dialog comes up while a player runs and jumps: the jump key presses nothing. Tab goes to the first button."""
    p = desk
    p.grab()
    p.page.keyboard.press("Space")                             # (the last thing touched was the keyboard)
    dialog(qol, p)
    n = len(p.g.screens)
    for key in ("Space", "Enter"):
        p.page.keyboard.press(key)
        p.page.wait_for_timeout(500)
    assert p.g.screens[n:] == [], f"no button was pressed: {p.g.screens[n:]}"
    p.close_screen()
    closed(p, "Esc")
    dialog(qol, p, "lost")
    n = len(p.g.screens)
    p.page.keyboard.press("Tab")
    p.page.keyboard.press("Enter")
    wait_screen(p, "WaitingForResponse", n)                    # the first button ("one" waits, "two" closes)


def test_a_lost_answer_traps_nobody(qol, desk):
    p = desk
    dialog(qol, p, "lost")
    n = len(p.g.screens)
    p.click(widget_xy(p, "one"))
    wait_screen(p, "WaitingForResponse", n)
    p.page.wait_for_timeout(6000)
    p.screenshot("dialog-lost-answer")
    p.page.keyboard.press("Escape")
    closed(p, "Esc after 5 s")


def test_a_controller_gets_out(qol, desk):
    p = desk
    p.g.js(STUB)
    pad = Pad(p)
    try:
        pad.neutral()
        dialog(qol, p)
        pad.tap(PAD_B)
        closed(p, "controller B")
        dialog(qol, p, "lost")
        n = len(p.g.screens)
        p.click(widget_xy(p, "one"))
        wait_screen(p, "WaitingForResponse", n)
        p.page.wait_for_timeout(6000)
        pad.tap(PAD_B)
        closed(p, "controller B after 5 s")
    finally:
        pad.neutral()
        p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")


def test_a_phone_gets_out(qol):
    ctx, g, p, f = phone(qol, B, (667, 375))
    try:
        dialog(qol, p)
        p.screenshot("dialog-phone")
        only_the_title(p, "a test dialog")
        f.tap(*center(g, ".st-back"))
        closed(p, "the phone's back button")
        dialog(qol, p, "lost")
        n = len(g.screens)
        f.tap(*widget_xy(p, "one"))
        wait_screen(p, "WaitingForResponse", n)
        p.page.wait_for_timeout(6000)
        f.tap(*widget_xy(p, "back"))                           # its own button
        closed(p, "Back after 5 s")
        links_page(p)
        p.screenshot("dialog-links-phone")
        only_the_title(p, next(w["label"] for w in widgets(p) if w["label"].lower().startswith("server links")))
    finally:
        ctx.close()
        qol.forget(B)
