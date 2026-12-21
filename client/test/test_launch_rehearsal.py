"""Launch day, rehearsed end to end (docs/LAUNCH-PLAN.md): the REAL ./ops.sh launch-schedule / launch-plan /
launch-tick / launch-status and the real tools/launch.py run against a scratch copy of the homelab's layout, with
`docker` and `crontab` replaced by fakes on PATH. Nothing reaches the homelab, Discord or Cloudflare:
- every bot event launch.py sends goes through the REAL bot handler (bot/smpbot/events.make_app) in its own venv, so a
  payload the bot would refuse fails here, and what would be posted / DMed is recorded;
- `gallery-archive` runs the REAL gateway CLI against a scratch gateway DB;
- every `up -d gateway` renders the REAL gateway gate (smpgate.app.gate_shut / opening_page) from the .env of the moment.
test_launch.py covers the state machine with a fake clock; this covers the wiring (ops.sh, .env edits, flock, cron,
logs, the bot and gateway contracts) on a real clock: the season start is moved relative to now, like an owner would.
Skipped when the bot / gateway venvs are missing (they exist wherever tools/test-all.sh runs)."""
import json
import os
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import time
from pathlib import Path

import pytest
import yaml

ROOT = Path(__file__).resolve().parents[2]
BOT_PY = (ROOT / "bot" / ".venv").resolve() / "bin" / "python"        # resolve the venv dir (it may be a link),
GW_PY = (ROOT / "gateway" / ".venv").resolve() / "bin" / "python"    # never its python (that is the system one)
pytestmark = pytest.mark.skipif(not (BOT_PY.exists() and GW_PY.exists()), reason="needs the bot + gateway venvs")

SECRET = "s" * 48

FAKE_DOCKER = r'''#!/usr/bin/env python3
"""Fake `docker` for the launch rehearsal: the compose commands ops.sh and launch.py use, with state in $FAKE_STATE."""
import json, os, subprocess, sys, time
from pathlib import Path
S = Path(os.environ["FAKE_STATE"]); a = sys.argv[1:]
def log(x): open(S / "calls.log", "a").write(json.dumps(x) + "\n")
def st():
    p = S / "state.json"
    return json.loads(p.read_text()) if p.exists() else {"smp": "running"}
def save(d): (S / "state.json").write_text(json.dumps(d))
def failing(joined):
    p = S / "fail"
    return p.exists() and any(f and f in joined for f in p.read_text().splitlines())
log(a)
joined = " ".join(x for x in a if not x.startswith("P="))   # a DM quoting the failing command must still go out
if failing(joined):
    print("boom (fake failure)"); sys.exit(1)
assert a[0] == "compose", a
a = a[1:]
env = {}
if a[0] == "exec":
    a = a[1:]
    while a[0].startswith("-"):
        if a[0] == "-e":
            k, v = a[1].split("=", 1); env[k] = v; a = a[2:]
        else:
            a = a[1:]
    svc, cmd = a[0], a[1:]
    d = st()
    if svc == "smp":
        if d["smp"] != "running":
            print("service smp is not running"); sys.exit(1)
        c = cmd[1]
        if c == "list":
            print("There are 0 of a max of 20 players online: \x1b[0m")
        elif c == "chunky progress":
            print("\x1b[32mTask running for world. Processed: 41.20%\x1b[0m")
        else:
            print("ok")
        sys.exit(0)
    if svc == "bot":
        code = cmd[-1]
        if "healthz" in code:
            sys.exit(0)
        r = subprocess.run([os.environ["BOT_PY"], os.environ["BOT_CHECK"], env["P"]], capture_output=True, text=True)
        print(r.stdout + r.stderr); sys.exit(r.returncode)
    if svc == "backup" and cmd == ["backup", "now"]:
        b = Path(os.environ["FAKE_BACKUPS"]); b.mkdir(parents=True, exist_ok=True)
        (b / time.strftime("world-%Y%m%d-%H%M%S.tar.gz")).write_bytes(b"backup")
        sys.exit(0)
    if svc == "gateway" and cmd[:3] == ["python", "-m", "smpgate.cli"]:
        r = subprocess.run([os.environ["GW_PY"], "-m", "smpgate.cli"] + cmd[3:], cwd=os.environ["GW_DIR"],
                           env={**os.environ, "DB_PATH": os.environ["GW_DB"]}, capture_output=True, text=True)
        print(r.stdout + r.stderr); sys.exit(r.returncode)
    print(f"fake docker: unexpected exec {svc} {cmd}"); sys.exit(2)
if a[0] == "stop":
    d = st(); d[a[1]] = "stopped"; save(d); sys.exit(0)
if a[:2] == ["up", "-d"]:
    d = st(); d[a[2]] = "running"; save(d)
    if a[2] == "gateway":     # what the login page shows with the .env of this moment (the real gateway code)
        opens = ""
        for line in open(".env"):
            if line.startswith("SMP_OPENS_AT="):
                opens = line.split("=", 1)[1].strip()
        r = subprocess.run([os.environ["GW_PY"], "-c",
            "import sys,types;from smpgate import app;"
            "c=types.SimpleNamespace(opens_at=float(sys.argv[1] or 0),owner_id='42');"
            "shut=app.gate_shut(c,'7');print(json.dumps({'opens':sys.argv[1],'shut':shut,'owner_shut':app.gate_shut(c,'42'),"
            "'page':app.opening_page(c).text if shut else ''}))".replace("json.dumps", "__import__('json').dumps"), opens],
            cwd=os.environ["GW_DIR"], capture_output=True, text=True)
        if r.returncode:
            print(r.stderr); sys.exit(1)
        open(S / "gate.log", "a").write(r.stdout)
    sys.exit(0)
if a[0] == "logs":
    print("[Server thread/INFO]: Done (12.3s)! For help, type \"help\""); sys.exit(0)
print(f"fake docker: unexpected {a}"); sys.exit(2)
'''

