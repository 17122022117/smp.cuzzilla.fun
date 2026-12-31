"""Not a test: records what live activity looks like, for the eye (run by name; nothing else collects it).

  LIVE_GIFS=<folder> [LIVE_LAG=150] ... tools/e2e.py -n 1 --name act qol/probe_live_gifs.py -- -s

B's canvas goes through MediaRecorder at the page's full rate (one .webm a scene, ffmpeg makes GIFs and frame sheets of it).
LIVE_LAG: every message between A and the server takes that long, ± 30 %, in order.
"""
import base64
import os
import subprocess
from pathlib import Path

import pytest

from qol.test_live import A, B, X, Z, befriend, body, live, wait
from qol.test_typing import _pump, hud, open_chat
from qol_fixtures import GROUND

OUT = Path(os.environ.get("LIVE_GIFS", "/tmp/live-gifs"))
LAG = int(os.environ.get("LIVE_LAG", "0"))
REC = """() => { const c = document.getElementById('game_frame'); const r = window.__rec = new MediaRecorder(c.captureStream(60),
  {mimeType: 'video/webm;codecs=vp9', videoBitsPerSecond: 24e6}); const parts = window.__recParts = [];
  r.ondataavailable = e => parts.push(e.data); r.start(); }"""
STOP = """() => new Promise(done => { const r = window.__rec; r.onstop = () => { const f = new FileReader();
  f.onload = () => done(f.result.split(',')[1]); f.readAsDataURL(new Blob(window.__recParts)); }; r.stop(); })"""
LAG_JS = """(ms => { const W = window.WebSocket; const wait = () => ms / 2 * (0.7 + Math.random() * 0.6);
  const line = go => { let at = 0; const q = []; return x => { at = Math.max(at, performance.now() + wait()); q.push(x); setTimeout(() => go(q.shift()), at - performance.now()); }; };   // (first in, first out: timers alone overtake each other, 12-31)
  window.WebSocket = class extends W { constructor(...a) { super(...a); window.__lagged = 1; this.__out = line(x => { if (this.readyState === 1) super.send(x); }); }
    send(x) { this.__out(x instanceof ArrayBuffer ? x.slice(0) : ArrayBuffer.isView(x) ? x.slice() : x); }
    set onmessage(f) { const q = line(e => f.call(this, e)); super.onmessage = q; }
    addEventListener(t, f, o) { if (t !== 'message') { return super.addEventListener(t, f, o); } super.addEventListener(t, line(e => f.call(this, e)), o); } }; })(%d)"""


class Rec:
    def __init__(self, p, name, crop=None):
        self.p, self.name, self.crop = p, name, crop

    def __enter__(self):
        self.p.g.js(REC)
        return self

    def __exit__(self, *x):
        data = base64.b64decode(self.p.g.js(STOP))
        OUT.mkdir(parents=True, exist_ok=True)
        webm = OUT / f"{self.name}{'-lag%d' % LAG if LAG else ''}.webm"
        webm.write_bytes(data)
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", webm, "-vf",
                        "fps=33," + (self.crop or "crop=iw*0.43:ih*0.86:iw*0.275:ih*0.06") + ",scale=480:-1:flags=lanczos,split[a][b];[a]palettegen=stats_mode=diff[p];[b][p]paletteuse=dither=bayer:bayer_scale=4",
                        webm.with_suffix(".gif")], check=True)


@pytest.fixture
def two(qol):
    if LAG:
        qol.forget(A)
        real = qol.browser.new_context

        def slow(**kw):
            ctx = real(**kw)
            ctx.add_init_script(LAG_JS % LAG)
            return ctx
        qol.browser.new_context = slow
    a = qol.player(A)
    if LAG:
        qol.browser.new_context = real
        assert a.g.js("() => window.__lagged || 0"), "the lag shim isn't in the way of the game's socket"
    b = qol.player(B)
    _pump[:] = [b.page]
    for p in (a, b):
        p.close_any_screen()
        qol.con.run(f"gamemode survival {p.name}")
        qol.con.run(f"effect clear {p.name}")
        qol.scene.clear_inv(p.name)
        hud(p, "live on")
        hud(p, "minimap off")
    for rule in ("send_command_feedback", "show_advancement_messages"):
        qol.con.run(f"gamerule {rule} false")
    qol.con.run("time set 6000")
    qol.scene.clear_area(X, Z, r=8)
    qol.scene.set(X, GROUND, Z + 1, "chest[facing=north]")
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z - 0.7} 0 20")
    befriend(qol, A, B)
    for i, it in enumerate(("diamond 12", "iron_ingot 40", "golden_apple 3", "oak_log 64", "bread 16", "ender_pearl 9")):
        qol.con.run(f"item replace block {X} {GROUND} {Z + 1} container.{i * 2 + 1} with {it}")
    for slot, it in (("hotbar.0", "diamond_sword"), ("hotbar.1", "torch 32"), ("hotbar.2", "cooked_beef 11"), ("inventory.4", "cobblestone 64"),
                     ("inventory.12", "redstone 20"), ("armor.chest", "iron_chestplate")):
        qol.con.run(f"item replace entity {A} {slot} with {it}")
    a.key("3")
    a.key("1")
    a.page.wait_for_timeout(1200)
    yield a, b
    a.close_any_screen()


