"""The canvas is transparent (a TV's picture sits behind it, docs/TV-PLAN.md), so every pixel the game leaves with alpha
below 1 shows the page. Ordinary frames have such pixels: the world is cleared with the fog colour at alpha 0, and between
the sky's edge and the end of the ground nothing is drawn over it. Live until 2026-12-28 that was a dark band along the horizon
on the flat test world, day and night. The copy to the canvas writes alpha 1 now (client/apply_smp.py, GlApi.smpHole).

Read from the drawing buffer itself, right after the game drew into it; the pictures (a magenta page behind the canvas)
are what a player would see. SMP_SHADER=<pack file>: the same scenes under that shader pack (a site with the real packs)."""
import os

from PIL import Image

from conftest import Game
from qol_fixtures import GROUND, PLAYERS, VIEW, cap_frames, stack_mod

UID, ME = PLAYERS[0]
X, Z = 5200, 2600
SHADER = os.environ.get("SMP_SHADER", "")
OUT = stack_mod.STACK / "shots" / "opaque"

# After a draw or blit into the canvas, at the end of the same task (before the browser takes the picture): how many
# pixels have alpha below 1. Every 2nd frame while the page boots, then whenever a test asks (__alphaWant).
WATCH = """(() => {
  const P = WebGL2RenderingContext.prototype, S = window.__alpha = {frames: 0, read: 0, bad: 0, label: 'boot', last: null};
  const look = gl => { S.pending = false; S.frames++;
    if (!(window.__alphaWant || (S.label === 'boot' && S.frames % 2 === 0))) return;
    const w = gl.drawingBufferWidth, h = gl.drawingBufferHeight, px = new Uint8Array(w * h * 4);
    const fb = gl.getParameter(gl.READ_FRAMEBUFFER_BINDING), pb = gl.getParameter(gl.PIXEL_PACK_BUFFER_BINDING);
    gl.bindFramebuffer(gl.READ_FRAMEBUFFER, null); if (pb) gl.bindBuffer(gl.PIXEL_PACK_BUFFER, null);
    gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, px);
    gl.bindFramebuffer(gl.READ_FRAMEBUFFER, fb); if (pb) gl.bindBuffer(gl.PIXEL_PACK_BUFFER, pb);
    let n = 0, lit = 0, box = [w, h, 0, 0]; for (let i = 0; i < px.length; i += 4) { if (px[i + 3] < 255) { n++;
      const x = i / 4 % w, y = h - 1 - Math.floor(i / 4 / w); box = [Math.min(box[0], x), Math.min(box[1], y), Math.max(box[2], x), Math.max(box[3], y)]; } if (px[i] + px[i + 1] + px[i + 2] > 0) lit++; }
    S.read++; if (n) S.bad++; S.last = {see: n, box, lit, all: w * h, bad: S.bad, read: S.read};
    if (window.__alphaWant) { window.__alphaWant--; } };
  for (const f of ['drawArrays', 'blitFramebuffer']) { const real = P[f];
    P[f] = function (...a) { real.apply(this, a);
      if (!S.off && !S.pending && this.getParameter(this.DRAW_FRAMEBUFFER_BINDING) === null) { S.pending = true; queueMicrotask(() => look(this)); } }; }
})();"""


def see_through(page, frames=3):
    """The most see-through pixels in any of the next frames."""
    worst = 0
    for _ in range(frames):
        n = page.evaluate("() => { window.__alphaWant = 1; return window.__alpha.read; }")
        for _ in range(200):
            if page.evaluate("() => window.__alpha.read") > n:
                break
            page.wait_for_timeout(50)
        else:
            raise AssertionError("the game drew nothing into the canvas")
        last = page.evaluate("() => window.__alpha.last")
        assert last["lit"] > last["all"] * 0.02, f"an empty picture proves nothing: {last}"
        worst = max(worst, last["see"])
        page.wait_for_timeout(120)
    return worst


def picture(page, name):
    OUT.mkdir(parents=True, exist_ok=True)
    f = OUT / f"{name}{'-' + SHADER.split('-')[0].split('_')[0] if SHADER else ''}.png"
    page.screenshot(path=str(f))
    return Image.open(f).convert("RGB")


