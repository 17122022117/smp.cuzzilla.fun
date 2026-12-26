"""Fullscreen, the Ctrl-sprint tip and "Install app" (owner 2026-12-26; overlay SmpFullscreen, smp-guard.js sections 12 and 13).

F11 toggles fullscreen everywhere in the game and Video Settings names the key; the first Ctrl press in a window says why
fullscreen matters (Ctrl+W closes the tab), once per visit, three times ever, never after fullscreen was used; in the
installed app too (Ctrl+W closes that as well); the browser finds nothing missing to install the game, behind the login wall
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


# ---------------------------------------------------------------------------------------------- the Ctrl tip

def ctrl(p):
    p.g.js("() => { window.__smpTipShown = null }")
    p.grab()
    p.page.keyboard.press("Control", delay=120)
    p.page.wait_for_timeout(700)
    return p.g.js("() => window.__smpTipShown")


def visit(qol, count=None):
    """A new visit (the page loads again) with the counter as given."""
    p = qol.player(ME)
    p.g.js("([k, v]) => v === null ? localStorage.removeItem(k) : localStorage.setItem(k, v)", [TIP, count])
    p.g.in_world = False
    p.g.open()
    p.g.wait_until(lambda: p.g.in_world, "in the world again", 240000)
    p.page.wait_for_timeout(1500)
    return p


def test_ctrl_in_a_window_names_the_fullscreen_key_before_w(qol, me):
    p = visit(qol)
    p.open_screen(lambda: (p.grab(), p.key("e")), name="InventoryScreen")
    p.page.keyboard.press("Control", delay=120)                    # in a menu: nobody is sprinting
    p.page.wait_for_timeout(500)
    assert p.g.js("() => window.__smpTipShown || null") is None
    p.close_screen()
    said = ctrl(p)
    assert said and "F11" in said and "ctrl+w" in said, said
    p.page.wait_for_timeout(600)
    p.screenshot("ctrl-tip")
    assert p.g.js("(k) => localStorage.getItem(k)", TIP) == "1"
    assert ctrl(p) is None, "twice in one visit"


def test_the_installed_app_gets_the_tip_too(qol, me):
    """Ctrl+W closes the installed app's window too, whatever the page prevents (tried in Chromium, 2026-12-26)."""
    p = visit(qol)
    p.g.js("""() => { const real = window.matchMedia.bind(window);
        window.matchMedia = q => q === '(display-mode: standalone)' ? { matches: true, media: q } : real(q); }""")
    said = ctrl(p)
    assert said and "F11" in said, said


def test_ctrl_tip_three_times_ever_and_never_after_fullscreen(qol, me):
    assert ctrl(visit(qol, "2")), "the third visit still says it"
    assert ctrl(visit(qol, "3")) is None, "a fourth time"
    p = visit(qol)
    p.grab()
    f11(p, True, "world")
    f11(p, False, "world")
    assert ctrl(p) is None, "said although they used fullscreen"
    assert p.g.js("(k) => localStorage.getItem(k)", TIP) == "done"


def test_ctrl_tip_needs_ctrl_as_the_sprint_key(qol, me):
    p = visit(qol)
    key = "mc:/options.txt"
    was = p.g.js("(k) => localStorage.getItem(k)", key)
    try:
        p.g.js("""(k) => { const t = localStorage.getItem(k).split('\\n').filter(l => !l.startsWith('key_key.sprint:'));
            localStorage.setItem('smp.sprint-key', 'own'); window.__opts = t.concat('key_key.sprint:key.keyboard.x').join('\\n');
            addEventListener('pagehide', () => localStorage.setItem(k, window.__opts)); }""", key)
        p = visit(qol)
        assert ctrl(p) is None, "their sprint key is X"
    finally:
        p.g.js("""([k, v]) => { localStorage.setItem('smp.sprint-key', 'key.keyboard.left.control');
            addEventListener('pagehide', () => { localStorage.setItem(k, v); localStorage.removeItem('smp.sprint-key'); }); }""", [key, was])
        visit(qol, "done")


