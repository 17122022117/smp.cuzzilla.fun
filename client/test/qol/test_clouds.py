"""Vanilla clouds under a shader pack (owner, 2026-12-05): at Season 0 267.6 190.9 -2830.0 facing north (just under
the cloud layer, looking at the warp's nether portal) with MakeUp UltraFast + fast clouds, the vanilla clouds were
drawn raw into the pack's buffers: a flat grey plane flickering over half the screen, on top of the pack's own clouds,
and fps dropped. 26.3 clouds are a vertex-less pipeline webcraft's WebGL pack runtime can't route through the pack's
gbuffers_clouds; SmpClouds (GameRenderer patch, client/apply_smp.py) makes the frame's clouds OFF while a pack is
active on WebGL. Seen before the fix in the owner's own browser: 98-100 % grey in 5 of 6 frames (lower-left quarter).

Needs the Season 0 fixture with the regions around the spot (r.-1..1, r.-7..-5) and the real curated packs (a build
without PACKS_DIR; the pack downloads from Modrinth)."""
import json
import os

import pytest
from PIL import Image

from conftest import TREE, Game
from qol_fixtures import MUSEUM_PLAYER, SEASON0_FIXTURE, stack_mod

REGION = SEASON0_FIXTURE / "dimensions/minecraft/overworld/region/r.0.-6.mca"
pytestmark = pytest.mark.skipif(not REGION.is_file(), reason="Season 0 fixture without the regions around the spot")
SPOT = "267.584 190.870 -2830.006 179.2 5.3"
PACK = "MakeUp-UltraFast-9.6b.zip"
VIEW = (960, 540)


