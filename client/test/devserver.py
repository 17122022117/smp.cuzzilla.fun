#!/usr/bin/env python3
"""Test-only server: mirrors the production layout of nginx/mc.conf closely enough for lockdown tests.

  /game/*   static webcraft site (with the production Content-Security-Policy from nginx/smp-csp.conf, if present)
  /connect  404 (no game server) unless --gateway is given, then proxied (WebSocket) to the gateway
  /         302 → /game/

Usage: devserver.py <site dir> <port> [--gateway http://127.0.0.1:8765]
"""
import asyncio
import json
import os
import re
import sys
from pathlib import Path

import aiohttp
from aiohttp import web

SMP = Path(__file__).resolve().parents[2]


def load_csp(port: int) -> str | None:
    f = SMP / "nginx" / "smp-csp.conf"
    if not f.is_file():
        return None
    m = re.search(r'add_header\s+Content-Security-Policy\s+"([^"]+)"', f.read_text())
    # production: wss://$host:8443 ; here: plain ws on the dev port
    if not m:
        return None
    return m.group(1).replace("wss://$host:8443", f"ws://127.0.0.1:{port}")


def make_app(site: Path, gateway: str | None, port: int) -> web.Application:
    csp = load_csp(port)

    @web.middleware
    async def headers(request, handler):
        resp = await handler(request)
        if csp and "Content-Security-Policy" not in resp.headers and request.path.startswith(("/game/", "/season0/", "/kitpvp/", "/fps/", "/race/", "/plots/", "/brawl/")) and not isinstance(resp, web.WebSocketResponse):
            resp.headers["Content-Security-Policy"] = csp
            resp.headers.setdefault("Referrer-Policy", "same-origin")     # as nginx/mc.conf sends it (video embeds care)
        return resp

    @web.middleware
    async def login_wall(request, handler):
        """SMP_DEV_AUTH=1: like nginx's auth_request: every file of the game pages asks the gateway's /_auth, and a
        request without a session goes to the login page (302 /). Off by default: most tests need no login."""
        if request.path.startswith(("/game/", "/season0/", "/kitpvp/", "/fps/", "/race/", "/brawl/")):
            async with aiohttp.ClientSession() as s:
                hdrs = {k: v for k, v in request.headers.items() if k.lower() == "cookie"}
                async with s.get(gateway + "/_auth", headers=hdrs) as r:
                    if r.status >= 300:                      # (allowed: 204)
                        denied.append(request.path)
                        raise web.HTTPFound("/")
        return await handler(request)

    walled = bool(gateway) and os.environ.get("SMP_DEV_AUTH") == "1"
    denied: list[str] = []
    app = web.Application(middlewares=[headers, login_wall] if walled else [headers])
    if walled:                       # tests: which paths were asked for without a session
        async def denied_paths(request):
            return web.json_response(denied)
        app.router.add_get("/__denied", denied_paths)

    async def root(request):
        if walled:                   # production: the gateway's login page
            return await to_gateway(request)
        raise web.HTTPFound("/game/")

    manifest_override = os.environ.get("SMP_MANIFEST")
    if manifest_override:  # test-only: serve a different curated-pack manifest
        async def manifest(request):
            return web.FileResponse(manifest_override, headers={"Cache-Control": "no-cache"})
        app.router.add_get("/game/smp-packs/manifest.json", manifest)

    async def game_index(request):
        return web.FileResponse(site / "index.html", headers={"Cache-Control": "no-cache"})

    async def connect(request):
        if not gateway:
            return web.Response(status=404, text="no game server in this test")
        ws_server = web.WebSocketResponse()
        await ws_server.prepare(request)
        hdrs = {k: v for k, v in request.headers.items() if k.lower() in ("cookie", "origin")}
        hdrs["X-Real-IP"] = request.remote or "127.0.0.1"
        async with aiohttp.ClientSession() as s:
            async with s.ws_connect(gateway.replace("http", "ws", 1) + request.path, headers=hdrs) as ws_up:
                async def up():
                    async for m in ws_server:
                        if m.type == aiohttp.WSMsgType.BINARY:
                            await ws_up.send_bytes(m.data)
                        elif m.type == aiohttp.WSMsgType.TEXT:
                            await ws_up.send_str(m.data)
                    await ws_up.close()

                async def down():
                    async for m in ws_up:
                        if m.type == aiohttp.WSMsgType.BINARY:
                            await ws_server.send_bytes(m.data)
                        elif m.type == aiohttp.WSMsgType.TEXT:
                            await ws_server.send_str(m.data)
                    await ws_server.close()

                await asyncio.gather(up(), down(), return_exceptions=True)
        return ws_server

    dev_cookie = os.environ.get("SMP_DEV_COOKIE")
    if dev_cookie:  # test-only shortcut for manual testing: log in as the stack's test player
        async def dev_login(request):
            cookie = os.environ.get("SMP_DEV_COOKIE_2", dev_cookie) if request.query.get("as") == "2" else dev_cookie
            start = os.environ.get("SMP_DEV_TV")             # tv_check.py: the TV setting a fresh browser starts with (quiet)
            if start:
                resp = web.Response(content_type="text/html", text="<script>if (!localStorage.getItem('smp.tv')) "
                                    f"localStorage.setItem('smp.tv', {json.dumps(start)}); location.replace('/game/')</script>")
            else:
                resp = web.HTTPFound("/game/")
            resp.set_cookie("smp_session", cookie, httponly=True, samesite="Lax", path="/")
            if start:
                return resp
            raise resp
        app.router.add_get("/dev-login", dev_login)

    async def to_gateway(request):  # like nginx `location /` → gateway
        if not gateway:
            raise web.HTTPNotFound()
        hdrs = {k: v for k, v in request.headers.items()
                if k.lower() in ("cookie", "origin", "content-type", "x-skin-model", "x-caption", "x-server", "x-schem-name",
                                 "sec-fetch-site")}
        async with aiohttp.ClientSession() as s:
            async with s.request(request.method, gateway + request.path_qs, headers=hdrs,
                                 data=await request.read(), allow_redirects=False) as r:   # nginx passes redirects on
                body = await r.read()
                return web.Response(status=r.status, body=body,
                                    headers={k: v for k, v in r.headers.items()
                                             if k.lower() in ("content-type", "cache-control", "location",
                                                              "content-disposition")})

    app.router.add_route("*", "/skin", to_gateway)
    app.router.add_get("/skins/{tail:.*}", to_gateway)
    app.router.add_route("*", "/gallery", to_gateway)                # like nginx: the screenshot gallery
    app.router.add_route("*", "/gallery/{tail:.*}", to_gateway)
    app.router.add_route("*", "/browse/{tail:.*}", to_gateway)           # like nginx: Browse skins and schematics
    app.router.add_route("*", "/schematics", to_gateway)             # like nginx: schematics (list, files, upload, delete)
    app.router.add_route("*", "/schematics/{tail:.*}", to_gateway)
    app.router.add_post("/input", to_gateway)                       # like nginx's catch-all: input badges
    app.router.add_get("/", root)
    app.router.add_get("/game/", game_index)
    app.router.add_get("/connect", connect)
    app.router.add_get("/connect/season0", connect)          # like nginx: the Season 0 page's client
    app.router.add_get("/connect/kitpvp", connect)           # like nginx: the KitPvP page's client
    app.router.add_get("/connect/fps", connect)              # like nginx: the deathmatch page's client
    app.router.add_get("/connect/race", connect)             # like nginx: the racing page's client
    app.router.add_get("/connect/plots", connect)            # like nginx: the plots page's client
    app.router.add_get("/connect/brawl", connect)            # like nginx: the Brawl page's client
    app.router.add_get("/voice", connect)                    # like nginx: proximity voice WebSocket
    app.router.add_static("/game/", site, show_index=False)
    app.router.add_get("/season0/", game_index)              # like nginx: same files as /game/
    app.router.add_static("/season0/", site, show_index=False)
    app.router.add_get("/kitpvp/", game_index)               # like nginx: same files as /game/
    app.router.add_static("/kitpvp/", site, show_index=False)
    app.router.add_get("/fps/", game_index)                  # like nginx: same files as /game/
    app.router.add_static("/fps/", site, show_index=False)
    app.router.add_get("/race/", game_index)                 # like nginx: same files as /game/
    app.router.add_static("/race/", site, show_index=False)

    async def sleeper_page(request):                         # like nginx: only once the plot server / Brawl is awake
        name = request.path.strip("/")
        if gateway:
            hdrs = {"Cookie": request.headers.get("Cookie", ""), "X-SMP-Area": name + "-page"}
            async with aiohttp.ClientSession() as s, s.get(gateway + "/_auth", headers=hdrs) as r:
                if r.status == 401:
                    raise web.HTTPFound("/")
                if r.status == 403:
                    async with s.get(gateway + f"/{name}-wait", headers=hdrs, allow_redirects=False) as w:
                        return web.Response(status=w.status, body=await w.read(), headers={
                            k: v for k, v in w.headers.items() if k.lower() in ("content-type", "content-security-policy", "location")})
        return await game_index(request)
    for name in ("plots", "brawl"):
        app.router.add_get(f"/{name}/", sleeper_page)
        app.router.add_static(f"/{name}/", site, show_index=False)
        app.router.add_get(f"/{name}-status", to_gateway)
    app.router.add_get("/brand/{tail:.*}", to_gateway)
    return app


def main() -> None:
    site, port = Path(sys.argv[1]), int(sys.argv[2])
    gateway = sys.argv[sys.argv.index("--gateway") + 1] if "--gateway" in sys.argv else None
    web.run_app(make_app(site, gateway, port), host="127.0.0.1", port=port, access_log=None, print=None)


if __name__ == "__main__":
    main()
