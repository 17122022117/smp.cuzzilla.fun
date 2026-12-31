"""Brawl for browser tests (docs/BRAWL-PLAN.md): the real gateway, Velocity and a Paper with the settings of docker-compose.yml's
`brawl` service and the real smp-polish. No smp beside it: /brawl/ needs none, and one server less leaves room for browsers.

The map isn't in the repo: SMP_BRAWL_MAP = the folder ./ops.sh brawl-install leaves (converted, with .smp-arena); without it
the tests that need it are skipped. SMP_SITE: a built client whose page knows /brawl/."""
from __future__ import annotations

import os
import queue
import shutil
import socket
import sys
import threading
import time
from pathlib import Path

import yaml

import stack as stack_mod
from mcclient import McClient
from plotstack import PROPS
from qol_fixtures import VIEW, Console, Driver, cap_frames, install_tab
from workdir import WEBCRAFT_SITES

SMP = Path(__file__).resolve().parents[2]
MAP = Path(os.environ.get("SMP_BRAWL_MAP", WEBCRAFT_SITES / "super-craft-lab" / "play" / "map"))
HOST = "brawl.arena"
PLAYERS = [("911111111111111111", "smpred"), ("922222222222222222", "smpgreen"), ("933333333333333333", "smpaqua"),
           ("944444444444444444", "smpyellow"), ("955555555555555555", "smpwatcher")]
PLATE_X, COLOUR_Z = -6.5, (3.5, 1.5, -0.5, -2.5)
FIGHTERS = ("skeleton", "zombie", "spider", "creeper", "enderman", "blaze", "cactus", "wither")
ARENAS = ("fortress", "village", "mushroom", "stronghold", "end", "towers")


def compose_env() -> dict[str, str]:
    env = yaml.safe_load((SMP / "docker-compose.yml").read_text())["services"]["brawl"]["environment"]
    return {k: str(v) for k, v in env.items()}


class Lag:
    """A line in front of Velocity that takes `ms` for each way there and back (0: none), for everybody."""

    def __init__(self, to: int):
        self.to, self.ms = to, 0.0
        self.server = socket.create_server(("127.0.0.1", 0))
        self.port = self.server.getsockname()[1]
        threading.Thread(target=self._accept, daemon=True).start()

    def _accept(self):
        while True:
            a, _ = self.server.accept()
            try:
                b = socket.create_connection(("127.0.0.1", self.to))
            except OSError:
                a.close()
                continue
            for x, y in ((a, b), (b, a)):
                x.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                q: queue.Queue = queue.Queue()
                threading.Thread(target=self._read, args=(x, q), daemon=True).start()
                threading.Thread(target=self._write, args=(y, q), daemon=True).start()

    def _read(self, x, q):
        data = b"-"
        while data:
            try:
                data = x.recv(65536)
            except OSError:
                data = b""
            q.put((time.monotonic() + self.ms / 1000, data))

    @staticmethod
    def _write(y, q):
        while True:
            at, data = q.get()
            time.sleep(max(0.0, at - time.monotonic()))
            try:
                if not data:
                    y.shutdown(socket.SHUT_RDWR)
                    return
                y.sendall(data)
            except OSError:
                return


