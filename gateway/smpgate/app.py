"""aiohttp app: Discord login, nginx auth_request endpoint, and the /connect bridge."""
from __future__ import annotations

import asyncio
import html
import logging
import secrets

import aiohttp
from aiohttp import web

from . import sessions
from .bridge import handle_connect
from .config import Config
from .db import DB, Player
from .discord import Discord, DiscordError

log = logging.getLogger("smpgate")

SESSION_COOKIE = "smp_session"
STATE_COOKIE = "smp_oauth_state"


# ---------------------------------------------------------------- helpers

def current_player(request: web.Request) -> Player | None:
    cfg: Config = request.app["cfg"]
    body = sessions.verify(cfg.session_secret, "session", request.cookies.get(SESSION_COOKIE),
                           cfg.session_days * 86400)
    if not body or not isinstance(body.get("uid"), str):
        return None
    return request.app["db"].get(body["uid"])


def game_url(cfg: Config) -> str:
    # The locked-down client ignores all URL parameters and always joins wss://<own origin>/connect
    # (client/smp-guard.js), so no ?server= / ?noupdate= is needed.
    return cfg.game_path


def _cookie_kwargs(cfg: Config) -> dict:
    return {"httponly": True, "secure": cfg.secure_cookies, "samesite": "Lax", "path": "/"}


def page(title: str, body: str, status: int = 200) -> web.Response:
    doc = f"""<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>{html.escape(title)}</title>
<style>
:root{{color-scheme:dark light;--bg:#0f1115;--fg:#e8e8ea;--muted:#9aa0a6;--card:#181b21;--accent:#5865f2}}
@media (prefers-color-scheme:light){{:root{{--bg:#f4f5f7;--fg:#111;--muted:#555;--card:#fff}}}}
body{{margin:0;min-height:100vh;display:grid;place-items:center;background:var(--bg);color:var(--fg);
font:16px/1.5 system-ui,-apple-system,Segoe UI,sans-serif;padding:16px;box-sizing:border-box}}
main{{background:var(--card);border-radius:14px;padding:32px;max-width:420px;width:100%;text-align:center;
box-shadow:0 4px 24px rgba(0,0,0,.2)}}
h1{{font-size:1.4rem;margin:0 0 8px}} p{{color:var(--muted);margin:8px 0 20px}}
a.btn{{display:inline-block;background:var(--accent);color:#fff;text-decoration:none;padding:12px 22px;
border-radius:10px;font-weight:600}} a.btn:hover{{filter:brightness(1.1)}}
small{{display:block;margin-top:18px;color:var(--muted)}} small a{{color:inherit}}
</style></head><body><main>{body}</main></body></html>"""
    return web.Response(text=doc, content_type="text/html", status=status,
                        headers={"Cache-Control": "no-store"})


# ---------------------------------------------------------------- routes

async def index(request: web.Request) -> web.StreamResponse:
    cfg: Config = request.app["cfg"]
    player = current_player(request)
    if player is None:
        return page("SMP", """<h1>SMP</h1><p>Log in with the Discord account that's in the server.
            The game loads right in your browser.</p><a class="btn" href="/login">Login with Discord</a>
            <small>Works in Chrome, Edge, Brave and Safari. Not Firefox.</small>""")
    if player.banned:
        return page("Banned", "<h1>You're banned</h1><p>Talk to the server owner.</p>", 403)
    try:
        member = await request.app["discord"].is_member(player.discord_id)
    except DiscordError:
        return page("Try again", "<h1>Discord isn't answering</h1><p>Try again in a minute.</p>", 503)
    if not member:
        return not_member_page()
    raise web.HTTPFound(game_url(cfg))


def not_member_page() -> web.Response:
    return page("Not in the server", """<h1>You're not in the Discord server</h1>
        <p>Only members of the Discord server can play. Join it, then try again.</p>
        <a class="btn" href="/login">Try again</a><small><a href="/logout">Use a different account</a></small>""", 403)


async def login(request: web.Request) -> web.StreamResponse:
    cfg: Config = request.app["cfg"]
    state = secrets.token_urlsafe(24)
    resp = web.HTTPFound(request.app["discord"].authorize_url(state))
    resp.set_cookie(STATE_COOKIE, sessions.sign(cfg.session_secret, "state", {"s": state}),
                    max_age=600, **_cookie_kwargs(cfg))
    raise resp


