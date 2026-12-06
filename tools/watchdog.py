#!/usr/bin/env python3
"""Health watchdog (owner, 2026-12-05): cron runs it every 5 minutes (`./ops.sh watchdog`); the owner gets a Discord DM
when something breaks and when it recovers. DMs go straight to Discord's API with the bot token from .env, so a
crashed bot container can still be reported.

Checks: every compose service running; the site (login page, /season0/, /kitpvp/ and /map/ gated); the smp answering RCON;
TLS certificate days left; newest world + gateway backups; free disk space (data disk and /).
No flapping: a check must fail twice in a row (10 min) before it alerts (a planned restart stays quiet); one
"recovered" message; a reminder every 6 h while it stays broken. State: $SMP_DATA_DIR/watchdog/state.json.

  watchdog.py check   run the checks, alert on changes
  watchdog.py show    run the checks, print them, change nothing (no DMs)
"""
from __future__ import annotations

import datetime as dt
import json
import re
import shutil
import ssl
import subprocess
import sys
import time
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable

REPO = Path(__file__).resolve().parents[1]
SERVICES = ["gateway", "velocity", "smp", "limbo", "bot", "backup", "museum", "kitpvp"]
HOST = "play.smp.cuzzilla.fun"
FAILS_BEFORE_ALERT = 2
REMIND_EVERY = 6 * 3600


@dataclass
class Ctx:
    data: Path
    backups: Path
    env: dict
    now: Callable[[], float] = time.time
    run: Callable[[list], tuple] = None              # argv -> (rc, output)
    http: Callable[[str], int] = None                # path on the local site -> status (no redirects followed)
    cert_days: Callable[[], float] = None
    disk_free: Callable[[str], int] = None           # path -> free bytes
    send: Callable[[str], bool] = None               # owner DM
    sent: list = field(default_factory=list)


def checks(c: Ctx) -> dict[str, str | None]:
    """name -> None when fine, else a short reason."""
    out: dict[str, str | None] = {}
    rc, ps = c.run(["docker", "compose", "ps", "--format", "{{.Service}} {{.State}}"])
    states = dict(l.split(None, 1) for l in ps.splitlines() if " " in l) if rc == 0 else {}
    for s in SERVICES:
        st = states.get(s, "missing")
        out[f"service:{s}"] = None if st.startswith("running") else f"{s} is {st}"
    for path, want in (("/", 200), ("/healthz", 200), ("/season0/", 302), ("/kitpvp/", 302), ("/map/", 302)):
        got = c.http(path)
        out[f"site:{path}"] = None if got == want else f"{path} answered {got} (expected {want})"
    rc, lst = c.run(["docker", "compose", "exec", "-T", "smp", "rcon-cli", "list"])
    out["smp:rcon"] = None if rc == 0 and "players online" in lst else "the smp doesn't answer RCON"
    days = c.cert_days()
    out["tls:cert"] = (None if days is not None and days >= 14
                       else "TLS certificate unreadable" if days is None else f"TLS certificate expires in {days:.0f} days")
    now = c.now()
    for name, pattern, max_age in (("backup:world", "world-*.tar.gz", 7 * 3600),):
        newest = max((p.stat().st_mtime for p in c.backups.glob(pattern)), default=0)
        out[name] = None if now - newest <= max_age else f"newest world backup is {(now - newest) / 3600:.0f} h old"
    gw = Path(str(c.backups).rstrip("/") + "-gateway")
    newest = max((p.stat().st_mtime for p in gw.glob("gateway-*.db")), default=0)
    out["backup:gateway"] = None if now - newest <= 7 * 3600 else f"newest gateway backup is {(now - newest) / 3600:.0f} h old"
    for name, path, need in (("disk:data", str(c.data), 20), ("disk:root", "/", 2)):
        free = c.disk_free(path) // 2**30
        out[name] = None if free >= need else f"only {free} GB free on {path}"
    return out


def load(c: Ctx) -> dict:
    try:
        return json.loads((c.data / "watchdog" / "state.json").read_text())
    except (OSError, ValueError):
        return {}


def save(c: Ctx, s: dict) -> None:
    p = c.data / "watchdog" / "state.json"
    p.parent.mkdir(parents=True, exist_ok=True)
    tmp = p.with_suffix(".tmp")
    tmp.write_text(json.dumps(s, indent=1))
    tmp.replace(p)


