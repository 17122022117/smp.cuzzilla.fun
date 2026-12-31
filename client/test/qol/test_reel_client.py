"""The lucky block reel on screen (overlay SmpReel): what it looks like, how it moves, how it is skipped and switched off.

The movement is measured, not looked at: on local pages the client logs every frame's position and every tick
(window.__smpReelLog), and that is compared with the formula the server's core/LuckyReel has (LuckyReelTest compares that
one with the measured real thing). Curves and pictures go to webcraft-sites/wave1-notes/reel-pictures/.
"""
import base64
import json
import os
import shutil
import subprocess
import time

import pytest
from PIL import Image

from fingers import Finger
from qol.test_gamepad import DOWN, STUB, Pad
from qol_fixtures import GROUND, PLAYERS
from workdir import WORKDIR

X, Z = 4200, 1900
ME, PHONE = "smptester", "smpthird"
PICS = WORKDIR / "webcraft-sites" / "wave1-notes" / "reel-pictures"
MS = 6000
UNCAPPED = os.environ.get("SMP_UNCAP") in ("1", "2")     # the harness holds pages at 30 fps otherwise: videos for the review need 60


def hud(p):
    s = p.g.js("() => window.__smpHud || null")
    return json.loads(s) if s else {}


def st(p):
    return hud(p).get("reel", {})


def wait(p, cond, what, timeout=10.0):
    end = time.time() + timeout
    while not (v := cond()):
        assert time.time() < end, f"{what}: {st(p)}"
        p.page.wait_for_timeout(50)
    return v


def cmd(p, c):
    p.g.js("(c) => { window.__smpHudCmd = c; }", c)
    p.page.wait_for_timeout(300)


def pic(p, name):
    PICS.mkdir(parents=True, exist_ok=True)
    path = p.screenshot(f"reel-{name}")
    shutil.copy(path, PICS / f"{name}.png")
    return path


_n = [0]


def spot(qol, name):
    """A fresh lucky block, the player 3 west of it looking at it."""
    _n[0] += 1
    bx, bz = X + 32 * _n[0], Z
    qol.scene.clear_area(bx, bz, r=8)
    qol.con.test("state", "lucky-place", f"{bx} {GROUND} {bz}")
    qol.con.run(f"gamemode survival {name}")
    qol.con.run(f"effect clear {name}")
    qol.scene.clear_inv(name)
    qol.scene.tp(name, bx - 2.5, GROUND, bz + 0.5, facing=(bx + 0.5, GROUND + 0.5, bz + 0.5))
    time.sleep(1)
    return bx, GROUND, bz


def roll(qol, p, pick, at=None):
    """Opens a lucky block (the server's own break path); returns when the strip is up."""
    at = at or spot(qol, p.name)
    p.g.js("() => { window.__smpReelLog = null; }")
    qol.con.test("state", "lucky-next", pick)
    mark = qol.con.mark
    r = qol.con.test("break", p.name, *at)
    assert r["broke"] and r["before"] == "yellow_wool", r
    wait(p, lambda: st(p).get("phase") == "strip", "the strip", 4)
    return mark


def log(p):
    return json.loads(wait(p, lambda: p.g.js("() => window.__smpReelLog || null"), "the end of the strip", 12))


def opened(qol, p, mark, timeout=12):
    return wait(p, lambda: [l for l in qol.con.logs("SMPLUCKY", mark) if l["event"] == "opened"], "opened", timeout)[0]


@pytest.fixture
def me(qol):
    p = qol.player(ME)
    qol.con.test("reset", "lucky")
    p.close_any_screen()
    cmd(p, "reel on")
    yield p
    qol.con.run("kill @e[type=minecraft:tnt]")
    qol.con.run(f"effect clear {p.name}")
    qol.con.test("state", "respawn", p.name)
    p.close_any_screen()
    qol.con.test("reset", "lucky")


@pytest.fixture(scope="module")
def phone(qol):
    from conftest import Game
    from qol_fixtures import Driver
    qol.forget(PHONE)
    ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, is_mobile=True, has_touch=True)
    ctx.add_cookies([qol.stack.cookie(next(u for u, n in PLAYERS if n == PHONE))])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{PHONE} in the world")
    g.page.wait_for_timeout(2500)
    g.wait_until(lambda: g.js("() => !!document.getElementById('smp-voice-choice')"), "the voice choice", 10000)
    r = g.js("""() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();
        return [b.left + b.width / 2, b.top + b.height / 2]; }""")
    g.page.touchscreen.tap(r[0], r[1])
    p = Driver(g, PHONE, qol.con)
    yield p
    ctx.close()


