"""Racing, the shooter, KitPvP, the plots and Brawl on a second computer (race/SECOND-COMPUTER.md): off unless .env says so, never two servers on the records, the one key may
only do what tools/race_gate.py lists, and ops.sh + the watchdog follow racing wherever it runs."""
import hashlib
import io
import json
import os
import re
import subprocess
import sys
import tarfile
import time
from pathlib import Path

import pytest
import yaml

SMP = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(SMP / "tools"))
import race_backup  # noqa: E402
import watchdog  # noqa: E402
from test_configs import _ops_env  # noqa: E402
from test_watchdog import Box  # noqa: E402

COMPOSE = yaml.safe_load((SMP / "docker-compose.yml").read_text())
MOVABLE = ("race", "fps", "kitpvp", "plots", "brawl")
SLEEPERS = ("plots", "brawl")                  # asleep until the gateway rings; they pack their own backups
AWAY = {s: yaml.safe_load((SMP / s / "away.compose.yml").read_text()) for s in MOVABLE}
SECOND = yaml.safe_load((SMP / "compose.second.yml").read_text())


# ------------------------------------------------------------------ compose
def test_by_default_everything_runs_here_and_no_shared_network_is_needed():
    assert "networks" not in COMPOSE and "smp-link" not in (SMP / "docker-compose.yml").read_text()
    assert not any("deploy" in COMPOSE["services"][s] for s in MOVABLE)
    example = (SMP / ".env.example").read_text()
    assert not re.search(r"(?m)^(COMPOSE_FILE|COMPOSE_PROFILES|RACE_SSH|SMP_LINK)=", example), "commented out: nobody without a second computer notices"


@pytest.mark.parametrize("s", MOVABLE)
def test_the_main_computer_joins_the_link_and_starts_none_that_is_away(s):
    away = AWAY[s]
    assert away["services"][s] == {"deploy": {"replicas": 0}}
    for t in ("velocity", "gateway", "bot"):
        assert away["services"][t] == {"networks": ["default", "smp-link"]}, t
    assert set(away["services"]) == {s, "velocity", "gateway", "bot"}, "nobody else is on it"
    assert away["networks"] == SECOND["networks"] and away["networks"]["smp-link"]["external"] is True


def test_every_list_of_movable_servers_is_the_same():
    import race_gate
    assert race_gate.SERVERS == MOVABLE == tuple(watchdog.CAN_MOVE) == tuple(race_backup.NAMES)
    assert f"CAN_MOVE=({' '.join(MOVABLE)})" in (SMP / "ops.sh").read_text() and f"SERVERS=({' '.join(MOVABLE)})" in (SMP / "tools/race-move.sh").read_text()
    assert {p.parent.name for p in SMP.glob("*/away.compose.yml")} == set(MOVABLE)


@pytest.mark.parametrize("s", MOVABLE)
def test_the_second_computer_runs_the_same_server_and_publishes_nothing(s):
    assert SECOND["services"][s] == {"profiles": [s], "extends": {"file": "docker-compose.yml", "service": s}, "networks": ["smp-link"]}
    assert set(SECOND["services"]) == {x + y for x in MOVABLE for y in ("", "-backup") if not (y and x in SLEEPERS)} and "ports:" not in (SMP / "compose.second.yml").read_text()
    if s in SLEEPERS:
        assert f"${{SMP_BACKUP_DIR:-./backups}}-{s}:/backups" in COMPOSE["services"][s]["volumes"], "packs by itself (plots/run.sh)"
        return
    b = SECOND["services"][s + "-backup"]
    assert b["image"] == COMPOSE["services"]["backup"]["image"] and b["environment"]["BACKUP_NAME"] == s == b["environment"]["RCON_HOST"]
    assert b["profiles"] == [s] and b["environment"]["RCON_PASSWORD"].startswith("${RCON_PASSWORD_" + s.upper() + ":-")
    assert len(b["volumes"]) == 2 and b["volumes"][0].endswith(f"/{s}:/data:ro") and b["volumes"][1].endswith(f"-{s}:/backups")
    assert b["logging"]["options"]["max-size"] and b["logging"]["options"]["max-file"]


def test_no_server_starts_on_a_folder_that_moved_away(tmp_path):
    for s in MOVABLE:
        c = COMPOSE["services"][s]
        if s in SLEEPERS:                       # test_plots_run.py: test_it_never_sleeps_on_a_folder_that_moved_away
            assert c["entrypoint"] == ["/bin/bash", "/plots/run.sh"], s
            continue
        assert c["entrypoint"] == ["/bin/bash", "/race-run.sh"] and "./race/run.sh:/race-run.sh:ro" in c["volumes"], s
    start = tmp_path / "start"
    start.write_text("#!/bin/sh\necho started \"$@\"\n")
    start.chmod(0o755)
    go = lambda: subprocess.run(["bash", str(SMP / "race/run.sh"), "a b"], capture_output=True, text=True,
                                env=dict(os.environ, RACE_DATA=str(tmp_path), RACE_START=str(start)))
    assert go().stdout == "started a b\n"
    (tmp_path / "MOVED-AWAY").write_text("2027-01-01 to the second computer\n")
    r = go()
    assert r.returncode == 78 and "NOT STARTING" in r.stderr and "started" not in r.stdout


def test_nothing_private_is_named():
    """The repo is public: no address, no machine's or person's name."""
    for f in ("race/away.compose.yml", "fps/away.compose.yml", "kitpvp/away.compose.yml", "plots/away.compose.yml", "brawl/away.compose.yml", "plots/bell.py", "plots/run.sh", "compose.second.yml", "race/run.sh", "race/SECOND-COMPUTER.md", "tools/race_gate.py", "tools/race_backup.py",
              "tools/race-move.sh", "client/test/test_second_computer.py"):
        t = (SMP / f).read_text()
        assert not re.search(r"\b(?:10|172|192)\.\d+\.\d+\.\d+|\bpc[2-9]\b", t.replace("pc[2-9]", "")), f


