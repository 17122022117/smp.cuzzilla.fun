"""The limiter at the end of all game sound (client/smp-limiter.js), rendered sample by sample in the browser: loud sounds at
once never leave above 1.0, a single one comes out untouched 1 ms later. In the game: qol/test_sound_limiter.py."""
import http.server
import threading
from pathlib import Path

import pytest

CLIENT = Path(__file__).parents[1]
RATE = 48000
# n sounds at the same moment, each a noisy decaying 440 Hz hit with this peak; what goes in and what comes out
RENDER = """async ([n, peak, secs, start, rate]) => {
  const mix = async (limited) => {
    const c = new OfflineAudioContext(2, secs * rate, rate), b = c.createBuffer(1, 0.6 * rate, rate), d = b.getChannelData(0);
    let seed = 7, m = 0; for (let i = 0; i < d.length; i++) { seed = seed * 16807 % 2147483647;
      d[i] = (Math.sin(i * 2 * Math.PI * 440 / rate) + 0.3 * (seed / 1073741823.5 - 1)) * Math.exp(-i / rate * 8); m = Math.max(m, Math.abs(d[i])); }
    for (let i = 0; i < d.length; i++) d[i] *= peak / m;
    let out = c.destination;
    if (limited) { await c.audioWorklet.addModule('/smp-limiter.js');
      out = new AudioWorkletNode(c, 'smp-limiter', {outputChannelCount: [2], channelCount: 2, channelCountMode: 'explicit'}); out.connect(c.destination); }
    for (let i = 0; i < n; i++) { const s = c.createBufferSource(); s.buffer = b; s.connect(out); s.start(start); }
    const t = performance.now(), r = (await c.startRendering()).getChannelData(0);
    return [r, performance.now() - t]; };
  const [a] = await mix(false), [b] = await mix(true), L = Math.round(rate * 0.001), top = x => x.reduce((m, v) => Math.max(m, Math.abs(v)), 0);
  let diff = 0; for (let i = L; i < b.length; i++) diff = Math.max(diff, Math.abs(b[i] - a[i - L]));
  // the gain over time, read where the sound is loud enough to tell
  const gain = []; for (let i = L; i < b.length; i++) if (Math.abs(a[i - L]) > 0.02) gain.push([(i - L) / rate - start, b[i] / a[i - L]]);
  let jump = 0; for (let i = 1; i < gain.length; i++) if (gain[i][0] - gain[i - 1][0] < 1.5 / rate) jump = Math.max(jump, Math.abs(gain[i][1] - gain[i - 1][1]));
  return {in: top(a), out: top(b), diff, low: gain.reduce((m, g) => Math.min(m, g[1]), 1), jump,
          back: (gain.filter(g => g[1] < 0.9).pop() || [0])[0]}; }"""


class Files(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        js = self.path == "/smp-limiter.js"
        body = (CLIENT / "smp-limiter.js").read_bytes() if js else b"<!doctype html>"
        self.send_response(200)
        self.send_header("Content-Type", "text/javascript" if js else "text/html")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *a):
        pass


@pytest.fixture
def page(browser):
    # a real server: the browser fetches a worklet's script itself, page.route never sees it (and worklets need localhost or https)
    httpd = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Files)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    ctx = browser.new_context()
    p = ctx.new_page()
    p.goto(f"http://127.0.0.1:{httpd.server_port}/")
    yield p
    ctx.close()
    httpd.shutdown()
    httpd.server_close()


@pytest.mark.parametrize("rate", [44100, 48000])
@pytest.mark.parametrize("peak", [0.1, 0.74, 0.98])
def test_a_single_sound_comes_out_exactly_as_it_went_in(page, peak, rate):
    r = page.evaluate(RENDER, [1, peak, 1, 0.1, rate])
    print(f"one sound of {peak} at {rate}: {r}")
    assert abs(r["in"] - peak) < 1e-6
    assert r["diff"] == 0, "every sample the same, 1 ms later"


@pytest.mark.parametrize("n", [1, 3, 8, 30])
def test_loud_sounds_at_once_never_pass_one(page, n):
    r = page.evaluate(RENDER, [n, 1.0, 2, 0.1, RATE])
    print(f"{n} loud sounds at once: {r}")
    assert abs(r["in"] - n) < 1e-3, "really that loud before"
    assert 0.9 < r["out"] <= 0.9851, r
    assert r["jump"] < 0.03, "the gain moves in small steps: no click"


def test_the_gain_comes_back_soon(page):
    r = page.evaluate(RENDER, [3, 1.0, 2, 0.1, RATE])
    assert r["low"] < 0.4 and r["back"] < 0.6, r


def test_what_it_costs(page):
    """Milliseconds of computing for one second of sound: it runs on the browser's sound thread."""
    r = page.evaluate("""async () => { const go = async (kind) => { const c = new OfflineAudioContext(2, 60 * 48000, 48000);
        let out = c.destination; if (kind) { await c.audioWorklet.addModule('/smp-limiter.js');
          out = new AudioWorkletNode(c, 'smp-limiter', {outputChannelCount: [2], channelCount: 2, channelCountMode: 'explicit'}); out.connect(c.destination); }
        for (let i = 0; i < 3; i++) { const o = c.createOscillator(); o.frequency.value = 200 + 90 * i; o.connect(out); o.start(); }
        const t = performance.now(); await c.startRendering(); return (performance.now() - t) / 60; };
      await go(true); return [await go(false), await go(true)]; }""")
    print(f"computing for one second of loud sound: {r[0]:.2f} ms without, {r[1]:.2f} ms with the limiter")
    assert r[1] - r[0] < 10, r


def test_silence_stays_silence_and_nothing_is_not_a_number(page):
    r = page.evaluate("""async () => { const c = new OfflineAudioContext(2, 48000, 48000);
        await c.audioWorklet.addModule('/smp-limiter.js'); const n = new AudioWorkletNode(c, 'smp-limiter', {outputChannelCount: [2]}); n.connect(c.destination);
        return (await c.startRendering()).getChannelData(1).every(v => v === 0); }""")
    assert r is True
