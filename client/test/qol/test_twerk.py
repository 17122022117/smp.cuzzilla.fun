"""Twerking crops: sneaking next to growables gives one of them a bone-meal step (chance per counted sneak).

Real sneaks from the browser client. The chance is set to 1.0 / 0.0 through the test config so results are exact;
the rate limit (≤ 4 counted sneaks per second) is checked with fast real toggles.
"""
import time

import pytest

from qol_fixtures import GROUND

X, Z = 320, 0


def age(qol, x, y, z):
    data = qol.con.block(x, y, z)["data"]
    return int(data.split("age=")[1].split(",")[0].rstrip("]")) if "age=" in data else None


@pytest.fixture
def farm(qol):
    p = qol.player("smptester")
    s = qol.scene
    s.clear_area(X, Z, r=8)
    p.sneak(False)
    qol.con.test("reset", "twerk")
    s.fill(X - 6, GROUND - 1, Z - 1, X + 6, GROUND - 1, Z + 1, "farmland[moisture=7]")
    s.set(X + 7, GROUND - 1, Z, "water")
    qol.con.run(f"tp {p.name} {X + 0.5} {GROUND} {Z - 2 + 0.5}")
    time.sleep(0.5)
    return p


def sneaks(p, n, gap_ms=300):
    p.grab()
    for _ in range(n):
        p.page.keyboard.down("Shift")
        p.page.wait_for_timeout(gap_ms // 2)
        p.page.keyboard.up("Shift")
        p.page.wait_for_timeout(gap_ms // 2)


def test_each_counted_sneak_grows_one_crop_a_step(qol, farm):
    # three crops: one bone-meal step adds 2-5 ages, so a single crop can be ripe after two sneaks (then a step
    # goes to another one; a ripe crop can't take bone meal)
    for dx in (-1, 0, 1):
        qol.scene.set(X + dx, GROUND, Z, "wheat[age=0]")
    with qol.override({"twerk.chance": 1.0}):
        sneaks(farm, 3, gap_ms=600)
        time.sleep(0.5)
    st = qol.con.test("state", "twerk")
    assert st["counted"] == 3 and st["grown"] == 3, st
    total = sum(age(qol, X + dx, GROUND, Z) for dx in (-1, 0, 1))
    assert 6 <= total <= 15, total                                     # 3 steps of 2..5 ages


def test_zero_chance_grows_nothing(qol, farm):
    qol.scene.set(X, GROUND, Z, "wheat[age=0]")
    qol.con.run("gamerule random_tick_speed 0", expect="random_tick_speed is now set to 0")     # wheat also grows by itself
    try:
        with qol.override({"twerk.chance": 0.0}):
            sneaks(farm, 4, gap_ms=600)
        st = qol.con.test("state", "twerk")
        assert st["counted"] == 4 and st["grown"] == 0 and age(qol, X, GROUND, Z) == 0, st
    finally:
        qol.con.run("gamerule random_tick_speed 3", expect="random_tick_speed is now set to 3")


def test_spamming_sneak_counts_at_most_four_per_second(qol, farm):
    qol.scene.set(X, GROUND, Z, "wheat[age=0]")
    with qol.override({"twerk.chance": 0.0}):
        t0 = time.time()
        sneaks(farm, 30, gap_ms=60)                              # ~16 toggles/s attempted
        secs = time.time() - t0
    counted = qol.con.test("state", "twerk")["counted"]
    assert 1 <= counted <= 4 * (int(secs) + 2), (counted, secs)
    assert counted < 30


def test_out_of_radius_and_non_growables_are_untouched(qol, farm):
    qol.scene.set(X + 5, GROUND, Z, "wheat[age=0]")              # 5 blocks away: outside radius 3
    qol.scene.set(X - 1, GROUND, Z - 1, "short_grass")
    with qol.override({"twerk.chance": 1.0}):
        sneaks(farm, 3, gap_ms=600)
    assert age(qol, X + 5, GROUND, Z) == 0
    assert qol.con.test("state", "twerk")["counted"] == 0, "nothing growable in reach: no count"
    assert qol.con.block(X - 1, GROUND, Z - 1)["type"] == "short_grass"


def test_saplings_grow_into_trees_eventually(qol, farm):
    qol.scene.set(X, GROUND - 1, Z, "grass_block")
    qol.scene.set(X, GROUND, Z, "oak_sapling")
    with qol.override({"twerk.chance": 1.0}):
        deadline = time.time() + 25
        while qol.con.block(X, GROUND, Z)["type"] == "oak_sapling" and time.time() < deadline:
            sneaks(farm, 2, gap_ms=600)
    assert qol.con.block(X, GROUND, Z)["type"] == "oak_log", "a twerked sapling never grew"


def test_hint_once_and_branded(qol, farm):
    qol.con.test("hints", farm.name)
    qol.scene.set(X, GROUND, Z, "wheat[age=0]")
    mark = qol.con.mark
    with qol.override({"twerk.chance": 0.0}):
        sneaks(farm, 4, gap_ms=600)
    msgs = [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == farm.name]
    msgs = [m for m in msgs if m["key"] == "hint-twerk"]      # other one-time hints may arrive meanwhile
    assert len(msgs) == 1, msgs
    qol.brand.assert_ok(msgs)
