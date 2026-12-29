#!/usr/bin/env python3
"""The laps really driven on the racing server, per track and car, beside the medal times in force: what the times are set by.
Read-only, and no player names in the output. On the homelab: ./ops.sh race-laps

    tools/race_laps.py <the racing server's data folder>

Every player's first valid time trial lap and best come from the server's logs (a first lap is always a "best", which is logged), the count
of medals from its records file. Laps that were no improvement are in neither.
"""
import collections
import gzip
import json
import re
import statistics
import sys
from pathlib import Path

LINE = re.compile(r"race: time trial (?:best|record) (\S+) (\S+) (\S+) (\d+\.\d+) \(")
RESET = re.compile(r"race: (\S+) × (\S+): new layout, the old board is archived")


def laps(data):
    """{(track, car): {player: [every new best, in order]}} since that board last started over."""
    out = collections.defaultdict(lambda: collections.defaultdict(list))
    old = [f for f in (data / "logs").glob("*.log.gz")]
    # 2026-12-29-3.log.gz: by day, then by number
    old.sort(key=lambda f: (f.name[:10], int(re.search(r"-(\d+)\.log", f.name).group(1))) if re.match(r"\d{4}-\d\d-\d\d-\d+\.log", f.name) else ("", 0))
    for f in old + [data / "logs" / "latest.log"]:
        if not f.is_file():
            continue
        with (gzip.open if f.suffix == ".gz" else open)(f, "rt", encoding="utf-8", errors="replace") as lines:
            for l in lines:
                if m := RESET.search(l):
                    out.pop((m[1], m[2]), None)
                elif m := LINE.search(l):
                    out[m[1], m[2]][m[3]].append(float(m[4]))
    return out


def medal(lap, times):
    return next((n for n, t in zip(("gold", "silver", "bronze"), times) if lap <= t), "none")


def count(values, times):
    c = collections.Counter(medal(v, times) for v in values)
    return " ".join(f"{c[n]}" for n in ("gold", "silver", "bronze", "none"))


def report(data):
    own = data / "plugins" / "SmpPolish"

    def read(name):
        return json.loads((own / name).read_text()) if (own / name).is_file() else {}
    times, kept, driven = read("race-medal-times.json"), read("race-records.json").get("medals") or {}, laps(data)
    out = ["seconds; the counts are: gold silver bronze none, by the times in force now",
           f"{'track':12} {'car':16} {'gold':>7} {'silver':>7} {'bronze':>7} | {'drivers':>7} {'first lap':>9} {'counts':>10} | {'best':>7} {'median':>7} {'counts':>10} | medals held"]
    for track, car in sorted({(t, c) for t, cars in times.items() for c in cars} | set(driven)):
        t, who = times.get(track, {}).get(car), driven.get((track, car), {})
        row = f"{track:12} {car:16} " + (" ".join(f"{x:7.1f}" for x in t) if t else f"{'-':>7} {'-':>7} {'-':>7}") + f" | {len(who):7} "
        if who:
            first, best = [v[0] for v in who.values()], [min(v) for v in who.values()]
            row += (f"{statistics.median(first):9.2f} {count(first, t) if t else '':>10} | {min(best):7.2f} {statistics.median(best):7.2f} "
                    f"{count(best, t) if t else '':>10} | ")
        else:
            row += f"{'':9} {'':10} | {'':7} {'':7} {'':10} | "
        held = collections.Counter(m.lower() for m in kept.get(track, {}).get(car, {}).values())
        out.append((row + ", ".join(f"{held[m]} {m}" for m in ("gold", "silver", "bronze") if held[m])).rstrip(" |"))
    return "\n".join(out)


if __name__ == "__main__":
    if len(sys.argv) != 2 or not Path(sys.argv[1]).is_dir():
        sys.exit(__doc__)
    print(report(Path(sys.argv[1])))