# ------------------------------------------------------------------ the key's one command
@pytest.fixture
def gate(tmp_path):
    root = tmp_path / "smp"
    (root / "tools").mkdir(parents=True)
    for f in ("race_gate.py", "race_laps.py"):
        (root / "tools" / f).write_text((SMP / "tools" / f).read_text())
    for s in ("race", "fps"):
        (root / "data" / s / "logs").mkdir(parents=True)
        (root / f"backups-{s}").mkdir()
    (root / ".env").write_text("RCON_PASSWORD_RACE=verysecret\n")
    b = tmp_path / "bin"
    b.mkdir()
    (b / "docker").write_text('#!/bin/sh\nprintf "%s|" "$@" >> "$DOCKER_LOG"; echo >> "$DOCKER_LOG"\necho "level=warning a variable is not set" >&2\n'
                              'case "$*" in "compose ps -aq") echo id1;; "inspect --format "*" id1") printf "race running 2 healthy 2027-01-01T08:00:00.123Z\\nfps running 0 healthy 2027-01-01T08:00:00.123Z\\n";;\n'
                              '*list) echo "There are 0 of a max of 20 players online:";; esac\n')
    (b / "docker").chmod(0o755)
    log = tmp_path / "docker.log"
    log.write_text("")
    env = dict(os.environ, PATH=f"{b}:{os.environ['PATH']}", DOCKER_LOG=str(log))

    def ask(request):
        p = subprocess.run([sys.executable, str(root / "tools/race_gate.py")], env=dict(env, SSH_ORIGINAL_COMMAND=request), capture_output=True)
        return p.returncode, p.stdout, p.stderr.decode()
    ask.root, ask.log = root, log
    return ask


@pytest.mark.parametrize("request_", ["", "bash", "status; id", "status && id", "sh -c id", "stop", "down", "logs smp", "kick", "kick a;id", "kick 'x y'",
                                      "kick $(id)", "kick -h", "backup-get ../../.env", "backup-get .env", "backup-get race-../x.tgz", "restart smp",
                                      "list extra", "list race fps", "restart race smp", "restart museum", "backup-now velocity", "backups smp", "laps fps", "status fps", "logs race-backup", "wake plots", "backups plots-run", "logs plots-backup", "'", "rcon-cli op me", "scp -t /", "internal-sftp"])
def test_the_key_can_do_nothing_else(gate, request_):
    rc, out, err = gate(request_)
    assert rc == 2 and not out and "not something" in err
    assert gate.log.read_text() == "", "docker was never even called"


def test_what_the_key_is_for(gate):
    assert gate("restart")[0] == 0 and gate("kick bob_1")[0] == 0
    assert gate.log.read_text().splitlines() == ["compose|restart|race|", "compose|exec|-T|race|rcon-cli|kick|bob_1|banned|",
                                                  "compose|exec|-T|fps|rcon-cli|kick|bob_1|banned|"], "without a name it is racing; a ban is for every server that lives there"
    rc, out, _ = gate("status")
    s = json.loads(out)
    assert rc == 0 and s["services"]["race"] == {"state": "running", "restarts": 2, "health": "healthy", "started": "2027-01-01T08:00:00.123Z"}
    assert s["servers"]["race"] == s["servers"]["fps"] == {"rcon": True, "names": True, "moved_away": False} and s["free"] > 0 and b"verysecret" not in out
    assert s["servers"]["kitpvp"] == {"moved_away": False} and s["rcon"] is True, "not there; racing's own also where an older watchdog looks"
    gate.log.write_text("")
    for verb, call in (("restart", "restart|fps"), ("list", "exec|-T|fps|rcon-cli|list"), ("logs", "logs|-f|--tail=100|fps"), ("backup-now", "exec|-T|fps-backup|backup|now")):
        assert gate(f"{verb} fps")[0] == 0 and gate.log.read_text().splitlines()[-1] == f"compose|{call}|", verb


def test_sleepers_are_looked_at_and_never_woken(gate):
    docker = gate.root.parent / "bin/docker"
    docker.write_text(docker.read_text().replace("fps running 0 healthy 2027-01-01T08:00:00.123Z\\n", "plots running 0 none 2027-01-01T08:00:00.123Z\\nbrawl running 0 none 2027-01-01T08:00:00.123Z\\n"))
    for s, line in (("plots", "asleep 1798758523 "), ("brawl", "running 1798758523 ")):
        (gate.root / f"data/{s}-run").mkdir()
        (gate.root / f"data/{s}-run/state").write_text(line + "\n")
        (gate.root / f"data/{s}/logs").mkdir(parents=True)
    (gate.root / "data/brawl-run/crashed").write_text("1798758000 it ended unexpectedly (code 137)\n")
    (gate.root / "data/plots/logs/latest.log").write_text("x")
    os.utime(gate.root / "data/plots/logs/latest.log", (5000, 5000))
    (gate.root / "backups-plots").mkdir()
    for name, age in (("plots-20270101-1.tar.gz", 900), ("crashed-plots-20270101-2.tar.gz", 800), ("plots-20270101-3.tar.gz", 5)):
        (gate.root / "backups-plots" / name).write_bytes(b"x")
        os.utime(gate.root / "backups-plots" / name, (time.time() - age,) * 2)
    s = json.loads(gate("status")[1])["servers"]
    assert s["plots"] == {"moved_away": False, "names": True, "state": "asleep 1798758523 \n", "crashed": "", "ran": 5000, "packed": pytest.approx(time.time() - 900, abs=5)}
    assert s["brawl"]["rcon"] is True and "code 137" in s["brawl"]["crashed"] and s["brawl"]["packed"] == 0 == s["brawl"]["ran"]
    assert "plots|rcon-cli" not in gate.log.read_text(), "asleep: nobody to ask"
    gate.log.write_text("")
    assert gate("list plots")[1].startswith(b"nobody is on plots: asleep") and gate("backup-now plots")[0] == 1 and gate.log.read_text() == ""
    assert gate("kick bob_1")[0] == 0 and gate("restart plots")[0] == 0
    assert [l for l in gate.log.read_text().splitlines() if "race" not in l and "fps" not in l] == ["compose|exec|-T|brawl|rcon-cli|kick|bob_1|banned|", "compose|restart|plots|"]
    assert [r.split()[0] for r in gate("backups plots")[1].decode().splitlines()] == ["plots-20270101-1.tar.gz"], "finished ones, and never a crashed one's"


