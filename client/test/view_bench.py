#!/usr/bin/env python3
"""View-distance cost bench (docs/VIEW-DISTANCE-PLAN.md § Measurements). Not a test: a measuring tool.

A bare Paper (the pinned test-stack jar, our paper-world-defaults with anti-xray, normal world generation) and N raw
protocol bots (mcclient.py, no browser) that ask for render distance 32. The server's view-distance is set per run
(so Paper's own per-player rules decide what is loaded and sent), and RCON moves the bots each 0.25 s:
  fresh  — every bot along its own lane of never-generated terrain (elytra / car speed): generation + load + send
  walk   — like fresh at sprint speed (exploring on foot)
  known  — along corridors pre-generated once at the start (forceload): load + send only, like the pregen world
Recorded per run: Paper's 5 s tick-time averages (rcon `mspt`), the server's CPU (cores busy, /proc), chunks
received and bytes on the wire per bot, and how far ahead of the bot its terrain reached (lead, chunks).

  view_bench.py --distances 8 10 12 14 16 --bots 4 --cores 0-3 --out report.json
"""
from __future__ import annotations

import argparse
import json
import os
import random
import re
import shutil
import socket
import statistics
import struct
import subprocess
import sys
import threading
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import mcclient  # noqa: E402

SMP = HERE.parents[1]
JAR = HERE / "stack" / "jars" / "paper.jar"      # the test stack's pinned jar (stack.py fetches it); --jar elsewhere
JAVA = "/usr/lib/jvm/java-25-openjdk/bin/java"


# ---------------------------------------------------------------- rcon
class Rcon:
    def __init__(self, port: int, password: str):
        self.s = socket.create_connection(("127.0.0.1", port), timeout=10)
        self.n = 0
        self._send(3, password)
        self._recv()

    def _send(self, kind: int, body: str):
        self.n += 1
        b = body.encode() + b"\0\0"
        self.s.sendall(struct.pack("<iii", len(b) + 8, self.n, kind) + b)

    def _recv(self) -> str:
        n = struct.unpack("<i", self._exact(4))[0]
        d = self._exact(n)
        return d[8:-2].decode(errors="replace")

    def _exact(self, n: int) -> bytes:
        b = b""
        while len(b) < n:
            c = self.s.recv(n - len(b))
            if not c:
                raise EOFError
            b += c
        return b

    def cmd(self, c: str) -> str:
        self._send(2, c)
        return self._recv()


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


# ---------------------------------------------------------------- bots
class Bot(mcclient.McClient):
    """mcclient's player + client information (render distance) + counters."""

    def __init__(self, port, name, view=32):
        self.rx = 0
        self.nchunks = 0
        self.chunks: dict[tuple[int, int], float] = {}
        self.radius = None
        self.view = view
        super().__init__(port, name)

    def _read(self, n):
        b = super()._read(n)
        self.rx += len(b)
        return b

    def _play(self, pid, r):
        if pid == 46:                                   # level_chunk_with_light: x, z ints first
            x, z = struct.unpack(">ii", r.d[r.p:r.p + 8])
            self.chunks[(x, z)] = time.time()
            self.nchunks += 1
            return
        if pid == 97:                                   # set_chunk_cache_radius
            self.radius = r.varint()
            return
        first = not self.loaded.is_set()
        super()._play(pid, r)
        if first and self.loaded.is_set():              # client_information (play 14): language, view distance, ...
            self.send(14, mcclient.string("en_us") + bytes([self.view]) + mcclient.varint(0) + b"\x01" + b"\x7f"
                      + mcclient.varint(1) + b"\x00\x01" + mcclient.varint(0))


