#!/usr/bin/env python3
"""Can the browser client keep the terrain ahead loaded at car speeds? (cars plan, docs/CARS-PLAN.md § World loading)

A real local stack (gateway, Velocity, Paper with the season's world settings: normal terrain, structures, view
distance 10) and one real browser player. The player hangs in spectator mode 20 blocks above the land (following it), looking
ahead and 45° down so the view is ground for ~110 blocks once loaded, and is moved by the server at 20/25/30/35 blocks/s in a straight line, on
fresh terrain (never generated) and on terrain Chunky generated beforehand. Once a second a screenshot is read: the share of the
view showing the unloaded colour (the sky/fog colour where ground should be). Standing still gives the baseline (fog
beyond the client's render distance at the top edge); anything above it while moving is terrain that hasn't arrived.

    SMP_STACK=stack-n SMP_SITE=<site> .venv/bin/python carspeed.py [--speeds 20,25,30,35] [--seconds 20]

Results go to <stack>/carspeed.json and are printed. The colour share is only indicative (oceans and dark biomes fool
it): look at the frames in <stack>/carspeed-shots/ (delete the folder between runs, frames are numbered per run).
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import statistics
import sys
import threading
import time
from pathlib import Path

from PIL import Image
from playwright.sync_api import sync_playwright

os.environ.setdefault("SMP_STACK", "stack-n")
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import stack as stack_mod  # noqa: E402
from conftest import Game  # noqa: E402

Y = 150            # where a lane starts; the camera then follows the land 20 blocks above it (a driver's view, raised)
PITCH = 45         # looking down and ahead: the view reaches ~110 blocks ahead, the ground when everything is loaded
FOLLOW = "positioned over motion_blocking"
PREGEN_Z = 0       # the pre-generated lane; fresh lanes are far away from it and from each other
FRESH_Z = 4000


class CarStack(stack_mod.Stack):
    def write_configs(self):
        super().write_configs()
        s = stack_mod.STACK / "paper"
        props = (s / "server.properties").read_text().splitlines()
        keep = [l for l in props if not l.startswith(("level-type", "generate-structures", "view-distance",
                                                       "simulation-distance", "level-name", "level-seed"))]
        keep += ["level-type=minecraft\\:normal", "generate-structures=true", "view-distance=10",
                 "simulation-distance=6", "level-name=carworld", "level-seed=smp-cars-bench"]
        (s / "server.properties").write_text("\n".join(keep) + "\n")
        shutil.copy(stack_mod.STACK / "jars" / "Chunky.jar", s / "plugins" / "Chunky.jar")


def void_share(png: Path, void_rgb) -> float:
    """Share (%) of the view showing the unloaded colour (sampled on a grid)."""
    im = Image.open(png).convert("RGB").resize((160, 90))
    px = list(im.getdata())
    hit = sum(abs(r - void_rgb[0]) <= 12 and abs(g - void_rgb[1]) <= 12 and abs(b - void_rgb[2]) <= 12 for r, g, b in px)
    return round(100 * hit / len(px), 1)


def main():
    a = argparse.ArgumentParser()
    a.add_argument("--speeds", default="20,25,30,35")
    a.add_argument("--seconds", type=float, default=20)
    a.add_argument("--length", type=int, default=1200, help="pre-generated lane length (blocks)")
    o = a.parse_args()
    speeds = [float(v) for v in o.speeds.split(",")]
    site = Path(os.environ["SMP_SITE"])
    st = stack_mod.STACK
    shutil.rmtree(st / "paper" / "carworld", ignore_errors=True)   # fresh terrain every run
    s = CarStack(site)
    s.start()
    con = s.procs["paper"]
    name = stack_mod.PLAYER_NAME
    out = {"load_start": open("/proc/loadavg").read().split()[:3], "runs": []}
    shots = st / "carspeed-shots"
    shutil.rmtree(shots, ignore_errors=True)                       # frames of an earlier run would mix in
    shots.mkdir()
    try:
        # the pre-generated lane: one strip per speed, long enough for the run, ±200 blocks wide
        lane = max(speeds) * o.seconds + 400
        con.send("chunky world carworld")
        con.send("chunky shape rectangle")
        con.send(f"chunky center {int(lane / 2)} {PREGEN_Z}")
        con.send(f"chunky radius {int(lane / 2) + 200} 220")
        mark = len(con.lines)
        con.send("chunky start")
        con.wait_for("Task finished", timeout=1800, since=mark)
        with sync_playwright() as p:
            gpu = ["--use-angle=vulkan", "--enable-features=Vulkan", "--ignore-gpu-blocklist", "--enable-gpu"] \
                if os.environ.get("SMP_GPU") == "1" else ["--enable-unsafe-swiftshader", "--use-angle=swiftshader", "--ignore-gpu-blocklist"]
            b = p.chromium.launch(args=gpu)
            ctx = b.new_context(viewport={"width": 1280, "height": 720})
            ctx.add_cookies([s.cookie()])
            g = Game(ctx.new_page(), s.base)
            g.open()
            g.wait_until(lambda: g.in_world, "being in the world")
            g.page.wait_for_timeout(3000)
            con.send(f"gamemode spectator {name}")
            con.send("gamerule doDaylightCycle false")
            con.send("time set noon")
            con.send("weather clear")
            g.page.keyboard.press("F1")                              # no HUD in the reading
            # the unloaded colour: right after a jump into never-seen terrain, the whole view is unloaded
            con.send(f"tp {name} 200000 {Y} 200000 -90 {PITCH}")
            g.page.wait_for_timeout(400)
            v0 = st / "carspeed-shots" / "void.png"
            g.page.screenshot(path=str(v0))
            im = Image.open(v0).convert("RGB")
            void_rgb = im.getpixel((im.size[0] // 2, im.size[1] // 2))
            out["void_rgb"] = void_rgb
            for terrain, z in (("pregenerated", PREGEN_Z), ("fresh", FRESH_Z)):
                for i, v in enumerate(speeds):
                    lane_z = z + (i * 1200 if terrain == "fresh" else 0)
                    con.send(f"tp {name} 0 {Y} {lane_z} -90 {PITCH}")         # yaw -90: facing +x
                    g.page.wait_for_timeout(3000)
                    con.send(f"execute as {name} at @s {FOLLOW} run tp @s ~ ~20 ~")
                    g.page.wait_for_timeout(1000)
                    if terrain == "fresh":
                        g.page.wait_for_timeout(15000)                       # the start area loads fully first
                    else:
                        g.page.wait_for_timeout(8000)
                    base = []
                    for k in range(3):
                        f = shots / f"{terrain}-{int(v)}-still{k}.png"
                        g.page.screenshot(path=str(f))
                        base.append(void_share(f, void_rgb))
                        g.page.wait_for_timeout(500)
                    step = v / 20
                    mark = len(con.lines)
                    moved = [0]
                    stop = threading.Event()

                    def drive():                              # the server moves the player 20× a second, on its own clock
                        t0 = time.time()
                        while not stop.is_set():
                            due = t0 + moved[0] * 0.05
                            if time.time() < due:
                                time.sleep(due - time.time())
                            con.send(f"execute as {name} at @s {FOLLOW} run tp @s ~{step:.3f} ~20 ~")
                            moved[0] += 1

                    t0 = time.time()
                    th = threading.Thread(target=drive, daemon=True)
                    th.start()
                    readings = []
                    while time.time() - t0 < o.seconds:
                        time.sleep(max(0.0, t0 + len(readings) + 1 - time.time()))
                        f = shots / f"{terrain}-{int(v)}-{len(readings):02d}.png"
                        g.page.screenshot(path=str(f))
                        readings.append(void_share(f, void_rgb))
                    stop.set()
                    th.join()
                    n = moved[0]
                    real_speed = n * step / (time.time() - t0)
                    behind = sum("Can't keep up" in l for l in con.lines[mark:])
                    m2 = len(con.lines)
                    con.send("mspt")
                    time.sleep(1.5)
                    mspt = " ".join(re.sub(r"\x1b\[[0-9;]*m|§.", "", l) for l in con.lines[m2:])
                    nums = [float(x) for x in re.findall(r"(\d+\.\d+)", mspt.split("1m:")[-1])][:3]
                    run = {"terrain": terrain, "speed": v, "real_speed": round(real_speed, 1),
                           "still_void_pct": statistics.median(base), "moving_void_pct": readings,
                           "max_void_pct": max(readings) if readings else None,
                           "median_void_pct": statistics.median(readings) if readings else None,
                           "mspt_5s_avg_min_max": nums, "cant_keep_up": behind,
                           "load": open("/proc/loadavg").read().split()[:3]}
                    out["runs"].append(run)
                    print(json.dumps(run), flush=True)
            ctx.close()
            b.close()
    finally:
        s.stop()
        (st / "carspeed.json").write_text(json.dumps(out, indent=1))
    print(json.dumps(out, indent=1))


if __name__ == "__main__":
    main()
