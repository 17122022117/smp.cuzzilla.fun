"""Chest shops: the red team review of 12-24 (built code), one test per finding that touches the world.

#1 (critical): a hopper drained by the feed had its items changed through Bukkit's live inventory, which never marks
the block entity changed. A chunk nothing else marks unsaved then unloads WITHOUT being written: the hopper came back
full from disk while the shop kept the items (every unload/reload, clean restart or kill -9). The tests use a quiet
stone chunk, bring the hopper to disk full while the shops are frozen (so it can't push), then let it feed, wait until
the items are stock, and unload / restart / kill the server: hopper + shop must hold exactly what there was.
Seen red on 12-26 with the old live edits put back: 7 diamonds became 12 after an unload and after a kill -9.
"""
import json
import time

import pytest

from qol_fixtures import GROUND

from .test_shops_core import A, B, X, Z, put, run, sell_shop, shop, stand, wait_for

RX, RZ = X + 800, Z + 8              # chunk-local x 8, z 8: its own quiet chunks, far from every other shop test
BODY = (RX, GROUND, RZ)
FAR = (X, GROUND, Z)
# the hopper tests: the body on the west edge of its chunk, the hopper in the NEXT chunk west pushing east into it, so
# nothing that happens at the shop (its displays, its events) can mark the hopper's chunk for it
HBODY = (RX - 8, GROUND, RZ)         # chunk-local x 0
HOP = (RX - 9, GROUND, RZ)           # chunk-local x 15 of the chunk west of it


@pytest.fixture
def red(qol):
    qol.player(A), qol.player(B)
    qol.con.test("reset", "shops")
    qol.con.run(f"forceload add {RX - 24} {RZ - 24} {RX + 24} {RZ + 24}")
    qol.scene.clear_area(RX, RZ, r=10)
    qol.con.run(f"fill {RX - 24} {GROUND - 1} {RZ - 8} {RX + 7} {GROUND - 1} {RZ + 7} stone")  # two quiet chunks
    for n in (A, B):
        qol.player(n).close_any_screen()
        qol.scene.clear_inv(n)
        qol.con.run(f"gamemode survival {n}")
        stand(qol, n, at=BODY, dx=2 if n == A else -2)
    yield
    qol.con.run("smppolish shops thaw op")
    qol.con.run(f"forceload remove {RX - 24} {RZ - 24} {RX + 24} {RZ + 24}")
    qol.con.test("reset", "shops")


def hopper_diamonds(qol):
    return sum(v["amount"] for v in qol.con.container(*HOP)["slots"].values() if v["type"] == "diamond")


def stock_diamonds(qol, sid):
    return sum(i["amount"] for i in shop(qol, sid)["stock"] if i["type"] == "diamond")


def assert_nothing_came_back(qol, sid):
    """Every diamond of the 7, wherever it is. "arriving" counts too: a hopper that comes back full from disk feeds the
    shop again within the second, so hopper 0 + stock 7 alone also describes a successful dupe (12 of 7, 12-26)."""
    s = shop(qol, sid)
    hop, st, arr = hopper_diamonds(qol), stock_diamonds(qol, sid), s["arriving"]
    assert (hop, st, arr) == (0, 7, 0), \
        f"hopper {hop} + stock {st} + arriving {arr}: the hopper came back from disk ({hop + st + arr} of 7)"


def unload_for_real(qol, *chunks):
    """Drop every force-load and wait until the server has written and dropped these chunks (block x, z). Bukkit's
    isChunkLoaded is false seconds earlier, while the chunk is still in memory: loading it again then reads no disk."""
    qol.con.run("forceload remove all")                         # (clear_area's own force-loads too)
    for x, z in chunks:
        wait_for(lambda: qol.con.test("state", "shop-chunk", "qolworld", x, z)["held"] is False,
                 f"the chunk at {x} {z} never left memory", timeout=90)


