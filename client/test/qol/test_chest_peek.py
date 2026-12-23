"""Chest peek (QoL batch 4, docs/QOL4-PLAN.md § 12): looking at a chest, barrel or shulker box you could open shows what's
inside in the look-at panel, from the server (LookNet over smp:qol). Only what ContainerAccess.canOpen allows, only
within reach, only what the player really looks at; forged requests for anything else get no lines.
"""
import json
import shutil
import struct
import time
from pathlib import Path

import pytest

from qol_fixtures import GROUND, Box

X, Z = 5800, 1200                     # its own chunks, far from every other QoL scene
ME = "smptester"
C = (X, GROUND, Z + 2)                # the chest, two blocks south of where we stand
SHOTS = Path("/tmp/claude-1000/s/962768514991/scratchpad/qol4-shots")


def lookat(p) -> dict:
    raw = p.g.js("() => window.__smpHud || null")
    return (json.loads(raw) if raw else {}).get("lookat", {})


def wait_lines(p, pred, what, timeout=6.0) -> list:
    deadline = time.time() + timeout
    got = None
    while time.time() < deadline:
        got = lookat(p).get("lines", [])
        if pred(got):
            return got
        p.page.wait_for_timeout(150)
    raise AssertionError(f"{what}: panel lines {got}, panel {lookat(p)}")


def put(qol, pos, slot, item, n=1):
    qol.con.run(f"item replace block {pos[0]} {pos[1]} {pos[2]} container.{slot} with {item} {n}")


def raw_look(qol, kind, eid, x, y, z):
    data = struct.pack(">Bbiiii", 5, kind, eid, x, y, z)
    return qol.con.test("state", "qol-raw", ME, data.hex())


def net(qol):
    return qol.con.test("state", "look-net", ME)


@pytest.fixture
def me(qol):
    p = qol.player(ME)
    qol.scene.clear_area(X, Z, r=8)
    qol.scene.clear_inv(ME)
    qol.con.run(f"gamemode survival {ME}")
    p.close_any_screen()
    qol.con.run(f"tp {ME} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
    p.page.wait_for_timeout(300)
    yield p
    p.close_any_screen()


def look_at_chest(p, at=C):
    p.aim(X, GROUND, Z, at=at)
    p.page.wait_for_timeout(400)


def test_peek_shows_totals_most_first_and_updates(qol, me):
    qol.scene.set(*C, "chest")
    put(qol, C, 0, "dirt", 10)
    put(qol, C, 5, "cobblestone", 64)
    put(qol, C, 9, "dirt", 30)
    put(qol, C, 20, "torch", 5)
    look_at_chest(me)
    lines = wait_lines(me, lambda l: "64 × Cobblestone" in l, "the chest's contents")
    assert lines[-3:] == ["64 × Cobblestone", "40 × Dirt", "5 × Torch"], lines
    SHOTS.mkdir(parents=True, exist_ok=True)
    shutil.copy(me.screenshot("qol4-chest-peek"), SHOTS / "chest-peek.png")
    put(qol, C, 1, "diamond", 3)                                 # it updates while you keep looking
    lines = wait_lines(me, lambda l: "3 × Diamond" in l, "the update", timeout=4)
    assert lines[-4:] == ["64 × Cobblestone", "40 × Dirt", "5 × Torch", "3 × Diamond"], lines
    qol.con.run(f"data merge block {C[0]} {C[1]} {C[2]} {{Items:[]}}")
    wait_lines(me, lambda l: l[-1:] == ["empty"], "an empty chest says so", timeout=4)


def test_many_kinds_show_nine_and_the_rest_as_a_count(qol, me):
    qol.scene.set(*C, "barrel")
    kinds = ["dirt", "stone", "sand", "gravel", "oak_log", "clay_ball", "torch", "coal", "flint", "bone", "string"]
    for i, k in enumerate(kinds):
        put(qol, C, i, k, 20 - i)
    look_at_chest(me)
    lines = wait_lines(me, lambda l: any(x.startswith("and ") for x in l), "the barrel's contents")
    assert lines[-1] == "and 2 more" and lines[-10] == "20 × Dirt" and lines[-2] == "12 × Flint", lines


def test_double_chest_counts_both_halves(qol, me):
    qol.scene.set(X, GROUND, Z + 2, "chest[type=left,facing=north]")
    qol.scene.set(X + 1, GROUND, Z + 2, "chest[type=right,facing=north]")
    put(qol, C, 0, "dirt", 10)
    put(qol, (X + 1, GROUND, Z + 2), 0, "dirt", 7)
    look_at_chest(me)
    wait_lines(me, lambda l: "17 × Dirt" in l, "the double chest's total")


def test_what_can_not_be_opened_shows_nothing(qol, me):
    qol.scene.set(*C, 'chest{lock:{items:"minecraft:stick"}}')
    put(qol, C, 0, "diamond", 5)
    look_at_chest(me)
    me.page.wait_for_timeout(1500)
    assert not any("Diamond" in x for x in lookat(me).get("lines", [])), lookat(me)
    assert net(qol)["refused"].get("locked", 0) >= 1, net(qol)
    # a solid block on top: vanilla won't open it either
    qol.scene.set(*C, "air")                                      # (setblock onto the same block keeps its lock)
    qol.scene.set(*C, "chest")
    put(qol, C, 0, "diamond", 5)
    qol.scene.set(C[0], C[1] + 1, C[2], "stone")
    assert qol.con.test("state", "peek", ME, *C)["why"] == "blocked", qol.con.test("state", "peek", ME, *C)
    me.page.wait_for_timeout(1500)
    assert not any("Diamond" in x for x in lookat(me).get("lines", [])), lookat(me)
    assert net(qol)["refused"].get("blocked", 0) >= 1, net(qol)


def test_forged_requests_get_no_lines(qol, me):
    """A chest out of reach and a chest behind the player: no contents, whatever the client claims."""
    far = (X, GROUND, Z + 9)
    behind = (X, GROUND, Z - 2)
    for pos in (far, behind):
        qol.scene.set(*pos, "chest")
        put(qol, pos, 0, "emerald", 9)
    me.aim(X, GROUND, Z, at=(X, GROUND, Z + 9))                  # looking straight at the far one
    before = dict(net(qol)["refused"])
    raw_look(qol, 1, 0, *far)
    time.sleep(0.3)                                              # the server's 150 ms gap between two looks
    raw_look(qol, 1, 0, *behind)
    after = net(qol)
    assert after["refused"].get("aim", 0) - before.get("aim", 0) == 2, after
    assert "Emerald" not in (after["last"] or ""), after


def test_mailbox_never_answers(qol, me):
    from qol.test_mailbox import place_box
    box = (X + 2, GROUND, Z + 2)
    try:
        place_box(qol, me, at=box)
        why = qol.con.test("state", "peek", ME, *box)
        assert why["why"] != "", why
        me.aim(X, GROUND, Z, at=box)
        me.page.wait_for_timeout(1500)
        assert len(lookat(me).get("lines", [])) <= 1, lookat(me)     # no server lines (at most the tool line)
    finally:
        qol.con.test("reset", "mailboxes")


def test_peek_off_by_config(qol, me):
    qol.scene.set(*C, "chest")
    put(qol, C, 0, "dirt", 10)
    with qol.override({"qol4-client.chest-peek.enabled": False}):
        me.page.wait_for_timeout(800)
        look_at_chest(me)
        me.page.wait_for_timeout(1500)
        assert not any("Dirt" in x for x in lookat(me).get("lines", [])), lookat(me)
