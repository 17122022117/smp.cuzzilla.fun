"""Lockdown suite, part B: real flows against a local stack (discord stub → gateway → Velocity → Paper + limbo).

Slow (boots real servers). Skip with SMP_SKIP_SERVER=1.
"""
import os
import time

import pytest

from conftest import SITE, Game
from test_lockdown import FORBIDDEN, assert_no_forbidden

pytestmark = pytest.mark.skipif(os.environ.get("SMP_SKIP_SERVER") == "1", reason="SMP_SKIP_SERVER=1")


@pytest.fixture(scope="module")
def stack():
    import stack as stack_mod
    s = stack_mod.Stack(SITE)
    s.start()
    yield s
    s.stop()


@pytest.fixture
def player(browser, stack):
    stack.members.write_text(__import__("stack").PLAYER_ID + "\n")
    ctx = browser.new_context(viewport={"width": 1280, "height": 720})
    ctx.add_cookies([stack.cookie()])
    g = Game(ctx.new_page(), stack.base)
    yield g
    ctx.close()


def paper_saw(stack, needle, since=0, timeout=60):
    stack.procs["paper"].wait_for(needle, timeout=timeout, since=since)


def test_joins_the_smp_directly_with_forced_name(player, stack):
    mark = len(stack.procs["paper"].lines)
    player.open()
    player.wait_until(lambda: player.in_world, "being in the world")
    paper_saw(stack, "smptester joined the game", since=mark)
    assert_no_forbidden(player)
    assert "TitleScreen" not in player.screens


def test_pause_disconnect_lands_on_smp_screen_and_waits(player, stack):
    player.open()
    player.wait_until(lambda: player.in_world, "being in the world")
    player.page.wait_for_timeout(2000)
    player.page.keyboard.press("Escape")
    player.wait_screen(lambda s: s == "PauseScreen", 15000)
    # keyboard navigation: Shift+Tab from no focus selects the last widget (Disconnect), Enter presses it
    player.page.keyboard.press("Shift+Tab")
    player.page.keyboard.press("Enter")
    player.wait_screen(lambda s: s == "SmpScreen", 30000)
    n = len(player.screens)
    player.page.wait_for_timeout(15000)
    later = player.screens[n:]
    assert "ConnectScreen" not in later, f"auto-reconnected after a deliberate disconnect: {later}"
    assert_no_forbidden(player)


def test_leaving_discord_kicks_and_cannot_rejoin(player, stack):
    player.open()
    player.wait_until(lambda: player.in_world, "being in the world")
    stack.members.write_text("")  # left the Discord server
    player.wait_until(lambda: not player.in_world and "SmpScreen" in player.screens[-3:], "revocation kick", 60000)
    # Reconnect is refused by the gateway; whatever retries happen, never a forbidden screen and never in-world
    player.page.keyboard.press("Tab")
    player.page.keyboard.press("Enter")  # Reconnect
    player.page.wait_for_timeout(15000)
    assert not player.in_world
    assert_no_forbidden(player)


def test_proxy_down_then_back_auto_reconnects(player, stack):
    stack.procs["velocity"].stop("end")
    try:
        player.open()
        player.wait_screen(lambda s: s == "SmpScreen")  # can't reach server → auto-retry countdown
        assert not player.in_world
    finally:
        stack.start_velocity()
    player.wait_until(lambda: player.in_world, "automatic reconnect after the proxy came back", 120000)
    assert_no_forbidden(player)


def test_backend_stop_moves_player_to_limbo_not_menus(player, stack):
    player.open()
    player.wait_until(lambda: player.in_world, "being in the world")
    mark = len(player.screens)
    stack.procs["paper"].stop("stop", timeout=120)
    try:
        player.page.wait_for_timeout(15000)
        # Velocity fails over to NanoLimbo: still "in a world" (the limbo), or on SmpScreen; never a vanilla menu
        assert_no_forbidden(player)
        assert player.in_world or "SmpScreen" in player.screens[mark:]
        assert any("smptester" in l and "limbo" in l for l in stack.procs["velocity"].lines), "failed over to limbo"
    finally:
        since = len(stack.procs["velocity"].lines)
        stack.start_paper()
    # smp-return pulls the player back by itself once the smp answers pings again (no page refresh)
    stack.procs["velocity"].wait_for("smp-return: smptester is back on smp", timeout=60, since=since)
    player.wait_until(lambda: player.in_world, "back in the world", 30000)
    assert_no_forbidden(player)


def test_uploaded_skin_is_loaded_by_the_client(player, stack):
    import struct
    import sys
    import urllib.request
    import zlib
    sys.path.insert(0, str(stack_dir()))
    from smpgate import mcproto

    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    raw = b"".join(b"\x00" + b"\x20\x60\xc0\xff" * 64 for _ in range(64))
    png = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 64, 64, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))
    c = stack.cookie()
    req = urllib.request.Request(stack.base + "/skin", data=png, method="POST", headers={
        "Cookie": f"{c['name']}={c['value']}", "Origin": stack.base, "X-Skin-Model": "slim", "Content-Type": "image/png"})
    assert urllib.request.urlopen(req).status == 200
    uuid = mcproto.uuid_str(mcproto.offline_uuid("smptester"))
    player.open()
    player.wait_until(lambda: player.in_world, "being in the world")
    player.wait_until(lambda: any("remote skin applied for " + uuid in l for l in player.console),
                      "the client to load the uploaded skin", 60000)
    assert any(u.endswith("/skins/" + uuid.replace("-", "") + ".png") for u in player.requests)


def stack_dir():
    from pathlib import Path
    return Path(__file__).resolve().parents[2] / "gateway"
