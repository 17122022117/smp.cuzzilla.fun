"""Racing on a second computer (race/SECOND-COMPUTER.md): off unless .env says so, never two servers on the records, the one key may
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
AWAY = yaml.safe_load((SMP / "race/away.compose.yml").read_text())
SECOND = yaml.safe_load((SMP / "compose.second.yml").read_text())


# ------------------------------------------------------------------ compose
def test_by_default_everything_runs_here_and_no_shared_network_is_needed():
    assert "networks" not in COMPOSE and "smp-link" not in (SMP / "docker-compose.yml").read_text()
    assert "deploy" not in COMPOSE["services"]["race"]
    example = (SMP / ".env.example").read_text()
    assert not re.search(r"(?m)^(COMPOSE_FILE|RACE_SSH|SMP_LINK)=", example), "commented out: nobody without a second computer notices"


def test_the_main_computer_joins_the_link_and_starts_no_race():
    assert AWAY["services"]["race"] == {"deploy": {"replicas": 0}}
    for s in ("velocity", "gateway", "bot"):
        assert AWAY["services"][s] == {"networks": ["default", "smp-link"]}, s
    assert set(AWAY["services"]) == {"race", "velocity", "gateway", "bot"}, "nobody else is on it"
    assert AWAY["networks"] == SECOND["networks"] and AWAY["networks"]["smp-link"]["external"] is True


def test_the_second_computer_runs_the_same_race_and_publishes_nothing():
    race = SECOND["services"]["race"]
    assert race == {"extends": {"file": "docker-compose.yml", "service": "race"}, "networks": ["smp-link"]}
    b = SECOND["services"]["race-backup"]
    assert b["image"] == COMPOSE["services"]["backup"]["image"] and b["environment"]["BACKUP_NAME"] == "race"
    assert any(v.endswith("/race:/data:ro") for v in b["volumes"])
    assert b["logging"]["options"]["max-size"] and b["logging"]["options"]["max-file"]
    assert set(SECOND["services"]) == {"race", "race-backup"} and "ports:" not in (SMP / "compose.second.yml").read_text()


def test_no_server_starts_on_records_that_moved_away(tmp_path):
    assert COMPOSE["services"]["race"]["entrypoint"] == ["/bin/bash", "/race-run.sh"]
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
    for f in ("race/away.compose.yml", "compose.second.yml", "race/run.sh", "race/SECOND-COMPUTER.md", "tools/race_gate.py", "tools/race_backup.py",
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
    (root / "data/race/logs").mkdir(parents=True)
    (root / "backups-race").mkdir()
    (root / ".env").write_text("RCON_PASSWORD_RACE=verysecret\n")
    b = tmp_path / "bin"
    b.mkdir()
    (b / "docker").write_text('#!/bin/sh\nprintf "%s|" "$@" >> "$DOCKER_LOG"; echo >> "$DOCKER_LOG"\necho "level=warning a variable is not set" >&2\n'
                              'case "$*" in "compose ps -aq") echo id1;; "inspect --format "*" id1") echo "race running 2 healthy 2027-01-01T08:00:00.123Z";;\n'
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
                                      "list extra", "'", "rcon-cli op me", "scp -t /", "internal-sftp"])
def test_the_key_can_do_nothing_else(gate, request_):
    rc, out, err = gate(request_)
    assert rc == 2 and not out and "not something" in err
    assert gate.log.read_text() == "", "docker was never even called"


def test_what_the_key_is_for(gate):
    assert gate("restart")[0] == 0 and gate("kick bob_1")[0] == 0
    assert gate.log.read_text().splitlines() == ["compose|restart|race|", "compose|exec|-T|race|rcon-cli|kick|bob_1|banned|"]
    rc, out, _ = gate("status")
    s = json.loads(out)
    assert rc == 0 and s["services"]["race"] == {"state": "running", "restarts": 2, "health": "healthy", "started": "2027-01-01T08:00:00.123Z"}
    assert s["rcon"] is True and s["names"] is True and s["free"] > 0 and s["moved_away"] is False and b"verysecret" not in out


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
def archive(path, records=b'{"best": {"foundry": {}}}', level=True, cut=0):
    import gzip
    with tarfile.open(path, "w:gz") as t:
        for name, data in ((race_backup.RECORDS, records), ("race/level.dat", gzip.compress(os.urandom(300)) if level else None)):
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


def _ops_away(tmp_path, away=True):
    env = _ops_env(tmp_path)
    (tmp_path / "tools").mkdir(exist_ok=True)
    for f in ("race_backup.py", "race_laps.py"):
        (tmp_path / "tools" / f).write_text((SMP / "tools" / f).read_text())
    if away:
        with open(tmp_path / ".env", "a") as f:
            f.write("RACE_SSH=racing\n")
    (tmp_path / "bin/ssh").write_text('#!/bin/bash\nwhile [[ "$1" == -o ]]; do shift 2; done\nshift\necho "$*" >> "$SSH_LOG"\n'
                                      '[[ -n "$SSH_DEAD" ]] && exit 255\ncase "$1" in backups) cat "$FAR/list";; backup-get) cat "$FAR/$2";; esac\n')
    (tmp_path / "bin/ssh").chmod(0o755)
    (tmp_path / "far").mkdir()
    (tmp_path / "ssh.log").write_text("")
    env.update(SSH_LOG=str(tmp_path / "ssh.log"), FAR=str(tmp_path / "far"))
    return env, lambda *a, **k: subprocess.run(["bash", "ops.sh", *a], cwd=tmp_path, env=dict(env, **k), capture_output=True, text=True)


def _offer(tmp_path, name, lie=False, **kw):
    f = tmp_path / "far" / name
    archive(f, **kw)
    (tmp_path / "far/list").write_text(f"{name} {f.stat().st_size} {'0' * 64 if lie else hashlib.sha256(f.read_bytes()).hexdigest()}\n")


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
    for a, want in ((("race", "restart"), "restart"), (("logs", "race"), "logs"), (("race-laps",), "laps"), (("race", "list"), "list")):
        assert ops(*a).returncode == 0, a
        assert (tmp_path / "ssh.log").read_text().splitlines()[-1] == want
    assert "race" not in (tmp_path / "docker.log").read_text() if (tmp_path / "docker.log").exists() else True
    (tmp_path / "bin/docker").write_text('#!/bin/sh\necho "$*" >> "$DOCKER_LOG"\ncase "$*" in *smpgate.cli*) echo "bob_1 banned";; esac\n')
    r = ops("players", "ban", "bob_1")
    assert r.returncode == 0 and (tmp_path / "ssh.log").read_text().splitlines()[-1] == "kick bob_1"
    r = ops("players", "ban", "bob_1", SSH_DEAD="1")
    assert r.returncode == 0 and "didn't answer" in r.stdout and "kicked bob_1" in r.stdout, "a dead computer never stops a ban"


def test_ops_asks_nobody_else_while_racing_runs_here(tmp_path):
    env, ops = _ops_away(tmp_path, away=False)
    for a in (("race", "restart"), ("logs", "race"), ("race", "list"), ("race", "fetch"), ("race-backup-cron",), ("race-laps",)):
        ops(*a)
    assert (tmp_path / "ssh.log").read_text() == ""
    calls = (tmp_path / "docker.log").read_text()
    assert "compose restart race" in calls and "compose logs -f --tail=100 race" in calls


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
        self.local_race, self.ssh, self.linked = False, "", True
        jar = SMP / "smp/plugins/smp-polish.jar"
        self.far = {"services": {n: {"state": "running", "restarts": 0, "health": "healthy", "started": "2026-12-31T08:00:00.5Z"} for n in ("race", "race-backup")},
                    "rcon": True, "names": True, "free": 400 * 2**30, "moved_away": False, "backup": 0,
                    "jar": hashlib.sha256(jar.read_bytes()).hexdigest() if jar.is_file() else ""}
        Path(str(self.backups) + "-race").mkdir()
        self.copy()

    def copy(self, age=3600):
        f = Path(str(self.backups) + "-race") / "race-1.tgz"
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
            if argv[:5] == ["docker", "compose", "exec", "-T", "race"] and not self.local_race:
                return 1, 'service "race" is not running'
            rc, out = before(argv)
            if argv[:3] == ["docker", "compose", "ps"] and not self.local_race:
                out = "\n".join(l for l in out.splitlines() if l.split()[0] not in ("race", "id-race"))
            if argv[:2] == ["docker", "inspect"] and not self.local_race:
                out = "\n".join(l for l in out.splitlines() if not l.startswith("race "))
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
    for key, word, name, value in (("race:rcon", "RCON", "rcon", False), ("second:names", "look up names", "names", False),
                                   ("disk:second", "GB free", "free", 2**30), ("second:reach", "Docker", "error", "no daemon")):
        was = far.far.get(name)
        one(key, word, lambda: far.far.update({name: value}), lambda: far.far.pop(name) if was is None else far.far.update({name: was}))
    one("race:link", "network between", lambda: setattr(far, "linked", False), lambda: setattr(far, "linked", True))
    one("race:twice", "docker compose rm -sf race", lambda: setattr(far, "local_race", True), lambda: setattr(far, "local_race", False))
    one("race:settings", "disagree", lambda: far.env.update(COMPOSE_FILE="docker-compose.yml"),
        lambda: far.env.update(COMPOSE_FILE="docker-compose.yml:race/away.compose.yml"))
    one("backup:race", "51 h old", lambda: far.copy(51 * 3600), far.copy)


def test_a_crash_over_there_counts_like_one_here(far):
    far.minute(1)
    far.far["services"]["race"]["restarts"] = 1
    c = far.ctx()
    c.restarts = dict(watchdog.load(c)["_restarts"])
    assert "restarted by itself on the second computer (1x" in watchdog.checks(c)["service:race"]


def test_just_moved_has_a_day_for_its_first_copy(far):
    next(Path(str(far.backups) + "-race").iterdir()).unlink()
    assert far.bad() == {"backup:race": "no copy of racing's backup here"}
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
        for f in ("race/tracks", "smp/plugins/TAB", "smp/private", "secrets", "data/race/plugins/SmpPolish"):
            (d / f).mkdir(parents=True)
        for f in ("docker-compose.yml", "compose.second.yml", "race/away.compose.yml", "race/run.sh", "smp/plugins/smp-polish.jar", "smp/private/polish.yml",
                  "smp/private/cars-geometry.json", "secrets/forwarding.secret", "data/race/plugins/SmpPolish/race-records.json"):
            (d / f).write_text(f)
        (d / ".env").write_text(f"SMP_DATA_DIR={d}/data\n" + ("COMPOSE_FILE=compose.second.yml\n" if side == "second" else "RCON_PASSWORD_RACE=verysecret\n"))
    b = tmp_path / "bin"
    b.mkdir()
    (b / "ssh").write_text('#!/bin/bash\nwhile [[ "$1" == -o ]]; do shift 2; done\n'
                           'if [[ "$1" == racing ]]; then echo \'{"services": {}}\'; exit; fi\nshift\necho "$*" >> "$LOG"\ncd "$ROOT" && exec bash -c "$*"\n')
    (b / "docker").write_text('#!/bin/bash\necho "docker $*" >> "$LOG"\ncase "$*" in\n'
                              '  *"config --format json race"*) echo \'{"services":{"race":{"image":"i","environment":{"RCON_PASSWORD":"\'"$PW"\'"}}}}\';;\n'
                              '  *"exec -T race rcon-cli list") echo "There are ${RACING:-0} of a max of 20 players online:";;\n'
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
    p, untouched = pair(*there, RACING="1")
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
