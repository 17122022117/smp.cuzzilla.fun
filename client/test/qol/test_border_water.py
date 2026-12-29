"""What stands behind a base's border shows through it: water, ice, glass, texts, items (SmpWalls). Found 2026-12-28: the walls
wrote depth before the water was drawn, so all water behind one was missing, with and without a shader pack.
Read from the picture: every patch with the border off and on. SMP_SHADER=<pack file> (a site with the real packs): the same
water measurement under that pack, and pictures of everything.
"""
import io
import math
import os
import time
from pathlib import Path

import numpy as np
import pytest
from PIL import Image

from qol_fixtures import GROUND, stack_mod

from .test_bases_client import A, X, Z, border, home, in_hand, put_up  # noqa: F401 (home is a fixture)
from .test_thermal import FRAMES

SHADER = os.environ.get("SMP_SHADER", "")
TAG = SHADER.split("_")[0].split("-")[0] or "vanilla"
SHOTS = Path(os.environ.get("SMP_SHOTS") or stack_mod.STACK / "shots")
GLOW, SEE = np.array([0x8f, 0xd1, 0x9e]), 64 / 255       # BaseBorder's colour; its east wall is at X + 49 (radius 48)
IN = "execute in minecraft:overworld run "
FLOOR = {"water": (-22, -13), "ice": (-11, -4), "light_blue_stained_glass": (-2, 5), "bare": (7, 14)}      # z, each 11 blocks deep


