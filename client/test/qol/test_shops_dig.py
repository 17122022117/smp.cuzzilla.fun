"""Digging up a shop by hand (docs/CHEST-SHOPS-PLAN.md § 3.8): only its owner, only with nothing in it, and every item exactly once.

The digging is real here: the packets a client sends while the button is held, not the `break` hook (which breaks the block itself and so
never showed that no digging could start). Phone, controller and mouse: test_shops_inputs.py. Under a stranger's base: test_bases_own.py.
"""
import time
import uuid

import pytest

from qol_fixtures import GROUND

from .test_bases import A, B, C, X, Z, Hands, held, lying, reset, said, tp
from .test_bases_raid import DONE, dig, kind, stand
from .test_shops_core import conserved, fp, put, run, sell_shop, shop, shops, wait_for
from .test_shops_hard import answers, raw

AT = (X, GROUND, Z)                                  # A owns the shop, B buys, C is a stranger
FAST = 'netherite_axe[enchantments={"minecraft:efficiency":10}]'
SPOT = {A: (X, Z + 2), B: (X - 2, Z), C: (X + 2, Z)}


@pytest.fixture
def crew(qol):
    qol.park_all()
    n = {}

    def back(again=False):
        """`again`: after a restart. Their connections still live then, in the limbo."""
        if again:
            for x in n.values():
                x.c.close()
            time.sleep(1.5)
        for who, (x, z) in SPOT.items():
            if who not in n or again:
                n[who] = Hands(qol, who)
            tp(qol, who, x, z, facing=AT)
        return n
    back()
    reset(qol)
    qol.scene.clear_area(X, Z, r=12)
    for who in n:
        qol.con.run(f"gamemode survival {who}")
        qol.con.run(f"effect clear {who}")
        qol.con.food(who, 20)
        qol.scene.clear_inv(who)
    sweep(qol)
    yield back
    for who in n:
        qol.con.run(f"gamemode survival {who}")
        qol.con.run(f"effect clear {who}")
    reset(qol)
    qol.scene.clear_area(X, Z, r=12)
    for x in n.values():
        x.c.close()
    time.sleep(1)


def sweep(qol):
    qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..40]")


def on_ground(qol, what):
    return sum(i[1] for i in lying(qol, X, Z, r=12) if i[0] == "minecraft:" + what)


def signs(qol, who=A):
    return sum(v["amount"] for v in qol.con.inv(who)["slots"].values() if v["type"].endswith("sign"))


def stays(qol, c, longest=2.5):
    """They hold the button and it stands."""
    with pytest.raises(AssertionError, match="still there"):
        dig(qol, c, AT, longest=longest)
    c.let_go(AT)
    assert kind(qol, *AT) == "chest"


def empty_shop(qol, tool="diamond_axe"):
    sid = sell_shop(qol, A, AT, stock=0)
    put(qol, A, "hotbar.0", tool)
    return sid


def one_chest(qol, before):
    """The chest came out once, on the ground or already picked up; the sign and everything else is where the books say."""
    time.sleep(1.5)
    have = {who: held(qol, who, "chest") for who in SPOT}
    assert sum(have.values()) + on_ground(qol, "chest") == 1, (have, lying(qol, X, Z, r=12))
    assert not [i for i in lying(qol, X, Z, r=12) if i[0] != "minecraft:chest"], "nothing else fell out"
    if held(qol, A, "diamond_axe"):                  # digging wore it, which makes it another item for the books: still exactly one, then a new one for it
        assert held(qol, A, "diamond_axe") == 1 and on_ground(qol, "diamond_axe") == 0
        put(qol, A, "hotbar.0", "diamond_axe")
    conserved(qol, before, allowed={"chest": sum(have.values())})


# ------------------------------------------------------------------------------------------------- the owner
def test_the_owner_digs_up_an_empty_shop(qol, crew):
    n = crew()
    sid = empty_shop(qol)
    before, mark = fp(qol), qol.con.mark
    dig(qol, n[A], AT, longest=4)
    assert "shop-broken" in said(qol, mark, A)
    assert shop(qol, sid)["ended"] and signs(qol) == 1
    one_chest(qol, before)


@pytest.mark.parametrize("what", ("goods", "earnings"))
def test_with_goods_or_earnings_in_it_it_stands(qol, crew, what):
    n = crew()
    sid = sell_shop(qol, A, AT, amount=2, price=3, stock=2)
    put(qol, A, "hotbar.0", "diamond_axe")
    put(qol, B, "hotbar.0", "emerald", 3)
    if what == "earnings":                           # sold out: only the till has something
        assert run(qol, B, kind="BUY", shop=sid, want=1)["ok"]
    before, mark = fp(qol), qol.con.mark
    stays(qol, n[A])
    assert "shop-break-close-first" in said(qol, mark, A), "it says why"
    assert not lying(qol, X, Z, r=12)
    conserved(qol, before)
    # the way it names: closing hands out everything, once; then it is a chest like any other
    assert run(qol, A, kind="CLOSE", shop=sid)["ok"]
    assert (held(qol, A, "diamond"), held(qol, A, "emerald")) == ((2, 0) if what == "goods" else (0, 3)) and signs(qol) == 1
    dig(qol, n[A], AT, longest=4)
    one_chest(qol, before)


