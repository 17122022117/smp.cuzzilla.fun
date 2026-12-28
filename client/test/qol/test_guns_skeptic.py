"""Guns, the unkind way (hard-test phase): actions cut short by other actions, on one gun of every kind.

After whatever was done to the gun, the same three things must hold:
  - no round appeared or vanished (magazine + inventory add up),
  - the client and the server agree on the magazine: emptying it gives exactly that many shots and the server never
    has to refuse one (a refusal = the client believed something the server didn't),
  - the gun still fires and reloads afterwards (nothing left "reloading").
"""
import re
import time

import pytest
import yaml

from qol_fixtures import GROUND, PLAYERS
from stack import SMP

A, B = PLAYERS[0][1], PLAYERS[1][1]
X, Z = 840, 400
CFG = yaml.safe_load((SMP / "smp/polish/src/main/resources/config.yml").read_text())["guns"]["list"]
ACT = yaml.safe_load((SMP / "smp/polish/src/main/resources/gun-actions.yml").read_text())["guns"]
# one of every kind of action set: pistol, SMG, AR, LMG (open bolt, long reload), bolt action loaded round by round,
# bolt action with a magazine, pump + tube, semi-auto tube, launcher, revolver (hammer first), open-bolt auto shotgun
KINDS = ["glock_17", "hk_mp5a5", "m4a1", "m249", "kar98", "m700", "m870", "m1014", "rpg7", "rhino357", "aa12"]


def tube(gun):
    return "loop" in ACT[gun]["reload"]


def wait_for(cond, what, timeout=10, show=None):
    deadline = time.time() + timeout
    while True:
        v = cond()
        if v:
            return v
        assert time.time() < deadline, f"{what}: {show() if show else v}"
        time.sleep(0.1)


def ev(qol, since, *names, who=A):
    return [l for l in qol.con.logs("SMPGUN", since) if l.get("player") == who and (not names or l["event"] in names)]


def fired(qol, since, who=A):
    return ev(qol, since, "hit", "miss", who=who)


def refused(qol, since, who=A):
    return ev(qol, since, "refused", who=who)


def guns_in(qol, who=A):
    """slot -> (gun id, rounds in it)"""
    out = {}
    for slot, v in qol.con.inv(who)["slots"].items():
        m = re.search(r'"smppolish:gun": "(\w+)"', v.get("components", ""))
        if m:
            n = re.search(r'"smppolish:gun-mag": (\d+)', v["components"])
            out[int(slot)] = (m.group(1), int(n.group(1)) if n else 0)
    return out


def spare(qol, who=A):
    return sum(v["amount"] for v in qol.con.inv(who)["slots"].values() if v["type"] == "iron_nugget")


def mag(qol, slot=0, who=A):
    return guns_in(qol, who)[slot][1]


@pytest.fixture(scope="module")
def duo(qol):
    a = qol.player(A)
    qol.scene.clear_area(X, Z, r=12)
    qol.con.run(f"gamemode survival {A}")
    qol.con.run(f"effect clear {A}")
    qol.con.run("time set 6000")
    qol.con.run(f"effect give {A} minecraft:saturation 1000000 5 true")
    return qol, a