def test_a_ban_skips_a_server_that_left(gate):
    (gate.root / "data/race/MOVED-AWAY").write_text("x")
    assert gate("kick bob_1")[0] == 0 and gate.log.read_text().splitlines() == ["compose|exec|-T|fps|rcon-cli|kick|bob_1|banned|"]


def test_only_finished_archives_are_handed_out(gate):
    d = gate.root / "backups-race"
    for name, age in (("race-20270101-1.tgz", 900), ("race-20270102-1.tgz", 600), ("race-20270103-1.tgz", 5), ("other.tgz", 900)):
        (d / name).write_bytes(name.encode())
        os.utime(d / name, (time.time() - age,) * 2)
    (d / "race-link.tgz").symlink_to(gate.root / ".env")
    rows = [r.split() for r in gate("backups")[1].decode().splitlines()]
    assert [r[0] for r in rows] == ["race-20270101-1.tgz", "race-20270102-1.tgz"]
    assert rows[1][2] == hashlib.sha256(b"race-20270102-1.tgz").hexdigest()
    assert gate("backup-get race-20270102-1.tgz")[1] == b"race-20270102-1.tgz"
    (gate.root / "backups-fps/fps-1.tgz").write_bytes(b"f")
    os.utime(gate.root / "backups-fps/fps-1.tgz", (time.time() - 900,) * 2)
    assert gate("backups fps")[1].decode().startswith("fps-1.tgz 1 ") and gate("backup-get fps-1.tgz")[1] == b"f"
    for no in ("race-20270103-1.tgz", "race-link.tgz", "other.tgz"):
        assert gate(f"backup-get {no}")[0] == 2, no


def test_old_logs_go_after_two_weeks_there_too(gate):
    logs = gate.root / "data/race/logs"
    for name, days in (("2026-12-01-1.log.gz", 20), ("2026-12-30-1.log.gz", 2), ("latest.log", 30)):
        (logs / name).write_text("x")
        os.utime(logs / name, (time.time() - days * 86400,) * 2)
    assert gate("prune-logs")[0] == 0
    assert sorted(p.name for p in logs.iterdir()) == ["2026-12-30-1.log.gz", "latest.log"]


# ------------------------------------------------------------------ backups
def archive(path, records=b'{"best": {"foundry": {}}}', level=True, cut=0, server="race", stats=race_backup.RECORDS, props=False):
    import gzip
    with tarfile.open(path, "w:gz") as t:
        for name, data in ((stats, records), (server + "/level.dat", gzip.compress(os.urandom(300)) if level else None), ("server.properties", b"x=1" if props else None)):
            if data is not None:
                i = tarfile.TarInfo("./" + name)
                i.size = len(data)
                t.addfile(i, io.BytesIO(data))
    if cut:
        path.write_bytes(path.read_bytes()[:-cut])


def test_a_damaged_backup_is_noticed(tmp_path):
    f = tmp_path / "race-1.tgz"
    archive(f)
    assert "records file(s) readable" in race_backup.check(str(f))
    for bad in ({"cut": 60}, {"records": None}, {"records": b'{"best"'}, {"records": b"{}"}, {"level": False}):
        archive(f, **bad)
        with pytest.raises(ValueError):
            race_backup.check(str(f))
    k = tmp_path / "kitpvp-1.tgz"
    mine = dict(server="kitpvp", stats=race_backup.HOME + "kitpvp-stats.json")
    archive(k, **mine)
    assert "KitPvP" in race_backup.check(str(k))
    archive(k, records=None, **mine)
    race_backup.check(str(k))                       # nobody fought yet: no stats file
    for bad in ({"cut": 60}, {"records": b'{"kills"'}, {"level": False}, {"server": "race"}):
        archive(k, **{**mine, **bad})
        with pytest.raises(ValueError):
            race_backup.check(str(k))
    b = tmp_path / "brawl-1.tar.gz"                 # no world in it: every start takes a clean one
    for stats, ok in ((b'{"wins": {}}', True), (None, True), (b'{"wins"', False)):
        archive(b, records=stats, server="brawl", stats=race_backup.HOME + "brawl-stats.json", level=False, props=True)
        if ok:
            assert "Brawl" in race_backup.check(str(b))
        else:
            with pytest.raises(ValueError):
                race_backup.check(str(b))
    archive(b, server="brawl", level=False)
    with pytest.raises(ValueError):
        race_backup.check(str(b))
    archive(tmp_path / "plots-1.tar.gz", server="plots", stats=race_backup.HOME + "plots.json", records=b'{"plots": []}')
    with pytest.raises(ValueError):                 # tools/plots_backup.py is asked: no region file in it
        race_backup.check(str(tmp_path / "plots-1.tar.gz"))
    archive(tmp_path / "smp-1.tgz")
    with pytest.raises(ValueError):
        race_backup.check(str(tmp_path / "smp-1.tgz"))


