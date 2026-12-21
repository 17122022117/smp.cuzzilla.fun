"""Test-only: the REAL Discord bot (bot/smpbot) for the cross-chat e2e, with only Discord itself stubbed.

Run with bot/.venv's python (it has discord.py): `realbot.py '<json>'`, json = {port, ctl, secret, side: {secret: label},
db, rcon_password, rcon: {smp, kitpvp, fps, museum: port}}.

Real here: SmpBot (its own setup_hook, make_app /event with the per-server secrets, the Outbox, on_message → inbox_loop →
to_game, mirror / relay / servers), the Rcon client over TCP to each server's real RCON port.
Stubbed: Discord. `post` records what would be sent to the channel (GET /posts on the control port), a "Discord message"
is a plain object with the fields to_game reads (POST /discord {id, name, content}), slash-command sync and the
reveal/presence loops do nothing, and the docker host names (smp, kitpvp, fps, museum) are 127.0.0.1 ports.
"""
import asyncio
import json
import logging
import sys
from pathlib import Path
from types import SimpleNamespace

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "bot"))

from aiohttp import web  # noqa: E402

from smpbot.config import Config  # noqa: E402
from smpbot.main import SmpBot  # noqa: E402
from smpbot.rcon import Rcon  # noqa: E402

CHANNEL = 4242


async def main(o: dict) -> None:
    cfg = Config(bot_token="test", channel_id=CHANNEL, event_secret=o["secret"], rcon_password=o["rcon_password"],
                 rcon_host="127.0.0.1", rcon_port=o["rcon"]["smp"], gateway_db=o["db"], bind_host="127.0.0.1",
                 bind_port=o["port"], side_secrets=o["side"])
    bot = SmpBot(cfg)
    for attr, key in (("kitpvp_rcon", "kitpvp"), ("fps_rcon", "fps"), ("museum_rcon", "museum")):
        setattr(bot, attr, Rcon("127.0.0.1", o["rcon"][key], o["rcon_password"]))
    posts: list[str] = []

    async def post(content, suppress_embeds=False, everyone=False):
        posts.append(content)

    async def nothing(*a, **k):
        return None

    async def forever():
        await asyncio.Event().wait()

    bot.post = post
    bot.tree.sync = nothing
    bot.reveal_loop = forever
    bot.presence_loop = forever
    await bot._async_setup_hook()                # what login() does before setup_hook: the client's event loop
    await bot.setup_hook()                       # the real one: /event app, outbox, inbox loop

    async def discord(req: web.Request) -> web.Response:
        d = await req.json()
        author = SimpleNamespace(id=int(d["id"]), display_name=d["name"], bot=False)
        m = SimpleNamespace(channel=SimpleNamespace(id=CHANNEL), author=author, webhook_id=None, guild=object(),
                            reference=None, attachments=[], stickers=[], flags=SimpleNamespace(voice=False),
                            clean_content=d["content"], mentions=[], message_snapshots=[], poll=None)
        await bot.on_message(m)
        return web.Response(status=204)

    async def get_posts(_req: web.Request) -> web.Response:
        return web.json_response(posts)

    ctl = web.Application()
    ctl.router.add_post("/discord", discord)
    ctl.router.add_get("/posts", get_posts)
    runner = web.AppRunner(ctl)
    await runner.setup()
    await web.TCPSite(runner, "127.0.0.1", o["ctl"]).start()
    print("realbot ready", flush=True)
    await asyncio.Event().wait()


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s: %(message)s", stream=sys.stdout)
    asyncio.run(main(json.loads(sys.argv[1])))