def arm(qol, a, gun, rounds, spare_rounds, slot=0):
    """Only this gun (hotbar 1) with `rounds` in it and `spare_rounds` of its ammo (hotbar 9), drawn, looking at the sky."""
    a.close_any_screen()
    qol.scene.clear_inv(A)
    qol.con.run("kill @e[type=item]")
    a.aim(X, GROUND, Z, at=(X, GROUND + 40, Z + 40), stand_y=GROUND, dy=0.5)
    a.key("5")
    assert qol.con.test("state", "gun-give", f"{A} {gun}")["given"]
    a.key("1")
    assert qol.con.test("state", "gun-mag", f"{A} {rounds}")["ok"]
    if spare_rounds:
        qol.con.run(f"item replace entity {A} hotbar.8 with air")
        for n in [64] * (spare_rounds // 64) + [spare_rounds % 64]:           # the hook gives one stack at a time
            if n:
                qol.con.test("state", "gun-give", f"{A} ammo {CFG[gun]['ammo']} {n}")
    a.page.wait_for_timeout(ACT[gun]["draw"] + 900)
    assert guns_in(qol) == {0: (gun, rounds)}, guns_in(qol)
    assert spare(qol) == spare_rounds


def empty_it(qol, a, gun, expect):
    """Pull the trigger until the client stops: exactly `expect` shots reach the server and none is refused."""
    mark = qol.con.mark
    s = CFG[gun]
    a.grab()
    gap = 60000 / s["rpm"]
    if ACT[gun]["bolt"] == "manual_action":
        gap = max(gap, ACT[gun].get("bolt_ms", 800) + ACT[gun].get("kick", 300) + 300)
    if s.get("auto"):
        a.page.mouse.down()
        a.page.wait_for_timeout(int(expect * gap * 1.6) + 1200)
        a.page.mouse.up()
    else:
        for _ in range(expect + 2):
            a.page.mouse.down()
            a.page.wait_for_timeout(60 if not ACT[gun].get("charge") else 400)
            a.page.mouse.up()
            a.page.wait_for_timeout(int(gap) + 150)
    a.page.wait_for_timeout(700)
    n, no = len(fired(qol, mark)), refused(qol, mark)
    assert not no, f"{gun}: the server refused {no}: the client and the server disagreed"
    assert n == expect, f"{gun}: {n} shots for a magazine the server says holds {expect}"
    assert mag(qol) == 0, f"{gun}: the client stopped with {mag(qol)} left on the server"


def away_and_back(a, gun):
    a.key("3")
    a.key("1")
    a.page.wait_for_timeout(ACT[gun]["put_away"] + ACT[gun]["draw"] + 400)


@pytest.mark.parametrize("gun", KINDS)
def test_a_reload_cut_by_a_switch_loses_and_invents_nothing(duo, gun):
    """R, then switch away at three moments (before any round is in, between, in the closing movement) and back."""
    qol, a = duo
    cap, r = CFG[gun]["mag"], ACT[gun]["reload"]
    start = 0 if cap == 1 else 1
    give = 3 * cap
    arm(qol, a, gun, start, give)
    total = start + give
    seen = len(a.g.console)

    # early: nothing is in yet
    mark = qol.con.mark
    a.key("r")
    wait_for(lambda: ev(qol, mark, "reload"), f"{gun}: R starts a reload", 6)
    away_and_back(a, gun)
    assert not ev(qol, mark, "round-in"), f"{gun}: rounds went in although the reload was cut at once"
    assert mag(qol) == start and spare(qol) == give
    a.page.wait_for_timeout(int(max(r.values()) * 1000))          # the cut reload's time passes: nothing happens
    assert not ev(qol, mark, "reloaded", "round-in"), ev(qol, mark)

    # late: after the rounds went in, before the hands are back
    mark = qol.con.mark
    a.key("r")
    wait_for(lambda: ev(qol, mark, "round-in"), f"{gun}: a round goes in", 14)
    away_and_back(a, gun)
    a.page.wait_for_timeout(600)
    now = mag(qol)
    assert now > start, f"{gun}: rounds that were in stay in"
    assert now + spare(qol) == total, f"{gun}: {now} in the gun + {spare(qol)} spare, was {total}"
    empty_it(qol, a, gun, now)

    # and it reloads from empty afterwards, to the end
    mark = qol.con.mark
    a.key("r")
    done = wait_for(lambda: ev(qol, mark, "reloaded"), f"{gun}: reloads after all that", 20)[0]
    assert done["mag"] == cap, done
    assert cap + spare(qol) == total - now
    empty_it(qol, a, gun, cap)
    errors = [c for c in a.g.console[seen:] if ("[smp] gun" in c and "[smp] gun pack" not in c) or "Exception" in c]
    assert not errors, errors[-3:]


@pytest.mark.parametrize("gun", ["glock_17", "m4a1", "m870", "kar98", "rhino357"])
def test_reload_spam_and_exactly_the_missing_rounds(duo, gun):
    qol, a = duo
    cap = CFG[gun]["mag"]
    missing = cap - 1 if cap > 2 else 1
    arm(qol, a, gun, cap - missing, missing)                       # exactly what is missing in the inventory
    mark = qol.con.mark
    for _ in range(12):                                            # R, R, R ...
        a.page.keyboard.press("r")
        a.page.wait_for_timeout(90)
    done = wait_for(lambda: ev(qol, mark, "reloaded"), f"{gun}: reloaded", 20)[0]
    assert done["mag"] == cap and spare(qol) == 0, (done, spare(qol))
    a.page.wait_for_timeout(1500)
    assert len(ev(qol, mark, "reload")) == 1, f"{gun}: R spam started {len(ev(qol, mark, 'reload'))} reloads"
    mark = qol.con.mark
    a.key("r")                                                     # full gun, nothing spare: nothing happens
    a.page.wait_for_timeout(800)
    assert not ev(qol, mark, "reload")
    empty_it(qol, a, gun, cap)
    mark = qol.con.mark
    a.key("r")                                                     # empty, nothing spare: nothing, and no stuck state
    a.page.wait_for_timeout(800)
    assert not ev(qol, mark, "reload")
    qol.con.test("state", "gun-give", f"{A} ammo {CFG[gun]['ammo']} 2")   # picked up later: R works at once
    a.page.wait_for_timeout(600)
    mark = qol.con.mark
    a.key("r")
    done = wait_for(lambda: ev(qol, mark, "reloaded"), f"{gun}: reloads with the rounds found later", 12)[0]
    assert done["mag"] == min(2, cap), done
    empty_it(qol, a, gun, min(2, cap))


@pytest.mark.parametrize("gun", ["m4a1", "m870"])
def test_ammo_picked_up_in_the_middle_of_a_reload(duo, gun):
    qol, a = duo
    cap = CFG[gun]["mag"]
    arm(qol, a, gun, 0, 2)
    mark = qol.con.mark
    a.key("r")
    wait_for(lambda: ev(qol, mark, "reload"), "reload starts", 6)
    qol.con.test("state", "gun-give", f"{A} ammo {CFG[gun]['ammo']} 40")
    wait_for(lambda: ev(qol, mark, "reloaded"), "reloaded", 20)
    a.page.wait_for_timeout(500)
    got = mag(qol)
    assert got + spare(qol) == 42, (got, spare(qol))
    assert got == 2, f"{gun}: the reload was planned with 2 rounds, {got} went in"
    empty_it(qol, a, gun, got)
    mark = qol.con.mark
    a.key("r")
    done = wait_for(lambda: ev(qol, mark, "reloaded"), "the next reload fills it", 20)[0]
    assert done["mag"] == cap and spare(qol) == 42 - 2 - cap, (done, spare(qol))


def test_the_block_state_table_is_ready_before_anyone_joins(duo):
    """Paper builds a table of every block state at the first use of one, on the main thread: ours happens at the start."""
    qol, _ = duo
    assert [l for l in qol.con.proc.lines if "block state table ready in" in l], "nothing built the table at the start"


def test_the_first_burst_into_the_ground_is_not_refused(duo):
    """The first bullet that hit a block after a server start built that table: 250-335 ms on a server some minutes old.
    The shots of that time arrived in the same moment and the fire-rate check refused them (2026-12-28). Needs the tests
    above it: they fire at the sky for about 9 minutes (on a fresh server the table takes under 0.1 s and nothing shows)."""
    qol, a = duo
    arm(qol, a, "m249", 60, 0)
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 8), stand_y=GROUND, dy=0.5)
    a.page.wait_for_timeout(500)
    mark = qol.con.mark
    a.attack_hold(500)
    a.page.wait_for_timeout(700)
    assert not refused(qol, mark), f"an honest burst was refused: {refused(qol, mark)}"
    assert len(fired(qol, mark)) >= 4, ev(qol, mark)


