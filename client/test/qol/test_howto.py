"""The how-it-works card (smp-polish HowTo, docs/EXPLAIN-AUDIT.md § 6), played in the real client: it opens once after
the thing itself was placed, its button does the next step, it can be read again, and it stays out of fights. The
pictures (shots/howto-*.png) are looked at by hand."""
import time

import pytest

from qol_fixtures import GROUND

from .test_chunk_loader import loaders, place_loader
from .test_shops import close_dialog, find, wait, wait_screen
from .test_shops_inputs import phone, widget_xy

X, Z = 2600, 8
A = "smptester"


@pytest.fixture
def me(qol):
    p = qol.player(A)
    close_dialog(p)
    p.close_any_screen()
    qol.con.test("reset", "loaders")
    for x in (X, X + 20):                              # (both loaders: one left behind takes the next run's place)
        qol.scene.clear_area(x, Z, r=8)
    qol.scene.clear_inv(A)
    qol.con.food(A, 20)
    qol.con.run(f"gamemode survival {A}")
    qol.con.test("clock", 30)                          # an earlier test's fight is over
    qol.con.test("hints", A)
    qol.con.test("state", "card", A, "new")
    yield p
    close_dialog(p)
    p.close_any_screen()
    qol.con.test("reset", "loaders")


def cards(qol, mark, event="open"):
    return [e["card"] for e in qol.con.logs("SMPCARD", mark) if e["player"] == A and e["event"] == event]


def is_open(qol):
    return qol.con.test("state", "card", A)["open"]


def place(qol, p, x=X):
    n, mark = len(p.g.screens), qol.con.mark
    assert place_loader(qol, p, x, Z)[-1]["event"] == "placed"
    return n, mark


def test_the_card_opens_once_and_its_button_does_the_next_step(qol, me):
    n, mark = place(qol, me)
    wait_screen(me, "Dialog", n)
    find(me, lambda s: "got it" in s)
    me.page.wait_for_timeout(600)
    me.screenshot("howto-chunk-loader")
    me.click(widget_xy(me, "show the chunk"))
    shown = wait(lambda: [e for e in qol.con.logs("SMPLOADER", mark) if e["event"] == "shown"], "the chunk's edge is shown")
    assert (shown[0]["cx"], shown[0]["cz"]) == (X // 16, Z // 16)
    assert is_open(qol) == ""
    me.page.wait_for_timeout(1500)
    me.screenshot("howto-chunk-shown")
    # a second loader: no second card
    n, mark = place(qol, me, X + 20)
    time.sleep(3)
    assert cards(qol, mark) == [] and not any("Dialog" in s for s in me.g.screens[n:])


def test_it_can_be_read_again_on_the_block_and_in_help(qol, me):
    n, _ = place(qol, me)
    wait_screen(me, "Dialog", n)
    me.click(widget_xy(me, "got it"))
    wait(lambda: is_open(qol) == "", "closed")
    qol.scene.clear_inv(A)
    mark, n = qol.con.mark, len(me.g.screens)
    me.aim(X - 2, GROUND, Z, at=(X, GROUND, Z))
    me.use()
    wait_screen(me, "Dialog", n)
    assert cards(qol, mark) == ["chunk-loader"]
    me.page.keyboard.press("Escape")
    wait(lambda: is_open(qol) == "", "Escape is got it")
    mark, n = qol.con.mark, len(me.g.screens)
    me.chat("/help cards")
    lines = wait(lambda: [e["plain"] for e in qol.con.logs("SMPHELP", mark)], "the list of cards")
    time.sleep(0.5)
    lines = [e["plain"] for e in qol.con.logs("SMPHELP", mark)]
    assert any("chunk loader" in s for s in lines) and any("your car" in s for s in lines), lines
    me.chat("/help card chunk-loader")
    wait_screen(me, "Dialog", n)


def test_a_fight_keeps_it_away_and_a_hit_closes_it(qol, me):
    qol.con.run(f"damage {A} 1 minecraft:mob_attack by {A}")          # (by yourself: not a fight)
    qol.con.run(f"summon zombie {X + 6} {GROUND} {Z + 6} {{NoAI:1b,Silent:1b,Tags:[\"howto\"]}}")
    try:
        time.sleep(1)                                                 # (a second blow within half a second doesn't count)
        hit = f"damage {A} 1 minecraft:mob_attack by @e[tag=howto,limit=1]"
        qol.con.run(hit)
        n, mark = place(qol, me)
        time.sleep(3)
        assert cards(qol, mark) == [], "not in a fight"
        qol.con.test("clock", 11)
        wait_screen(me, "Dialog", n)                                  # the fight is over: now it comes
        qol.con.run(hit)
        wait(lambda: cards(qol, mark, "hit") == ["chunk-loader"], "the hit closes it")
        me.page.wait_for_timeout(500)
        assert "Dialog" not in (me.g.screens[-1] or ""), me.g.screens[-3:]
        # nobody could read it in that moment: it comes once more, with the next loader
        qol.con.test("clock", 11)
        n, mark = place(qol, me, X + 20)
        wait_screen(me, "Dialog", n)
    finally:
        qol.con.run("kill @e[tag=howto]")


def test_the_card_on_a_small_phone(qol):
    """All of it is on a small phone's screen (iPhone SE, held sideways), and a finger closes it."""
    ctx, g, p, f = phone(qol, "smpalt", (667, 375))
    try:
        for card in ("car", "chunk-loader"):
            n = len(g.screens)
            p.chat(f"/help card {card}")
            wait_screen(p, "Dialog", n)
            w = find(p, lambda s: "got it" in s)
            p.page.wait_for_timeout(800)
            p.screenshot(f"howto-{card}-phone")
            _, _, gw, gh = p.gui()
            assert w["x"] >= 0 and w["x"] + w["w"] <= gw and w["y"] + w["h"] <= gh, (w, gw, gh)
            f.tap(*widget_xy(p, "got it"))
            wait(lambda: qol.con.test("state", "card", "smpalt")["open"] == "", "a tap closes it")
    finally:
        ctx.close()
        qol.forget("smpalt")
