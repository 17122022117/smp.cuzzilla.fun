"""A gun scope's glass (SmpLens) never asks the graphics card anything in a frame. Every such question (gl.getParameter, isEnabled,
getFramebufferAttachmentParameter ...) makes the page wait until the card has done all that is queued; until 2026-12-31 the glass asked
dozens a frame while a scope was in hand. The TV had the same fault (test_tv_client.test_nothing_waits_for_the_card).

    SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q -s qol/test_lens_waits.py
    SMP_SHADER=MakeUp-UltraFast-9.6b.zip ...      (the pack of the second round: a site with the real packs, for one with several targets)
"""
import os

import pytest

from gun_sheets import past_tutorial
from qol_fixtures import GROUND, PLAYERS, gun_errors
from stack import STACK

from .test_tv_client import ASKS, WAITS

A = PLAYERS[0][1]
X, Z = 760, 400
PACK = os.environ.get("SMP_SHADER") or "SMP-Test-Shader.zip"
OUT = STACK / "shots" / "lens-waits"
# a dot sight (no lens), glass that doesn't magnify, magnified ones, thermal sights
OPTICS = [("sight_exp3", "p90"), ("scope_lpvo_1_6", "p90"), ("scope_acog_ta31", "m4a1"), ("scope_standard_8x", "m700"), ("scope_reap_ir", "m4a1"),
          ("sight_infitac_fmp13", "glock_17")]
NO_LENS = {"sight_exp3"}

# What the card itself says at the lens' own draws, against what the lens believes: which of the target's draw buffers it paints, the target's
# stencil on its outline pass, and after it (the game's next draw) the target's full list of draw buffers. (Here the test asks, not the game.)
TRUTH = """() => new Promise(done => { const P = WebGL2RenderingContext.prototype, g = document.getElementById('game_frame').getContext('webgl2'), old = {}, bad = {}, n = {draws: 0, targets: 0};
  const say = (s) => { bad[s] = (bad[s] || 0) + 1; }, wrap = (k, f) => { old[k] = P[k]; P[k] = f(old[k]); };
  let prog = null, before = null, after = false;
  const bufs = () => { const a = []; for (let i = 0; i < Math.min(8, g.getParameter(g.MAX_DRAW_BUFFERS)); i++) { a.push(g.getParameter(g.DRAW_BUFFER0 + i)); } while (a.length && !a[a.length - 1]) { a.pop(); } return a; };
  const lens = () => { const S = g.__smpLens; return S && Object.values(S.prog).some(p => p.p === prog && p.p); };
  wrap('useProgram', o => function (p) { prog = p; return o.call(this, p); });
  wrap('drawBuffers', o => function (l) { if (lens() && !before) { before = bufs(); } return o.call(this, l); });
  const look = (o) => function (...a) { const S = g.__smpLens;
    if (lens()) { n.draws++; const use = S.use || S.K.use, real = before || bufs(), D = g.DRAW_FRAMEBUFFER; n.targets = Math.max(n.targets, use.filter(b => b).length); after = real;
        const want = real.map(b => { if (!b || !g.getFramebufferAttachmentParameter(D, b, g.FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE)) { return 0; }
            const t = g.getFramebufferAttachmentParameter(D, b, g.FRAMEBUFFER_ATTACHMENT_COMPONENT_TYPE); return t === g.INT || t === g.UNSIGNED_INT ? 0 : b; });
        if (JSON.stringify(want) !== JSON.stringify(use)) { say('paints ' + use + ', the card has ' + want); }
        const st = g.getFramebufferAttachmentParameter(D, g.STENCIL_ATTACHMENT, g.FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) ? g.getFramebufferAttachmentParameter(D, g.STENCIL_ATTACHMENT, g.FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) : null;
        if (S.c && S.c.obj && S.c.obj !== st) { say('outline from another stencil'); }
        const e = g.getError(); if (e) { say('GL error ' + e); } }
    else if (after) { if (JSON.stringify(bufs()) !== JSON.stringify(after)) { say('left the draw buffers at ' + bufs() + ', they were ' + after); } after = false; before = null; }
    return o.apply(this, a); };
  ['drawArrays', 'drawElements', 'drawArraysInstanced', 'drawElementsInstanced'].forEach(k => wrap(k, look));
  setTimeout(() => { Object.keys(old).forEach(k => { P[k] = old[k]; }); done({n: n, bad: bad}); }, 1500); })"""

# Per frame: how long the game's own frame function runs, how much of that it waits for answers, and the time between frames
TIMES = """(asks) => new Promise(done => { const P = WebGL2RenderingContext.prototype, raf = window.requestAnimationFrame, old = {}, busy = [], gap = []; let wait = 0, depth = 0, last = 0;
  asks.forEach(k => { const o = old[k] = P[k]; P[k] = function (...a) { const t = performance.now(); try { return o.apply(this, a); } finally { wait += performance.now() - t; } }; });
  window.requestAnimationFrame = function (cb) { return raf.call(window, (now) => { const t = performance.now(); try { cb(now); } finally { busy.push(performance.now() - t); if (last) { gap.push(now - last); } last = now; } }); };
  setTimeout(() => { window.requestAnimationFrame = raf; Object.keys(old).forEach(k => { P[k] = old[k]; });
    const s = (l) => { l.sort((a, b) => a - b); return [l.reduce((a, b) => a + b, 0) / l.length, l[Math.floor(l.length * 0.9)], l[l.length - 1]].map(v => +v.toFixed(2)); };
    done({frames: busy.length, busy: s(busy), gap: s(gap), waiting: +(wait / busy.length).toFixed(3)}); }, 6000); })"""


