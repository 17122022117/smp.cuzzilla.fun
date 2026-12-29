"""Base turrets as players meet them, in real clients: putting one up, the menus by mouse, touch and controller, loading by hand, the warning, a
raid, the hint. What the server decides is in test_bases_turrets.py. The pictures (every side, every state, with and without shaders) come out of
test_how_it_looks.
"""
import json
import math
import os
import time

import pytest

from qol_fixtures import GROUND

from . import test_bases_client as ui
from . import test_bases_turrets as srv
from .test_bases import base, bases, held, said
from .test_client_mods import hud
from .test_bases_client import home                    # noqa: F401
from .test_gamepad import A as PAD_A, STUB, Pad
from .test_mailbox_inputs import wake_cursor
from .test_shops import close_dialog, find, wait
from .test_shops_inputs import phone, widget_xy

G = GROUND
A, C, X, Z = ui.A, ui.C, ui.X, ui.Z
SPOT = (X - 2, G, Z + 5)


def gun(qol):
    return srv.guns(qol, A)[0]


def click_up(qol, p, rounds=64):
    srv.WORLD[0] = base(qol, p.name)["world"]
    qol.scene.clear_inv(p.name)
    qol.con.test("state", "turret-item", p.name, rounds)
    time.sleep(0.3)
    p.aim(SPOT[0] - 2, G, SPOT[2], at=(SPOT[0], G - 1, SPOT[2]), dy=0.95)
    p.use()
    wait(lambda: srv.guns(qol, p.name), "the turret")
    if ui.wait_card(qol, p, "turret", 25):
        p.screenshot("turret-card")
        close_dialog(p)
    time.sleep(1.6)
    qol.scene.clear_inv(p.name)


def open_gun(qol, p):
    p.aim(SPOT[0] - 2, G, SPOT[2], at=SPOT)
    n = len(p.g.screens)
    p.use()
    ui.wait_screen(p, "Dialog", n, timeout=40)
    p.page.wait_for_timeout(500)


def test_the_whole_way_by_mouse(qol, home):
    pa, pc = home
    ui.put_up(qol, pa)
    click_up(qol, pa)
    # rounds in the hand: a click loads it, no menu
    qol.con.test("state", "turret-rounds", A, 64)
    pa.aim(SPOT[0] - 2, G, SPOT[2], at=SPOT)
    pa.use()
    wait(lambda: gun(qol)["rounds"] == 128, "loaded by hand")
    assert held(qol, A, "iron_nugget") == 0
    open_gun(qol, pa)
    pa.screenshot("turret-menu-one")
    ui.press(pa, "take rounds out")
    wait(lambda: gun(qol)["rounds"] == 0 and held(qol, A, "iron_nugget") == 128, "out")
    pa.page.wait_for_timeout(500)
    pa.screenshot("turret-menu-empty")
    ui.press(pa, "load rounds")
    wait(lambda: gun(qol)["rounds"] == 128, "in")
    pa.page.wait_for_timeout(500)
    ui.press(pa, "all turrets")
    pa.page.wait_for_timeout(700)
    pa.screenshot("turret-menu-all")
    ui.press(pa, "strangers", exact=False)
    wait(lambda: bases(qol)[A]["turrets"]["strangers"], "strangers too")
    pa.page.wait_for_timeout(500)
    pa.screenshot("turret-menu-strangers")
    ui.press(pa, "switch them off")
    wait(lambda: not bases(qol)[A]["turrets"]["on"], "off")
    pa.page.wait_for_timeout(400)
    ui.press(pa, "switch them on")
    wait(lambda: bases(qol)[A]["turrets"]["on"], "on")
    close_dialog(pa)
    ui.open_menu(qol, pa)
    pa.screenshot("turret-base-menu")
    n = len(pa.g.screens)
    ui.press(pa, "turrets", exact=False)
    ui.wait_screen(pa, "MultiButtonDialog", n)              # (the server's page is there: closing before that, it opens afterwards)
    find(pa, lambda s: "switch them" in s)
    pa.page.wait_for_timeout(400)
    n = len(pa.g.screens)
    close_dialog(pa)                                        # (Escape is "back" here: the base's own menu again)
    ui.wait_screen(pa, "MultiButtonDialog", n)
    pa.page.wait_for_timeout(400)
    close_dialog(pa)
    pa.page.wait_for_timeout(500)
    qol.scene.clear_inv(A)
    open_gun(qol, pa)
    ui.press(pa, "take it down")
    wait(lambda: not srv.guns(qol, A) and held(qol, A, "barrier") == 1, "back in the hand")
    pa.page.wait_for_timeout(500)
    pa.screenshot("turret-item-in-hand")


