"""Test-only local server stack mirroring production: discord stub → gateway → Velocity → Paper (+ NanoLimbo).

Everything lives in client/test/stack/ (gitignored); jars are downloaded once and sha256-checked.
"""
import re
import shutil
import hashlib
import json
import os
import secrets
import socket
import subprocess
import sys
import threading
import time
import urllib.request
from pathlib import Path

from ports import free_port

HERE = Path(__file__).resolve().parent
SMP = HERE.parents[1]
STACK = HERE / os.environ.get("SMP_STACK", "stack")   # another folder (stack-b) = a second stack beside the first
JAVA = "/usr/lib/jvm/java-25-openjdk/bin/java"
JARS = {
    "paper.jar": ("https://fill-data.papermc.io/v1/objects/7b1ede07ecd07adea3b6fa1f6438a4e05c9ad7884306f9f91529e702be66c425/paper-26.3-277.jar",
                  "7b1ede07ecd07adea3b6fa1f6438a4e05c9ad7884306f9f91529e702be66c425"),
    "velocity.jar": ("https://fill-data.papermc.io/v1/objects/59c2e8941d008ab43e3974a02fd7f0ec69cb0d5fd1953ce3934faaecce84b7e1/velocity-4.3.2-SNAPSHOT-53.jar",
                     "59c2e8941d008ab43e3974a02fd7f0ec69cb0d5fd1953ce3934faaecce84b7e1"),
    "nanolimbo.jar": ("https://github.com/Nan1t/NanoLimbo/releases/download/v1.14.0/NanoLimbo.jar", None),
    # server polish plugins: same pinned versions as MODRINTH_PROJECTS in docker-compose.yml
    "TAB.jar": ("https://cdn.modrinth.com/data/gG7VFbG0/versions/HlsRTW5F/TAB%20v6.2.1.jar",
                "0b6a21af6fd3b113c05821daaed00ff92234a84ca94b29b3aec0ef1bd313b8a9"),
    "PlaceholderAPI.jar": ("https://cdn.modrinth.com/data/lKEzGugV/versions/pIvQcXW8/PlaceholderAPI-2.12.3.jar",
                           "fde03259f5af6938f3c33eeb4d814000a1adabf1d2304ce14970be81f609a437"),
}
POLISH = SMP / "smp" / "polish"
JAVA_HOME = str(Path(JAVA).parents[1])
# Test-only stand-in for the private smp/private/polish.yml (the real one holds inside jokes and is never read by tests).
TEST_PRIVATE = """\
season:
  start: "{start}"
lines:
  deaths-1: ["TESTMILESTONE <player> died <n>"]
  first-death: ["TESTFIRST <player> died first"]
milestones:
  deaths: [1, 5]
flair:
  cooldown-seconds: 0
  blocklist: [badword]
view-distance:
  enabled: false   # the test worlds keep server.properties' small distance; qol/test_view_distance.py turns it on
"""
PLAYER_ID, PLAYER_NAME = "111111111111111111", "smptester"


def fetch_jars() -> None:
    d = STACK / "jars"
    d.mkdir(parents=True, exist_ok=True)
    for name, (url, sha) in JARS.items():
        f = d / name
        if f.is_file() and (sha is None or hashlib.sha256(f.read_bytes()).hexdigest() == sha):
            continue
        req = urllib.request.Request(url, headers={"User-Agent": "smp-test-harness/1.0"})
        data = urllib.request.urlopen(req).read()
        if sha and hashlib.sha256(data).hexdigest() != sha:
            raise RuntimeError(f"checksum mismatch for {name}")
        f.write_bytes(data)


def build_return() -> Path:
    """Build the smp-return Velocity plugin (velocity-return/)."""
    src = SMP / "velocity-return"
    subprocess.run([str(src / "gradlew"), "-q", "jar"], cwd=src, check=True, env=dict(os.environ, JAVA_HOME=JAVA_HOME))
    return src / "build" / "libs" / "smp-return.jar"


def build_polish() -> Path:
    """Build smp-polish (Gradle is incremental, so this is ~1 s when nothing changed)."""
    subprocess.run([str(POLISH / "gradlew"), "-q", "jar"], cwd=POLISH, check=True, env=dict(os.environ, JAVA_HOME=JAVA_HOME))
    return POLISH / "build" / "libs" / "smp-polish.jar"