class BrawlStack(stack_mod.Stack):
    def __init__(self, site: Path, manual: bool = False):
        super().__init__(site, manual)
        self.ports["brawl"] = stack_mod.free_port()
        self.folder = stack_mod.STACK / "brawl"
        self.wake = stack_mod.STACK / "brawl-wake" / "brawl"
        self.private_extra: dict = {}

    def write_configs(self):
        super().write_configs()
        self.members.write_text("\n".join(uid for uid, _ in PLAYERS) + "\n")
        v = stack_mod.STACK / "velocity" / "velocity.toml"
        v.write_text(v.read_text().replace('brawl = "brawl:25565"', f'brawl = "127.0.0.1:{self.ports["brawl"]}"'))
        self.lag = Lag(self.ports["velocity"])                   # (velocity.toml has its real port by now; the others take the line)
        self.ports["velocity"] = self.lag.port
        k = self.folder
        shutil.rmtree(k, ignore_errors=True)
        (k / "config").mkdir(parents=True)
        (k / "eula.txt").write_text("eula=true\n")
        env = compose_env()
        props = {PROPS[n]: x.lower() if x in ("TRUE", "FALSE") else x for n, x in env.items() if n in PROPS}
        props.update({"server-port": str(self.ports["brawl"]), "server-ip": "127.0.0.1"})
        (k / "server.properties").write_text("".join(f"{n}={x.replace(':', chr(92) + ':')}\n" for n, x in props.items()))
        conf = SMP / "brawl" / "config"
        (k / "config" / "paper-global.yml").write_text(
            (conf / "config" / "paper-global.yml").read_text().replace("${CFG_FORWARDING_SECRET}", self.forwarding))
        for f in ("help.yml", "bukkit.yml"):
            shutil.copy(conf / f, k / f)
        shutil.copytree(MAP, k / "brawl")
        (k / "plugins").mkdir()
        shutil.copy(stack_mod.build_polish(), k / "plugins" / "smp-polish.jar")
        install_tab(k / "plugins")
        d = yaml.safe_load((SMP / "brawl" / "polish.yml").read_text())
        for name, more in self.private_extra.items():
            d.setdefault(name, {}).update(more)
        (stack_mod.STACK / "brawl-polish.yml").write_text(yaml.safe_dump(d, sort_keys=False, allow_unicode=True))

    def start_paper(self):                                   # (Stack.start's place for the smp)
        gw = f"http://127.0.0.1:{self.ports['gateway']}/internal"
        self.procs["brawl"] = stack_mod.Proc(
            "brawl", [stack_mod.JAVA, "-Xms512M", "-Xmx1G", "-jar", str(stack_mod.STACK / "jars" / "paper.jar"), "--nogui"], self.folder,
            env=dict(os.environ, SMP_POLISH_PRIVATE=str(stack_mod.STACK / "brawl-polish.yml"), SMP_POLISH_TEST="1", BRAWL_LIVE="1",
                     SMP_BRAWL_IDLE_MINUTES="0", SMP_BOT_URL=f"http://127.0.0.1:{self.ports['bot']}", SMP_BOT_SECRET=self.bot_secret + "-brawl",
                     SMP_VOICE_URL=gw + "/voice/positions", SMP_STATS_URL=gw + "/stats"), stdin=True)
        self.procs["brawl"].wait_for("Done (", timeout=600)
        self.console = Console(self.procs["brawl"])

    def start(self):
        self.wake.parent.mkdir(parents=True, exist_ok=True)
        # Stack.start hands its own environment to the gateway
        os.environ.update(BRAWL_LIVE="1", BRAWL_SERVER="127.0.0.1", BRAWL_PORT=str(self.ports["brawl"]), BRAWL_WAKE=str(self.wake),
                          BRAWL_EVENT_SECRET=self.bot_secret + "-brawl")
        super().start()
        from smpgate.db import DB
        db = DB(str(stack_mod.STACK / "gateway.db"))
        for uid, name in PLAYERS:
            db.login(uid, name)
        deadline = time.time() + 30
        while not self.state()["installed"]:
            assert time.time() < deadline, "the map isn't there"
            time.sleep(0.5)

    def stop(self):
        if "brawl" in self.procs:
            self.procs["brawl"].stop("stop")
        super().stop()

    # ---------------------------------------------------------------- what the tests do with it
    def state(self) -> dict:
        return self.console.test("state", "brawl")

    def me(self, name: str) -> dict:
        return self.state()["players"].get(name) or {}

    def until(self, cond, what: str, timeout: float = 20):
        """Waits for something about the state (cond gets it)."""
        deadline = time.time() + timeout
        while True:
            s = self.state()
            if cond(s):
                return s
            assert time.time() < deadline, f"{what}: {s}"
            time.sleep(0.2)

    def bot(self, name: str) -> McClient:
        c = McClient(self.ports["velocity"], name, host=HOST)
        assert c.loaded.wait(60), f"{name} did not get in: {c.kicked}"
        time.sleep(1)
        return c

    def tp(self, name: str, x, y, z, yaw=0.0, pitch=0.0):
        self.console.run(f"tp {name} {x} {y} {z} {yaw} {pitch}")

    def pick(self, name: str, colour: int | None = None, fighter: str | None = None):
        """Puts somebody on a colour's and a fighter's plate."""
        if colour is not None:
            self.tp(name, PLATE_X, 65, COLOUR_Z[colour - 1], 90)
            self.until(lambda s: s["players"][name]["colour"] == colour, f"{name} has colour {colour}")
            time.sleep(0.3)
        if fighter is not None:
            self.tp(name, PLATE_X, 65, -16.5 - 2 * FIGHTERS.index(fighter), 90)
            self.until(lambda s: s["players"][name]["fighter"] == fighter, f"{name} is the {fighter}")

    def view(self, name: str) -> dict:
        """What BrawlView shows them: sidebar rows, bar, tool in the hotbar, tag, glowing."""
        return self.console.test("state", "brawl-view", name)

    def browser(self, browser, name: str, view=VIEW, **ctx_more) -> Driver:
        """A real browser on /brawl/."""
        from conftest import Game
        uid = next(u for u, n in PLAYERS if n == name)
        for attempt in (1, 2):              # software-rendered clients sometimes stall while booting next to others
            ctx = cap_frames(browser.new_context(viewport={"width": view[0], "height": view[1]}, **ctx_more))
            ctx.add_cookies([self.cookie(uid)])
            pre = ctx.new_page()            # a returning player: the tutorial toasts were done long ago
            pre.goto(self.base + "/brand/favicon.png")
            pre.evaluate("() => localStorage.setItem('mc:/options.txt', 'version:5023\\ntutorialStep:none\\n')")
            pre.close()
            g = Game(ctx.new_page(), self.base)
            g.open("/brawl/")
            try:
                g.wait_until(lambda: g.in_world, f"{name} in brawl", 240000)
                break
            except AssertionError:
                ctx.close()
                if attempt == 2:
                    raise
        g.page.wait_for_timeout(2500)
        d = Driver(g, name, self.console)
        d.ctx = ctx
        return d


if __name__ == "__main__":
    # By hand, on this machine only: python brawlstack.py, then open the printed address. Ctrl+C stops everything.
    s = BrawlStack(Path(os.environ["SMP_SITE"]), manual=True)
    s.cookie = lambda uid=PLAYERS[0][0]: stack_mod.Stack.cookie(s, uid)
    try:
        s.start()
        print(f"open {s.base}/dev-login, then {s.base}/brawl/", flush=True)
        for line in sys.stdin:
            s.procs["brawl"].send(line.strip())
    except KeyboardInterrupt:
        pass
    finally:
        s.stop()
