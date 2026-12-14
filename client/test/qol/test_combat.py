"""1.8 combat (docs/COMBAT-PLAN.md, smp-polish Combat.java): no cooldown, 1.8 damage + Sharpness, sword block (melee
only) vs shield (projectiles + blasts), 1.8 armour, regen, notch apple, rod, pearls, bow boost, and the off switch.

Two real browser players in the flat QoL world. Exact damage goes through vanilla `/damage ... by <player>` (a real
hit through every modifier, blocking included); melee + rod + bow use real client input.
"""
import math
import time

import pytest

from qol_fixtures import GROUND, PLAYERS

A, B = PLAYERS[0][1], PLAYERS[1][1]   # attacker, victim
X, Z = 400, 400


def wait_for(cond, what, timeout=10, show=None):
    """Poll until cond() is truthy; on timeout the message carries show() (e.g. the current state) to debug with."""
    deadline = time.time() + timeout
    while True:
        v = cond()
        if v:
            return v
        assert time.time() < deadline, f"{what}: {show() if show else v}"
        time.sleep(0.2)


@pytest.fixture(scope="module")
def duo(qol):
    a, b = qol.player(A), qol.player(B)
    qol.scene.clear_area(X, Z, r=10)
    for n in (A, B):
        qol.con.run(f"gamemode survival {n}")
        qol.scene.clear_inv(n)
        qol.con.run(f"effect clear {n}")
    return qol, a, b


def st(qol, name):
    return qol.con.test("state", "combat", name)


def reset(qol, name, health=20):
    """Full food, saturation 0 (no vanilla burst to hide behind), exact health, no effects."""
    qol.con.run(f"effect clear {name}")
    qol.con.food(name, 20)
    qol.con.run(f"attribute {name} minecraft:max_health base set 20")
    time.sleep(0.6)   # out of any earlier hit's invulnerability window, or the setup hit below is ignored
    if health < 20:
        qol.con.run(f"damage {name} {20 - health} minecraft:generic_kill")
    time.sleep(0.6)   # past the invulnerability window of that setup hit


def face_off(qol, a, b, gap=2):
    """B stands still; A two blocks west of B, looking at B's chest."""
    qol.scene.tp(B, X + 0.5, GROUND, Z + 0.5, facing=(X - 5, GROUND + 1, Z + 0.5))
    a.aim(X - gap, GROUND, Z, at=(X, GROUND, Z), stand_y=GROUND, dy=1.2)
    time.sleep(0.5)


def test_no_cooldown_and_true_tooltips(duo):
    qol, a, b = duo
    qol.scene.give(A, "iron_sword")
    s = wait_for(lambda: (x := st(qol, A))["handTag"] and x, "the sword gets its 1.8 numbers")
    assert s["enabled"] and s["attackSpeedBase"] == 40.0
    wait_for(lambda: st(qol, A)["attackDamage"] == pytest.approx(7.0), "iron sword: 7 like 1.8 (applied next tick)")
    assert s["handBlocks"], "empty off hand: the sword blocks"
    comps = qol.con.inv(A)["slots"]["0"]["components"]
    assert "attack_speed" not in comps, "no speed line in the tooltip"
    assert "blocks_attacks" in comps
    qol.con.run(f"item replace entity {A} weapon.offhand with torch")
    wait_for(lambda: not st(qol, A)["handBlocks"], "anything in the off hand: no sword block (the off hand gets the click)")
    qol.con.run(f"item replace entity {A} weapon.offhand with air")
    wait_for(lambda: st(qol, A)["handBlocks"], "empty again: blocks again")
    qol.scene.give(A, "mace")
    qol.con.run(f"item replace entity {A} weapon.mainhand with mace")
    s = wait_for(lambda: (x := st(qol, A))["hand"] == "mace" and x["handTag"] and x, "mace tagged")
    assert s["attackSpeed"] == pytest.approx(0.6), "the mace keeps its slow speed"


