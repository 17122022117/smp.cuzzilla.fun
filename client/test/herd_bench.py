"""What animal stacking and the monster cap save, on this machine (a comparison, not the homelab's numbers).

  SMP_STACK=stack-stacking tools/heavy.sh client/test/.venv/bin/python client/test/herd_bench.py cows|mobs [seconds]

cows: 200 cows in 8 fenced pens (25 to a chunk) around one player, tick time with stacking off, then on.
mobs: a normal world at night, simulation distance 6 like production, one player: how many monsters there are and the tick
time, for several spawn limits (paper-world-defaults.yml entities.spawning.spawn-limits.monster).
Prints one line per setting.
"""
import re
import shutil
import sys
import time
from pathlib import Path

import yaml

sys.path.insert(0, str(Path(__file__).resolve().parent))
import stack as stack_mod  # noqa: E402
from mcclient import McClient  # noqa: E402
from qol_fixtures import ANSI, GROUND, WORLD, Console, QolStack  # noqa: E402

BOT = "benchbot"


def ticks(con, seconds):
    """Average, P50 and P95 tick time over the last 100 ticks, sampled every 5 s."""
    out = []
    for _ in range(seconds // 5):
        time.sleep(5)
        since = con.mark
        con.run("tick query", expect=r"P99", timeout=20)
        text = " ".join(ANSI.sub("", x) for x in con.proc.lines[since:])
        avg = re.search(r"[Aa]verage time per tick: ([\d.]+)", text)
        p = re.search(r"P50: ([\d.]+)ms.*?P95: ([\d.]+)ms", text)
        out.append((float(avg.group(1)), float(p.group(1)), float(p.group(2))))
    return tuple(round(sum(x[i] for x in out) / len(out), 2) for i in range(3))


def bot(s, con, x, y, z):
    c = McClient(s.ports["velocity"], BOT, ())
    assert c.loaded.wait(60), c.kicked
    con.run(f"gamemode survival {BOT}")
    for e in ("resistance", "regeneration", "fire_resistance", "saturation"):
        con.run(f"effect give {BOT} {e} infinite 4 true")
    con.run(f"execute in minecraft:overworld run tp {BOT} {x} {y} {z}")
    return c


def cows(seconds):
    s = Bench(Path("/nonexistent"))
    s.start()
    con = s.console
    try:
        bot(s, con, 8, GROUND, 8)
        spots = [(dx * 16 + 8, dz * 16 + 8) for dx in (-1, 0, 1) for dz in (-1, 0, 1) if (dx, dz) != (0, 0)]
        for x, z in spots:
            con.run(f"fill {x - 4} {GROUND} {z - 4} {x + 4} {GROUND} {z + 4} oak_fence")
            con.run(f"fill {x - 3} {GROUND} {z - 3} {x + 3} {GROUND} {z + 3} air")
        time.sleep(1)
        priv = s.private.read_text()
        cfg = yaml.safe_load(priv)
        cfg["animal-stacking"] = {"enabled": False}
        s.private.write_text(yaml.safe_dump(cfg))
        con.run("smppolish reload", expect="reloaded")
        print("empty pens", ticks(con, seconds), flush=True)
        def herd():
            for x, z in spots:
                for i in range(25):
                    con.run(f"summon cow {x - 2 + i % 5 + 0.5} {GROUND} {z - 2 + i // 5 + 0.5} {{variant:\"minecraft:temperate\"}}")
            time.sleep(15)

        herd()

        def n():
            return [con.test("state", "herd-count", WORLD, 8, 8, 40)[k] for k in ("total", "entities")]
        print("200 cows apart", n(), ticks(con, seconds), flush=True)
        s.private.write_text(priv)
        con.run("smppolish reload", expect="reloaded")
        for _ in range(8):
            con.test("state", "herd-look")
            con.clock(61)
            time.sleep(3)
        print("200 cows stacked", n(), ticks(con, seconds), flush=True)
        con.run(f"fill -20 {GROUND} -20 36 {GROUND} 36 air")
        for _ in range(4):
            con.run("kill @e[type=!player]")
            time.sleep(0.5)
        herd()
        print("200 cows on a meadow, stacking on", n(), ticks(con, seconds), flush=True)
    finally:
        s.stop()


class Bench(QolStack):
    def write_configs(self):
        super().write_configs()
        with (stack_mod.STACK / "paper" / "server.properties").open("a") as f:
            f.write("\nallow-flight=true\n")               # (the bot sends no movement: a kick for floating)


class Wild(Bench):
    limit = 70

    def write_configs(self):
        super().write_configs()
        paper = stack_mod.STACK / "paper"
        f = paper / "server.properties"
        t = f.read_text().replace("level-type=minecraft\\:flat", "level-type=minecraft\\:normal")
        f.write_text(re.sub(r"(?m)^(view|simulation)-distance=.*$", lambda m: f"{m.group(1)}-distance={8 if m.group(1) == 'view' else 6}", t)
                     + "level-seed=26\n")
        w = paper / "config" / "paper-world-defaults.yml"
        cfg = yaml.safe_load(w.read_text())
        cfg.setdefault("entities", {}).setdefault("spawning", {}).setdefault("spawn-limits", {})["monster"] = self.limit
        w.write_text(yaml.safe_dump(cfg))


def mobs(seconds):
    for limit in (70, 50, 40, 0):
        s = Wild(Path("/nonexistent"))
        s.limit = limit
        s.start()
        con = s.console
        try:
            for line in ("difficulty normal", "gamerule spawn_mobs true", "time set 18000"):
                con.run(line)
            c = bot(s, con, -110, 200, 0)
            time.sleep(20)
            con.run(f"execute in minecraft:overworld run spreadplayers -110 0 0 40 false {BOT}", expect="Spread 1")
            time.sleep(90)                       # (the cap fills up)
            assert not c.kicked and not c.closed, c.kicked
            seen = [con.test("state", "monsters")]
            ms = ticks(con, seconds)
            seen.append(con.test("state", "monsters"))
            print(f"limit {limit}: ms {ms}, monsters {seen}", flush=True)
        finally:
            s.stop()


if __name__ == "__main__":
    {"cows": cows, "mobs": mobs}[sys.argv[1]](int(sys.argv[2]) if len(sys.argv) > 2 else 60)
