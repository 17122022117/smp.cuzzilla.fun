from qol_fixtures import GROUND, PLAYERS
A = PLAYERS[0][1]
X, Z = 700, 400


def test_probe(qol):
    a = qol.player(A)
    qol.scene.clear_inv(A)
    qol.con.test("state", "gun-give", f"{A} glock_17")
    a.key("1")
    a.page.wait_for_timeout(2500)
    a.page.evaluate("""() => { const B = window.AudioBufferSourceNode.prototype; window.__au = []; const st = B.start;
        B.start = function () { window.__au.push(this.buffer ? Math.round(this.buffer.duration * 100) / 100 : -1); return st.apply(this, arguments); }; }""")
    a.aim(X - 6, GROUND, Z, at=(X - 6, GROUND + 40, Z + 40), stand_y=GROUND, dy=1.0)
    a.page.wait_for_timeout(500)
    before = a.page.evaluate("() => window.__au.length")
    for i in range(5):
        a.attack_hold(40)
        a.page.wait_for_timeout(300)
    print("AUDIO", before, a.page.evaluate("() => window.__au"), [c for c in a.g.console if "[smp]" in c][-5:], flush=True)
    print("SHOTS", len([l for l in qol.con.logs("SMPGUN") if l.get("event") in ("hit", "miss")]), flush=True)
