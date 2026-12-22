"""The pack-sound cache is bounded by bytes (SmpAudio.BUDGET, 48 MB; phone memory, 2026-12-21). The gun pack's 966
sounds decode to ~285 MB: play far more than the cache holds and measure what the page still keeps alive (decoded
buffers, counted by qol/memhook.js through a FinalizationRegistry after a forced GC). And nothing stays silent: a sound
that was pushed out is decoded again and plays."""
import json
import zipfile
from pathlib import Path

from conftest import SITE, Game
from qol_fixtures import GROUND, PLAYERS, VIEW, Driver

HOOK = (Path(__file__).parent / "memhook.js").read_text()
STARTS = """(() => { window.__starts = []; const B = window.AudioBufferSourceNode && window.AudioBufferSourceNode.prototype;
  if (!B) return; const st = B.start;
  B.start = function () { if (this.buffer) window.__starts.push(this.buffer.length * this.buffer.numberOfChannels * 4);
    return st.apply(this, arguments); }; })();"""
NAME = PLAYERS[2][1]
MB = 1 << 20
BUDGET = 48 * MB                 # SmpAudio.BUDGET
VANILLA = 32 * MB                # upstream's own cache for vanilla sounds (WebAudio)


def pack_sounds() -> list[tuple[str, int]]:
    """(sound event, ogg bytes) of the gun pack, biggest files first (the long reloads and inspects)."""
    z = zipfile.ZipFile(SITE / "smp-packs" / "resourcepacks" / "smp-guns.zip")
    sizes = {i.filename: i.file_size for i in z.infolist()}
    out = []
    for event, d in json.loads(z.read("assets/smpguns/sounds.json")).items():
        name = d["sounds"][0]["name"] if isinstance(d["sounds"][0], dict) else d["sounds"][0]
        out.append((event, sizes.get("assets/smpguns/sounds/" + name.split(":", 1)[1] + ".ogg", 0)))
    return sorted(out, key=lambda x: -x[1])


def test_the_sound_cache_stays_under_its_budget_and_evicted_sounds_play_again(qol):
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]})
    ctx.add_init_script("try { localStorage.setItem('smp.voice', JSON.stringify({mode: 'off'})) } catch (e) {}")
    ctx.add_init_script(HOOK)
    ctx.add_init_script(STARTS)
    qol.forget(NAME)
    try:
        ctx.add_cookies([qol.stack.cookie(next(u for u, n in PLAYERS if n == NAME))])
        page = ctx.new_page()
        cdp = ctx.new_cdp_session(page)
        cdp.send("HeapProfiler.enable")
        g = Game(page, qol.stack.base).open()
        g.wait_until(lambda: g.in_world, f"{NAME} in the world", 300000)
        page.wait_for_timeout(3000)
        qol.scene.tp(NAME, 900, GROUND, 900)
        d = Driver(g, NAME, qol.con)
        d.grab()                                              # a gesture: the audio context runs

        def mem():
            cdp.send("HeapProfiler.collectGarbage")
            page.wait_for_timeout(500)
            cdp.send("HeapProfiler.collectGarbage")
            page.wait_for_timeout(500)
            return page.evaluate("() => window.__smpMemRead()")

        def play(event):
            qol.con.run(f"playsound smpguns:{event} master {NAME} 900 {GROUND} 900 1 1")   # at the player's feet

        sounds = pack_sounds()[:260]                          # the 260 longest: far more than 48 MB decoded
        first = sounds[0][0]
        base = mem()
        n0 = page.evaluate("() => window.__starts.length")
        play(first)
        g.wait_until(lambda: page.evaluate("() => window.__smpMemRead().audioAll") > base["audioAll"] + MB
                     and page.evaluate("(n) => window.__starts.slice(n).some(b => b > 1048576)", n0), "the first sound plays", 15000)
        first_bytes = max(page.evaluate("(n) => window.__starts.slice(n)", n0))     # a long inspect: megabytes decoded
        peak = 0
        for i, (event, _) in enumerate(sounds[1:]):
            play(event)
            page.wait_for_timeout(120)
            if i % 40 == 39:
                qol.con.run(f"stopsound {NAME}")
                page.wait_for_timeout(1500)
                m = mem()
                peak = max(peak, m["audio"])
                print(f"   after {i + 2} sounds: decoded so far {m['audioAll'] / MB:.0f} MB, alive {m['audio'] / MB:.0f} MB "
                      f"in {m['audioN']} buffers", flush=True)
        qol.con.run(f"stopsound {NAME}")
        page.wait_for_timeout(9000)                           # the longest sound is ~8 s: nothing still playing
        m = mem()
        decoded = m["audioAll"] - base["audioAll"]
        print(f"   end: decoded {decoded / MB:.0f} MB, alive {m['audio'] / MB:.0f} MB in {m['audioN']} buffers "
              f"(alive before: {base['audio'] / MB:.0f} MB)", flush=True)
        assert decoded > 3 * BUDGET, f"the test must go well past the budget: decoded {decoded / MB:.0f} MB"
        slack = 4 * MB                                        # one long sound over (the newest is always kept)
        assert m["audio"] <= BUDGET + VANILLA + slack, f"{m['audio'] / MB:.0f} MB of decoded sound still alive"
        assert max(peak, m["audio"]) <= BUDGET + VANILLA + 16 * MB, f"peak {peak / MB:.0f} MB while sounds were playing"

        # the first sound was pushed out long ago: it is decoded again and plays, at full length
        n, all_before = page.evaluate("() => window.__starts.length"), m["audioAll"]
        play(first)
        g.wait_until(lambda: first_bytes in page.evaluate("(n) => window.__starts.slice(n)", n), "the evicted sound plays again", 15000)
        assert page.evaluate("() => window.__smpMemRead().audioAll") > all_before, "decoded again (it was evicted)"
        errors = [c for c in g.console if "pack sound" in c]
        assert not errors, errors[:5]
    finally:
        ctx.close()