def _ops_away(tmp_path, away=("race",)):
    env = _ops_env(tmp_path)
    (tmp_path / "tools").mkdir(exist_ok=True)
    for f in ("race_backup.py", "race_laps.py", "plots_backup.py"):
        (tmp_path / "tools" / f).write_text((SMP / "tools" / f).read_text())
    if away:
        with open(tmp_path / ".env", "a") as f:
            f.write("RACE_SSH=racing\nCOMPOSE_FILE=" + ":".join(["docker-compose.yml", *(f"{s}/away.compose.yml" for s in away)]) + "\n")
    (tmp_path / "bin/ssh").write_text('#!/bin/bash\nwhile [[ "$1" == -o ]]; do shift 2; done\nshift\necho "$*" >> "$SSH_LOG"\n'
                                      '[[ -n "$SSH_DEAD" ]] && exit 255\ncase "$1" in backups) cat "$FAR/list-$2";; backup-get) cat "$FAR/$2";; esac\n')
    (tmp_path / "bin/ssh").chmod(0o755)
    (tmp_path / "far").mkdir()
    (tmp_path / "ssh.log").write_text("")
    env.update(SSH_LOG=str(tmp_path / "ssh.log"), FAR=str(tmp_path / "far"))
    return env, lambda *a, **k: subprocess.run(["bash", "ops.sh", *a], cwd=tmp_path, env=dict(env, **k), capture_output=True, text=True)


def _offer(tmp_path, name, lie=False, **kw):
    f = tmp_path / "far" / name
    archive(f, **kw)
    (tmp_path / f"far/list-{name.split('-')[0]}").write_text(f"{name} {f.stat().st_size} {'0' * 64 if lie else hashlib.sha256(f.read_bytes()).hexdigest()}\n")


def test_the_daily_copy_is_whole_or_not_there(tmp_path):
    _, ops = _ops_away(tmp_path)
    here = tmp_path / "backups-race"
    _offer(tmp_path, "race-a.tgz", lie=True)
    assert ops("race", "fetch").returncode != 0 and not list(here.glob("race-*"))
    _offer(tmp_path, "race-a.tgz", records=b"{}")
    assert ops("race", "fetch").returncode != 0 and not list(here.glob("race-*"))
    _offer(tmp_path, "race-a.tgz")
    r = ops("race", "fetch")
    assert r.returncode == 0 and "fetched race-a.tgz" in r.stdout, r.stdout + r.stderr
    assert (here / "race-a.tgz").read_bytes() == (tmp_path / "far/race-a.tgz").read_bytes()
    assert "already here" in ops("race", "fetch").stdout
    assert ops("race", "fetch", SSH_DEAD="1").returncode != 0
    for i in range(20):
        (here / f"race-old{i}.tgz").write_text("x")
        os.utime(here / f"race-old{i}.tgz", (1e9 + i,) * 2)
    _offer(tmp_path, "race-b.tgz")
    assert ops("race", "fetch").returncode == 0
    left = {p.name for p in here.glob("race-*")}
    assert len(left) == 14 and {"race-a.tgz", "race-b.tgz", "race-old19.tgz"} <= left and "race-old0.tgz" not in left


def test_ops_follows_racing_wherever_it_runs(tmp_path):
    env, ops = _ops_away(tmp_path)
    for a, want in ((("race", "restart"), "restart race"), (("logs", "race"), "logs race"), (("race-laps",), "laps"), (("race", "list"), "list race")):
        assert ops(*a).returncode == 0, a
        assert (tmp_path / "ssh.log").read_text().splitlines()[-1] == want
    assert "race" not in (tmp_path / "docker.log").read_text() if (tmp_path / "docker.log").exists() else True
    (tmp_path / "bin/docker").write_text('#!/bin/sh\necho "$*" >> "$DOCKER_LOG"\ncase "$*" in *smpgate.cli*) echo "bob_1 banned";; esac\n')
    r = ops("players", "ban", "bob_1")
    assert r.returncode == 0 and (tmp_path / "ssh.log").read_text().splitlines()[-1] == "kick bob_1"
    r = ops("players", "ban", "bob_1", SSH_DEAD="1")
    assert r.returncode == 0 and "didn't answer" in r.stdout and "kicked bob_1" in r.stdout, "a dead computer never stops a ban"


def test_ops_asks_nobody_else_while_racing_runs_here(tmp_path):
    env, ops = _ops_away(tmp_path, away=())
    for a in (("race", "restart"), ("logs", "race"), ("race", "list"), ("race", "fetch"), ("race-backup-cron",), ("race-laps",)):
        ops(*a)
    assert (tmp_path / "ssh.log").read_text() == ""
    calls = (tmp_path / "docker.log").read_text()
    assert "compose restart race" in calls and "compose logs -f --tail=100 race" in calls


def test_any_mix_of_servers_can_be_away(tmp_path):
    env, ops = _ops_away(tmp_path, away=("race", "kitpvp"))
    log = tmp_path / "ssh.log"
    assert ops("kitpvp", "restart").returncode == 0 and log.read_text().splitlines() == ["restart kitpvp"]
    assert ops("fps", "restart").returncode == 0 and ops("logs", "fps").returncode == 0 and len(log.read_text().splitlines()) == 1, "that one runs here"
    assert "compose restart fps" in (tmp_path / "docker.log").read_text()
    r = ops("kitpvp-install", "--force")
    assert r.returncode != 0 and "second computer" in r.stdout + r.stderr, "never a map into the folder that stayed"
    _offer(tmp_path, "race-a.tgz", lie=True)
    _offer(tmp_path, "kitpvp-a.tgz", server="kitpvp", stats=race_backup.HOME + "kitpvp-stats.json")
    assert ops("race-backup-cron").returncode != 0, "one of them failed"
    assert (tmp_path / "backups-kitpvp/kitpvp-a.tgz").is_file() and not (tmp_path / "backups-race/race-a.tgz").exists(), "and the other one is here anyway"
    _offer(tmp_path, "race-a.tgz")
    assert ops("race-backup-cron").returncode == 0 and (tmp_path / "backups-race/race-a.tgz").is_file() and not (tmp_path / "backups-fps").exists()


