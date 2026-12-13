"""Enchanted gear under a shader pack (owner 2026-12-10): with MakeUp UltraFast the mace kit's Feather Falling boots
flipped between solid white and solid black. 26.3 draws armor + items WITH their glint in one pipeline; webcraft's
WebGL pack runtime (1) sent those to the pack's glint-overlay program, (2) let the pack's samplers share unit 3 with
vanilla's GlintSampler and (3) fed the glint scroll matrix to the pack's gl_TextureMatrix[0]. Fixes: SmpGlint edits in
client/apply_smp.py. Here: a fighter in the arena, third person from the front, enchanted vs plain iron boots and
sword, every curated shader pack: the enchanted legs must stay close to the plain ones in every frame (never solid
white/black) and show the purple shimmer in some frame (SmpGlint adds vanilla's inline glint in the pack's entity
program; owner: "there needs to be some indication that it's enchanted").

Needs the real curated packs (a build without PACKS_DIR)."""
import json
import os

import pytest
from PIL import Image, ImageStat

from conftest import Game
from qol_fixtures import KITPVP_FIXTURE, KITPVP_PLAYERS, stack_mod

pytestmark = pytest.mark.skipif(not KITPVP_FIXTURE.is_dir(), reason="no kitpvp fixture")
PACKS = ["MakeUp-UltraFast-9.6b.zip", "ComplementaryReimagined_r5.10.zip", "miniature-shader-2.19.zip"]
UID, NAME = KITPVP_PLAYERS[0]
VIEW = (960, 540)
BOOTS = (420, 415, 540, 535)     # both legs, hips to feet: the boots model is a box round the whole leg (its
                                 # transparent upper part covered the leggings white/black too)


def region(path, box):
    st = ImageStat.Stat(Image.open(path).convert("RGB").crop(box))
    return [round(v, 1) for v in st.mean]


def dress(arena, enchanted):
    e = "[enchantments={feather_falling:4}]" if enchanted else ""
    s = "[enchantments={sharpness:5}]" if enchanted else ""
    arena.run(f"clear {NAME}")
    arena.run(f"item replace entity {NAME} armor.feet with iron_boots{e}")
    arena.run(f"item replace entity {NAME} weapon.mainhand with iron_sword{s}")


@pytest.mark.parametrize("pack", PACKS)
def test_enchanted_gear_looks_like_plain_gear_under_a_shader_pack(qol, pack):
    manifest = json.loads((qol.stack.site / "smp-packs" / "manifest.json").read_text())
    if pack not in [e["file"] for e in manifest["shaderpacks"]]:
        if os.environ.get("SMP_REQUIRE_REAL_PACKS"):   # tools/test-all.sh --slow: a skip here would hide a missing build
            pytest.fail("this site has the test packs only; the real-pack tests need the production build")
        pytest.skip("site built with test packs only (PACKS_DIR); needs the curated packs")
    arena = qol.stack.kitpvp
    shots = stack_mod.STACK / "shots"
    shots.mkdir(exist_ok=True)
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]})
    ctx.add_cookies([qol.stack.cookie(UID)])
    g = Game(ctx.new_page(), qol.stack.base)
    try:
        g.open("/kitpvp/")
        g.wait_until(lambda: g.in_world, "in the arena", 240000)
        dress(arena, False)
        g.page.mouse.click(VIEW[0] // 2, VIEW[1] // 2)
        g.page.wait_for_timeout(800)
        for _ in range(2):                                    # third person, from the front
            g.page.keyboard.press("F5")
            g.page.wait_for_timeout(400)
        g.page.keyboard.press("F1")
        g.js("(n) => window.__shaderPack(n)", pack)
        g.wait_until(lambda: (g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active",
                     "the shader pack active", 60000)
        g.page.wait_for_timeout(5000)                        # its programs finish compiling on the first frames
        arena.run("time set noon")
        arena.run(f"tp {NAME} ~ ~ ~ 0 -35")
        g.page.wait_for_timeout(3000)
        tag = pack.split("-")[0].split("_")[0].lower()
        ref = shots / f"glint-{tag}-plain.png"
        g.page.screenshot(path=str(ref), timeout=120000)
        plain = region(ref, BOOTS)
        dress(arena, True)
        g.page.wait_for_timeout(2000)
        purple = 0.0
        for i in range(8):                                    # it flickered: look at several frames
            p = shots / f"glint-{tag}-{i}.png"
            g.page.screenshot(path=str(p), timeout=120000)    # Complementary is slow on the software renderer
            got = region(p, BOOTS)
            diff = max(abs(a - b) for a, b in zip(got, plain))
            assert diff < 90, f"{pack}: enchanted legs {got} vs plain {plain} in frame {i}: solid white/black? (see {p})"
            purple = max(purple, (got[2] - got[1]) - (plain[2] - plain[1]))
            g.page.wait_for_timeout(500)
        assert purple > 4, f"{pack}: no enchantment shimmer on the boots in 8 frames ({purple:.1f})"
    finally:
        ctx.close()
