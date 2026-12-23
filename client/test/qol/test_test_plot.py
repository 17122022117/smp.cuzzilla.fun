"""The test plot is a TEST plot (owner 2026-12-22): "anything you ask me to test should be testable there".

The qol world is turned into the test plot for each test (`plot()`): it leaves `qol.worlds` (so nothing here works
because it is a season world) and becomes `test-guard.worlds`, so TestGuard watches it exactly like the live testworld
(no mobs, banned items, entity caps, creative clean-up, redstone throttle). Then the features the owner couldn't try
there run for real in the browser client: /gamemode for everyone (own mode only, only on the plot), lucky blocks with
every outcome (the traps' own zombies, creeper, TNT and sheep let through, and gone again), mailboxes (post, ping, ping
on login, owner-only), a test signal pod for an op, and a round of the other features that used to say "only in the
season worlds". Through all of it the guard still stops everyone else's monsters (animals: test_test_plot_world.py).
"""
import contextlib
import time

import pytest

from qol_fixtures import GROUND, WORLD
from qol import test_lucky as tl
from qol import test_mailbox as tm

A, B = "smptester", "smpalt"
X, Z = 5200, 900                       # its own chunks


@contextlib.contextmanager
def plot(qol, extra=None):
    """The qol world as the live test plot: not a season world, guarded."""
    with qol.override({"qol.worlds": ["somewhere_else"], "test-guard.worlds": [WORLD], **(extra or {})}):
        time.sleep(1.5)                # TestPlotModes re-checks every second
        yield


def msgs(qol, mark, to=None, key=None):
    return [m for m in qol.con.logs("SMPMSG", mark) if (to is None or m["to"] == to) and (key is None or m["key"] == key)]


def tree(qol, name):
    return set(qol.con.test("tree", name)["commands"])


def wait(cond, what, timeout=10):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if cond():
            return
        time.sleep(0.2)
    raise AssertionError(what)


def mode(qol, name):
    return qol.con.player(name)["gamemode"].lower()


@pytest.fixture
def two(qol):
    pa, pb = qol.player(A), qol.player(B)
    for p in (pa, pb):
        p.close_any_screen()
        qol.scene.clear_inv(p.name)
        qol.con.run(f"gamemode survival {p.name}")
    qol.scene.clear_area(X, Z, r=10)
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5}")
    qol.con.run(f"tp {B} {X + 4.5} {GROUND} {Z + 0.5}")
    yield pa, pb
    for p in (pa, pb):
        p.close_any_screen()
        qol.con.run(f"gamemode survival {p.name}")


# ------------------------------------------------------------------ /gamemode, /help, the hint
def test_everyone_switches_their_own_mode_on_the_test_plot_and_only_there(qol, two):
    pa, pb = two
    assert "gamemode" not in tree(qol, A), "a season world: /gamemode stays the ops' command"
    pa.chat("/gamemode creative")
    time.sleep(1)
    assert mode(qol, A) == "survival"
    with plot(qol):
        assert "gamemode" in tree(qol, A), "on the test plot the command shows in tab-complete"
        assert qol.con.test("state", "test-plot-modes")["granted"], "granted"
        pa.chat("/gamemode creative")
        wait(lambda: mode(qol, A) == "creative", "typed /gamemode creative on the plot")
        pa.chat("/gamemode survival")
        wait(lambda: mode(qol, A) == "survival", "and back")
        mark = qol.con.mark
        pa.chat(f"/gamemode creative {B}")
        pa.chat(f"/minecraft:gamemode spectator {B}")
        time.sleep(1)
        assert mode(qol, B) == "survival", "someone else's mode is never theirs to change"
        refused = [l for l in qol.con.logs("SMPTESTPLOT", mark) if l["event"] == "gamemode-refused"]
        assert len(refused) == 2, refused
        assert len(msgs(qol, mark, A, "test-plot-gamemode-self")) == 2
        pa.chat(f"/gamemode creative {A}")                          # their own name is themselves
        wait(lambda: mode(qol, A) == "creative", "own name")
        # /help: the test plot page is listed and opens here
        mark = qol.con.mark
        pa.chat("/help")
        time.sleep(1)
        lines = [l["plain"] for l in qol.con.logs("SMPHELP", mark)]
        assert any(l.startswith("/help testplot") for l in lines), lines
        assert lines[-1].startswith("/help features"), lines
        mark = qol.con.mark
        pa.chat("/help testplot")
        time.sleep(1)
        page = " ".join(l["plain"] for l in qol.con.logs("SMPHELP", mark))
        assert "/gamemode survival" in page and "/gamemode creative" in page, page
        qol.brand.assert_ok(msgs(qol, mark))
    wait(lambda: "gamemode" not in tree(qol, A), "off the plot the command is gone again", timeout=6)
    mark = qol.con.mark
    pa.chat("/help")
    pa.chat("/help testplot")
    time.sleep(1)
    lines = [l["plain"] for l in qol.con.logs("SMPHELP", mark)]
    assert not any("testplot" in l or "/gamemode" in l for l in lines), lines