def test_a_stranger_is_warned_and_shot_at(qol, home):
    pa, pc = home
    ui.put_up(qol, pa)
    click_up(qol, pa)
    qol.con.run(f"tp {A} {X}.5 {G} {Z + 14}.5 180 10")
    srv.do(qol, A, "strangers")
    mark = qol.con.mark
    pc.aim(SPOT[0] - 7, G, SPOT[2], at=SPOT)
    wait(lambda: "turret-warning" in said(qol, mark, C), "warned", 10)
    pc.page.wait_for_timeout(700)
    pc.screenshot("turret-warning")
    wait(lambda: srv.shots(qol, mark), "a shot", 12)
    for i in range(6):
        pc.page.wait_for_timeout(230)
        pc.screenshot(f"turret-shooting-{i}")
    pa.screenshot("turret-shooting-seen-by-the-owner")
    assert srv.health(qol, C) >= 6


def test_a_raider_breaks_it_with_the_button_held(qol, home):
    pa, pc = home
    ui.put_up(qol, pa)
    click_up(qol, pa)
    qol.con.run(f"tp {A} {X}.5 {G} {Z + 14}.5 180 10")
    qol.con.run(f"effect give {C} resistance 90 4")
    ui.start_raid(qol, pc)
    pc.aim(SPOT[0] - 2, G, SPOT[2], at=SPOT)
    pc.grab()
    pc.page.mouse.down(button="left")
    try:
        pc.page.wait_for_timeout(3000)
        pc.screenshot("turret-breaking")
        wait(lambda: gun(qol)["broken"], "six seconds with the button held", 15)
    finally:
        pc.page.mouse.up(button="left")
    pc.page.wait_for_timeout(1000)
    pc.screenshot("turret-broken")


def test_shooting_at_it_from_outside_shows_where_the_edge_is(qol, home):
    pa, pc = home
    ui.put_up(qol, pa)
    srv.WORLD[0] = base(qol, A)["world"]
    at = (X + 45, G, Z)
    qol.con.test("state", "turret-many", A, *at)
    qol.con.run(f"tp {A} {X}.5 {G} {Z + 14}.5 180 10")
    ui.start_raid(qol, pc)
    qol.con.run(f"tp {C} {X + 54}.5 {G} {Z + 2}.5 100 5")
    pc.page.wait_for_timeout(1500)
    mark = qol.con.mark
    qol.con.test("state", "turret-hurt", C, *at, 30)
    wait(lambda: srv.events(qol, mark, "turret-edge"), "the edge")
    pc.page.wait_for_timeout(900)
    pc.screenshot("turret-from-outside")
    assert ui.border(qol, C)["shown"]


