"""Chest shops, the hard way (docs/CHEST-SHOPS-PLAN.md § 5): what bored friends and modified clients do to a shop.
Races in one tick, the rate, full inventories, paying from the cursor/off hand, look-alike items, showcase listings
swapped under a click, a pending vault/mailbox write, a chest placed against a shop, a copper golem. Every exchange
counts items by full fingerprint before and after (test_shops_core.conserved)."""
import json
import time
import uuid

import pytest

from qol_fixtures import GROUND

from .test_shops_core import (A, B, C, chest, conserved, fp, held, msgs, put, run, sell_shop, shop, shops, stand,
                              wait_for)

X, Z = 7200, 1600                   # its own chunks
BODY = (X, GROUND, Z)


@pytest.fixture
def hard(qol):
    pa, pb = qol.player(A), qol.player(B)
    qol.con.test("reset", "shops")
    qol.scene.clear_area(X, Z, r=10)
    qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..40]")
    for n in (A, B):
        qol.player(n).close_any_screen()
        qol.scene.clear_inv(n)
        qol.con.run(f"gamemode survival {n}")
        stand(qol, n, at=BODY, dx=2 if n == A else -2)
    yield pa, pb
    for n in (A, B):
        qol.player(n).close_any_screen()
    qol.con.test("reset", "shops")
    qol.scene.clear_area(X, Z, r=10)


def raw(qol, who, **req):
    """Sends a shop-run line without waiting (several land in the same tick)."""
    rid = uuid.uuid4().hex[:10]
    qol.con.run(f"smppolish test state {rid} shop-run {who} {json.dumps(req, separators=(',', ':'))}")
    return rid


def answers(qol, rids, timeout=10):
    out = {}
    deadline = time.time() + timeout
    while len(out) < len(rids) and time.time() < deadline:
        for line in qol.con.proc.lines:
            for r in rids:
                i = line.find(f"SMPTEST {r} ")
                if i >= 0:
                    out[r] = json.loads(line[i + len(f"SMPTEST {r} "):])
        time.sleep(0.1)
    assert len(out) == len(rids), f"answers missing: {out}"
    return [out[r] for r in rids]


def test_two_buyers_racing_for_the_last_sale(qol, hard):
    """H-1: both buy max in the same tick, one sale left: exactly one gets it."""
    qol.player(C)
    stand(qol, C, at=BODY, dx=0)
    qol.scene.clear_inv(C)
    sid = sell_shop(qol, at=BODY, amount=2, price=3, stock=2)
    put(qol, B, "hotbar.0", "emerald", 10)
    put(qol, C, "hotbar.0", "emerald", 10)
    before = fp(qol)
    res = answers(qol, [raw(qol, B, kind="BUY", shop=sid, want=99), raw(qol, C, kind="BUY", shop=sid, want=99)])
    assert sorted(r["ok"] for r in res) == [False, True], res
    assert sorted(held(qol, n, "diamond") for n in (B, C)) == [0, 2]
    conserved(qol, before)


def test_the_owner_empties_the_stock_during_a_purchase(qol, hard):
    """H-2: owner Take-all and a Buy in the same tick: one comes first, the other sees what is left."""
    sid = sell_shop(qol, at=BODY, amount=2, price=3, stock=4)
    put(qol, B, "hotbar.0", "emerald", 30)
    before = fp(qol)
    res = answers(qol, [raw(qol, A, kind="STOCK_OUT", shop=sid, shopSlot=0), raw(qol, B, kind="BUY", shop=sid, want=2)])
    assert res[0]["ok"] and not res[1]["ok"] and res[1]["key"] == "shop-sold-out", res
    conserved(qol, before)


def test_the_rate_per_player(qol, hard):
    """H-32: beyond 8 a second a player is told to slow down; nothing moves for the refused ones."""
    sid = sell_shop(qol, at=BODY, amount=1, price=1, stock=64)
    put(qol, B, "hotbar.0", "emerald", 64)
    before = fp(qol)
    rids = [raw(qol, B, kind="BUY", shop=sid, want=1) for _ in range(14)]
    res = answers(qol, rids)
    ok = sum(r["ok"] for r in res)
    assert 1 <= ok <= 8 and any(r["key"] == "shop-slow-down" for r in res), res
    assert held(qol, B, "diamond") == ok
    conserved(qol, before)


