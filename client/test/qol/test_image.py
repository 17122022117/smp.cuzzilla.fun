"""/image <url> [auto | w h] with a real browser player and a local image server.

The plugin only allows plain http to 127.0.0.1 in test mode (SMP_POLISH_TEST=1); production is https:443 to public
addresses only (unit-tested in ImageCoreTest: URL rules, private/special IPs incl. IPv6/NAT64/6to4).
Exploit focus: resources are taken exactly once and only when the picture is hung; nothing is taken on any refusal;
items gone while it downloads → nothing placed; no overlap with existing frames; redirects to private hosts refused;
header-size cap before decoding; the picture survives a restart; the console can blank any picture.
"""
import http.server
import json
import struct
import threading
import time
import zlib

import pytest

from qol_fixtures import GROUND, WORLD

X, Z = 560, 0
ME = "smptester"
WALL_Z = Z + 3
TOP = GROUND + 3            # looked-at block = top-left of the picture
SPOT_Z = WALL_Z - 1         # frames hang in front of the wall (north side)


def png(w, h, pixel):
    """A minimal RGBA PNG; pixel(x, y) -> (r, g, b, a)."""
    raw = b"".join(b"\x00" + b"".join(bytes(pixel(x, y)) for x in range(w)) for y in range(h))

    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b""))


def huge_header_png(w, h):
    """Claims w×h in the header but carries no real pixel data: the size check must run before any decoding."""
    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(b"\x00" * 64)) + chunk(b"IEND", b""))


def gif(frames, w, h, delay_cs=20, disposal=1):
    """A minimal animated GIF89a (looping) from palette-index frames. LZW with a clear code every two pixels keeps the
    code size fixed at 3 bits: big files, trivially correct. Palette: red, blue, green, white."""
    def lzw(pixels):
        clear, eoi, bits, n = 4, 5, [], 0
        def emit(c):
            for i in range(3):
                bits.append((c >> i) & 1)
        for i, px in enumerate(pixels):
            if i % 2 == 0:
                emit(clear)
            emit(px)
        emit(eoi)
        data = bytes(sum(bits[j + k] << k for k in range(8) if j + k < len(bits)) for j in range(0, len(bits), 8))
        return b"".join(bytes([len(data[i:i + 255])]) + data[i:i + 255] for i in range(0, len(data), 255)) + b"\x00"
    out = b"GIF89a" + struct.pack("<HH", w, h) + bytes([0x91, 0, 0])
    out += bytes([255, 0, 0, 0, 0, 255, 0, 255, 0, 255, 255, 255])
    out += b"\x21\xff\x0bNETSCAPE2.0\x03\x01\x00\x00\x00"
    for f in frames:
        out += b"\x21\xf9\x04" + bytes([disposal << 2]) + struct.pack("<H", delay_cs) + b"\x00\x00"
        out += b"\x2c" + struct.pack("<HHHH", 0, 0, w, h) + b"\x00" + b"\x02" + lzw(f)
    return out + b"\x3b"


FILES = {
    "/red.png": png(64, 64, lambda x, y: (255, 0, 0, 255)),
    "/wide.png": png(256, 128, lambda x, y: (x, y * 2, 128, 255)),
    "/huge.png": huge_header_png(5000, 5000),
    "/text.txt": b"hello, not a picture",
    "/noise.bin": bytes(range(256)) * 400,                       # ~100 KB: over a lowered max-bytes
    "/anim.gif": gif([[0] * 64 * 64, [1] * 64 * 64], 64, 64, delay_cs=20),           # red, blue: 200 ms each
    "/wideanim.gif": gif([[0] * 128 * 32, [2] * 128 * 32], 128, 32, delay_cs=20),     # 4:1, two frames
    "/fastanim.gif": gif([[0] * 32 * 32, [1] * 32 * 32, [2] * 32 * 32, [3] * 32 * 32], 32, 32, delay_cs=1),
    "/biganim.gif": gif([[0] * 600 * 600, [1] * 600 * 600], 600, 600),                # canvas over the moving-picture cap
}


def bomb_gif():
    """A 64×64 GIF whose second frame CLAIMS 5000×5000 with almost no data: must be refused from its header."""
    first = gif([[0] * 64 * 64], 64, 64)[:-1]                     # header + one real frame, no trailer
    tiny = gif([[1] * 4], 2, 2)
    data = tiny[44 + 8 + 10:-1]                                     # a 2×2 frame's LZW data (min code size + blocks)
    gce = b"\x21\xf9\x04\x04" + struct.pack("<H", 20) + b"\x00\x00"
    return first + gce + b"\x2c" + struct.pack("<HHHH", 0, 0, 5000, 5000) + b"\x00" + data + b"\x3b"


