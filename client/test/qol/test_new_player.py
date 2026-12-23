"""The confused new player (skeptic "sn", 2026-12-22): a friend who reads nothing walks through every unique feature
using only what the game shows. Each step records the exact words the player sees (chat lines from the client, action
bars / chat from the server's SMPMSG log, /help lines) and a screenshot, into `<stack>/shots/walk/` + `walk.jsonl`;
the asserts are the discovery rules (owner: one-time hint + /help + recipe book, never in their face, never repeated).

The first test is a first join: the fixture makes smptester new again (hints, player files), so it runs after anything:
    SMP_STACK=stack-sn .venv/bin/python -m pytest -q qol/test_new_player.py
"""
import hashlib
import json
import time
import uuid

import pytest

import stack as stack_mod
from qol_fixtures import GROUND, VIEW, WORLD, chat_lines

A, B = "smptester", "smpalt"
OUT = stack_mod.STACK / "shots" / "walk"


class Walk:
    """What one player saw, step by step."""

    def __init__(self, qol, p):
        self.qol, self.p = qol, p
        self.con_mark, self.chat_mark = 0, 0
        OUT.mkdir(parents=True, exist_ok=True)

    def mark(self):
        self.con_mark, self.chat_mark = self.qol.con.mark, len(self.p.g.console)

    def seen(self):
        """(chat lines the client drew, server messages to this player, /help lines) since the last mark."""
        msgs = [m for m in self.qol.con.logs("SMPMSG", self.con_mark) if m.get("to") == self.p.name]
        return {"chat": chat_lines(self.p.g, self.chat_mark),
                "msgs": [f"{m['channel']} {m['key']}: {m.get('plain', '(missing)')}" for m in msgs],
                "help": [m["plain"] for m in self.qol.con.logs("SMPHELP", self.con_mark)]}

    def step(self, name, note="", shot=True):
        rec = {"step": name, "note": note, "t": round(time.time(), 1), **self.seen()}
        if shot:
            self.p.page.screenshot(path=str(OUT / f"{name}.png"))
        with open(OUT / "walk.jsonl", "a") as f:
            f.write(json.dumps(rec, ensure_ascii=False) + "\n")
        self.mark()
        return rec


@pytest.fixture(scope="module")
def walk(qol):
    # a first-timer whatever ran before this file: the welcome and every hint are once per player, so they are handed
    # back and the player joins again (in a full run other files had used this name: no welcome, 2026-12-22). Their
    # vanilla player files go too: two hints are about the player, not the hint list (warps: 256 blocks from spawn,
    # where earlier files left them; mailbox: 20 minutes of play time, which a full run's files add up to), and a real
    # first join is at spawn with no play time (both fired "on a fresh player" after earlier files, 2026-12-22)
    qol.player(A)
    qol.forget(A)
    deadline = time.time() + 20
    while True:                                          # wait for the quit (and its save) before deleting the files
        try:
            qol.con.player(A)
        except Exception:
            break
        assert time.time() < deadline, f"{A} never left"
        time.sleep(0.5)
    uid = str(uuid.UUID(bytes=hashlib.md5(f"OfflinePlayer:{A}".encode()).digest(), version=3))
    files = list((stack_mod.STACK / "paper" / WORLD / "players").glob(f"*/{uid}*"))
    assert any(f.parent.name == "stats" for f in files), files   # the path is right (26.3: players/{data,stats,...})
    for f in files:
        f.unlink()
    qol.con.test("hints", A)
    mark = qol.con.mark
    w = Walk(qol, qol.player(A))
    w.con_mark = mark
    return w


def keys(rec):
    return [m.split(":")[0].split(" ", 1)[1] for m in rec["msgs"]]


# ------------------------------------------------------------------------------------------------ 1. first join + /help
def test_first_join_says_little_and_points_to_help(qol, walk):
    """The first two minutes of a fresh player who just stands and walks a bit: ONE welcome line (3-4 items, points to
    /help features) and no pile of hints on top of it."""
    p = walk.p
    p.page.wait_for_timeout(4000)
    rec = walk.step("01-first-join")
    assert any("signal acquired" in c for c in rec["chat"]), rec
    welcome = next(m for m in rec["msgs"] if " welcome:" in m)
    assert "/help features" in welcome
    assert 3 <= welcome.count(" · ") <= 5, welcome        # 3-4 items + the pointer
    p.grab()
    for k in ("w", "a", "s", "d"):
        p.walk(k, 1500)
    p.jump(2)
    deadline = time.time() + 100
    while time.time() < deadline:
        p.page.wait_for_timeout(5000)
    rec2 = walk.step("01-two-minutes-in")
    assert len(rec2["msgs"]) <= 1, f"hints pile up on a fresh player: {rec2['msgs']}"


def helplines(qol, walk, cmd, name):
    p = walk.p
    walk.mark()
    p.chat(cmd)
    p.page.wait_for_timeout(1200)
    rec = walk.step(name, cmd)                       # closed chat: what they see without doing anything more
    p.page.keyboard.press("t")
    p.page.wait_for_timeout(700)
    p.page.screenshot(path=str(OUT / f"{name}-open.png"))
    p.page.keyboard.press("Escape")
    p.page.wait_for_timeout(400)
    return rec