# ---------------------------------------------------------------- server
class Server:
    def __init__(self, root: Path, view: int, sim: int, cores: str | None, seed: str, mem: str, jar: Path = JAR):
        self.root, self.port, self.rport = root, free_port(), free_port()
        self.password = "bench"
        root.mkdir(parents=True, exist_ok=True)
        (root / "config").mkdir(exist_ok=True)
        (root / "eula.txt").write_text("eula=true\n")
        (root / "server.properties").write_text("\n".join([
            f"server-port={self.port}", "server-ip=127.0.0.1", "online-mode=false", "enforce-secure-profile=false",
            f"view-distance={view}", f"simulation-distance={sim}", f"level-seed={seed}", "level-type=minecraft\\:normal",
            "max-players=40", "spawn-protection=0", "enable-rcon=true", f"rcon.port={self.rport}",
            f"rcon.password={self.password}", "gamemode=creative", "difficulty=easy", "white-list=false",
            "sync-chunk-writes=false"]) + "\n")
        (root / "config" / "paper-global.yml").write_text("proxies:\n  proxy-protocol: true\n")
        shutil.copy(SMP / "smp" / "config" / "config" / "paper-world-defaults.yml", root / "config" / "paper-world-defaults.yml")
        if (SMP / "smp" / "config" / "spigot.yml").exists():
            shutil.copy(SMP / "smp" / "config" / "spigot.yml", root / "spigot.yml")
        argv = [JAVA, f"-Xms{mem}", f"-Xmx{mem}", "-XX:+UseG1GC", "-jar", str(jar), "--nogui"]
        if cores:
            argv = ["taskset", "-c", cores] + argv
        logf = root / "bench.log"
        start = logf.stat().st_size if logf.exists() else 0       # the log is appended across restarts
        self.log = open(logf, "a")
        self.proc = subprocess.Popen(argv, cwd=root, stdin=subprocess.PIPE, stdout=self.log, stderr=subprocess.STDOUT)
        deadline = time.time() + 600
        while "Done (" not in logf.read_text(errors="replace")[start:]:
            if self.proc.poll() is not None or time.time() > deadline:
                raise RuntimeError("paper did not start; see " + str(root / "bench.log"))
            time.sleep(1)
        self.rcon = Rcon(self.rport, self.password)
        self.java_pid = self._java_pid()

    def _java_pid(self) -> int:
        out = subprocess.run(["pgrep", "-P", str(self.proc.pid)], capture_output=True, text=True).stdout.split()
        return int(out[0]) if out else self.proc.pid

    def cpu_seconds(self) -> float:
        f = open(f"/proc/{self.java_pid}/stat").read().rsplit(")", 1)[1].split()
        return (int(f[11]) + int(f[12])) / os.sysconf("SC_CLK_TCK")

    def mspt5(self) -> float | None:
        out = re.sub(r"§.", "", self.rcon.cmd("mspt"))
        nums = re.findall(r"(\d+(?:\.\d+)?)/(\d+(?:\.\d+)?)/(\d+(?:\.\d+)?)", out)
        return float(nums[0][0]) if nums else None        # first triple = last 5 s avg/min/max

    def stop(self):
        try:
            self.rcon.cmd("stop")
        except Exception:  # noqa: BLE001
            pass
        try:
            self.proc.wait(timeout=120)
        except subprocess.TimeoutExpired:
            self.proc.kill()
        self.log.close()


