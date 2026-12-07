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
