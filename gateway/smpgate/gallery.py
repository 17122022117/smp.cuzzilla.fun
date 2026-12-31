"""Screenshot gallery (owner, 2026-12-07): F2 in the game offers to post the screenshot here; members only.

POST /gallery/upload             (session cookie, same origin) body = PNG; X-Caption (percent-encoded UTF-8, optional),
                                 X-Server: smp|season0|kitpvp|fps|race|plots|brawl. -> {"ok": true, "id", "url"}
GET  /gallery                    the grid, newest first (?by=<mc name>, ?before=<unix time> for older ones)
GET  /gallery/<id>               one screenshot: picture, caption, who, when; delete button for its poster + the owner
POST /gallery/<id>/delete        (form, same origin) poster or owner
GET  /gallery/img/<id>.jpg       the picture  (members only, like every gallery page)
GET  /gallery/img/<id>.thumb.jpg the grid thumbnail

Discord's link preview (owner, 2026-12-07: the #general post's embed comes from the link, no attachment): requests
whose User-Agent says Discordbot get /gallery/<id> as a bare preview card (who, caption, picture) and the picture
itself without logging in. That User-Agent can be faked, so what really keeps a screenshot private is its link: 16
random hex digits, posted only in the Discord. The grid (every screenshot at once) stays members only.

What's stored is never the uploaded file: the PNG is decoded (size checked from the header first) and re-encoded as
JPEG we wrote ourselves, plus a thumbnail. No coordinates or any other game state are stored, only the caption.
"""
from __future__ import annotations

import asyncio
import html
import io
import logging
import os
import re
import secrets
import time
import unicodedata
from pathlib import Path
from urllib.parse import quote, unquote

from aiohttp import ClientSession, ClientTimeout, web

from . import uploads

log = logging.getLogger("smpgate.gallery")

MAX_BYTES = 16 * 1024 * 1024          # a 4K PNG screenshot is ~10-15 MB
MAX_SIDE = 4096
FULL_WIDTH = 1920                     # stored picture: at most this wide
THUMB_WIDTH = 480
CAPTION_MAX = 100
MIN_GAP = 20                          # seconds between two posts of one player
PER_DAY = 15
ATTEMPTS_PER_DAY = 2 * PER_DAY        # refused files count too (uploads.Slots)
SERVERS = ("smp", "season0", "kitpvp", "fps", "race", "plots", "brawl")
SHOT_ID = re.compile(r"^[0-9a-f]{16}$")
PREVIEW_AGENT = re.compile(r"\bDiscordbot\b")


def link_preview(request: web.Request) -> bool:
    """Discord fetching the #general post's link to build its embed."""
    return bool(PREVIEW_AGENT.search(request.headers.get("User-Agent", "")))
PAGE_SIZE = 48


# ---------------------------------------------------------------- pure helpers
def clean_caption(raw: str) -> str:
    """NFKC, no control/format/private-use characters (no invisible tricks, no line breaks), single spaces, ≤ 100."""
    text = unicodedata.normalize("NFKC", raw or "")
    text = "".join(" " if c.isspace() else c for c in text
                   if unicodedata.category(c) not in ("Cc", "Cf", "Co", "Cs", "Cn") or c.isspace())
    return " ".join(text.split())[:CAPTION_MAX]


