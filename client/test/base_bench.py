"""What bases cost on the machine this runs on: "whose land is this" inside two hot events, putting a base block up, digging, and the
biggest raid there can be (20 000 blocks) coming back while people are there. Same server and folder as herd_bench.py (run its
README lines first; no wild world needed).

  base_bench.py <folder> <jdk>        prints one JSON line
"""
import json
import struct
import sys
import time
from pathlib import Path

from herd_bench import GROUND as G, Server
from mcclient import SB, varint

X = Z = 1000
SB.setdefault("punch", 46)


def click(c, x, y, z):
    pos = (x & 0x3FFFFFF) << 38 | (z & 0x3FFFFFF) << 12 | y & 0xFFF
    c.send(SB["use_item_on"], varint(0) + struct.pack(">Q", pos) + varint(1) + struct.pack(">fff??", 0.5, 0.5, 0.5, False, False) + varint(1))


def until(what, cond, seconds=60):
    end = time.time() + seconds
    while not (v := cond()):
        assert time.time() < end, what
        time.sleep(0.2)
    return v


def main():
    d, jdk = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
    s, out = Server(d, jdk, flat=True), {}

    def state(*a):
        return s.test("state", *a)

    def events(name):
        return [json.loads(x.split("SMPBASE ", 1)[1]) for x in s.lines if "SMPBASE {" in x and f'"event":"{name}"' in x]
    try:
        s.wait(r"Done \(", timeout=900)
        for line in ("gamerule spawn_mobs false", "gamerule advance_time false", f"forceload add {X - 48} {Z - 48} {X + 48} {Z + 48}"):
            s.run(line)
        s.join(0, X + 2, G, Z)
        s.join(1, X + 3, G, Z + 3)
        s.run("tick sprint 3000", "[Ss]print completed", 600)
        time.sleep(20)
        at = ("world", X + 5, G, Z + 5)
        state("base-cost", *at)                             # (warm)
        out["no base, ns"] = state("base-cost", *at)
        state("base-many", 20)
        out["20 bases elsewhere, ns"] = state("base-cost", *at)
        out["putting it up"] = []
        for n in range(4):                                  # (the first one is cold: nothing of it has run before)
            time.sleep(7)                                   # (what came before is out of the last hundred ticks)
            row = {"before": state("base-ticks")["worst"]}
            state("base-item", "bench0", 0)
            time.sleep(6)
            row["item given"] = state("base-ticks")["worst"]
            click(s.players[0], X, G - 1, Z)
            until("the base stands", lambda: (state("bases").get("bench0") or {}).get("base"))
            time.sleep(2)
            row["put up"] = state("base-ticks")["worst"]
            out["putting it up"].append(row)
            if n < 3:
                time.sleep(6)
                assert state("base-down", "bench0")["ok"]
                time.sleep(1)
                row["taken down"] = state("base-ticks")["worst"]
                s.run("clear bench0")
        out["inside one, ns"] = state("base-cost", *at)
        x1, z1, x2, z2 = X - 40, Z - 40, X + 9, Z - 21      # 50 x 20 x 20
        for y in range(G, G + 20, 5):
            s.run(f"execute in minecraft:overworld run fill {x1} {y} {z1} {x2} {y + 4} {z2} stone_bricks", "filled|filled .* block", 60)
        time.sleep(8)
        state("base-charge", "bench1")
        click(s.players[1], X + 1, G - 1, Z + 1)
        until("a raid", lambda: state("bases")["bench0"]["raid"], 10)
        worst = []
        for x in range(x1, x2 + 1):
            worst.append(state("base-break", "bench1", x, G, z1, x, G + 19, z2)["worst-us"])
        out["dug"], out["slowest dug block of each 400, us"] = state("bases")["bench0"]["dug"], worst
        time.sleep(8)
        out["idle before"] = state("base-ticks")
        s.test("clock", 1200)
        t0, ticks = time.time(), []
        until("over", lambda: not state("bases")["bench0"]["raid"])
        while state("bases")["bench0"]["restoring"]:
            ticks.append(state("base-ticks")["worst"])
            time.sleep(0.5)
            assert time.time() - t0 < 180
        ticks.append(state("base-ticks")["worst"])
        out["back in, s"], out["worst tick then, ms"] = round(time.time() - t0, 1), max(ticks)
        out["held"], out["restored"] = events("held"), events("restored")
    finally:
        s.stop()
    print(json.dumps(out), flush=True)


if __name__ == "__main__":
    main()
