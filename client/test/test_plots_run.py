"""plots/run.sh, the plot server's waiting script (docs/PLOTWORLD-PLAN.md § 4), with a stand-in for Minecraft: a small script
that is "up" after a moment and runs until it is told to stop. The script itself, tar and the signals are real."""
from __future__ import annotations

import gzip
import hashlib
import io
import json
import os
import re
import signal
import socket
import subprocess
import sys
import tarfile
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

import pytest

SMP = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(SMP / "tools"))
import plots_backup  # noqa: E402

FAKE_SERVER = """#!/bin/bash
# "Minecraft": up after $BOOT seconds, writes the time into the world, stops on TERM or when the file `stop` appears
cd "$BOX"; echo "$$ $(date +%s.%N)" >> starts; echo "${MODRINTH_PROJECTS-none}" > asked; echo "${OPS-none}" > ops; cat /proc/$$/oom_score_adj > points; ls plugins-seen >/dev/null 2>&1
[[ -e crash-early ]] && exit 1
[[ -e hang ]] && { trap 'exit 1' TERM; while :; do sleep 0.1; done; }
trap 'echo saved > data/plots/saved; rm -f up; echo stopped >> stops; exit 0' TERM
sleep "${BOOT:-0.3}"; touch up
while [[ ! -e stop ]]; do sleep 0.05; done
rm -f stop up; echo saved > data/plots/saved; echo stopped >> stops
[[ -e crash ]] && { rm crash; exit 134; }
exit 0
"""


class Box:
    def __init__(self, d: Path):
        self.d = d
        for p in ("wake", "state", "data/plots/region", "data/plugins/SmpPolish", "data/logs", "data/plugins/FastAsyncWorldEdit/history", "backups", "bin"):
            (d / p).mkdir(parents=True)
        self.tool("server", FAKE_SERVER)
        self.tool("mc-monitor", '#!/bin/bash\n[[ -e "$BOX/up" ]]\n')
        self.tool("rcon-cli", '#!/bin/bash\necho "$@" >> "$BOX/rcon"\n')
        (d / "fawe.jar").write_bytes(b"the pinned plugin")
        (d / "data/plots/level.dat").write_bytes(gzip.compress(os.urandom(400)))
        (d / "data/plots/region/r.0.0.mca").write_bytes(b"\1" * 12288)
        (d / "data/plugins/SmpPolish/plots.json").write_text('{"plots": [{"x": 0}]}')
        (d / "data/plugins/FastAsyncWorldEdit-old.jar").write_bytes(b"an older one")
        (d / "data/plugins/FastAsyncWorldEdit/history/1.bd").write_bytes(b"undo")
        (d / "data/logs/latest.log").write_text("addresses")
        self.env = dict(os.environ, BOX=str(d), PATH=f"{d / 'bin'}:{os.environ['PATH']}", PLOTS_WAKE=str(d / "wake/plots"),
                        PLOTS_STATE=str(d / "state/state"), PLOTS_DATA=str(d / "data"), PLOTS_BACKUPS=str(d / "backups"),
                        PLOTS_START=str(d / "bin/server"), PLOTS_FAWE=str(d / "fawe.jar"),
                        FAWE_SHA512=hashlib.sha512(b"the pinned plugin").hexdigest(), PLOTS_START_SECONDS="4", PLOTS_REST_SECONDS="5",
                        PLOTS_MEMINFO=str(d / "meminfo"), PLOTS_FULL_SECONDS="3")
        self.free(6000)
        self.p = None

    def free(self, mb):
        """What the computer has left, as Linux says it (MemFree is something else, and always small)."""
        (self.d / "meminfo").write_text(f"MemTotal:       32000000 kB\nMemFree:          300000 kB\nMemAvailable:   {mb * 1024} kB\n")

    def tool(self, name, text):
        f = self.d / "bin" / name
        f.write_text(text)
        f.chmod(0o755)

    def run(self, **env):
        self.log = open(self.d / "log", "w")
        self.p = subprocess.Popen(["/bin/bash", str(SMP / "plots" / "run.sh")], env=dict(self.env, **env), stdout=self.log,
                                  stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, start_new_session=True)
        self.until("asleep")
        return self

    def ring(self):
        (self.d / "wake/plots").touch()

    def state(self) -> str:
        try:
            return (self.d / "state/state").read_text()
        except OSError:
            return ""

    def until(self, word, timeout=15):
        end = time.time() + timeout
        while time.time() < end:
            if self.state().split(" ")[0] == word:
                return self.state()
            time.sleep(0.02)
        raise AssertionError(f"never {word}: {self.state()!r}\n{(self.d / 'log').read_text()}")

    def starts(self) -> int:
        f = self.d / "starts"
        return len(f.read_text().splitlines()) if f.exists() else 0

    def backups(self) -> list[Path]:
        return sorted((self.d / "backups").glob("*"))

    def kill(self):
        if self.p and self.p.poll() is None:
            os.killpg(self.p.pid, signal.SIGKILL)
            self.p.wait()