def test_no_room_for_the_sign(qol, crew):
    n = crew()
    sid = empty_shop(qol)
    for i in range(1, 36):
        put(qol, A, f"hotbar.{i}" if i < 9 else f"inventory.{i - 9}", "cobblestone", 64)
    before, mark = fp(qol), qol.con.mark
    stays(qol, n[A])
    assert said(qol, mark, A) and not shop(qol, sid)["ended"] and signs(qol) == 0
    conserved(qol, before)


@pytest.mark.parametrize("first", ("buy", "break"))
def test_a_break_in_the_tick_of_the_last_sale(qol, crew, first):
    crew()
    sid = sell_shop(qol, A, AT, amount=2, price=3, stock=2)
    put(qol, B, "hotbar.0", "emerald", 9)
    before = fp(qol)
    buy = lambda: raw(qol, B, kind="BUY", shop=sid, want=1)
    rids = [buy(), hook_break(qol)] if first == "buy" else [hook_break(qol), buy()][::-1]
    bought, broke = answers(qol, rids)
    assert bought["ok"] and not broke["broke"], (bought, broke)
    assert held(qol, B, "diamond") == 2 and held(qol, B, "emerald") == 6 and not shop(qol, sid)["ended"]
    conserved(qol, before)


def test_emptied_and_broken_in_the_tick_of_a_sale(qol, crew):
    crew()
    sid = sell_shop(qol, A, AT, amount=2, price=3, stock=4)
    put(qol, B, "hotbar.0", "emerald", 9)
    before = fp(qol)
    out, broke, bought = answers(qol, [raw(qol, A, kind="STOCK_OUT", shop=sid, shopSlot=0), hook_break(qol), raw(qol, B, kind="BUY", shop=sid, want=1)])
    assert out["ok"] and broke["broke"] and not bought["ok"], (out, broke, bought)
    assert held(qol, A, "diamond") == 4 and held(qol, B, "emerald") == 9 and shop(qol, sid)["ended"]
    one_chest(qol, before)


def hook_break(qol):
    """Sent without waiting, so that it lands in the tick of the line before it."""
    rid = uuid.uuid4().hex[:10]
    qol.con.run(f"smppolish test break {rid} {A} {AT[0]} {AT[1]} {AT[2]}")
    return rid


def menu(qol, who):
    return qol.con.test("state", "shops-ux", who).get("menu")


@pytest.mark.parametrize("stock", (0, 4))
def test_with_the_owners_menu_open(qol, crew, stock):
    n = crew()
    sid = sell_shop(qol, A, AT, stock=stock)
    put(qol, A, "hotbar.0", "diamond_axe")
    put(qol, A, "hotbar.1", "diamond", 8)
    n[A].click_block(*AT)
    wait_for(lambda: menu(qol, A) == "OWNER", "the owner's menu")
    nonce = qol.con.test("state", "shop-nonce", A, sid)["nonce"]
    before = fp(qol)
    if stock:
        stays(qol, n[A])
        assert not shop(qol, sid)["ended"]
        conserved(qol, before)
        return
    dig(qol, n[A], AT, longest=4)
    assert shop(qol, sid)["ended"]
    for req in ({"kind": "STOCK_IN", "playerSlot": 1}, {"kind": "STOCK_OUT", "shopSlot": 0}, {"kind": "CLOSE"}):
        assert not run(qol, A, shop=sid, nonce=nonce, **req)["ok"], f"the open menu still works: {req}"
    assert held(qol, A, "diamond") == 8 and signs(qol) == 1
    one_chest(qol, before)


# ------------------------------------------------------------------------------------------------- everybody else
@pytest.mark.parametrize("stock", (0, 4))
def test_strangers_with_fast_tools(qol, crew, stock):
    n = crew()
    sid = sell_shop(qol, A, AT, stock=stock)
    put(qol, C, "hotbar.0", FAST)
    before, mark = fp(qol), qol.con.mark
    stays(qol, n[C])
    assert "shop-break-not-yours" in said(qol, mark, C)
    qol.con.run(f"effect give {C} haste 60 255 true")          # one hit goes through a chest now
    qol.scene.set(X + 4, GROUND, Z, "chest")
    wait_for(lambda: kind(qol, X + 4, GROUND, Z) == "chest", "the other chest stands")     # (or the dig meets air and the chest comes after it)
    dig(qol, n[C], (X + 4, GROUND, Z), longest=0.5)
    sweep(qol)
    qol.scene.clear_inv(C)
    put(qol, C, "hotbar.0", FAST)
    stays(qol, n[C])
    assert not shop(qol, sid)["ended"]
    conserved(qol, before)


