"""Activity icons (QoL batch 4, docs/QOL4-PLAN.md § 1): what a player is busy with (typing, a chest, crafting, a book,
the map, the inventory, away) reaches players within 32 blocks who can see them (ActivityNet), and the client's
name-mark provider answers with that icon (SmpActivity.mark; voice-hud's SmpNameMarks draws it at merge).

The watcher has live activity switched off here: with it on, the body itself says it and the icon stays away (test_live.py)."""
import json
import time

import pytest

from qol.test_typing import hud
from qol_fixtures import GROUND

X, Z = 6000, 1300                     # its own chunks
A, B = "smptester", "smpalt"
ON = {"qol4-client.activity.enabled": True}           # the default too; explicit so the file doesn't depend on it


def marks(p):
    raw = p.g.js("() => window.__smpHud || null")
    return (json.loads(raw) if raw else {}).get("activity", {}).get("marks", {})


def wait_mark(p, who, want, what, timeout=6.0):
    deadline = time.time() + timeout
    got = None
    while time.time() < deadline:
        got = marks(p).get(who)
        if got == want:
            return
        p.page.wait_for_timeout(150)
    raise AssertionError(f"{p.name} sees {who} as {got}, wanted {want}: {what}")


@pytest.fixture
def two(qol):
    with qol.override(ON):
        a, b = qol.player(A), qol.player(B)
        for p in (a, b):
            p.close_any_screen()
            qol.con.run(f"gamemode survival {p.name}")
            qol.con.run(f"effect clear {p.name}")
        qol.scene.clear_area(X, Z, r=8)
        qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
        qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z + 4.5} 180 0")
        qol.scene.set(X, GROUND, Z - 1, "chest")
        qol.scene.set(X + 1, GROUND, Z - 1, "crafting_table")
        a.page.wait_for_timeout(1500)                               # the features message with the bit on
        hud(b, "live off")
        yield a, b
        for p in (a, b):
            p.close_any_screen()
        hud(b, "live on")


def test_screens_show_as_icons_to_a_friend_and_go_away(qol, two):
    a, b = two
    a.page.keyboard.press("t")                                      # typing: the open chat line (never its text)
    try:
        wait_mark(b, A, 1, "typing")
    finally:
        a.close_screen()
    wait_mark(b, A, None, "chat closed")
    a.aim(X, GROUND, Z, at=(X, GROUND, Z - 1))
    a.open_screen(lambda: a.use())
    wait_mark(b, A, 2, "a chest")
    a.close_screen()
    wait_mark(b, A, None, "chest closed")
    a.aim(X, GROUND, Z, at=(X + 1, GROUND, Z - 1))
    a.open_screen(lambda: a.use(), name="CraftingScreen")
    wait_mark(b, A, 3, "crafting")
    a.close_screen()
    a.key("e")
    wait_mark(b, A, 6, "own inventory")
    a.close_screen()
    a.key("j")
    wait_mark(b, A, 5, "the world map")
    a.close_screen()
    wait_mark(b, A, None, "all closed")
    assert marks(a).get(A) is None                                   # never over your own head


def test_the_icon_stays_while_the_screen_does_and_reaches_who_walks_up(qol, two):
    a, b = two
    qol.con.run(f"tp {B} {X + 40.5} {GROUND} {Z + 0.5}")            # out of range (32)
    a.aim(X, GROUND, Z, at=(X, GROUND, Z - 1))
    a.open_screen(lambda: a.use())
    b.page.wait_for_timeout(1500)
    assert marks(b).get(A) is None, marks(b)
    qol.con.run(f"tp {B} {X + 4.5} {GROUND} {Z + 0.5}")             # walks up: the once-a-second repeat
    wait_mark(b, A, 2, "the repeat reaches a newcomer")
    b.page.wait_for_timeout(4000)                                    # beyond the 3 s forget: kept fresh by repeats
    assert marks(b).get(A) == 2, marks(b)
    a.close_screen()


def test_invisible_players_show_nothing(qol, two):
    a, b = two
    qol.con.run(f"effect give {A} invisibility 30 0 true")
    a.page.keyboard.press("t")
    try:
        b.page.wait_for_timeout(800)
        assert qol.con.test("state", "activity", A)["id"] == 0      # the server never shows it to anyone
        b.page.wait_for_timeout(3500)                                # no repeats: anything from before is forgotten
        assert marks(b).get(A) is None, (marks(b), qol.con.test("state", "activity", A))
    finally:
        a.close_screen()                                             # chat isn't a server screen: close it here
        qol.con.run(f"effect clear {A}")


def test_away_comes_from_the_server(qol, two):
    a, b = two
    qol.con.clock(301)                                               # 5 idle minutes
    wait_mark(b, A, 7, "away")
    a.key("3")                                                       # a real input wakes them
    a.key("1")
    wait_mark(b, A, None, "back")


def test_forged_ids_and_spam(qol, two):
    a, b = two
    qol.con.test("state", "qol-raw", A, "0707")                      # 7 = away is the server's word only
    qol.con.test("state", "qol-raw", A, "0763")                      # nonsense id
    time.sleep(1.2)
    assert qol.con.test("state", "activity", A)["id"] == 0
    for i in range(20):                                              # spam: the gap (250 ms) drops most
        qol.con.test("state", "qol-raw", A, "07" + ("02" if i % 2 else "00"))
    time.sleep(0.4)
    st = qol.con.test("state", "qol-raw", A, "0700")
    assert st["ok"] and st["online"] and not st["thrown"], st                     # dropped, never kicked
    assert qol.con.test("state", "activity", A)["id"] == 0
    qol.con.test("state", "qol-reset", "")


def test_the_icon_shows_beside_the_name_tag(qol, two):
    """A picture for the eye: B looks at A while A has a chest open (the mark is drawn by SmpNameMarks)."""
    import shutil
    from pathlib import Path
    a, b = two
    a.aim(X, GROUND, Z, at=(X, GROUND, Z - 1))
    a.open_screen(lambda: a.use())
    try:
        qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z + 3.5} 180 -10")   # facing A, three blocks away
        wait_mark(b, A, 2, "a chest")
        b.page.wait_for_timeout(600)
        shots = Path("/tmp/claude-1000/s/962768514991/scratchpad/qol4-shots")
        shots.mkdir(parents=True, exist_ok=True)
        shutil.copy(b.screenshot("qol4-activity"), shots / "activity.png")
    finally:
        a.close_screen()


def test_off_by_config(qol):
    with qol.override({"qol4-client.activity.enabled": False}):
        b = qol.player(B)
        a = qol.player(A)
        a.key("3")                                                   # awake (an earlier test may leave them away)
        a.key("1")
        b.page.wait_for_timeout(3500)                                # older marks are forgotten (3 s)
        a.page.keyboard.press("t")
        try:
            b.page.wait_for_timeout(1500)
            assert marks(b).get(A) is None, marks(b)
        finally:
            a.close_screen()
