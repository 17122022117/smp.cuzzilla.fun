"""Switching servers in fullscreen (owner, 2027-01-01: "can you make it so switching servers doesnt exit fullscreen"). The browser ends
fullscreen with every page; the first click or key on the next one brings it back (client/smp-guard.js section 14 c).

The built page on every server's address, still loading (the game's file never arrives), on a real window system: x11/screen.py. What the running
game adds is in qol/test_hop_fullscreen_game.py. Needs docker.
"""
import asyncio
import re
import shutil
import time

import pytest
from aiohttp import web

from conftest import SITE, free_port
from devserver import SMP, load_csp
from x11.screen import HIGH, Loop, Screen

pytestmark = pytest.mark.skipif(not shutil.which("docker"), reason="needs docker")
PLACES = ("game", "race", "fps", "kitpvp", "season0", "plots", "brawl")
GAME = re.compile(r"/classes263\.wasm(\.\w+)?$")
LINE = "!!document.getElementById('smp-full')"


class Site:
    """Every game page as nginx serves it, and the waiting page (brand/plots.js) for a server in `away`."""

    def __init__(self, run):
        self.port, self.away = free_port(), set()
        self.base = f"http://127.0.0.1:{self.port}"
        self.csp = load_csp(self.port)
        app = web.Application()
        app.router.add_get("/", self.home)
        app.router.add_get("/brand/plots.js", self.script)
        app.router.add_get("/{place}-status", self.status)
        app.router.add_get("/{place}/{file:.*}", self.game)
        self.runner = web.AppRunner(app, access_log=None)
        run(self.start())

    async def start(self):
        await self.runner.setup()
        await web.TCPSite(self.runner, "127.0.0.1", self.port).start()

    async def script(self, request):
        return web.FileResponse(SMP / "brand" / "plots.js", headers={"Cache-Control": "no-cache"})

    async def home(self, request):                                   # the gateway: a player who is logged in goes on to the game
        raise web.HTTPFound("/game/?server=ws://x/connect&noupdate=1")

    async def status(self, request):
        up = request.match_info["place"] not in self.away
        return web.json_response({"up": up, "seconds": 1, "usual": None, "late": False})

    async def game(self, request):
        place, name = request.match_info["place"], request.match_info["file"]
        if place not in PLACES:
            raise web.HTTPNotFound()
        if not name and place in self.away:
            return web.Response(content_type="text/html", headers={"Referrer-Policy": "same-origin"}, text=f"""<h1>isn't answering</h1>
                <span id="plots-wait" data-place="{place}" data-late="" data-full=""></span>
                <a href="/" style="position:fixed;left:0;top:0;width:200px;height:200px">Back to smp.cuzzilla.fun</a>
                <script src="/brand/plots.js" defer></script>""")
        if GAME.search(request.path):
            await asyncio.sleep(3600)
        f = SITE / (name or "index.html")
        if not f.is_file():
            raise web.HTTPNotFound()
        return web.FileResponse(f, headers={"Content-Security-Policy": self.csp, "Referrer-Policy": "same-origin", "Cache-Control": "no-cache"})


class Player(Screen):
    def __init__(self, site, run):
        super().__init__(free_port(), run)
        self.site = site

    def at(self, place):
        self.until(lambda: self.js("location.pathname") == f"/{place}/" and self.js("document.readyState !== 'loading' && !!window.__smpOpen"),
                   f"at {place}", 15)
        time.sleep(0.5)

    def go(self, place="game", full=True):
        """Typed in, as the first page of a visit, and F11."""
        self.key("F11") if self.full() != "window" else None
        self.key("ctrl+l")
        self.sh(f"xdotool type --delay 5 '{self.site.base}/{place}/'; xdotool key Return")
        self.at(place)
        self.click()
        self.is_("window", f"{place}, typed in", stays=0.5)
        if full:
            self.key("F11")
            self.is_("page", f"{place}, F11", stays=0.3)

    def hop(self, to, lands=None):
        """What a click on a server link runs in the game; the game isn't there, so the page switches by itself after 4 s."""
        self.js(f"window.__smpOpen('/{to}/'.replace('//', '/'))")
        self.js("window.__old = 1")
        self.until(lambda: not self.js("window.__old"), "on the next page", 15)
        if lands != "":
            self.at(lands or to)

    def ready(self):
        """From here on the page believes the game runs."""
        self.js("window.__smpF11 = 'key.keyboard.f11'")

    def line(self):
        return self.js(LINE)


