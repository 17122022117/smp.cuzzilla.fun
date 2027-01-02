"""Saving a build, live: the real smp-polish (Builds) on a real Paper server behind the real Velocity, the real gateway
upload code behind it, no browser. Two bare protocol clients are the players; the plots are the plugin's test hook
(`build-plot`), because the plot server isn't built yet (docs/PLOTWORLD-PLAN.md).

Measured, printed (-s) and written to client/test/<stack>/builds-live.json: a save of the biggest allowed size.
"""
from __future__ import annotations

import gzip
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

import pytest

import stack as stack_mod
from mcclient import McClient
from qol_fixtures import Console

SMP = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(SMP / "gateway"))
from smpgate import schematics  # noqa: E402

ANN, BEN = ("111111111111111111", "smptester"), ("222222222222222222", "smpwatcher")
SECRET = "b" * 40
G = -61                                            # the grass of the default flat world; builds go above it
PLOT = (1000, -64, 1000, 1127, 319, 1127)          # Ann's: 128 x 128
NEXT = (1135, -64, 1000, 1262, 319, 1127)          # Ben's, a road between them
REPORT: dict = {}


class BuildStack(stack_mod.Stack):
    def write_configs(self):
        super().write_configs()
        paper = stack_mod.STACK / "paper"
        (paper / "server.properties").write_text((paper / "server.properties").read_text() + "level-name=builds\n")
        for suffix in ("", "_nether", "_the_end"):
            shutil.rmtree(paper / f"builds{suffix}", ignore_errors=True)

    def start_gateway(self):
        self.procs["gateway"] = stack_mod.Proc("gateway", [
            str(SMP / "gateway/.venv/bin/python"), str(Path(__file__).with_name("buildgate.py")), str(self.ports["gateway"]),
            str(stack_mod.STACK / "builds.db"), SECRET], stack_mod.STACK)
        self.procs["gateway"].wait_for("Running on", 30)
        for who in (ANN, BEN):
            self.ctl("on", who)

    def start_paper(self):
        self.procs["paper"] = stack_mod.Proc(
            "paper", [stack_mod.JAVA, "-Xms1536M", "-Xmx1536M", "-jar", str(stack_mod.STACK / "jars" / "paper.jar"), "--nogui"],
            stack_mod.STACK / "paper", env=dict(
                os.environ, SMP_POLISH_PRIVATE=str(self.private), SMP_POLISH_TEST="1", SMP_BOT_SECRET=SECRET,
                SMP_BUILDS_URL=f"http://127.0.0.1:{self.ports['gateway']}/internal/schematics/save"), stdin=True)
        self.procs["paper"].wait_for("Done (", timeout=600)
        self.console = Console(self.procs["paper"])

    def start(self):
        stack_mod.STACK.mkdir(exist_ok=True)
        stack_mod.fetch_jars()
        for f in stack_mod.STACK.glob("builds.db*"):
            f.unlink()
        shutil.rmtree(stack_mod.STACK / "schematics", ignore_errors=True)
        self.write_configs()
        self.start_gateway()
        self.start_paper()
        self.start_velocity()

    def ctl(self, what, who):
        url = f"http://127.0.0.1:{self.ports['gateway']}/ctl/{what}?uid={who[0]}&name={who[1]}"
        got = json.load(urllib.request.urlopen(urllib.request.Request(url, method="POST"), timeout=10))
        assert got["name"] == who[1]


@pytest.fixture(scope="module")
def s():
    st = BuildStack(Path("."))
    st.start()
    try:
        yield st
    finally:
        st.stop()
        (stack_mod.STACK / "builds-live.json").write_text(json.dumps(REPORT, indent=1))
        print("\nBUILDS LIVE " + json.dumps(REPORT, indent=1))


def join(s, who):
    c = McClient(s.ports["velocity"], who[1])
    assert c.loaded.wait(60), f"{who[1]} did not get in: {c.kicked}"
    time.sleep(1)
    s.console.run(f"tp {who[1]} 1064 {G + 1} 1064")
    return c


@pytest.fixture(scope="module")
def players(s):
    cs = {who: join(s, who) for who in (ANN, BEN)}
    yield cs
    for c in cs.values():
        c.close()


