"""Dynamic view distance (owner 12-23, docs/VIEW-DISTANCE-PLAN.md), with real browser players.

smp-polish ViewDistance gives every player min(their render distance, cap); the cap follows the tick time (faked
here through the "view-feed" test hook, with the windows shortened by config overrides). The client's Render
Distance slider adds "(actual: N)" while the server gives less than the setting, live, and it must fit the button
(window.__smpView, published by the overlay SmpViewLabel; screenshots in stack/shots/view-*.png).
"""
import json
import os
import shutil
import time
from pathlib import Path

from conftest import Game
from PIL import Image

from qol_fixtures import PLAYERS, VIEW, gui_geometry, stack_mod

ME = "smptester"
UID, NAME = PLAYERS[2]          # its own browser, with render distance 16 set before boot
# the shipped shape, scaled down (a 4-chunk test world) and fast
FAST = {"view-distance.enabled": True, "view-distance.gen-per-second": 20, "view-distance.player-gen-per-second": 15, "view-distance.sample-seconds": 1, "view-distance.floor": 3,
        "view-distance.normal": 5, "view-distance.ceiling": 7, "view-distance.down-seconds": 2,
        "view-distance.up-seconds": 2, "view-distance.hold-seconds": 0}
SHOTS = Path(os.environ.get("SMP_VIEW_SHOTS", "/tmp/claude-1000/s/962768514991/scratchpad/viewdist"))


def view(qol):
    return qol.con.test("state", "view")


def wait_cap(qol, want, timeout=40):
    deadline = time.time() + timeout
    while (st := view(qol))["cap"] != want:
        assert time.time() < deadline, f"cap {st['cap']}, wanted {want}: {st}"
        time.sleep(0.5)
    return st


def label(g):
    raw = g.js("() => window.__smpView || null")
    return json.loads(raw) if raw else {}


def wait_label(g, cond, what, timeout_ms=15000):
    g.wait_until(lambda: cond(label(g)), f"{what}: {label(g)}", timeout_ms)
    return label(g)


def show_slider(g):
    """Scroll Video Settings until the Render Distance slider is fully in view (the list order varies by branch)."""
    scale, dens, gw, gh = gui_geometry(g)
    g.page.mouse.move(VIEW[0] / 2, VIEW[1] / 2)
    for _ in range(40):
        l = label(g)
        placed = l and (l["x"] or l["y"])              # a row that was never drawn has no position yet
        if placed and l["y"] >= l["top"] and l["y"] + l["h"] <= l["bottom"]:
            return l
        g.page.mouse.wheel(0, -60 if placed and l["y"] < l["top"] else 60)
        g.page.wait_for_timeout(150)
    raise AssertionError(f"the slider never came into view: {label(g)}")


def shot(g, name):
    """The whole screen + the slider alone, 2x (stack/shots and the report folder)."""
    out = stack_mod.STACK / "shots"
    out.mkdir(exist_ok=True)
    p = out / f"view-{name}.png"
    l = show_slider(g)
    g.page.wait_for_timeout(400)
    g.page.screenshot(path=str(p))
    scale, dens, _, _ = gui_geometry(g)
    k = scale / dens
    box = (int((l["x"] - 4) * k), int((l["y"] - 4) * k), int((l["x"] + l["w"] + 4) * k), int((l["y"] + l["h"] + 4) * k))
    crop = out / f"view-{name}-slider.png"
    im = Image.open(p).crop(box)
    im.resize((im.width * 2, im.height * 2), Image.NEAREST).save(crop)
    try:
        SHOTS.mkdir(parents=True, exist_ok=True)
        for f in (p, crop):
            shutil.copy(f, SHOTS / f.name)
    except OSError:
        pass
    return p


def boot(qol, options: str) -> Game:
    qol.forget(NAME)                                      # newest tab wins: no stale session of this account
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]})
    ctx.add_cookies([qol.stack.cookie(UID)])
    pre = ctx.new_page()
    pre.goto(qol.stack.base + "/")                        # a returning player who chose 16 chunks
    pre.evaluate("(o) => { localStorage.setItem('mc:/options.txt', o); localStorage.setItem('minecraft_web:defaults', '3'); }",
                 options)
    pre.close()
    g = Game(ctx.new_page(), qol.stack.base)
    g.open("/game/")
    g.wait_until(lambda: g.in_world, f"{NAME} in the smp", 240000)
    g.page.wait_for_timeout(7000)                         # the join toasts (recipes, social) are gone
    return g