@pytest.fixture
def box(tmp_path):
    b = Box(tmp_path)
    yield b
    b.kill()


def test_asleep_until_somebody_rings_and_asleep_again_after(box):
    box.run()
    time.sleep(2)
    assert box.starts() == 0, "nothing starts by itself"
    box.ring()
    box.until("running")
    assert box.starts() == 1 and not (box.d / "state/crashed").exists()
    assert not list((box.d / "data/plugins").glob("FastAsync*.jar")), "an old copy of FAWE is gone before the start"
    (box.d / "stop").touch()                                 # ten minutes empty: it stops by itself
    box.until("asleep")
    time.sleep(2)
    assert box.starts() == 1
    f, = box.backups()
    assert "1 plot(s), 1 region file(s)" in plots_backup.check(str(f))
    names = tarfile.open(f).getnames()
    assert "./plots/saved" in names, "packed after the server had saved and stopped"
    assert not [n for n in names if n.endswith(".jar") or "logs" in n or "history" in n], names


def test_ringing_while_it_is_up_starts_nothing_later(box):
    box.run()
    box.ring()
    box.until("running")
    for _ in range(4):
        box.ring()                                           # friends who join a server that is already up
        time.sleep(0.6)
    time.sleep(1.2)
    (box.d / "stop").touch()
    box.until("asleep")
    time.sleep(2)
    assert box.starts() == 1


def test_a_join_in_the_second_it_stops(box):
    """The waiting page rings every two seconds until it is in: whenever that starts, the server comes up again."""
    box.run()
    box.ring()
    for i, wait in enumerate((0.0, 0.05, 0.3, 0.7, 1.1)):
        box.until("running")
        (box.d / "stop").touch()
        time.sleep(wait)
        end = time.time() + 12
        while time.time() < end and box.starts() < i + 2:
            box.ring()
            time.sleep(0.5)
        assert box.starts() == i + 2, (wait, box.state())


def test_many_rounds_leave_nothing_behind(box):
    box.run(BOOT="0.05")
    for i in range(20):
        box.ring()
        box.until("running")
        (box.d / "stop").touch()
        box.until("asleep")
        assert box.starts() == i + 1
        f = max(box.backups())                               # names are per second: make room for the next one
        f.rename(f.with_name(f"plots-20260101-0000{i:02d}.tar.gz"))
    left = box.backups()
    assert len(left) in (14, 15) and all(p.name.endswith(".tar.gz") for p in left), left
    assert left[-1].name == "plots-20260101-000019.tar.gz", "the newest ones stay"
    kids = subprocess.run(["pgrep", "-g", str(box.p.pid)], capture_output=True, text=True).stdout.split()
    assert len(kids) <= 2, "the script and its nap"


def test_a_crash_wakes_again_on_the_next_ring(box):
    box.run()
    (box.d / "crash").touch()
    box.ring()
    box.until("running")
    (box.d / "stop").touch()
    box.until("asleep")
    assert len(box.backups()) == 1
    box.ring()
    box.until("running")


def test_a_server_that_never_comes_up_is_given_up_after_three_tries(box):
    box.run()
    (box.d / "crash-early").touch()
    end = time.time() + 20
    while time.time() < end and not box.state().startswith("broken"):
        box.ring()                                           # the waiting page keeps asking
        time.sleep(0.3)
    assert "three starts in a row failed" in box.state()
    assert box.starts() == 3 and box.backups() == []
    for _ in range(5):
        box.ring()
        time.sleep(0.3)
    assert box.starts() == 3, "it rests"
    (box.d / "crash-early").unlink()
    box.until("asleep")
    box.ring()
    box.until("running")


def test_a_start_that_hangs_is_stopped(box):
    box.run()
    (box.d / "hang").touch()
    box.ring()
    box.until("starting")
    box.until("asleep", 12)
    assert box.starts() == 1 and box.backups() == []


@pytest.mark.parametrize("what", ["another file", "no file"])
def test_only_the_pinned_worldedit_ever_starts(box, what):
    box.run()
    if what == "no file":
        (box.d / "fawe.jar").unlink()
    else:
        (box.d / "fawe.jar").write_bytes(b"something else")
    box.ring()
    assert "FastAsyncWorldEdit" in box.until("broken")
    time.sleep(1)
    assert box.starts() == 0