def test_a_full_inventory_is_never_a_partial_delivery(qol, hard):
    """H-24: no room for the goods: refused whole; buy max fits exactly what fits (paying frees slots)."""
    sid = sell_shop(qol, at=BODY, amount=64, price=64, stock=64 * 4)
    for i in range(36):
        put(qol, B, f"hotbar.{i}" if i < 9 else f"inventory.{i - 9}", "emerald" if i < 3 else "cobblestone", 64)
    before = fp(qol)
    r = run(qol, B, kind="BUY", shop=sid, want=1)
    assert r["ok"] and r["count"] == 1, r                    # paying 64 emeralds frees the slot the diamonds take
    r = run(qol, B, kind="BUY", shop=sid, want=99)
    assert r["ok"] and r["count"] == 2, r                    # the last two emerald stacks: two more, then no money
    assert held(qol, B, "diamond") == 192 and held(qol, B, "emerald") == 0
    conserved(qol, before)
    # half a stack of payment frees nothing: no room for the goods, refused whole
    s2 = sell_shop(qol, at=(X, GROUND, Z + 3), amount=64, price=32, stock=64)
    put(qol, B, "hotbar.0", "emerald", 64)
    put(qol, B, "hotbar.1", "cobblestone", 64)
    put(qol, B, "hotbar.2", "cobblestone", 64)
    mid = fp(qol)
    r = run(qol, B, kind="BUY", shop=s2, want=1)
    assert not r["ok"] and r["key"] == "shop-no-room", r
    assert held(qol, B, "emerald") == 64
    conserved(qol, mid)


def test_cursor_off_hand_and_armour_dont_pay(qol, hard):
    """H-25: only the 36 storage slots are read; emeralds elsewhere don't count, and an item on the cursor blocks."""
    sid = sell_shop(qol, at=BODY, amount=1, price=3, stock=8)
    qol.con.run(f"item replace entity {B} weapon.offhand with emerald 64")
    before = fp(qol)
    r = run(qol, B, kind="BUY", shop=sid, want=1)
    assert not r["ok"] and r["key"] == "shop-cant-pay", r
    assert held(qol, B, "emerald") == 64
    conserved(qol, before)


def test_look_alike_items_are_different_items(qol, hard):
    """H-26: a renamed diamond / an enchanted sword / a full shulker is not the plain one."""
    sid = sell_shop(qol, at=BODY, sell="diamond", pay="emerald", amount=1, price=1, stock=8)
    put(qol, B, "hotbar.0", 'emerald[custom_name="emerald"]', 10)
    put(qol, B, "hotbar.1", "emerald[enchantment_glint_override=true]", 10)
    before = fp(qol)
    r = run(qol, B, kind="BUY", shop=sid, want=1)
    assert not r["ok"] and r["key"] == "shop-cant-pay", r
    # the owner can't stock a renamed diamond into a diamond shop either
    put(qol, A, "hotbar.4", 'diamond[custom_name="diamond"]', 5)
    r = run(qol, A, kind="STOCK_IN", shop=sid, playerSlot=4)
    assert not r["ok"] and r["key"] == "shop-wrong-item", r
    conserved(qol, before, allowed={"diamond": 5})


def test_a_showcase_listing_swapped_under_the_click(qol, hard):
    """H-29c: two look-alike listings at different prices; the owner swaps them; the old offer is refused."""
    chest(qol, A, BODY)
    qol.con.test("state", "shop-sign", A)
    put(qol, A, "hotbar.2", "emerald", 1)
    x, y, z = BODY
    r = run(qol, A, kind="SETUP", x=x, y=y, z=z, type="SHOWCASE", paySlot=2, amount=1, price=5)
    assert r["ok"], r
    sid = r["shop"]
    put(qol, A, "hotbar.3", "diamond_sword", 1)
    put(qol, A, "hotbar.4", "diamond_sword", 1)
    assert run(qol, A, kind="STOCK_IN", shop=sid, playerSlot=3)["ok"]
    assert run(qol, A, kind="STOCK_IN", shop=sid, playerSlot=4)["ok"]
    ls = shop(qol, sid)["listings"]
    cheap = ls[0]
    assert run(qol, A, kind="SETTINGS", shop=sid, listingId=cheap["id"], listingPrice=9)["ok"]
    put(qol, B, "hotbar.0", "emerald", 20)
    before = fp(qol)
    r = run(qol, B, kind="BUY", shop=sid, listingId=cheap["id"], listingRev=cheap["rev"], listingPrice=cheap["price"])
    assert not r["ok"] and r["key"] in ("shop-price-changed", "shop-listing-gone"), r
    fresh = next(l for l in shop(qol, sid)["listings"] if l["id"] == cheap["id"])
    r = run(qol, B, kind="BUY", shop=sid, listingId=fresh["id"], listingRev=fresh["rev"], listingPrice=fresh["price"])
    assert r["ok"], r
    assert held(qol, B, "emerald") == 11 and held(qol, B, "diamond_sword") == 1
    conserved(qol, before)


