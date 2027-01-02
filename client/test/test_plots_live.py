"""The plot server, live (docs/PLOTWORLD-PLAN.md § 6): the real Paper with the real smp-polish and the pinned FAWE behind the
real Velocity, set up from docker-compose.yml and plots/. The players are bare protocol clients that send what a real client
sends for a command, a click or a block, so nothing here goes through a side door. Two of them try to copy and to grief.

After everything a player must not be able to do, the neighbour's plot and the roads are compared block for block.
"""
from __future__ import annotations

import json
import math
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

import pytest

import stack as stack_mod
from mcclient import McClient
from plotstack import G, PlotStack

SMP = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(SMP / "gateway"))
from smpgate import schematics  # noqa: E402

ANN, BEN = "annbuilds", "benbuilds"
IDS = {ANN: "111111111111111111", BEN: "222222222222222222"}
A = (0, 0, 127, 127)              # Ann's plot: the first one, x1 z1 x2 z2
B = (144, 0, 271, 127)            # Ben's: across one road to the east
REPORT: dict = {}


@pytest.fixture(scope="module")
def s():
    st = PlotStack(Path("."))
    st.start()
    # grass under a block turns to dirt and back within seconds: no random ticks, so that "exactly as before" can be asked
    st.console.run("gamerule random_tick_speed 0", expect="random_tick_speed is now set to 0")
    try:
        for n, uid in IDS.items():
            st.ctl("on", uid, n)
        yield st
    finally:
        st.stop()
        st.procs["plots"].stop("stop")
        (stack_mod.STACK / "plots-live.json").write_text(json.dumps(REPORT, indent=1))
        print("\nPLOTS LIVE " + json.dumps(REPORT, indent=1))


@pytest.fixture(scope="module")
def who(s):
    cs = {ANN: s.join(ANN)}
    cs[BEN] = s.join(BEN)
    yield cs
    for c in cs.values():
        c.close()


# ---------------------------------------------------------------- helpers
def wait(cond, timeout=20.0, what="it"):
    end = time.time() + timeout
    while time.time() < end:
        got = cond()
        if got:
            return got
        time.sleep(0.05)
    raise AssertionError(f"waited {timeout} s for {what}")


def desk(s, name) -> dict:
    return s.console.test("state", "plot-desk", name)


def idle(s, name, timeout=60):
    return wait(lambda: not (d := desk(s, name))["busy"] and d, timeout, f"{name}'s edit")


def msgs(s, since, name) -> list[dict]:
    return [m for m in s.console.logs("SMPMSG", since) if m["to"] == name and m["key"].startswith("plot-") and not m["key"].startswith("plot-enter")]


def typed(s, c: McClient, line: str, timeout=30) -> str:
    """Types a command; the key of the message that answers it (the last one, once nothing runs any more)."""
    mark = s.console.mark
    c.command(line)
    wait(lambda: msgs(s, mark, c.name), timeout, f"an answer to {line}")
    idle(s, c.name)
    time.sleep(0.1)
    return msgs(s, mark, c.name)[-1]["key"]


def edits(s, since, name) -> list[dict]:
    return [e for e in s.console.logs("SMPPLOT", since) if e["player"] == name]


def tp(s, c: McClient, x, y, z, yaw=0.0, pitch=0.0):
    c.pos = None
    s.console.run(f"tp {c.name} {x} {y} {z} {yaw} {pitch}")
    assert not c.closed, f"{c.name} is gone: {c.kicked}"
    wait(lambda: c.pos and abs(c.pos[0] - x) < 1 and abs(c.pos[2] - z) < 1, 10, "the teleport")
    time.sleep(0.15)


def give(s, c: McClient, item, slot=0):
    s.console.run(f"item replace entity {c.name} hotbar.{slot} with {item}")
    c.hold(slot)
    time.sleep(0.15)


def digest(s, x1, z1, x2, z2, y1=-64, y2=319) -> str:
    d = s.console.test("state", "plot-digest", x1, y1, z1, x2, y2, z2)
    return f"{d['hash']}/{d['blocks']} " + " ".join(f"{k}={n}" for k, n in d["kinds"].items())


def settled(s, timeout=20):
    """Waits until nothing in Ann's plot flows any more: the same for two seconds."""
    last, since = digest(s, *A), time.time()
    end = time.time() + timeout
    while time.time() - since < 2:
        assert time.time() < end, "her plot never comes to rest"
        time.sleep(0.4)
        now = digest(s, *A)
        if now != last:
            last, since = now, time.time()


def blocks(s, x1, y1, z1, x2, y2, z2) -> int:
    return s.console.test("state", "plot-digest", x1, y1, z1, x2, y2, z2)["blocks"]


def at(s, x, y, z) -> str:
    return s.console.block(x, y, z, world="plots")["data"].removeprefix("minecraft:")


def around(s) -> dict[str, str]:
    """Everything round Ann's plot that nobody but its owner may change: the four roads and Ben's plot."""
    return {"east road": digest(s, 128, -16, 143, 143), "west road": digest(s, -16, -16, -1, 143),
            "south road": digest(s, 0, 128, 127, 143), "north road": digest(s, 0, -16, 127, -1), "Ben's": digest(s, *B)}


def things(s, kind=None) -> list[dict]:
    return [t for t in s.console.test("state", "plot-things")["things"] if kind is None or t["type"] == kind]


def friend(s, who, yes: bool):
    has = BEN in next(p for p in s.console.test("state", "plots")["plots"] if p["owner"] == ANN)["friends"]
    if has != yes:
        assert typed(s, who[ANN], f"/plot {'add' if yes else 'remove'} {BEN}") == f"plot-{'add' if yes else 'remove'}-done"


def box(s, c, x1, y1, z1, x2, y2, z2):
    c.command(f"//pos1 {x1},{y1},{z1}")
    c.command(f"//pos2 {x2},{y2},{z2}")
    want = [min(x1, x2), min(y1, y2), min(z1, z2), max(x1, x2), max(y1, y2), max(z1, z2)]
    wait(lambda: desk(s, c.name)["box"] == want, 5, f"the marked box {want}")


@pytest.fixture(autouse=True)
def fresh(s, who):
    """Both on their own plots, not friends, no minute budget used up, nothing masked, marked or lying about."""
    friend(s, who, False)
    s.console.clock(61)
    s.console.run("kill @e[type=!player]")
    for c, p in ((who[ANN], A), (who[BEN], B)):
        s.console.run(f"clear {c.name}")
        s.console.run(f"gamemode creative {c.name}")
        c.command("//mask")
        c.command("//desel")
        tp(s, c, p[0] + 64.5, G + 1, 64.5)
    yield


# ---------------------------------------------------------------- arriving, plots, friends
def test_everyone_gets_a_plot_on_arrival(s, who):
    st = s.console.test("state", "plots")
    assert st["world"] == "plots" and not st["broken"]
    assert [(p["x"], p["z"], p["owner"], p["friends"]) for p in st["plots"]] == [(0, 0, ANN, []), (1, 0, BEN, [])]
    keys = [m["key"] for m in s.console.logs("SMPMSG") if m["to"] == ANN]
    assert "plot-welcome" in keys
    assert s.console.player(ANN)["gamemode"].lower() == "creative"
    assert "view distance" not in "".join(s.procs["plots"].lines[-2000:]).split("Done (")[-1], "the smp's rising view distance stays off"
    # the ground: grass on plots, paved roads with a kerb, one chunk wide
    assert at(s, 0, G, 0).startswith("grass_block") and at(s, 127, G, 127).startswith("grass_block")
    assert at(s, 128, G, 64) == at(s, 143, G, 64) == "polished_deepslate" and at(s, 135, G, 64).startswith("deepslate_tiles")
    assert at(s, 144, G, 64).startswith("grass_block") and at(s, 64, G, -1) == "polished_deepslate"
    assert at(s, 5, -64, 5) == "bedrock" and at(s, 5, G + 1, 5) == "air"


