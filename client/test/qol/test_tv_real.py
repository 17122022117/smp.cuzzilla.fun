"""TVs with the REAL YouTube player (docs/TV-PLAN.md): a built TV, a pasted link, the server's clock. Needs the network, so only when asked:

    SMP_TV_REAL=1 SMP_GPU=1 SMP_STACK=... SMP_SITE=... SMP_WEBCRAFT_TREE=... pytest -q -s qol/test_tv_real.py
    SMP_SHADER=ComplementaryReimagined_r5.10.zip SMP_MANIFEST=<a site's smp-packs/manifest.json with the real packs>
    SMP_UNCAP=2 ... -k cost   (60 fps. With 1, no limit at all, the page stands still for seconds and misses the jumps: 3 of 3 runs, 2026-12-30)

YouTube sends an automated browser only a video's first 60 s (12-27; a normal browser gets all of it), so everything here happens inside
them. Every number counts only while the video demonstrably runs: a stuck picture fails the test.
"""
import json
import os
import time

import pytest
from PIL import ImageChops, ImageStat

from qol_fixtures import GROUND, PLAYERS
from stack import STACK

from .test_tv import SEEK, Viewer
from .test_tv_client import build, frame, leave, left_alone, look as stand, pic, player, put_on, says_yes, tv, tvs, wait

pytestmark = pytest.mark.skipif(not os.environ.get("SMP_TV_REAL"), reason="SMP_TV_REAL not set (needs the network)")
A, B, C = PLAYERS[0][1], PLAYERS[1][1], "tv_remote"
X, Z = 1700, 700
SHADER = os.environ.get("SMP_SHADER", "")
TAG = SHADER.split("-")[0].split("_")[0] if SHADER else "vanilla"
OUT = STACK / "shots" / "tv"
FILM = "aqz-KE-bpKQ"                                           # Big Buck Bunny (Blender Foundation, CC BY 3.0)
SAFE = 55                                                      # seconds of it we may use
VIDEO = """() => { const v = document.querySelector('video'); return v ? {t: v.currentTime, at: Date.now() / 1000, ready: v.readyState, paused: v.paused, w: v.videoWidth,
    h: v.videoHeight, muted: v.muted, vol: v.volume, frames: v.getVideoPlaybackQuality().totalVideoFrames, dropped: v.getVideoPlaybackQuality().droppedVideoFrames}
    : {none: document.body.innerText.slice(0, 200)}; }"""
# loudness of what it decodes, taken from a copy of the stream: before the browser's own mute, so --mute-audio doesn't matter
SOUND = """async () => { const v = document.querySelector('video'), c = new AudioContext(), n = c.createAnalyser(); let rms = 0;
    c.createMediaStreamSource(v.captureStream()).connect(n); await c.resume(); const b = new Float32Array(n.fftSize);
    for (let i = 0; i < 20; i++) { await new Promise(r => setTimeout(r, 100)); n.getFloatTimeDomainData(b); rms = Math.max(rms, Math.sqrt(b.reduce((x, y) => x + y * y, 0) / b.length)); }
    c.close(); return rms; }"""


@pytest.fixture(scope="module")
def house(qol):
    OUT.mkdir(parents=True, exist_ok=True)
    with qol.override({"tvs.enabled": True}):
        qol.restart_server()
        a, b, c = qol.player(A), qol.player(B), Viewer(qol, C)
        for p in (a, b):
            leave(p)
            says_yes(p)
            qol.con.run(f"gamemode survival {p.name}")
            qol.con.run(f"effect give {p.name} minecraft:resistance 1000000 4 true")
            if SHADER:
                p.g.js("(n) => window.__shaderPack(n)", SHADER)
                p.g.page.wait_for_timeout(8000)
        qol.con.run(f"gamemode survival {C}")
        yield a, b, c
        qol.con.test("reset", "tvs")
        left_alone(qol, A, B)
        c.c.close()


@pytest.fixture
def room(qol, house):
    a, b, c = house
    for p in (a, b):
        leave(p)
    qol.con.test("reset", "tvs")
    qol.con.test("state", "tv-lookup", "on")                # (the server asks YouTube for the title, as the live one does)
    qol.con.run("time set 6000")
    qol.scene.clear_area(X, Z, r=16)
    qol.con.test("state", "friends-make", A, C)
    qol.con.run(f"execute in minecraft:overworld run tp {C} {X + 8} {GROUND} {Z - 3}")
    far(qol, b)
    yield a, b, c


def far(qol, p):
    qol.con.run(f"execute in minecraft:overworld run tp {p.name} {X + 300} {GROUND} {Z}")


def video(p):
    f = frame(p)
    return f.evaluate(VIDEO) if f else {}


