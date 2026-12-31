"""Signal Drops (owner 2026-12-10, smp-polish SignalDrops): a supply pod lands, is sealed for 10 minutes, the first to
take something claims it, it goes quiet 30 minutes after opening. Real browser players open and loot it; the clock
jumps through the waits.
"""
import time

import pytest

from qol_fixtures import GROUND

X, Z = 2600, 40
POD = (X, GROUND, Z)                   # flat world: the highest block is the ground, the pod sits on top (y = GROUND)


@pytest.fixture
def looter(qol):
    p = qol.player("smptester")
    qol.con.test("reset", "drops")
    qol.scene.clear_area(X, Z, r=6)
    qol.scene.clear_inv(p.name)
    qol.con.run(f"gamemode survival {p.name}")
    p.close_any_screen()
    yield p
    p.close_any_screen()
    qol.con.test("reset", "drops")


def state(qol):
    return qol.con.test("state", "drops")


def land(qol):
    mark = qol.con.mark
    st = qol.con.test("state", "drop-now", X, Z)
    assert st.get("pod"), st
    return st, mark


def test_a_drop_lands_with_its_title_label_column_and_discord_line(qol, looter):
    st, mark = land(qol)
    pod = st["pod"]
    assert (pod["x"], pod["z"]) == (X, Z) and pod["locked"], pod
    assert qol.con.block(pod["x"], pod["y"], pod["z"])["type"] == "barrel"
    assert pod["look"] and pod["beam"] and "opens in" in pod["label"], pod
    msgs = qol.con.logs("SMPMSG", mark)
    assert any(m["key"] == "drop-detected" and m["to"] == looter.name and f"{X}, {Z}" in m["plain"] for m in msgs), msgs
    assert any(l["event"] == "landed" for l in qol.con.logs("SMPDROP", mark))


def test_it_stays_sealed_then_the_first_take_claims_it(qol, looter):
    st, _ = land(qol)
    y = st["pod"]["y"]
    looter.aim(X - 2, GROUND, Z, at=(X, y, Z), dy=0.5)
    mark = qol.con.mark
    looter.use()
    assert qol.con.player(looter.name)["open"] == "CRAFTING", "a sealed pod opened"
    assert any(m["key"] == "drop-locked" for m in qol.con.logs("SMPMSG", mark))
    time.sleep(1.5)
    assert state(qol)["bar"] >= 1, "the countdown bar shows for people near"
    qol.con.clock(601)                                                  # past the 10 min seal
    time.sleep(2)
    assert "open" in state(qol)["pod"]["label"]
    deadline, tries = time.time() + 12, 0
    while qol.con.player(looter.name)["open"] != "BARREL":            # a busy server answers the click late,
        assert time.time() < deadline, "the pod didn't open after the seal"   # a busy client may drop it: click again
        if tries < 3:
            # aimed again each time: this browser sometimes reports a jump of the captured mouse (minus its place on the page), the client
            # drops one, a second one turns the view away from the pod (12-31, the same on main)
            looter.aim(X - 2, GROUND, Z, at=(X, y, Z), dy=0.5)
            looter.use()
            tries += 1
        looter.page.wait_for_timeout(1500)
    slots = qol.con.container(X, y, Z)["slots"]
    assert slots, "an empty pod"
    first = int(sorted(slots, key=int)[0])
    mark = qol.con.mark
    looter.click(looter.container_slot_xy(3, first), shift=True)
    time.sleep(0.8)
    claims = qol.con.logs("SMPDROP", mark)
    assert any(c["event"] == "claimed" and c["player"] == looter.name for c in claims), claims
    assert state(qol)["claims"].get(looter.name) == 1
    assert state(qol)["pod"]["claimedBy"] == looter.name
    looter.close_screen()