def encode(data: bytes) -> tuple[tuple[bytes, bytes, int, int] | None, str | None]:
    """PNG upload -> ((full jpeg, thumb jpeg, width, height), None) or (None, problem). CPU-heavy: run in a thread."""
    if len(data) > MAX_BYTES:
        return None, "too large (max 16 MB)"
    if not data.startswith(b"\x89PNG\r\n\x1a\n"):
        return None, "not a PNG file"
    from PIL import Image
    try:
        with Image.open(io.BytesIO(data), formats=["PNG"]) as im:
            w, h = im.size                               # from the header: nothing decoded yet
            if w < 16 or h < 16 or w > MAX_SIDE or h > MAX_SIDE:
                return None, f"screenshots must be 16 to {MAX_SIDE} pixels a side (this one is {w}x{h})"
            im.load()
            rgb = im.convert("RGB")
    except Exception:  # noqa: BLE001 - any decode problem is the uploader's file
        return None, "not a valid PNG image"

    def jpeg(img, width: int, quality: int) -> bytes:
        if img.width > width:
            img = img.resize((width, max(1, round(img.height * width / img.width))), Image.Resampling.LANCZOS)
        out = io.BytesIO()
        img.save(out, "JPEG", quality=quality, optimize=True, progressive=True)
        return out.getvalue()
    w = min(rgb.width, FULL_WIDTH)
    return (jpeg(rgb, FULL_WIDTH, 90), jpeg(rgb, THUMB_WIDTH, 80), w, round(rgb.height * w / rgb.width)), None


def rate_problem(times: list[int], now: int) -> str | None:
    """times = this player's post times in the last day, newest first."""
    if times and now - times[0] < MIN_GAP:
        return f"one screenshot every {MIN_GAP} seconds"
    if len(times) >= PER_DAY:
        return f"that's {PER_DAY} screenshots today, try again tomorrow"
    return None


def gallery_dir(app) -> Path:
    d = Path(app["cfg"].db_path).resolve().parent / "gallery"
    d.mkdir(parents=True, exist_ok=True)
    return d


def remove_files(app, shot_id: str) -> None:
    for name in (f"{shot_id}.jpg", f"{shot_id}.thumb.jpg"):
        (gallery_dir(app) / name).unlink(missing_ok=True)


SWEPT_DAYS = 14


def sweep(app, now: float | None = None) -> int:
    """Startup: files without a row (a crash between file and row, or a DB restored from an older copy) move to
    <db dir>/swept/gallery/ and are deleted SWEPT_DAYS later, so a restore never costs the newer pictures for good.
    (A forget deletes the player's files itself: smpgate.cli.) Returns how many moved."""
    now = time.time() if now is None else now
    known = {r[0] for r in app["db"].conn.execute("SELECT id FROM shots")}   # banned players' shots stay too
    swept = Path(app["cfg"].db_path).resolve().parent / "swept" / "gallery"
    n = 0
    for p in gallery_dir(app).glob("*.jpg"):
        if p.name.split(".")[0] not in known:
            swept.mkdir(parents=True, exist_ok=True)
            p.replace(swept / p.name)
            os.utime(swept / p.name, (now, now))
            n += 1
    for p in swept.glob("*.jpg") if swept.is_dir() else []:
        if now - p.stat().st_mtime > SWEPT_DAYS * 86400:
            p.unlink(missing_ok=True)
    return n


# ---------------------------------------------------------------- the bot (#general post)
async def bot_event(app, payload: dict) -> dict | None:
    """POST an event to the bot; its JSON answer (or {} on 204), None when it failed. Never raises."""
    cfg = app["cfg"]
    if not cfg.voice_secret:                     # BOT_EVENT_SECRET: no bot configured (tests, dev)
        return None
    try:
        async with ClientSession(timeout=ClientTimeout(total=30)) as s:
            async with s.post(cfg.bot_url.rstrip("/") + "/event", json=payload,
                              headers={"X-SMP-Secret": cfg.voice_secret}) as r:
                if r.status == 204:
                    return {}
                if r.status == 200:
                    return await r.json()
                log.warning("bot event %s: HTTP %s", payload.get("type"), r.status)
    except Exception as e:  # noqa: BLE001 - the gallery works without the bot
        log.warning("bot event %s failed: %r", payload.get("type"), e)
    return None


async def announce(app, shot: dict) -> None:
    got = await bot_event(app, {"type": "gallery", "id": shot["id"], "name": shot["mc_name"], "caption": shot["caption"],
                                "url": f"{app['cfg'].origin}/gallery/{shot['id']}"})
    if got and str(got.get("message_id", "")).isdigit():
        app["db"].set_shot_message(shot["id"], str(got["message_id"]))


