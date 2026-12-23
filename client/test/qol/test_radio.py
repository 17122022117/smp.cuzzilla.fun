"""Hand radios end to end (owner 2026-12-21; smp-polish Radios, gateway voice.py, client smp-voice.js): three real
browser players with fake microphones (Chromium's test tone), the server deciding who holds / carries which channel, the
gateway routing radio frames, and the listeners' radio filter + squelch + HUD pill.

What must hold across the whole path: a held radio's push-to-talk reaches everyone carrying that channel however far
away (other dimensions too), nobody on another channel; a radio in the bag never transmits; someone near the speaker
hears the real voice, not a radio copy; spectators are off the air; right-click tunes it (shown on the item and the
HUD); and the one-time hints (picked up / crafted, the first call heard) fire once each, never again.
"""
import json
import time

import pytest

from qol_fixtures import GROUND

A, B, C = "smptester", "smpalt", "smpthird"
X, Z = 900, 300


def dbg(p):
    return json.loads(p.g.js("() => window.__smpVoice.debug()"))


def radio(p):
    return dbg(p)["radio"]


def setv(p, k, v):
    p.g.js("([k, v]) => window.__smpVoice.set(k, v)", [k, v])


def wait(cond, what, timeout=20):
    deadline = time.time() + timeout
    while not cond():
        assert time.time() < deadline, what
        time.sleep(0.3)


def grab(p, tries=5):
    """A freshly booted third page on a busy machine can miss the first click: try a few times."""
    for i in range(tries):
        try:
            return p.grab()
        except AssertionError:
            if i == tries - 1:
                raise
            time.sleep(2)


def give(qol, who, ch, where=""):
    assert qol.con.test("state", "radio-item", f"{who} {ch} {where}".strip())["given"]


def clear_radios(qol, *names):
    for n in names:
        qol.con.run(f"clear {n} minecraft:paper")      # radios sit on paper (like the hang glider)


def heard_radio(p, who):
    return radio(p)["recv"].get(who, 0)


@pytest.fixture
def trio(qol):
    ps = []
    for n in (A, B, C):                     # three software-rendered pages on a busy machine: a boot may time out once
        p = qol.player(n)
        try:
            grab(p)
        except AssertionError:
            qol.forget(n)
            p = qol.player(n)
        ps.append(p)
    for p in ps:
        p.close_any_screen()
        setv(p, "on", "true")
        setv(p, "mode", "ptt")
        qol.con.run(f"gamemode survival {p.name}")
    clear_radios(qol, A, B, C)
    qol.scene.clear_area(X, Z, r=4)
    qol.con.run(f"tp {A} {X} {GROUND} {Z}")
    qol.con.run(f"tp {B} {X + 300} {GROUND} {Z}")              # far beyond voice range (48)
    qol.con.run(f"tp {C} {X + 600} {GROUND} {Z}")
    for p in ps:                                                # mic permission + audio context need a gesture
        grab(p)
        p.g.js("() => window.__smpVoice.askMic()")
    wait(lambda: all(dbg(p)["ws"] for p in ps) and dbg(ps[0])["mic"] == "ok", "voice ready")
    yield ps
    for p in ps:
        p.page.keyboard.up("v")
        p.close_any_screen()
        qol.con.run(f"gamemode survival {p.name}")
    qol.con.run(f"execute in minecraft:overworld run tp {B} {X + 300} {GROUND} {Z}")
    qol.con.run("execute in minecraft:the_nether run forceload remove all")
    clear_radios(qol, A, B, C)


def talk(p, ms=2500):
    grab(p)
    p.page.keyboard.down("v")
    p.page.wait_for_timeout(ms)
    p.page.keyboard.up("v")
    p.page.wait_for_timeout(600)


def test_a_radio_in_the_bag_never_transmits_and_near_ears_get_the_real_voice(qol, trio):
    pa, pb, pc = trio
    give(qol, A, 7, "bag")
    give(qol, B, 7, "bag")
    wait(lambda: radio(pa)["rx"] == [7] and radio(pa)["tx"] == 0 and radio(pb)["rx"] == [7], "carried on both sides")
    talk(pa)
    assert heard_radio(pb, A) == 0, "a carried radio sent A's voice"
    # B walks up to A (10 blocks): A now holds the radio; B hears A's own voice, not a radio copy on top
    clear_radios(qol, A)
    give(qol, A, 7)
    qol.con.run(f"tp {B} {X + 10} {GROUND} {Z}")
    wait(lambda: radio(pa)["tx"] == 7, "A holds it")
    time.sleep(1.5)
    talk(pa)
    assert dbg(pb)["recv"].get(A, 0) > 20, f"near: the real voice: {dbg(pb)['recv']}"
    assert heard_radio(pb, A) == 0, "near: no echo through the radio"