def test_a_gun_dropped_while_reloading_and_picked_up_fires_at_once(duo):
    """Q in the middle of a long reload, then walk over the gun: it comes back into the same slot. The reload ended when
    it left the hand, so the gun fires as soon as it is up; it isn't silently loaded or locked for the rest of the time."""
    qol, a = duo
    gun = "m249"                                                    # 5.9 s to reload: longer than the pickup delay
    arm(qol, a, gun, 5, 100)
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 30), stand_y=GROUND, dy=0.5)
    mark = qol.con.mark
    a.key("r")
    wait_for(lambda: ev(qol, mark, "reload"), "reload starts", 6)
    a.key("q")
    wait_for(lambda: not guns_in(qol), "the gun is on the ground", 5)
    a.page.wait_for_timeout(2100)                                   # a thrown item can't be picked up for 2 s
    a.page.keyboard.down("w")
    wait_for(lambda: guns_in(qol), "picked up again", 8)
    a.page.keyboard.up("w")
    assert guns_in(qol) == {0: (gun, 5)}, guns_in(qol)
    a.page.wait_for_timeout(ACT[gun]["draw"] + 300)
    shot = qol.con.mark
    a.attack_hold(250)
    a.page.wait_for_timeout(400)
    assert not refused(qol, shot), f"shots refused after picking the gun up: {refused(qol, shot)}"
    assert fired(qol, shot), "the gun doesn't fire after being picked up"
    a.page.wait_for_timeout(6000)
    assert not ev(qol, mark, "round-in", "reloaded"), f"the dropped gun's reload went on: {ev(qol, mark, 'round-in', 'reloaded')}"
    assert mag(qol) + spare(qol) + len(fired(qol, shot)) == 105


