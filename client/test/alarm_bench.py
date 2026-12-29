"""What the base alarm costs the server it runs on: one Paper with our plugin and production's configs (herd_bench.py's server), seven bare
protocol clients, all walking in small circles. Only the standard library is needed, so it also runs on a test PC.

  alarm_bench.py <folder> <jdk> compile            once
  alarm_bench.py <folder> <jdk> <row> <run>        rows: <where>-<alarm or none>, where = empty in raid

empty: four people of the owner's side in the base, three strangers outside. in: the strangers are inside, each shown to all four. raid: the same
three as raiders with the mine button held. none: the same without an alarm. One JSON line in <folder>/alarm.jsonl.
"""
import json
import math
import shutil
import struct
import subprocess
import sys
import threading
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import herd_bench as hb  # noqa: E402
from mcclient import SB, varint  # noqa: E402

PUNCH = 46                                                # 26.3: a swing of the arm
G, OURS, THEIRS = hb.GROUND, ["bench0", "bench1", "bench2", "bench3"], ["bench4", "bench5", "bench6"]


def compile_plugin(d, jdk):
    build = d / "alarmbench-build"
    shutil.rmtree(build, ignore_errors=True)
    build.mkdir()
    cp = ":".join(str(p) for p in (d / "libraries").rglob("*.jar"))
    subprocess.run([str(jdk / "bin/javac"), "-nowarn", "-cp", cp, "-d", str(build), str(HERE / "alarmbench/AlarmBench.java")], check=True)
    shutil.copy(HERE / "alarmbench/plugin.yml", build)
    subprocess.run([str(jdk / "bin/jar"), "cf", str(d / "tickbench.jar"), "-C", str(build), "."], check=True)


def click(c, x, y, z):
    pos = (x & 0x3FFFFFF) << 38 | (z & 0x3FFFFFF) << 12 | y & 0xFFF
    c.send(SB["use_item_on"], varint(0) + struct.pack(">Q", pos) + varint(1) + struct.pack(">fff??", 0.5, 0.5, 0.5, False, False) + varint(1))


def main():
    d, jdk, row = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve(), sys.argv[3]
    if row == "compile":
        return compile_plugin(d, jdk)
    where, kind = row.split("-")
    s = hb.Server(d, jdk, flat=True)
    stop = threading.Event()
    try:
        s.wait(r"Done \(", timeout=900)
        for line in ("gamerule spawn_mobs false", "gamerule advance_time false", "gamerule advance_weather false", "time set 6000"):
            s.run(line)
        with open(d / "polish-private.yml", "a") as f:         # (the bench stands at spawn)
            f.write("bases:\n  spawn-distance: 0\n")
        s.run("smppolish reload", "reloaded")
        spots = {}
        for i, name in enumerate(OURS + THEIRS):
            spots[name] = (3 + 4 * i, 12) if name in OURS else (90 + 3 * i, 0)
            s.join(i, spots[name][0], G, spots[name][1])
            time.sleep(2.5)
        by = {c.name: c for c in s.players}

        def tp(name, x, z):
            spots[name] = (x, z)
            s.run(f"execute in minecraft:overworld run tp {name} {x + 0.5} {G} {z + 0.5}", "Teleported")
            time.sleep(0.5)

        def test(*a):
            return s.test("state", *a)

        def put(item, x, z):
            s.run("clear bench0")
            test(*item)
            tp("bench0", x + 2, z)
            time.sleep(0.5)
            click(by["bench0"], x, G - 1, z)
            time.sleep(1)
        put(("base-item", "bench0", 0), 0, 0)
        assert test("bases")["bench0"]["base"], "no base"
        if kind == "alarm":
            put(("alarm-item", "bench0"), 4, 4)
            assert test("bases")["bench0"]["alarm"]["up"], "no alarm"
        for f in OURS[1:]:
            test("friends-make", "bench0", f)
        for i, f in enumerate(OURS):
            tp(f, 8 + 3 * i, 12)

        def walk():
            """Everybody goes round a circle of one block, 20 steps a second: positions, and the packets for whoever sees them."""
            k = 0
            while not stop.is_set():
                k += 1
                for i, (name, c) in enumerate(by.items()):
                    x, z = spots[name]
                    w = k * 0.12 + i
                    try:
                        c.move(x + 0.5 + 0.8 * math.cos(w), G, z + 0.5 + 0.8 * math.sin(w), math.degrees(w) % 360, 0.0, ground=True)
                        if name in digging:
                            c.send(PUNCH)
                    except OSError:
                        return
                time.sleep(0.05)
        digging = set()
        s.run(f"tick sprint {hb.SPRINT}", "[Ss]print completed", 900)
        if where != "empty":
            for i, t in enumerate(THEIRS):
                tp(t, -3 - 3 * i, 3)
        if where == "raid":
            s.run("clear bench4")
            test("base-charge", "bench4")
            tp("bench4", 2, 2)
            assert test("base-charge-use", "bench4", 1, G - 1, 1) is not None
            time.sleep(1)
            assert test("bases")["bench0"]["raid"], "no raid"
            for i, t in enumerate(THEIRS):                     # all three at the base block, the button held
                tp(t, (2, -2, 0)[i], (0, 0, -2)[i])
                pos = G & 0xFFF
                by[t].send(SB["player_action"], varint(0) + struct.pack(">Qb", pos, 1) + varint(1000 + i))
                digging.add(t)
        threading.Thread(target=walk, daemon=True).start()
        time.sleep(hb.SETTLE)
        shown = test("bases")["bench0"].get("alarm", {}).get("shows", {}) if kind == "alarm" else {}
        want = {v: THEIRS for v in OURS} if kind == "alarm" and where != "empty" else {}
        assert shown == want, shown
        s.run("tickbench start")
        time.sleep(hb.MEASURE)
        out = json.loads(s.run("tickbench stop", r"TICKS (\{.*\})").group(1))
        out |= json.loads(s.run("tickbench look", r"LOOK (\{.*\})").group(1))
        b = test("bases")["bench0"]
        assert bool(b["raid"]) == (where == "raid") and (kind != "alarm" or b["alarm"]["shows"] == want), b
        for c in s.players:
            assert not c.kicked and not c.closed, (c.name, c.kicked)
        assert out["n"] > hb.MEASURE * 19, out
    finally:
        stop.set()
        s.stop()
    line = json.dumps({"row": row, "run": int(sys.argv[4]), **out})
    print(line, flush=True)
    with (d / "alarm.jsonl").open("a") as f:
        f.write(line + "\n")


if __name__ == "__main__":
    main()
