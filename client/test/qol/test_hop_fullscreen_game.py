"""Switching servers in fullscreen with the real game behind it (owner, 2027-01-01): the smp and the racing server, a real window system, and
no click that the player didn't make (x11/screen.py). The page's own part, every direction: test_hop_fullscreen.py. Needs docker."""
import re
import shutil
import time

import pytest

from conftest import free_port
from qol_fixtures import PLAYERS
from x11.screen import HIGH, Screen

pytestmark = pytest.mark.skipif(not shutil.which("docker"), reason="needs docker")
FRAME = re.compile(r" frame .* screen=(\S+)")
PAUSE = "PauseScreen"


class Player(Screen):
    def __init__(self, qol):
        super().__init__(free_port())
        self.base = qol.stack.base
        c = qol.stack.cookie(PLAYERS[0][0])
        self.cdp("Network.setCookie", name=c["name"], value=c["value"], url=self.base + "/")

    def screen(self):
        """The game's screen ("-": none), once it is in a world."""
        for line in reversed(self.log):
            m = FRAME.search(line)
            if m:
                return m.group(1) if " level=true player=true" in line and " overlay=-" in line else ""
        return ""

    def playing(self, place):
        self.until(lambda: self.js("location.pathname") == f"/{place}/" and self.screen(), f"in the world of {place}", 400)
        time.sleep(4)

    def start(self):
        self.log.clear()
        self.key("ctrl+l")
        self.sh(f"xdotool type --delay 5 '{self.base}/game/'; xdotool key Return")
        self.playing("game")
        self.click()
        self.key("F11")
        self.is_("page", "the smp, F11")

    def hop(self, to):
        self.js("window.__old = 1")
        self.js(f"window.__smpOpen('/{to}/')")
        self.until(lambda: not self.js("window.__old") and self.js("!!window.__smpOpen"), "on the next page", 15)
        self.log.clear()
        self.is_("window", f"to {to}: before the press", stays=0.5)

    def caught(self):
        return self.js("!!document.pointerLockElement")

    def keys_are_ours(self, what):
        """Ctrl+W would close the tab, and everything with it."""
        self.key("ctrl+w")
        time.sleep(1.5)
        assert len(self.tabs()) == 1, f"{what}: Ctrl+W closed the game"
        self.is_("page", f"{what}: after Ctrl+W", stays=0.2)

    def option(self):
        self.js("window.__smpFullscreenLabel = ''; window.__smpHudCmd = 'options video'")
        self.until(lambda: self.js("window.__smpFullscreenLabel || ''"), "Video Settings", 20)
        return self.js("window.__smpFullscreenLabel")


@pytest.fixture(scope="module")
def p(qol):
    qol.park_all()
    qol.stack.start_race()
    p = Player(qol)
    p.start()
    yield p
    p.close()


def test_a_key_while_racing_loads(p):
    p.hop("race")
    p.key("w")
    p.is_("page", "a key while it loads", seconds=2)
    p.playing("race")
    p.is_("page", "racing, in the world")
    p.keys_are_ours("racing")
    assert "ON" in p.option()
    p.key("F11")
    p.is_("window", "one F11 leaves")
    p.until(lambda: "OFF" in p.js("window.__smpFullscreenLabel"), "the option follows")
    p.click()
    p.is_("window", "and a click doesn't bring it back", stays=2)
    p.key("F11")
    p.is_("page", "one F11 enters")


def test_the_first_click_in_the_game_catches_the_mouse_too(p):
    p.hop("game")
    p.playing("game")
    p.is_("window", "loaded, nothing pressed")
    assert p.screen() == "-", p.screen()
    p.click(640, 450)
    p.is_("page", "the first click", seconds=3, stays=2)
    assert p.caught(), "the same click caught the mouse"
    assert p.screen() == "-", f"and no menu came up: {p.screen()}"
    p.keys_are_ours("the smp")
    p.key("Escape")
    p.until(lambda: p.screen() == PAUSE, "the pause menu on Escape")
    p.is_("page", "Escape is the game's")
    p.key("Escape")


@pytest.mark.parametrize("what", ("Done", "Fullscreen"))
def test_the_first_press_on_a_menu_button(p, what):
    """Done closes the menu as ever. And the game's own Fullscreen button: on, not on and off again."""
    to = "race" if what == "Done" else "game"
    p.hop(to)
    p.playing(to)
    p.js("window.__smpHudCmd = 'options video'")
    p.until(lambda: "VideoSettings" in p.screen(), "Video Settings", 20)
    time.sleep(1)
    w, h, css = p.js("(() => { const c = document.getElementById('game_frame'); return [c.width, c.height, c.clientHeight]; })()")
    gui = max(k for k in range(1, 9) if k == 1 or w // k >= 320 and h // k >= 240) * css / h
    top = HIGH - p.js("innerHeight")
    # (Done by its right end: the page's "hardware acceleration is off" card covers the rest in this browser)
    p.click(int(640 + 149 * gui), int(top + css - 16 * gui)) if what == "Done" else p.click(int(640 + 80 * gui), int(top + 66 * gui))
    p.is_("page", f"{what}: fullscreen is back", seconds=3, stays=2)
    if what == "Done":
        p.until(lambda: "VideoSettings" not in p.screen(), "the menu closed")
    else:
        assert "ON" in p.js("window.__smpFullscreenLabel")


def test_f11_as_the_first_press_in_the_game(p):
    p.hop("race")
    p.playing("race")
    p.key("F11")
    p.is_("page", "F11, once: not in and out again", stays=2.5)
    assert "ON" in p.option()
    p.key("F11")
    p.is_("window", "F11, twice")