@pytest.fixture(autouse=True)
def fresh(s, players):
    """Both plots as they were, nothing in line, the ten seconds between two saves gone by, both shelves empty."""
    for who in (ANN, BEN):
        if players[who].closed:
            players[who] = join(s, who)
    plot(s, ANN, PLOT)
    plot(s, BEN, NEXT)
    idle(s)
    s.console.clock(11)
    shutil.rmtree(stack_mod.STACK / "schematics", ignore_errors=True)


def plot(s, who, box):
    return s.console.test("state", "build-plot", who[1], *(box or ("none",)))


def corners(s, who, *box):
    s.console.test("state", "build-corners", who[1], *box)


def run(s, who, line):
    """As that player: the same way as if they had typed it (permissions, the command's own condition)."""
    return s.console.test("state", "build-run", who[1], line)["known"]


def idle(s, timeout=60):
    end = time.time() + timeout
    while time.time() < end:
        if s.console.test("state", "build-last")["inLine"] == 0:
            return
        time.sleep(0.1)
    raise AssertionError("a save never ended")


def said(s, since, who) -> list[str]:
    return [m["key"] for m in s.console.logs("SMPMSG", since) if m["to"] == who[1] and m["key"].startswith("build-")
            and m["key"] not in ("build-corner", "build-size")]


def text(s, since, key) -> str:
    return next(m["plain"] for m in s.console.logs("SMPMSG", since) if m["key"] == key)


def shelf(who) -> list[tuple[dict, dict, bytes]]:
    """What the gateway stored for this player: (meta, parsed, raw bytes), oldest first."""
    out = []
    for f in (stack_mod.STACK / "schematics" / who[0]).glob("*.json"):
        raw = f.with_suffix(".nbt").read_bytes()
        parsed, problem = schematics.parse(raw)
        assert problem is None, problem
        out.append((json.loads(f.read_text()), parsed, raw))
    return sorted(out, key=lambda t: t[0]["created"])


def save(s, who, name, *box) -> tuple[int, list[str]]:
    mark = s.console.mark
    corners(s, who, *box)
    run(s, who, f"build save {name}")
    idle(s)
    return mark, said(s, mark, who)


def cell(parsed, x, y, z):
    r = parsed["regions"][0]
    sx, sy, sz = r["size"]
    if "cells" not in r:
        r["cells"] = list(schematics.unpack(r["states"], schematics.bits_for(len(r["palette"])), sx * sy * sz))
    return r["palette"][r["cells"][(y * sz + z) * sx + x]]


# ---------------------------------------------------------------- what is saved
def test_a_build_arrives_block_for_block_without_what_is_inside(s, players):
    c = s.console
    c.run("forceload add 1000 1000 1040 1040")
    c.run(f"fill 1010 {G + 1} 1010 1020 {G + 1} 1020 minecraft:oak_planks")
    c.run(f"setblock 1010 {G + 2} 1010 minecraft:oak_stairs[facing=west,half=top]")
    c.run(f"setblock 1012 {G + 2} 1010 minecraft:chest[facing=south]{{Items:[{{Slot:0b,id:\"minecraft:diamond\",count:7}}]}}")
    c.run(f"setblock 1014 {G + 2} 1010 minecraft:oak_sign[rotation=4]{{front_text:{{messages:[\"sesame\",\"\",\"\",\"\"]}}}}")
    c.run(f"setblock 1020 {G + 5} 1020 minecraft:sea_lantern", expect="Changed the block")
    assert c.container(1012, G + 2, 1010, world="builds"), "the chest is there and full"
    # corners given the other way round
    mark, got = save(s, ANN, "Garden hut", 1020, G + 5, 1020, 1010, G + 1, 1010)
    assert got == ["build-saving", "build-saved"], got
    assert "Garden hut" in text(s, mark, "build-saved") and "125 blocks" in text(s, mark, "build-saved")
    (meta, parsed, raw), = shelf(ANN)
    assert (meta["name"], meta["size"], meta["blocks"], meta["regions"]) == ("Garden hut", [11, 5, 11], 125, 1)
    assert cell(parsed, 0, 0, 0) == ("minecraft:oak_planks", {})
    name, props = cell(parsed, 0, 1, 0)
    assert name == "minecraft:oak_stairs" and props["facing"] == "west" and props["half"] == "top"
    assert cell(parsed, 2, 1, 0)[0] == "minecraft:chest" and cell(parsed, 4, 1, 0)[0] == "minecraft:oak_sign"
    assert cell(parsed, 10, 4, 10)[0] == "minecraft:sea_lantern" and cell(parsed, 5, 3, 5)[0] == "minecraft:air"
    inside = gzip.decompress(raw)
    assert b"diamond" not in inside and b"sesame" not in inside and b"Items" not in inside
    assert shelf(BEN) == []


