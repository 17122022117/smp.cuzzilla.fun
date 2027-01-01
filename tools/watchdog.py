#!/usr/bin/env python3
"""Health watchdog (owner, 2026-12-05): cron runs it every 5 minutes (`./ops.sh watchdog`); the owner gets a Discord DM
when something breaks and when it recovers. DMs go straight to Discord's API with the bot token from .env, so a
crashed bot container can still be reported.

Checks: every compose service running; the site (login page, /season0/, /kitpvp/, /fps/, /race/, /plots/, /brawl/ and /map/ gated); the smp answering RCON;
every container that needs the internet can look up a name there;
servers on a second computer (race/SECOND-COMPUTER.md): that computer answers, they run there and only there, the
containers here reach it by name, its disk, and a fresh copy of its backup here;
TLS certificate days left; newest world backup fresh, passing `gzip -t` (once per file) and not much smaller than
the one before; gateway backups; the weekly restore drill's result (ops.sh restore-drill-cron); `check` also keeps a
weekly copy of a verified world backup in $SMP_BACKUP_DIR-weekly (the backup container prunes after 5 days); free disk space (data disk and /); the data disk mounted
(SMP_DATA_MOUNT, set by watchdog-schedule) and the smp world's level.dat present. With the data dir gone, state lives in
the repo (watchdog-state.local.json) so an unmounted disk is still reported.
A check alerts after failing twice in a row (10 min; a planned restart stays quiet) or 3 times within the last hour
(crash loops and flapping); a container that restarted by itself or reports "unhealthy" counts as a failure. One
"recovered" message once it passes twice in a row; a reminder every 6 h while it stays broken. A DM only counts as
sent when Discord accepted it (otherwise it's retried next run). A check that crashes is itself reported.
State: $SMP_DATA_DIR/watchdog/state.json.

  watchdog.py check   run the checks, alert on changes
  watchdog.py show    run the checks, print them (+ the smp's view-distance cap), change nothing (no DMs)
"""
from __future__ import annotations

import datetime as dt
import hashlib
import json
import os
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
SERVICES = ["gateway", "velocity", "smp", "limbo", "bot", "backup", "museum", "kitpvp", "fps", "race", "plots", "brawl"]
ONLINE = [s for s in SERVICES if s not in ("limbo", "backup")]       # these talk to somebody outside (`dns:` in docker-compose.yml)
OUTSIDE = ("discord.com", "api.modrinth.com")
HOST = "play.smp.cuzzilla.fun"
FAILS_BEFORE_ALERT = 2
WINDOW = 12                  # samples kept per check (1 h at the 5-min cron)
WINDOW_FAILS = 3             # failures within the window that alert even when never two in a row
OKS_BEFORE_RECOVERED = 2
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
    send: Callable[[str], bool] = None               # owner DM; True only when Discord accepted it
    sent: list = field(default_factory=list)
    restarts: dict = field(default_factory=dict)     # service -> RestartCount seen last run (updated by checks)
    verified: dict = field(default_factory=dict)     # "name:size" -> True/False (gzip -t result, cached)
    booting: set = field(default_factory=set)        # services started < STARTUP_GRACE ago (filled by check_services)
    is_mount: Callable[[str], bool] = os.path.ismount


INSPECT_FMT = ('{{index .Config.Labels "com.docker.compose.service"}} {{.RestartCount}} '
               '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.State.StartedAt}}')
STARTUP_GRACE = 180     # a container (re)started on purpose this recently is booting, not broken (crashes still count:
                        # they raise RestartCount)


def race_live(c: Ctx) -> bool:
    """Racing's checks only once the operator opened it (.env RACE_LIVE=1, race/README.md): a deploy before the race
    service is up must never alert."""
    return c.env.get("RACE_LIVE", "0").strip().lower() in ("1", "true", "yes")


