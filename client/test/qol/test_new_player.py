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