def camera(qol, b, side):
    """Around A, looking at their chest; a spectator has no hand or hotbar in the picture."""
    x, y, z = {"front": (1.3, 1.5, 2.5), "side": (-3.0, 1.4, 0.4), "back": (1.9, 2.2, -2.2), "close": (0.6, 1.5, 1.6), "far": (4, 2, 10)}[side]
    qol.con.run(f"gamemode spectator {b.name}")
    qol.con.run(f"tp {b.name} {X + 0.5 + x} {GROUND + y - 1.62} {Z - 0.7 + z} facing {X + 0.5} {GROUND + 1.45 - 1.62} {Z - 0.7}")
    b.page.keyboard.down("F3")                                       # F3 + D: an empty chat
    b.page.keyboard.press("d")
    b.page.keyboard.up("F3")
    b.page.wait_for_timeout(900)


def glide(a, pts, ms=420):
    for x, y in pts:
        a.page.mouse.move(x, y, steps=max(4, ms // 25))
        a.page.wait_for_timeout(120)


@pytest.mark.parametrize("side", ["side", "back", "front"])
def test_inventory_and_chest(qol, two, side):
    a, b = two
    if side == "front":
        qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z - 0.7} 0 20")
    camera(qol, b, side)
    with Rec(b, f"menus-{side}"):
        a.page.wait_for_timeout(400)
        a.key("e")
        a.page.wait_for_timeout(600)
        glide(a, [a.player_inv_slot_xy(0), a.player_inv_slot_xy(13), a.player_inv_slot_xy(21)])
        a.page.mouse.down(); a.page.mouse.up()
        glide(a, [a.player_inv_slot_xy(30)])
        a.page.mouse.down(); a.page.mouse.up()
        a.page.wait_for_timeout(500)
        a.close_screen()
        a.page.wait_for_timeout(500)
        a.open_screen(lambda: a.use())
        for s in (1, 3, 5, 7):
            a.click(a.container_slot_xy(3, s), shift=True)
            a.page.wait_for_timeout(180)
        glide(a, [a.container_slot_xy(3, 58)])
        a.click(a.container_slot_xy(3, 55), shift=True)
        a.page.wait_for_timeout(900)
        a.close_screen()
        a.page.wait_for_timeout(700)


@pytest.mark.parametrize("side", ["front", "side"])
def test_typing(qol, two, side):
    a, b = two
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z - 0.7} 0 0")
    qol.scene.set(X, GROUND, Z + 1, "air")
    camera(qol, b, side)
    with Rec(b, f"typing-{side}"):
        a.page.wait_for_timeout(300)
        open_chat(a)
        a.page.wait_for_timeout(500)
        a.page.keyboard.type("is anyone near the old mill", delay=95)
        a.page.wait_for_timeout(700)
        a.page.keyboard.type(" nevermind found it!!", delay=35)
        a.page.wait_for_timeout(1200)
        a.page.keyboard.press("Enter")
        a.page.wait_for_timeout(900)


def test_chat_line(qol, two):
    a, b = two
    camera(qol, b, "front")
    open_chat(b)
    with Rec(b, "chatline", "crop=iw*0.68:ih:0:0"):
        open_chat(a)
        a.page.keyboard.type("hello from over here", delay=110)
        a.page.wait_for_timeout(1400)
        a.page.keyboard.press("Enter")
        a.page.wait_for_timeout(700)
    b.close_screen()


