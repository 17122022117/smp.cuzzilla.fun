"""F11 as a player presses it: a key of the window system that the browser sees before the page does (owner, 2026-12-31: "pressing f11 doesnt
trigger the in game fullscreen"). test_fullscreen.py hands its keys to the page directly and can't see any of this.

A Chromium in a container with its own X server and window manager (x11/Dockerfile), the keys and clicks from xdotool, the state read over the
browser's debugging port. Needs docker and is skipped without it; the game is drawn by the processor there. Started like every other test here.
"""
import re
import shutil
import subprocess
import time
import urllib.request
from pathlib import Path

import pytest

from conftest import Game, free_port
from qol_fixtures import PLAYERS

pytestmark = pytest.mark.skipif(not shutil.which("docker"), reason="needs docker")
IMAGE, UID, ME = "smp-x11", PLAYERS[0][0], PLAYERS[0][1]
STATE = """() => ({ page: !!document.fullscreenElement, wide: matchMedia('(display-mode: fullscreen)').matches, high: innerHeight })"""
SCREEN = 800                                       # px, x11/Dockerfile


GAME = re.compile(r"/classes263\.wasm(\?|$)")


class X:
    def __init__(self, qol):
        self.qol, self.port, self.name = qol, free_port(), f"smp-x11-{free_port()}"
        subprocess.run(["docker", "build", "-q", "-t", IMAGE, str(Path(__file__).parents[1] / "x11")], check=True, capture_output=True, timeout=600)
        subprocess.run(["docker", "run", "-d", "--rm", "--init", "--network", "host", "--shm-size", "2g", "--name", self.name, IMAGE], check=True, capture_output=True)
        time.sleep(3)
        self.sh("chromium --no-sandbox --mute-audio --no-first-run --user-data-dir=/tmp/p --enable-unsafe-swiftshader"
                f" --remote-debugging-port={self.port} about:blank >/tmp/chromium.log 2>&1", "-d")
        for _ in range(60):
            try:
                urllib.request.urlopen(f"http://127.0.0.1:{self.port}/json/version", timeout=2)
                break
            except OSError:
                time.sleep(0.5)
        self.browser = qol.browser.browser_type.connect_over_cdp(f"http://127.0.0.1:{self.port}")
        self.ctx = self.browser.contexts[0]
        self.ctx.add_cookies([qol.stack.cookie(UID)])
        self.g = Game(self.ctx.pages[0], qol.stack.base)

    def sh(self, line, *flags):
        return subprocess.run(["docker", "exec", *flags, "-e", "DISPLAY=:9", self.name, "bash", "-c", line], check=True, capture_output=True, text=True, timeout=30).stdout

    def close(self):
        subprocess.run(["docker", "rm", "-f", self.name], capture_output=True)

    # ---- the player's hands
    def key(self, k):
        self.sh(f"xdotool key {k}")

    def click(self, x=12, y=SCREEN - 12):
        """The game's lower left corner: nothing to press there in a menu."""
        self.sh(f"xdotool mousemove {x} {y} click 1")

    # ---- what came of it
    def now(self):
        s = self.g.js(STATE)
        return "page" if s["page"] else "browser" if s["wide"] or s["high"] >= SCREEN else "window"

    def is_(self, want, what, seconds=8, stays=1.5):
        end = time.time() + seconds
        while self.now() != want and time.time() < end:
            self.g.page.wait_for_timeout(100)
        self.g.page.wait_for_timeout(int(stays * 1000))
        got = self.now()
        print(f"F11 {what}: {got}")
        assert got == want, f"{what}: fullscreen is {got}, not {want}"

    def load(self):
        """The game page, still loading: the page's own script runs, the game's first screen isn't there yet."""
        self.g.screens.clear()
        self.g.in_world = False
        self.held = []                                          # the game itself waits until ready(): loading lasts as long as the test needs
        self.g.page.route(GAME, lambda r: self.held.append(r))
        self.g.page.goto(self.qol.stack.base + "/game/", wait_until="domcontentloaded")
        self.g.page.wait_for_timeout(700)
        self.click(640, 500)
        for _ in range(100):
            if self.held:
                break
            self.g.page.wait_for_timeout(100)
        assert self.held and not self.g.screens, f"not loading: {len(self.held)} held, {self.g.screens}"

    def ready(self):
        for r in self.held:
            r.continue_()
        self.g.page.unroute(GAME)
        self.held = []
        self.g.wait_until(lambda: self.g.in_world, "in the world", 400000)
        self.g.page.wait_for_timeout(3000)

    def menu(self):
        """Video Settings: the mouse is free, and the button says what the game thinks."""
        self.g.js("() => { window.__smpHudCmd = 'options video' }")
        self.g.wait_until(lambda: self.label() != "", "Video Settings", 20000)

    def label(self):
        return self.g.js("() => window.__smpFullscreenLabel || ''")

    def says(self, want):
        self.g.wait_until(lambda: want in self.label(), f"the button says {want}, not {self.label()}", 6000)


