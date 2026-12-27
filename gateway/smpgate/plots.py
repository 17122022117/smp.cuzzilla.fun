"""The plot server's front door (docs/PLOTWORLD-PLAN.md § 4). That server sleeps until somebody wants it.

/plots/ is the game page like /race/, but only once the server answers: until then nginx shows /plots-wait, which wakes it
and lets the player in by itself.

GET /plots-wait    the waiting page (or "not open yet" while PLOTS_LIVE is off)
GET /plots-status  its script asks every two seconds: {"up", "seconds", "usual", "late"}

Waking it = touching one file in a folder the plot server's container sees read-only (plots/run.sh looks at the file's time
and at nothing else). The gateway has no say over Docker, and no other way to that container.
"""
from __future__ import annotations

import asyncio
import json
import logging
import os
import time
from pathlib import Path

from aiohttp import web

from .discord import DiscordError

log = logging.getLogger("smpgate.plots")

UP_FOR = 2.0             # seconds an answer to "is it up?" counts
FORGET = 30.0            # nobody asked for this long: the next one starts a new wait
LATE = 180.0             # after this the page says that something is wrong


class Door:
    """Is it up, and since when is somebody waiting?"""

    def __init__(self, cfg, now=time.monotonic):
        self.host, self.port, self.wake = cfg.plots_server, cfg.plots_port, cfg.plots_wake
        self.now = now
        self._up, self._asked = False, -1e9
        self._lock = asyncio.Lock()
        self.since = self.last = None            # this wait's start, and when somebody last asked
        self.usual: float | None = None          # how long the last start took

    async def up(self) -> bool:
        async with self._lock:
            if self.now() - self._asked >= UP_FOR:
                self._up = await answers(self.host, self.port)
                self._asked = self.now()
            return self._up

    def want(self) -> float:
        """Somebody waits: ring the bell. How long this wait has lasted."""
        now = self.now()
        if self.last is None or now - self.last > FORGET:
            self.since = now
        self.last = now
        self.ring()
        return now - self.since

    def arrived(self) -> None:
        if self.since is not None:
            if self.last is not None and self.now() - self.last <= FORGET:
                self.usual = self.now() - self.since
            self.since = self.last = None

    def ring(self) -> None:
        if not self.wake:
            return
        try:
            Path(self.wake).touch()
            os.utime(self.wake)
        except OSError as e:
            log.error("can't wake the plot server: %s", e)


async def answers(host: str, port: int, timeout: float = 2.0) -> bool:
    """Does Minecraft answer a server-list ping there? (An open port isn't enough: it opens long before the world is ready.)"""
    def varint(n: int) -> bytes:
        out = b""
        while n > 127:
            out, n = out + bytes([n & 127 | 128]), n >> 7
        return out + bytes([n])

    async def ask() -> bool:
        reader, writer = await asyncio.open_connection(host, port)
        try:
            h = host.encode()
            hello = b"\0" + varint(0) + varint(len(h)) + h + port.to_bytes(2, "big") + b"\1"
            writer.write(varint(len(hello)) + hello + b"\1\0")
            await writer.drain()
            head = await reader.readexactly(3)
            return len(head) == 3
        finally:
            writer.close()
    try:
        return await asyncio.wait_for(ask(), timeout)
    except (OSError, asyncio.TimeoutError, asyncio.IncompleteReadError):
        return False


async def _member(request: web.Request) -> bool:
    from .app import current_player
    player = current_player(request)
    if player is None or player.banned:
        return False
    try:
        return await request.app["discord"].is_member(player.discord_id)
    except DiscordError:
        return False


async def wait_page(request: web.Request) -> web.Response:
    from .app import PAGE_CSP, message
    cfg = request.app["cfg"]
    if not cfg.plots_live:
        return message("The plots aren't open yet", "They will show up in the pause menu's <b>Server Links</b> when they are.",
                       '<a class="alt" href="/">Back to smp.cuzzilla.fun</a>', 404, "Not open yet")
    if not await _member(request):
        raise web.HTTPFound("/")
    request.app["plots"].want()
    r = message("Waking up the plots", 'Nobody was here, so the server went to sleep. It takes about a minute, and you get in by '
                'yourself.<br><span id="plots-wait" data-late="The plots aren\'t waking up. The owner gets a message; try again later.">'
                '</span>', '<a class="alt" href="/">Back to smp.cuzzilla.fun</a><script src="/brand/plots.js" defer></script>',
                200, "One moment", "")
    r.headers["Content-Security-Policy"] = PAGE_CSP + "; connect-src 'self'"
    return r


async def status(request: web.Request) -> web.Response:
    cfg = request.app["cfg"]
    if not cfg.plots_live or not await _member(request):
        return web.json_response({"error": "no"}, status=403)
    door: Door = request.app["plots"]
    if await door.up():
        door.arrived()
        out = {"up": True}
    else:
        waited = door.want()
        out = {"up": False, "seconds": int(waited), "usual": int(door.usual) if door.usual else None, "late": waited > LATE}
    return web.Response(text=json.dumps(out), content_type="application/json", headers={"Cache-Control": "no-store"})


def setup(app: web.Application) -> None:
    app["plots"] = Door(app["cfg"])
    app.router.add_get("/plots-wait", wait_page)
    app.router.add_get("/plots-status", status)