def test_the_test_plot_hint_comes_once_on_joining_there(qol, two):
    with plot(qol):
        qol.con.test("hints", A)
        qol.forget(A)
        time.sleep(1.5)
        mark = qol.con.mark
        qol.player(A)
        wait(lambda: msgs(qol, mark, A, "hint-test-plot"), "the test plot hint on joining", timeout=15)
        got = msgs(qol, mark, A, "hint-test-plot")
        assert len(got) == 1 and "/gamemode survival" in got[0]["plain"] and "/help testplot" in got[0]["plain"], got
        qol.brand.assert_ok(got)
        qol.forget(A)
        time.sleep(1.5)
        mark = qol.con.mark
        qol.player(A)
        time.sleep(5)
        assert not msgs(qol, mark, A, "hint-test-plot"), "never twice"


# ------------------------------------------------------------------ lucky blocks
@pytest.fixture
def opener(qol):
    p = qol.player(A)
    qol.con.test("reset", "lucky")
    qol.scene.clear_inv(p.name)
    p.close_any_screen()
    yield p
    qol.con.run("kill @e[type=minecraft:tnt]")
    qol.con.test("state", "respawn", p.name)
    qol.con.run(f"gamemode survival {p.name}")
    qol.con.run(f"effect clear {p.name}")
    p.close_any_screen()
    qol.con.test("reset", "lucky")


