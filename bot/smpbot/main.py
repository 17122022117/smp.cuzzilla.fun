"""smp.cuzzilla.fun Discord bot: online presence, transmission posts, #general <-> game chat bridge, day recap."""
from __future__ import annotations

import asyncio
import logging
import random
import time

import aiohttp
import discord
from aiohttp import web

from . import names, text, voice
from .config import Config
from .events import Outbox, make_app
from .rcon import Rcon, RconError
from .reveals import RevealTracker

log = logging.getLogger("smpbot")
NONE = discord.AllowedMentions.none()


class SmpBot(discord.Client):
    def __init__(self, cfg: Config):
        intents = discord.Intents.none()
        intents.guilds = True
        intents.guild_messages = True
        intents.message_content = True  # privileged: Developer Portal -> Bot -> Message Content Intent
        super().__init__(intents=intents, allowed_mentions=NONE, status=discord.Status.online)
        self.cfg = cfg
        self.rcon = Rcon(cfg.rcon_host, cfg.rcon_port, cfg.rcon_password)
        self.reveals = RevealTracker(cfg.state_path)
        self.outbox = Outbox(lambda m: self.post(m, suppress_embeds=True))
        self.site_state: dict | None = None
        self.http_session: aiohttp.ClientSession | None = None

    async def setup_hook(self) -> None:
        self.http_session = aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=10),
                                                  headers={"User-Agent": "smp.cuzzilla.fun-bot"})
        runner = web.AppRunner(make_app(self.cfg.event_secret, self.outbox, self.post, self.notify_owner))
        await runner.setup()
        await web.TCPSite(runner, self.cfg.bind_host, self.cfg.bind_port).start()
        for coro in (self.outbox.run(), self.reveal_loop(), self.presence_loop()):
            self.loop.create_task(coro)

    async def close(self) -> None:
        self.rcon.close()
        if self.http_session:
            await self.http_session.close()
        await super().close()

    async def on_ready(self) -> None:
        log.info("online as %s; bridge channel %s", self.user, self.cfg.channel_id)

    async def channel(self) -> discord.abc.Messageable:
        return self.get_channel(self.cfg.channel_id) or await self.fetch_channel(self.cfg.channel_id)

    async def post(self, content: str, suppress_embeds: bool = False, everyone: bool = False) -> None:
        """Mentions are off everywhere; only the launch announcement may ping @everyone (owner, 2026-12-05). Discord
        still needs the bot role's "Mention @everyone" permission in the channel, or it posts without the ping."""
        await self.wait_until_ready()
        ch = await self.channel()
        mentions = discord.AllowedMentions(everyone=True, users=False, roles=False) if everyone else NONE
        await ch.send(content, allowed_mentions=mentions, suppress_embeds=suppress_embeds)

    async def notify_owner(self, content: str) -> None:
        """Owner notes go to the owner's DMs only (never the public channel); without DISCORD_OWNER_ID: log only."""
        if self.cfg.owner_id is None:
            return
        try:
            await self.wait_until_ready()
            user = self.get_user(self.cfg.owner_id) or await self.fetch_user(self.cfg.owner_id)
            await user.send(content[:1900], allowed_mentions=NONE)
        except discord.DiscordException as e:
            log.warning("owner DM failed: %s", e)

    # ---- #general -> game ------------------------------------------------------------------------------------
    async def on_message(self, m: discord.Message) -> None:
        if m.channel.id != self.cfg.channel_id or m.author.bot or m.webhook_id is not None or m.guild is None:
            return
        msg = text.to_game(m.clean_content, [a.content_type or "" for a in m.attachments], len(m.stickers))
        if not msg:
            return
        who = await asyncio.to_thread(names.bound_name, self.cfg.gateway_db, m.author.id)
        who = who or text.display_name(m.author.display_name)
        try:
            await self.rcon.command(text.rcon_command(who, msg))
        except RconError as e:
            log.info("not relayed to the game (%s): %s", e, who)

    # ---- transmissions ---------------------------------------------------------------------------------------
    async def fetch_state(self) -> dict | None:
        try:
            async with self.http_session.get(self.cfg.teaser_url + "/api/state") as r:
                if r.status == 200:
                    return await r.json(content_type=None)
                log.warning("site state: HTTP %s", r.status)
        except (aiohttp.ClientError, asyncio.TimeoutError, ValueError) as e:
            log.warning("site state unavailable: %r", e)
        return None

    async def reveal_loop(self) -> None:
        await self.wait_until_ready()
        while not self.is_closed():
            state = await self.fetch_state()
            wait = 600.0
            if state is not None:
                self.site_state = state
                n = self.reveals.update(state)
                if n is not None:
                    log.info("transmission %d revealed, announcing", n)
                    try:
                        await self.post(voice.transmission(n, self.cfg.teaser_url))
                    except discord.HTTPException as e:
                        log.warning("transmission post failed: %r", e)
                nxt = state.get("nextRevealAt")
                if isinstance(nxt, (int, float)):
                    wait = min(wait, max(5.0, (nxt - time.time() * 1000) / 1000 + 10))
            await asyncio.sleep(wait + random.uniform(0, 5))

    # ---- presence --------------------------------------------------------------------------------------------
    async def presence_loop(self) -> None:
        await self.wait_until_ready()
        i = 0
        while not self.is_closed():
            lines = voice.status_lines(self.site_state, int(time.time() * 1000), self.cfg.test_phase)
            await self.change_presence(status=discord.Status.online, activity=discord.CustomActivity(name=lines[i % len(lines)]))
            i += 1
            await asyncio.sleep(300)


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    logging.getLogger("aiohttp.access").setLevel(logging.WARNING)  # healthcheck every 30s
    cfg = Config.from_env()
    SmpBot(cfg).run(cfg.bot_token, log_handler=None)


if __name__ == "__main__":
    main()