def runs(p, sec=1.5):
    """It moves at its speed right now, with pictures, not only with a clock."""
    a = video(p)
    p.page.wait_for_timeout(int(sec * 1000))
    b = video(p)
    assert b.get("ready", 0) >= 3 and b["t"] - a["t"] > 0.6 * sec and b["frames"] - a["frames"] > 10 * sec and b["t"] < 60, f"{p.name}'s video doesn't run: {a} {b} {player(p)}"
    return b


def film_on(qol, a):
    put_on(qol, a, FILM)
    leave(a)
    stand(a)
    wait(a, lambda: player(a).get("begun"), "the real video begins", 25)
    return tvs(qol)[0]["play"]["number"]


# when the page stood still for more than 0.25 s: [ms since now, how long]
GAPS = """() => { const g = window.__gaps = [], b = performance.now(); let l = b; const f = () => { if (window.__gaps !== g) { return; } const n = performance.now();
    if (n - l > 250) { g.push([Math.round(l - b), Math.round(n - l)]); } l = n; requestAnimationFrame(f); }; requestAnimationFrame(f); }"""


def again(qol, c, n, *who):
    """Everybody back to the start: there are only 60 s."""
    for p in who:
        p.page.evaluate(GAPS)
    c.act(n, SEEK, 0)
    for p in who:
        seen, t0 = [], time.time()

        def there():
            v = video(p)
            if len(seen) < int((time.time() - t0) * 2):       # twice a second: YouTube's own film, and what our player last heard of it
                seen.append([round(time.time() - t0, 1), {k: v.get(k) for k in ("t", "ready", "paused", "frames")},
                             p.page.evaluate("() => window.__smpTvPlayer.read() + ' | ' + performance.now() + ' | ' + window.__smpTvPlayer.seen()"),
                             {k: player(p).get(k) for k in ("time", "should", "apart", "seeks", "state")}])
            return v.get("t", 99) < 8 and v.get("ready", 0) >= 3
        try:
            wait(p, there, f"{p.name} is at the start", 12)
        except AssertionError:
            print("TVJUMP", json.dumps(seen), p.page.evaluate("() => window.__gaps"), flush=True)
            raise
    who[0].page.wait_for_timeout(2600)
    for p in who:
        runs(p)
    print("TVGAPS", [p.page.evaluate("() => window.__gaps") for p in who], "s to jump:", round(time.time() - t0, 1), flush=True)


def spot(p, im, u, v):
    """Mean colour of a small patch of the TV's face at (u, v): 0, 0 = its top left. Straight in front of it only."""
    w = im.width
    box = p.page.evaluate("() => { const r = document.querySelector('iframe').getBoundingClientRect(); return [r.left, r.top, r.width, r.height, innerWidth]; }")
    k = w / box[4]
    x, y = (box[0] + box[2] * u) * k, (box[1] + box[3] * v) * k
    crop = im.crop((int(x) - 4, int(y) - 4, int(x) + 5, int(y) + 5))
    return ImageStat.Stat(crop).mean, max(ImageStat.Stat(crop).stddev)


