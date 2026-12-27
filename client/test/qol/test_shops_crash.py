"""Chest shops: kill -9 at every step of a transaction (docs/CHEST-SHOPS-PLAN.md § 4, H-12, H-12b, H-15b, H-17).

The `shop-crash <point>` hook stops the main thread at that step of the next transaction (it sleeps there, like a
frozen server); the test then kills Paper with -9 (nothing saved on the way down) and boots it again on the same
world. Recovery at enable must leave both sides the same: by full item fingerprint, what the buyer's saved player
file + the shop's file hold afterwards equals what they held before the purchase, and the purchase either happened
completely (the player's file has it) or not at all. Nothing frozen afterwards, every journal entry settled.
"""
import time
import uuid

import pytest

from qol_fixtures import GROUND

from .test_shops_core import A, B, X, Z, conserved, fp, held, put, run, sell_shop, shop, shops, stand, wait_for

CX, CZ = X + 400, Z                  # its own chunks
BODY = (CX, GROUND, CZ)

# the points before the player's file has the purchase -> recovery restores the shop; from PLAYER_SAVED on the file has
# it -> recovery confirms (the read-back never ran: the process died first)
UNDONE = ["SETTLED", "READ", "PLANNED", "CHECKED", "APPLIED", "FILE_TEMP", "FILE_WRITTEN", "PLAYER_TEMP"]
DONE = ["PLAYER_SAVED", "CONFIRMED"]


@pytest.fixture
def crash(qol):
    qol.player(A), qol.player(B)
    qol.con.test("reset", "shops")
    qol.scene.clear_area(CX, CZ, r=8)
    for n in (A, B):
        qol.player(n).close_any_screen()
        qol.scene.clear_inv(n)
        qol.con.run(f"gamemode survival {n}")
        stand(qol, n, at=BODY, dx=2 if n == A else -2)
    yield
    qol.con.test("reset", "shops")


def crash_during_buy(qol, sid, point):
    """Arms the point, starts a Buy 3 as B without waiting for its answer (the main thread stops there), waits for the
    stop line, then kill -9 and a boot on the same world."""
    qol.con.test("state", "shop-crash", point)
    mark = qol.con.mark
    rid = uuid.uuid4().hex[:10]
    qol.con.run(f'smppolish test state {rid} shop-run {B} {{"kind":"BUY","shop":"{sid}","want":3}}')
    wait_for(lambda: qol.con.logs("SMPSHOPCRASH", mark), f"{point} was never reached", timeout=20)
    qol.restart_server(hard=True)


@pytest.mark.parametrize("point", UNDONE + DONE)
def test_kill_9_at_every_step_of_a_buy(qol, crash, point):
    sid = sell_shop(qol, at=BODY, amount=2, price=3, stock=20)
    put(qol, B, "hotbar.0", "emerald", 30)
    qol.con.run("save-all flush", expect="Saved the game")        # world + players on disk = memory now
    time.sleep(1)
    before = fp(qol)
    crash_during_buy(qol, sid, point)
    st = shops(qol)
    assert not st["frozen"] and not st["needsRecovery"], st
    s = shop(qol, sid)
    assert s["newestConfirmed"] and not s["frozen"] and not s["lost"], s
    conserved(qol, before)
    bought = held(qol, B, "diamond")
    if point in DONE:
        assert bought == 6 and held(qol, B, "emerald") == 21, (point, qol.con.inv(B))
        assert sum(i["amount"] for i in s["till"]) == 9
    else:
        assert bought == 0 and held(qol, B, "emerald") == 30, (point, qol.con.inv(B))
        assert s["till"] == [] and sum(i["amount"] for i in s["stock"]) == 20
    # the shop works afterwards, and a second boot changes nothing (recovery is idempotent)
    mid = fp(qol)
    qol.restart_server(hard=False)
    conserved(qol, mid)
    assert run(qol, B, kind="BUY", shop=sid, want=1)["ok"]


def test_a_lost_player_save_is_caught_and_settled(qol, crash):
    """H-15b: Paper's player save swallows IO errors. The save is skipped on purpose (`shop-savefail`): the read-back
    sees the old stamp, the purchase is undone in memory, every shop freezes until a recovery decides from the saved
    player file (here: the console recovery, with nobody online it would run; we restart instead)."""
    sid = sell_shop(qol, at=BODY, amount=2, price=3, stock=20)
    put(qol, B, "hotbar.0", "emerald", 30)
    before = fp(qol)
    qol.con.test("state", "shop-savefail", B)
    r = run(qol, B, kind="BUY", shop=sid, want=3)
    assert not r["ok"] and r["key"] == "shop-frozen", r
    st = shops(qol)
    assert st["needsRecovery"] and "needs-recovery" in st["frozen"], st
    assert held(qol, B, "diamond") == 0 and held(qol, B, "emerald") == 30, "undone in memory"
    qol.con.run("smppolish shops thaw needs-recovery", expect="thaw refused")
    qol.con.run("smppolish shops recover", expect="recover refused: players are online")
    qol.con.run("save-all flush", expect="Saved the game")
    qol.restart_server(hard=True)
    st = shops(qol)
    assert not st["frozen"] and not st["needsRecovery"], st
    conserved(qol, before)
    assert held(qol, B, "diamond") == 0 and sum(i["amount"] for i in shop(qol, sid)["stock"]) == 20