def test_the_world_has_nothing_of_the_season(s, who):
    props = dict(l.split("=", 1) for l in (s.folder / "server.properties").read_text().splitlines() if "=" in l)
    assert props["level-seed"] == "0" and props["generate-structures"] == "false"
    env = __import__("plotstack").compose_env()
    assert not [k for k in env if "SEED" in k and k != "SEED"]
    assert not (s.folder / "plots_nether").exists() and not (s.folder / "world").exists()


def test_the_second_plot_and_no_third(s, who):
    b = who[BEN]
    assert typed(s, b, "/plot home 2") == "plot-no-second"
    assert typed(s, b, "/plot claim") == "plot-claimed"
    mine = [(p["x"], p["z"]) for p in s.console.test("state", "plots")["plots"] if p["owner"] == BEN]
    assert len(mine) == 2 and mine[0] == (1, 0)
    assert typed(s, b, "/plot claim") == "plot-enough"
    x, z = mine[1][0] * 144, mine[1][1] * 144
    wait(lambda: x <= b.pos[0] <= x + 127 and z <= b.pos[2] <= z + 127, 10, "standing on the second plot")
    b.command("/plot home")
    wait(lambda: 144 <= b.pos[0] <= 271 and 0 <= b.pos[2] <= 127, 10, "home")
    b.command("/plot home 2")
    wait(lambda: x <= b.pos[0] <= x + 127 and z <= b.pos[2] <= z + 127, 10, "home 2")


def test_visiting_and_friends(s, who):
    a, b = who[ANN], who[BEN]
    b.command(f"/plot visit {ANN}")
    wait(lambda: 0 <= b.pos[0] <= 127, 10, "the visit")
    assert typed(s, b, "/plot visit nobodyever") == "plot-nobody"
    assert typed(s, b, f"/plot visit {ANN} 2") == "plot-visit-no-second"
    assert typed(s, a, f"/plot add {ANN}") == "plot-add-yourself"
    assert typed(s, a, "/plot add nobodyever") == "plot-nobody"
    assert typed(s, a, f"/plot add {BEN.upper()}") == "plot-add-done"
    assert typed(s, a, f"/plot add {BEN}") == "plot-add-already"
    assert typed(s, a, f"/plot remove {BEN}") == "plot-remove-done"
    assert typed(s, a, f"/plot remove {BEN}") == "plot-remove-not-added"


# ---------------------------------------------------------------- WorldEdit on your own plot
def test_the_wand_marks_a_box_and_breaks_nothing(s, who):
    a = who[ANN]
    assert typed(s, a, "//wand") == "plot-we-wand"
    give(s, a, "wooden_axe")
    before = digest(s, *A)
    tp(s, a, 10.5, G + 1, 10.5)
    a.dig(10, G, 12)
    a.use_on(13, G, 14)
    wait(lambda: desk(s, ANN)["box"] == [10, G, 12, 13, G, 14], 5, "the wand's box")
    assert digest(s, *A) == before


@pytest.mark.parametrize("line, want", [
    ("//set stone", 5 * 5 * 5),
    ("//walls oak_planks", 5 * 4 * 4),
    ("//faces oak_planks", 125 - 27),
    ("//set 50%stone,50%dirt", 125),
    ("//set oak_stairs[facing=west,half=top]", 125),
])
def test_filling_a_box(s, who, line, want):
    a = who[ANN]
    before = digest(s, *A)
    box(s, a, 20, G + 1, 20, 24, G + 5, 24)
    mark = s.console.mark
    assert typed(s, a, line) == "plot-we-done"
    e, = edits(s, mark, ANN)
    assert e["changed"] == want == blocks(s, 20, G + 1, 20, 24, G + 5, 24)
    assert typed(s, a, "//undo") == "plot-we-undone"
    assert digest(s, *A) == before
    assert typed(s, a, "//redo") == "plot-we-redone"
    assert blocks(s, 20, G + 1, 20, 24, G + 5, 24) == want
    assert typed(s, a, "//undo") == "plot-we-undone"
    assert digest(s, *A) == before


def test_every_other_edit_works_and_comes_back(s, who):
    """Each command does its job inside the plot, touches nothing outside, and //undo restores the plot exactly."""
    a = who[ANN]
    out = around(s)
    tp(s, a, 40.5, G + 1, 40.5)
    base = digest(s, *A)
    box(s, a, 30, G + 1, 30, 34, G + 3, 34)
    assert typed(s, a, "//set stone") == "plot-we-done"
    start = digest(s, *A)

    def one(line, check, answer="plot-we-done"):
        got = typed(s, a, line)
        assert got == answer, (line, got)
        assert check(), line
        assert typed(s, a, "//undo") == "plot-we-undone", line
        assert digest(s, *A) == start, f"{line}: undo did not restore the plot"

    one("//replace stone glass", lambda: at(s, 32, G + 2, 32) == "glass")
    one("//hollow", lambda: at(s, 32, G + 2, 32) == "air" and at(s, 30, G + 2, 30) == "stone")
    one("//overlay gold_block", lambda: at(s, 32, G + 4, 32) == "gold_block")
    one("//move 5 up", lambda: at(s, 32, G + 1, 32) == "air" and at(s, 32, G + 6, 32) == "stone")
    one("//stack 3 east", lambda: at(s, 49, G + 1, 32) == "stone" and at(s, 50, G + 1, 32) == "air")
    one("//cut", lambda: at(s, 32, G + 2, 32) == "air", "plot-we-copied")
    assert typed(s, a, "//copy") == "plot-we-copied"
    assert typed(s, a, "//rotate 90") == "plot-we-turned"
    assert typed(s, a, "//flip") == "plot-we-turned"
    one("//paste", lambda: digest(s, *A) != start)
    tp(s, a, 60.5, G + 1, 60.5)
    one("//sphere glass 4", lambda: at(s, 60, G + 3, 60) == "glass")
    one("//hsphere glass 4", lambda: at(s, 60, G + 5, 60) == "glass" and at(s, 60, G + 3, 60) == "air")
    one("//cyl glass 4 3", lambda: at(s, 62, G + 3, 60) == "glass" and at(s, 62, G + 4, 60) == "air")
    one("//hcyl glass 4 3", lambda: at(s, 60, G + 2, 60) == "air" and at(s, 64, G + 2, 60) == "glass")
    one("//pyramid glass 4", lambda: at(s, 60, G + 4, 60) == "glass")
    one("//hpyramid glass 4", lambda: at(s, 60, G + 4, 60) == "glass" and at(s, 60, G + 1, 60) == "air")
    box(s, a, 28, G + 1, 28, 36, G + 8, 36)
    one("//smooth 2", lambda: digest(s, *A) != start)
    assert typed(s, a, "//undo") == "plot-we-undone"
    assert digest(s, *A) == base
    assert around(s) == out


def test_the_clipboard_turns_the_way_the_player_expects(s, who):
    """A quarter turn clockwise: what stood east of you stands south; stairs turn with it."""
    a = who[ANN]
    tp(s, a, 70.5, G + 1, 70.5)
    s.console.run(f"setblock 73 {G + 1} 70 oak_stairs[facing=east]")
    box(s, a, 70, G + 1, 70, 73, G + 1, 70)
    assert typed(s, a, "//copy") == "plot-we-copied"
    assert typed(s, a, "//rotate 90") == "plot-we-turned"
    assert typed(s, a, "//paste -a") == "plot-we-done"
    assert at(s, 70, G + 1, 73).startswith("oak_stairs[facing=south")
    s.console.run(f"fill 60 {G + 1} 60 80 {G + 1} 80 air")


def test_resizing_the_box(s, who):
    a = who[ANN]
    box(s, a, 10, G + 1, 10, 14, G + 1, 14)
    assert typed(s, a, "//expand 5 up") == "plot-we-size" and desk(s, ANN)["box"] == [10, G + 1, 10, 14, G + 6, 14]
    assert typed(s, a, "//contract 2 up") == "plot-we-size" and desk(s, ANN)["box"][1] == G + 3
    assert typed(s, a, "//shift 3 east") == "plot-we-size" and desk(s, ANN)["box"][0] == 13
    assert typed(s, a, "//expand vert") == "plot-we-size" and desk(s, ANN)["box"][1::3] == [-64, 319]
    assert typed(s, a, "//expand 200 east") == "plot-we-edge" and desk(s, ANN)["box"][3] == 17


