#!/usr/bin/env python3
"""How fast can the server make new terrain, compared with how fast a car needs it? (cars plan, docs/CARS-PLAN.md)

Starts a standalone Paper with the season's world settings (normal world, structures, view distance 10, our
paper-*.yml), lets Chunky generate a long straight strip on a fresh world (the corridor a driving player needs), and
reads Chunky's own rate (chunks/s). Optionally runs Paper on a slice of the CPU (cores + a CPU quota) to stand in for a
weaker host.

    tools/chunkgen_bench.py <server dir> <paper.jar> <Chunky.jar> [--cores 0-3] [--quota 100%] [--length 4000]

The car side of the comparison is need_cps(): a player moving in a straight line at v blocks/s needs a new row of
(2*view+1) chunks every 16 blocks (diagonal: x sqrt 2).
"""
import argparse
import math
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

SMP = Path(__file__).resolve().parents[1]
JAVA = "/usr/lib/jvm/java-25-openjdk/bin/java"
RATE = re.compile(r"Processed: ([\d,]+) chunks \(([\d.]+)%\).*?Rate: ([\d.]+) cps")
DONE = re.compile(r"Task finished .*Processed: ([\d,]+) chunks")


def need_cps(speed: float, view: int = 10, diagonal: bool = False) -> float:
    """New chunks per second a player moving at `speed` blocks/s needs to keep a full view ahead."""
    return (2 * view + 1) * speed / 16 * (math.sqrt(2) if diagonal else 1)


def parse_rates(lines) -> list[float]:
    """Chunky's progress lines → the per-update rates (cps)."""
    return [float(m.group(3)) for m in map(RATE.search, lines) if m]


def setup(d: Path, paper: Path, chunky: Path) -> None:
    if (d / "world").exists():
        shutil.rmtree(d / "world")                       # fresh terrain every run (the point of the test)
    for w in ("world_nether", "world_the_end"):
        shutil.rmtree(d / w, ignore_errors=True)
    (d / "plugins").mkdir(parents=True, exist_ok=True)
    (d / "config").mkdir(exist_ok=True)
    shutil.copy(chunky, d / "plugins" / "Chunky.jar")
    shutil.copy(paper, d / "paper.jar")
    (d / "eula.txt").write_text("eula=true\n")
    (d / "server.properties").write_text("\n".join([
        "server-port=0", "server-ip=127.0.0.1", "online-mode=false", "level-type=minecraft\\:normal",
        "generate-structures=true", "view-distance=10", "simulation-distance=6", "level-seed=smp-cars-bench",
        "spawn-protection=0", "max-players=1"]) + "\n")
    glob = (SMP / "smp/config/config/paper-global.yml").read_text().replace("${CFG_FORWARDING_SECRET}", "bench")
    glob = glob.replace("enabled: true", "enabled: false", 1)   # proxies.velocity off: nobody joins, only Chunky runs
    (d / "config/paper-global.yml").write_text(glob)
    (d / "config/paper-world-defaults.yml").write_text((SMP / "smp/config/config/paper-world-defaults.yml").read_text())


def run(d: Path, cores: str | None, quota: str | None, length: int, timeout: float) -> dict:
    cmd = [JAVA, "-Xms2G", "-Xmx6G", "-jar", "paper.jar", "--nogui"]   # 6G like SMP_MEMORY
    if cores:
        cmd = ["taskset", "-c", cores] + cmd
    if quota:
        cmd = ["systemd-run", "--user", "--scope", "-q", "-p", f"CPUQuota={quota}"] + cmd
    p = subprocess.Popen(cmd, cwd=d, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    lines: list[str] = []

    def send(c):
        p.stdin.write(c + "\n")
        p.stdin.flush()

    def until(pat, t):
        end = time.time() + t
        while time.time() < end:
            line = p.stdout.readline()
            if not line:
                break
            lines.append(line)
            if re.search(pat, line):
                return line
        raise TimeoutError(pat)

    try:
        until(r"Done \(", 600)
        # a strip 2*view+1 chunks wide (336 blocks) and `length` blocks long, starting away from spawn's chunks
        send("chunky world world")
        send("chunky shape rectangle")
        send(f"chunky center {length // 2 + 512} 0")
        send(f"chunky radius {length // 2} 168")
        send("chunky silent false")
        send("chunky quiet 1")
        t0 = time.time()
        send("chunky start")
        done = until(r"Task finished", timeout)
        took = time.time() - t0
        send("stop")
        p.wait(120)
    finally:
        if p.poll() is None:
            p.kill()
    rates = parse_rates(lines)
    chunks = int(DONE.search(done).group(1).replace(",", ""))
    return {"chunks": chunks, "seconds": round(took, 1), "avg_cps": round(chunks / took, 1),
            "median_rate": sorted(rates)[len(rates) // 2] if rates else None, "samples": len(rates)}


def main():
    a = argparse.ArgumentParser()
    a.add_argument("dir", type=Path)
    a.add_argument("paper", type=Path)
    a.add_argument("chunky", type=Path)
    a.add_argument("--cores")
    a.add_argument("--quota")
    a.add_argument("--length", type=int, default=4000)
    a.add_argument("--timeout", type=float, default=1800)
    o = a.parse_args()
    setup(o.dir, o.paper, o.chunky)
    r = run(o.dir, o.cores, o.quota, o.length, o.timeout)
    print({**r, "cores": o.cores, "quota": o.quota, "load": open("/proc/loadavg").read().split()[:3]})
    for v in (20, 25, 30, 35):
        print(f"{v} b/s needs {need_cps(v):.1f} cps straight, {need_cps(v, diagonal=True):.1f} diagonal")


if __name__ == "__main__":
    sys.exit(main())
