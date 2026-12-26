"""Chest shops, the core (worker A; docs/CHEST-SHOPS-PLAN.md § 4 + § 5). The transaction path B's menus call
(ShopsApi.run) driven through the `shop-run` test hook with real browser players online, plus the world around a shop:
the body's own screen, breaking, blasts, pistons, hoppers, /setblock, the display-copy sweep, the console freeze.

Every exchange counts items before and after by FULL item fingerprint (type + every component: `shop-fp-ledger`, the
players' inventories + cursors, every shop's stock/till/sign/arriving, every body's own inventory): nothing may appear
or vanish, and the display-marker count stays 0.
"""
import json
import time

import pytest

from qol_fixtures import GROUND, Box

X, Z = 7000, 1600                   # its own chunks: nothing else in the suite is out here
A, B, C = "smptester", "smpalt", "smpthird"       # A owns the shops, B buys, C stands by
BODY = (X, GROUND, Z)
AREA = Box(X - 12, GROUND - 3, Z - 12, X + 12, GROUND + 8, Z + 12)
MARK = 'custom_data={PublicBukkitValues:{"smp:shop-display":1b}}'


# --------------------------------------------------------------------------------------------------- helpers
def run(qol, who, **req):
    """One ShopsApi.run call as `who` (a fresh nonce unless given), → {"ok", "key", "count", "shop", "nonce"}."""
    r = qol.con.test("state", "shop-run", who, json.dumps(req, separators=(",", ":")))
    time.sleep(0.13)                    # under the 8-per-second rate (the rate itself is test_shops_hard's)
    return r


def shops(qol):
    return qol.con.test("state", "shops")


def shop(qol, sid):
    return next(s for s in shops(qol)["shops"] if s["id"] == sid)


def fp(qol):
    """{"players": {fp: n}, "shops": {...}, "bodies": {...}, "markers": n, "swept": n}."""
    return qol.con.test("state", "shop-fp-ledger")


def total(led) -> dict:
    out = {}
    for part in ("players", "shops", "bodies"):
        for k, v in led[part].items():
            out[k] = out.get(k, 0) + v
    return out


def conserved(qol, before, allowed=None):
    """Same totals by full fingerprint (± `allowed`, by item type prefix → delta), no display copies anywhere."""
    after = fp(qol)
    a, b = total(after), total(before)
    diff = {k: a.get(k, 0) - b.get(k, 0) for k in set(a) | set(b) if a.get(k, 0) != b.get(k, 0)}
    by_type = {}
    for k, v in diff.items():
        by_type[k.split("#")[0]] = by_type.get(k.split("#")[0], 0) + v
    names = {**before.get("names", {}), **after.get("names", {})}
    assert by_type == {k: v for k, v in (allowed or {}).items() if v}, \
        f"items appeared/vanished/changed identity: {diff} {[(k, names.get(k)) for k in diff]}"
    assert after["markers"] == 0, f"display copies escaped: {after}"
    return after


def held(qol, who, kind) -> int:
    return sum(v["amount"] for v in qol.con.inv(who)["slots"].values() if v["type"] == kind)


def put(qol, who, slot, item, n=1):
    """`slot` like hotbar.0 / inventory.3 (vanilla /item names)."""
    qol.con.run(f"item replace entity {who} {slot} with {item} {n}")
    time.sleep(0.15)


def chest(qol, owner, at=BODY, block="chest"):
    """A single chest/barrel the owner "placed" (the placer mark the real placement sets; the browser placement is
    its own test)."""
    x, y, z = at
    qol.con.run(f"setblock {x} {y} {z} {block}")
    qol.con.test("state", "shop-mark", owner, x, y, z)


def sell_shop(qol, owner=A, at=BODY, sell="diamond", pay="emerald", amount=2, price=3, stock=64, block="chest"):
    """A sell shop: `amount` × sell for `price` × pay, stocked with `stock` (owner's inventory ends empty)."""
    chest(qol, owner, at, block)
    qol.scene.clear_inv(owner)
    qol.con.test("state", "shop-sign", owner)                      # lands in hotbar 0
    put(qol, owner, "hotbar.1", sell, 1)
    put(qol, owner, "hotbar.2", pay, 1)
    x, y, z = at
    r = run(qol, owner, kind="SETUP", x=x, y=y, z=z, type="SELL", sellSlot=1, paySlot=2, amount=amount, price=price)
    assert r["ok"], r
    sid = r["shop"]
    qol.scene.clear_inv(owner)
    left = stock
    while left > 0:
        n = min(64, left)
        put(qol, owner, "hotbar.3", sell, n)
        assert run(qol, owner, kind="STOCK_IN", shop=sid, playerSlot=3)["ok"]
        left -= n
    return sid