def test_the_signal_is_a_time_and_nothing_else(box):
    """Whatever the gateway writes there, names or links there, the server only ever starts, the same way as always."""
    box.run()
    wake = box.d / "wake/plots"
    marker = box.d / "pwned"
    wake.write_text(f'$(touch {marker}); `touch {marker}`; stop\n-rf /\n')
    box.until("running")
    assert not marker.exists()
    text = (SMP / "plots" / "run.sh").read_text()
    uses = [l for l in text.splitlines() if "$WAKE" in l and not l.lstrip().startswith("#")]
    assert [u.split("  #")[0].strip() for u in uses] == [
        'signal() { stat -c %.9Y -- "$WAKE" 2>/dev/null || echo 0; }',
        'python3 -I "${BASH_SOURCE[0]%/*}/bell.py" serve "$BELL_PORT" "$WAKE" "$STATE" & bell=$!',     # test_plots.py: what the bell does with it
        '( set -C; : > "$WAKE" ) 2>/dev/null'], "its time is read, its content never"
    assert "eval" not in text and "source " not in text and "docker " not in re.sub(r"#.*|\"[^\"]*\"|\([^)]*\)", "", text)
    (box.d / "stop").touch()
    box.until("asleep")
    wake.unlink()
    wake.symlink_to("/etc/passwd")                           # the link's own time, never the target's content
    box.until("running")


def test_a_backup_waits_for_whoever_wants_to_play(box):
    box.tool("tar", '#!/bin/bash\n[[ -e "$BOX/slow" ]] && { touch "$BOX/packing"; exec sleep 30; }\nexec /usr/bin/tar "$@"\n')
    box.run()
    (box.d / "slow").touch()
    box.ring()
    box.until("running")
    (box.d / "stop").touch()
    box.until("backup")
    while not (box.d / "packing").exists():
        time.sleep(0.02)
    t = time.time()
    box.ring()
    box.until("running", 5)
    assert time.time() - t < 4 and box.starts() == 2
    assert box.backups() == [], "no half a backup"
    (box.d / "slow").unlink()
    (box.d / "stop").touch()
    assert box.until("asleep").split(" ", 2)[2].strip() == ""
    assert len(box.backups()) == 1


def test_a_backup_that_fails_is_said(box):
    box.tool("tar", "#!/bin/bash\nexit 2\n")
    box.run()
    box.ring()
    box.until("running")
    (box.d / "stop").touch()
    assert "the last backup failed" in box.until("asleep")
    assert box.backups() == []


def test_a_long_evening_gets_a_backup_while_it_runs(box):
    box.run(PLOTS_LIVE_BACKUP_SECONDS="1")
    box.ring()
    box.until("running")
    end = time.time() + 10
    while time.time() < end and not [b for b in box.backups() if b.name.endswith(".gz")]:
        time.sleep(0.1)
    f = box.backups()[0]
    assert plots_backup.check(str(f))
    time.sleep(0.3)
    lines = (box.d / "rcon").read_text().splitlines()
    assert lines[:3] == ["save-off", "save-all flush", "save-on"]
    assert box.state().startswith("running")


def test_compose_stop_saves_the_world(box):
    box.run()
    box.ring()
    box.until("running")
    box.p.send_signal(signal.SIGTERM)
    assert box.p.wait(10) == 0
    assert (box.d / "stops").exists() and (box.d / "data/plots/saved").exists()


def test_compose_stop_while_asleep_is_quick(box):
    box.run()
    t = time.time()
    box.p.send_signal(signal.SIGTERM)
    assert box.p.wait(5) == 0 and time.time() - t < 2


# ---------------------------------------------------------------- tools/plots_backup.py
def pack(files: dict) -> bytes:
    out = io.BytesIO()
    with tarfile.open(fileobj=out, mode="w:gz") as t:
        for name, data in files.items():
            i = tarfile.TarInfo(name)
            i.size = len(data)
            t.addfile(i, io.BytesIO(data))
    return out.getvalue()


GOOD = {"./plugins/SmpPolish/plots.json": json.dumps({"plots": [1, 2]}).encode(), "./plots/level.dat": gzip.compress(os.urandom(300)),
        "./plots/dimensions/minecraft/overworld/region/r.0.0.mca": b"\0" * 8192}


def test_the_backup_check(tmp_path):
    f = tmp_path / "plots-1.tar.gz"
    f.write_bytes(pack(GOOD))
    assert "2 plot(s), 1 region file(s)" in plots_backup.check(str(f))
    bad = {"cut off": pack(GOOD)[:-60], "no list": pack({k: v for k, v in GOOD.items() if "json" not in k}),
           "half a list": pack({**GOOD, "./plugins/SmpPolish/plots.json": b'{"plots": ['}),
           "no level": pack({k: v for k, v in GOOD.items() if "level" not in k}),
           "half a region": pack({**GOOD, "./plots/dimensions/minecraft/overworld/region/r.0.0.mca": b"\0" * 100}),
           "a path out of it": pack({**GOOD, "../x": b"1"}), "not an archive": b"hello"}
    for what, data in bad.items():
        f.write_bytes(data)
        with pytest.raises(ValueError):
            print(what, plots_backup.check(str(f)))