FAKE_CRONTAB = r'''#!/usr/bin/env python3
import os, sys
from pathlib import Path
p = Path(os.environ["FAKE_STATE"]) / "crontab"
if sys.argv[1:] == ["-l"]:
    if not p.exists():
        print("no crontab for user", file=sys.stderr); sys.exit(1)
    sys.stdout.write(p.read_text()); sys.exit(0)
if sys.argv[1:] == ["-"]:
    p.write_text(sys.stdin.read()); sys.exit(0)
sys.exit(2)
'''

# the bot side: one event through the real handler; prints what would go out; exit 0 only on 204 (like the real bot)
BOT_CHECK = r'''
import asyncio, json, os, sys
sys.path.insert(0, os.environ["BOT_DIR"])
from aiohttp.test_utils import TestClient, TestServer
from smpbot.events import make_app, Outbox
out = []
async def post(text, everyone=False): out.append({"to": "public", "text": text, "everyone": everyone})
async def notify(text): out.append({"to": "owner", "text": text}); return True
async def main():
    app = make_app(os.environ["BOT_EVENT_SECRET"], Outbox(post), post, notify=notify)
    async with TestClient(TestServer(app)) as c:
        r = await c.post("/event", data=sys.argv[1], headers={"X-SMP-Secret": os.environ["BOT_EVENT_SECRET"]})
        await asyncio.sleep(0.05)
        with open(os.path.join(os.environ["FAKE_STATE"], "discord.jsonl"), "a") as f:
            for o in out:
                f.write(json.dumps(o) + "\n")
        sys.exit(0 if r.status == 204 else 1)
asyncio.run(main())
'''