CAN_MOVE = {"race": "racing", "fps": "the shooter", "kitpvp": "KitPvP", "plots": "the plot server", "brawl": "the Brawl server"}
SLEEPERS = ("plots", "brawl")     # asleep until somebody wants them (plots/run.sh); they pack their own backups


def away(c: Ctx) -> list[str]:
    """The servers that run on the second computer (race/SECOND-COMPUTER.md): COMPOSE_FILE in .env is the one place that says so."""
    layers = c.env.get("COMPOSE_FILE", "").split(":")
    return [s for s in CAN_MOVE if f"{s}/away.compose.yml" in layers]


def plots_live(c: Ctx) -> bool:
    """The same for the plot server (PLOTS_LIVE=1, plots/README.md)."""
    return c.env.get("PLOTS_LIVE", "0").strip().lower() in ("1", "true", "yes")


def brawl_live(c: Ctx) -> bool:
    """The same for Brawl (BRAWL_LIVE=1, brawl/README.md)."""
    return c.env.get("BRAWL_LIVE", "0").strip().lower() in ("1", "true", "yes")


def shut(c: Ctx, name: str) -> bool:
    """A side server that isn't open yet: not checked at all."""
    if name.strip("/") == "brawl":
        return not brawl_live(c)
    return name.strip("/") == "race" and not race_live(c) or name.strip("/") == "plots" and not plots_live(c)


def check_services(c: Ctx, out: dict) -> None:
    rc, ps = c.run(["docker", "compose", "ps", "--format", "{{.Service}} {{.State}}"])
    if rc != 0:
        raise RuntimeError(f"docker compose ps failed: {ps.strip()[:120]}")
    states = dict(l.split(None, 1) for l in ps.splitlines() if " " in l)
    c.booting.clear()
    health: dict[str, tuple[int, str]] = {}
    rc, ids = c.run(["docker", "compose", "ps", "-q"])
    if rc == 0 and ids.split():
        rc, ins = c.run(["docker", "inspect", "--format", INSPECT_FMT, *ids.split()])
        for line in ins.splitlines() if rc == 0 else []:
            parts = line.split()
            if len(parts) >= 3 and parts[1].isdigit():
                health[parts[0]] = (int(parts[1]), parts[2])
            if len(parts) == 4:
                try:
                    started = dt.datetime.fromisoformat(parts[3][:26].rstrip("Z") + "+00:00").timestamp()
                    if c.now() - started < STARTUP_GRACE:
                        c.booting.add(parts[0])
                except ValueError:
                    pass
    for s in SERVICES:
        if shut(c, s):
            out[f"service:{s}"] = None
            continue
        if s in away(c):                         # it must NOT run here: check_second looks after it
            out[f"{s}:twice"] = None if s not in states else (
                f"{s} runs here although it lives on the second computer: docker compose rm -sf {s}")
            continue
        st = states.get(s, "missing")
        reason = None if st.startswith("running") else f"{s} is {st}"
        crashed = False
        if s in health:
            count, hs = health[s]
            before = c.restarts.get(s)
            crashed = before is not None and count > before
            if reason is None and crashed:
                reason = f"{s} restarted by itself ({count - before}x since the last check: crash?)"
            if reason is None and hs == "unhealthy" and s not in c.booting:
                reason = f"{s} is unhealthy"
            c.restarts[s] = count
        if s in c.booting and crashed:
            c.booting.discard(s)                 # a crash restart gets no grace
        out[f"service:{s}"] = reason


def check_site(c: Ctx, out: dict) -> None:
    paths = tuple(p for p in (("/", 200), ("/healthz", 200), ("/season0/", 302), ("/kitpvp/", 302), ("/fps/", 302), ("/race/", 302), ("/plots/", 302), ("/brawl/", 302),
                              ("/map/", 302), ("/gallery", 302)) if not shut(c, p[0]))
    if "gateway" in c.booting:
        for path, _ in paths:
            out[f"site:{path}"] = None
        return
    for path, want in paths:
        got = c.http(path)
        out[f"site:{path}"] = None if got == want else f"{path} answered {got} (expected {want})"