# ---------------------------------------------------------------- the same script for Brawl (SLEEPER=brawl)
def brawl_box(d: Path, map_there=True) -> Box:
    b = Box(d)
    if map_there:
        (d / "data/brawl-map/region").mkdir(parents=True)
        (d / "data/brawl-map/.smp-arena").touch()
        (d / "data/brawl-map/region/r.0.0.mca").write_text("the map")
    b.env.pop("FAWE_SHA512")
    b.env.pop("PLOTS_FAWE")
    b.env["SLEEPER"] = "brawl"
    return b


def test_brawl_starts_when_wanted_and_packs_no_world(tmp_path):
    b = brawl_box(tmp_path).run()
    try:
        time.sleep(1.5)
        assert b.starts() == 0, "nobody rang"
        b.ring()
        b.until("running")
        (tmp_path / "stop").touch()
        b.until("asleep")
        pack, = (tmp_path / "backups").iterdir()
        names = tarfile.open(pack).getnames()
        assert b.starts() == 1 and pack.name.startswith("brawl-") and "./plugins/SmpPolish/plots.json" in names, "wins and settings"
        assert not [n for n in names if n.startswith("./brawl")], "every start takes a clean map: no world to pack"
        assert (tmp_path / "data/plugins/FastAsyncWorldEdit-old.jar").exists(), "the plots' business"
        b.ring()
        b.until("running")
        assert b.starts() == 2
    finally:
        os.killpg(b.p.pid, signal.SIGTERM)
        b.p.wait(15)


@pytest.mark.parametrize("end", ["stop", "kill"])
def test_every_brawl_start_has_a_clean_map(tmp_path, end):
    """Whatever got written into the world, by a stop without our plugin for one: it must not be there next time."""
    b = brawl_box(tmp_path).run()
    world, clean = tmp_path / "data/brawl", tmp_path / "data/brawl-map"
    try:
        b.ring()
        b.until("running")
        assert (world / "region/r.0.0.mca").read_text() == "the map"
        (world / "region/r.0.0.mca").write_text("a hole in the bridge")
        (world / "region/r.9.9.mca").write_text("new")
        if end == "stop":
            (tmp_path / "stop").touch()
        else:
            os.kill(int((tmp_path / "starts").read_text().split()[0]), signal.SIGKILL)
            (tmp_path / "up").unlink()
        b.until("asleep")
        b.ring()
        b.until("running")
        assert sorted(f.name for f in (world / "region").iterdir()) == ["r.0.0.mca"] == [f.name for f in (clean / "region").iterdir()]
        assert (world / "region/r.0.0.mca").read_text() == (clean / "region/r.0.0.mca").read_text() == "the map"
        assert (tmp_path / "data/plugins/SmpPolish/plots.json").exists(), "the plugins' data (the wins) is no part of the map"
    finally:
        b.kill()


def test_half_a_copy_of_the_map_never_starts(tmp_path):
    b = brawl_box(tmp_path)
    b.tool("cp", '#!/bin/bash\n[[ -e "$BOX/full-disk" ]] || exec /usr/bin/cp "$@"\nmkdir -p "${@: -1}"; exit 1\n')
    (tmp_path / "full-disk").touch()
    b.run()
    try:
        b.ring()
        end = time.time() + 10
        while time.time() < end and "could not copy" not in (tmp_path / "log").read_text():
            time.sleep(0.05)
        assert "could not copy" in (tmp_path / "log").read_text()
        assert b.starts() == 0
        (tmp_path / "full-disk").unlink()
        b.until("asleep")
        b.ring()
        b.until("running")
        assert (tmp_path / "data/brawl/region/r.0.0.mca").read_text() == "the map"
    finally:
        b.kill()


def test_brawl_never_starts_without_its_map(tmp_path):
    """A start would make up a fresh world instead."""
    b = brawl_box(tmp_path, map_there=False).run()
    try:
        b.ring()
        assert "brawl-install" in b.until("broken")
        assert b.starts() == 0
    finally:
        os.killpg(b.p.pid, signal.SIGKILL)
        b.p.wait(15)


# ---------------------------------------------------------------- too little memory: nobody else's server may die for it
@pytest.mark.parametrize("name", ["plots", "brawl"])
def test_no_start_while_the_computer_is_full_and_one_by_itself_once_there_is_room(tmp_path, name):
    b = Box(tmp_path) if name == "plots" else brawl_box(tmp_path)
    b.free(2400)
    b.run()
    try:
        for _ in range(4):                                   # the waiting page rings every two seconds: more often than "broken" needs
            b.ring()
            assert re.fullmatch(r"full \d+ 2400 MB free, a start needs 2500\n?", b.until("full"))
            time.sleep(1.3)
        assert b.starts() == 0 and b.state().startswith("full")
        b.free(2600)
        b.ring()
        b.until("running")
        assert b.starts() == 1
    finally:
        b.kill()