def test_the_mask_holds_for_commands_and_brushes(s, who):
    a = who[ANN]
    tp(s, a, 90.5, G + 1, 80.5, yaw=0, pitch=60)
    box(s, a, 88, G - 1, 80, 96, G + 1, 90)
    assert typed(s, a, "//mask dirt") == "plot-we-mask"
    assert typed(s, a, "//set gold_block") == "plot-we-done"
    assert at(s, 90, G - 1, 85) == "gold_block" and at(s, 90, G, 85).startswith("grass_block") and at(s, 90, G + 1, 85) == "air"
    assert typed(s, a, "//undo") == "plot-we-undone"


# ---------------------------------------------------------------- limits
def test_too_big_changes_nothing(s, who):
    a = who[ANN]
    before = digest(s, *A)
    box(s, a, 0, 100, 0, 127, 106, 127)                # 114,688
    assert typed(s, a, "//set stone") == "plot-we-too-big"
    assert digest(s, *A) == before, "all or nothing"
    assert desk(s, ANN)["undo"] == desk(s, ANN)["undo"] and typed(s, a, "//set nosuchblock") == "plot-we-block"


def test_half_a_million_blocks_a_minute(s, who):
    a = who[ANN]
    before = digest(s, *A)
    box(s, a, 0, 100, 0, 124, 107, 99)                 # exactly 100,000
    t = time.time()
    for i, b in enumerate(("stone", "dirt", "glass", "gold_block", "sand")):
        assert typed(s, a, f"//set {b}") == "plot-we-done", i
    took = time.time() - t
    assert typed(s, a, "//set stone") == "plot-we-minute"
    REPORT["100,000 blocks, five edits (s)"] = round(took, 2)
    REPORT["ticks during them (ms)"] = s.console.test("state", "plot-ticks")
    assert typed(s, a, "//undo") == "plot-we-minute", "undo counts too"
    for _ in range(5):
        s.console.clock(61)
        assert typed(s, a, "//undo") == "plot-we-undone"
    assert digest(s, *A) == before


def test_nobody_is_kicked_for_undoing_quickly(s, who):
    """Vanilla kicks after ten commands in a few seconds."""
    a = who[ANN]
    for _ in range(40):
        a.command("//undo")
        a.command("//size")
        time.sleep(0.02)
    time.sleep(1)
    assert not a.closed and a.kicked is None


def test_one_edit_at_a_time(s, who):
    a = who[ANN]
    box(s, a, 0, 100, 0, 124, 107, 99)
    mark = s.console.mark
    a.command("//set stone")
    a.command("//set dirt")
    wait(lambda: edits(s, mark, ANN), 30)
    idle(s, ANN)
    assert "plot-we-busy" in [m["key"] for m in msgs(s, mark, ANN)]
    assert len(edits(s, mark, ANN)) == 1
    s.console.clock(61)
    assert typed(s, a, "//undo") == "plot-we-undone"


def test_a_refused_edit_leaves_nothing_behind_for_the_next_ones(s, who):
    """FAWE keeps failed work in its threads and hands it to whoever's edit comes next there (their blocks then go in, but
    not into their undo). Several refusals, then many edits across chunk borders: every one counted, every undo complete."""
    a = who[ANN]
    before, out = digest(s, *A), around(s)
    for i in range(40):
        box(s, a, 0, 100, 0, 127, 103, 127)                      # 64 chunks: several of them in each of FAWE's threads
        assert typed(s, a, "//set chest") == "plot-we-too-many-tiles"
        assert blocks(s, 0, 90, 0, 127, 120, 127) == 0, f"round {i}: refused, so nothing changed"
        for what, n in (("stone", 128 * 128 * 4), ("dirt", 128 * 128 * 4)):
            s.console.clock(61)
            mark = s.console.mark
            assert typed(s, a, f"//set {what}") == "plot-we-done"
            assert edits(s, mark, ANN)[0]["changed"] == n, (i, what)
            assert typed(s, a, "//undo") == "plot-we-undone"
            assert blocks(s, 0, 90, 0, 127, 120, 127) == 0, f"round {i}, {what}: the undo is complete"
        s.console.clock(61)
    assert digest(s, *A) == before and around(s) == out
    assert not [ln for ln in s.procs["plots"].lines if "plots: undo is missing" in ln or "plots: FAWE wanted" in ln]


def test_chests_and_signs_have_a_limit_and_contents_never_travel(s, who):
    a = who[ANN]
    before = digest(s, *A)
    box(s, a, 0, 100, 0, 20, 105, 20)
    assert typed(s, a, "//set chest") == "plot-we-too-many-tiles"
    assert digest(s, *A) == before
    s.console.run(f'setblock 50 {G + 1} 50 chest{{Items:[{{Slot:0b,id:"minecraft:diamond",count:7}}]}}')
    s.console.run(f'setblock 51 {G + 1} 50 oak_sign{{front_text:{{messages:["hello","","",""]}}}}')
    box(s, a, 50, G + 1, 50, 51, G + 1, 50)
    assert typed(s, a, "//stack 1 south") == "plot-we-done"
    assert at(s, 50, G + 1, 51).startswith("chest")
    assert not s.console.container(50, G + 1, 51, world="plots").get("items"), "a copied chest is empty"
    assert "hello" in s.console.run(f"data get block 51 {G + 1} 51", expect=r"has the following block data: (.*)").group(1)
    # undo of a //set over a full chest gives the things back: they were there before
    box(s, a, 50, G + 1, 50, 50, G + 1, 50)
    assert typed(s, a, "//set air") == "plot-we-done"
    assert typed(s, a, "//undo") == "plot-we-undone"
    assert "diamond" in s.console.run(f"data get block 50 {G + 1} 50", expect=r"has the following block data: (.*)").group(1)
    s.console.run(f"fill 50 {G + 1} 50 51 {G + 1} 51 air")


@pytest.mark.parametrize("line, answer", [
    ("//set tnt", "plot-we-block-off"), ("//set spawner", "plot-we-block-off"), ("//set command_block", "plot-we-block-off"),
    ("//set nether_portal", "plot-we-block-off"), ("//set bedrock", "plot-we-block-off"), ("//set 50%stone,50%tnt", "plot-we-block-off"),
    ("//set #clipboard", "plot-we-block"), ("//set =y", "plot-we-block"), ("//set stone{Items:[]}", "plot-we-block"),
    ("//replace ##wool stone", None), ("//set oak_stairs[facing=purple]", "plot-we-block"),
    ("//set *stone", "plot-we-block"), ("//set $plains", "plot-we-block"), ("//set hand", "plot-we-block"),
])
def test_words_that_are_not_plain_blocks(s, who, line, answer):
    a = who[ANN]
    before = digest(s, *A)
    box(s, a, 20, G + 1, 20, 24, G + 5, 24)
    got = typed(s, a, line)
    assert got == answer if answer else got in ("plot-we-block", "plot-we-usage", "plot-we-done", "plot-we-flag"), got
    assert digest(s, *A) == before


# ---------------------------------------------------------------- the neighbour tries
def reach(s, c, line):
    mark = s.console.mark
    key = typed(s, c, line)
    done = [e for e in edits(s, mark, c.name) if e["no"] == "null" and e["changed"]]
    return key, done


EDITS = ["//set stone", "//replace grass_block stone", "//walls stone", "//faces stone", "//overlay stone", "//hollow",
         "//smooth", "//move 1 up", "//stack 2 up", "//cut", "//copy"]


@pytest.mark.parametrize("line", EDITS)
def test_a_stranger_changes_and_copies_nothing(s, who, line):
    b = who[BEN]
    tp(s, b, 40.5, G + 1, 40.5)
    before = digest(s, *A)
    box(s, b, 30, G, 30, 40, G + 2, 40)
    key, done = reach(s, b, line)
    assert key in ("plot-we-not-here", "plot-we-copy-not-yours") and not done
    assert digest(s, *A) == before
    assert desk(s, BEN)["clip"] == 0


