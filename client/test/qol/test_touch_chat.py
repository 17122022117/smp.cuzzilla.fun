"""Chat on a touch screen (owner's iPhone, 2026-12-07): the iOS keyboard covered the game's chat line and the keyboard
button was unreliable. While chat is open, the touch layer's text field is a visible bar at the top (smp-guard.js
section 8): typing shows there, and Enter sends through the game.

Its own touch-emulated browser for smpthird (only test_afk_sleep, which runs earlier, also uses that player: a new tab
replaces the old session).
"""
import time

import pytest

from qol_fixtures import PLAYERS, VIEW, chat_lines

NAME = "smpthird"


@pytest.fixture
def phone(qol):
    from conftest import Game
    uid = next(u for u, n in PLAYERS if n == NAME)
    qol.forget(NAME)                                       # its desktop browser: this phone takes the session
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}, is_mobile=True, has_touch=True)
    ctx.add_cookies([qol.stack.cookie(uid)])
    ctx.add_init_script("try { localStorage.setItem('smp.voice', JSON.stringify({mode: 'vad'})) } catch (e) {}")
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{NAME} in the world")
    g.page.wait_for_timeout(2000)
    g.page.touchscreen.tap(VIEW[0] / 2, VIEW[1] / 2)           # the touch layer shows on the first touch
    g.wait_until(lambda: g.js("() => !!document.querySelector('.tc-field')"), "the touch layer", 10000)
    yield g
    ctx.close()


def bar(g):
    return g.js("""() => { const f = document.querySelector('.tc-field'), r = f.getBoundingClientRect();
        return {on: f.classList.contains('smp-chatbar'), top: r.top, w: r.width, h: r.height,
                opacity: getComputedStyle(f).opacity}; }""")


def test_open_chat_shows_a_visible_bar_at_the_top_and_typing_there_sends(qol, phone):
    assert not bar(phone)["on"]                              # nothing over the world while playing
    phone.page.keyboard.press("t")
    phone.wait_screen(lambda s: s == "ChatScreen", 8000)
    phone.wait_until(lambda: bar(phone)["on"], "the chat bar", 3000)
    b = bar(phone)
    assert b["top"] < 60 and b["w"] > 200 and b["h"] >= 30 and float(b["opacity"]) == 1.0, b

    n = len(phone.console)
    msg = f"touchbar {int(time.time()) % 100000}"
    phone.page.tap(".tc-field")                              # a tap on the bar itself focuses it
    assert phone.js("() => document.activeElement === document.querySelector('.tc-field')")
    phone.page.keyboard.type(msg)                            # into the field (input events → the game)
    assert phone.js("() => document.querySelector('.tc-field').value") == msg
    phone.page.keyboard.press("Enter")
    phone.wait_until(lambda: any(msg in line for line in chat_lines(phone, n)), "the message in chat", 8000)
    phone.wait_until(lambda: not bar(phone)["on"], "the bar to go away after sending", 3000)


def test_command_suggestions_show_above_the_keyboard_and_a_tap_applies_one(qol, phone):
    """Owner 2026-12-13 (iPhone): the game's tab-complete list sits under the iOS keyboard. Ours shows under the chat
    bar at the top, and a tap puts the suggestion into the line. (Commands every player has: /msg, player names.)"""
    chips = lambda: phone.js("() => [...document.querySelectorAll('#smp-touch .st-sug')].map(b => b.textContent)")
    phone.page.keyboard.press("t")
    phone.wait_screen(lambda s: s == "ChatScreen", 8000)
    phone.wait_until(lambda: bar(phone)["on"], "the chat bar", 3000)
    phone.page.tap(".tc-field")
    phone.page.keyboard.type("/ms")
    phone.wait_until(lambda: chips() == ["msg"], f"the msg suggestion: {phone.js('() => window.__smpSuggest')}", 5000)
    box = phone.js("() => { const r = document.querySelector('#smp-touch .st-suggest').getBoundingClientRect(); return [r.top, r.bottom]; }")
    assert box[1] < bar(phone)["top"] + 200, f"suggestions near the top, above the keyboard: {box}"
    r = phone.js("() => { const r = document.querySelector('#smp-touch .st-sug').getBoundingClientRect(); return [r.x + r.width / 2, r.y + r.height / 2]; }")
    phone.page.touchscreen.tap(r[0], r[1])
    phone.wait_until(lambda: (phone.js("() => window.__smpSuggest || ''") or "").startswith('{"t":"/msg"'),
                     "the game's line is /msg", 5000)
    assert phone.js("() => document.querySelector('.tc-field').value") == "/msg"
    assert phone.js("() => document.activeElement === document.querySelector('.tc-field')"), "the keyboard stays up"
    phone.page.keyboard.type(" ")
    phone.wait_until(lambda: NAME in chips(), f"player names for the next argument: {chips()}", 5000)
    for _ in range(2):                    # vanilla: the first Esc hides the game's own suggestion list, the next one closes
        phone.page.keyboard.press("Escape")
        phone.page.wait_for_timeout(400)
        if not bar(phone)["on"]:
            break
    phone.wait_until(lambda: not bar(phone)["on"], "chat closed", 3000)