def test_the_same_name_twice_keeps_both(s, players):
    box = (1010, G + 1, 1010, 1020, G + 5, 1020)
    assert save(s, ANN, "Hut", *box)[1] == ["build-saving", "build-saved"]
    s.console.clock(11)
    assert save(s, ANN, "Hut", *box)[1] == ["build-saving", "build-saved"]
    assert [m["name"] for m, _, _ in shelf(ANN)] == ["Hut", "Hut"]


def test_a_name_full_of_markup_stays_text(s, players):
    mark, got = save(s, ANN, "<blood>x</blood> ../../" + "y" * 60, 1010, G + 1, 1010, 1011, G + 1, 1010)
    assert got == ["build-saving", "build-saved"], got
    assert "<blood>x</blood> ../../" in text(s, mark, "build-saved"), "shown as typed, never as colours"
    (meta, _, _), = shelf(ANN)
    assert "<" not in meta["name"] and "/" not in meta["name"] and len(meta["name"]) <= 40


# ---------------------------------------------------------------- whose build
@pytest.mark.parametrize("what, box", [
    ("one block over the border", (1100, G, 1000, 1128, G + 3, 1010)),
    ("across the road into the neighbour's", (1100, G, 1000, 1200, G + 3, 1010)),
    ("the neighbour's own plot", (1140, G, 1010, 1150, G + 3, 1020)),
    ("the road", (1129, G, 1010, 1133, G + 3, 1020)),
    ("nobody's land", (5000, G, 5000, 5010, G + 3, 5010)),
])
def test_only_your_own_plot(s, players, what, box):
    assert save(s, ANN, "Mine", *box)[1] == ["build-not-yours"], what
    assert shelf(ANN) == shelf(BEN) == []


def test_limits_and_empty_boxes(s, players):
    plot(s, ANN, (0, -64, 0, 4000, 319, 4000))
    assert save(s, ANN, "x", 1000, G, 1000, 1256, G, 1000)[1] == ["build-too-wide"]
    assert save(s, ANN, "x", 1000, -64, 1000, 1127, 64, 1127)[1] == ["build-too-big"]
    assert save(s, ANN, "x", 1030, 100, 1030, 1035, 105, 1035)[1] == ["build-saving", "build-empty"]
    mark = s.console.mark
    run(s, ANN, "build save")                                    # a box that fits: the window asks for the name
    assert said(s, mark, ANN) == [] and [e["event"] for e in s.console.logs("SMPBUILD", mark)] == ["ask"]
    assert shelf(ANN) == []


def test_a_plot_that_changes_hands_mid_save(s, players):
    mark = s.console.mark
    corners(s, ANN, 1000, -64, 1000, 1127, 63, 1127)
    run(s, ANN, "build save Big")
    plot(s, ANN, None)
    plot(s, BEN, PLOT)
    idle(s)
    assert said(s, mark, ANN) == ["build-saving", "build-plot-changed"]
    assert shelf(ANN) == shelf(BEN) == []


def test_leaving_mid_save(s, players):
    corners(s, ANN, 1000, -64, 1000, 1127, 63, 1127)
    mark = s.console.mark
    run(s, ANN, "build save Big")
    s.console.run(f"kick {ANN[1]}")
    idle(s)
    time.sleep(1)
    assert shelf(ANN) == []
    assert not [l for l in s.console.proc.lines[mark:] if "Exception" in l]
    end = time.time() + 10
    while not players[ANN].closed and time.time() < end:
        time.sleep(0.1)


