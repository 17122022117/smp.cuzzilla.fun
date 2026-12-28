"""The pop-ups at the top right (overlay SmpToasts): a new player on a keyboard used to get "Move with W, A, S and D",
"Social Interactions" and "hold V to talk" stacked over the right half of the screen, menus included. Vanilla's are off,
ours come one at a time and never over a menu. Advancements still pop up.

Read off the picture itself (a toast's title is the only thing drawn in exactly this purple), so the same test runs
against a client from before the change."""
import io
import time

import pytest
from PIL import Image

from qol_fixtures import VIEW

A = "smptester"
TITLE = (80, 0, 80)
YELLOW = (255, 255, 0)


def toasts(p, name=None) -> int:
    """How many pop-ups are on the screen: blocks of title lines, top to bottom."""
    png = p.page.screenshot()
    if name:
        p.screenshot(name)
    im = Image.open(io.BytesIO(png)).convert("RGB")
    w, h = im.size
    im = im.crop((w // 2, 0, w, h))
    px = im.load()
    rows = [y for y in range(im.size[1]) if sum(px[x, y] == TITLE for x in range(im.size[0])) >= 4]
    blocks, last = 0, -999
    for y in rows:
        if y - last > 0.045 * h:                       # (the next line of the same title is nearer than that)
            blocks += 1
        last = y
    return blocks


def watch(p, seconds, name=None) -> list[int]:
    seen, end = [], time.time() + seconds
    while time.time() < end:
        n = toasts(p)
        if name and n and n > max(seen, default=0):
            p.screenshot(name)
        seen.append(n)
        p.page.wait_for_timeout(300)
    return seen


@pytest.fixture
def newcomer(qol):
    """A browser that never played here."""
    qol.forget(A)
    return qol.player(A)


def test_a_new_player_sees_one_popup_the_voice_one_and_no_beginner_ones(qol, newcomer):
    p = newcomer
    seen = watch(p, 16, "popups-new-player")
    print("pop-ups at a time:", seen)
    assert max(seen) == 1, f"one at a time (the voice one): {seen}"
    assert seen[-4:] == [0, 0, 0, 0], f"and then nothing more: {seen}"
    p.grab()
    p.walk("w", 1500)                                   # vanilla's next lessons came with walking and looking
    p.jump(2)
    assert watch(p, 6) and max(watch(p, 2)) == 0


def test_the_voice_popup_waits_for_the_menu_to_close(qol, newcomer):
    p = newcomer
    n = len(p.g.screens)
    p.page.keyboard.press("e")                          # at once, with the pop-up up or about to come
    p.g.wait_until(lambda: any("Inventory" in s for s in p.g.screens[n:]), "the inventory opens", 8000)
    p.page.wait_for_timeout(300)
    over = watch(p, 5)
    p.screenshot("popups-menu-open")
    assert max(over) == 0, f"a pop-up over an open menu: {over}"
    p.page.keyboard.press("Escape")
    after = watch(p, 14, "popups-after-the-menu")
    assert max(after) == 1 and after[-3:] == [0, 0, 0], f"it comes once the menu is closed, and goes: {after}"


def test_a_new_recipe_is_no_popup(qol):
    p = qol.player(A)
    p.close_any_screen()
    qol.con.run(f"recipe take {A} minecraft:bread")
    watch(p, 10)
    qol.con.run(f"recipe give {A} minecraft:bread")
    seen = watch(p, 4, "popups-recipe")
    assert max(seen) == 0, f"New Recipes Unlocked: {seen}"


def yellow(p) -> int:
    """An advancement's (or the controller's) title, on the right half of the screen."""
    im = Image.open(io.BytesIO(p.page.screenshot())).convert("RGB")
    w, h = im.size
    return sum(c == YELLOW for c in im.crop((w // 2, 0, w, h // 2)).getdata())


def test_an_advancement_still_pops_up(qol):
    p = qol.player(A)
    p.close_any_screen()
    qol.con.run(f"advancement revoke {A} only minecraft:story/mine_stone")
    watch(p, 10)
    assert yellow(p) == 0
    qol.con.run(f"advancement grant {A} only minecraft:story/mine_stone")
    most, end = 0, time.time() + 6
    while time.time() < end and most < 40:
        p.page.wait_for_timeout(200)
        most = max(most, yellow(p))
    p.screenshot("popups-advancement")
    assert most >= 40, f"the advancement's title: {most} yellow pixels"
