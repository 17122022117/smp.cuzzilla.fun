"""aiohttp app: Discord login, nginx auth_request endpoint, and the /connect bridge."""
from __future__ import annotations

import asyncio
import html
import logging
import re
import secrets
import time
from pathlib import Path

import aiohttp
from aiohttp import web

from . import sessions
from . import stats as stats_page
from .backup import backup_loop
from .bridge import handle_connect
from .voice import Relay, handle_positions, handle_voice
from .config import Config
from .db import DB, Player
from .discord import Discord, DiscordError

log = logging.getLogger("smpgate")

SESSION_COOKIE = "smp_session"          # plain http (dev, tests)
STATE_COOKIE = "smp_oauth_state"
LOGIN_LIMIT = (20, 300)                 # /login + /callback per IP: 20 per 5 min (each callback costs a Discord call)


def session_cookie(cfg) -> str:
    # https: the __Host- prefix means only this exact host can set it (no cookie tossing from other cuzzilla.fun hosts)
    return "__Host-" + SESSION_COOKIE if cfg.secure_cookies else SESSION_COOKIE


def state_cookie(cfg) -> str:
    return "__Host-" + STATE_COOKIE if cfg.secure_cookies else STATE_COOKIE


def rate_limited(request: web.Request) -> bool:
    from .bridge import client_ip
    n, window = LOGIN_LIMIT
    now = time.monotonic()
    hits = request.app["login_hits"]
    if len(hits) > 10000:
        for k in [k for k, v in hits.items() if not v or now - v[-1] > window]:
            del hits[k]
    q = hits.setdefault(client_ip(request), [])
    q[:] = [t for t in q if now - t < window]
    if len(q) >= n:
        return True
    q.append(now)
    return False


# ---------------------------------------------------------------- helpers

def current_player(request: web.Request) -> Player | None:
    cfg: Config = request.app["cfg"]
    body = sessions.verify(cfg.session_secret, "session", request.cookies.get(session_cookie(cfg)),
                           cfg.session_days * 86400)
    if not body or not isinstance(body.get("uid"), str):
        return None
    db = request.app["db"]
    if body.get("g", 0) != db.session_gen(body["uid"]):      # ended with `players logout`
        return None
    return db.get(body["uid"])


def game_url(cfg: Config) -> str:
    # The locked-down client ignores all URL parameters and always joins wss://<own origin>/connect
    # (client/smp-guard.js), so no ?server= / ?noupdate= is needed.
    return cfg.game_path


def _cookie_kwargs(cfg: Config) -> dict:
    return {"httponly": True, "secure": cfg.secure_cookies, "samesite": "Lax", "path": "/"}


REPO_URL = "https://github.com/17122022117/smp.cuzzilla.fun"
WORDMARK = '<p class="wordmark" aria-label="smp.cuzzilla.fun"><i>SMP.</i>CUZZILLA<span>.FUN</span></p>'
# a lone chair, the teaser's motif (stroke-only, no inline style attributes: CSP style-src 'self')
CHAIR = ('<svg class="chair" viewBox="0 0 64 64" aria-hidden="true"><g fill="none" stroke="#4f7a52" stroke-width="3" '
         'stroke-linecap="round"><path d="M18 6v38M46 6v38M14 28h8M42 28h8M20 44l24 14M44 44L20 58"/></g>'
         '<rect x="19" y="9" width="26" height="14" fill="#2d4430"/></svg>')
DISCORD_ICON = ('<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M20.3 4.4A19.8 19.8 0 0 0 15.4 3l-.6 1.3a18.4 18.4 0 0 0-5.6 0L8.6 3'
                'a19.7 19.7 0 0 0-4.9 1.5C.6 9 0 13.5.3 17.9a19.9 19.9 0 0 0 6 3.1l1.3-2.1a12.9 12.9 0 0 1-2-1l.5-.4a14.2 14.2 0 0 0 '
                '12.2 0l.5.4c-.6.4-1.3.7-2 1l1.3 2.1a19.8 19.8 0 0 0 6-3.1c.5-5.1-.8-9.5-3.8-13.5ZM8.7 15.2c-1.2 0-2.1-1.1-2.1-2.4s.9-2.4 '
                '2.1-2.4 2.2 1.1 2.1 2.4c0 1.3-.9 2.4-2.1 2.4Zm6.6 0c-1.2 0-2.1-1.1-2.1-2.4s.9-2.4 2.1-2.4 2.2 1.1 2.1 2.4c0 1.3-.9 2.4-2.1 '
                '2.4Z"/></svg>')