def test_fast_real_hits_all_land_for_full_damage(duo):
    qol, a, b = duo
    qol.scene.clear_inv(A)
    qol.scene.give(A, "iron_sword")
    wait_for(lambda: st(qol, A)["handTag"], "sword ready")
    reset(qol, B)
    face_off(qol, a, b)
    since = qol.con.mark
    a.attack_hold(80)
    time.sleep(0.25)          # 2nd swing 0.6 s after the first: vanilla would be a weak, cooled-down hit
    a.attack_hold(80)
    hits = wait_for(lambda: [h for h in qol.con.logs("SMPCOMBAT", since) if h["event"] == "hit"], "a real hit landed")
    assert all(h["damage"] == pytest.approx(7.0) for h in hits), hits
    assert st(qol, A)["cooldown"] == pytest.approx(1.0, abs=0.01)
    kb = [k for k in qol.con.logs("SMPCOMBAT", since) if k["event"] == "knockback" and k["victim"] == B]
    assert kb, "1.8 knockback ran"
    # the first hit's hurt push, exactly 1.8: old velocity halved, 0.4 away from A (A is west: +x), +0.4 up (cap 0.4)
    k = kb[0]
    assert k["kind"] == "hurt", kb
    bx, by, bz = k["before"]
    assert k["after"] == pytest.approx([bx / 2 + 0.4, min(0.4, by / 2 + 0.4), bz / 2], abs=0.02), kb
    assert k["after"][1] > 0.3, "a standing victim gets the 1.8 lift"
    assert not [x for x in kb if x["kind"] == "extra"], "not sprinting: no extra push"


def test_sharpness_is_18(duo):
    qol, a, b = duo
    qol.scene.clear_inv(A)
    qol.scene.give(A, "diamond_sword[enchantments={sharpness:5}]")
    wait_for(lambda: st(qol, A)["handTag"], "sword ready")
    reset(qol, B)
    face_off(qol, a, b)
    since = qol.con.mark
    a.attack_hold(80)
    hit = wait_for(lambda: [h for h in qol.con.logs("SMPCOMBAT", since) if h["event"] == "hit"], "hit")[0]
    assert hit["damage"] == pytest.approx(8 + 6.25)


def test_sword_block_halves_melee_but_not_arrows(duo):
    qol, a, b = duo
    qol.scene.clear_inv(A)   # /damage by A counts as A's melee: no Sharpness sword in A's hand
    qol.scene.clear_inv(B)
    qol.scene.give(B, "iron_sword")
    wait_for(lambda: st(qol, B)["handBlocks"], "victim's sword can block")
    reset(qol, B)
    face_off(qol, a, b)
    b.grab()
    b.page.mouse.down(button="right")
    try:
        wait_for(lambda: st(qol, B)["blocking"], "B is blocking with the sword")
        qol.con.run(f"damage {B} 8 minecraft:player_attack by {A}")
        h = wait_for(lambda: (x := st(qol, B)["health"]) < 20 and x, "hurt")
        assert h == pytest.approx(20 - 4.5), "(8 + 1) / 2"
        time.sleep(0.6)
        qol.con.run(f"damage {B} 5 minecraft:arrow by {A}")
        wait_for(lambda: st(qol, B)["health"] == pytest.approx(15.5 - 5), "arrows go straight through a sword block",
                 show=lambda: st(qol, B)["health"])
        b.screenshot("combat-sword-block")
        a.screenshot("combat-sword-block-seen")
    finally:
        b.page.mouse.up(button="right")


def test_block_hit_lets_go_hits_and_blocks_again(duo):
    """Review COMBAT-11: 1.8's block-hit. Attacking while blocking with a sword used to be ignored by the modern client."""
    qol, a, b = duo
    qol.scene.clear_inv(A)
    qol.scene.clear_inv(B)
    qol.scene.give(A, "iron_sword")
    wait_for(lambda: st(qol, A)["handBlocks"], "A's sword can block")
    reset(qol, B)
    face_off(qol, a, b)
    a.grab()
    a.page.mouse.down(button="right")
    try:
        wait_for(lambda: st(qol, A)["blocking"], "A is blocking")
        since = qol.con.mark
        a.page.mouse.down()
        time.sleep(0.08)
        a.page.mouse.up()
        hits = wait_for(lambda: [h for h in qol.con.logs("SMPCOMBAT", since) if h["event"] == "hit"], "the block-hit landed")
        assert hits[0]["damage"] == pytest.approx(7.0), hits
        assert a.g.js("() => window.__smpBlockHits || 0") >= 1
        wait_for(lambda: st(qol, A)["blocking"], "the held right button blocks again")
    finally:
        a.page.mouse.up(button="right")


