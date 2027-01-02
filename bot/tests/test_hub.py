"""The second Discord server: who gets its access role, and what is posted where."""
import asyncio
from types import SimpleNamespace as NS

import discord
import pytest

from smpbot.config import Config, ConfigError
from smpbot.hub import Access
from smpbot.main import SmpBot, Tree

HOME, HUB, ROLE, ME = 1, 2, 50, 999


def http_error(kind, status, code):
    return kind(NS(status=status, reason="x"), {"code": code, "message": "x"})


class Member:
    def __init__(self, guild, uid, roles=(), pending=False, bot=False):
        self.guild, self.id, self.pending, self.bot = guild, uid, pending, bot
        self.roles = [NS(id=r) for r in roles]

    async def add_roles(self, role, reason=None):
        self.roles.append(NS(id=role.id))

    async def remove_roles(self, role, reason=None):
        self.roles = [r for r in self.roles if r.id != role.id]

    @property
    def access(self):
        return any(r.id == ROLE for r in self.roles)


class Guild:
    def __init__(self, gid):
        self.id, self.members, self.broken, self.hidden = gid, {}, None, set()
        self.add(ME, bot=True)

    def add(self, uid, **k):
        self.members[uid] = Member(self, uid, **k)
        return self.members[uid]

    async def fetch_member(self, uid):
        if self.broken:
            raise self.broken
        if uid not in self.members:
            raise http_error(discord.NotFound, 404, 10007)
        return self.members[uid]

    async def fetch_members(self, limit=None):
        if self.broken:
            raise self.broken
        for m in list(self.members.values()):
            if m.id not in self.hidden:
                yield m


def servers(required=None):
    home, hub = Guild(HOME), Guild(HUB)
    client = NS(get_guild={HOME: home, HUB: hub}.get, user=NS(id=ME))
    return home, hub, Access(client, HOME, HUB, ROLE, required)


def test_only_members_of_the_friends_server_have_the_role():
    home, hub, a = servers()
    home.add(10); home.add(11, pending=True); home.add(13)
    friend, pending, stranger, helper = hub.add(10), hub.add(11), hub.add(12, roles=[ROLE]), hub.add(14, bot=True)
    assert asyncio.run(a.check_all()) == 2
    assert friend.access and not pending.access and not stranger.access and not helper.access
    assert asyncio.run(a.check_all()) == 0


def test_leaving_takes_the_role_and_other_roles_stay():
    home, hub, a = servers()
    home.add(10)
    m = hub.add(10, roles=[77])
    asyncio.run(a.check(10))
    assert m.access
    del home.members[10]
    asyncio.run(a.check(10))
    assert [r.id for r in m.roles] == [77]


def test_the_required_role_counts_like_at_the_login():
    home, hub, a = servers(required=5)
    home.add(10, roles=[5]); home.add(11)
    yes, no = hub.add(10), hub.add(11)
    asyncio.run(a.check_all())
    assert yes.access and not no.access


@pytest.mark.parametrize("error", [http_error(discord.DiscordServerError, 503, 0), http_error(discord.Forbidden, 403, 50001),
                                   http_error(discord.NotFound, 404, 10004)])
def test_a_failed_check_changes_nothing(error):
    home, hub, a = servers()
    had, hadnt = hub.add(10, roles=[ROLE]), hub.add(11)
    home.broken = error
    for uid in (10, 11):
        asyncio.run(a.check_soon(uid))
    with pytest.raises(discord.DiscordException):
        asyncio.run(a.check_all())
    assert had.access and not hadnt.access


def test_an_incomplete_member_list_takes_nobodys_access():
    home, hub, a = servers()
    home.add(10)
    m = hub.add(10, roles=[ROLE])
    home.hidden = {ME, 10}
    with pytest.raises(RuntimeError):
        asyncio.run(a.check_all())
    assert m.access
    home.hidden = {10}                       # one person missing from the list: asked about again first
    asyncio.run(a.check_all())
    assert m.access


# ---- settings + where things go ------------------------------------------------------------------------------
def env(monkeypatch, **more):
    for k, v in {"DISCORD_BOT_TOKEN": "t", "DISCORD_BRIDGE_CHANNEL_ID": "7", "BOT_EVENT_SECRET": "s" * 40, "RCON_PASSWORD": "p",
                 "GUILD_ID": str(HOME), **more}.items():
        monkeypatch.setenv(k, v)


