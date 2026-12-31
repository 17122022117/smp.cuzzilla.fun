"""Automatic launch day (tools/launch.py, docs/LAUNCH-PLAN.md): time travel against a scratch data dir with a fake
docker side. What must hold: nothing happens early; preparation runs once, in order; test-phase data is archived and
wiped but flairs and the test plot survive; a failing step is reported once and retried from where it stopped; a date
shift keeps the gate shut and moves the shown time; the gate is only lifted on a healthy server."""
import json
import os
import sys
import time
from pathlib import Path
from types import SimpleNamespace

import pytest
import yaml

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
import launch  # noqa: E402


@pytest.fixture(autouse=True)
def roomy_disk(monkeypatch):
    """The preflight wants 10 GB free; the real /tmp (often in memory) has nothing to do with the homelab's disk."""
    monkeypatch.setattr(launch.shutil, "disk_usage", lambda p: SimpleNamespace(free=100 * 2**30))


def test_preflight_wants_room_on_the_data_disk(tmp_path, monkeypatch):
    w = World(tmp_path)
    w.fresh_backup()
    monkeypatch.setattr(launch.shutil, "disk_usage", lambda p: SimpleNamespace(free=9 * 2**30))
    with pytest.raises(launch.StepError, match="9 GB free"):
        launch.step_preflight(w.ctx(), T0)

T0 = 2_000_000_000.0          # an arbitrary future "season start"
HOUR = 3600


class World:
    """The scratch homelab: repo (private config), data dir, backups, .env, and a fake docker that records calls."""

    def __init__(self, tmp: Path, t0=T0):
        self.repo, self.data, self.backups = tmp / "repo", tmp / "data", tmp / "backups"
        (self.repo / "smp" / "private").mkdir(parents=True)
        self.set_start(t0)
        pd = self.data / "smp" / "plugins" / "SmpPolish"
        (pd / "images").mkdir(parents=True)
        (pd / "images" / "3.bin").write_bytes(b"x" * 16384)
        for f in ("vaults.yml", "graves.yml", "warps.yml", "images.yml", "drops.yml", "elevators.yml", "finale.yml",
                  "loaders.yml", "lucky.yml"):
            (pd / f).write_text("x: 1\n")
        (pd / "data.yml").write_text(yaml.safe_dump({"flairs": {"u1": "the menace"}, "firsts": {"death": "bob"},
                                                     "hints": {"u1": ["vault"]}, "daily": {"at": 5}}))
        for w in ("world", "testworld"):
            (self.data / "smp" / w).mkdir(parents=True)
            (self.data / "smp" / w / "level.dat").write_bytes(b"lvl")
        self.backups.mkdir()
        self.env = {k: "1" for k in launch.SEEDS}
        self.calls, self.fail, self.health = [], set(), "There are 0 of a max of 20 players online:"
        self.clock = T0 - 48 * HOUR

    def set_start(self, t0):
        iso = time.strftime("%Y-%m-%dT%H:%M:%S+00:00", time.gmtime(t0))
        (self.repo / "smp" / "private" / "polish.yml").write_text(f"season:\n  start: \"{iso}\"\n  length-days: 21\n")

    def fresh_backup(self):
        b = self.backups / "world-x.tar.gz"
        b.write_bytes(b"b")
        os.utime(b, (self.clock, self.clock))

    def ctx(self):
        def run(argv):
            self.calls.append(argv)
            joined = " ".join(argv)
            for f in self.fail:
                if f in joined:
                    return 1, "boom"
            if argv[-1] == "list":
                return 0, self.health
            return 0, "ok"

        def setenv(k, v):
            self.env[k] = v
            self.calls.append(["setenv", k, v])
        return launch.Ctx(self.repo, self.data, self.backups, dict(self.env), now=lambda: self.clock, run=run, setenv=setenv)

    def tick(self):
        c = self.ctx()
        c.env = self.env           # share, so setenv is visible to the next tick (like the real .env)
        return launch.tick(c)

    def owner_dms(self):
        return [a for a in self.calls if "bot" in a and '"admin"' in " ".join(a)]

    def joined(self):
        return [" ".join(a) for a in self.calls]


@pytest.fixture
def w(tmp_path):
    return World(tmp_path)


def test_nothing_happens_before_preparation_time(w):
    w.clock = T0 - 25 * HOUR
    assert w.tick() == "waiting"
    assert w.calls == []