def test_no_shot_and_no_reload_from_inside_a_menu_or_the_chat(duo):
    qol, a = duo
    arm(qol, a, "m4a1", 10, 30)
    mark = qol.con.mark
    a.open_screen(lambda: a.key("e"), name="InventoryScreen")
    a.page.mouse.move(60, 60)                                       # beside the inventory
    a.page.mouse.down()
    a.page.wait_for_timeout(600)
    a.page.mouse.up()
    a.page.keyboard.press("g")
    a.page.wait_for_timeout(300)
    a.close_screen()
    a.page.wait_for_timeout(400)
    assert guns_in(qol) == {0: ("m4a1", 10)}, "the click beside the inventory did something to the gun"
    a.page.keyboard.press("t")
    a.page.wait_for_timeout(600)
    a.page.keyboard.type("rrr gg ii")
    a.page.mouse.down()
    a.page.wait_for_timeout(500)
    a.page.mouse.up()
    a.page.keyboard.press("Escape")
    a.page.wait_for_timeout(1500)
    assert not fired(qol, mark) and not ev(qol, mark, "reload"), ev(qol, mark)
    # firing, then opening the inventory with the button still down: the fire stops, and nothing is stuck afterwards
    a.grab()
    a.page.mouse.down()
    a.page.wait_for_timeout(250)
    a.page.keyboard.press("e")
    a.page.wait_for_timeout(300)
    n = len(fired(qol, mark))
    a.page.wait_for_timeout(700)
    assert 1 <= n == len(fired(qol, mark)) < 10, f"{n} shots, then {len(fired(qol, mark))} with the inventory open"
    a.page.mouse.up()
    a.page.keyboard.press("Escape")
    a.page.wait_for_timeout(600)
    assert len(fired(qol, mark)) == n, "the gun fired by itself once the inventory closed"
    empty_it(qol, a, "m4a1", 10 - n)


def test_holding_fire_through_a_switch_between_two_automatics(duo):
    """Trigger held, 2 pressed: the first gun stops, the second comes up and fires; the server never hears a shot from a
    gun that isn't in hand, and never before the new one could be up."""
    qol, a = duo
    arm(qol, a, "m4a1", 30, 0)
    qol.con.run(f"item replace entity {A} hotbar.8 with air")
    assert qol.con.test("state", "gun-give", f"{A} hk_mp5a5")["given"]       # lands in hotbar 2
    assert guns_in(qol) == {0: ("m4a1", 30), 1: ("hk_mp5a5", 30)}, guns_in(qol)
    mark = qol.con.mark
    a.grab()
    a.page.mouse.down()
    a.page.wait_for_timeout(500)
    t0 = time.time()
    a.page.keyboard.press("2")
    first = wait_for(lambda: [s for s in fired(qol, mark) if s["gun"] == "hk_mp5a5"], "the MP5 fires with the trigger still held", 5)
    took = time.time() - t0
    a.page.wait_for_timeout(400)
    a.page.keyboard.press("1")
    a.page.wait_for_timeout(1500)
    a.page.mouse.up()
    a.page.wait_for_timeout(600)
    assert not refused(qol, mark), refused(qol, mark)
    seq = [s["gun"] for s in sorted(fired(qol, mark), key=lambda s: s["seq"])]
    runs = [g for i, g in enumerate(seq) if i == 0 or seq[i - 1] != g]
    assert runs == ["m4a1", "hk_mp5a5", "m4a1"], runs
    assert took > 0.45, f"the MP5 fired {took:.2f} s after the switch: the M4 wasn't put away first (0.43 s) or the draw (0.32 s) skipped"
    got = guns_in(qol)
    assert got[0][1] + got[1][1] + len(seq) == 60, (got, len(seq))


def test_two_guns_of_the_same_kind_keep_their_own_rounds(duo):
    qol, a = duo
    arm(qol, a, "glock_17", 3, 0)
    assert qol.con.test("state", "gun-give", f"{A} glock_17")["given"]
    a.key("2")
    assert qol.con.test("state", "gun-mag", f"{A} 9")["ok"]
    assert guns_in(qol) == {0: ("glock_17", 3), 1: ("glock_17", 9)}
    a.page.wait_for_timeout(800)
    for _ in range(3):                                              # back and forth, a shot from each
        for k in ("1", "2"):
            mark = qol.con.mark
            a.page.keyboard.press(k)
            a.page.wait_for_timeout(1000)
            a.attack_hold(60)
            assert len(fired(qol, mark)) == 1 and not refused(qol, mark), (k, ev(qol, mark))
    assert guns_in(qol) == {0: ("glock_17", 0), 1: ("glock_17", 6)}
    mark = qol.con.mark
    a.key("1")
    a.page.wait_for_timeout(800)
    for _ in range(3):
        a.attack_hold(60)                                           # the empty one clicks, it doesn't borrow the other's
    assert not fired(qol, mark) and not refused(qol, mark), ev(qol, mark)
    a.key("2")
    a.page.wait_for_timeout(800)
    mark = qol.con.mark
    for _ in range(8):
        a.attack_hold(60)
        a.page.wait_for_timeout(120)
    assert len(fired(qol, mark)) == 6 and not refused(qol, mark), ev(qol, mark)