def test_full_is_forgotten_when_nobody_waits_any_more(box):
    box.free(100)
    box.run()
    box.ring()
    box.until("full")
    box.until("asleep", timeout=8)
    assert box.starts() == 0


def test_a_computer_that_doesnt_say_how_much_is_left_starts_as_before(box):
    (box.d / "meminfo").unlink()
    box.run()
    box.ring()
    box.until("running")


# ---------------------------------------------------------------- a server that was killed is not a server that stopped
def test_a_killed_server_is_said_and_its_backup_pushes_no_good_one_out(box):
    good = [box.d / "backups" / f"plots-20260101-0000{i:02}.tar.gz" for i in range(14)]
    for f in good:
        f.write_bytes(b"good")
    box.run()
    for _ in range(4):
        box.ring()
        box.until("running")
        os.kill(int((box.d / "starts").read_text().splitlines()[-1].split()[0]), signal.SIGKILL)
        (box.d / "up").unlink()
        box.until("asleep")
        assert re.fullmatch(r"\d+ it ended unexpectedly \(code 137\)\n", (box.d / "state/crashed").read_text())
        time.sleep(1.1)                                      # names are per second
    assert all(f.exists() for f in good), "the fourteen good ones stay"
    bad = [f for f in box.backups() if f not in good]
    assert len(bad) == 3 and all(f.name.startswith("crashed-plots-") for f in bad), bad
    box.ring()
    box.until("running")
    (box.d / "stop").touch()
    box.until("asleep")
    assert [f.name for f in box.backups() if f.name.startswith("plots-") and f not in good]


def test_a_killed_brawl_is_said_too(tmp_path):
    b = brawl_box(tmp_path).run()
    try:
        b.ring()
        b.until("running")
        os.kill(int((b.d / "starts").read_text().split()[0]), signal.SIGKILL)
        b.ring()                                             # the players' pages reconnect at once
        b.until("asleep")
        b.ring()
        b.until("running")
        assert b.starts() == 2 and "ended unexpectedly (code 137)" in (b.d / "state/crashed").read_text(), "still said while it is up again"
        t = (b.d / "state/crashed").read_text()
        (b.d / "stop").touch()
        b.until("asleep")
        assert (b.d / "state/crashed").read_text() == t, "a clean stop afterwards doesn't hide it: the watchdog looks every five minutes"
    finally:
        b.kill()


def test_only_the_server_goes_first_when_memory_runs_out_never_the_waiting_script(box):
    """A tiny shell with 500 points would be ended before the season's server, and free nothing."""
    before = Path("/proc/self/oom_score_adj").read_text().strip()
    box.run()
    box.ring()
    box.until("running")
    assert (box.d / "points").read_text().strip() == "500"
    assert Path(f"/proc/{box.p.pid}/oom_score_adj").read_text().strip() == before


PINNED = "tab-was-taken:HlsRTW5F\nplaceholderapi:pIvQcXW8\n"


@pytest.mark.parametrize("there, asked", [
    ("both", "none"),                                       # everything in place: Modrinth isn't asked, so it can't stop the start
    ("one is gone", PINNED), ("one is empty", PINNED), ("another version", PINNED), ("no list", PINNED), ("half a list", PINNED)])
def test_a_start_needs_no_internet_when_the_plugins_are_there(box, there, asked):
    """12-31: Modrinth couldn't be looked up and the plots failed three starts, with every file already on the disk."""
    plugins = box.d / "data/plugins"
    (plugins / "TAB v6.2.1.jar").write_bytes(b"tab")
    (plugins / "PlaceholderAPI-2.12.3.jar").write_bytes(b"papi")
    projects = ["tab-was-taken:HlsRTW5F", "placeholderapi:pIvQcXW8"]
    if there == "one is gone":
        (plugins / "TAB v6.2.1.jar").unlink()
    if there == "one is empty":
        (plugins / "TAB v6.2.1.jar").write_bytes(b"")
    if there == "another version":
        projects[0] = "tab-was-taken:older"
    text = json.dumps({"files": ["plugins/TAB v6.2.1.jar", "plugins/PlaceholderAPI-2.12.3.jar"], "projects": projects})
    if there != "no list":
        (box.d / "data/.modrinth-manifest.json").write_text(text[:60] if there == "half a list" else text)
    box.run(MODRINTH_PROJECTS=PINNED)
    box.ring()
    box.until("running")
    assert (box.d / "asked").read_text().strip() == asked.strip()


@pytest.mark.parametrize("known, asked", [("both", "none"), ("one", "Anna, Ben"), ("no file", "Anna, Ben")])
def test_operators_already_on_the_list_are_not_looked_up_again(box, known, asked):
    """The image asks Mojang about every name in OPS at every start, and without an answer it gives the start up as well."""
    if known != "no file":
        (box.d / "data/ops.json").write_text(json.dumps([{"uuid": "1-2", "name": n, "level": 4} for n in ("anna", "Ben")[:2 if known == "both" else 1]]))
    box.run(OPS="Anna, Ben")
    box.ring()
    box.until("running")
    assert (box.d / "ops").read_text().strip() == asked