@pytest.fixture(scope="module")
def p():
    run = Loop()
    p = Player(Site(run), run)
    yield p
    p.close()


@pytest.fixture(autouse=True)
def awake(p):
    yield
    p.site.away.clear()


def test_a_page_gets_nothing_here_without_a_press(p):
    """The ground the others stand on: asking changes nothing, and the page doesn't get fullscreen for free."""
    p.go(full=False)
    time.sleep(5.5)                                                  # the click of go() counts for five seconds
    assert p.js("navigator.userActivation.isActive") is False
    assert p.js("document.documentElement.requestFullscreen().then(() => 'yes', () => 'no')") == "no"
    p.click()
    assert p.js("navigator.userActivation.isActive") is True


def test_every_server_gives_fullscreen_back_with_the_first_press(p):
    p.go("game")
    for i, to in enumerate(("race", "fps", "kitpvp", "season0", "plots", "brawl", "")):
        p.hop(to, to or "game")
        p.is_("window", f"to {to or 'the smp'}: before the press", stays=0.3)
        assert p.line(), "the loading screen says how it comes back"
        p.click(500, 400) if i % 2 == 0 else p.key("w")
        p.is_("page", f"to {to or 'the smp'}: {'a click' if i % 2 == 0 else 'a key'}", seconds=2, stays=0.3)
        assert not p.line(), "and the line is gone"


def test_the_waiting_page_hands_it_on(p):
    p.go("game")
    p.site.away.add("plots")
    p.hop("plots", "")
    p.until(lambda: p.js("!!document.getElementById('plots-wait')"), "on the waiting page")
    p.click(600, 500)
    p.is_("window", "waiting", stays=3)
    p.site.away.clear()
    p.at("plots")
    assert p.line()
    p.click(600, 500)
    p.is_("page", "the plots woke up", seconds=2)


def test_back_from_a_server_that_isnt_answering(p):
    p.go("game")
    p.site.away.add("race")
    p.hop("race", "")
    p.until(lambda: p.js("!!document.getElementById('plots-wait')"), "on the waiting page")
    time.sleep(1)
    p.click(100, 250)                                                # the page's own link home
    p.at("game")
    p.key("space")
    p.is_("page", "back on the smp", seconds=2)


def test_switching_on_without_a_press_keeps_it(p):
    """Somebody who only waits: the next page's note is as good as the first one's."""
    p.go("game")
    p.hop("race")
    p.hop("fps")
    p.is_("window", "nothing pressed yet")
    p.click()
    p.is_("page", "two servers later", seconds=2)


def test_a_controllers_button_counts(p):
    if not p.pad:
        pytest.skip("no /dev/uinput")
    p.go("game")
    p.hop("race")
    time.sleep(1)
    p.press_a()
    p.is_("page", "A on the controller", seconds=2)


def test_only_who_was_in_fullscreen_and_only_this_once(p):
    p.go("game", full=False)
    p.hop("race")
    assert not p.line()
    p.click()
    p.is_("window", "came in a window")

    p.key("F11")
    p.is_("page", "F11")
    p.hop("game")
    p.click()
    p.is_("page", "came in fullscreen")
    p.key("F11")
    p.is_("window", "left on purpose")
    p.click()
    p.key("w")
    p.is_("window", "stays left")
    p.hop("fps")
    p.click()
    p.is_("window", "and on the next server too")


