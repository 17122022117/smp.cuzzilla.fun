#!/usr/bin/env python3
"""The one thing the main computer may run on the second one (race/SECOND-COMPUTER.md): this script, and nothing else.

"racing" in the names is from when only racing could move. Its key stands in the second computer's ~/.ssh/authorized_keys with a forced command, so whatever the other side asks for,
sshd starts this and passes the request along in SSH_ORIGINAL_COMMAND:

    command="python3 smp/tools/race_gate.py",restrict ssh-ed25519 AAAA... racing

It can look, restart a server that moved, kick one name, and read backups. It can't open a shell, write a file, stop the server for good or read
anything else: whoever takes over the main computer gets no further than that.

<server> is race, fps, kitpvp, plots or brawl; left away it is race. The last two sleep until somebody wants them (plots/run.sh): nothing here
wakes them, and they pack their backups themselves.

  status            JSON for tools/watchdog.py      logs <server>        follow its log
  restart <server>  restart it                      list <server>        who is on it
  kick <name>       from all of them (a ban)        laps                 tools/race_laps.py
  backup-now <s.>   pack one now                    backups <server>     "<name> <bytes> <sha256>", oldest first
  backup-get <name> that archive on stdout          prune-logs           logs older than 14 days (they name IPs)
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import time
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
NAME = re.compile(r"[A-Za-z0-9_]{3,16}")
SERVERS = ("race", "fps", "kitpvp", "plots", "brawl")
SLEEPERS = ("plots", "brawl")
ARCHIVE = r"-[0-9A-Za-z_-]+\.(tgz|tar\.gz)"
SETTLED = 120            # seconds: a younger archive may still be being written
OUTSIDE = ("discord.com", "api.modrinth.com")
INSPECT = ('{{index .Config.Labels "com.docker.compose.service"}} {{.State.Status}} {{.RestartCount}} '
           '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.State.StartedAt}}')


def setting(key: str, default: str = "") -> str:
    try:
        rows = re.findall(rf"(?m)^{key}=(.*)$", (REPO / ".env").read_text())
    except OSError:
        return default
    return (rows[-1].strip().strip("\"'") if rows else "") or default


def folder(key: str, default: str, tail: str) -> Path:
    return REPO / (setting(key, default).rstrip("/") + tail)          # an absolute setting wins over REPO


def data(server: str) -> Path:
    return folder("SMP_DATA_DIR", "./data", "/" + server)


def backups(server: str) -> Path:
    return folder("SMP_BACKUP_DIR", "./backups", "-" + server)


def lives_here(server: str) -> bool:
    return data(server).is_dir() and not (data(server) / "MOVED-AWAY").exists()


def says(server: str, what: str = "state") -> str:
    """What a sleeper's run.sh wrote down: `state`, or `crashed`."""
    try:
        return folder("SMP_DATA_DIR", "./data", f"/{server}-run/{what}").read_text(errors="replace")[:300]
    except OSError:
        return ""


def sleeps(server: str) -> bool:
    return server in SLEEPERS and not says(server).startswith("running ")


def run(*argv: str, timeout: float = 40) -> tuple[int, str]:
    """(code, what it printed); what it complained about only when it failed: a warning of compose is no container id."""
    try:
        p = subprocess.run(argv, cwd=REPO, capture_output=True, text=True, timeout=timeout)
        return p.returncode, p.stdout if p.returncode == 0 else p.stdout + p.stderr
    except (OSError, subprocess.TimeoutExpired) as e:
        return 124, type(e).__name__


