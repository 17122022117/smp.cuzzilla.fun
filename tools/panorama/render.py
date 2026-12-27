#!/usr/bin/env python3
"""Builds one title-screen set in a throwaway world and photographs it as six 90-degree faces, with our own client.

  SMP_GPU=1 SMP_STACK=stack-panorama SMP_SITE=<built client site> \\
    tools/heavy.sh client/test/.venv/bin/python tools/panorama/render.py harbour ruins skyline --out <folder>

The world is made here and deleted on the next run: a data pack with one dimension per set (its own sky, fog, moon and
light colours, nothing moving) plus the set as vanilla structure files (sets/<name>.py -> voxels.Canvas.export). It has no
link to any real world or seed. Writes <out>/<set>/raw/f<face>_<shot>.png; finish.py picks, joins and grades them.
Faces are numbered like the game's: 0 front, 1 +90 yaw, 2 +180, 3 +270, 4 up, 5 down.
"""
from __future__ import annotations

import argparse
import importlib
import json
import os
import shutil
import sys
import time
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
TEST = REPO / "client" / "test"
sys.path[:0] = [str(REPO / "tools"), str(TEST)]
os.environ.setdefault("SMP_STACK", "stack-panorama")
import stack as stack_mod  # noqa: E402
from conftest import SITE, Game  # noqa: E402

DATA_VERSION, PACK_FORMAT = 5023, 121              # 26.3 (version.json: world_version, pack_version.data_major)
VIEW = 24                                          # chunks: past the set's corners (362 blocks), or the game's own edge fog flattens them
FACES = ((0, 0), (90, 0), (180, 0), (270, 0), (0, -90), (0, 90))
OPTIONS = ("version:5023", 'graphicsPreset:"custom"', f"renderDistance:{VIEW}", 'renderClouds:"false"', "fov:0.5", "fovEffectScale:0.0",
           "bobView:false", "gamma:0.0", "mipmapLevels:4", "ao:true", "guiScale:1", "tutorialStep:none", "entityShadows:false",
           "biomeBlendRadius:2", "hideLightningFlashes:true", "particles:2", "chatVisibility:2")


def write_pack(folder: Path, name: str, env: dict) -> None:
    """The data pack: a dimension type whose sky and light are constants (no timeline: nothing moves with the time of
    day), a biome for the water and plant colours, and the dimension itself."""
    data = folder / "data" / "smpset"
    layers = [{"block": f"minecraft:{b}", "height": n} for b, n in env["layers"]]
    attributes = {"visual/sky_color": env["sky"], "visual/fog_color": env["fog"], "visual/fog_start_distance": env["fog_start"],
                  "visual/fog_end_distance": env["fog_end"], "visual/sky_fog_end_distance": env["sky_fog_end"],
                  "visual/sun_angle": 180.0, "visual/moon_angle": env["moon_angle"], "visual/star_angle": env["star_angle"],
                  "visual/star_brightness": env["stars"], "visual/moon_phase": env["moon_phase"],
                  "visual/sky_light_color": env["sky_light"], "visual/sky_light_factor": env["sky_light_factor"],
                  "visual/ambient_light_color": env["ambient"], "visual/block_light_tint": env["block_light"],
                  "gameplay/sky_light_level": 4.0}
    files = {
        folder / "pack.mcmeta": {"pack": {"description": "title screen set", "min_format": PACK_FORMAT, "max_format": PACK_FORMAT}},
        data / "dimension_type" / f"{name}.json": {
            "ambient_light": 0.0, "has_fixed_time": True, "has_skylight": True, "has_ceiling": False, "has_ender_dragon_fight": False,
            "coordinate_scale": 1.0, "min_y": -64, "height": 384, "logical_height": 384, "infiniburn": "#minecraft:infiniburn_overworld",
            "monster_spawn_block_light_limit": 0, "monster_spawn_light_level": 0,
            "attributes": {f"minecraft:{k}": v for k, v in attributes.items()}},
        data / "worldgen" / "biome" / f"{name}.json": {
            "has_precipitation": False, "temperature": 0.5, "downfall": 0.5, "carvers": [], "features": [],
            "effects": {"water_color": env["water"], "grass_color": env["grass"], "foliage_color": env["foliage"]}},
        data / "dimension" / f"{name}.json": {
            "type": f"smpset:{name}",
            "generator": {"type": "minecraft:flat", "settings": {"biome": f"smpset:{name}", "features": False, "lakes": False,
                                                                 "layers": layers, "structure_overrides": []}}},
    }
    for f, d in files.items():
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_text(json.dumps(d, indent=1) + "\n")