def check_rcon(c: Ctx, out: dict) -> None:
    """RCON on every game server, and smp-polish loaded on the smp (review OPS-8: a plugin that failed to enable left
    RCON answering and every check green, while combat, drops, the season end and museum mode all live in it)."""
    for s in ("smp", "museum", "kitpvp", "fps", "race"):
        if s in away(c) and not shut(c, s):
            continue                                # check_second
        if s in c.booting or shut(c, s):
            out[f"{s}:rcon"] = None
            continue
        rc, lst = c.run(["docker", "compose", "exec", "-T", s, "rcon-cli", "list"])
        out[f"{s}:rcon"] = None if rc == 0 and "players online" in lst else f"the {s} doesn't answer RCON"
    if "smp" in c.booting or out["smp:rcon"]:
        out["smp:polish"] = None                    # no RCON: that is the reported problem
        return
    rc, plugins = c.run(["docker", "compose", "exec", "-T", "smp", "rcon-cli", "plugins"])
    out["smp:polish"] = None if rc == 0 and "SmpPolish" in plugins else "smp-polish isn't loaded on the smp"


def check_names(c: Ctx, out: dict) -> None:
    """Can every container look up a name outside? On 2026-12-31 the homelab started without its network and all of them kept a
    DNS server nobody could reach: no Discord, no logins, no start of the plots, until they were restarted."""
    def fails(argv: list) -> bool:
        return all(c.run([*argv, "timeout", "4", "getent", "hosts", name])[0] in (2, 124) for name in OUTSIDE)   # (1 = it isn't running)
    bad = [s for s in ONLINE if s not in c.booting and not shut(c, s) and s not in away(c) and fails(["docker", "compose", "exec", "-T", s])]
    if not bad:
        out["net:names"] = None
    elif fails([]):
        out["net:names"] = "the homelab itself can't look up names: its network or internet is down"
    else:
        out["net:names"] = f"can't look up names (Discord, logins, downloads): {', '.join(bad)}. Cure: restart the containers (docker compose restart)"


COPY_AGE = 50 * 3600           # packed once a day over there and fetched once a day: older than this, two were missed
ASK = "import sys; from smpgate.plots import reaches; sys.exit(0 if reaches('{}') else 3)"      # (a sleeper is asked by its bell, and sleeps on)


def check_second(c: Ctx, out: dict) -> None:
    """Servers on a second computer. When that computer is away there is one message, about the computer: what can't be known is
    left out (not "fine": that would send a false "recovered")."""
    host, gone = c.env.get("RACE_SSH", "").strip(), away(c)
    out["race:settings"] = None if bool(host) == bool(gone) else (
        "RACE_SSH and COMPOSE_FILE in .env disagree about what runs on the second computer: tools/race-move.sh sets both")
    gone = [s for s in gone if not shut(c, s)]
    if not host or not gone:
        return
    rc, text = c.run(["ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=8", host, "status"])
    try:
        far = json.loads(text.strip().splitlines()[-1]) if rc == 0 else None
    except (ValueError, IndexError):
        far = None
    booting = {"gateway", "velocity"} & c.booting
    # 0 = yes, 3 = no, anything else = it couldn't be asked (no gateway, or one from before this release)
    linked = {s: None if booting else {0: True, 3: False}.get(c.run(["docker", "compose", "exec", "-T", "gateway", "python", "-c", ASK.format(s)])[0]) for s in gone}
    if not isinstance(far, dict):
        names = " + ".join(CAN_MOVE[s] for s in gone)
        out["second:reach"] = (
            f"the second computer doesn't answer: {names} down (it is off, or its network is gone). The smp and the other servers run on"
            if not any(linked.values()) else f"the second computer runs {names}, but can't be asked how it is (ssh: {text.strip()[-120:] or rc})")
        return
    out["second:reach"] = f"the second computer's Docker doesn't answer: {far['error']}" if far.get("error") else None
    if far.get("error"):
        return
    services, no_names = far.get("services", {}), []
    for s in CAN_MOVE:
        if s in gone:
            one = (far.get("servers") or {"race": far}).get(s, {})     # (without "servers": an older race_gate.py, which knew racing only)
            if _check_far(c, out, s, services, one, linked[s]) and not one.get("names"):
                no_names.append(s)
        elif s not in away(c) and services.get(s, {}).get("state") == "running":
            out[f"{s}:twice"] = f"{s} lives here, but one runs on the second computer too: docker compose rm -sf {s} there"
    out["second:names"] = (f"can't look up names on the second computer: {', '.join(no_names)}. Cure: ./ops.sh {no_names[0]} restart" if no_names else None)
    out["disk:second"] = None if far.get("free", 0) >= 10 * 2**30 else f"only {far.get('free', 0) // 2**30} GB free on the second computer"
    jar = REPO / "smp/plugins/smp-polish.jar"
    out["second:version"] = ("the second computer runs another smp-polish than this one: tools/race-move.sh sync"
                             if jar.is_file() and far.get("jar") != hashlib.sha256(jar.read_bytes()).hexdigest() else None)