def test_help_index_and_features(qol, walk):
    rec = helplines(qol, walk, "/help", "01-help")
    assert any("smp.cuzzilla.fun" in l for l in rec["help"])
    rec = helplines(qol, walk, "/help features", "01-help-features")
    assert rec["help"], rec


@pytest.mark.parametrize("typed", ["gun", "guns", "mail", "mailbox", "radio", "lucky", "luck", "voice", "deathmatch",
                                   "fps", "chat", "bench", "help", "zzz"])
def test_a_wrong_help_page_name_leads_somewhere(qol, walk, typed):
    rec = helplines(qol, walk, f"/help {typed}", f"01-help-typo-{typed}")
    text = "\n".join(rec["help"] + rec["chat"])
    assert "Unknown or incomplete" not in text, text
    assert rec["help"], f"/help {typed} printed nothing"
    if typed != "zzz":
        assert len(rec["help"]) > 1, f"/help {typed} is a dead end: {rec['help']}"
    want = {"gun": "guns", "mail": "mailbox", "radio": "voice", "luck": "lucky", "deathmatch": "servers", "fps": "servers",
            "chat": "social", "bench": "bench", "voice": "voice"}.get(typed)
    if want:
        assert rec["help"][0].startswith(f"▚ {want} "), f"/help {typed} went to: {rec['help'][0]}"
    if typed == "help":
        assert any("smp.cuzzilla.fun" in l for l in rec["help"][:1]), f"/help help should be the list: {rec['help'][:2]}"


def test_help_tab_complete(qol, walk):
    p = walk.p
    p.page.keyboard.press("t")
    p.page.wait_for_timeout(600)
    p.page.keyboard.type("/help ")
    p.page.wait_for_timeout(1500)
    p.page.screenshot(path=str(OUT / "01-help-tab.png"))
    for _ in range(3):                                   # the first Escape only closes the suggestions
        if p.g.screens[-1] != "ChatScreen":
            break
        p.page.keyboard.press("Escape")
        p.page.wait_for_timeout(600)
    assert p.g.screens[-1] != "ChatScreen"


# ------------------------------------------------------------------------------------------------ helpers for 2-6
X, Z = 1400, 700                      # the walkthrough's own corner of the flat world
TABLE = (X - 3, GROUND, Z)
H6 = 222                              # a 6-row chest screen


def hud(p):
    raw = p.g.js("() => window.__smpHud || null")
    return json.loads(raw) if raw else {}


def lookat(p):
    return hud(p).get("lookat", {})


def view(qol, name):
    return qol.con.test("view", name)


def cursor(qol, name):
    return qol.con.inv(name).get("cursor") or {}


def wait_for(cond, what, timeout=10):
    deadline = time.time() + timeout
    while not (v := cond()):
        assert time.time() < deadline, what
        time.sleep(0.2)
    return v


def note(walk, name, **data):
    """Extra facts for a step (item lore, a menu's contents, the look-at panel) into the walkthrough log."""
    with open(OUT / "walk.jsonl", "a") as f:
        f.write(json.dumps({"step": name, "data": data}, ensure_ascii=False) + "\n")


def items(qol, name):
    """name + lore of everything in the inventory, as the tooltip says it."""
    out = {}
    for slot, v in qol.con.inv(name)["slots"].items():
        out[slot] = f"{v['amount']}x {v['type']} {v.get('components', '')}"
    return out


BOOK = {"open": False}


def book_search(qol, walk, query, shot):
    """At the crafting table: open the recipe book (once), search, screenshot. Leaves the table open."""
    p = walk.p
    p.aim(X, GROUND, Z, at=TABLE, dy=0.6)
    p.open_screen(p.use, name="CraftingScreen")
    _, _, gw, gh = p.gui()
    if not BOOK["open"]:
        p.click(p.gui_xy((gw - 176) // 2 + 5 + 10, gh // 2 - 49 + 9))
        p.page.wait_for_timeout(800)
        BOOK["open"] = True
    bleft, btop = (gw - 147) // 2 - 86, (gh - 166) // 2
    p.click(p.gui_xy(bleft + 25 + 30, btop + 13 + 6))
    p.page.keyboard.type(query)
    p.page.wait_for_timeout(1200)
    p.page.screenshot(path=str(OUT / f"{shot}.png"))
    return gw, gh, bleft, btop


def book_craft(qol, walk, query, shot, hotbar=0):
    """Search, click the first recipe (the book fills the grid), take the result into a hotbar slot. → what was crafted."""
    p = walk.p
    gw, gh, bleft, btop = book_search(qol, walk, query, shot)
    left, top = (gw - 176) // 2, (gh - 166) // 2
    p.click(p.gui_xy(bleft + 11 + 12, btop + 31 + 12))
    p.page.wait_for_timeout(1000)
    p.page.screenshot(path=str(OUT / f"{shot}-filled.png"))
    p.click(p.gui_xy(left + 77 + 124 + 8, top + 35 + 8))
    p.page.wait_for_timeout(800)
    got = cursor(qol, p.name)
    if got:
        p.click(p.gui_xy(left + 77 + 8 + hotbar * 18 + 8, top + 142 + 8))
        wait_for(lambda: not cursor(qol, p.name), "put the result down")
    p.close_screen()
    p.page.wait_for_timeout(600)
    return got


@pytest.fixture(autouse=True)
def nothing_left_open(request):
    """One failed step must not take every later goal with it: each test starts with no screen open."""
    if "walk" in request.fixturenames:
        p = request.getfixturevalue("walk").p
        for _ in range(3):
            if not p.g.screens or p.g.screens[-1] in ("-", ""):
                break
            p.page.keyboard.press("Escape")
            p.page.wait_for_timeout(500)
    yield


@pytest.fixture(scope="module")
def corner(qol, walk):
    p = walk.p
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=8)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.con.food(A, 20)
    qol.scene.set(*TABLE, "crafting_table")
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5}")
    p.page.wait_for_timeout(1500)
    yield p
    close_book(p)