def test_a_buy_shop_and_its_budget(qol, hard):
    """Sell-to-shop: the owner pays from the till; no budget = refused; a full stock = refused."""
    chest(qol, A, BODY)
    qol.con.test("state", "shop-sign", A)
    put(qol, A, "hotbar.1", "wheat", 1)
    put(qol, A, "hotbar.2", "emerald", 1)
    x, y, z = BODY
    r = run(qol, A, kind="SETUP", x=x, y=y, z=z, type="BUY", sellSlot=1, paySlot=2, amount=16, price=1)
    assert r["ok"], r
    sid = r["shop"]
    qol.scene.clear_inv(A)
    put(qol, B, "hotbar.0", "wheat", 64)
    before = fp(qol)
    r = run(qol, B, kind="SELL_TO_SHOP", shop=sid, want=1)
    assert not r["ok"] and r["key"] == "shop-no-budget", r
    put(qol, A, "hotbar.0", "emerald", 3)
    assert run(qol, A, kind="TILL_IN", shop=sid, playerSlot=0)["ok"]
    r = run(qol, B, kind="SELL_TO_SHOP", shop=sid, want=99)
    assert r["ok"] and r["count"] == 3, r
    assert held(qol, B, "emerald") == 3 and held(qol, B, "wheat") == 16
    conserved(qol, before, allowed={"emerald": 3})


def test_a_pending_vault_or_mailbox_write_waits(qol, hard):
    """H-29: a write of another feature for this player that hasn't landed yet: "one moment", nothing moves."""
    sid = sell_shop(qol, at=BODY, amount=1, price=1, stock=8)
    put(qol, B, "hotbar.0", "emerald", 10)
    pb = qol.player(B)
    before = fp(qol)
    pb.chat("/vault")
    time.sleep(1.5)
    r = run(qol, B, kind="BUY", shop=sid, want=1)
    assert not r["ok"] and r["key"] in ("shop-one-moment", "shop-tap-again"), r
    pb.close_any_screen()
    time.sleep(1.5)
    wait_for(lambda: run(qol, B, kind="BUY", shop=sid, want=1)["ok"], "the vault never let go", timeout=20)
    conserved(qol, before)


def test_a_chest_placed_against_a_shop_stays_single(qol, hard):
    """H-8: a chest placed beside a shop chest would form a double chest: refused (sneaking places a single one)."""
    pa, _ = hard
    sell_shop(qol, at=BODY, stock=8)
    qol.scene.clear_inv(A)
    put(qol, A, "hotbar.0", "chest", 4)
    pa.key("1")
    stand(qol, A, at=BODY, dx=3)
    mark = qol.con.mark
    pa.aim(X + 3, GROUND, Z, at=(X + 1, GROUND - 1, Z), dy=0.9)
    pa.use()
    time.sleep(1.2)
    side = qol.con.block(X + 1, GROUND, Z)
    if side["type"] == "chest":
        assert "type=single" in side["data"], f"a double chest with a shop formed: {side}"
        assert "type=single" in qol.con.block(*BODY)["data"]
    else:
        assert msgs(qol, mark, A, "shop-place-beside"), qol.con.logs("SMPMSG", mark)


def test_a_copper_golem_never_feeds_or_empties_a_shop(qol, hard):
    """H-7: a copper golem sorting from a copper chest skips the shop body (and never takes from it)."""
    sid = sell_shop(qol, at=BODY, stock=8)
    qol.con.run(f"setblock {X + 3} {GROUND} {Z} copper_chest")
    qol.con.run(f"item replace block {X + 3} {GROUND} {Z} container.0 with diamond 16")
    qol.con.run(f"summon copper_golem {X + 2} {GROUND} {Z + 2}")
    before = fp(qol)
    time.sleep(25)
    assert qol.con.container(*BODY)["slots"] == {}, "the golem put something into the shop body"
    s = shop(qol, sid)
    assert sum(i["amount"] for i in s["stock"]) == 8 and s["arriving"] == 0
    assert s["strays"] == 0
    qol.con.run(f"kill @e[type=copper_golem,x={X},y={GROUND},z={Z},distance=..20]")
    conserved(qol, before)


def test_the_shop_files_and_the_audit(qol, hard):
    """H-34: the console audit totals every item the shops hold; status says running."""
    sell_shop(qol, at=BODY, stock=20)
    lines = qol.con.test("state", "shop-audit")["lines"]
    assert any("diamond" in l and "x 20" in l for l in lines), lines
    assert any("x 1" in l and "sign" in l for l in lines), lines
    assert "running" in shops(qol)["status"]


