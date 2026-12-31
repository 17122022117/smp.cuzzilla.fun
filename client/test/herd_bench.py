"""What animal stacking and the monster limit cost or save on the machine this runs on. One Paper with our plugin and
production's configs, heap, flags and distances; no proxy, no other plugins; players are bare protocol clients (mcclient.py)
that stand still. Every row is a fresh server on a fresh copy of the same world, warmed up before it is measured, so the
order of the rows doesn't matter. Only the standard library is needed, so it also runs on a test PC.

  herd_bench.py <folder> <jdk> prep                      once: compiles tickbench/, makes the wild world, picks the spots
  herd_bench.py <folder> <jdk> <row> <run>               rows: empty apart stacked meadow · why (empty pens: what the slow ticks do) · mobs-<limit>-<players 1 or 3>

<folder> holds paper.jar (its libraries/ versions/ cache/ too, if there is no internet) and smp-polish.jar. The result is one JSON line in
<folder>/results.jsonl: every tick of MEASURE seconds (TickBench.java), in ms.
"""
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import uuid
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from mcclient import McClient, string, varint  # noqa: E402
from stack import fill_cfg_defaults  # noqa: E402

CONFIG = HERE.parents[1] / "smp" / "config"
ANSI = re.compile(r"\x1b\[[0-9;]*m|§.")
PORT, GROUND, MEASURE, SETTLE, SPRINT = 25893, -60, 120, 45, 5000
SPOTS = [(-110, 0), (-1500, 0), (-110, 1500), (-110, -1500), (-1500, 1500), (-1500, -1500), (1500, 0), (1500, 1500), (1500, -1500),
         (-3000, 0), (-3000, 1500), (3000, 0)]           # the first three with land in reach get a player each
AIKAR = ("-XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200 -XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC "
         "-XX:+AlwaysPreTouch -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M -XX:G1ReservePercent=20 "
         "-XX:G1HeapWastePercent=5 -XX:G1MixedGCCountTarget=4 -XX:InitiatingHeapOccupancyPercent=15 -XX:G1MixedGCLiveThresholdPercent=90 "
         "-XX:G1RSetUpdatingPauseTimePercent=5 -XX:SurvivorRatio=32 -XX:+PerfDisableSharedMem -XX:MaxTenuringThreshold=1").split()


class Player(McClient):
    """Sees 12 chunks, like the game's client on our server."""
    def _login(self, pid, r):
        super()._login(pid, r)
        if pid == 2:
            self.send(0, string("en_us") + bytes([12]) + varint(0) + b"\x01" + b"\x7f" + varint(1) + b"\x00\x01" + varint(0))

    def _play(self, pid, r):
        super()._play(pid, r)
        if len(self.events) > 5000:
            del self.events[:]