PAGE_CSP = ("default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self'; form-action 'self'; "
            "base-uri 'none'; frame-ancestors 'none'")


def guild_label(cfg: Config) -> str:
    """'the <b>NAME</b> Discord server' (GUILD_NAME), or just 'the Discord server'. The Discord server is a friend's
    server with its own name: it is NOT called smp.cuzzilla.fun."""
    name = (cfg.guild_name or "").strip()
    return f"the <b>{html.escape(name)}</b> Discord server" if name else "the Discord server"


def discord_button(label: str = "Enter with Discord") -> str:
    return f'<a class="btn discord" href="/login">{DISCORD_ICON}<span>{html.escape(label)}</span></a>'


def page(title: str, body: str, status: int = 200, kicker: str = "Incoming transmission", tone: str = "") -> web.Response:
    """Every gateway page: the smp.cuzzilla.fun frame (brand/gate.css). `body` is trusted HTML built here, never user input."""
    tone_cls = f" {tone}" if tone else ""
    doc = f"""<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>{html.escape(title)} · smp.cuzzilla.fun</title>
<meta name="theme-color" content="#050607"><meta name="robots" content="noindex">
<link rel="icon" href="/brand/favicon.svg" type="image/svg+xml"><link rel="icon" href="/brand/favicon.png" type="image/png">
<link rel="stylesheet" href="/brand/gate.css">
<script src="/brand/check.js" defer></script>
</head><body><main>
{CHAIR}
<p class="kicker{tone_cls}">{html.escape(kicker)}</p>
{body}
</main>
<footer><a href="{REPO_URL}" rel="noopener noreferrer" target="_blank">smp.cuzzilla.fun on GitHub</a></footer>
</body></html>"""
    return web.Response(text=doc, content_type="text/html", status=status,
                        headers={"Cache-Control": "no-store", "Content-Security-Policy": PAGE_CSP,
                                 "X-Content-Type-Options": "nosniff", "Referrer-Policy": "same-origin"})


def message(title: str, text: str, actions: str = "", status: int = 200, kicker: str = "Signal lost", tone: str = "warn") -> web.Response:
    body = f'<h1 class="title">{html.escape(title)}</h1><p class="lead">{text}</p>{actions}'
    return page(title, body, status, kicker, tone)


# ---------------------------------------------------------------- brand assets (allowlist, no directory serving)

def _brand_dir() -> Path:
    here = Path(__file__).resolve().parent
    for d in (here.parent / "brand", here.parents[1] / "brand"):  # /app/brand in the image, <repo>/brand locally
        if d.is_dir():
            return d
    return here.parent / "brand"


BRAND_FILES = {
    "gate.css": "text/css",
    "check.js": "text/javascript",
    "plots.js": "text/javascript",
    "favicon.svg": "image/svg+xml",
    "favicon.png": "image/png",
    "fonts/anton.woff2": "font/woff2",
    "fonts/jetbrains-mono.woff2": "font/woff2",
}


async def brand_asset(request: web.Request) -> web.StreamResponse:
    name = request.match_info["name"]
    ctype = BRAND_FILES.get(name)
    if ctype is None:
        raise web.HTTPNotFound()
    f = request.app["brand_dir"] / name
    if not f.is_file():
        raise web.HTTPNotFound()
    return web.Response(body=f.read_bytes(), content_type=ctype,
                        headers={"Cache-Control": "public, max-age=86400", "X-Content-Type-Options": "nosniff"})


# ---------------------------------------------------------------- routes

async def index(request: web.Request) -> web.StreamResponse:
    cfg: Config = request.app["cfg"]
    player = current_player(request)
    if player is None:
        return page("Enter", WORDMARK + f"""<p class="lead">Sign in with the Discord account that's in
            {guild_label(cfg)}. The game runs right here in your browser.</p>""" + discord_button()
            + '<p class="note">Chrome · Edge · Brave · Safari. Not Firefox.</p>')
    if player.banned:
        return banned_page()
    try:
        member = await request.app["discord"].is_member(player.discord_id)
    except DiscordError:
        return message("Discord isn't answering", "We couldn't reach Discord to check your membership. Try again in a minute.",
                       discord_button("Try again"), 503)
    if not member:
        return not_member_page(cfg)
    if gate_shut(cfg, player.discord_id):
        return opening_page(cfg)
    raise web.HTTPFound(game_url(cfg))