def test_lucky_blocks_place_open_and_every_outcome_happens_on_the_test_plot(qol, opener):
    """Placed by hand in creative (the plot's mode), opened by hand, then every outcome once. The traps' own zombies,
    creeper, TNT and sheep come through the no-mobs rule and leave again after mob-seconds; the console's zombie
    (anyone's spawn but the lucky block's) is still stopped; a console sheep is let in (plot animals, owner 12-23)."""
    p = opener
    with plot(qol, {"lucky-blocks.mob-seconds": 6}):
        qol.con.run(f"gamemode creative {p.name}")
        bx, bz = X, Z + 40
        qol.scene.clear_area(bx, bz, r=6)
        qol.con.test("state", "lucky-item", p.name)
        time.sleep(0.3)
        p.aim(bx - 2, GROUND, bz, at=(bx, GROUND - 1, bz), dy=0.9)
        mark = qol.con.mark
        p.use()
        # (creative keeps the stack and a held click can place a second one next to it: the first one is ours)
        wait(lambda: [l["event"] for l in qol.con.logs("SMPLUCKY", mark)][:1] == ["placed"], "placed on the test plot")
        time.sleep(0.5)
        first, *extra = [l for l in qol.con.logs("SMPLUCKY", mark) if l["event"] == "placed"]
        bx, bz = first["x"], first["z"]
        for e in extra:                                                  # out of the way of the first one
            qol.scene.set(e["x"], e["y"], e["z"], "air")
        assert not msgs(qol, mark, A, "lucky-block-world")
        logs = tl.open_it(qol, p, bx, GROUND, bz, "coal")
        assert tl.opened(logs)["outcome"] == "coal"
        qol.con.run(f"gamemode survival {p.name}")                     # the traps go for a survival opener
        qol.con.run(f"effect give {p.name} resistance 300 4 true")
        qol.con.run(f"effect give {p.name} fire_resistance 300 0 true")
        seen = {}
        for i, pick in enumerate(tl.FORCED):
            oid = pick.split(":")[0]
            qol.con.test("reset", "lucky")                             # the 10 s cooldown (tested in test_lucky)
            qol.con.test("state", "respawn", p.name)
            qol.con.food(p.name, 20)
            bx, y, bz = tl.site(qol, i, platform=12 if oid == "pit" else 0)
            o = tl.opened(tl.open_it(qol, p, bx, y, bz, pick))
            assert o["outcome"] == oid, o
            time.sleep(0.4)
            got = tl.around(qol, bx, y, bz, r=8)["entities"]
            seen[pick] = (o, got, tl.lucky(qol)["mobs"])
            if oid == "zombies":
                assert got.get("zombie") == 3, got
            elif oid == "creeper":
                assert got.get("creeper") == 1, got
            elif oid == "sheep":
                assert got.get("sheep") == 16, got
            elif oid == "tnt":
                assert got.get("tnt") == 1, f"the trap's TNT was stopped: {got}"
            elif oid in ("lava", "cage", "pit"):
                assert int(o["detail"].split()[0]) > 0, o
            qol.con.run(f"tp {p.name} {bx - 2} {y} {bz}")
        # the visitors leave: trap mobs after mob-seconds as in the season; the sheep too, only on the test plot
        wait(lambda: not tl.lucky(qol)["mobs"], "the trap mobs and sheep never left", timeout=20)
        for k in ("zombie", "creeper", "sheep"):
            assert qol.con.test("count", WORLD, tl.X - 16, GROUND - 20, tl.Z - 16, tl.X + 32 * len(tl.FORCED), GROUND + 30,
                                tl.Z + 16, k)["total"] == 0, k
        # the guard is still there for everyone else's monsters (animals are welcome on the plot since 12-23:
        # test-guard.animals, qol/test_test_plot_world.py)
        qol.con.run(f"summon minecraft:zombie {X} {GROUND} {Z + 40}")
        qol.con.run(f"summon minecraft:sheep {X} {GROUND} {Z + 41}")
        time.sleep(0.5)
        ents = tl.around(qol, X, GROUND, Z + 40, r=6)["entities"]
        assert not ents.get("zombie") and ents.get("sheep") == 1, ents
        qol.con.run(f"kill @e[type=minecraft:sheep,x={X - 6},y={GROUND - 2},z={Z + 34},dx=12,dy=8,dz=12]")


def test_sheep_stay_in_a_season_world(qol, opener):
    """Only the test plot sends the sheep away: in a season world they are a gift and stay."""
    p = opener
    with qol.override({"lucky-blocks.mob-seconds": 3}):
        bx, y, bz = tl.site(qol, 30)
        qol.con.run("kill @e[type=minecraft:sheep]")         # only this opening's sheep in the count below
        tl.open_it(qol, p, bx, y, bz, "sheep")
        time.sleep(6)
        # 6 s of grazing: one had strolled past 8 blocks (15 within 8, 2026-12-22); none may be gone
        assert tl.around(qol, bx, y, bz, r=16)["entities"].get("sheep") == 16
        qol.con.run("kill @e[type=minecraft:sheep]")