def _check_far(c: Ctx, out: dict, server: str, services: dict, one: dict, linked: bool | None) -> bool:
    """One server over there, its backup container and the copy of its backup here. True = it is up and not just starting."""
    called, boots, sleeper = CAN_MOVE[server], False, server in SLEEPERS
    for name, title in ((server, called), *(() if sleeper else ((f"{server}-backup", f"the backup of {called}"),))):
        key = f"service:{server}" if name == server else f"second:{name}"
        s = services.get(name)
        if s is None or s["state"] != "running":
            why = " (its folder is marked as moved away)" if name == server and one.get("moved_away") else ""
            out[key] = f"{title} is {s['state'] if s else 'missing'} on the second computer{why}"
            continue
        before = c.restarts.get("second:" + name)
        crashed = before is not None and s["restarts"] > before
        c.restarts["second:" + name] = s["restarts"]
        try:
            young = c.now() - dt.datetime.fromisoformat(s["started"][:19] + "+00:00").timestamp() < STARTUP_GRACE
        except ValueError:
            young = False
        if name == server:
            boots = young and not crashed
        out[key] = (f"{title} restarted by itself on the second computer ({s['restarts'] - before}x since the last check: crash?)" if crashed
                    else f"{title} is unhealthy on the second computer" if s["health"] == "unhealthy" and not young else None)
    up = out[f"service:{server}"] is None and not boots
    if sleeper:
        silent = f"{called} doesn't answer RCON (second computer)"
        said = judge_sleeper(c, out, server, called, one.get("state", ""), one.get("crashed", ""), lambda: bool(one.get("rcon")), silent) if up else None
    else:
        out[f"{server}:rcon"] = f"the {server} doesn't answer RCON (second computer)" if up and not one.get("rcon") else None
    out[f"{server}:link"] = (f"{called} runs on the second computer, but the gateway here can't reach it: the network between the two is broken"
                             if up and linked is False else None)
    times = [p.stat().st_mtime for p in Path(str(c.backups).rstrip("/") + "-" + server).glob(server + "-*.t*gz")]
    if sleeper:                  # it packs when it falls asleep, maybe once in weeks: the newest one from there has to be here a day later
        packed, here = one.get("packed", 0), max(times, default=0)
        out[f"backup:{server}"] = None if here >= packed or c.now() - packed <= COPY_AGE else (
            f"the newest backup of {called} is {(c.now() - packed) / 3600:.0f} h old and its copy isn't here (./ops.sh {server} fetch)")
        if server == "plots":
            judge_plots_backup(c, out, said, one.get("ran", 0), max(packed, here))      # (from before the move: here)
        return up
    try:
        times.append((c.data / server / "MOVED-AWAY").stat().st_mtime)      # just moved: the old folder here is that fresh
    except OSError:
        pass
    age = c.now() - max(times, default=0)
    out[f"backup:{server}"] = None if age <= COPY_AGE else (
        f"the newest copy of the backup of {called} here is {age / 3600:.0f} h old (./ops.sh {server} fetch)" if times
        else f"no copy of the backup of {called} here")
    return up


