"""Bases: kill -9 in the middle of a change (docs/FRIENDS-BASES-PLAN.md § 7), like test_shops_crash.py. The `base-crash`
hook stops the main thread at a step of the next change; Paper is killed there and boots again on the same world. The
block, the diamonds, the mailbox exist exactly once afterwards: paid and done, or neither.
"""
import time
import uuid

import pytest
import yaml

from qol_fixtures import GROUND
from stack import STACK

from .test_bases import A, B, C, Hands, X, Z, base, bases, held, place, reset, said, tp
from .test_friends import wait
from .test_shops_core import conserved, fp, put, run, sell_shop, shop

AT = (X, GROUND, Z)


@pytest.fixture
def crew(qol):
    """A and C on raw clients, in again after every restart."""
    qol.park_all()
    n = {}

    def back(again=False):
        """`again`: after a restart. Their connections still live then, in the limbo."""
        if again and n:
            for x in n.values():
                x.c.close()
            time.sleep(1.5)                          # (the proxy still knows them for a moment)
        for who in (A, C):
            if who not in n or again:
                n[who] = Hands(qol, who)
            tp(qol, who, X + (2 if who == A else 5), Z + 2)
        return n
    back()
    reset(qol)
    qol.scene.clear_area(X, Z, r=12)
    for who in (A, C):
        qol.scene.clear_inv(who)
    yield back
    for x in n.values():
        x.c.close()
    reset(qol)
    time.sleep(1)


def kill_at(qol, point, *hook, start=None):
    """The change stops at that point; the server dies there. The change: a test hook, or whatever `start` does."""
    qol.con.test("state", "base-crash", point)
    mark = qol.con.mark
    if start:
        start()
    else:
        qol.con.run(f"smppolish test state {uuid.uuid4().hex[:10]} " + " ".join(map(str, hook)))
    wait(lambda: [e for e in qol.con.logs("SMPBASE", mark) if e["event"] == "crash-point"], f"{point} was never reached", 20)
    qol.restart_server(hard=True)


def blocks(qol):
    """Base blocks of A: in the hand, standing, owed."""
    r = bases(qol).get(A) or {}
    return held(qol, A, "bedrock") + (1 if r.get("base") else 0) + len(r.get("owed") or [])


@pytest.mark.parametrize("point", ["APPLIED", "WRITTEN", "SAVED", "DONE"])
def test_kill_9_while_growing(qol, crew, point):
    place(qol, crew()[A], X, Z)
    put(qol, A, "hotbar.3", "diamond", 20)
    qol.con.run("save-all flush", expect="Saved the game")
    kill_at(qol, point, "base-upgrade", A)
    crew(again=True)
    paid = point in ("SAVED", "DONE")
    assert (base(qol, A)["level"], held(qol, A, "diamond")) == ((1, 4) if paid else (0, 20)), point
    assert qol.con.block(*AT)["type"] == "bedrock", "a base whose block wasn't saved with the world is put back"


@pytest.mark.parametrize("point", ["WRITTEN", "SAVED"])
def test_kill_9_while_putting_it_up(qol, crew, point):
    n = crew()
    qol.con.test("state", "base-item", A, 2)
    qol.con.run("save-all flush", expect="Saved the game")
    kill_at(qol, point, start=lambda: n[A].click_block(X, GROUND - 1, Z))
    crew(again=True)
    assert blocks(qol) == 1
    up = point == "SAVED"
    assert (base(qol, A) is not None) is up
    wait(lambda: qol.con.block(*AT)["type"] == ("bedrock" if up else "air"), "the world follows the file")


@pytest.mark.parametrize("point", ["WRITTEN", "SAVED"])
def test_kill_9_while_a_fallen_block_is_handed_over(qol, crew, point):
    place(qol, crew()[A], X, Z, level=1)
    qol.con.run("save-all flush", expect="Saved the game")
    kill_at(qol, point, "base-fall", A)
    crew(again=True)
    wait(lambda: held(qol, A, "bedrock") == 1, "in A's hands")
    time.sleep(4)
    assert blocks(qol) == 1 and base(qol, A) is None
    assert bases(qol)[A]["wait"] > 0, "still no new one for an hour"