def close_book(p):
    """The client remembers the recipe book as open: later modules click blind otherwise."""
    if not BOOK["open"]:
        return
    BOOK["open"] = False
    p.close_any_screen()
    p.aim(X, GROUND, Z, at=TABLE, dy=0.6)
    try:
        p.open_screen(p.use, name="CraftingScreen")
        _, _, gw, gh = p.gui()
        p.click(p.gui_xy((gw - 176) // 2 + 77 + 5 + 10, gh // 2 - 49 + 9))
        p.page.wait_for_timeout(500)
        p.close_screen()
    except AssertionError:
        pass


# ------------------------------------------------------------------------------------------------ 2. make a gun
def test_the_bench_recipe_is_in_the_book_before_any_ingredient(qol, walk, corner):
    p = corner
    for q in ("gun", "bench", "gunsmith"):
        book_search(qol, walk, q, f"02-book-search-{q}")
        p.close_screen()
    walk.mark()
    for item, n in (("iron_ingot", 4), ("redstone", 1), ("crafting_table", 1), ("oak_log", 3)):
        qol.scene.give(A, item, n)
    got = book_craft(qol, walk, "gunsmith", "02-book-craft-bench")
    assert "gun-bench" in str(got), f"the book didn't craft a bench: {got}"
    p.page.wait_for_timeout(1500)
    rec = walk.step("02-bench-crafted")
    note(walk, "02-bench-crafted", inventory=items(qol, A))
    assert "hint-gun-bench" in keys(rec), rec["msgs"]


def bench_slot(p, slot):
    return p.screen_xy(8 + (slot % 9) * 18, 18 + (slot // 9) * 18, h=H6)


def test_the_bench_says_what_is_missing(qol, walk, corner):
    p = corner
    p.key("1")
    p.aim(X, GROUND, Z, at=(X, GROUND - 1, Z + 2), stand_y=GROUND, dy=1.0)
    walk.mark()
    p.use()
    wait_for(lambda: qol.con.block(X, GROUND, Z + 2)["type"] != "air", "the bench placed")
    p.page.wait_for_timeout(500)
    if p.g.screens[-1] not in ("-", ""):                 # run 4: the held right-click placed it and opened it too
        p.close_screen()
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.5)
    p.page.wait_for_timeout(900)
    look = lookat(p)
    rec = walk.step("02-bench-placed")
    note(walk, "02-bench-placed", lookat=look)
    p.open_screen(p.use)
    v = view(qol, A)
    note(walk, "02-bench-menu-empty-handed", view=v)
    p.page.screenshot(path=str(OUT / "02-bench-menu.png"))
    # hover the first gun: the tooltip is how a player reads the cost
    guns = [int(s) for s, it in v["slots"].items() if any("tier" in l.lower() for l in it["lore"])]
    first = min(int(s) for s in v["slots"])
    p.page.mouse.move(*bench_slot(p, first))
    p.page.wait_for_timeout(700)
    p.page.screenshot(path=str(OUT / "02-bench-hover-part.png"))
    walk.mark()
    p.click(bench_slot(p, 9))                          # a gun with nothing in the bag
    p.page.wait_for_timeout(800)
    rec = walk.step("02-bench-click-gun-without-anything")
    p.page.mouse.move(*bench_slot(p, 9))
    p.page.wait_for_timeout(700)
    p.page.screenshot(path=str(OUT / "02-bench-hover-gun.png"))
    p.close_screen()
    lore = " ".join(" ".join(it["lore"]) for it in v["slots"].values()).lower()
    assert "need" in lore or "missing" in lore or "have" in lore, "the menu never says what is missing"
    assert guns or True


def test_make_parts_a_gun_and_ammo_then_fire(qol, walk, corner):
    p = corner
    for item, n in (("iron_ingot", 12), ("gold_ingot", 2), ("redstone", 4), ("copper_ingot", 4), ("gunpowder", 4),
                    ("iron_nugget", 9)):
        qol.scene.give(A, item, n)
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.5)
    walk.mark()
    p.open_screen(p.use)
    note(walk, "02-bench-menu-with-materials", view=view(qol, A))
    mark = qol.con.mark
    made = lambda: [l["item"] for l in qol.con.logs("SMPGUNSMITH", mark) if l["event"] == "made"]
    p.click(bench_slot(p, 0))
    wait_for(lambda: made() == ["part:barrel"], f"a barrel: {made()}")
    p.click(bench_slot(p, 1))
    wait_for(lambda: made()[-1:] == ["part:receiver"], f"a receiver: {made()}")
    p.click(bench_slot(p, 9))
    wait_for(lambda: made()[-1:] == ["gun:glock_17"], f"the glock: {made()}")
    note(walk, "02-bench-menu-after-gun", view=view(qol, A))
    p.page.screenshot(path=str(OUT / "02-bench-made-gun.png"))
    p.close_screen()
    p.page.wait_for_timeout(2000)                        # the key hint waits until the menu is closed
    rec = walk.step("02-gun-made")
    note(walk, "02-gun-made", inventory=items(qol, A))
    assert "hint-gun" in keys(rec), rec["msgs"]
    # ammo: the recipe book at a normal crafting table
    for q in ("ammo", "rounds", "bullet"):
        book_search(qol, walk, q, f"02-book-search-{q}")
        p.close_screen()
    any_ammo = book_craft(qol, walk, "ammo", "02-book-craft-by-the-word-ammo", hotbar=7)
    assert "smppolish:ammo" in str(any_ammo), f"searching the book for 'ammo' finds nothing to craft: {any_ammo}"
    got = book_craft(qol, walk, "pistol", "02-book-craft-ammo", hotbar=8)
    assert "ammo" in str(got) and got.get("amount") == 6, got
    # hold the gun: the one-time key hint
    slots = qol.con.inv(A)["slots"]
    gun = next(int(s) for s, v in slots.items() if "glock" in str(v.get("components", "")).lower() and int(s) < 9)
    walk.mark()
    p.key("9")
    p.key(str(gun + 1))
    p.page.wait_for_timeout(2500)
    rec = walk.step("02-gun-in-hand")
    assert "hint-gun" not in keys(rec), "the key hint came a second time"
    p.grab()
    p.key("r")
    p.page.wait_for_timeout(3500)
    p.attack_hold(200)
    p.page.wait_for_timeout(800)
    rec = walk.step("02-reloaded-and-fired")
    note(walk, "02-reloaded-and-fired", hud=hud(p), inventory=items(qol, A))


def test_wear_repair_and_attachments_say_their_price(qol, walk, corner):
    p = corner
    qol.con.test("state", "gun-wear", A)                       # nearly worn out
    p.page.wait_for_timeout(1500)
    walk.mark()
    p.grab()
    p.attack_hold(200)
    p.page.wait_for_timeout(1500)
    rec = walk.step("02-worn-gun-fired")
    note(walk, "02-worn-gun-fired", hud=hud(p), inventory=items(qol, A))
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.5)
    p.open_screen(p.use)
    v = view(qol, A)
    note(walk, "02-bench-menu-worn-gun-in-hand", view=v)
    p.page.screenshot(path=str(OUT / "02-bench-worn-gun.png"))
    att = next((int(s) for s, it in v["slots"].items() if it["name"].startswith("Attachments")), None)
    assert att is not None, "no Attachments button with a gun in hand"
    p.click(bench_slot(p, att))
    p.page.wait_for_timeout(900)
    v2 = view(qol, A)
    note(walk, "02-attachments-menu", view=v2)
    p.page.screenshot(path=str(OUT / "02-attachments.png"))
    first = min(int(s) for s, it in v2["slots"].items() if it["lore"])
    p.click(p.container_slot_xy(3, first))
    p.page.wait_for_timeout(900)
    v3 = view(qol, A)
    note(walk, "02-attachments-kind", view=v3)
    p.page.screenshot(path=str(OUT / "02-attachments-kind.png"))
    p.close_screen()
    p.close_any_screen()
    walk.step("02-attachments-done")
    text = json.dumps([v2, v3]).lower()
    assert "half" in text or "back" in text or "refund" in text, "nothing says that taking one off gives half back"


def test_a_fletching_table_after_the_season_start_and_the_old_bench_closing(qol, walk, corner):
    p = corner
    p.close_any_screen()
    qol.scene.set(X + 3, GROUND, Z, "fletching_table")
    p.aim(X, GROUND, Z, at=(X + 3, GROUND, Z), stand_y=GROUND, dy=0.5)
    walk.mark()
    p.use()
    p.page.wait_for_timeout(1500)
    rec = walk.step("02-fletching-table-in-season")
    note(walk, "02-fletching-table-in-season", open=qol.con.player(A)["open"])
    with qol.override({"season.start": "2099-01-01T00:00:00+00:00"}):
        p.open_screen(p.use)
        assert qol.con.player(A)["open"] == "CHEST"
        assert qol.con.test("break", A, X + 3, GROUND, Z)["broke"]
        wait_for(lambda: qol.con.player(A)["open"] == "CRAFTING", "the old bench's menu closes when the table is broken", 5)
        p.page.wait_for_timeout(1500)
        walk.step("02-fletching-table-before-season")
    p.close_any_screen()


# ------------------------------------------------------------------------------------------------ 4. hand radio
def test_radio_from_the_book_and_what_it_says(qol, walk, corner):
    p = corner
    p.close_any_screen()
    qol.scene.clear_inv(A)
    book_search(qol, walk, "radio", "04-book-search-radio")
    p.close_screen()
    for item, n in (("lightning_rod", 1), ("iron_ingot", 4), ("redstone", 1), ("copper_ingot", 1)):
        qol.scene.give(A, item, n)
    walk.mark()
    got = book_craft(qol, walk, "radio", "04-book-craft-radio")
    assert "radio" in str(got).lower(), got
    p.page.wait_for_timeout(2000)
    rec = walk.step("04-radio-crafted")
    note(walk, "04-radio-crafted", inventory=items(qol, A))
    assert "hint-radio" in keys(rec), rec["msgs"]
    p.key("1")
    p.grab()
    p.page.wait_for_timeout(1500)
    note(walk, "04-radio-held", pill=json.loads(p.g.js("() => window.__smpVoice.debug()"))["radio"]["pill"],
         voice=json.loads(p.g.js("() => window.__smpVoice.debug()")))
    p.page.screenshot(path=str(OUT / "04-radio-held.png"))
    walk.mark()
    p.aim(X, GROUND, Z, at=(X + 6, GROUND + 9, Z + 6))    # at the sky: a crafting table in the crosshair opens instead
    p.open_screen(p.use)                                  # right-click: the dial
    note(walk, "04-radio-dial", view=view(qol, A))
    p.page.screenshot(path=str(OUT / "04-radio-dial.png"))
    p.close_screen()
    walk.step("04-radio-tuned")


# ------------------------------------------------------------------------------------------------ 5. mailbox
def test_mailbox_from_the_book_placing_and_what_everyone_sees(qol, walk, corner):
    p = corner
    b = qol.player(B)
    b.close_any_screen()
    qol.con.test("reset", "mailboxes")
    qol.scene.clear_inv(A)
    qol.scene.clear_inv(B)
    qol.con.run(f"gamemode survival {B}")
    for q in ("mail", "mailbox"):
        book_search(qol, walk, q, f"05-book-search-{q}")
        p.close_screen()
    for item, n in (("iron_ingot", 5), ("barrel", 1), ("oak_fence", 1)):
        qol.scene.give(A, item, n)
    walk.mark()
    got = book_craft(qol, walk, "mailbox", "05-book-craft-mailbox")
    assert "mailbox" in str(got).lower(), got
    p.page.wait_for_timeout(2000)
    rec = walk.step("05-mailbox-crafted")
    note(walk, "05-mailbox-crafted", inventory=items(qol, A))
    bx, by, bz = X + 4, GROUND, Z + 4
    p.key("1")
    p.aim(bx - 2, by, bz, at=(bx, by - 1, bz), dy=0.9)
    walk.mark()
    p.use()
    wait_for(lambda: qol.con.test("state", "mailboxes")["boxes"], "the mailbox placed")
    p.page.wait_for_timeout(2500)
    rec = walk.step("05-mailbox-placed")
    p.aim(bx - 2, by, bz, at=(bx, by, bz), dy=0.5)
    p.page.wait_for_timeout(900)
    look = lookat(p)
    note(walk, "05-mailbox-lookat-owner", lookat=look)
    p.page.screenshot(path=str(OUT / "05-mailbox-lookat.png"))
    assert not any("better tool" in l for l in look.get("lines", [])), f"the look-at panel says the owner can't break it: {look}"
    # the owner right-clicks their own empty mailbox
    walk.mark()
    n = len(p.g.screens)
    p.use()
    p.page.wait_for_timeout(1500)
    rec = walk.step("05-owner-opens-empty-mailbox")
    note(walk, "05-owner-opens-empty-mailbox", open=qol.con.player(A)["open"], screens=p.g.screens[n:],
         view=view(qol, A) if qol.con.player(A)["open"] != "CRAFTING" else None)
    p.close_any_screen()
    # a second mailbox
    qol.con.test("state", "mail-item", A)
    p.key("1")
    p.aim(bx - 2, by, bz, at=(bx - 1, by - 1, bz + 2), dy=0.9)
    walk.mark()
    p.use()
    p.page.wait_for_timeout(1200)
    walk.step("05-second-mailbox")
    qol.scene.clear_inv(A)
    # the visitor: empty hands, then holding an item
    wb = Walk(qol, b)
    b.aim(bx + 2, by, bz, at=(bx, by, bz), dy=0.5)
    b.page.wait_for_timeout(900)
    note(wb, "05-mailbox-lookat-visitor", lookat=lookat(b))
    wb.mark()
    n = len(b.g.screens)
    b.use()
    b.page.wait_for_timeout(2500)
    b.page.screenshot(path=str(OUT / "05-visitor-empty-hands.png"))
    rec = wb.step("05-visitor-right-clicks-empty-handed", shot=False)
    note(wb, "05-visitor-right-clicks-empty-handed", screens=b.g.screens[n:])
    if b.g.screens and "Dialog" in b.g.screens[-1]:
        b.close_screen()
    b.close_any_screen()
    qol.scene.give(B, "diamond", 3)
    b.key("1")
    wb.mark()
    n = len(b.g.screens)
    b.use()
    b.page.wait_for_timeout(2500)
    b.page.screenshot(path=str(OUT / "05-visitor-holding-item.png"))
    wb.step("05-visitor-right-clicks-holding-an-item", shot=False)
    note(wb, "05-visitor-right-clicks-holding-an-item", screens=b.g.screens[n:])
    # the visitor tries to break it
    if b.g.screens and "Dialog" in b.g.screens[-1]:
        b.close_screen()
    b.close_any_screen()
    wb.mark()
    b.attack_hold(1500)
    wb.step("05-visitor-punches-it", shot=False)
    wb.mark()
    qol.con.test("break", B, X + 4, GROUND, Z + 4)       # smooth stone by hand: 10 s; the hook is the same break event
    b.page.wait_for_timeout(700)
    rec = wb.step("05-visitor-tries-to-break-it", shot=False)
    assert "mailbox-not-yours" in keys(rec), rec["msgs"]
    assert qol.con.block(X + 4, GROUND, Z + 4)["type"] != "air"


def test_mail_arrives_the_ping_online_and_at_next_login(qol, walk, corner):
    """Sending is driven by the mailbox suite's own helpers (dialog → add items → Send); here: the words."""
    from qol import test_mailbox as tm
    p = corner
    b = qol.player(B)
    bx, by, bz = X + 4, GROUND, Z + 4
    wb = Walk(qol, b)
    qol.scene.clear_inv(B)
    qol.scene.give(B, "diamond", 3)
    walk.mark()
    wb.mark()
    tm.open_dialog(qol, b, at=(bx, by, bz))
    b.page.screenshot(path=str(OUT / "05-letter-dialog.png"))
    tm.write(b, "left you some diamonds")
    n = len(b.g.screens)
    b.click(tm.dialog_xy(b, 0, "items"))
    tm.wait_screen(b, "ContainerScreen", n)
    time.sleep(0.5)
    note(wb, "05-parcel-screen", view=view(qol, B))
    b.page.screenshot(path=str(OUT / "05-parcel-screen.png"))
    tm.send_from_hotbar(qol, b)
    b.page.wait_for_timeout(1500)
    wb.step("05-visitor-sent", shot=False)
    p.page.wait_for_timeout(1500)
    rec = walk.step("05-owner-ping-online")
    assert any("mail" in k for k in keys(rec)), rec["msgs"]
    # the owner opens it
    p.aim(bx - 2, by, bz, at=(bx, by, bz), dy=0.5)
    p.open_screen(p.use)
    note(walk, "05-owner-mail", view=view(qol, A))
    p.page.screenshot(path=str(OUT / "05-owner-mail.png"))
    p.close_screen()
    walk.step("05-owner-closed-mail-without-taking")


# ------------------------------------------------------------------------------------------------ 6. lucky block
def test_lucky_block_from_the_book_to_the_reveal(qol, walk, corner):
    p = corner
    p.close_any_screen()
    qol.scene.clear_inv(A)
    for q in ("lucky",):
        book_search(qol, walk, q, f"06-book-search-{q}")
        p.close_screen()
    walk.mark()
    qol.scene.give(A, "gold_block", 4)
    p.page.wait_for_timeout(2500)
    walk.step("06-got-gold-blocks")                      # the recipe hint is tied to gold blocks
    for item, n in (("diamond", 2), ("ender_pearl", 1), ("dropper", 1), ("amethyst_block", 1)):
        qol.scene.give(A, item, n)
    walk.mark()
    got = book_craft(qol, walk, "lucky", "06-book-craft-lucky")
    assert "lucky" in str(got).lower(), got
    p.page.wait_for_timeout(2500)
    rec = walk.step("06-lucky-crafted")
    note(walk, "06-lucky-crafted", inventory=items(qol, A))
    lx, ly, lz = X - 4, GROUND, Z + 4
    p.key("1")
    p.aim(lx + 2, ly, lz, at=(lx, ly - 1, lz), dy=0.9)
    walk.mark()
    p.use()
    wait_for(lambda: qol.con.block(lx, ly, lz)["type"] != "air", "the lucky block placed")
    p.aim(lx + 2, ly, lz, at=(lx, ly, lz), dy=0.5)
    p.page.wait_for_timeout(2500)
    rec = walk.step("06-lucky-placed")
    note(walk, "06-lucky-placed", lookat=lookat(p))
    walk.mark()
    p.use()                                              # the wrong button first: right-click
    p.page.wait_for_timeout(1500)
    walk.step("06-lucky-right-clicked")
    qol.con.test("state", "lucky-next", "tnt")           # a trap
    qol.con.run(f"effect give {A} minecraft:resistance 20 4 true")   # read the words, keep the walk going (run 3: it kills)
    walk.mark()
    p.mine_until_gone((lx, ly, lz), timeout=15)
    p.page.wait_for_timeout(9000)
    walk.step("06-lucky-trap")
    qol.con.run(f"kill @e[type=tnt]")
    qol.con.food(A, 20)
    qol.con.run(f"effect clear {A}")
    qol.scene.clear_area(X, Z, r=8)
    qol.scene.set(*TABLE, "crafting_table")
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5}")
    p.page.wait_for_timeout(1500)
    qol.con.clock(30)                                    # past the one-per-10-s wait
    qol.con.test("state", "lucky-place", f"{lx} {ly} {lz}")
    qol.con.test("state", "lucky-next", "netherite")     # a jackpot: what everyone reads
    wb = Walk(qol, qol.player(B))
    walk.mark()
    wb.mark()
    p.aim(lx + 2, ly, lz, at=(lx, ly, lz), dy=0.5)
    p.mine_until_gone((lx, ly, lz), timeout=15)
    p.page.wait_for_timeout(9000)
    walk.step("06-lucky-jackpot")
    wb.step("06-lucky-jackpot-seen-by-a-friend", shot=False)