def test_the_sleepers_can_be_away_too(tmp_path):
    env, ops = _ops_away(tmp_path, away=("plots", "brawl"))
    log = tmp_path / "ssh.log"
    for a in (("plots-install",), ("plots-restore", "x.tar.gz", "--yes"), ("brawl-install",)):
        r = ops(*a)
        assert r.returncode != 0 and "bring it back first" in r.stderr, a
    assert ops("plots", "backup").returncode != 0 and log.read_text() == "", "they pack their own"
    for s in ("plots", "brawl"):
        (tmp_path / f"far/list-{s}").write_text("")
    r = ops("race-backup-cron")
    assert r.returncode == 0, "nobody was on them yet: no backup is no fault"
    _offer(tmp_path, "brawl-a.tar.gz", server="brawl", stats=race_backup.HOME + "brawl-stats.json", level=False, props=True)
    assert ops("race-backup-cron").returncode == 0 and (tmp_path / "backups-brawl/brawl-a.tar.gz").is_file()


def test_the_daily_copy_is_scheduled_with_the_watchdog(tmp_path):
    env, ops = _ops_away(tmp_path)
    (tmp_path / "tools/watchdog.py").write_text("")
    (tmp_path / "bin/findmnt").write_text("#!/bin/sh\necho /\n")
    (tmp_path / "bin/findmnt").chmod(0o755)
    assert ops("watchdog-schedule").returncode == 0
    rows = (tmp_path / "crontab.txt").read_text().splitlines()
    assert sum("race-backup-cron" in r for r in rows) == 1 and len(rows) == 3
    assert ops("watchdog-schedule").returncode == 0 and len((tmp_path / "crontab.txt").read_text().splitlines()) == 3, "not twice"
    assert ops("watchdog-unschedule").returncode == 0 and not (tmp_path / "crontab.txt").read_text().strip()


# ------------------------------------------------------------------ the watchdog
class Far(Box):
    """The fake main computer with racing on a second one."""
    def __init__(self, tmp):
        super().__init__(tmp)
        self.env.update(RACE_LIVE="1", RACE_SSH="racing", COMPOSE_FILE="docker-compose.yml:race/away.compose.yml")
        self.local_race, self.ssh, self.linked, self.left = False, "", True, ["race"]
        jar = SMP / "smp/plugins/smp-polish.jar"
        self.far = {"services": {n: {"state": "running", "restarts": 0, "health": "healthy", "started": "2026-12-31T08:00:00.5Z"} for n in ("race", "race-backup")},
                    "servers": {"race": {"rcon": True, "names": True, "moved_away": False}}, "free": 400 * 2**30,
                    "jar": hashlib.sha256(jar.read_bytes()).hexdigest() if jar.is_file() else ""}
        Path(str(self.backups) + "-race").mkdir()
        self.copy()

    def move(self, s):
        """This one lives over there too."""
        self.left.append(s)
        self.env["COMPOSE_FILE"] = ":".join(["docker-compose.yml", *(f"{x}/away.compose.yml" for x in self.left)])
        Path(f"{self.backups}-{s}").mkdir()
        self.far["services"].update({n: dict(self.far["services"]["race"]) for n in ((s,) if s in SLEEPERS else (s, s + "-backup"))})
        self.far["servers"][s] = {"rcon": True, "names": True, "moved_away": False}
        if s in SLEEPERS:
            self.far["services"][s]["health"] = "none"
            self.far["servers"][s] = {"names": True, "moved_away": False, "state": f"asleep {int(self.clock)} \n", "crashed": "", "ran": self.clock - 9e5, "packed": 0}
        self.copy()

    def copy(self, age=3600):
        for s in self.left:
            self._copy(s, age)

    def _copy(self, s, age):
        f = Path(f"{self.backups}-{s}") / f"{s}-1.tgz"
        f.write_bytes(b"x")
        os.utime(f, (self.clock - age,) * 2)

    def ctx(self):
        c = super().ctx()
        before = c.run

        def run(argv):
            if argv[0] == "ssh":
                assert argv[-2:] == ["racing", "status"] and "BatchMode=yes" in argv
                return (255, self.ssh) if self.ssh else (0, json.dumps(self.far))
            if argv[:5] == ["docker", "compose", "exec", "-T", "gateway"] and "-c" in argv:
                return (0 if self.linked else 3), ""
            if argv[:4] == ["docker", "compose", "exec", "-T"] and argv[4] in self.left and not self.local_race:
                return 1, 'service "race" is not running'
            rc, out = before(argv)
            if argv[:3] == ["docker", "compose", "ps"] and not self.local_race:
                out = "\n".join(l for l in out.splitlines() if l.split()[0].removeprefix("id-") not in self.left)
            if argv[:2] == ["docker", "inspect"] and not self.local_race:
                out = "\n".join(l for l in out.splitlines() if l.split()[0] not in self.left)
            return rc, out
        c.run = run
        return c

    def bad(self):
        return {k: v for k, v in watchdog.checks(self.ctx()).items() if v}

    def minute(self, n=1):
        for _ in range(n):
            self.backup(), self.drill(), self.copy()
            self.tick()


@pytest.fixture
def far(tmp_path):
    return Far(tmp_path)


def test_racing_over_there_is_silent_when_all_is_well(far):
    far.minute(10)
    assert far.dms == [] and far.bad() == {}


def test_a_dead_second_computer_is_one_clear_message(far):
    far.minute(3)
    far.ssh, far.linked = "ssh: connect to host racing port 22: No route to host", False
    bad = far.bad()
    assert list(bad) == ["second:reach"] and "second computer doesn't answer" in bad["second:reach"] and "smp" in bad["second:reach"]
    far.minute(3)
    assert len(far.dms) == 1 and far.dms[0].count("•") == 1
    far.ssh, far.linked = "", True
    far.minute(3)
    assert len(far.dms) == 2 and "recovered: second:reach" in far.dms[1]


def test_a_sick_race_then_a_dead_computer_never_says_recovered(far):
    far.far["services"]["race"]["health"] = "unhealthy"
    far.minute(2)
    assert "racing is unhealthy on the second computer" in far.dms[0]
    far.ssh, far.linked = "timed out", False
    far.minute(5)
    assert not any("recovered" in d for d in far.dms)


def test_racing_lives_but_the_key_is_broken(far):
    far.ssh = "Permission denied (publickey)."
    bad = far.bad()
    assert list(bad) == ["second:reach"] and "can't be asked" in bad["second:reach"] and "Permission denied" in bad["second:reach"]