PLOTS_START = 180        # the plot server should be up by then (docs/PLOTWORLD-PLAN.md § 4)
CRASH_NEWS = 3600        # a sleeping server that was killed: said for this long, it can be woken again anyway
PLOTS_BACKUP_DAYS = 3


def check_sleeper(c: Ctx, out: dict, name: str, live: bool, called: str, silent: str) -> tuple[str, str] | None:
    """A server that is mostly asleep on purpose (plots/run.sh), on this computer."""
    out[f"{name}:start"] = out[f"{name}:rcon"] = out[f"{name}:crash"] = None
    if not live or name in c.booting:
        return None

    def read(what: str) -> str:
        try:
            return (c.data / f"{name}-run" / what).read_text()
        except OSError:
            return ""

    def rcon() -> bool:
        rc, lst = c.run(["docker", "compose", "exec", "-T", name, "rcon-cli", "list"])
        return rc == 0 and "players online" in lst
    return judge_sleeper(c, out, name, called, read("state"), read("crashed"), rcon, silent)


def judge_sleeper(c: Ctx, out: dict, name: str, called: str, state: str, crashed: str, rcon, silent: str) -> tuple[str, str] | None:
    """What it says it is doing, a start that hangs, RCON while it is up. The same wherever it runs."""
    out[f"{name}:start"] = out[f"{name}:rcon"] = out[f"{name}:crash"] = None
    try:
        word, since, why = (state.strip() + "  ").split(" ", 2)
        age = c.now() - int(since)
    except ValueError:
        out[f"{name}:start"] = f"{called} doesn't say what it is doing ({name}-run/state)"
        return None
    try:                                                    # whatever it is doing by now: the players wake it again at once
        when, what = crashed.split(" ", 1)
        if c.now() - int(when) < CRASH_NEWS:
            out[f"{name}:crash"] = f"{called}: {what.strip()[:160]}"
    except ValueError:
        pass
    if word == "broken":
        out[f"{name}:start"] = f"{called} can't start: {why.strip()[:160]}"
    elif word == "full":
        whose = f"{called} should be awake" if "staying awake" in why else f"somebody wants {called}"      # (PLOTS_AWAKE / BRAWL_AWAKE)
        out[f"{name}:start"] = f"{whose}, but the computer has too little memory: {why.strip()[:160]}"
    elif word in ("starting", "stopping") and age > PLOTS_START:
        out[f"{name}:start"] = f"{called} has been {word} for {int(age // 60)} min"
    elif word == "running":
        out[f"{name}:rcon"] = None if rcon() else silent
    out[f"{name}:backup"] = f"{called}: {why.strip()[:160]}" if word in ("asleep", "running") and "backup" in why else None
    return word, why


def check_brawl(c: Ctx, out: dict) -> None:
    """Brawl sleeps like the plots. Its map is never written and its wins are on the gateway too: no backup to worry about."""
    if "brawl" in away(c):
        return                                   # check_second
    check_sleeper(c, out, "brawl", brawl_live(c), "the Brawl server", "Brawl doesn't answer RCON")