def stand(qol, who, at=BODY, dx=2):
    x, y, z = at
    qol.con.run(f"tp {who} {x + dx + 0.5} {y} {z + 0.5} facing {x + 0.5} {y + 0.5} {z + 0.5}")
    time.sleep(0.3)


def wait_for(cond, what, timeout=10.0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if cond():
            return
        time.sleep(0.2)
    raise AssertionError(what)


def msgs(qol, mark, to=None, key=None):
    return [m for m in qol.con.logs("SMPMSG", mark) if (to is None or m["to"] == to) and (key is None or m["key"] == key)]


@pytest.fixture
def sh(qol):
    pa, pb = qol.player(A), qol.player(B)
    qol.con.test("reset", "shops")
    qol.scene.clear_area(X, Z, r=12)
    qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..40]")
    for n in (A, B):
        qol.player(n).close_any_screen()
        qol.scene.clear_inv(n)
        qol.con.food(n, 20)
        qol.con.run(f"gamemode survival {n}")
        stand(qol, n, dx=2 if n == A else -2)
    yield pa, pb
    for n in (A, B):
        qol.player(n).close_any_screen()
        qol.con.run(f"gamemode survival {n}")
    qol.con.test("reset", "shops")
    qol.scene.clear_area(X, Z, r=12)


# --------------------------------------------------------------------------------------------------- the trade
def test_setup_stock_buy_till_close_conserve_every_item(qol, sh):
    sid = sell_shop(qol, amount=2, price=3, stock=64)
    s = shop(qol, sid)
    assert s["sign"] == 1 and sum(x["amount"] for x in s["stock"]) == 64
    # the sign moved into the shop, the diamonds too: the stocked shop holds them (sell/pay templates are no items)
    put(qol, B, "hotbar.0", "emerald", 64)
    before = fp(qol)
    r = run(qol, B, kind="BUY", shop=sid, want=5)
    assert r["ok"] and r["count"] == 5, r
    assert held(qol, B, "diamond") == 10 and held(qol, B, "emerald") == 64 - 15
    assert sum(x["amount"] for x in shop(qol, sid)["till"]) == 15
    conserved(qol, before)
    # buy max: what the emeralds pay for (49 // 3 = 16 sales, 32 diamonds; the stock holds 54 -> 27 sales)
    r = run(qol, B, kind="BUY", shop=sid, want=10**6)
    assert r["ok"] and r["count"] == 16, r
    assert held(qol, B, "emerald") == 1
    conserved(qol, before)
    # the owner empties the till and the stock, then closes: everything comes back, the sign too
    assert run(qol, A, kind="TILL_OUT", shop=sid, shopSlot=0)["ok"]
    r = run(qol, A, kind="CLOSE", shop=sid)
    assert r["ok"], r
    assert held(qol, A, "diamond") == 64 - 42 and held(qol, A, "emerald") == 63
    assert not any(not x["ended"] for x in shops(qol)["shops"]), "the shop is still open"
    assert sum(1 for v in qol.con.inv(A)["slots"].values() if "sign" in v["type"]) == 1, "the sign came back"
    conserved(qol, before)
    assert qol.con.block(*BODY)["type"] == "chest", "closing leaves the chest a plain chest"


def test_refusals_change_nothing(qol, sh):
    sid = sell_shop(qol, amount=2, price=3, stock=4)
    put(qol, B, "hotbar.0", "emerald", 2)
    before = fp(qol)
    checks = [
        (B, dict(kind="BUY", shop=sid, want=1), "shop-cant-pay"),           # 2 emeralds, the price is 3
        (B, dict(kind="BUY", shop=sid, want=1, termsRev=0), "shop-price-changed"),
        (B, dict(kind="BUY", shop="nope", want=1), "shop-gone"),
        (B, dict(kind="TILL_OUT", shop=sid, shopSlot=0), "shop-not-yours"),
        (B, dict(kind="CLOSE", shop=sid), "shop-not-yours"),
        (A, dict(kind="BUY", shop=sid, want=1), "shop-own"),
    ]
    for who, req, key in checks:
        r = run(qol, who, **req)
        assert not r["ok"] and r["key"] == key, (who, req, r)
    conserved(qol, before)
    # Buy max takes what is there: 2 sales left, 30 emeralds -> 2; then sold out
    put(qol, B, "hotbar.0", "emerald", 30)
    r = run(qol, B, kind="BUY", shop=sid, want=99)
    assert r["ok"] and r["count"] == 2, r
    r = run(qol, B, kind="BUY", shop=sid, want=1)
    assert not r["ok"] and r["key"] == "shop-sold-out", r


