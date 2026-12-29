"""The harness tests itself first: every tool the QoL feature tests rely on must demonstrably work.

If one of these fails, a feature test that "passes" proves nothing, so this file runs first (test_aa_ sorts first).
"""
import pytest

from qol_fixtures import GROUND, WORLD, Box, chat_lines

# test-local area, far from the others so nothing interferes
X, Z = 0, 0


def test_a_hooks_on_and_world_is_fresh_survival(qol):
    assert qol.con.test("echo") == {}
    p = qol.player("smptester")
    st = qol.con.player(p.name)
    assert st["world"] == WORLD and st["gamemode"] == "SURVIVAL", st
    for rule in ("spawn_mobs", "advance_time", "advance_weather"):
        qol.con.run(f"gamerule {rule}", expect=rf"{rule}.*false")


def test_the_locator_bar_is_off(qol):
    """smp-polish WorldRules (owner 2026-12-09): no dots for other players on the XP bar."""
    qol.con.run("gamerule locator_bar", expect=r"locator_bar.*false")


def test_ledger_counts_every_source_and_catches_a_dupe(qol):
    s, con = qol.scene, qol.con
    s.clear_area(X, Z)
    s.clear_inv("smptester")
    s.tp("smptester", X - 6, GROUND, Z - 6)
    s.give("smptester", "diamond", 5)
    # chest at (X, GROUND, Z): 3 diamonds + a shulker box holding 2 more
    s.set(X, GROUND, Z, 'chest{Items:[{Slot:0b,id:"minecraft:diamond",count:3},'
                        '{Slot:1b,id:"minecraft:shulker_box",count:1,components:{"minecraft:container":'
                        '[{slot:0,item:{id:"minecraft:diamond",count:2}}]}}]}')
    # 4 diamonds on the ground that nobody can pick up
    con.run(f'summon item {X + 3} {GROUND} {Z + 3} {{Item:{{id:"minecraft:diamond",count:4}},PickupDelay:32767,NoGravity:1b}}')
    box = Box(X - 8, GROUND - 2, Z - 8, X + 8, GROUND + 8, Z + 8)
    led = qol.ledger(box)
    snap = led.snapshot()
    assert snap["sources"]["players"]["diamond"] == 5, snap
    assert snap["sources"]["containers"]["diamond"] == 5, snap      # 3 + 2 nested in the shulker
    assert snap["sources"]["ground"]["diamond"] == 4, snap
    assert snap["total"]["diamond"] == 14 and snap["total"]["shulker_box"] == 1, snap
    before = led.totals()
    led.assert_conserved(before)
    s.give("smptester", "diamond", 1)
    with pytest.raises(AssertionError, match="item totals changed"):
        led.assert_conserved(before)
    led.assert_conserved(before, allowed={"diamond": 1})


def test_break_hook_breaks_as_the_player(qol):
    s, con = qol.scene, qol.con
    s.clear_area(X, Z)
    s.clear_inv("smptester")
    s.tp("smptester", X, GROUND, Z - 2)
    s.set(X, GROUND, Z, "stone")
    r = con.test("break", "smptester", X, GROUND, Z)
    assert r["broke"] and r["before"] == "stone" and r["after"] == "air", r
    assert con.block(X, GROUND, Z)["type"] == "air"


def test_clock_moves_forward(qol):
    before = qol.con.clock(0)["offsetMs"]
    assert qol.con.clock(600)["offsetMs"] == before + 600_000


