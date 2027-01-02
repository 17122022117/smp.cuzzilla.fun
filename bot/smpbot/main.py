"""smp.cuzzilla.fun Discord bot: online presence, transmission posts, #general <-> game chat bridge, day recap."""
from __future__ import annotations

import asyncio
import io
import logging
import random
import re
import socket
import time

import aiohttp
import discord
from aiohttp import web

from discord import app_commands

from . import commands, names, text, voice
from .config import Config
from .events import Outbox, make_app
from .hub import Access
from .rcon import Rcon, RconError
from .reveals import RevealTracker

log = logging.getLogger("smpbot")
NONE = discord.AllowedMentions.none()
# A relayed line that waited longer than this for its server (a lag spike: every line before it timed out) is dropped:
# chat that pours in a minute late is worse than a missed line.
RELAY_FRESH = 15.0


def racing_open(cfg) -> bool:
    """Racing is in cross chat and /online only once the operator opened it (RACE_LIVE) and its RCON is set up."""
    return bool(cfg.race_live and cfg.rcon_password_race)


def plots_open(cfg) -> bool:
    """The same for the plot server (PLOTS_LIVE)."""
    return bool(cfg.plots_live and cfg.rcon_password_plots)


def brawl_open(cfg) -> bool:
    """The same for Brawl (BRAWL_LIVE)."""
    return bool(cfg.brawl_live and cfg.rcon_password_brawl)


class Tree(app_commands.CommandTree):
    async def interaction_check(self, inter: discord.Interaction) -> bool:
        """On the second server the commands are for people with the access role, like the channels are."""
        cfg = self.client.cfg
        if not cfg.hub_guild_id or inter.guild_id != cfg.hub_guild_id:
            return True
        if any(r.id == cfg.hub_role_id for r in getattr(inter.user, "roles", ())):
            return True
        if inter.type is not discord.InteractionType.autocomplete:      # (suggestions just stay empty)
            await inter.response.send_message("this one is only for smp.cuzzilla.fun players", ephemeral=True)
        return False


