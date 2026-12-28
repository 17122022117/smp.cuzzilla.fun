"""What base turrets cost the server they run on (alarm_bench.py's server and clients): three bases side by side, four turrets in each, one stranger per base.

  turret_bench.py <folder> <jdk> compile           once
  turret_bench.py <folder> <jdk> <row> <run>       rows:
    none    three raids, no turrets                away    twelve turrets, everybody far from them
    idle    twelve, people near, no target         shoot   twelve, three raids, a raider 8 blocks from the turrets, in the open
    back    twelve, three raids, a raider 30 blocks away who hits a turret every 2 s
One JSON line in <folder>/turret.jsonl.
"""
import json
import math
import sys
import threading
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import herd_bench as hb  # noqa: E402
from alarm_bench import click, compile_plugin  # noqa: E402

G, OWNERS, RAIDERS = hb.GROUND, ["bench0", "bench1", "bench2"], ["bench3", "bench4", "bench5"]
AT = [0, 130, 260]                                        # their base blocks' x (a base is 97 wide)
GUNS = [(-6, 10), (-2, 10), (2, 10), (6, 10)]


def main():
    d, jdk, row = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve(), sys.argv[3]
    if row == "compile":
        return compile_plugin(d, jdk)
    assert row in ("none", "away", "idle", "shoot", "back"), row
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
        for i, name in enumerate(OWNERS + RAIDERS):
            spots[name] = (AT[i % 3] + (0 if name in OWNERS else 60), 2)
            s.join(i, spots[name][0], G, spots[name][1])
            time.sleep(2.5)
        by = {c.name: c for c in s.players}

        def tp(name, x, z):
            spots[name] = (x, z)
            s.run(f"execute in minecraft:overworld run tp {name} {x + 0.5} {G} {z + 0.5}", "Teleported")
            time.sleep(0.5)

        def test(*a):
            return s.test("state", *a)

        def guns():
            for o, x in zip(OWNERS, AT):
                test("turret-many", o, *(v for gx, gz in GUNS for v in (x + gx, G, gz)))
        for o, x in zip(OWNERS, AT):
            s.run(f"clear {o}")
            test("base-item", o, 0)
            tp(o, x + 2, 0)
            time.sleep(0.5)
            click(by[o], x, G - 1, 0)
            time.sleep(1)
            assert test("bases")[o]["base"], "no base"
        if row != "none":
            guns()
        s.run(f"tick sprint {hb.SPRINT}", "[Ss]print completed", 900)
        war = row in ("none", "shoot", "back")
        for r, x in zip(RAIDERS, AT):
            if war:
                s.run(f"effect give {r} resistance infinite 4 true")
                s.run(f"clear {r}")
                test("base-charge", r)
                tp(r, x + 2, 2)
                assert test("base-charge-use", r, x + 1, G - 1, 1) is not None
                time.sleep(1)
            tp(r, x, -20 if row == "back" else 18 if war else 600)
        for o, x in zip(OWNERS, AT):                           # (awake = somebody is near; the owners stand behind the turrets)
            tp(o, x, 600 if row == "away" else 5)
        if war:
            assert all(test("bases")[o]["raid"] for o in OWNERS), "no raid"

        def walk():
            """Everybody goes round a circle of one block, 20 steps a second."""
            k = 0
            while not stop.is_set():
                k += 1
                for i, (name, c) in enumerate(by.items()):
                    x, z = spots[name]
                    w = k * 0.12 + i
                    try:
                        c.move(x + 0.5 + 0.8 * math.cos(w), G, z + 0.5 + 0.8 * math.sin(w), math.degrees(w) % 360, 0.0, ground=True)
                    except OSError:
                        return
                time.sleep(0.05)
        threading.Thread(target=walk, daemon=True).start()
        def hit():
            for r, x in zip(RAIDERS, AT):
                for gx, gz in GUNS:
                    test("turret-hurt", r, x + gx, G, gz, 0.01)
        end = time.time() + hb.SETTLE
        while time.time() < end:
            if row == "back":                                  # (the first shots of a server's life are slow: not in the measured time)
                hit()
            time.sleep(min(2, max(0, end - time.time())))
        if row != "none":
            guns()                                             # (full again)
        test("turret-cost")
        s.run("tickbench start")
        end = time.time() + hb.MEASURE
        while time.time() < end:
            if row == "back":
                hit()
            time.sleep(max(0, min(2, end - time.time())))
        cost = test("turret-cost")
        out = json.loads(s.run("tickbench stop", r"TICKS (\{.*\})").group(1))
        out |= {"turrets": cost}
        b = test("bases")
        used = [256 - g["rounds"] for o in OWNERS for g in (b[o].get("turrets") or {"all": []})["all"]]
        out["shots"] = sum(used)
        assert (sum(used) > 100) == (row in ("shoot", "back")), used
        assert cost["all"] == (0 if row == "none" else 12) and (cost["awake"] == 12) == (row in ("idle", "shoot", "back")), cost
        for c in s.players:
            assert not c.kicked and not c.closed, (c.name, c.kicked)
        assert out["n"] > hb.MEASURE * 19, out
    finally:
        stop.set()
        s.stop()
    line = json.dumps({"row": row, "run": int(sys.argv[4]), **out})
    print(line, flush=True)
    with (d / "turret.jsonl").open("a") as f:
        f.write(line + "\n")


if __name__ == "__main__":
    main()