def box_px(p):
    """The strip's box on the page, CSS px."""
    b = [float(v) for v in wait(p, lambda: p.g.js("() => window.__smpReelBox || ''"), "its box").split(",")]
    r = p.g.js("() => { const r = document.getElementById('game_frame').getBoundingClientRect(); return [r.left, r.top, r.width, r.height]; }")
    return [r[0] + b[0] * r[2] / 1000, r[1] + b[1] * r[3] / 1000, r[0] + b[2] * r[2] / 1000, r[1] + b[3] * r[3] / 1000]


# ------------------------------------------------------------------ how it moves

def test_every_frame_is_on_the_curve_and_every_item_ticks_once(qol, me):
    p = me
    p.grab()                                             # (a click on the page: browsers allow sound from then on)
    p.g.js("""() => { if (window.__starts) return; window.__starts = [];
        const s = AudioBufferSourceNode.prototype.start;
        AudioBufferSourceNode.prototype.start = function () { window.__starts.push(performance.now()); return s.apply(this, arguments); }; }""")
    at = spot(qol, p.name)
    p.page.wait_for_timeout(1000)
    p.g.js("() => { window.__starts.length = 0; }")
    mark = roll(qol, p, "diamonds", at)
    pic(p, "desktop-fast")
    l = log(p)
    heard = p.g.js("() => window.__starts.length")
    assert heard >= len(l["ticks"]) - 2, f"{heard} sounds for {len(l['ticks'])} ticks"
    opened(qol, p, mark)
    PICS.mkdir(parents=True, exist_ok=True)
    (PICS / "ours-curve.json").write_text(json.dumps(l))
    (PICS / "ours-curve.csv").write_text("ms,items\n" + "".join(f"{t},{x}\n" for t, x in l["frames"]))
    (PICS / "ours-ticks.csv").write_text("ms,item\n" + "".join(f"{t},{i}\n" for t, i in l["ticks"]))
    assert l["ms"] == MS and l["rest"] == 500 and not l["skipped"] and MS - 1 <= l["revealed"] <= MS + 700, {k: v for k, v in l.items() if k not in ("frames", "ticks")}
    a, b = l["start"] + 0.5, l["land"] + l["slack"]
    off = [abs(x - (b - (b - a) * (1 - max(0, min(1, t / MS))) ** l["power"])) for t, x in l["frames"]]
    assert max(off) < 0.02, f"off the curve by {max(off)} items"
    still = [x for t, x in l["frames"] if t <= 0]
    assert len(still) >= 8 and set(still) == {a}, f"it stands still for a moment first: {still}"
    xs = [x for _, x in l["frames"]]
    assert xs == sorted(xs) and len(xs) > 60 and l["land"] + 0.1 <= xs[-1] <= l["land"] + 0.9, (len(xs), xs[-1])
    assert [i for _, i in l["ticks"]] == list(range(l["start"] + 1, l["land"] + 1)), "one tick per item, none twice"
    gap = max(t2 - t1 for (t1, _), (t2, _) in zip(l["frames"], l["frames"][1:]))
    for t, i in l["ticks"]:
        due = MS * (1 - ((b - i) / (b - a)) ** (1 / l["power"]))
        assert -2 <= t - due <= gap + 2, f"item {i} ticked at {t}, due {due:.0f} (longest frame {gap} ms)"


def colours(path, box, want, tol=26):
    """How many pixels of the box are close to the colour."""
    im = Image.open(path).convert("RGB")
    return sum(1 for px in im.crop([int(v) for v in box]).getdata() if all(abs(a - b) <= tol for a, b in zip(px, want)))


@pytest.mark.parametrize("pick, tier, rgb", [("coal", "TRAP", (0xC0, 0x50, 0x4D)), ("metals", "COMMON", (0xB0, 0xC3, 0xD9)),
                                             ("pearls", "UNCOMMON", (0x4B, 0x69, 0xFF)), ("diamonds", "RARE", (0x88, 0x47, 0xFF)),
                                             ("tool", "EPIC", (0xD3, 0x2C, 0xE6)), ("netherite", "JACKPOT", (0xFF, 0xD7, 0x00))])