def test_each_player_gets_the_lower_of_their_setting_and_the_cap_and_the_slider_says_so(qol):
    me = qol.player(ME)                                   # default render distance (low on a weak GPU)
    with qol.override(FAST):
        qol.con.test("reset", "view")
        qol.con.test("state", "view-feed", 20)            # a healthy, busy server: in the band, the cap holds normal
        g = boot(qol, 'version:5023\ngraphicsPreset:"custom"\nrenderDistance:16\ntutorialStep:none\n')
        try:
            st = wait_cap(qol, 5)
            deadline = time.time() + 20
            while (p := view(qol)["players"].get(NAME, {})).get("view") != 5:
                assert time.time() < deadline, view(qol)
                time.sleep(0.5)
            assert p["asked"] == 16 and p["sim"] <= 4, p             # the simulation distance stays the server's
            mine = view(qol)["players"][ME]
            assert mine["view"] == min(mine["asked"], 5), f"never more than asked for: {mine}"

            # the slider: "(actual: 5)" next to the 16 the player set, and it fits the button
            g.js("() => { window.__smpHudCmd = 'video'; }")
            g.wait_screen(lambda s: s == "VideoSettingsScreen", 8000)
            lab = wait_label(g, lambda l: "(actual: 5)" in l.get("label", ""), "the slider shows the actual distance")
            assert lab["label"].split(":")[0].startswith("Render") and " 16 " in lab["label"] + " ", lab
            assert lab["width"] <= lab["room"], f"the caption doesn't fit the button: {lab}"
            shot(g, "actual-5")

            # a busy server: the cap steps down (two at a time over hard-ms), the open slider follows live
            mark = qol.con.mark
            qol.con.test("state", "view-feed", 80)
            wait_cap(qol, 3)
            wait_label(g, lambda l: "(actual: 3)" in l.get("label", ""), "live update while the screen is open")
            shot(g, "actual-3")
            steps = qol.con.logs("SMPVIEW", mark)
            assert steps and all(s["from"] - s["to"] in (1, 2) for s in steps), steps
            assert view(qol)["players"][NAME]["view"] == 3

            # quiet again: back up, one step at a time, to the ceiling
            mark = qol.con.mark
            qol.con.test("state", "view-feed", 5)
            wait_cap(qol, 7, timeout=60)
            steps = qol.con.logs("SMPVIEW", mark)
            assert all(s["to"] - s["from"] == 1 for s in steps), steps
            wait_label(g, lambda l: "(actual: 7)" in l.get("label", ""), "back up")
            shot(g, "actual-7")
            mine = view(qol)["players"][ME]
            assert mine["view"] == min(mine["asked"], 7), mine

            # this player flies into never-generated terrain: they alone get the floor (the others keep the cap)
            qol.con.test("state", "view-gen", f"{NAME} 50")
            deadline = time.time() + 15
            while view(qol)["players"][NAME]["view"] != 3:
                assert time.time() < deadline, view(qol)
                time.sleep(0.5)
            assert view(qol)["cap"] == 7
            wait_label(g, lambda l: "(actual: 3)" in l.get("label", ""), "the flier's own slider")
            qol.con.run("smppolish view", expect=rf"{NAME} 3/16 \(new terrain\)")
            qol.con.test("state", "view-gen", f"{NAME} off")
            wait_label(g, lambda l: "(actual: 7)" in l.get("label", ""), "back once it calms down")

            # terrain being generated fast: no more than normal
            qol.con.test("state", "view-feed", "5 500")
            wait_cap(qol, 5)
            assert view(qol)["reason"] == "TERRAIN"

            # ops readout + the stats export carry the cap
            qol.con.run("smppolish view", expect=r"view distance cap 5, floor 3 · normal 5 · ceiling 7")
            qol.con.run("smppolish view", expect=rf"{NAME} 5/16")
            stats = json.loads(qol.con.test("state", "stats-export", "now")["json"])
            assert stats.get("viewCap") == 5, stats.get("viewCap")
        finally:
            qol.con.test("state", "view-feed", "off")
            try:
                g.page.keyboard.press("Escape")
            except Exception:
                pass
            g.page.context.close()
    me.close_any_screen()


def test_the_slider_shows_no_actual_when_the_setting_is_within_the_cap(qol):
    with qol.override(FAST):
        qol.con.test("reset", "view")
        qol.con.test("state", "view-feed", 20)
        g = boot(qol, 'version:5023\ngraphicsPreset:"custom"\nrenderDistance:4\ntutorialStep:none\n')
        try:
            wait_cap(qol, 5)
            deadline = time.time() + 20
            while view(qol)["players"].get(NAME, {}).get("view") != 4:
                assert time.time() < deadline, view(qol)
                time.sleep(0.5)
            g.js("() => { window.__smpHudCmd = 'video'; }")
            g.wait_screen(lambda s: s == "VideoSettingsScreen", 8000)
            lab = wait_label(g, lambda l: l.get("setting") == 4 and l.get("label"), "the slider")
            g.page.wait_for_timeout(1500)
            lab = label(g)
            assert "actual" not in lab["label"] and "4 chunks" in lab["label"].lower(), lab
            shot(g, "within-cap")
        finally:
            qol.con.test("state", "view-feed", "off")
            try:
                g.page.keyboard.press("Escape")
            except Exception:
                pass
            g.page.context.close()