def step(c: Ctx) -> list[str]:
    """Run the checks once; returns the messages sent (also delivered through c.send)."""
    st = load(c)
    now = c.now()
    msgs = []
    for name, reason in checks(c).items():
        cur = st.get(name, {"fails": 0, "alerted": 0})
        if reason is None:
            if cur.get("alerted"):
                msgs.append(f"recovered: {name}")
            cur = {"fails": 0, "alerted": 0}
        else:
            cur["fails"] = cur.get("fails", 0) + 1
            cur["reason"] = reason
            if cur["fails"] >= FAILS_BEFORE_ALERT and (not cur.get("alerted") or now - cur["alerted"] >= REMIND_EVERY):
                msgs.append(("still broken: " if cur.get("alerted") else "") + reason)
                cur["alerted"] = now
        st[name] = cur
    save(c, st)
    if msgs:
        c.send("smp.cuzzilla.fun watchdog\n" + "\n".join("• " + m for m in msgs))
    return msgs


# ---------------------------------------------------------------- real-world wiring
def read_env() -> dict:
    env = {}
    p = REPO / ".env"
    if p.is_file():
        for line in p.read_text().splitlines():
            m = re.match(r"^([A-Z0-9_]+)=(.*)$", line)
            if m:
                env[m.group(1)] = m.group(2)
    return env


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):
        return None


def real_ctx() -> Ctx:
    env = read_env()
    data = Path(env.get("SMP_DATA_DIR") or REPO / "data")
    backups = Path(env.get("SMP_BACKUP_DIR") or REPO / "backups")
    data = data if data.is_absolute() else REPO / data
    backups = backups if backups.is_absolute() else REPO / backups
    tls = ssl.create_default_context()

    def run(argv):
        try:
            p = subprocess.run(argv, cwd=REPO, capture_output=True, text=True, timeout=60)
            return p.returncode, p.stdout + p.stderr
        except subprocess.TimeoutExpired:
            return 124, "timeout"

    def http(path):
        # through nginx on this box, with the real host name (real certificate check)
        ctx = ssl.create_default_context()
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        opener = urllib.request.build_opener(NoRedirect, urllib.request.HTTPSHandler(context=ctx))
        req = urllib.request.Request(f"https://127.0.0.1:8443{path}", headers={"Host": HOST})
        try:
            return opener.open(req, timeout=10).status
        except urllib.error.HTTPError as e:
            return e.code
        except Exception:
            return 0

    def cert_days():
        try:
            import socket
            with socket.create_connection(("127.0.0.1", 8443), timeout=10) as s:
                ctx = ssl.create_default_context()
                ctx.check_hostname = False
                ctx.verify_mode = ssl.CERT_NONE
                with ctx.wrap_socket(s, server_hostname=HOST) as t:
                    der = t.getpeercert(binary_form=True)
            pem = ssl.DER_cert_to_PEM_cert(der)
            out = subprocess.run(["openssl", "x509", "-noout", "-enddate"], input=pem, capture_output=True, text=True).stdout
            end = dt.datetime.strptime(out.strip().split("=", 1)[1], "%b %d %H:%M:%S %Y %Z").replace(tzinfo=dt.timezone.utc)
            return (end.timestamp() - time.time()) / 86400
        except Exception:
            return None

    def send(text):
        token, owner = env.get("DISCORD_BOT_TOKEN", ""), env.get("DISCORD_OWNER_ID", "").strip()
        if not token or not owner.isdigit():
            print("watchdog (no DISCORD_BOT_TOKEN / DISCORD_OWNER_ID):", text)
            return False
        h = {"Authorization": f"Bot {token}", "Content-Type": "application/json", "User-Agent": "smp.cuzzilla.fun-watchdog"}
        try:
            r = urllib.request.urlopen(urllib.request.Request("https://discord.com/api/v10/users/@me/channels",
                                       data=json.dumps({"recipient_id": owner}).encode(), headers=h), timeout=15)
            ch = json.loads(r.read())["id"]
            urllib.request.urlopen(urllib.request.Request(f"https://discord.com/api/v10/channels/{ch}/messages",
                                   data=json.dumps({"content": text[:1900], "allowed_mentions": {"parse": []}}).encode(),
                                   headers=h), timeout=15)
            return True
        except Exception as e:
            print("watchdog: DM failed:", e, "|", text)
            return False

    return Ctx(data, backups, env, run=run, http=http, cert_days=cert_days,
               disk_free=lambda p: shutil.disk_usage(p).free, send=send)


def main(argv: list[str]) -> int:
    cmd = argv[1] if len(argv) > 1 else "show"
    c = real_ctx()
    if cmd == "show":
        for name, reason in checks(c).items():
            print(f"{'ok ' if reason is None else '!! '} {name}" + (f"  {reason}" if reason else ""))
        return 0
    if cmd == "check":
        for m in step(c):
            print(m)
        return 0
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