def test_the_wheel_spun_through_nine_guns(duo):
    qol, a = duo
    a.close_any_screen()
    qol.scene.clear_inv(A)
    nine = ["glock_17", "hk_mp5a5", "m4a1", "m249", "kar98", "m870", "rpg7", "rhino357", "aa12"]
    for g in nine:
        assert qol.con.test("state", "gun-give", f"{A} {g}")["given"]
    a.aim(X, GROUND, Z, at=(X, GROUND + 40, Z + 40), stand_y=GROUND, dy=0.5)
    a.key("1")
    seen = len(a.g.console)
    for i in range(40):                                             # round and round, faster than any draw
        a.page.mouse.wheel(0, 100)
        a.page.wait_for_timeout(40 + (i % 5) * 30)
    a.page.wait_for_timeout(2500)
    slot = qol.con.player(A).get("slot")
    held = guns_in(qol)
    assert len(held) == 9
    mark = qol.con.mark
    a.attack_hold(80)
    a.page.wait_for_timeout(500)
    assert len(fired(qol, mark)) == 1 and not refused(qol, mark), (slot, ev(qol, mark))
    errors = [c for c in a.g.console[seen:] if ("[smp] gun" in c and "[smp] gun pack" not in c) or "Exception" in c]
    assert not errors, errors[-3:]
    a.screenshot("sk-sa-wheel")


@pytest.mark.parametrize("gun", ["glock_17", "m870"])
def test_a_frame_hitch_at_the_moment_the_rounds_go_in_counts_them_once(duo, gun):
    """The client puts the rounds in on its own clock and the server on its own; AMMO tells the client what the server
    counted. When the client's frame is late at that moment (a hitch: a chunk loading, a phone), the server's count is
    there first: the rounds must not be counted a second time when the client's own step follows (the HUD showed 4 for
    a magazine of 2 and the next clicks were shots the server refused: sound and recoil, no bullet)."""
    qol, a = duo
    r = ACT[gun]["reload"]
    at = r["empty_feed_0"] if "empty_feed_0" in r else r.get("intro_empty_feed", r.get("intro", 0.5))
    for go in range(3):
        arm(qol, a, gun, 0, 2)
        mark = qol.con.mark
        a.page.keyboard.press("r")
        wait_for(lambda: ev(qol, mark, "reload"), "reload starts", 6)
        a.page.wait_for_timeout(max(0, int(at * 1000) - 350))
        a.g.js("() => { const t = performance.now(); while (performance.now() - t < 700) {} }")   # the hitch
        wait_for(lambda: ev(qol, mark, "reloaded"), "reloaded", 12)
        a.page.wait_for_timeout(300)
        assert mag(qol) == 2
        empty_it(qol, a, gun, 2)


def beam_pixels(a, name):
    """How many pixels of the picture are laser green (far brighter and purer than grass or leaves)."""
    from PIL import Image
    im = Image.open(a.screenshot(name)).convert("RGB")
    w, h = im.size
    px = list(im.crop((0, 0, w, int(h * 0.8))).get_flattened_data())                # (not the hotbar)
    return sum(1 for r, g, b in px if g > 200 and g - max(r, b) > 110)


def test_a_laser_is_off_when_nobody_holds_the_gun(duo):
    """TaCZ draws the beam in first person and in a player's hand only (BeamRenderer.renderLaserBeam: firstPerson() or
    THIRD_PERSON_RIGHT_HAND). A gun lying on the ground or hanging in an item frame is switched off: no beam out of it."""
    qol, a = duo
    arm(qol, a, "m4a1", 30, 0)
    assert qol.con.test("state", "gun-attach", f"{A} laser=laser_compact")["ok"]
    a.aim(X, GROUND, Z, at=(X + 0.5, GROUND + 1.62, Z + 30), stand_y=GROUND, dy=0.5)
    a.page.wait_for_timeout(500)
    a.page.keyboard.press("F5")
    a.page.keyboard.press("F5")                                    # from the front: the beam of the gun in our hand
    a.page.wait_for_timeout(600)
    held = beam_pixels(a, "sk-laser-held")
    a.page.keyboard.press("F5")
    a.page.wait_for_timeout(300)
    assert held > 40, f"no beam on the gun in the hand ({held} px): the check can't see a laser"
    a.key("q")
    wait_for(lambda: not guns_in(qol), "the gun is on the ground", 5)
    a.aim(X, GROUND, Z, at=(X + 0.5, GROUND, Z + 3.5), stand_y=GROUND, dy=0.5)
    a.page.wait_for_timeout(1200)                                  # (it has landed; pickup needs us to walk there)
    lying = beam_pixels(a, "sk-laser-dropped")
    assert lying < 10, f"a beam shines out of the gun on the ground ({lying} px; {held} px in the hand)"


