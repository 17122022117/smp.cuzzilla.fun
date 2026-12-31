"""Player skins: uploaded from the in-client Skins screen, served to every client from our own origin.

POST /skin                 (session cookie) body = PNG, header X-Skin-Model: classic|slim
DELETE /skin               (session cookie) remove your skin
GET  /skins/index.json     {"<offline uuid hex>": <updated>} for change polling
GET  /skins/<uuid hex>.png the PNG       (public: webcraft fetches skins without cookies)
GET  /skins/<uuid hex>.json {"model": "classic"|"slim"}
"""
from __future__ import annotations

import re
import struct
from pathlib import Path

from aiohttp import web

from . import masks, mcproto

MAX_BYTES = 64 * 1024
PNG_SIG = b"\x89PNG\r\n\x1a\n"
UUID_HEX = re.compile(r"^[0-9a-f]{32}$")


def validate_png(data: bytes) -> str | None:
    """None if OK, else the problem."""
    if len(data) > MAX_BYTES:
        return "too large (max 64 KB)"
    if len(data) < 33 or not data.startswith(PNG_SIG) or data[12:16] != b"IHDR":
        return "not a PNG file"
    w, h = struct.unpack(">II", data[16:24])
    if (w, h) not in ((64, 64), (64, 32)):
        return f"skins must be 64x64 or 64x32 pixels (this one is {w}x{h})"
    return None


def clean_png(data: bytes) -> tuple[bytes | None, str | None]:
    """Decode the upload and re-encode it: what's stored and served is a plain 64x64/64x32 RGBA PNG we wrote ourselves,
    never the uploaded bytes (no polyglots, no extra chunks; decoding stops once the small image is filled, so a
    zlib bomb in the data can't expand). (png, None) or (None, problem)."""
    problem = validate_png(data)
    if problem:
        return None, problem
    import io
    from PIL import Image
    try:
        with Image.open(io.BytesIO(data), formats=["PNG"]) as im:
            if im.size not in ((64, 64), (64, 32)):
                return None, f"skins must be 64x64 or 64x32 pixels (this one is {im.size[0]}x{im.size[1]})"
            im.load()
            rgba = im.convert("RGBA")
    except Exception:  # noqa: BLE001 - any decode problem is the uploader's file
        return None, "not a valid PNG image"
    out = io.BytesIO()
    rgba.save(out, "PNG")
    return out.getvalue(), None


def skin_dir(app) -> Path:
    d = Path(app["cfg"].db_path).resolve().parent / "skins"
    d.mkdir(parents=True, exist_ok=True)
    return d


def uuid_hex(name: str) -> str:
    return mcproto.offline_uuid(name).hex()


def by_uuid(app, uid: str):
    for discord_id, mc_name, model, updated in app["db"].skins():
        if uuid_hex(mc_name) == uid:
            return discord_id, model
    return None


async def upload(request: web.Request) -> web.Response:
    from .app import current_player
    if request.headers.get("Origin") not in (None, request.app["cfg"].origin):
        return web.json_response({"error": "bad origin"}, status=403)
    player = current_player(request)
    if player is None or player.banned:
        return web.json_response({"error": "not logged in"}, status=401)
    from .discord import DiscordError
    try:                                         # same rule as everything else: current members only
        if not await request.app["discord"].is_member(player.discord_id):
            return web.json_response({"error": "not in the Discord server"}, status=403)
    except DiscordError:
        return web.json_response({"error": "Discord unavailable, try again"}, status=503)
    if request.method == "DELETE":
        (skin_dir(request.app) / f"{player.discord_id}.png").unlink(missing_ok=True)
        request.app["db"].set_skin(player.discord_id, None)
        return web.json_response({"ok": True})
    model = request.headers.get("X-Skin-Model", "classic")
    if model not in ("classic", "slim"):
        return web.json_response({"error": "model must be classic or slim"}, status=400)
    if request.content_length and request.content_length > MAX_BYTES:
        return web.json_response({"error": "too large (max 64 KB)"}, status=413)
    # read to the end: one read() can return a part of a chunked body (which was stored truncated)
    body = bytearray()
    async for chunk in request.content.iter_chunked(16384):
        body += chunk
        if len(body) > MAX_BYTES:
            return web.json_response({"error": "too large (max 64 KB)"}, status=413)
    data, problem = clean_png(bytes(body))
    if problem:
        return web.json_response({"error": problem}, status=400)
    path = skin_dir(request.app) / f"{player.discord_id}.png"
    tmp = path.with_suffix(".tmp")
    tmp.write_bytes(data)
    tmp.replace(path)
    request.app["db"].set_skin(player.discord_id, model)
    return web.json_response({"ok": True, "uuid": uuid_hex(player.mc_name)})


def _logged_in(request: web.Request) -> bool:
    from .app import current_player  # avoid an import cycle
    p = current_player(request)
    return p is not None and not p.banned


async def index(request: web.Request) -> web.Response:
    # who has a skin and when it changed is player data: only for logged-in players (the game sends the cookie)
    if not _logged_in(request):
        raise web.HTTPUnauthorized()
    data = {uuid_hex(name): updated for _, name, _, updated in request.app["db"].skins()}
    return web.json_response(data, headers={"Cache-Control": "no-store"})


async def get(request: web.Request) -> web.StreamResponse:
    uid, ext = request.match_info["uid"], request.match_info["ext"]
    if not UUID_HEX.match(uid):
        raise web.HTTPNotFound()
    if uid in masks.HEADS:                       # one of Brawl's masks, not a player
        return await masks.answer(request, uid, ext)
    found = by_uuid(request.app, uid)
    if not found:
        raise web.HTTPNotFound()
    discord_id, model = found
    if ext == "json":
        if not _logged_in(request):
            raise web.HTTPUnauthorized()
        return web.json_response({"model": model}, headers={"Cache-Control": "no-cache"})
    path = skin_dir(request.app) / f"{discord_id}.png"
    if not path.is_file():
        raise web.HTTPNotFound()
    return web.FileResponse(path, headers={"Content-Type": "image/png", "Cache-Control": "no-cache"})


def setup(app: web.Application) -> None:
    masks.setup(app)
    app.router.add_post("/skin", upload)
    app.router.add_delete("/skin", upload)
    app.router.add_get("/skins/index.json", index)
    app.router.add_get(r"/skins/{uid}.{ext:png|json}", get)