def grey_share(path) -> float:
    """Share of the lower-left quarter that is the raw vanilla cloud plane (flat mid grey)."""
    im = Image.open(path).convert("RGB")
    w, h = im.size
    px = list(im.crop((0, h // 2, w // 2, h)).resize((48, 27)).get_flattened_data())
    return sum(1 for r, g, b in px if max(r, g, b) - min(r, g, b) < 8 and 100 < r < 170) / len(px)


def test_no_raw_vanilla_cloud_plane_under_a_shader_pack(qol):
    manifest = json.loads((qol.stack.site / "smp-packs" / "manifest.json").read_text())
    if PACK not in [e["file"] for e in manifest["shaderpacks"]]:
        if os.environ.get("SMP_REQUIRE_REAL_PACKS"):   # tools/test-all.sh --slow: a skip here would hide a missing build
            pytest.fail("this site has the test packs only; the real-pack tests need the production build")
        pytest.skip("site built with test packs only (PACKS_DIR); needs the curated packs")
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]})
    ctx.add_cookies([qol.stack.cookie(MUSEUM_PLAYER[0])])
    pre = ctx.new_page()
    pre.goto(qol.stack.base + "/")                       # a returning player who chose fast clouds
    pre.evaluate("() => { localStorage.setItem('mc:/options.txt', 'version:5023\\ngraphicsPreset:\"custom\"\\nrenderClouds:\"fast\"\\n');"
                 " localStorage.setItem('minecraft_web:defaults', '3'); }")
    pre.close()
    g = Game(ctx.new_page(), qol.stack.base)
    try:
        g.open("/season0/")
        g.wait_until(lambda: g.in_world, "the visitor in season 0", 240000)
        g.page.wait_for_timeout(2000)
        g.js("(n) => window.__shaderPack(n)", PACK)
        g.wait_until(lambda: (g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active",
                     "the shader pack active", 60000)
        g.page.wait_for_timeout(5000)                        # its programs finish compiling on the first frames
        qol.stack.museum.run(f"execute in minecraft:overworld run tp {MUSEUM_PLAYER[1]} {SPOT}")
        g.page.wait_for_timeout(20000)
        shots = stack_mod.STACK / "shots"
        shots.mkdir(exist_ok=True)
        worst = 0.0
        for i in range(6):                               # the plane flickered: look at several frames
            p = shots / f"clouds-pack-{i}.png"
            g.page.screenshot(path=str(p))
            worst = max(worst, grey_share(p))
            g.page.wait_for_timeout(700)
        assert worst < 0.5, f"raw vanilla cloud plane under the pack ({worst:.0%} grey; see {shots}/clouds-pack-*.png)"
        opts = g.js("() => localStorage.getItem('mc:/options.txt')") or ""
        assert 'renderClouds:"fast"' in opts, [l for l in opts.splitlines() if "loud" in l or "raphics" in l]
    finally:
        # back to the old spawn before leaving (test_season0 expects the visitor there)
        qol.stack.museum.run(f"execute in minecraft:overworld run tp {MUSEUM_PLAYER[1]} 160.5 120 -175.5", expect="Teleported")
        g.page.wait_for_timeout(1500)
        ctx.close()


def cloud_blobs(path) -> int:
    """Separate low-saturation (cloud) patches in the upper two thirds, on a coarse grid. Real vanilla clouds are many
    patches; the WebGL bug (every face read as cell 0,0) was ONE grey tile above the player."""
    im = Image.open(path).convert("RGB")
    w, h = im.size
    W, H = 96, 36
    px = list(im.crop((0, 0, w, h * 2 // 3)).resize((W, H)).get_flattened_data())
    mask = [max(c) - min(c) < 24 and min(c) > 120 for c in px]
    seen, blobs = [False] * len(mask), 0
    for i, m in enumerate(mask):
        if not m or seen[i]:
            continue
        blobs += 1
        stack = [i]
        seen[i] = True
        while stack:
            j = stack.pop()
            x, y = j % W, j // W
            for nx, ny in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
                k = ny * W + nx
                if 0 <= nx < W and 0 <= ny < H and mask[k] and not seen[k]:
                    seen[k] = True
                    stack.append(k)
    return blobs


@pytest.mark.parametrize("clouds", ["fast", "true"])
def test_vanilla_clouds_are_a_cloud_field_not_one_tile(qol, clouds):
    """Owner recording (2026-12-05, no pack): one grey tile above the player that moved with them, fps dropping close
    to it. The cloud faces' integer texture read 0 everywhere (a sampler object left on its unit); GlCommandEncoder
    patch in client/apply_smp.py."""
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]})
    ctx.add_cookies([qol.stack.cookie(MUSEUM_PLAYER[0])])
    pre = ctx.new_page()
    pre.goto(qol.stack.base + "/")
    pre.evaluate("(c) => { localStorage.setItem('mc:/options.txt', `version:5023\\ngraphicsPreset:\"custom\"\\nrenderClouds:\"${c}\"\\n`);"
                 " localStorage.setItem('minecraft_web:defaults', '3'); }", clouds)
    pre.close()
    g = Game(ctx.new_page(), qol.stack.base)
    try:
        g.open("/season0/")
        g.wait_until(lambda: g.in_world, "the visitor in season 0", 240000)
        qol.stack.museum.run("time set noon")
        qol.stack.museum.run(f"execute in minecraft:overworld run tp {MUSEUM_PLAYER[1]} 160.5 150 -175.5 0 -35", expect="Teleported")
        g.page.wait_for_timeout(8000)
        g.page.keyboard.press("F1")                          # no HUD: the chat box and toasts hid clouds (a flake)
        g.page.wait_for_timeout(500)
        shots = stack_mod.STACK / "shots"
        shots.mkdir(exist_ok=True)
        p = shots / f"clouds-vanilla-{clouds}.png"
        n = 0
        # vanilla clouds scroll with the total game time (not the pinned time of day), so the sky straight ahead can be
        # a gap in the cloud field at some moments (scored 0 on 12-16, 19-20 the night before on the same build): look
        # round the compass. The original bug (one tile following the player) scores 2-4 whichever way you look.
        for yaw in (0, 90, 180, 270):
            if yaw:
                qol.stack.museum.run(f"execute in minecraft:overworld run tp {MUSEUM_PLAYER[1]} 160.5 150 -175.5 {yaw} -35",
                                     expect="Teleported")
                g.page.wait_for_timeout(3000)
            g.page.screenshot(path=str(p))
            n = max(n, cloud_blobs(p))
            if n >= 10:
                break
        assert n >= 10, f"{n} cloud patch(es) in the sky: not a cloud field (see {p}; the bug scored 2-4, real clouds 18-22)"
    finally:
        qol.stack.museum.run(f"execute in minecraft:overworld run tp {MUSEUM_PLAYER[1]} 160.5 120 -175.5", expect="Teleported")
        g.page.wait_for_timeout(1500)
        ctx.close()


def test_built_tree_has_the_cloud_filter():
    gr = (TREE / "port263/java/net/minecraft/client/renderer/GameRenderer.java").read_text()
    assert "webCloudFilter.apply(options.getCloudStatus())" in gr
    enc = (TREE / "port263/java/com/mojang/renderpearl/backend/opengl/GlCommandEncoder.java").read_text()
    assert "GlApi.glBindSampler(utb.samplerIndex(), 0);" in enc
