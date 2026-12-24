"""Owner test feedback (2026-12-05), in a real browser on the WebGL path (headless Chromium = swiftshader WebGL2):
no "Chat messages can't be verified" toast (offline-mode server), clouds on don't freeze the picture, and the
V-Sync button is gone (it's forced on). Patches: client/apply_smp.py."""
import re
import time

from PIL import Image

from conftest import TREE, Game
from qol_fixtures import MUSEUM_PLAYER, VIEW, stack_mod

OPTIONS_KEY = "mc:/options.txt"
TOAST_BG = (8, 44, 76)          # the system toast's navy background (top right)
# draw calls over 20 animation frames (a frozen picture = frames that fail before drawing)
DRAWS = """async () => { const gl = document.querySelector('canvas').getContext('webgl2'); let n = 0;
  const o = gl.drawElements.bind(gl); gl.drawElements = (...a) => { n++; return o(...a); };
  for (let i = 0; i < 20; i++) await new Promise(r => requestAnimationFrame(r));
  gl.drawElements = o; return n; }"""


def toast_pixels(path) -> int:
    im = Image.open(path).convert("RGB").crop((VIEW[0] // 2, 0, VIEW[0], 200))
    return sum(1 for p in im.get_flattened_data() if p == TOAST_BG)


def test_join_shows_no_toast_and_clouds_keep_rendering(qol):
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]})
    ctx.add_cookies([qol.stack.cookie(MUSEUM_PLAYER[0])])
    probe = ctx.new_page()
    probe.goto(qol.stack.base + "/")                     # same origin, no game: a player who turned clouds on
    # (a player who changed clouds is on the Custom preset: a named preset re-applies its own values at boot, SmpPresets)
    probe.evaluate("([k, t]) => localStorage.setItem(k, t)", [OPTIONS_KEY, "renderClouds:\"true\"\ngraphicsPreset:\"custom\"\n"])
    # they have played before: webcraft's one-time starting defaults (clouds off on weak GPUs since 7852f0e) are done
    probe.evaluate("() => localStorage.setItem('minecraft_web:defaults', '3')")
    probe.close()
    g = Game(ctx.new_page(), qol.stack.base)
    try:
        g.open("/game/")
        g.wait_until(lambda: g.in_world, "in the smp", 240000)
        n = len(g.console)
        shots = stack_mod.STACK / "shots"
        shots.mkdir(exist_ok=True)
        worst = 0
        for i in range(12):                              # the vanilla toast shows right at join, for ~5 s
            p = shots / f"options-join-{i}.png"
            g.page.screenshot(path=str(p))
            worst = max(worst, toast_pixels(p))
            g.page.wait_for_timeout(500)
        assert worst < 500, f"a system toast is showing ({worst} navy pixels; see {shots}/options-join-*.png)"
        g.page.wait_for_timeout(4000)
        logs = g.console[n:]
        bad = [l for l in logs if re.search(r"frame attempt \d+ failed|ArrayBufferView is not defined|Close the existing render pass", l)]
        assert not bad, bad[:5]
        assert g.js(DRAWS) > 0, "the picture stopped (no draw calls)"
        opts = g.js("(k) => localStorage.getItem(k)", OPTIONS_KEY) or ""
        assert 'renderClouds:"true"' in opts, "the player's clouds setting was reset at boot"
    finally:
        ctx.close()


def test_built_tree_has_the_client_patches():
    """The three patches really are in the tree the site was built from (anchors can't silently drift)."""
    port = TREE / "port263" / "java" / "net" / "minecraft" / "client"
    video = (port / "gui" / "screens" / "options" / "VideoSettingsScreen.java").read_text()
    assert "options.enableVsync()" not in video, "the V-Sync button is back"
    assert "this.list.addBig(exclusiveFullscreenModeOption);" not in video, "the Exclusive Fullscreen Mode slider is back"
    cpl = (port / "multiplayer" / "ClientPacketListener.java").read_text()
    assert "if (false && this.serverData != null && !this.seenInsecureChatWarning" in cpl
    gl = (TREE / "game263-teavm/src/main/java/com/mojang/renderpearl/backend/opengl/GlApi.java").read_text()
    assert "(org.teavm.jso.typedarrays.ArrayBufferView) null" not in gl
