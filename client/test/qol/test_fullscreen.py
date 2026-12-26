"""Fullscreen, the Ctrl-sprint tip and "Install app" (owner 2026-12-26; overlay SmpFullscreen, smp-guard.js sections 12 and 13).

F11 toggles fullscreen everywhere in the game and Video Settings names the key; the first Ctrl press in a window says why
fullscreen matters (Ctrl+W closes the tab), once per visit, three times ever, never after fullscreen was used; the
installed app keeps those keys by itself; the browser finds nothing missing to install the game, behind the login wall
and the production CSP too."""
import json
import os
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

import pytest

from conftest import Game, free_port
from qol_fixtures import PLAYERS, VIEW

ME = PLAYERS[0][1]
TIP = "smp.ctrl-tip"


def to_world(p):
    """Close whatever the CLIENT shows (close_any_screen only knows screens the server opened)."""
    for _ in range(5):
        if not p.g.screens or p.g.screens[-1] == "-":
            return
        p.close_screen()


@pytest.fixture
def me(qol):
    p = qol.player(ME)
    to_world(p)
    leave(p)
    p.g.js("(k) => localStorage.removeItem(k)", TIP)
    yield p
    leave(p)
    to_world(p)
    p.g.js("(k) => localStorage.setItem(k, 'done')", TIP)            # no tip over the next test's pictures


def full(p) -> bool:
    return p.g.js("() => !!document.fullscreenElement")


def leave(p):
    if full(p):
        p.g.js("() => document.exitFullscreen()")
        p.g.wait_until(lambda: not full(p), "out of fullscreen", 5000)
        p.page.wait_for_timeout(300)


def f11(p, want, where):
    p.page.keyboard.press("F11")
    p.g.wait_until(lambda: full(p) == want, f"{where}: F11 makes fullscreen {want}", 5000)
    p.page.wait_for_timeout(500)
    assert full(p) == want, f"{where}: it flipped back"


def test_f11_toggles_fullscreen_in_the_world_menus_and_chat(me):
    me.grab()
    f11(me, True, "world")
    f11(me, False, "world")
    me.open_screen(lambda: me.key("e"), name="InventoryScreen")
    f11(me, True, "inventory")
    f11(me, False, "inventory")
    me.close_screen()
    me.grab()
    me.open_screen(lambda: me.key("t"), name="ChatScreen")
    f11(me, True, "chat")
    f11(me, False, "chat")
    me.close_screen()
    me.grab()
    f11(me, True, "world")
    me.g.js("() => document.exitFullscreen()")                      # the browser's way out (holding Esc)
    me.g.wait_until(lambda: not full(me), "left by the browser", 5000)
    me.page.wait_for_timeout(500)
    f11(me, True, "after the browser's exit, one press")
    f11(me, False, "after the browser's exit")


def test_the_fullscreen_button_names_the_bound_key_and_follows(me):
    me.g.js("() => { window.__smpHudCmd = 'options video' }")
    label = lambda: me.g.js("() => window.__smpFullscreenLabel || ''")
    me.g.wait_until(lambda: label() == "Fullscreen: OFF (F11)", "the button's text", 8000)
    f11(me, True, "Video Settings")
    me.g.wait_until(lambda: label() == "Fullscreen: ON (F11)", "the button follows", 5000)
    f11(me, False, "Video Settings")
    me.g.wait_until(lambda: label() == "Fullscreen: OFF (F11)", "the button follows", 5000)