# ---------------------------------------------------------------- the bell (plots/bell.py): how the gateway reaches it, from any computer
SECRET = "s" * 40


def port() -> int:
    with socket.socket() as k:
        k.bind(("127.0.0.1", 0))
        return k.getsockname()[1]


def call(n, method="POST", path="/wake", secret=SECRET):
    q = urllib.request.Request(f"http://127.0.0.1:{n}{path}", method=method, headers={"X-SMP-Secret": secret})
    end = time.time() + 5
    while True:
        try:
            with urllib.request.urlopen(q, timeout=3) as a:
                return a.read().decode().split(" ")[0]
        except urllib.error.HTTPError as e:
            return e.code
        except OSError:                                      # not hung up yet
            assert time.time() < end
            time.sleep(0.05)


def test_the_bell_wakes_it_and_tells_what_it_is_doing(box):
    n = port()
    box.run(SMP_BOT_SECRET=SECRET, PLOTS_BELL_PORT=str(n))
    assert call(n, "GET", "/state") == "asleep" and call(n, secret="wrong") == 403
    time.sleep(1.5)
    assert box.starts() == 0, "asked and refused: nobody woke it"
    both = [threading.Thread(target=call, args=(n,)) for _ in range(2)]
    [t.start() for t in both], [t.join() for t in both]
    box.until("running")
    assert call(n) == "running" and call(n, "GET", "/state") == "running"
    time.sleep(1.5)                                          # (who rings in the very last second of a stop does want another start)
    (box.d / "stop").touch()
    box.until("asleep")
    time.sleep(1.5)
    assert box.starts() == 1 and len(box.backups()) == 1, "two at once are one start, and who rang while it was up wants no second one"
    call(n)
    box.until("running")
    assert box.starts() == 2
    asked = subprocess.run([sys.executable, str(SMP / "plots/bell.py"), "state", str(n)], env=dict(os.environ, SMP_BOT_SECRET=SECRET), capture_output=True, text=True)
    assert asked.stdout.startswith("running ")


def test_a_bell_that_falls_down_is_hung_up_again_and_goes_with_its_server(box):
    n = port()
    box.run(SMP_BOT_SECRET=SECRET, PLOTS_BELL_PORT=str(n))
    call(n, "GET", "/state")
    mine = lambda: [int(p) for p in subprocess.run(["pgrep", "-f", f"bell.py serve {n} "], capture_output=True, text=True).stdout.split()]
    first, = mine()
    os.kill(first, signal.SIGKILL)
    time.sleep(1.5)
    assert call(n, "GET", "/state") == "asleep" and mine() != [first]
    call(n)
    box.until("running")
    os.kill(mine()[0], signal.SIGKILL)
    time.sleep(1.5)
    assert call(n, "GET", "/state") == "running", "also while it plays"
    box.p.terminate()
    assert box.p.wait(15) == 0 and not mine() and box.state().startswith("asleep"), "the file outlives the container: it never says running about nothing"


def test_without_a_secret_there_is_no_bell(box):
    n = port()
    box.run(SMP_BOT_SECRET="", PLOTS_BELL_PORT=str(n))
    time.sleep(1.2)
    with pytest.raises(OSError):
        socket.create_connection(("127.0.0.1", n), 1)
    assert "nobody can wake this server" in (box.d / "log").read_text()


@pytest.mark.parametrize("name", ["plots", "brawl"])
def test_it_never_sleeps_on_a_folder_that_moved_away(tmp_path, name):
    b = Box(tmp_path) if name == "plots" else brawl_box(tmp_path)
    (tmp_path / "data/MOVED-AWAY").write_text("2027-01-01 to the second computer\n")
    r = subprocess.run(["bash", str(SMP / "plots/run.sh")], env=b.env, capture_output=True, text=True, timeout=10)
    assert r.returncode == 78 and "NOT STARTING" in r.stderr and not b.state() and b.starts() == 0


# ---------------------------------------------------------------- staying awake (PLOTS_AWAKE / BRAWL_AWAKE in .env)
def awake(d: Path, name="plots", players=0, **env) -> Box:
    b = Box(d) if name == "plots" else brawl_box(d)
    (d / "players").write_text(str(players))
    b.tool("rcon-cli", '#!/bin/bash\necho "$@" >> "$BOX/rcon"\n[[ "$1" == "$(cat "$BOX/refuses" 2>/dev/null)" ]] && exit 1\n'
                       'case "$1" in list) echo "There are $(cat "$BOX/players") of a max of 10 players online:";; stop) touch "$BOX/stop";; esac\n')
    b.tool("getent", '#!/bin/bash\n[[ -e "$BOX/host-$2" ]]\n')
    b.tool("mc-monitor", '#!/bin/bash\n[[ "$3" == localhost ]] && { [[ -e "$BOX/up" ]]; exit; }\necho "$3" >> "$BOX/asked-for"; [[ "$(cat "$BOX/host-$3")" == up ]]\n')
    quick = dict(SLEEPER_AWAKE="1", SLEEPER_FIRST_SECONDS="0", SLEEPER_LOOK_SECONDS="0", SLEEPER_NIGHT_UP_SECONDS="999999")
    b.env.update({**quick, **env})
    return b