@pytest.mark.parametrize("line", ["//sphere stone 4", "//cyl stone 4 3", "//pyramid stone 4", "//hsphere stone 3", "//hcyl stone 3", "//hpyramid stone 3"])
def test_shapes_from_a_strangers_plot_and_from_the_road(s, who, line):
    b = who[BEN]
    before, out = digest(s, *A), around(s)
    for x, z in ((40.5, 40.5), (135.5, 60.5), (128.5, 60.5)):
        tp(s, b, x, G + 1, z)
        key, done = reach(s, b, line)
        assert key == "plot-we-not-here" and not done, (x, z, key)
    assert digest(s, *A) == before and around(s) == out


def test_shapes_and_pastes_at_the_edge_stop_there(s, who):
    """Ann builds right at her border: everything past it is left out, on every side and at the corner."""
    a = who[ANN]
    tp(s, a, 60.5, G + 1, 60.5)
    box(s, a, 55, G + 1, 55, 65, G + 4, 65)
    assert typed(s, a, "//set stone") == "plot-we-done"
    assert typed(s, a, "//copy") == "plot-we-copied"
    assert typed(s, a, "//undo") == "plot-we-undone"
    before, out = digest(s, *A), around(s)
    for x, z in ((127.5, 60.5), (0.5, 60.5), (60.5, 0.5), (60.5, 127.5), (127.5, 127.5)):
        tp(s, a, x, G + 1, z)
        for line in ("//sphere stone 6", "//cyl stone 6 4", "//pyramid stone 6", "//paste"):
            assert typed(s, a, line) == "plot-we-done-cut", (x, z, line)
            assert around(s) == out, (x, z, line)
            assert typed(s, a, "//undo") == "plot-we-undone"
            assert digest(s, *A) == before, (x, z, line)


@pytest.mark.parametrize("line", ["//move 5 east", "//move 200 east", "//stack 3 east", "//stack 30 east", "//move 144 east", "//stack 14 east"])
def test_move_and_stack_never_cross_the_border(s, who, line):
    a = who[ANN]
    before, out = digest(s, *A), around(s)
    box(s, a, 118, G, 60, 127, G + 2, 70)
    key, done = reach(s, a, line)
    assert key in ("plot-we-over-edge", "plot-we-number") and not done
    assert digest(s, *A) == before and around(s) == out


def test_a_box_over_the_border_is_no_box(s, who):
    a, b = who[ANN], who[BEN]
    before, out = digest(s, *A), around(s)
    for c, (x1, x2) in ((a, (120, 150)), (b, (100, 150)), (a, (0, 271))):
        c.command(f"//pos1 {x1},{G},10")
        c.command(f"//pos2 {x2},{G},12")
        time.sleep(0.2)
        for line in EDITS:
            key, done = reach(s, c, line)
            assert key in ("plot-we-edge", "plot-we-over-edge") and not done, (line, key)
    assert digest(s, *A) == before and around(s) == out
    assert typed(s, a, f"//pos1 130,{G},10") == "plot-we-edge", "no corner on a road"


def test_brushes_reach_only_where_you_may_build(s, who):
    a, b = who[ANN], who[BEN]
    give(s, b, "diamond_shovel")
    assert typed(s, b, "/brush sphere stone 4") == "plot-we-brush"
    before, out = digest(s, *A), around(s)
    # from his own plot and from hers: aimed at her ground
    for x, z, yaw in ((146.5, 60.5, 90), (120.5, 60.5, 90), (135.5, 60.5, 90)):
        tp(s, b, x, G + 6, z, yaw, 15)
        mark = s.console.mark
        b.use()
        wait(lambda: msgs(s, mark, BEN), 5, "an answer")
        idle(s, BEN)
        assert msgs(s, mark, BEN)[-1]["key"] == "plot-we-not-here"
    assert digest(s, *A) == before and around(s) == out
    # Ann's own at the very edge: cut there
    give(s, a, "diamond_shovel")
    assert typed(s, a, "/brush sphere stone 5") == "plot-we-brush"
    tp(s, a, 127.5, G + 5, 60.5, 0, 90)
    mark = s.console.mark
    a.use()
    e = wait(lambda: edits(s, mark, ANN), 10, "the brush")[0]
    idle(s, ANN)
    assert e["cut"] and e["changed"] > 50 and at(s, 127, G + 3, 60) == "stone"
    assert around(s) == out
    assert typed(s, a, "//undo") == "plot-we-undone"
    assert digest(s, *A) == before


def test_a_friend_builds_but_never_copies_or_saves(s, who):
    a, b = who[ANN], who[BEN]
    friend(s, who, True)
    before = digest(s, *A)
    tp(s, b, 40.5, G + 1, 40.5)
    box(s, b, 30, G + 1, 30, 34, G + 3, 34)
    assert typed(s, b, "//set stone") == "plot-we-done"
    for line in ("//copy", "//cut", "//cut stone"):
        key, done = reach(s, b, line)
        assert key == "plot-we-copy-not-yours" and not done, line
    assert typed(s, b, "//paste") == "plot-we-nothing-copied"
    mark = s.console.mark
    b.command("/build save stolen")
    wait(lambda: [m for m in s.console.logs("SMPMSG", mark) if m["to"] == BEN and m["key"] == "build-not-yours"], 10, "the refusal")
    # moving or stacking it onto his own plot would be a copy too
    for line in ("//move 144 east", "//stack 29 east"):
        key, done = reach(s, b, line)
        assert key in ("plot-we-over-edge", "plot-we-number") and not done, line
    assert typed(s, b, "//undo") == "plot-we-undone"
    assert digest(s, *A) == before
    assert not list((stack_mod.STACK / "schematics").rglob("*.nbt"))


def test_nothing_is_left_after_being_removed(s, who):
    """An old selection, an old brush, an old undo and redo: none of them reaches the plot any more."""
    a, b = who[ANN], who[BEN]
    friend(s, who, True)
    tp(s, b, 40.5, G + 6, 40.5, 0, 60)
    box(s, b, 30, G + 1, 30, 34, G + 3, 34)
    assert typed(s, b, "//set stone") == "plot-we-done"
    assert typed(s, b, "//set glass") == "plot-we-done"
    assert typed(s, b, "//undo") == "plot-we-undone"
    give(s, b, "diamond_shovel")
    assert typed(s, b, "/brush sphere stone 3") == "plot-we-brush"
    friend(s, who, False)
    before = digest(s, *A)
    assert typed(s, b, "//redo") == "plot-we-undo-gone"
    assert typed(s, b, "//undo") == "plot-we-undo-gone"
    assert typed(s, b, "//set air") == "plot-we-not-here"
    mark = s.console.mark
    b.use()
    wait(lambda: msgs(s, mark, BEN), 5, "an answer")
    assert msgs(s, mark, BEN)[-1]["key"] == "plot-we-not-here"
    assert digest(s, *A) == before
    box(s, a, 30, G + 1, 30, 34, G + 3, 34)
    assert typed(s, a, "//set air") == "plot-we-done"


def test_removed_while_the_edit_waits(s, who):
    """The answer that counts is the one when the edit starts to run, not when it was typed."""
    a, b = who[ANN], who[BEN]
    friend(s, who, True)
    box(s, b, 0, 100, 0, 124, 107, 99)
    before = digest(s, *A)
    mark = s.console.mark
    s.console.test("state", "plot-bench", 12)          # every worker is busy for a while, far away
    b.command("//set stone")
    wait(lambda: desk(s, BEN)["busy"], 5, "his edit to wait")
    assert typed(s, a, f"/plot remove {BEN}") == "plot-remove-done"
    assert desk(s, BEN)["busy"] and not edits(s, mark, BEN), "it still waits (else this proves nothing)"
    wait(lambda: edits(s, mark, BEN), 60, "his edit's turn")
    e, = edits(s, mark, BEN)
    assert e["no"] == "plot-we-not-here" and e["changed"] == 0
    wait(lambda: [e for e in s.console.logs("SMPPLOT", mark) if e["event"] == "bench"], 60, "the other edits")
    assert digest(s, *A) == before


