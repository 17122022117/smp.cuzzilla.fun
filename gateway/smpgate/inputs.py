"""Input badges (owner, 2026-12-07): which input each player plays with, for the icon beside their name in chat and tab.

The client reports what it was last used with (POST /input, same-origin, the player's own session: nobody can set a
badge for someone else). smp-polish picks the current values up in the response to its voice position posts
(/internal/voice/positions, several times a second), so there is no extra polling or channel. Cosmetic: kept in
memory only; a gateway restart just means no badge until the next report.
"""
from __future__ import annotations

import time

from aiohttp import web

MODES = ("kbm", "pad", "touch")
MIN_GAP = 2.0          # seconds between accepted reports per player (the client debounces too)
STALE = 6 * 3600       # forget a report after this long (the client re-reports on every page load)


class Inputs:
    def __init__(self, clock=time.monotonic):
        self.clock = clock
        self._by_name: dict[str, tuple[str, float]] = {}
        self._last: dict[str, float] = {}           # discord id -> last accepted report
        self._hand: dict[str, float] = {}           # name -> when it said its pack lights its own held torch

    def report(self, discord_id: str, name: str, mode: str, handlight: bool = False) -> bool:
        """Record a report; False if it's not a known mode or comes too soon after the last one. `handlight`: the
        player's shader pack lights their own held torch (dynamic lights then skip their own fake light)."""
        if mode not in MODES:
            return False
        now = self.clock()
        if now - self._last.get(discord_id, -1e9) < MIN_GAP:
            return False
        self._last[discord_id] = now
        self._by_name[name] = (mode, now)
        if handlight:
            self._hand[name] = now
        else:
            self._hand.pop(name, None)
        return True

    def handlights(self, names) -> list[str]:
        """Players (of these) whose shader pack lights their own held light."""
        now = self.clock()
        return sorted(n for n in names if now - self._hand.get(n, -1e9) < STALE)

    def for_names(self, names) -> dict[str, str]:
        """{name: mode} for the given players, fresh reports only."""
        now = self.clock()
        out = {}
        for n in names:
            v = self._by_name.get(n)
            if v and now - v[1] < STALE:
                out[n] = v[0]
        return out


async def handle_input(request: web.Request) -> web.Response:
    from .app import current_player  # avoid an import cycle
    if request.headers.get("Origin") != request.app["cfg"].origin:
        return web.Response(status=403, text="bad origin")
    if request.content_length is None or request.content_length > 256:   # {"mode": "touch", "handlight": true} ~40 bytes
        return web.Response(status=413)
    player = current_player(request)
    if player is None:
        return web.Response(status=401, text="not logged in")
    if player.banned:
        return web.Response(status=403, text="banned")
    try:                                          # members only, like every other route (cached; review REG-10)
        if not await request.app["discord"].is_member(player.discord_id):
            return web.Response(status=403, text="not in the Discord server")
    except Exception:  # noqa: BLE001 - Discord unreachable: a badge isn't worth an error, skip it
        return web.Response(status=503)
    try:
        d = await request.json()
        mode = d["mode"] if isinstance(d, dict) else None
        handlight = d.get("handlight", False) is True
    except (ValueError, KeyError, TypeError, AttributeError):
        return web.Response(status=400)
    if not isinstance(mode, str) or mode not in MODES:
        return web.Response(status=400)
    accepted = request.app["inputs"].report(player.discord_id, player.mc_name, mode, handlight)
    return web.Response(status=204 if accepted else 429)


def setup(app: web.Application) -> None:
    app["inputs"] = Inputs()
    app.router.add_post("/input", handle_input)