@pytest.mark.parametrize("name", ["plots", "brawl"])
def test_awake_it_starts_by_itself_and_comes_back_after_a_crash(tmp_path, name):
    b = awake(tmp_path, name).run()
    try:
        assert b.until("starting").split(" ", 2)[2].strip() == "by itself"
        b.until("running")
        os.kill(int((b.d / "starts").read_text().split()[0]), signal.SIGKILL)
        (b.d / "up").unlink()
        b.until("starting"), b.until("running")
        assert b.starts() == 2 and "ended unexpectedly" in (b.d / "state/crashed").read_text(), "nobody rang, and the watchdog still hears of it"
        assert not (b.d / "rcon").exists(), "no reason to ask it anything"
    finally:
        b.kill()


def test_off_is_todays_behaviour(tmp_path):
    b = awake(tmp_path, SLEEPER_AWAKE="0").run()
    try:
        time.sleep(2.5)
        assert b.starts() == 0 and b.state().split(" ", 2)[2].strip() == ""
    finally:
        b.kill()


def test_awake_the_servers_that_never_sleep_come_first(tmp_path):
    b = awake(tmp_path, "brawl", PLOTS_AWAKE="1")
    for s in ("race", "fps", "plots"):
        (tmp_path / f"host-{s}").write_text("starting")
    b.run()
    try:
        time.sleep(1.5)
        for s in ("race", "fps"):
            (tmp_path / f"host-{s}").write_text("up")
        time.sleep(1.5)
        assert b.starts() == 0, "the plots are still starting, and they go before Brawl"
        (tmp_path / "host-plots").write_text("up")
        b.until("running")
        assert "kitpvp" not in (tmp_path / "asked-for").read_text(), "not on this network: nobody to wait for"
    finally:
        b.kill()


def test_awake_it_never_waits_for_ever_and_a_player_goes_before_the_others(tmp_path):
    b = awake(tmp_path, SLEEPER_AFTER_SECONDS="3")
    (tmp_path / "host-race").write_text("broken")
    b.run()
    try:
        b.until("running")
        assert time.time() - float((tmp_path / "starts").read_text().split()[1]) < 3
        b.kill()
        (tmp_path / "up").unlink(missing_ok=True)
        b.env["SLEEPER_AFTER_SECONDS"] = "99"
        b.run()
        b.ring()
        b.until("running", 5)
    finally:
        b.kill()


def test_awake_it_makes_room_when_memory_gets_short_and_comes_back(tmp_path):
    b = awake(tmp_path, players=2).run()
    try:
        b.until("running")
        b.free(1000)
        time.sleep(7)
        assert b.state().startswith("running") and b.starts() == 1, "never while somebody is on"
        (tmp_path / "players").write_text("0")
        assert "making room" in b.until("stopping")
        assert re.fullmatch(r"full \d+ 1000 MB free, staying awake needs 4000\n", b.until("full"))
        b.free(3900)
        time.sleep(4)
        assert b.starts() == 1, "its own 1.5 GB came free: that alone must not bring it back, or it would go up and down"
        b.ring()
        b.until("running")
        assert b.starts() == 2, "but whoever wants to play gets it, as ever"
        (tmp_path / "stop").touch()
        b.until("full")
        b.free(4100)
        b.until("running")
    finally:
        b.kill()


@pytest.mark.parametrize("name", ["plots", "brawl"])
def test_awake_it_starts_anew_at_night_when_nobody_is_on(tmp_path, name):
    hour = (time.gmtime(time.time() - 1200).tm_hour) % 24
    b = awake(tmp_path, name, players=1, SLEEPER_NIGHT_UP_SECONDS="0", SLEEPER_NIGHT_HOUR=str(hour), SLEEPER_NIGHT_LOOKS="2").run()
    try:
        b.until("running")
        time.sleep(4)
        assert b.starts() == 1, "somebody is on"
        (tmp_path / "players").write_text("0")
        b.until("stopping")
        b.env["SLEEPER_NIGHT_UP_SECONDS"] = "999999"
        b.until("starting")
        f = b.backups()[0]
        assert f.name.startswith(name + "-") and f.name.endswith(".gz"), "with the cleanest backup there is"
        b.until("running")
        assert not (tmp_path / "state/crashed").exists()
    finally:
        b.kill()


