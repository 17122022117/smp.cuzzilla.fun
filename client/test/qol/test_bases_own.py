"""What somebody put up before a stranger's base came over it is still theirs to dig up (BaseRaids.onDamage, SmpPolish.ownThing;
docs/BASE-PROTECTION.md). By hand, with the digging speed the server gives them: a break event alone (the `base-break` hook)
never showed that they couldn't. The base's owner sending it back: test_bases.py.
"""
import time

import pytest

from qol_fixtures import GROUND

from .test_bases import A, B, C, X, Z, aim, bases, held, lying, nets, place, raid, said, three, tp   # noqa: F401
from .test_bases_raid import dig, kind
from .test_friends import wait
from .test_shops_core import put, run, sell_shop, shop, shops

BOX = (X + 6, GROUND, Z + 2)


def boxes(qol, who):
    return [b for b in qol.con.test("state", "mailboxes")["boxes"] if who in str(b)]


def with_tool(qol, who, tool, at):
    qol.scene.clear_inv(who)
    put(qol, who, "hotbar.0", tool, 1)
    tp(qol, who, at[0], at[2] + 2, facing=at)


@pytest.fixture
def mailbox(qol, three):
    """C's mailbox, then A's base over it; B is nobody's friend."""
    a, b, c = three
    qol.con.test("reset", "friends")
    qol.con.test("state", "mail-item", C)
    tp(qol, C, BOX[0], BOX[2] + 2, facing=BOX)
    c.click_block(BOX[0], GROUND - 1, BOX[2])
    wait(lambda: kind(qol, *BOX) == "smooth_stone", "C's mailbox")
    place(qol, a, X, Z)
    assert bases(qol)[A]["base"]
    return three


@pytest.mark.parametrize("raided", (False, True), ids=("in peace", "in a raid of their own"))
def test_a_mailboxs_owner_digs_it_up_and_a_stranger_cant(qol, mailbox, raided):
    a, b, c = mailbox
    if raided:
        aim(qol, C)
        raid(qol, c)
    with_tool(qol, B, "diamond_pickaxe", BOX)
    with pytest.raises(AssertionError, match="still there"):
        dig(qol, b, BOX, longest=3)
    b.let_go(BOX)
    assert len(boxes(qol, C)) == 1

    with_tool(qol, C, "diamond_pickaxe", BOX)
    mark = qol.con.mark
    dig(qol, c, BOX, longest=4)
    assert "mailbox-removed" in said(qol, mark, C) and boxes(qol, C) == []
    time.sleep(2)
    got = [held(qol, w, "smooth_stone") for w in (A, B, C)]
    on_ground = sum(i[1] for i in lying(qol, BOX[0], BOX[2], r=8) if i[0].endswith("smooth_stone"))
    assert got[:2] == [0, 0] and got[2] + on_ground == 1, f"exactly one, for C: {got}, {on_ground} on the ground"
    assert not raided or bases(qol)[A]["raid"], "the raid goes on"


@pytest.mark.parametrize("base", (False, True), ids=("no base", "under a stranger's base"))
def test_a_shops_owner_digs_it_up(qol, three, base):
    """By hand, with real clicks: the break event alone (`break`) never showed that a click on a shop didn't let any digging start.
    The shop is one from before containers remembered who placed them (`smp:by`, 12-27): only the shop itself knows whose it is."""
    a, b, c = three
    qol.con.test("reset", "friends")
    at = (X + 6, GROUND, Z)
    tp(qol, C, at[0], at[2] + 2, facing=at)
    sid = sell_shop(qol, C, at, stock=5)
    if base:
        place(qol, a, X, Z)
    with_tool(qol, B, "diamond_axe", at)
    with pytest.raises(AssertionError, match="still there"):
        dig(qol, b, at, longest=3)
    b.let_go(at)
    tp(qol, B, at[0] + 12, at[2] + 8)                # (B stood where C stands now, and once picked the chest up)
    with_tool(qol, C, "diamond_axe", at)
    mark = qol.con.mark
    with pytest.raises(AssertionError, match="still there"):
        dig(qol, c, at, longest=3)                   # with goods in it even its owner can't
    c.let_go(at)
    assert "shop-break-close-first" in said(qol, mark, C)
    assert shop(qol, sid)["stock"] and len(shops(qol)["shops"]) == 1

    assert run(qol, C, kind="STOCK_OUT", shop=sid, shopSlot=0)["ok"]
    with_tool(qol, C, "diamond_axe", at)
    mark = qol.con.mark
    dig(qol, c, at, longest=4)
    assert "shop-broken" in said(qol, mark, C)
    left, = shops(qol)["shops"]                      # (an ended shop stays in the books, empty)
    assert left["id"] == sid and left["ended"]
    time.sleep(2)
    on_ground = sum(i[1] for i in lying(qol, at[0], at[2], r=8) if i[0].endswith("chest"))
    have = {who: held(qol, who, "chest") for who in (A, B, C)}
    assert sum(have.values()) + on_ground == 1 and have[A] == have[B] == 0, f"exactly one chest: {have}, {on_ground} on the ground"
    signs = sum(v["amount"] for v in qol.con.inv(C)["slots"].values() if v["type"].endswith("sign"))
    assert signs + sum(i[1] for i in lying(qol, at[0], at[2], r=8) if i[0].endswith("sign")) == 1, "and the one sign"
