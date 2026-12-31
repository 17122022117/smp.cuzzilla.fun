#!/usr/bin/env python3
"""Automatic launch day (docs/LAUNCH-PLAN.md). Run every few minutes by cron (`./ops.sh launch-tick`).

The season start comes from the PRIVATE config (smp/private/polish.yml season.start) and is re-read every tick, so a
one-day shift needs no other change. Finished steps are recorded in $SMP_DATA_DIR/launch/state.json: each step runs
once, in order; a failing step is reported to the owner and retried on the next tick. Steps before T0 prepare (the
test plot closes, the season world is generated); the steps at T0 open the season. The gate is only lifted on a
healthy server.

  launch.py tick   do whatever is due now
  launch.py plan   dry run: the timeline, preflight checks, what the next tick would do (changes nothing)
  launch.py status the recorded state

Everything that touches the world goes through Ctx (clock, command runner, file system root) so tests can time-travel
and fake the docker side.
"""
from __future__ import annotations

import datetime as dt
import json
import os
import re
import shutil
import subprocess
import sys
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable

import yaml

REPO = Path(__file__).resolve().parents[1]


class StepError(Exception):
    pass


@dataclass
class Ctx:
    repo: Path
    data: Path                                   # $SMP_DATA_DIR
    backups: Path                                # $SMP_BACKUP_DIR
    env: dict
    now: Callable[[], float] = time.time
    run: Callable[[list], tuple] = None          # argv -> (returncode, output)
    setenv: Callable[[str, str], None] = None
    direct_dm: Callable[[str], bool] = None      # owner DM straight through the Discord API (when the bot is down)
    log: list = field(default_factory=list)
    prepare_hours: float = 24.0
    pregen_radius: int = 5000
    rehearsal: bool = False                      # LAUNCH_REHEARSAL=1: public posts go to the owner instead

    def say(self, msg: str) -> None:
        line = time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime(self.now())) + " " + msg
        self.log.append(line)
        print(line, flush=True)

    def sh(self, *argv: str, ok=(0,)) -> str:
        rc, out = self.run(list(argv))
        if rc not in ok:
            raise StepError(f"{' '.join(argv)} -> exit {rc}: {out.strip()[-300:]}")
        return out

    def rcon(self, cmd: str) -> str:              # without the colour codes rcon-cli passes through (they reached DMs)
        return re.sub(r"\x1b\[[0-9;]*m", "", self.sh("docker", "compose", "exec", "-T", "smp", "rcon-cli", cmd))

    def bot_event(self, payload: dict) -> bool:
        """POST an event to the bot (owner DM / public post). True only when the bot says it went out (the bot answers
        502 when Discord refused it). Never fatal by itself."""
        code = ("import json,os,urllib.request;"
                "r=urllib.request.Request('http://127.0.0.1:8090/event',data=os.environ['P'].encode(),"
                "headers={'X-SMP-Secret':os.environ['BOT_EVENT_SECRET'],'Content-Type':'application/json'});"
                "print(urllib.request.urlopen(r,timeout=30).status)")
        try:
            rc, out = self.run(["docker", "compose", "exec", "-T", "-e", "P=" + json.dumps(payload), "bot", "python", "-c", code])
        except Exception as e:                   # never let a notification break the launch itself
            self.say(f"bot event failed: {e!r}")
            return False
        return rc == 0

    def owner(self, text: str) -> bool:
        if self.rehearsal:
            text = "REHEARSAL: " + text
        self.say("owner: " + text)
        if self.bot_event({"type": "admin", "text": "launch: " + text}):
            return True
        ok = bool(self.direct_dm and self.direct_dm("▚ smp.cuzzilla.fun: launch: " + text + " (the bot didn't deliver this)"))
        self.say("owner DM via the Discord API " + ("sent" if ok else "FAILED too: check launch.log"))
        return ok

    def public(self, text: str, everyone: bool = False) -> bool:
        if self.rehearsal:                       # a rehearsal must never tell the players anything
            self.owner(f"would post publicly{' with @everyone' if everyone else ''}: {text}")
            return True
        ok = self.bot_event({"type": "announce", "text": text, "everyone": everyone})
        if not ok:
            self.owner(f"the public post may not have gone out: check #general first, post it yourself only if it is missing: {text}")
        return ok