# ---------------------------------------------------------------- hidden commands, side doors
def test_faweS_own_commands_do_not_exist_for_players(s, who):
    a = who[ANN]
    there = set(s.console.test("state", "plot-labels")["all"])
    theirs = {"/regen", "/calculate", "/generate", "/forest", "/world", "/limit", "/schematic", "schematic", "butcher", "clearhistory", "brush"} & there
    assert len(theirs) >= 8, f"FAWE did register its commands (else this proves nothing): {sorted(there)}"
    tree = set(s.console.test("tree", ANN)["commands"])
    REPORT["what a player can type"] = sorted(tree)
    vanilla = {"?", "help", "me", "msg", "teammsg", "tell", "tm", "trigger", "w"}
    assert tree - vanilla == {
        "plot", "build", "brush", "/wand", "/pos1", "/pos2", "/hpos1", "/hpos2", "/desel", "/size", "/expand", "/contract", "/shift",
        "/set", "/replace", "/walls", "/faces", "/overlay", "/hollow", "/smooth", "/move", "/stack", "/copy", "/cut", "/paste",
        "/rotate", "/flip", "/undo", "/redo", "/mask", "/cyl", "/hcyl", "/sphere", "/hsphere", "/pyramid", "/hpyramid"}, sorted(tree)
    for l in tree:
        assert a.has_word(l), f"/{l} reaches the client"
    for l in ("/regen", "/calculate", "schematic", "butcher", "fastasyncworldedit", "worldedit", "fawe", "smppolish", "plugins", "version"):
        assert not a.has_word(l), l
    for l in ("plot", "build", "/set", "/wand", "brush"):
        assert a.has_word(l)
    before = digest(s, *A)
    box(s, a, 20, G + 1, 20, 24, G + 5, 24)
    out = around(s)
    lines = ["/we", "/worldedit version", "/fawe debugpaste", "//schem list", "//schematic save x", "/schem load x", "//regen", "//generate stone 1",
             "//g stone 1", "//calc 1+1", "//eval 1", "//deform y+=1", "/tool tree", "/tree", "/sp single", "//brush sphere stone", "//snow 50",
             "/snow 50", "//drain 50", "/ex 50", "/butcher", "/remove all 50", "/cs x.js", "//limit -1", "//gmask", "//fast", "//perf", "/up 5",
             "/thru", "/jumpto", "/ascend", "/unstuck", "//setbiome desert", "//forest", "//flora", "//line stone", "//curve stone",
             "/fastasyncworldedit:/set stone", "/worldedit:/set stone", "/fastasyncworldedit:worldedit", "/smppolish:/set stone",
             "/chunkinfo", "/delchunks", "/restore", "//world world", "//lazycopy", "//download", "/searchitem stone", "//hand", "/biomeinfo"]
    mark = s.console.mark
    for line in lines:
        a.command(line)
        time.sleep(0.05 if line.startswith("//") else 1.05)     # (vanilla kicks for more than about one a second)
    time.sleep(2)
    assert not a.closed, a.kicked
    idle(s, ANN)
    assert digest(s, *A) == before and around(s) == out
    said = [m["plain"] for m in msgs(s, mark, ANN) if m["key"] in ("plot-unknown", "plot-we-unknown")]
    assert len(said) == len(lines), f"every one of them refused by us, none got as far as FAWE: {said}"
    chat = b"".join(e[2] for e in a.since(0, "chat"))
    for w in (b"WorldEdit version", b"FastAsyncWorldEdit", b"commons.message", b"worldedit."):
        assert w not in chat, chat[max(0, chat.index(w) - 300):chat.index(w) + 300]


def test_tab_offers_ours(s, who):
    a = who[ANN]
    assert "stone" in a.suggest("//set sto") and "tnt" not in a.suggest("//set tn")
    assert set(a.suggest("/plot ")) == {"home", "claim", "visit", "add", "remove", "clear"}
    assert BEN in a.suggest("/plot visit b")


# ---------------------------------------------------------------- griefing by hand
def hands(s, c, x, y, z):
    """Everything two hands can do to the block at x y z."""
    c.dig(x, y, z)
    for item in ("stone", "water_bucket", "lava_bucket", "flint_and_steel", "bone_meal", "oak_boat", "minecart", "armor_stand", "item_frame",
                 "painting", "pig_spawn_egg", "wooden_hoe", "iron_shovel", "red_bed", "oak_door", "ender_pearl", "snowball", "wind_charge",
                 "end_crystal", "bucket", "sponge", "oak_sign", "firework_rocket", "honeycomb", "iron_axe", "brush", "lead"):
        give(s, c, item)
        for face in (1, 4, 5):
            c.use_on(x, y, z, face)
        c.use()
    time.sleep(0.5)


def test_a_strangers_hands_do_nothing(s, who):
    b = who[BEN]
    y = G + 1
    t0 = time.time()
    s.console.run(f"setblock 126 {y} 60 oak_door[half=lower]")
    s.console.run(f"setblock 126 {y + 1} 60 oak_door[half=upper]")
    s.console.run(f"setblock 126 {y} 62 lever[face=floor]")
    s.console.run(f"setblock 126 {y} 63 chest")
    s.console.run(f"setblock 126 {y} 64 decorated_pot")
    s.console.run(f"setblock 126 {y} 65 composter")
    s.console.run(f"setblock 126 {y} 66 cake")
    s.console.run(f"setblock 126 {y} 67 flower_pot")
    s.console.run(f"setblock 126 {y} 68 oak_sapling")
    s.console.run(f"fill 125 {y} 73 127 {y} 75 glass")
    s.console.run(f"setblock 126 {y} 74 water")            # (walled in: it would wash the others away)
    s.console.run(f"summon armor_stand 125.5 {y} 61.5")
    s.console.run(f'summon item_frame 125.5 {y} 63.5 {{Facing:1b,Item:{{id:"minecraft:diamond"}}}}')
    settled(s)                                             # (the water runs for a few seconds)
    before, out, ents = digest(s, *A), around(s), sorted(t["type"] for t in things(s))
    assert ents == ["armor_stand", "item_frame"], ents
    tp(s, b, 128.5, y, 60.5, 90, 40)                       # on the road, an arm's length away
    time.sleep(1)
    hers = {e[2] for e in b.since(t0, "add") if e[3] != "player"}
    assert len(hers) == 2, "he sees her armour stand and her frame"
    for z in (60, 62, 63, 64, 65, 66, 67, 68, 74):
        tp(s, b, 128.5, y, z + 0.5, 90, 40)
        hands(s, b, 126, y, z)
    hands(s, b, 127, G, 65)                                # her ground
    for x in (128, 130):
        hands(s, b, x, G, 69)                              # the road belongs to nobody
    for c in hers:
        b.attack(c)
        b.interact(c)
    time.sleep(1)
    assert digest(s, *A) == before
    assert around(s) == out
    assert sorted(t["type"] for t in things(s)) == ents, things(s)
    s.console.run(f"fill 125 {y} 60 127 {y + 2} 75 air")


def test_ann_can_do_all_that_at_home(s, who):
    """The other side of it: the guard doesn't get in the owner's way."""
    a = who[ANN]
    tp(s, a, 60.5, G + 1, 60.5, 0, 40)
    give(s, a, "stone")
    a.use_on(60, G, 63)
    wait(lambda: at(s, 60, G + 1, 63) == "stone", 5, "the placed block")
    a.dig(60, G + 1, 63)
    wait(lambda: at(s, 60, G + 1, 63) == "air", 5, "the broken block")
    give(s, a, "oak_door")
    a.use_on(60, G, 63)
    wait(lambda: at(s, 60, G + 1, 63).startswith("oak_door"), 5, "the door")
    a.use_on(60, G + 1, 63, 4)
    wait(lambda: "open=true" in at(s, 60, G + 1, 63), 5, "the open door")
    a.dig(60, G + 1, 63)
    give(s, a, "armor_stand")
    a.use_on(62, G, 62)
    wait(lambda: things(s, "armor_stand"), 5, "the armour stand")