FILES["/bomb.gif"] = bomb_gif()


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def do_GET(self):
        path = self.path.split("?")[0]
        if path == "/redirect-ok":
            self.send_response(302)
            self.send_header("Location", "/red.png")
            self.end_headers()
            return
        if path == "/redirect-private":
            self.send_response(302)
            self.send_header("Location", "https://10.0.0.1/red.png")
            self.end_headers()
            return
        if path == "/slow.png":
            time.sleep(2.5)
            path = "/red.png"
        body = FILES.get(path)
        if body is None:
            self.send_response(404)
            self.end_headers()
            return
        self.send_response(200)
        self.send_header("Content-Type", "image/png")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


@pytest.fixture(scope="module")
def site():
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    yield f"http://127.0.0.1:{srv.server_address[1]}"
    srv.shutdown()


@pytest.fixture
def me(qol):
    p = qol.player(ME)
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=8)
    qol.scene.fill(X - 6, GROUND, WALL_Z, X + 6, GROUND + 6, WALL_Z, "stone")
    qol.scene.clear_inv(ME)
    qol.con.run(f"gamemode survival {ME}")
    qol.con.test("reset", "images")
    with qol.override({"image.cooldown-seconds": 0}):
        p.aim(X, GROUND, Z, at=(X, TOP, WALL_Z))
        yield p


def give(qol, maps, frames, glow=0):
    if maps:
        qol.scene.give(ME, "map", maps)
    if frames:
        qol.scene.give(ME, "item_frame", frames)
    if glow:
        qol.scene.give(ME, "glow_item_frame", glow)


def held(qol):
    out = {}
    for v in qol.con.inv(ME)["slots"].values():
        out[v["type"]] = out.get(v["type"], 0) + v["amount"]
    return out


def frames(qol):
    return qol.con.test("state", "image-frames", f"{WORLD} {X - 8} {GROUND - 1} {Z - 8} {X + 8} {GROUND + 8} {Z + 8}")["frames"]


def placed_since(qol, mark, timeout=20):
    deadline = time.time() + timeout
    while time.time() < deadline:
        got = [l for l in qol.con.logs("SMPIMAGE", mark) if l.get("event") == "placed"]
        if got:
            return got[-1]
        time.sleep(0.3)
    return None


def msg_keys(qol, mark):
    return [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == ME and m["key"].startswith("image")]


def wait_key(qol, mark, key, timeout=20):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if key in msg_keys(qol, mark):
            return
        time.sleep(0.3)
    raise AssertionError(f"no {key}; got {msg_keys(qol, mark)}")


def test_a_2x2_picture_hangs_top_left_and_costs_exactly_4_maps_and_4_frames(qol, me, site):
    give(qol, 5, 5)
    mark = qol.con.mark
    me.chat(f"/image {site}/red.png 2 2")
    ev = placed_since(qol, mark)
    assert ev and ev["cols"] == 2 and ev["rows"] == 2, msg_keys(qol, mark)
    assert held(qol) == {"map": 1, "item_frame": 1}, held(qol)
    fs = frames(qol)
    assert len(fs) == 4, fs
    # NORTH face: the viewer's right is west (-x); rows go down from the looked-at block
    want = {(X, TOP), (X - 1, TOP), (X, TOP - 1), (X - 1, TOP - 1)}
    assert {(f["x"], f["y"]) for f in fs} == want, fs
    assert all(f["z"] == SPOT_Z and f["facing"] == "NORTH" and f["item"] == "filled_map" for f in fs), fs
    assert sorted(f["map"] for f in fs) == sorted(ev["maps"])
    red = qol.con.test("state", "image-color", "255 0 0")["index"]
    for mid in ev["maps"]:
        m = qol.con.test("state", "image-map", mid)
        assert m["renderer"] and m["top"] == red and m["topCount"] > 128 * 128 * 0.6, m
    qol.brand.assert_ok([m for m in qol.con.logs("SMPMSG", mark) if m["key"].startswith("image")])
    images = qol.con.test("state", "images")["images"]
    assert images[-1]["url"] == f"{site}/red.png" and images[-1]["size"] == "2x2" and images[-1]["player"] == ME


