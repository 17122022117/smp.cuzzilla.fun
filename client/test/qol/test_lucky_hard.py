"""Lucky blocks, the unkind tests (skeptic pass 2026-12-21): what bored friends do to them.

Server-side paths, so the break goes through the `test break` hook (Player#breakBlock: the real BlockBreakEvent path)
instead of browser mining: a stop or a crash in the middle of the spin, leaving the dimension during it, the traps on
ground that isn't a clean lawn (a hole in the lava ring, valuables in the pit's shaft, the top and the bottom of the
world), a lucky block shift-clicked into a furnace, and the look after a restart.
"""
import signal
import re
import time

import pytest

from qol_fixtures import GROUND, WORLD

X, Z = 4200, 900                 # its own chunks (test_lucky.py uses z=600)
NETHER = f"{WORLD}_nether"
TAGGED = 'yellow_wool[custom_data={PublicBukkitValues:{"smppolish:lucky-block":1b}}]'


@pytest.fixture
def opener(qol):
    p = qol.player("smptester")
    qol.con.test("reset", "lucky")
    qol.scene.clear_inv(p.name)
    qol.con.run(f"effect clear {p.name}")
    qol.con.run(f"effect give {p.name} resistance 600 4 true")
    p.close_any_screen()
    yield p
    qol.con.run("kill @e[type=minecraft:tnt]")
    qol.con.run(f"execute in minecraft:overworld run tp {p.name} {X} {GROUND} {Z - 20}")
    qol.con.test("state", "respawn", p.name)
    qol.con.run(f"gamemode survival {p.name}")
    qol.con.run(f"effect clear {p.name}")
    qol.con.test("reset", "lucky")


def lucky(qol):
    return qol.con.test("state", "lucky")


def around(qol, x, y, z, r=6, who=""):
    return qol.con.test("state", "lucky-around", f"{x} {y} {z} {r} {who}".strip())


def count(qol, x1, y1, z1, x2, y2, z2, match, world=WORLD):
    return qol.con.test("count", world, x1, y1, z1, x2, y2, z2, match)["total"]


def site(qol, i, platform=0):
    """A clean spot for scene i with a registered lucky block; the opener stands 2 west of it, looking at it."""
    bx, bz = X + 32 * i, Z
    qol.scene.clear_area(bx, bz, r=8, h=24 + platform)
    y = GROUND
    if platform:
        qol.scene.fill(bx - 6, GROUND, bz - 4, bx + 2, GROUND + platform - 1, bz + 4, "stone")
        y = GROUND + platform
    qol.con.test("state", "lucky-place", f"{bx} {y} {bz}")
    return bx, y, bz


def stand(qol, p, bx, y, bz):
    qol.scene.tp(p.name, bx - 2 + 0.5, y, bz + 0.5, facing=(bx + 0.5, y + 1.6, bz + 0.5))
    time.sleep(0.4)


def break_it(qol, p, bx, y, bz, pick):
    qol.con.test("state", "lucky-next", pick)
    mark = qol.con.mark
    r = qol.con.test("break", p.name, bx, y, bz)
    assert r["broke"] and r["before"] == "yellow_wool", r
    return mark


def wait_opened(qol, mark, timeout=15):
    deadline = time.time() + timeout
    while time.time() < deadline:
        logs = qol.con.logs("SMPLUCKY", mark)
        done = [l for l in logs if l["event"] == "opened"]
        if done:
            return done[0]
        time.sleep(0.1)
    logs = [l for l in qol.con.logs("SMPLUCKY", mark) if l["event"] != "spin"]
    raise AssertionError(f"never opened: {logs}, owed {lucky(qol)['owed']}, players {[qol.con.player(n) for n in {l['player'] for l in logs}]}")


def open_it(qol, p, bx, y, bz, pick):
    return wait_opened(qol, break_it(qol, p, bx, y, bz, pick))


