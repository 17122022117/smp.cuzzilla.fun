"""/vault: 9 private slots, kept forever, opened anywhere (not in combat). Real browser clicks.

Exploit focus (item ledger everywhere): no dupe through close/reopen spam, disconnect or death with the vault open,
a restart mid-way; a vault survives death; nobody else's vault can be opened; combat lock.
"""
import time

import pytest

from qol_fixtures import GROUND, Box

X, Z = 440, 0
AREA = Box(X - 8, GROUND - 3, Z - 8, X + 8, GROUND + 8, Z + 8)
OWNER, OTHER = "smptester", "smpalt"


@pytest.fixture
def vp(qol):
    p = qol.player(OWNER)
    qol.player(OTHER)
    qol.con.test("reset", "vaults")
    qol.con.test("reset", "graves")
    qol.scene.clear_area(X, Z, r=8)
    for n in (OWNER, OTHER):
        qol.scene.clear_inv(n)
        qol.con.food(n, 20)
        qol.player(n).close_any_screen()
    qol.con.run(f"tp {OWNER} {X + 0.5} {GROUND} {Z + 0.5}")
    qol.con.run(f"tp {OTHER} {X + 3.5} {GROUND} {Z + 0.5}")
    qol.con.clock(60)                                       # no combat from earlier tests
    yield p
    p.close_any_screen()


def vault(qol, name):
    return qol.con.test("state", "vault", name)


def vault_types(qol, name):
    return [s.get("type") for s in vault(qol, name)["slots"] if s]


def open_vault(qol, p):
    p.open_screen(lambda: p.chat("/vault"))
    st = qol.con.player(p.name)
    assert st["open"] == "CHEST" and "vault" in st["openTitle"], st


HOTBAR0 = 9 + 27                                            # in a 1-row screen: container 0-8, main 9-35, hotbar 36-44


def test_store_close_reopen_and_it_stays(qol, vp):
    qol.con.run(f"item replace entity {OWNER} hotbar.0 with diamond 10")
    qol.con.run(f"item replace entity {OWNER} hotbar.1 with "
                f'shulker_box[container=[{{slot:0,item:{{id:"minecraft:emerald",count:5}}}}]]')
    led = qol.ledger(AREA)
    before = led.totals()
    open_vault(qol, vp)
    vp.move(vp.container_slot_xy(1, HOTBAR0), vp.container_slot_xy(1, 0))
    vp.move(vp.container_slot_xy(1, HOTBAR0 + 1), vp.container_slot_xy(1, 1))
    time.sleep(0.4)
    vp.close_screen()
    assert sorted(vault_types(qol, OWNER)) == ["diamond", "shulker_box"]
    led.assert_conserved(before)                             # emeralds inside the shulker counted too
    open_vault(qol, vp)
    vp.move(vp.container_slot_xy(1, 0), vp.container_slot_xy(1, HOTBAR0 + 5))   # one back out
    time.sleep(0.4)
    vp.close_screen()
    assert len(vault_types(qol, OWNER)) == 1
    led.assert_conserved(before)


def test_the_vault_survives_death_and_a_restart(qol, vp):
    qol.con.run(f"item replace entity {OWNER} hotbar.0 with gold_ingot 7")
    open_vault(qol, vp)
    vp.move(vp.container_slot_xy(1, HOTBAR0), vp.container_slot_xy(1, 0))
    time.sleep(0.4)
    assert vault_types(qol, OWNER) == ["gold_ingot"]
    vp.close_screen()
    qol.con.run("gamerule immediate_respawn true")
    try:
        qol.con.run(f"kill {OWNER}")
        time.sleep(2)
    finally:
        qol.con.run("gamerule immediate_respawn false")
    assert vault_types(qol, OWNER) == ["gold_ingot"]
    assert not [g for g in qol.con.test("state", "graves") if g["owner"] == OWNER], "nothing else to drop: no grave"
    qol.restart_server()
    assert vault_types(qol, OWNER) == ["gold_ingot"]