# ---------------------------------------------------------------- what moves by itself
def test_nothing_flows_or_gets_pushed_over_the_border(s, who):
    y = G + 1
    before, out = digest(s, *A), around(s)
    run = s.console.run
    run(f"setblock 127 {y} 20 water")
    run(f"setblock 127 {y} 26 lava")
    run(f"setblock 126 {y} 30 piston[facing=east]")
    run(f"setblock 127 {y} 30 stone")
    run(f"setblock 127 {y} 32 piston[facing=east]")
    run(f"setblock 125 {y} 34 piston[facing=up]")
    run(f"setblock 126 {y} 36 sticky_piston[facing=east]")
    run(f"setblock 125 {y} 38 sticky_piston[facing=east]")
    run(f"setblock 126 {y} 38 slime_block")
    run(f"setblock 127 {y} 38 slime_block")
    for z, x in ((30, 125), (32, 126), (36, 125), (38, 124)):
        run(f"setblock {x} {y} {z} redstone_block")
    time.sleep(2)
    for z, x in ((36, 125), (38, 124)):
        run(f"setblock {x} {y} {z} air")
    time.sleep(3)
    assert at(s, 125, y, 20).startswith("water"), "it does flow at home"
    assert around(s) == out
    run(f"fill 118 {y} 14 127 {y + 3} 45 air")
    time.sleep(1)
    run(f"fill 118 {y} 14 127 {y + 3} 45 air")
    assert around(s) == out and digest(s, *A) == before


def test_dispensers_and_flying_things(s, who):
    y = G + 1
    before, out = digest(s, *A), around(s)
    run = s.console.run
    for i, item in enumerate(("water_bucket", "lava_bucket", "arrow", "oak_boat", "minecart", "fire_charge", "bone_meal", "pig_spawn_egg", "snowball", "wind_charge")):
        run(f'setblock 127 {y} {50 + 2 * i} dispenser[facing=east]{{Items:[{{Slot:0b,id:"minecraft:{item}",count:1}}]}}')
        run(f'setblock 120 {y} {50 + 2 * i} dispenser[facing=east]{{Items:[{{Slot:0b,id:"minecraft:{item}",count:1}}]}}')
        run(f"setblock 126 {y} {50 + 2 * i} redstone_block")
        run(f"setblock 119 {y} {50 + 2 * i} redstone_block")
    for kind in ("oak_boat", "minecart", "item_display", "snowball", "arrow", "tnt", "pig", "armor_stand"):
        run(f"summon {kind} 126.5 {y + 6} 100.5 {{Motion:[1.2d,0.3d,0.0d]}}")
    run(f'summon item 126.5 {y + 6} 100.5 {{Motion:[1.0d,0.3d,0.0d],Item:{{id:"minecraft:stone"}}}}')
    run(f'summon falling_block 126.5 {y + 6} 102.5 {{Motion:[0.8d,0.2d,0.0d],BlockState:{{Name:"minecraft:sand"}},Time:1}}')
    end, seen = time.time() + 5, set()
    while time.time() < end:
        seen |= {t["plot"] for t in things(s)}
        time.sleep(0.05)
    assert seen <= {"0,0", ""} and all(t["plot"] == "0,0" for t in things(s)), things(s)
    REPORT["seen on the road for a tick"] = "" in seen
    assert around(s) == out
    run("kill @e[type=!player]")
    run(f"fill 110 {y} 48 127 {y + 6} 72 air")
    time.sleep(1)
    run(f"fill 110 {y} 48 127 {y + 6} 72 air")
    run(f"fill 110 {y} 98 127 {y + 6} 104 air")
    run(f"fill 110 {G} 48 127 {G} 104 grass_block")
    assert around(s) == out and digest(s, *A) == before


def test_trees_and_plants_stop_at_the_border(s, who):
    a = who[ANN]
    y = G + 1
    out = around(s)
    for x in (126, 127):
        for z in (80, 81):
            s.console.run(f"setblock {x} {y} {z} dark_oak_sapling")
    tp(s, a, 124.5, y, 80.5, -90, 20)
    give(s, a, "bone_meal 64")
    for _ in range(40):
        a.use_on(126, y, 80)
        time.sleep(0.05)
        if "log" in at(s, 126, y, 80):
            break
    assert "log" in at(s, 126, y, 80), "the tree grew"
    for i in range(4):                                     # flowers and grass right at the edge
        a.use_on(127, G, 84 + i)
    time.sleep(1)
    assert around(s) == out
    box(s, a, 110, y, 70, 127, y + 25, 95)
    assert typed(s, a, "//set air") == "plot-we-done"


def test_shooting_and_throwing_from_your_own_plot(s, who):
    b = who[BEN]
    s.console.run(f"setblock 126 {G + 1} 60 decorated_pot")
    s.console.run(f"setblock 126 {G + 1} 61 target")
    before, out = digest(s, *A), around(s)
    tp(s, b, 145.5, G + 1, 60.5, 90, -8)
    for item in ("snowball", "egg", "wind_charge", "ender_pearl", "splash_potion", "experience_bottle"):
        give(s, b, item)
        b.use()
        time.sleep(0.2)
    end = time.time() + 3
    while time.time() < end:
        assert not [t for t in things(s) if t["plot"] == "0,0"], "nothing of his gets over there"
        time.sleep(0.05)
    assert digest(s, *A) == before and around(s) == out
    assert b.pos[0] > 143, "no pearl either"
    s.console.run(f"fill 126 {G + 1} 60 126 {G + 1} 61 air")


# ---------------------------------------------------------------- lag
def ticks(s) -> dict:
    return s.console.test("state", "plot-ticks")


def bulk(s, lines: list[str]):
    """Many console commands without waiting for each one's answer; back when the last one ran."""
    p = s.procs["plots"].p
    for ln in lines:
        p.stdin.write(ln + "\n")
    p.stdin.flush()
    s.console.test("state", "plot-ticks")


def test_ten_players_at_the_edit_limit_at_once(s, who):
    """Again and again, all ten in the same moment. FAWE mixes edits up that overlap (FaweEngine.ONE): every block of every
    edit and every undo is checked, and so is the ground between and around them."""
    crowd = [who[ANN], who[BEN]]
    more = [s.join(f"builder{i}") for i in range(8)]
    kinds = ["glass", "oak_planks", "bricks", "white_wool", "sea_lantern", "stone", "cobblestone", "gold_block", "clay", "blue_ice"]
    rounds = []
    try:
        crowd += more
        cells = {p["owner"]: (144 * p["x"], 144 * p["z"]) for p in reversed(s.console.test("state", "plots")["plots"])}
        xs, zs = zip(*(cells[c.name] for c in crowd))
        everything = (min(xs) - 16, min(zs) - 16, max(xs) + 143, max(zs) + 143)
        for c in crowd:
            x, z = cells[c.name]
            tp(s, c, x + 64.5, G + 1, z + 64.5)
            box(s, c, x, 100, z, x + 124, 107, z + 99)            # 125 x 8 x 100: exactly 100,000
        time.sleep(6)
        empty, quiet = digest(s, *everything, 48, 130), ticks(s)

        def seen(c):
            x, z = cells[c.name]
            d = s.console.test("state", "plot-digest", x - 16, 90, z - 16, x + 143, 120, z + 143)
            return d["kinds"]

        def all_done(mark, event):
            return wait(lambda: len(got := [e for e in s.console.logs("SMPPLOT", mark) if e["event"] == event]) == 10 and got, 90, f"ten {event}s")

        for n in range(6):
            s.console.clock(61)                                    # a new minute's budget
            # every other round a pattern instead of one block: FAWE goes another way there
            want = {c.name: kinds[(i + n) % 10] for i, c in enumerate(crowd)}
            mark, t0 = s.console.mark, time.time()
            for c in crowd:
                c.command(f"//set {want[c.name]}" if n % 2 else f"//set 50%{want[c.name]},50%dirt")
            got = {e["player"]: (e["no"], e["changed"]) for e in all_done(mark, "edit")}
            took, busy = time.time() - t0, ticks(s)
            assert got == {c.name: ("null", 100_000) for c in crowd}, n
            for c in crowd:
                k = seen(c)
                assert set(k) <= {want[c.name], "dirt"} and sum(k.values()) == 100_000, (n, c.name, k)
            mark = s.console.mark
            for c in crowd:
                c.command("//undo")
            assert {e["player"]: e["changed"] for e in all_done(mark, "undo")} == {c.name: 100_000 for c in crowd}, n
            back = ticks(s)
            assert digest(s, *everything, 48, 130) == empty, f"round {n}: not everything is as it was"
            rounds.append({"s for ten": round(took, 2), "edits p95": busy["p95"], "edits worst": busy["worst"], "undos p95": back["p95"], "undos worst": back["worst"]})
        REPORT["ten edits of 100,000 at once"] = {"quiet": quiet, "rounds": rounds}
        assert not [c.kicked for c in crowd if c.closed]
        assert max(max(r["edits p95"], r["undos p95"]) for r in rounds) < 50, rounds
        assert not [ln for ln in s.procs["plots"].lines if "Exception" in ln or "plots: undo is missing" in ln or "plots: FAWE wanted" in ln], "nothing went wrong inside FAWE"
    finally:
        for c in more:
            c.close()