# ------------------------------------------------------------------ the lava ring "never spreads"

def test_the_lava_ring_stays_put_next_to_a_hole(qol, opener):
    """A ring cell that is a hole (a trench, a stair down, a cave mouth) got no lava itself, but its two neighbours
    counted it as "another ring cell" and were filled: their lava ran into the hole and on down the trench."""
    p = opener
    bx, y, bz = site(qol, 0, platform=6)
    fx, fz = bx - 2, bz
    # a trench under the ring's west side: open at the ring cell (fx-2, fz-1), running west one level lower
    qol.scene.set(fx - 2, y - 1, fz - 1, "air")
    qol.scene.fill(fx - 5, y - 2, fz - 1, fx - 2, y - 2, fz - 1, "air")
    stand(qol, p, bx, y, bz)
    o = open_it(qol, p, bx, y, bz, "lava")
    assert o["detail"] != "failed", o
    time.sleep(8)                                                     # lava moves a block every 1.5 s
    ring = count(qol, fx - 2, y - 1, fz - 2, fx + 2, y - 1, fz + 2, "lava")
    everywhere = count(qol, fx - 7, y - 4, fz - 5, fx + 5, y + 1, fz + 5, "lava")
    assert qol.con.block(fx - 2, y - 1, fz - 1)["type"] == "air", "lava ran into the hole in the ring"
    assert everywhere == ring, f"the lava spread: {everywhere} lava blocks, {ring} of them in the ring"
    assert ring == 12, "the hole and the two cells beside it get none; the rest of the ring (15 - 3) is lava"
    qol.scene.fill(fx - 7, y - 4, fz - 5, fx + 5, y - 1, fz + 5, "stone")


# ------------------------------------------------------------------ the pit and what is built into the floor

def test_the_pit_deletes_what_is_built_into_the_floor(qol, opener):
    """Harsh traps anywhere is the design (owner 12-22): the 3x3x9 shaft deletes whatever is in it, built or not.
    The skeptic pass had made it drop non-ground blocks as items; the owner wants them gone like before."""
    p = opener
    bx, y, bz = site(qol, 1, platform=12)
    fx, fz = bx - 2, bz
    qol.scene.set(fx + 1, y - 3, fz, "dragon_egg")
    qol.scene.set(fx, y - 4, fz + 1, "diamond_block")
    qol.scene.set(fx - 1, y - 2, fz - 1, "gold_block")
    stand(qol, p, bx, y, bz)
    o = open_it(qol, p, bx, y, bz, "pit")
    assert o["detail"] != "failed", o
    time.sleep(2.5)
    got = around(qol, fx, y - 6, fz, r=8, who=p.name)
    have = dict(got["items"])
    for k, v in got["inv"].items():
        have[k] = have.get(k, 0) + v
    for item in ("dragon_egg", "diamond_block", "gold_block"):
        assert item not in have, f"the pit handed a {item} back instead of deleting it: {have}"
    assert qol.con.block(fx + 1, y - 3, fz)["type"] == "air"
    assert qol.con.block(fx, y - 4, fz + 1)["type"] == "air"
    assert qol.con.block(fx - 1, y - 2, fz - 1)["type"] == "air"
    assert count(qol, fx - 1, y - 10, fz - 1, fx + 1, y - 10, fz + 1, "water") == 9
    qol.con.run(f"kill @e[type=item,x={fx - 8},y={y - 14},z={fz - 8},dx=16,dy=20,dz=16]")
    qol.scene.clear_inv(p.name)


# ------------------------------------------------------------------ the opening takes seconds in which things happen (more: test_reel.py)

