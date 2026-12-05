"""Automatic launch day (tools/launch.py, docs/LAUNCH-PLAN.md): time travel against a scratch data dir with a fake
docker side. What must hold: nothing happens early; preparation runs once, in order; test-phase data is archived and
wiped but flairs and the test plot survive; a failing step is reported once and retried from where it stopped; a date
shift keeps the gate shut and moves the shown time; the gate is only lifted on a healthy server."""
import json
import os
import sys
import time
from pathlib import Path

import pytest
import yaml

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
import launch  # noqa: E402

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
        for f in ("vaults.yml", "graves.yml", "warps.yml", "images.yml"):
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
        (self.repo / "smp" / "private" / "polish.yml").write_text(f"season:\n  start: \"{iso}\"\n  length-days: 30\n")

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
    assert not any((pd / f).exists() for f in ("vaults.yml", "graves.yml", "warps.yml", "images", "images.yml"))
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
    w.set_start(T0 + 24 * HOUR)                 # the moon sighting moved it a day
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
