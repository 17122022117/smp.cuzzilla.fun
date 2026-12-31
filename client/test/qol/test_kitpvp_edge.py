"""The edge of the KitPvP spawn (owner, 12-23: "stuck between spawn and arena"; docs/KITPVP-PLAN.md § Spawn edge).

The spawn is set where it is live: the middle of the map's 17 x 17 platform, 9 blocks of safe zone. Real walking in a real
browser. Must FAIL with KITPVP_MUTATE=spawn-edge=false (the old circle): that is the bug.
"""
import time

import pytest

from qol_fixtures import KITPVP_FIXTURE, KITPVP_PLAYERS
from stack import STACK
from qol.test_kitpvp import FIGHTER, RIVAL, arena, give_kit, me, put, state, wait_for  # noqa: F401 (fixtures)
from qol.test_kitpvp_duels import join

pytestmark = pytest.mark.skipif(not KITPVP_FIXTURE.is_dir(), reason="no KitPvP fixture (the owner's map, not in the repo)")
MIDDLE = (-939.5, 7.0, -89.5)
X1, X2, Z1, Z2 = -948, -931, -98, -81          # the platform's outer edges (x2 / z2: the far side of the last block)


@pytest.fixture(scope="module")
def fighters(qol, arena):  # noqa: F811
    """The arena started with the live spawn (kitpvp-spot.yml, what /kitpvp setspawn writes: that one takes only a real player), then two browsers."""
    f = STACK / "kitpvp" / "plugins" / "SmpPolish" / "kitpvp-spot.yml"
    before = f.read_text() if f.exists() else None

    def restart(text):
        qol.stack.procs["kitpvp"].stop("stop")
        f.write_text(text) if text is not None else f.unlink(missing_ok=True)
        qol.stack.start_kitpvp()
        arena.proc = qol.stack.procs["kitpvp"]

    restart("spawn: -939.5 7.0 -89.5 0\nsafe-radius: 9.0\n")
    s = state(arena)
    assert s["spawn"].startswith("-939.5 7.0") and s["radius"] == 9, s
    out = {name: join(qol, uid, name, arena) for uid, name in KITPVP_PLAYERS}
    yield out
    for d in out.values():
        d.page.context.close()
    restart(before)


@pytest.fixture()
def kitted(arena, fighters):  # noqa: F811
    put(arena, FIGHTER, MIDDLE)
    if not me(arena, FIGHTER)["kit"]:
        give_kit(arena, fighters[FIGHTER], 0)
    return fighters[FIGHTER]


def walk(d, key, ms):
    d.grab()
    d.walk(key, ms)


@pytest.mark.parametrize("x,z", [(X1 + 0.5, Z1 + 0.5), (X2 - 0.5, Z2 - 0.5), (X2 + 0.2, MIDDLE[2] + 5)], ids=["corner", "far corner", "rim"])
def test_with_a_kit_on_the_very_edge_you_can_walk_back(arena, kitted, x, z):  # noqa: F811
    """Still on the platform = still in the spawn: nothing holds them."""
    put(arena, FIGHTER, (x, 7, z), face=MIDDLE)
    assert arena.player(FIGHTER)["y"] == 7, "standing on the platform"
    safe = me(arena, FIGHTER)["safe"]
    since = arena.mark
    walk(kitted, "w", 1200)
    p = arena.player(FIGHTER)
    moved = ((p["x"] - x) ** 2 + (p["z"] - z) ** 2) ** 0.5
    assert moved > 1.5, f"stuck on the edge: moved {moved:.2f} blocks in 1.2 s"
    assert safe, "on the platform, but the arena says they are in the arena"
    assert not any(m["key"] == "kitpvp-no-hiding" for m in arena.logs("SMPMSG", since))


def test_nobody_hangs_in_the_air_beside_the_platform(arena, kitted):  # noqa: F811
    """In the arena, falling right beside the platform and steering towards it: the line stops them like a wall, they still fall."""
    at = (X2 + 0.7, 13, MIDDLE[2])
    kitted.grab()
    arena.run(f"tp {FIGHTER} {X2 + 3} 4 {MIDDLE[2]} facing {MIDDLE[0]} 5.6 {MIDDLE[2]}")
    time.sleep(0.6)
    kitted.page.keyboard.down("w")
    try:
        arena.run(f"tp {FIGHTER} {at[0]} {at[1]} {at[2]} facing {MIDDLE[0]} {at[1] + 1.6} {at[2]}")
        time.sleep(2.5)
        p = arena.player(FIGHTER)
    finally:
        kitted.page.keyboard.up("w")
    assert p["y"] < 5, f"hanging in the air at y {p['y']:.1f}"
    assert not me(arena, FIGHTER)["safe"], "and no way in with a kit"


def test_without_a_kit_the_edge_is_the_end(arena, fighters):  # noqa: F811
    """The rival has no kit: they can stand on the very corner, slide along the edge, and never get off it."""
    d = fighters[RIVAL]
    if me(arena, RIVAL)["kit"]:
        put(arena, RIVAL, MIDDLE)
        d.chat("/spawn")
        wait_for(lambda: me(arena, RIVAL)["kit"] == "", "no kit", 10)
    put(arena, RIVAL, (X2 - 1.5, 7, Z1 + 4), face=(X2 + 8, 7, Z1 - 6))      # towards the corner, at an angle
    since = arena.mark
    walk(d, "w", 2500)
    p = arena.player(RIVAL)
    assert p["y"] == 7 and me(arena, RIVAL)["safe"], f"off the platform without a kit: {p}"
    assert p["z"] < Z1 + 3, f"stopped dead at the edge instead of sliding along it: {p['z']:.2f}"
    assert any(m["key"] == "kitpvp-need-kit" and m["to"] == RIVAL for m in arena.logs("SMPMSG", since))


def test_a_corner_is_as_safe_as_the_middle(arena, kitted):  # noqa: F811
    """One line for everything: whoever stands on the platform can't be hit."""
    put(arena, FIGHTER, (X1 + 0.5, 7, Z1 + 0.5))
    before = arena.player(FIGHTER)["health"]
    arena.run(f"damage {FIGHTER} 6 minecraft:player_attack by {RIVAL}")
    time.sleep(0.5)
    assert arena.player(FIGHTER)["health"] == before