def test_a_server_stop_during_the_spin_still_pays_out(qol, opener):
    """The block is gone at the break and the loot comes seconds later: a restart in between (the nightly one, an op's
    /stop) ate the block and gave nothing. It is owed, and paid once the opener is back."""
    p = opener
    bx, y, bz = site(qol, 2)
    stand(qol, p, bx, y, bz)
    with qol.override({"lucky-blocks.reel-ticks": 400}):               # a long one: the stop lands inside it for sure
        break_it(qol, p, bx, y, bz, "diamonds")
        time.sleep(0.5)
        assert lucky(qol)["spinning"] == 1
        qol.restart_server()
    wait_opened(qol, 0)                                                # (a new console: everything since the start)
    time.sleep(2)
    assert len([l for l in qol.con.logs("SMPLUCKY", 0) if l["event"] == "opened"]) == 1
    got = around(qol, bx, y, bz, r=6, who=p.name)
    diamonds = got["items"].get("diamond", 0) + got["inv"].get("diamond", 0)
    st = lucky(qol)
    assert qol.con.test("state", "lucky-reel", p.name)["watch"], "the client told the new server that it shows the strip"
    assert 10 <= diamonds <= 16, f"113 iron of lucky block gone for nothing: {got}, {st}"
    assert st["tally"][p.name] == {"opened": 1, "best": "diamonds"}, st["tally"]
    assert got["entities"].get("item_display", 0) == 0, "the spinning block stayed behind"
    qol.con.run(f"kill @e[type=item,x={bx - 8},y={y - 2},z={bz - 8},dx=16,dy=8,dz=16]")
    qol.scene.clear_inv(p.name)


def test_a_crash_never_turns_a_placed_lucky_block_into_wool(qol, opener):
    """lucky.yml is written at once, the world only at the next autosave. A crash after an opening rolls the world
    back to "the block is still there" while lucky.yml already forgot it: plain yellow wool wearing the lucky look,
    which no break ever opens."""
    p = opener
    bx, y, bz = site(qol, 3)
    stand(qol, p, bx, y, bz)
    qol.con.run("save-all flush", expect=r"(?i)saved")
    open_it(qol, p, bx, y, bz, "coal")
    time.sleep(0.5)
    assert not lucky(qol)["blocks"]
    paper = qol.stack.procs["paper"]
    paper.p.send_signal(signal.SIGKILL)                               # the crash: nothing is saved
    paper.p.wait(30)
    for name in list(qol._drivers):                                   # a crash drops the players (no waiting room)
        qol.forget(name)
    qol.restart_server()
    p = qol.player("smptester")
    qol.con.run(f"forceload add {bx - 16} {bz - 16} {bx + 16} {bz + 16}", expect=r"(?i)chunk|force")
    time.sleep(2)
    assert qol.con.block(bx, y, bz)["type"] == "yellow_wool", "the world did not roll back (the test's premise)"
    deadline = time.time() + 10
    while not lucky(qol)["blocks"] and time.time() < deadline:
        time.sleep(0.5)
    st = lucky(qol)["blocks"]
    assert len(st) == 1 and st[0]["looks"] == 1, f"the rolled-back block is plain wool with a lucky look now: {st}"
    stand(qol, p, bx, y, bz)
    qol.con.clock(11)
    assert open_it(qol, p, bx, y, bz, "coal")["outcome"] == "coal"
    assert around(qol, bx, y, bz, r=2)["entities"].get("item_display", 0) == 0


def test_one_look_per_block_after_a_restart(qol, opener):
    bx, y, bz = site(qol, 4)
    qol.con.run("save-all flush", expect=r"(?i)saved")
    for _ in range(2):
        qol.restart_server()
        qol.con.run(f"forceload add {bx - 16} {bz - 16} {bx + 16} {bz + 16}", expect=r"(?i)chunk|force")
        time.sleep(3)
        st = lucky(qol)["blocks"]
        assert len(st) == 1 and st[0]["looks"] == 1, st
        assert around(qol, bx, y, bz, r=1.5)["entities"].get("item_display", 0) == 1


