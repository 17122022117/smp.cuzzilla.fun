"""Secret warps: /warp set / <code> / list / delete, typed in the real browser client's chat.

Exploit focus: a code never leaks (other players' chat, tab completion, /help, the Discord bridge); guessing is
throttled; the cooldown survives a relog; unsafe landings are refused without using the cooldown; riding/pearls/
dimensions don't dupe anything; max codes per player; only the owner deletes. Plus: the full command tree a player
gets is exactly vanilla + /flair /stats /warp.
"""
import re
import time

import pytest

from qol_fixtures import GROUND, Box, chat_lines

X, Z = 240, 0
A = (X, GROUND, Z + 4)            # where the owner marks the warp
B = (X + 30, GROUND, Z)           # where the visitor stands
CODE = re.compile(r"\b([a-hj-km-np-z2-9]{3}-[a-hj-km-np-z2-9]{3})\b")
OWNER, VISITOR, OTHER = "smptester", "smpalt", "smpthird"
VANILLA = {"?", "help", "me", "msg", "teammsg", "tell", "tm", "trigger", "w"}


@pytest.fixture
def ps(qol):
    d = {n: qol.player(n) for n in (OWNER, VISITOR, OTHER)}
    qol.con.test("reset", "warps")
    qol.scene.clear_area(X, Z, r=8)
    qol.scene.clear_area(B[0], B[2], r=4)
    for n, p in d.items():
        p.sneak(False)
        p.close_any_screen()
        qol.scene.clear_inv(n)
        qol.con.food(n, 20)
    qol.con.clock(400)                                  # any earlier warp cooldown is over
    qol.con.run(f"tp {OWNER} {A[0] + 0.5} {A[1]} {A[2] + 0.5} 90 0")
    qol.con.run(f"tp {VISITOR} {B[0] + 0.5} {B[1]} {B[2] + 0.5}")
    qol.con.run(f"tp {OTHER} {B[0] + 2.5} {B[1]} {B[2] + 0.5}")
    time.sleep(0.5)
    return d


def msgs(qol, mark, to=None, key=None):
    return [m for m in qol.con.logs("SMPMSG", mark) if (to is None or m["to"] == to) and (key is None or m["key"] == key)]


def set_warp(qol, p, label=""):
    mark = qol.con.mark
    p.chat(f"/warp set {label}".strip())
    deadline = time.time() + 6
    while time.time() < deadline:
        got = msgs(qol, mark, p.name, "warp-set")
        if got:
            return CODE.search(got[0]["plain"]).group(1)
        time.sleep(0.2)
    raise AssertionError(f"no warp-set: {msgs(qol, mark, p.name)}")


def pos(qol, name):
    st = qol.con.player(name)
    return st["world"], st["x"], st["y"], st["z"]


def warp(qol, p, code, expect_key, timeout=6):
    mark = qol.con.mark
    p.chat(f"/warp {code}")
    deadline = time.time() + timeout
    while time.time() < deadline:
        got = msgs(qol, mark, p.name)
        if any(m["key"] == expect_key for m in got):
            return got
        time.sleep(0.2)
    raise AssertionError(f"expected {expect_key}, got {[m['key'] for m in msgs(qol, mark, p.name)]}")


