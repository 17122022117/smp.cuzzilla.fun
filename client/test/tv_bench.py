"""What TVs cost the server's main thread on a real Paper: everything they do by themselves (power, the network tick, saving, checking) and
when a client writes, added up per server tick. Bare protocol clients (mcclient.py), no browser, only the standard library, so it runs on a
test PC. The limits (WEIGHT, 2026-12-30, on pc3, 20 TVs, average ms a tick): dark and nobody near 0.05 · 8 players near and no film 0.1 ·
one film 0.2 · three films 0.3; 99 of 100 ticks under 1 ms. All 20 at the biggest size, each on 64 blocks of cable without power, three
films: 99 of 100 ticks under 3 ms. A row counts only with its SENT line: all clients greeted, and what each was sent.

  tv_bench.py <folder> <jdk> small|films|big [seconds a row, default 60]      films: only the row with three films, to compare two jars

<folder> as for herd_bench.py (paper.jar, libraries/ versions/ cache/, tickbench.jar, smp-polish.jar).
"""
import json
import os
import struct
import sys
import threading
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import herd_bench as hb  # noqa: E402
from mcclient import SB, McClient, string, varint  # noqa: E402

Y, X0, FAR = hb.GROUND, 400, 3000
YML = "tvs:\n  enabled: true\n  per-player: 40\n  per-chunk: 40\n"
VIDEOS = ["aaaaaaaaaa1", "aaaaaaaaaa2", "aaaaaaaaaa3"]


class Bot(McClient):
    def __init__(self, name):
        super().__init__(hb.PORT, name, ("smp:qol",))
        assert self.loaded.wait(90), self.kicked
        self.plugin("smp:qol", struct.pack(">Bi", 0, 1))

    def _login(self, pid, r):
        super()._login(pid, r)
        if pid == 2:                                     # sees 12 chunks, like the game's client on our server
            self.send(0, string("en_us") + bytes([12]) + varint(0) + b"\x01" + b"\x7f" + varint(1) + b"\x00\x01" + varint(0))

    def click(self, x, y, z):
        pos = (x & 0x3FFFFFF) << 38 | (z & 0x3FFFFFF) << 12 | y & 0xFFF
        self.send(SB["use_item_on"], varint(0) + struct.pack(">Q", pos) + varint(1) + struct.pack(">fff??", 0.5, 0.5, 0.5, False, False) + varint(1))