def test_auto_matches_the_aspect_and_glow_frames_count(qol, me, site):
    give(qol, 8, 5, glow=3)
    mark = qol.con.mark
    me.chat(f"/image {site}/wide.png auto")
    ev = placed_since(qol, mark)
    assert ev and (ev["cols"], ev["rows"]) == (4, 2), (ev, msg_keys(qol, mark))
    assert held(qol) == {}, held(qol)
    fs = frames(qol)
    assert len(fs) == 8 and sum(f["glow"] for f in fs) == 3, fs
    # the gradient runs left → right: tiles differ
    tops = {qol.con.test("state", "image-map", m)["top"] for m in ev["maps"]}
    assert len(tops) > 1


def test_a_redirect_to_a_picture_is_followed(qol, me, site):
    give(qol, 1, 1)
    mark = qol.con.mark
    me.chat(f"/image {site}/redirect-ok 1 1")
    assert placed_since(qol, mark), msg_keys(qol, mark)


@pytest.mark.parametrize("url,key", [
    ("{site}/text.txt", "image-not-image"),
    ("{site}/huge.png", "image-too-big"),
    ("{site}/missing.png", "image-fetch-failed"),
    ("{site}/redirect-private", "image-blocked-host"),
    ("https://192.168.1.1/a.png", "image-blocked-host"),
    ("https://127.0.0.1/a.png", "image-blocked-host"),
    ("https://localhost/a.png", "image-blocked-host"),
    ("http://example.com/a.png", "image-https-only"),
    ("https://example.com:8443/a.png", "image-blocked-host"),
    ("notalink", "image-bad-url"),
])
def test_refusals_take_nothing(qol, me, site, url, key):
    give(qol, 4, 4)
    before = held(qol)
    mark = qol.con.mark
    me.chat(f"/image {url.format(site=site)} 2 2")
    wait_key(qol, mark, key)
    time.sleep(0.5)
    assert held(qol) == before and frames(qol) == []
    assert not [l for l in qol.con.logs("SMPIMAGE", mark) if l.get("event") == "placed"]


def test_too_many_bytes_is_refused(qol, me, site):
    give(qol, 1, 1)
    with qol.override({"image.max-bytes": 50000, "image.cooldown-seconds": 0}):
        mark = qol.con.mark
        me.chat(f"/image {site}/noise.bin 1 1")
        wait_key(qol, mark, "image-too-big")
    assert held(qol) == {"map": 1, "item_frame": 1}


def test_wrong_usage_no_wall_missing_items_and_no_room(qol, me, site):
    mark = qol.con.mark
    me.chat(f"/image {site}/red.png 5 5")
    wait_key(qol, mark, "image-usage")
    me.chat(f"/image {site}/red.png 2 2")                     # nothing in the inventory
    wait_key(qol, mark, "image-need")
    give(qol, 4, 3)                                           # one frame short
    mark = qol.con.mark
    me.chat(f"/image {site}/red.png 2 2")
    wait_key(qol, mark, "image-need")
    give(qol, 0, 1)
    qol.scene.set(X - 1, TOP - 1, SPOT_Z, "stone")            # something in front of one tile
    mark = qol.con.mark
    me.chat(f"/image {site}/red.png 2 2")
    wait_key(qol, mark, "image-blocked")
    qol.scene.set(X - 1, TOP - 1, SPOT_Z, "air")
    me.aim(X, GROUND, Z, at=(X, GROUND + 30, Z - 2))          # the sky
    mark = qol.con.mark
    me.chat(f"/image {site}/red.png 2 2")
    wait_key(qol, mark, "image-no-wall")
    assert held(qol) == {"map": 4, "item_frame": 4} and frames(qol) == []


def test_no_picture_over_an_existing_one(qol, me, site):
    give(qol, 2, 2)
    mark = qol.con.mark
    me.chat(f"/image {site}/red.png 1 1")
    assert placed_since(qol, mark)
    mark = qol.con.mark
    me.chat(f"/image {site}/red.png 1 1")                     # same wall spot
    wait_key(qol, mark, "image-blocked")
    assert held(qol) == {"map": 1, "item_frame": 1} and len(frames(qol)) == 1


def test_items_gone_while_downloading_places_nothing(qol, me, site):
    give(qol, 1, 1)
    mark = qol.con.mark
    me.chat(f"/image {site}/slow.png 1 1")
    wait_key(qol, mark, "image-working")
    qol.scene.clear_inv(ME)                                   # dropped/stashed meanwhile
    wait_key(qol, mark, "image-need", timeout=15)
    assert frames(qol) == [] and held(qol) == {}
    assert not [l for l in qol.con.logs("SMPIMAGE", mark) if l.get("event") == "placed"]