PAD_STUB = """() => {
  if (!window.__smpRealPads) window.__smpRealPads = navigator.getGamepads.bind(navigator);
  window.__pad = {axes: [0, 0, 0, 0], buttons: new Array(17).fill(0), on: true};
  navigator.getGamepads = function () {
    var p = window.__pad;
    if (!p.on) return [null];
    return [{id: 'test pad', index: 0, connected: true, mapping: 'standard', axes: p.axes.slice(),
             buttons: p.buttons.map(function (v) { return {value: v, pressed: v > 0.5, touched: v > 0}; })}];
  };
}"""
PAD_X, PAD_LT, PAD_RT, PAD_RB = 2, 6, 7, 5


@pytest.fixture
def pad(duo):
    qol, a = duo

    def button(b, v=1):
        a.g.js("([b, v]) => { window.__pad.buttons[b] = v; }", [b, v])
    a.g.js(PAD_STUB)
    a.page.wait_for_timeout(300)
    yield button
    a.g.js("() => { window.__pad.buttons = new Array(17).fill(0); }")
    a.page.wait_for_timeout(200)
    a.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")
    a.page.wait_for_timeout(200)


def test_a_controller_fires_reloads_and_keeps_a_pistol_semi_automatic(duo, pad):
    """RT is the trigger, X reloads (a tap; it must not throw the gun away), and a held RT on a semi-automatic is one
    shot, like a held mouse button: the 1.8 hit-repeat for held attacks is for swords, not for triggers."""
    qol, a = duo
    arm(qol, a, "glock_17", 5, 20)
    mark = qol.con.mark
    pad(PAD_RT, 1)
    a.page.wait_for_timeout(2000)
    pad(PAD_RT, 0)
    a.page.wait_for_timeout(400)
    assert len(fired(qol, mark)) == 1 and not refused(qol, mark), (fired(qol, mark), refused(qol, mark))
    mark = qol.con.mark
    pad(PAD_X, 1)
    a.page.wait_for_timeout(120)
    pad(PAD_X, 0)
    done = wait_for(lambda: ev(qol, mark, "reloaded"), "X reloads", 8)[0]
    assert guns_in(qol) == {0: ("glock_17", done["mag"])} and spare(qol) == 20 - (done["mag"] - 4), (guns_in(qol), spare(qol))
    a.page.wait_for_timeout(300)
    empty_with = qol.con.mark
    for _ in range(done["mag"] + 2):
        pad(PAD_RT, 1)
        a.page.wait_for_timeout(70)
        pad(PAD_RT, 0)
        a.page.wait_for_timeout(int(60000 / CFG["glock_17"]["rpm"]) + 150)
    a.page.wait_for_timeout(500)
    assert len(fired(qol, empty_with)) == done["mag"] and not refused(qol, empty_with), (
        len(fired(qol, empty_with)), refused(qol, empty_with))


def test_a_controller_holds_an_automatic_and_switching_guns_stops_it(duo, pad):
    qol, a = duo
    arm(qol, a, "m4a1", 30, 0)
    qol.con.run(f"item replace entity {A} hotbar.1 with stone")
    mark = qol.con.mark
    pad(PAD_RT, 1)
    a.page.wait_for_timeout(600)
    pad(PAD_RB, 1)                                                  # next slot, trigger still held
    a.page.wait_for_timeout(150)
    pad(PAD_RB, 0)
    a.page.wait_for_timeout(900)
    pad(PAD_RT, 0)
    a.page.wait_for_timeout(400)
    n = len(fired(qol, mark))
    assert 3 <= n <= 12, f"{n} shots in 0.6 s of held trigger at {CFG['m4a1']['rpm']} rpm"
    assert not refused(qol, mark), refused(qol, mark)
    assert qol.con.inv(A)["held"] == 1 and guns_in(qol) == {0: ("m4a1", 30 - n)}, (qol.con.inv(A)["held"], guns_in(qol))
    a.key("1")
    a.page.wait_for_timeout(ACT["m4a1"]["draw"] + 300)
    empty_it(qol, a, "m4a1", 30 - n)


SOUND_HOOK = """() => { if (window.__snd) return; const s = window.__snd = {live: 0, peak: 0, started: 0};
  const P = AudioBufferSourceNode.prototype, start = P.start;
  P.start = function (...a) { s.live++; s.started++; if (s.live > s.peak) s.peak = s.live;
    this.addEventListener('ended', () => { s.live--; }, {once: true}); return start.apply(this, a); }; }"""


def snd(p, reset=False):
    return p.g.js("(r) => { const s = window.__snd; if (r) { s.peak = s.live; s.started = 0; } return {live: s.live, peak: s.peak, started: s.started}; }", reset)


