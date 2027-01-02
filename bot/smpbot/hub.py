"""The second Discord server: a bigger community with a hidden smp.cuzzilla.fun corner, for the friends' server's members only.

This bot is not a member there: nobody outside the friends' server may even see that it exists (owner 2027-01-02), and a
member can always be found. It posts through webhooks that live in the hidden channels. That server's own bot does the
rest and asks here, over the loopback port: who may have the access role, and what people wrote, for the game."""
from __future__ import annotations

import hmac
import logging
from types import SimpleNamespace
from typing import Awaitable, Callable

import aiohttp
import discord
from aiohttp import web

log = logging.getLogger("smpbot.hub")


def belongs(member, required_role: int | None) -> bool:
    """The gateway's rule (discord.py _fetch_member): past the membership screening, with the required role if one is set."""
    if member.bot or member.pending:
        return False
    return required_role is None or any(r.id == required_role for r in member.roles)


async def friends(guild, me: int, required_role: int | None) -> list[int]:
    """Everyone who may see the channels, asked of Discord itself (not the cache). Raises rather than give half a list."""
    found, whole = [], False
    async for m in guild.fetch_members(limit=None):
        whole = whole or m.id == me              # the bot is always on that list: without it something is missing
        if belongs(m, required_role):
            found.append(m.id)
    if not whole or not found:
        raise RuntimeError("the member list came back incomplete")
    return found


class Line(SimpleNamespace):
    """A message from there, with the parts of a discord.Message that SmpBot.to_game reads."""

    @classmethod
    def read(cls, d: dict) -> "Line":
        def person(p) -> SimpleNamespace:
            return SimpleNamespace(id=int(p["id"]), display_name=str(p["name"])[:64])
        return cls(author=person({"id": d["author"], "name": d["name"]}), clean_content=str(d.get("content") or "")[:4000],
                   mentions=[person(p) for p in (d.get("mentions") or [])[:10]],
                   attachments=[SimpleNamespace(content_type=str(t)[:100]) for t in (d.get("attachments") or [])[:10]],
                   stickers=[None] * max(0, min(3, int(d.get("stickers") or 0))), reference=None,
                   flags=SimpleNamespace(voice=d.get("voice") is True), answered=person(d["reply"]) if d.get("reply") else None)


def add_routes(app: web.Application, secret: str, members: Callable[[], Awaitable[list[int]]], take: Callable[[Line], bool]) -> None:
    def known(req: web.Request) -> bool:
        return hmac.compare_digest(req.headers.get("X-Hub-Secret", "").encode(), secret.encode())

    async def get_members(req: web.Request) -> web.Response:
        if not known(req):
            return web.Response(status=403)
        try:
            return web.json_response({"members": [str(i) for i in await members()]})
        except Exception as e:  # noqa: BLE001 - not known right now: the other side then changes nothing
            log.warning("member list unavailable: %r", e)
            return web.Response(status=503)

    async def chat(req: web.Request) -> web.Response:
        if not known(req):
            return web.Response(status=403)
        try:
            line = Line.read(await req.json())
        except (ValueError, KeyError, TypeError, AttributeError):
            return web.Response(status=400)
        return web.Response(status=204 if take(line) else 503)

    app.router.add_get("/hub/members", get_members)
    app.router.add_post("/hub/chat", chat)


class Hooks:
    """The webhooks in the hidden channels. Their URLs are secrets: errors are logged without them."""

    def __init__(self, session: aiohttp.ClientSession, chat: str, news: str, gallery: str):
        self.chat, self.news, self.gallery = (discord.Webhook.from_url(u, session=session) for u in (chat, news, gallery))

    @staticmethod
    async def send(hook: discord.Webhook, content: str, suppress_embeds: bool = False) -> int:
        return (await hook.send(content, wait=True, allowed_mentions=discord.AllowedMentions.none(), suppress_embeds=suppress_embeds)).id