def test_shield_stops_arrows_and_half_of_melee(duo):
    qol, a, b = duo
    qol.scene.clear_inv(A)   # /damage by A counts as A's melee: no Sharpness sword in A's hand
    qol.scene.clear_inv(B)
    qol.con.run(f"item replace entity {B} weapon.offhand with shield")
    wait_for(lambda: st(qol, B)["offhand"] == "shield", "shield in the off hand")
    reset(qol, B)
    face_off(qol, a, b)
    b.grab()
    b.page.mouse.down(button="right")
    try:
        wait_for(lambda: st(qol, B)["blocking"], "shield up")
        time.sleep(0.4)       # the shield's own 0.25 s warm-up
        qol.con.run(f"damage {B} 6 minecraft:arrow by {A}")
        time.sleep(0.8)
        assert st(qol, B)["health"] == pytest.approx(20), "a shield stops arrows completely"
        qol.con.run(f"damage {B} 8 minecraft:player_attack by {A}")
        wait_for(lambda: st(qol, B)["health"] == pytest.approx(20 - 4.5), "half of melee: (8 - 1) x 50% blocked",
                 show=lambda: st(qol, B)["health"])
    finally:
        b.page.mouse.up(button="right")
        qol.con.run(f"item replace entity {B} weapon.offhand with air")


def test_armour_is_flat_18(duo):
    qol, a, b = duo
    qol.scene.clear_inv(A)   # /damage by A counts as A's melee: no Sharpness sword in A's hand
    qol.scene.clear_inv(B)
    for slot, item in (("head", "diamond_helmet"), ("chest", "diamond_chestplate"), ("legs", "diamond_leggings"),
                       ("feet", "diamond_boots")):
        qol.con.run(f"item replace entity {B} armor.{slot} with {item}")
    reset(qol, B)
    qol.con.run(f"damage {B} 10 minecraft:player_attack by {A}")
    wait_for(lambda: st(qol, B)["health"] == pytest.approx(20 - 10 * (1 - 0.84), abs=1e-3), "full diamond: 84%",
             show=lambda: st(qol, B)["health"])
    # PvP only (owner): a mob hit and the mace smash keep vanilla armour. Diamond 20 + toughness 8 vs 10:
    # 10 × (1 − min(20, max(4, 20 − 10 / (2 + 8/4))) / 25) = 3
    for cmd in (f"damage {B} 10 minecraft:mob_attack", f"damage {B} 10 minecraft:mace_smash by {A}"):
        reset(qol, B)
        qol.con.run(cmd)
        wait_for(lambda: st(qol, B)["health"] == pytest.approx(20 - 3, abs=1e-3), f"vanilla armour: {cmd}",
                 show=lambda: st(qol, B)["health"])
    qol.scene.clear_inv(B)


def test_regen_is_18(duo):
    qol, a, b = duo
    reset(qol, B, health=10)
    assert st(qol, B)["regenRule"] is False, "vanilla regen is off"
    h0 = st(qol, B)["health"]
    time.sleep(1.5)
    assert st(qol, B)["health"] == pytest.approx(h0), "no saturation burst"
    qol.con.clock(5)
    wait_for(lambda: st(qol, B)["health"] == pytest.approx(h0 + 1), f"half a heart after 4 s (from {h0})",
             show=lambda: (st(qol, B), qol.con.player(B)))
    p = qol.con.player(B)
    assert p["exhaustion"] >= 2.9 or p["food"] < 20 or p["saturation"] < 0.01