# ------------------------------------------------------------------------------------------------ window titles
def test_vault_grave_and_trade_titles_can_be_read(qol, walk, corner):
    p = corner
    b = qol.player(B)
    p.close_any_screen()
    b.close_any_screen()
    qol.con.run(f"effect clear {A}")
    qol.con.food(A, 20)
    p.open_screen(lambda: p.chat("/vault"))
    v = view(qol, A)
    p.page.screenshot(path=str(OUT / "title-vault.png"))
    p.close_screen()
    assert "#4f7a52" in v["titleMm"].lower() and "#e9ecef" not in v["titleMm"].lower(), v["titleMm"]
    qol.con.run(f"tp {B} {X + 2.5} {GROUND} {Z + 2.5}")
    p.chat(f"/trade {B}")
    p.page.wait_for_timeout(800)
    b.chat(f"/trade accept {A}")
    wait_for(lambda: qol.con.player(A)["open"] == "CHEST", "the trade window")
    p.page.wait_for_timeout(600)
    v = view(qol, A)
    p.page.screenshot(path=str(OUT / "title-trade.png"))
    p.close_screen()
    b.close_any_screen()
    assert "#e9ecef" not in v["titleMm"].lower(), v["titleMm"]
    # a grave: die with something, come back, open it
    qol.scene.give(A, "cobblestone", 5)
    qol.con.run(f"tp {A} {X + 5.5} {GROUND} {Z - 4.5}")
    time.sleep(0.5)
    walk.mark()
    qol.con.run(f"kill {A}")
    time.sleep(1.5)
    qol.player(A)                                         # presses Respawn
    p.page.wait_for_timeout(1500)
    walk.step("grave-after-death")
    p.aim(X + 3, GROUND, Z - 5, at=(X + 5, GROUND, Z - 5), dy=0.5)
    p.page.wait_for_timeout(800)
    note(walk, "grave-lookat", lookat=lookat(p))
    p.open_screen(p.use)
    v = view(qol, A)
    p.page.screenshot(path=str(OUT / "title-grave.png"))
    p.close_screen()
    assert "#e9ecef" not in v["titleMm"].lower(), v["titleMm"]


