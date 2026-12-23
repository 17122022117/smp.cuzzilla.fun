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
    mark, chat = len(player.screens), len(player.console)
    stack.procs["paper"].stop("stop", timeout=120)
    try:
        # Velocity fails over to NanoLimbo: still "in a world" (the limbo), or on SmpScreen; never a vanilla menu
        player.wait_until(lambda: any("smptester" in l and "limbo" in l for l in stack.procs["velocity"].lines),
                          "the failover to limbo", 30000)
        player.page.wait_for_timeout(2000)                   # let the client settle on whatever it shows
        assert_no_forbidden(player)
        assert player.in_world or "SmpScreen" in player.screens[mark:]
        assert any("smptester" in l and "limbo" in l for l in stack.procs["velocity"].lines), "failed over to limbo"
        assert_no_kicked_line(player, chat)
    finally:
        since = len(stack.procs["velocity"].lines)
        stack.start_paper()
    # smp-return pulls the player back by itself once the smp answers pings again (no page refresh)
    stack.procs["velocity"].wait_for("smp-return: smptester is back on smp", timeout=60, since=since)
    player.wait_until(lambda: player.in_world, "back in the world", 30000)
    assert_no_forbidden(player)


def _shot(player, name):
    """A picture for a human to look at, when SMP_SHOTS names a folder."""
    if os.environ.get("SMP_SHOTS"):
        player.page.screenshot(path=os.path.join(os.environ["SMP_SHOTS"], name + ".png"))


def _chat(player, since=0):
    return [c.split("[CHAT] ", 1)[1] for c in player.console[since:] if "[CHAT] " in c]


def assert_no_kicked_line(player, since):
    """The waiting room is calm: Velocity's red "You were kicked from smp: ..." redirect line (a friend reads it as
    "I got kicked") is gone; the waiting room's own line says what is going on."""
    chat = _chat(player, since)
    assert not any("kicked" in c.lower() or "internal server" in c.lower() for c in chat), chat
    assert any("restarting" in c for c in chat), f"the waiting room's own line is missing: {chat}"


def _in_limbo(stack, since):
    return any("smptester" in l and "limbo" in l for l in stack.procs["velocity"].lines[since:])


def test_a_crashed_smp_moves_the_player_to_the_waiting_room(player, stack):
    """kill -9 (a crash, the OOM killer, a power cut of the container): Velocity reports "internal server connection
    error" as the kick reason. smp-return took that for a real kick and disconnected everyone; the waiting room exists
    for exactly this. The player waits in the limbo and is pulled back when the smp is up again, without a reload."""
    player.open()
    player.wait_until(lambda: player.in_world, "being in the world")
    player.page.wait_for_timeout(2000)
    mark, since, chat = len(player.screens), len(stack.procs["velocity"].lines), len(player.console)
    stack.procs["paper"].p.kill()
    stack.procs["paper"].p.wait(30)
    try:
        player.wait_until(lambda: _in_limbo(stack, since) or any("was kicked from the smp" in l
                          for l in stack.procs["velocity"].lines[since:]), "Velocity noticing the crash", 30000)
        player.page.wait_for_timeout(3000)
        lines = stack.procs["velocity"].lines[since:]
        assert not any("was kicked from the smp" in l for l in lines), f"a crash was treated as a kick: {lines[-6:]}"
        assert _in_limbo(stack, since), lines[-6:]
        assert player.in_world, f"not in the waiting room: screens {player.screens[mark:]}"
        assert_no_forbidden(player)
        _shot(player, "crash-waiting-room")
        assert_no_kicked_line(player, chat)
    finally:
        since = len(stack.procs["velocity"].lines)
        stack.start_paper()
    stack.procs["velocity"].wait_for("smp-return: smptester is back on smp", timeout=90, since=since)
    player.wait_until(lambda: player.in_world, "back in the world", 30000)
    assert_no_forbidden(player)