def gate_shut(cfg: Config, discord_id: str) -> bool:
    """Launch preparation (tools/launch.py): the SMP stays shut until the launch job lifts the gate (never by the clock
    alone: a moved date must not open it early). The owner always gets in."""
    return bool(cfg.opens_at) and not (cfg.owner_id and discord_id == cfg.owner_id)


def opening_page(cfg: Config) -> web.Response:
    left = max(0, int(cfg.opens_at - time.time()))
    h, m = divmod(left // 60, 60)
    when = f"in {h} h {m:02d} min" if left >= 60 else "any minute now"
    return message("The season is almost here",
                   f"The world is being made. <b>smp.cuzzilla.fun</b> opens {when}. Until then, last year's world and the "
                   "kitpvp arena are open.",
                   '<a class="btn" href="/season0/">Visit season 0</a> <a class="btn" href="/kitpvp/">KitPvP arena</a>', 200, "Opening soon", "")


async def stats(request: web.Request) -> web.StreamResponse:
    """/stats: leaderboards for this season + season 0 (members only, like the game)."""
    cfg: Config = request.app["cfg"]
    player = current_player(request)
    if player is None or player.banned:
        raise web.HTTPFound("/")
    try:
        if not await request.app["discord"].is_member(player.discord_id):
            return not_member_page(cfg)
    except DiscordError:
        return message("Discord isn't answering", "Try again in a minute.", "", 503)
    which = {"0": "museum", "kitpvp": "kitpvp", "fps": "fps", "race": "race", "brawl": "brawl"}.get(request.query.get("s", ""), "smp")
    if which == "race" and not cfg_race_live(cfg):
        which = "smp"                            # racing isn't open yet (RACE_LIVE): no tab, no page
    if which == "brawl" and not cfg.brawl_live:
        which = "smp"                            # the same (BRAWL_LIVE)
    return page("Stats", stats_page.render(request.app, player.mc_name, which), 200, "The numbers")


def not_member_page(cfg: Config) -> web.Response:
    return message("Not in the Discord", f"Only members of {guild_label(cfg)} can play. Join it, then try again.",
                   discord_button("Try again") + '<a class="alt" href="/logout">Use a different Discord account</a>',
                   403, "Access denied", "bad")


def banned_page() -> web.Response:
    return message("You will not return", "You're banned from <b>smp.cuzzilla.fun</b>. Talk to the server owner.",
                   '<a class="alt" href="/logout">Use a different Discord account</a>', 403, "Access revoked", "bad")


def too_many() -> web.Response:
    return message("Slow down", "Too many login attempts from here. Wait a few minutes and try again.", "", 429)


async def login(request: web.Request) -> web.StreamResponse:
    cfg: Config = request.app["cfg"]
    if rate_limited(request):
        return too_many()
    state = secrets.token_urlsafe(24)
    resp = web.HTTPFound(request.app["discord"].authorize_url(state))
    resp.set_cookie(state_cookie(cfg), sessions.sign(cfg.session_secret, "state", {"s": state}),
                    max_age=600, **_cookie_kwargs(cfg))
    raise resp


async def callback(request: web.Request) -> web.StreamResponse:
    cfg: Config = request.app["cfg"]
    q = request.query
    if rate_limited(request):
        return too_many()
    st = sessions.verify(cfg.session_secret, "state", request.cookies.get(state_cookie(cfg)), 600)
    # bytes: compare_digest raises on non-ASCII str (a crafted ?state= was a 500)
    if (not st or not isinstance(st.get("s"), str) or not q.get("state")
            or not secrets.compare_digest(st["s"].encode(), q["state"].encode())):
        return message("Login expired", "That login took too long or came from another tab. Start again.", discord_button("Try again"), 400)
    used = request.app["used_states"]
    now = time.monotonic()
    for k in [k for k, t in used.items() if now - t > 700]:
        del used[k]
    if st["s"] in used:                          # a state works once (a replayed callback URL is refused)
        return message("Login expired", "That login link was already used. Start again.", discord_button("Try again"), 400)
    used[st["s"]] = now
    if "error" in q or "code" not in q:
        return message("Login cancelled", "Discord didn't confirm the login.", discord_button("Try again"), 400)
    discord: Discord = request.app["discord"]
    try:
        user = await discord.exchange_code(q["code"])
        member = await discord.is_member(user.id, force=True)
    except DiscordError as e:
        log.warning("login failed: %s", e)
        return message("Discord login failed", "Discord didn't answer properly. Try again in a minute.", discord_button("Try again"), 502)
    if not member:
        log.info("rejected non-member %s (%s)", user.username, user.id)
        return not_member_page(cfg)
    player = request.app["db"].login(user.id, user.username)
    if player.banned:
        return banned_page()
    log.info("login: %s -> %s", user.username, player.mc_name)
    resp = web.HTTPFound(game_url(cfg))
    resp.set_cookie(session_cookie(cfg), sessions.sign(cfg.session_secret, "session",
                                                       {"uid": user.id, "g": request.app["db"].session_gen(user.id)}),
                    max_age=cfg.session_days * 86400, **_cookie_kwargs(cfg))
    resp.del_cookie(state_cookie(cfg), path="/")
    raise resp


async def logout(request: web.Request) -> web.StreamResponse:
    """GET shows a button, POST (same origin only) logs out: a link or image on another site can't log anyone out."""
    cfg: Config = request.app["cfg"]
    if request.method != "POST":
        return message("Switch account", "Log out here, then enter again with the other Discord account.",
                       '<form method="post" action="/logout"><button class="btn" type="submit">Log out</button></form>',
                       200, kicker="Signal", tone="")
    if request.headers.get("Origin") != cfg.origin:
        return web.Response(status=403, text="bad origin")
    resp = web.HTTPFound("/")
    resp.del_cookie(session_cookie(cfg), path="/")
    raise resp


async def connect_status(request: web.Request) -> web.Response:
    """The game client asks this after a failed connect (the WebSocket handshake can't carry a reason): a permanent
    reason stops its endless retrying and is shown to the player; "ok" (incl. Discord down) means keep retrying."""
    from .bridge import side_host
    cfg: Config = request.app["cfg"]
    player = current_player(request)
    if player is None:
        return web.json_response({"ok": False, "reason": "Your login ran out. Reload the page to log in again."})
    if player.banned:
        return web.json_response({"ok": False, "reason": "You're banned from smp.cuzzilla.fun."})
    if side_host(cfg, request.query.get("path", "/connect")) is None and gate_shut(cfg, player.discord_id):
        return web.json_response({"ok": False, "reason": "The season isn't open yet. Check smp.cuzzilla.fun for the countdown."})
    try:
        if not await request.app["discord"].is_member(player.discord_id):
            return web.json_response({"ok": False, "reason": "You're not in the Discord server anymore."})
    except DiscordError:
        pass
    return web.json_response({"ok": True})


async def auth_check(request: web.Request) -> web.Response:
    """nginx auth_request target for the static game files."""
    player = current_player(request)
    if player is None or player.banned:
        return web.Response(status=401)
    try:
        if not await request.app["discord"].is_member(player.discord_id):
            return web.Response(status=401)
    except DiscordError:
        return web.Response(status=503)
    if request.headers.get("X-SMP-Area") == "race" and not cfg_race_live(request.app["cfg"]):
        return web.Response(status=403)          # nginx shows /race-closed (racing isn't open yet: RACE_LIVE)
    area = request.headers.get("X-SMP-Area")
    from . import plots
    page = side_page(request)
    if area in ("race", "side") and page and not await request.app[page].up():
        return web.Response(status=403)          # the page only, never the game's files: nginx shows /race-closed or /side-closed ("isn't answering")
    if area in ("plots", "plots-page", "brawl", "brawl-page"):   # the page itself only once the server is awake (nginx: /plots-wait)
        name = area.removesuffix("-page")
        if not plots.live(request.app["cfg"], name) or area.endswith("-page") and not await request.app[name].up():
            return web.Response(status=403)
    return web.Response(status=204, headers={"X-SMP-Player": player.mc_name})


def cfg_race_live(cfg) -> bool:
    return bool(getattr(cfg, "race_live", False))


def side_page(request: web.Request) -> str:
    """Whose game page nginx asks about ("race", "fps", "kitpvp"), "" for a file of the game or any other address."""
    m = re.fullmatch(r"/(race|fps|kitpvp)/(index\.html)?", request.headers.get("X-SMP-Uri", "").split("?")[0])
    return m[1] if m else ""


async def side_closed(request: web.Request) -> web.Response:
    """nginx's page for /fps/ and /kitpvp/ while that server doesn't answer."""
    from . import plots
    name = side_page(request)
    if name not in ("fps", "kitpvp"):
        raise web.HTTPNotFound()
    return await plots.pages(next(p for p in plots.PLACES if p.name == name))[0](request)


async def race_closed(request: web.Request) -> web.Response:
    """nginx's page for /race/ while racing isn't open (RACE_LIVE off) or doesn't answer: never a dead link or a broken game page."""
    if cfg_race_live(request.app["cfg"]):
        from . import plots
        return await plots.pages(plots.RACE)[0](request)
    return message("Racing isn't open yet", "The track isn't open yet. It will show up in the pause menu's "
                   "<b>Server Links</b> when it does.", '<a class="alt" href="/">Back to smp.cuzzilla.fun</a>', 404,
                   "Not open yet")


def revoker_problem(app: web.Application, now: float | None = None) -> str | None:
    """None when the revocation loop is alive and finished a round recently, else why not."""
    task = app["revoker_state"]["task"]
    if task is None or task.done():
        return "revoker dead"
    now = time.monotonic() if now is None else now
    if now - app["revoker_state"]["ok_at"] > 3 * app["cfg"].recheck_seconds + 60:
        return "revoker stale"
    return None


async def healthz(request: web.Request) -> web.Response:
    problem = revoker_problem(request.app)
    if problem:
        return web.Response(status=503, text=problem)
    return web.Response(text="ok")


# ---------------------------------------------------------------- revocation

async def revocation_round(app: web.Application) -> None:
    """Kick every game and voice connection whose player is banned, gone from the DB or no longer a member."""
    by_id: dict[str, set] = {pid: set(conns) for pid, conns in app["conns"].items()}
    for pid, conns in app["voice_conns"].items():
        by_id.setdefault(pid, set()).update(conns)
    for pid, conns in by_id.items():
        try:
            player = app["db"].get(pid)
            ok = player is not None and not player.banned and await app["discord"].is_member(pid, force=True)
        except DiscordError:
            continue  # don't kick people because Discord hiccuped
        except Exception:
            log.exception("revocation check failed for %s", pid)
            continue
        if not ok:
            name = player.mc_name if player else pid
            log.info("revoking %s: left Discord / banned / removed", name)
            for c in list(conns):
                try:
                    await c.kill("access revoked")
                except Exception:
                    log.exception("could not close a connection of %s", name)


def members_file(cfg) -> Path:
    return Path(cfg.db_path).resolve().parent / "members.json"


def save_members(app: web.Application) -> None:
    d = app["discord"]
    if not hasattr(d, "dump"):
        return
    import json
    import os
    p = members_file(app["cfg"])
    tmp = p.with_suffix(".tmp")
    try:
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w") as f:
            json.dump(d.dump(), f)
        tmp.replace(p)
    except OSError as e:
        log.warning("membership cache not saved: %s", e)


async def revocation_loop(app: web.Application) -> None:
    cfg: Config = app["cfg"]
    while True:
        await asyncio.sleep(cfg.recheck_seconds)
        try:
            await revocation_round(app)
        except Exception:
            log.exception("revocation round failed")
            continue
        app["revoker_state"]["ok_at"] = time.monotonic()
        save_members(app)


def start_revoker(app: web.Application) -> None:
    """Run the revocation loop; if it ever dies, log it and start it again (healthz reports a dead/stale one)."""
    task = asyncio.create_task(revocation_loop(app))
    app["revoker_state"]["task"] = task

    def on_done(t: asyncio.Task) -> None:
        if t.cancelled() or app["revoker_state"]["shutting_down"]:
            return
        log.error("revocation loop died (%r); restarting it", t.exception())
        start_revoker(app)
    task.add_done_callback(on_done)


# ---------------------------------------------------------------- factory

def create_app(cfg: Config, discord: Discord | None = None, db: DB | None = None) -> web.Application:
    app = web.Application()
    app["cfg"] = cfg
    app["db"] = db or DB(cfg.db_path)
    app["conns"] = {}
    app["login_hits"] = {}    # ip -> recent /login + /callback times (rate limit)
    app["used_states"] = {}   # OAuth states already used (single use), pruned after their 10 min life
    app["voice_conns"] = {}   # discord id -> voice sockets, revoked like game connections
    app["revoker_state"] = {"ok_at": time.monotonic(), "shutting_down": False, "task": None}  # mutated after start
    app["voice"] = Relay()
    stats_page.load(app)
    app["brand_dir"] = _brand_dir()
    from . import uploads
    uploads.start(app)                      # its own worker: uploads never queue in front of the bridge's DNS lookups

    async def startup(app: web.Application) -> None:
        if discord is None:
            app["http"] = aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=10))
            app["discord"] = Discord(cfg, app["http"])
        else:
            app["discord"] = discord
        try:                                     # members seen before the restart keep their grace period
            import json
            n = app["discord"].load(json.loads(members_file(cfg).read_text())) if hasattr(app["discord"], "load") else 0
            log.info("membership cache: %d member(s) restored", n)
        except (OSError, ValueError):
            pass
        start_revoker(app)
        app["backup"] = asyncio.create_task(backup_loop(app))
        from . import gallery
        try:
            n = gallery.sweep(app)
            if n:
                log.info("gallery: %d file(s) without a row moved to swept/ (kept %d days)", n, gallery.SWEPT_DAYS)
        except OSError as e:
            log.warning("gallery sweep failed: %r", e)

    async def cleanup(app: web.Application) -> None:
        app["revoker_state"]["shutting_down"] = True
        app["revoker_state"]["task"].cancel()
        app["backup"].cancel()
        uploads.stop(app)
        for conns in list(app["conns"].values()):
            for c in list(conns):
                await c.kill("gateway shutting down")
        if "http" in app:
            await app["http"].close()
        save_members(app)
        app["db"].close()

    app.on_startup.append(startup)
    app.on_cleanup.append(cleanup)
    app.router.add_get("/", index)
    app.router.add_get("/login", login)
    app.router.add_get("/callback", callback)
    app.router.add_get("/logout", logout)
    app.router.add_post("/logout", logout)
    app.router.add_get("/_auth", auth_check)
    app.router.add_get("/race-closed", race_closed)
    app.router.add_get("/side-closed", side_closed)
    app.router.add_get("/connect-status", connect_status)
    app.router.add_get("/connect", handle_connect)
    app.router.add_get("/connect/season0", handle_connect)   # Season 0 museum server (bridge picks the host)
    app.router.add_get("/connect/kitpvp", handle_connect)    # KitPvP arena server (bridge picks the host)
    app.router.add_get("/connect/fps", handle_connect)       # FPS deathmatch server (guns test range)
    app.router.add_get("/connect/race", handle_connect)      # racing server (docs/RACING-PLAN.md)
    app.router.add_get("/connect/plots", handle_connect)     # the plot server (docs/PLOTWORLD-PLAN.md)
    app.router.add_get("/connect/brawl", handle_connect)     # Brawl (docs/BRAWL-PLAN.md)
    app.router.add_get("/voice", handle_voice)                # proximity voice (voice.py)
    app.router.add_post("/internal/voice/positions", handle_positions)  # smp-polish only (docker network)
    app.router.add_post("/internal/stats", stats_page.handle_post)      # smp-polish only (docker network)
    app.router.add_get("/internal/summary", stats_page.handle_summary)  # the bot's slash commands (docker network)
    app.router.add_get("/stats", stats)
    app.router.add_get("/healthz", healthz)
    app.router.add_get("/brand/{name:.+}", brand_asset)
    from . import skins
    skins.setup(app)
    from . import gallery
    gallery.setup(app)
    from . import schematics
    schematics.setup(app)
    from . import builds
    builds.setup(app)
    from . import plots
    plots.setup(app)
    from . import inputs
    inputs.setup(app)
    from . import browse                    # the skins and schematics to browse in the game (docs/BROWSE-PLAN.md)
    browse.setup(app)
    return app


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    cfg = Config.from_env()
    web.run_app(create_app(cfg), host=cfg.bind_host, port=cfg.bind_port, access_log=None)


if __name__ == "__main__":
    main()
