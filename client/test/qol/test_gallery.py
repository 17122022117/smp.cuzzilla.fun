"""Screenshot gallery with a real browser player: F2 in the world opens "Post to the gallery?" (the PNG still downloads
as before); Post sends it to the gateway with the caption, the bot is told, the player sees a chat line; Esc keeps it
to themselves (nothing uploaded)."""
import sqlite3
import time

import stack as stack_mod
from qol_fixtures import GUI_SCALE, PLAYERS, VIEW, chat_lines

ME = "smptester"


def shots():
    with sqlite3.connect(stack_mod.STACK / "gateway.db") as c:
        return c.execute("SELECT discord_id, caption, server, width FROM shots ORDER BY created_at").fetchall()


def black(path) -> bool:
    from PIL import Image
    with Image.open(path) as im:
        return all(hi < 12 for _, hi in im.convert("RGB").getextrema())


def gui(x, y):
    """GUI pixels -> page pixels (vanilla GUI scale at the test viewport)."""
    return x * GUI_SCALE, y * GUI_SCALE


def press_f2(p):
    p.grab()
    p.page.keyboard.press("F2")
    deadline = time.time() + 8
    while time.time() < deadline and p.locked():               # the window opens -> the mouse is released
        p.page.wait_for_timeout(200)
    assert not p.locked(), "F2 in the world should open the gallery window"
    p.page.wait_for_timeout(500)


def test_f2_offers_the_gallery_and_post_uploads_with_the_caption(qol):
    p = qol.player(ME)
    before, events = len(shots()), len(qol.stack.bot_events)
    since = len(p.g.console)
    with p.page.expect_download(timeout=15000) as dl:          # the local copy still comes, as always
        press_f2(p)
    assert dl.value.suggested_filename.endswith(".png")
    dl.value.save_as(str(stack_mod.STACK / "shots" / "f2-download.png"))
    assert not black(stack_mod.STACK / "shots" / "f2-download.png"), "F2 saved a black picture (upstream bug, fixed)"
    p.page.keyboard.type("our base at night")                   # the caption box has the focus
    _, _, w, h = p.gui()
    p.page.mouse.click(*p.gui_xy(w // 2 - 150 + 74, h - 28 + 10))   # "Post to the gallery"
    deadline = time.time() + 20
    while time.time() < deadline and len(shots()) == before:
        time.sleep(0.3)
    uid = next(u for u, n in PLAYERS if n == ME)
    newest = max((stack_mod.STACK / "gallery").glob("*.thumb.jpg"), key=lambda f: f.stat().st_mtime)
    assert not black(newest), "the gallery got a black picture"
    canvas_w = p.g.js("() => document.getElementById('game_frame').width")   # the picture is the canvas' real pixels
    assert shots()[-1] == (uid, "our base at night", "smp", min(1920, canvas_w)), shots()
    deadline = time.time() + 60                    # software rendering: the game loop crawls while it waits, keep the page busy
    while time.time() < deadline and not any("posted to the gallery" in l for l in chat_lines(p.g, since)):
        p.page.evaluate("() => 0")
        p.page.wait_for_timeout(300)
    assert any("posted to the gallery" in l for l in chat_lines(p.g, since)), chat_lines(p.g, since)[-5:]
    ev = [e for e in qol.stack.bot_events[events:] if e.get("type") == "gallery"]
    assert ev and ev[-1]["name"] == ME and ev[-1]["caption"] == "our base at night"
    p.grab()                                                     # the window closed: back in the game


def test_escape_keeps_the_screenshot_private(qol):
    p = qol.player(ME)
    # every request the page makes is watched: an upload is caught even when the one-per-20-s limit would refuse it
    # (review REV-020: this used to wait 21 s for the limit to pass)
    sent = []
    watch = lambda r: sent.append(r.url) if "/gallery" in r.url and r.method == "POST" else None   # noqa: E731
    p.page.on("request", watch)
    try:
        before = len(shots())
        press_f2(p)
        p.close_screen()                                         # Esc = "Keep it"
        time.sleep(2)
        assert not sent and len(shots()) == before, f"nothing may be uploaded without pressing Post: {sent}"
    finally:
        p.page.remove_listener("request", watch)
    p.grab()


def test_the_gallery_is_hinted_once_on_the_first_trip_to_the_nether(qol):
    qol.player(ME)
    qol.con.test("hints", ME)
    back = qol.con.player(ME)
    qol.con.run("execute in minecraft:the_nether run forceload add -8 -8 8 8")
    qol.con.run("execute in minecraft:the_nether run fill -2 120 -2 2 123 2 air")
    qol.con.run("execute in minecraft:the_nether run fill -2 119 -2 2 119 2 netherrack")
    try:
        for _ in range(2):                                       # twice: still one hint
            mark = qol.con.mark
            qol.con.run(f"execute in minecraft:the_nether run tp {ME} 0.5 120 0.5")
            time.sleep(7)                                        # the hint waits for the arrival (5 s)
            qol.con.run(f"execute in minecraft:overworld run tp {ME} {back['x']} {back['y']} {back['z']}")
            time.sleep(2)
            got = [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == ME and m["key"] == "hint-gallery"]
            if _ == 0:
                assert len(got) == 1, qol.con.logs("SMPMSG", mark)
                qol.brand.assert_ok(got)
            else:
                assert got == [], "a hint is once, ever"
    finally:
        qol.con.run(f"execute in minecraft:overworld run tp {ME} {back['x']} {back['y']} {back['z']}")