def test_the_keyboard_button_refocuses_a_field_focused_without_a_tap(qol, phone):
    phone.page.keyboard.press("t")
    phone.wait_screen(lambda s: s == "ChatScreen", 8000)
    # upstream focuses on pointerup (no iOS keyboard): our touchend must blur + focus again, not no-op
    calls = phone.js("""() => { const kb = document.querySelector('.tc-kb'), f = document.querySelector('.tc-field');
        f.focus(); let n = 0; f.addEventListener('focus', () => n++, {once: true});
        const t = new Touch({identifier: 2, target: kb, clientX: 5, clientY: 5});
        kb.dispatchEvent(new TouchEvent('touchend', {bubbles: true, cancelable: true, changedTouches: [t], touches: []}));
        return [n, document.activeElement === f]; }""")
    assert calls == [1, True], calls
    phone.page.keyboard.press("Escape")


def test_a_server_link_on_a_phone_offers_the_open_button(qol, phone):
    """The real path (owner: links did nothing on iPhone): Pause → Server Links → the map → Yes. On a touch screen the
    page must offer its own "open" button (a real tap may open a tab; the game loop's window.open is lost)."""
    phone.js("() => { window.__opened = 0; window.open = () => { window.__opened++; return {}; }; }")
    phone.page.keyboard.press("Escape")
    phone.wait_screen(lambda s: s == "PauseScreen", 10000)
    n = len(phone.screens)
    for _ in range(4):                                      # from the end: Disconnect, World Options, Options, Links
        phone.page.keyboard.press("Shift+Tab")
        phone.page.wait_for_timeout(150)
    phone.page.keyboard.press("Enter")
    phone.wait_until(lambda: len(phone.screens) > n and phone.screens[-1] not in ("PauseScreen", "-"), "server links", 10000)
    phone.page.wait_for_timeout(500)
    phone.page.keyboard.press("Tab")
    phone.page.keyboard.press("Enter")
    phone.wait_screen(lambda s: s == "ConfirmLinkScreen", 10000)
    phone.page.wait_for_timeout(500)
    phone.page.keyboard.press("Enter")                      # Yes
    phone.wait_until(lambda: phone.js("() => !!document.querySelector('#smp-open a')"), "the open button", 5000)
    href = phone.js("() => document.querySelector('#smp-open a').getAttribute('href')")
    assert href == "https://play.smp.cuzzilla.fun:8443/map/", href
    assert phone.js("() => window.__opened") == 0
    for _ in range(3):
        if phone.screens[-1] == "-":
            break
        phone.page.keyboard.press("Escape")
        phone.page.wait_for_timeout(400)


def test_a_tap_in_the_world_places_a_block(qol, phone):
    """Owner (iPhone): "right clicking doesn't work anymore". A short tap on Use places; nothing of ours may swallow
    it (ghost-click filter, chat bar, links)."""
    from qol_fixtures import GROUND
    x, z = 384, 0
    qol.scene.clear_area(x, z, r=4)
    qol.con.run(f"gamemode survival {NAME}")
    qol.con.run(f"item replace entity {NAME} weapon.mainhand with stone 8")
    # stand at (x, z), look down at the floor block in front: the stone goes on top of it
    import math
    fx, fy, fz = x + 0.5, GROUND, z + 0.5
    dx, dy, dz = 0.0, (GROUND - 1 + 1.0) - (fy + 1.62), 2.0
    yaw = -math.degrees(math.atan2(dx, dz))
    pitch = -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
    qol.con.run(f"tp {NAME} {fx} {fy} {fz} {yaw:.3f} {pitch:.3f}")
    phone.page.wait_for_timeout(800)
    use = phone.js("() => { const r = document.querySelector('.st-use').getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2]; }")
    phone.page.touchscreen.tap(*use)                       # screen taps are look-only by default: the Use button
    phone.page.wait_for_timeout(800)
    assert qol.con.block(x, GROUND, z + 2)["type"] == "stone", qol.con.block(x, GROUND, z + 2)


def test_escape_in_the_chat_bar_still_closes_chat(qol, phone):
    """Review fix: only text keys stay in the bar; Escape / Tab / arrows reach the game (iPad hardware keyboard)."""
    phone.page.keyboard.press("t")
    phone.wait_screen(lambda s: s == "ChatScreen", 8000)
    phone.wait_until(lambda: bar(phone)["on"], "the chat bar", 3000)
    phone.page.tap(".tc-field")
    phone.page.keyboard.type("not sent")
    n = len(phone.screens)
    phone.page.keyboard.press("Escape")
    phone.wait_until(lambda: "-" in phone.screens[n:], "chat to close", 5000)
