"""Not a test: what live activity costs with ten players in their menus right in front of you (run by name).

Script time of one frame in the watcher's page with the feature off and on, bytes sent to that watcher, ms a server round takes.
"""
import json
import struct
import time

from qol.test_friends import Net
from qol.test_live import A, X, Z, live, wait
from qol.test_live_net import CURSOR, MODE, OWN, busy
from qol.test_live_net import live as say
from qol.test_typing import hud
from qol_fixtures import GROUND

N = 10
METER = """() => { if (window.__cost) return; const raf = window.requestAnimationFrame.bind(window); const c = window.__cost = {ms: [], at: []};
  window.requestAnimationFrame = cb => raf(t => { const s = performance.now(); cb(t); c.ms.push(performance.now() - s); c.at.push(s); }); }"""


def frames(p, sec=8):
    p.g.js("() => { window.__cost.ms = []; window.__cost.at = []; }")
    p.page.wait_for_timeout(sec * 1000)
    ms, at = p.g.js("() => [window.__cost.ms, window.__cost.at]")
    real = sorted(m for m in ms if m > 0.3)
    gaps = sorted(b - a for a, b in zip(at, at[1:]))
    q = lambda v, f: round(v[min(len(v) - 1, int(len(v) * f))], 2) if v else None
    return {"frames": len(real), "script ms median": q(real, 0.5), "p95": q(real, 0.95), "p99": q(real, 0.99), "gap ms median": q(gaps, 0.5), "gap p95": q(gaps, 0.95)}


def test_cost(qol):
    b = qol.player(A)
    b.close_any_screen()
    qol.con.run(f"gamemode survival {A}")
    qol.scene.clear_area(X, Z, r=8)
    qol.scene.fill(X - 8, GROUND - 1, Z - 8, X + 8, GROUND - 1, Z + 8, "bedrock")
    hud(b, "live on")
    qol.con.test("reset", "friends")
    ps = []
    try:
        for i in range(N):
            n = Net(qol, f"live_many{i}")
            ps.append(n)
            qol.con.run(f"tp {n.name} {X - 2.5 + i % 5 * 1.3:.2f} {GROUND} {Z + 3 + i // 5 * 2} 180 0")
            qol.con.test("state", "friends-make", A, n.name)
            for s in range(9, 36):
                qol.con.run(f"item replace entity {n.name} container.{s} with {('diamond', 'oak_log', 'bread', 'iron_ingot')[s % 4]} {s}")
            say(n, MODE, b"\0")
        qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z - 1} 0 5")
        b.g.js(METER)
        b.page.wait_for_timeout(1500)
        out = {"ten standing": frames(b)}
        for n in ps:
            busy(n, OWN)

        def moving(sec):
            """Everybody's mouse in circles at the client's own ten a second."""
            end, i = time.time() + sec, 0
            while time.time() < end:
                for k, n in enumerate(ps):
                    say(n, CURSOR, struct.pack(">hhhBB", 88 + (i * 7 + k * 11) % 60 - 30, 90 + (i * 5 + k * 7) % 50 - 25, int(time.time() * 1000) % 65536 - 32768, int(i % 7 == 0), 0))
                i += 1
                b.page.wait_for_timeout(100)
        moving(2)
        wait(b, lambda: sum(x["panel"] and len(x["items"]) == 27 for x in live(b)["bodies"].values()) == N, lambda: json.dumps(live(b))[:600], 10)
        qol.con.test("state", "live-reset", "")
        b.g.js("() => { window.__cost.ms = []; window.__cost.at = []; }")
        moving(10)
        st = qol.con.test("state", "live", A)
        ms, at = b.g.js("() => [window.__cost.ms, window.__cost.at]")
        real = sorted(m for m in ms if m > 0.3)
        out["ten in menus, mice moving"] = {"frames": len(real), "script ms median": round(real[len(real) // 2], 2), "p95": round(real[int(len(real) * .95)], 2), "p99": round(real[int(len(real) * .99)], 2)}
        out["server"] = {"ms a round (10/s)": st["msPerRound"], "bytes/s to one watcher of ten": round(st["sentTo"].get(A, 0) / 10), "bytes/s everybody": round(st["bytes"] / 10)}
        (qol.stack and print("\nCOST " + json.dumps(out, indent=1)))
        hud(b, "live off")
        b.page.wait_for_timeout(500)
        moving(1)
        print("COST live off, same scene " + json.dumps(frames(b)))
        assert qol.con.test("state", "live", A)["players"] >= N
    finally:
        hud(b, "live on")
        for n in ps:
            n.c.close()
