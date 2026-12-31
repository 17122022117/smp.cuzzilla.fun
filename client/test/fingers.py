"""Real multi-touch for the browser tests, through the DevTools protocol (Playwright's touchscreen only taps)."""
from contextlib import contextmanager

HOLD = """on => { if (!window.__hold) { const raf = window.requestAnimationFrame, held = []; let hold = false;
    window.requestAnimationFrame = f => hold ? held.push(f) : raf.call(window, f);
    window.__hold = on => { hold = on; if (!on) { held.splice(0).forEach(f => raf.call(window, f)); } }; }
  window.__hold(on); }"""


@contextmanager
def between_two_frames(page):
    """The game's next frame waits until this ends: what fingers do meanwhile lies between two frames, as on a slow phone."""
    page.evaluate(HOLD, True)
    try:
        yield
    finally:
        page.evaluate(HOLD, False)


class Finger:
    """Several fingers at once; each one is put down, moved and lifted on its own.

    A touchEnd LIFTS the points it names (none = the whole hand); measured in Chromium 2026-12-26. The older helpers sent
    the fingers that stay down instead, which lifted those and left the "lifted" one on the glass; a touchMove that
    leaves a finger out lifts nothing.
    """

    def __init__(self, g):
        self.page = getattr(g, "page", g)                     # a Game or a bare Playwright page
        self.cdp = self.page.context.new_cdp_session(self.page)
        self.down = {}

    def _send(self, kind, fingers=None):
        pts = [{"x": x, "y": y, "id": i} for i, (x, y) in (self.down if fingers is None else fingers).items()]
        self.cdp.send("Input.dispatchTouchEvent", {"type": kind, "touchPoints": pts})

    def start(self, i, x, y):
        self.down[i] = (x, y)
        self._send("touchStart")

    def move(self, i, x, y, steps=8, ms=200):
        self.move_all({i: (x, y)}, steps, ms)

    def move_all(self, to, steps=8, ms=200):
        """Move several fingers in the same events: {finger: (x, y)}."""
        at = {i: self.down[i] for i in to}
        for k in range(1, steps + 1):
            for i, (x, y) in to.items():
                x0, y0 = at[i]
                self.down[i] = (x0 + (x - x0) * k / steps, y0 + (y - y0) * k / steps)
            self._send("touchMove")
            if ms:
                self.page.wait_for_timeout(ms // steps)

    def end(self, i):
        """Lift this finger; the others stay down."""
        self._send("touchEnd", {i: self.down.pop(i)})

    def tap(self, x, y, ms=60):
        self.start(9, x, y)
        self.page.wait_for_timeout(ms)
        self.end(9)
        self.page.wait_for_timeout(250)

    def hold(self, x, y, ms):
        self.start(8, x, y)
        self.page.wait_for_timeout(ms)
        self.end(8)
        self.page.wait_for_timeout(250)