def test_nothing_goes_in_and_nothing_breaks_it(qol, looter):
    st, _ = land(qol)
    y = st["pod"]["y"]
    qol.scene.tp(looter.name, X - 30, GROUND, Z)                        # well out of the blast
    qol.con.run(f"summon tnt {X + 2} {y} {Z + 2} {{fuse:0}}")
    time.sleep(1.5)
    assert qol.con.block(X, y, Z)["type"] == "barrel", "TNT took the pod"
    qol.scene.set(X + 1, y, Z, "piston[facing=west]")
    qol.scene.set(X + 2, y, Z, "redstone_block")
    time.sleep(0.5)
    assert qol.con.block(X, y, Z)["type"] == "barrel", "a piston pushed the pod"
    qol.scene.set(X + 2, y, Z, "air")
    qol.scene.set(X + 1, y, Z, "air")
    qol.scene.fill(X - 3, GROUND - 2, Z - 1, X - 1, GROUND - 1, Z + 1, "grass_block")   # the blast's crater, where we stand
    qol.scene.fill(X - 3, GROUND, Z - 1, X - 1, GROUND + 2, Z + 1, "air")
    qol.con.clock(601)
    time.sleep(2)
    looter.aim(X - 2, GROUND, Z, at=(X, y, Z), dy=0.5)
    qol.con.run(f"item replace entity {looter.name} hotbar.0 with diamond_axe")       # barrels are axe blocks: a pickaxe takes ~4 s
    mark = qol.con.mark
    looter.grab()
    looter.page.mouse.down()
    looter.page.wait_for_timeout(2500)
    looter.page.mouse.up()
    assert qol.con.block(X, y, Z)["type"] == "barrel", "mined the pod"
    assert any(m["key"] == "drop-unbreakable-open" for m in qol.con.logs("SMPMSG", mark)), "no reason given"
    # hoppers can only drain it from right below (and the smp runs with Paper's hopper move event off): from a pit
    # next to it, the block under the pod won't mine either
    under = qol.con.block(X, y - 1, Z)["type"]
    qol.scene.set(X - 1, y - 1, Z, "air")
    qol.scene.set(X - 1, y - 2, Z, "air")
    looter.aim(X - 1, y - 2, Z, at=(X, y - 1, Z), dy=0.5)
    mark = qol.con.mark
    looter.grab()
    looter.page.mouse.down()
    looter.page.wait_for_timeout(2500)
    looter.page.mouse.up()
    assert qol.con.block(X, y - 1, Z)["type"] == under, "mined the block under the pod"
    assert any(m["key"] == "drop-unbreakable-under" for m in qol.con.logs("SMPMSG", mark)), "no reason given"


def test_it_goes_quiet_after_half_an_hour(qol, looter):
    st, _ = land(qol)
    y = st["pod"]["y"]
    mark = qol.con.mark
    qol.con.clock(601 + 1801)
    time.sleep(2.5)
    assert "pod" not in state(qol), state(qol)
    assert qol.con.block(X, y, Z)["type"] == "air", "the pod block stayed"
    assert any(m["key"] == "drop-gone" for m in qol.con.logs("SMPMSG", mark))
    assert any(l["event"] == "gone" and l["claimed"] == "" for l in qol.con.logs("SMPDROP", mark))
    m = qol.con.run(f"execute if entity @e[type=minecraft:block_display,x={X + 0.5},y={y + 1},z={Z + 0.5},distance=..3]",
                    expect=r"Test (passed|failed)")
    assert m.group(1) == "failed", "the light column stayed"


def test_a_restart_keeps_the_countdown(qol, looter):
    st, _ = land(qol)
    qol.restart_server()
    after = state(qol)
    assert after.get("pod") and after["pod"]["locked"] and after["pod"]["x"] == X, after
    time.sleep(2)
    assert state(qol)["pod"]["look"] and "opens in" in state(qol)["pod"]["label"]


def _displays_near(qol, x, y, z):
    m = qol.con.run(f"execute if entity @e[type=#minecraft:displays,x={x + 0.5},y={y + 1},z={z + 0.5},distance=..3]",
                    expect=r"Test (passed|failed)")
    return m.group(1) == "passed"


def test_a_pod_that_ends_while_nobody_is_near_leaves_nothing_behind(qol, looter):
    far = X + 1200                                                      # well past view distance of the looter
    st = qol.con.test("state", "drop-now", far, Z)
    y = st["pod"]["y"]
    deadline = time.time() + 120
    while qol.con.run(f"execute if loaded {far} {y} {Z}", expect=r"Test (passed|failed)").group(1) == "passed":
        assert time.time() < deadline, "the pod's chunk never unloaded"
        time.sleep(2)
    mark = qol.con.mark
    qol.con.clock(601 + 1801)                                           # it ends while its chunk is unloaded
    time.sleep(2.5)
    assert "pod" not in state(qol), state(qol)
    qol.scene.tp(looter.name, far + 3, GROUND, Z)
    deadline = time.time() + 30
    while not any(l["event"] == "swept" for l in qol.con.logs("SMPDROP", mark)):
        assert time.time() < deadline, "the old displays were never swept"
        time.sleep(1)
    time.sleep(1)
    assert not _displays_near(qol, far, y, Z), "the light column / model / label stayed"
    assert qol.con.block(far, y, Z)["type"] == "air"