class Server:
    def __init__(self, d: Path, jdk: Path, flat: bool, limit: int = 70, stacking: bool = True, private_yml: str = "", heap: str = "6G", slots: int = 20):
        self.d, self.s, self.lines, self.players = d, d / "server", [], []
        s = self.s
        shutil.rmtree(s, ignore_errors=True)
        (s / "config").mkdir(parents=True)
        (s / "plugins").mkdir()
        for lib in ("libraries", "versions", "cache"):
            if (d / lib).is_dir():
                (s / lib).symlink_to(d / lib)
        for jar in ("smp-polish.jar", "tickbench.jar"):
            shutil.copy(d / jar, s / "plugins" / jar)
        if not flat and (d / "wild").is_dir():
            shutil.copytree(d / "wild", s / "world")
        (s / "eula.txt").write_text("eula=true\n")
        (s / "server.properties").write_text("\n".join([
            f"server-port={PORT}", "server-ip=127.0.0.1", "online-mode=false", "enforce-secure-profile=false", "level-name=world",
            "level-type=minecraft\\:" + ("flat" if flat else "normal"), f"generate-structures={str(not flat).lower()}", "level-seed=26",
            "view-distance=12", "simulation-distance=6", "difficulty=normal", "spawn-protection=0", f"max-players={slots}", "allow-flight=true",
            "white-list=false", "enforce-whitelist=false"]) + "\n")
        glob = (CONFIG / "config" / "paper-global.yml").read_text().replace("${CFG_FORWARDING_SECRET}", "x")
        a = "  velocity:\n    enabled: true\n"
        assert a in glob
        glob = glob.replace(a, "  proxy-protocol: true\n  velocity:\n    enabled: false\n")
        (s / "config" / "paper-global.yml").write_text(glob)
        defaults, n = re.subn(r"(?m)^(\s+monster: )\d+\b", rf"\g<1>{limit}", (CONFIG / "config" / "paper-world-defaults.yml").read_text())
        assert n == 1
        (s / "config" / "paper-world-defaults.yml").write_text(defaults)
        (s / "spigot.yml").write_text(fill_cfg_defaults((CONFIG / "spigot.yml").read_text()))
        shutil.copy(CONFIG / "help.yml", s / "help.yml")
        private = d / "polish-private.yml"
        private.write_text("view-distance:\n  enabled: false\nqol:\n  worlds: [world, world_nether, world_the_end]\n"
                           f"animal-stacking:\n  enabled: {str(stacking).lower()}\n" + private_yml)
        self.p = subprocess.Popen([str(jdk / "bin" / "java"), f"-Xms{heap}", f"-Xmx{heap}", *AIKAR, "-jar", str(d / "paper.jar"), "--nogui"],
                                  cwd=s, env=dict(os.environ, SMP_POLISH_PRIVATE=str(private), SMP_POLISH_TEST="1"), text=True, bufsize=1,
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        threading.Thread(target=self._pump, daemon=True).start()

    def _pump(self):
        with open(self.d / "server.log", "w") as f:
            for line in self.p.stdout:
                self.lines.append(ANSI.sub("", line.rstrip()))
                f.write(line)

    def run(self, cmd, expect=None, timeout=60):
        at = len(self.lines)
        self.p.stdin.write(cmd + "\n")
        self.p.stdin.flush()
        return self.wait(expect, at, timeout) if expect else None

    def wait(self, rx, at=0, timeout=60):
        rx, end = re.compile(rx), time.time() + timeout
        while time.time() < end:
            while at < len(self.lines):
                if m := rx.search(self.lines[at]):
                    return m
                at += 1
            if self.p.poll() is not None:
                raise SystemExit("the server stopped: " + "\n".join(self.lines[-20:]))
            time.sleep(0.05)
        raise TimeoutError(f"{rx.pattern}: " + "\n".join(self.lines[-10:]))

    def test(self, *a):
        rid = uuid.uuid4().hex[:10]
        return json.loads(self.run(f"smppolish test {a[0]} {rid} " + " ".join(map(str, a[1:])), rf"SMPTEST {rid} (.*)$").group(1))

    def join(self, i, x, y, z):
        name = f"bench{i}"
        c = Player(PORT, name)
        assert c.loaded.wait(90), c.kicked
        self.players.append(c)
        self.run(f"gamemode survival {name}")
        for e in ("resistance", "regeneration", "fire_resistance", "water_breathing", "saturation"):
            self.run(f"effect give {name} {e} infinite 4 true")
        self.run(f"execute in minecraft:overworld run tp {name} {x} {y} {z}", "Teleported")

    def measure(self):
        """Sprint (the JIT and the monsters get there), settle at 20 ticks a second, then every tick for MEASURE seconds."""
        self.run(f"tick sprint {SPRINT}", "[Ss]print completed", 900)
        time.sleep(SETTLE)
        self.run("tickbench start")
        time.sleep(MEASURE)
        out = json.loads(self.run("tickbench stop", r"TICKS (\{.*\})").group(1))
        for c in self.players:
            assert not c.kicked and not c.closed, (c.name, c.kicked, c.events[-3:])
        assert out["n"] > MEASURE * 19 or out["avg"] > 45, out
        return out

    def why(self):
        """No measurement: what the slowest ticks do."""
        self.run(f"tick sprint {SPRINT}", "[Ss]print completed", 900)
        time.sleep(SETTLE)
        self.run("tickbench why 5 60", "WHYEND", 120)
        return {"why": [x[x.index("[TickBench]") + 12:] for x in self.lines if re.search(r"(SLOW|WHY) ", x)]}

    def stop(self):
        if self.p.poll() is None:
            self.run("stop")
            try:
                self.p.wait(120)
            except subprocess.TimeoutExpired:
                self.p.kill()


def compile_plugin(d, jdk):
    build = d / "tickbench-build"
    shutil.rmtree(build, ignore_errors=True)
    build.mkdir()
    cp = ":".join(str(p) for p in (d / "libraries").rglob("*.jar"))
    subprocess.run([str(jdk / "bin/javac"), "-nowarn", "-cp", cp, "-d", str(build), str(HERE / "tickbench/TickBench.java")], check=True)
    shutil.copy(HERE / "tickbench/plugin.yml", build)
    subprocess.run([str(jdk / "bin/jar"), "cf", str(d / "tickbench.jar"), "-C", str(build), "."], check=True)


def prep(d, jdk):
    compile_plugin(d, jdk)
    shutil.rmtree(d / "wild", ignore_errors=True)
    s = Server(d, jdk, flat=False)
    spots = []
    try:
        s.wait(r"Done \(", timeout=900)
        s.run("gamerule spawn_mobs false")
        for i in range(3):
            s.join(i, SPOTS[0][0], 200, SPOTS[0][1])
        for x, z in SPOTS:
            i = len(spots)
            if i == 3:
                break
            s.run(f"execute in minecraft:overworld run tp bench{i} {x} 200 {z}", "Teleported")
            time.sleep(30)
            m = s.run(f"execute in minecraft:overworld run spreadplayers {x} {z} 0 60 false bench{i}", "(Spread 1|Could not spread)", 120)
            if m[1] != "Spread 1":
                continue                                   # sea
            time.sleep(3)
            m = s.run(f"data get entity bench{i} Pos", r"entity data: \[(.*)d, (.*)d, (.*)d\]")
            spots.append([float(v) for v in m.groups()])
        assert len(spots) == 3, spots
        old = -1                                           # until nothing new is generated round them
        while (now := sum(f.stat().st_size for f in (s.s / "world").rglob("*.mca"))) != old:
            old = now
            time.sleep(20)
            s.run("save-all flush", "Saved the game", 300)
    finally:
        s.stop()
    for f in ("session.lock",):
        (s.s / "world" / f).unlink(missing_ok=True)
    shutil.copytree(s.s / "world", d / "wild", ignore=shutil.ignore_patterns("playerdata", "players"))
    (d / "spots.json").write_text(json.dumps(spots))
    print("spots", spots, flush=True)


PENS = [(dx * 16 + 8, dz * 16 + 8) for dx in (-1, 0, 1) for dz in (-1, 0, 1) if (dx, dz) != (0, 0)]


def cows(s, row):
    """200 cows round one player, 25 to a chunk (so under the limit of 32 animals); in 7 x 7 pens or loose on the grass."""
    for line in ("gamerule spawn_mobs false", "gamerule advance_time false", "gamerule advance_weather false", "time set 6000"):
        s.run(line)
    s.join(0, 8, GROUND, 8)
    time.sleep(10)
    if row != "meadow":
        for x, z in PENS:
            s.run(f"fill {x - 4} {GROUND} {z - 4} {x + 4} {GROUND} {z + 4} oak_fence")
            s.run(f"fill {x - 3} {GROUND} {z - 3} {x + 3} {GROUND} {z + 3} air")
    if row not in ("empty", "why"):
        for x, z in PENS:
            for i in range(25):
                s.run(f"summon cow {x - 2 + i % 5 + 0.5} {GROUND} {z - 2 + i // 5 + 0.5} {{variant:\"minecraft:temperate\"}}")
    time.sleep(5)
    if row == "why":
        return s.why()
    if row == "stacked":
        for _ in range(8):
            s.test("state", "herd-look")
            s.test("clock", 61)
            time.sleep(2)
    out = s.measure()
    c = s.test("state", "herd-count", "world", 8, 8, 100)
    want = {"empty": (0, 0), "apart": (200, 200), "stacked": (200, 16), "meadow": (200, 200)}[row]
    assert (c["total"], c["entities"]) == want, c
    return dict(out, animals=c["total"], entities=c["entities"])


def mobs(s, spots, limit):
    # (the wild world was saved with spawn_mobs off, and the game looks at that again only when spawn_monsters changes)
    for line in ("gamerule spawn_mobs true", "gamerule spawn_monsters false", "gamerule spawn_monsters true",
                 "gamerule advance_time false", "gamerule advance_weather false", "time set 18000"):
        s.run(line)
    for i, (x, y, z) in enumerate(spots):
        s.join(i, x, y, z)
    time.sleep(30)
    before = s.test("state", "monsters")
    out = s.measure()
    after = s.test("state", "monsters")
    assert after["all"] >= 0.8 * limit * len(spots), ("the limit isn't reached, so this says nothing about it", before, after)
    return dict(out, monsters=after, at_first=before["all"])


def main():
    d, jdk, row = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve(), sys.argv[3]
    if row == "prep":
        return prep(d, jdk)
    if row == "compile":
        return compile_plugin(d, jdk)
    wild = row.startswith("mobs-")
    limit, players = map(int, row.split("-")[1:]) if wild else (70, 1)
    s = Server(d, jdk, flat=not wild, limit=limit, stacking=row != "apart")
    try:
        s.wait(r"Done \(", timeout=900)
        out = mobs(s, json.loads((d / "spots.json").read_text())[:players], limit) if wild else cows(s, row)
    finally:
        s.stop()
    line = json.dumps({"row": row, "run": int(sys.argv[4]), **out})
    print(line, flush=True)
    with (d / "results.jsonl").open("a") as f:
        f.write(line + "\n")


if __name__ == "__main__":
    main()