def test_one_at_a_time_and_a_cooldown(qol, me, site):
    give(qol, 2, 2)
    mark = qol.con.mark
    me.chat(f"/image {site}/slow.png 1 1")
    wait_key(qol, mark, "image-working")
    me.chat(f"/image {site}/red.png 1 1")
    wait_key(qol, mark, "image-busy")
    assert placed_since(qol, mark)
    with qol.override({"image.cooldown-seconds": 30}):
        qol.con.test("reset", "images")
        me.aim(X - 3, GROUND, Z, at=(X - 3, TOP, WALL_Z))
        mark = qol.con.mark
        me.chat(f"/image {site}/red.png 1 1")
        assert placed_since(qol, mark)
        mark = qol.con.mark
        me.chat(f"/image {site}/red.png 1 1")
        wait_key(qol, mark, "image-cooldown")


def test_console_delete_blanks_it_and_it_survives_a_restart(qol, me, site):
    give(qol, 2, 2)
    mark = qol.con.mark
    me.chat(f"/image {site}/red.png 2 1")
    ev = placed_since(qol, mark)
    assert ev
    red = qol.con.test("state", "image-color", "255 0 0")["index"]
    qol.restart_server()
    for mid in ev["maps"]:
        m = qol.con.test("state", "image-map", mid)
        assert m["top"] == red, m
    deadline = time.time() + 20                               # the renderer comes back when the map loads again
    while not all(qol.con.test("state", "image-map", mid)["renderer"] for mid in ev["maps"]):
        assert time.time() < deadline, "renderer not re-attached after the restart"
        time.sleep(1)
    qol.con.run("smppolish image list", expect=rf"#{ev['n']} .*{ME} 2x1")
    qol.con.run(f"smppolish image delete {ev['n']}", expect=r"blanked \(2 maps\)")
    for mid in ev["maps"]:
        m = qol.con.test("state", "image-map", mid)
        assert m["distinct"] == 1 and m["top"] == 0, m
    assert qol.con.test("state", "images")["images"][-1]["deleted"] is True


def test_off_outside_the_season_worlds_and_hint_on_the_first_map(qol, me, site):
    qol.con.test("hints", ME)
    mark = qol.con.mark
    qol.con.run(f"summon item {X}.5 {GROUND} {Z}.5 {{Item:{{id:\"minecraft:map\",count:1}}}}")
    qol.con.run(f"summon item {X}.5 {GROUND} {Z}.5 {{Item:{{id:\"minecraft:item_frame\",count:1}}}}")
    deadline = time.time() + 10
    while not [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "hint-image" and m["to"] == ME]:
        assert time.time() < deadline, "no hint-image"
        time.sleep(0.3)
    time.sleep(1)
    hints = [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "hint-image" and m["to"] == ME]
    assert len(hints) == 1, "hint repeated"
    qol.brand.assert_ok(hints)
    with qol.override({"qol.worlds": ["somewhere_else"]}):
        mark = qol.con.mark
        me.chat(f"/image {site}/red.png 1 1")
        wait_key(qol, mark, "image-off")


# ---------------------------------------------------------------- animated GIFs (owner: like last year's maps)
def test_an_animated_gif_moves_on_the_wall_and_survives_a_restart(qol, me, site):
    """The pushed way (a browser that doesn't play it itself, qol/test_gifs.py has the other): frame changes from the server."""
    with qol.override({"image.cooldown-seconds": 0, "image.client-playback": False}):
        _moves_and_survives(qol, me, site)


