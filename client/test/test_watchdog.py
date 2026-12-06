"""Health watchdog (tools/watchdog.py): fake homelab, fake clock. Alerts only after two failed checks in a row, one
"recovered" message, reminders every 6 h, no DM while everything's fine."""
import os
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
import watchdog  # noqa: E402

HOUR = 3600


class Box:
    def __init__(self, tmp: Path):
        self.data, self.backups = tmp / "data", tmp / "backups"
        self.data.mkdir()
        self.backups.mkdir()
        Path(str(self.backups) + "-gateway").mkdir()
        self.clock = 1_900_000_000.0
        self.down, self.site, self.cert, self.free = set(), {"/": 200, "/healthz": 200, "/season0/": 302, "/kitpvp/": 302, "/map/": 302}, 60.0, 500 * 2**30
        self.rcon_ok, self.dms = True, []
        self.restarts, self.health, self.dm_ok, self.ps_broken = {}, {}, True, False
        self.env, self.mounted = {}, True
        (self.data / "smp" / "world").mkdir(parents=True)
        (self.data / "smp" / "world" / "level.dat").write_bytes(b"x")
        self.backup()

    def backup(self):
        for p in (self.backups / "world-1.tar.gz", Path(str(self.backups) + "-gateway") / "gateway-1.db"):
            p.write_bytes(b"x")
            os.utime(p, (self.clock, self.clock))

    def ctx(self):
        def run(argv):
            if self.ps_broken and argv[:2] == ["docker", "compose"]:
                raise OSError("docker went away")
            if argv[:4] == ["docker", "compose", "ps", "-q"]:
                return 0, "\n".join(f"id-{s}" for s in watchdog.SERVICES)
            if argv[:2] == ["docker", "inspect"]:
                return 0, "\n".join(f"{s} {self.restarts.get(s, 0)} {self.health.get(s, 'none')}" for s in watchdog.SERVICES)
            if argv[:3] == ["docker", "compose", "ps"]:
                return 0, "\n".join(f"{s} {'exited' if s in self.down else 'running'}" for s in watchdog.SERVICES)
            if argv[-1] == "list":
                return (0, "There are 0 of a max of 20 players online:") if self.rcon_ok else (1, "refused")
            return 0, ""
        return watchdog.Ctx(self.data, self.backups, self.env, now=lambda: self.clock, run=run, is_mount=lambda p: self.mounted,
                            http=lambda p: self.site.get(p, 0), cert_days=lambda: self.cert,
                            disk_free=lambda p: self.free, send=self.send)

    def send(self, text):
        if self.dm_ok:
            self.dms.append(text)
        return self.dm_ok

    def tick(self, minutes=5):
        self.clock += minutes * 60
        return watchdog.step(self.ctx())


@pytest.fixture
def box(tmp_path):
    return Box(tmp_path)


def test_all_fine_is_silent(box):
    for _ in range(10):
        box.backup()
        assert box.tick() == []
    assert box.dms == []


def test_a_restart_never_alerts_but_a_real_outage_does_once(box):
    box.down.add("smp")
    box.rcon_ok = False
    assert box.tick() == []                          # one bad check: a planned restart, stay quiet
    box.down.clear()
    box.rcon_ok = True
    assert box.tick() == []
    box.down.add("gateway")
    box.tick()
    msgs = box.tick()
    assert msgs == ["gateway is exited"] and len(box.dms) == 1
    assert box.tick() == [], "no DM every 5 minutes"
    box.down.clear()
    assert box.tick() == [], "recovered only after two good checks in a row"
    assert box.tick() == ["recovered: service:gateway"]
    assert len(box.dms) == 2


def test_reminder_every_six_hours_while_broken(box):
    box.site["/season0/"] = 502
    box.tick()
    box.tick()
    assert len(box.dms) == 1
    for _ in range(int(6 * 60 / 5) - 2):
        box.backup()
        box.tick()
    assert len(box.dms) == 1
    box.backup()
    box.tick(minutes=15)
    assert len(box.dms) == 2 and "still broken: /season0/ answered 502" in box.dms[-1]


