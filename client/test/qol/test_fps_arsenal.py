"""Every gun of the roster in a real browser on the deathmatch server (docs/GUNS-PLAN.md): it loads, draws, fires and
reloads without a client error, its shot makes a sound, and its viewmodel settles (a gun that kept replaying its draw
animation was reported by the owner, 2026-12-14). Screenshots of each go to stack/shots/arsenal/ for the visual pass.
"""
import json

import pytest
import yaml

from qol.test_fps import FLOOR, G, players, fps  # noqa: F401  (fixtures)
from qol_fixtures import SMP
from stack import STACK

ROSTER = list(json.loads((SMP / "client" / "guns.json").read_text())["guns"])
AUDIO = """() => { if (window.__au) return; const B = window.AudioBufferSourceNode.prototype; window.__au = [];
    const st = B.start; B.start = function () { window.__au.push(this.buffer ? this.buffer.duration : -1); return st.apply(this, arguments); }; }"""


def test_every_gun_loads_fires_and_settles(fps, players):
    g = players[G]
    g.page.evaluate(AUDIO)
    problems, changes = {}, {}
    shots_dir = STACK / "shots" / "arsenal"
    shots_dir.mkdir(parents=True, exist_ok=True)
    cfg = yaml.safe_load((SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml").read_text())
    assert set(ROSTER) == set(cfg["guns"]["list"]), "client roster = server roster"
    for gun in ROSTER:
        fps.run(f"clear {G}")
        r = fps.test("state", "gun-give", f"{G} {gun}")
        assert r.get("given"), (gun, r)
        g.key("1")
        g.aim(0, FLOOR, -20, at=(0, FLOOR + 30, -40), stand_y=FLOOR, dy=0.5)   # up into the sky: nothing to hit
        console_mark = len(g.g.console)
        g.page.wait_for_timeout(1800)                                          # draw animation + the ammo answer
        g.page.screenshot(path=str(shots_dir / f"{gun}.png"))
        g.page.wait_for_timeout(800)
        g.page.screenshot(path=str(shots_dir / f"{gun}-b.png"))
        moved = viewmodel_change(shots_dir / f"{gun}.png", shots_dir / f"{gun}-b.png")
        changes[gun] = moved
        audio_before = g.page.evaluate("() => window.__au.length")
        mark = fps.mark
        for _ in range(2):                 # one retry: a click can land in a slow frame of the software renderer
            g.attack_hold(60)
            g.page.wait_for_timeout(700)
            fired = [l for l in fps.logs("SMPGUN", mark) if l.get("player") == G and l["event"] in ("hit", "miss")]
            if fired:
                break
        sounds = g.page.evaluate("() => window.__au.length") - audio_before
        g.key("r")
        g.page.wait_for_timeout(400)
        errors = [c for c in g.g.console[console_mark:] if ("[smp] gun" in c and "gun pack ready before the game started" not in c) or "pack sound" in c or "Exception" in c]
        p = []
        if not fired:                      # fast full-autos may get 2 off in a 60 ms click: at least one is the point
            p.append("did not fire")
        if sounds < 1:
            p.append("no shot sound")
        if errors:
            p.append(errors[:3])
        if p:
            problems[gun] = p
    print("VIEWMODEL CHANGE", json.dumps(changes), flush=True)
    for gun, moved in changes.items():
        if moved > 25:                     # (TaCZ's idle sway alone is up to 19 on the long M107)
            problems.setdefault(gun, []).append(f"viewmodel still moving 2 s after drawing ({moved:.1f})")
    assert not problems, problems


def viewmodel_change(a, b) -> float:
    """Mean per-pixel difference in the lower right (where the gun is), HUD rows cut off."""
    from PIL import Image, ImageChops, ImageStat
    ia, ib = Image.open(a).convert("L"), Image.open(b).convert("L")
    w, h = ia.size
    box = (w // 3, h // 3, w - 220, h - 90)
    return ImageStat.Stat(ImageChops.difference(ia.crop(box), ib.crop(box))).mean[0]