# ------------------------------------------------------------------ mailboxes
def test_mailboxes_post_ping_and_ping_on_login_on_the_test_plot(qol, two):
    pa, pb = two
    qol.con.test("reset", "mailboxes")
    qol.scene.clear_area(tm.X, tm.Z, r=10)
    with plot(qol):
        mark = qol.con.mark
        tm.place_box(qol, pa)
        assert tm.boxes(qol) and not msgs(qol, mark, A, "mailbox-world")
        qol.con.run(f"tp {A} {tm.X - 6.5} {GROUND} {tm.Z + 0.5}")
        mark = qol.con.mark
        tm.send_letter(qol, pb, "testing the mailbox on the test plot")
        assert len(tm.events(qol, mark, "sent")) == 1, qol.con.logs("SMPMAIL", mark)
        assert len(msgs(qol, mark, A, "mail-arrived")) == 1, "pinged right away"
        # B can't take it out: right-clicking gives B the dialog to write, never A's mail
        tm.open_dialog(qol, pb)
        tm.close_dialog(pb)
        pb.close_any_screen()
        assert not tm.mail(qol)["open"]
        # offline: told on login
        qol.forget(A)
        time.sleep(1.5)
        mark = qol.con.mark
        tm.send_letter(qol, pb, "and while you were away")
        assert len(tm.events(qol, mark, "sent")) == 1
        mark = qol.con.mark
        pa = qol.player(A)
        wait(lambda: msgs(qol, mark, A, "mail-waiting"), "the login ping on the test plot", timeout=15)
        # only the owner takes it out
        qol.con.run(f"tp {A} {tm.X - 2.5} {GROUND} {tm.Z + 0.5}")
        pa.aim(tm.X - 2, GROUND, tm.Z, at=tm.BOX, dy=0.5)
        mark = qol.con.mark
        pa.open_screen(pa.use, name="ContainerScreen")
        time.sleep(0.5)
        assert tm.events(qol, mark, "opened-own")
        pa.click(pa.container_slot_xy(tm.O_ROWS, 0), shift=True)
        time.sleep(0.8)
        pa.close_screen()
        assert tm.inv_count(qol, A, "written_book") == 1
    qol.con.test("reset", "mailboxes")


# ------------------------------------------------------------------ an op's test signal pod
def test_an_op_lands_a_test_signal_pod_near_them_that_never_reaches_discord(qol, two):
    pa, pb = two
    qol.con.test("reset", "drops")
    qol.con.run(f"op {A}")
    # like production (`ops.sh perms` denies smppolish.admin to the default group): an op with the node of their own
    qol.con.run(f"lp user {A} permission set smppolish.admin true")
    try:
        with plot(qol):
            events, mark = len(qol.stack.bot_events), qol.con.mark
            pa.chat("/smppolish drop now")
            wait(lambda: any(l["event"] == "landed" for l in qol.con.logs("SMPDROP", mark)), "no test pod landed")
            land = next(l for l in qol.con.logs("SMPDROP", mark) if l["event"] == "landed")
            d = ((land["x"] - X) ** 2 + (land["z"] - Z) ** 2) ** 0.5
            assert 8 <= d <= 45, land
            assert len(msgs(qol, mark, B, "drop-detected")) == 1, "the people on the plot are told"
            time.sleep(1)
            assert not [e for e in qol.stack.bot_events[events:] if "drop" in str(e)], qol.stack.bot_events[events:]
            qol.con.run("smppolish drop cancel")
    finally:
        qol.con.run(f"lp user {A} permission unset smppolish.admin")
        qol.con.run(f"deop {A}")
        qol.con.test("reset", "drops")