def test_it_shoots_back_at_a_raider_far_away(qol, home):
    """30 blocks away: it does nothing until they hit it. Then they see in a line what shoots and what to do, and the arc shows from where."""
    pa, pc = home
    ui.put_up(qol, pa)
    click_up(qol, pa, rounds=200)
    qol.con.run(f"tp {A} {X}.5 {G} {Z + 14}.5 180 10")
    ui.start_raid(qol, pc)
    x, y, z = SPOT
    for x0 in (x + 1, x + 20):
        qol.scene.fill(x0, G, z - 2, x0 + 18, G + 3, z + 2, "air")
    qol.con.run(f"effect give {C} resistance 120 4 true")
    qol.con.run(f"tp {C} {x + 30}.5 {G} {z}.5 90 2")
    pc.page.wait_for_timeout(3000)
    mark = qol.con.mark
    qol.con.test("state", "turret-hurt", C, *SPOT, 3)
    wait(lambda: srv.shots(qol, mark), "it shoots back", 8)
    assert "turret-back" in said(qol, mark, C)
    pc.page.wait_for_timeout(600)
    for i in range(3):
        pc.screenshot(f"turret-back-{i}")
    qol.con.run(f"tp {C} {x + 3}.5 {G} {z + 2}.5 125 25")
    qol.con.test("state", "turret-hurt", C, *SPOT, 500)
    assert gun(qol)["broken"]
    pc.page.wait_for_timeout(1500)
    pc.screenshot("turret-broken-close")
    # the look-at box and the raid's bar: at this size (427 wide) they would lie on each other, so the box is below the bar
    box = lambda: [int(v) for v in hud(pc)["lookat"]["box"].split(",")]
    assert hud(pc)["lookat"]["title"] == "Base Turret" and box()[:2] == [4, 21], hud(pc)["lookat"]
    for size in ((1920, 1080), (1920, 950), (2560, 1440)):      # (for looking at: the line above the hotbar and the chat)
        pc.page.set_viewport_size({"width": size[0], "height": size[1]})
        pc.page.wait_for_timeout(1500)
        qol.con.run(f"tellraw {C} \"a line of chat\"")
        pc.page.wait_for_timeout(1200)
        pc.screenshot(f"turret-size-{size[0]}x{size[1]}")
    pc.page.set_viewport_size({"width": 1280, "height": 720})
    qol.con.clock(1900)                                         # the raid is over, and its bar gone
    wait(lambda: not bases(qol)[A]["raid"], "the raid is over", 10)
    qol.con.run(f"tp {C} {x + 3}.5 {G} {z + 2}.5 125 25")
    pc.page.wait_for_timeout(1500)
    assert not hud(pc)["lookat"]["title"] or box()[:2] == [4, 4], hud(pc)["lookat"]


@pytest.mark.parametrize("view", [(844, 390), (667, 375), (390, 844)])
def test_what_it_looks_at_is_below_the_raids_bar_on_a_phone(qol, home, view):
    """A phone's row of buttons pushes the boss bars down; the look-at box is clear of the bar, its name and the buttons there too."""
    pa, pc = home
    ui.put_up(qol, pa)
    click_up(qol, pa)
    qol.con.run(f"tp {A} {X}.5 {G} {Z + 14}.5 180 10")
    ctx, g, p, f = phone(qol, C, view)
    try:
        ui.start_raid(qol, p, aim=False)
        qol.con.run(f"effect give {C} resistance 90 4 true")
        qol.con.run(f"tp {C} {SPOT[0] - 2}.5 {G} {SPOT[2]}.5 -90 32")
        wait(lambda: hud(p)["lookat"]["title"] == "Base Turret", "it looks at the turret", 15)
        p.page.wait_for_timeout(1500)
        p.screenshot(f"turret-phone-raid-{view[0]}x{view[1]}")
        gw, _, down = hud(p)["screen"]
        x, y, w, h = [int(v) for v in hud(p)["lookat"]["box"].split(",")]
        buttons = g.js("""gw => { const c = document.getElementById('game_frame').getBoundingClientRect(), k = gw / c.width;
            return [...document.querySelectorAll('#smp-touch.st-on .st-b')].map(b => b.getBoundingClientRect()).filter(r => r.width > 0)
                .map(r => [(r.left - c.left) * k, (r.top - c.top) * k, (r.right - c.left) * k, (r.bottom - c.top) * k]); }""", gw)
        print(f"LOOK-AT {view}: GUI {gw} wide, box {x},{y} {w}x{h}, bars start {down} lower, {len(buttons)} buttons")
        assert down > 0 and len(buttons) >= 5, "a phone's buttons, and the bars below them"
        assert x + w <= gw / 2 - 91 or y >= down + 12 + 5, "on the raid's bar"        # vanilla: 182 wide, its name at 3, the bar at 12, 5 high
        assert not [b for b in buttons if b[0] < x + w and b[2] > x and b[1] < y + h and b[3] > y], "under a button"
    finally:
        ctx.close()
        time.sleep(1.5)