def fill_cfg_defaults(text: str) -> str:
    """Replace ${CFG_X} like the itzg image does, with docker-compose.yml's fallback (`CFG_X: ${CFG_X:-default}`):
    the secret seed salts are only in the production .env."""
    compose = (SMP / "docker-compose.yml").read_text()
    defaults = dict(re.findall(r"(?m)^\s+(CFG_\w+): \$\{\1:-([^}]*)\}", compose))
    def sub(m):
        if m.group(1) not in defaults:
            raise KeyError(f"{m.group(1)} has no docker-compose default")
        return defaults[m.group(1)]
    return re.sub(r"\$\{(CFG_SEED_\w+)\}", sub, text)

def die_with_parent():
    """For Popen(preexec_fn=...): the kernel sends the child SIGTERM when the process that started it dies, however it
    dies (kill -9, a timeout, the session ending). Without it a killed test run left its servers running for good; two
    such stacks, 17 hours old, filled the swap on 12-22 and the kernel then killed browser tabs of other runs."""
    import ctypes
    import signal
    try:
        ctypes.CDLL("libc.so.6", use_errno=True).prctl(1, signal.SIGTERM)      # PR_SET_PDEATHSIG
    except OSError:
        pass                                                                    # not Linux: as before


class Proc:
    """A child process whose output is kept (and teed to a log file) so tests can wait for lines."""

    def __init__(self, name, args, cwd, env=None, stdin=False):
        self.name = name
        self.lines: list[str] = []
        self.log = open(STACK / f"{name}.log", "w")
        self.tmp = None
        if args[0] == JAVA:                              # a Java server's temp files: its own folder, not /tmp (that is memory)
            self.tmp = STACK / "tmp" / name
            shutil.rmtree(self.tmp, ignore_errors=True)  # (what one that was killed left behind)
            self.tmp.mkdir(parents=True)
            args = [JAVA, f"-Djava.io.tmpdir={self.tmp}", *args[1:]]
        env = dict(env or os.environ, PYTHONUNBUFFERED="1")
        self.p = subprocess.Popen(args, cwd=cwd, env=env, text=True, bufsize=1,
                                  stdin=subprocess.PIPE if stdin else subprocess.DEVNULL,
                                  stdout=subprocess.PIPE, stderr=subprocess.STDOUT, preexec_fn=die_with_parent)
        threading.Thread(target=self._pump, daemon=True).start()

    def _pump(self):
        for line in self.p.stdout:
            self.lines.append(line.rstrip())
            self.log.write(line)
            self.log.flush()

    def wait_for(self, needle, timeout=240, since=0):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if any(needle in l for l in self.lines[since:]):
                return
            if self.p.poll() is not None:
                raise RuntimeError(f"{self.name} exited; see {STACK / (self.name + '.log')}")
            time.sleep(0.25)
        raise TimeoutError(f"{self.name}: '{needle}' not seen in {timeout}s; see {STACK / (self.name + '.log')}")

    def send(self, cmd):
        self.p.stdin.write(cmd + "\n")
        self.p.stdin.flush()

    def stop(self, cmd=None, timeout=60):
        if self.p.poll() is None:
            if cmd:
                try:
                    self.send(cmd)
                    self.p.wait(timeout)
                except Exception:
                    pass
            if self.p.poll() is None:
                self.p.terminate()
                try:
                    self.p.wait(15)
                except subprocess.TimeoutExpired:
                    self.p.kill()
                    self.p.wait(15)
        if self.tmp:
            shutil.rmtree(self.tmp, ignore_errors=True)