class SmpBot(discord.Client):
    def __init__(self, cfg: Config):
        intents = discord.Intents.none()
        intents.guilds = True
        intents.guild_messages = True
        intents.message_content = True  # privileged: Developer Portal -> Bot -> Message Content Intent
        intents.members = bool(cfg.hub_guild_id)   # privileged: Server Members Intent (who may see the second server's channels)
        super().__init__(intents=intents, allowed_mentions=NONE, status=discord.Status.online)
        self.cfg = cfg
        self.rcon = Rcon(cfg.rcon_host, cfg.rcon_port, cfg.rcon_password)
        self.museum_rcon = Rcon("museum", cfg.rcon_port, cfg.rcon_password_museum or cfg.rcon_password)   # the Season 0 server
        self.kitpvp_rcon = Rcon("kitpvp", cfg.rcon_port, cfg.rcon_password_kitpvp or cfg.rcon_password)   # the arena
        self.fps_rcon = Rcon("fps", cfg.rcon_port, cfg.rcon_password_fps or cfg.rcon_password)            # deathmatch (guns)
        self.race_rcon = Rcon("race", cfg.rcon_port, cfg.rcon_password_race or cfg.rcon_password)         # racing (cars)
        # racing counts only once it's open (RACE_LIVE) and its RCON is set up: before that there's no server to reach
        self.race_live = racing_open(cfg)
        self.plots_rcon = Rcon("plots", cfg.rcon_port, cfg.rcon_password_plots)      # everyone's plots
        self.plots_rcon.sleeps = True            # up only while somebody is on it: no answer is normal
        self.plots_live = plots_open(cfg)
        self.brawl_rcon = Rcon("brawl", cfg.rcon_port, cfg.rcon_password_brawl)      # Brawl; sleeps like the plots
        self.brawl_rcon.sleeps = True
        self.brawl_live = brawl_open(cfg)
        self.tree = Tree(self)
        self._commands()
        self.reveals = RevealTracker(cfg.state_path)
        self.outbox = Outbox(self.post_chat)
        self.access = Access(self, cfg.guild_id, cfg.hub_guild_id, cfg.hub_role_id, cfg.required_role_id,
                             self.notify_owner) if cfg.hub_guild_id else None
        self.site_state: dict | None = None
        self.http_session: aiohttp.ClientSession | None = None
        self.inbox: asyncio.Queue[discord.Message] = asyncio.Queue(maxsize=200)   # #general -> game, in arrival order
        self.relaying: set[asyncio.Task] = set()   # lines on their way to a server (kept: a bare task can be collected)

    async def setup_hook(self) -> None:
        self.http_session = aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=10),
                                                  headers={"User-Agent": "smp.cuzzilla.fun-bot"})
        runner = web.AppRunner(make_app(self.cfg.event_secret, self.outbox, self.post, self.notify_owner,
                                        self.gallery_post, self.gallery_delete, self.cfg.public_url, self.cfg.side_secrets,
                                        self.mirror, self.dm_player, self.post_small))
        await runner.setup()
        await web.TCPSite(runner, self.cfg.bind_host, self.cfg.bind_port).start()
        self.tasks = []                          # kept: an unreferenced task can be garbage collected mid-run
        loops = [self.outbox.run(), self.reveal_loop(), self.presence_loop(), self.inbox_loop()]
        if self.access:
            loops.append(self.access.run())
        for coro in loops:
            t = self.loop.create_task(coro)
            t.add_done_callback(lambda t: t.cancelled() or not t.exception()
                                or log.error("background task died: %r", t.exception()))
            self.tasks.append(t)
        try:                                     # slash commands: register them in our guild (instant, not global)
            if self.cfg.guild_id:
                for gid in filter(None, (self.cfg.guild_id, self.cfg.hub_guild_id)):
                    guild = discord.Object(id=gid)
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

        async def none() -> None:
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

        cached: list = [0.0, None]

        async def summary_cached() -> dict | None:
            """For autocomplete (a call per keystroke): the summary at most once a minute."""
            if time.monotonic() - cached[0] > 60 or cached[1] is None:
                got = await summary()
                if got is not None:
                    cached[:] = [time.monotonic(), got]
            return cached[1]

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
            smp, museum, kitpvp, fps, race, plots, brawl = await asyncio.gather(rcon_list(self.rcon), rcon_list(self.museum_rcon),
                                                                  rcon_list(self.kitpvp_rcon), rcon_list(self.fps_rcon),
                                                                  rcon_list(self.race_rcon) if self.race_live else none(),
                                                                  rcon_list(self.plots_rcon) if self.plots_live else none(),
                                                                  rcon_list(self.brawl_rcon) if self.brawl_live else none())
            await inter.followup.send(commands.online_text(smp, museum, kitpvp, fps, race, plots, brawl), ephemeral=True, allowed_mentions=NONE)

        @self.tree.command(name="season", description="which day of the season it is")
        async def season(inter: discord.Interaction):
            await inter.response.defer(ephemeral=True)
            await inter.followup.send(commands.season_text(await summary()), ephemeral=True, allowed_mentions=NONE)

        @self.tree.command(name="stats", description="playtime, deaths and more (yours or someone's)")
        @app_commands.describe(player="a player's in-game name (leave empty for the most played)")
        async def stats(inter: discord.Interaction, player: str | None = None):
            await inter.response.defer(ephemeral=True)
            await inter.followup.send(commands.stats_text(await summary(), player), ephemeral=True, allowed_mentions=NONE)

        @stats.autocomplete("player")
        async def stats_player(_inter: discord.Interaction, current: str) -> list[app_commands.Choice[str]]:
            return [app_commands.Choice(name=n, value=n) for n in commands.player_choices(await summary_cached(), current)]

        @self.tree.command(name="shops", description="what the chest shops sell and buy right now")
        @app_commands.describe(item="only shops with this item (leave empty for all)")
        async def shops(inter: discord.Interaction, item: str | None = None):
            await inter.response.defer(ephemeral=True)
            await inter.followup.send(commands.shops_text(await summary(), item), ephemeral=True, allowed_mentions=NONE)

        @self.tree.command(name="map", description="links: the map, season 0, stats")
        async def map_(inter: discord.Interaction):
            await inter.response.send_message(commands.map_text(), ephemeral=True, suppress_embeds=True)

    async def close(self) -> None:
        for r in (self.rcon, self.kitpvp_rcon, self.museum_rcon, self.fps_rcon, self.race_rcon, self.plots_rcon, self.brawl_rcon):
            r.close()
        if self.http_session:
            await self.http_session.close()
        await super().close()

    async def on_ready(self) -> None:
        log.info("online as %s; bridge channel %s", self.user, self.cfg.channel_id)
        if self.cfg.side_problems and not getattr(self, "_warned", False):
            self._warned = True                  # on_ready fires again after a reconnect: once per start is enough
            note = ("▚ smp.cuzzilla.fun: " + ", ".join(self.cfg.side_problems)
                    + " is set but shorter than 32 characters, so that server's chat doesn't reach Discord (./ops.sh secrets)")
            log.warning(note)
            await self.notify_owner(note)

    async def channel(self, cid: int | None = None) -> discord.abc.Messageable:
        cid = cid or self.cfg.channel_id
        return self.get_channel(cid) or await self.fetch_channel(cid)

    async def _send(self, cid: int, content: str, suppress_embeds: bool = False):
        await self.wait_until_ready()
        return await (await self.channel(cid)).send(content, allowed_mentions=NONE, suppress_embeds=suppress_embeds)

    async def _also(self, cid: int, content: str, suppress_embeds: bool = False) -> None:
        """The copy for the other server. Its failure is only logged: a retry by the caller would post the first one twice."""
        try:
            await self._send(cid, content, suppress_embeds)
        except Exception as e:  # noqa: BLE001
            log.warning("copy to channel %s failed: %r", cid, e)

    # ---- who may see the second server's channels (hub.py) ------------------------------------------------------
    async def on_member_join(self, m: discord.Member) -> None:
        if self.access and m.guild.id in (self.cfg.guild_id, self.cfg.hub_guild_id):
            await self.access.check_soon(m.id)

    async def on_raw_member_remove(self, e: discord.RawMemberRemoveEvent) -> None:
        if self.access and e.guild_id == self.cfg.guild_id:
            await self.access.check_soon(e.user.id)

    async def on_member_update(self, old: discord.Member, new: discord.Member) -> None:
        watched = {self.cfg.guild_id: self.cfg.required_role_id, self.cfg.hub_guild_id: self.cfg.hub_role_id}
        if not self.access or new.guild.id not in watched:
            return
        role = watched[new.guild.id]
        if old.pending != new.pending or any(r.id == role for r in old.roles) != any(r.id == role for r in new.roles):
            await self.access.check_soon(new.id)

    # ---- posting -----------------------------------------------------------------------------------------------
    async def post_chat(self, content: str) -> None:
        """Game chat (the outbox)."""
        if self.cfg.hub_chat_id:
            await self._also(self.cfg.hub_chat_id, content, True)
        if self.cfg.home_chat:
            await self._send(self.cfg.channel_id, content, True)

    async def post_small(self, content: str) -> None:
        """Lucky blocks, track records, how a drop ended: not worth a line in the friends' server once chat has moved."""
        if self.cfg.home_chat:
            await self.post(content)
        else:
            await self._send(self.cfg.hub_news_id, content)

    async def post(self, content: str, suppress_embeds: bool = False, everyone: bool = False) -> None:
        """Mentions are off everywhere; only the launch announcement (@everyone, owner 2026-12-05) and a Signal Drop
        landing (@here, owner 2026-12-10) may ping. Discord
        still needs the bot role's "Mention @everyone" permission in the channel, or it posts without the ping."""
        await self.wait_until_ready()
        ch = await self.channel()
        mentions = discord.AllowedMentions(everyone=True, users=False, roles=False) if everyone else NONE
        await ch.send(content, allowed_mentions=mentions, suppress_embeds=suppress_embeds)
        if self.cfg.hub_news_id:                 # no ping there: everyone who can read it is in the friends' server too
            await self._also(self.cfg.hub_news_id, re.sub(r"^@(everyone|here) ", "", content), suppress_embeds)

    async def gallery_post(self, shot_id: str, content: str) -> str | None:
        """#general: "X posted a screenshot in the gallery" + the link; Discord's embed of the link shows the picture
        (owner, 2026-12-07: no attachment)."""
        return str((await self._send(self.cfg.channel_id if self.cfg.home_chat else self.cfg.hub_gallery_id, content)).id)

    async def gallery_delete(self, message_id: str) -> None:
        # the friends' channel too: posts from before the second server are there
        for cid in filter(None, (self.cfg.hub_gallery_id, self.cfg.channel_id)):
            try:
                await (await (await self.channel(cid)).fetch_message(int(message_id))).delete()
                return
            except discord.NotFound:
                pass                             # not in this one, or already deleted by hand in Discord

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

    async def dm_player(self, name: str, content: str) -> bool:
        """A private message to the player with this Minecraft name. False: nobody is bound to it, or their DMs are shut.
        Raises when Discord itself failed."""
        uid = await asyncio.to_thread(names.discord_id_of, self.cfg.gateway_db, name)
        if uid is None:
            return False
        try:
            await self.wait_until_ready()
            user = self.get_user(uid) or await self.fetch_user(uid)
            await user.send(content[:1900], allowed_mentions=NONE)
            return True
        except (discord.Forbidden, discord.NotFound) as e:       # (anything else, Discord being down, is the caller's to handle)
            log.warning("player DM refused: %s", e)
            return False

    # ---- #general -> game ------------------------------------------------------------------------------------
    async def on_message(self, m: discord.Message) -> None:
        chats = (self.cfg.hub_chat_id, self.cfg.channel_id if self.cfg.home_chat else None)
        if m.channel.id not in chats or m.author.bot or m.webhook_id is not None or m.guild is None:
            return
        try:
            self.inbox.put_nowait(m)
        except asyncio.QueueFull:
            log.warning("chat bridge behind: a Discord line was dropped")

    async def inbox_loop(self) -> None:
        """One at a time: each line's name lookups finish before the next line starts and each server takes its lines
        in turn (relay), so lines reach the game in the order they were written."""
        while True:
            m = await self.inbox.get()
            try:
                await self.to_game(m)
            except Exception:  # noqa: BLE001 - one bad message must not stop the bridge
                log.exception("relaying a Discord line failed")

    async def to_game(self, m: discord.Message) -> None:
        snap = (getattr(m, "message_snapshots", None) or [None])[0]
        forwarded = getattr(snap, "content", None) if snap is not None else None
        poll = getattr(getattr(m, "poll", None), "question", None)
        poll = getattr(poll, "text", poll) if poll is not None else None
        reply_to = None
        ref = m.reference.resolved if m.reference is not None else None
        if isinstance(ref, discord.Message):
            r_found = await asyncio.to_thread(names.lookup, self.cfg.gateway_db, ref.author.id)
            reply_to = r_found[0] if r_found and not r_found[1] else ref.author.display_name
        msg = text.to_game(await self.mentions_as_players(m), [a.content_type or "" for a in m.attachments], len(m.stickers),
                           voice=bool(getattr(m.flags, "voice", False)), forwarded=forwarded,
                           poll=str(poll) if poll else None, reply_to=reply_to)
        if not msg:
            return
        try:
            found = await asyncio.to_thread(names.lookup_checked, self.cfg.gateway_db, m.author.id)
        except names.Unreadable:
            log.warning("not relayed: the gateway DB can't be read (a banned player could pass)")
            return
        if found and found[1]:
            log.info("not relayed: banned player %s", found[0])   # banned means out of the game, chat included
            return
        if found:
            who = found[0]
        else:   # not a player: their Discord name, never passed off as a player's name
            who = text.display_name(m.author.display_name)
            if await asyncio.to_thread(names.is_player_name, self.cfg.gateway_db, who):
                who = text.not_a_player(who)
        # every server people play on: the smp, the arena, deathmatch, racing, Season 0 (a stopped one just misses the
        # line). Not awaited: a server that is slow to answer must not hold the next line back from the others.
        for _tag, r in self.servers().values():
            t = asyncio.ensure_future(self.relay(r, who, msg))
            self.relaying.add(t)
            t.add_done_callback(self.relaying.discard)

    async def mentions_as_players(self, m: discord.Message) -> str:
        """clean_content, with a mention of a member who plays shown as their game name ("@bob", not "@Bobby 🌙"), so
        players see who is meant (review BOT-15). Banned or unknown members keep their Discord name."""
        content = m.clean_content
        users = sorted({u.id: u for u in (m.mentions or [])[:10]}.values(), key=lambda u: -len(u.display_name))
        for u in users:
            try:
                found = await asyncio.to_thread(names.lookup, self.cfg.gateway_db, u.id)
            except Exception:  # noqa: BLE001 - a DB hiccup only means the Discord name shows
                found = None
            if found and not found[1]:
                # a whole mention only: "@Bob" must not eat the start of "@Bobby"
                content = re.sub(re.escape("@" + u.display_name) + r"(?!\w)", lambda _m, n=found[0]: "@" + n, content)
        return content

    # Every game server, keyed by the label its chat events carry (None = the smp, which uses the main secret), with the
    # short tag its chat shows under on the others. A new side server: its RCON + event secret, then one line here.
    def servers(self) -> dict:
        out = {None: ("smp", self.rcon), "kitpvp": ("arena", self.kitpvp_rcon),
               "deathmatch": ("deathmatch", self.fps_rcon)}
        if getattr(self, "race_live", False):   # racing isn't open yet (RACE_LIVE): nothing to send to, never asked
            out["racing"] = ("race", self.race_rcon)
        if getattr(self, "plots_live", False):
            out["plots"] = ("plots", self.plots_rcon)
        if getattr(self, "brawl_live", False):
            out["brawl"] = ("brawl", self.brawl_rcon)
        out["season 0"] = ("season_0", self.museum_rcon)
        return out

    async def mirror(self, where: str | None, name: str, msg: str, item: str | None = None) -> None:
        """Game chat reaches every other game server (owner 2026-12-21: cross chat everywhere, incl. the deathmatch,
        Season 0 and any future side server; was smp <-> arena only since 12-14). The line is shown with
        Bukkit.broadcast, which raises no chat event, so it never comes back."""
        servers = self.servers()
        if where not in servers:
            return
        tag = servers[where][0]
        await asyncio.gather(*(self.relay(r, name, msg, text.server_command(tag, name, msg, item))
                               for w, (_t, r) in servers.items() if w != where))

    async def relay(self, r: Rcon, who: str, msg: str, command: str | None = None) -> None:
        """One line to one server. Each server takes its lines one after the other, in the order they came."""
        if time.monotonic() < getattr(r, "quiet_until", 0.0):
            return                               # not installed (no such host): tried again in a minute
        turn = getattr(r, "relay_turn", None)
        if turn is None:
            turn = r.relay_turn = asyncio.Lock()
        born = time.monotonic()
        async with turn:
            if time.monotonic() - born > RELAY_FRESH:
                log.info("%s is behind: a line from %s waited too long for it and was dropped", r.host, who)
                return
            try:
                reply = await r.command(command or text.rcon_command(who, msg))
                # RCON also hands back what the broadcast printed to the console: only "refused: ..." is a refusal
                if reply.strip().lower().startswith("refused"):
                    log.info("%s refused a relayed line from %s: %s", r.host, who, reply.strip()[:200])
            except RconError as e:
                # a server that isn't installed has no host name: one line a minute, not one per Discord message (BOT-15)
                if isinstance(e.__cause__, socket.gaierror):
                    r.quiet_until = time.monotonic() + 60.0
                    log.info("%s isn't reachable (no such host): chat to it paused for a minute", r.host)
                    return
                if getattr(r, "sleeps", False) and isinstance(e.__cause__, ConnectionRefusedError):
                    return                       # asleep: nobody there to read it
                log.info("not relayed to %s (%s): %s", r.host, e, who)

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