def test_the_reveal_in_every_rarity(qol, me, pick, tier, rgb):
    p = me
    mark = roll(qol, p, pick)
    p.page.wait_for_timeout(2200)
    strip = pic(p, f"desktop-{tier.lower()}-slow")
    b = box_px(p)
    assert colours(strip, b, (0x4A, 0x4F, 0x56), 12) > 200, "no tiles on the picture"
    log(p)
    wait(p, lambda: st(p)["phase"] == "card", "the card", 4)            # (the server's answer turns the strip into it)
    p.page.wait_for_timeout(500)
    now = st(p)
    assert now["phase"] == "card" and now["tier"] == tier and now["name"], now
    card = pic(p, f"desktop-{tier.lower()}-reveal")
    assert colours(card, box_px(p), rgb) > 60, f"the card isn't in the colour of {tier}"
    opened(qol, p, mark)
    wait(p, lambda: st(p)["phase"] == "none", "the card goes by itself", 5)


RECORD = """() => { const ctxs = [], on = AudioNode.prototype.connect;
    AudioNode.prototype.connect = function (to) { const c = this.context;
      if (to === c.destination) { if (!c.__rec) { c.__rec = c.createMediaStreamDestination(); ctxs.push(c); } on.call(this, c.__rec); }
      return on.apply(this, arguments); };
    window.__heard = () => ctxs.length;
    window.__record = () => { const v = document.getElementById('game_frame').captureStream(60), all = v.getVideoTracks();
      // one track: every context's sound mixed by the first one
      if (ctxs.length) { const m = ctxs[0].createMediaStreamDestination(); ctxs.forEach(c => on.call(ctxs[0].createMediaStreamSource(c.__rec.stream), m)); all.push(...m.stream.getAudioTracks()); }
      const r = new MediaRecorder(new MediaStream(all), { mimeType: 'video/webm;codecs=vp8,opus', videoBitsPerSecond: 16e6 }), parts = [];
      r.ondataavailable = e => parts.push(e.data); r.start(500);
      window.__recorded = () => new Promise(done => { r.onstop = async () => { const f = new FileReader();
        f.onload = () => done(f.result.split(',')[1]); f.readAsDataURL(new Blob(parts)); }; r.stop(); }); return all.length; }; }"""


@pytest.mark.parametrize("pick, name", [("totem", "jackpot"), ("coal", "trap")])
def test_recordings_with_sound(qol, me, tmp_path, pick, name):
    """For the review: a whole opening as a video with the game's own sound, taken inside the page (nothing is played on this
    PC), and its frames one by one. Fails if the picture or the sound isn't there."""
    p = me
    p.page.set_viewport_size({"width": 1280, "height": 720})
    p.g.page.add_init_script(f"if (!window.__record) ({RECORD})()")
    p.g.page.reload()
    p.g.wait_until(lambda: p.g.in_world, "back in the world")
    p.page.wait_for_timeout(3000)
    p.grab()
    for k in "wasd":                                     # the tutorial's "move with" toast goes once you have moved
        p.page.keyboard.down(k)
        for i in range(20):                              # (and the "look around" one after two seconds of looking)
            p.page.mouse.move(600 + 80 * (i % 2), 360)
            p.page.wait_for_timeout(50)
        p.page.keyboard.up(k)
    p.page.wait_for_timeout(9000)
    at = spot(qol, p.name)
    for _ in range(20):                                  # the page's sound is up once something was heard
        if p.g.js("() => window.__heard()"):
            break
        qol.con.run(f"playsound minecraft:ui.button.click master {p.name}")
        p.page.wait_for_timeout(500)
    assert p.g.js("() => window.__record()") == 2, "a picture and a sound"
    mark = roll(qol, p, pick, at)
    log(p)
    opened(qol, p, mark)
    p.page.wait_for_timeout(5500)
    to = PICS if UNCAPPED else tmp_path
    to.mkdir(parents=True, exist_ok=True)
    webm, mp4 = to / f"reel-{name}.webm", to / f"reel-{name}.mp4"
    webm.write_bytes(base64.b64decode(p.g.js("() => window.__recorded()")))
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", webm, "-r", "60", "-c:v", "libx264", "-crf", "17", "-pix_fmt", "yuv420p",
                    "-vf", "crop=trunc(iw/2)*2:trunc(ih/2)*2", "-c:a", "aac", "-b:a", "192k", mp4], check=True)
    seen = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v", "-count_packets", "-show_entries", "stream=nb_read_packets",
                           "-of", "csv=p=0", webm], capture_output=True, text=True, check=True).stdout.strip().strip(",")
    loud = subprocess.run(["ffmpeg", "-nostats", "-i", mp4, "-af", "volumedetect", "-vn", "-f", "null", "-"], capture_output=True, text=True).stderr
    webm.unlink()
    out = to / "sequence" / name
    shutil.rmtree(out, ignore_errors=True)
    out.mkdir(parents=True)
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", mp4, "-vf", "crop=iw*0.6:ih*0.55:iw*0.2:0", "-q:v", "3", out / "%04d.jpg"], check=True)
    peak = float(loud.split("max_volume:")[1].split("dB")[0])
    print(name, "frames recorded:", seen, "peak dB:", peak)
    # for the review a frame for nearly every 1/60 s; beside other test stacks the recorder drops frames, so there: a moving picture
    assert int(seen) > (500 if UNCAPPED else 60) and -40 < peak, (seen, peak)