def test_a_hung_smp_moves_the_player_to_the_waiting_room_and_back(player, stack):
    """The smp freezes for 40 s (a long GC pause, a disk stall): Velocity's 30 s read timeout fails the player over to
    the waiting room; once the smp answers again they are pulled back. Never a disconnect screen, never a menu."""
    import signal
    player.open()
    player.wait_until(lambda: player.in_world, "being in the world")
    player.page.wait_for_timeout(2000)
    mark, since = len(player.screens), len(stack.procs["velocity"].lines)
    paper = stack.procs["paper"].p
    paper.send_signal(signal.SIGSTOP)
    frozen = time.time()
    try:
        player.wait_until(lambda: _in_limbo(stack, since) or "SmpScreen" in player.screens[mark:],
                          "the failover to the waiting room", 40000)
        assert _in_limbo(stack, since) and "SmpScreen" not in player.screens[mark:], \
            f"dropped instead of the waiting room: screens {player.screens[mark:]}; velocity {stack.procs['velocity'].lines[since:][-6:]}"
        took = time.time() - frozen
        assert took < 25, f"in the waiting room only after {took:.0f} s (Velocity drops the player at 30 s)"
        player.page.wait_for_timeout(1500)
        _shot(player, "hang-waiting-room")
        # the freeze goes on (40 s in all): they stay in the waiting room, nobody is sent back into a frozen server
        mid = len(stack.procs["velocity"].lines)
        player.page.wait_for_timeout(max(0, int((frozen + 40 - time.time()) * 1000)))
        assert player.in_world and "SmpScreen" not in player.screens[mark:], player.screens[mark:]
        assert not any("is back on smp" in l or "smptester -> smp has connected" in l
                       for l in stack.procs["velocity"].lines[mid:]), stack.procs["velocity"].lines[mid:]
    finally:
        back = len(stack.procs["velocity"].lines)
        paper.send_signal(signal.SIGCONT)
    stack.procs["velocity"].wait_for("smp-return: smptester is back on smp", timeout=90, since=back)
    player.wait_until(lambda: player.in_world, "back in the world", 30000)
    assert "SmpScreen" not in player.screens[mark:], player.screens[mark:]
    assert_no_forbidden(player)


def test_an_smp_kick_disconnects_instead_of_the_waiting_room(player, stack):
    """In-game /kick (and /ban) must really remove the player: before, Velocity parked them in limbo and smp-return
    pulled them straight back (a banned player was retried every 15 s forever)."""
    player.open()
    player.wait_until(lambda: player.in_world, "being in the world")
    since = len(stack.procs["velocity"].lines)
    stack.procs["paper"].send("kick smptester griefing test")
    stack.procs["velocity"].wait_for("smp-return: smptester was kicked from the smp", timeout=30, since=since)
    player.page.wait_for_timeout(1000)
    _shot(player, "kicked-1s")
    player.page.wait_for_timeout(7000)
    _shot(player, "kicked-screen")
    assert not any("smptester" in l and "limbo" in l for l in stack.procs["velocity"].lines[since:]), "parked in limbo"
    assert not any("is back on smp" in l for l in stack.procs["velocity"].lines[since:]), "pulled back after a kick"


def test_a_kicked_player_stays_out_until_they_press_reconnect(player, stack):
    """A kick shows its reason on our screen and waits (no automatic rejoin: a kick must mean something); Reconnect on
    that screen is the way back, no need to find the link again."""
    player.open()
    player.wait_until(lambda: player.in_world, "being in the world")
    player.page.wait_for_timeout(3000)
    since = len(stack.procs["velocity"].lines)
    stack.procs["paper"].send("kick smptester griefing test")
    stack.procs["velocity"].wait_for("smp-return: smptester was kicked from the smp", timeout=30, since=since)
    player.page.wait_for_timeout(2000)
    _shot(player, "kicked-screen-waits")
    player.page.wait_for_timeout(10000)
    after = stack.procs["velocity"].lines[since:]
    assert not player.in_world and player.screens[-1] == "SmpScreen", player.screens[-5:]
    assert not any("smptester" in l and "has connected" in l for l in after), f"rejoined by itself after a kick: {after}"
    player.page.keyboard.press("Tab")
    player.page.keyboard.press("Enter")                      # Reconnect
    player.wait_until(lambda: player.in_world, "back in after pressing Reconnect", 60000)
    assert_no_forbidden(player)


def test_a_second_login_start_cannot_kick_someone_else(player, stack):
    """Another member sends handshake + Login Start + a second Login Start naming the victim in ONE WebSocket message.
    The gateway must refuse it, so Velocity/smp-return never see the victim's name from that connection."""
    import asyncio
    import sys
    from pathlib import Path
    import aiohttp
    sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "gateway"))
    from smpgate import mcproto
    from smpgate.db import DB
    import stack as stack_mod

    attacker = "222222222222222222"
    DB(str(stack_mod.STACK / "gateway.db")).login(attacker, "mallory")
    stack.members.write_text(stack_mod.PLAYER_ID + "\n" + attacker + "\n")
    player.open()
    player.wait_until(lambda: player.in_world, "the victim in the world")
    since = len(stack.procs["velocity"].lines)
    c = stack.cookie(attacker)

    async def attack():
        hs = mcproto.frame(mcproto.build_handshake(777, "x", 25565, 2))
        ls = lambda n: mcproto.frame(b"\x00" + mcproto.write_string(n) + b"\x00" * 16)
        async with aiohttp.ClientSession(cookies={c["name"]: c["value"]}) as http:
            async with http.ws_connect(stack.base.replace("http", "ws") + "/connect", origin=stack.base) as ws:
                await ws.send_bytes(hs + ls("x") + ls(stack_mod.PLAYER_NAME))
                msg = await ws.receive(timeout=10)
                return msg.type, msg.data if msg.type == aiohttp.WSMsgType.CLOSE else None
    import concurrent.futures   # Playwright's sync API owns this thread's event loop
    gw_since = len(stack.procs["gateway"].lines)
    with concurrent.futures.ThreadPoolExecutor(1) as ex:
        kind, _ = ex.submit(lambda: asyncio.run(attack())).result(timeout=30)
    assert kind == aiohttp.WSMsgType.CLOSE, kind      # (the dev web proxy doesn't pass the close code through)
    stack.procs["gateway"].wait_for("data after login start", timeout=10, since=gw_since)
    player.page.wait_for_timeout(5000)
    assert player.in_world, "the victim was kicked"
    assert not any("replaced by a new tab" in l for l in stack.procs["velocity"].lines[since:])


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


