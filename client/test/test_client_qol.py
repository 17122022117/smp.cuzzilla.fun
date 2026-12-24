"""Package E (docs/QOL2-PLAN.md): client QoL that needs no server — forced V-Sync, sprint on Ctrl like vanilla, no
leave-page prompt outside the world, the fullscreen keyboard lock (the last two are upstream webcraft features, guarded
here against upstream bumps). In-world parts live in test_server_flows.py."""
import pytest

from conftest import Game

OPTIONS_KEY = "mc:/options.txt"   # webcraft keeps small files in localStorage as "mc:<path>"


def options(g: Game, timeout_ms=30000) -> dict:
    """/options.txt as a dict, once the game has saved it."""
    text = None

    def saved():
        nonlocal text
        text = g.js("(k) => localStorage.getItem(k)", OPTIONS_KEY)
        return bool(text)
    g.wait_until(saved, "options.txt saved", timeout_ms)
    return dict(l.split(":", 1) for l in text.splitlines() if ":" in l)


def boot(ctx, base) -> Game:
    g = Game(ctx.new_page(), base).open()
    g.wait_booted()
    g.page.wait_for_timeout(5000)
    return g


def test_fresh_browser_gets_vsync_and_sprint_on_ctrl(shared_context):
    ctx, base = shared_context
    g = boot(ctx, base)
    o = options(g)
    assert o.get("enableVsync") == "true", o.get("enableVsync")
    # Ctrl like vanilla (owner 12-22): not X (vanilla's Load Hotbar Activator / Improved Transparency), not R (reload)
    assert o.get("key_key.sprint") == "key.keyboard.left.control", o.get("key_key.sprint")
    assert int(o.get("maxFps", "120")) >= 60
    assert g.js("() => localStorage.getItem('smp.sprint-key')") == "key.keyboard.left.control"


def with_options(ctx, base, g, changes: dict, marks: dict) -> Game:
    """The same browser again, with these options and localStorage marks already there."""
    o = options(g)
    o.update(changes)
    text = "".join(f"{k}:{v}\n" for k, v in o.items())
    g.page.close()   # first, so the running game can't write its own copy back over ours
    probe = ctx.new_page()
    probe.goto(base + "/")   # same origin, no game: just write the file
    probe.evaluate("([k, t]) => localStorage.setItem(k, t)", [OPTIONS_KEY, text])
    for k, v in marks.items():
        probe.evaluate("([k, v]) => v === null ? localStorage.removeItem(k) : localStorage.setItem(k, v)", [k, v])
    probe.close()
    return boot(ctx, base)


def test_players_on_our_old_r_move_once(shared_context):
    ctx, base = shared_context
    g = with_options(ctx, base, boot(ctx, base), {"key_key.sprint": "key.keyboard.r"},
                     {"smp.sprint-moved": "1", "smp.sprint-key": None})
    g.wait_until(lambda: options(g).get("key_key.sprint") == "key.keyboard.left.control", "moved off R", 20000)
    g = with_options(ctx, base, g, {"key_key.sprint": "key.keyboard.r"}, {})           # set back by hand: theirs
    assert options(g).get("key_key.sprint") == "key.keyboard.r"
    assert g.js("() => localStorage.getItem('smp.sprint-key')") == "own"


def test_players_we_moved_to_x_go_back_to_ctrl_once_and_a_chosen_x_stays(shared_context):
    ctx, base = shared_context
    g = with_options(ctx, base, boot(ctx, base), {"key_key.sprint": "key.keyboard.x"}, {"smp.sprint-key": "key.keyboard.x"})
    g.wait_until(lambda: options(g).get("key_key.sprint") == "key.keyboard.left.control", "moved off X", 20000)
    assert g.js("() => localStorage.getItem('smp.sprint-key')") == "key.keyboard.left.control"
    g = with_options(ctx, base, g, {"key_key.sprint": "key.keyboard.x"}, {})            # set back by hand: theirs
    g.page.wait_for_timeout(3000)
    assert options(g).get("key_key.sprint") == "key.keyboard.x"
    assert g.js("() => localStorage.getItem('smp.sprint-key')") == "own"