def test_the_radio_crosses_dimensions_but_spectators_are_off_the_air(qol, trio):
    pa, pb, pc = trio
    give(qol, A, 21)
    give(qol, B, 21, "bag")
    nx, nz = X // 8, Z // 8
    qol.con.run(f"execute in minecraft:the_nether run forceload add {nx - 8} {nz - 8} {nx + 8} {nz + 8}")
    qol.con.run(f"execute in minecraft:the_nether run fill {nx - 2} 120 {nz - 2} {nx + 2} 123 {nz + 2} air")
    qol.con.run(f"execute in minecraft:the_nether run fill {nx - 2} 119 {nz - 2} {nx + 2} 119 {nz + 2} netherrack")
    qol.con.run(f"execute in minecraft:the_nether run tp {B} {nx + 0.5} 120 {nz + 0.5}")
    wait(lambda: radio(pb)["rx"] == [21] and radio(pa)["tx"] == 21, "B in the nether still carries 21")
    n = heard_radio(pb, A)
    talk(pa)
    assert heard_radio(pb, A) > n + 20, "the nether hears the overworld's radio"
    qol.con.run(f"gamemode spectator {B}")
    wait(lambda: radio(pb)["rx"] == [] and radio(pb)["pill"] == "", f"a spectator's radio is silent: {radio(pb)}")
    n = heard_radio(pb, A)
    talk(pa)
    assert heard_radio(pb, A) == n, "a spectator heard the radio"
    qol.con.run(f"gamemode spectator {A}")
    wait(lambda: radio(pa)["tx"] == 0, "a spectator can't talk on it")


def test_right_click_tunes_it_and_the_channel_shows_on_the_item_and_the_hud(qol, trio):
    pa, pb, pc = trio
    give(qol, A, 99)
    wait(lambda: radio(pa)["tx"] == 99, "holding 99")
    mark = qol.con.mark
    pa.open_screen(pa.use)                                       # right-click: the tuner
    st = qol.con.test("state", "radio", A)
    assert st["dial"] == {"count": 99, "name": "CH 99", "left": "-1  (to CH 98)", "right": "+1  (to CH 1)"}, st
    pa.click(pa.container_slot_xy(1, 5))                         # +1: 99 wraps round to 1
    st = qol.con.test("state", "radio", A)
    assert st["held"] == 1 and st["name"] == "Radio · CH 1", st
    assert st["dial"]["count"] == 1 and st["dial"]["name"] == "CH 1", st     # the dial's face follows
    pa.screenshot("radio-tuner")
    pa.click(pa.container_slot_xy(1, 6))                         # +10
    pa.click(pa.container_slot_xy(1, 2))                         # -10
    pa.click(pa.container_slot_xy(1, 3))                         # -1: back on 99... then
    pa.click(pa.container_slot_xy(1, 5))                         # +1 → 1
    assert qol.con.test("state", "radio", A)["held"] == 1
    inv = qol.con.inv(A)                                         # the menu's look-alike never lands in the bag / on the cursor
    papers = [v for v in inv["slots"].values() if "paper" in json.dumps(v)]
    assert len(papers) == 1 and inv["cursor"] is None, inv
    pa.close_screen()
    wait(lambda: radio(pa)["tx"] == 1 and "CH 1" in radio(pa)["pill"], f"HUD follows the dial: {radio(pa)}")
    tuned = [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "radio-tuned" and m["to"] == A]
    assert tuned and tuned[-1]["channel"] == "ACTIONBAR"
    qol.brand.assert_ok(tuned)
    assert qol.con.test("state", "radio", A)["recipe"], "the recipe exists (joining players discover it: recipe book)"


def test_the_how_to_and_the_first_call_hints_come_once_each(qol, trio):
    pa, pb, pc = trio
    for n in (A, B):
        qol.con.test("hints", n)
    mark = qol.con.mark
    give(qol, B, 33, "drop")                                     # B picks a radio up off the ground
    wait(lambda: radio(pb)["rx"] == [33], "B picked it up")
    give(qol, B, 34, "drop")                                     # a second one: no second how-to
    wait(lambda: radio(pb)["rx"] == [33, 34], "and the second")
    give(qol, A, 33)
    wait(lambda: radio(pa)["tx"] == 33, "A on 33")
    talk(pa)
    talk(pa)                                                     # a second call: no second "that was ..."
    msgs = [m for m in qol.con.logs("SMPMSG", mark) if m["key"].startswith("hint-radio")]
    how = [m for m in msgs if m["key"] == "hint-radio" and m["to"] == B]
    heard = [m for m in msgs if m["key"] == "hint-radio-heard" and m["to"] == B]
    assert len(how) == 1, msgs
    assert len(heard) == 1, msgs
    assert not [m for m in msgs if m["key"] == "hint-radio-heard" and m["to"] == A], "the speaker isn't told they called"
    ev = [e for e in qol.con.logs("SMPRADIO", mark) if e.get("event") == "heard-hint"]
    assert ev and ev[0]["from"] == A and ev[0]["channel"] == 33, ev
    qol.brand.assert_ok(msgs)