@pytest.fixture(scope="module")
def x(qol):
    qol.park_all()
    x = X(qol)
    yield x
    x.close()


@pytest.fixture(autouse=True)
def a_window(x):
    yield
    for _ in range(3):                                          # the next test begins in a window, however this one ended
        if x.now() == "window":
            break
        x.key("F11")
        x.g.page.wait_for_timeout(1500)


def test_f11_with_the_game_ready(x):
    x.load()
    x.ready()
    x.menu()
    for want in ("page", "window", "page", "window"):
        x.key("F11")
        x.is_(want, f"ready, to {want}")
        x.says("ON" if want == "page" else "OFF")


def test_f11_while_the_game_loads_is_the_pages_own(x):
    x.load()
    x.key("F11")
    x.is_("page", "loading", seconds=1, stays=0.3)              # (the old client got there too, once the game ran)
    assert not x.g.screens, f"that was not while loading: {x.g.screens}"
    x.key("F11")
    x.is_("window", "loading, again", seconds=1, stays=0.3)
    x.key("F11")
    x.is_("page", "loading, third", seconds=1, stays=0.3)
    assert not x.g.in_world, "that was not while loading"
    x.ready()
    x.is_("page", "loaded")
    x.menu()
    x.says("ON")
    x.key("F11")
    x.is_("window", "one press leaves it")
    x.says("OFF")
    x.key("F11")
    x.is_("page", "and one goes back")


def test_f11_with_the_focus_in_the_address_bar(x):
    x.load()
    x.ready()
    x.menu()
    for turn in ("first", "second"):                            # each time the browser goes there it is taken once
        x.key("ctrl+l")
        x.g.page.wait_for_timeout(500)
        x.key("F11")
        x.is_("browser", f"{turn}: address bar", stays=0.5)
        x.click()
        x.is_("page", f"{turn}: a click in the game")
        x.says("ON")
        x.key("F11")
        x.is_("browser", f"{turn}: left")
        x.says("OFF")
        x.click()
        x.is_("browser", f"{turn}: a click doesn't throw them back in", stays=2.5)
        x.key("F11")
        x.is_("window", f"{turn}: out of the browser's too")


def test_a_reload_in_fullscreen_leaves_no_dead_key(x):
    """The option is saved as on: the game goes back to fullscreen by itself, if the browser lets it (it asks for a click shortly
    before). Either way the option says what is, and one press changes it. (Not a fault of the client before the F11 fix: a guard.)"""
    x.load()
    x.ready()
    x.menu()
    x.key("F11")
    x.is_("page", "before the reload")
    x.load()
    x.ready()
    x.menu()
    got = x.now()
    assert got in ("page", "window"), got
    x.says("ON" if got == "page" else "OFF")
    x.key("F11")
    x.is_("window" if got == "page" else "page", f"after the reload ({got}), one press")


def test_another_fullscreen_key(x):
    """F11 is the page's only while the game loads; then the set key counts."""
    key = "mc:/options.txt"
    x.load()
    x.ready()
    was = x.g.js("k => localStorage.getItem(k)", key)
    try:
        x.g.js("""k => { const t = localStorage.getItem(k).split('\\n').filter(l => !l.startsWith('key_key.fullscreen:'));
            const o = t.concat('key_key.fullscreen:key.keyboard.f10').join('\\n'); addEventListener('pagehide', () => localStorage.setItem(k, o)); }""", key)
        x.load()
        x.key("F11")
        x.is_("page", "loading")
        x.ready()
        x.menu()
        x.key("F11")
        x.is_("page", "F11 is nothing now")
        x.key("F10")
        x.is_("window", "F10 leaves")
        x.key("F10")
        x.is_("page", "F10 enters")
    finally:
        x.g.js("([k, v]) => addEventListener('pagehide', () => localStorage.setItem(k, v))", [key, was])
        x.g.page.goto("about:blank")
