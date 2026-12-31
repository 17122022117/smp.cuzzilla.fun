"""Sound for whoever only uses a controller (client/smp-sound.js): it starts at the first controller button when the browser
allows it, and one short note says what to press when it doesn't.

A button of a real controller can't be pressed here. What the browsers make of one is known from their source: Chromium
(navigator_gamepad.cc) and Firefox (GamepadManager.cpp) count it as "the user did something", the HTML standard doesn't list
it. So the stubbed button comes over the browser's debug channel, which says with every call whether it counts
(userGesture). page.evaluate must not be used before the check: Playwright marks each of its calls as a user's action.
"""
import time
from pathlib import Path

import pytest

SCRIPT = (Path(__file__).parents[1] / "smp-sound.js").read_text()
# the game's own way to start (WebAudio.armGesture), without the game
PAGE = """<!doctype html><title>sound</title><body><script>
let ctx = null; window.__minecraftAudio = () => ({state: ctx ? ctx.state : 'deferred'});
const f = () => { if (!ctx) ctx = new AudioContext(); if (ctx.state !== 'running') ctx.resume(); };
for (const e of ['mousedown', 'keydown', 'touchstart', 'pointerdown', 'smpsound']) document.addEventListener(e, f, true);
</script><script>%s</script>""" % SCRIPT


class Ear:
    """Asks the page without counting as the player's action, unless told to."""

    def __init__(self, page):
        self.page, self.cdp = page, page.context.new_cdp_session(page)

    def ask(self, js, counts=False):
        r = self.cdp.send("Runtime.evaluate", {"expression": js, "userGesture": counts, "returnByValue": True})
        assert "exceptionDetails" not in r, r
        return r["result"].get("value")

    def state(self):
        return self.ask("window.__minecraftAudio().state")

    def note(self):
        return self.ask("(document.getElementById('smp-sound-note') || {}).textContent || ''")

    def untouched(self):
        assert self.ask("navigator.userActivation.hasBeenActive") is False, "nobody did anything on this page yet"
        assert self.ask("(() => { const c = new AudioContext(), s = c.state; c.close(); return s; })()") == "suspended"

    def until(self, what, cond, timeout=5.0):
        end = time.time() + timeout
        while time.time() < end:
            if cond():
                return
            self.page.wait_for_timeout(100)
        raise AssertionError(f"{what}: state {self.state()!r}, note {self.note()!r}")


@pytest.fixture
def ear(browser):
    ctx = browser.new_context()
    page = ctx.new_page()
    page.route("http://sound.test/", lambda r: r.fulfill(body=PAGE, content_type="text/html"))
    page.goto("http://sound.test/")
    page.bring_to_front()
    yield Ear(page)
    ctx.close()


def press(ear, counts, seconds=1.6, wanted="true"):
    """The game asks every frame while the button is down; says whether the note was ever there."""
    seen, end = False, time.time() + seconds
    while time.time() < end:
        ear.ask(f"window.__smpSound.button({wanted})", counts)
        seen = seen or bool(ear.note())
        ear.page.wait_for_timeout(50)
    return seen


def test_this_browser_keeps_sound_back_like_a_players(ear):
    ear.untouched()
    ear.page.wait_for_timeout(1500)
    assert ear.ask("(() => { window.t = new AudioContext(); return 0; })()") == 0
    ear.page.wait_for_timeout(700)
    assert ear.ask("window.t.state") == "suspended", "started with a flag that lets sound play by itself?"


def test_a_controller_alone_starts_the_sound(ear):
    ear.untouched()
    assert not press(ear, True), "no note when it works"
    assert ear.state() == "running"
    assert ear.ask("window.__smpSound.button(true)") is True


def test_a_refusal_shows_one_note_until_a_key(ear):
    ear.untouched()
    assert press(ear, False), "the note says what to do"
    assert ear.note() == "press any key or click once for sound"
    assert ear.state() == "deferred", "nothing piles up in an output that stands still"
    ear.page.keyboard.press("w")
    ear.until("sound runs and the note is gone", lambda: ear.state() == "running" and not ear.note())
    assert not press(ear, False), "never again"


def test_the_note_goes_by_itself_and_comes_once(ear):
    assert press(ear, False)
    ear.until("gone after 12 s", lambda: not ear.note(), 14)
    assert not press(ear, False)
    assert not press(ear, True) and ear.state() == "running", "a later button may still start it"


def test_a_key_first_needs_nothing(ear):
    ear.untouched()
    ear.page.keyboard.press("w")
    ear.until("the key starts it", lambda: ear.state() == "running")
    assert not press(ear, False)


def test_no_note_for_someone_who_turned_the_volume_off(ear):
    assert not press(ear, False, wanted="false")