def test_kill_9_right_after_a_fallen_block_was_mailed(qol, crew):
    n = crew()
    qol.con.test("state", "mail-item", A)
    n[A].click_block(X + 2, GROUND - 1, Z + 4)
    wait(lambda: qol.con.block(X + 2, GROUND, Z + 4)["type"] == "smooth_stone", "A's mailbox")
    place(qol, n[A], X, Z)
    qol.con.run("save-all flush", expect="Saved the game")
    kill_at(qol, "mailed", "base-fall", A)
    crew(again=True)
    time.sleep(7)                                    # (two rounds of handing over)
    assert str(qol.con.test("state", "mail", A)).lower().count("bedrock") == 1 and blocks(qol) == 0


@pytest.mark.parametrize("point", ["WRITTEN", "SAVED"])
def test_kill_9_while_taking_it_down(qol, crew, point):
    place(qol, crew()[A], X, Z)
    qol.con.run("save-all flush", expect="Saved the game")
    kill_at(qol, point, "base-down", A)
    crew(again=True)
    assert blocks(qol) == 1
    down = point == "SAVED"
    assert (base(qol, A) is None) is down
    wait(lambda: qol.con.block(*AT)["type"] == ("air" if down else "bedrock"), "the world follows the file")


@pytest.mark.parametrize("point,gone", [("owed", False), ("removed", True)])
def test_kill_9_while_a_mailbox_goes_back(qol, crew, point, gone):
    n = crew()
    qol.con.test("state", "mail-item", C)
    n[C].click_block(X + 5, GROUND - 1, Z)
    wait(lambda: qol.con.block(X + 5, GROUND, Z)["type"] == "smooth_stone", "C's mailbox")
    place(qol, n[A], X, Z)
    qol.con.run("save-all flush", expect="Saved the game")
    key = qol.con.test("state", "base-strangers", A)["list"][0]["id"]
    kill_at(qol, point, "base-back", A, "mailbox", key)
    crew(again=True)
    time.sleep(4)                                    # (what is owed is handed over every 3 s)
    boxes = [b for b in qol.con.test("state", "mailboxes")["boxes"] if C in str(b)]
    assert len(boxes) == (0 if gone else 1)
    assert held(qol, C, "smooth_stone") == (1 if gone else 0), "exactly one mailbox, standing or in the hand"


