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
        self.backup()

    def backup(self):
        for p in (self.backups / "world-1.tar.gz", Path(str(self.backups) + "-gateway") / "gateway-1.db"):
            p.write_bytes(b"x")
            os.utime(p, (self.clock, self.clock))

    def ctx(self):
        def run(argv):
            if argv[:3] == ["docker", "compose", "ps"]:
                return 0, "\n".join(f"{s} {'exited' if s in self.down else 'running'}" for s in watchdog.SERVICES)
            if argv[-1] == "list":
                return (0, "There are 0 of a max of 20 players online:") if self.rcon_ok else (1, "refused")
            return 0, ""
        return watchdog.Ctx(self.data, self.backups, {}, now=lambda: self.clock, run=run,
                            http=lambda p: self.site.get(p, 0), cert_days=lambda: self.cert,
                            disk_free=lambda p: self.free, send=lambda t: self.dms.append(t) or True)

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