@pytest.fixture
def scene(qol, home):
    pa, _ = home
    put_up(qol, pa)
    run = lambda c: qol.con.run(IN + c)
    run(f"forceload add {X - 16} {Z - 32} {X + 90} {Z + 80}")
    time.sleep(2)
    run(f"fill {X + 50} {GROUND - 2} {Z - 24} {X + 66} {GROUND - 1} {Z + 16} white_concrete")
    for what, (z0, z1) in FLOOR.items():
        if what != "bare":
            run(f"fill {X + 52} {GROUND - 1} {Z + z0} {X + 63} {GROUND - 1} {Z + z1} {what}")
    if SHADER:
        pa.g.js("(n) => window.__shaderPack(n)", SHADER)
        pa.g.wait_until(lambda: (pa.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active", "the pack", 90000)
        pa.page.wait_for_timeout(8000)
    qol.con.run("gamerule advance_time false")
    qol.con.run("weather clear")
    qol.con.run("time set noon")
    qol.con.run(f"gamemode spectator {A}")
    yield pa
    if SHADER:
        pa.g.js("(n) => window.__shaderPack(n)", "")
    run("kill @e[tag=wallscene]")
    run(f"fill {X + 50} {GROUND - 1} {Z - 24} {X + 66} {GROUND - 1} {Z + 16} grass_block")
    run(f"fill {X + 50} {GROUND - 2} {Z - 24} {X + 66} {GROUND - 2} {Z + 16} dirt")
    run(f"fill {X + 10} {GROUND} {Z + 64} {X + 45} {GROUND + 14} {Z + 64} air")
    qol.con.run("gamerule advance_time true")
    qol.con.run(f"gamemode survival {A}")


def show(qol, p, on):
    qol.scene.clear_inv(A)
    if on:
        in_hand(qol, p)
        p.key("1")
    for _ in range(80):
        if bool(border(qol, A).get("shown")) == on:
            break
        time.sleep(0.5)
    assert bool(border(qol, A).get("shown")) == on
    p.page.wait_for_timeout(1500)


class Eye:
    """A camera whose pixels can be looked up: a spectator always flies, which widens FOV 70 to 77."""
    def __init__(self, qol, p, x, y, z, yaw, pitch):
        self.p, self.at = p, np.array([x, y + 1.62, z])
        a, b = math.radians(yaw), math.radians(pitch)
        self.fwd = np.array([-math.sin(a) * math.cos(b), -math.sin(b), math.cos(a) * math.cos(b)])
        self.right = np.array([-math.cos(a), 0, -math.sin(a)])
        self.up = np.cross(self.right, self.fwd)
        qol.con.run(f"tp {A} {x:.3f} {y:.3f} {z:.3f} {yaw:.3f} {pitch:.3f}")
        p.page.wait_for_timeout(2500 if SHADER else 1200)

    def shot(self, name=None):
        png = self.p.page.screenshot()
        if name:
            SHOTS.mkdir(parents=True, exist_ok=True)
            (SHOTS / f"wall-{TAG}-{name}.png").write_bytes(png)
        return np.asarray(Image.open(io.BytesIO(png)).convert("RGB")).astype(float)

    def patch(self, im, x, y, z, half=6):
        h, w, _ = im.shape
        d = np.array([x, y, z]) - self.at
        f = h / (2 * math.tan(math.radians(38.5))) / d.dot(self.fwd)
        u, v = int(w / 2 + d.dot(self.right) * f), int(h / 2 - d.dot(self.up) * f)
        assert half < u < w - half and half < v < h - half, f"({x}, {y}, {z}) isn't in the picture: {u}, {v} of {w}x{h}"
        return im[v - half:v + half, u - half:u + half].mean(axis=(0, 1))


def tinted(c, times=1):
    for _ in range(times):
        c = c * (1 - SEE) + GLOW * SEE
    return c


def test_water_ice_and_glass_show_through_the_border(qol, scene):
    eye = Eye(qol, scene, X + 39.5, GROUND + 6, Z - 4, -90, 24)
    got = {}
    for on in (False, True):
        show(qol, scene, on)
        im = eye.shot(f"floor-{'on' if on else 'off'}")
        got[on] = {k: eye.patch(im, X + 57, GROUND, Z + (a + b + 1) / 2) for k, (a, b) in FLOOR.items()}
    print("FLOOR", TAG, {k: {n: v.round().tolist() for n, v in g.items()} for k, g in got.items()})
    lost = []
    for k in FLOOR:
        if k != "bare":                                 # how much it stands out from the bare floor beside it
            off, on = (np.linalg.norm(got[o][k] - got[o]["bare"]) for o in (False, True))
            assert off > 15, f"{k} doesn't stand out without a border either: nothing tested ({off:.0f})"
            if on < 0.45 * off:
                lost.append(f"{k}: {off:.0f} without the border, {on:.0f} behind it")
    assert not lost, lost


@pytest.mark.skipif(bool(SHADER), reason="measured without a pack")
def test_what_is_on_top_stays_on_top(qol, scene):
    """A text, an item (and behind the wall a name) before the wall look the same with and without it; behind it they are tinted, not gone."""
    y = GROUND + 7                                       # (".0": /summon puts whole numbers in the middle of a block; a name's middle is 0.4 above its marker)
    for x, reach in ((X + 46, 2), (X + 52, 9)):
        for kind, z in (("text", Z - 4 - reach), ("item", Z - 4 + reach)):
            look = ('text:"        ",background:-65536,transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],translation:[0f,-0.5f,0f],scale:[4f,4f,4f]}'
                    if kind == "text" else 'item:{id:"minecraft:red_concrete"}')
            qol.con.run(IN + f"summon {kind}_display {x}.0 {y} {z}.0 {{Tags:[wallscene],billboard:center,brightness:{{sky:15,block:15}},{look}}}")
    qol.con.run(IN + f"summon armor_stand {X + 52}.0 {y + 2 - 0.4:.2f} {Z - 4}.0 {{Tags:[wallscene],Marker:1b,Invisible:1b,NoGravity:1b,CustomNameVisible:1b,"
                     'CustomName:{text:"████████",color:"#ff0000"}}')
    eye = Eye(qol, scene, X + 39.5, y - 1.62, Z - 4, -90, 0)
    pics = {}
    for on in (False, True):
        show(qol, scene, on)
        pics[on] = eye.shot(f"things-{'on' if on else 'off'}")
    for x, up, half, sides in ((X + 46, 0, 6, (-2, 2)), (X + 52, 0, 6, (-9, 9)), (X + 52, 2, 2, (0.11,))):   # (the last: a name, in the middle of a letter)
        for z in (Z - 4 + s for s in sides):
            off, on = (eye.patch(pics[o], x, y + up, z, half) for o in (False, True))
            assert off[0] > 60 and off[0] > 2 * off[1], f"the red thing isn't there: {off}"
            want = off if x < X + 49 else tinted(off)
            if up:                                       # vanilla draws a name once more over everything: a quarter black, then half red. The tint is under that
                red = np.array([255, 0, 0])
                want = off + 0.75 * 0.5 * (tinted(red) - red)
            assert np.abs(on - want).max() < 12, f"x {x - X}, z {z - Z:+}: {off.round()} without the border, {on.round()} with it, expected {want.round()}"


@pytest.mark.skipif(bool(SHADER), reason="measured without a pack")
def test_two_walls_tint_the_same_from_every_angle(qol, scene):
    """Through a corner: the east wall, then the south wall. No depth decides there any more."""
    qol.con.run(IN + f"fill {X + 10} {GROUND} {Z + 64} {X + 45} {GROUND + 14} {Z + 64} white_concrete")
    p, seen = scene, {}
    for on in (False, True):
        show(qol, p, on)
        for dx, dz in ((0, 0), (0.7, 0), (0, 0.7), (1.5, -1), (-1, 1.5), (2.5, 2.5)):
            eye = Eye(qol, p, X + 58 + dx, GROUND + 4, Z + 34 + dz, 45, 0)
            if on:
                b = border(qol, A)
                assert b.get("shown") and (b["x"], b["z"]) == (X, Z), b
            shots = [eye.patch(eye.shot("corner" if on and not dx and not dz else None), X + 30, GROUND + 6, Z + 64) for _ in range(4)]
            assert np.ptp(shots, axis=0).max() < 3, f"it flickers: {shots}"
            seen.setdefault(on, []).append(shots[0])
    print("CORNER", seen)
    assert np.ptp(seen[True], axis=0).max() < 6, f"another tint from another angle: {seen[True]}"
    assert np.abs(seen[True][0] - tinted(seen[False][0], 2)).max() < 12, f"{seen[True][0]} from {seen[False][0]}: not two walls' tint"


def test_only_a_border_is_drawn_as_a_wall(qol, scene):
    """The rule (SmpWalls.HIGH): a text background 64 blocks high or more. Our walls: the world's height, 256 or 384.
    (No other text of ours comes near it: test_configs.)"""
    walls = lambda: scene.g.js("() => window.__smpWalls || 0")
    show(qol, scene, False)
    lines = r"\n".join("#" * 10)                        # far bigger than any text of ours: ten lines at 20 times the size, 50 blocks
    qol.con.run(IN + f"summon text_display {X + 70} {GROUND} {Z} {{Tags:[wallscene],billboard:center,view_range:8f,text:\"{lines}\","
                     "transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],translation:[0f,0f,0f],scale:[20f,20f,20f]}}")
    eye = Eye(qol, scene, X + 39.5, GROUND + 6, Z, -90, 0)
    n = walls()
    scene.page.wait_for_timeout(1000)
    eye.shot("big-text")
    assert walls() == n, "a big text is drawn as a wall"
    show(qol, scene, True)
    assert walls() > n, "the border isn't"


def test_a_lake_the_border_runs_through(qol, scene):
    """Seen from low over the water, with pillars to reflect: behind the wall everything has its tint and nothing else changes,
    reflections and fog too. (The picture's big squares: waves move, so single pixels don't count.)"""
    x0, x1, z0, z1 = X + 41, X + 66, Z - 24, Z + 16
    fill = lambda y0, y1, b, xa=x0, xb=x1, za=z0, zb=z1: qol.con.run(IN + f"fill {xa} {y0} {za} {xb} {y1} {zb} {b}")
    fill(GROUND - 2, GROUND - 2, "sand")
    fill(GROUND - 1, GROUND - 1, "water")
    for i, b in enumerate(("red_concrete", "yellow_concrete", "white_concrete", "black_concrete")):
        fill(GROUND, GROUND + 6, b, X + 60, X + 61, Z - 16 + 7 * i, Z - 14 + 7 * i)
    try:
        for when in ("noon", "12500"):
            qol.con.run(f"time set {when}")
            eye = Eye(qol, scene, X + 42.5, GROUND + 0.4, Z - 4, -90, 4)
            pics = {}
            for on in (False, True):
                show(qol, scene, on)
                scene.page.wait_for_timeout(4000)
                pics[on] = np.mean([eye.shot(f"lake-{when}-{'on' if on else 'off'}") for _ in range(4)], axis=0)
            worst = []
            for v in range(250, 480, 32):                       # (above and below the horizon; no HUD there)
                for u in range(320, 960, 32):
                    off, on = (pics[o][v:v + 32, u:u + 32].mean(axis=(0, 1)) for o in (False, True))
                    worst.append((round(float(min(np.abs(on - tinted(off)).max(), np.abs(on - off).max())), 1), u, v, off.round().tolist(), on.round().tolist()))
            worst.sort(reverse=True)
            print("LAKE", TAG, when, worst[:4])
            # (a pack changes the tint with its light, so there: no square may stand out, the pictures are looked at)
            assert worst[0][0] < (60 if SHADER else 14), worst[:4]
    finally:
        qol.con.run("time set noon")
        fill(GROUND, GROUND + 6, "air")
        fill(GROUND - 2, GROUND - 2, "dirt")
        fill(GROUND - 1, GROUND - 1, "grass_block")


@pytest.mark.skipif(os.environ.get("SMP_PERF") != "1", reason="SMP_PERF=1 SMP_UNCAP=2: frame times with and without the border")
def test_cost(qol, scene):
    """Both sides of a wall fill the picture; off and on by turns, so a busy PC hits both alike."""
    Eye(qol, scene, X + 39.5, GROUND + 6, Z - 4, -90, 24)
    out = {False: [], True: []}
    for on in (False, True) * 4:
        show(qol, scene, on)
        out[on].append(scene.page.evaluate(FRAMES, 5000))
    for on, runs in out.items():
        print("COST", TAG, "border" if on else "none", " | ".join(f"mean {r['mean']:.2f} p90 {r['p90']:.2f} ms ({r['n']})" for r in runs))
    assert all(r["n"] > 50 for runs in out.values() for r in runs)
