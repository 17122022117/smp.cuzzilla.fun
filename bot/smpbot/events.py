"""Internal HTTP endpoint for smp-polish (docker network only) + the outbox that batches game chat for Discord."""
from __future__ import annotations

import asyncio
import hmac
import logging
from typing import Awaitable, Callable

from aiohttp import web

from . import voice

log = logging.getLogger("smpbot.events")
MAX_DISCORD = 2000


class Outbox:
    """Collects chat lines and sends them in as few Discord messages as possible (Discord: 5 msgs / 5 s / channel)."""

    def __init__(self, send: Callable[[str], Awaitable[None]], max_pending: int = 200):
        self.send = send
        self.pending: list[str] = []
        self.max_pending = max_pending

    def add(self, line: str) -> None:
        if len(self.pending) >= self.max_pending:
            return  # Discord is down or way behind: drop rather than flood later
        self.pending.append(line[: MAX_DISCORD - 1])

    @staticmethod
    def pack(lines: list[str]) -> list[str]:
        msgs, cur = [], ""
        for l in lines:
            if cur and len(cur) + 1 + len(l) > MAX_DISCORD:
                msgs.append(cur)
                cur = l
            else:
                cur = f"{cur}\n{l}" if cur else l
        if cur:
            msgs.append(cur)
        return msgs

    async def flush(self) -> None:
        lines, self.pending = self.pending, []
        for m in self.pack(lines):
            try:
                await self.send(m)
            except Exception as e:  # noqa: BLE001 - keep the loop alive whatever Discord does
                log.warning("Discord send failed: %r", e)

    async def run(self, interval: float = 1.0) -> None:
        while True:
            await asyncio.sleep(interval)
            if self.pending:
                await self.flush()


SEND_TIMEOUT = 20  # seconds; launch.py waits 30


def make_app(secret: str, outbox: Outbox, post: Callable[[str], Awaitable[None]],
             notify: Callable[[str], Awaitable[None]] | None = None) -> web.Application:
    """notify: owner notes from smp-polish (season guard, lag watch) -> the owner's DMs, never the public channel."""
    async def event(req: web.Request) -> web.Response:
        if not hmac.compare_digest(req.headers.get("X-SMP-Secret", "").encode(), secret.encode()):
            return web.Response(status=403)
        try:
            d = await req.json()
            kind = d["type"]
            if kind == "chat":
                name, msg = str(d["name"])[:32], str(d["msg"])[:512]
                flair = str(d["flair"])[:32] if d.get("flair") else None
                if msg.strip():
                    outbox.add(voice.chat_line(name, msg, flair))
            elif kind == "daily":
                raw = d.get("lines") or []
                day, length = d["day"], d["length"]
                if not isinstance(raw, list) or not all(isinstance(v, int) and not isinstance(v, bool) and 0 <= v < 10000
                                                        for v in (day, length)):
                    return web.Response(status=400)
                lines = [str(l)[:300] for l in raw][:10]
                asyncio.create_task(post(voice.recap(day, length, lines)))
            elif kind == "announce":
                # launch day (tools/launch.py): a public line in the bot channel
                # awaited: the caller (launch.py) must learn when the post did NOT go out (502) and fall back
                note = str(d["text"]).strip()[:500]
                if note:
                    try:
                        if d.get("everyone") is True:      # launch only: the ping is added here, never from the text
                            await asyncio.wait_for(post("@everyone ▚ **smp.cuzzilla.fun** · " + note, everyone=True), SEND_TIMEOUT)
                        else:
                            await asyncio.wait_for(post("▚ **smp.cuzzilla.fun** · " + note), SEND_TIMEOUT)
                    except Exception as e:
                        log.warning("announce failed: %r", e)
                        return web.Response(status=502)
            elif kind == "admin":
                note = str(d["text"])[:500]
                log.info("owner note: %s", note)
                if notify is not None and note.strip():
                    try:
                        ok = await asyncio.wait_for(notify("▚ smp.cuzzilla.fun: " + note), SEND_TIMEOUT)
                    except Exception as e:
                        log.warning("owner note failed: %r", e)
                        ok = False
                    if ok is False:
                        return web.Response(status=502)
            else:
                return web.Response(status=400)
        except (ValueError, KeyError, TypeError):
            return web.Response(status=400)
        return web.Response(status=204)

    async def healthz(_: web.Request) -> web.Response:
        return web.Response(text="ok")

    app = web.Application(client_max_size=16 * 1024)
    app.router.add_post("/event", event)
    app.router.add_get("/healthz", healthz)
    return app
