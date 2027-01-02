"""The second Discord server: who may see its hidden channels, what goes where, and its chat on the way to the game."""
import asyncio
import sqlite3
from types import SimpleNamespace as NS

import discord
import pytest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer

from smpbot import hub
from smpbot.config import Config, ConfigError
from smpbot.main import SmpBot

ME, SECRET = 999, "h" * 40
HOOK = "https://discord.com/api/webhooks/%d/" + "t" * 68
FULL = {"HUB_SECRET": SECRET, "HUB_CHAT_WEBHOOK": HOOK % 20, "HUB_NEWS_WEBHOOK": HOOK % 21, "HUB_GALLERY_WEBHOOK": HOOK % 22}


def run(coro):
    return asyncio.run(coro)


def member(uid, roles=(), pending=False, bot=False):
    return NS(id=uid, roles=[NS(id=r) for r in roles], pending=pending, bot=bot)


def guild(*members, error=None):
    async def fetch_members(limit=None):
        for m in members:
            yield m
        if error:
            raise error
    return NS(fetch_members=fetch_members)


US = member(ME, bot=True)


def test_the_list_is_the_friends_server_by_the_logins_rule():
    g = guild(US, member(10), member(11, pending=True), member(12, bot=True), member(13, roles=[5]))
    assert run(hub.friends(g, ME, None)) == [10, 13]
    assert run(hub.friends(g, ME, 5)) == [13]


@pytest.mark.parametrize("g", [guild(member(10)), guild(US), guild(US, member(10), error=RuntimeError("cut off"))])
def test_half_a_list_is_no_list(g):
    with pytest.raises(RuntimeError):
        run(hub.friends(g, ME, None))


def test_the_endpoints_need_the_secret_and_never_answer_with_a_guess():
    async def go():
        answer, taken = [[10, 11]], []

        async def members():
            if isinstance(answer[0], Exception):
                raise answer[0]
            return answer[0]
        app = web.Application()
        hub.add_routes(app, SECRET, members, lambda l: taken.append(l) or len(taken) < 2)
        async with TestClient(TestServer(app)) as c:
            good, line = {"X-Hub-Secret": SECRET}, {"author": "10", "name": "Bob", "content": "hi"}
            for h in ({}, {"X-Hub-Secret": "wrong"}):
                assert (await c.get("/hub/members", headers=h)).status == 403
                assert (await c.post("/hub/chat", headers=h, json=line)).status == 403
            r = await c.get("/hub/members", headers=good)
            assert r.status == 200 and await r.json() == {"members": ["10", "11"]}
            answer[0] = RuntimeError("discord down")
            assert (await c.get("/hub/members", headers=good)).status == 503
            for bad in ({}, [], {"author": "x", "name": "B"}, {**line, "reply": {"id": "1"}}, {**line, "mentions": [3]}):
                assert (await c.post("/hub/chat", headers=good, json=bad)).status == 400
            assert not taken
            assert (await c.post("/hub/chat", headers=good, json=line)).status == 204
            assert (await c.post("/hub/chat", headers=good, json=line)).status == 503, "full: not taken"
    run(go())


def env(monkeypatch, tmp_path, **more):
    for k, v in {"DISCORD_BOT_TOKEN": "t", "DISCORD_BRIDGE_CHANNEL_ID": "7", "BOT_EVENT_SECRET": "s" * 40, "RCON_PASSWORD": "p",
                 "GUILD_ID": "1", "BOT_STATE_PATH": str(tmp_path / "b.json"), **more}.items():
        monkeypatch.setenv(k, v)


def test_hub_settings_are_all_or_none(monkeypatch, tmp_path):
    env(monkeypatch, tmp_path, DISCORD_HOME_CHAT="0")
    c = Config.from_env()
    assert not c.hub_secret and c.home_chat, "chat can't be moved to nowhere"
    monkeypatch.setenv("HUB_SECRET", SECRET)
    with pytest.raises(ConfigError, match="HUB_NEWS_WEBHOOK"):
        Config.from_env()
    for k, v in {**FULL, "HUB_CHAT_WEBHOOK": "https://example.com/" + "t" * 20}.items():
        monkeypatch.setenv(k, v)
    with pytest.raises(ConfigError) as e:
        Config.from_env()
    assert "HUB_CHAT_WEBHOOK" in str(e.value) and "ttt" not in str(e.value)


