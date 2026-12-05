"""Layer 4: the heavy QoL actions don't stall the server tick (the homelab N5105 is weak, so this PC needs lots of
headroom). Our own code is timed inside the plugin (the longest veinminer batch per tick, each sort): /mspt on this
PC is too noisy to judge (three software-rendered browsers share the CPU), so it's printed, not asserted. Budget:
2 ms (+ one block) per tick for veinminer, 3 ms for a whole double-chest sort (≈6% of a tick; the N5105 is maybe 4x slower). Homelab: /mspt with players on."""
import re
import time

from qol_fixtures import GROUND

X, Z = 280, 0
BUDGET_MS = 3.0        # sorting: whole sort of a double chest
VEIN_BUDGET_MS = 2.0   # veinminer.tick-budget-ms; a batch may overshoot by at most one block (~1-2 ms)


def mspt_max5s(qol):
    m = qol.con.run("mspt", expect=r"(?s)◴\s*([\d.]+)/([\d.]+)/([\d.]+)")
    return float(m.group(3))


def test_a_full_64_block_vein_and_a_double_chest_sort_stay_cheap(qol):
    p = qol.player("smptester")
    s = qol.scene
    s.clear_area(X, Z + 4, r=8, h=12)
    s.clear_inv(p.name)
    qol.con.food(p.name, 20)
    s.give(p.name, "diamond_pickaxe")
    s.effect(p.name, "haste", 60, 1)
    s.fill(X - 2, GROUND + 1, Z + 2, X + 2, GROUND + 5, Z + 6, "coal_ore")
    time.sleep(6)                                           # let /mspt's 5 s window forget the setup
    p.sneak(True)
    try:
        p.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 2), sneaking=True)
        p.mine_until_gone((X, GROUND + 1, Z + 2))
    finally:
        p.sneak(False)
    time.sleep(1)
    v = qol.con.test("state", "vein-last")
    assert v["broken"] == 64, v
    vein = v["maxBatchMs"]
    print("mspt max after vein (info):", mspt_max5s(qol))
    # a nearly full double chest (46 stacks of mixed items), sorted 5 times
    s.set(X - 4, GROUND, Z + 2, "chest[type=left,facing=north]")
    s.set(X - 3, GROUND, Z + 2, "chest[type=right,facing=north]")
    items = ["dirt", "stone", "oak_log", "iron_ingot", "bread", "torch", "cobblestone", "sand", "gravel"]
    for half, x in ((0, X - 4), (1, X - 3)):
        for slot in range(23):                                # 23..26 of each half stay empty for the gesture
            qol.con.run(f"item replace block {x} {GROUND} {Z + 2} container.{slot} with {items[(slot + half) % len(items)]} {1 + slot % 13}")
    time.sleep(6)
    p.aim(X - 4, GROUND, Z, at=(X - 4, GROUND, Z + 2))
    p.use()
    mark = qol.con.mark
    for _ in range(5):
        p.click(p.container_slot_xy(6, 53), button="right")   # empty in either half order
        time.sleep(0.3)
    p.close_screen()
    sorts = qol.con.logs("SMPSORT", mark)
    assert len(sorts) >= 4, "the sorts didn't run: the measurement would prove nothing"
    times = sorted(x["ms"] for x in sorts)
    sort = times[len(times) // 2]                          # median: one sort can spike while the CPU is shared
    assert times[-1] < 10.0, f"a single sort took {times[-1]} ms"
    print("mspt max after sorts (info):", mspt_max5s(qol))
    # typical batch within the budget (+ one block); worst batch far from the ~100 ms one-tick vein it replaced (one
    # block can spike when the CPU is shared with three software-rendered browsers)
    assert v["batches"] >= 4 and v["medianBatchMs"] < VEIN_BUDGET_MS + 2.0, v     # + one block (see VEIN_BUDGET_MS)
    assert vein < 20.0 and sort < BUDGET_MS, f"our work per tick: vein max {vein} ms, sort median {sort} ms"


def test_idle_feature_ticks_cost_nothing_with_graves_around(qol):
    """AFK/sleep and grave expiry run once a second with three players and graves around (smoke: no errors)."""
    for n in ("smptester", "smpalt", "smpthird"):
        qol.player(n)
    qol.con.run("gamerule immediate_respawn true")
    try:
        for i, n in enumerate(("smptester", "smpalt", "smpthird")):
            qol.con.run(f"give {n} dirt 3")
            qol.con.run(f"tp {n} {X + 10 + 2 * i}.5 {GROUND} {Z}.5")
            time.sleep(0.3)
            qol.con.run(f"kill {n}")
        time.sleep(8)
        assert len(qol.con.test("state", "graves")) == 3
        print("mspt max with graves + afk ticks (info):", mspt_max5s(qol))
    finally:
        qol.con.run("gamerule immediate_respawn false")
        qol.con.test("reset", "graves")
