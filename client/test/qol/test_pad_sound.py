"""Sound for whoever only uses a controller, in the real game (the page script alone: ../test_pad_sound.py, which also says how
a stubbed button counts as the player's action or doesn't)."""
import os
import time

import pytest

from conftest import Game
from qol.test_gamepad import A, STUB
from qol_fixtures import PLAYERS, cap_frames
from test_pad_sound import Ear


@pytest.fixture
def fresh(qol):
    """A player's page, booted into the world without one key, click or call that counts as one."""
    uid, name = PLAYERS[1]
    qol.forget(name)
    ctx = cap_frames(qol.browser.new_context(viewport={"width": 1280, "height": 720}))
    ctx.add_cookies([qol.stack.cookie(uid)])
    page = ctx.new_page()
    page.add_init_script(f"({STUB})()")
    g = Game(page, qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, "in the world", 240000)
    page.bring_to_front()
    page.wait_for_timeout(1500)
    ear = Ear(page)
    ear.untouched()
    assert ear.state() == "deferred"
    yield ear, name
    ctx.close()


def hold(ear, counts, seconds=1.6):
    """The A button down for a while; says whether the note was ever there."""
    ear.ask(f"window.__pad.buttons[{A}] = 1", counts)
    seen, end = False, time.time() + seconds
    while time.time() < end:
        seen = seen or bool(ear.note())
        ear.page.wait_for_timeout(50)
    ear.ask(f"window.__pad.buttons[{A}] = 0")
    return seen


def plays(qol, ear, name):
    """The next sound of the game is really started."""
    had = ear.ask("window.__minecraftAudio().plays")
    qol.con.run(f"execute at {name} run playsound minecraft:block.note_block.harp master {name}")
    ear.until("a sound of the game plays", lambda: ear.ask("window.__minecraftAudio().plays") > had, 8)


def test_in_the_game_a_controller_alone_has_sound(qol, fresh):
    ear, name = fresh
    assert not hold(ear, True), "no note"
    ear.until("running", lambda: ear.state() == "running")
    assert ear.ask("window.__smpFxCtx && window.__smpFxCtx.state") == "running", "the guns' sounds too"
    plays(qol, ear, name)


def test_in_the_game_a_refusal_shows_the_note_until_a_key(qol, fresh):
    ear, name = fresh
    assert hold(ear, False), "the note says what to do"
    ear.page.screenshot(path=os.environ["SMP_NOTE_PNG"]) if os.environ.get("SMP_NOTE_PNG") else None
    assert ear.state() == "deferred"
    ear.page.keyboard.press("w")
    ear.until("sound runs, the note is gone", lambda: ear.state() == "running" and not ear.note())
    plays(qol, ear, name)


def test_in_the_game_a_key_first(qol, fresh):
    ear, name = fresh
    ear.page.keyboard.press("w")
    ear.until("the key starts it", lambda: ear.state() == "running")
    assert not hold(ear, False), "and the controller afterwards shows no note"
    plays(qol, ear, name)