def test_two_saves_at_once(s, players):
    corners(s, ANN, 1000, -64, 1000, 1127, 63, 1127)
    s.console.run(f"setblock 1140 {G + 1} 1010 minecraft:stone")
    corners(s, BEN, 1140, G + 1, 1010, 1140, G + 1, 1010)
    mark = s.console.mark
    run(s, ANN, "build save Big")
    run(s, ANN, "build save Big")
    run(s, BEN, "build save Stone")
    idle(s)
    assert sorted(said(s, mark, ANN)) == ["build-busy", "build-saved", "build-saving"]
    assert said(s, mark, BEN) == ["build-saving", "build-saved"]
    assert [m["name"] for m, _, _ in shelf(ANN)] == ["Big"]
    assert [(m["name"], m["blocks"]) for m, _, _ in shelf(BEN)] == [("Stone", 1)]
    mark = s.console.mark
    run(s, ANN, "build save Again")
    assert said(s, mark, ANN) == ["build-slow-down"]


# ---------------------------------------------------------------- the way to the gateway
def test_the_gateway_says_no(s, players):
    d = stack_mod.STACK / "schematics" / ANN[0]
    d.mkdir(parents=True)
    for i in range(schematics.PER_PLAYER):
        (d / f"{i:016x}.json").write_text(json.dumps({"id": f"{i:016x}", "created": 1}))
    mark, got = save(s, ANN, "Full", 1010, G + 1, 1010, 1020, G + 1, 1020)
    assert got == ["build-saving", "build-refused"] and "delete one first" in text(s, mark, "build-refused")
    # the gateway doesn't see them on the plot server: the plugin's word isn't enough
    s.ctl("off", BEN)
    try:
        mark, got = save(s, BEN, "Ghost", 1140, G, 1010, 1141, G, 1010)
        assert got == ["build-saving", "build-refused"] and "plot server" in text(s, mark, "build-refused")
        assert shelf(BEN) == []
    finally:
        s.ctl("on", BEN)


def test_the_gateway_is_down(s, players):
    s.procs["gateway"].stop()
    try:
        assert save(s, ANN, "Lost", 1010, G + 1, 1010, 1020, G + 1, 1020)[1] == ["build-saving", "build-unreachable"]
    finally:
        s.start_gateway()


# ---------------------------------------------------------------- the biggest one
def test_the_biggest_save_never_stalls_a_tick(s, players):
    """128 x 128 x 128, every second layer another block, most of its chunks not loaded (nobody near)."""
    c = s.console
    c.run("forceload add 1000 1000 1127 1127")
    kinds = ["stone", "oak_planks", "glass", "bricks", "white_wool", "sea_lantern", "oak_stairs", "cobblestone_wall"]
    for i in range(64):
        c.run(f"fill 1000 {-64 + 2 * i} 1000 1127 {-63 + 2 * i} 1127 minecraft:{kinds[i % 8]}", expect="Successfully filled|No blocks", timeout=60)
    c.run("forceload remove all")
    c.run("save-all flush", expect="Saved the game", timeout=120)
    for who in (ANN, BEN):
        c.run(f"tp {who[1]} 3000 {G + 1} 3000")
    time.sleep(35)                                   # the plot's chunks unload
    t0 = time.time()
    mark, got = save(s, ANN, "Everything", 1000, -64, 1000, 1127, 63, 1127)
    took = time.time() - t0
    assert got == ["build-saving", "build-saved"], got
    last = c.test("state", "build-last")
    m = c.run("tick query", expect=r"P50: ([\d.]+)ms.*P95: ([\d.]+)ms.*P99: ([\d.]+)ms")
    REPORT["biggest"] = {**last, "wall_s": round(took, 2), "tick_p50_p95_p99_ms": [float(v) for v in m.groups()]}
    (meta, _, _), = shelf(ANN)
    assert meta["blocks"] == 128 ** 3 and meta["size"] == [128, 128, 128]
    assert last["chunks"] == 81 and last["worstTickMs"] < 10, last


def test_without_plots_the_command_does_not_exist(s, players):
    c = s.console
    assert "build" in c.test("tree", ANN[1])["commands"]
    c.test("state", "build-plot", "off")
    time.sleep(0.5)
    assert "build" not in c.test("tree", ANN[1])["commands"]
    mark = c.mark
    run(s, ANN, "build save x")
    assert said(s, mark, ANN) == []
