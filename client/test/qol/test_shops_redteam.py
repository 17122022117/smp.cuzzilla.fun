"""Chest shops: the red team review of 12-24 (built code), one test per finding that touches the world.

#1 (critical): a hopper drained by the feed had its items changed through Bukkit's live inventory, which never marks
the block entity changed. A chunk nothing else marks unsaved then unloads WITHOUT being written: the hopper came back
full from disk while the shop kept the items (every unload/reload, clean restart or kill -9). The tests use a quiet
stone chunk, bring the hopper to disk full while the shops are frozen (so it can't push), then let it feed, wait until
the items are stock, and unload / restart / kill the server: hopper + shop must hold exactly what there was.
"""
import json
import time

import pytest

from qol_fixtures import GROUND

from .test_shops_core import A, B, X, Z, put, run, sell_shop, shop, stand, wait_for

RX, RZ = X + 800, Z + 8              # chunk-local x 8, z 8: its own quiet chunks, far from every other shop test
BODY = (RX, GROUND, RZ)
FAR = (X, GROUND, Z)


@pytest.fixture
def red(qol):
    qol.player(A), qol.player(B)
    qol.con.test("reset", "shops")
    qol.con.run(f"forceload add {RX - 24} {RZ - 24} {RX + 24} {RZ + 24}")
    qol.scene.clear_area(RX, RZ, r=10)
    qol.con.run(f"fill {RX - 8} {GROUND - 1} {RZ - 8} {RX + 7} {GROUND - 1} {RZ + 7} stone")   # nothing on it ticks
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
    x, y, z = BODY
    return sum(v["amount"] for v in qol.con.container(x, y + 1, z)["slots"].values() if v["type"] == "diamond")


def stock_diamonds(qol, sid):
    return sum(i["amount"] for i in shop(qol, sid)["stock"] if i["type"] == "diamond")


def feed_until_stock(qol):
    """A sell shop with 2 diamonds; a hopper on it holding 5, saved to disk while it couldn't push; then it feeds and
    the 5 become stock (3 saves + the time). Returns the shop id."""
    sid = sell_shop(qol, at=BODY, sell="diamond", stock=2)
    x, y, z = BODY
    qol.con.run("smppolish shops freeze op", expect="shops frozen")
    qol.con.run(f"setblock {x} {y + 1} {z} hopper[facing=down]")
    qol.con.run(f"item replace block {x} {y + 1} {z} container.0 with diamond 5")
    for n in (A, B):
        stand(qol, n, at=FAR)
    qol.con.run("save-all flush", expect="Saved the game")      # chunk clean on disk: hopper 5, shop 2
    time.sleep(2)
    assert hopper_diamonds(qol) == 5, "the frozen shop took something"
    ch = qol.con.test("state", "shop-chunk", "qolworld", RX, RZ)
    assert ch["unsaved"] is False, f"the chunk isn't quiet (something else marks it): {ch}"
    qol.con.run("smppolish shops thaw op", expect="shops thawed")
    wait_for(lambda: shop(qol, sid)["arriving"] == 5, f"nothing arrived: {shop(qol, sid)}", timeout=20)
    ch = qol.con.test("state", "shop-chunk", "qolworld", RX, RZ)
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
    qol.con.run("forceload remove all")                         # (clear_area's own force-loads too)
    wait_for(lambda: not qol.con.test("state", "shop-chunk", "qolworld", RX, RZ)["loaded"], "the chunk never unloaded",
             timeout=60)
    qol.con.run(f"forceload add {RX - 24} {RZ - 24} {RX + 24} {RZ + 24}")
    time.sleep(2)
    hop, st = hopper_diamonds(qol), stock_diamonds(qol, sid)
    assert (hop, st) == (0, 7), f"hopper {hop} + shop {st}: the hopper came back from disk ({hop + st} of 7)"


@pytest.mark.parametrize("hard", [False, True], ids=["clean-restart", "kill-9"])
def test_a_drained_hopper_stays_drained_after_a_restart(qol, red, hard):
    sid = feed_until_stock(qol)
    qol.restart_server(hard=hard)
    qol.con.run(f"forceload add {RX - 24} {RZ - 24} {RX + 24} {RZ + 24}")
    time.sleep(2)
    hop, st = hopper_diamonds(qol), stock_diamonds(qol, sid)
    assert (hop, st) == (0, 7), f"hopper {hop} + shop {st}: the hopper came back from disk ({hop + st} of 7)"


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
    qol.con.run("forceload remove all")                         # (clear_area's own force-loads too)
    wait_for(lambda: not qol.con.test("state", "shop-chunk", "qolworld", RX, RZ)["loaded"], "the chunk never unloaded",
             timeout=60)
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