FULL = {"HUB_GUILD_ID": str(HUB), "HUB_ROLE_ID": str(ROLE), "HUB_CHAT_CHANNEL_ID": "20", "HUB_NEWS_CHANNEL_ID": "21", "HUB_GALLERY_CHANNEL_ID": "22"}


def test_hub_settings_are_all_or_none(monkeypatch):
    env(monkeypatch, DISCORD_HOME_CHAT="0")
    c = Config.from_env()
    assert c.hub_guild_id is None and c.home_chat, "chat can't be moved to nowhere"
    monkeypatch.setenv("HUB_GUILD_ID", "2")
    with pytest.raises(ConfigError, match="HUB_ROLE_ID"):
        Config.from_env()


def bot_with(monkeypatch, tmp_path, **more):
    env(monkeypatch, BOT_STATE_PATH=str(tmp_path / "b.json"), **more)

    async def make():
        return SmpBot(Config.from_env())
    bot, sent = asyncio.run(make()), []

    class Channel:
        def __init__(self, cid): self.cid = cid

        async def send(self, content, allowed_mentions=None, suppress_embeds=False):
            if self.cid in bot.down:
                raise RuntimeError("down")
            sent.append((self.cid, content, allowed_mentions.everyone))
            return NS(id=1)
    bot.down = set()
    bot.get_channel = Channel

    async def ready(): pass
    bot.wait_until_ready = ready
    return bot, sent


def test_without_a_second_server_everything_stays_as_it_was(monkeypatch, tmp_path):
    bot, sent = bot_with(monkeypatch, tmp_path)
    assert bot.access is None and not bot.intents.members
    for f in (bot.post_chat, bot.post_small, bot.post):
        asyncio.run(f("x"))
    asyncio.run(bot.gallery_post("a", "x"))
    assert {c for c, *_ in sent} == {7} and len(sent) == 4


def test_chat_moves_and_big_news_is_in_both_with_one_ping(monkeypatch, tmp_path):
    bot, sent = bot_with(monkeypatch, tmp_path, DISCORD_HOME_CHAT="0", **FULL)
    asyncio.run(bot.post_chat("hi")); asyncio.run(bot.post_small("lucky")); asyncio.run(bot.gallery_post("a", "pic"))
    assert [(c, t) for c, t, _ in sent] == [(20, "hi"), (21, "lucky"), (22, "pic")]
    sent.clear()
    asyncio.run(bot.post("@here drop", everyone=True))
    assert sent == [(7, "@here drop", True), (21, "drop", False)]
    sent.clear()
    bot.down = {21}
    asyncio.run(bot.post("news"))            # the copy failing is no reason to send the first one again
    assert sent == [(7, "news", False)]


def test_chat_is_in_both_until_it_moves(monkeypatch, tmp_path):
    bot, sent = bot_with(monkeypatch, tmp_path, **FULL)
    asyncio.run(bot.post_chat("hi"))
    assert sorted(c for c, *_ in sent) == [7, 20]


@pytest.mark.parametrize("home_chat,heard", [("1", [20, 7]), ("0", [20])])
def test_which_channels_reach_the_game(monkeypatch, tmp_path, home_chat, heard):
    bot, _ = bot_with(monkeypatch, tmp_path, DISCORD_HOME_CHAT=home_chat, **FULL)

    async def go():
        for cid in (20, 7, 21, 99):
            await bot.on_message(NS(channel=NS(id=cid), author=NS(bot=False), webhook_id=None, guild=object()))
        return [bot.inbox.get_nowait().channel.id for _ in range(bot.inbox.qsize())]
    assert asyncio.run(go()) == heard


def test_commands_on_the_second_server_need_the_role():
    said = []

    async def send_message(t, ephemeral=False): said.append((t, ephemeral))

    def asks(guild, roles=(), kind=discord.InteractionType.application_command):
        inter = NS(guild_id=guild, user=NS(roles=[NS(id=r) for r in roles]), type=kind, response=NS(send_message=send_message))
        return asyncio.run(Tree.interaction_check(NS(client=NS(cfg=NS(hub_guild_id=HUB, hub_role_id=ROLE))), inter))
    assert asks(HOME) and asks(HUB, [ROLE]) and not said
    assert not asks(HUB, [3], discord.InteractionType.autocomplete) and not said
    assert not asks(HUB) and said[0][1] is True