def test_messenger_and_brand_checker(qol):
    p = qol.player("smptester")
    # (a text without values: the welcome names the racing server only while there is one)
    mark, n = qol.con.mark, len(p.g.console)
    assert qol.con.test("msg", p.name, "hint-warps")["sent"] is True
    msgs = qol.con.logs("SMPMSG", mark)
    msgs = [m for m in msgs if m["key"] == "hint-warps"]   # other one-time hints may arrive meanwhile
    assert len(msgs) == 1, msgs
    qol.brand.assert_ok(msgs)
    p.g.wait_until(lambda: any("[SMP] ▚ far from home?" in l for l in chat_lines(p.g, n)), "the line in chat", 15000)
    # a missing key is reported, never sent as raw text
    mark = qol.con.mark
    assert qol.con.test("msg", p.name, "no-such-key")["sent"] is False
    assert any("missing message key" in pr for pr in qol.brand.check(qol.con.logs("SMPMSG", mark)))
    # the checker itself: off-palette colours, unknown keys, chat without [SMP], raw tags
    bad = qol.brand.check([
        {"key": "welcome", "channel": "ACTIONBAR", "plain": "x", "mm": "<#ff0000>x"},
        {"key": "nope", "channel": "ACTIONBAR", "plain": "x", "mm": "x"},
        {"key": "welcome", "channel": "CHAT", "plain": "no tag", "mm": "no tag"},
        {"key": "welcome", "channel": "ACTIONBAR", "plain": "<glow>x", "mm": "x"},
        {"key": "welcome", "channel": "ACTIONBAR", "plain": "x", "mm": "<red>x"},
    ])
    assert len(bad) == 5, bad


# ---------------------------------------------------------------------------- real input in the browser client
def test_driver_mines_a_block(qol):
    s, con = qol.scene, qol.con
    p = qol.player("smptester")
    s.clear_area(X, Z)
    s.clear_inv(p.name)
    s.give(p.name, "netherite_pickaxe[enchantments={efficiency:5}]")
    s.effect(p.name, "haste", 60, 1)
    s.set(X, GROUND, Z + 2, "stone")
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 2))
    p.attack_hold(900)
    assert con.block(X, GROUND, Z + 2)["type"] == "air", "holding attack in the browser client mined nothing"


def test_driver_sneaks(qol):
    p = qol.player("smptester")
    p.sneak(True)
    try:
        assert qol.con.player(p.name)["sneaking"] is True
    finally:
        p.sneak(False)
    assert qol.con.player(p.name)["sneaking"] is False


def test_driver_uses_and_clicks_exact_container_slots(qol):
    s, con = qol.scene, qol.con
    p = qol.player("smptester")
    s.clear_area(X, Z)
    s.clear_inv(p.name)
    s.set(X, GROUND, Z + 2, 'chest{Items:[{Slot:0b,id:"minecraft:emerald",count:7}]}')
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 2))
    p.use()
    assert con.player(p.name)["open"] == "CHEST", "right-click didn't open the chest"
    # pick up container slot 0, drop it into container slot 13, then into player main slot 0 (inv index 9)
    p.click(p.container_slot_xy(3, 0))
    assert con.inv(p.name)["cursor"]["type"] == "emerald"
    p.click(p.container_slot_xy(3, 13))
    ch = con.container(X, GROUND, Z + 2)
    assert ch["size"] == 27 and ch["viewers"] == 1 and list(ch["slots"]) == ["13"], ch
    assert ch["slots"]["13"]["type"] == "emerald" and ch["slots"]["13"]["amount"] == 7, ch
    p.click(p.container_slot_xy(3, 13))
    p.click(p.container_slot_xy(3, 27))  # first player main slot
    inv = con.inv(p.name)
    assert inv["slots"].get("9", {}).get("type") == "emerald" and inv["cursor"] is None, inv
    p.close_screen()
    assert con.player(p.name)["open"] == "CRAFTING"


def test_driver_clicks_exact_player_inventory_slots(qol):
    s, con = qol.scene, qol.con
    p = qol.player("smptester")
    s.clear_inv(p.name)
    con.run(f"item replace entity {p.name} inventory.0 with minecraft:gold_ingot 3")   # inv index 9
    p.key("e")
    p.click(p.player_inv_slot_xy(9))
    p.click(p.player_inv_slot_xy(35))
    inv = con.inv(p.name)
    assert inv["slots"].get("35", {}).get("type") == "gold_ingot" and "9" not in inv["slots"], inv
    p.close_screen()


def test_two_more_players_join(qol):
    qol.player("smpalt")
    qol.player("smpthird")
    qol.con.run("list", expect=r"There are 3 of a max")