def test_three_machine_guns_at_once_and_then_silence(duo):
    """Everybody on full auto next to each other: the listener's sound sources stay bounded (the engine has ~30 voices),
    and when the firing stops nothing is left playing: no stuck loop, no voice that never ends. Then a reload cut by a
    switch: its sound stops with it instead of playing its clicks on over the next item."""
    qol, a = duo
    C = PLAYERS[2][1]
    others = [qol.player(B), qol.player(C)]
    arm(qol, a, "m249", 100, 0)
    for i, (name, p) in enumerate(zip((B, C), others)):
        p.close_any_screen()
        qol.con.run(f"gamemode survival {name}")
        qol.scene.clear_inv(name)
        p.aim(X + 3 + 2 * i, GROUND, Z, at=(X + 3 + 2 * i, GROUND + 40, Z + 40), stand_y=GROUND, dy=0.5)
        p.key("5")
        assert qol.con.test("state", "gun-give", f"{name} m249")["given"]
        p.key("1")
        assert qol.con.test("state", "gun-mag", f"{name} 100")["ok"]
    a.g.js(SOUND_HOOK)
    a.page.wait_for_timeout(ACT["m249"]["draw"] + 1500)
    base = snd(a, True)["live"]
    mark = qol.con.mark
    for p in others + [a]:
        p.grab()
        p.page.mouse.down()
    a.page.wait_for_timeout(4000)
    during = snd(a)
    for p in others + [a]:
        p.page.mouse.up()
    shots = {n: len(fired(qol, mark, who=n)) for n in (A, B, C)}
    assert all(v >= 20 for v in shots.values()), f"not everyone fired: {shots}"
    assert during["started"] >= 60, f"the listener played {during['started']} sounds for {sum(shots.values())} shots"
    assert during["peak"] - base <= 34, f"{during['peak']} sounds at once (before: {base}): the voice limit doesn't hold"
    quiet = wait_for(lambda: snd(a)["live"] <= base + 1, "silence 8 s after the last shot", 8, lambda: (snd(a), base))
    assert quiet
    for name in (B, C):
        qol.scene.clear_inv(name)
        qol.con.run(f"gamemode spectator {name}")
    # a reload's sound ends with the reload
    arm(qol, a, "m249", 5, 100)
    a.page.wait_for_timeout(2500)                                   # (the draw sound is over)
    base = snd(a)["live"]
    mark = qol.con.mark
    a.key("r")
    wait_for(lambda: ev(qol, mark, "reload"), "reload starts", 6)
    a.page.wait_for_timeout(700)
    assert snd(a)["live"] > base, "no reload sound is playing 0.7 s into a 6 s reload: the check can't hear it"
    a.key("5")                                                      # an empty slot
    a.page.wait_for_timeout(ACT["m249"]["put_away"] + 1500)         # (the put-away sound takes the reload's place)
    left = snd(a)["live"]
    assert left <= base, f"{left - base} sound(s) of the cancelled reload still playing after the gun was put away"