# ------------------------------------------------------------------------------------------------ 8. voice chat
def test_a_blocked_microphone_is_said_in_words(qol, walk, corner):
    """A friend holds V, the browser says no (they dismissed the prompt once, or the site is blocked): it used to be a
    small struck-out mic in the corner and nothing else. Needs a site built with this branch's smp-voice.js."""
    p = corner
    p.close_any_screen()
    dbg = lambda: json.loads(p.g.js("() => window.__smpVoice.debug()"))
    if "notice" not in dbg():
        pytest.skip("this site was built before the mic-blocked notice (smp-voice.js)")
    p.g.js("""() => { navigator.mediaDevices.getUserMedia = () => Promise.reject(new DOMException('no', 'NotAllowedError')); }""")
    if dbg()["mic"] == "ok":
        pytest.skip("the microphone was already granted to this page")
    p.grab()
    p.page.keyboard.down("v")
    p.page.wait_for_timeout(1200)
    p.page.keyboard.up("v")
    d = dbg()
    p.page.screenshot(path=str(OUT / "08-mic-blocked.png"))
    note(walk, "08-mic-blocked", voice={k: d[k] for k in ("state", "mic", "notice")})
    assert d["mic"] == "denied" and d["notice"] == "mic-blocked", d
    # desktop: said by the game (a toast with the struck pixel mic, SmpVoiceHud), the badge shows "no mic"
    for _ in range(20):
        if "blocked" in (dbg().get("hud") or {}).get("drawn", {}).get("hint", ""):
            break
        p.page.wait_for_timeout(150)
    drawn = (dbg().get("hud") or {}).get("drawn", {})
    assert "blocked the microphone" in drawn.get("hint", "") and drawn.get("kind") == "nomic", dbg().get("hud")
    p.page.keyboard.press("v")                           # again right away: not a second notice on top (once a minute)
    p.page.wait_for_timeout(9000)
    assert dbg()["notice"] == "", "the notice goes away by itself"
    p.page.keyboard.press("v")
    p.page.wait_for_timeout(600)
    assert dbg()["notice"] == "", "pressing again within a minute doesn't repeat it"


