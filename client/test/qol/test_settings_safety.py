"""No setting may freeze the game (owner 12-23: "the player should not be able to crash the game just by changing their
settings"). Before: Fabulous! (Improved Transparency) with water or stained glass in view threw in webcraft's OIT terrain
pass and left the render encoder believing a pass was still open, so every later frame failed: the picture froze while
sound and clicks still worked, and the saved setting brought it back after a reload. Fixes: client/apply_smp.py
(ChunkSectionsToRender / FrontendRenderPass), the safety net SmpRecover, browser-tuned presets SmpPresets.

Here, with water, stained glass, a dropped item, rain and particles in view:
- the extremes of every video option, from a saved options.txt (the state a reload brings back);
- live: every preset to every other preset, GUI scale through all its values, F3+X, a shader pack on/off under each preset;
- presets survive a reload unchanged (label and values) and a new player starts on Low, not Custom;
- the safety net: frames made to fail (a WebGL call that throws, page-side) under a shader pack are rolled back.
Frames must keep being presented (the frame counter in the client's own screen log moves) and no frame may fail."""
import json
import re
import time

import pytest
from PIL import Image, ImageStat

from conftest import Game
from qol_fixtures import PLAYERS, VIEW, stack_mod

UID, NAME = PLAYERS[1]
SPOT = (2, -60, -60)               # feet; looking south (+z) at the scene
OPTIONS_KEY = "mc:/options.txt"
SHOTS = stack_mod.STACK / "shots" / "settings"
FAIL = "frame attempt"
LOW = {"renderDistance": "4", "ao": "false", "renderClouds": '"false"', "particles": "2", "mipmapLevels": "1",
       "entityShadows": "false", "cutoutLeaves": "false", "improvedTransparency": "false", "biomeBlendRadius": "0"}

# every video option at its highest / lowest (options.txt values)
MAX = {"graphicsPreset": '"custom"', "renderDistance": "32", "simulationDistance": "32", "ao": "true", "renderClouds": '"true"',
       "cloudRange": "128", "particles": "0", "particleDistance": "32", "mipmapLevels": "4", "entityShadows": "true",
       "entityDistanceScaling": "5.0", "menuBackgroundBlurriness": "10", "cutoutLeaves": "true", "improvedTransparency": "true",
       "weatherRadius": "10", "maxAnisotropyBit": "3", "textureFiltering": "2", "biomeBlendRadius": "7",
       "chunkSectionFadeInTime": "1.0", "vignette": "true", "guiScale": "4", "gamma": "1.0", "fov": "110",
       "fovEffectScale": "1.0", "screenEffectScale": "1.0", "glintStrength": "1.0", "glintSpeed": "1.0"}
MIN = {"graphicsPreset": '"custom"', "renderDistance": "2", "simulationDistance": "5", "ao": "false", "renderClouds": '"false"',
       "cloudRange": "2", "particles": "2", "particleDistance": "0", "mipmapLevels": "0", "entityShadows": "false",
       "entityDistanceScaling": "0.5", "menuBackgroundBlurriness": "0", "cutoutLeaves": "false", "improvedTransparency": "false",
       "weatherRadius": "3", "maxAnisotropyBit": "1", "textureFiltering": "0", "biomeBlendRadius": "0",
       "chunkSectionFadeInTime": "0.0", "vignette": "false", "guiScale": "1", "gamma": "0.0", "fov": "30",
       "fovEffectScale": "0.0", "screenEffectScale": "0.0", "glintStrength": "0.0", "glintSpeed": "0.0"}

# A page-side GPU fault for the safety-net checks: while armed, every draw with a shader pack's program throws (a
# program is a pack's when one of its shaders reads the pack's buffers, colortexN / gauxN; vanilla's never do). Hooked
# on the WebGL2 prototypes before the engine starts (it keeps its own references to the context). Building a pack
# while armed fails the build instead (webcraft reports it and keeps the pack off), so arm after it is active.
FAULT_JS = """(() => { const k = Symbol.for('smp.fault'), st = self[Symbol.for('smp.faultStats')] = { pack: 0, thrown: 0 };
  self[k] = !!self[k]; if (!self.WebGL2RenderingContext) { return; }
  const P = WebGL2RenderingContext.prototype, packShaders = new WeakSet(), packPrograms = new WeakSet(); let current = null;
  const src = P.shaderSource; P.shaderSource = function (sh, text) {
    if (/\\b(colortex[0-9]+|gaux[0-9])\\b/.test(text)) { packShaders.add(sh); } return src.call(this, sh, text); };
  const att = P.attachShader; P.attachShader = function (pr, sh) {
    if (packShaders.has(sh)) { packPrograms.add(pr); st.pack++; } return att.call(this, pr, sh); };
  const use = P.useProgram; P.useProgram = function (pr) { current = pr; return use.call(this, pr); };
  for (const name of ['drawArrays', 'drawElements', 'drawArraysInstanced', 'drawElementsInstanced', 'drawRangeElements']) {
    const real = P[name]; P[name] = function () {
      if (self[k] && current && packPrograms.has(current)) { st.thrown++; throw new Error('smp test fault'); }
      return real.apply(this, arguments); }; } })();"""