def test_pictures_for_the_owner(qol, trio):
    """Not an assertion test: first person with the radio held (HUD pill) and B's view while A calls."""
    pa, pb, pc = trio
    give(qol, A, 12)
    give(qol, B, 12)
    wait(lambda: radio(pa)["tx"] == 12 and radio(pb)["tx"] == 12, "both hold radios")
    pa.aim(X, GROUND, Z, at=(X + 8, GROUND + 1, Z + 3), dy=0.2)
    pa.page.wait_for_timeout(800)
    pa.screenshot("radio-held")
    grab(pa)
    pa.page.keyboard.down("v")
    try:
        wait(lambda: radio(pb)["pill"].startswith("CH 12"), "B hears the call")
        pb.screenshot("radio-call")
        pa.screenshot("radio-tx")
    finally:
        pa.page.keyboard.up("v")


def test_pictures_of_the_radio_from_every_side(qol, trio):
    """Not an assertion test: the radio in an item frame, on the ground, and in A's hand seen by B (third person)."""
    pa, pb, pc = trio
    clear_radios(qol, A, B)
    give(qol, A, 12)
    model = '{id:"minecraft:paper",count:1,components:{"minecraft:item_model":"smp:radio"}}'
    qol.con.run(f"setblock {X + 4} {GROUND + 1} {Z} stone")
    qol.con.run(f"summon item_frame {X + 3} {GROUND + 1} {Z} {{Facing:4b,Fixed:1b,Item:{model}}}")
    qol.con.run(f"summon item {X + 2.5} {GROUND} {Z + 1.2} {{Item:{model},PickupDelay:32767,Age:-32768}}")
    try:
        pa.aim(X, GROUND, Z, at=(X + 3, GROUND + 0.8, Z + 0.4), dy=0.2)
        pb.aim(X + 1.8, GROUND, Z - 1.8, at=(X, GROUND + 1.0, Z), dy=0.2)
        pa.page.wait_for_timeout(1500)
        pa.screenshot("radio-frame-ground")
        pb.screenshot("radio-third-person")
    finally:
        qol.con.run(f"kill @e[type=item_frame,x={X + 3},y={GROUND + 1},z={Z},distance=..2]")
        qol.con.run(f"kill @e[type=item,x={X + 2},y={GROUND},z={Z},distance=..4]")
        qol.con.run(f"setblock {X + 4} {GROUND + 1} {Z} air")
        qol.con.run(f"tp {B} {X + 300} {GROUND} {Z}")


def test_zz_a_held_radio_reaches_its_channel_far_away_and_nobody_else(qol, trio):
    pa, pb, pc = trio
    give(qol, A, 12)                    # in A's hand: talks on 12
    give(qol, B, 12, "bag")             # in B's bag: hears 12
    give(qol, C, 13, "bag")             # another channel
    wait(lambda: radio(pa)["tx"] == 12 and radio(pb)["rx"] == [12] and radio(pc)["rx"] == [13],
         f"the server's radio state reached the clients: {radio(pa)} {radio(pb)} {radio(pc)}")
    assert radio(pb)["tx"] == 0, "a radio in the bag doesn't talk"
    wait(lambda: "hold V to talk" in radio(pa)["pill"] and "CH 12" in radio(pa)["pill"], f"HUD while held: {radio(pa)}")
    wait(lambda: radio(pb)["pill"] == "radio CH 12", f"B's HUD while carried: {radio(pb)}", timeout=6)   # an earlier call fades
    # desktop: the label is drawn by the game's HUD beside the badge (SmpVoiceHud), not a page element over the game
    wait(lambda: (dbg(pb).get("hud") or {}).get("drawn", {}).get("label") == "radio CH 12", f"B's label in the HUD: {dbg(pb).get('hud')}", timeout=6)
    assert pb.g.js("() => !document.getElementById('smp-radio')"), "no radio pill element on desktop"
    near0, c0, r0, rb0, rc0 = dbg(pb)["recv"].get(A, 0), radio(pb)["calls"], radio(pb)["squelch"], heard_radio(pb, A), heard_radio(pc, A)
    self0 = radio(pa)["selfClicks"]
    grab(pa)
    pa.page.keyboard.down("v")
    try:
        wait(lambda: heard_radio(pb, A) > rb0 + 20, f"B hears A over the radio 300 blocks away: {radio(pb)}")
        assert radio(pa)["pill"] == "TX | CH 12", radio(pa)
        wait(lambda: radio(pb)["pill"] == f"CH 12 | {A}", f"B's HUD names the caller: {radio(pb)}", timeout=5)
        def loud():
            sp = [s for s in radio(pb)["speakers"] if s["who"] == A]
            return sp and sp[0]["level"] > 0.001
        wait(loud, "the radio voice is A's real tone, not silence", timeout=6)
    finally:
        pa.page.keyboard.up("v")
    pa.page.wait_for_timeout(1200)
    assert heard_radio(pc, A) == rc0, "channel 13 heard channel 12"
    assert dbg(pb)["recv"].get(A, 0) == near0, "no proximity voice across 300 blocks"
    assert radio(pb)["calls"] >= c0 + 1 and radio(pb)["squelch"] >= r0 + 2, f"squelch opened and closed: {radio(pb)}"
    assert radio(pa)["selfClicks"] >= self0 + 2, "the speaker hears their own radio key up and down"