def test_set_use_list_delete_and_cooldown(qol, ps):
    owner, visitor = ps[OWNER], ps[VISITOR]
    code = set_warp(qol, owner, "base")
    warp(qol, visitor, code, "warp-done")
    w, x, y, z = pos(qol, VISITOR)
    assert w == "qolworld" and abs(x - (A[0] + 0.5)) < 0.01 and abs(z - (A[2] + 0.5)) < 0.01 and abs(y - A[1]) < 0.01
    qol.con.run(f"tp {VISITOR} {B[0] + 0.5} {B[1]} {B[2] + 0.5}")
    warp(qol, visitor, code, "warp-cooldown")
    assert pos(qol, VISITOR)[1] == B[0] + 0.5, "warped during the cooldown"
    qol.con.clock(300)
    warp(qol, visitor, code, "warp-done")
    mark = qol.con.mark
    owner.chat("/warp list")
    time.sleep(1)
    lines = [m for m in msgs(qol, mark, OWNER) if m["key"].startswith("warp-")]   # other hints may arrive meanwhile
    assert [m["key"] for m in lines] == ["warp-list-head", "warp-list-line"] and code in lines[1]["plain"] and "base" in lines[1]["plain"], lines
    mark = qol.con.mark
    visitor.chat(f"/warp delete {code}")
    time.sleep(1)
    assert msgs(qol, mark, VISITOR, "warp-not-yours")
    owner.chat(f"/warp delete {code}")
    time.sleep(1)
    assert msgs(qol, mark, OWNER, "warp-deleted")
    qol.con.clock(300)
    warp(qol, visitor, code, "warp-unknown")
    qol.brand.assert_ok(msgs(qol, 0))


def test_a_code_never_leaks(qol, ps):
    owner, visitor, other = ps[OWNER], ps[VISITOR], ps[OTHER]
    n_vis, n_oth = len(visitor.g.console), len(other.g.console)
    events = len(qol.stack.bot_events)
    code = set_warp(qol, owner, "secret spot")
    owner.chat("/warp list")
    time.sleep(1.5)
    for p, n in ((visitor, n_vis), (other, n_oth)):
        seen = chat_lines(p.g, n)
        assert not any(code in l or code.replace("-", "") in l for l in seen), (p.name, seen)
    assert not any(code in str(e) or code.replace("-", "") in str(e) for e in qol.stack.bot_events[events:]), "code sent to Discord"
    for text in ("warp|", "warp delete|", "warp " + code[:2]):
        sugg = qol.con.test("suggest", VISITOR, text)["suggestions"]
        assert not any(code in s or code.replace("-", "") in s for s in sugg), (text, sugg)
    own = qol.con.test("suggest", OWNER, "warp delete|")["suggestions"]
    assert code in own, f"the owner should see their own code for delete: {own}"
    assert code not in str(qol.con.test("suggest", OWNER, "warp|")["suggestions"]), "codes are never suggested for /warp <code>"
    mark = qol.con.mark
    visitor.chat("/help warp")
    time.sleep(1)
    assert not any(code in l for l in chat_lines(visitor.g, n_vis))


def test_guessing_is_throttled(qol, ps):
    owner, visitor = ps[OWNER], ps[VISITOR]
    code = set_warp(qol, owner)
    for guess in ("aaa-aaa", "bbb-bbb", "ccc-ccc", "ddd-ddd", "eee-eee"):
        warp(qol, visitor, guess, "warp-unknown")
    got = warp(qol, visitor, code, "warp-too-many")           # even the right code is refused now
    assert pos(qol, VISITOR)[1] == B[0] + 0.5
    qol.con.clock(601)
    warp(qol, visitor, code, "warp-done")
    assert any("try again in" in m["plain"] for m in got)


def test_unsafe_landing_is_refused_without_using_the_cooldown(qol, ps):
    owner, visitor = ps[OWNER], ps[VISITOR]
    code = set_warp(qol, owner)
    qol.con.run(f"tp {OWNER} {A[0] + 5.5} {GROUND} {A[2] + 0.5}")
    qol.scene.fill(A[0], A[1], A[2], A[0], A[1] + 1, A[2], "stone")
    warp(qol, visitor, code, "warp-blocked")
    qol.scene.fill(A[0], A[1], A[2], A[0], A[1] + 1, A[2], "lava")
    warp(qol, visitor, code, "warp-blocked")
    # all of the lava: it spreads after 1.5 s, and what has spread flows back into the spot
    qol.scene.fill(A[0] - 4, A[1], A[2] - 4, A[0] + 4, A[1] + 1, A[2] + 4, "air")
    warp(qol, visitor, code, "warp-done")                     # no cooldown was used by the refusals