def test_each_trouble_over_there_has_its_name(far):
    def one(key, word, change, undo):
        change()
        bad = far.bad()
        assert list(bad) == [key] and word in bad[key], bad
        undo()
    s = far.far["services"]
    one("service:race", "exited", lambda: s["race"].update(state="exited"), lambda: s["race"].update(state="running"))
    one("second:race-backup", "backup", lambda: s["race-backup"].update(state="exited"), lambda: s["race-backup"].update(state="running"))
    mine = far.far["servers"]["race"]
    one("race:rcon", "RCON", lambda: mine.update(rcon=False), lambda: mine.update(rcon=True))
    one("second:names", "look up names", lambda: mine.update(names=False), lambda: mine.update(names=True))
    for key, word, name, value in (("disk:second", "GB free", "free", 2**30), ("second:reach", "Docker", "error", "no daemon")):
        was = far.far.get(name)
        one(key, word, lambda: far.far.update({name: value}), lambda: far.far.pop(name) if was is None else far.far.update({name: was}))
    one("race:link", "network between", lambda: setattr(far, "linked", False), lambda: setattr(far, "linked", True))
    one("race:twice", "docker compose rm -sf race", lambda: setattr(far, "local_race", True), lambda: setattr(far, "local_race", False))
    one("race:settings", "disagree", lambda: far.env.update(RACE_SSH=""), lambda: far.env.update(RACE_SSH="racing"))
    far.env.update(COMPOSE_FILE="docker-compose.yml")
    assert "disagree" in far.bad()["race:settings"] and "service:race" in far.bad(), "then racing should run here, and it doesn't"
    far.env.update(COMPOSE_FILE="docker-compose.yml:race/away.compose.yml")
    one("backup:race", "51 h old", lambda: far.copy(51 * 3600), far.copy)


def test_racing_and_kitpvp_over_there_the_shooter_here(far):
    far.move("kitpvp")
    far.minute(5)
    assert far.dms == [] and far.bad() == {}
    far.far["services"]["kitpvp"]["state"] = "exited"
    assert list(far.bad()) == ["service:kitpvp"] and "KitPvP is exited on the second" in far.bad()["service:kitpvp"]
    far.far["services"]["kitpvp"]["state"] = "running"
    far.far["services"]["fps"] = dict(far.far["services"]["race"])
    assert list(far.bad()) == ["fps:twice"], "one that should only run here"
    del far.far["services"]["fps"]
    far.ssh, far.linked = "No route to host", False
    bad = far.bad()
    assert list(bad) == ["second:reach"] and "racing + KitPvP down" in bad["second:reach"], "still one message"


def test_sleepers_over_there_are_judged_like_here(far):
    far.env.update(PLOTS_LIVE="1", BRAWL_LIVE="1")
    far.move("plots"), far.move("brawl")
    far.minute(5)
    assert far.dms == [] and far.bad() == {}, "asleep is fine, without RCON and without a backup container"
    far.linked = False
    assert set(far.bad()) == {"race:link", "plots:link", "brawl:link"}
    far.linked = True
    for s, called in (("plots", "the plot server"), ("brawl", "the Brawl server")):
        one, t = far.far["servers"][s], int(far.clock)
        for line, key, word in ((f"starting {t - 400} ", "start", "starting for 6 min"), (f"broken {t} no jar", "start", "can't start: no jar"),
                                (f"full {t} 2100 MB free", "start", "too little memory"), ("", "start", "doesn't say"), (f"running {t} ", "rcon", "RCON")):
            one["state"] = line
            assert list(far.bad()) == [f"{s}:{key}"] and word in far.bad()[f"{s}:{key}"] and called in far.bad()[f"{s}:{key}"], line
        one["rcon"] = True
        assert far.bad() == {}
        one["crashed"] = f"{t - 60} it ended unexpectedly (code 137)"
        assert "code 137" in far.bad()[f"{s}:crash"]
        one.update(state=f"asleep {t} ", crashed="", packed=far.clock - 60)
        assert far.bad() == {}, "the daily copy has a day"
        one["packed"] = far.clock - 51 * 3600
        far._copy(s, 60 * 3600)
        assert list(far.bad()) == [f"backup:{s}"] and "its copy isn't here" in far.bad()[f"backup:{s}"]
        far._copy(s, 3600)
        assert far.bad() == {}, "packed long ago, and here"
    far.far["services"]["plots"]["state"] = "exited"
    assert list(far.bad()) == ["service:plots"]


def test_a_gateway_from_before_the_release_isnt_a_broken_network(far):
    c, before = far.ctx(), None
    before = c.run
    c.run = lambda argv: (1, "ImportError") if argv[:5] == ["docker", "compose", "exec", "-T", "gateway"] and "-c" in argv else before(argv)
    assert not any(watchdog.checks(c).values())


def test_between_two_releases_the_older_answer_still_counts(far):
    """The main computer gets a release first: for some minutes the other one answers as it did when only racing could move."""
    far.far.update(far.far.pop("servers")["race"])
    assert far.bad() == {}


def test_a_crash_over_there_counts_like_one_here(far):
    far.minute(1)
    far.far["services"]["race"]["restarts"] = 1
    c = far.ctx()
    c.restarts = dict(watchdog.load(c)["_restarts"])
    assert "restarted by itself on the second computer (1x" in watchdog.checks(c)["service:race"]


def test_just_moved_has_a_day_for_its_first_copy(far):
    next(Path(str(far.backups) + "-race").iterdir()).unlink()
    assert far.bad() == {"backup:race": "no copy of the backup of racing here"}
    (far.data / "race").mkdir()
    m = far.data / "race/MOVED-AWAY"
    m.write_text("x")
    os.utime(m, (far.clock - 86400,) * 2)
    assert far.bad() == {}


