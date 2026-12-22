"""First visit, the unkind version (skeptic pass 2026-12-21): the gun pack download fails, is corrupt, never answers,
is slower than a minute, the storage refuses it, the pack changed between visits. Whatever happens, a lazy friend must
get into the game after a sane time and never sit on a loading screen that lies or never ends (SmpPacks.beforeBoot)."""
import hashlib
import json
import http.server
import shutil
import threading
import time
import zipfile

import pytest

from conftest import SITE, Game
from test_first_visit import STAGES, overlay_runs, stages

PACK = SITE / "smp-packs" / "resourcepacks" / "smp-guns.zip"
MANIFEST = SITE / "smp-packs" / "manifest.json"
VIEWPORT = {"width": 1280, "height": 720}


class SlowPack:
    """The gun pack from a server with a weak line: `rate` bytes a second, and silence after `stall_at` bytes (the
    socket stays open). Routed in for smp-guns.zip, so everything else of the site comes at full speed."""

    def __init__(self, rate: int, stall_at: int | None = None, drop_at: int | None = None):
        self.rate, self.stall_at, self.drop_at, self.requests = rate, stall_at, drop_at, 0
        self.stop = threading.Event()
        data, outer = PACK.read_bytes(), self

        class H(http.server.BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                outer.requests += 1
                self.send_response(200)
                self.send_header("Content-Type", "application/zip")
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Access-Control-Allow-Origin", "*")
                self.end_headers()
                step, sent = max(1024, outer.rate // 10), 0
                try:
                    while sent < len(data) and not outer.stop.is_set():
                        if outer.drop_at is not None and sent >= outer.drop_at:
                            return                # the line dies: the response ends short of its length
                        if outer.stall_at is not None and sent >= outer.stall_at:
                            outer.stop.wait(0.2)
                            continue
                        self.wfile.write(data[sent:sent + step])
                        self.wfile.flush()
                        sent += step
                        outer.stop.wait(0.1)
                except OSError:
                    pass                          # the browser gave up (reload, abort)

        self.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), H)
        self.httpd.daemon_threads = True
        threading.Thread(target=self.httpd.serve_forever, daemon=True).start()
        self.url = f"http://127.0.0.1:{self.httpd.server_address[1]}/smp-guns.zip"

    def route(self, ctx):
        ctx.route("**/smp-guns.zip", lambda route: route.continue_(url=self.url))
        return self

    def close(self):
        self.stop.set()
        self.httpd.shutdown()


@pytest.fixture
def slow_pack():
    made = []

    def make(rate, stall_at=None, drop_at=None):
        made.append(SlowPack(rate, stall_at, drop_at))
        return made[-1]
    yield make
    for m in made:
        m.close()


def boot_seconds(g: Game, limit_s: int) -> float:
    """Seconds until the engine drew its first screen (the boot screen is over). Fails when it takes longer."""
    t = time.time()
    g.wait_screen(lambda s: s != "-", limit_s * 1000)
    return time.time() - t


def guns_installed(g: Game) -> bool:
    return any("[smp] installed resourcepacks/smp-guns.zip" in c for c in g.console)


@pytest.fixture
def ctx(browser):
    c = browser.new_context(viewport=VIEWPORT)
    c.add_init_script(STAGES)
    yield c
    c.close()


def test_a_404_goes_straight_in(ctx, server):
    ctx.route("**/smp-guns.zip", lambda route: route.fulfill(status=404, body="gone"))
    g = Game(ctx.new_page(), server).open()
    boot_seconds(g, 120)
    assert any("starting without the gun pack: the download failed" in c for c in g.console), g.console[-20:]
    assert not any(t.startswith("downloading the guns") and "34 MB" in t and not t.startswith("downloading the guns… 0 ")
                   for t in stages(g)), stages(g)


def test_a_blip_is_tried_again_in_the_same_session(ctx, server):
    """One failed request (a phone switching from wifi to mobile data): the player is in at once, and the guns still
    arrive in this session. Before, they stayed without gun models until they thought of reloading the page."""
    calls = []

    def handler(route):
        calls.append(time.time())
        route.fulfill(status=503, body="busy") if len(calls) == 1 else route.continue_()
    ctx.route("**/smp-guns.zip", handler)
    g = Game(ctx.new_page(), server).open()
    boot_seconds(g, 120)
    assert any("starting without the gun pack: the download failed" in c for c in g.console), g.console[-20:]
    g.wait_until(lambda: guns_installed(g), "the pack on the second try", 120000)
    assert len(calls) == 2, calls


