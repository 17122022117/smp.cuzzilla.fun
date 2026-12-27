"""Chest shops: what turning Paper's hopper move event back on costs (docs/CHEST-SHOPS-PLAN.md § 3.4; the shops need
InventoryMoveItemEvent). A measurement, not a check: runs only with SMP_SHOPS_MEASURE=1 and prints the numbers.

Load: a ring of 64 hoppers passing 5 kinds of items around forever (8 moves a tick), 64 hoppers under a row of chests
pulling, and a live shop with a hopper feeding it (so our listener does its real lookups, not the empty-registry
shortcut). Average MSPT over a minute with `disable-move-event: false` (shops) and `true` (before), same world.
"""
import os
import time

import pytest

from qol_fixtures import GROUND

import stack as stack_mod

from .test_shops_core import A, sell_shop, stand

X, Z = 7600, 1600
pytestmark = pytest.mark.skipif(os.environ.get("SMP_SHOPS_MEASURE") != "1", reason="measurement: SMP_SHOPS_MEASURE=1")


def build(qol):
    c = qol.con
    c.run(f"forceload add {X - 40} {Z - 40} {X + 40} {Z + 40}")
    # ring: 16 x 16 square, each hopper points to the next one
    ring = []
    for i in range(16):
        ring.append((X + i, Z, "east"))
    for i in range(16):
        ring.append((X + 16, Z + i, "south"))
    for i in range(16):
        ring.append((X + 16 - i, Z + 16, "west"))
    for i in range(16):
        ring.append((X, Z + 16 - i, "north"))
    for x, z, f in ring:
        c.run(f"setblock {x} {GROUND + 1} {z} hopper[facing={f}]")
    kinds = ["cobblestone", "dirt", "oak_log", "sand", "gravel"]
    for n, (x, z, _) in enumerate(ring):
        c.run(f"item replace block {x} {GROUND + 1} {z} container.0 with {kinds[n % 5]} 64")
    # 64 pulling hoppers under chests full of stone
    for i in range(64):
        x, z = X - 30 + (i % 16), Z - 30 + (i // 16) * 2
        c.run(f"setblock {x} {GROUND + 1} {z} hopper[facing=down]")
        c.run(f"setblock {x} {GROUND + 2} {z} chest")
        for s in range(27):
            c.run(f"item replace block {x} {GROUND + 2} {z} container.{s} with stone 64")
        c.run(f"setblock {x} {GROUND} {z} chest")


def mspt(qol, settle=70):
    time.sleep(settle)
    m = qol.con.run("mspt", expect=r"(?s)([\d.]+)/([\d.]+)/([\d.]+), ([\d.]+)/([\d.]+)/([\d.]+), ([\d.]+)/([\d.]+)/([\d.]+)", timeout=10)
    return float(m.group(7))                                  # 1 minute average


def test_measure_the_move_event(qol):
    qol.player(A)
    qol.con.test("reset", "shops")
    qol.con.run(f"forceload add {X - 40} {Z - 40} {X + 40} {Z + 40}")   # (the shop's chunk must be loaded too)
    time.sleep(2)
    shop_at = (X + 8, GROUND + 1, Z - 6)
    stand(qol, A, at=shop_at)                                       # (setup needs the owner within reach)
    sid = sell_shop(qol, at=shop_at, sell="diamond", stock=2)
    qol.con.run(f"setblock {shop_at[0]} {shop_at[1] + 1} {shop_at[2]} hopper[facing=down]")
    build(qol)
    qol.con.run(f"tp {A} {X + 8} {GROUND + 1} {Z + 8}")
    cfg = stack_mod.STACK / "paper" / "config" / "paper-world-defaults.yml"
    original = cfg.read_text()
    assert "disable-move-event: false" in original
    on = [mspt(qol) for _ in range(2)]
    try:
        cfg.write_text(original.replace("disable-move-event: false", "disable-move-event: true"))
        qol.restart_server()
        stand(qol, A, at=(X + 8, GROUND + 1, Z + 8))
        off = [mspt(qol) for _ in range(2)]
    finally:
        cfg.write_text(original)
        qol.restart_server()
    print(f"\nSHOPS MOVE-EVENT MSPT: event on (shops) {on}, event off {off}, shop {sid}")
