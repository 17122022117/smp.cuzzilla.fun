"""Ping a spot (QoL batch 4, docs/QOL4-PLAN.md § 14): the ping key (O) marks the looked-at block; friends within 256
blocks see it for 8 s (SmpPings), the server checks distance and the rate limit (PingNet: 1 per 1.5 s, 6 per 30 s)."""
import json
import shutil
import struct
import time
from pathlib import Path

import pytest

from qol_fixtures import GROUND

X, Z = 5900, 1200                     # its own chunks, far from every other QoL scene
A, B, FAR = "smptester", "smpalt", "smpthird"
SHOTS = Path("/tmp/claude-1000/s/962768514991/scratchpad/qol4-shots")


def pings(p):
    raw = p.g.js("() => window.__smpHud || null")
    return (json.loads(raw) if raw else {}).get("pings", [])


def wait_pings(p, pred, what, timeout=5.0):
    deadline = time.time() + timeout
    got = None
    while time.time() < deadline:
        got = pings(p)
        if pred(got):
            return got
        p.page.wait_for_timeout(150)
    raise AssertionError(f"{p.name}, {what}: {got}")


def raw_ping(qol, who, x, y, z):
    return qol.con.test("state", "qol-raw", who, struct.pack(">Biii", 6, x, y, z).hex())


@pytest.fixture
def two(qol):
    a, b = qol.player(A), qol.player(B)
    qol.scene.clear_area(X, Z, r=8)
    for n in (A, B):
        qol.con.run(f"gamemode survival {n}")
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
    qol.con.run(f"tp {B} {X + 4.5} {GROUND} {Z + 0.5} 90 0")
    a.close_any_screen()
    b.close_any_screen()
    qol.scene.set(X, GROUND, Z + 5, "gold_block")
    time.sleep(1.6)                                              # the last test's ping gap is over
    yield a, b


def test_the_ping_key_marks_a_spot_for_a_friend_for_8_seconds(qol, two):
    a, b = two
    a.aim(X, GROUND, Z, at=(X, GROUND, Z + 5))
    mark = qol.con.mark
    a.key("o")
    got = wait_pings(b, lambda l: l, "the ping arrives")
    assert got == [{"name": A, "x": X, "y": GROUND, "z": Z + 5}], got
    assert wait_pings(a, lambda l: l, "the sender sees it too") == got
    log = qol.con.logs("SMPPING", mark)
    assert log and log[-1]["to"] >= 2, log
    qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z - 1.5} 0 0")       # B looks the same way: the marker on screen
    b.page.wait_for_timeout(600)
    SHOTS.mkdir(parents=True, exist_ok=True)
    shutil.copy(b.screenshot("qol4-ping"), SHOTS / "ping.png")
    wait_pings(b, lambda l: l == [], "gone after 8 s", timeout=9)


def test_rate_limit_and_distance(qol, two):
    qol.con.clock(31)                                            # an empty 30 s window (the server's clock)
    before = qol.con.test("state", "pings", "")["refused"]
    raw_ping(qol, A, X, GROUND, Z + 5)
    raw_ping(qol, A, X, GROUND, Z + 5)                           # within 1.5 s
    raw_ping(qol, A, X + 200, GROUND, Z)                         # more than 128 blocks away
    after = qol.con.test("state", "pings", "")["refused"]
    assert after.get("gap", 0) - before.get("gap", 0) == 1, after
    assert after.get("far", 0) - before.get("far", 0) == 1, after
    for _ in range(6):                                           # 6 per 30 s: the window fills up
        time.sleep(1.6)
        raw_ping(qol, A, X, GROUND, Z + 5)
    final = qol.con.test("state", "pings", "")["refused"]
    assert final.get("window", 0) - after.get("window", 0) == 1, final


def test_nobody_far_away_sees_it(qol, two):
    a, b = two
    far = qol.player(FAR)
    qol.con.run(f"tp {FAR} {X + 300.5} {GROUND} {Z + 0.5}")
    far.page.wait_for_timeout(1000)
    qol.con.clock(31)                                            # the previous test filled the 30 s window
    raw_ping(qol, A, X, GROUND, Z + 5)
    wait_pings(b, lambda l: l, "near: seen")
    far.page.wait_for_timeout(800)
    assert pings(far) == [], pings(far)