def test_a_trap_follows_the_opener_into_another_dimension(qol, opener):
    """Break it beside a portal and step through during the spin: the TNT (and the trap mobs) were spawned in the
    block's world at the player's *Nether* coordinates: real block damage at a random overworld spot."""
    p = opener
    bx, y, bz = site(qol, 5)
    nx, ny, nz = 300, 100, 300
    qol.con.run(f"execute in minecraft:the_nether run forceload add {nx - 16} {nz - 16} {nx + 16} {nz + 16}", expect=r"(?i)chunk|force")
    # a closed room: the Nether is another one in every stack, and lava running into an open one makes the trap wait (it only
    # springs on dry ground), 17 s instead of 7 when measured (12-27)
    qol.con.run(f"execute in minecraft:the_nether run fill {nx - 5} {ny - 1} {nz - 5} {nx + 5} {ny + 5} {nz + 5} obsidian")
    qol.con.run(f"execute in minecraft:the_nether run fill {nx - 4} {ny} {nz - 4} {nx + 4} {ny + 4} {nz + 4} air")
    qol.con.run(f"forceload add {nx - 16} {nz - 16} {nx + 16} {nz + 16}", expect=r"(?i)chunk|force")
    stand(qol, p, bx, y, bz)
    with qol.override({"lucky-blocks.opening-ticks": 100, "lucky-blocks.tnt-fuse-ticks": 400}):
        mark = break_it(qol, p, bx, y, bz, "tnt")
        qol.con.run(f"execute in minecraft:the_nether run tp {p.name} {nx} {ny} {nz}")
        o = wait_opened(qol, mark)
        assert o["detail"] != "failed", o
        time.sleep(0.5)
        stray = around(qol, nx, ny, nz, r=8)["entities"].get("tnt", 0)   # lucky-around looks in the overworld
        qol.con.run("kill @e[type=minecraft:tnt]")
        qol.con.run(f"execute in minecraft:the_nether run kill @e[type=minecraft:tnt]")
    assert stray == 0, "the TNT went off in the overworld, at the coordinates the opener has in the Nether"


def test_leaving_during_the_spin_keeps_the_loot_for_the_one_who_left(qol, opener):
    """Nothing lies at the block for others: it is owed (a trap as well, test_reel.py) and comes when they are back."""
    p = opener
    alt = qol.player("smpalt")
    bx, y, bz = site(qol, 6)
    qol.con.test("state", "lucky-place", f"{bx} {y} {bz + 3}")
    qol.scene.tp(alt.name, bx - 2.5, y, bz + 0.5)
    time.sleep(0.4)
    mark = break_it(qol, alt, bx, y, bz, "diamonds")
    qol.forget(alt.name)                                               # the tab closes mid-spin
    time.sleep(9)
    owed = lucky(qol)["owed"]
    assert len(owed) == 1 and re.fullmatch(rf"{alt.name} diamonds:1[0-6] due", owed[0]) and not around(qol, bx, y, bz, r=6)["items"]
    alt = qol.player("smpalt")
    assert wait_opened(qol, mark)["outcome"] == "diamonds"
    time.sleep(1)
    got = around(qol, bx, y, bz, r=6, who=alt.name)
    assert 10 <= got["items"].get("diamond", 0) + got["inv"].get("diamond", 0) <= 16, got
    qol.scene.clear_inv(alt.name)
    assert lucky(qol)["tally"][alt.name] == {"opened": 1, "best": "diamonds"}
    qol.con.run(f"kill @e[type=item,x={bx - 8},y={y - 2},z={bz - 8},dx=16,dy=8,dz=16]")


# ------------------------------------------------------------------ traps at the edges of the world