def feed_until_stock(qol):
    """A sell shop with 2 diamonds; a hopper on it holding 5, saved to disk while it couldn't push; then it feeds and
    the 5 become stock (3 saves + the time). Returns the shop id."""
    stand(qol, A, at=HBODY, dx=2)
    sid = sell_shop(qol, at=HBODY, sell="diamond", stock=2)
    qol.con.run("smppolish shops freeze op", expect="shops frozen")
    qol.con.run(f"setblock {HOP[0]} {HOP[1]} {HOP[2]} hopper[facing=east]")
    qol.con.run(f"item replace block {HOP[0]} {HOP[1]} {HOP[2]} container.0 with diamond 5")
    for n in (A, B):
        stand(qol, n, at=FAR)
    qol.con.run("save-all flush", expect="Saved the game")      # chunk clean on disk: hopper 5, shop 2
    time.sleep(2)
    assert hopper_diamonds(qol) == 5, "the frozen shop took something"
    ch = qol.con.test("state", "shop-chunk", "qolworld", HOP[0], HOP[2])
    assert ch["unsaved"] is False, f"the chunk isn't quiet (something else marks it): {ch}"
    mark = qol.con.mark
    qol.con.run("smppolish shops thaw op", expect="shops thawed")
    wait_for(lambda: shop(qol, sid)["arriving"] == 5, f"nothing arrived: {shop(qol, sid)}", timeout=20)
    fed = [l for l in qol.con.logs("SMPSHOP", mark) if l.get("event") == "fed" and l.get("shop") == sid]
    # the source's chunk is marked to be written in the same tick the feed took its items (nothing else had a chance)
    assert fed and all(l["unsaved"] == "true" for l in fed), fed
    ch = qol.con.test("state", "shop-chunk", "qolworld", HOP[0], HOP[2])
    assert ch["unsaved"] is True, f"the drained hopper's chunk isn't marked to be written: {ch}"
    assert hopper_diamonds(qol) == 0
    qol.con.clock(601)
    for _ in range(3):
        qol.con.run("save-all")
        time.sleep(1.5)
    wait_for(lambda: stock_diamonds(qol, sid) == 7, f"not stock yet: {shop(qol, sid)}", timeout=15)
    return sid


def test_a_drained_hopper_stays_drained_after_its_chunk_unloads(qol, red):
    sid = feed_until_stock(qol)
    unload_for_real(qol, (HOP[0], HOP[2]))
    qol.con.run(f"forceload add {RX - 24} {RZ - 24} {RX + 24} {RZ + 24}")
    time.sleep(2)
    assert_nothing_came_back(qol, sid)


@pytest.mark.parametrize("hard", [False, True], ids=["clean-restart", "kill-9"])
def test_a_drained_hopper_stays_drained_after_a_restart(qol, red, hard):
    sid = feed_until_stock(qol)
    qol.restart_server(hard=hard)
    qol.con.run(f"forceload add {RX - 24} {RZ - 24} {RX + 24} {RZ + 24}")
    time.sleep(2)
    assert_nothing_came_back(qol, sid)


def test_settings_reach_every_listener_at_once(qol, red):
    """#5: a settings change fires ShopChange(SETTINGS) (markers, maps, displays, menus; hiding the location is
    privacy: it must reach them at once)."""
    sid = sell_shop(qol, at=BODY, sell="diamond", stock=2)
    mark = qol.con.mark
    assert run(qol, A, kind="SETTINGS", shop=sid, showLocation=False)["ok"]
    assert run(qol, A, kind="SETTINGS", shop=sid, price=5)["ok"]
    changes = [c for c in qol.con.logs("SMPSHOPCHANGE", mark) if c["shop"] == sid]
    assert [c["type"] for c in changes] == ["SETTINGS", "SETTINGS"], changes


