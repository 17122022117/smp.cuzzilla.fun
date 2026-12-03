#!/usr/bin/env python3
"""Test-only Discord API stub: GET /guilds/<g>/members/<uid> → 200 if uid is listed in <members file>, else 404.
Usage: discord_stub.py <port> <members file>"""
import sys
from pathlib import Path

from aiohttp import web

port, members = int(sys.argv[1]), Path(sys.argv[2])


async def member(request):
    ids = set(members.read_text().split()) if members.exists() else set()
    if request.match_info["uid"] in ids:
        return web.json_response({"roles": [], "user": {"id": request.match_info["uid"]}})
    return web.json_response({"code": 10007, "message": "Unknown Member"}, status=404)


app = web.Application()
app.router.add_get("/guilds/{gid}/members/{uid}", member)
web.run_app(app, host="127.0.0.1", port=port, access_log=None, print=None)