def test_smooth(qol, me):
    """Frame times while it rolls, on this machine's GPU: the fast part has to have a frame for every step."""
    p = me
    mark = roll(qol, p, "metals")
    l = log(p)
    opened(qol, p, mark)
    t = [a for a, _ in l["frames"] if a > 0]
    d = sorted(b - a for a, b in zip(t, t[1:]))
    early = [(b[1] - a[1]) for a, b in zip(l["frames"], l["frames"][1:]) if 0 < a[0] < 1000]
    n = {"frames": len(t), "median": d[len(d) // 2], "p95": d[int(len(d) * 0.95)], "p99": d[int(len(d) * 0.99)], "max": d[-1],
         "items per frame in the first second": round(sorted(early)[len(early) // 2], 3), "worst": round(max(early), 3)}
    if UNCAPPED:
        PICS.mkdir(parents=True, exist_ok=True)
        (PICS / "frame-times.json").write_text(json.dumps(n))
    print("frame times (ms):", n)
    if os.environ.get("SMP_GPU") == "1":
        assert n["median"] < (18 if UNCAPPED else 40) and n["items per frame in the first second"] < 0.5, n


def test_the_minimap_makes_room_and_comes_back(qol, me):
    p = me
    p.page.set_viewport_size({"width": 1280, "height": 720})
    p.page.wait_for_timeout(800)
    assert st(p).get("mapAway") == 0
    mark = roll(qol, p, "metals")
    wait(p, lambda: st(p).get("mapAway") == 1, "the map slid out", 3)
    log(p)
    opened(qol, p, mark)
    wait(p, lambda: st(p).get("mapAway") == 0, "and back in", 6)


def test_hide_lightning_flashes_hides_ours(qol, me):
    """The game's own accessibility setting: the gold flash goes over the whole width, so its corner tells."""
    p = me
    corner = {}
    for hide in (False, True):
        p.g.js("(v) => { window.__smpHudCmd = 'calm ' + v; }", "on" if hide else "off")
        p.page.wait_for_timeout(300)
        p.g.js("() => { window.__smpReelLog = null; window.__cap = null; }")
        mark = roll(qol, p, "totem")
        # the page itself watches the picture's edge for half a second from the reveal (a screenshot from here comes too late):
        # the most yellow it gets, through a video of the canvas (its own pixels can only be read while a frame is drawn)
        p.g.js("""async () => { const v = document.createElement('video'); v.muted = true;
            v.srcObject = document.getElementById('game_frame').captureStream(60); await v.play();
            const x = Object.assign(document.createElement('canvas'), { width: 8, height: 8 }).getContext('2d', { willReadFrequently: true });
            let most = -999, end = 0, n = 0; const t = setInterval(() => {
              if (!window.__smpReelLog) { return; } end = end || performance.now() + 500; n++;
              x.drawImage(v, 5, v.videoHeight * 0.2, 40, 40, 0, 0, 8, 8); const d = x.getImageData(0, 0, 8, 8).data;
              let k = 0; for (let i = 0; i < d.length; i += 4) { k += d[i] - d[i + 2]; } most = Math.max(most, k / 64);
              if (performance.now() > end) { clearInterval(t); v.srcObject.getTracks().forEach(a => a.stop()); window.__cap = [most, n]; } }, 10); }""")
        corner[hide] = wait(p, lambda: p.g.js("() => window.__cap"), "the half second after the reveal", 14)
        opened(qol, p, mark)
        qol.con.clock(11)
        p.page.wait_for_timeout(5200)
    p.g.js("() => { window.__smpHudCmd = 'calm off'; }")
    p.page.wait_for_timeout(300)
    print("red minus blue at the edge, with and without flashes:", corner)
    assert corner[False][0] > corner[True][0] + 25 and min(corner[False][1], corner[True][1]) > 5, corner


def test_twenty_in_a_row_never_pile_up_sounds(qol, me):
    p = me
    p.grab()
    p.g.js("""() => { window.__now = 0; window.__peak = 0; const s = AudioBufferSourceNode.prototype.start;
        AudioBufferSourceNode.prototype.start = function () { window.__now++; window.__peak = Math.max(window.__peak, window.__now);
          this.addEventListener('ended', () => { window.__now--; }); return s.apply(this, arguments); }; }""")
    at = spot(qol, p.name)
    outcomes = ["totem", "tool", "books", "coal"]
    for i in range(20):
        qol.con.test("state", "lucky-place", f"{at[0]} {at[1]} {at[2]}")
        time.sleep(0.2)
        mark = roll(qol, p, outcomes[i % 4], at)
        p.page.wait_for_timeout(700)
        p.page.keyboard.press("Enter")
        opened(qol, p, mark)
        qol.con.clock(11)
        p.page.wait_for_timeout(300)
    peak = p.g.js("() => window.__peak")
    p.page.wait_for_timeout(9000)
    left = p.g.js("() => window.__now")
    print("sounds at once, at most:", peak, "still going 9 s later:", left)
    assert peak <= 24 and left <= 4, (peak, left)


# ------------------------------------------------------------------ skipping, and it never holds you

def test_enter_skips_and_never_reaches_past_the_strip(qol, me):
    p = me
    mark = roll(qol, p, "diamonds")
    p.page.wait_for_timeout(700)
    t = time.time()
    p.page.keyboard.press("Enter")
    l = log(p)
    assert l["skipped"] and l["revealed"] < 3000 and time.time() - t < 1.5, l["revealed"]
    wait(p, lambda: st(p)["tier"] == "RARE", "the card says what it was", 2)
    opened(qol, p, mark)
    p.page.keyboard.press("Enter")                       # once more: the card goes too
    wait(p, lambda: st(p)["phase"] == "none", "the card is gone", 1.5)
    n = len(p.g.screens)
    p.page.keyboard.press("Enter")                       # with nothing rolling the key does nothing
    p.page.wait_for_timeout(300)
    assert len(p.g.screens) == n
    assert len([x for x in qol.con.logs("SMPLUCKY", mark) if x["event"] == "opened"]) == 1


def test_a_controller_skips_with_d_pad_down(qol, me):
    p = me
    p.g.js(STUB)
    pad = Pad(p)
    try:
        pad.axes(ry=0.9)
        p.page.wait_for_timeout(200)
        pad.neutral()
        mark = roll(qol, p, "metals")
        p.page.wait_for_timeout(400)
        pic(p, "desktop-controller")
        pad.tap(DOWN)
        l = log(p)
        assert l["skipped"] and l["revealed"] < 3000, l["revealed"]
        opened(qol, p, mark)
    finally:
        pad.neutral()
        pad.connected(False)


def test_you_can_walk_and_open_your_inventory_meanwhile(qol, me):
    p = me
    mark = roll(qol, p, "metals")
    x0 = qol.con.player(p.name)["x"]
    p.page.keyboard.down("s")
    p.page.wait_for_timeout(700)
    p.page.keyboard.up("s")
    assert abs(qol.con.player(p.name)["x"] - x0) > 1, "the opener was held in place"
    p.open_screen(lambda: p.page.keyboard.press("e"), name="InventoryScreen")
    p.page.wait_for_timeout(300)
    pic(p, "desktop-inventory-open")
    p.page.keyboard.press("Enter")                       # in a screen that key isn't ours
    p.page.wait_for_timeout(600)
    assert st(p)["phase"] == "strip" and not st(p)["asked"], st(p)
    l = log(p)
    assert not l["skipped"]
    opened(qol, p, mark)
    p.close_screen()


# ------------------------------------------------------------------ the switch

def test_the_switch_in_smp_settings(qol, me):
    p = me
    p.open_screen(lambda: p.page.keyboard.press("u"), name="SmpHudScreen")
    p.page.wait_for_timeout(400)
    pic(p, "settings")
    p.close_screen()
    cmd(p, "reel off")
    wait(p, lambda: st(p)["on"] is False, "off", 3)
    wait(p, lambda: qol.con.test("state", "lucky-reel", p.name)["watch"] is False, "the server knows")
    at = spot(qol, p.name)
    qol.con.test("state", "lucky-next", "metals")
    mark = qol.con.mark
    qol.con.test("break", p.name, *at)
    opened(qol, p, mark, 5)
    assert st(p)["phase"] == "none"
    assert max(l["tick"] for l in qol.con.logs("SMPLUCKY", mark) if l["event"] == "spin") <= 36
    p.g.page.reload()                                    # it stays off
    p.g.wait_until(lambda: p.g.in_world, "back in the world")
    wait(p, lambda: st(p).get("on") is False, "remembered")
    p.page.wait_for_timeout(1500)
    cmd(p, "reel on")
    wait(p, lambda: qol.con.test("state", "lucky-reel", p.name)["watch"] is True, "and on again")


def test_the_hint_comes_once(qol, me):
    p = me
    qol.con.test("hints", p.name)
    start = qol.con.mark
    for _ in range(2):
        mark = roll(qol, p, "coal")
        opened(qol, p, mark)
        p.page.wait_for_timeout(11000)                   # 7 s after the opening, and the /help lucky one is before it
        qol.con.clock(11)
    got = [m for m in qol.con.logs("SMPMSG", start) if m["key"] == "hint-lucky-reel" and m["to"] == p.name]
    assert len(got) == 1 and "Enter" in got[0]["plain"], got


# ------------------------------------------------------------------ sizes

def test_readable_at_every_gui_scale(qol, me):
    p = me
    size = p.page.viewport_size
    try:
        for w, h in ((1920, 1080), (1280, 720), (1024, 600), (800, 450)):
            p.page.set_viewport_size({"width": w, "height": h})
            p.page.wait_for_timeout(1000)
            mark = roll(qol, p, "tool")
            p.page.wait_for_timeout(1800)
            b = box_px(p)
            pic(p, f"scale-{w}x{h}-strip")
            assert b[0] >= 0 and b[1] >= 0 and b[2] <= w and b[3] < h / 2, f"{b} on {w}x{h}: over the crosshair or off the screen"
            log(p)
            p.page.wait_for_timeout(700)
            b = box_px(p)
            pic(p, f"scale-{w}x{h}-card")
            assert b[0] >= 0 and b[1] >= 0 and b[2] <= w and b[3] < h / 2, f"{b} on {w}x{h}"
            opened(qol, p, mark)
            qol.con.clock(11)
    finally:
        p.page.set_viewport_size(size)
        p.page.wait_for_timeout(800)


# ------------------------------------------------------------------ phone

@pytest.mark.parametrize("size", [(844, 390), (667, 375), (390, 844)])
def test_a_tap_on_the_strip_skips_on_a_phone(qol, phone, size):
    p = phone
    p.page.set_viewport_size({"width": size[0], "height": size[1]})
    p.page.wait_for_timeout(1000)
    f = Finger(p.g)
    qol.con.test("reset", "lucky")
    mark = roll(qol, p, "diamonds")
    p.page.wait_for_timeout(700)
    b = box_px(p)
    f.tap(size[0] / 2, min(size[1] - 5, b[3] + (size[1] - b[3]) / 2))     # beside it: looking around, no skip
    assert st(p)["phase"] == "strip" and not st(p)["asked"], st(p)
    f.tap((b[0] + b[2]) / 2 - 30, (b[1] + b[3]) / 2)
    asked = st(p)
    l = log(p)
    assert l["skipped"] and l["revealed"] < 4000, (l["revealed"], b, asked)
    p.page.wait_for_timeout(500)
    pic(p, f"phone-{size[0]}x{size[1]}-card")
    assert 0 <= b[0] and b[2] <= size[0] and b[1] >= 0, b
    opened(qol, p, mark)
    for side in (0.12, 0.88):                            # anywhere on it, also where it lies over the stick's side of the screen
        qol.con.clock(11)
        p.page.wait_for_timeout(3000)
        mark = roll(qol, p, "metals")
        p.page.wait_for_timeout(500)
        b = box_px(p)
        f.tap(b[0] + side * (b[2] - b[0]), (b[1] + b[3]) / 2)
        assert log(p)["skipped"], f"a tap at {side} of its width did nothing"
        opened(qol, p, mark)
    qol.con.clock(11)
    p.page.wait_for_timeout(3000)
    mark = roll(qol, p, "metals")                        # the picture of the strip: one of its own, a screenshot takes long
    p.page.wait_for_timeout(700)
    pic(p, f"phone-{size[0]}x{size[1]}-strip")
    opened(qol, p, mark)
    p.page.set_viewport_size({"width": 844, "height": 390})