@pytest.mark.skipif(not __import__("os").environ.get("SMP_SHADER"), reason="SMP_SHADER=<pack zip> (a site with shader packs, e.g. finalreal)")
@pytest.mark.parametrize("gun", ["m4a1", "glock_17", "m870", "rpg7"])
def test_pictures_of_a_gun_under_a_shader_pack(duo, gun):
    """For eyes: the gun in the hand, the flash and the tracer with a real shader pack on, and the same gun without.
    One sheet per gun in <stack>/shots/shader/. The only assert: the gun is not a black shape under the pack."""
    import os
    from gun_sheets import Cast, crop, grid
    from stack import STACK
    qol, a = duo
    page = a.page
    qol.scene.clear_area(X, Z + 16, r=3)
    for i in range(-3, 4):
        for y in range(4):
            qol.scene.set(X + i * 2, GROUND + y, Z + 14, ["red_concrete", "white_concrete", "blue_concrete"][(i + y) % 3])
    shots, lum = [], {}
    for pack in (None, os.environ["SMP_SHADER"]):
        page.evaluate("(n) => window.__shaderPack(n)", pack)
        if pack:
            a.g.wait_until(lambda: (page.evaluate("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip()
                           == "Active", "the shader pack active", 180000)
        page.wait_for_timeout(4000)
        arm(qol, a, gun, CFG[gun]["mag"], 0)
        a.aim(X, GROUND, Z, at=(X + 0.5, GROUND + 1.7, Z + 14), stand_y=GROUND, dy=0.5)
        a.grab()
        page.wait_for_timeout(1500)
        name = "pack" if pack else "plain"
        with Cast(page) as c:
            c.some()
            page.wait_for_timeout(300)
            idle = c.at(c.now())[0]
        shots.append((f"{gun} · {name} · held", crop(idle)))
        # the gun's own pixels: the lower right quarter of the picture, where every viewmodel sits
        w, h = idle.size
        part = idle.crop((int(w * 0.62), int(h * 0.62), int(w * 0.95), int(h * 0.9))).convert("L")
        lum[name] = sum(part.getdata()) / (part.width * part.height)
        for aimed in (False, True):
            if aimed:
                page.mouse.down(button="right")
                page.wait_for_timeout(900)
            with Cast(page) as c:
                c.some()
                t = c.now()
                page.mouse.down()
                page.wait_for_timeout(60)
                page.mouse.up()
                page.wait_for_timeout(900)
            for dt in (0.03, 0.07, 0.12, 0.25):
                im, at = c.at(t + dt)
                shots.append((f"{gun} · {name} · fire{', aimed' if aimed else ''} {at - t:+.2f} s", crop(im)))
            if aimed:
                page.mouse.up(button="right")
            page.wait_for_timeout(ACT[gun].get("bolt_ms", 0) + 700)
        page.keyboard.press("F5")
        page.wait_for_timeout(1200)
        with Cast(page) as c:
            c.some()
            page.wait_for_timeout(300)
            shots.append((f"{gun} · {name} · third person", crop(c.at(c.now())[0], 0.5, 0.5, 0.9)))
        page.keyboard.press("F5")
        page.keyboard.press("F5")
        page.wait_for_timeout(500)
    page.evaluate("() => window.__shaderPack(null)")
    page.wait_for_timeout(3000)
    grid(shots, STACK / "shots" / "shader" / f"{gun}.png", 10, 400, 250)
    assert lum["pack"] > 0.35 * lum["plain"], f"{gun} under the pack is far darker than without: {lum}"


@pytest.mark.skipif(not __import__("os").environ.get("SMP_LAG_MS"), reason="SMP_LAG_MS=<ms each way> (browser network emulation)")
def test_a_laggy_player_reloads_and_empties_the_gun_without_a_refusal(duo):
    """The same cycle with the browser holding every packet back (Chromium's network emulation). First the proof that
    the emulation reaches the game socket at all: the server sees the ping and rewinds the target for the shot."""
    import os
    qol, a = duo
    lag = int(os.environ["SMP_LAG_MS"])
    b = qol.player(B)
    b.close_any_screen()
    qol.con.run(f"gamemode survival {B}")
    cdp = a.page.context.new_cdp_session(a.page)
    cdp.send("Network.enable")
    cdp.send("Network.emulateNetworkConditions", {"offline": False, "latency": lag, "downloadThroughput": -1, "uploadThroughput": -1})
    try:
        arm(qol, a, "m4a1", 3, 90)
        a.page.wait_for_timeout(12000)                              # (the server's ping is an average over keep-alives)
        qol.scene.tp(B, X + 0.5, GROUND, Z + 6.5, facing=(X + 0.5, GROUND + 1, Z))
        qol.con.run(f"effect give {B} minecraft:resistance 20 4 true")
        a.aim(X, GROUND, Z, at=(X + 0.5, GROUND + 1, Z + 6.5), stand_y=GROUND, dy=0.5)
        a.page.wait_for_timeout(1500)
        mark = qol.con.mark
        a.attack_hold(40)
        hit = wait_for(lambda: ev(qol, mark, "hit"), "a hit on the target", 6, lambda: ev(qol, mark))[0]
        assert hit["rewind"] >= max(1, lag // 50 - 1), f"the server doesn't see the lag (rewind {hit['rewind']} ticks): the emulation doesn't reach the game socket"
        qol.con.run(f"gamemode spectator {B}")
        a.aim(X, GROUND, Z, at=(X, GROUND + 40, Z + 40), stand_y=GROUND, dy=0.5)
        left = mag(qol)
        mark = qol.con.mark
        a.key("r")
        done = wait_for(lambda: ev(qol, mark, "reloaded"), "the reload finishes", 12)[0]
        assert done["mag"] == CFG["m4a1"]["mag"] and spare(qol) == 90 - (done["mag"] - left)
        a.page.wait_for_timeout(600)
        empty_it(qol, a, "m4a1", done["mag"])
        mark = qol.con.mark
        a.key("r")
        a.page.wait_for_timeout(500)
        a.key("5")                                                  # cut it, come back, and the counts still agree
        a.page.wait_for_timeout(700)
        a.key("1")
        a.page.wait_for_timeout(ACT["m4a1"]["draw"] + 600 + 2 * lag)
        empty_it(qol, a, "m4a1", mag(qol))
    finally:
        cdp.send("Network.emulateNetworkConditions", {"offline": False, "latency": 0, "downloadThroughput": -1, "uploadThroughput": -1})
        cdp.detach()