@pytest.mark.parametrize("stock", (0, 4))
def test_creative(qol, crew, stock):
    """One hit breaks anything there: not a stranger's shop, and an own one neither (nothing goes in or out of a shop in creative)."""
    n = crew()
    sid = sell_shop(qol, A, AT, stock=stock)
    before = fp(qol)
    for who in (C, A):
        qol.con.run(f"gamemode creative {who}")
        time.sleep(0.3)
        mark = qol.con.mark
        stays(qol, n[who], longest=1)
        assert said(qol, mark, who), "it says why"
        qol.con.run(f"gamemode survival {who}")
    assert not shop(qol, sid)["ended"] and not lying(qol, X, Z, r=12)
    conserved(qol, before)


def test_blasts_and_pistons_leave_an_empty_shop_alone(qol, crew):
    """Also while its owner is digging at it. (A stocked one: test_shops_core.py.)"""
    n = crew()
    sid = empty_shop(qol, tool="stick")              # by hand: slow enough to be in the middle of it
    stand(n[A])
    before = fp(qol)
    n[A].dig(*AT)
    qol.con.run(f"setblock {X - 1} {GROUND} {Z} piston[facing=east]")
    qol.con.run(f"setblock {X - 2} {GROUND} {Z} redstone_block")
    time.sleep(1)
    n[A].let_go(AT)
    assert kind(qol, *AT) == "chest"
    for who in SPOT:
        tp(qol, who, X + 40, Z)
    qol.con.run(f"summon tnt {X + 1} {GROUND} {Z} {{fuse:1}}")
    time.sleep(1.5)
    assert kind(qol, *AT) == "chest" and not shop(qol, sid)["ended"] and not shop(qol, sid)["lost"]
    sweep(qol)
    conserved(qol, before)


# ------------------------------------------------------------------------------------------------- double chests
def test_beside_another_chest(qol, crew):
    """A shop is never half of a double chest: one can't become a shop, and a chest beside it keeps what is in it."""
    n = crew()
    x, y, z = AT
    for dx, half in ((5, "left"), (6, "right")):
        qol.con.run(f"setblock {x + dx} {y} {z} chest[facing=south,type={half}]")
        qol.con.test("state", "shop-mark", A, x + dx, y, z)
    tp(qol, A, x + 5, z + 2)
    qol.con.test("state", "shop-sign", A)
    put(qol, A, "hotbar.1", "diamond")
    put(qol, A, "hotbar.2", "emerald")
    for dx in (5, 6):
        r = run(qol, A, kind="SETUP", x=x + dx, y=y, z=z, type="SELL", sellSlot=1, paySlot=2, amount=1, price=1)
        assert not r["ok"] and r["key"] == "shop-setup-double", r
    qol.scene.clear_inv(A)
    tp(qol, A, *SPOT[A], facing=AT)
    empty_shop(qol)
    qol.con.run(f"setblock {x + 1} {y} {z} chest[facing=north,type=single]")
    qol.con.run(f"item replace block {x + 1} {y} {z} container.4 with gold_ingot 5")
    before = fp(qol)
    dig(qol, n[A], AT, longest=4)
    one_chest(qol, before)
    assert kind(qol, x + 1, y, z) == "chest"
    assert qol.con.run(f"execute in minecraft:overworld if items block {x + 1} {y} {z} container.4 gold_ingot", expect=r"Test passed\D*(\d+)")[1] == "5"


# ------------------------------------------------------------------------------------------------- kill -9
@pytest.mark.parametrize("point", ("FILE_WRITTEN", "PLAYER_SAVED", "after"))
def test_kill_9_around_the_break(qol, crew, point):
    """Whatever was saved last: one chest (standing, lying or in a pocket) and one sign (in the shop or with its owner)."""
    n = crew()
    sid = empty_shop(qol)
    qol.con.run("save-all flush", expect="Saved the game")
    time.sleep(1)
    before, mark = fp(qol), qol.con.mark
    if point == "after":
        dig(qol, n[A], AT, longest=4)
    else:
        qol.con.test("state", "shop-crash", point)
        stand(n[A])
        n[A].dig(*AT)
        n[A].dig(*AT, what=DONE)                     # (the server stops in the middle of it: nothing may be asked of it now)
        wait_for(lambda: n[A].swing() or qol.con.logs("SMPSHOPCRASH", mark), f"{point} was never reached", timeout=20)
    qol.restart_server(hard=True)
    n = crew(again=True)
    time.sleep(2)
    st = shops(qol)
    assert not st["frozen"] and not st["needsRecovery"], st
    mine = [s for s in st["shops"] if s["id"] == sid and not s["ended"]]
    assert bool(mine) == (point == "FILE_WRITTEN") and signs(qol) == (0 if mine else 1), (mine, qol.con.inv(A))
    standing = int(kind(qol, *AT) == "chest")
    pocket = sum(held(qol, who, "chest") for who in SPOT)
    assert standing + pocket + on_ground(qol, "chest") == 1, (standing, pocket)
    conserved(qol, before, allowed={"chest": pocket})
    if standing:                                     # the shop, or an ordinary chest: either way it can be dug up, once
        put(qol, A, "hotbar.0", "diamond_axe")
        dig(qol, n[A], AT, longest=4)
        assert signs(qol) == 1
        time.sleep(1.5)
        assert sum(held(qol, who, "chest") for who in SPOT) + on_ground(qol, "chest") == 1