def test_cert_backups_and_disk(box):
    box.cert = 9
    box.free = 5 * 2**30
    box.clock += 8 * HOUR                            # backups stale
    box.tick(0)
    msgs = box.tick()
    text = " | ".join(msgs)
    assert "TLS certificate expires in 9 days" in text
    assert "newest world backup is 8 h old" in text and "newest gateway backup is 8 h old" in text
    assert "only 5 GB free" in text
    box.cert = None                                  # same check, new reason: recorded, no extra DM within 6 h
    n = len(box.dms)
    box.tick()
    assert len(box.dms) == n
    assert watchdog.load(box.ctx())["tls:cert"]["reason"] == "TLS certificate unreadable"


def test_a_crash_loop_alerts_even_though_every_sample_looks_running(box):
    box.tick()                                       # first sight: just remembers the count
    for i in range(6):                               # restarts by itself every other sample, "running" when seen
        if i % 2 == 0:
            box.restarts["smp"] = box.restarts.get("smp", 0) + 1
        box.backup()
        box.tick()
    assert len(box.dms) == 1, box.dms
    assert "smp restarted by itself" in box.dms[0] and "failed 3 of the last" in box.dms[0], box.dms


def test_flapping_alerts_without_two_failures_in_a_row(box):
    for i in range(6):
        box.site["/kitpvp/"] = 502 if i % 2 == 0 else 302
        box.backup()
        box.tick()
    assert len(box.dms) == 1 and "/kitpvp/ answered 502" in box.dms[0]


def test_unhealthy_container_is_a_failure(box):
    box.health["gateway"] = "unhealthy"
    box.tick()
    assert box.tick() == ["gateway is unhealthy"]


def test_a_planned_restart_resets_the_count_quietly(box):
    box.restarts["smp"] = 5
    box.tick()
    box.restarts["smp"] = 0                          # `up -d` recreated the container: count starts over
    box.backup()
    assert box.tick() == [] and box.tick() == []


def test_a_failed_dm_is_retried_next_run(box):
    box.down.add("bot")
    box.dm_ok = False
    box.tick()
    assert box.tick() == ["bot is exited"] and box.dms == []
    box.dm_ok = True
    assert box.tick() == ["bot is exited"] and len(box.dms) == 1, "the failed alert was treated as sent"
    assert box.tick() == []


def test_a_crashing_check_is_reported_and_the_others_still_run(box):
    box.ps_broken = True
    box.site["/map/"] = 500
    box.tick()
    msgs = box.tick()
    assert any("services check crashed: OSError: docker went away" in m for m in msgs), msgs
    assert any("/map/ answered 500" in m for m in msgs), msgs


def test_healthz_failure_from_a_dead_revoker_alerts(box):
    box.site["/healthz"] = 503                       # gateway /healthz is 503 when the revocation loop is dead/stale
    box.tick()
    assert box.tick() == ["/healthz answered 503 (expected 200)"]


def test_unmounted_data_disk_alerts(box):
    box.env["SMP_DATA_MOUNT"] = str(box.data.parent)
    box.backup()
    assert box.tick() == []
    box.mounted = False
    box.tick()
    assert any(m.startswith("the data disk is not mounted") for m in box.tick())


def test_data_dir_outside_the_mount_alerts(box, tmp_path):
    box.env["SMP_DATA_MOUNT"] = str(tmp_path / "elsewhere")
    box.tick()
    assert "the data or backup dir is not on" in " ".join(box.tick())


def test_missing_world_alerts_and_custom_level_name_is_honoured(box):
    (box.data / "smp" / "server.properties").write_text("motd=x\nlevel-name=season1\n")
    box.tick()
    assert any("the smp world is missing" in m and "season1/level.dat" in m for m in box.tick())


def test_with_the_data_dir_gone_state_goes_to_the_repo_and_nothing_is_created(box, monkeypatch, tmp_path):
    repo = tmp_path / "repo"
    repo.mkdir()
    monkeypatch.setattr(watchdog, "REPO", repo)
    import shutil
    shutil.rmtree(box.data)
    box.tick()
    msgs = box.tick()
    assert any("the smp world is missing" in m for m in msgs), msgs
    assert not box.data.exists(), "the watchdog recreated the data dir (would write onto / when unmounted)"
    assert (repo / "watchdog-state.local.json").is_file()