def test_a_nonce_works_once(qol, sh):
    """H-19: a replayed or double click (same offer nonce) is refused the second time."""
    sid = sell_shop(qol, stock=8)
    put(qol, B, "hotbar.0", "emerald", 30)
    n = qol.con.test("state", "shop-nonce", B, sid)["nonce"]
    before = fp(qol)
    assert run(qol, B, kind="BUY", shop=sid, want=1, nonce=n)["ok"]
    r = run(qol, B, kind="BUY", shop=sid, want=1, nonce=n)
    assert not r["ok"], r
    other = qol.con.test("state", "shop-nonce", B, "some-other-shop")["nonce"]
    r = run(qol, B, kind="BUY", shop=sid, want=1, nonce=other)
    assert not r["ok"], ("a nonce issued for another shop", r)
    conserved(qol, before)
    assert held(qol, B, "diamond") == 2


def test_the_price_changes_under_an_open_offer(qol, sh):
    """H-3: the owner changes the price while the buyer looks at the old one: the old offer is refused."""
    sid = sell_shop(qol, amount=2, price=3, stock=8)
    rev = shop(qol, sid)["termsRev"]
    assert run(qol, A, kind="SETTINGS", shop=sid, price=9)["ok"]
    assert shop(qol, sid)["termsRev"] == rev + 1
    put(qol, B, "hotbar.0", "emerald", 30)
    before = fp(qol)
    r = run(qol, B, kind="BUY", shop=sid, want=1, termsRev=rev)
    assert not r["ok"] and r["key"] == "shop-price-changed", r
    assert run(qol, B, kind="BUY", shop=sid, want=1)["ok"]
    assert held(qol, B, "emerald") == 21
    conserved(qol, before)


def test_terms_over_nine_stacks_are_refused(qol, sh):
    """B's sliders stop at 9 stacks; a forged request past them is refused (setup and settings)."""
    chest(qol, A)
    qol.con.test("state", "shop-sign", A)
    put(qol, A, "hotbar.1", "ender_pearl", 1)      # stacks to 16
    put(qol, A, "hotbar.2", "diamond_sword", 1)    # stacks to 1
    x, y, z = BODY
    for amount, price in ((145, 1), (1, 10), (0, 1), (1, -3)):
        r = run(qol, A, kind="SETUP", x=x, y=y, z=z, type="SELL", sellSlot=1, paySlot=2, amount=amount, price=price)
        assert not r["ok"] and r["key"] == "shop-bad-terms", (amount, price, r)
    r = run(qol, A, kind="SETUP", x=x, y=y, z=z, type="SELL", sellSlot=1, paySlot=2, amount=144, price=9)
    assert r["ok"], r
    r = run(qol, A, kind="SETTINGS", shop=r["shop"], price=10)
    assert not r["ok"] and r["key"] == "shop-bad-terms", r


def test_creative_spectator_far_away_and_another_screen_are_refused(qol, sh):
    sid = sell_shop(qol, stock=8)
    put(qol, B, "hotbar.0", "emerald", 30)
    before = fp(qol)
    for mode in ("creative", "spectator"):                     # H-28
        qol.con.run(f"gamemode {mode} {B}")
        time.sleep(0.3)
        r = run(qol, B, kind="BUY", shop=sid, want=1)
        assert not r["ok"] and r["key"] == "shop-mode", (mode, r)
    qol.con.run(f"gamemode survival {B}")
    qol.con.run(f"tp {B} {X + 20.5} {GROUND} {Z + 0.5}")
    time.sleep(0.3)
    r = run(qol, B, kind="BUY", shop=sid, want=1)
    assert not r["ok"] and r["key"] == "shop-too-far", r
    stand(qol, B, dx=-2)
    conserved(qol, before)


