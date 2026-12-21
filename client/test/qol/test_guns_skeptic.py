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
        qol.con.test("state", "gun-give", f"{A} ammo {CFG[gun]['ammo']} {spare_rounds}")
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