class Homelab:
    """A scratch homelab: repo copy (ops.sh, tools/, .env, private config), data + backup dirs shaped like the real
    ones, gateway DB with screenshots, fakes on PATH."""

    def __init__(self, base: Path, rehearsal=False):
        self.base = base
        self.repo, self.data, self.backups, self.state = base / "repo", base / "data", base / "backups", base / "fake"
        for d in (self.repo / "tools", self.repo / "smp" / "private", self.state, base / "bin"):
            d.mkdir(parents=True)
        shutil.copy2(ROOT / "ops.sh", self.repo / "ops.sh")
        for f in ("launch.py",):
            shutil.copy2(ROOT / "tools" / f, self.repo / "tools" / f)
        env = (ROOT / ".env.example").read_text().splitlines()
        seeds = {"SMP_SEED": "123"} | {f"CFG_SEED_{k}": "7" for k in (
            "VILLAGE DESERT IGLOO JUNGLE SWAMP MONUMENT SHIPWRECK OCEAN OUTPOST ENDCITY NETHER MANSION FOSSIL PORTAL "
            "ANCIENTCITY TRAILRUINS TRIALCHAMBERS ABANDONEDCAMP BURIEDTREASURE SLIME").split()}
        sets = seeds | {"SMP_DATA_DIR": str(self.data), "SMP_BACKUP_DIR": str(self.backups), "BOT_EVENT_SECRET": SECRET,
                        "DISCORD_BOT_TOKEN": "", "DISCORD_OWNER_ID": "", "SMP_LEVEL": "testworld", "SMP_MODE": "creative",
                        "LAUNCH_PREPARE_HOURS": "24", "LAUNCH_REHEARSAL": "1" if rehearsal else ""}
        lines, seen = [], set()
        for line in env:
            k = line.split("=", 1)[0].lstrip("#").strip()
            if k in sets and "=" in line:
                if k not in seen:
                    lines.append(f"{k}={sets[k]}")
                    seen.add(k)
            else:
                lines.append(line)
        lines += [f"{k}={v}" for k, v in sets.items() if k not in seen]
        (self.repo / ".env").write_text("\n".join(lines) + "\n")
        self._world()
        self._gateway()
        for name, body in (("docker", FAKE_DOCKER), ("crontab", FAKE_CRONTAB)):
            p = base / "bin" / name
            p.write_text(body)
            p.chmod(0o755)
        (self.state / "bot_check.py").write_text(BOT_CHECK)
        self.env = {**os.environ, "PATH": f"{base / 'bin'}:{os.environ['PATH']}", "FAKE_STATE": str(self.state),
                    "FAKE_BACKUPS": str(self.backups), "BOT_PY": str(BOT_PY), "BOT_DIR": str(ROOT / "bot"),
                    "BOT_CHECK": str(self.state / "bot_check.py"), "BOT_EVENT_SECRET": SECRET, "GW_PY": str(GW_PY),
                    "GW_DIR": str(ROOT / "gateway"), "GW_DB": str(self.data / "gateway" / "gateway.db")}
        self.env.pop("LAUNCH_REHEARSAL", None)

    def _world(self):
        smp = self.data / "smp"
        for w in ("world", "world_nether", "world_the_end", "testworld", "dimensions/minecraft/overworld"):
            (smp / w).mkdir(parents=True)
            (smp / w / "level.dat").write_bytes(b"lvl")
        pd = smp / "plugins" / "SmpPolish"
        (pd / "images").mkdir(parents=True)
        (pd / "images" / "3.bin").write_bytes(b"x" * 1024)
        (pd / "season0").mkdir()
        (pd / "season0" / "stats.yml").write_text("kept: true\n")
        for f in ("vaults.yml", "graves.yml", "warps.yml", "images.yml", "drops.yml", "elevators.yml", "finale.yml",
                  "loaders.yml"):
            (pd / f).write_text("x: 1\n")
        (pd / "data.yml").write_text(yaml.safe_dump({"flairs": {"u1": "the menace"}, "firsts": {"death": "u2"},
                                                     "hints": {"u1": ["vault"]}, "daily": {"at": 5}}))
        sq = smp / "plugins" / "squaremap"
        (sq / "web" / "tiles" / "minecraft_overworld").mkdir(parents=True)
        (sq / "config.yml").write_text(yaml.safe_dump({"world-settings": {"minecraft:overworld": {"map": {"enabled": False}}}}))
        b = self.backups
        b.mkdir()
        (b / "world-old.tar.gz").write_bytes(b"b")

    def _gateway(self):
        gw = self.data / "gateway"
        (gw / "gallery").mkdir(parents=True)
        (gw / "schematics").mkdir()
        (gw / "schematics" / "u1-house.litematic").write_bytes(b"schem")
        r = subprocess.run([str(GW_PY), "-c",
                            "import sys;from smpgate.db import DB;d=DB(sys.argv[1]);"
                            "d.login('7','tester');"
                            "[d.add_shot(s,'7','cap','smp',1280,720) for s in ('aaaaaaaaaaaa','bbbbbbbbbbbb')];d.conn.commit()",
                            str(gw / "gateway.db")], cwd=ROOT / "gateway", capture_output=True, text=True)
        assert r.returncode == 0, r.stderr
        for s in ("aaaaaaaaaaaa", "bbbbbbbbbbbb"):
            (gw / "gallery" / f"{s}.jpg").write_bytes(b"jpg")
            (gw / "gallery" / f"{s}.thumb.jpg").write_bytes(b"jpg")

    def start(self, t0: float):
        iso = time.strftime("%Y-%m-%dT%H:%M:%S+00:00", time.gmtime(t0))
        (self.repo / "smp" / "private" / "polish.yml").write_text(f"season:\n  start: \"{iso}\"\n  length-days: 21\n")

    def setenv(self, k, v):
        s = (self.repo / ".env").read_text().splitlines()
        (self.repo / ".env").write_text("\n".join(f"{k}={v}" if l.startswith(k + "=") else l for l in s) + "\n")

    def ops(self, *args) -> str:
        r = subprocess.run([str(self.repo / "ops.sh"), *args], cwd=self.repo, env=self.env, capture_output=True,
                           text=True, timeout=120)
        assert r.returncode == 0, f"ops.sh {args} exit {r.returncode}: {r.stdout}{r.stderr}"
        return r.stdout + r.stderr

    def tick(self) -> str:
        out = self.ops("launch-tick")
        return out.strip().splitlines()[-1] if out.strip() else ""

    def envval(self, k):
        for line in (self.repo / ".env").read_text().splitlines():
            if line.startswith(k + "="):
                return line.split("=", 1)[1]
        return None

    def discord(self):
        p = self.state / "discord.jsonl"
        return [json.loads(l) for l in p.read_text().splitlines()] if p.exists() else []

    def gates(self):
        p = self.state / "gate.log"
        return [json.loads(l) for l in p.read_text().splitlines()] if p.exists() else []

    def calls(self):
        return [json.loads(l) for l in (self.state / "calls.log").read_text().splitlines()]

    def fail(self, *what):
        (self.state / "fail").write_text("\n".join(what))