def sha(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while piece := f.read(1 << 20):
            h.update(piece)
    return h.hexdigest()


def archives(server: str) -> list[Path]:
    old = time.time() - SETTLED
    return sorted((p for p in backups(server).glob(server + "-*") if re.fullmatch(server + ARCHIVE, p.name) and p.is_file() and not p.is_symlink()
                   and p.stat().st_mtime < old), key=lambda p: p.stat().st_mtime)


def status() -> dict:
    out: dict = {"services": {}, "servers": {}}
    rc, ids = run("docker", "compose", "ps", "-aq")
    if rc != 0:
        out["error"] = f"docker compose ps failed: {ids.strip()[:120]}"
    elif ids.split():
        for line in run("docker", "inspect", "--format", INSPECT, *ids.split())[1].splitlines():
            w = line.split()
            if len(w) == 5 and w[2].isdigit():
                out["services"][w[0]] = {"state": w[1], "restarts": int(w[2]), "health": w[3], "started": w[4]}
    for s in SERVERS:
        one = out["servers"][s] = {"moved_away": (data(s) / "MOVED-AWAY").exists()}
        if s in out["services"]:
            inside = ("docker", "compose", "exec", "-T", s)
            if not sleeps(s):
                rc, text = run(*inside, "rcon-cli", "list")
                one["rcon"] = rc == 0 and "players online" in text
            one["names"] = any(run(*inside, "timeout", "4", "getent", "hosts", n)[0] not in (2, 124) for n in OUTSIDE)
        if s in SLEEPERS:
            one.update(state=says(s), crashed=says(s, "crashed"), packed=max((p.stat().st_mtime for p in archives(s)), default=0))
            try:
                one["ran"] = (data(s) / "logs" / "latest.log").stat().st_mtime
            except OSError:
                one["ran"] = 0
    out.update(out["servers"]["race"])           # where the watchdog looked when only racing could move
    out["free"] = min(shutil.disk_usage(p).free for p in (data("race").parent if data("race").parent.is_dir() else REPO, "/"))
    jar = REPO / "smp/plugins/smp-polish.jar"
    out["jar"] = sha(jar) if jar.is_file() else ""
    return out


def main(asked: str) -> int:
    try:
        words = shlex.split(asked)
    except ValueError:
        words = []
    verb, args = (words[0], words[1:]) if words else ("", [])
    compose = ["docker", "compose"]
    server = "race" if not args else args[0] if len(args) == 1 and args[0] in SERVERS else ""
    plain = {
        "logs": [*compose, "logs", "-f", "--tail=100", server],
        "restart": [*compose, "restart", server],
        "list": [*compose, "exec", "-T", server, "rcon-cli", "list"],
        "backup-now": [*compose, "exec", "-T", server + "-backup", "backup", "now"],
    }
    if verb == "list" and server and sleeps(server):
        print(f"nobody is on {server}: {says(server).strip() or 'it does not say what it is doing'}")
        return 0
    if verb == "backup-now" and server in SLEEPERS:
        print(f"{server} packs its own backup each time it falls asleep", file=sys.stderr)
        return 1
    if verb in plain and server:
        return subprocess.run(plain[verb], cwd=REPO, stdin=subprocess.DEVNULL).returncode
    if verb == "laps" and not args:
        return subprocess.run([sys.executable, "tools/race_laps.py", str(data("race"))], cwd=REPO, stdin=subprocess.DEVNULL).returncode
    if verb == "status" and not args:
        print(json.dumps(status()))
        return 0
    if verb == "kick" and len(args) == 1 and NAME.fullmatch(args[0]):
        return max((subprocess.run([*compose, "exec", "-T", s, "rcon-cli", "kick", args[0], "banned"], cwd=REPO, stdin=subprocess.DEVNULL).returncode
                    for s in SERVERS if lives_here(s) and not sleeps(s)), default=0)
    if verb == "backups" and server:
        for p in archives(server):
            print(p.name, p.stat().st_size, sha(p))
        return 0
    if verb == "backup-get" and len(args) == 1:
        for p in (p for s in SERVERS for p in archives(s) if p.name == args[0]):
            with open(p, "rb") as f:
                shutil.copyfileobj(f, sys.stdout.buffer, 1 << 20)
            return 0
    if verb == "prune-logs" and not args:
        for p in (p for s in SERVERS for p in (data(s) / "logs").glob("*.log.gz")):
            if p.stat().st_mtime < time.time() - 14 * 86400:
                p.unlink()
        return 0
    print("race_gate: not something this key may do", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(os.environ.get("SSH_ORIGINAL_COMMAND", "") or shlex.join(sys.argv[1:])))