FAULT_ON = "() => { self[Symbol.for('smp.fault')] = true; }"
FAULT_OFF = "() => { self[Symbol.for('smp.fault')] = false; }"
# at boot: armed 3 s after the saved pack's programs exist (the pack built and drew, then every frame fails)
FAULT_AT_BOOT = """(() => { const t = setInterval(() => { const st = self[Symbol.for('smp.faultStats')];
  if (st && st.pack > 0) { clearInterval(t); setTimeout(() => { self[Symbol.for('smp.fault')] = true; }, 3000); } }, 200); })();"""


def pack_guard_only(p, since) -> bool:
    """The fault was caught by the shader pack's own render guard (webcraft: "[shaderpack] render failed, turning the pack
    off for this session"), which happens when the pack only has composite passes (SMP-Test-Shader): no frame failed, so
    SmpRecover has nothing to do. A pack with world programs (the curated ones) makes frames fail instead."""
    p.page.wait_for_timeout(2000)
    log = p.g.console[since:]
    return (any("[shaderpack] render failed" in c for c in log)
            and not any(FAIL in c or "[smp] frame failed" in c for c in log))


def options_text(d: dict) -> str:
    return "version:5023\n" + "".join(f"{k}:{v}\n" for k, v in d.items())


def build_scene(qol):
    """Water, stained glass, a floating item, particles and rain in front of SPOT (translucent terrain broke OIT)."""
    x, y, z = SPOT
    qol.scene.clear_area(x, z + 6, r=7)
    qol.con.run(f"fill {x - 4} {y - 1} {z + 3} {x + 4} {y - 1} {z + 7} water")
    qol.con.run(f"fill {x - 4} {y} {z + 9} {x + 4} {y + 3} {z + 9} light_blue_stained_glass")
    qol.con.run(f"fill {x - 1} {y} {z + 8} {x + 1} {y + 2} {z + 8} oak_leaves")
    qol.con.run("kill @e[type=item]")
    qol.con.run(f'summon item {x + 0.5} {y + 1} {z + 4.5} {{Item:{{id:"minecraft:diamond",count:1}},NoGravity:1b,PickupDelay:32767,Age:-32768}}')
    qol.con.run("weather rain")


def clear_scene(qol):
    x, y, z = SPOT
    qol.con.run(f"fill {x - 4} {y - 1} {z + 3} {x + 4} {y - 1} {z + 7} grass_block")
    qol.con.run(f"fill {x - 4} {y} {z + 8} {x + 4} {y + 3} {z + 9} air")
    qol.con.run("kill @e[type=item]")
    qol.con.run("weather clear")