def test_sprint_stays_ctrl_in_and_out_of_fullscreen(shared_context):
    ctx, base = shared_context
    g = with_options(ctx, base, boot(ctx, base), {"key_key.sprint": "key.keyboard.left.control"},
                     {"smp.sprint-key": "key.keyboard.left.control"})
    if not g.js("() => !!(navigator.keyboard && navigator.keyboard.lock)"):
        pytest.skip("this browser has no Keyboard Lock API")
    g.js("() => document.addEventListener('mousedown', () => document.documentElement.requestFullscreen(), {once: true})")
    g.page.mouse.click(10, 10)
    g.page.wait_for_timeout(1500)
    assert g.js("() => !!document.fullscreenElement")
    assert options(g).get("key_key.sprint") == "key.keyboard.left.control"
    g.js("() => document.exitFullscreen()")
    g.page.wait_for_timeout(1500)
    assert options(g).get("key_key.sprint") == "key.keyboard.left.control"


def test_vsync_comes_back_but_a_chosen_sprint_key_is_respected(shared_context):
    ctx, base = shared_context
    g1 = boot(ctx, base)
    o = options(g1)
    o.update({"enableVsync": "false", "maxFps": "30", "key_key.sprint": "key.keyboard.left.control"})
    text = "".join(f"{k}:{v}\n" for k, v in o.items())
    g1.page.close()   # first, so the running game can't write its own copy back over ours
    probe = ctx.new_page()
    probe.goto(base + "/")   # same origin, no game: just write the file
    probe.evaluate("([k, t]) => localStorage.setItem(k, t)", [OPTIONS_KEY, text])
    probe.close()

    g2 = boot(ctx, base)
    g2.wait_until(lambda: options(g2).get("enableVsync") == "true", "V-Sync back on", 20000)
    o2 = options(g2)
    assert int(o2.get("maxFps")) >= 60, o2.get("maxFps")
    assert o2.get("key_key.sprint") == "key.keyboard.left.control", "a player's own sprint key was overwritten"


def test_hidden_settings_keep_their_pinned_values(shared_context):
    """Hidden settings (owner 2026-12-23, overlay SmpOptions): a stale or hand-edited options.txt can't bring a bad value
    back. Each is put back at boot and saved."""
    ctx, base = shared_context
    bad = {"maxFps": "30", "inactivityFpsLimit": '"minimized"', "improvedTransparency": "true", "soundCategory_voice": "0.2",
           "narrator": "2", "onlyShowSecureChat": "true", "highContrast": "true",
           "key_key.debug.improvedTransparency": "key.keyboard.x"}
    g = with_options(ctx, base, boot(ctx, base), bad, {})
    want = {"maxFps": "260", "inactivityFpsLimit": '"afk"', "improvedTransparency": "false", "soundCategory_voice": "1.0",
            "narrator": "0", "onlyShowSecureChat": "false", "highContrast": "false",
            "key_key.debug.improvedTransparency": "key.keyboard.unknown"}
    g.wait_until(lambda: all(options(g).get(k) == v for k, v in want.items()),
                 f"pinned values back: { {k: options(g).get(k) for k in want} }", 30000)


def test_no_leave_warning_outside_the_world(game):
    game.open()
    game.wait_booted()
    game.page.mouse.click(640, 360)   # sticky user activation, or browsers never prompt anyway
    game.page.wait_for_timeout(500)
    game.page.reload()
    game.wait_booted()
    assert "beforeunload" not in game.dialogs, game.dialogs