@pytest.mark.parametrize("hour,up", [(3, 0), (20, 0), (0, 999999)])
def test_awake_only_at_night_and_only_once(tmp_path, hour, up):
    """(hour: this many hours after now the night begins; 20 = it began four hours ago and is over)"""
    night = (time.gmtime().tm_hour + hour) % 24
    b = awake(tmp_path, SLEEPER_NIGHT_UP_SECONDS=str(up), SLEEPER_NIGHT_HOUR=str(night), SLEEPER_NIGHT_LOOKS="1").run()
    try:
        b.until("running")
        time.sleep(3)
        assert b.starts() == 1 and b.state().startswith("running")
    finally:
        b.kill()


@pytest.mark.parametrize("name", ["plots", "brawl"])
def test_awake_it_packs_once_a_day_without_a_stop(tmp_path, name):
    b = awake(tmp_path, name, players=1, SLEEPER_DAY_SECONDS="3", SLEEPER_DAY_LATE_SECONDS="999").run()
    try:
        b.until("running")
        time.sleep(5)
        assert not b.backups(), "somebody is on: perhaps in the middle of a big edit, it can wait"
        (tmp_path / "players").write_text("0")
        end = time.time() + 8
        while time.time() < end and not [f for f in b.backups() if f.name.endswith(".gz")]:
            time.sleep(0.1)
        time.sleep(0.5)
        f = b.backups()[0]
        assert f.name.startswith(name + "-") and b.starts() == 1 and b.state().startswith("running")
        asked = [l for l in (tmp_path / "rcon").read_text().splitlines() if l != "list"]
        assert asked[:3] == (["save-off", "save-all flush", "save-on"] if name == "plots" else []), "Brawl's world is never saved"
    finally:
        b.kill()


def test_awake_with_players_round_the_clock_it_is_packed_all_the_same(tmp_path):
    b = awake(tmp_path, players=3, SLEEPER_DAY_SECONDS="1", SLEEPER_DAY_LATE_SECONDS="2").run()
    try:
        b.until("running")
        time.sleep(6)
        assert [f for f in b.backups() if f.name.endswith(".gz")] and b.starts() == 1
    finally:
        b.kill()


@pytest.mark.parametrize("broken", ["tar", "save-all", "save-on"])
def test_saving_goes_on_after_a_backup_that_fails(tmp_path, broken):
    b = awake(tmp_path, SLEEPER_DAY_SECONDS="1")
    if broken == "tar":
        b.tool("tar", "#!/bin/bash\nexit 2\n")
    else:
        (tmp_path / "refuses").write_text(broken)
    b.run()
    try:
        b.until("running")
        end = time.time() + 15
        while "backup" not in b.state() and time.time() < end:
            time.sleep(0.1)
        assert b.state().startswith("running") and ("saving is still off" if broken == "save-on" else "the last backup failed") in b.state()
        asked = (tmp_path / "rcon").read_text().splitlines()
        assert asked.count("save-on") == (5 if broken == "save-on" else 1) and asked.count("save-off") == 1, "the next try is an hour away"
    finally:
        b.kill()


def test_a_stop_in_the_middle_of_a_live_backup_switches_saving_on_again(tmp_path):
    b = awake(tmp_path, SLEEPER_DAY_SECONDS="1")
    b.tool("tar", '#!/bin/bash\ntouch "$BOX/packing"; exec sleep 30\n')
    b.run()
    try:
        b.until("running")
        end = time.time() + 10
        while not (tmp_path / "packing").exists() and time.time() < end:
            time.sleep(0.05)
        b.p.terminate()
        assert b.p.wait(15) == 0 and not b.backups() and "save-on" in (tmp_path / "rcon").read_text()
        assert (tmp_path / "data/plots/saved").exists()
    finally:
        b.kill()


def test_awake_it_rests_after_three_quick_crashes_unless_somebody_asks(tmp_path):
    b = awake(tmp_path, PLOTS_REST_SECONDS="999").run()
    try:
        for n in range(1, 4):
            end = time.time() + 10
            while not (b.starts() == n and b.state().startswith("running")) and time.time() < end:
                time.sleep(0.05)
            (tmp_path / "up").unlink()
            os.kill(int((tmp_path / "starts").read_text().splitlines()[-1].split()[0]), signal.SIGKILL)
        assert "crashed three times" in b.until("broken")
        time.sleep(2)
        assert b.starts() == 3
        b.ring()
        b.until("running")
    finally:
        b.kill()


def test_awake_smp_polish_is_told_not_to_stop_it(tmp_path):
    b = awake(tmp_path)
    b.tool("server", FAKE_SERVER.replace('cd "$BOX";', 'cd "$BOX"; echo "$SMP_PLOTS_IDLE_MINUTES" > idle;'))
    b.run(SMP_PLOTS_IDLE_MINUTES="10")
    try:
        b.until("running")
        assert (tmp_path / "idle").read_text() == "0\n"
    finally:
        b.kill()