@pytest.mark.parametrize("pick", ["cage", "pit", "lava", "tnt", "zombies", "launch"])
def test_traps_work_at_the_top_and_the_bottom_of_the_world(qol, opener, pick):
    p = opener
    i = 8 + ["cage", "pit", "lava", "tnt", "zombies", "launch"].index(pick)
    bx, y, bz = site(qol, i)
    qol.con.test("state", "lucky-place", f"{bx} {y} {bz + 3}")
    # the top: on a 3x3 slab at the build limit (feet at 319, the head above it)
    qol.scene.fill(bx - 3, 318, bz - 1, bx - 1, 318, bz + 1, "stone")
    qol.scene.tp(p.name, bx - 2 + 0.5, 319, bz + 0.5)
    time.sleep(0.5)
    with qol.override({"lucky-blocks.tnt-fuse-ticks": 400}):
        o = open_it(qol, p, bx, y, bz, pick)
        assert o["detail"] != "failed", f"{pick} at the build limit: {o}"
        time.sleep(1.5)
        qol.con.run("kill @e[type=minecraft:tnt]")
        qol.con.run("kill @e[type=minecraft:zombie]")
        qol.scene.fill(bx - 5, 310, bz - 3, bx + 1, 319, bz + 3, "air")
        # the bottom: standing on bedrock in a hole
        qol.scene.fill(bx - 2, GROUND - 3, bz, bx - 2, GROUND - 1, bz, "air")
        qol.scene.tp(p.name, bx - 2 + 0.5, GROUND - 3, bz + 0.5)
        time.sleep(0.5)
        qol.con.clock(11)
        o = open_it(qol, p, bx, y, bz + 3, pick)
        assert o["detail"] != "failed", f"{pick} on bedrock: {o}"
        time.sleep(1.0)
        qol.con.run("kill @e[type=minecraft:tnt]")
        qol.con.run("kill @e[type=minecraft:zombie]")
    assert qol.con.block(bx - 2, GROUND - 4, bz)["type"] == "bedrock", "a trap dug through the bottom of the world"
    assert not qol.con.player(p.name)["dead"]


# ------------------------------------------------------------------ the item is wool to vanilla

def test_a_lucky_block_is_never_burned_as_furnace_fuel(qol, opener):
    """Wool is fuel, and shift-clicking it with a furnace open puts it in the fuel slot: 113 iron for 5 s of fire."""
    fx, fy, fz = X - 60, GROUND, Z
    qol.scene.clear_area(fx, fz, r=4)

    def burn(fuel):
        qol.con.run(f"setblock {fx} {fy} {fz} air")
        qol.con.run(f"setblock {fx} {fy} {fz} furnace")
        qol.con.run(f"item replace block {fx} {fy} {fz} container.0 with raw_iron 4")
        qol.con.run(f"item replace block {fx} {fy} {fz} container.1 with {fuel}")
        time.sleep(2.5)
        return qol.con.container(fx, fy, fz)["slots"].get("1")

    assert burn("yellow_wool") is None, "control: plain wool burns"
    left = burn(TAGGED)
    assert left and left["type"] == "yellow_wool", "a lucky block was burned as fuel"
    qol.con.run(f"setblock {fx} {fy} {fz} air")
    qol.con.run(f"kill @e[type=item,x={fx - 4},y={fy - 1},z={fz - 4},dx=8,dy=4,dz=8]")


def test_players_never_see_the_ops_command(qol, opener):
    p = opener
    tree = qol.con.test("tree", p.name)
    assert "commands" in tree and not any("smppolish" in c for c in tree["commands"]), tree


def test_the_look_at_panel_calls_it_a_lucky_block(qol, opener):
    """The panel named it by its base block: "Yellow Wool" over a 113-iron gamble."""
    import json
    p = opener
    bx, y, bz = site(qol, 16)
    p.aim(bx - 2, y, bz, at=(bx, y, bz), dy=0.5)

    def title():
        raw = p.g.js("() => window.__smpHud || null")
        return (json.loads(raw) if raw else {}).get("lookat", {}).get("title")
    deadline = time.time() + 8
    while title() != "Lucky Block" and time.time() < deadline:
        time.sleep(0.2)
    assert title() == "Lucky Block", title()