def test_fullscreen_asks_for_the_keyboard_lock(game):
    game.open()
    game.wait_booted()
    if not game.js("() => !!(navigator.keyboard && navigator.keyboard.lock)"):
        pytest.skip("this browser has no Keyboard Lock API")
    # spy on the API (the lock state itself can't be read): fullscreen must lock, leaving it must unlock
    game.js("""() => { const kb = navigator.keyboard, lock = kb.lock.bind(kb), unlock = kb.unlock.bind(kb);
        window.__kb = [];
        kb.lock = (k) => { window.__kb.push('lock'); window.__codes = k === undefined ? null : Array.from(k);
            const p = lock(k); window.__lockResult = 'pending';
            p.then(() => window.__lockResult = 'ok', (e) => window.__lockResult = String(e)); return p; };
        kb.unlock = () => { window.__kb.push('unlock'); return unlock(); };
        document.addEventListener('mousedown', () => document.documentElement.requestFullscreen(), {once: true}); }""")
    game.page.mouse.click(10, 10)
    game.wait_until(lambda: game.js("() => !!document.fullscreenElement"), "fullscreen", 10000)
    game.wait_until(lambda: "lock" in game.js("() => window.__kb"), "a keyboard lock request", 10000)
    # every key but the Windows keys (owner 12-22: "just make it disable the browser hotkeys"), not lock() = every key
    codes = game.js("() => window.__codes")
    assert codes is not None, "lock() without a list takes the Windows key too"
    assert {"KeyW", "KeyT", "KeyN", "ControlLeft", "Tab", "F5", "F11", "Escape", "BrowserBack"} <= set(codes), sorted(codes)
    assert not set(codes) & {"MetaLeft", "MetaRight", "OSLeft", "OSRight"}, "the Windows key stays the system's"
    game.wait_until(lambda: game.js("() => window.__lockResult") == "ok", "Chromium accepting the list", 5000)
    game.js("() => document.exitFullscreen()")
    game.wait_until(lambda: game.js("() => window.__kb.at(-1)") == "unlock", "keyboard unlock", 10000)


def test_software_rendering_gets_the_browser_settings_card(software_browser, server):
    """smp-perf.js (owner 2026-12-09): a browser that renders with SwiftShader = what a player with hardware acceleration
    off gets. The card names the setting + its address with a Copy button; "Don't show again" sticks per browser.
    Automated browsers only get the check when they ask (window.__smpPerfTest), so other tests never see the card."""
    ctx, base = software_browser.new_context(viewport={"width": 1280, "height": 720}), server
    try:
        ctx.add_init_script("window.__smpPerfTest = true;")
        g = Game(ctx.new_page(), base).open()
        g.wait_until(lambda: g.js("() => !!window.__smpPerf && window.__smpPerf.shown()"), "the settings card", 20000)
        found = g.js("() => window.__smpPerf.found().map(f => f.id)")
        assert found == ["gpu-off"] or found[:1] == ["gpu-off"], found
        card = g.page.locator("#smp-perf")
        assert "Hardware acceleration is off" in card.inner_text()
        assert card.locator("code").first.inner_text() == "chrome://settings/system"
        assert not card.locator("[data-issue=fps-cap]").count(), "software rendering explains the rest: one issue only"
        card.get_by_text("Don't show again").click()
        assert not g.js("() => window.__smpPerf.shown()")
        g.page.reload()
        g.page.wait_for_timeout(5000)                                 # the fps sample takes 2 s
        assert not g.js("() => window.__smpPerf.shown()"), "dismissed, but shown again"
    finally:
        ctx.close()


