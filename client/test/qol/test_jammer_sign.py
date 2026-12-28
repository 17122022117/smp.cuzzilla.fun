"""The sign over a jammed base block ("jammed / 3 d left"): readable, by day and night, near and at 8 blocks, from every side,
under a low roof, with a shader pack; and one of it, also after a restart. Found in the live game 2026-12-28: almost black
and behind the antenna. Read from the picture: how many pixels have the letters' own colours.

SMP_SHADER=<pack file> (a site with the real packs) -k everywhere: only takes the pictures under that pack, to look at. Its
bright clouds and fog count as letters, so nothing is measured there.
"""
import io
import math
import os
import re
import time
from pathlib import Path

import numpy as np
import pytest
from PIL import Image

from qol_fixtures import GROUND, stack_mod

from .test_bases import bases, reset, said
from .test_bases_client import A, X, Z, home, put_up  # noqa: F401 (a fixture)
from .test_shops import close_dialog, wait

SHADER = os.environ.get("SMP_SHADER", "")
TAG = SHADER.split("_")[0].split("-")[0] or "vanilla"
SHOTS = Path(os.environ.get("SMP_SHOTS") or stack_mod.STACK / "shots")
TOP = GROUND + 1                                                       # of the base block


def count(qol, kind, y, r=2):
    line = qol.con.run(f"execute in minecraft:overworld if entity @e[type={kind},x={X}.5,y={y},z={Z}.5,distance=..{r}]",
                       expect=r"Test (passed|failed).*")[0]
    m = re.search(r"Count: (\d+)", line)
    return int(m.group(1)) if m else int("passed" in line)


def look(qol, p, blocks, side, up=0.0, name=None, high=0.35):
    """The picture around the sign: from `blocks` away on that side (degrees), eyes `up` blocks over a standing player's."""
    a = math.radians(side)
    x, z, eye = X + 0.5 + math.sin(a) * blocks, Z + 0.5 + math.cos(a) * blocks, GROUND + up + 1.62
    dx, dy, dz = X + 0.5 - x, TOP + high - eye, Z + 0.5 - z             # (under the letters: the crosshair isn't in the count)
    qol.con.run(f"tp {p.name} {x:.3f} {eye - 1.62:.3f} {z:.3f} {-math.degrees(math.atan2(dx, dz)):.3f} {-math.degrees(math.atan2(dy, math.hypot(dx, dz))):.3f}")
    p.page.wait_for_timeout(1500 if SHADER else 900)
    if name:
        SHOTS.mkdir(parents=True, exist_ok=True)
        p.page.screenshot(path=str(SHOTS / f"jammer-{TAG}-{name}.png"))
    im = np.asarray(Image.open(io.BytesIO(p.page.screenshot())).convert("RGB")).astype(int)
    h, w, _ = im.shape
    block = h / (2 * math.tan(math.radians(35)) * math.dist((x, eye, z), (X + 0.5, TOP + high, Z + 0.5)))        # pixels, FOV 70
    c = im[int(h / 2 - 0.75 * block):int(h / 2 - 0.12 * block), int(w / 2 - 0.55 * block):int(w / 2 + 0.55 * block)]
    white = (c.min(axis=2) >= 190).sum()
    green = ((c[..., 1] - c[..., 0] > 35) & (c[..., 1] >= 150) & (c[..., 1] - c[..., 2] > 20)).sum()
    return {"white": round(float(white) / block ** 2, 4), "green": round(float(green) / block ** 2, 4)}


def readable(got):
    """In square blocks. The letters of "3 d left" and "jammed" cover about 0.03 to 0.05 each."""
    return got["white"] > 0.008 and got["green"] > 0.008


@pytest.fixture
def jammed(qol, home):  # noqa: F811
    pa, _ = home
    put_up(qol, pa)
    qol.scene.clear_inv(A)
    qol.con.test("state", "base-jammer", A, 1)
    pa.key("1")
    pa.aim(X - 2, GROUND, Z, at=(X, GROUND, Z))
    mark = qol.con.mark
    pa.use()
    wait(lambda: "base-jam-on" in said(qol, mark, A), "on")
    wait(lambda: bases(qol)[A]["jam-seen"], "on the block")
    pa.page.wait_for_timeout(500)
    close_dialog(pa)                                                   # (a long click on the block opens its menu)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode spectator {A}")                             # (a camera: no hand, no falling)
    if SHADER:
        pa.g.js("(n) => window.__shaderPack(n)", SHADER)
        pa.g.wait_until(lambda: (pa.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active", "the pack", 90000)
        pa.page.wait_for_timeout(8000)
    yield pa
    qol.con.run("time set noon")
    qol.con.run(f"gamemode survival {A}")


@pytest.mark.parametrize("when", ["noon", "midnight"])
def test_readable_from_everywhere(qol, jammed, when):
    qol.con.run(f"time set {when}")
    jammed.page.wait_for_timeout(1500)
    got = {}
    for blocks in (2, 4, 7.5):
        for side, up in ((0, 0), (90, 0), (200, 0), (315, 0), (45, 2.5)):
            got[blocks, side, up] = look(qol, jammed, blocks, side, up, f"{when}-{blocks}" if side == 0 else None)
    print(when, got)
    if SHADER:
        pytest.skip(f"pictures only under {SHADER}: look at them in {SHOTS}")
    bad = {k: v for k, v in got.items() if not readable(v)}
    assert not bad, bad


def test_under_a_low_roof(qol, jammed):
    free = look(qol, jammed, 3, 0)
    qol.con.run(f"execute in minecraft:overworld run fill {X - 2} {GROUND + 2} {Z - 2} {X + 2} {GROUND + 2} {Z + 2} stone")
    got = look(qol, jammed, 3, 0, 0, "roof")
    print(free, got)
    assert readable(got) and got["white"] > 0.8 * free["white"], (free, got)


def test_under_a_ceiling_of_slabs(qol, jammed):
    """Half a block of air: the sign has it to itself. Taken away again, the antenna is back."""
    over = f"{X} {GROUND + 1} {Z}"
    def there():                                                        # (the base block's own look is an item display too)
        return count(qol, "text_display", TOP + 0.6), count(qol, "item_display", TOP + 0.3)
    was = there()
    qol.con.run(f"execute in minecraft:overworld run setblock {over} smooth_stone_slab[type=top]")
    time.sleep(2.5)
    got = look(qol, jammed, 3, 0, 0, "slab", high=-0.1)
    print(got)
    assert got["white"] > 0.008 and got["green"] > 0.008, got
    assert there() == (1, was[1] - 1), (was, there())
    qol.con.run(f"execute in minecraft:overworld run setblock {over} air")
    time.sleep(2.5)
    assert readable(look(qol, jammed, 3, 0))
    assert there() == was == (1, 2), (was, there())


def test_one_sign_also_after_the_time_moved_on_and_a_restart(qol, jammed):
    """Neither is saved with the world: a new version of the plugin puts up new ones, and nothing is left of the old."""
    def there():
        return count(qol, "text_display", TOP + 0.6), count(qol, "item_display", TOP + 0.3)
    was = there()
    assert was[0] == 1, was
    qol.con.clock(3 * 3600)                                             # another text
    time.sleep(2)
    assert there() == was
    qol.restart_server()
    qol.con.run(f"execute in minecraft:overworld run forceload add {X} {Z}")
    wait(lambda: bases(qol)[A]["jam-seen"], "on the block again", 60)
    time.sleep(3)
    assert there() == was