async def unannounce(app, message_id: str | None) -> None:
    if message_id:
        await bot_event(app, {"type": "gallery-delete", "message_id": message_id})


def _spawn(app, coro) -> None:
    tasks = app["gallery_tasks"]                     # keep a reference: a bare create_task can be collected mid-way
    t = asyncio.get_running_loop().create_task(coro)
    tasks.add(t)
    t.add_done_callback(tasks.discard)


# ---------------------------------------------------------------- access
async def member(request: web.Request):
    """(player, None) for a logged-in, unbanned current member, else (None, response)."""
    from .app import current_player, message, not_member_page
    from .discord import DiscordError
    player = current_player(request)
    if player is None or player.banned:
        return None, None
    try:
        if not await request.app["discord"].is_member(player.discord_id):
            return None, not_member_page(request.app["cfg"])
    except DiscordError:
        return None, message("Discord isn't answering", "Try again in a minute.", "", 503)
    return player, None


def can_delete(cfg, player, shot: dict) -> bool:
    return player.discord_id == shot["discord_id"] or bool(cfg.owner_id and player.discord_id == cfg.owner_id)


def same_origin(request: web.Request) -> bool:
    return request.headers.get("Origin") == request.app["cfg"].origin


# ---------------------------------------------------------------- handlers
async def upload(request: web.Request) -> web.Response:
    if not same_origin(request):
        return web.json_response({"error": "bad origin"}, status=403)
    player, refused = await member(request)
    if player is None:
        return web.json_response({"error": "not logged in" if refused is None else "not allowed"},
                                 status=401 if refused is None else 403)
    server = request.headers.get("X-Server", "smp")
    if server not in SERVERS:
        return web.json_response({"error": "unknown server"}, status=400)
    try:
        caption = clean_caption(unquote(request.headers.get("X-Caption", ""), errors="strict"))
    except UnicodeDecodeError:
        return web.json_response({"error": "bad caption"}, status=400)
    if request.content_length and request.content_length > MAX_BYTES:
        return web.json_response({"error": "too large (max 16 MB)"}, status=413)
    slots: uploads.Slots = request.app["gallery_slots"]
    try:
        with slots.hold(player.discord_id):            # rate checked and row stored under one hold
            got = await _receive(request, player, slots, caption, server)
    except uploads.Busy:
        return web.json_response({"error": "one screenshot at a time"}, status=429)
    if isinstance(got, web.Response):
        return got
    shot_id, w, h = got
    log.info("gallery: %s posted %s (%dx%d)", player.mc_name, shot_id, w, h)
    _spawn(request.app, announce(request.app, request.app["db"].shot(shot_id)))
    return web.json_response({"ok": True, "id": shot_id, "url": f"/gallery/{shot_id}"})


async def _receive(request, player, slots, caption: str, server: str):
    """-> (shot id, width, height), or the refusal to send."""
    now = int(time.time())
    attempts = slots.attempts(player.discord_id, now - 86400)
    problem = rate_problem(request.app["db"].shots_since(player.discord_id, now - 86400), now)
    if problem is None and len(attempts) >= ATTEMPTS_PER_DAY:
        problem = f"that's {PER_DAY} screenshots today, try again tomorrow"
    if problem:
        return web.json_response({"error": problem}, status=429)
    body = bytearray()
    async for chunk in request.content.iter_chunked(65536):
        body += chunk
        if len(body) > MAX_BYTES:
            return web.json_response({"error": "too large (max 16 MB)"}, status=413)
    slots.attempt(player.discord_id, now)
    result, problem = await uploads.run(request.app, encode, bytes(body))
    if problem:
        return web.json_response({"error": problem}, status=400)
    full, thumb, w, h = result
    shot_id = secrets.token_hex(8)
    d = gallery_dir(request.app)
    for name, data in ((f"{shot_id}.jpg", full), (f"{shot_id}.thumb.jpg", thumb)):
        tmp = d / (name + ".tmp")
        tmp.write_bytes(data)
        tmp.replace(d / name)
    request.app["db"].add_shot(shot_id, player.discord_id, caption, server, w, h, now)
    return shot_id, w, h


