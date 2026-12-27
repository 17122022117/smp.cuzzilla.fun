"""Moving pictures (/image GIFs) play smoothly: measured on the browser's own texture uploads, not on what the server says.

Every frame of the test GIF carries its number and every tile its own (stripes), and a WebGL hook reads both back from
each 128x128 map texture the game uploads. So the test sees what the player sees: which frame each tile showed, when.
"""
import http.server
import json
import threading
import time

import pytest

from qol.test_image import gif, placed_since
from qol_fixtures import GROUND, PLAYERS, Driver

X, Z = 7000, 40
WALL_Z = Z + 4
TOP = GROUND + 3
ME, FRIEND = "smptester", "smpalt"
FRAMES = 20                                   # 100 ms each: a 2 s loop

HOOK = """(() => { try { localStorage.setItem('smp.hud', JSON.stringify({minimap: false})); } catch (e) {}
  window.__gifDrawn = [];                                     // when the page drew a frame of its own at all
  const tick = () => { window.__gifDrawn.push(performance.now()); requestAnimationFrame(tick); }; requestAnimationFrame(tick);
  const U = window.__gifUp = []; const P = WebGL2RenderingContext.prototype;
  const read = (d, off) => { let ok = true;
    const at = (x, y) => { const i = off + (y * 128 + x) * 4; if (Math.abs(d[i + 2] - d[i]) < 60) ok = false; return d[i + 2] > d[i] ? 1 : 0; };
    let f = 0, t = 0; for (let b = 0; b < 5; b++) { f |= at(13 + b * 25, 30) << b; }
    for (let b = 0; b < 4; b++) { t |= at(16 + b * 32, 100) << b; } return ok ? [f, t] : null; };
  const o = P.texSubImage2D; P.texSubImage2D = function (...a) { try {
      if (a[4] === 128 && a[5] === 128 && a[8] && a[8].buffer) { const v = a[8];
        const d = new Uint8Array(v.buffer, v.byteOffset + (a[9] || 0) * (v.BYTES_PER_ELEMENT || 1), 128 * 128 * 4);
        const r = read(d, 0); if (r) { U.push([performance.now(), r[0], r[1]]); }
        window.__gifBlank = !r && d[0] === 0 && d[128 * 64 * 4] === 0 ? performance.now() : window.__gifBlank; } } catch (e) { window.__gifErr = String(e); }
    return o.apply(this, a); }; })();"""