def check_plots(c: Ctx, out: dict) -> None:
    """The plot server is mostly asleep on purpose: its container runs plots/run.sh, which says in plots-run/state what goes
    on. A start that hangs or was given up, RCON while it says it is running, and a fresh enough backup."""
    if "plots" in away(c):
        return                                   # check_second
    out["plots:start"] = out["plots:rcon"] = out["plots:backup"] = None
    said = check_sleeper(c, out, "plots", plots_live(c), "the plot server", "the plots don't answer RCON")
    try:
        ran = (c.data / "plots" / "logs" / "latest.log").stat().st_mtime
    except OSError:
        ran = 0                                  # never started yet
    judge_plots_backup(c, out, said, ran, max((p.stat().st_mtime for p in Path(str(c.backups).rstrip("/") + "-plots").glob("plots-*.tar.gz")), default=0))


def judge_plots_backup(c: Ctx, out: dict, said: tuple[str, str] | None, ran: float, newest: float) -> None:
    if said is None:
        out["plots:backup"] = None
    if said is None or out["plots:backup"]:
        return
    if ran > newest and c.now() - (newest or ran) > PLOTS_BACKUP_DAYS * 86400:
        out["plots:backup"] = f"no backup of the plots for {int((c.now() - (newest or ran)) // 86400)} days"


def check_cert(c: Ctx, out: dict) -> None:
    days = c.cert_days()
    out["tls:cert"] = (None if days is not None and days >= 14
                       else "TLS certificate unreadable" if days is None else f"TLS certificate expires in {days:.0f} days")


SETTLE = 600            # a world backup younger than this may still be being written


def settled_world_backups(c: Ctx) -> list[Path]:
    now = c.now()
    return sorted((p for p in c.backups.glob("world-*.tar.gz") if now - p.stat().st_mtime >= SETTLE),
                  key=lambda p: p.stat().st_mtime)


def verify(c: Ctx, p: Path) -> bool:
    key = f"{p.name}:{p.stat().st_size}"
    if key not in c.verified:
        rc, _ = c.run(["gzip", "-t", str(p)])
        c.verified[key] = rc == 0
    return c.verified[key]


def check_backups(c: Ctx, out: dict) -> None:
    now = c.now()
    world = settled_world_backups(c)
    newest = world[-1].stat().st_mtime if world else 0
    reason = None if now - newest <= 7 * 3600 + SETTLE else f"newest world backup is {(now - newest) / 3600:.0f} h old"
    if reason is None and not verify(c, world[-1]):
        reason = f"newest world backup {world[-1].name} is damaged (gzip -t failed)"
    if reason is None and len(world) >= 2 and world[-1].stat().st_size < 0.5 * world[-2].stat().st_size:
        reason = (f"newest world backup is much smaller than the one before "
                  f"({world[-1].stat().st_size // 2**20} vs {world[-2].stat().st_size // 2**20} MB): world damaged?")
    out["backup:world"] = reason
    gw = Path(str(c.backups).rstrip("/") + "-gateway")
    newest = max((p.stat().st_mtime for p in gw.glob("gateway-*.db")), default=0)
    out["backup:gateway"] = None if now - newest <= 7 * 3600 else f"newest gateway backup is {(now - newest) / 3600:.0f} h old"


DRILL_MAX_AGE = 8 * 86400


def check_drill(c: Ctx, out: dict) -> None:
    p = c.data / "watchdog" / "restore-drill.json"
    try:
        r = json.loads(p.read_text())
    except OSError:
        out["backup:drill"] = "no restore drill result yet (ops.sh restore-drill-cron, Mondays)"
        return
    if not r.get("ok"):
        out["backup:drill"] = "the restore drill failed: " + " | ".join(r.get("last", []))[:200]
    elif c.now() - r.get("at", 0) > DRILL_MAX_AGE:
        out["backup:drill"] = f"the last restore drill is {(c.now() - r['at']) / 86400:.0f} days old"
    else:
        out["backup:drill"] = None


WEEKLY_KEEP = 8