@pytest.fixture
def base():
    # on a real disk: the preflight wants 10 GB free, and /tmp is often a small RAM disk
    root = Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache"))
    root.mkdir(parents=True, exist_ok=True)
    d = Path(tempfile.mkdtemp(prefix="smp-launch-rehearsal-", dir=root))
    if shutil.disk_usage(d).free < 11 * 2**30:
        shutil.rmtree(d)
        pytest.skip("less than 11 GB free for the scratch homelab")
    yield d
    shutil.rmtree(d, ignore_errors=True)


def wait_until(t):
    while time.time() < t:
        time.sleep(min(1.0, t - time.time() + 0.05))


def test_launch_day_end_to_end(base):
    h = Homelab(base)
    now = time.time()

    # two days out: schedule it like the owner does; plan and tick only wait, the log stays quiet
    h.start(now + 48 * 3600)
    out = h.ops("launch-schedule")
    assert "secret seeds" in out and "scheduled" in out
    cron = (h.state / "crontab").read_text()
    assert "./ops.sh launch-tick" in cron and "# smp.cuzzilla.fun launch" in cron and str(h.repo) in cron
    assert h.tick() == "launch: waiting"
    assert not (h.data / "launch" / "launch.log").exists(), "two months of 'waiting' aren't news"

    # preparation, with one failing step on the way: the backup container is down for one tick
    t0 = time.time() + 23.5 * 3600
    h.start(t0)
    h.fail("backup now")
    assert h.tick() == "launch: failed:backup-stop"
    assert h.tick() == "launch: failed:backup-stop"
    dms = [d for d in h.discord() if d["to"] == "owner"]
    assert len([d for d in dms if "backup-stop" in d["text"]]) == 1, "one DM per failure, not one per tick"
    assert h.envval("SMP_OPENS_AT") == str(int(t0)), "the gate went up before the failing step and stays up"
    assert (h.data / "smp" / "world" / "level.dat").exists(), "nothing past the failing step ran"
    h.fail()
    t0 = time.time() + 23 * 3600                       # owner moves the date by an hour: still preparing
    h.start(t0)
    assert h.tick() == "launch: prepared"
    st = json.loads((h.data / "launch" / "state.json").read_text())
    assert list(st["done"]) == ["preflight", "tell", "gate", "backup-stop", "wipe-test-data", "archive-gallery",
                                "wipe-world", "season-phase", "pregen"]

    # what preparation did to the homelab
    smp = h.data / "smp"
    assert not any((smp / w).exists() for w in ("world", "world_nether", "world_the_end", "dimensions"))
    assert (smp / "testworld" / "level.dat").exists(), "the test plot stays"
    pd = smp / "plugins" / "SmpPolish"
    assert yaml.safe_load((pd / "data.yml").read_text()) == {"flairs": {"u1": "the menace"}}
    assert (pd / "season0" / "stats.yml").exists()
    arch = next((h.data / "launch").glob("archive-*"))
    assert {p.name for p in arch.iterdir()} >= {"vaults.yml", "graves.yml", "warps.yml", "images", "drops.yml", "data.yml"}
    assert not (pd / "vaults.yml").exists()
    gw = h.data / "gateway"
    assert not list((gw / "gallery").glob("*.jpg"))
    garch = next((gw / "archive").glob("gallery-*"))
    assert len(json.loads((garch / "index.json").read_text())) == 2 and (garch / "aaaaaaaaaaaa.jpg").exists()
    assert sqlite3.connect(gw / "gateway.db").execute("SELECT COUNT(*) FROM shots").fetchone()[0] == 0
    assert (gw / "schematics" / "u1-house.litematic").exists(), "schematics are kept"
    assert len(list(h.backups.glob("world-*.tar.gz"))) == 2, "a fresh backup before the wipe"
    # ops.sh phase season, for real: season keys in .env, the map turned on and the test plot's tiles dropped
    assert h.envval("SMP_LEVEL") == "world" and h.envval("SMP_MODE") == "survival" and h.envval("SMP_DIFFICULTY") == "hard"
    sq = yaml.safe_load((smp / "plugins" / "squaremap" / "config.yml").read_text())
    assert sq["world-settings"]["minecraft:overworld"]["map"]["enabled"] is True
    assert not (smp / "plugins" / "squaremap" / "web" / "tiles" / "minecraft_overworld").exists()
    rcons = [c[-1] for c in h.calls() if "rcon-cli" in c]
    assert rcons.index("chunky start") > rcons.index("chunky radius 5000") > rcons.index("chunky world world")
    assert "difficulty hard" in rcons
    # the gate: players see the opening page, the owner gets through
    g = h.gates()[-1]
    assert g["shut"] and not g["owner_shut"] and "opens in 22 h" in g["page"] and "Visit season 0" in g["page"]
    # what Discord heard so far: the closing notice in public (no ping), the owner the failure + "prepared"
    pub = [d for d in h.discord() if d["to"] == "public"]
    assert len(pub) == 1 and "test plot closes now" in pub[0]["text"] and not pub[0]["everyone"]
    assert any("prepared: season world generating (radius 5000)" in d["text"] for d in h.discord() if d["to"] == "owner")

    # a day shift after the gate went up: the shown time moves, smp-polish reloads, the owner is told; gate stays shut
    t0 = time.time() + 8                             # just past the next tick
    h.start(t0)
    assert h.tick() == "launch: prepared"
    assert h.envval("SMP_OPENS_AT") == str(int(t0)) and h.gates()[-1]["shut"]
    assert "smppolish reload" in [c[-1] for c in h.calls() if "rcon-cli" in c]
    assert any("the season start moved" in d["text"] and "Redeploy the teaser" in d["text"]
               for d in h.discord() if d["to"] == "owner")

    # T0: health, pregen paused, the gate lifted, announced with @everyone; colour codes never reach a DM
    wait_until(t0 + 1)
    assert h.tick() == "launch: open"
    assert h.envval("SMP_OPENS_AT") == "" and not h.gates()[-1]["shut"]
    rcons = [c[-1] for c in h.calls() if "rcon-cli" in c]
    assert rcons.index("chunky pause") > rcons.index("chunky progress")
    assert 'title @a title {"text":"SEASON 1","color":"#8fd19e"}' in rcons
    pub = [d for d in h.discord() if d["to"] == "public"]
    assert pub[-1]["everyone"] and pub[-1]["text"].startswith("@everyone") and "season is open" in pub[-1]["text"]
    owner = [d["text"] for d in h.discord() if d["to"] == "owner"]
    assert any("pregen paused" in t and "41.20%" in t for t in owner) and not any("\x1b" in t for t in owner)
    assert owner[-1].endswith("the season is open (gate lifted, smp healthy)")
    assert h.tick() == "launch: open", "a later tick changes nothing"
    assert len([d for d in h.discord() if d["to"] == "public"]) == len(pub)

    # an hour later the schedule removes itself; the log has the story
    h.start(time.time() - 2 * 3600)
    out = h.ops("launch-tick")
    assert "launch: finished" in out and "launch schedule removed" in out
    assert "launch" not in (h.state / "crontab").read_text()
    log = (h.data / "launch" / "launch.log").read_text()
    assert "step backup-stop" in log and "failed (attempt 1" in log and "launch: open" in log
    assert "the season start moved" in log
    assert "launch:" in h.ops("launch-status")