def test_while_racing_runs_here_nobody_else_is_asked(tmp_path):
    b = Box(tmp_path)
    b.env["RACE_LIVE"] = "1"
    c, asked = b.ctx(), []
    before = c.run
    c.run = lambda argv: asked.append(argv[0]) or before(argv)
    out = watchdog.checks(c)
    assert not any(out.values()) and "ssh" not in asked and not any(k.startswith("second:") for k in out)


# ------------------------------------------------------------------ the move (the whole of it ran on a throwaway pair; here: it only looks)
@pytest.fixture
def pair(tmp_path):
    """Two folders as the two computers: a fake ssh runs the commands here, a fake docker writes down what it is asked for."""
    for side in ("main", "second"):
        d = tmp_path / side
        for f in ("race/tracks", "fps", "kitpvp", "plots", "brawl", "data/plots-jars", "data/plots-run", "data/brawl-run", "smp/plugins/TAB", "smp/private", "secrets", *(f"data/{x}/plugins/SmpPolish" for x in MOVABLE)):
            (d / f).mkdir(parents=True)
        for f in ("docker-compose.yml", "compose.second.yml", *(f"{x}/away.compose.yml" for x in MOVABLE), "race/run.sh", "smp/plugins/smp-polish.jar", "smp/private/polish.yml", "data/plots-jars/FastAsyncWorldEdit.jar",
                  "smp/private/cars-geometry.json", "secrets/forwarding.secret", "data/race/plugins/SmpPolish/race-records.json"):
            (d / f).write_text(f)
        (d / ".env").write_text(f"SMP_DATA_DIR={d}/data\n" + ("COMPOSE_FILE=compose.second.yml\n" if side == "second" else "RCON_PASSWORD_RACE=verysecret\n"))
    b = tmp_path / "bin"
    b.mkdir()
    (b / "ssh").write_text('#!/bin/bash\nwhile [[ "$1" == -o ]]; do shift 2; done\n[[ "$1" == "$DEADHOST" ]] && exit 255\n'
                           'if [[ "$1" == racing ]]; then echo \'{"services": {}, "servers": {"race": {"moved_away": 0}, "fps": {"moved_away": 0}, "kitpvp": {"moved_away": 0}, "plots": {"moved_away": 0}, "brawl": {"moved_away": 0}}}\'; exit; fi\nshift\necho "$*" >> "$LOG"\ncd "$ROOT" && exec bash -c "$*"\n')
    (b / "docker").write_text('#!/bin/bash\necho "docker $*" >> "$LOG"\ncase "$*" in\n'
                              '  *"config --format json "*) echo \'{"services":{"\'"${@: -1}"\'":{"image":"i","environment":{"RCON_PASSWORD":"\'"$PW"\'"}}}}\';;\n'
                              '  *"exec -T ${BUSY:-nobody} rcon-cli list") echo "There are 1 of a max of 20 players online:";;\n'
                              '  *"rcon-cli list") echo "There are 0 of a max of 20 players online:";; esac\n')
    for f in b.iterdir():
        f.chmod(0o755)
    log = tmp_path / "log"

    def move(*a, **env):
        log.write_text("")
        before = state()
        p = subprocess.run(["bash", str(SMP / "tools/race-move.sh"), *a], capture_output=True, text=True,
                           env=dict(os.environ, PATH=f"{b}:{os.environ['PATH']}", LOG=str(log), ROOT=str(tmp_path), SMP_MAIN_DIR=str(tmp_path / "main"),
                                    SMP_SECOND_DIR=str(tmp_path / "second"), **{"PW": "verysecret", **env}))
        assert "verysecret" not in p.stdout + p.stderr, "a secret's value is never shown"
        return p, state() == before and not re.search(r"^docker compose (up|stop|down|rm|pull|restart)", log.read_text(), re.M)

    def state():
        return {str(f.relative_to(tmp_path)): f.read_bytes() for s in ("main", "second") for f in (tmp_path / s).rglob("*") if f.is_file()}
    move.root = tmp_path
    return move


def test_the_move_only_looks_unless_told(pair):
    p, untouched = pair("there", "m", "s", "--key-name", "racing")
    assert p.returncode == 0 and untouched, p.stdout + p.stderr
    assert "nobody is online" in p.stdout and p.stdout.count("would:") == 7 and "--go would stop here" not in p.stdout
    p, untouched = pair("sync", "m", "s")
    assert untouched


def test_the_move_stops_before_it_changes_anything(pair):
    there = ("there", "m", "s", "--key-name", "racing", "--go")
    p, untouched = pair(*there, BUSY="race")
    assert p.returncode == 1 and untouched and "somebody is online" in p.stderr
    p, untouched = pair("there", "m", "s", "--go")
    assert p.returncode == 1 and untouched and "--key-name" in p.stderr
    p, untouched = pair("back", "m", "s", "--go")
    assert p.returncode == 1 and untouched and "on the main computer already" in p.stderr
    (pair.root / "second/smp/plugins/smp-polish.jar").write_text("older")
    p, untouched = pair(*there)
    assert p.returncode == 1 and untouched and "smp/plugins/smp-polish.jar" in p.stdout, "another version over there"


def test_settings_that_differ_are_named_never_shown(pair):
    f = pair.root / "bin/docker"
    f.write_text(f.read_text().replace('"$PW"', '"$PW$PWD"'))             # another value in each folder
    p, untouched = pair("there", "m", "s", "--key-name", "racing", "--go")
    assert p.returncode == 1 and untouched and "RCON_PASSWORD" in p.stdout


