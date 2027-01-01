"""Health watchdog (tools/watchdog.py): fake homelab, fake clock. Alerts only after two failed checks in a row, one
"recovered" message, reminders every 6 h, no DM while everything's fine."""
import json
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
        self.down, self.site, self.cert, self.free = set(), {"/": 200, "/healthz": 200, "/season0/": 302, "/kitpvp/": 302, "/fps/": 302, "/race/": 302, "/plots/": 302, "/brawl/": 302, "/map/": 302, "/gallery": 302}, 60.0, 500 * 2**30
        self.rcon_ok, self.dms, self.polish, self.rcon_down = True, [], True, set()
        self.restarts, self.health, self.dm_ok, self.ps_broken = {}, {}, True, False
        self.nameless, self.host_nameless = set(), False  # services (and the homelab itself) that can't look up a name
        self.started = {}                                # service -> epoch seconds it (re)started
        self.env, self.mounted, self.bad_gzip, self.gzip_runs = {}, True, set(), 0
        (self.data / "smp" / "world").mkdir(parents=True)
        (self.data / "smp" / "world" / "level.dat").write_bytes(b"x")
        self.backup()
        self.drill()

    def backup(self, name="world-1.tar.gz", size=1000):
        t = self.clock - 15 * 60                         # settled (the watchdog ignores copies < 10 min old)
        for p in (self.backups / name, Path(str(self.backups) + "-gateway") / "gateway-1.db"):
            p.write_bytes(b"x" * size)
            os.utime(p, (t, t))

    def drill(self, ok=True, age=0):
        (self.data / "watchdog").mkdir(exist_ok=True)
        (self.data / "watchdog" / "restore-drill.json").write_text(
            json.dumps({"at": self.clock - age, "ok": ok, "last": ["restore drill: boots"] if ok else ["no Done after 10 min"]}))

    def ctx(self):
        def run(argv):
            if self.ps_broken and argv[:2] == ["docker", "compose"]:
                raise OSError("docker went away")
            if argv[:4] == ["docker", "compose", "ps", "-q"]:
                return 0, "\n".join(f"id-{s}" for s in watchdog.SERVICES)
            if argv[:2] == ["docker", "inspect"]:
                import datetime as dt
                iso = lambda t: dt.datetime.fromtimestamp(t, dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ")
                return 0, "\n".join(f"{s} {self.restarts.get(s, 0)} {self.health.get(s, 'none')} "
                                     f"{iso(self.started.get(s, self.clock - 86400))}" for s in watchdog.SERVICES)
            if argv[:3] == ["docker", "compose", "ps"]:
                return 0, "\n".join(f"{s} {'exited' if s in self.down else 'running'}" for s in watchdog.SERVICES)
            if "getent" in argv:
                bad = argv[4] in self.nameless if argv[0] == "docker" else self.host_nameless
                return (2, "") if bad else (0, "192.0.2.1 discord.com")
            if argv[:2] == ["gzip", "-t"]:
                self.gzip_runs += 1
                return (1, "unexpected end of file") if Path(argv[2]).name in self.bad_gzip else (0, "")
            if argv[-1] == "list":                       # rcon_ok is the smp's (side servers: rcon_down)
                server = argv[4] if len(argv) > 4 else "smp"
                ok = self.rcon_ok if server == "smp" else server not in self.rcon_down
                return (0, "There are 0 of a max of 20 players online:") if ok else (1, "refused")
            if argv[-1] == "plugins":
                return 0, "Server Plugins (3):\n - LuckPerms, " + ("SmpPolish" if self.polish else "squaremap") + ", TAB"
            return 0, ""
        return watchdog.Ctx(self.data, self.backups, self.env, now=lambda: self.clock, run=run, is_mount=lambda p: self.mounted,
                            http=lambda p: self.site.get(p, 0), cert_days=lambda: self.cert,
                            disk_free=lambda p: self.free, send=self.send)

    def send(self, text):
        if self.dm_ok:
            self.dms.append(text)
        return self.dm_ok

    def load_reason(self, name):
        return watchdog.load(self.ctx()).get(name, {}).get("reason")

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


def test_damaged_world_backup_alerts_and_is_tested_only_once(box):
    box.bad_gzip.add("world-1.tar.gz")
    box.tick()
    assert any("world-1.tar.gz is damaged" in m for m in box.tick())
    box.bad_gzip.clear()
    box.backup("world-2.tar.gz")
    n = box.gzip_runs
    box.tick(); box.tick(); box.tick()
    assert box.gzip_runs == n + 1, "gzip -t must run once per new file, not every 5 minutes"


def test_a_much_smaller_world_backup_alerts(box):
    box.backup("world-1.tar.gz", size=10_000)
    box.clock += 6 * HOUR
    box.backup("world-2.tar.gz", size=3_000)
    box.drill()
    box.tick(0)
    assert any("much smaller than the one before" in m for m in box.tick())


def test_failed_or_stale_restore_drill_alerts(box):
    box.drill(ok=False)
    box.tick()
    assert any("restore drill failed: no Done after 10 min" in m for m in box.tick())
    box.drill(ok=True, age=9 * 86400)
    box.tick(); box.tick()
    assert box.load_reason("backup:drill") == "the last restore drill is 9 days old"


def test_weekly_copy_survives_the_five_day_prune(box):
    weekly = Path(str(box.backups) + "-weekly")
    box.tick()
    assert [p.name for p in weekly.glob("*.tar.gz")] == ["world-1.tar.gz"]
    box.backup("world-2.tar.gz")
    box.tick()
    assert len(list(weekly.glob("*.tar.gz"))) == 1, "one copy a week, not one per backup"
    (box.backups / "world-1.tar.gz").unlink()                 # pruned by the backup container
    assert (weekly / "world-1.tar.gz").stat().st_size == 1000
    box.clock += 8 * 86400
    box.backup("world-3.tar.gz")
    box.tick()
    assert sorted(p.name for p in weekly.glob("*.tar.gz")) == ["world-1.tar.gz", "world-3.tar.gz"]


def test_planned_restarts_in_a_row_stay_quiet_but_a_crash_does_not(box):
    for _ in range(2):                                  # two deploys 5 min apart, smp booting during both checks
        box.started["smp"] = box.clock + 5 * 60 - 30
        box.rcon_ok = False
        box.backup()
        assert box.tick() == [], "a planned restart (no RestartCount change) paged the owner"
    box.rcon_ok = True
    box.backup()
    box.tick()
    box.restarts["smp"] = 1                              # restarted by docker's policy: a crash
    box.started["smp"] = box.clock + 5 * 60 - 30
    box.rcon_ok = False
    box.tick()
    box.restarts["smp"] = 2
    box.started["smp"] = box.clock + 5 * 60 - 30
    assert any("smp restarted by itself" in m for m in box.tick()), box.dms


def test_gateway_booting_keeps_the_site_checks_quiet(box):
    for p in box.site:
        box.site[p] = 0
    box.started["gateway"] = box.clock + 5 * 60 - 20
    box.tick()
    box.started["gateway"] = box.clock + 5 * 60 - 20
    assert box.tick() == []


def test_racing_is_never_checked_until_race_live(box):
    """RACE_LIVE (race/README.md), off by default: the race service, its /race/ page and its RCON are not checked at
    all, so deploying before the race server runs is silent. With RACE_LIVE=1 a missing race server alerts."""
    box.down.add("race")
    box.rcon_down.add("race")
    box.site["/race/"] = 0
    for _ in range(4):
        assert box.tick() == []
    assert box.dms == [], "off by default: nothing about racing"
    box.env["RACE_LIVE"] = "1"
    for _ in range(3):
        box.tick()
    text = "\n".join(box.dms)
    assert "race is exited" in text and "/race/ answered 0" in text and "the race doesn't answer RCON" in text


def test_the_plots_are_never_checked_until_plots_live_and_sleeping_is_fine(box):
    """The plot server (plots/run.sh): silent while PLOTS_LIVE is off; once open, asleep is normal and RCON is only asked while
    it says it is running. A start that hangs, one that was given up and a backup that fails reach the owner."""
    box.down.add("plots")
    box.rcon_down.add("plots")
    box.site["/plots/"] = 0
    for _ in range(4):
        assert box.tick() == []
    box.env["PLOTS_LIVE"] = "1"
    box.tick()
    text = "\n".join(box.tick())
    assert "plots is exited" in text and "/plots/ answered 0" in text and "doesn't say what it is doing" in text
    box.down.clear()
    box.site["/plots/"] = 302

    def says(state, ago=0):
        f = box.data / "plots-run" / "state"
        f.parent.mkdir(exist_ok=True)
        f.write_text(f"{state.split(' ', 1)[0]} {int(box.clock) - ago} {(state + ' ').split(' ', 1)[1]}\n")

    def reasons():
        box.backup()
        out: dict = {}
        watchdog.check_plots(box.ctx(), out)
        return {k: v for k, v in out.items() if v}
    says("asleep", 90 * 86400)
    assert reasons() == {}, "asleep for weeks: nobody wanted it"
    says("starting", 60)
    assert reasons() == {}
    says("starting", 400)
    assert "starting for 6 min" in reasons()["plots:start"]
    says("broken three starts in a row failed (x)")
    assert "three starts in a row failed" in reasons()["plots:start"]
    # killed, and up again since the players' pages rang at once: still said, five minutes later too, but not for ever
    crashed = box.data / "plots-run" / "crashed"
    for word, ago, told in (("starting", 60, True), ("asleep", 360, True), ("asleep", 660, True), ("asleep", 7200, False)):
        says(word, 10)
        crashed.write_text(f"{int(box.clock) - ago} it ended unexpectedly (code 255)\n")
        assert reasons() == ({"plots:crash": "the plot server: it ended unexpectedly (code 255)"} if told else {}), (word, ago)
    crashed.write_text("nonsense")
    assert reasons() == {}
    crashed.unlink()
    says("full 2100 MB free, a start needs 2500")
    assert reasons() == {"plots:start": "somebody wants the plot server, but the computer has too little memory: 2100 MB free, a start needs 2500"}
    says("running", 60)
    assert "RCON" in reasons()["plots:rcon"]
    box.rcon_down.clear()
    assert reasons() == {}
    for word in ("asleep", "running"):
        says(word + " the last backup failed (docker compose logs plots)")
        assert "the last backup failed" in reasons()["plots:backup"]
    # PLOTS_AWAKE: empty and up for weeks is as fine as asleep, and a start that waits for memory says what it is
    says("running", 30 * 86400)
    assert reasons() == {}
    says("full 3000 MB free, staying awake needs 4000")
    assert reasons() == {"plots:start": "the plot server should be awake, but the computer has too little memory: 3000 MB free, staying awake needs 4000"}
    says("stopping nobody is on: starting anew for the night", 60)
    assert reasons() == {}
    says("stopping nobody is on: starting anew for the night", 400)
    assert "stopping for 6 min" in reasons()["plots:start"]
    # it ran, and no backup came of it for days
    says("asleep")
    ran = box.data / "plots" / "logs" / "latest.log"
    ran.parent.mkdir(parents=True)
    ran.write_text("x")
    os.utime(ran, (box.clock - 60, box.clock - 60))
    b = Path(str(box.backups) + "-plots") / "plots-1.tar.gz"
    b.parent.mkdir()
    b.write_bytes(b"x")
    os.utime(b, (box.clock - 3600, box.clock - 3600))
    assert reasons() == {}
    os.utime(b, (box.clock - 5 * 86400, box.clock - 5 * 86400))
    assert "for 5 days" in reasons()["plots:backup"]


def test_a_plugin_that_failed_to_load_is_reported(tmp_path):
    """Review OPS-8: RCON answers, but smp-polish (combat, drops, the season end) isn't running."""
    box = Box(tmp_path)
    box.tick()
    assert box.load_reason("smp:polish") is None and box.load_reason("museum:rcon") is None
    box.polish = False
    box.tick()
    box.tick()
    assert box.load_reason("smp:polish") == "smp-polish isn't loaded on the smp"
    box.rcon_down = {"kitpvp"}
    box.tick()
    box.tick()
    assert box.load_reason("kitpvp:rcon") == "the kitpvp doesn't answer RCON"



def test_show_prints_the_view_distance_cap_and_never_alerts_on_it(box):
    """docs/VIEW-DISTANCE-PLAN.md: `show` adds the smp's dynamic view distance (an info line, not a check)."""
    c = box.ctx()
    run = c.run

    def with_view(argv):
        if argv[-1] == "smppolish view":
            return 0, ("[SMP] view distance cap 12, floor 8 · normal 12 · ceiling 16 · last change: start\n"
                       "[SMP] 18.5 ms/tick (50 = full speed) · 0.0 new chunks/s · 3 online\n[SMP] given/asked: a 12/32")
        return run(argv)
    c.run = with_view
    assert watchdog.info(c) == ["smp view distance cap 12, floor 8 · normal 12 · ceiling 16 · last change: start",
                                "smp 18.5 ms/tick (50 = full speed) · 0.0 new chunks/s · 3 online"]
    assert not any(k.startswith("view") for k in watchdog.checks(c)), "info, not a check"
    c.run = lambda argv: (1, "refused") if argv[-1] == "smppolish view" else run(argv)
    assert watchdog.info(c) == []


def test_brawl_is_never_checked_until_brawl_live_and_sleeping_is_fine(box):
    box.down.add("brawl")
    box.rcon_down.add("brawl")
    box.site["/brawl/"] = 0
    out = {}
    watchdog.check_brawl(box.ctx(), out)
    assert not any(out.values())
    assert watchdog.shut(box.ctx(), "/brawl/") and watchdog.shut(box.ctx(), "brawl")
    box.env["BRAWL_LIVE"] = "1"
    assert not watchdog.shut(box.ctx(), "/brawl/")

    def reasons(says=None):
        f = box.data / "brawl-run" / "state"
        f.parent.mkdir(parents=True, exist_ok=True)
        if says:
            word, _, why = says.partition(" ")
            f.write_text(f"{word} {int(box.ctx().now()) - 400} {why}")
        out = {}
        watchdog.check_brawl(box.ctx(), out)
        return out
    assert "doesn't say what it is doing" in reasons()["brawl:start"]
    assert not any(reasons("asleep").values())
    assert "starting for 6 min" in reasons("starting")["brawl:start"]
    assert "the map isn't installed" in reasons("broken the map isn't installed")["brawl:start"]
    assert "RCON" in reasons("running")["brawl:rcon"]
    box.rcon_down.clear()
    assert not any(reasons("running").values())


def test_a_killed_sleeper_reaches_the_owner_although_the_players_woke_it_again_at_once(box):
    box.env["BRAWL_LIVE"] = "1"
    run = box.data / "brawl-run"
    run.mkdir()
    (run / "state").write_text(f"running {int(box.clock)} \n")
    box.tick()
    box.tick()
    before = len(box.dms)
    (run / "crashed").write_text(f"{int(box.clock)} it ended unexpectedly (code 255)\n")
    (run / "state").write_text(f"running {int(box.clock) + 60} \n")
    for _ in range(11):
        box.backup()
        box.tick()
    told = [m for m in box.dms[before:] if "unexpectedly" in m]
    assert len(told) == 1 and "the Brawl server: it ended unexpectedly (code 255)" in told[0], box.dms


def test_containers_that_cant_look_up_names_are_told_with_the_cure(box):
    """12-31: the homelab started without its network, Docker gave every container a DNS server nobody reaches, and that stayed
    so when the network was back. The bot is one of them: the message goes from the homelab itself (Ctx.send), not through it."""
    box.nameless = set(watchdog.ONLINE)
    assert box.tick() == []                          # one bad check is not news
    msg, = box.tick()
    assert "can't look up names" in msg and "restart the containers" in msg and "bot" in msg
    assert len(box.dms) == 1
    box.nameless.clear()
    box.tick()
    assert box.tick() == ["recovered: net:names"]


def test_one_container_is_named_and_a_sleeping_or_shut_or_booting_one_is_left_alone(box):
    box.nameless = {"plots", "gateway"}              # plots: not opened yet (PLOTS_LIVE)
    box.started["gateway"] = box.clock
    assert box.tick(1) == [] and box.load_reason("net:names") is None
    box.tick()
    msg, = box.tick()
    assert "gateway" in msg and "plots" not in msg


def test_no_names_on_the_homelab_itself_is_not_the_containers_fault(box):
    box.nameless, box.host_nameless = set(watchdog.ONLINE), True
    box.tick()
    msg, = box.tick()
    assert "the homelab itself" in msg and "restart the containers" not in msg


def test_the_message_needs_no_container(monkeypatch):
    """Ctx.send as it really is: from this process straight to Discord, no docker in between."""
    asked = []

    class Answer:
        def read(self):
            return b'{"id": "5"}'
    monkeypatch.setattr(watchdog, "read_env", lambda: {"DISCORD_BOT_TOKEN": "x", "DISCORD_OWNER_ID": "1"})
    monkeypatch.setattr(watchdog.urllib.request, "urlopen", lambda r, timeout: asked.append(r.full_url) or Answer())
    monkeypatch.setattr(watchdog.subprocess, "run", lambda *a, **k: pytest.fail("a command for a message"))
    assert watchdog.real_ctx().send("hello")
    assert [u.split("/")[2] for u in asked] == ["discord.com"] * 2