def test_cannot_mark_an_unsafe_spot_and_max_three(qol, ps):
    owner = ps[OWNER]
    qol.scene.effect(OWNER, "fire_resistance", 60)       # standing in lava must not kill the test player
    qol.scene.set(A[0], A[1], A[2], "lava")
    qol.con.run(f"tp {OWNER} {A[0] + 0.5} {A[1]} {A[2] + 0.5}")
    mark = qol.con.mark
    owner.chat("/warp set")
    time.sleep(1)
    assert msgs(qol, mark, OWNER, "warp-set-unsafe")
    qol.scene.set(A[0], A[1], A[2], "air")
    qol.con.food(OWNER, 20)
    qol.con.run(f"tp {OWNER} {A[0] + 0.5} {A[1]} {A[2] + 0.5}")
    codes = {set_warp(qol, owner) for _ in range(3)}
    assert len(codes) == 3
    mark = qol.con.mark
    owner.chat("/warp set")
    time.sleep(1)
    assert msgs(qol, mark, OWNER, "warp-full")
    assert len([w for w in qol.con.test("state", "warps") if w["owner"] == OWNER]) == 3


def test_riding_and_a_pearl_in_flight_and_another_dimension(qol, ps):
    owner, visitor = ps[OWNER], ps[VISITOR]
    # a warp in the nether
    qol.con.run(f"execute in minecraft:the_nether run forceload add {A[0] - 8} {A[2] - 8} {A[0] + 8} {A[2] + 8}")
    # a closed shell first: the terrain is another one in every run, and a lava pocket behind the wall ran into the room (12-31)
    qol.con.run(f"execute in minecraft:the_nether run fill {A[0] - 3} 69 {A[2] - 3} {A[0] + 3} 75 {A[2] + 3} netherrack")
    qol.con.run(f"execute in minecraft:the_nether run fill {A[0] - 2} 70 {A[2] - 2} {A[0] + 2} 74 {A[2] + 2} air")
    qol.con.run(f"execute in minecraft:the_nether run fill {A[0] - 2} 69 {A[2] - 2} {A[0] + 2} 69 {A[2] + 2} netherrack")
    qol.con.run(f"execute in minecraft:the_nether run tp {OWNER} {A[0] + 0.5} 70 {A[2] + 0.5}")
    time.sleep(1.5)
    code = set_warp(qol, owner, "nether")
    # the visitor sits in a minecart and has a pearl in the air
    qol.con.run(f"summon minecart {B[0] + 0.5} {B[1]} {B[2] + 0.5} {{Tags:[\"warpcart\"]}}")
    qol.con.run(f"ride {VISITOR} mount @e[type=minecart,tag=warpcart,limit=1]")
    qol.con.run(f"execute as {VISITOR} at @s run summon ender_pearl ~ ~30 ~ {{Tags:[\"warppearl\"]}}")
    qol.con.run(f"data modify entity @e[type=ender_pearl,tag=warppearl,limit=1] Owner set from entity {VISITOR} UUID")
    warp(qol, visitor, code, "warp-done")
    time.sleep(3)                                        # the pearl would have landed by now
    w, x, y, z = pos(qol, VISITOR)
    assert w == "qolworld_nether" and abs(x - (A[0] + 0.5)) < 0.5 and abs(z - (A[2] + 0.5)) < 0.5, (w, x, y, z)
    carts = qol.con.run("execute if entity @e[type=minecart,tag=warpcart]", expect=r"Test (passed|failed)(, count: (\d+))?")
    # 26.x prints no count when it is 1
    assert carts.group(1) == "passed" and carts.group(3) in (None, "1"), "the minecart should still be there, exactly once"
    assert "vehicle" in qol.con.player(VISITOR) and qol.con.player(VISITOR)["vehicle"] is None, "still riding after the warp"
    qol.con.run("kill @e[type=minecart,tag=warpcart]")
    qol.con.run(f"tp {OWNER} {A[0] + 0.5} {A[1]} {A[2] + 0.5}")


