"""The edge of the KitPvP spawn with a slow connection (12-31: on a busy PC a fighter with a kit ended up standing on the platform's edge, at times safe there).

Falling right beside the platform and steering towards it, their own game lands them on it before the server's answer is there. Paper tells of a step only
when more than 1/16 block has come together, so the last centimetres counted without the rule being asked. Every message is held up both ways, plus and
minus 30 %; the PC itself isn't slowed down. RED on 22c3e0d4.
"""
import time

import pytest

from qol.probe_live_gifs import LAG_JS
from qol.test_kitpvp import FIGHTER, arena, give_kit, me, put  # noqa: F401 (fixtures)
from qol.test_kitpvp_duels import join
from qol.test_kitpvp_edge import MIDDLE, X2, fighters, pytestmark  # noqa: F401 (fixtures)
from qol_fixtures import KITPVP_PLAYERS, HarnessError

FALLS = 4


@pytest.fixture(params=[60, 200, 400], ids=lambda ms: f"{ms}ms")
def slow(request, qol, arena, fighters):  # noqa: F811
    """The fighter's page again, with that much delay there and back."""
    fighters[FIGHTER].page.context.close()
    time.sleep(2)
    real = qol.browser.new_context

    def held_up(*a, **k):
        ctx = real(*a, **k)
        ctx.add_init_script(LAG_JS % request.param)
        return ctx

    qol.browser.new_context = held_up
    try:
        d = join(qol, next(u for u, n in KITPVP_PLAYERS if n == FIGHTER), FIGHTER, arena)
    finally:
        qol.browser.new_context = real
    fighters[FIGHTER] = d
    assert d.g.js("() => window.__lagged || 0"), "the delay isn't in the way of the game's socket"
    put(arena, FIGHTER, MIDDLE)
    d.page.wait_for_timeout(1000)
    give_kit(arena, d, 0)
    return d


def look(arena, seen, n, when):  # noqa: F811
    """Where they are and whether the arena calls them safe; False once the server has thrown them out."""
    try:
        p, m = arena.player(FIGHTER), me(arena, FIGHTER)
    except (HarnessError, KeyError):
        seen.append((n, when, "thrown out"))
        return False
    seen.append((n, when, round(p["x"], 3), round(p["y"], 2), m["safe"]))
    assert m["kit"], "the fighter lost their kit: this proves nothing"
    return True


def test_falling_beside_the_platform_nobody_gets_onto_it(arena, slow, request):  # noqa: F811
    """Steering in for eight seconds: they come down. (Before: hovering at the edge until the server threw them out for flying.)"""
    seen, here = [], True
    slow.grab()
    for n in range(FALLS):
        arena.run(f"tp {FIGHTER} {X2 + 3} 4 {MIDDLE[2]} facing {MIDDLE[0]} 5.6 {MIDDLE[2]}")
        slow.page.wait_for_timeout(1500)
        assert look(arena, [], n, "before"), "gone before the fall: this proves nothing"
        slow.page.keyboard.down("w")
        try:
            arena.run(f"tp {FIGHTER} {X2 + 0.7} 13 {MIDDLE[2]} facing {MIDDLE[0]} 14.6 {MIDDLE[2]}")
            for i in range(16):                                  # (the fall itself takes about one second, and the delay)
                slow.page.wait_for_timeout(500)
                here = here and look(arena, seen, n, "falling" if i < 4 else "held")
        finally:
            slow.page.keyboard.up("w")
        slow.page.wait_for_timeout(1200)
        here = here and look(arena, seen, n, "let go")
        if not here:
            break
    print("EDGE", request.node.callspec.id, list(dict.fromkeys(seen)), flush=True)
    assert here, "thrown out by the server (flying)"
    assert not [s for s in seen if s[4]], "safe on the spawn with a kit"
    assert not [s for s in seen if s[1] != "falling" and s[3] >= 5], "standing or hanging at the platform's edge"