def test_a_page_opened_later_is_none_of_it(p):
    p.go("game")
    p.site.away.add("race")
    p.hop("race", "")
    p.until(lambda: p.js("!!document.getElementById('plots-wait')"), "on the waiting page")
    assert p.js("!!sessionStorage.getItem('smp.hop-full')")
    p.go("game", full=False)                                         # (clicks, and looks that it's a window)
    assert not p.line() and p.js("sessionStorage.getItem('smp.hop-full')") is None
    p.key("F11")
    p.is_("page", "F11")
    p.hop("race", "")
    p.until(lambda: p.js("!!document.getElementById('plots-wait')"), "on the waiting page")
    p.js("sessionStorage.setItem('smp.hop-full', Date.now() - 16 * 60000)")
    p.site.away.clear()
    p.at("race")
    assert not p.line()
    p.click()
    p.is_("window", "sixteen minutes later")


def test_escape_and_f11_mean_what_they_always_mean(p):
    p.go("game")
    p.hop("race")
    p.key("Escape")
    p.is_("window", "Escape")
    p.key("F11")
    p.is_("page", "F11, once")
    p.key("F11")
    p.is_("window", "F11, twice")
    p.click()
    p.is_("window", "a click afterwards")


BUTTON = """(() => { window.__did = []; const b = document.createElement('button'); b.id = 'b'; b.textContent = 'b';
    b.style.cssText = 'position:fixed;left:40%%;top:40%%;width:120px;height:60px;z-index:99999'; document.body.appendChild(b);
    b.addEventListener('click', () => window.__did.push('click'));
    b.addEventListener('mousedown', () => { %s }); })()"""


def button(p, does=""):
    """Right where the mouse goes, and smaller than the page grows by: a press that ends after the change would miss it."""
    p.js(BUTTON % does)
    x, y, top = p.js("(() => { const r = document.getElementById('b').getBoundingClientRect(); return [r.left + 60, r.top + 4, outerHeight - innerHeight]; })()")
    return int(x), int(y + top + HIGH - p.js("outerHeight"))


@pytest.mark.parametrize("ready", (False, True), ids=("loading", "running"))
def test_the_press_still_presses_the_button(p, ready):
    p.go("game")
    p.hop("race")
    p.ready() if ready else None
    x, y = button(p)
    p.sh(f"xdotool mousemove {x} {y} mousedown 1 sleep 0.8")
    assert p.full() == "window", "not under a button that is still held"
    p.sh("xdotool mouseup 1")
    p.is_("page", "released", seconds=2)
    assert p.js("window.__did") == ["click"]


def test_the_press_still_catches_the_mouse(p):
    p.go("game")
    p.hop("race")
    p.ready()
    x, y = button(p, "document.getElementById('game_frame').requestPointerLock()")
    p.sh(f"xdotool mousemove {x} {y} mousedown 1 sleep 0.9")         # held, as somebody who starts to dig: the mouse is caught, so nothing waits
    p.is_("page", "held, mouse caught", seconds=2)
    assert p.js("!!document.pointerLockElement"), "and still caught"
    p.sh("xdotool mouseup 1")


def test_the_press_still_opens_a_file_dialog_and_a_tab(p):
    p.go("game")
    p.hop("race")
    p.ready()
    x, y = button(p, "const i = document.createElement('input'); i.type = 'file'; i.accept = 'image/png'; i.click()")
    p.sh(f"xdotool mousemove {x} {y} click 1")
    windows = lambda: p.sh("xdotool search --onlyvisible --name 'Open' || true").split()
    p.until(windows, "a file dialog")
    time.sleep(1)
    assert p.full() == "window" and windows(), "the dialog stays"
    p.key("Escape")
    p.until(lambda: not windows(), "the dialog gone")
    p.js("document.getElementById('b').remove()")
    x, y = button(p, "window.__smpOpen('/brand/plots.js')")
    n = len(p.tabs())
    p.sh(f"xdotool mousemove {x} {y} click 1")
    p.until(lambda: len(p.tabs()) == n + 1, "a new tab")
    p.key("ctrl+w")
    p.until(lambda: len(p.tabs()) == n, "the tab closed")
    time.sleep(1)
    p.js("document.getElementById('b').remove()")
    p.click()
    p.is_("page", "the next press", seconds=2)