class Stack:
    def __init__(self, site: Path, manual: bool = False):
        self.site = site
        self.manual = manual
        self.ports = {k: free_port() for k in ("web", "gateway", "discord", "velocity", "paper", "limbo", "bot")}
        if manual:
            self.ports["web"] = int(os.environ.get("SMP_WEB_PORT", "8770"))  # stable URL for manual testing
        self.secret = secrets.token_urlsafe(48)
        self.forwarding = secrets.token_urlsafe(24)
        self.base = f"http://127.0.0.1:{self.ports['web']}"
        self.procs: dict[str, Proc] = {}
        self.members = STACK / "members.txt"
        self.bot_secret = secrets.token_urlsafe(32)
        self.bot_events: list[dict] = []  # what smp-polish posted to the (fake) Discord bot
        self.bot_answers: dict[str, int] = {}  # event type -> what the fake bot answers instead of 204 (a DM that can't be sent)
        self.side_events: list[dict] = []  # ... and what the side servers posted (QoL stack), each with "server"

    # ---------------------------------------------------------------- config files
    def write_configs(self):
        p = self.ports
        (STACK / "forwarding.secret").write_text(self.forwarding)
        v = STACK / "velocity"
        v.mkdir(parents=True, exist_ok=True)
        (v / "plugins").mkdir(exist_ok=True)
        shutil.copy(build_return(), v / "plugins" / "smp-return.jar")
        toml = (SMP / "velocity" / "velocity.toml").read_text()
        toml = (toml.replace('bind = "0.0.0.0:25565"', f'bind = "127.0.0.1:{p["velocity"]}"')
                .replace('forwarding-secret-file = "/run/secrets/forwarding"', f'forwarding-secret-file = "{STACK / "forwarding.secret"}"')
                .replace('smp = "smp:25565"', f'smp = "127.0.0.1:{p["paper"]}"')
                .replace('limbo = "limbo:25565"', f'limbo = "127.0.0.1:{p["limbo"]}"'))
        (v / "velocity.toml").write_text(toml)

        s = STACK / "paper"
        (s / "config").mkdir(parents=True, exist_ok=True)
        (s / "eula.txt").write_text("eula=true\n")
        (s / "server.properties").write_text("\n".join([
            f"server-port={p['paper']}", "server-ip=127.0.0.1", "online-mode=false", "enforce-secure-profile=false",
            "level-type=minecraft\\:flat", "generate-structures=false", "spawn-protection=0", "view-distance=4",
            "simulation-distance=4", "difficulty=peaceful", "motd=SMP test", "max-players=5", "white-list=false", "enforce-whitelist=false"]) + "\n")
        glob = (SMP / "smp" / "config" / "config" / "paper-global.yml").read_text().replace("${CFG_FORWARDING_SECRET}", self.forwarding)
        (s / "config" / "paper-global.yml").write_text(glob)
        (s / "config" / "paper-world-defaults.yml").write_text((SMP / "smp" / "config" / "config" / "paper-world-defaults.yml").read_text())
        (s / "spigot.yml").write_text(fill_cfg_defaults((SMP / "smp" / "config" / "spigot.yml").read_text()))
        (s / "help.yml").write_text((SMP / "smp" / "config" / "help.yml").read_text())

        l = STACK / "limbo"
        l.mkdir(parents=True, exist_ok=True)
        (l / "settings.yml").write_text((SMP / "limbo" / "settings.yml").read_text()
                                        .replace("port: 25565", f"port: {p['limbo']}")
                                        .replace('ip: "0.0.0.0"', 'ip: "127.0.0.1"')
                                        .replace("'@/run/secrets/forwarding'", f"'@{STACK / 'forwarding.secret'}'")
                                        .replace("transportType: NIO", "transportType: NIO"))
        self.members.write_text(PLAYER_ID + "\n")
        # Fresh player state every run: a player who died/fell in an earlier (manual) session would otherwise
        # spawn into DeathScreen and break screen-flow tests. The world itself is kept (faster boot).
        players = s / "world" / "players"
        if players.exists():
            shutil.rmtree(players)
        # plugins: TAB + PlaceholderAPI (pinned jars), smp-polish (fresh build), our TAB configs, fresh polish state
        plugins = s / "plugins"
        plugins.mkdir(exist_ok=True)
        for jar in ("TAB.jar", "PlaceholderAPI.jar"):
            shutil.copy(STACK / "jars" / jar, plugins / jar)
        shutil.copy(build_polish(), plugins / "smp-polish.jar")
        shutil.copytree(SMP / "smp" / "plugins" / "TAB", plugins / "TAB", dirs_exist_ok=True)
        shutil.rmtree(plugins / "SmpPolish", ignore_errors=True)
        start = time.strftime("%Y-%m-%dT%H:%M:%S+00:00", time.gmtime(time.time() - 2 * 86400 - 60))  # → DAY 3 / 14
        self.private = STACK / "polish-private.yml"
        self.private.write_text(TEST_PRIVATE.format(start=start))

    # ---------------------------------------------------------------- processes
    def start_paper(self):
        self.procs["paper"] = Proc("paper", [JAVA, "-Xms1G", "-Xmx3G", "-jar", str(STACK / "jars" / "paper.jar"), "--nogui"],
                                   STACK / "paper", env=dict(os.environ, SMP_POLISH_PRIVATE=str(self.private),
                                                                 SMP_BOT_URL=f"http://127.0.0.1:{self.ports['bot']}",
                                                                 SMP_BOT_SECRET=self.bot_secret), stdin=True)
        self.procs["paper"].wait_for("Done (", timeout=600)
        # the persistent test world keeps its own difficulty (server.properties isn't re-applied): force peaceful and
        # clear leftover mobs, or a slime kills the test player mid-test
        self.procs["paper"].send("difficulty peaceful")
        self.procs["paper"].send("kill @e[type=!player]")

    def start_velocity(self):
        self.procs["velocity"] = Proc("velocity", [JAVA, "-Xmx512M", "-jar", str(STACK / "jars" / "velocity.jar")],
                                      STACK / "velocity", stdin=True)
        self.procs["velocity"].wait_for("Done (", timeout=120)

    def start(self):
        STACK.mkdir(exist_ok=True)
        fetch_jars()
        self.write_configs()
        self.start_fake_bot()
        py = sys.executable
        self.procs["discord"] = Proc("discord", [py, str(HERE / "discord_stub.py"), str(self.ports["discord"]), str(self.members)], HERE)
        genv = dict(os.environ,
                    PUBLIC_URL=self.base, DISCORD_CLIENT_ID="test", DISCORD_CLIENT_SECRET="test", DISCORD_BOT_TOKEN="test",
                    GUILD_ID="1", SESSION_SECRET=self.secret, DB_PATH=str(STACK / "gateway.db"),
                    BIND_HOST="127.0.0.1", BIND_PORT=str(self.ports["gateway"]),
                    VELOCITY_HOST="127.0.0.1", VELOCITY_PORT=str(self.ports["velocity"]),
                    DISCORD_API_BASE=f"http://127.0.0.1:{self.ports['discord']}", RECHECK_SECONDS="5", MEMBER_CACHE_SECONDS="1",
                    BOT_EVENT_SECRET=self.bot_secret,                     # the smp's (also its voice/stats secret)
                    BOT_URL=f"http://127.0.0.1:{self.ports['bot']}",      # gallery posts reach the fake bot
                    MUSEUM_EVENT_SECRET=self.bot_secret + "-museum", KITPVP_EVENT_SECRET=self.bot_secret + "-kitpvp",
                    FPS_EVENT_SECRET=self.bot_secret + "-fps", RACE_EVENT_SECRET=self.bot_secret + "-race",
                    BROWSE_OUTSIDE="1" if os.environ.get("SMP_BROWSE_REAL") == "1" else "0",      # no test asks another site unless it is told to
                    RACE_LIVE="1")                                        # (as it is live: the /race/ page gets in)
        for suffix in ("", "-wal", "-shm"):      # a leftover WAL from the previous stack corrupts a fresh DB ("disk I/O error")
            (STACK / f"gateway.db{suffix}").unlink(missing_ok=True)
        gw_py = SMP / "gateway" / ".venv" / "bin" / "python"
        self.procs["gateway"] = Proc("gateway", [str(gw_py), "-m", "smpgate.app"], SMP / "gateway", env=genv)
        self.procs["limbo"] = Proc("limbo", [JAVA, "-Xmx256M", "-jar", str(STACK / "jars" / "nanolimbo.jar")], STACK / "limbo")
        self.start_paper()
        self.start_velocity()
        wenv = dict(os.environ, SMP_DEV_COOKIE=self.cookie()["value"]) if self.manual else None
        self.procs["web"] = Proc("web", [py, str(HERE / "devserver.py"), str(self.site), str(self.ports["web"]),
                                         "--gateway", f"http://127.0.0.1:{self.ports['gateway']}"], HERE, env=wenv)
        self.procs["gateway"].wait_for("Running on", timeout=30)
        time.sleep(1)
        self.wait_for_web()
        # register the test player exactly like a Discord login would
        sys.path.insert(0, str(SMP / "gateway"))
        from smpgate.db import DB
        DB(str(STACK / "gateway.db")).login(PLAYER_ID, PLAYER_NAME)

    def wait_for_web(self, timeout=30):
        """Our own web server answers (it exits at once when its port is taken: then another program would answer)."""
        web, deadline = self.procs["web"], time.time() + timeout
        while time.time() < deadline:
            try:
                socket.create_connection(("127.0.0.1", self.ports["web"]), timeout=2).close()
                up = True
            except OSError:
                up = False
            time.sleep(0.25)
            if web.p.poll() is not None:
                raise RuntimeError("the test web server exited: " + " | ".join(web.lines[-3:]))
            if up:
                return
        raise TimeoutError(f"the test web server didn't listen on {self.ports['web']} in {timeout}s")

    def start_fake_bot(self):
        """Stands in for bot/'s /event endpoint: records smp-polish's posts (secret checked like the real one)."""
        from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
        stack = self

        class H(BaseHTTPRequestHandler):
            def do_POST(self):
                body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
                given = self.headers.get("X-SMP-Secret") or ""
                if self.path == "/event" and given == stack.bot_secret:
                    event = json.loads(body)
                    stack.bot_events.append(event)
                    self.send_response(stack.bot_answers.get(event.get("type"), 204))
                elif self.path == "/event" and given.startswith(stack.bot_secret + "-"):
                    # a side server (its own secret, like production): kept apart, bot_events stays the smp's
                    stack.side_events.append(dict(json.loads(body), server=given[len(stack.bot_secret) + 1:]))
                    self.send_response(204)
                else:
                    self.send_response(403)
                self.end_headers()

            def log_message(self, *a):
                pass

        self.fake_bot = ThreadingHTTPServer(("127.0.0.1", self.ports["bot"]), H)
        threading.Thread(target=self.fake_bot.serve_forever, daemon=True).start()

    def cookie(self, uid=PLAYER_ID):
        sys.path.insert(0, str(SMP / "gateway"))
        from smpgate import sessions
        return {"name": "smp_session", "value": sessions.sign(self.secret, "session", {"uid": uid}),
                "domain": "127.0.0.1", "path": "/", "httpOnly": True, "secure": False, "sameSite": "Lax"}

    def stop(self):
        for name, cmd in (("velocity", "end"), ("paper", "stop"), ("limbo", None), ("web", None), ("gateway", None), ("discord", None)):
            if name in self.procs:
                self.procs[name].stop(cmd)