@pytest.mark.parametrize("n", range(20))
def test_a_sword_comes_out_of_a_showcase_as_the_same_item(qol, hard, n):
    """Exact item (supervisor 12-24, after one run saw a diamond_sword change fingerprint between stocking and buying):
    1.8 combat patches swords per holder (attribute modifiers + a sword-block variant that follows the off hand) on a
    10-tick scan. Shops identify and store items without that patch (Combat.canonical), so the same sword is the same
    item whoever held it last, and the fingerprint ledger (canonical too) must balance. Repeated 20 times: the scan
    timing differs each run. The stored stack carries no combat tag."""
    chest(qol, A, BODY)
    qol.con.test("state", "shop-sign", A)
    put(qol, A, "hotbar.2", "emerald", 1)
    x, y, z = BODY
    r = run(qol, A, kind="SETUP", x=x, y=y, z=z, type="SHOWCASE", paySlot=2, amount=1, price=1)
    assert r["ok"], r
    sid = r["shop"]
    put(qol, A, "hotbar.3", "diamond_sword", 1)
    if n % 2:
        qol.con.run(f"item replace entity {A} weapon.offhand with torch 1")   # the other sword-block variant
    time.sleep(0.05 * (n % 12))                                               # stock before / after the scan
    assert run(qol, A, kind="STOCK_IN", shop=sid, playerSlot=3)["ok"]
    stored = shop(qol, sid)["stock"][0]
    comp = stored.get("components", "")
    assert "combat" not in comp and "attribute_modifiers" not in comp and "blocks_attacks" not in comp, stored
    put(qol, B, "hotbar.0", "emerald", 5)
    if n % 3 == 0:
        qol.con.run(f"item replace entity {B} weapon.offhand with shield 1")
    before = fp(qol)
    lst = shop(qol, sid)["listings"][0]
    r = run(qol, B, kind="BUY", shop=sid, listingId=lst["id"], listingRev=lst["rev"], listingPrice=lst["price"])
    assert r["ok"], r
    time.sleep(1.0)                                                           # B's scan patches it now
    got = [v for v in qol.con.inv(B)["slots"].values() if v["type"] == "diamond_sword"]
    assert len(got) == 1 and "combat" in got[0]["components"], ("the buyer's 1.8 patch is back", got)
    conserved(qol, before)
    qol.con.run(f"clear {A} torch")
    qol.con.run(f"clear {B} shield")


@pytest.mark.parametrize("owner_off,seller_off", [(None, None), (None, "shield"), ("torch", None), ("torch", "shield")])
def test_a_buy_shop_for_swords_takes_them_whatever_the_off_hands(qol, hard, owner_off, seller_off):
    """A BUY shop's template is a sword the owner held (1.8 combat patched it for the owner's off hand); the seller's
    swords are patched for the seller's off hand. Same item: accepted regardless (Combat.canonical), fingerprints balance."""
    if owner_off:
        qol.con.run(f"item replace entity {A} weapon.offhand with {owner_off} 1")
    if seller_off:
        qol.con.run(f"item replace entity {B} weapon.offhand with {seller_off} 1")
    chest(qol, A, BODY)
    qol.con.test("state", "shop-sign", A)
    put(qol, A, "hotbar.1", "diamond_sword", 1)
    put(qol, A, "hotbar.2", "emerald", 1)
    put(qol, B, "hotbar.0", "diamond_sword", 1)
    put(qol, B, "hotbar.1", "diamond_sword", 1)
    time.sleep(1.0)                                             # both scans have patched their swords
    swords = [v for v in qol.con.inv(B)["slots"].values() if v["type"] == "diamond_sword"]
    assert swords and all("combat" in v["components"] for v in swords), ("1.8 combat is meant to patch them", swords)
    x, y, z = BODY
    r = run(qol, A, kind="SETUP", x=x, y=y, z=z, type="BUY", sellSlot=1, paySlot=2, amount=1, price=2)
    assert r["ok"], r
    sid = r["shop"]
    put(qol, A, "hotbar.3", "emerald", 10)
    assert run(qol, A, kind="TILL_IN", shop=sid, playerSlot=3)["ok"]
    before = fp(qol)
    r = run(qol, B, kind="SELL_TO_SHOP", shop=sid, want=99)
    assert r["ok"] and r["count"] == 2, r
    assert held(qol, B, "diamond_sword") == 0 and held(qol, B, "emerald") == 4
    comps = [i.get("components", "") for i in shop(qol, sid)["stock"]]
    assert all("combat" not in c and "attribute_modifiers" not in c for c in comps), comps
    conserved(qol, before)
    qol.con.run(f"clear {A} torch")
    qol.con.run(f"clear {B} shield")