def test_disconnect_and_death_with_the_vault_open_never_dupe(qol, vp):
    qol.con.run(f"item replace entity {OWNER} hotbar.0 with iron_ingot 20")
    led = qol.ledger(AREA)
    before = led.totals()
    open_vault(qol, vp)
    vp.move(vp.container_slot_xy(1, HOTBAR0), vp.container_slot_xy(1, 0))
    time.sleep(0.3)
    qol.con.run(f"kick {OWNER} test")                         # straight after the move
    vp.page.reload()
    vp.g.in_world = False
    vp.g.wait_until(lambda: vp.g.in_world, "back in the world")
    vp.page.wait_for_timeout(2500)
    led.assert_conserved(before)
    # death with an item on the cursor taken from the vault: it drops into the grave, the vault no longer has it
    qol.con.run(f"tp {OWNER} {X + 0.5} {GROUND} {Z + 0.5}")
    open_vault(qol, vp)
    vp.click(vp.container_slot_xy(1, 0))                      # pick the iron up onto the cursor
    time.sleep(0.4)
    assert (qol.con.inv(OWNER)["cursor"] or {}).get("type") == "iron_ingot"
    qol.con.run("gamerule immediate_respawn true")
    try:
        qol.con.run(f"kill {OWNER}")
        time.sleep(2.5)
    finally:
        qol.con.run("gamerule immediate_respawn false")
    led.assert_conserved(before)
    assert vault_types(qol, OWNER) == []


def test_open_close_spam_keeps_every_item(qol, vp):
    qol.con.run(f"item replace entity {OWNER} hotbar.0 with redstone 64")
    qol.con.run(f"item replace entity {OWNER} hotbar.1 with lapis_lazuli 64")
    led = qol.ledger(AREA)
    before = led.totals()
    for i in range(6):
        vp.chat("/vault")
        time.sleep(0.3)
        vp.move(vp.container_slot_xy(1, HOTBAR0 + (i % 2)), vp.container_slot_xy(1, i % 2))
        vp.move(vp.container_slot_xy(1, i % 2), vp.container_slot_xy(1, HOTBAR0 + (i % 2)))
        vp.page.keyboard.press("Escape")
        time.sleep(0.2)
    led.assert_conserved(before)


def test_combat_lock_and_a_fight_closes_the_vault(qol, vp):
    other = qol.player(OTHER)
    open_vault(qol, vp)
    qol.con.run(f"damage {OWNER} 1 minecraft:player_attack by {OTHER}")
    time.sleep(0.6)
    assert qol.con.player(OWNER)["open"] == "CRAFTING", "a fight must close the vault"
    mark = qol.con.mark
    vp.chat("/vault")
    other.chat("/vault")                                       # the attacker is locked too
    time.sleep(0.8)
    keys = {(m["to"], m["key"]) for m in qol.con.logs("SMPMSG", mark)}
    assert (OWNER, "vault-combat") in keys and (OTHER, "vault-combat") in keys, keys
    qol.con.clock(16)
    open_vault(qol, vp)


def test_each_player_only_ever_sees_their_own_vault(qol, vp):
    qol.con.run(f"item replace entity {OWNER} hotbar.0 with nether_star 1")
    open_vault(qol, vp)
    vp.move(vp.container_slot_xy(1, HOTBAR0), vp.container_slot_xy(1, 0))
    time.sleep(0.4)
    assert vault_types(qol, OWNER) == ["nether_star"]
    vp.close_screen()
    other = qol.player(OTHER)
    open_vault(qol, other)
    assert vault_types(qol, OTHER) == [] and vault_types(qol, OWNER) == ["nether_star"]
    other.close_screen()


def test_hint_after_the_first_death(qol, vp):
    qol.con.test("hints", OWNER)
    mark = qol.con.mark
    qol.con.run("gamerule immediate_respawn true")
    try:
        qol.con.run(f"kill {OWNER}")
        time.sleep(3)
    finally:
        qol.con.run("gamerule immediate_respawn false")
    for _ in range(4):                                       # (a round every 10 s: here at once, until the grave's line is through)
        qol.con.test("state", "nudges", OWNER)
        time.sleep(2)
    got = [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == OWNER and m["key"] == "hint-vault"]
    assert len(got) == 1, qol.con.logs("SMPMSG", mark)
    qol.brand.assert_ok(got)