def keep_weekly(c: Ctx) -> str | None:
    """Link (or copy) the newest verified world backup into <backups>-weekly once a week; keeps the newest 8."""
    weekly = Path(str(c.backups).rstrip("/") + "-weekly")
    have = sorted(weekly.glob("world-*.tar.gz"), key=lambda p: p.stat().st_mtime)
    world = settled_world_backups(c)
    if not world or (have and world[-1].stat().st_mtime - have[-1].stat().st_mtime < 7 * 86400):
        return None
    src = world[-1]
    if not verify(c, src):
        return None
    weekly.mkdir(exist_ok=True)
    dst = weekly / src.name
    try:
        os.link(src, dst)
    except OSError:
        shutil.copy2(src, dst)
    for old in sorted(weekly.glob("world-*.tar.gz"), key=lambda p: p.stat().st_mtime)[:-WEEKLY_KEEP]:
        old.unlink(missing_ok=True)
    return dst.name


def check_disk(c: Ctx, out: dict) -> None:
    for name, path, need in (("disk:data", str(c.data), 20), ("disk:root", "/", 2)):
        free = c.disk_free(path) // 2**30
        out[name] = None if free >= need else f"only {free} GB free on {path}"


def check_mount(c: Ctx, out: dict) -> None:
    mnt = c.env.get("SMP_DATA_MOUNT", "").strip()
    if mnt:
        under = all(str(p.resolve()).startswith(mnt.rstrip("/") + "/") for p in (c.data, c.backups))
        out["disk:mount"] = (f"the data disk is not mounted at {mnt}" if not c.is_mount(mnt)
                             else None if under else f"the data or backup dir is not on {mnt}")
    level = "world"
    try:
        for line in (c.data / "smp" / "server.properties").read_text().splitlines():
            if line.startswith("level-name="):
                level = line.split("=", 1)[1].strip() or "world"
    except OSError:
        pass
    out["smp:world"] = (None if (c.data / "smp" / level / "level.dat").is_file()
                        else f"the smp world is missing ({c.data}/smp/{level}/level.dat)")


def info(c: Ctx) -> list[str]:
    """Not checks (never alert): what `show` prints after them. The smp's dynamic view distance (smp-polish
    ViewDistance, docs/VIEW-DISTANCE-PLAN.md): the cap and the tick time behind it."""
    try:
        rc, out = c.run(["docker", "compose", "exec", "-T", "smp", "rcon-cli", "smppolish view"])
    except Exception:  # noqa: BLE001 - info only
        return []
    if rc != 0:
        return []
    clean = re.sub(r"\x1b\[[0-9;]*m|\u00a7.", "", out)
    return ["smp " + l.strip().removeprefix("[SMP]").strip() for l in clean.splitlines()
            if "view distance" in l or "ms/tick" in l]

CHECKS = [check_mount, check_services, check_site, check_rcon, check_names, check_second, check_plots, check_brawl, check_cert, check_backups, check_drill, check_disk]


def checks(c: Ctx) -> dict[str, str | None]:
    """name -> None when fine, else a short reason. A check that raises becomes its own failing entry."""
    out: dict[str, str | None] = {}
    for fn in CHECKS:
        key = "check:" + fn.__name__.removeprefix("check_")
        try:
            fn(c, out)
            out[key] = None
        except Exception as e:  # noqa: BLE001 - one broken check must not hide the others
            out[key] = f"the {key[6:]} check crashed: {type(e).__name__}: {str(e)[:120]}"
    return out


def state_path(c: Ctx) -> Path:
    # never create the data dir itself: when the disk is unmounted that would write onto / (and hide the problem)
    return c.data / "watchdog" / "state.json" if c.data.is_dir() else REPO / "watchdog-state.local.json"


def load(c: Ctx) -> dict:
    try:
        return json.loads(state_path(c).read_text())
    except (OSError, ValueError):
        return {}