def test_ctrl_shortcuts_stay_in_the_game_while_the_mouse_is_captured(me):
    """Sprinting (Ctrl) with S or D held must not open "save page" or a bookmark; with a menu open the browser keeps them."""
    me.g.js("""() => { window.__kept = {}; window.addEventListener('keydown', e => {
        if (e.ctrlKey && e.code.startsWith('Key')) { setTimeout(() => { window.__kept[e.code] = e.defaultPrevented; }, 0); } }); }""")
    me.grab()
    me.page.keyboard.press("Control+s")
    me.page.wait_for_timeout(300)
    assert me.g.js("() => window.__kept.KeyS") is True
    me.open_screen(lambda: me.key("e"), name="InventoryScreen")
    me.page.keyboard.press("Control+g")
    me.page.wait_for_timeout(300)
    assert me.g.js("() => window.__kept.KeyG") is False


# ---------------------------------------------------------------------------------------------- install

def test_install_button_only_while_the_browser_offers_it(me):
    """The offer is the browser's own event; here a stand-in, so its prompt() can be counted."""
    me.g.js("""() => { window.__asked = 0; const e = new Event('beforeinstallprompt');
        e.prompt = () => { window.__asked++; return Promise.resolve({outcome: 'accepted'}); }; window.dispatchEvent(e); }""")
    assert me.g.js("() => window.__smpInstall.ready()")
    me.g.js("() => { window.__smpHudCmd = 'options smp' }")
    me.page.wait_for_timeout(900)
    me.screenshot("smp-settings-install")
    _, _, w, h = me.gui()
    # the hub with six rows (SmpVoiceScreen.Hub.init): the fifth is Install app
    credit = 21
    step = max(21, min(24, (h - 54 - credit) // 6))
    top = max(28, min(h // 2 - 58, h - 32 - 5 * step - credit))
    me.click(me.gui_xy(w // 2, top + 4 * step + 10))
    me.g.wait_until(lambda: me.g.js("() => window.__asked") == 1, "the browser's own install dialog asked for", 4000)
    me.page.wait_for_timeout(400)
    assert not me.g.js("() => window.__smpInstall.ready()"), "one offer works once"
    me.screenshot("smp-settings-installed")
    me.click(me.gui_xy(w // 2, top + 4 * step + 10))                # gone: nothing there asks again
    me.page.wait_for_timeout(300)
    assert me.g.js("() => window.__asked") == 1


def test_the_browser_finds_nothing_missing_behind_the_login_wall(qol):
    """Page.getInstallabilityErrors on a copy that serves nothing without a session, with the production CSP."""
    port = free_port()
    wall = subprocess.Popen([sys.executable, str(Path(__file__).parents[1] / "devserver.py"), str(qol.stack.site), str(port),
                             "--gateway", f"http://127.0.0.1:{qol.stack.ports['gateway']}"], env={**os.environ, "SMP_DEV_AUTH": "1"})
    base = f"http://127.0.0.1:{port}"
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]})
    try:
        for _ in range(50):
            try:
                urllib.request.urlopen(base + "/__denied", timeout=2)
                break
            except OSError:
                time.sleep(0.2)
        ctx.add_cookies([qol.stack.cookie(PLAYERS[1][0])])
        page = ctx.new_page()
        page.goto(base + "/game/")
        page.wait_for_timeout(3000)
        assert page.evaluate("() => !!window.__smpInstall"), page.url
        cdp = ctx.new_cdp_session(page)
        got = cdp.send("Page.getAppManifest")
        assert got["errors"] == [] and json.loads(got["data"])["start_url"] == "/game/", got
        # headless has no install UI: "in-incognito" is about this test's private window, not about the site
        missing = [e["errorId"] for e in cdp.send("Page.getInstallabilityErrors")["installabilityErrors"]]
        assert [m for m in missing if m != "in-incognito"] == [], missing
        assert json.loads(urllib.request.urlopen(base + "/__denied").read()) == [], "asked for without the session"
        assert page.evaluate("async () => (await navigator.serviceWorker.getRegistrations()).length") == 0
    finally:
        ctx.close()
        wall.terminate()
        wall.wait()