# ---------------------------------------------------------------- the season start (private, re-read every tick)
def season_start(repo: Path) -> float:
    p = repo / "smp" / "private" / "polish.yml"
    try:
        start = ((yaml.safe_load(p.read_text()) or {}).get("season") or {}).get("start")
    except OSError as e:
        raise StepError(f"no private config: {e}")
    except (yaml.YAMLError, AttributeError) as e:
        raise StepError(f"the private config doesn't parse: {e}")
    if not start:
        raise StepError("season.start is not set in the private config")
    try:
        when = start if isinstance(start, dt.datetime) else dt.datetime.fromisoformat(str(start))
    except (TypeError, ValueError) as e:
        raise StepError(f"season.start is not a date-time: {e}")
    if when.tzinfo is None:
        raise StepError("season.start has no time zone (write it like 2027-01-01T18:00:00+01:00)")
    return when.timestamp()


def until(seconds: float) -> str:
    seconds = max(0, int(seconds))
    h, m = divmod(seconds // 60, 60)
    if h >= 48:
        return f"{h // 24} d {h % 24} h"
    return f"{h} h {m:02d} min" if h else f"{m} min"


# ---------------------------------------------------------------- steps
SEEDS = ["SMP_SEED"] + [f"CFG_SEED_{k}" for k in (
    "VILLAGE DESERT IGLOO JUNGLE SWAMP MONUMENT SHIPWRECK OCEAN OUTPOST ENDCITY NETHER MANSION FOSSIL PORTAL "
    "ANCIENTCITY TRAILRUINS TRIALCHAMBERS ABANDONEDCAMP BURIEDTREASURE SLIME").split()]


def step_preflight(c: Ctx, t0: float) -> None:
    missing = [k for k in SEEDS if not c.env.get(k)]
    if missing:
        raise StepError(f"secret seeds missing ({len(missing)}): run ./ops.sh seeds")
    if c.now() >= t0:
        raise StepError("the season start is already past and preparation never ran: check the private config")
    free = shutil.disk_usage(c.data).free
    if free < 10 * 2**30:
        raise StepError(f"only {free // 2**30} GB free on the data disk")
    newest = max((p.stat().st_mtime for p in c.backups.glob("world-*.tar.gz")), default=0)
    if c.now() - newest > 7 * 3600:
        raise StepError("no world backup in the last 7 h (is the backup container running?)")
    c.sh("docker", "compose", "exec", "-T", "smp", "rcon-cli", "list")
    # the bot carries the launch DMs and the announcement: it must answer before anything irreversible happens
    c.sh("docker", "compose", "exec", "-T", "bot", "python", "-c",
         "import urllib.request;urllib.request.urlopen('http://127.0.0.1:8090/healthz',timeout=10)")


def step_tell(c: Ctx, t0: float) -> None:
    msg = f"the test plot closes now. the season opens in {until(t0 - c.now())}."
    c.rcon('tellraw @a [{"text":"[SMP] ","color":"#4f7a52"},{"text":"▚ ","color":"#8fd19e"},'
           '{"text":' + json.dumps(msg) + ',"color":"#e9ecef"}]')
    c.public(msg)


def step_gate(c: Ctx, t0: float) -> None:
    c.setenv("SMP_OPENS_AT", str(int(t0)))
    c.env["SMP_OPENS_AT"] = str(int(t0))
    c.sh("docker", "compose", "up", "-d", "gateway")


def step_backup_stop(c: Ctx, t0: float) -> None:
    c.sh("docker", "compose", "exec", "-T", "backup", "backup", "now")
    c.sh("docker", "compose", "stop", "smp")


# smp-polish's data files: every one is either wiped (TEST_DATA) or deliberately kept (KEPT_DATA); test_launch.py checks
# the plugin's sources so a new file can't be forgotten. data.yml is trimmed to the flairs; season0 = the museum's archive.
TEST_DATA = ["vaults.yml", "trades.yml", "graves.yml", "friends.yml", "bases.yml", "raids", "tvs.yml", "tvs-playing.yml", "warps.yml", "images", "images.yml",
              "drops.yml", "elevators.yml", "finale.yml", "loaders.yml", "lucky.yml", "mailboxes.yml", "portal-links.yml",
              "counters", "cars-testworld.yml", "cars.yml",       # (cars: one registry per level; cars.yml = before that)
              "shops", "shops-ledger.log", "shops-away.yml"]     # chest shops: test-plot shops never reach the season
KEPT_DATA = ["data.yml", "season0", "tracks", "plots.json", "race-medal-times.json"]   # the last three: the race and plot servers' (never on the smp)


def step_wipe_test_data(c: Ctx, t0: float) -> None:
    """Archive the test phase's plugin data, then start the season fresh (chat flairs are kept)."""
    pdir = c.data / "smp" / "plugins" / "SmpPolish"
    if not pdir.is_dir():
        return
    arch = c.data / "launch" / ("archive-" + time.strftime("%Y%m%d-%H%M%S", time.gmtime(c.now())))
    arch.mkdir(parents=True, exist_ok=True)
    for name in TEST_DATA:
        p = pdir / name
        if p.exists():
            shutil.move(str(p), str(arch / name))
    store = pdir / "data.yml"
    if store.exists():
        shutil.copy2(store, arch / "data.yml")
        data = yaml.safe_load(store.read_text()) or {}
        store.write_text(yaml.safe_dump({"flairs": data.get("flairs") or {}}, sort_keys=False, allow_unicode=True))
    c.say(f"test-phase data archived to {arch}")


def step_archive_gallery(c: Ctx, t0: float) -> None:
    """The test phase's screenshots leave the gallery (owner 2026-12-13): archived next to the gateway DB, Discord posts stay."""
    c.sh("docker", "compose", "exec", "-T", "gateway", "python", "-m", "smpgate.cli", "gallery-archive")


WORLD_DIRS = ("world", "world_nether", "world_the_end", "dimensions")   # same list as ops.sh WORLD_DIRS


def step_wipe_world(c: Ctx, t0: float) -> None:
    for name in WORLD_DIRS:
        p = c.data / "smp" / name
        if p.exists():
            shutil.rmtree(p)


def step_season_phase(c: Ctx, t0: float) -> None:
    c.sh(str(c.repo / "ops.sh"), "phase", "season")


def step_pregen(c: Ctx, t0: float) -> None:
    for cmd in ("chunky world world", "chunky center 0 0", f"chunky radius {c.pregen_radius}", "chunky start"):
        c.rcon(cmd)


def step_health(c: Ctx, t0: float) -> None:
    out = c.rcon("list")
    if "players online" not in out:
        raise StepError(f"the smp doesn't answer like it should: {out.strip()[:200]}")


def step_pregen_check(c: Ctx, t0: float) -> None:
    """T0: players get the CPU. An unfinished pregen is paused (harmless when it is done) and the owner is told."""
    progress = c.rcon("chunky progress").strip()
    c.rcon("chunky pause")
    c.owner("pregen paused for the opening; run `chunky continue` at a quiet hour if it wasn't done. "
            f"chunky said: {progress[:300]}")


def step_open(c: Ctx, t0: float) -> None:
    c.setenv("SMP_OPENS_AT", "")
    c.env["SMP_OPENS_AT"] = ""
    c.sh("docker", "compose", "up", "-d", "gateway")


def step_announce(c: Ctx, t0: float) -> None:
    c.rcon('title @a title {"text":"SEASON 1","color":"#8fd19e"}')
    c.rcon('title @a subtitle {"text":"smp.cuzzilla.fun is open","color":"#e9ecef"}')
    c.public("the season is open. come in.", everyone=True)   # owner: launch may ping @everyone
    c.owner("the season is open (gate lifted, smp healthy)")


PREPARE = [("preflight", step_preflight), ("tell", step_tell), ("gate", step_gate), ("backup-stop", step_backup_stop),
           ("wipe-test-data", step_wipe_test_data), ("archive-gallery", step_archive_gallery), ("wipe-world", step_wipe_world), ("season-phase", step_season_phase),
           ("pregen", step_pregen)]
OPEN = [("health", step_health), ("pregen-check", step_pregen_check), ("open", step_open), ("announce", step_announce)]


# ---------------------------------------------------------------- state machine
def load_state(c: Ctx) -> dict:
    p = c.data / "launch" / "state.json"
    try:
        return json.loads(p.read_text())
    except (OSError, ValueError):
        return {"done": {}, "failures": {}}


def save_state(c: Ctx, s: dict) -> None:
    p = c.data / "launch" / "state.json"
    p.parent.mkdir(parents=True, exist_ok=True)
    tmp = p.with_suffix(".tmp")
    tmp.write_text(json.dumps(s, indent=1))
    tmp.replace(p)


def tick(c: Ctx) -> str:
    """Do what's due. Returns a short status word (waiting / prepared / open / failed:<step> / finished)."""
    t0 = season_start(c.repo)
    prep_at = t0 - c.prepare_hours * 3600
    s = load_state(c)
    if s.get("t0") not in (None, t0) and not s["done"]:
        s["t0"] = t0                                   # the date moved before anything happened: fine
    s["t0"] = t0
    now = c.now()
    # the date moved after the gate went up: keep the gate (it only opens with the open step), show the new time
    if "gate" in s["done"] and "open" not in s["done"] and c.env.get("SMP_OPENS_AT") != str(int(t0)):
        c.setenv("SMP_OPENS_AT", str(int(t0)))
        c.env["SMP_OPENS_AT"] = str(int(t0))
        c.sh("docker", "compose", "up", "-d", "gateway")
        try:                                           # smp-polish reads season.start once: day counter, recaps, museum
            c.rcon("smppolish reload")
            reloaded = "smp-polish reloaded"
        except StepError as e:
            reloaded = f"smp-polish reload FAILED ({e}): run `smppolish reload` in the console"
        c.owner(f"the season start moved: opens in {until(t0 - now)} now; {reloaded}. "
                "Redeploy the teaser so its countdown shows the new time.")
    if now < prep_at:
        save_state(c, s)
        return "waiting"
    for stage, steps, due in (("prepare", PREPARE, prep_at), ("open", OPEN, t0)):
        if now < due:
            save_state(c, s)
            return "prepared"
        for name, fn in steps:
            fresh = load_state(c)                      # another tick may have finished it meanwhile (ops.sh also locks)
            s["done"].update(fresh.get("done") or {})
            if name in s["done"]:
                continue
            try:
                c.say(f"step {name}")
                fn(c, t0)
            except Exception as e:                     # any failure, not only expected ones, is recorded and reported
                if not isinstance(e, StepError):
                    e = StepError(f"{type(e).__name__}: {e}")
                n = s["failures"].get(name, 0) + 1
                s["failures"][name] = n
                save_state(c, s)
                if n == 1 or n % 6 == 0:               # first failure, then every half hour: no DM flood
                    c.owner(f"step '{name}' failed (attempt {n}, retrying every tick): {e}")
                return f"failed:{name}"
            s["done"][name] = c.now()
            save_state(c, s)
            if name == "pregen":
                c.owner(f"prepared: season world generating (radius {c.pregen_radius}), opens in {until(t0 - c.now())}")
    return "finished" if now > t0 + 3600 else "open"


def plan(c: Ctx) -> list[str]:
    out = []
    try:
        t0 = season_start(c.repo)
    except StepError as e:
        return [f"!! {e}"]
    prep = t0 - c.prepare_hours * 3600
    now = c.now()
    out.append(f"prepare in {until(prep - now)} (T0 - {c.prepare_hours:g} h), open in {until(t0 - now)}"
               + ("  [prepare is due]" if now >= prep else ""))
    s = load_state(c)
    for name, _ in PREPARE + OPEN:
        out.append(f"  {'done ' if name in s['done'] else 'todo '} {name}"
                   + (f"  (failed {s['failures'][name]}x)" if name in s.get("failures", {}) else ""))
    missing = [k for k in SEEDS if not c.env.get(k)]
    out.append("ok  secret seeds" if not missing else f"!!  secret seeds missing: {len(missing)}")
    newest = max((p.stat().st_mtime for p in c.backups.glob("world-*.tar.gz")), default=0)
    out.append(f"{'ok ' if now - newest <= 7 * 3600 else '!! '} newest world backup {until(now - newest)} old")
    free = shutil.disk_usage(c.data).free // 2**30
    out.append(f"{'ok ' if free >= 10 else '!! '} {free} GB free on the data disk")
    return out


# ---------------------------------------------------------------- real-world wiring
def read_env(repo: Path) -> dict:
    env = {}
    p = repo / ".env"
    if p.is_file():
        for line in p.read_text().splitlines():
            m = re.match(r"^([A-Z0-9_]+)=(.*)$", line)
            if m:
                v = m.group(2)
                if len(v) >= 2 and v[0] == v[-1] and v[0] in "\"'":    # KEY="x" is valid for compose: x
                    v = v[1:-1]
                env[m.group(1)] = v
    return env


def real_ctx() -> Ctx:
    env = read_env(REPO)
    data = Path(env.get("SMP_DATA_DIR") or REPO / "data")
    backups = Path(env.get("SMP_BACKUP_DIR") or REPO / "backups")
    data = data if data.is_absolute() else REPO / data
    backups = backups if backups.is_absolute() else REPO / backups

    def run(argv):
        try:
            p = subprocess.run(argv, cwd=REPO, capture_output=True, text=True, timeout=1800)
        except subprocess.TimeoutExpired as e:
            return 124, f"timed out after {e.timeout:.0f} s"
        return p.returncode, p.stdout + p.stderr

    def setenv(key, value):
        subprocess.run([str(REPO / "ops.sh"), "setenv", key, value], cwd=REPO, check=True)

    def direct_dm(text):
        token, owner = env.get("DISCORD_BOT_TOKEN", ""), env.get("DISCORD_OWNER_ID", "").strip()
        if not token or not owner.isdigit():
            return False
        import urllib.request
        h = {"Authorization": f"Bot {token}", "Content-Type": "application/json", "User-Agent": "smp.cuzzilla.fun-launch"}
        try:
            r = urllib.request.urlopen(urllib.request.Request("https://discord.com/api/v10/users/@me/channels",
                                       data=json.dumps({"recipient_id": owner}).encode(), headers=h), timeout=15)
            ch = json.loads(r.read())["id"]
            urllib.request.urlopen(urllib.request.Request(f"https://discord.com/api/v10/channels/{ch}/messages",
                                   data=json.dumps({"content": text[:1900], "allowed_mentions": {"parse": []}}).encode(),
                                   headers=h), timeout=15)
            return True
        except Exception as e:
            print("launch: direct DM failed:", e, flush=True)
            return False

    return Ctx(REPO, data, backups, env, run=run, setenv=setenv, direct_dm=direct_dm,
               prepare_hours=float(env.get("LAUNCH_PREPARE_HOURS") or 24),
               pregen_radius=int(env.get("LAUNCH_PREGEN_RADIUS") or 5000),
               rehearsal=env.get("LAUNCH_REHEARSAL") == "1")


def main(argv: list[str]) -> int:
    cmd = argv[1] if len(argv) > 1 else "plan"
    c = real_ctx()
    if cmd == "plan":
        print("\n".join(plan(c)))
        return 0
    if cmd == "status":
        print(json.dumps(load_state(c), indent=1))
        return 0
    if cmd == "tick":
        try:
            print("launch:", tick(c))
        except StepError as e:
            print("launch: not ready:", e)
            st = load_state(c)
            if st.get("not_ready") != str(e):          # once per distinct problem, not every 5 minutes
                c.owner(f"the launch can't run: {e}")
                st["not_ready"] = str(e)
                save_state(c, st)
            return 1
        except Exception as e:                         # never die silently: log + tell the owner
            print(f"launch: error: {type(e).__name__}: {e}")
            c.owner(f"the launch tick crashed: {type(e).__name__}: {e}")
            return 1
        return 0
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