def _when(ts: int) -> str:
    return time.strftime("%d %b %Y, %H:%M UTC", time.gmtime(ts))


SERVER_LABEL = {"smp": "", "season0": "season 0", "kitpvp": "kitpvp arena", "fps": "deathmatch", "race": "racing", "plots": "plots", "brawl": "brawl"}


async def grid(request: web.Request) -> web.StreamResponse:
    from .app import page
    player, refused = await member(request)
    if player is None:
        if refused is None:
            raise web.HTTPFound("/")
        return refused
    by = request.query.get("by", "")[:16]
    before = request.query.get("before", "")
    before_ts = int(before) if before.isdigit() and len(before) <= 12 else None   # a 20-digit value overflowed SQLite
    shots = request.app["db"].shots(by or None, before_ts, PAGE_SIZE + 1)
    more, shots = len(shots) > PAGE_SIZE, shots[:PAGE_SIZE]
    tiles = "".join(
        f'<li><a href="/gallery/{s["id"]}"><img src="/gallery/img/{s["id"]}.thumb.jpg" loading="lazy" '
        f'width="{THUMB_WIDTH}" height="{max(1, round(s["height"] * THUMB_WIDTH / max(1, s["width"])))}" '
        f'alt="{html.escape(s["caption"] or "screenshot by " + s["mc_name"])}"></a>'
        f'<span class="by"><a href="/gallery?by={quote(s["mc_name"])}">{html.escape(s["mc_name"])}</a>'
        f'{" · " + html.escape(s["caption"]) if s["caption"] else ""}</span></li>' for s in shots)
    head = (f'<p class="lead">Screenshots by <b>{html.escape(by)}</b> · <a href="/gallery">everyone</a></p>' if by else
            '<p class="lead">Press <b>F2</b> in the game to take a screenshot, then post it here.</p>')
    nav = ""
    if more:
        q = (f"by={quote(by)}&" if by else "") + f"before={shots[-1]['created_at']}"
        nav = f'<p class="more"><a class="alt" href="/gallery?{q}">older screenshots</a></p>'
    body = (f'<div class="gallery"><h1 class="title">Gallery</h1>{head}'
            + (f'<ul class="shots">{tiles}</ul>' if tiles else '<p class="lead">Nothing here yet.</p>') + nav + '</div>')
    return page("Gallery", body, 200, "Screenshots")


def preview_card(cfg, shot: dict) -> web.Response:
    """Only what Discord's embed needs: title, caption, picture (all escaped)."""
    title = html.escape(f"{shot['mc_name']} posted a screenshot")
    desc = html.escape(shot["caption"] or "smp.cuzzilla.fun gallery")
    img = f"{cfg.origin}/gallery/img/{shot['id']}.jpg"
    doc = (f'<!doctype html><html lang="en"><head><meta charset="utf-8"><title>{title}</title>'
           f'<meta name="robots" content="noindex">'
           f'<meta property="og:site_name" content="smp.cuzzilla.fun gallery">'
           f'<meta property="og:title" content="{title}"><meta property="og:description" content="{desc}">'
           f'<meta property="og:image" content="{img}"><meta property="og:image:width" content="{shot["width"]}">'
           f'<meta property="og:image:height" content="{shot["height"]}">'
           f'<meta name="twitter:card" content="summary_large_image"><meta name="theme-color" content="#7fe0c4">'
           f'</head><body></body></html>')
    return web.Response(text=doc, content_type="text/html",
                        headers={"Cache-Control": "no-store", "X-Content-Type-Options": "nosniff",
                                 "Content-Security-Policy": "default-src 'none'; frame-ancestors 'none'"})


