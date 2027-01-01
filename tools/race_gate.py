#!/usr/bin/env python3
"""The one thing the main computer may run on the second one (race/SECOND-COMPUTER.md): this script, and nothing else.

Its key stands in the second computer's ~/.ssh/authorized_keys with a forced command, so whatever the other side asks for,
sshd starts this and passes the request along in SSH_ORIGINAL_COMMAND:

    command="python3 smp/tools/race_gate.py",restrict ssh-ed25519 AAAA... racing

It can look, restart racing, kick one name, and read backups. It can't open a shell, write a file, stop the server for good or read
anything else: whoever takes over the main computer gets no further than that.

  status            JSON for tools/watchdog.py      logs              follow racing's log
  restart           restart the racing server       list              who is racing
  kick <name>       (a ban: ./ops.sh players ban)   laps              tools/race_laps.py
  backup-now        pack one now                    backups           "<name> <bytes> <sha256>", oldest first
  backup-get <name> that archive on stdout          prune-logs        logs older than 14 days (they name IPs)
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
ARCHIVE = re.compile(r"race-[0-9A-Za-z_-]+\.(tgz|tar\.gz)")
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


DATA = folder("SMP_DATA_DIR", "./data", "/race")
BACKUPS = folder("SMP_BACKUP_DIR", "./backups", "-race")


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


def archives() -> list[Path]:
    old = time.time() - SETTLED
    return sorted((p for p in BACKUPS.glob("race-*") if ARCHIVE.fullmatch(p.name) and p.is_file() and not p.is_symlink()
                   and p.stat().st_mtime < old), key=lambda p: p.stat().st_mtime)


def status() -> dict:
    out: dict = {"services": {}}
    rc, ids = run("docker", "compose", "ps", "-aq")
    if rc != 0:
        out["error"] = f"docker compose ps failed: {ids.strip()[:120]}"
    elif ids.split():
        for line in run("docker", "inspect", "--format", INSPECT, *ids.split())[1].splitlines():
            w = line.split()
            if len(w) == 5 and w[2].isdigit():
                out["services"][w[0]] = {"state": w[1], "restarts": int(w[2]), "health": w[3], "started": w[4]}
    rc, text = run("docker", "compose", "exec", "-T", "race", "rcon-cli", "list")
    out["rcon"] = rc == 0 and "players online" in text
    out["names"] = any(run("docker", "compose", "exec", "-T", "race", "timeout", "4", "getent", "hosts", n)[0] not in (2, 124) for n in OUTSIDE)
    out["free"] = min(shutil.disk_usage(p).free for p in (DATA if DATA.is_dir() else REPO, "/"))
    out["moved_away"] = (DATA / "MOVED-AWAY").exists()
    jar = REPO / "smp/plugins/smp-polish.jar"
    out["jar"] = sha(jar) if jar.is_file() else ""
    done = archives()
    out["backup"] = done[-1].stat().st_mtime if done else 0
    return out


def main(asked: str) -> int:
    try:
        words = shlex.split(asked)
    except ValueError:
        words = []
    verb, args = (words[0], words[1:]) if words else ("", [])
    compose = ["docker", "compose"]
    plain = {
        "logs": [*compose, "logs", "-f", "--tail=100", "race"],
        "restart": [*compose, "restart", "race"],
        "list": [*compose, "exec", "-T", "race", "rcon-cli", "list"],
        "laps": [sys.executable, "tools/race_laps.py", str(DATA)],
        "backup-now": [*compose, "exec", "-T", "race-backup", "backup", "now"],
    }
    if verb in plain and not args:
        return subprocess.run(plain[verb], cwd=REPO, stdin=subprocess.DEVNULL).returncode
    if verb == "status" and not args:
        print(json.dumps(status()))
        return 0
    if verb == "kick" and len(args) == 1 and NAME.fullmatch(args[0]):
        return subprocess.run([*compose, "exec", "-T", "race", "rcon-cli", "kick", args[0], "banned"], cwd=REPO, stdin=subprocess.DEVNULL).returncode
    if verb == "backups" and not args:
        for p in archives():
            print(p.name, p.stat().st_size, sha(p))
        return 0
    if verb == "backup-get" and len(args) == 1 and args[0] in {p.name for p in archives()}:
        with open(BACKUPS / args[0], "rb") as f:
            shutil.copyfileobj(f, sys.stdout.buffer, 1 << 20)
        return 0
    if verb == "prune-logs" and not args:
        for p in (DATA / "logs").glob("*.log.gz"):
            if p.stat().st_mtime < time.time() - 14 * 86400:
                p.unlink()
        return 0
    print("race_gate: not something this key may do", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(os.environ.get("SSH_ORIGINAL_COMMAND", "") or shlex.join(sys.argv[1:])))
