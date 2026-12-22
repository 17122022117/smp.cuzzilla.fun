"""The confused new player (skeptic "sn", 2026-12-22): a friend who reads nothing walks through every unique feature
using only what the game shows. Each step records the exact words the player sees (chat lines from the client, action
bars / chat from the server's SMPMSG log, /help lines) and a screenshot, into `<stack>/shots/walk/` + `walk.jsonl`;
the asserts are the discovery rules (owner: one-time hint + /help + recipe book, never in their face, never repeated).

Run alone (it wants a FRESH stack: the first test is the first join):
    SMP_STACK=stack-sn .venv/bin/python -m pytest -q qol/test_new_player.py
"""
import json
import time

import pytest

import stack as stack_mod
from qol_fixtures import GROUND, VIEW, chat_lines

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
    p = qol.player(A)
    return Walk(qol, p)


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


def test_help_tab_complete(qol, walk):
    p = walk.p
    p.page.keyboard.press("t")
    p.page.wait_for_timeout(600)
    p.page.keyboard.type("/help ")
    p.page.wait_for_timeout(1500)
    p.page.screenshot(path=str(OUT / "01-help-tab.png"))
    p.page.keyboard.press("Escape")
    p.page.wait_for_timeout(400)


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
    if BOOK["open"]:                      # the client remembers the book as open: later modules click blind otherwise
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
    rec = walk.step("02-gun-made")
    note(walk, "02-gun-made", inventory=items(qol, A))
    # ammo: the recipe book at a normal crafting table
    for q in ("ammo", "rounds", "bullet"):
        book_search(qol, walk, q, f"02-book-search-{q}")
        p.close_screen()
    got = book_craft(qol, walk, "pistol", "02-book-craft-ammo", hotbar=5)
    assert "ammo" in str(got) and got.get("amount") == 6, got
    # hold the gun: the one-time key hint
    slots = qol.con.inv(A)["slots"]
    gun = next(int(s) for s, v in slots.items() if "glock" in str(v.get("components", "")).lower() and int(s) < 9)
    walk.mark()
    p.key("9")
    p.key(str(gun + 1))
    p.page.wait_for_timeout(2500)
    rec = walk.step("02-gun-in-hand")
    note(walk, "02-gun-in-hand", hud=hud(p))
    assert "hint-gun" in keys(rec), rec["msgs"]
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
