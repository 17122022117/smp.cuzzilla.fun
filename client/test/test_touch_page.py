"""Phone page fixes (owner's iPhone test, 2026-12-07): no page zoom, and the chat keyboard can open.

iOS gesture rules can't be emulated here; this checks what our layer controls: touch-action on the page, the hidden
text field kept on-screen, and the field focused inside the touchend of the keyboard button.
"""
import pytest

from conftest import Game


@pytest.fixture
def phone(browser, server):
    ctx = browser.new_context(viewport={"width": 844, "height": 390}, device_scale_factor=3, is_mobile=True, has_touch=True)
    g = Game(ctx.new_page(), server)
    yield g
    ctx.close()


def test_the_page_cannot_zoom_and_the_keyboard_field_is_on_screen(phone):
    phone.open()
    phone.wait_until(lambda: phone.js("() => !!document.querySelector('.tc-field')") or phone.page.touchscreen.tap(422, 200)
                     or False, "the touch layer", 240000)
    assert phone.js("() => getComputedStyle(document.documentElement).touchAction") == "none"
    assert phone.js("() => getComputedStyle(document.body).touchAction") == "none"
    r = phone.js("() => { const b = document.querySelector('.tc-field').getBoundingClientRect(); return [b.left, b.top]; }")
    assert r[0] >= 0 and r[1] >= 0, r                    # iOS won't open a keyboard for a field at -9999 px


def test_a_tap_on_the_keyboard_button_focuses_the_field_in_the_tap(phone):
    phone.open()
    phone.wait_until(lambda: phone.js("() => !!document.querySelector('.tc-kb')") or phone.page.touchscreen.tap(422, 200)
                     or False, "the touch layer", 240000)
    # the touchend listener alone (no pointerup handler, no timer) must focus it
    focused = phone.js("""() => { const kb = document.querySelector('.tc-kb'), f = document.querySelector('.tc-field');
        f.blur();
        const t = new Touch({identifier: 1, target: kb, clientX: 5, clientY: 5});
        kb.dispatchEvent(new TouchEvent('touchend', {bubbles: true, cancelable: true, changedTouches: [t], touches: []}));
        return document.activeElement === f; }""")
    assert focused


def booted(phone):
    phone.open()
    phone.wait_until(lambda: phone.js("() => !!document.querySelector('.tc-field')") or phone.page.touchscreen.tap(422, 200)
                     or False, "the touch layer", 240000)


def test_a_link_on_a_phone_is_a_button_to_tap(phone):
    booted(phone)
    shown = phone.js("""() => { window.__opened = 0; window.open = () => { window.__opened++; return {}; };
        window.__smpOpen('https://play.smp.cuzzilla.fun:8443/map/');    // a phone doesn't even try window.open
        const box = document.getElementById('smp-open'), a = box && box.querySelector('a');
        return a ? [a.getAttribute('href'), a.target, a.rel, getComputedStyle(box).position] : null; }""")
    assert shown == ["https://play.smp.cuzzilla.fun:8443/map/", "_blank", "noopener noreferrer", "fixed"], shown
    assert phone.js("() => window.__smpOpen('javascript:alert(1)')") is False      # only http(s)
    assert phone.js("() => window.__opened") == 0


def test_game_pages_switch_in_the_same_tab_on_a_phone(phone, server):
    booted(phone)
    phone.js("(u) => window.__smpOpen(u)", server + "/kitpvp/")
    phone.page.wait_for_url("**/kitpvp/", timeout=10000)


def test_a_ghost_mouse_click_right_after_a_tap_is_dropped(phone):
    booted(phone)
    # counted on the window AFTER our filter (registered later, same phase): a dropped event never gets here, whatever
    # element is under the pointer (the boot splash can still cover the canvas this early)
    phone.js("() => { window.__md = 0; window.addEventListener('mousedown', () => window.__md++, true); }")
    phone.page.touchscreen.tap(600, 200)
    phone.page.mouse.click(600, 200)                        # trusted mouse events right after the tap
    assert phone.js("() => window.__md") == 0
    phone.page.mouse.click(600, 200, button="right")        # iOS: two fingers = a REAL right button (bow): kept
    assert phone.js("() => window.__md") == 1
    phone.page.wait_for_timeout(1000)
    phone.page.mouse.click(600, 200)                        # a real mouse later still works
    assert phone.js("() => window.__md") == 2