# --------------------------------------------------------------------------------------------------- the body
def test_nobody_opens_the_body_itself(qol, sh):
    """H-29b: the shop body's own chest screen never opens: not for a visitor, not the owner, not a spectator."""
    pa, pb = sh
    sell_shop(qol, stock=8)
    for p, mode in ((pb, "survival"), (pa, "survival"), (pb, "spectator"), (pb, "creative")):
        qol.con.run(f"gamemode {mode} {p.name}")
        stand(qol, p.name, dx=2 if p is pa else -2)
        n = len(p.g.screens)
        p.aim(X + (2 if p is pa else -2), GROUND, Z, at=BODY, dy=0.5)
        p.use()
        time.sleep(1.2)
        # (the shop's own menu may open: worker B's screen, its own inventory; the body's inventory never has a viewer)
        assert qol.con.container(*BODY)["viewers"] == 0, (p.name, mode, p.g.screens[n:])
        qol.con.run(f"gamemode survival {p.name}")
        p.close_any_screen()


def test_breaking(qol, sh):
    """H-11 + break rules: a visitor can't; the owner can't while it holds anything (the menu's Close does that);
    an empty shop breaks and hands the sign back."""
    sid = sell_shop(qol, stock=8)
    before = fp(qol)
    for who in (B, A):
        mark = qol.con.mark
        r = qol.con.test("break", who, *BODY)
        assert not r["broke"] and r["after"] == "chest", (who, r)
        assert msgs(qol, mark, who), "a refusal says why"
    conserved(qol, before)
    assert run(qol, A, kind="STOCK_OUT", shop=sid, shopSlot=0)["ok"]
    x, y, z = BODY
    around = qol.ledger(Box(x - 8, y - 2, z - 8, x + 8, y + 6, z + 8))          # players, containers and the ground
    chests = around.totals().get("chest", 0)
    r = qol.con.test("break", A, *BODY)
    assert r["broke"], r
    s = shop(qol, sid)
    assert s["ended"] and s["sign"] == 0
    # the chest itself drops as a block (vanilla): exactly one, on the ground or already picked up (whether A stands
    # close enough to pick it up depends on how it bounces, so nothing here waits for that)
    assert around.totals().get("chest", 0) == chests + 1
    # the sign went straight into the owner's inventory
    assert sum(1 for v in qol.con.inv(A)["slots"].values() if "sign" in v["type"]) == 1
    qol.con.run(f"kill @e[type=item,x={x},y={y},z={z},distance=..12]")          # a chest still lying there
    conserved(qol, before, allowed={"chest": held(qol, A, "chest") + held(qol, B, "chest")})


def test_blasts_pistons_and_fire_leave_it_alone(qol, sh):
    """H-9: TNT next to it, a piston pushing it, fire on a barrel shop."""
    sid = sell_shop(qol, stock=8)
    bar = sell_shop(qol, at=(X, GROUND, Z + 4), stock=8, block="barrel")
    for n in (A, B):                                            # clear of the blast: whoever stood beside it could pick
        stand(qol, n, dx=30)                                    # up the crater's dirt, which the ledger counts (12-26)
    before = fp(qol)
    qol.con.run(f"summon tnt {X + 1} {GROUND} {Z} {{fuse:1}}")
    time.sleep(1.5)
    assert qol.con.block(*BODY)["type"] == "chest"
    qol.con.run(f"setblock {X - 1} {GROUND} {Z} piston[facing=east]")
    qol.con.run(f"setblock {X - 2} {GROUND} {Z} redstone_block")
    time.sleep(1)
    assert qol.con.block(*BODY)["type"] == "chest", "the piston moved the body"
    qol.con.run(f"setblock {X - 1} {GROUND} {Z + 4} fire")
    qol.con.run(f"setblock {X + 1} {GROUND} {Z + 4} fire")
    time.sleep(6)
    assert qol.con.block(X, GROUND, Z + 4)["type"] == "barrel"
    for i in (sid, bar):
        assert not shop(qol, i)["ended"] and not shop(qol, i)["lost"]
    qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..12]")
    conserved(qol, before)


def test_setblock_makes_it_lost_and_the_owner_collects_from_anywhere(qol, sh):
    """H-10: the body goes some other way: the shop turns lost, its contents stay for the owner."""
    sid = sell_shop(qol, stock=20)
    before = fp(qol)
    qol.con.run(f"setblock {X} {GROUND} {Z} air")
    qol.con.test("state", "shop-stale")
    assert shop(qol, sid)["lost"]
    qol.con.run(f"tp {A} {X + 300.5} {GROUND} {Z + 0.5}")
    time.sleep(0.5)
    r = run(qol, A, kind="COLLECT_LOST", shop=sid)
    assert r["ok"], r
    assert held(qol, A, "diamond") == 20
    conserved(qol, before)
    stand(qol, A)