@pytest.mark.parametrize("point,gone", [("FILE_TEMP", False), ("FILE_WRITTEN", True), ("EVICT_BODY", True)])
def test_kill_9_while_a_shop_goes_back(qol, crew, point, gone):
    """At each step: its new file half there, written, its chest let go. Every item afterwards is where it was or waits for
    its owner; what a hopper had just pushed in is in one place."""
    crew()
    at = x, y, z = X + 6, GROUND, Z
    tp(qol, C, x, z + 2, facing=at)
    sid = sell_shop(qol, C, at, stock=20)
    place(qol, crew()[A], X, Z)
    lock = f"setblock {x + 1} {y + 1} {z} redstone_block"          # a powered hopper pushes nothing
    qol.con.run(lock)
    qol.con.run(f"setblock {x} {y + 1} {z} hopper[facing=down]")
    qol.con.run(f"item replace block {x} {y + 1} {z} container.0 with diamond 5")
    before = fp(qol)
    qol.con.run("save-all flush", expect="Saved the game")
    qol.con.run(f"setblock {x + 1} {y + 1} {z} air")
    wait(lambda: shop(qol, sid)["arriving"] == 5, "the hopper feeds it", 15)
    qol.con.test("state", "shop-crash", point)
    mark = qol.con.mark
    qol.con.run(f"smppolish test state {uuid.uuid4().hex[:10]} base-back {A} shop {sid}")
    wait(lambda: qol.con.logs("SMPSHOPCRASH", mark), f"{point} was never reached", 20)
    qol.restart_server(hard=True)
    qol.con.run(lock)
    crew(again=True)
    s = shop(qol, sid)
    assert (s["lost"], s["evicted"]) == (gone, gone) and not s["frozen"], s
    assert sum(i["amount"] for i in s["stock"]) == 20 and s["sign"] == 1
    hop = sum(v["amount"] for v in qol.con.container(x, y + 1, z)["slots"].values())
    box = sum(v["amount"] for v in qol.con.container(x, y, z)["slots"].values())
    assert hop + box + s["arriving"] == 5, (hop, box, s)
    conserved(qol, before, allowed={"diamond": box + s["arriving"]})      # (the ledger doesn't see hoppers)
    assert len(qol.con.test("state", "base-strangers", A)["list"]) == (0 if gone else 1)
    if not gone:
        assert qol.con.test("state", "base-back", A, "shop", sid)["ok"], "and it still goes back"
    tp(qol, C, x, z + 2, facing=at)
    qol.scene.clear_inv(C)
    assert run(qol, C, kind="COLLECT_LOST", shop=sid)["ok"]
    assert held(qol, C, "diamond") == 20 and not run(qol, C, kind="COLLECT_LOST", shop=sid)["ok"]
    # a plain chest again: a hopper feeds it like any chest
    qol.con.run(f"setblock {x + 1} {y + 1} {z} air")
    wait(lambda: sum(v["amount"] for v in qol.con.container(x, y, z)["slots"].values()) == 5 - s["arriving"], "an ordinary chest", 15)


def once(qol, crew, key):
    """C, logged in after the crash, gets this line: one time, and not again at the next login."""
    crew(again=True)
    wait(lambda: key in said(qol, 0, C), f"{key} never came", 20)          # (0: everything since this start)
    crew(again=True)
    time.sleep(9)
    assert said(qol, 0, C).count(key) == 1


@pytest.mark.parametrize("point", ["FILE_WRITTEN", "EVICT_BODY"])
def test_a_shops_owner_still_hears_of_it_after_a_crash(qol, crew, point):
    crew()
    at = (X + 6, GROUND, Z)
    tp(qol, C, X + 6, Z + 2, facing=at)
    sid = sell_shop(qol, C, at, stock=20)
    place(qol, crew()[A], X, Z)
    qol.con.run("save-all flush", expect="Saved the game")
    qol.con.test("state", "shop-crash", point)
    mark = qol.con.mark
    qol.con.run(f"smppolish test state {uuid.uuid4().hex[:10]} base-back {A} shop {sid}")
    wait(lambda: qol.con.logs("SMPSHOPCRASH", mark), f"{point} was never reached", 20)
    assert "shops-ux-note-sentback" not in said(qol, mark, C), "not told before the crash"
    qol.restart_server(hard=True)
    once(qol, crew, "shops-ux-note-sentback")


def c_mailbox(qol, crew):
    n = crew()
    qol.con.test("state", "mail-item", C)
    n[C].click_block(X + 5, GROUND - 1, Z)
    wait(lambda: qol.con.block(X + 5, GROUND, Z)["type"] == "smooth_stone", "C's mailbox")
    place(qol, n[A], X, Z)
    qol.con.run("save-all flush", expect="Saved the game")
    return qol.con.test("state", "base-strangers", A)["list"][0]["id"]


@pytest.mark.parametrize("point", ["removed", "confirmed"])
def test_a_mailboxs_owner_still_hears_of_it_after_a_crash(qol, crew, point):
    key = c_mailbox(qol, crew)
    kill_at(qol, point, "base-back", A, "mailbox", key)
    once(qol, crew, "base-news-mailbox")