def test_a_plot_full_of_entities(s, who):
    """Two more of each kind than a chunk may hold, in each of the plot's 64 chunks."""
    kinds = ("armor_stand", "minecart", "oak_boat")
    bulk(s, [f"summon {k} {cx * 16 + 2 + 1.4 * i} {G + 1 + 3 * n} {cz * 16 + 4 + 4 * n}"
             for cx in range(8) for cz in range(8) for n, k in enumerate(kinds) for i in range(10)])
    time.sleep(6)
    per: dict = {}
    for t in things(s):
        key = (t["type"], math.floor(t["x"] / 16), math.floor(t["z"] / 16))
        per[key] = per.get(key, 0) + 1
    t = ticks(s)
    REPORT["full of entities"] = {"entities": sum(per.values()), **t}
    REPORT["full of entities"]["most in a chunk"] = max(per.values())
    # (8 of a kind where they are put; boats that touch push each other over a chunk's edge, so one more here, one less there)
    each = {k: sum(n for (kind, _, _), n in per.items() if kind == k) for k in kinds}
    assert all(64 * 6 <= n <= 64 * 8 for n in each.values()), each
    assert t["p95"] < 50, t


def test_everything_pushed_into_one_chunk(s, who):
    """The cap counts where things are put. Somebody can still push them together afterwards."""
    for k in ("armor_stand", "minecart", "oak_boat"):
        bulk(s, [f"summon {k} {cx * 16 + 2 + 1.4 * i} {G + 1} {cz * 16 + 8}" for cx in range(8) for cz in range(8) for i in range(8)])
        n = sum(t["type"] == k for t in things(s))
        s.console.run(f"execute as @e[type={k}] run tp @s 72 {G + 1} 72")
        time.sleep(7)
        left = [t for t in things(s) if t["type"] == k]
        here = sum(math.floor(t["x"] / 16) == 4 and math.floor(t["z"] / 16) == 4 for t in left)
        t = ticks(s)
        REPORT[f"{n} x {k} in one chunk"] = {"still there": len(left), "in that chunk": here, **t}
        s.console.run(f"kill @e[type={k}]")
        time.sleep(1)
    slow = {k: v for k, v in REPORT.items() if "in one chunk" in k and v["p95"] >= 50}
    assert not slow, {k: v for k, v in REPORT.items() if "in one chunk" in k}


def test_redstone_clocks_everywhere_are_held_to_the_budget(s, who):
    """28 clocks in every one of the plot's 64 chunks, and one chunk with 120: that one is far over the budget."""
    y = G + 1
    before, mark = digest(s, *A), s.console.mark
    spots = [(cx, cz, 2 + 6 * i, 2 * n, 1 + 2 * j) for cx in range(8) for cz in range(8) if (cx, cz) != (4, 4)
             for i in range(2) for n in range(2) for j in range(7)]
    spots += [(4, 4, 3 * i, 2 * n, 2 * j) for i in range(5) for n in range(3) for j in range(8)]
    bulk(s, [f"setblock {cx * 16 + dx + k} {y + dy} {cz * 16 + dz} observer[facing={way}]"
             for cx, cz, dx, dy, dz in spots for k, way in ((0, "east"), (1, "west"))])
    worst = []
    for _ in range(4):
        time.sleep(5)
        worst.append(ticks(s)["p95"])
    paused = [ln.split("chunk ")[1].split(" (")[0] for ln in s.procs["plots"].lines[mark:] if "redstone paused" in ln]
    REPORT[f"{len(spots)} clocks"] = {"p95 each 5 s": worst, "chunks paused": paused}
    for layer in range(0, 5, 2):
        bulk(s, [f"fill 0 {y + layer} {16 * i} 127 {y + layer} {16 * i + 15} air" for i in range(8)])
    time.sleep(1)
    assert "4,4" in paused and max(worst) < 50, REPORT[f"{len(spots)} clocks"]
    assert digest(s, *A) == before


# ---------------------------------------------------------------- clearing, saving, restarting
def test_clearing_a_plot(s, who):
    a, b = who[ANN], who[BEN]
    out = around(s)
    box(s, a, 10, G - 20, 10, 40, G + 20, 40)
    assert typed(s, a, "//set gold_block") == "plot-we-done"
    s.console.run(f"summon armor_stand 60.5 {G + 1} 60.5")
    friend(s, who, True)
    tp(s, b, 50.5, G + 1, 50.5)
    assert typed(s, b, "/plot clear") == typed(s, b, "/plot clear yes") == "plot-clear-not-yours", "a friend can't"
    assert typed(s, a, "/plot clear yes") == "plot-clear-ask", "never without asking"
    s.console.clock(31)
    assert typed(s, a, "/plot clear yes") == "plot-clear-ask", "the question is too old"
    mark, t = s.console.mark, time.time()
    a.command("/plot clear yes")
    wait(lambda: "plot-cleared" in [m["key"] for m in msgs(s, mark, ANN)], 120, "the cleared plot")
    REPORT["clearing a plot (s)"] = round(time.time() - t, 2)
    REPORT["ticks while clearing (ms)"] = s.console.test("state", "plot-ticks")
    assert blocks(s, 0, -64, 0, 127, 319, 127) == 128 * 128 * (G + 65)
    assert at(s, 10, G, 10).startswith("grass_block") and at(s, 10, G - 5, 10) == "stone"
    assert not [t for t in things(s) if t["plot"] == "0,0"]
    assert around(s) == out
    assert typed(s, a, "//undo") == "plot-we-no-undo"


def test_saving_the_marked_box(s, who):
    a = who[ANN]
    box(s, a, 20, G + 1, 20, 24, G + 3, 24)
    assert typed(s, a, "//set oak_planks") == "plot-we-done"
    mark = s.console.mark
    a.command("/build save Hut")
    wait(lambda: [m for m in s.console.logs("SMPMSG", mark) if m["to"] == ANN and m["key"] == "build-saved"], 20, "the saved build")
    f, = (stack_mod.STACK / "schematics" / IDS[ANN]).glob("*.nbt")
    parsed, problem = schematics.parse(f.read_bytes())
    assert problem is None and list(parsed["regions"][0]["size"]) == [5, 3, 5]
    # Ben, on her plot with the same box
    b = who[BEN]
    box(s, b, 20, G + 1, 20, 24, G + 3, 24)
    mark = s.console.mark
    b.command("/build save Mine")
    wait(lambda: [m for m in s.console.logs("SMPMSG", mark) if m["to"] == BEN and m["key"] == "build-not-yours"], 10, "the refusal")
    assert not (stack_mod.STACK / "schematics" / IDS[BEN]).exists()
    assert typed(s, a, "//set air") == "plot-we-done"