def _moves_and_survives(qol, me, site):
    give(qol, 1, 1)
    mark = qol.con.mark
    me.chat(f"/image {site}/anim.gif 1 1")
    ev = placed_since(qol, mark)
    assert ev and ev["frames"] == 2, (ev, msg_keys(qol, mark))
    mid = ev["maps"][0]
    a = qol.con.test("state", "image-anim", mid)
    assert a["frames"] == 2 and a["distinctFrames"] == 2 and a["delays"] == [200, 200], a
    red, blue = (qol.con.test("state", "image-color", c)["index"] for c in ("255 0 0", "0 0 255"))
    assert qol.con.test("state", "image-map", mid)["top"] == red              # still copy = frame one
    # the player looks at it: the frames change
    me.aim(X, GROUND, Z, at=(X, TOP, WALL_Z))
    shown = set()
    deadline = time.time() + 15
    while time.time() < deadline and len(shown) < 2:
        shown.add(qol.con.test("state", "image-anim", mid)["shown"])
        time.sleep(0.2)
    assert shown >= {0, 1}, shown
    # at the GIF's own speed: vanilla resends an item frame's map only every 10 ticks (2/s, the slow GIFs the owner
    # saw), so every frame change (here 5/s) is pushed to the player near it
    before, t0 = qol.con.test("state", "image-anim", mid)["pushes"], time.time()
    time.sleep(4)
    rate = (qol.con.test("state", "image-anim", mid)["pushes"] - before) / (time.time() - t0)
    assert rate >= 3.5, f"{rate:.1f} frame changes a second reached the player (the GIF has 5)"
    qol.restart_server()
    a = qol.con.test("state", "image-anim", mid)
    assert a["frames"] == 2 and a["delays"] == [200, 200], "the animation didn't survive the restart"
    images = qol.con.test("state", "images")["images"]
    qol.con.run(f"smppolish image delete {images[-1]['n']}", expect=r"blanked")
    try:
        qol.con.test("state", "image-anim", mid)
        raise AssertionError("a deleted picture still animates")
    except AssertionError as e:
        assert "no animation" in str(e), e


@pytest.mark.parametrize("path", ["/bomb.gif", "/biganim.gif"])
def test_oversized_moving_pictures_are_refused_before_decoding(qol, me, site, path):
    give(qol, 1, 1)
    mark = qol.con.mark
    me.chat(f"/image {site}{path} 1 1")
    wait_key(qol, mark, "image-anim-pixels")
    assert held(qol) == {"map": 1, "item_frame": 1} and frames(qol) == []
    assert not [l for l in qol.con.proc.lines[mark:] if "OutOfMemory" in l]


def test_animated_pictures_are_capped_in_size_and_speed(qol, me, site):
    give(qol, 9, 9)
    mark = qol.con.mark
    me.chat(f"/image {site}/anim.gif 3 3")
    wait_key(qol, mark, "image-anim-too-big")
    assert held(qol) == {"map": 9, "item_frame": 9} and frames(qol) == []
    me.chat(f"/image {site}/wideanim.gif auto")                # 4:1 would be 4×1; moving pictures stop at 2 wide
    ev = placed_since(qol, mark)
    assert ev and ev["cols"] <= 2 and ev["rows"] <= 2 and ev["frames"] == 2, ev
    me.aim(X - 4, GROUND, Z, at=(X - 4, TOP, WALL_Z))
    mark = qol.con.mark
    me.chat(f"/image {site}/fastanim.gif 1 1")                 # 4 frames at "1/100 s": slowed to ≥ 100 ms each
    ev = placed_since(qol, mark)
    a = qol.con.test("state", "image-anim", ev["maps"][0])
    assert all(d >= 100 for d in a["delays"]) and a["frames"] >= 2, a


# ---------------------------------------------------------------- QoL batch 4 #20: invisible frames on a picture wall
# Owner 12-23: "make sure invisible item frames and image maps don't clash". Shearing one tile hides the whole picture;
# the maps keep their renderers and animation pushes; a tile that loses its map shows its frame again; breaking a
# tile is vanilla; shearing again shows them all.
def shear_tile(qol, p, x, y, stand_x=X, stand_z=Z):
    """Sneak + right-click the frame on tile (x, y) with the shears: aimed at the middle of the frame's face (just in
    front of the wall), not the wall block's centre, which from below lands under a top tile."""
    import math
    p.sneak(True)
    p.grab()
    fx, fy, fz = stand_x + 0.5, GROUND, stand_z + 0.5
    eye = fy + 1.27
    dx, dy, dz = x + 0.5 - fx, y + 0.5 - eye, WALL_Z - 0.04 - fz
    yaw = -math.degrees(math.atan2(dx, dz))
    pitch = -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
    p.con.run(f"tp {p.name} {fx} {fy} {fz} {yaw:.3f} {pitch:.3f}")
    p.page.wait_for_timeout(500)
    p.use()
    p.sneak(False)