def test_notch_apple_is_18(duo):
    qol, a, b = duo
    qol.scene.clear_inv(B)
    reset(qol, B, health=18)
    qol.con.food(B, 10)
    qol.scene.give(B, "enchanted_golden_apple")
    qol.scene.give(B, "enchanted_golden_apple")
    time.sleep(1)                                    # past an inventory scan: apples stay vanilla, so they stack (COMBAT-10)
    assert not st(qol, B)["handTag"]
    assert st(qol, B)["handCount"] == 2, st(qol, B)
    b.grab()
    b.page.mouse.down(button="right")
    try:
        fx = wait_for(lambda: (x := st(qol, B)["effects"]) and "absorption" in x and x, "ate it", 8)
    finally:
        b.page.mouse.up(button="right")
    assert fx["regeneration"][0] == 4 and fx["absorption"][0] == 0, fx
    assert fx["resistance"][0] == 0 and fx["fire_resistance"][0] == 0


def test_rod_knocks_back_and_never_reels_players(duo):
    qol, a, b = duo
    qol.con.run(f"effect clear {B}")
    qol.scene.clear_inv(A)
    qol.scene.give(A, "fishing_rod")
    reset(qol, B)
    face_off(qol, a, b, gap=4)
    since = qol.con.mark
    a.use()
    kb = wait_for(lambda: [k for k in qol.con.logs("SMPCOMBAT", since) if k["event"] == "knockback" and k["victim"] == B],
                  "the bobber knocked B back", 6)
    assert kb
    time.sleep(0.8)
    x0 = qol.con.player(B)["x"]
    since = qol.con.mark
    a.use()                    # reel in: nothing pulls B towards A (A stands west, at smaller x)
    time.sleep(1.0)
    assert qol.con.player(B)["x"] >= x0 - 0.3, "never reeled in"
    assert [r for r in qol.con.logs("SMPCOMBAT", since) if r["event"] == "reel" and r["caught"] == B] or \
        not qol.con.logs("SMPCOMBAT", since), "a reel on a hooked player is cancelled"


def test_no_pearl_cooldown(duo):
    qol, a, b = duo
    qol.scene.clear_inv(A)
    qol.scene.give(A, "ender_pearl", 4)
    qol.scene.tp(A, X + 0.5, GROUND, Z + 0.5, facing=(X + 0.5, GROUND + 5, Z + 30))
    a.use()
    time.sleep(0.2)
    assert st(qol, A)["pearlCooldown"] == 0


def test_bow_boost(duo):
    qol, a, b = duo
    qol.scene.clear_inv(A)
    qol.scene.give(A, "bow[enchantments={punch:1}]")
    qol.scene.give(A, "arrow", 4)
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 80")
    time.sleep(0.5)
    since = qol.con.mark
    a.grab()
    a.page.mouse.down(button="right")
    a.page.wait_for_timeout(250)      # a weak draw
    a.page.mouse.up(button="right")
    boost = wait_for(lambda: [x for x in qol.con.logs("SMPCOMBAT", since) if x["event"] == "boost"], "boosted", 5)[0]
    # exactly the configured launch (0.6 + Punch 0.4 forward, 0.42 up): the self-hit adds no push of its own
    assert boost["punch"] == 1 and boost["velocity"] == pytest.approx([0, 0.42, 1.0], abs=0.01), boost
    assert not [x for x in qol.con.logs("SMPCOMBAT", since) if x["event"] == "knockback" and x["victim"] == A]


def test_switching_off_restores_vanilla(duo):
    qol, a, b = duo
    qol.scene.clear_inv(A)
    qol.scene.give(A, "iron_sword")
    wait_for(lambda: st(qol, A)["handTag"], "tagged")
    with qol.override({"legacy-combat.enabled": False}):
        s = wait_for(lambda: (x := st(qol, A))["handTag"] is None and x, "the sword is vanilla again")
        assert s["attackSpeedBase"] == 4.0 and s["regenRule"] is True and not s["handBlocks"]
        assert "minecraft:attribute_modifiers" not in qol.con.inv(A)["slots"]["0"]["components"]
    wait_for(lambda: st(qol, A)["handTag"], "on again")