def test_a_rehearsal_tells_only_the_owner(base):
    h = Homelab(base, rehearsal=True)
    t0 = time.time() + 12                             # past the prepare tick
    h.start(t0)
    assert h.tick() == "launch: prepared"
    wait_until(t0 + 1)
    assert h.tick() == "launch: open"
    assert not [d for d in h.discord() if d["to"] == "public"], "a rehearsal never posts publicly"
    owner = [d["text"] for d in h.discord() if d["to"] == "owner"]
    assert all("REHEARSAL: " in t for t in owner)
    assert any("would post publicly: the test plot closes now" in t for t in owner)
    assert any("would post publicly with @everyone: the season is open" in t for t in owner)


def test_launch_plan_changes_nothing(base):
    h = Homelab(base)
    h.start(time.time() + 3 * 86400)
    before = (h.repo / ".env").read_text()
    out = h.ops("launch-plan")
    assert "prepare in 47 h" in out and "open in 2 d 23 h" in out and "todo  preflight" in out and "ok  secret seeds" in out
    assert "newest world backup" in out and "GB free on the data disk" in out
    assert (h.repo / ".env").read_text() == before
    assert not (h.state / "calls.log").exists(), "the dry run calls no docker"
    assert not (h.data / "launch" / "state.json").exists()


def test_a_broken_private_config_is_reported_once_and_touches_nothing(base):
    h = Homelab(base)
    (h.repo / "smp" / "private" / "polish.yml").write_text("season:\n  length-days: 21\n")
    for _ in range(3):
        assert "launch: not ready: season.start is not set in the private config" in h.ops("launch-tick")
    owner = [d["text"] for d in h.discord() if d["to"] == "owner"]
    assert owner == ["▚ smp.cuzzilla.fun: launch: the launch can't run: season.start is not set in the private config"]
    assert "launch.py exited 1" in (h.data / "launch" / "launch.log").read_text()
    assert (h.data / "smp" / "world" / "level.dat").exists()
    assert not [c for c in h.calls() if "bot" not in c], "only the owner DM, no other docker call"


def test_ticks_never_overlap(base):
    import fcntl
    h = Homelab(base)
    h.start(time.time() + 20 * 3600)
    (h.data / "launch").mkdir(parents=True)
    with open(h.data / "launch" / ".lock", "w") as f:
        fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)      # a long prepare tick still running
        assert h.tick() == "launch: busy (the previous tick is still running)"
        assert not (h.state / "calls.log").exists()
    assert h.tick() == "launch: prepared"