def test_on_a_phone(qol, home):
    pa, pc = home
    ui.put_up(qol, pa)
    click_up(qol, pa)
    qol.con.test("state", "turret-many", A, X + 40, G, Z - 30, X - 30, G, Z + 1)      # (full and far away: the longest text on a button)
    ctx, g, p, f = phone(qol, A, (844, 390))
    try:
        qol.con.run(f"tp {A} {SPOT[0] - 2}.5 {G} {SPOT[2]}.5 -90 32")
        p.page.wait_for_timeout(800)
        n = len(g.screens)
        f.tap(*ui.center(g, ".st-use"))
        ui.wait_screen(p, "Dialog", n, timeout=40)
        p.page.wait_for_timeout(600)
        p.screenshot("turret-phone-one")
        f.tap(*widget_xy(p, "all turrets", exact=False))
        p.page.wait_for_timeout(900)
        p.screenshot("turret-phone-all")
        f.tap(*widget_xy(p, "switch them off", exact=False))
        wait(lambda: not bases(qol)[A]["turrets"]["on"], "off with a tap")
    finally:
        ctx.close()
        time.sleep(1.5)


def test_with_a_controller(qol, home):
    p, pc = home
    ui.put_up(qol, p)
    click_up(qol, p)
    p.aim(SPOT[0] - 2, G, SPOT[2], at=SPOT)
    p.g.js(STUB)
    pad = Pad(p)
    pad.neutral()
    p.page.wait_for_timeout(300)
    try:
        n = len(p.g.screens)
        pad.tap(ui.LT)
        ui.wait_screen(p, "Dialog", n, timeout=40)
        p.page.wait_for_timeout(500)
        assert wake_cursor(pad) is not None, "no controller cursor on the turret's menu"
        pad.steer_to(list(widget_xy(p, "take rounds out", exact=False)))
        pad.tap(PAD_A)
        wait(lambda: gun(qol)["rounds"] == 0, "out with the controller")
    finally:
        pad.neutral()
        p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")
        p.page.wait_for_timeout(200)


def test_the_hint_comes_once(qol, home):
    pa, pc = home
    ui.put_up(qol, pa)
    qol.con.run(f"tp {A} {X + 80}.5 {G} {Z}.5")
    time.sleep(1)
    qol.con.clock(61 * 60)
    mark = qol.con.mark
    for _ in range(3):
        qol.con.run(f"tp {A} {X + 5}.5 {G} {Z}.5")
        time.sleep(4)
        qol.con.run(f"tp {A} {X + 80}.5 {G} {Z}.5")
        time.sleep(1)
    wait(lambda: "hint-base-turret" in said(qol, mark, A), "that there are some", 15)
    assert said(qol, mark, A).count("hint-base-turret") == 1


def test_the_first_turret_explains_itself(qol, home):
    """The card opens by itself with the first one and never again; /help base has a line on it."""
    p, pc = home
    ui.put_up(qol, p)
    qol.con.test("state", "card", A, "new")                       # (as if they never had any card; the base block's own came just now)
    opened = lambda mark: [e["card"] for e in qol.con.logs("SMPCARD", mark) if e["player"] == A and e["event"] == "open"]
    srv.WORLD[0] = base(qol, A)["world"]
    for i, dx in enumerate((0, 3)):
        qol.scene.clear_inv(A)
        qol.con.test("state", "turret-item", A, 0)
        time.sleep(0.3)
        mark = qol.con.mark
        p.aim(SPOT[0] + dx - 2, G, SPOT[2], at=(SPOT[0] + dx, G - 1, SPOT[2]), dy=0.95)
        p.use()
        wait(lambda: len(srv.guns(qol, A)) == i + 1, "it stands")
        assert "turret-placed-empty" in said(qol, mark, A), "and says that it needs rounds"
        if i == 0:
            wait(lambda: opened(mark) == ["turret"], f"the card opens by itself: {opened(mark)}", 25)
            p.page.wait_for_timeout(600)
            p.screenshot("turret-card")
            close_dialog(p)
        else:
            time.sleep(12)
            assert opened(mark) == [], "once"
    mark = qol.con.mark
    p.chat("/help base")
    wait(lambda: any("base turret" in e["plain"] and "rifle rounds" in e["plain"] for e in qol.con.logs("SMPHELP", mark)), "the line in /help base")
    p.page.wait_for_timeout(500)
    p.screenshot("turret-help")


