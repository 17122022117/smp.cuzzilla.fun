"""/connect: authenticated WebSocket <-> Velocity TCP bridge."""
from __future__ import annotations

import asyncio
import logging

from aiohttp import WSMsgType, web

from . import mcproto
from .discord import DiscordError

log = logging.getLogger("smpgate.bridge")

FIRST_MESSAGE_TIMEOUT = 15
CONNECT_TIMEOUT = 10
PREAMBLE_TIMEOUT = 20       # handshake + Login Start must be through by then (no half-open slowloris sockets)
MAX_PER_PLAYER = 4          # simultaneous /connect sockets per Discord account (a game + a status ping + slack)
MAX_PER_IP = 12             # per address (a few friends behind one router)


class Conn:
    def __init__(self, ws: web.WebSocketResponse, name: str = "", server: str = "smp"):
        self.ws = ws
        self.writer: asyncio.StreamWriter | None = None
        self.name = name        # bound Minecraft name
        self.server = server    # "smp", "museum", "kitpvp", "fps", "race", "plots" or "brawl": whose voice positions may speak for this player
        self.ip = ""

    async def kill(self, reason: str) -> None:
        log.info("closing connection: %s", reason)
        if self.writer is not None:
            self.writer.close()
        await self.ws.close(code=4003, message=reason[:120].encode())


def client_ip(request: web.Request) -> str:
    # nginx sets X-Real-IP. The gateway port is only reachable from nginx (published on 127.0.0.1). Anything that
    # isn't an IP address (never sent by nginx) falls back instead of crashing the PROXY header.
    import ipaddress
    for ip in (request.headers.get("X-Real-IP"), request.remote):
        try:
            return str(ipaddress.ip_address((ip or "").strip()))
        except ValueError:
            continue
    return "127.0.0.1"


def side_host(cfg, path: str) -> str | None:
    """The handshake host of a side server (/connect/season0, /connect/kitpvp, /connect/brawl …), or None for the SMP itself. Side
    servers stay open while the launch gate keeps the SMP shut."""
    tail = path.rstrip("/").rsplit("/", 1)[-1]
    return {"season0": cfg.museum_host, "kitpvp": cfg.kitpvp_host, "fps": cfg.fps_host,
            "race": cfg.race_host, "plots": getattr(cfg, "plots_host", ""),
            "brawl": getattr(cfg, "brawl_host", "")}.get(tail)


def server_of(path: str) -> str:
    return {"season0": "museum", "kitpvp": "kitpvp", "fps": "fps", "race": "race",
            "plots": "plots", "brawl": "brawl"}.get(path.rstrip("/").rsplit("/", 1)[-1], "smp")