if __name__ == "__main__":
    # Manual testing: python stack.py  → open the printed /dev-login URL in Chromium. Ctrl+C stops everything.
    sys.path.insert(0, str(HERE))
    from workdir import WEBCRAFT_BUILD
    site = Path(os.environ.get("SMP_SITE", str(WEBCRAFT_BUILD / "site")))
    if "SMP_MANIFEST" not in os.environ:  # show the real curated packs (client/packs.json, from Modrinth)
        pins = json.loads((SMP / "client" / "packs.json").read_text())
        STACK.mkdir(exist_ok=True)
        (STACK / "real-manifest.json").write_text(json.dumps(
            {k: [{"file": e["file"], "url": e["url"], "sha1": e["sha1"], "size": e["size"]} for e in v] for k, v in pins.items()}))
        os.environ["SMP_MANIFEST"] = str(STACK / "real-manifest.json")
    s = Stack(site, manual=True)
    try:
        s.start()
        print(f"\nSMP test stack is up. Open: {s.base}/dev-login   (player: {PLAYER_NAME})", flush=True)
        print("Paper console: type commands here (e.g. 'kick smptester bye'). Ctrl+C to stop.\n", flush=True)
        while True:
            line = sys.stdin.readline()
            if not line:
                time.sleep(3600)
            elif line.strip():
                s.procs["paper"].send(line.strip())
    except KeyboardInterrupt:
        pass
    finally:
        s.stop()