def test_the_second_server_to_go_asks_only_its_own_players(pair):
    """Racing is away already: velocity, the gateway and the bot stay as they are, so nobody else notices."""
    env = pair.root / "main/.env"
    env.write_text(env.read_text() + "COMPOSE_FILE=docker-compose.yml:race/away.compose.yml\nRACE_SSH=racing\n")
    p, untouched = pair("there", "fps", "m", "s", BUSY="smp")
    assert p.returncode == 0 and untouched and "nobody is online on fps" in p.stdout and "recreate" not in p.stdout, p.stdout + p.stderr
    p, untouched = pair("there", "fps", "m", "s", "--go", BUSY="fps")
    assert p.returncode == 1 and untouched and "somebody is online: fps" in p.stderr
    for a, word in ((("there", "race"), "on the second computer already"), (("back", "kitpvp"), "on the main computer already")):
        p, untouched = pair(*a, "m", "s", "--go")
        assert p.returncode == 1 and untouched and word in p.stderr
    p, _ = pair("back", "m", "s", BUSY="smp")
    assert p.returncode == 0 and "--go would stop here: smp" in p.stdout and "recreate velocity" in p.stdout, "the last one to come back"
    env.write_text(env.read_text().replace("race/away", "my/own"))
    p, untouched = pair("there", "fps", "m", "s", "--go")
    assert p.returncode == 1 and untouched and "doesn't know" in p.stderr, "somebody's own compose files are never overwritten"


def test_a_sleeper_moves_asleep_and_not_while_somebody_waits_for_it(pair):
    env, said = pair.root / "main/.env", pair.root / "main/data/plots-run/state"
    env.write_text(env.read_text() + "COMPOSE_FILE=docker-compose.yml:race/away.compose.yml\nRACE_SSH=racing\n")
    (pair.root / "second/data/plots-jars/FastAsyncWorldEdit.jar").unlink()
    for line, stop in (("asleep 1 ", None), ("", None), ("running 1 ", None), ("starting 1 ", "waits for it"), ("full 1 2100 MB", "waits for it"), ("backup 1 ", "packing its backup"),
                       ("starting 1 by itself", "starting by itself"), ("stopping 1 for the night", "stopping for its backup"), ("full 1 3000 MB free, staying awake needs 4000", None)):
        said.write_text(line)
        p, untouched = pair("there", "plots", "m", "s")
        assert p.returncode == 0 and untouched and ("nobody is online on plots" in p.stdout) is (stop is None), p.stdout + p.stderr
        assert "WorldEdit jar" in p.stdout and "plots-backup" not in p.stdout and "recreate" not in p.stdout
        if stop:
            p, untouched = pair("there", "plots", "m", "s", "--go")
            assert p.returncode == 1 and untouched and stop in p.stderr
    said.write_text("running 1 ")
    p, untouched = pair("there", "plots", "m", "s", "--go", BUSY="plots")
    assert p.returncode == 1 and untouched and "somebody is online: plots" in p.stderr


def test_without_the_second_computer_whatever_is_newer_counts(pair):
    """The copy of the backup that came over, or the folder that stayed when none came since the move."""
    env, data = pair.root / "main/.env", pair.root / "main/data"
    env.write_text(env.read_text() + f"SMP_BACKUP_DIR={pair.root}/main/backups\nCOMPOSE_FILE=docker-compose.yml:plots/away.compose.yml:brawl/away.compose.yml\nRACE_SSH=racing\n")
    (pair.root / "main/tools").mkdir()
    for f in ("race_backup.py", "plots_backup.py"):
        (pair.root / "main/tools" / f).write_text((SMP / "tools" / f).read_text())
    for s in SLEEPERS:
        (data / s / "MOVED-AWAY").write_text("x")
    f = pair.root / "main/backups-brawl/brawl-1.tar.gz"
    f.parent.mkdir()
    archive(f, server="brawl", stats=race_backup.HOME + "brawl-stats.json", level=False, props=True)
    for age, word in ((-60, "would: unpack"), (60, "would: take the folder of brawl that stayed")):
        os.utime(f, (time.time() - age,) * 2)
        p, untouched = pair("back", "m", "s", "--second-is-dead", DEADHOST="s")
        assert p.returncode == 0 and untouched and word in p.stdout and "would: take the folder of plots that stayed" in p.stdout, p.stdout + p.stderr
    p, untouched = pair("back", "m", "s", "--second-is-dead", "--go")
    assert p.returncode == 1 and untouched and "answers" in p.stderr


def test_staying_awake_is_one_line_and_waits_until_nobody_is_on(pair):
    env, said = pair.root / "main/.env", pair.root / "second/data/plots-run/state"
    env.write_text(env.read_text() + "COMPOSE_FILE=docker-compose.yml:race/away.compose.yml:plots/away.compose.yml\nRACE_SSH=racing\n")
    p, untouched = pair("awake", "plots", "on", "m", "s")
    assert p.returncode == 1 and untouched and "older release" in p.stderr
    for side in ("main", "second"):
        (pair.root / side / "plots/run.sh").write_text("SLEEPER_AWAKE")
    said.write_text("running 1 ")
    p, untouched = pair("awake", "plots", "on", "m", "s")
    assert p.returncode == 0 and untouched and p.stdout.count("would: PLOTS_AWAKE=1") == 2 and "would: recreate plots" in p.stdout, p.stdout + p.stderr
    p, untouched = pair("awake", "brawl", "off", "m", "s")
    assert p.returncode == 0 and p.stdout.count("would: BRAWL_AWAKE=0") == 2
    p, untouched = pair("awake", "plots", "on", "m", "s", "--go", BUSY="plots")
    assert p.returncode == 1 and untouched and "somebody is online: plots" in p.stderr
    for a in (("race", "on"), ("plots", "maybe")):
        assert pair("awake", *a, "m", "s")[0].returncode == 2
    for side in ("main", "second"):
        (pair.root / side / "ops.sh").write_bytes((SMP / "ops.sh").read_bytes())
        (pair.root / side / "ops.sh").chmod(0o755)
    for onoff, value in (("on", 1), ("off", 0)):
        p, _ = pair("awake", "plots", onoff, "m", "s", "--go")
        ups = re.findall(r"^docker compose up .*", (pair.root / "log").read_text(), re.M)
        assert p.returncode == 0 and ups == ["docker compose up -d --no-deps plots"], p.stdout + p.stderr
        for side in ("main", "second"):
            assert re.findall(r"_AWAKE=.*", (pair.root / side / ".env").read_text()) == [f"_AWAKE={value}"]
