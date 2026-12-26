"""Saved builds (owner 2026-12-27, docs/PLOTWORLD-PLAN.md): a player on the plot server saves the build on their own plot
and it lands in their schematics, as if they had uploaded the file themselves.

POST /internal/schematics/save   smp-polish (Builds.java) on the plot server only: X-SMP-Secret = that server's own secret,
                                 X-SMP-Player = who ran the command, body = the upload form with the .litematic
                                 -> 201 {"id", "name", "blocks"} or 4xx/503 {"error": what the player is told}

Whose file it is comes from here, not from the server's word alone: the name must be a player whose game connection to
the plot server runs through this gateway right now (Discord login, bridge.py). So no other server can save anything,
and the plot server can't put files into the account of somebody who isn't on it. Whether the build is on their own plot
is the plot server's check (it knows the plots). Everything after that is the upload's own code: parser, limits, quota,
attempts, one at a time.
"""
from __future__ import annotations

import logging

from aiohttp import web

from . import schematics, uploads
from .config import internal_source

log = logging.getLogger("smpgate.builds")

SERVER = "plots"         # the only server that may save (config.internal_source, bridge.server_of)


def _no(status: int, reason: str) -> web.Response:
    return web.json_response({"error": reason[:200]}, status=status)


class _Refused(Exception):
    pass


def on_server(app, name: str):
    """The player playing under this name on the plot server right now, or None."""
    for discord_id, conns in app["conns"].items():
        if any(c.server == SERVER and c.name == name for c in conns):
            return app["db"].get(discord_id)
    return None


async def save(request: web.Request) -> web.Response:
    app = request.app
    if request.headers.get("X-Real-IP") is not None:            # came through nginx: not one of our servers
        return web.Response(status=404)
    if internal_source(app["cfg"], request.headers.get("X-SMP-Secret", "")) != SERVER:
        return web.Response(status=403)
    player = on_server(app, request.headers.get("X-SMP-Player", ""))
    if player is None or player.banned:
        return _no(403, "you're not on the plot server any more")
    try:
        if not await app["discord"].is_member(player.discord_id):
            return _no(403, "you're not in the Discord server")
    except Exception:  # noqa: BLE001 - whatever is wrong with Discord, the player can try again
        return _no(503, "Discord isn't answering, try again in a minute")

    def back(problem: str | None):
        raise _Refused(problem or "that didn't work, try again")

    slots: uploads.Slots = app["schematic_slots"]
    try:
        with slots.hold(player.discord_id):
            s, sid = await schematics._receive(request, player, slots, back)
    except uploads.Busy:
        return _no(429, "one upload at a time: wait for the last one to finish")
    except _Refused as e:
        return _no(400, str(e))
    log.info("schematics: %s saved a build %s (%s, %d blocks)", player.mc_name, sid, s["name"], s["blocks"])
    return web.json_response({"id": sid, "name": s["name"], "blocks": s["blocks"]}, status=201)


def setup(app: web.Application) -> None:
    app.router.add_post("/internal/schematics/save", save)