def asked(s, since, name) -> int:
    return len([e for e in s.console.logs("SMPBUILD", since) if e["event"] == "ask" and e["player"] == name])


def told(s, since, name, key) -> list[str]:
    return [m["mm"] for m in s.console.logs("SMPMSG", since) if m["to"] == name and m["key"] == key]


def test_the_save_button_and_the_wand_ask_for_a_name(s, who):
    a = who[ANN]
    s.console.clock(11)
    a.command("//desel")
    give(s, a, "wooden_axe")
    tp(s, a, 30.5, G + 1, 30.5)
    a.sneak(True)
    try:
        # nothing marked yet: sneaking changes nothing, the wand marks as ever
        mark = s.console.mark
        a.dig(28, G, 32)
        a.use_on(33, G, 34)
        wait(lambda: desk(s, ANN)["box"] == [28, G, 32, 33, G, 34], 5, "the box")
        line = wait(lambda: told(s, mark, ANN, "build-size"), 5, "the size line")[-1]
        assert "[Save build]" in line, line
        assert asked(s, mark, ANN) == 0
        # both corners there: sneak + use asks, at a block and into the air, and marks nothing
        s.console.clock(2)
        a.use_on(31, G, 31)
        wait(lambda: asked(s, mark, ANN) == 1, 5, "the window, at a block")
        for _ in range(4):                                       # a held button
            a.use()
        time.sleep(0.5)
        assert asked(s, mark, ANN) == 1
        s.console.clock(2)
        a.look(0, -60)
        a.use()
        wait(lambda: asked(s, mark, ANN) == 2, 5, "the window, into the air")
        assert desk(s, ANN)["box"] == [28, G, 32, 33, G, 34]
    finally:
        a.sneak(False)
    # what the window's button does, with a name and without one
    for typed_name, want in (("Small Shed", "Small Shed"), ("", "my build")):
        s.console.clock(11)
        mark = s.console.mark
        s.console.test("state", "build-press", ANN, *([typed_name] if typed_name else []))
        assert want in wait(lambda: told(s, mark, ANN, "build-saved"), 20, "the saved build")[0]


def test_a_box_that_cannot_be_saved_says_so_before_the_name(s, who):
    a, b = who[ANN], who[BEN]
    # across the road, too tall, and somebody else's plot
    for c, corners, why in ((a, ((100, G, 10), (150, G, 20)), "inside one plot you own"), (a, ((1, -60, 1), (3, 250, 3)), "256 blocks on a side"),
                            (a, ((0, -64, 0), (127, 100, 127)), "too big"), (b, ((20, G, 20), (24, G, 24)), "inside one plot you own")):
        mark = s.console.mark
        for n, at_ in enumerate(corners, 1):
            c.command(f"//pos{n} {at_[0]},{at_[1]},{at_[2]}")
        # (two commands sent at once may run in either order: the last line is the one about the whole box)
        wait(lambda: why in (told(s, mark, c.name, "build-size") or [""])[-1], 5, f"the size line with: {why}")
        line = told(s, mark, c.name, "build-size")[-1]
        assert "can't be saved" in line and "[Save build]" not in line, line
        mark = s.console.mark
        c.command("/build save")
        wait(lambda: [m for m in s.console.logs("SMPMSG", mark) if m["to"] == c.name and m["key"].startswith("build-")], 5, "the reason")
        assert asked(s, mark, c.name) == 0
    a.command("//desel")
    b.command("//desel")


def test_plots_survive_a_restart_and_a_damaged_list_stops_everything(s, who):
    a, b = who[ANN], who[BEN]
    friend(s, who, True)
    box(s, a, 20, G + 1, 20, 24, G + 3, 24)
    assert typed(s, a, "//set oak_planks") == "plot-we-done"
    before, plots = digest(s, *A), s.console.test("state", "plots")["plots"]
    for c in (a, b):
        c.close()

    def restart():
        s.procs["plots"].stop("stop")
        s.start_plots()

    restart()
    assert s.console.test("state", "plots")["plots"] == plots
    assert digest(s, *A) == before
    f = s.folder / "plugins" / "SmpPolish" / "plots.json"
    good = f.read_text()
    f.write_text(good[:len(good) // 2])
    restart()
    c = s.join(ANN)
    try:
        wait(lambda: "plot-broken" in [m["key"] for m in msgs(s, 0, ANN)], 10, "the explanation")
        give(s, c, "stone")
        tp(s, c, 60.5, G + 1, 60.5, 0, 40)
        c.use_on(60, G, 62)
        c.dig(60, G, 63)
        box(s, c, 20, G + 1, 20, 24, G + 3, 24)
        assert typed(s, c, "//set air") == "plot-we-not-here"
        time.sleep(0.5)
        assert digest(s, *A) == before
        assert f.read_text() == good[:len(good) // 2], "the damaged file is left for whoever repairs it"
    finally:
        c.close()
    f.write_text(good)
    restart()
    assert s.console.test("state", "plots")["plots"] == plots
    who[ANN], who[BEN] = s.join(ANN), s.join(BEN)


def test_a_backup_put_back_boots_with_everything(s, who):
    """What plots/run.sh packs (its own tar line), checked and unpacked like ./ops.sh plots-restore does."""
    a = who[ANN]
    box(s, a, 30, G + 1, 30, 34, G + 3, 34)
    assert typed(s, a, "//set bricks") == "plot-we-done"
    before, plots = digest(s, *A), s.console.test("state", "plots")["plots"]
    for c in who.values():
        c.close()
    s.procs["plots"].stop("stop")
    file, aside = stack_mod.STACK / "plots-19990101-000000.tar.gz", s.folder.with_name("plots.aside")
    shutil.rmtree(aside, ignore_errors=True)
    left_out = re.findall(r"--exclude='([^']+)'", (SMP / "plots/run.sh").read_text())
    assert "*.jar" in left_out and len(left_out) >= 6
    subprocess.run(["tar", "-C", str(s.folder), "-czf", str(file), *(f"--exclude={x}" for x in left_out), "."], check=True)
    subprocess.run([sys.executable, str(SMP / "tools/plots_backup.py"), "check", str(file)], check=True)
    s.folder.rename(aside)
    s.folder.mkdir()
    try:
        subprocess.run(["tar", "xzf", str(file), "-C", str(s.folder)], check=True)
        for d in ("cache", "libraries", "versions"):              # the container fetches these and the jars again
            shutil.copytree(aside / d, s.folder / d, dirs_exist_ok=True)
        for jar in (aside / "plugins").glob("*.jar"):
            shutil.copy(jar, s.folder / "plugins")
        s.start_plots()
        assert s.console.test("state", "plots")["plots"] == plots and digest(s, *A) == before
    finally:
        shutil.rmtree(aside, ignore_errors=True)
        file.unlink(missing_ok=True)
    who[ANN], who[BEN] = s.join(ANN), s.join(BEN)


def test_it_stops_by_itself_when_empty_and_never_with_somebody_on(s, who):
    for c in who.values():
        c.close()
    s.procs["plots"].stop("stop")
    s.start_plots(SMP_PLOTS_IDLE_MINUTES="10")
    a = s.join(ANN)
    proc = s.procs["plots"].p
    try:
        s.console.clock(3600)
        time.sleep(4)
        assert proc.poll() is None and not a.closed, "an hour with somebody on"
    finally:
        a.close()
    time.sleep(7)                                           # (it looks every five seconds)
    s.console.clock(9 * 60)
    time.sleep(7)
    assert proc.poll() is None, "nine minutes empty"
    s.console.clock(70)
    wait(lambda: proc.poll() is not None, 90, "the server to stop by itself")
    assert proc.returncode == 0
    s.start_plots()
    who[ANN], who[BEN] = s.join(ANN), s.join(BEN)
