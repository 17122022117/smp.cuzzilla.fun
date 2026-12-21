"""First visit, the unkind version (skeptic pass 2026-12-21): the gun pack download fails, is corrupt, never answers,
is slower than a minute, the storage refuses it, the pack changed between visits. Whatever happens, a lazy friend must
get into the game after a sane time and never sit on a loading screen that lies or never ends (SmpPacks.beforeBoot)."""
import hashlib
import json
import shutil
import time
import zipfile

import pytest

from conftest import SITE, Game
from test_first_visit import STAGES, overlay_runs, stages

PACK = SITE / "smp-packs" / "resourcepacks" / "smp-guns.zip"
MANIFEST = SITE / "smp-packs" / "manifest.json"
VIEWPORT = {"width": 1280, "height": 720}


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


def test_storage_that_refuses_the_pack_still_lets_the_player_in(ctx, server):
    """A private window / a full disk: IndexedDB refuses the 35 MB write. The player gets in (this visit with or
    without guns), and never sits on the boot screen."""
    ctx.add_init_script("""(() => {
      const put = IDBObjectStore.prototype.put;
      IDBObjectStore.prototype.put = function (v, k) {
        let n = 0;
        try { n = (v && (v.byteLength || (v.data && v.data.byteLength) || (v.size))) || 0; } catch (e) {}
        if (n > 8 * 1048576) { window.__refused = (window.__refused || 0) + 1;
          throw new DOMException('The quota has been exceeded.', 'QuotaExceededError'); }
        return put.apply(this, arguments);
      };
    })();""")
    g = Game(ctx.new_page(), server).open()
    boot_seconds(g, 180)
    g.page.wait_for_timeout(8000)
    crashed = [c for c in g.console if "Couldn't start" in c or "Uncaught" in c or "unhandledrejection" in c.lower()]
    assert not crashed, crashed
    assert g.screens and g.screens[-1] != "-", g.screens


def test_a_slow_connection_still_gets_the_guns(ctx, server):
    """A phone on a weak signal, ~3 Mbit/s: the game starts after the 60 s wait, the pack keeps downloading and is
    installed when it arrives. It must not be thrown away by a fixed two-minute limit and never arrive on any visit."""
    page = ctx.new_page()
    cdp = ctx.new_cdp_session(page)
    cdp.send("Network.enable")
    slowed = []

    def on_request(r):
        if "smp-guns.zip" in r.url and not slowed:
            slowed.append(time.time())      # the engine itself came at full speed: only the pack is slow
            cdp.send("Network.emulateNetworkConditions", {"offline": False, "latency": 0,
                                                          "downloadThroughput": 230 * 1024, "uploadThroughput": 50 * 1024})
    page.on("request", on_request)
    g = Game(page, server).open()
    g.wait_until(lambda: any("starting without the gun pack: still downloading after 60 s" in c for c in g.console),
                 "the game starting after a minute of waiting", 240000)
    s = stages(g)
    assert any(t.startswith("downloading the guns…") and "/ 34 MB" in t for t in s), s
    boot_seconds(g, 120)
    # 35 MB at 230 KB/s = about 2.6 min in all: past the old 120 s limit
    g.wait_until(lambda: guns_installed(g) or any("could not download resourcepacks/smp-guns.zip" in c for c in g.console),
                 "the slow download ending", 260000)
    assert guns_installed(g), [c for c in g.console if "[smp]" in c][-8:]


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


def test_a_reload_in_the_middle_of_the_download_starts_over_cleanly(ctx, server):
    page = ctx.new_page()
    g = Game(page, server).open()
    g.wait_until(lambda: any(t.startswith("downloading the guns") for t in stages(g)), "the wait for the pack", 150000)
    page.reload()
    g2 = Game(page, server)                     # same page, fresh log
    g2.wait_until(lambda: any("gun pack ready before the game started" in c or "starting without the gun pack" in c
                              for c in g2.console), "the pack after the reload", 200000)
    boot_seconds(g2, 120)
    assert any("gun pack ready before the game started" in c for c in g2.console), [c for c in g2.console if "[smp]" in c][-8:]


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


def test_offline_in_the_middle_of_the_download(ctx, server):
    page = ctx.new_page()
    g = Game(page, server).open()
    g.wait_until(lambda: any(t.startswith("downloading the guns") for t in stages(g)), "the wait for the pack", 150000)
    ctx.set_offline(True)
    try:
        t = time.time()
        g.wait_until(lambda: any("starting without the gun pack" in c for c in g.console), "going on without the pack", 40000)
        assert time.time() - t < 25
        boot_seconds(g, 120)
    finally:
        ctx.set_offline(False)