def test_hoppers_feed_a_sell_shop_and_nothing_comes_out(qol, sh):
    """H-5, H-6, H-12b: a hopper pushing the shop's item is moved into "arriving"; it only becomes stock after the
    third world save and 10 minutes. A hopper under the shop takes nothing; the wrong item stays in its hopper; a buy shop takes
    nothing from hoppers."""
    sid = sell_shop(qol, stock=2)
    x, y, z = BODY
    qol.con.run(f"setblock {x} {y - 1} {z} hopper")                       # under it: would pull
    qol.con.run(f"setblock {x} {y + 1} {z} hopper[facing=down]")           # above it: pushes in
    qol.con.run(f"item replace block {x} {y + 1} {z} container.0 with diamond 5")
    qol.con.run(f"item replace block {x} {y + 1} {z} container.1 with dirt 3")
    before = fp(qol)
    wait_for(lambda: shop(qol, sid)["arriving"] == 5, f"arriving: {shop(qol, sid)}", timeout=15)
    hop = qol.con.container(x, y + 1, z)["slots"]
    assert [v["type"] for v in hop.values()] == ["dirt"], hop
    assert qol.con.container(x, y - 1, z)["slots"] == {}, "the hopper under it pulled something"
    s = shop(qol, sid)
    assert sum(i["amount"] for i in s["stock"]) == 2, "arriving items are no stock yet"
    qol.con.run("save-all")
    time.sleep(1.5)
    qol.con.run("save-all")
    time.sleep(1.5)
    qol.con.run("save-all")
    time.sleep(1.5)
    assert shop(qol, sid)["arriving"] == 5, "three saves but not the time yet (2x the autosave interval, red team #3)"
    qol.con.clock(601)
    qol.con.run("save-all")
    wait_for(lambda: shop(qol, sid)["arriving"] == 0, f"still arriving after three saves and the time: {shop(qol, sid)}")
    assert sum(i["amount"] for i in shop(qol, sid)["stock"]) == 7
    # fp-ledger counts players + shops + bodies: the hopper's diamonds moved into the shop (out of the ledger's sight)
    conserved(qol, before, allowed={"diamond": 5})


def test_display_copies_are_swept(qol, sh):
    """H-23/H-36: an item carrying the display marker that turns up in a real inventory is deleted, and counted."""
    pa, pb = sh
    swept = shops(qol)["swept"]
    qol.con.run(f"give {B} diamond[{MARK}] 3")
    time.sleep(0.4)
    pb.key("e")                                                 # opening an inventory sweeps it
    time.sleep(1)
    pb.close_screen()                                           # (the own inventory: the server can't close it)
    qol.con.run(f"setblock {X + 3} {GROUND} {Z + 3} chest")
    qol.con.run(f"item replace block {X + 3} {GROUND} {Z + 3} container.0 with diamond[{MARK}] 2")
    pb.aim(X + 3, GROUND, Z + 1, at=(X + 3, GROUND, Z + 3), dy=0.5)
    pb.use()
    time.sleep(1.2)
    pb.close_any_screen()
    assert held(qol, B, "diamond") == 0
    assert qol.con.container(X + 3, GROUND, Z + 3)["slots"] == {}
    assert shops(qol)["swept"] == swept + 5
    assert fp(qol)["markers"] == 0


# --------------------------------------------------------------------------------------------------- the freeze
def test_console_freeze_thaw_and_the_backup_lease(qol, sh):
    sid = sell_shop(qol, stock=8)
    put(qol, B, "hotbar.0", "emerald", 30)
    before = fp(qol)
    qol.con.run("smppolish shops freeze backup 60", expect="shops frozen: backup")
    r = run(qol, B, kind="BUY", shop=sid, want=1)
    assert not r["ok"] and r["key"] == "shop-frozen", r
    qol.con.run("smppolish shops thaw backup", expect="shops thawed: backup")
    assert run(qol, B, kind="BUY", shop=sid, want=1)["ok"]
    # the backup container dies mid-backup: nobody thaws, the lease does
    qol.con.run("smppolish shops freeze backup 60", expect="shops frozen: backup")
    mark = qol.con.mark
    qol.con.clock(61)
    wait_for(lambda: not shops(qol)["frozen"], "the lease never ran out")
    assert any(l.get("event") == "alert" for l in qol.con.logs("SMPSHOP", mark)), "the ops weren't told"
    assert run(qol, B, kind="BUY", shop=sid, want=1)["ok"]
    conserved(qol, before)
    lines = qol.con.test("state", "shop-audit")["lines"]
    assert any("diamond" in l for l in lines), lines