@pytest.mark.parametrize("side", ["front", "side"])
def test_asleep_and_awake(qol, two, side):
    a, b = two
    qol.scene.set(X, GROUND, Z + 1, "air")
    camera(qol, b, side)
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z - 0.7} 0 0")
    b.page.wait_for_timeout(300)
    with Rec(b, f"afk-{side}"):
        a.page.wait_for_timeout(400)
        qol.con.clock(301)
        wait(b, lambda: body(b).get("sleep", 0) > 0.95, "asleep", 12)
        a.page.wait_for_timeout(5000)
        a.key("3")
        a.page.wait_for_timeout(1500)
        a.key("1")


def test_changes_in_the_middle(qol, two):
    a, b = two
    camera(qol, b, "front")
    with Rec(b, "changes"):
        open_chat(a)
        a.page.keyboard.type("wait", delay=60)
        a.page.keyboard.press("Escape")
        a.page.wait_for_timeout(120)
        a.key("e")
        a.page.wait_for_timeout(450)
        a.page.mouse.move(*a.player_inv_slot_xy(12), steps=5)
        a.page.mouse.down()
        a.close_screen()                                            # closed in the middle of a click
        a.page.mouse.up()
        open_chat(a)
        a.page.keyboard.type("ok now", delay=60)
        a.page.wait_for_timeout(500)
        a.page.keyboard.press("Escape")
        a.page.wait_for_timeout(800)


def test_pictures(qol, two):
    """One picture per state and side; day, night, far, armour, gun, sneaking."""
    a, b = two
    OUT.mkdir(parents=True, exist_ok=True)

    def shot(name):
        b.page.wait_for_timeout(700)
        (OUT / f"{name}.png").write_bytes(b.screenshot(name).read_bytes())
    a.open_screen(lambda: a.use())
    a.page.mouse.move(*a.container_slot_xy(3, 12), steps=5)
    for side in ("front", "side", "back", "close"):
        camera(qol, b, side)
        shot(f"chest-{side}")
    camera(qol, b, "front")
    qol.con.run("time set 18000")
    shot("chest-night")
    qol.con.run("time set 6000")
    camera(qol, b, "far")
    shot("chest-far")
    a.close_screen()
    for i, scr in enumerate(("furnace", "crafting_table", "anvil", "hopper", "shulker_box", "brewing_stand", "enchanting_table", "loom")):
        qol.scene.set(X, GROUND, Z + 1, scr)
        camera(qol, b, "back")
        n = len(a.g.screens)
        a.page.wait_for_timeout(1200)                               # (Chromium won't lock the mouse again right after Escape)
        a.grab()                                                    # (grabbing can turn the view: aim after it)
        qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z - 0.7} 0 35")
        a.page.wait_for_timeout(300)
        a.use()
        wait(b, lambda: body(b).get("open", 0) > 0.95, lambda: f"{scr}: {a.g.screens[n:]} {body(b)} {qol.con.test('state', 'live', A)} {qol.con.player(A)}")
        shot(f"menu-{scr}")
        a.close_screen()
        a.page.wait_for_timeout(400)
    qol.scene.set(X, GROUND, Z + 1, "air")
    assert qol.con.test("state", "gun-give", f"{A} ak47")["given"]
    qol.con.run(f"item replace entity {A} hotbar.0 with air")
    for n in "123456789":                                            # wherever the gun went
        a.key(n)
        if "smp" in str(qol.con.inv(A)["slots"].get(str(int(n) - 1), "")):
            break
    camera(qol, b, "front")
    shot("gun-held")
    a.key("e")
    shot("gun-inventory")
    a.close_screen()
    open_chat(a)
    a.page.keyboard.type("hello", delay=60)
    shot("gun-typing")
    a.page.keyboard.press("Escape")
    a.page.wait_for_timeout(500)
    a.sneak(True)
    shot("sneak")
    a.sneak(False)
    qol.con.clock(301)
    wait(b, lambda: body(b).get("sleep", 0) > 0.95, "asleep", 12)
    shot("gun-asleep")