def test_a_phone_gets_phone_advice_and_big_buttons(software_browser, server):
    """Review CIN-20: Android has no chrome://settings/system to open; a phone gets plain advice and 40 px buttons."""
    ctx = software_browser.new_context(viewport={"width": 844, "height": 390}, is_mobile=True, has_touch=True,
                              user_agent="Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) "
                                         "Chrome/131.0.0.0 Mobile Safari/537.36")
    try:
        ctx.add_init_script("window.__smpPerfTest = true;")
        g = Game(ctx.new_page(), server).open()
        g.wait_until(lambda: g.js("() => !!window.__smpPerf && window.__smpPerf.shown()"), "the settings card", 20000)
        card = g.page.locator("#smp-perf")
        assert "graphics chip" in card.inner_text() and card.locator("code").count() == 0, card.inner_text()
        assert "chrome://" not in card.inner_text()
        heights = g.js("() => [...document.querySelectorAll('#smp-perf button')].map(b => b.getBoundingClientRect().height)")
        assert heights and min(heights) >= 40, heights
    finally:
        ctx.close()


def test_a_page_that_died_gets_the_crash_tip_and_live_or_backgrounded_ones_dont(browser, server):
    """smp-crash.js (owner 2026-12-14: the iPhone app crashed on join, Safari said "A problem repeatedly occurred"): a
    game page whose record is still there on the next load (no pagehide), wasn't hidden and doesn't answer = it died.
    Another open tab answers (no tip); a page iOS closed in the background was hidden (no tip)."""
    iphone = ("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) "
              "Version/18.0 Mobile/15E148 Safari/604.1")
    ctx = browser.new_context(viewport={"width": 844, "height": 390}, is_mobile=True, has_touch=True, user_agent=iphone)
    try:
        ctx.add_init_script("window.__smpCrashTest = true;")
        a = Game(ctx.new_page(), server).open()
        a.wait_until(lambda: a.js("() => !!window.__smpCrash"), "the crash check", 20000)
        b = Game(ctx.new_page(), server).open()                   # a second tab while the first runs: no tip
        b.page.wait_for_timeout(2000)
        assert not b.js("() => window.__smpCrash.shown()") and not a.js("() => window.__smpCrash.shown()")
        records = lambda g: g.js("() => Object.keys(localStorage).filter(k => k.startsWith('smp.alive:')).length")  # noqa: E731
        assert records(b) == 2, "both live tabs keep a record"
        # a page iOS closed while it was in the background: hidden, no pagehide
        b.js("() => localStorage.setItem('smp.alive:bg', JSON.stringify({ t: Date.now(), s: Date.now() - 9000, h: true }))")
        b.page.reload()
        b.wait_until(lambda: b.js("() => !!window.__smpCrash"), "the crash check", 20000)
        # the check answers after a 700 ms timer, which a page busy booting the game (and its gun pack) runs late
        b.wait_until(lambda: records(b) == 2, "the backgrounded record is cleaned up", 15000)
        assert not b.js("() => window.__smpCrash.shown()"), "backgrounded is not a crash"
        # a page that died in front of the player: visible, recent, nobody answers for it
        b.js("() => localStorage.setItem('smp.alive:dead', JSON.stringify({ t: Date.now(), s: Date.now() - 9000, h: false }))")
        b.page.reload()
        b.wait_until(lambda: b.js("() => window.__smpCrash && window.__smpCrash.shown()"), "the crash tip", 20000)
        text = b.page.locator("#smp-crash").inner_text()
        assert "closed by itself" in text and "Render Distance" in text and "restart the phone" in text, text
        assert not a.js("() => window.__smpCrash.shown()"), "only the new page says it"
        b.page.locator("#smp-crash button").click()
        assert not b.js("() => window.__smpCrash.shown()")
        b.page.reload()                                           # a normal reload (pagehide): nothing to say
        b.wait_until(lambda: b.js("() => !!window.__smpCrash"), "the crash check", 20000)
        b.page.wait_for_timeout(1500)
        assert not b.js("() => window.__smpCrash.shown()"), "a clean reload is not a crash"
    finally:
        ctx.close()


def test_automated_browsers_never_see_the_card(game):
    game.open()
    game.page.wait_for_timeout(5000)
    assert not game.js("() => window.__smpPerf.shown()")
    assert game.page.locator("#smp-perf").count() == 0