async def callback(request: web.Request) -> web.StreamResponse:
    cfg: Config = request.app["cfg"]
    q = request.query
    st = sessions.verify(cfg.session_secret, "state", request.cookies.get(STATE_COOKIE), 600)
    if not st or not q.get("state") or not secrets.compare_digest(st["s"], q["state"]):
        return page("Login expired", '<h1>Login expired</h1><p>Please try again.</p><a class="btn" href="/login">Login with Discord</a>', 400)
    if "error" in q or "code" not in q:
        return page("Login cancelled", '<h1>Login cancelled</h1><a class="btn" href="/login">Try again</a>', 400)
    discord: Discord = request.app["discord"]
    try:
        user = await discord.exchange_code(q["code"])
        member = await discord.is_member(user.id, force=True)
    except DiscordError as e:
        log.warning("login failed: %s", e)
        return page("Try again", '<h1>Discord login failed</h1><p>Try again in a minute.</p><a class="btn" href="/login">Retry</a>', 502)
    if not member:
        log.info("rejected non-member %s (%s)", user.username, user.id)
        return not_member_page()
    player = request.app["db"].login(user.id, user.username)
    if player.banned:
        return page("Banned", "<h1>You're banned</h1><p>Talk to the server owner.</p>", 403)
    log.info("login: %s -> %s", user.username, player.mc_name)
    resp = web.HTTPFound(game_url(cfg))
    resp.set_cookie(SESSION_COOKIE, sessions.sign(cfg.session_secret, "session", {"uid": user.id}),
                    max_age=cfg.session_days * 86400, **_cookie_kwargs(cfg))
    resp.del_cookie(STATE_COOKIE, path="/")
    raise resp


async def logout(request: web.Request) -> web.StreamResponse:
    resp = web.HTTPFound("/")
    resp.del_cookie(SESSION_COOKIE, path="/")
    raise resp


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
    return web.Response(status=204, headers={"X-SMP-Player": player.mc_name})


async def healthz(request: web.Request) -> web.Response:
    return web.Response(text="ok")


# ---------------------------------------------------------------- revocation

async def revocation_loop(app: web.Application) -> None:
    cfg: Config = app["cfg"]
    while True:
        await asyncio.sleep(cfg.recheck_seconds)
        for pid, conns in list(app["conns"].items()):
            player = app["db"].get(pid)
            try:
                ok = player is not None and not player.banned and await app["discord"].is_member(pid, force=True)
            except DiscordError:
                continue  # don't kick people because Discord hiccuped
            if not ok:
                name = player.mc_name if player else pid
                log.info("revoking %s: left Discord / banned / removed", name)
                for c in list(conns):
                    await c.kill("access revoked")


# ---------------------------------------------------------------- factory

def create_app(cfg: Config, discord: Discord | None = None, db: DB | None = None) -> web.Application:
    app = web.Application()
    app["cfg"] = cfg
    app["db"] = db or DB(cfg.db_path)
    app["conns"] = {}

    async def startup(app: web.Application) -> None:
        if discord is None:
            app["http"] = aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=10))
            app["discord"] = Discord(cfg, app["http"])
        else:
            app["discord"] = discord
        app["revoker"] = asyncio.create_task(revocation_loop(app))

    async def cleanup(app: web.Application) -> None:
        app["revoker"].cancel()
        for conns in list(app["conns"].values()):
            for c in list(conns):
                await c.kill("gateway shutting down")
        if "http" in app:
            await app["http"].close()

    app.on_startup.append(startup)
    app.on_cleanup.append(cleanup)
    app.router.add_get("/", index)
    app.router.add_get("/login", login)
    app.router.add_get("/callback", callback)
    app.router.add_get("/logout", logout)
    app.router.add_get("/_auth", auth_check)
    app.router.add_get("/connect", handle_connect)
    app.router.add_get("/healthz", healthz)
    from . import skins
    skins.setup(app)
    return app


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    cfg = Config.from_env()
    web.run_app(create_app(cfg), host=cfg.bind_host, port=cfg.bind_port, access_log=None)


if __name__ == "__main__":
    main()