def arm(qol, a, optic, gun):
    qol.scene.clear_inv(A)
    qol.con.test("state", "gun-give", f"{A} {gun}")
    a.key("1")
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 10), stand_y=GROUND, dy=0.1)
    if optic:
        assert qol.con.test("state", "gun-attach", f"{A} scope={optic}")["ok"], optic
    a.page.wait_for_timeout(1500)
    a.grab()


def ready(qol, pack):
    a = qol.player(A)
    a.close_any_screen()
    qol.con.run(f"gamemode survival {A}")
    past_tutorial(a)
    qol.scene.clear_area(X, Z, r=14)
    qol.con.run("kill @e[type=!player,distance=..40,x=%d,y=%d,z=%d]" % (X, GROUND, Z))
    for i in range(-3, 4):
        for y in range(4):
            qol.scene.set(X + i * 3, GROUND + y, Z + 16, ["red_concrete", "white_concrete", "blue_concrete"][(i + y) % 3])
    qol.con.run(f"summon villager {X + 0.5} {GROUND} {Z + 10.5} {{NoAI:1b,Silent:1b,PersistenceRequired:1b,Invulnerable:1b,Rotation:[180f,0f]}}")
    qol.con.run("time set 6000")
    a.g.js("(n) => window.__shaderPack(n)", pack or None)
    if pack:
        a.g.wait_until(lambda: (a.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active", "the shader pack active", 90000)
        a.page.wait_for_timeout(5000)
    return a


def asked(a):
    r = a.g.js(WAITS, ASKS)
    n = r["calls"]
    assert n["frames"] > 10 and n["draws"] > n["frames"], f"it counts nothing: {n}"
    return {k: round(v / n["frames"], 1) for k, v in n.items() if k in ASKS}, set(r["ends"])


@pytest.mark.parametrize("pack", ["", PACK])
def test_a_scope_never_waits_for_the_card(qol, pack):
    a = ready(qol, pack)
    OUT.mkdir(parents=True, exist_ok=True)
    bad, lines = [], []
    try:
        arm(qol, a, None, "m4a1")
        base, ends = asked(a)
        lines.append(f"bare gun: {base}")
        assert not base, f"the game asks without any scope: {base}"
        for optic, gun in OPTICS:
            arm(qol, a, optic, gun)
            for where in ("hip", "aimed"):
                if where == "aimed":
                    a.page.mouse.down(button="right")
                a.page.wait_for_timeout(1700)
                n, e = asked(a)
                t = a.g.js(TRUTH)
                a.page.screenshot(path=str(OUT / f"{optic}-{where}{'-pack' if pack else ''}.png"))
                lines.append(f"{optic} {where}: {sum(n.values()):.1f} questions a frame {n}; lens {t['n']}")
                if where == "aimed":
                    a.page.mouse.up(button="right")
                if n:
                    bad.append(f"{optic} {where}: a frame asks {n}")
                if e - ends:
                    bad.append(f"{optic} {where}: left behind {e - ends}, a bare gun leaves {ends}")
                if t["bad"]:
                    bad.append(f"{optic} {where}: {t['bad']}")
                if optic not in NO_LENS and not t["n"]["draws"]:
                    bad.append(f"{optic} {where}: the lens never ran")
            a.page.wait_for_timeout(600)
    finally:
        print("\nLENSWAITS " + (pack or "no pack") + "\n" + "\n".join(lines), flush=True)
        a.g.js("(n) => window.__shaderPack(n)", None)
    errors = gun_errors(a.g.console)
    assert not errors, errors[-3:]
    assert not bad, "\n".join(bad)


@pytest.mark.skipif(not os.environ.get("SMP_PERF"), reason="SMP_PERF not set")
@pytest.mark.parametrize("pack", ["", PACK])
def test_lens_frame_time(qol, pack):
    """Numbers, not asserts: frame times sighted in, with the PC's load."""
    a = ready(qol, pack)
    for optic, gun in OPTICS[:5]:
        arm(qol, a, optic, gun)
        a.page.mouse.down(button="right")
        a.page.wait_for_timeout(1700)
        for _ in range(2):
            r = a.g.js(TIMES, ASKS)
            print(f"LENSTIME {pack or 'no pack'} {optic}: game's frame mean/p90/max {r['busy']} ms, of it waiting {r['waiting']} ms; between frames {r['gap']} ms;"
                  f" {r['frames']} frames, load {os.getloadavg()[0]:.1f}", flush=True)
            assert r["frames"] > 10, r
        a.page.mouse.up(button="right")
        a.page.wait_for_timeout(600)
    a.g.js("(n) => window.__shaderPack(n)", None)