class Bench:
    def __init__(self, d, jdk, big):
        self.big = big
        self.s = hb.Server(d, jdk, flat=True, private_yml=YML, heap="2G")
        self.s.wait(r"Done \(", timeout=900)
        self.s.run("gamerule spawn_mobs false\ngamerule advance_weather false\nkill @e[type=!player]")
        self.films = []
        self.bots = [Bot(f"tv{i}") for i in range(8)]
        for b in self.bots:
            self.s.run(f"gamemode survival {b.name}\neffect give {b.name} resistance infinite 4 true\neffect give {b.name} saturation infinite 4 true")
        self.spots = [(X0 + 18 * (i % 2), 6 * (i // 2)) if big else (X0 + 5 * (i % 5), 5 * (i // 5)) for i in range(20)]
        for x, z in self.spots:
            self.stand(x, z)
        self.mid = (X0 + 9, 28) if big else (X0 + 10, 8)
        self.gather()
        if big:
            self.cables()

    def tvs(self):
        return self.s.test("state", "tvs")["tvs"]

    def tp(self, n, x, z):
        self.s.run(f"execute in minecraft:overworld run tp {n} {x + 0.5} {Y} {z + 0.5} 0 20", "Teleported")

    def gather(self):
        for k, b in enumerate(self.bots):
            self.tp(b.name, self.mid[0] - 4 + k, self.mid[1])

    def stand(self, x, z):
        had = len(self.tvs())
        self.tp("tv0", x, z - 4)
        time.sleep(1.2)
        self.s.run("clear tv0")
        self.s.test("state", "tv-item", "tv0", 4 if self.big else 0, 1)
        time.sleep(0.4)
        self.bots[0].click(x, Y - 1, z)
        time.sleep(1.2)
        assert len(self.tvs()) == had + 1, (x, z, self.s.lines[-8:])

    def cables(self):
        """64 blocks of cable straight up from the top of each. One tries power at the far end: it has to arrive, or the walk isn't as long as it looks."""
        for x, z in self.spots:
            self.s.test("state", "tv-lay", x, Y + 9, z, x, Y + 9 + 63, z)
        x, z = self.spots[-1]
        end = f"execute in minecraft:overworld run setblock {x} {Y + 9 + 64} {z} "
        self.s.run(end + "redstone_block")
        time.sleep(2)
        assert [t["powered"] for t in self.tvs()].count(True) == 1, "power arrives through all 64"
        self.s.run(end + "air")
        time.sleep(2)
        assert not any(t["powered"] for t in self.tvs())

    def power(self, n):
        """The first n TVs have power and a film, the others are dark."""
        for i, (x, z) in enumerate(self.spots[:3]):
            self.s.run(f"execute in minecraft:overworld run setblock {x} {Y} {z + 1} " + ("redstone_block" if i < n else "air"))
        time.sleep(2)
        at = {(t["spot"]["x"], t["spot"]["z"]): t for t in self.tvs()}
        # (a TV's own corner isn't the block that was clicked, so the powered ones are asked for)
        on = [t for t in at.values() if t["powered"]]
        assert len(on) == n, (n, [t["spot"] for t in on])
        for i, t in enumerate(on):
            if t["play"].get("video"):
                continue
            v = next(v for v in VIDEOS if v not in [x["play"].get("video") for x in self.tvs()])
            self.s.test("state", "tv-title", v, 200, "A film")
            text = f"https://youtu.be/{v}".encode()
            self.bots[0].plugin("smp:qol", struct.pack(">BiH", 18, t["play"]["number"], len(text)) + text)
            time.sleep(2.5)
        self.films = [(t["play"]["number"], t["play"]["entry"]) for t in self.tvs() if t["powered"]]
        assert len(self.films) == n and all(e for _, e in self.films), self.films

    def clients(self):
        """What a game client writes: the clock every 10 s, and every 3 s that its film plays."""
        k = 0
        while True:
            k += 1
            for i, b in enumerate(self.bots):
                if k % 3 == i % 3 and self.films:
                    n, entry = self.films[i % len(self.films)]
                    b.plugin("smp:qol", struct.pack(">Biibi", 19, n, entry, 0, 3_600_000))
                if k % 10 == i:
                    b.plugin("smp:qol", struct.pack(">Bq", 16, k))
            time.sleep(1)

    def told(self, near):
        """That the clients count as game clients: how many the server has greeted, and what it sent each of them since the last call. A TV that
        just plays sends nothing (its state goes out when it changes), so near one a client must know every film as playing and get its clock answers."""
        hello = sum(self.s.test("state", "qol-net", b.name)["hello"] != -1 for b in self.bots)
        got, kinds = [], {16: "tvs", 17: "tv", 18: "page", 19: "say"}
        for b in self.bots:
            all_ = [d for _, c, d in list(b.payloads) if c == "smp:qol" and d]
            new, b.read = all_[getattr(b, "read", 0):], len(all_)
            states = {struct.unpack(">i", d[1:5])[0]: d[5] for d in all_ if d[0] == 17}
            got.append({"messages": len(new), "bytes": sum(map(len, new)), "tv messages": {n: sum(d[0] == k for d in new) for k, n in kinds.items()},
                        "tv bytes": sum(len(d) for d in new if d[0] in kinds), "films it knows as playing": sum(states.get(n, 0) & 3 == 3 for n, _ in self.films)})
        if near is not None:
            assert hello == len(self.bots), hello
            assert all(g["tv messages"]["say"] and (not near or g["films it knows as playing"] == len(self.films)) for g in got), got
        return {"greeted": f"{hello} of {len(self.bots)}", "smp:qol to each client": got}

    def row(self, what, seconds, near=True):
        self.told(None)
        self.s.test("state", "tv-cost")
        self.s.run("tickbench start")
        time.sleep(seconds)
        ticks = json.loads(self.s.run("tickbench stop", r"TICKS (\{.*\})").group(1))
        m = self.s.test("state", "tv-cost")
        assert not [b.name for b in self.bots if b.closed], [(b.name, b.kicked) for b in self.bots if b.closed]
        playing = sum(t["powered"] and bool(t["play"].get("video")) for t in self.tvs())
        assert playing == len(self.films) and m["serverTicks"] > seconds * 19, (playing, self.films, m)
        out = {"row": what, "tvs": len(self.tvs()), "films": playing, "serverTicks": m["serverTicks"], "avg p99 worst, ms by the clock": [round(v / 1000, 4) for v in m["clock"]],
               "avg p99 worst, ms of processor time": [round(v / 1000, 4) for v in m["cpu"]], "worst tick: clock, processor": [round(v / 1000, 3) for v in m["worstTick"]],
               "whole server's tick avg": ticks.get("avg"), "load": os.getloadavg()[0]}
        print("ROW", json.dumps(out), flush=True)
        print("SENT", what, json.dumps(self.told(near)), flush=True)


def main():
    d, jdk, size = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve(), sys.argv[3]
    seconds = int((sys.argv[4:5] or [60])[0])
    b = Bench(d, jdk, size == "big")
    try:
        threading.Thread(target=b.clients, daemon=True).start()
        b.power(3)
        time.sleep(120)                                  # (the JIT)
        if size == "big":
            b.row("biggest size, 64 cable each, 8 near, 3 films", seconds)
        else:
            for n in (3, 1, 0):
                b.power(n)
                time.sleep(10)
                b.row(f"8 near, {n} films", seconds)
                if size == "films":
                    return
            for x in b.bots:
                b.tp(x.name, FAR, FAR)
            time.sleep(30)
            b.row("dark, nobody near", seconds, near=False)
        print("TROUBLE", [x for x in b.s.lines if "Exception" in x or "ERROR]" in x][:5], flush=True)
    finally:
        b.s.stop()


if __name__ == "__main__":
    main()