def numbered(pic=0, frames=FRAMES, size=64, delay_cs=10):
    """A square GIF of 2x2 tiles: the top of each tile = the frame number in 5 stripes, the bottom = tile + 4 * pic in 4."""
    half = size // 2
    out = []
    for f in range(frames):
        px = []
        for y in range(size):
            for x in range(size):
                tile, tx, ty = (y // half) * 2 + x // half, x % half, y % half
                px.append((f >> min(4, tx * 5 // half)) & 1 if ty < half // 2 else ((tile + 4 * pic) >> (tx * 4 // half)) & 1)
        out.append(px)
    return gif(out, size, size, delay_cs=delay_cs)


def noise_gif(frames=64, size=256, seed=3):
    """The worst case for a 2x2 picture: every map pixel of every frame is new noise in 16 colours (nothing to compress)."""
    import io
    import random
    from PIL import Image
    rnd = random.Random(seed)
    pal = [c for i in range(16) for c in ((i & 1) * 255, (i >> 1 & 1) * 255, (i >> 2) * 85)]
    ims = []
    for _ in range(frames):
        im = Image.frombytes("P", (size, size), bytes(b & 15 for b in rnd.randbytes(size * size)))
        im.putpalette(pal)
        ims.append(im)
    out = io.BytesIO()
    ims[0].save(out, "GIF", save_all=True, append_images=ims[1:], duration=100, loop=0, disposal=1, optimize=False)
    return out.getvalue()


@pytest.fixture(scope="module")
def site():
    files = {f"/{i}.gif": numbered(i) for i in range(4)} | {"/noise.gif": noise_gif()}

    class H(http.server.BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def do_GET(self):
            body = files.get(self.path.split("?")[0])
            self.send_response(200 if body else 404)
            self.send_header("Content-Length", str(len(body or b"")))
            self.end_headers()
            self.wfile.write(body or b"")
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    yield f"http://127.0.0.1:{srv.server_address[1]}"
    srv.shutdown()


def boot(qol, name, init=(), **ctx_args):
    """A player with extra page scripts (the harness' own player() has none)."""
    from conftest import Game
    qol.forget(name)
    ctx = qol.browser.new_context(**({"viewport": {"width": 1280, "height": 720}} | ctx_args))
    for s in (HOOK, *init):
        ctx.add_init_script(s)
    ctx.add_cookies([qol.stack.cookie(next(u for u, n in PLAYERS if n == name))])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{name} being in the world")
    g.page.wait_for_timeout(2500)
    d = Driver(g, name, qol.con)
    qol._drivers[name] = d
    qol._contexts.append(ctx)
    return d


def wall(qol, x=X):
    # frames survive a wall that is replaced within a tick: without this the last test's pictures keep hanging here.
    # Killed frames drop their maps, and one picked up into the hand is a picture in view too.
    qol.con.run(f"kill @e[type=item_frame,x={x},y={GROUND},z={Z},distance=..40]")
    qol.con.run("kill @e[type=item]")
    for name in (ME, FRIEND):
        qol.con.run(f"clear {name}")
    qol.scene.clear_area(x, Z, r=10)
    qol.scene.fill(x - 8, GROUND, WALL_Z, x + 8, GROUND + 7, WALL_Z, "stone")


def hang(qol, p, url, x=X, top=TOP, size="2 2"):
    n = eval(size.replace(" ", "*"))
    qol.scene.give(p.name, "map", n)
    qol.scene.give(p.name, "item_frame", n)
    p.aim(x, GROUND, Z, at=(x, top, WALL_Z))
    mark = qol.con.mark
    p.chat(f"/image {url} {size}")
    ev = placed_since(qol, mark)
    assert ev, "the picture wasn't hung"
    return ev


drawn = []                                    # the last uploads(): when the page drew at all


def uploads(p, seconds):
    global drawn
    p.g.js("() => { window.__gifUp.length = 0; window.__gifDrawn.length = 0; }")
    p.page.wait_for_timeout(int(seconds * 1000))
    ups, drawn = p.g.js("() => [window.__gifUp.slice(), window.__gifDrawn.slice()]")
    return ups


def on_time(v):
    """One tile's timing() against what the page could show: a busy machine draws the whole game late or not at all for a
    moment, and a GIF frame that came and went in such a pause can't be seen. Everything else must be: every 100 ms slot
    the page drew in shows its frame, and a frame stands no longer than its 100 ms plus the pause before the late frame and
    that frame's own drawing time (each at most the page's longest pause). A calm page: 60 of 60 and ~150 ms."""
    pause = max(b - a for a, b in zip(drawn, drawn[1:]))
    slots = min(len({int((t + o) // 100) for t in drawn}) for o in range(0, 100, 10))
    return v["changes"] >= slots - 2 and v["longest_ms"] <= 120 + 2 * pause


def timing(ups):
    """Per tile: frames seen, frames skipped, the longest time one frame stood still, and how far tiles were apart."""
    tiles = {}
    for t, f, tile in ups:
        s = tiles.setdefault(tile, [])
        if not s or s[-1][1] != f:
            s.append((t, f))
    out = {}
    for tile, s in sorted(tiles.items()):
        gaps = [b[0] - a[0] for a, b in zip(s, s[1:])]
        skipped = sum((b[1] - a[1]) % FRAMES - 1 for a, b in zip(s, s[1:]))
        out[tile] = {"changes": len(s), "per_s": round(len(gaps) / (sum(gaps) / 1000), 1) if gaps else 0,
                     "longest_ms": round(max(gaps, default=0)), "skipped": skipped}
    return out


def torn_share(ups, tiles=4):
    """Share of the moments (after each game frame's batch of uploads) in which the picture's tiles show different frames."""
    now, torn, seen, i = {}, 0, 0, 0                          # (one picture's uploads: only())
    while i < len(ups):
        t = ups[i][0]
        while i < len(ups) and ups[i][0] - t < 12:            # one game frame uploads all it has within a few ms
            now[ups[i][2]] = ups[i][1]
            i += 1
        if len(now) == tiles:
            seen += 1
            torn += len(set(now.values())) > 1
    return torn / max(1, seen)


def only(ups, pic):
    return [u for u in ups if u[2] // 4 == pic]


def check_smooth(ups, pic=0):
    t, torn = timing(only(ups, pic)), torn_share(only(ups, pic))
    assert set(t) == {pic * 4 + i for i in range(4)}, t
    for v in t.values():
        assert on_time(v), (t, len(drawn), max(b - a for a, b in zip(drawn, drawn[1:])))
    assert torn == 0, torn


def client(p):
    raw = p.g.js("() => window.__smpHud || null")
    return (json.loads(raw) if raw else {}).get("pictures", {"held": []})


def server(qol, name=ME):
    return qol.con.test("state", "pictures", name)


def wait(cond, what, timeout=20.0):
    deadline = time.time() + timeout
    while not cond():
        assert time.time() < deadline, what() if callable(what) else what
        time.sleep(0.2)


def plays(qol, p, ev, timeout=20.0):
    key = ev["maps"][0]
    wait(lambda: key in server(qol, p.name).get("playing", []) and any(h["key"] == key and h["ready"] for h in client(p)["held"]),
         lambda: f"{p.name} never got picture {key}: {server(qol, p.name)} {client(p)}", timeout)


def looks(p, x=X, back=0):
    """Standing where the wall fills the view."""
    p.aim(x, GROUND, Z - back, at=(x, TOP, WALL_Z))


@pytest.fixture
def me(qol):
    with qol.override({"image.cooldown-seconds": 0}):
        p = boot(qol, ME)
        qol.con.run(f"gamemode survival {ME}")
        qol.con.test("reset", "images")
        wall(qol)
        yield p


def test_a_2x2_gif_at_10_fps_plays_every_frame_on_time_with_its_tiles_together(qol, me, site):
    ev = hang(qol, me, f"{site}/0.gif")
    me.page.wait_for_timeout(8000)                            # sent and playing
    ups = uploads(me, 10)
    print("GIFTIMING", json.dumps(timing(only(ups, 0))), "torn", round(torn_share(only(ups, 0)), 3), "uploads/s", len(ups) / 10)
    check_smooth(ups)
    plays(qol, me, ev)
    held = client(me)["held"]
    assert sum(h["bytes"] for h in held) == server(qol)["used"], (held, server(qol))    # both sides count the same
    # nothing is pushed any more: the server sends no map packets for it, vanilla's own resends included
    before = [qol.con.test("state", "image-anim", m)["pushes"] for m in ev["maps"]]
    sent = server(qol)["sentBytes"]
    time.sleep(3)
    assert [qol.con.test("state", "image-anim", m)["pushes"] for m in ev["maps"]] == before
    assert server(qol)["sentBytes"] == sent


def test_three_gifs_at_once_and_they_share_one_clock(qol, me, site):
    evs = [hang(qol, me, f"{site}/{i}.gif", x=X + 3 - 3 * i) for i in range(3)]
    for ev in evs:
        plays(qol, me, ev)
    looks(me, X - 1, back=5)
    ups = uploads(me, 8)
    for i in range(3):
        check_smooth(ups, i)
    assert torn_share([[t, f, n] for t, f, n in ups], tiles=12) == 0, "the same GIF length, hung at other moments: in step"


def test_above_the_memory_the_nearest_plays_and_the_rest_moves_evenly(qol, me, site):
    with qol.override({"image.cooldown-seconds": 0, "image.client-memory-mb": 2}):
        me = boot(qol, ME)                                    # (the cap is taken when a client reports in)
        a = hang(qol, me, f"{site}/0.gif", x=X)
        plays(qol, me, a)
        hang(qol, me, f"{site}/1.gif", x=X - 3)
        looks(me, X - 1, back=3)
        me.page.wait_for_timeout(4000)
        s = server(qol)
        assert s["cap"] == 2 << 20 and s["used"] <= s["cap"] and len(s["held"]) == 1, s
        ups = uploads(me, 10)
        check_smooth(ups, 0 if a["maps"][0] in s["playing"] else 1)
        rest = only(ups, 1 if a["maps"][0] in s["playing"] else 0)
        t = timing(rest)
        print("ABOVECAP", json.dumps(t), "torn", torn_share(rest))
        assert len(t) == 4 and torn_share(rest) == 0, t       # fewer frames, but whole ones
        for v in t.values():
            assert v["per_s"] >= 4 and v["longest_ms"] <= 400, t


def test_a_client_that_cannot_keeps_the_pushed_frames(qol, me, site):
    with qol.override({"image.cooldown-seconds": 0, "image.client-playback": False}):
        ev = hang(qol, me, f"{site}/0.gif")
        me.page.wait_for_timeout(2000)
        ups = uploads(me, 8)
        t = timing(only(ups, 0))
        print("PUSHED", json.dumps(t), "torn", torn_share(only(ups, 0)))
        assert client(me)["held"] == [] and len(t) == 4 and all(v["per_s"] >= 4 for v in t.values()), t
        assert sum(qol.con.test("state", "image-anim", m)["pushes"] for m in ev["maps"]) > 80
    plays(qol, me, ev)                                        # switched on again: from now on by itself


def test_walking_away_and_back_sends_nothing_twice(qol, me, site):
    ev = hang(qol, me, f"{site}/0.gif")
    plays(qol, me, ev)
    sent = server(qol)["sentBytes"]
    qol.scene.clear_area(X + 200, Z, r=4)
    qol.con.run(f"tp {ME} {X + 200.5} {GROUND} {Z + 0.5}")
    me.page.wait_for_timeout(6000)
    assert len(uploads(me, 2)) == 0, "out of sight costs no uploads"
    looks(me)
    me.page.wait_for_timeout(2500)
    check_smooth(uploads(me, 6))
    assert server(qol)["sentBytes"] == sent


def test_a_late_joiner_gets_it_and_sees_the_same_frame(qol, me, site):
    ev = hang(qol, me, f"{site}/0.gif")
    plays(qol, me, ev)
    b = boot(qol, FRIEND)
    qol.con.run(f"gamemode survival {FRIEND}")
    b.aim(X - 1, GROUND, Z, at=(X, TOP, WALL_Z))
    plays(qol, b, ev)
    for p in (me, b):
        check_smooth(uploads(p, 6))
    # both pages' last upload, read back to back a few times: at most a frame apart (their clocks differ by the ping)
    apart = []
    for _ in range(10):
        last = [p.g.js("() => { const u = window.__gifUp; return [u[u.length - 1][1], Date.now()]; }") for p in (me, b)]
        ms = (last[1][0] - last[0][0]) % FRAMES * 100 - (last[1][1] - last[0][1])
        apart.append(min(ms % 2000, -ms % 2000))
        time.sleep(0.13)
    assert sorted(apart)[5] <= 150, apart
    qol.forget(FRIEND)


def test_a_deleted_picture_goes_blank_at_once_and_frees_its_memory(qol, me, site):
    ev = hang(qol, me, f"{site}/0.gif")
    plays(qol, me, ev)
    key, used = ev["maps"][0], server(qol)["used"]
    size = next(h["bytes"] for h in client(me)["held"] if h["key"] == key)
    assert size == FRAMES * 4 * 16384
    qol.con.run(f"smppolish image delete {ev['n']}", expect="blanked")
    # (another picture may still be held: the last test's, seen while this page loaded, stays for two minutes)
    wait(lambda: key not in [h["key"] for h in client(me)["held"]] and server(qol)["used"] == used - size, lambda: f"let go of {ev['maps']}: {server(qol)} {client(me)}", 5)
    me.page.wait_for_timeout(700)
    assert uploads(me, 3) == [], "still moving"
    assert me.g.js("() => window.__gifBlank || 0") > 0, "blank tiles were uploaded"
    me.screenshot("gif-deleted")


def test_in_the_hand_and_taken_off_the_wall_it_still_moves(qol, me, site):
    ev = hang(qol, me, f"{site}/0.gif", size="2 2")
    plays(qol, me, ev)
    qol.con.run(f"kill @e[type=item_frame,x={X},y={TOP},z={Z},distance=..12]")
    qol.con.run("kill @e[type=item]")
    qol.scene.clear_inv(ME)
    qol.con.run(f"item replace entity {ME} hotbar.0 with filled_map[map_id={ev['maps'][0]}]")
    me.key("1")
    me.page.wait_for_timeout(3000)
    t = timing(only(uploads(me, 6), 0))
    assert set(t) == {0} and on_time(t[0]), t


def test_sending_stays_within_its_bandwidth(qol, me, site):
    with qol.override({"image.cooldown-seconds": 0, "image.stream-kb-per-second": 64}):
        ev = hang(qol, me, f"{site}/noise.gif")
        wait(lambda: server(qol)["sending"] == ev["maps"][0], lambda: server(qol))
        a, t0 = server(qol)["sent"], time.time()
        time.sleep(4)
        s = server(qol)
        rate = (s["sent"] - a) / (time.time() - t0) / 1024
        assert s["sending"] == ev["maps"][0] and 45 <= rate <= 72, (rate, s)
        assert s["sent"] - s["got"] <= 192 * 1024
        print("STREAM", round(rate), "KB/s of", s["packed"])
        qol.scene.clear_area(X + 200, Z, r=4)
        qol.con.run(f"tp {ME} {X + 200.5} {GROUND} {Z + 0.5}")    # walks away in the middle of it
        wait(lambda: server(qol)["sending"] == -1 and ev["maps"][0] not in server(qol)["held"]
             and ev["maps"][0] not in [h["key"] for h in client(me)["held"]], lambda: f"it stops: {server(qol)} {client(me)}", 10)


def test_forged_picture_messages_change_nothing(qol, me, site):
    ev = hang(qol, me, f"{site}/0.gif")
    plays(qol, me, ev)
    key = ev["maps"][0]
    raw = lambda *b: qol.con.test("state", "qol-raw", ME, b"".join(b).hex())
    i = lambda n: (n & 0xffffffff).to_bytes(4, "big")
    for m in ((b"\x0a",), (b"\x0a\x01",), (b"\x0a\x01", i(key), i(1 << 30)), (b"\x0a\x01", i(-5), i(-1)), (b"\x0a\x63", i(1))):
        r = raw(*m)
        assert r["online"] and not r["thrown"], r
    assert key in server(qol)["playing"]
    raw(b"\x0a\x00", i(0x7fffffff))                          # "I have 2 GB": the server's own limit counts
    assert server(qol)["cap"] == 24 << 20
    raw(b"\x0a\x00", i(-1))                                  # no room at all: pushed frames, no crash
    assert server(qol)["cap"] == 0
    me.page.wait_for_timeout(2500)
    assert server(qol)["held"] == []
    qol.con.test("state", "qol-reset")


PHONE = dict(viewport={"width": 844, "height": 390}, device_scale_factor=2, is_mobile=True, has_touch=True,
             user_agent="Mozilla/5.0 (iPhone; CPU iPhone OS 18_2 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.2 Mobile/15E148 Safari/604.1")


@pytest.mark.parametrize("device", ["pc", "phone"])
def test_what_it_costs_in_memory(qol, site, device):
    """The biggest GIF /image makes (2x2, 64 frames, nothing alike), hung until the browser's room is full and one more:
    the page's heap after a forced GC grows by the palette bytes and no more, never past the room; the GPU holds nothing
    more than for still pictures. A phone has room for 2, a PC for 6."""
    from pathlib import Path
    room = {"pc": 24, "phone": 8}[device]
    fits = room // 4
    hook = (Path(__file__).parent / "memhook.js").read_text()
    with qol.override({"image.cooldown-seconds": 0, "image.client-playback": False}):
        p = boot(qol, ME, init=[hook], **(PHONE if device == "phone" else {}))
        qol.con.run(f"gamemode creative {ME}")
        wall(qol)
        cdp = p.page.context.new_cdp_session(p.page)
        cdp.send("HeapProfiler.enable")

        def heap():
            p.page.wait_for_timeout(1500)
            v = []
            for _ in range(3):                                      # (the page allocates all the time: the least of three)
                cdp.send("HeapProfiler.collectGarbage")
                v.append(cdp.send("Runtime.getHeapUsage")["usedSize"])
                p.page.wait_for_timeout(300)
            return min(v) / (1 << 20), p.g.js("() => window.__smpMemRead().tex") / (1 << 20)
        # hung by a second player's hands would be the same: the phone player just looks at them
        hanger = p if device == "pc" else qol.player(FRIEND)
        qol.con.run(f"gamemode creative {hanger.name}")
        for i in range(fits + 1):
            x, top = X + 7 - 3 * (i % 5), GROUND + 2 + 3 * (i // 5)
            hanger.aim(x, GROUND, Z, at=(x, top, WALL_Z))
            mark = qol.con.mark
            hanger.chat(f"/image {site}/noise.gif 2 2")
            assert placed_since(qol, mark), f"picture {i}"
        qol.con.run(f"tp {ME} {X + 0.5} {GROUND} {Z - 5.5} 0 -10")
        p.page.wait_for_timeout(5000)
        before = heap()
    t0 = time.time()
    wait(lambda: len(server(qol).get("playing", [])) >= fits, lambda: f"{server(qol)}", 180)
    took = time.time() - t0
    p.page.wait_for_timeout(3000)
    after, s = heap(), server(qol)
    wire = sum(v[0] for k, v in s["packed"].items() if int(k) in s["playing"])
    print(f"MEMORY {device}: pushed {before[0]:.1f} MB heap, {before[1]:.1f} MB textures; {len(s['playing'])} pictures of {len(s['packed'])} playing "
          f"{after[0]:.1f} MB heap, {after[1]:.1f} MB textures; frames {s['used'] / (1 << 20):.1f} MB, sent {wire / (1 << 20):.1f} MB in {took:.0f} s")
    assert s["cap"] == room << 20 and s["used"] == fits * 4 << 20 and len(s["playing"]) == fits, s
    assert after[0] - before[0] <= room + 3, (before, after)
    assert after[1] - before[1] <= 1, (before, after)
    # and it comes back: nothing hangs there any more
    for k in s["held"]:
        n = next(i["n"] for i in qol.con.test("state", "images")["images"] if k in i["maps"])
        qol.con.run(f"smppolish image delete {n}", expect="blanked")
    wait(lambda: server(qol)["used"] <= 4 << 20, lambda: server(qol))    # (the one that had no room moves up)
    p.page.wait_for_timeout(3000)
    print(f"MEMORY {device}: after deleting them {heap()[0]:.1f} MB heap, still held {server(qol)['used'] / (1 << 20):.1f} MB")
    qol.forget(ME)