async def handle_connect(request: web.Request) -> web.StreamResponse:
    from .app import current_player  # avoid an import cycle

    app = request.app
    cfg = app["cfg"]

    # Cookie-authenticated WebSockets must check Origin, or any website could open one as the player.
    if request.headers.get("Origin") != cfg.origin:
        return web.Response(status=403, text="bad origin")
    player = current_player(request)
    if player is None:
        return web.Response(status=401, text="not logged in")
    if player.banned:
        return web.Response(status=403, text="banned")
    from .app import gate_shut
    side = side_host(cfg, request.path)
    if side is None and gate_shut(cfg, player.discord_id):
        return web.Response(status=403, text="the season isn't open yet")
    if request.path == "/connect/race" and not getattr(cfg, "race_live", False):
        return web.Response(status=403, text="racing isn't open yet")
    if request.path == "/connect/plots":
        if not getattr(cfg, "plots_live", False):
            return web.Response(status=403, text="the plots aren't open yet")
    if request.path == "/connect/brawl" and not getattr(cfg, "brawl_live", False):
        return web.Response(status=403, text="Brawl isn't open yet")
    try:
        if not await app["discord"].is_member(player.discord_id):
            return web.Response(status=403, text="not in the Discord server")
    except DiscordError:
        return web.Response(status=503, text="Discord unavailable, try again")

    sleeper = server_of(request.path)
    if sleeper in ("plots", "brawl") and not await app[sleeper].up():
        await app[sleeper].want()                      # a tab from before it went to sleep: it starts, the page asks again
        return web.Response(status=503, text="the plots are waking up" if sleeper == "plots" else "Brawl is waking up")

    conns: dict[str, set[Conn]] = app["conns"]
    ip = client_ip(request)
    if len(conns.get(player.discord_id, ())) >= MAX_PER_PLAYER or \
            sum(1 for cs in conns.values() for c in cs if getattr(c, "ip", None) == ip) >= MAX_PER_IP:
        log.warning("%s (%s): too many connections", player.mc_name, ip)
        return web.Response(status=429, text="too many connections")

    ws = web.WebSocketResponse(heartbeat=30, max_msg_size=8 * 1024 * 1024)
    await ws.prepare(request)

    # webcraft's first attempt on a URL speaks Eaglercraft ("Accept: MOTD" text or a 0x01 0x02 binary
    # frame). Closing makes it fall back to raw Minecraft-over-WebSocket, which it then caches.
    try:
        first = await ws.receive(timeout=FIRST_MESSAGE_TIMEOUT)
    except asyncio.TimeoutError:
        await ws.close()
        return ws
    if first.type != WSMsgType.BINARY or not mcproto.is_handshake_start(first.data):
        await ws.close(code=1000, message=b"raw")
        return ws

    # /connect/season0, /connect/kitpvp, /connect/brawl … (the site's /season0/, /kitpvp/, /brawl/ pages): side servers next to the SMP. The
    # handshake address is the only routing signal Velocity sees (forced host); login and identity are identical.
    host = side or cfg.forward_host
    rewriter = mcproto.LoginRewriter(player.mc_name, host, cfg.velocity_port)
    try:
        out = rewriter.feed(first.data)
    except mcproto.ProtocolError as e:
        log.warning("protocol error from %s (%s): %s", player.mc_name, client_ip(request), e)
        await ws.close(code=1008, message=b"protocol error")
        return ws

    try:
        reader, writer = await asyncio.wait_for(
            asyncio.open_connection(cfg.velocity_host, cfg.velocity_port), CONNECT_TIMEOUT)
    except (OSError, asyncio.TimeoutError) as e:
        log.error("cannot reach velocity at %s:%s: %s", cfg.velocity_host, cfg.velocity_port, e)
        await ws.close(code=1011, message=b"server offline")
        return ws

    conn = Conn(ws, player.mc_name, server_of(request.path))
    conn.writer = writer
    conn.ip = ip
    conns.setdefault(player.discord_id, set()).add(conn)
    logged_intent = False

    def preamble_deadline() -> None:
        if not rewriter.done:
            log.warning("%s (%s): no login within %d s, closing", player.mc_name, ip, PREAMBLE_TIMEOUT)
            writer.close()
            asyncio.ensure_future(ws.close(code=1008, message=b"too slow"))
    deadline = asyncio.get_running_loop().call_later(PREAMBLE_TIMEOUT, preamble_deadline)

    def log_intent() -> None:
        nonlocal logged_intent
        if not logged_intent and rewriter.done:
            logged_intent = True
            if rewriter.intent == mcproto.INTENT_STATUS:
                log.debug("status ping from %s", player.mc_name)
            else:
                typed = rewriter.client_name
                log.info("%s (discord %s, %s) joining%s", player.mc_name, player.discord_id, ip,
                         f" [client typed {typed!r}]" if typed and typed != player.mc_name else "")

    async def ws_to_tcp() -> None:
        if cfg.proxy_protocol:
            writer.write(mcproto.proxy_v2_header(ip, 0))
        writer.write(out)
        log_intent()
        await writer.drain()
        async for msg in ws:
            if msg.type == WSMsgType.BINARY:
                writer.write(rewriter.feed(msg.data))
                log_intent()
                await writer.drain()
            elif msg.type in (WSMsgType.CLOSE, WSMsgType.ERROR):
                break
            # text frames after the handshake are meaningless in raw mode; ignore

    async def tcp_to_ws() -> None:
        while True:
            data = await reader.read(65536)
            if not data:
                break
            held = rewriter.server_spoke()  # first reply: client bytes held since the Login Start may flow now
            if held:
                writer.write(held)
            await ws.send_bytes(data)

    tasks = [asyncio.create_task(ws_to_tcp()), asyncio.create_task(tcp_to_ws())]
    try:
        done, pending = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        for t in done:
            exc = t.exception()
            if isinstance(exc, mcproto.ProtocolError):
                log.warning("protocol error from %s (%s): %s", player.mc_name, ip, exc)
            elif exc is not None and not isinstance(exc, (ConnectionError, asyncio.CancelledError)):
                log.warning("bridge error for %s: %r", player.mc_name, exc)
    finally:
        deadline.cancel()
        for t in tasks:
            t.cancel()
        writer.close()
        if not ws.closed:
            await ws.close()
        s = conns.get(player.discord_id)
        if s is not None:
            s.discard(conn)
            if not s:
                conns.pop(player.discord_id, None)
    return ws