def bot_with(monkeypatch, tmp_path, **more):
    env(monkeypatch, tmp_path, **more)
    sent, deleted, down = [], [], set()

    async def make():
        return SmpBot(Config.from_env())
    bot = run(make())

    class Place:
        def __init__(self, cid, mine=()): self.cid, self.mine = cid, mine

        async def send(self, content, allowed_mentions=None, suppress_embeds=False, wait=False):
            if self.cid in down:
                raise RuntimeError("down")
            sent.append((self.cid, content, bool(allowed_mentions.everyone)))
            return NS(id=100 + self.cid)

        async def fetch_message(self, mid):
            async def delete(): deleted.append((self.cid, mid))
            return NS(delete=delete)

        async def delete_message(self, mid):
            if mid not in self.mine:
                raise discord.NotFound(NS(status=404, reason="x"), {"code": 10008, "message": "x"})
            deleted.append((self.cid, mid))

    async def ready(): pass
    bot.wait_until_ready, bot.get_channel = ready, Place
    if bot.cfg.hub_secret:
        bot.hooks = NS(chat=Place(20), news=Place(21), gallery=Place(22, [122]))
    return bot, sent, deleted, down


def test_without_a_second_server_everything_stays_as_it_was(monkeypatch, tmp_path):
    bot, sent, deleted, _ = bot_with(monkeypatch, tmp_path)
    assert bot.hooks is None and not bot.intents.members
    for f in (bot.post_chat, bot.post_small, bot.post):
        run(f("x"))
    mid = run(bot.gallery_post("a", "x"))
    run(bot.gallery_delete(mid))
    assert [c for c, *_ in sent] == [7] * 4 and deleted == [(7, 107)]


def test_chat_moves_and_big_news_is_in_both_with_one_ping(monkeypatch, tmp_path):
    bot, sent, deleted, down = bot_with(monkeypatch, tmp_path, DISCORD_HOME_CHAT="0", **FULL)
    run(bot.post_chat("hi")); run(bot.post_small("lucky"))
    mid = run(bot.gallery_post("a", "pic"))
    assert [(c, t) for c, t, _ in sent] == [(20, "hi"), (21, "lucky"), (22, "pic")]
    run(bot.gallery_delete(mid)); run(bot.gallery_delete("55"))       # 55: from before the move, in the friends' channel
    assert deleted == [(22, 122), (7, 55)]
    sent.clear()
    run(bot.post("@here drop", everyone=True))
    assert sent == [(7, "@here drop", True), (21, "drop", False)]
    sent.clear()
    down.add(21)
    run(bot.post("news"))                    # the copy failing is no reason to send the first one again
    assert sent == [(7, "news", False)]


def test_chat_is_in_both_until_it_moves(monkeypatch, tmp_path):
    bot, sent, _, down = bot_with(monkeypatch, tmp_path, **FULL)
    run(bot.post_chat("hi"))
    assert sorted(c for c, *_ in sent) == [7, 20]
    down.add(20)
    run(bot.post_chat("again"))
    assert sent[-1][:2] == (7, "again"), "the second server being down never costs the friends' server a line"


@pytest.mark.parametrize("home_chat,heard", [("1", 1), ("0", 0)])
def test_the_friends_channel_reaches_the_game_until_chat_moves(monkeypatch, tmp_path, home_chat, heard):
    bot, *_ = bot_with(monkeypatch, tmp_path, DISCORD_HOME_CHAT=home_chat, **FULL)
    run(bot.on_message(NS(channel=NS(id=7), author=NS(bot=False), webhook_id=None, guild=object())))
    assert bot.inbox.qsize() == heard


def test_a_line_from_there_reaches_the_game_like_one_from_the_friends_server(monkeypatch, tmp_path):
    db = tmp_path / "gateway.db"
    c = sqlite3.connect(db)
    c.execute("CREATE TABLE players (discord_id TEXT PRIMARY KEY, discord_username TEXT, mc_name TEXT, banned INTEGER DEFAULT 0)")
    c.executemany("INSERT INTO players VALUES (?, ?, ?, ?)", [("10", "u", "Alice", 0), ("11", "v", "Ben", 0), ("12", "w", "Gone", 1)])
    c.commit(); c.close()
    bot, *_ = bot_with(monkeypatch, tmp_path, GATEWAY_DB=str(db), **FULL)
    got = []

    async def relay(r, who, msg, command=None): got.append((who, msg))
    bot.relay, bot.servers = relay, lambda: {None: ("smp", None)}

    async def go(**d):
        await bot.to_game(hub.Line.read(d))
        await asyncio.sleep(0)
    run(go(author="10", name="Nick", content="hey @Benny", mentions=[{"id": "11", "name": "Benny"}], reply={"id": "11", "name": "Benny"},
           attachments=["image/png"]))
    run(go(author="12", name="Banned", content="let me in"))
    run(go(author="13", name="Alice", content="not her"))
    assert len(got) == 2 and got[0][0] == "Alice" and "@Ben" in got[0][1] and got[0][1].startswith("↪ Ben:") and "@Benny" not in got[0][1]
    assert got[1][0] != "Alice", "somebody who isn't that player never gets her name"