def test_a_real_video_on_a_tv(qol, room):
    a, b, c = room
    build(qol, a)
    n = film_on(qol, a)
    assert "Big Buck Bunny" in tvs(qol)[0]["play"]["title"], "its real title"
    again(qol, c, n, a)
    rep = {"browser": a.page.context.browser.version, "shader": SHADER, "start": video(a)}
    shots = []
    for i in range(4):
        shots.append(pic(a, f"real-{TAG}-1-playing-{i}"))
        a.page.wait_for_timeout(1000)
    box = a.page.evaluate("() => { const r = document.querySelector('iframe').getBoundingClientRect(); return [r.left, r.top, r.right, r.bottom, innerWidth]; }")
    k = shots[0].width / box[4]
    crops = [s.crop(tuple(int(v * k) for v in box[:4])) for s in shots]
    rep["change between pictures"] = [round(sum(ImageStat.Stat(ImageChops.difference(x, y)).mean) / 3, 2) for x, y in zip(crops, crops[1:])]
    rep["brightness"] = [round(sum(ImageStat.Stat(x).mean) / 3, 1) for x in crops]
    rep["sound"] = frame(a).evaluate(SOUND)
    runs(a)
    clear = pic(a, f"real-{TAG}-2-clear")
    qol.scene.fill(X - 1, GROUND + 1, Z - 2, X + 1, GROUND + 2, Z - 2, "stone")
    a.page.wait_for_timeout(700)
    covered = pic(a, f"real-{TAG}-2-covered")
    rep["patch clear, covered"] = [spot(a, clear, 0.5, 0.5), spot(a, covered, 0.5, 0.5)]
    a.page.wait_for_timeout(900)
    still = pic(a, f"real-{TAG}-2-covered-later")
    (x0, y0, x1, y1) = (int(v * k) for v in box[:4])
    mid = (x0 + (x1 - x0) * 2 // 5, y0 + (y1 - y0) * 2 // 5, x0 + (x1 - x0) * 3 // 5, y0 + (y1 - y0) * 3 // 5)
    rep["change behind the stone"] = round(sum(ImageStat.Stat(ImageChops.difference(covered.crop(mid), still.crop(mid))).mean) / 3, 2)
    qol.scene.fill(X - 1, GROUND + 1, Z - 2, X + 1, GROUND + 2, Z - 2, "air")
    again(qol, c, n, a)
    for name, pos in (("3-side", f"{X - 4.5} {GROUND} {Z - 3.5} -55 -5"), ("4-close", f"{X + 0.5} {GROUND} {Z - 1.6} 0 -8"), ("5-far", f"{X + 0.5} {GROUND} {Z - 15} 0 0")):
        qol.con.run(f"tp {A} {pos}")
        a.page.wait_for_timeout(1200)
        runs(a, 1)
        pic(a, f"real-{TAG}-{name}")
    rep["end"] = video(a)
    print("TVREAL", json.dumps(rep), flush=True)
    (OUT / f"real-{TAG}.json").write_text(json.dumps(rep, indent=1))
    assert min(rep["brightness"]) > 15 and sum(d > 2 for d in rep["change between pictures"]) >= 2, rep
    assert rep["sound"] > 0.001 and not rep["start"]["muted"] and rep["start"]["vol"] > 0, rep
    assert rep["change behind the stone"] < 1.5, f"the stone must cover the running video: {rep}"


def test_two_players_in_step(qol, room):
    a, b, c = room
    build(qol, a)
    n = film_on(qol, a)
    again(qol, c, n, a)
    a.page.wait_for_timeout(6000)
    stand(b, 5, 2)                                              # B walks up later: must land in the middle, not at the start
    wait(b, lambda: player(b).get("begun"), "B sees it", 25)
    joined = video(b)["t"]
    rep = {"shader": SHADER, "B came in at": joined, "apart ms after B came": [], "apart ms steady": []}
    assert joined > 6, f"B landed at the running moment: {rep}"

    def apart():
        x, y = video(a), video(b)
        assert x["ready"] >= 3 and y["ready"] >= 3 and max(x["t"], y["t"]) < 60, (x, y)
        return round(((x["t"] - x["at"]) - (y["t"] - y["at"])) * 1000)
    for _ in range(8):
        a.page.wait_for_timeout(700)
        rep["apart ms after B came"].append(apart())
    runs(a), runs(b)
    while video(a)["t"] < SAFE - 3 and len(rep["apart ms steady"]) < 24:
        a.page.wait_for_timeout(350)
        rep["apart ms steady"].append(apart())
    runs(a, 1), runs(b, 1)
    pic(a, f"two-{TAG}-A"), pic(b, f"two-{TAG}-B")
    # everybody back to the start; then B's line hangs for 5 s: A must not notice, B must catch up
    again(qol, c, n, a, b)
    a0 = video(a)
    frame(b).evaluate("() => { const v = document.querySelector('video'), p = v.play.bind(v); v.play = () => Promise.resolve(); v.pause(); setTimeout(() => { delete v.play; p(); }, 5000); }")
    a.page.wait_for_timeout(4500)
    a1, b1 = video(a), video(b)
    rep["A slipped while B hung ms"] = round(((a1["t"] - a0["t"]) - (a1["at"] - a0["at"])) * 1000)
    rep["B was behind ms"] = round((a1["t"] - b1["t"]) * 1000)
    back = []
    while video(a)["t"] < SAFE - 3 and len(back) < 30:
        a.page.wait_for_timeout(700)
        x, y = video(a), video(b)
        back.append(round(((x["t"] - x["at"]) - (y["t"] - y["at"])) * 1000))
    rep["apart ms after the hang"] = back
    runs(a, 1), runs(b, 1)
    print("TVTWO", json.dumps(rep), flush=True)
    (OUT / f"two-{TAG}.json").write_text(json.dumps(rep, indent=1))
    assert len(rep["apart ms steady"]) >= 10 and max(map(abs, rep["apart ms steady"])) < 500, rep
    assert abs(rep["A slipped while B hung ms"]) < 300 and rep["B was behind ms"] > 3000, rep
    assert max(map(abs, back[-5:])) < 500, rep


def test_reloads_and_a_film_youtube_holds_back(qol, room):
    """Owner's second check, 2026-12-29: starting again after a reload was shaky. A few real reloads, far apart, one click each: how long
    until the film moves, and what the TV says meanwhile. Then a moment YouTube gives no automated browser (after 60 s): it sends no film
    and error 5 after about 19 s, which must read as YouTube being slow, never as "tap", and must not turn the sound off."""
    a, b, c = room
    build(qol, a)
    n = film_on(qol, a)
    rep = {"reloads": []}

    def watch(sec, until_begun=True):
        t, whys = time.time(), []
        while time.time() - t < sec:
            p = player(b)
            w = [tv(b).get("why", ""), p.get("needsTap", False), p.get("state"), p.get("error")]
            if not whys or whys[-1][1:] != w:
                whys.append([round(time.time() - t, 1), *w])
            if until_begun and p.get("begun"):
                return round(time.time() - t, 1), whys
            b.page.wait_for_timeout(100)
        return None, whys
    for i in range(4):
        b.page.wait_for_timeout(20000)
        b.page.reload()
        b.g.in_world = False
        b.g.wait_until(lambda: b.g.in_world, "back in the world", 90000)
        b.page.wait_for_timeout(1500)
        c.act(n, SEEK, 0)
        stand(b, 5, 2)
        b.page.mouse.click(*b._pos)
        rep["reloads"].append(watch(30))
    c.act(n, SEEK, 150_000)
    b.page.wait_for_timeout(300)
    b.page.reload()
    b.g.in_world = False
    b.g.wait_until(lambda: b.g.in_world, "back in the world", 90000)
    b.page.wait_for_timeout(1500)
    stand(b, 5, 2)
    b.page.mouse.click(*b._pos)
    rep["held back"] = watch(24)
    print("TVSTART", json.dumps(rep), flush=True)
    assert all(s is not None for s, _ in rep["reloads"]), rep
    assert rep["held back"][0] is None, f"YouTube gave the film after all, this proves nothing: {rep}"
    assert not any(t or "tap" in w for _, l in [*rep["reloads"], rep["held back"]] for _, w, t, *_ in l), rep
    assert any("slow" in w for _, w, *_ in rep["held back"][1]), rep


FPS = """(s) => new Promise(r => { const d = []; let l = performance.now(), e = l + s * 1000; const f = t => { const n = performance.now(); d.push(n - l); l = n;
    n < e ? requestAnimationFrame(f) : (d.sort((x, y) => x - y), r({ms: d.reduce((x, y) => x + y, 0) / d.length, p50: d[d.length >> 1], p99: d[Math.floor(d.length * 0.99)], n: d.length})); }; requestAnimationFrame(f); })"""


def test_cost_of_every_size(qol, room):
    """Frame time with the video running against the same dark TV, one after the other, three times, at every size."""
    a, b, c = room
    load, out = [round(os.getloadavg()[0], 1)], {}
    for tier, back in ((0, 5), (1, 6), (2, 7), (3, 8), (4, 13)):
        qol.con.test("reset", "tvs")
        qol.scene.clear_area(X, Z, r=16)
        build(qol, a, tier)
        n = film_on(qol, a)
        out[tier] = {"dark": [], "playing": [], "dropped": []}
        for _ in range(3):
            for mode in ("dark", "playing"):
                qol.scene.set(X, GROUND, Z + 1, "air" if mode == "dark" else "redstone_block")
                stand(a, back)
                a.page.keyboard.press("1")                      # (a minute without a key and the game idles at 30 fps)
                if mode == "playing":
                    wait(a, lambda: player(a).get("begun"), "it plays again", 20)
                    again(qol, c, n, a)
                    v0 = video(a)
                else:
                    wait(a, lambda: frame(a) is None, "dark")
                    a.page.wait_for_timeout(1500)
                r = a.page.evaluate(FPS, 8)
                if mode == "playing":
                    v1 = video(a)
                    assert 7 < v1["t"] - v0["t"] < 10 and v1["frames"] - v0["frames"] > 100 and v1["t"] < 60, f"it ran all the while: {v0} {v1}"
                    out[tier]["dropped"].append([v1["dropped"] - v0["dropped"], v1["frames"] - v0["frames"], v1["w"]])
                assert r["ms"] < 30, f"the game idles, this is no measurement: {r}"
                out[tier][mode].append({k: round(v, 2) for k, v in r.items()})
        pic(a, f"cost-{TAG}-{tier}")
    load.append(round(os.getloadavg()[0], 1))
    mid = {t: {m: sorted(x["ms"] for x in o[m])[1] for m in ("dark", "playing")} for t, o in out.items()}
    rep = {"shader": SHADER, "uncap": os.environ.get("SMP_UNCAP"), "load": load, "median ms": mid, "all": out}
    print("TVCOST", json.dumps(rep), flush=True)
    (OUT / f"cost-{TAG}.json").write_text(json.dumps(rep, indent=1))
