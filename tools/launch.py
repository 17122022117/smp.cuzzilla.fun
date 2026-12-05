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
    log: list = field(default_factory=list)
    prepare_hours: float = 24.0
    pregen_radius: int = 5000

    def say(self, msg: str) -> None:
        line = time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime(self.now())) + " " + msg
        self.log.append(line)
        print(line, flush=True)

    def sh(self, *argv: str, ok=(0,)) -> str:
        rc, out = self.run(list(argv))
        if rc not in ok:
            raise StepError(f"{' '.join(argv)} -> exit {rc}: {out.strip()[-300:]}")
        return out

    def rcon(self, cmd: str) -> str:
        return self.sh("docker", "compose", "exec", "-T", "smp", "rcon-cli", cmd)

    def bot_event(self, payload: dict) -> bool:
        """POST an event to the bot (owner DM / public post). Never fatal: launch goes on if Discord is down."""
        code = ("import json,os,urllib.request;"
                "r=urllib.request.Request('http://127.0.0.1:8090/event',data=os.environ['P'].encode(),"
                "headers={'X-SMP-Secret':os.environ['BOT_EVENT_SECRET'],'Content-Type':'application/json'});"
                "print(urllib.request.urlopen(r,timeout=10).status)")
        rc, out = self.run(["docker", "compose", "exec", "-T", "-e", "P=" + json.dumps(payload), "bot", "python", "-c", code])
        return rc == 0

    def owner(self, text: str) -> None:
        self.say("owner: " + text)
        self.bot_event({"type": "admin", "text": "launch: " + text})

    def public(self, text: str, everyone: bool = False) -> None:
        self.bot_event({"type": "announce", "text": text, "everyone": everyone})


# ---------------------------------------------------------------- the season start (private, re-read every tick)
def season_start(repo: Path) -> float:
    p = repo / "smp" / "private" / "polish.yml"
    try:
        start = ((yaml.safe_load(p.read_text()) or {}).get("season") or {}).get("start")
    except OSError as e:
        raise StepError(f"no private config: {e}")
    if not start:
        raise StepError("season.start is not set in the private config")
    return dt.datetime.fromisoformat(str(start)).timestamp()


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


TEST_DATA = ["vaults.yml", "graves.yml", "warps.yml", "images", "images.yml"]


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


def step_wipe_world(c: Ctx, t0: float) -> None:
    for name in ("world", "world_nether", "world_the_end"):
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
           ("wipe-test-data", step_wipe_test_data), ("wipe-world", step_wipe_world), ("season-phase", step_season_phase),
           ("pregen", step_pregen)]
OPEN = [("health", step_health), ("open", step_open), ("announce", step_announce)]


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
        c.owner(f"the season start moved: opens in {until(t0 - now)} now")
    if now < prep_at:
        save_state(c, s)
        return "waiting"
    for stage, steps, due in (("prepare", PREPARE, prep_at), ("open", OPEN, t0)):
        if now < due:
            save_state(c, s)
            return "prepared"
        for name, fn in steps:
            if name in s["done"]:
                continue
            try:
                c.say(f"step {name}")
                fn(c, t0)
            except StepError as e:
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
                env[m.group(1)] = m.group(2)
    return env


def real_ctx() -> Ctx:
    env = read_env(REPO)
    data = Path(env.get("SMP_DATA_DIR") or REPO / "data")
    backups = Path(env.get("SMP_BACKUP_DIR") or REPO / "backups")
    data = data if data.is_absolute() else REPO / data
    backups = backups if backups.is_absolute() else REPO / backups

    def run(argv):
        p = subprocess.run(argv, cwd=REPO, capture_output=True, text=True, timeout=1800)
        return p.returncode, p.stdout + p.stderr

    def setenv(key, value):
        subprocess.run([str(REPO / "ops.sh"), "setenv", key, value], cwd=REPO, check=True)

    return Ctx(REPO, data, backups, env, run=run, setenv=setenv,
               prepare_hours=float(env.get("LAUNCH_PREPARE_HOURS") or 24),
               pregen_radius=int(env.get("LAUNCH_PREGEN_RADIUS") or 5000))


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
            return 1
        return 0
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