def magenta(im):
    """Pixels the magenta page behind the canvas colours, in the middle of the picture (no HUD there)."""
    w, h = im.size
    return sum(1 for r, g, b in im.crop((0, h // 3, w // 3, h * 3 // 5)).get_flattened_data() if r - g > 40 and b - g > 40)


def test_the_page_never_shows_through_the_game(qol):
    qol.forget(ME)
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(UID)])
    pre = ctx.new_page()
    pre.goto(qol.stack.base + "/")                       # a player who turned fast clouds on (off by default)
    pre.evaluate("() => { localStorage.setItem('mc:/options.txt', 'version:5023\\ngraphicsPreset:\"custom\"\\nrenderClouds:\"fast\"\\n');"
                 " localStorage.setItem('minecraft_web:defaults', '3'); }")
    pre.close()
    ctx.add_init_script(WATCH)
    con, seen = qol.con, {}
    g = Game(ctx.new_page(), qol.stack.base)
    page = g.page
    home = f"execute in minecraft:overworld run tp {ME} {X}.5 {GROUND} {Z}.5 0 0"
    try:
        g.open()
        g.wait_until(lambda: g.in_world, "the world")
        boot = page.evaluate("() => { const s = window.__alpha; s.label = 'play'; return {read: s.read, bad: s.bad}; }")
        page.evaluate("() => { for (const e of [document.documentElement, document.body, document.getElementById('game_frame')])"
                      " e.style.setProperty('background', '#ff00ff', 'important'); }")
        con.run(f"gamemode creative {ME}")
        qol.scene.clear_area(X, Z, r=8)
        con.run("weather clear")
        if SHADER:
            g.js("(n) => window.__shaderPack(n)", SHADER)
            g.wait_until(lambda: (g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active",
                         "the shader pack active", 90000)
        con.run(home)
        page.wait_for_timeout(6000)

        def scene(name, wait=1800, shot=False, colour=True):
            page.wait_for_timeout(wait)
            seen[name] = see_through(page)
            if shot:
                im = picture(page, name)
                if colour:
                    seen[name + ", magenta in the picture"] = magenta(im)

        # the far edge of the ground, level view: where the band was
        for name, t in (("day", 6000), ("dusk", 12800), ("night", 18000)):
            con.run(f"time set {t}")
            scene(name, 2500, shot=True)
        con.run("time set 6000")
        # things drawn with an alpha of their own: water, glass, ice, a portal, a hand full, clouds and rain above
        for i, b in enumerate(("water", "red_stained_glass", "ice", "slime_block", "glass_pane", "tinted_glass")):
            qol.scene.set(X - 3 + i, GROUND + 1, Z + 4, b)
        qol.scene.give(ME, "diamond_sword[enchantment_glint_override=true]")
        con.run("weather thunder")
        scene("translucent blocks, rain, an enchanted sword", 3000, shot=True)
        con.run("weather clear")
        qol.scene.fill(X - 1, GROUND + 1, Z + 3, X + 1, GROUND + 2, Z + 3, "nether_portal")   # no picture: it is purple itself
        scene("a nether portal")
        qol.scene.fill(X - 1, GROUND + 1, Z + 3, X + 1, GROUND + 2, Z + 3, "air")
        con.run(f"particle minecraft:campfire_cosy_smoke {X} {GROUND + 1} {Z + 3} 1 1 1 0.01 60 force")
        scene("smoke", 300)
        con.run(f"execute in minecraft:overworld run tp {ME} {X}.5 205 {Z}.5 0 20")
        con.run(f"item replace entity {ME} armor.chest with elytra")
        qol.scene.set(X, 204, Z, "barrier")
        con.run(f"execute in minecraft:overworld run tp {ME} {X}.5 205 {Z}.5 0 20")
        scene("above the clouds")
        con.run(home)
        for effect in ("night_vision", "blindness", "darkness", "nausea", "invisibility"):
            con.run(f"effect clear {ME}")
            qol.scene.effect(ME, effect, 30)
            scene(effect, 2600)
        con.run(f"effect clear {ME}")
        # the eye inside something: its own fog
        for block in ("water", "lava", "powder_snow", "stone"):
            qol.scene.fill(X - 2, GROUND, Z - 2, X + 2, GROUND + 3, Z + 2, block)
            con.run(home)
            scene(f"inside {block}", 1500, shot=block == "water")
            qol.scene.fill(X - 2, GROUND, Z - 2, X + 2, GROUND + 3, Z + 2, "air")
        # below the world, looking up at it and down into nothing
        con.run(f"gamemode spectator {ME}")
        for name, pitch in (("below the world, up", -30), ("below the world, down", 60)):
            con.run(f"execute in minecraft:overworld run tp {ME} {X}.5 -75 {Z}.5 0 {pitch}")
            scene(name)
        for dim in ("the_nether", "the_end"):
            con.run(f"execute in minecraft:{dim} run tp {ME} 0.5 100 0.5 0 0")
            g.page.wait_for_timeout(4000)
            scene(dim, 3000, shot=True, colour=False)        # (end crystals and Complementary's End sky are purple themselves)
        con.run(home)
        con.run(f"gamemode creative {ME}")
        page.wait_for_timeout(3000)
        # menus over the world, and the chat
        for name, key in (("inventory", "e"), ("chat", "t"), ("pause menu", "Escape")):
            page.mouse.click(VIEW[0] / 2, VIEW[1] / 2)
            page.wait_for_timeout(500)
            page.keyboard.press(key)
            scene(name, 900, shot=name == "pause menu")
            page.keyboard.press("Escape")
            page.wait_for_timeout(500)
        # a browser where the copy's shader doesn't build: the plain blit
        page.evaluate("() => { const gl = document.getElementById('game_frame').getContext('webgl2'); window.__gl = gl;"
                      " window.__present = gl.__mcPresent; gl.__mcPresent = null; gl.__mcPresentFailed = true; }")
        con.run(home)
        scene("the plain blit", 1500, shot=True)
        assert page.evaluate("() => !window.__gl.__mcPresent"), "the plain blit wasn't used"
    finally:
        print("OPAQUE", seen, flush=True)
        con.run(f"clear {ME}")
        con.run(f"effect clear {ME}")
        con.run("time set 6000")
        con.run("weather clear")
        con.run(home)
        con.run(f"gamemode survival {ME}")
        ctx.close()
    assert boot["read"] > 5, boot
    bad = {k: v for k, v in seen.items() if v}
    assert not bad and not boot["bad"], f"see-through pixels: while booting {boot}, in the world {bad}"