def test_preparation_runs_once_in_order_and_wipes_only_test_data(w):
    w.clock = T0 - 24 * HOUR + 60
    w.fresh_backup()
    assert w.tick() == "prepared"
    j = w.joined()
    order = [next(i for i, c in enumerate(j) if key in c) for key in
             ("rcon-cli list", "tellraw", "setenv SMP_OPENS_AT", "backup now", "stop smp", "phase season", "chunky start")]
    assert order == sorted(order), j
    assert w.env["SMP_OPENS_AT"] == str(int(T0))
    pd = w.data / "smp" / "plugins" / "SmpPolish"
    assert not any((pd / f).exists() for f in launch.TEST_DATA)
    assert any("smpgate.cli gallery-archive" in c for c in j), "test-phase screenshots leave the gallery"
    assert yaml.safe_load((pd / "data.yml").read_text()) == {"flairs": {"u1": "the menace"}}, "only flairs survive"
    arch = next((w.data / "launch").glob("archive-*"))
    assert (arch / "images" / "3.bin").exists() and "firsts" in (arch / "data.yml").read_text()
    assert not (w.data / "smp" / "world").exists() and (w.data / "smp" / "testworld" / "level.dat").exists()
    assert not any("title @a" in c for c in j), "the open steps must wait for T0"
    n = len(w.calls)
    w.clock += 600
    assert w.tick() == "prepared" and len(w.calls) == n, "a second tick in the window re-ran something"


def test_preflight_failure_touches_nothing_and_dms_once(w):
    w.clock = T0 - 23 * HOUR
    w.env.pop("SMP_SEED")
    w.fresh_backup()
    assert w.tick() == "failed:preflight"
    assert w.tick() == "failed:preflight"
    assert len(w.owner_dms()) == 1, "one DM, not one per tick"
    assert (w.data / "smp" / "world").exists() and "SMP_OPENS_AT" not in w.env
    w.env["SMP_SEED"] = "1"                      # fixed: the next tick carries on
    assert w.tick() == "prepared"


def test_a_failing_step_is_retried_from_where_it_stopped(w):
    w.clock = T0 - 20 * HOUR
    w.fresh_backup()
    w.fail.add("phase season")
    assert w.tick() == "failed:season-phase"
    tells = sum("tellraw" in c for c in w.joined())
    w.fail.clear()
    w.clock += 300
    assert w.tick() == "prepared"
    assert sum("tellraw" in c for c in w.joined()) == tells, "earlier steps ran twice"
    assert any("chunky start" in c for c in w.joined())


def test_a_date_shift_keeps_the_gate_shut_and_moves_the_shown_time(w):
    w.clock = T0 - 10 * HOUR
    w.fresh_backup()
    assert w.tick() == "prepared"
    w.set_start(T0 + 24 * HOUR)                 # the start moved by a day
    w.clock = T0 + 60                           # the OLD start: must not open
    assert w.tick() == "prepared"
    assert w.env["SMP_OPENS_AT"] == str(int(T0 + 24 * HOUR))
    assert not any("title @a" in c for c in w.joined())
    w.clock = T0 + 24 * HOUR + 30
    assert w.tick() == "open"
    assert w.env["SMP_OPENS_AT"] == ""


def test_opening_lifts_the_gate_and_announces(w):
    w.clock = T0 - 2 * HOUR
    w.fresh_backup()
    w.tick()
    w.clock = T0 + 10
    assert w.tick() == "open"
    j = w.joined()
    assert w.env["SMP_OPENS_AT"] == "" and any("title @a title" in c for c in j)
    assert any('"announce"' in c for c in j) and any("season is open" in c for c in j)
    pings = [c for c in j if '"everyone": true' in c]
    assert len(pings) == 1 and "season is open" in pings[0], "only the launch announcement pings @everyone"
    w.clock = T0 + 2 * HOUR
    assert w.tick() == "finished"


