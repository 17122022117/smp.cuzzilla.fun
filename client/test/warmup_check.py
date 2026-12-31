"""The warm-up of the first hit and the first death (Warmup.java) on a real server: it runs, and nothing is left of it.

  warmup_check.py <folder> <jdk>      the folder is herd_bench.py's

Starts: nobody comes; somebody knocks all the time; told to stop and killed in the middle of it, then started once more; as each of the side servers.
"""
import json
import os
import re
import subprocess
import sys
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import herd_bench  # noqa: E402
from herd_bench import PORT, Player, Server  # noqa: E402

bad = []


def check(ok, what):
    print("ok " if ok else "BAD", what, flush=True)
    if not ok:
        bad.append(what)


def warm(s):
    return [json.loads(x.split("SMPWARM ")[1]) for x in s.lines if "SMPWARM " in x]


def again(s, ready=True):
    """The same server once more, with everything it has kept."""
    s.lines.clear()
    s.p = subprocess.Popen(s.p.args, cwd=s.s, env=dict(os.environ, SMP_POLISH_PRIVATE=str(s.d / "polish-private.yml"), SMP_POLISH_TEST="1"), text=True, bufsize=1,
                           stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    threading.Thread(target=s._pump, daemon=True).start()
    if ready:
        s.wait(r"Done \(", timeout=300)


def left(s, when):
    n = s.run("execute if entity @e[type=!player]", r"(?i)test (passed|failed)(?:, count: (\d+))?")
    check(n.group(1) == "failed", f"{when}: no entity in any world ({n.group(0)})")
    graves = s.s / "plugins" / "SmpPolish" / "graves.yml"
    check(not graves.exists() or "items" not in graves.read_text(), f"{when}: no grave")
    for folder in ("stats", "playerdata", "players"):
        files = [str(p.relative_to(s.s)) for p in (s.s / "world").rglob("*") if p.is_file() and folder in p.relative_to(s.s / "world").parts]
        check(not files or bool(s.joined), f"{when}: nobody's {folder} ({files[:3]})")
    odd = [x for x in s.lines if re.search(r"(?i)mannequin|warm-up|exception|\bnobody\b|died|was slain", x) and "SMPWARM" not in x]
    check(not odd, f"{when}: not a word in the log ({odd[:3]})")


def start(d, jdk):
    s = Server(d, jdk, flat=True)
    s.joined = False
    s.wait(r"Done \(", timeout=900)
    return s


def calm(s):
    s.run("gamerule spawn_mobs false")
    s.run("execute in minecraft:overworld run forceload add 0 0")


def ran(s, when, died=True):
    """Once, and before the server said it was ready (it lets nobody in before that)."""
    ready = next(i for i, x in enumerate(s.lines) if re.search(r"Done \(", x))
    at = [i for i, x in enumerate(s.lines) if "SMPWARM " in x]
    print(when, warm(s), s.lines[ready][-70:], flush=True)
    check(len(at) == 1 and at[0] < ready and warm(s)[0]["died"] == died, f"{when}: it ran once, before the server was ready")


def main():
    d, jdk = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve()
    if not (d / "tickbench.jar").exists():
        herd_bench.compile_plugin(d, jdk)
    s = start(d, jdk)
    try:
        ran(s, "nobody comes")
        calm(s)
        left(s, "nobody comes")
        s.stop()
        again(s)
        ran(s, "started again")
        calm(s)
        left(s, "started again")
    finally:
        s.stop()

    # somebody knocks again and again from before the server is there
    s = Server(d, jdk, flat=True)
    s.joined, c = True, None
    try:
        end = time.time() + 300
        while c is None and time.time() < end:
            try:
                c = Player(PORT, "bench0")
                if not c.loaded.wait(20):
                    c = None
            except OSError:
                time.sleep(0.02)
        check(c is not None and not c.kicked and not c.closed, "somebody who knocks all the time comes in")
        ran(s, "somebody knocks")
        calm(s)
        left(s, "somebody knocks")
    finally:
        s.stop()

    # stopped in the middle: the start is one stretch on the server's thread, so a polite stop comes after it; the hard one doesn't ask
    s = Server(d, jdk, flat=True)
    s.joined = False
    s.wait(r"Enabling SmpPolish", timeout=900)
    s.p.stdin.write("stop\n")
    s.p.stdin.flush()
    s.p.wait(300)
    again(s)
    calm(s)
    left(s, "told to stop while it started, started again")
    s.stop()
    # killed around it and in the middle of it (a world that is there already: killed while it is made, the game itself can't read it any more)
    s = start(d, jdk)
    s.stop()
    for before in (0.9, 0.6, 0.4, 0.2, 0.1, 0):
        again(s, ready=False)
        s.wait(r"Enabling SmpPolish", timeout=300)
        t0 = time.time()
        if before == 0.9:                                           # (this first time only to see when it comes)
            s.wait("SMPWARM", timeout=300)
            usual = time.time() - t0
            s.wait(r"Done \(", timeout=300)
            s.stop()
            again(s, ready=False)
            s.wait(r"Enabling SmpPolish", timeout=300)
            t0 = time.time()
        while time.time() - t0 < usual - before and not warm(s):
            time.sleep(0.002)
        if before == 0:
            s.wait("SMPWARM", timeout=300)
        s.p.kill()
        s.p.wait()
        time.sleep(0.5)
        print(f"killed {before} s before it is usually through ({usual:.2f} s after our plugin's start): through {len(warm(s))}, server ready {any('Done (' in x for x in s.lines)}", flush=True)
        again(s)
        calm(s)
        left(s, f"killed {before} s before its end, started again")
        s.stop()

    for kind in ("kitpvp", "fps", "race", "season0"):               # the side servers (without their maps); no fights on the last two
        s = start(d, jdk)
        s.stop()
        with open(d / "polish-private.yml", "a") as f:
            f.write(f"{kind}:\n  server: true\n")
        again(s)
        try:
            ran(s, kind, kind in ("kitpvp", "fps"))
            calm(s)
            left(s, kind)
        finally:
            s.stop()
    print("BAD:", bad, flush=True)
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
