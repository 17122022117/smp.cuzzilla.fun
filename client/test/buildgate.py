"""Test-only: the REAL gateway app (gateway/smpgate) for test_builds_live.py, with stand-ins for what isn't there yet.

Run with gateway/.venv's python: `buildgate.py <port> <db path> <plots secret>`. Real: create_app, builds.py, schematics.py.
Stand-ins: Discord (everyone is a member) and the game connections to the plot server: `POST /ctl/on|off?uid=&name=`
registers one, the way bridge.py does for a browser (there is no /connect/plots before the plot server is built).
"""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "gateway"))

from aiohttp import web  # noqa: E402

from smpgate.app import create_app  # noqa: E402
from smpgate.bridge import Conn  # noqa: E402
from smpgate.config import Config  # noqa: E402
from smpgate.db import DB  # noqa: E402


class Everyone:
    async def is_member(self, _uid):
        return True


class NoSocket:
    async def close(self, **_kw):
        pass


def main(port: int, path: str, secret: str) -> None:
    db = DB(path)
    app = create_app(Config(
        public_url="http://localhost", discord_client_id="x", discord_client_secret="x", discord_bot_token="x", guild_id="1",
        required_role_id=None, session_secret="t" * 40, velocity_host="127.0.0.1", velocity_port=1, forward_host="x",
        db_path=path, plots_secret=secret), discord=Everyone(), db=db)

    async def ctl(req: web.Request) -> web.Response:
        uid, name = req.query["uid"], req.query["name"]
        if req.match_info["what"] == "on":
            db.login(uid, name)
            app["conns"].setdefault(uid, set()).add(Conn(NoSocket(), name, "plots"))
        else:
            app["conns"].pop(uid, None)
        return web.json_response({"name": db.get(uid).mc_name})
    app.router.add_post("/ctl/{what:on|off}", ctl)
    web.run_app(app, host="127.0.0.1", port=port, access_log=None)


main(int(sys.argv[1]), sys.argv[2], sys.argv[3])