def test_a_corrupt_pack_is_never_installed_and_never_keeps_anyone_out(ctx, server):
    """Right size, wrong bytes (a broken proxy, a half-deployed site): refused by its checksum, the game starts."""
    body = bytes(PACK.stat().st_size)
    ctx.route("**/smp-guns.zip", lambda route: route.fulfill(status=200, body=body, content_type="application/zip"))
    g = Game(ctx.new_page(), server).open()
    boot_seconds(g, 150)
    g.page.wait_for_timeout(3000)
    assert any("checksum mismatch for resourcepacks/smp-guns.zip" in c for c in g.console), g.console[-20:]
    assert not guns_installed(g)
    o = g.js("() => localStorage.getItem('mc:/options.txt') || ''")
    assert o, "the game got as far as writing its options"


def test_half_a_pack_is_refused(ctx, server):
    """The connection drops halfway and the server (or a proxy) ends the response early: not installed, game starts."""
    body = PACK.read_bytes()[: PACK.stat().st_size // 2]
    ctx.route("**/smp-guns.zip", lambda route: route.fulfill(status=200, body=body, content_type="application/zip"))
    g = Game(ctx.new_page(), server).open()
    boot_seconds(g, 150)
    assert any("checksum mismatch for resourcepacks/smp-guns.zip" in c for c in g.console), g.console[-20:]
    assert not guns_installed(g)


def test_a_download_that_never_answers_lets_the_player_in_after_15_s(ctx, server):
    """The request hangs (no bytes at all): after 15 s without data the game starts without waiting any longer."""
    held = []
    ctx.route("**/smp-guns.zip", lambda route: held.append(route))      # never answered
    g = Game(ctx.new_page(), server).open()
    g.wait_until(lambda: any(t.startswith("downloading the guns") for t in stages(g)), "the wait for the pack", 150000)
    t = time.time()
    g.wait_until(lambda: any("starting without the gun pack" in c for c in g.console), "giving up on the pack", 40000)
    waited = time.time() - t
    assert 10 < waited < 25, f"gave up after {waited:.0f} s (15 s without data)"
    assert any("no data for 15 s" in c for c in g.console), g.console[-10:]
    boot_seconds(g, 120)


@pytest.mark.parametrize("what", ["smp-guns.zip", ""])
def test_storage_that_refuses_writes_still_lets_the_player_in(ctx, server, what):
    """A full disk (the pack's pieces are refused) or no storage at all (every write refused, a locked-down private
    window): IndexedDB throws QuotaExceededError. The player gets in and never sits on the boot screen."""
    ctx.add_init_script("""(() => { const what = %r, put = IDBObjectStore.prototype.put; window.__refused = 0;
      IDBObjectStore.prototype.put = function (v, k) {
        if (String(k).includes(what)) { window.__refused++;
          throw new DOMException('The quota has been exceeded.', 'QuotaExceededError'); }
        return put.apply(this, arguments);
      };
      window.__draws = 0;                                    // is the game still drawing? (its frame log is sparse)
      for (const n of ['drawArrays', 'drawElements', 'drawElementsInstanced', 'drawArraysInstanced']) {
        const o = WebGL2RenderingContext.prototype[n];
        WebGL2RenderingContext.prototype[n] = function () { window.__draws++; return o.apply(this, arguments); };
      }
    })();""" % what)
    g = Game(ctx.new_page(), server).open()
    boot_seconds(g, 180)
    g.page.wait_for_timeout(10000)                           # stores flush every ~2 s
    assert g.js("() => window.__refused") > 0, "the test must really refuse writes"
    dead = [c for c in g.console if "Couldn't start" in c]
    assert not dead, dead
    assert not g.crashed
    n = g.js("() => window.__draws")
    g.page.wait_for_timeout(3000)
    assert g.js("() => window.__draws") > n + 30, "the game still draws frames"
    assert g.screens[-1] in ("SmpScreen", "ConnectScreen"), g.screens[-4:]


def test_a_slow_connection_still_gets_the_guns(ctx, server, slow_pack):
    """A phone on a weak signal, ~2 Mbit/s: the game starts after the 60 s wait, the pack keeps downloading and is
    installed when it arrives. A fixed two-minute limit for the whole file used to throw it away, on every visit."""
    slow_pack(240 * 1024).route(ctx)             # 35 MB: about 2.5 minutes
    g = Game(ctx.new_page(), server).open()
    g.wait_until(lambda: any("starting without the gun pack: still downloading after 60 s" in c for c in g.console),
                 "the game starting after a minute of waiting", 240000)
    s = stages(g)
    shown = [t for t in s if t.startswith("downloading the guns…") and "/ 34 MB" in t]
    assert len(shown) >= 5, f"the megabytes count up while waiting: {s}"
    boot_seconds(g, 120)
    g.wait_until(lambda: guns_installed(g) or any("could not download resourcepacks/smp-guns.zip" in c for c in g.console),
                 "the slow download ending", 200000)
    assert guns_installed(g), [c for c in g.console if "[smp]" in c][-8:]


def test_a_download_that_stalls_halfway_lets_the_player_in_and_is_tried_again(ctx, server, slow_pack):
    """Half the pack arrives, then nothing (a dead spot): in after 15 s of silence; the stuck request is dropped after
    30 s of silence and the pack is asked for again, so the guns still arrive in this session."""
    sp = slow_pack(4 << 20, stall_at=PACK.stat().st_size // 2).route(ctx)
    g = Game(ctx.new_page(), server).open()
    g.wait_until(lambda: any(t.startswith("downloading the guns") for t in stages(g)), "the wait for the pack", 150000)
    t = time.time()
    g.wait_until(lambda: any("starting without the gun pack: no data for 15 s" in c for c in g.console),
                 "giving up on the stalled pack", 60000)
    assert time.time() - t < 40
    boot_seconds(g, 120)
    g.wait_until(lambda: any("could not download resourcepacks/smp-guns.zip" in c for c in g.console),
                 "the stuck request being dropped (30 s of silence)", 60000)
    assert time.time() - t < 75
    sp.stall_at = None                           # the line is back
    g.wait_until(lambda: guns_installed(g), "the pack on a later try", 150000)
    assert sp.requests >= 2


def test_an_updated_pack_says_update_not_first_visit(browser, server, tmp_path):
    """The pack changed on the server between visits (a gun fix): the returning player waits once more, with words
    that fit (not "first visit only" on their tenth visit), gets the new pack and one resource load."""
    ctx = browser.new_context(viewport=VIEWPORT)
    try:
        ctx.add_init_script(STAGES)
        g = Game(ctx.new_page(), server).open()
        g.wait_until(lambda: any("gun pack ready before the game started" in c for c in g.console), "the first visit's pack")
        g.wait_booted()
        g.page.wait_for_timeout(6000)                # the stores settle (IndexedDB writes are async)
        g.page.close()

        new = tmp_path / "smp-guns.zip"
        shutil.copy(PACK, new)
        with zipfile.ZipFile(new, "a") as z:
            z.writestr("assets/smp/update-marker.txt", "v2")
        m = json.loads(MANIFEST.read_text())
        for e in m["resourcepacks"]:
            if e["file"] == "smp-guns.zip":
                e["sha1"], e["size"] = hashlib.sha1(new.read_bytes()).hexdigest(), new.stat().st_size
        ctx.route("**/smp-packs/manifest.json", lambda route: route.fulfill(status=200, body=json.dumps(m),
                                                                           content_type="application/json"))
        ctx.route("**/smp-guns.zip", lambda route: route.fulfill(status=200, path=str(new), content_type="application/zip"))
        g2 = Game(ctx.new_page(), server).open()
        g2.wait_until(lambda: any("gun pack ready before the game started" in c for c in g2.console), "the updated pack")
        g2.wait_booted()
        g2.page.wait_for_timeout(8000)
        s = stages(g2)
        waits = [t for t in s if "the guns" in t and "MB" in t]
        assert waits, s
        assert not any("first visit" in t for t in s), f"a returning player is told it's their first visit: {waits[-1]!r}"
        assert any(t.startswith("updating the guns…") and "one time" in t for t in waits), waits[-3:]
        assert overlay_runs(g2) <= 1
        assert guns_installed(g2)
    finally:
        ctx.close()


def test_a_reload_in_the_middle_of_the_download_starts_over_cleanly(ctx, server, slow_pack):
    sp = slow_pack(3 << 20).route(ctx)           # ~12 s for the pack
    page = ctx.new_page()
    g = Game(page, server).open()
    g.wait_until(lambda: any(t.startswith("downloading the guns… ") and not t.startswith("downloading the guns… 0 ")
                             for t in stages(g)), "some of the pack downloaded", 150000)
    page.reload()
    g2 = Game(page, server)                     # same page, fresh log
    g2.wait_until(lambda: any("gun pack ready before the game started" in c or "starting without the gun pack" in c
                              for c in g2.console), "the pack after the reload", 200000)
    boot_seconds(g2, 120)
    assert any("gun pack ready before the game started" in c for c in g2.console), [c for c in g2.console if "[smp]" in c][-8:]
    assert sp.requests == 2


def test_two_tabs_on_a_first_visit_both_get_in(ctx, server):
    a = Game(ctx.new_page(), server).open()
    b = Game(ctx.new_page(), server).open()
    for g in (a, b):
        g.page.bring_to_front()                 # a hidden tab's timers are throttled: look at each in turn
        boot_seconds(g, 240)
    for g in (a, b):
        assert guns_installed(g) or any("starting without the gun pack" in c for c in g.console), g.console[-10:]
        assert not any("Couldn't start" in c for c in g.console)
    # the next visit has the pack whichever tab stored it
    a.page.wait_for_timeout(6000)
    c = Game(ctx.new_page(), server).open()
    boot_seconds(c, 180)
    c.page.wait_for_timeout(3000)
    assert not any("smp-guns" in r for r in c.requests if "smp-packs" in r), "downloaded again on the next visit"


def test_a_connection_that_drops_in_the_middle_of_the_download(ctx, server, slow_pack):
    """The wifi drops while the pack downloads (the response ends halfway): no endless loading screen. The game starts
    at once, and the pack is asked for again in this session."""
    sp = slow_pack(2 << 20, drop_at=PACK.stat().st_size // 3).route(ctx)
    g = Game(ctx.new_page(), server).open()
    g.wait_until(lambda: any(t.startswith("downloading the guns… ") and not t.startswith("downloading the guns… 0 ")
                             for t in stages(g)), "some of the pack downloaded", 150000)
    t = time.time()
    g.wait_until(lambda: any("starting without the gun pack" in c for c in g.console), "going on without the pack", 40000)
    assert time.time() - t < 25
    boot_seconds(g, 120)
    sp.drop_at = None                            # the wifi is back
    g.wait_until(lambda: guns_installed(g), "the pack on a later try", 150000)
    assert sp.requests >= 2


@pytest.mark.parametrize("name,view,mobile", [("desktop", (1280, 720), False), ("phone", (844, 390), True),
                                              ("phone-upright", (390, 844), True)])
def test_the_loading_text_fits_the_screen(browser, server, slow_pack, name, view, mobile):
    """The line a first visitor reads for half a minute: whole, inside the screen, at desktop and phone sizes."""
    import os
    ctx = browser.new_context(viewport={"width": view[0], "height": view[1]}, is_mobile=mobile, has_touch=mobile,
                              device_scale_factor=2 if mobile else 1)
    try:
        ctx.add_init_script(STAGES)
        slow_pack(1 << 20).route(ctx)
        g = Game(ctx.new_page(), server).open()
        g.wait_until(lambda: any(t.startswith("downloading the guns… ") and not t.startswith("downloading the guns… 0 ")
                                 and not t.startswith("downloading the guns… 1 ") for t in stages(g)), "the megabytes counting", 150000)
        box = g.js("""() => { const el = document.getElementById('stage'), r = el.getBoundingClientRect(),
            f = document.getElementById('fill').getBoundingClientRect();
            return {text: el.textContent, left: r.left, right: r.right, top: r.top, bottom: r.bottom, sw: el.scrollWidth,
                    cw: el.clientWidth, fill: f.width, w: innerWidth, h: innerHeight,
                    shown: getComputedStyle(el).visibility !== 'hidden' && getComputedStyle(el).display !== 'none'}; }""")
        if os.environ.get("SMP_SHOTS"):
            g.page.screenshot(path=os.path.join(os.environ["SMP_SHOTS"], f"firstvisit-loading-{name}.png"))
        assert box["shown"] and "first visit only" in box["text"], box
        assert box["left"] >= 0 and box["right"] <= box["w"] and box["top"] >= 0 and box["bottom"] <= box["h"], box
        assert box["sw"] <= box["cw"] + 1, f"the line is cut off: {box}"
        assert box["fill"] > 0, "the bar follows the download"
    finally:
        ctx.close()