def test_stale_and_unknown_body_ids(qol, red):
    """#6: a chest still carrying the id of an ended shop (a crash between the close and the body's update) is an
    ordinary chest again once its chunk loads; a chest naming a shop nobody knows is closed for repairs: hoppers
    don't move into it and quick-stack/peek skip it."""
    sid = sell_shop(qol, at=BODY, sell="diamond", stock=2)
    assert run(qol, A, kind="CLOSE", shop=sid)["ok"]
    x, y, z = BODY
    r = qol.con.test("state", "shop-body-id", "qolworld", x, y, z, sid)          # the stale id is back on it
    assert r["orphan"] is False and r["why"] != "special", r
    unknown = (x + 3, y, z)
    qol.con.run(f"setblock {unknown[0]} {y} {z} chest")
    r = qol.con.test("state", "shop-body-id", "qolworld", unknown[0], y, z, "nosuchshop0001")
    assert r["orphan"] is True, r
    qol.con.run(f"setblock {unknown[0]} {y + 1} {z} hopper[facing=down]")
    qol.con.run(f"item replace block {unknown[0]} {y + 1} {z} container.0 with cobblestone 3")
    time.sleep(2)
    assert qol.con.container(*unknown)["slots"] == {}, "a hopper fed a body nobody knows"
    mark = qol.con.mark
    for n in (A, B):
        stand(qol, n, at=FAR)
    unload_for_real(qol, (RX, RZ))
    qol.con.run(f"forceload add {RX - 24} {RZ - 24} {RX + 24} {RZ + 24}")
    wait_for(lambda: [c for c in qol.con.logs("SMPSHOP", mark) if c.get("event") == "stale-id-stripped" and c.get("shop") == sid],
             "the ended shop's id stayed on its chest", timeout=15)
    assert not [c for c in qol.con.logs("SMPSHOP", mark) if c.get("event") == "stale-id-stripped" and c.get("shop") == "nosuchshop0001"]
    qol.con.run(f"setblock {unknown[0]} {y + 1} {z} air")


def test_a_placeholder_never_takes_a_live_shops_place(qol, red):
    """#7: index.yml lists a shop whose file is missing at the position of a live shop (a crash between a tombstone's
    deletion and the index write, before the fix): the placeholder is frozen, the live shop keeps its body."""
    import stack as stack_mod
    sid = sell_shop(qol, at=BODY, sell="diamond", stock=8)
    qol.con.run("save-all flush", expect="Saved the game")
    idx = stack_mod.STACK / "paper" / "plugins" / "SmpPolish" / "shops" / "index.yml"
    start = qol.stack.start_paper

    def ghost_then_start():
        x, y, z = BODY
        text = idx.read_text()
        assert "shops:\n" in text, text
        idx.write_text(text.replace("shops:\n", f"shops:\n  aaaaghost0001: qolworld:{x}:{y}:{z}\n", 1))
        start()

    qol.stack.start_paper = ghost_then_start
    try:
        qol.restart_server()
    finally:
        qol.stack.start_paper = start
    put(qol, B, "hotbar.0", "emerald", 10)
    stand(qol, B, at=BODY, dx=-2)
    assert run(qol, B, kind="BUY", shop=sid, want=1)["ok"], "the live shop lost its body to a placeholder"
    dump = qol.con.test("state", "shops")
    assert any(s["id"] == "aaaaghost0001" and s["frozen"] for s in dump["shops"]), json.dumps(dump)[:400]


def test_what_marks_a_chunk_to_be_written(qol, red):
    """Evidence for #1 (kept as a probe of the server's behaviour): in a quiet chunk, does a Bukkit live-inventory edit
    of a hopper (setAmount on the live stack; setItem(null)) mark the chunk to be written? The fix doesn't depend on
    the answer (BlockEdit always marks it); this records which server behaviour we run on."""
    x, y, z = BODY
    qol.con.run(f"setblock {x} {y + 1} {z} hopper[facing=north]")    # pushes nowhere (air)
    qol.con.run(f"item replace block {x} {y + 1} {z} container.0 with diamond 5")
    qol.con.run(f"item replace block {x} {y + 1} {z} container.1 with diamond 1")
    for n in (A, B):
        stand(qol, n, at=FAR)
    out = {}
    qol.con.run(f"item replace block {x} {y + 1} {z} container.2 with diamond 1")
    for what, slot, mode in (("setAmount", 0, "live"), ("setItem-null", 1, "live"), ("snapshot", 0, "snapshot"),
                             ("snapshot-then-live-setItem", 2, "snapshot-live"), ("setItem-a-copy", 0, "setitem-copy")):
        qol.con.run("save-all flush", expect="Saved the game")
        time.sleep(2)
        before = qol.con.test("state", "shop-chunk", "qolworld", RX, RZ)["unsaved"]
        qol.con.test("state", "shop-live-edit", "qolworld", x, y + 1, z, slot, mode)
        time.sleep(1)
        out[what] = (before, qol.con.test("state", "shop-chunk", "qolworld", RX, RZ)["unsaved"])
    print(f"\nLIVE-EDIT MARKS THE CHUNK (unsaved before, after): {out}")
    assert all(b is False for b, _ in out.values()), out