# ------------------------------------------------------------------ the rest that said "only in the season worlds"
def test_the_season_world_features_answer_on_the_test_plot(qol, two):
    pa, pb = two
    with plot(qol):
        mark = qol.con.mark
        # /vault
        pa.open_screen(lambda: pa.chat("/vault"))
        st = qol.con.player(A)
        assert st["open"] == "CHEST" and "vault" in st["openTitle"], st
        pa.close_screen()
        # /warp set
        pa.chat("/warp set plot")
        time.sleep(1)
        assert [w for w in qol.con.test("state", "warps") if w.get("label") == "plot"], qol.con.test("state", "warps")
        # /trade
        pa.chat(f"/trade {B}")
        time.sleep(1)
        # radio: on the air while held
        qol.con.test("state", "radio-item", f"{A} 7")
        time.sleep(0.5)
        r = qol.con.test("state", "radio", A)
        assert r["held"] == 7 and r["tx"], r
        offs = {m["key"] for m in msgs(qol, mark) if m["key"].endswith("-off") or m["key"].endswith("-world")}
        assert not offs, offs
        assert msgs(qol, mark, B, "trade-request"), [m["key"] for m in msgs(qol, mark)]
        # vein mining: the world features
        qol.scene.clear_inv(A)
        qol.scene.fill(X + 3, GROUND, Z + 3, X + 3, GROUND + 2, Z + 3, "iron_ore")
        qol.con.run(f"item replace entity {A} hotbar.0 with diamond_pickaxe")
        pa.sneak(True)
        try:
            pa.aim(X + 1, GROUND, Z + 3, at=(X + 3, GROUND, Z + 3), sneaking=True)
            pa.mine_until_gone((X + 3, GROUND, Z + 3))
        finally:
            pa.sneak(False)
        time.sleep(1)
        assert qol.con.block(X + 3, GROUND + 2, Z + 3)["type"] == "air", "the whole vein came out (vein mining)"
        qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5}")
        # graves: a survival death on the plot leaves a grave
        qol.con.test("reset", "graves")
        qol.con.run(f"item replace entity {A} hotbar.1 with diamond 3")
        qol.con.run(f"kill {A}")
        time.sleep(1)
        g = qol.con.test("state", "graves")
        assert [x for x in g if x["owner"] == A], g
        qol.con.test("state", "respawn", A)
        qol.con.test("reset", "graves")
        qol.con.test("reset", "warps")
        pa.close_any_screen()
        pb.close_any_screen()


# ------------------------------------------------------------------ our own items through a relog and a world change
KIT = "scope=scope_acog_ta31;muzzle=muzzle_silencer_ursus;grip=grip_magpul_afg"


def relog(qol, p):
    qol.con.run(f"kick {p.name} relog test")
    p.page.reload()
    p.g.in_world = False
    p.g.wait_until(lambda: p.g.in_world, f"{p.name} back in the world")
    p.page.wait_for_timeout(2500)


def ours(qol, name):
    """Every item with its full data (components, custom_data = PDC), the banned tnt left out."""
    return {k: v for k, v in qol.con.inv(name)["slots"].items() if v["type"] != "tnt"}


def glide(qol, p, state):
    """Falling from high up, Space held across a tick until the server says they glide."""
    qol.scene.tp(p.name, X + 0.5, GROUND + 60, Z + 0.5)
    p.grab()
    p.page.wait_for_timeout(400)
    for _ in range(8):
        p.page.keyboard.down("Space")
        p.page.wait_for_timeout(200)
        p.page.keyboard.up("Space")
        p.page.wait_for_timeout(100)
        if state()["gliding"]:
            return
    raise AssertionError(f"not gliding: {state()}")


def land(qol, p, state):
    qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5)
    wait(lambda: not state()["gliding"], "landed", 10)


