"""smp.cuzzilla.fun Discord bot: online presence, transmission posts, #general <-> game chat bridge, day recap."""
from __future__ import annotations

import asyncio
import io
import logging
import random
import time

import aiohttp
import discord
from aiohttp import web

from discord import app_commands

from . import commands, names, text, voice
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
        self.museum_rcon = Rcon("museum", cfg.rcon_port, cfg.rcon_password)   # the Season 0 server
        self.tree = app_commands.CommandTree(self)
        self._commands()
        self.reveals = RevealTracker(cfg.state_path)
        self.outbox = Outbox(lambda m: self.post(m, suppress_embeds=True))
        self.site_state: dict | None = None
        self.http_session: aiohttp.ClientSession | None = None

    async def setup_hook(self) -> None:
        self.http_session = aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=10),
                                                  headers={"User-Agent": "smp.cuzzilla.fun-bot"})
        runner = web.AppRunner(make_app(self.cfg.event_secret, self.outbox, self.post, self.notify_owner,
                                        self.gallery_post, self.gallery_delete, self.cfg.public_url))
        await runner.setup()
        await web.TCPSite(runner, self.cfg.bind_host, self.cfg.bind_port).start()
        self.tasks = []                          # kept: an unreferenced task can be garbage collected mid-run
        for coro in (self.outbox.run(), self.reveal_loop(), self.presence_loop()):
            t = self.loop.create_task(coro)
            t.add_done_callback(lambda t: t.cancelled() or not t.exception()
                                or log.error("background task died: %r", t.exception()))
            self.tasks.append(t)
        try:                                     # slash commands: register them in our guild (instant, not global)
            if self.cfg.guild_id:
                guild = discord.Object(id=self.cfg.guild_id)
                self.tree.copy_global_to(guild=guild)
                await self.tree.sync(guild=guild)
            else:
                await self.tree.sync()
        except discord.DiscordException as e:
            log.warning("slash commands not registered: %s", e)

    # ---- slash commands (commands.py: replies only the asker sees) ---------------------------------------------
    def _commands(self) -> None:
        async def rcon_list(r) -> str | None:
            try:
                return await r.command("list")
            except RconError:
                return None

        async def summary() -> dict | None:
            if not self.http_session or not self.cfg.event_secret:
                return None
            try:
                async with self.http_session.get("http://gateway:8080/internal/summary",
                                                 headers={"X-SMP-Secret": self.cfg.event_secret}) as r:
                    return await r.json() if r.status == 200 else None
            except (aiohttp.ClientError, ValueError, asyncio.TimeoutError):
                return None

        @self.tree.error
        async def on_command_error(inter: discord.Interaction, error: app_commands.AppCommandError):
            # never leave someone with an endless "thinking…": say something went wrong
            log.warning("slash command failed: %r", error)
            try:
                if inter.response.is_done():
                    await inter.followup.send("that didn't work, try again in a minute", ephemeral=True)
                else:
                    await inter.response.send_message("that didn't work, try again in a minute", ephemeral=True)
            except discord.DiscordException:
                pass

        @self.tree.command(name="online", description="who's on smp.cuzzilla.fun right now")
        async def online(inter: discord.Interaction):
            await inter.response.defer(ephemeral=True)
            await inter.followup.send(commands.online_text(await rcon_list(self.rcon), await rcon_list(self.museum_rcon)),
                                      ephemeral=True, allowed_mentions=NONE)

        @self.tree.command(name="season", description="which day of the season it is")
        async def season(inter: discord.Interaction):
            await inter.response.defer(ephemeral=True)
            await inter.followup.send(commands.season_text(await summary()), ephemeral=True, allowed_mentions=NONE)

        @self.tree.command(name="stats", description="playtime, deaths and more (yours or someone's)")
        @app_commands.describe(player="a player's in-game name (leave empty for the most played)")
        async def stats(inter: discord.Interaction, player: str | None = None):
            await inter.response.defer(ephemeral=True)
            await inter.followup.send(commands.stats_text(await summary(), player), ephemeral=True, allowed_mentions=NONE)

        @self.tree.command(name="map", description="links: the map, season 0, stats")
        async def map_(inter: discord.Interaction):
            await inter.response.send_message(commands.map_text(), ephemeral=True, suppress_embeds=True)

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

    async def gallery_post(self, shot_id: str, content: str) -> str | None:
        """#general: "X posted a screenshot in the gallery" with the picture attached (the gallery itself is members
        only, so a link preview could never show it). Text only when the picture can't be fetched."""
        await self.wait_until_ready()
        file = None
        try:
            async with self.http_session.get(f"{self.cfg.gateway_url}/internal/gallery/{shot_id}.jpg",
                                             headers={"X-SMP-Secret": self.cfg.event_secret}) as r:
                if r.status == 200:
                    file = discord.File(io.BytesIO(await r.read()), filename=f"smp-{shot_id}.jpg")
                else:
                    log.warning("gallery picture %s: HTTP %s", shot_id, r.status)
        except Exception as e:  # noqa: BLE001 - post the line anyway
            log.warning("gallery picture %s: %r", shot_id, e)
        ch = await self.channel()
        if file is not None:
            try:
                return str((await ch.send(content, file=file, allowed_mentions=NONE)).id)
            except discord.Forbidden:            # no "Attach Files" in the channel: the line + link still go out
                log.warning("gallery: no permission to attach files in the channel; posting the link only")
        return str((await ch.send(content, allowed_mentions=NONE)).id)

    async def gallery_delete(self, message_id: str) -> None:
        ch = await self.channel()
        try:
            await (await ch.fetch_message(int(message_id))).delete()
        except discord.NotFound:
            pass                                 # already gone (deleted by hand in Discord)

    async def notify_owner(self, content: str) -> bool | None:
        """Owner notes go to the owner's DMs only (never the public channel); without DISCORD_OWNER_ID: log only (None).
        False = the DM did not go out."""
        if self.cfg.owner_id is None:
            return None
        try:
            await self.wait_until_ready()
            user = self.get_user(self.cfg.owner_id) or await self.fetch_user(self.cfg.owner_id)
            await user.send(content[:1900], allowed_mentions=NONE)
            return True
        except discord.DiscordException as e:
            log.warning("owner DM failed: %s", e)
            return False

    # ---- #general -> game ------------------------------------------------------------------------------------
    async def on_message(self, m: discord.Message) -> None:
        if m.channel.id != self.cfg.channel_id or m.author.bot or m.webhook_id is not None or m.guild is None:
            return
        msg = text.to_game(m.clean_content, [a.content_type or "" for a in m.attachments], len(m.stickers))
        if not msg:
            return
        found = await asyncio.to_thread(names.lookup, self.cfg.gateway_db, m.author.id)
        if found and found[1]:
            log.info("not relayed: banned player %s", found[0])   # banned means out of the game, chat included
            return
        if found:
            who = found[0]
        else:   # not a player: their Discord name, never passed off as a player's name
            who = text.display_name(m.author.display_name)
            if await asyncio.to_thread(names.is_player_name, self.cfg.gateway_db, who):
                who = text.not_a_player(who)
        try:
            reply = await self.rcon.command(text.rcon_command(who, msg))
            if reply.strip():                    # the plugin only answers when it refused the line
                log.info("game refused a relayed line from %s: %s", who, reply.strip()[:200])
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
            wait = 600.0
            try:
                state = await self.fetch_state()
                if isinstance(state, dict):
                    self.site_state = state
                    n = self.reveals.update(state)
                    if n is not None:
                        log.info("transmission %d revealed, announcing", n)
                        try:
                            await self.post(voice.transmission(n, self.cfg.teaser_url))
                            self.reveals.done()          # only now: a failed post is tried again next round
                        except (discord.DiscordException, aiohttp.ClientError, asyncio.TimeoutError, OSError) as e:
                            log.warning("transmission post failed, retrying later: %r", e)
                            wait = 60.0
                    nxt = state.get("nextRevealAt")
                    if isinstance(nxt, (int, float)):
                        wait = min(wait, max(5.0, (nxt - time.time() * 1000) / 1000 + 10))
            except Exception:  # noqa: BLE001 - the loop must outlive any one bad round
                log.exception("reveal loop round failed")
            await asyncio.sleep(wait + random.uniform(0, 5))

    # ---- presence --------------------------------------------------------------------------------------------
    async def presence_loop(self) -> None:
        await self.wait_until_ready()
        i = 0
        while not self.is_closed():
            try:
                lines = voice.status_lines(self.site_state, int(time.time() * 1000), self.cfg.test_phase)
                await self.change_presence(status=discord.Status.online, activity=discord.CustomActivity(name=lines[i % len(lines)]))
                i += 1
            except Exception:  # noqa: BLE001 - e.g. a reconnect in progress: try again next time
                log.warning("presence update failed", exc_info=True)
            await asyncio.sleep(300)


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    logging.getLogger("aiohttp.access").setLevel(logging.WARNING)  # healthcheck every 30s
    cfg = Config.from_env()
    SmpBot(cfg).run(cfg.bot_token, log_handler=None)


if __name__ == "__main__":
    main()