@pytest.mark.parametrize("pack", ["", "ComplementaryReimagined_r5.10.zip"])
def test_how_it_looks(qol, home, pack):
    """Every side and every state, by day and by night: for looking at. Checked: the head is there and points at whom it shoots."""
    p, pc = home
    if pack:
        manifest = json.loads((qol.stack.site / "smp-packs" / "manifest.json").read_text())
        if pack not in [e["file"] for e in manifest["shaderpacks"]]:
            pytest.skip("site built with test packs only (PACKS_DIR); needs the curated packs")
    name = "shaders" if pack else "vanilla"
    x, y, z = SPOT
    ui.put_up(qol, p)
    click_up(qol, p)
    try:
        if pack:
            p.g.js("(n) => window.__shaderPack(n)", pack)
            p.g.wait_until(lambda: (p.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active", "the shader pack", 60000)
        for i, (dx, dy, dz) in enumerate([(-2, 0, 0), (-1.6, 0, -1.6), (0, 0, -2), (2, 0, 0), (0, 0, 2), (-1, 1.5, 1)]):
            if dy:
                qol.con.run(f"gamemode creative {A}")
                qol.scene.set(int(x + dx), G + 1, int(z + dz), "glass")

            ex, ey, ez = x + 0.5 + dx, G + (2 if dy else 0), z + 0.5 + dz
            yaw = math.degrees(math.atan2(-(x + 0.5 - ex), z + 0.5 - ez))
            pitch = math.degrees(math.atan2(ey + 1.62 - (G + 0.5), math.hypot(x + 0.5 - ex, z + 0.5 - ez)))
            qol.con.run(f"tp {A} {ex} {ey} {ez} {yaw:.1f} {pitch:.1f}")
            p.page.wait_for_timeout(1500)
            p.screenshot(f"turret-{name}-side-{i}")
        qol.scene.set(x - 1, G + 1, z + 1, "air")
        qol.con.run(f"gamemode survival {A}")
        qol.con.run(f"tp {A} {x - 1.5} {G} {z - 1.5} -42 38")
        for state in ("off", "on"):
            srv.do(qol, A, state)
            p.page.wait_for_timeout(1200)
            p.screenshot(f"turret-{name}-{state}")
        n = gun(qol)["rounds"]
        srv.do(qol, A, "unload", SPOT)
        p.page.wait_for_timeout(1200)
        p.screenshot(f"turret-{name}-empty")
        assert srv.do(qol, A, "load", SPOT) == n
        # shooting, seen from the side
        qol.con.run(f"tp {A} {x + 0.5} {G} {z - 2.5} 20 25")
        qol.con.run(f"effect give {C} resistance 60 4")
        qol.con.run(f"tp {C} {x + 8}.5 {G} {z}.5 90 5")
        mark = qol.con.mark
        srv.do(qol, A, "strangers")
        wait(lambda: srv.events(qol, mark, "turret-warns"), "it aims", 8)
        p.page.wait_for_timeout(1500)
        p.screenshot(f"turret-{name}-aiming")
        wait(lambda: srv.shots(qol, mark), "it shoots", 12)
        for i in range(20):                                 # (the flash is there for a seventh of a second)
            p.screenshot(f"turret-{name}-shooting-{i}")
        assert gun(qol)["heads"] == 1
        qol.con.run("time set 18000")
        p.page.wait_for_timeout(1500)
        for i in range(4):
            p.screenshot(f"turret-{name}-night-{i}")
    finally:
        qol.con.run("time set 6000")
        qol.con.run(f"gamemode survival {A}")
        if pack:
            p.g.js("(n) => window.__shaderPack(n)", "")
