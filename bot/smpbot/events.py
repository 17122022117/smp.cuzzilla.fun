"""Internal HTTP endpoint for smp-polish (docker network only) + the outbox that batches game chat for Discord."""
from __future__ import annotations

import asyncio
import re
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


GALLERY_ID = re.compile(r"^[0-9a-f]{16}$")


def make_app(secret: str, outbox: Outbox, post: Callable[[str], Awaitable[None]],
             notify: Callable[[str], Awaitable[None]] | None = None,
             gallery_post: Callable[[str, str], Awaitable[str | None]] | None = None,
             gallery_delete: Callable[[str], Awaitable[None]] | None = None,
             public_url: str = "", side_secrets: dict[str, str] | None = None) -> web.Application:
    """notify: owner notes from smp-polish (season guard, lag watch) -> the owner's DMs, never the public channel.
    gallery_post(shot_id, text) -> message id: the gateway's "X posted a screenshot" post (the link embeds the picture)."""
    def side_server(given: str) -> str | None:
        """The side server (kitpvp, Season 0) whose own secret this is, or None."""
        found = None
        for s, label in (side_secrets or {}).items():
            if len(s) >= 32 and hmac.compare_digest(given.encode(), s.encode()):
                found = label
        return found

    async def event(req: web.Request) -> web.Response:
        given = req.headers.get("X-SMP-Secret", "")
        where = None
        if not hmac.compare_digest(given.encode(), secret.encode()):
            where = side_server(given)
            if where is None:
                return web.Response(status=403)
        try:
            d = await req.json()
            kind = d["type"]
            if where is not None and kind not in ("chat", "admin"):
                return web.Response(status=403)    # side servers: their chat + owner notes, never posts/pings/gallery
            if kind == "chat":
                name, msg = str(d["name"])[:32], str(d["msg"])[:512]
                flair = str(d["flair"])[:32] if d.get("flair") else None
                if msg.strip():
                    outbox.add(voice.chat_line(name, msg, flair, d.get("input") if isinstance(d.get("input"), str) else None, where))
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
            elif kind == "drop":
                # Signal Drops: the "detected" post pings @here (owner 2026-12-10: pull the lazy friends in); never others
                ev = str(d["event"])
                x, z = d["x"], d["z"]
                unlock = d.get("unlock", 0)
                if ev not in ("detected", "claimed", "gone") or not all(
                        isinstance(v, int) and not isinstance(v, bool) and abs(v) < 30_000_000 for v in (x, z, unlock)):
                    return web.Response(status=400)
                player = str(d["player"])[:16] if isinstance(d.get("player"), str) else None
                text = voice.signal_drop(ev, x, z, unlock, player)
                if ev == "detected":
                    asyncio.create_task(post("@here " + text, everyone=True))
                else:
                    asyncio.create_task(post(text))
            elif kind == "gallery":
                # from the gateway (gallery.py): who posted, the caption; the link is rebuilt here from the id
                shot_id, name, caption = str(d["id"]), str(d["name"])[:16], str(d.get("caption") or "")[:100]
                if not GALLERY_ID.match(shot_id) or not name.strip() or gallery_post is None:
                    return web.Response(status=400)
                try:
                    mid = await asyncio.wait_for(
                        gallery_post(shot_id, voice.gallery_line(name, caption, f"{public_url}/gallery/{shot_id}")),
                        SEND_TIMEOUT)
                except Exception as e:
                    log.warning("gallery post failed: %r", e)
                    return web.Response(status=502)
                return web.json_response({"message_id": str(mid) if mid else None})
            elif kind == "gallery-delete":
                mid = str(d["message_id"])
                if not mid.isdigit() or gallery_delete is None:
                    return web.Response(status=400)
                try:
                    await asyncio.wait_for(gallery_delete(mid), SEND_TIMEOUT)
                except Exception as e:
                    log.warning("gallery delete failed: %r", e)
                    return web.Response(status=502)
            elif kind == "admin":
                note = ("(" + where + ") " if where else "") + str(d["text"])[:500]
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
