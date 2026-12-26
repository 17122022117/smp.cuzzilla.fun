"""Guns on a phone (docs/GUNS-PLAN.md): the Aim + Reload buttons show only with a gun in hand, Attack (hold) fires (with the
"Screen taps" setting on, a tap on the world fires too), Aim toggles ADS, Reload reloads. Reuses the touch harness of test_touch_controls.py."""
from qol.test_touch_controls import NAME, X, Z, Finger, aim, f, phone, rect  # noqa: F401  (fixtures)
from qol_fixtures import GROUND


def shots(qol, since):
    return [l for l in qol.con.logs("SMPGUN", since) if l.get("player") == NAME and l["event"] in ("hit", "miss", "refused")]


def shown(g, sel):
    return g.js("(s) => { const e = document.querySelector(s); return !!e && getComputedStyle(e).display !== 'none'; }", sel)


def test_gun_buttons_fire_aim_and_reload(qol, phone, f):
    assert not shown(phone, ".st-aim") and not shown(phone, ".st-reload"), "no gun, no gun buttons"
    x, y, w, _ = rect(phone, ".st-hotbar")               # the gun lands in the first free slot: hold that one (the hotbar
    f.tap(x - w / 2 + w / 9 * 0.5, y)                     # tests of test_touch_controls.py leave another slot selected)
    assert qol.con.inv(NAME)["held"] == 0
    r = qol.con.test("state", "gun-give", f"{NAME} glock_17")
    assert r.get("given"), r
    qol.con.test("state", "gun-give", f"{NAME} ammo pistol 64")       # survival test stack: reloads need rounds
    phone.wait_until(lambda: shown(phone, ".st-aim") and shown(phone, ".st-reload"), "the gun buttons appear", 6000)
    aim(qol, phone, (X + 8, GROUND, Z))
    phone.page.wait_for_timeout(1500)                     # draw animation + the ammo answer

    mark = qol.con.mark
    ax, ay, _, _ = rect(phone, ".st-attack")
    f.hold(ax, ay, 80)                                    # the Attack button fires
    phone.wait_until(lambda: len(shots(qol, mark)) >= 1, "Attack fires the pistol", 5000)

    mx, my, _, _ = rect(phone, ".st-aim")
    f.tap(mx, my)
    phone.wait_until(lambda: phone.js("() => document.getElementById('smp-touch').classList.contains('st-ads')"),
                     "Aim toggles ADS on", 4000)
    f.tap(mx, my)
    phone.wait_until(lambda: not phone.js("() => document.getElementById('smp-touch').classList.contains('st-ads')"),
                     "and off again", 4000)

    mark = qol.con.mark
    rx, ry, _, _ = rect(phone, ".st-reload")
    f.tap(rx, ry)
    phone.wait_until(lambda: [l for l in qol.con.logs("SMPGUN", mark) if l["event"] in ("reload", "reloaded")],
                     "Reload reloads", 6000)
