"""Brawl: whoever stands close pushes nobody, as in 1.4.7 (BrawlPushing: a team rule through TAB). Two real browsers, because each
client moves its own player and nobody else. Run it like test_brawl_play.py; that KitPvP still pushes: qol/test_kitpvp.py."""
import contextlib
import math
import time

import pytest
import yaml

import stack as stack_mod
from test_brawl_play import GREEN, RED, b, clean, fall, press_arena, pytestmark, red  # noqa: F401 - b, red, clean are fixtures


@pytest.fixture(scope="module")
def green(b, browser):
    d = b.browser(browser, GREEN)
    yield d
    d.ctx.close()


@pytest.fixture
def edge(b, red, green):
    """A fight of two real browsers, and a floor in the sky that ends at x. -> x, y, z of the edge's middle."""
    b.pick(RED, 1, "zombie")
    b.pick(GREEN, 2, "cactus")
    press_arena(b, red)
    b.until(lambda s: s["phase"] == "FIGHT", "the fight", 40)
    home = b.console.player(RED)
    x, y, z = math.floor(home["x"]), 101, math.floor(home["z"])
    floor = f"{x - 5} {y - 1} {z - 1} {x - 1} {y - 1} {z + 1}"
    b.console.run(f"fill {floor} stone")
    yield x, y, z + 0.5
    for n in (RED, GREEN):
        b.tp(n, home["x"], home["y"], home["z"])
    b.console.run(f"fill {floor} air")


def beside(b, edge, gap, over=0.2, secs=2.0):
    """Red's middle is `over` past the edge, green `gap` behind them, both hands off. -> how far each was moved along;
    None = off the edge (and caught: no life lost)."""
    x, y, z = edge
    b.tp(GREEN, x + over - gap, y, z)
    b.tp(RED, x + over, y, z)
    end, moved = time.time() + secs, {}
    while time.time() < end:
        for n, at in ((RED, x + over), (GREEN, x + over - gap)):
            p = b.console.player(n)
            if p["y"] < y - 0.5:
                b.tp(n, x - 4, y, z)
                return dict(moved, **{n: None})
            moved[n] = round(p["x"] - at, 3)
        time.sleep(0.05)
    return moved


def nobody_moves(b, edge):
    got = {gap: beside(b, edge, gap) for gap in (0.3, 0.5)}
    print("moved along (None: off the edge):", got)
    return got == {gap: {RED: 0, GREEN: 0} for gap in (0.3, 0.5)}


def rules(b):
    """What red's and green's clients were told last about the two of them (TAB's teams)."""
    return {b.console.test("tab", viewer)["tags"].get(who, {}).get("pushes") for viewer in (RED, GREEN) for who in (RED, GREEN)}


def told(b, rule, what):
    end = time.time() + 5
    while rules(b) != {rule}:
        assert time.time() < end, f"{what}: {rules(b)}"
        time.sleep(0.2)


@contextlib.contextmanager
def hits(b, feel):
    f = stack_mod.STACK / "brawl-polish.yml"
    before = f.read_text()
    d = yaml.safe_load(before)
    d.setdefault("brawl", {})["hits"] = feel
    f.write_text(yaml.safe_dump(d, sort_keys=False, allow_unicode=True))
    try:
        b.console.run("smppolish reload", expect="reloaded")
        yield
    finally:
        f.write_text(before)
        b.console.run("smppolish reload", expect="reloaded")


def test_standing_close_pushes_nobody_as_in_1_4_7(b, red, green, edge):
    told(b, "NEVER", "after joining")
    assert nobody_moves(b, edge), "after joining"
    fall(b, RED)
    b.until(lambda s: s["players"][RED]["state"] == "FIGHT", "red is back", 15)
    assert rules(b) == {"NEVER"} and nobody_moves(b, edge), "after a lost life"
    b.console.run("tab reload")
    time.sleep(2)
    told(b, "NEVER", "after TAB's reload")
    assert nobody_moves(b, edge), "after TAB's reload"


def test_it_still_holds_in_the_next_round(b, red, green, edge):
    assert rules(b) == {"NEVER"} and nobody_moves(b, edge)


def test_with_the_arenas_hits_standing_close_pushes_as_everywhere_else(b, red, green, edge):
    with hits(b, "kitpvp"):
        told(b, "ALWAYS", "switched without joining again")
        got = {gap: beside(b, edge, gap) for gap in (0.3, 0.5)}
        print("moved along (None: off the edge):", got)
        assert all(m[RED] is None for m in got.values()), "pushed off"
    told(b, "NEVER", "and back")
    assert nobody_moves(b, edge)