def test_more_pictures(qol, two):
    """What a stranger sees, the left-handed, the other arm size, in water, gliding, behind a shield; LIVE_PACK=<zip>: under that shader pack."""
    a, b = two
    OUT.mkdir(parents=True, exist_ok=True)
    pack = os.environ.get("LIVE_PACK", "")

    def shot(name, ms=700):
        b.page.wait_for_timeout(ms)
        (OUT / f"{'shader-' if pack else ''}{name}.png").write_bytes(b.screenshot(name).read_bytes())
    if pack:
        b.g.js("(n) => window.__shaderPack(n)", pack)
        b.g.wait_until(lambda: (b.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active", "the shader pack active", 60000)
        b.page.wait_for_timeout(5000)
    camera(qol, b, "front")
    a.key("e")
    a.page.mouse.move(*a.player_inv_slot_xy(13), steps=5)
    wait(b, lambda: body(b).get("open", 0) > 0.95 and body(b)["items"], "the inventory")
    shot("friend-front")
    camera(qol, b, "back")
    shot("friend-back")
    camera(qol, b, "front")
    qol.con.run("time set 18000")
    shot("friend-night")
    qol.con.run("time set 6000")
    if pack:
        a.close_screen()
        open_chat(a)
        a.page.keyboard.type("hello there", delay=60)
        shot("typing")
        a.page.keyboard.press("Escape")
        a.page.wait_for_timeout(500)
        qol.con.clock(301)
        wait(b, lambda: body(b).get("sleep", 0) > 0.95, "asleep", 12)
        shot("asleep")
        return
    qol.con.test("reset", "friends")
    wait(b, lambda: body(b)["items"] == {}, "a stranger")
    shot("stranger-front")
    befriend(qol, A, B)
    a.close_screen()
    a.page.wait_for_timeout(1200)
    qol.con.run(f"item replace entity {A} armor.chest with elytra")
    qol.con.run(f"item replace entity {A} weapon.offhand with shield")
    a.grab()
    a.page.mouse.down(button="right")
    shot("shield-up")
    a.page.mouse.up(button="right")
    a.key("e")
    shot("shield-and-elytra-inventory")
    camera(qol, b, "back")
    shot("shield-and-elytra-inventory-back")
    a.close_screen()
    a.page.wait_for_timeout(1200)
    qol.con.run(f"tp {A} {X + 0.5} {GROUND + 60} {Z - 40} 0 0")
    a.grab()
    a.page.wait_for_timeout(200)
    a.page.keyboard.down("Space")                                    # (a press can fall between two frames)
    a.page.wait_for_timeout(150)
    a.page.keyboard.up("Space")
    a.page.wait_for_timeout(200)
    a.key("e")
    qol.con.run(f"execute at {A} positioned ^3 ^1 ^5 run tp {B} ~ ~ ~ facing entity {A}")
    b.page.wait_for_timeout(250)
    print("GLIDE", body(b), qol.con.player(A)["y"])
    assert body(b)["strong"], "not gliding"
    shot("gliding-inventory", 0)
    a.close_screen()
    qol.con.run(f"item replace entity {A} armor.chest with air")
    qol.scene.fill(X - 2, GROUND, Z - 3, X + 2, GROUND + 1, Z + 1, "water")
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z - 0.7} 0 0")
    camera(qol, b, "side")
    a.key("e")
    shot("standing-in-water-inventory")
    a.close_screen()


def test_the_other_arms(qol, two):
    """B's body (the other default skin), then the same left-handed, both seen by A."""
    a, b = two
    OUT.mkdir(parents=True, exist_ok=True)
    qol.con.run(f"item replace entity {B} hotbar.0 with diamond_sword")
    qol.con.run(f"item replace entity {B} container.13 with redstone 20")
    for hand in ("right", "left"):
        if hand == "left":
            b.g.js("""() => { const k = 'mc:/options.txt'; const o = (localStorage.getItem(k) || '').split('\\n').filter(l => !l.startsWith('mainHand:'));
              localStorage.setItem(k, o.concat('mainHand:"left"').join('\\n')); }""")
            b.g.page.reload()
            b.g.open()
            b.g.wait_until(lambda: b.g.in_world, "B back in the world")
            b.page.wait_for_timeout(3000)
        qol.con.run(f"gamemode survival {B}")
        qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z - 0.7} 0 0")
        qol.con.run(f"gamemode spectator {A}")
        qol.con.run(f"tp {A} {X + 1.8} {GROUND - 0.1} {Z + 1.8} facing {X + 0.5} {GROUND - 0.17} {Z - 0.7}")
        a.page.wait_for_timeout(1500)
        (OUT / f"{hand}-standing.png").write_bytes(a.screenshot(hand).read_bytes())
        b.key("e")
        b.page.mouse.move(*b.player_inv_slot_xy(13), steps=5)
        wait(a, lambda: body(a, B).get("open", 0) > 0.95, lambda: f"{live(a)}")
        a.page.wait_for_timeout(700)
        (OUT / f"{hand}-inventory.png").write_bytes(a.screenshot(hand).read_bytes())
        b.close_screen()
