"""What TaCZ's scope lens (SmpLens: the outline flood, the bent and tinted glass) costs a frame, measured on the GPU
(gl.finish around it). Numbers, not asserts, so it only runs when asked:

    SMP_LENS_BENCH=1 SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q -s qol/test_lens_bench.py
    (without SMP_GPU: software rendering, a stand-in for a weak phone GPU)
    SMP_LENS_Q=auto,1,0.5,0 ...   the outline map's size against TaCZ's 512 (auto: what the page picks; 0: no flood)
Sighted-in pictures per size go to the stack's shots/lens-bench/.
"""
import os
import statistics

import pytest

from stack import STACK

from qol_fixtures import GROUND, PLAYERS
from gun_sheets import past_tutorial

pytestmark = pytest.mark.skipif(not os.environ.get("SMP_LENS_BENCH"), reason="SMP_LENS_BENCH not set")
A = PLAYERS[0][1]
X, Z = 760, 400
QS = os.environ.get("SMP_LENS_Q", "auto").split(",")
CASES = [(o, g) for o, g in [("scope_acog_ta31", "m4a1"), ("scope_standard_8x", "m700"), ("scope_hamr", "m4a1")]
         if not os.environ.get("SMP_LENS_ONLY") or o in os.environ["SMP_LENS_ONLY"].split(",")]


def test_lens_cost(qol):
    a = qol.player(A)
    a.close_any_screen()
    qol.con.run(f"gamemode survival {A}")
    past_tutorial(a)
    qol.scene.clear_area(X, Z, r=12)
    qol.con.run("time set 6000")
    page = a.g.page
    on = "() => { const g = document.getElementById('game_frame').getContext('webgl2'); g.__smpLensBench = []; return !!g; }"
    take = "() => { const g = document.getElementById('game_frame').getContext('webgl2'); const b = g.__smpLensBench || []; g.__smpLensBench = []; return b; }"
    rows = []
    for optic, gun in CASES:
        qol.scene.clear_inv(A)
        qol.con.test("state", "gun-give", f"{A} {gun}")
        qol.con.test("state", "gun-give", f"{A} ammo rifle 64")
        a.key("1")
        a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 14), stand_y=GROUND, dy=0.5)
        assert qol.con.test("state", "gun-attach", f"{A} scope={optic}")["ok"]
        page.wait_for_timeout(1500)
        a.grab()
        assert a.g.js(on)
        for q in QS:
            a.g.js("(q) => { const g = document.getElementById('game_frame').getContext('webgl2');"
                   " if (q === 'auto') { delete g.__smpLensQuality; } else { g.__smpLensQuality = parseFloat(q); } }", q)
            for where in ("hip", "aimed"):
                if where == "aimed":
                    page.mouse.down(button="right")
                page.wait_for_timeout(1500)
                a.g.js(take)
                page.wait_for_timeout(3000)
                b = a.g.js(take)
                if where == "aimed":
                    out = STACK / "shots" / "lens-bench"
                    out.mkdir(parents=True, exist_ok=True)
                    page.screenshot(path=str(out / f"{optic}-{q}.png"))
                    page.mouse.up(button="right")
                assert b, f"{optic} {where}: the lens never ran"
                ms = statistics.median(x[0] for x in b)
                rows.append(f"{optic:18} q={q:4} {where:6} lens {b[0][2]}x{b[0][3]} px, outline map {int(b[len(b) // 2][1])} cells: "
                            f"median {ms:.2f} ms, max {max(x[0] for x in b):.2f} ms over {len(b)} frames")
                page.wait_for_timeout(600)
        page.wait_for_timeout(800)
    print("\n" + "\n".join(rows))
    errors = [c for c in a.g.console if "[smp] gun" in c or "INVALID" in c]
    assert not errors, errors[-3:]