# ---------------------------------------------------------------- Package E (in the world)
def test_leaving_the_page_in_the_world_asks_first(player):
    player.open()
    player.wait_until(lambda: player.in_world, "being in the world")
    player.page.wait_for_timeout(1500)
    player.page.mouse.click(640, 360)   # user activation (also grabs the mouse)
    player.page.wait_for_timeout(500)
    player.page.reload()
    player.wait_until(lambda: "beforeunload" in player.dialogs, "the leave-page prompt", 10000)


LOCKED = "() => document.pointerLockElement === document.querySelector('canvas')"


def _in_world_and_locked(player):
    player.open()
    player.wait_until(lambda: player.in_world, "being in the world")
    player.page.wait_for_timeout(1500)
    player.page.mouse.click(640, 360)
    player.wait_until(lambda: player.js(LOCKED), "the click grabs the cursor", 5000)


def test_losing_the_lock_in_the_world_opens_the_pause_menu_and_esc_regrabs(player):
    """Chromium/Brave keep the first Esc for themselves (it only drops the lock): the game gets an Esc for it, so the
    pause menu opens at once (port of upstream #8 in apply_smp.py; owner's Brave report 2026-12-09). Closing the menu
    with Esc grabs the cursor again once Esc is up (a re-grab while it's held is cancelled by Chrome)."""
    _in_world_and_locked(player)
    player.page.wait_for_timeout(600)                           # held well past the 300 ms take-back window
    player.js("() => document.__smpBrowserExit()")              # what the browser does with the user's Esc (unstamped)
    player.wait_screen(lambda s: s == "PauseScreen", 5000)
    player.page.wait_for_timeout(700)                           # past the 600 ms grace: a real Esc closes the menu
    player.page.keyboard.press("Escape")
    player.wait_until(lambda: player.screens[-1] == "-", "back in the world", 5000)
    player.wait_until(lambda: player.js(LOCKED), "the cursor is grabbed again after Esc", 5000)
    player.page.wait_for_timeout(800)
    assert player.js(LOCKED) and (not player.screens or player.screens[-1] == "-"), "the menu came back / the lock dropped"


def test_a_key_press_grabs_the_cursor_after_a_refused_lock(player):
    """A lock the browser takes back right after granting it (or refuses: entering a world asks long after the click)
    is not an Esc: no pause menu, and the next movement key grabs the cursor."""
    _in_world_and_locked(player)
    player.js("() => document.__smpBrowserExit()")              # within 300 ms of the grant
    player.page.wait_for_timeout(800)
    assert not player.js(LOCKED)
    assert not player.screens or player.screens[-1] == "-", f"a take-back opened {player.screens}"
    player.page.keyboard.down("w")
    player.wait_until(lambda: player.js(LOCKED), "W grabs the cursor", 5000)
    player.page.keyboard.up("w")


def test_a_late_pointer_lock_is_dropped_while_a_screen_is_open(player):
    """A lock the browser grants after a screen opened (the e2e harness hit this: GUI clicks then land at slot -999)."""
    player.open()
    player.wait_until(lambda: player.in_world, "being in the world")
    player.page.wait_for_timeout(1500)
    player.page.keyboard.press("t")      # chat screen: the game is out of relative mode
    player.wait_screen(lambda s: s == "ChatScreen", 15000)
    player.js("""() => { const c = document.querySelector('canvas');
        document.addEventListener('mousedown', () => c.requestPointerLock(), {once: true}); }""")
    player.page.mouse.click(640, 200)
    player.page.wait_for_timeout(1500)
    assert player.js("() => document.pointerLockElement") is None, "pointer stayed locked over an open screen"
    player.page.keyboard.press("Escape")