async def one(request: web.Request) -> web.StreamResponse:
    from .app import page
    shot_id = request.match_info["id"]
    player, refused = await member(request)
    if player is None:
        if link_preview(request):
            shot = request.app["db"].shot(shot_id) if SHOT_ID.match(shot_id) else None
            if shot is None:
                raise web.HTTPNotFound()
            return preview_card(request.app["cfg"], shot)
        if refused is None:
            raise web.HTTPFound("/")
        return refused
    shot = request.app["db"].shot(shot_id) if SHOT_ID.match(shot_id) else None
    if shot is None:
        raise web.HTTPNotFound()
    where = SERVER_LABEL.get(shot["server"], "")
    meta = (f'by <a href="/gallery?by={quote(shot["mc_name"])}">{html.escape(shot["mc_name"])}</a> · '
            f'{_when(shot["created_at"])}' + (f" · {html.escape(where)}" if where else ""))
    delete = ""
    if can_delete(request.app["cfg"], player, shot):
        delete = (f'<form method="post" action="/gallery/{shot_id}/delete" class="del">'
                  '<button class="alt" type="submit">Delete this screenshot</button></form>')
    caption = f'<p class="lead caption">{html.escape(shot["caption"])}</p>' if shot["caption"] else ""
    body = (f'<div class="gallery one"><a class="back" href="/gallery">← gallery</a>'
            f'<a href="/gallery/img/{shot_id}.jpg"><img class="full" src="/gallery/img/{shot_id}.jpg" '
            f'width="{shot["width"]}" height="{shot["height"]}" alt="{html.escape(shot["caption"] or "screenshot")}"></a>'
            f'{caption}<p class="meta">{meta}</p>{delete}</div>')
    return page("Screenshot", body, 200, "Gallery")


async def delete(request: web.Request) -> web.StreamResponse:
    if not same_origin(request):
        raise web.HTTPForbidden()
    player, refused = await member(request)
    if player is None:
        if refused is None:
            raise web.HTTPFound("/")
        return refused
    shot_id = request.match_info["id"]
    shot = request.app["db"].shot(shot_id) if SHOT_ID.match(shot_id) else None
    if shot is None:
        raise web.HTTPNotFound()
    if not can_delete(request.app["cfg"], player, shot):
        raise web.HTTPForbidden()
    request.app["db"].delete_shot(shot_id)
    remove_files(request.app, shot_id)
    log.info("gallery: %s deleted %s", player.mc_name, shot_id)
    _spawn(request.app, unannounce(request.app, shot["discord_message"]))
    raise web.HTTPSeeOther("/gallery")


def _file(request: web.Request, name: str) -> web.StreamResponse:
    path = gallery_dir(request.app) / name
    if not path.is_file():
        raise web.HTTPNotFound()
    return web.FileResponse(path, headers={"Content-Type": "image/jpeg", "X-Content-Type-Options": "nosniff",
                                           "Cache-Control": "private, no-cache"})   # revalidated (ETag): a deleted shot is gone at once


async def image(request: web.Request) -> web.StreamResponse:
    shot_id, kind = request.match_info["id"], request.match_info["kind"]
    player, refused = await member(request)
    if player is None and not (link_preview(request) and kind == "jpg"):
        raise web.HTTPUnauthorized() if refused is None else web.HTTPForbidden()
    if not SHOT_ID.match(shot_id) or request.app["db"].shot(shot_id) is None:   # banned players' shots: hidden
        raise web.HTTPNotFound()
    return _file(request, f"{shot_id}.{kind}")


def setup(app: web.Application) -> None:
    app["gallery_tasks"] = set()
    app["gallery_slots"] = uploads.Slots()
    app.router.add_post("/gallery/upload", upload)
    app.router.add_get("/gallery", grid)
    app.router.add_get(r"/gallery/img/{id:[0-9a-f]{16}}.{kind:jpg|thumb\.jpg}", image)
    app.router.add_get(r"/gallery/{id:[0-9a-f]{16}}", one)
    app.router.add_post(r"/gallery/{id:[0-9a-f]{16}}/delete", delete)