def test_our_own_items_keep_all_their_data_through_a_relog_and_a_world_change(qol, two):
    """Owner 12-23: an armored elytra came back as a plain chestplate after leaving and rejoining the test plot. The
    join / world-change sweep rebuilt every item from the creative menu's data only, so all our items lost theirs (guns,
    hang glider, radio, shulker contents...). The inventory there is the server's own data: only banned items go."""
    pa, _ = two
    with plot(qol):
        qol.scene.clear_inv(A)
        qol.con.run(f"effect give {A} resistance 300 4 true")
        assert qol.con.test("state", "gun-give", f"{A} m4a1")["given"]               # slot 0
        pa.key("1")
        pa.page.wait_for_timeout(800)
        assert qol.con.test("state", "gun-attach", f"{A} {KIT}")["ok"]
        assert qol.con.test("state", "armored-item", f"{A} 1")["given"]
        assert qol.con.test("state", "radio-item", f"{A} 7 bag")["given"]           # slot 20
        assert qol.con.test("state", "glider-item", A)["given"]                     # off hand (40)
        qol.con.run(f'item replace entity {A} hotbar.5 with shulker_box[container=[{{slot:0,item:{{id:"minecraft:diamond",count:5}}}}]]')
        qol.con.run(f"item replace entity {A} hotbar.6 with tnt 3")                 # banned on the plot
        before = ours(qol, A)
        assert [before[s]["type"] for s in ("0", "1", "5")] == ["carrot_on_a_stick", "diamond_chestplate", "shulker_box"], before
        assert {"20", "40"} <= set(before), before
        assert "scope_acog_ta31" in before["0"]["components"], before["0"]
        assert "armored-elytra" in before["1"]["components"] and "glider" in before["1"]["components"], before["1"]

        relog(qol, pa)
        after = qol.con.inv(A)["slots"]
        assert "6" not in after, f"the banned tnt is still there: {after['6']}"
        assert ours(qol, A) == before, {s: (before.get(s), after.get(s)) for s in set(before) | set(after) if before.get(s) != after.get(s)}

        qol.con.run(f"execute in minecraft:the_nether run tp {A} 0.5 128 0.5")    # the bedrock roof: an unguarded world
        wait(lambda: qol.con.player(A)["world"] != WORLD, f"in the nether: {qol.con.player(A)}")
        pa.page.wait_for_timeout(2500)
        qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 0.5} {GROUND} {Z + 0.5}")
        wait(lambda: qol.con.player(A)["world"] == WORLD, "back on the plot")
        pa.page.wait_for_timeout(2500)
        assert ours(qol, A) == before, "a world change changed an item"

        # ... and they still work: the gun fires, the armored elytra and the glider glide, the radio is on the air
        pa.key("1")
        pa.aim(X, GROUND, Z, at=(X, GROUND + 3, Z + 40), stand_y=GROUND, dy=0.5)
        pa.page.wait_for_timeout(1500)
        mark = qol.con.mark
        fired = lambda: [l for l in qol.con.logs("SMPGUN", mark) if l.get("player") == A and l["event"] in ("hit", "miss")]
        for _ in range(6):                     # (a click right after the pack reload can be swallowed)
            if fired():
                break
            pa.attack_hold(80)
            pa.page.wait_for_timeout(500)
        assert fired() and fired()[0]["gun"] == "m4a1", qol.con.logs("SMPGUN", mark)

        glider = lambda: qol.con.test("state", "glider", A)                          # the kept glider, in the off hand
        assert glider()["offhand"], glider()
        glide(qol, pa, glider)
        land(qol, pa, glider)

        qol.con.run(f"item replace entity {A} weapon.offhand with air")             # then the armored elytra alone
        qol.con.run(f"item replace entity {A} armor.chest from entity {A} hotbar.1")
        qol.con.run(f"item replace entity {A} hotbar.1 with air")
        armored = lambda: qol.con.test("state", "armored", A)
        assert armored()["armored"] and armored()["canGlide"], armored()
        glide(qol, pa, armored)
        land(qol, pa, armored)

        qol.con.run(f"item replace entity {A} weapon.mainhand from entity {A} inventory.11")
        wait(lambda: (r := qol.con.test("state", "radio", A))["held"] == 7 and r["tx"], "the radio on the air", 5)
        qol.scene.clear_inv(A)