def save(c: Ctx, s: dict) -> None:
    p = state_path(c)
    try:
        p.parent.mkdir(exist_ok=True)
        tmp = p.with_suffix(".tmp")
        tmp.write_text(json.dumps(s, indent=1))
        tmp.replace(p)
    except OSError as e:
        print("watchdog: could not save state:", e)


def step(c: Ctx) -> list[str]:
    """Run the checks once; returns the messages sent (also delivered through c.send). When the DM fails, nothing is
    marked as alerted/recovered, so the same messages go out on the next run."""
    st = load(c)
    c.restarts = dict(st.get("_restarts", {}))
    c.verified = dict(st.get("_verified", {}))
    now = c.now()
    msgs, on_sent = [], []
    for name, reason in checks(c).items():
        cur = st.get(name, {"fails": 0, "alerted": 0})
        hist = (cur.get("hist", []) + [0 if reason is None else 1])[-WINDOW:]
        cur["hist"] = hist
        if reason is None:
            cur["fails"] = 0
            cur["oks"] = cur.get("oks", 0) + 1
            if cur.get("alerted") and cur["oks"] >= OKS_BEFORE_RECOVERED:
                msgs.append(f"recovered: {name}")
                on_sent.append(lambda cur=cur: cur.update(alerted=0, hist=[]))
        else:
            cur["fails"] = cur.get("fails", 0) + 1
            cur["oks"] = 0
            cur["reason"] = reason
            flapping = sum(hist) >= WINDOW_FAILS
            if ((cur["fails"] >= FAILS_BEFORE_ALERT or flapping)
                    and (not cur.get("alerted") or now - cur["alerted"] >= REMIND_EVERY)):
                note = "" if cur["fails"] >= FAILS_BEFORE_ALERT else f" (failed {sum(hist)} of the last {len(hist)} checks)"
                msgs.append(("still broken: " if cur.get("alerted") else "") + reason + note)
                on_sent.append(lambda cur=cur: cur.update(alerted=now))
        st[name] = cur
    st["_restarts"] = c.restarts
    try:
        if (kept := keep_weekly(c)):
            print("weekly world backup kept:", kept)
    except Exception as e:  # noqa: BLE001 - never let the tier stop the alerts
        print("watchdog: weekly copy failed:", e)
    st["_verified"] = dict(list(c.verified.items())[-40:])
    if msgs and c.send("smp.cuzzilla.fun watchdog\n" + "\n".join("• " + m for m in msgs)):
        for f in on_sent:
            f()
    save(c, st)
    return msgs


# ---------------------------------------------------------------- real-world wiring
def read_env() -> dict:
    env = {}
    p = REPO / ".env"
    if p.is_file():
        for line in p.read_text().splitlines():
            m = re.match(r"^([A-Z0-9_]+)=(.*)$", line)
            if m:
                v = m.group(2)
                if len(v) >= 2 and v[0] == v[-1] and v[0] in "\"'":    # KEY="x" is valid for compose: x
                    v = v[1:-1]
                env[m.group(1)] = v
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
        # through nginx on this box, with the real host name in TLS (SNI) and Host: nginx refuses any other name
        import http.client
        import socket

        class Local(http.client.HTTPSConnection):
            def connect(self):
                raw = socket.create_connection(("127.0.0.1", 8443), timeout=10)
                self.sock = self._context.wrap_socket(raw, server_hostname=HOST)

        ctx = ssl.create_default_context()
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        try:
            c = Local(HOST, 8443, context=ctx, timeout=10)
            c.request("GET", path, headers={"Host": HOST})
            status = c.getresponse().status
            c.close()
            return status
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
        c.restarts = dict(load(c).get("_restarts", {}))
        c.verified = dict(load(c).get("_verified", {}))
        for name, reason in checks(c).items():
            print(f"{'ok ' if reason is None else '!! '} {name}" + (f"  {reason}" if reason else ""))
        for line in info(c):
            print("   ", line)
        return 0
    if cmd == "check":
        for m in step(c):
            print(m)
        return 0
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