class Player:
    """A fresh browser profile (optionally with a saved options.txt / shader pack), in the world at SPOT."""

    def __init__(self, qol, options=None, pack=None, fault=None):
        self.qol = qol
        self.ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]})
        self.ctx.add_cookies([qol.stack.cookie(UID)])
        if fault is not None:                            # "armed" = failing from the first frame, else armed later
            self.ctx.add_init_script(FAULT_JS + (FAULT_AT_BOOT if fault == "armed" else ""))
        if options is not None or pack is not None:
            pre = self.ctx.new_page()
            pre.goto(qol.stack.base + "/")
            pre.evaluate("([o, p]) => { if (o !== null) { localStorage.setItem('mc:/options.txt', o);"
                         " localStorage.setItem('minecraft_web:defaults', '3'); }"
                         " if (p !== null) { localStorage.setItem('minecraft.shaderpack.selected', p); } }",
                         [options_text(options) if options is not None else None, pack])
            pre.close()
        self.g = Game(self.ctx.new_page(), qol.stack.base)
        self.page = self.g.page

    def join(self):
        self.g.open()
        self.g.wait_until(lambda: self.g.in_world, f"{NAME} in the world", 240000)
        self.page.wait_for_timeout(1500)
        self.qol.con.run(f"tp {NAME} {SPOT[0] + 0.5} {SPOT[1]} {SPOT[2] + 0.5} 0 15")
        self.page.wait_for_timeout(3000)
        return self

    def close(self):
        self.ctx.close()

    def options(self) -> dict:
        t = self.page.evaluate(f"() => localStorage.getItem('{OPTIONS_KEY}')") or ""
        return dict(l.split(":", 1) for l in t.splitlines() if ":" in l)

    def fails(self, since=0):
        return [c for c in self.g.console[since:] if FAIL in c]

    def frame_no(self) -> int:
        for c in reversed(self.g.console):
            m = re.search(r"\[26\.3-web\] frame (\d+) ", c)
            if m:
                return int(m.group(1))
        return -1

    def assert_drawing(self, what, since, shot=None):
        """Frames are presented (open + close the pause menu: each screen change logs the frame counter, and only a
        presented frame logs it) and none failed since `since`; the picture isn't one flat colour."""
        self.page.wait_for_timeout(1500)
        a = self.frame_no()
        self.page.keyboard.press("Escape")
        self.page.wait_for_timeout(700)
        b = self.frame_no()
        self.page.keyboard.press("Escape")
        self.page.wait_for_timeout(700)
        c = self.frame_no()
        fails = self.fails(since)
        path = SHOTS / f"{shot or re.sub(r'[^a-z0-9]+', '-', what.lower())}.png"
        self.page.screenshot(path=str(path))
        spread = max(ImageStat.Stat(Image.open(path).convert("L").crop((0, 0, VIEW[0], VIEW[1] * 3 // 4))).stddev)
        assert not fails, f"{what}: {len(fails)} failed frame(s), first: {fails[0][:300]} (see {path})"
        assert a < b < c, f"{what}: frames not presented ({a}, {b}, {c}; screens {self.g.screens[-4:]})"
        assert spread > 8, f"{what}: the picture is one flat colour (stddev {spread:.1f}, see {path})"

    # ---- video settings by mouse (vanilla layout at GUI scale 3, 1280x720: Options... / Video Settings... buttons)
    def open_video(self):
        self.page.keyboard.press("Escape")
        self.page.wait_for_timeout(700)
        self.page.mouse.click(480, 449)                  # Options...
        self.page.wait_for_timeout(700)
        self.page.mouse.click(400, 374)                  # Video Settings...
        self.page.wait_for_timeout(1000)
        assert self.g.screens[-1] == "VideoSettingsScreen", self.g.screens[-4:]

    def close_video(self):
        for _ in range(3):
            self.page.keyboard.press("Escape")
            self.page.wait_for_timeout(600)
        self.page.wait_for_timeout(1500)

    PRESET_NOTCH = {"fast": 0, "fancy": 1, "fabulous": 2}     # the Preset slider's notches (Low / Medium / High / Custom)
    PRESET_NOTCHES = 4
    GUI_SCALE = 3                                             # the test profile: GUI scale 3 at 1280x720

    def preset_xy(self, name):
        """Where to click on the Preset slider for `name`, from the slider's rect in voice-hud's __smpHud.widgets (GUI px,
        only rows on screen are placed). A vanilla slider maps the mouse over x+4 .. x+w-4 onto its values."""
        w = None
        for _ in range(20):                                  # the state is published every 15 frames
            raw = self.g.js("() => window.__smpHud || '{}'")
            ws = json.loads(raw).get("widgets") or []
            w = next((x for x in ws if "preset" in x["label"].lower()), None)
            if w and 0 <= w["y"] and w["y"] + w["h"] <= VIEW[1] // self.GUI_SCALE:
                break
            self.page.wait_for_timeout(250)
        assert w, f"no Preset slider in the Video list: {[x['label'] for x in ws]}"
        assert 0 <= w["y"] and w["y"] + w["h"] <= VIEW[1] // self.GUI_SCALE, f"Preset slider off screen: {w}"
        gx = w["x"] + 4 + self.PRESET_NOTCH[name] * (w["w"] - 8) / (self.PRESET_NOTCHES - 1)
        return round(gx * self.GUI_SCALE), round((w["y"] + w["h"] / 2) * self.GUI_SCALE)

    def preset(self, name):
        self.page.mouse.click(*self.preset_xy(name))
        self.page.wait_for_timeout(1500)


@pytest.fixture(scope="module", autouse=True)
def scene(qol):
    SHOTS.mkdir(parents=True, exist_ok=True)
    qol.park_all()
    build_scene(qol)
    yield
    clear_scene(qol)


@pytest.mark.parametrize("profile", ["max", "min"])
def test_every_video_option_at_its_extreme_after_a_reload(qol, profile):
    p = Player(qol, options=MAX if profile == "max" else MIN)
    try:
        p.join()
        p.page.wait_for_timeout(6000)                    # 32 chunks: the water and glass sections mesh in
        p.assert_drawing(f"saved options at {profile}", 0)
    finally:
        p.close()


def test_presets_switched_live_next_to_water_keep_drawing(qol):
    p = Player(qol).join()
    try:
        order = ["fabulous", "fast", "fancy", "fabulous", "fancy", "fast", "fabulous"]   # every pair, both ways
        for i, name in enumerate(order):
            n = len(p.g.console)
            p.open_video()
            p.preset(name)
            p.close_video()
            assert p.options()["graphicsPreset"] == f'"{name}"', (name, p.options().get("graphicsPreset"))
            assert p.options()["improvedTransparency"] == "false", f"{name} turned Improved Transparency on"
            p.assert_drawing(f"preset {name} ({i})", n)
        # GUI scale through every value (the button cycles), drawing after each
        n = len(p.g.console)
        p.open_video()
        p.page.mouse.click(400, 344)                     # GUI Scale (Auto): focused now; the layout moves with each
        p.page.wait_for_timeout(900)                     # value, so the rest by keyboard: Enter cycles the button
        for _ in range(5):
            p.page.keyboard.press("Enter")
            p.page.wait_for_timeout(900)
        p.close_video()
        p.assert_drawing("gui scale cycled", n)
        # F3+X: Improved Transparency on and off from the keyboard (if the key is still bound)
        n = len(p.g.console)
        for _ in range(2):
            p.page.keyboard.down("F3")
            p.page.keyboard.press("x")
            p.page.keyboard.up("F3")
            p.page.wait_for_timeout(2500)
            p.assert_drawing("f3+x", n)
    finally:
        p.close()


def test_a_shader_pack_under_every_preset_and_switched_off_keeps_drawing(qol):
    manifest = json.loads((qol.stack.site / "smp-packs" / "manifest.json").read_text())
    packs = [e["file"] for e in manifest["shaderpacks"]]
    p = Player(qol).join()
    try:
        for name in ("fabulous", "fancy", "fast"):
            p.open_video()
            p.preset(name)
            p.close_video()
            for pack in packs + [None]:                  # each pack, then pack to pack, then off (the owner's freeze)
                n = len(p.g.console)
                p.page.evaluate("(n) => window.__shaderPack(n)", pack)
                if pack:
                    p.g.wait_until(lambda: (p.page.evaluate("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip()
                                   in ("Active",) or "Failed" in (p.page.evaluate("() => window.__shaderPackStatus()") or ""),
                                   f"{pack} built", 180000)
                p.page.wait_for_timeout(3000)
                p.assert_drawing(f"{name} + {pack}", n, shot=f"pack-{name}-{(pack or 'none')[:10]}")
    finally:
        p.page.evaluate("() => window.__shaderPack(null)")
        p.close()


def test_presets_survive_a_reload_and_a_new_player_starts_on_low(qol):
    p = Player(qol).join()                               # a fresh profile: webcraft's first-run defaults
    try:
        o = p.options()
        assert o.get("graphicsPreset") == '"fast"', f"a new player starts on {o.get('graphicsPreset')}, not Low"
        for k, v in LOW.items():
            assert o.get(k) == v, f"first run {k}={o.get(k)}, Low has {v}"
        for name in ("fancy", "fabulous", "fast"):
            p.open_video()
            p.preset(name)
            p.close_video()
            before = p.options()
            p.page.reload()
            p.g.in_world = False
            p.g.wait_until(lambda: p.g.in_world, "back in the world", 240000)
            p.page.wait_for_timeout(3000)
            after = p.options()
            changed = {k: (before.get(k), after.get(k)) for k in set(before) | set(after)
                       if before.get(k) != after.get(k) and k not in ("lastServer", "resourcePacks", "incompatibleResourcePacks")}
            assert not changed, f"{name}: a reload changed {changed}"
            assert after.get("enableVsync") == "true", "V-Sync off after a preset"
    finally:
        p.close()


def test_frames_that_keep_failing_under_a_shader_pack_turn_it_off(qol):
    """The safety net (SmpRecover): a shader pack is on, then every draw with its programs throws (page-side), so every
    frame fails; after a few frames the pack is switched off (persisted, also after a reload) and the game draws."""
    manifest = json.loads((qol.stack.site / "smp-packs" / "manifest.json").read_text())
    pack = manifest["shaderpacks"][0]["file"]
    p = Player(qol, fault="disarmed").join()
    try:
        p.page.wait_for_timeout(3000)                    # long enough for a known-good snapshot (90 frames)
        n = len(p.g.console)
        p.page.evaluate("(n) => window.__shaderPack(n)", pack)
        p.g.wait_until(lambda: "Active" in str(p.page.evaluate("() => window.__shaderPackStatus()")), "the pack active", 120000)
        p.page.wait_for_timeout(1000)
        p.page.evaluate(FAULT_ON)
        p.page.wait_for_timeout(5000)
        if not p.page.evaluate("() => self[Symbol.for('smp.faultStats')].thrown"):
            p.page.evaluate(FAULT_OFF)
            pytest.skip("the curated pack never draws with programs of its own (a test-packs build): nothing to fault")
        if pack_guard_only(p, n):
            p.page.evaluate(FAULT_OFF)
            p.assert_drawing("pack's own guard turned it off", len(p.g.console))
            pytest.skip("the pack's own render guard caught the fault (composite passes only, a test-packs build): "
                        "no frame failed, nothing for the safety net to do")
        p.g.wait_until(lambda: any("[smp] recover step" in c for c in p.g.console[n:]), "the safety net acting", 180000)
        p.page.wait_for_timeout(2000)
        acted = [c for c in p.g.console[n:] if "[smp] recover" in c or "[smp] frame failed" in c]
        assert p.fails(n), "the fault never made a frame fail: the check proves nothing"
        assert any("smp test fault" in c for c in acted), acted   # the first failure's cause is logged
        sel = p.page.evaluate("() => localStorage.getItem('minecraft.shaderpack.selected')")
        assert not sel, f"the pack is still selected ({sel}): {acted}"
        m = len(p.g.console)
        p.assert_drawing("after the safety net", m)
        # step 1 (undo back to the last good state, from before the pack) or step 2 (pack off, when the pack had
        # already drawn long enough to count as good): either way one calm line, and the pack is off
        assert any("recover step 1" in c or "recover step 2" in c for c in acted), acted
        p.page.evaluate(FAULT_OFF)
        p.page.reload()                                  # the choice was saved: a reload doesn't bring the pack back
        p.g.in_world = False
        p.g.wait_until(lambda: p.g.in_world, "back in the world", 240000)
        m = len(p.g.console)
        p.page.wait_for_timeout(5000)
        assert not any("[shaderpack]" in c and "Active" in c for c in p.g.console[m:])
        assert not p.page.evaluate("() => localStorage.getItem('minecraft.shaderpack.selected')")
        p.assert_drawing("after the safety net and a reload", m)
    finally:
        p.close()


def test_a_shader_pack_that_fails_at_boot_is_turned_off(qol):
    """The saved pack fails from the next boot on (picked like a player does, then a reload with the fault armed a few
    seconds after its programs exist): the safety net switches it off for good and the game draws."""
    manifest = json.loads((qol.stack.site / "smp-packs" / "manifest.json").read_text())
    pack = manifest["shaderpacks"][0]["file"]
    p = Player(qol, fault="disarmed").join()
    try:
        p.page.evaluate("(n) => window.__shaderPack(n)", pack)
        p.g.wait_until(lambda: "Active" in str(p.page.evaluate("() => window.__shaderPackStatus()")), "the pack active", 120000)
        p.page.wait_for_timeout(3000)
        p.ctx.add_init_script(FAULT_AT_BOOT)
        n = len(p.g.console)
        p.page.reload()
        p.g.in_world = False
        p.g.wait_until(lambda: p.g.in_world, "back in the world", 240000)
        p.page.wait_for_timeout(15000)                   # the pack's programs exist, armed 3 s later
        if not p.page.evaluate("() => self[Symbol.for('smp.faultStats')].thrown"):
            pytest.skip("the curated pack never draws with programs of its own (a test-packs build): nothing to fault")
        if pack_guard_only(p, n):
            p.page.evaluate(FAULT_OFF)
            p.assert_drawing("pack's own guard turned it off at boot", len(p.g.console))
            pytest.skip("the pack's own render guard caught the fault (composite passes only, a test-packs build): "
                        "no frame failed, nothing for the safety net to do")
        p.g.wait_until(lambda: any("[smp] recover step" in c for c in p.g.console[n:]), "the safety net acting at boot", 120000)
        p.page.wait_for_timeout(2000)
        assert p.page.evaluate("() => self[Symbol.for('smp.faultStats')].thrown") > 0, "the fault never fired"
        assert not p.page.evaluate("() => localStorage.getItem('minecraft.shaderpack.selected')"), "the pack is still selected"
        p.assert_drawing("boot pack turned off", len(p.g.console))
    finally:
        p.close()