def test_shears_hide_a_whole_picture_and_it_keeps_rendering_and_animating(qol, me, site):
    give(qol, 6, 6)
    mark = qol.con.mark
    me.chat(f"/image {site}/red.png 2 2")
    still = placed_since(qol, mark)
    assert still, msg_keys(qol, mark)
    me.aim(X, GROUND, Z, at=(X + 3, TOP, WALL_Z))
    mark = qol.con.mark
    me.chat(f"/image {site}/anim.gif 1 1")
    anim = placed_since(qol, mark)
    assert anim, msg_keys(qol, mark)
    qol.con.run(f"item replace entity {ME} weapon.mainhand with minecraft:shears")   # the leftover map was held
    mark = qol.con.mark
    shear_tile(qol, me, X - 1, TOP - 1)                    # any tile of the 2x2: all four hide
    fs = {f["map"]: f for f in frames(qol)}
    assert all(fs[m]["visible"] is False for m in still["maps"]), fs
    assert fs[anim["maps"][0]]["visible"] is True, "the other picture is left alone"
    ev = qol.con.logs("SMPFRAME", mark)
    assert ev and ev[-1]["frames"] == 4 and ev[-1]["picture"] is True, ev
    shears = next(v for v in qol.con.inv(ME)["slots"].values() if v["type"] == "shears")
    assert shears.get("damage") == 1, "one point of wear for the whole picture"
    red = qol.con.test("state", "image-color", "255 0 0")["index"]
    for mid in still["maps"]:
        m = qol.con.test("state", "image-map", mid)
        assert m["renderer"] and m["top"] == red, m
    # the moving picture, hidden, still moves: played by the browser, and pushed by the server for one that can't
    af = {f["map"]: f for f in frames(qol)}[anim["maps"][0]]
    mark = qol.con.mark
    # straight in front of where /image really put it, a step closer: a top tile from back there is 3.3 blocks from
    # the eyes, past a survival hand's 3-block reach
    shear_tile(qol, me, af["x"], af["y"], stand_x=af["x"], stand_z=Z + 1)
    time.sleep(0.3)
    af = {f["map"]: f for f in frames(qol)}[anim["maps"][0]]
    assert af["visible"] is False, (af, qol.con.logs("SMPFRAME", mark))
    me.aim(X, GROUND, Z, at=(af["x"], af["y"], WALL_Z))
    pics = lambda: json.loads(me.g.js("() => window.__smpHud"))["pictures"]
    for k in [h["key"] for h in pics()["held"] if h["key"] != anim["maps"][0]]:     # an earlier test's, still in memory
        n = next(i["n"] for i in qol.con.test("state", "images")["images"] if k in i["maps"])
        qol.con.run(f"smppolish image delete {n}", expect="blanked")
    me.g.wait_until(lambda: [(h["key"], h["ready"]) for h in pics()["held"]] == [(anim["maps"][0], True)], "only this one", 10000)
    before, t0 = pics()["shows"], time.time()
    me.page.wait_for_timeout(4000)
    rate = (pics()["shows"] - before) / (time.time() - t0)
    assert rate >= 3.5, f"{rate:.1f} frames/s played on a hidden moving picture"      # (it has 5)
    with qol.override({"image.cooldown-seconds": 0, "image.client-playback": False}):
        me.page.wait_for_timeout(1500)
        before, t0 = qol.con.test("state", "image-anim", anim["maps"][0])["pushes"], time.time()
        time.sleep(3)
        rate = (qol.con.test("state", "image-anim", anim["maps"][0])["pushes"] - before) / (time.time() - t0)
        assert rate >= 3.5, f"{rate:.1f} pushes/s on a hidden moving picture"
    me.screenshot("qol4-invisible-picture")
    # taking a map out of a hidden tile: that frame shows again, the rest stay hidden
    me.aim(X, GROUND, Z, at=(X, TOP, WALL_Z))
    me.attack_hold(80)
    time.sleep(0.5)
    fs = frames(qol)
    empty = [f for f in fs if f["item"] == "air"]
    assert len(empty) == 1 and empty[0]["visible"] is True and (empty[0]["x"], empty[0]["y"]) == (X, TOP), fs
    assert sum(1 for f in fs if f["map"] in still["maps"] and f["visible"] is False) == 3, fs
    # breaking the empty tile is vanilla: a frame item drops
    me.attack_hold(80)
    time.sleep(0.5)
    assert len([f for f in frames(qol) if f["map"] in still["maps"]]) == 3
    # shearing again shows the rest of the picture
    shear_tile(qol, me, X - 1, TOP - 1)
    assert all(f["visible"] for f in frames(qol) if f["map"] in still["maps"]), frames(qol)