# ---------------------------------------------------------------- known terrain
def pregen(srv: Server, x0: int, x1: int, zs: list[float], half: int, log=print) -> float:
    """Generates the corridors |z - zc| <= half blocks, x0..x1 (forceload in 16x16-chunk squares, waiting for each),
    so the "known" runs load and send without generating. Returns chunks generated per second (a throughput figure)."""
    t0, n = time.time(), 0
    for zc in zs:
        for cx in range(x0 // 16, x1 // 16 + 1, 16):
            for cz in range(int(zc - half) // 16, int(zc + half) // 16 + 1, 16):
                bx, bz = cx * 16, cz * 16
                srv.rcon.cmd(f"forceload add {bx} {bz} {bx + 255} {bz + 255}")
                probes = [(bx, bz), (bx + 255, bz + 255), (bx, bz + 255), (bx + 255, bz), (bx + 128, bz + 128)]
                deadline = time.time() + 300
                while not all("passed" in srv.rcon.cmd(f"execute if loaded {x} 64 {z}") for x, z in probes):
                    if time.time() > deadline:
                        raise RuntimeError("pregen stalled")
                    time.sleep(0.5)
                srv.rcon.cmd(f"forceload remove {bx} {bz} {bx + 255} {bz + 255}")
                n += 256
        log(f"pregen: lane z={zc} done, {n} chunks, {n / (time.time() - t0):.1f}/s")
    return n / (time.time() - t0)


def loadavg() -> float:
    return float(open("/proc/loadavg").read().split()[0])


# ---------------------------------------------------------------- one run
def run(srv: Server, bots: list[Bot], lanes: list[tuple[float, float]], speed: float, direction: int, seconds: float,
        y: float = 160) -> dict:
    """Moves every bot along +x (direction 1) or -x from its lane's start; returns the measurements."""
    for b, (x, z) in zip(bots, lanes):
        srv.rcon.cmd(f"tp {b.name} {x} {y} {z}")
    time.sleep(8)                                            # settle around the start (initial load not counted)
    rx0 = [b.rx for b in bots]
    ch0 = [b.nchunks for b in bots]
    cpu0, t0 = srv.cpu_seconds(), time.time()
    mspt, step, last_sample = [], speed * 0.25 * direction, 0.0
    pos = [x for x, _ in lanes]
    while time.time() - t0 < seconds:
        tick = time.time()
        for i, b in enumerate(bots):
            pos[i] += step
            srv.rcon.cmd(f"tp {b.name} {pos[i]:.2f} {y} {lanes[i][1]}")
        if tick - last_sample >= 5:
            last_sample = tick
            m = srv.mspt5()
            if m is not None:
                mspt.append(m)
        time.sleep(max(0.0, 0.25 - (time.time() - tick)))
    dt = time.time() - t0
    cpu = (srv.cpu_seconds() - cpu0) / dt
    # lead: how far ahead (in chunks, along the flight) the bot's lane has terrain, at the end
    leads = []
    for i, b in enumerate(bots):
        px, pz = int(pos[i] // 16), int(lanes[i][1] // 16)
        ahead = [(x - px) * direction for (x, z), at in list(b.chunks.items())
                 if at >= t0 and abs(z - pz) <= 1 and (x - px) * direction >= 0]
        leads.append(max(ahead) if ahead else 0)
    mspt.sort()
    return {
        "speed": speed, "seconds": round(dt, 1), "bots": len(bots),
        "mspt_median": statistics.median(mspt) if mspt else None,
        "mspt_p90": mspt[int(len(mspt) * 0.9)] if mspt else None, "mspt_max": max(mspt) if mspt else None,
        "cpu_cores": round(cpu, 2),
        "chunks_per_s_per_bot": round(statistics.mean((b.nchunks - c) / dt for b, c in zip(bots, ch0)), 1),
        "kib_per_s_per_bot": round(statistics.mean((b.rx - r) / dt / 1024 for b, r in zip(bots, rx0)), 1),
        "lead_chunks": leads, "radius": [b.radius for b in bots], "online": sum(not b.closed for b in bots),
        "machine_load": loadavg(),
    }


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--distances", type=int, nargs="+", default=[8, 10, 12, 14, 16])
    ap.add_argument("--bots", type=int, default=4)
    ap.add_argument("--walkers", type=int, default=8)
    ap.add_argument("--cores", default="0-3", help="taskset CPU list for Paper ('' = all)")
    ap.add_argument("--mem", default="6G")
    ap.add_argument("--jar", default=str(JAR))
    ap.add_argument("--seconds", type=float, default=60)
    ap.add_argument("--fly", type=float, default=30.0, help="blocks/s (elytra with rockets ~30, minecart/car similar)")
    ap.add_argument("--walk", type=float, default=5.6, help="blocks/s (sprinting)")
    ap.add_argument("--dir", default=str(Path(os.environ.get("TMPDIR", "/tmp")) / "view-bench"))
    ap.add_argument("--out", default="view-bench.json")
    a = ap.parse_args()
    root = Path(a.dir)
    shutil.rmtree(root, ignore_errors=True)
    seed = str(random.randrange(1 << 40))
    report = {"seed": seed, "cores": a.cores, "runs": []}
    known_len = int(a.fly * a.seconds * 0.5)
    known_lanes = [(float(known_len), -8000.0 - i * 1100.0) for i in range(a.bots)]
    srv = Server(root, 4, 4, a.cores or None, seed, a.mem, Path(a.jar))
    try:
        report["pregen_chunks_per_s"] = round(pregen(srv, -32, known_len + 32, [z for _, z in known_lanes], 17 * 16), 1)
    finally:
        srv.stop()
    print(json.dumps({"pregen_chunks_per_s": report["pregen_chunks_per_s"]}), flush=True)
    for k, d in enumerate(a.distances):
        srv = Server(root, d, 6, a.cores or None, seed, a.mem, Path(a.jar))   # same world each time, new lanes per distance
        try:
            n = max(a.bots, a.walkers)
            bots = [Bot(srv.port, f"bench{i}") for i in range(n)]
            for b in bots:
                if not b.loaded.wait(60):
                    raise RuntimeError(f"{b.name} did not join: {b.kicked}")
            # lanes 1100 blocks apart in z (no overlap even at 32 chunks), a new band of z per distance
            base_z = 4000 + k * 12000
            fly_lanes = [(0.0, base_z + i * 1100.0) for i in range(a.bots)]
            out = {"distance": d}
            out["fresh"] = run(srv, bots[:a.bots], fly_lanes, a.fly, 1, a.seconds)
            out["known"] = run(srv, bots[:a.bots], known_lanes, a.fly, -1, a.seconds * 0.5 - 10)   # inside the pregen
            walk_lanes = [(-20000.0, base_z + 5500 + i * 700.0) for i in range(a.walkers)]
            out["walk"] = run(srv, bots[:a.walkers], walk_lanes, a.walk, 1, a.seconds)
            for b in bots:
                b.close()
            report["runs"].append(out)
            print(json.dumps(out), flush=True)
        finally:
            srv.stop()
        Path(a.out).write_text(json.dumps(report, indent=1))
    return 0


if __name__ == "__main__":
    sys.exit(main())