def test_hopper_items_arriving_at_a_crash_are_never_doubled(qol, crash):
    """H-12b: items a hopper pushed are "arriving" until the second world save. A crash before that: the saved world
    still has them in the hopper, so recovery drops them from the shop. Never in both places. (The other order, the
    hopper saved empty and then a crash, loses the arriving items: the owner's accepted worst case, § 9.1.)"""
    sid = sell_shop(qol, at=BODY, stock=2)
    x, y, z = BODY
    qol.con.run(f"setblock {x} {y + 1} {z} hopper[facing=down]")
    qol.con.run(f"setblock {x + 1} {y + 1} {z} redstone_block")     # a powered hopper is locked: it pushes nothing
    qol.con.run(f"item replace block {x} {y + 1} {z} container.0 with diamond 5")
    qol.con.run("save-all flush", expect="Saved the game")          # the hopper with its 5 diamonds is on disk
    qol.con.run(f"setblock {x + 1} {y + 1} {z} air")                # unlocked: they move into "arriving"
    wait_for(lambda: shop(qol, sid)["arriving"] == 5, "nothing arrived", timeout=15)
    qol.restart_server(hard=True)
    qol.con.run(f"setblock {x + 1} {y + 1} {z} redstone_block")     # (keep them in the hopper after the boot)
    hop = sum(v["amount"] for v in qol.con.container(x, y + 1, z)["slots"].values())
    s = shop(qol, sid)
    assert hop + s["arriving"] == 5, f"the saved hopper has them again and the shop dropped its copy: {hop}, {s}"
    assert sum(i["amount"] for i in s["stock"]) == 2, ("arriving items became stock without two saves", s)
    qol.con.run(f"setblock {x} {y + 1} {z} air")


def test_a_clean_stop_hands_arriving_items_back(qol, crash):
    """A clean stop: arriving items go back into their hopper before the final save (nothing lost, nothing doubled)."""
    sid = sell_shop(qol, at=BODY, stock=2)
    x, y, z = BODY
    qol.con.run(f"setblock {x} {y + 1} {z} hopper[facing=down]")
    qol.con.run(f"item replace block {x} {y + 1} {z} container.0 with diamond 5")
    wait_for(lambda: shop(qol, sid)["arriving"] == 5, "nothing arrived", timeout=15)
    qol.restart_server(hard=False)
    s = shop(qol, sid)
    hop = sum(v["amount"] for v in qol.con.container(x, y + 1, z)["slots"].values())
    assert hop + s["arriving"] + sum(i["amount"] for i in s["stock"]) == 7, (hop, s)


def test_a_corrupt_shop_file_closes_that_shop_only(qol, crash):
    """H-33: a shop file that can't be read: copied aside, that shop frozen ("closed for repairs"), its body still
    protected, never written over; the other shops keep trading."""
    import stack as stack_mod
    sid = sell_shop(qol, at=BODY, stock=8)
    other = sell_shop(qol, at=(CX, GROUND, CZ + 4), stock=8)
    qol.con.run("save-all flush", expect="Saved the game")
    f = stack_mod.STACK / "paper" / "plugins" / "SmpPolish" / "shops" / f"{sid}.yml"
    broken = {}
    start = qol.stack.start_paper

    def corrupt_then_start():                       # between the stop and the boot
        text = f.read_text()
        broken["text"] = text[: len(text) // 2] + "\n  - {n: [broken\n"
        f.write_text(broken["text"])
        start()

    qol.stack.start_paper = corrupt_then_start
    try:
        qol.restart_server()
    finally:
        qol.stack.start_paper = start
    s = shop(qol, sid)
    assert s["frozen"].startswith("closed for repairs"), s
    assert list(f.parent.glob(f"{sid}.yml.corrupt-*")), "no copy aside"
    r = qol.con.test("break", A, *BODY)
    assert not r["broke"], "a closed shop's body can be broken"
    put(qol, B, "hotbar.0", "emerald", 10)
    assert run(qol, B, kind="BUY", shop=other, want=1)["ok"], "the other shop stopped too"
    assert f.read_text() == broken["text"], "the broken file was written over"
    f.unlink()                                       # (cleanup: the reset can't delete an unwritable shop)
    for c in f.parent.glob(f"{sid}.yml.corrupt-*"):
        c.unlink()