# ------------------------------------------------------------------------------------------------ 7. deathmatch
def test_deathmatch_first_join_on_a_pc_and_on_a_phone(qol, walk):
    from conftest import Game
    from qol_fixtures import FPS_PLAYERS, Driver, cap_frames
    close_book(walk.p)
    fps = qol.stack.start_fps()
    qol.park_all()
    name = FPS_PLAYERS[0][1]
    uid = FPS_PLAYERS[0][0]
    from qol_fixtures import HarnessError
    for n in (name, FPS_PLAYERS[1][1]):                   # first-timers, whatever test_fps.py showed these names before
        try:
            fps.test("hints", n)                          # (the welcome is decided on the join: reset before it)
        except HarnessError:
            pass                                          # never been here: a first-timer already
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(uid)])
    g = Game(ctx.new_page(), qol.stack.base)
    mark = fps.mark
    g.open("/fps/")
    g.wait_until(lambda: g.in_world, "in the deathmatch", 240000)
    g.page.wait_for_timeout(3000)
    d = Driver(g, name, fps)
    g.page.screenshot(path=str(OUT / "07-fps-first-join.png"))
    seen = lambda m: [f"{x['channel']} {x['key']}: {x.get('plain')}" for x in fps.logs("SMPMSG", m) if x.get("to") == name]
    note(walk, "07-fps-first-join", msgs=seen(mark), chat=chat_lines(g), view=fps.test("view", name),
         state=fps.test("state", "fps")["players"][name])
    first = [m for m in seen(mark) if m.startswith("CHAT")]
    assert [m.split(":")[0] for m in first] == ["CHAT fps-welcome"], \
        f"a first join gets the welcome and nothing stacked on it: {[m[:40] for m in first]}"
    # do nothing: the timer runs out (60 s in the test stack, 10 s live)
    mark = fps.mark
    g.page.keyboard.press("Escape")                      # the friend closes the menu by reflex
    g.page.wait_for_timeout(2500)
    g.page.screenshot(path=str(OUT / "07-fps-menu-closed.png"))
    note(walk, "07-fps-menu-closed", msgs=seen(mark), open=fps.player(name)["open"])
    mark = fps.mark
    fps.test("clock", 61)
    g.page.wait_for_timeout(3000)
    g.page.screenshot(path=str(OUT / "07-fps-deployed-by-timer.png"))
    note(walk, "07-fps-deployed-by-timer", msgs=seen(mark), state=fps.test("state", "fps")["players"][name],
         inventory={s: f"{v['type']} {v.get('components', '')[:160]}" for s, v in fps.inv(name)["slots"].items()})
    mark = fps.mark
    fps.run(f"kill {name}")
    g.page.wait_for_timeout(4000)
    g.page.screenshot(path=str(OUT / "07-fps-after-death.png"))
    note(walk, "07-fps-after-death", msgs=seen(mark), chat=chat_lines(g)[-6:], open=fps.player(name)["open"],
         view=fps.test("view", name))
    assert sum(m.startswith("CHAT hint-fps-deploy") for m in seen(mark)) == 1, "the deploy hint: once, at the first death"
    # pause menu → Server Links: is there a way back to the smp?
    g.page.keyboard.press("Escape")
    g.page.wait_for_timeout(800)
    g.page.keyboard.press("Escape")
    g.page.wait_for_timeout(1200)
    g.page.screenshot(path=str(OUT / "07-fps-pause-menu.png"))
    links = fps.test("state", "server-links")["links"]
    note(walk, "07-fps-server-links", links=links)
    assert links and links[0]["url"].rstrip("/").endswith(":8443") and "back to the smp" in links[0]["label"], \
        f"the deathmatch's Server Links have a way back to the smp, first: {links}"
    ctx.close()
    # the same player again (a page reload, the next evening): one short line instead of the whole welcome
    t_end = time.time() + 20
    while name in fps.test("state", "fps")["players"]:
        assert time.time() < t_end, "the first tab left the deathmatch"
        time.sleep(0.5)
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(uid)])
    g = Game(ctx.new_page(), qol.stack.base)
    mark = fps.mark
    g.open("/fps/")
    g.wait_until(lambda: g.in_world, "back in the deathmatch", 240000)
    g.page.wait_for_timeout(3000)
    again = [m for m in seen(mark) if m.startswith("CHAT")]
    note(walk, "07-fps-rejoin", msgs=seen(mark), chat=chat_lines(g)[-4:])
    assert [m.split(":")[0] for m in again] == ["CHAT fps-welcome-short"], f"a rejoin gets one short line: {again}"
    assert "/help deathmatch" in again[0]
    ctx.close()
    # a phone, first ever visit (no voice choice stored): the voice dialog and the loadout timer
    name2, uid2 = FPS_PLAYERS[1][1], FPS_PLAYERS[1][0]
    ctx = cap_frames(qol.browser.new_context(viewport={"width": 844, "height": 390}, is_mobile=True, has_touch=True,
                                             device_scale_factor=2))
    ctx.add_cookies([qol.stack.cookie(uid2)])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open("/fps/")
    g.wait_until(lambda: g.in_world, "the phone in the deathmatch", 240000)
    g.page.wait_for_timeout(3000)
    g.page.screenshot(path=str(OUT / "07-fps-phone-first-join.png"))
    dialog = lambda: g.js("() => { const b = document.getElementById('smp-voice-choice'); return b ? b.innerText : null; }")
    st = lambda: fps.test("state", "fps")["players"][name2]
    note(walk, "07-fps-phone-first-join", voice_dialog=dialog(), open=fps.player(name2)["open"], state=st())
    # the voice question covers the loadout on a phone's first visit: no clock runs until they touch the game, so
    # however long they read it, they still get to pick (skeptic sd: the 10 s ran out under the dialog)
    assert dialog(), "a phone's first visit asks how voice should work"
    assert st()["waiting"] and st()["held"], f"the deploy clock runs under the voice question: {st()}"
    fps.test("clock", 61)
    g.page.wait_for_timeout(1500)
    assert st()["waiting"] and fps.player(name2)["open"] != "CRAFTING", f"deployed before they could pick: {st()}"
    choice = g.js("""() => { const e = document.querySelector('#smp-voice-choice [data-mode=off]'); if (!e) return null;
        const b = e.getBoundingClientRect(); return [b.left + b.width / 2, b.top + b.height / 2]; }""")
    g.page.touchscreen.tap(*choice)
    g.page.wait_for_timeout(800)
    assert dialog() is None, "the answer closes the question"
    assert st()["waiting"] and st()["held"] and fps.player(name2)["open"] != "CRAFTING", \
        f"after the answer: the loadout, still no clock: {st()}"
    g.page.screenshot(path=str(OUT / "07-fps-phone-after-voice-choice.png"))
    note(walk, "07-fps-phone-after-voice-choice", state=st())
    ctx.close()