def test_kill_9_while_what_happened_is_told_at_login(qol, crew):
    """Between the line and the note that it was said: it may come twice, it is never lost."""
    key = c_mailbox(qol, crew)
    n = crew()
    n[C].c.close()
    time.sleep(1.5)
    assert qol.con.test("state", "base-back", A, "mailbox", key)["ok"]
    kill_at(qol, "heard", start=lambda: n.update({C: Hands(qol, C)}))
    once(qol, crew, "base-news-mailbox")


def test_kill_9_right_after_a_shop_was_sent_back(qol, crew):
    crew()
    at = (X + 6, GROUND, Z)
    tp(qol, C, X + 6, Z + 2, facing=at)
    sid = sell_shop(qol, C, at, stock=20)
    place(qol, crew()[A], X, Z)
    qol.con.run("save-all flush", expect="Saved the game")
    assert qol.con.test("state", "base-back", A, "shop", sid)["ok"]
    qol.restart_server(hard=True)
    s = shop(qol, sid)
    assert s["lost"] and s["evicted"] and sum(i["amount"] for i in s["stock"]) == 20
    crew(again=True)
    assert qol.con.test("state", "base-strangers", A)["list"] == []


def test_a_restart_keeps_the_base_and_its_look(qol, crew):
    place(qol, crew()[A], X, Z)
    qol.restart_server()
    crew(again=True)
    assert base(qol, A)["x"] == X
    out = qol.con.run(f"execute positioned {X + 0.5} {GROUND + 0.5} {Z + 0.5} if entity @e[type=item_display,distance=..0.6]", expect=r"Test passed.*")
    assert "1" in out[0] or "Count" not in out[0], out[0]


def test_what_a_newer_version_wrote_waits_for_it(qol, crew):
    """The jar was rolled back: things this version doesn't know are in bases.yml. The bases stay on, what it knows works, and
    the rest is still there afterwards, as it was."""
    place(qol, crew()[A], X, Z)
    qol.scene.clear_inv(A)
    things = {"on": True, "all": [{"world": "world", "x": X + 9, "y": GROUND, "z": Z, "rounds": 12}]}
    owed = {"id": "11111111-2222-3333-4444-555555555555", "kind": "FROM_LATER", "level": 64, "box": "", "ready": True}
    file = STACK / "paper" / "plugins" / "SmpPolish" / "bases.yml"

    def mine():
        return next(p for p in yaml.safe_load(file.read_text())["players"].values() if p["name"] == A)

    def newer(paper):
        y = yaml.safe_load(file.read_text())
        p = next(p for p in y["players"].values() if p["name"] == A)
        p["later-things"], p["owed"], y["season"] = things, [owed], {"number": 3}
        file.write_text(yaml.safe_dump(y))
    qol.restart_server(between=newer)
    warned = [l for l in qol.stack.procs["paper"].lines if "of a newer version are kept" in l]
    assert len(warned) == 1 and "owed FROM_LATER" in warned[0] and "later-things" in warned[0] and "season" in warned[0] and A not in warned[0]
    n = crew(again=True)
    assert base(qol, A)["x"] == X and bases(qol)[A]["owed"] == [] and bases(qol)[A]["kept"] == ["FROM_LATER"]
    time.sleep(7)                                      # (what is owed is handed over every three seconds)
    assert held(qol, A, "bedrock") == held(qol, A, "barrier") == 0
    # it writes: the base goes and comes again
    assert qol.con.test("state", "base-down", A)["ok"]
    assert "base" not in mine() and mine()["later-things"] == things and mine()["owed"] == [owed]
    place(qol, n[A], X, Z)
    assert base(qol, A) and mine()["later-things"] == things and mine()["owed"] == [owed]
    qol.restart_server(hard=True)
    crew(again=True)
    assert base(qol, A)["x"] == X and mine()["later-things"] == things and mine()["owed"] == [owed]
    assert yaml.safe_load(file.read_text())["season"] == {"number": 3}