def test_a_rehearsal_runs_every_step_but_posts_nothing_public(w):
    """LAUNCH_REHEARSAL=1: the whole launch runs for real, but every public post goes to the owner instead."""
    w.clock = T0 - 2 * HOUR
    w.fresh_backup()
    real = w.ctx

    def ctx():
        c = real()
        c.rehearsal = True
        return c
    w.ctx = ctx
    assert w.tick() == "prepared"
    w.clock = T0 + 10
    assert w.tick() == "open"
    j = w.joined()
    assert not any('"announce"' in c for c in j), "a rehearsal must not post in the public channel"
    assert w.env["SMP_OPENS_AT"] == "" and any("chunky start" in c for c in j)
    dms = [" ".join(a) for a in w.owner_dms()]
    assert all("REHEARSAL" in d for d in dms) and dms
    assert any("would post publicly with @everyone" in d and "season is open" in d for d in dms)
    assert any("would post publicly" in d and "test plot closes" in d for d in dms)


def test_rehearsal_flag_comes_from_the_env(tmp_path, monkeypatch):
    (tmp_path / ".env").write_text("LAUNCH_REHEARSAL=1\n")
    monkeypatch.setattr(launch, "REPO", tmp_path)
    assert launch.real_ctx().rehearsal
    (tmp_path / ".env").write_text("LAUNCH_REHEARSAL=\n")
    assert not launch.real_ctx().rehearsal


def test_an_unhealthy_server_keeps_the_gate_shut(w):
    w.clock = T0 - 2 * HOUR
    w.fresh_backup()
    w.tick()
    w.health = "Error: connection refused"
    w.clock = T0 + 10
    assert w.tick() == "failed:health"
    assert w.env["SMP_OPENS_AT"] == str(int(T0)), "opened on a broken server"
    assert any("health" in " ".join(d) for d in w.owner_dms())


def test_plan_is_a_dry_run(w):
    w.clock = T0 - 30 * HOUR
    lines = launch.plan(w.ctx())
    assert w.calls == [] and lines[0].startswith("prepare in 6 h")
    assert any("todo  pregen" in l for l in lines) and any("secret seeds" in l for l in lines)


# ---------------------------------------------------------------- robustness (hardening pass 2026-12-06)
def test_an_unexpected_exception_is_a_reported_failure_not_a_crash(w):
    import subprocess
    w.clock = T0 - 20 * HOUR
    w.fresh_backup()
    c = w.ctx()
    c.env = w.env
    inner = c.run

    def run(argv):
        if "phase" in argv:
            raise subprocess.CalledProcessError(1, argv)
        return inner(argv)
    c.run = run
    assert launch.tick(c) == "failed:season-phase"
    assert any("season-phase" in " ".join(d) and "CalledProcessError" in " ".join(d) for d in w.owner_dms())


@pytest.mark.parametrize("start", ["not a date", "2027-01-01T18:00:00", "[1, 2"])
def test_a_broken_season_start_is_a_clear_error(w, start):
    (w.repo / "smp" / "private" / "polish.yml").write_text(f"season:\n  start: {start}\n")
    with pytest.raises(launch.StepError):
        launch.season_start(w.repo)


def test_preflight_needs_the_bot(w):
    w.clock = T0 - 20 * HOUR
    w.fresh_backup()
    w.fail.add("8090/healthz")
    assert w.tick() == "failed:preflight"
    assert (w.data / "smp" / "world").exists(), "nothing irreversible without the bot"


def test_bot_down_falls_back_to_a_direct_owner_dm(w):
    dms = []
    c = w.ctx()
    c.direct_dm = lambda text: dms.append(text) or True
    w.fail.add("8090/event")
    assert c.owner("hello") is True and dms and "hello" in dms[0]
    assert c.public("the season is open") is False
    assert any("post it yourself" in d for d in dms), "a failed public post is reported to the owner"


def test_date_shift_after_prepare_reloads_smp_polish_and_asks_for_the_teaser(w):
    w.clock = T0 - 10 * HOUR
    w.fresh_backup()
    assert w.tick() == "prepared"
    w.set_start(T0 + 24 * HOUR)
    w.clock += 600
    w.tick()
    assert any("smppolish reload" in c for c in w.joined())
    assert any("teaser" in " ".join(d) for d in w.owner_dms())


def test_opening_pauses_an_unfinished_pregen_first(w):
    w.clock = T0 - 2 * HOUR
    w.fresh_backup()
    w.tick()
    w.clock = T0 + 10
    assert w.tick() == "open"
    j = w.joined()
    pause = next(i for i, c in enumerate(j) if "chunky pause" in c)
    gate = max(i for i, c in enumerate(j) if "setenv SMP_OPENS_AT " in c and c.endswith("SMP_OPENS_AT "))
    assert pause < gate, "players must not arrive while pregen eats the CPU"


