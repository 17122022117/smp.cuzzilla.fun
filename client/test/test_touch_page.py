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


def test_back_to_the_smp_at_the_site_root_switches_in_the_same_tab_on_a_phone(phone, server):
    """The side servers' "back to the smp" link is the site root (smp-polish side-server-links): it's the game too, so
    a phone switches in place instead of offering the "open" button (owner 12-22)."""
    booted(phone)
    n = len(phone.page.context.pages)
    phone.js("(u) => window.__smpOpen(u)", server + "/")
    phone.page.wait_for_url("**/game/**", timeout=10000)
    assert phone.js("() => !document.getElementById('smp-open')")
    assert len(phone.page.context.pages) == n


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


def test_on_a_touchscreen_laptop_the_mouse_click_that_hides_the_controls_reaches_the_game(browser, server):
    """Review CIN-22: the first mouse click after a touch hid the controls but never got to the game."""
    ctx = browser.new_context(viewport={"width": 1280, "height": 720}, has_touch=True)
    # a touchscreen laptop: touch AND a fine pointer (headless Chromium with touch reports only a coarse one)
    ctx.add_init_script("""(() => { const mm = window.matchMedia.bind(window);
        window.matchMedia = (q) => /any-pointer:\\s*fine/.test(q) ? { matches: true, media: q, addEventListener() {}, removeEventListener() {} } : mm(q); })();""")
    try:
        g = Game(ctx.new_page(), server)
        g.open()
        # booted (the splash gone) and the controls on: the touch layer is what's under the pointer
        under = "() => { const e = document.elementFromPoint(640, 360); return !!(e && e.closest('#smp-touch.st-on')); }"
        g.wait_until(lambda: g.js(under) or g.page.touchscreen.tap(640, 360) or False, "the touch controls after a tap", 240000)
        # reaching the game = a pointerdown or mousedown on its canvas (headless touch emulation sends no mousedown
        # after a real one; the forwarded first click is a mousedown)
        g.js("""() => { window.__gm = 0; const c = document.getElementById('game_frame');
            c.addEventListener('mousedown', (e) => { if (!e.isTrusted) window.__gm++; });
            c.addEventListener('pointerdown', () => window.__gm++); }""")
        g.page.mouse.click(640, 360)
        assert not g.js("() => !!document.querySelector('#smp-touch.st-on')"), "the mouse didn't hide the touch controls"
        assert g.js("() => window.__gm") == 1, "the click never reached the game"
        g.page.mouse.click(640, 360)                     # later clicks go straight to it, once each
        assert g.js("() => window.__gm") == 2
    finally:
        ctx.close()


def test_the_touch_and_voice_bridges_cannot_be_swapped_from_the_console(phone):
    """Review CIN-15: the game polls these every frame; a pasted script must not replace them."""
    booted(phone)
    assert phone.js("""() => { const t = window.__smpTouch, v = window.__smpVoice;
        try { window.__smpTouch = {state() {}}; } catch (e) {}
        try { window.__smpVoice = {pose() {}}; } catch (e) {}
        try { window.__smpVoice.pose = () => {}; } catch (e) {}
        try { delete window.__smpTouch; } catch (e) {}
        return window.__smpTouch === t && window.__smpVoice === v && Object.isFrozen(v) && !!t.state; }""")


def test_a_desktop_without_touch_has_no_touch_bridge_to_fill_in(browser, server):
    ctx = browser.new_context()
    g = Game(ctx.new_page(), server)
    g.open()
    ok = g.js("""() => { try { window.__smpTouch = {state() { return 1; }}; } catch (e) {}
        return window.__smpTouch === null; }""")
    ctx.close()
    assert ok
