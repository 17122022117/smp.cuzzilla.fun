"""What a /trade costs the server's main thread: one Paper with our plugin and production's configs (herd_bench.py's server), two bare protocol
clients, 16 full shulker boxes from each side (the biggest trade there is). Only the standard library, so it also runs on a test PC.

  trade_bench.py <folder> <jdk> [times]        folder: paper.jar, smp-polish.jar, tickbench.jar (like alarm_bench.py)

swap = two saves of each player and two writes of trades.yml, each through to the disk. click = noting both offers after a click.
"""
import json
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import herd_bench as hb  # noqa: E402


def main():
    d, jdk, times = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve(), int(sys.argv[3]) if len(sys.argv) > 3 else 60
    s = hb.Server(d, jdk, flat=True)
    try:
        s.wait(r"Done \(", timeout=900)
        for i in range(2):
            s.join(i, 4 * i, hb.GROUND, 0)
            time.sleep(2.5)
        s.test("state", "trade-cost", "bench0", "bench1", 20)         # warm
        time.sleep(3)
        print(json.dumps(s.test("state", "trade-cost", "bench0", "bench1", times)), flush=True)
    finally:
        s.stop()


if __name__ == "__main__":
    main()