def _ops_copy(tmp_path, python_stub):
    """ops.sh in a scratch dir with a fake python3 on PATH (launch-tick only shells out to it)."""
    import shutil
    import stat
    root = tmp_path / "ops"
    (root / "bin").mkdir(parents=True)
    shutil.copy(Path(launch.REPO) / "ops.sh", root / "ops.sh")
    (root / ".env").write_text(f"SMP_DATA_DIR={root / 'data'}\n")
    stub = root / "bin" / "python3"
    stub.write_text("#!/bin/bash\n" + python_stub)
    stub.chmod(stub.stat().st_mode | stat.S_IEXEC)
    env = {**os.environ, "PATH": f"{root / 'bin'}:{os.environ['PATH']}"}
    return root, env


def test_ops_launch_tick_logs_a_crashing_tick(tmp_path):
    import subprocess
    root, env = _ops_copy(tmp_path, 'echo "Traceback: boom"; exit 1\n')
    out = subprocess.run(["bash", "ops.sh", "launch-tick"], cwd=root, env=env, capture_output=True, text=True)
    assert out.returncode == 0, out.stderr
    log = (root / "data" / "launch" / "launch.log").read_text()
    assert "Traceback: boom" in log and "exited 1" in log


def test_ops_launch_tick_skips_while_another_tick_runs(tmp_path):
    import subprocess
    root, env = _ops_copy(tmp_path, 'echo "launch: prepared"\n')
    (root / "data" / "launch").mkdir(parents=True)
    holder = subprocess.Popen(["flock", str(root / "data" / "launch" / ".lock"), "sleep", "5"])
    try:
        time.sleep(0.3)
        out = subprocess.run(["bash", "ops.sh", "launch-tick"], cwd=root, env=env, capture_output=True, text=True)
        assert "busy" in out.stdout and out.returncode == 0
    finally:
        holder.kill()


def test_rcon_output_reaches_dms_without_colour_codes(w):
    c = w.ctx()
    c.run = lambda argv: (0, "\x1b[33m[Chunky] Task running\x1b[0m\n")
    assert c.rcon("chunky progress") == "[Chunky] Task running\n"


def test_every_smp_polish_data_file_is_wiped_or_kept():
    """A new data file in smp-polish must be classified in launch.py, or launch day leaves test-phase state behind."""
    import re
    src = Path(__file__).resolve().parents[2] / "smp" / "polish" / "src" / "main" / "java"
    names = set()
    for f in src.rglob("*.java"):
        names |= set(re.findall(r'getDataFolder\(\),\s*"([^"/]+)', f.read_text()))
    assert names, "no data files found: the pattern is out of date"
    assert names <= set(launch.TEST_DATA) | set(launch.KEPT_DATA), sorted(names - set(launch.TEST_DATA) - set(launch.KEPT_DATA))


def test_what_the_test_plot_keeps_for_players_is_wiped_at_the_launch():
    """Owner 12-22: everything works on the test plot now, so test mail, vault items, warps, lucky blocks, graves, loaders
    and elevators made there exist in the plugin's files. None of it may reach the season (creative items in a vault or
    a mailbox would be free loot): each is in TEST_DATA, which the preparation step deletes (test above)."""
    for f in ("mailboxes.yml", "vaults.yml", "warps.yml", "lucky.yml", "graves.yml", "loaders.yml", "elevators.yml",
              "drops.yml", "images.yml", "images", "friends.yml", "bases.yml", "raids", "tvs.yml", "tvs-playing.yml"):
        assert f in launch.TEST_DATA, f
    assert "hints" not in yaml.safe_dump(launch.KEPT_DATA), "hints seen on the plot are shown again in the season"


def test_test_plot_shops_never_reach_the_season():
    """Chest shops (docs/CHEST-SHOPS-PLAN.md § 3.9, § 6): shops set up on the test plot hold creative-plot items in
    their own files (stock, till, journal), plus the ledger and the away summaries (B). All of it is wiped at launch; the
    season world gets a new realm id (it lives beside the player data, so the wipe of the world takes it too)."""
    for f in ("shops", "shops-ledger.log", "shops-away.yml"):
        assert f in launch.TEST_DATA, f
        assert f not in launch.KEPT_DATA, f
