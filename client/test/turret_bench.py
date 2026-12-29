"""What base turrets cost the server they run on (alarm_bench.py's server and clients): three bases side by side, four turrets in each, one stranger per base.

  turret_bench.py <folder> <jdk> compile           once
  turret_bench.py <folder> <jdk> <row> <run>       rows:
    none    three raids, no turrets                away    twelve turrets, everybody far from them
    idle    twelve, people near, no target         shoot   twelve, three raids, a raider 8 blocks from the turrets, in the open
    back    twelve, three raids, a raider 30 blocks away who hits a turret every 2 s
    night   the plan's big case: 20 bases with four turrets each, night, 70 monsters a player, four owners at home, eight raiders on one of the bases,
            half of them near, half 30 blocks away, each hitting a turret every 2 s
    quiet   the same night and raid, no turrets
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


def walk(by, spots, stop):
    """Everybody goes round a circle of one block, 20 steps a second."""
    k = 0
    while not stop.is_set():
        k += 1
        for i, (name, c) in enumerate(list(by.items())):
            x, z = spots[name]
            w = k * 0.12 + i
            try:
                c.move(x + 0.5 + 0.8 * math.cos(w), G, z + 0.5 + 0.8 * math.sin(w), math.degrees(w) % 360, 0.0, ground=True)
            except OSError:
                return
        time.sleep(0.05)


def night(s, turrets, stop):
    """The big case. Returns its numbers."""
    bases = [(x * 130, z * 130) for z in range(4) for x in range(5)]
    owners, raiders = ["bench0", "bench1", "bench2", "bench3"], [f"bench{i}" for i in range(4, 12)]
    spots, by = {}, {}

    def test(*a):
        return s.test("state", *a)

    def tp(name, x, z):
        spots[name] = (x, z)
        s.run(f"execute in minecraft:overworld run tp {name} {x + 0.5} {G} {z + 0.5}", "Teleported")
        time.sleep(0.5)

    def join(i, x, z):
        s.join(i, x, G, z)
        c = s.players[-1]
        by[c.name], spots[c.name] = c, (x, z)
        time.sleep(2.5)                                    # (its body stands where it was put before it clicks)
        return c

    def guns(who, x, z):
        test("turret-many", who, *(v for gx, gz in GUNS for v in (x + gx, G, z + gz)))
    names = {}
    for n, (x, z) in enumerate(bases):                     # four owners stay, the other sixteen build and leave
        c = join(n if n < 4 else n + 8, x + 2, z)
        names[n] = c.name
        s.run(f"clear {c.name}")
        test("base-item", c.name, 0)
        time.sleep(0.5)
        click(c, x, G - 1, z)
        time.sleep(1)
        assert test("bases")[c.name]["base"], f"no base {n}"
        if turrets:
            guns(c.name, x, z)
        if n >= 4:
            s.players.remove(c)
            del by[c.name]
            c.close()
            time.sleep(1)
        else:
            tp(c.name, x, z + 5)
    for i, r in enumerate(raiders):
        join(int(r[5:]), 60, i * 2)
    for line in ("time set 18000", "gamerule spawn_mobs true", "gamerule spawn_monsters false", "gamerule spawn_monsters true"):
        s.run(line)
    s.run(f"tick sprint {hb.SPRINT}", "[Ss]print completed", 1800)
    for r in raiders:
        s.run(f"clear {r}")
    test("base-charge", raiders[0])
    tp(raiders[0], 2, 2)
    test("base-charge-use", raiders[0], 1, G - 1, 1)
    time.sleep(1)
    assert test("bases")["bench0"]["raid"], "no raid"
    for i, r in enumerate(raiders):
        tp(r, -14 + 4 * i, 18 if i % 2 else -20)
    threading.Thread(target=walk, args=(by, spots, stop), daemon=True).start()

    def hit():
        for i, r in enumerate(raiders if turrets else []):
            gx, gz = GUNS[i % 4]
            test("turret-hurt", r, gx, G, gz, 0.003)

    def go(seconds):
        end = time.time() + seconds
        while time.time() < end:
            t = time.time()
            hit()
            time.sleep(max(0, min(t + 2, end) - time.time()))
    go(hb.SETTLE)
    if turrets:
        for n, (x, z) in enumerate(bases):
            guns(names[n], x, z)                           # (full again)
    before = test("monsters")
    test("turret-cost")
    s.run("tickbench start")
    go(hb.MEASURE)
    cost = test("turret-cost")
    out = json.loads(s.run("tickbench stop", r"TICKS (\{.*\})").group(1))
    b = test("bases")
    assert b["bench0"]["raid"], "the raid ended before the measuring did"
    out |= {"turrets": cost, "monsters": [before, test("monsters")], "players": len(s.players)}
    out["shots"] = {o: sum(256 - g["rounds"] for g in (b[o].get("turrets") or {"all": []})["all"]) for o in owners}
    assert cost["all"] == (80 if turrets else 0), cost
    for c in s.players:
        assert not c.kicked and not c.closed, (c.name, c.kicked)
    return out


def main():
    d, jdk, row = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve(), sys.argv[3]
    if row == "compile":
        return compile_plugin(d, jdk)
    big = row in ("night", "quiet")
    assert big or row in ("none", "away", "idle", "shoot", "back"), row
    s = hb.Server(d, jdk, flat=True, limit=70 if big else 50)
    stop = threading.Event()
    try:
        s.wait(r"Done \(", timeout=900)
        for line in ("gamerule spawn_mobs false", "gamerule advance_time false", "gamerule advance_weather false", "time set 6000"):
            s.run(line)
        with open(d / "polish-private.yml", "a") as f:         # (the bench stands at spawn)
            f.write("bases:\n  spawn-distance: 0\n")
        s.run("smppolish reload", "reloaded")
        if big:
            line = json.dumps({"row": row, "run": int(sys.argv[4]), **night(s, row == "night", stop)})
            print(line, flush=True)
            with (d / "turret.jsonl").open("a") as f:
                f.write(line + "\n")
            return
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

        threading.Thread(target=walk, args=(by, spots, stop), daemon=True).start()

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