def test_the_cooldown_survives_a_relog(qol, ps):
    owner, visitor = ps[OWNER], ps[VISITOR]
    code = set_warp(qol, owner)
    warp(qol, visitor, code, "warp-done")
    qol.con.run(f"kick {VISITOR} relog test")
    visitor.page.reload()
    visitor.g.in_world = False
    visitor.g.wait_until(lambda: visitor.g.in_world, "the visitor back in the world")
    visitor.page.wait_for_timeout(2500)
    warp(qol, visitor, code, "warp-cooldown")


def test_far_from_spawn_hint_once(qol, ps):
    visitor = ps[VISITOR]
    qol.con.test("hints", VISITOR)
    mark = qol.con.mark
    qol.scene.clear_area(640, 0, r=4)
    def there():
        qol.con.run(f"tp {VISITOR} 640.5 {GROUND} 0.5")
        time.sleep(0.5)
        visitor.walk("w", 400)
        visitor.walk("s", 400)
    there()
    # hints share the action bar, 3 s each: with others due in the same moment (the map, what others have open) this one comes after them
    deadline = time.time() + 12
    while time.time() < deadline and not msgs(qol, mark, VISITOR, "hint-warps"):
        time.sleep(0.2)
    there()
    time.sleep(4)               # a second one would have had its turn by now
    got = msgs(qol, mark, VISITOR, "hint-warps")
    assert len(got) == 1, msgs(qol, mark, VISITOR)
    qol.brand.assert_ok(got)


def test_the_player_command_tree_is_vanilla_plus_ours(qol, ps):
    ours = {"flair", "stats", "warp", "vault", "trade", "friend", "shops", "image"}
    tree = set(qol.con.test("tree", VISITOR)["commands"])
    assert tree == VANILLA | ours, sorted(tree ^ (VANILLA | ours))


def test_warmup_is_interrupted_by_damage_then_works_standing_still(qol, ps):
    owner, visitor = ps[OWNER], ps[VISITOR]
    code = set_warp(qol, owner, "warmup")
    mark = qol.con.mark
    visitor.chat(f"/warp {code}")
    time.sleep(1.0)
    assert any(m["key"] == "warp-warmup" for m in msgs(qol, mark, VISITOR)), msgs(qol, mark, VISITOR)
    qol.con.run(f"damage {VISITOR} 1 minecraft:cactus")
    time.sleep(3.0)
    keys = [m["key"] for m in msgs(qol, mark, VISITOR)]
    assert "warp-warmup-cancelled" in keys and "warp-done" not in keys, keys
    w, x, y, z = pos(qol, VISITOR)
    assert abs(x - (B[0] + 0.5)) < 1 and abs(z - (B[2] + 0.5)) < 1, "moved despite the interruption"
    warp(qol, visitor, code, "warp-done")              # standing still: arrives (the interrupted try cost no cooldown)


def test_no_warp_right_after_pvp(qol, ps):
    owner, visitor = ps[OWNER], ps[VISITOR]
    code = set_warp(qol, owner, "fight")
    qol.con.run(f"damage {VISITOR} 1 minecraft:player_attack by {OTHER}")
    time.sleep(0.5)
    warp(qol, visitor, code, "warp-combat")
    qol.con.clock(15)                                   # the 10 s tag is over
    warp(qol, visitor, code, "warp-done")


def test_the_end_answers_only_after_the_dragon(qol, ps):
    owner, visitor = ps[OWNER], ps[VISITOR]
    end = "minecraft:the_end"
    qol.con.run(f"execute in {end} run forceload add 92 92 108 108")
    qol.con.run(f"execute in {end} run fill 96 70 96 104 74 104 air")
    qol.con.run(f"execute in {end} run fill 96 69 96 104 69 104 end_stone")
    qol.con.run(f"execute in {end} run tp {OWNER} 100.5 70 100.5")
    time.sleep(1.5)
    code = set_warp(qol, owner, "end")
    warp(qol, visitor, code, "warp-end-locked")
    qol.con.run(f"tp {OWNER} {A[0] + 0.5} {A[1]} {A[2] + 0.5}")