class SetStack(stack_mod.Stack):
    """The usual test stack, with a bare Paper: no plugins, our data pack in a fresh world."""

    def __init__(self, site, mods):
        super().__init__(site)
        self.mods, self.tiles = mods, {}

    def write_configs(self):
        super().write_configs()
        s = stack_mod.STACK / "paper"
        shutil.rmtree(s / "plugins")
        (s / "plugins").mkdir()
        (s / "config" / "paper-world-defaults.yml").unlink()          # no anti-xray: it would swap blocks
        for w in s.glob("world*"):
            shutil.rmtree(w)
        p = s / "server.properties"
        p.write_text(p.read_text().replace("view-distance=4", f"view-distance={VIEW + 1}", 1).replace("simulation-distance=4", "simulation-distance=3"))
        pack = s / "world" / "datapacks" / "set"
        for name, mod in self.mods.items():
            write_pack(pack, name, mod.ENV)
            canvas = mod.build()
            canvas.hollow()
            self.tiles[name] = canvas.export(pack / "data" / "smpset" / "structure" / name, DATA_VERSION)
            print(f"{name}: {int((canvas.v > 0).sum())} blocks, {len(canvas.names) - 1} kinds, {len(self.tiles[name])} tiles", flush=True)

    def run(self, cmd: str, good: tuple[str, ...], tries: int = 60) -> None:
        """A console command that must answer with one of `good` (a chunk may still be loading: again, for a while)."""
        paper = self.procs["paper"]
        for _ in range(tries):
            since = len(paper.lines)
            paper.send(cmd)
            for _ in range(200):
                answer = [l for l in paper.lines[since:] if any(w in l for w in good)]
                refused = [l for l in paper.lines[since:] if "not loaded" in l]
                if answer or refused:
                    break
                time.sleep(0.05)
            if answer:
                return
            time.sleep(0.5)
        raise RuntimeError(f"{cmd}: {paper.lines[since:]}")

    def place(self, name):
        dim = f"execute in smpset:{name} run "
        for x in (-256, 0):
            for z in (-256, 0):
                self.run(f"{dim}forceload add {x} {z} {x + 255} {z + 255}", ("force loaded",))
        for t, x, y, z in self.tiles[name]:
            self.run(f"{dim}place template smpset:{name}/{t} {x} {y} {z}", ("Loaded template", "Generated template", f"{name}/{t}"))


def photograph(g, paper, name, mod, out, size, shots) -> None:
    raw = out / "raw"
    shutil.rmtree(raw, ignore_errors=True)
    raw.mkdir(parents=True)
    x, y, z = mod.CAMERA

    def look(face):
        yaw, pitch = FACES[face]
        yaw = (yaw + mod.YAW + 180) % 360 - 180
        paper.send(f"execute in smpset:{name} run tp {stack_mod.PLAYER_NAME} {x} {y - 1.62:.4f} {z} {yaw} {pitch}")

    look(0)
    g.page.wait_for_timeout(4000)
    last = None
    for i in range(80):                                          # until every chunk is there: two rounds without a change
        sizes = []
        for f in range(6):
            look(f)
            g.page.wait_for_timeout(700)
            sizes.append(len(g.page.screenshot(type="png")))
        if last and all(abs(m - n) < 0.006 * n for m, n in zip(sizes, last)) and i > 5:
            break
        last = sizes
    print(f"{name}: settled after {i + 1} rounds, {sizes}", flush=True)
    for f in range(6):
        look(f)
        g.page.wait_for_timeout(1200)
        for n in range(shots):
            g.page.screenshot(path=str(raw / f"f{f}_{n:02d}.png"))
            g.page.wait_for_timeout(230)


def main() -> None:
    a = argparse.ArgumentParser()
    a.add_argument("sets", nargs="+")
    a.add_argument("--out", required=True, type=Path, help="gets a folder per set")
    a.add_argument("--size", type=int, default=2048)
    a.add_argument("--shots", type=int, default=8)
    a = a.parse_args()
    mods = {n: importlib.import_module(f"panorama.sets.{n}") for n in a.sets}
    s = SetStack(SITE, mods)
    from playwright.sync_api import sync_playwright
    try:
        s.start()
        paper = s.procs["paper"]
        s.run("gamerule spawn_mobs false", ("spawn_mobs",)), s.run("tick freeze", ("frozen",))
        for n in mods:
            s.place(n)
        with sync_playwright() as p:
            b = p.chromium.launch(args=["--use-angle=vulkan", "--enable-features=Vulkan", "--ignore-gpu-blocklist", "--enable-gpu", "--mute-audio"])
            ctx = b.new_context(viewport={"width": a.size, "height": a.size})
            ctx.add_cookies([s.cookie()])
            ctx.add_init_script("localStorage.setItem('minecraft_web:defaults', '3'); if (!localStorage.getItem('mc:/options.txt'))"
                                f" localStorage.setItem('mc:/options.txt', {json.dumps(chr(10).join(OPTIONS) + chr(10))});")
            g = Game(ctx.new_page(), s.base).open()
            g.wait_until(lambda: g.in_world, "being in the world", 300000)
            paper.send(f"gamemode spectator {stack_mod.PLAYER_NAME}")
            g.page.wait_for_timeout(1500)
            g.page.keyboard.press("F1")
            canvas = g.js("() => { const c = document.getElementById('game_frame'); return [c.width, c.height]; }")
            assert canvas == [a.size, a.size], canvas
            for n, mod in mods.items():
                photograph(g, paper, n, mod, a.out / n, a.size, a.shots)
            b.close()
    finally:
        s.stop()


if __name__ == "__main__":
    main()