def test_no_drops_in_museum_mode(qol, looter):
    st, _ = land(qol)
    y = st["pod"]["y"]
    try:
        with qol.override({"museum.mode": "on", "museum.adventure": False}):
            mark = qol.con.mark
            time.sleep(2.5)
            assert "pod" not in state(qol), "a live pod stays in museum mode"
            assert not any(m["key"] == "drop-gone" for m in qol.con.logs("SMPMSG", mark)), "it should go quietly"
            assert not _displays_near(qol, X, y, Z)
            qol.con.run("smppolish drop now", expect="museum mode")
            qol.con.run("smppolish drop cancel")                           # clears the slot drawn before museum mode
            time.sleep(2.5)
            assert state(qol)["slot"] == "", "no new slot is drawn in museum mode"
            assert not any(l["event"] == "landed" for l in qol.con.logs("SMPDROP", mark))
    finally:
        # museum mode writes these into the world and leaves them: TNT did nothing for every file after this one
        for rule in ("mob_griefing", "tnt_explodes", "spawn_phantoms"):
            qol.con.run(f"gamerule {rule} true")
        qol.con.run("gamerule fire_spread_radius_around_player 128")          # vanilla
        qol.con.run("gamerule spawn_mobs false")                           # the test world's own setting


def test_a_hopper_above_the_pod_puts_nothing_in(qol, looter):
    """Review TEST-8: the smp runs with Paper's hopper move event off, so a hopper on top used to fill the pod. Nothing
    that moves items can be placed next to it."""
    st, _ = land(qol)
    y = st["pod"]["y"]
    qol.con.run(f"item replace entity {looter.name} weapon.mainhand with hopper")
    looter.aim(X - 2, GROUND, Z, at=(X, y, Z), dy=0.95)               # the pod's top face
    mark = qol.con.mark
    looter.sneak(True)                                                 # sneak + use places on a container instead of opening it
    looter.use()
    looter.sneak(False)
    time.sleep(1)
    assert qol.con.block(X, y + 1, Z)["type"] == "air", "a hopper went on top of the pod"
    assert any(m["key"] == "drop-no-feeding" for m in qol.con.logs("SMPMSG", mark))


def test_a_pod_never_lands_on_a_build(qol, looter):
    """Review EVENTS-12 / MODS-3: natural ground only (a pod on a hopper was drained while sealed)."""
    qol.scene.set(X + 4, GROUND - 1, Z, "grass_block")
    assert qol.con.test("state", "drop-dry", X + 4, Z)["dry"] is True
    for block in ("hopper", "chest", "lodestone", "smooth_stone", "oak_planks"):
        qol.scene.set(X + 4, GROUND, Z, block)
        st = qol.con.test("state", "drop-dry", X + 4, Z)
        assert st["top"] == block and st["dry"] is False, st
    qol.scene.set(X + 4, GROUND, Z, "air")


def test_the_off_hand_swap_and_double_click_move_nothing(qol, looter):
    """Review EVENTS-8: F (swap with the off hand) on a pod slot put the off-hand item in; double-click took loot unclaimed."""
    st, _ = land(qol)
    y = st["pod"]["y"]
    qol.con.clock(601)
    time.sleep(2)
    qol.con.run(f"item replace entity {looter.name} weapon.offhand with stick")
    looter.aim(X - 2, GROUND, Z, at=(X, y, Z), dy=0.5)
    looter.use()
    assert qol.con.player(looter.name)["open"] == "BARREL"
    slots = qol.con.container(X, y, Z)["slots"]
    first = int(sorted(slots, key=int)[0])
    looter.page.mouse.move(*looter.container_slot_xy(3, first))
    looter.page.keyboard.press("f")
    time.sleep(0.8)
    assert not any(v["type"] == "stick" for v in qol.con.container(X, y, Z)["slots"].values()), "the stick went in"
    assert qol.con.inv(looter.name)["slots"].get("40", {}).get("type") == "stick", "the stick left the off hand"
    looter.close_screen()
