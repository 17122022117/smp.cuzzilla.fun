"""Hand radios, the hard way (hard-test phase, skeptic "sr"): what bored friends do to a walkie-talkie.

The worst radio bug is an open mic nobody knows about, so most of this file is about the moment transmission starts
and stops and the sign on the screen: the hand decides (switch slot, drop it, die), the "TX" sign is there whenever your
voice goes out on a channel and gone when it doesn't, and the HUD never tells you to hold a key when you are already
live. Then the item rules (five radios, both hands, the cartography table) and the listener's own controls.

Audio is checked by counting: frames the gateway routed to each listener (radio vs own voice) and the WebAudio gains
the client exposes; what it sounds like needs ears.
"""
import json
import time

import pytest

from qol_fixtures import GROUND

A, B, C = "smptester", "smpalt", "smpthird"
X, Z = 900, 360


def dbg(p):
    return json.loads(p.g.js("() => window.__smpVoice.debug()"))


def radio(p):
    return dbg(p)["radio"]


def setv(p, k, v):
    p.g.js("([k, v]) => window.__smpVoice.set(k, v)", [k, v])


def wait(cond, what, timeout=20):
    deadline = time.time() + timeout
    while not cond():
        assert time.time() < deadline, what() if callable(what) else what
        time.sleep(0.25)


def grab(p, tries=5):
    for i in range(tries):
        try:
            return p.grab()
        except AssertionError:
            if i == tries - 1:
                raise
            time.sleep(2)


def give(qol, who, ch, where=""):
    assert qol.con.test("state", "radio-item", f"{who} {ch} {where}".strip())["given"]


def server(qol, who):
    return qol.con.test("state", "radio", who)


def clear_radios(qol, *names):
    for n in names:
        qol.con.run(f"clear {n} minecraft:paper")


def heard(p, who):
    return radio(p)["recv"].get(who, 0)


def flowing(p, who, ms=1500):
    """Radio frames from `who` that reached p in the next `ms`."""
    n = heard(p, who)
    p.page.wait_for_timeout(ms)
    return heard(p, who) - n


@pytest.fixture
def trio(qol):
    ps = []
    for n in (A, B, C):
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
        setv(p, "radioVol", "1")
        setv(p, "voiceVol", "1")
        if p.g.js("() => window.__smpVoice.deafened()"):
            p.g.js("() => window.__smpVoice.toggleDeafen()")
        if p.g.js("() => window.__smpVoice.muted()"):
            p.g.js("() => window.__smpVoice.toggleMute()")
        qol.con.run(f"gamemode survival {p.name}")
        qol.con.run(f"clear {p.name}")
    qol.scene.clear_area(X, Z, r=4)
    qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..12]")
    qol.con.run(f"tp {A} {X}.5 {GROUND} {Z}.5")
    qol.con.run(f"tp {B} {X + 300} {GROUND} {Z}")              # far beyond voice range (48)
    qol.con.run(f"tp {C} {X + 600} {GROUND} {Z}")
    for p in ps:
        grab(p)
        p.page.keyboard.press("1")                              # the hook gives into the selected slot: make it slot 1
        p.g.js("() => window.__smpVoice.askMic()")
    wait(lambda: all(dbg(p)["ws"] and dbg(p)["mic"] == "ok" for p in ps), "voice ready")
    yield ps
    for p in ps:
        p.page.keyboard.up("v")
        p.close_any_screen()
        setv(p, "mode", "ptt")
        setv(p, "radioVol", "1")
        setv(p, "on", "true")
        p.g.js("() => { try { delete document.hidden; } catch (e) {} }")
        if p.g.js("() => window.__smpVoice.deafened()"):
            p.g.js("() => window.__smpVoice.toggleDeafen()")
        qol.con.test("state", "respawn", p.name)
        qol.con.run(f"gamemode survival {p.name}")
        qol.con.run(f"clear {p.name}")
    setv(ps[1], f"vol:{A}", "1")
    qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..12]")


# ------------------------------------------------------------------------------------------------ the open-mic sign
def test_the_tx_sign_stays_up_while_someone_else_talks_on_the_channel(qol, trio):
    """Two people keying up at once is normal on a radio. Whoever transmits must keep seeing that they do."""
    pa, pb, pc = trio
    give(qol, A, 5)
    give(qol, B, 5)
    wait(lambda: radio(pa)["tx"] == 5 and radio(pb)["tx"] == 5, "both hold channel 5")
    grab(pa), grab(pb)
    pb.page.keyboard.down("v")
    pa.page.keyboard.down("v")
    try:
        wait(lambda: flowing(pa, B, 600) > 5 and flowing(pb, A, 600) > 5, "both calls flow")
        for _ in range(6):                                       # B's voice keeps arriving: A's sign must not flip away
            assert dbg(pa)["state"] == "talking"
            assert radio(pa)["pill"].startswith("TX | CH 5"), f"A is on the air without the TX sign: {radio(pa)['pill']!r}"
            pa.page.wait_for_timeout(300)
        assert B in radio(pa)["pill"], f"... and still sees who else is talking: {radio(pa)['pill']!r}"
    finally:
        pa.page.keyboard.up("v")
        pb.page.keyboard.up("v")


def test_the_hud_never_says_hold_a_key_when_the_radio_is_already_live(qol, trio):
    """Voice-activated (the phone default) and always-on players transmit on the channel whenever they make a sound
    with a radio in the hand. "hold V to talk" would tell them the opposite."""
    pa, pb, pc = trio
    give(qol, A, 6)
    give(qol, B, 6, "bag")
    wait(lambda: radio(pa)["tx"] == 6 and radio(pb)["rx"] == [6], "A holds 6, B carries 6")
    wait(lambda: "hold V to talk" in radio(pa)["pill"], "push-to-talk: the pill names the key")
    setv(pa, "mode", "vad")
    wait(lambda: "hold" not in radio(pa)["pill"], lambda: f"the pill follows the mode on its next frame: {radio(pa)}", timeout=3)
    seen = set()
    deadline = time.time() + 8                                   # Chromium's fake mic beeps: both idle and talking show up
    while time.time() < deadline:
        d = dbg(pa)
        seen.add((d["state"], d["radio"]["pill"]))
        pa.page.wait_for_timeout(100)
    assert heard(pb, A) > 0, "voice-activated: the beeps went out on channel 6 without any key"
    pills = {pill for _, pill in seen}
    assert not [x for x in pills if "hold" in x], f"voice-activated, radio in hand: the HUD says to hold a key: {pills}"
    assert "radio CH 6 | on air when you speak" in pills and "TX | CH 6" in pills, pills
    pa.g.js("() => window.__smpVoice.toggleMute()")              # muted: nothing goes out, and the pill says why
    try:
        wait(lambda: radio(pa)["pill"] == "radio CH 6 | muted", lambda: f"{radio(pa)}")
        assert flowing(pb, A, 1200) == 0
    finally:
        pa.g.js("() => window.__smpVoice.toggleMute()")


def test_a_hidden_tab_lets_go_of_push_to_talk(qol, trio):
    """Phones: the app goes to the background with the talk key / button still down. Browsers don't promise a blur
    (iOS often sends only visibilitychange), and the key-up never arrives: on return the mic must not still be open."""
    pa, pb, pc = trio
    give(qol, A, 8)
    give(qol, B, 8, "bag")
    wait(lambda: radio(pa)["tx"] == 8 and radio(pb)["rx"] == [8], "A holds 8")
    grab(pa)
    pa.page.keyboard.down("v")
    wait(lambda: flowing(pb, A, 500) > 5, "A is on the air")
    pa.g.js("() => { Object.defineProperty(document, 'hidden', { get: () => true, configurable: true });"
            " document.dispatchEvent(new Event('visibilitychange')); }")
    pa.g.js("() => { delete document.hidden; document.dispatchEvent(new Event('visibilitychange')); }")   # ... and back
    pa.page.wait_for_timeout(800)
    assert dbg(pa)["state"] == "idle", "back from the background: still transmitting (the key-up was lost)"
    assert flowing(pb, A, 1000) == 0
    pa.page.keyboard.up("v")


# ------------------------------------------------------------------------------------------------ the hand decides
def test_transmission_follows_the_hand_exactly(qol, trio):
    pa, pb, pc = trio
    give(qol, A, 9)
    give(qol, B, 9, "bag")
    wait(lambda: radio(pa)["tx"] == 9 and radio(pb)["rx"] == [9], "A holds 9, B carries 9")
    grab(pa)
    pa.page.keyboard.down("v")
    try:
        wait(lambda: flowing(pb, A, 500) > 5, "A is on the air")
        assert radio(pa)["pill"] == "TX | CH 9"
        # switch to another slot with the key still down: off the air, sign gone, still carried
        pa.page.keyboard.press("2")
        wait(lambda: radio(pa)["tx"] == 0, "the server saw the slot change", timeout=3)
        pa.page.wait_for_timeout(300)
        assert flowing(pb, A, 1500) == 0, "the radio left the hand but the call went on"
        assert radio(pa)["pill"] == "radio CH 9", radio(pa)
        # ... and back: on the air again (the key never went up)
        pa.page.keyboard.press("1")
        wait(lambda: flowing(pb, A, 500) > 5, "back in the hand: on the air again")
        assert radio(pa)["pill"] == "TX | CH 9"
        # the inventory open: push-to-talk keeps working (owner)
        pa.page.keyboard.press("e")
        pa.page.wait_for_timeout(800)
        assert qol.con.player(A)["open"] != "" and flowing(pb, A, 1000) > 10, "inventory open: the call stopped"
        pa.close_screen()
        # the tuner open, and tuning mid-call: the call moves to the new channel with the click
        pa.open_screen(pa.use)
        pa.click(pa.container_slot_xy(1, 5))                     # +1 → 10
        wait(lambda: server(qol, A)["tx"] == 10, "tuned to 10 while talking")
        pa.page.wait_for_timeout(500)
        assert flowing(pb, A, 1500) == 0, "A tuned away mid-call but channel 9 still hears them"
        pa.click(pa.container_slot_xy(1, 3))                     # -1 → 9
        wait(lambda: flowing(pb, A, 500) > 5, "tuned back: channel 9 hears the rest")
        pa.close_screen()
        grab(pa)
        # Q: the radio is on the ground, the key still down
        pa.page.keyboard.press("q")
        wait(lambda: radio(pa)["tx"] == 0 and radio(pa)["rx"] == [], "dropped", timeout=3)
        qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..12]")
        pa.page.wait_for_timeout(300)
        assert flowing(pb, A, 1500) == 0, "a radio on the ground still sent its owner's voice"
        assert radio(pa)["pill"] == "", radio(pa)
        # typing: chat takes the key
        give(qol, A, 9)
        wait(lambda: flowing(pb, A, 500) > 5, "a new radio in the hand, key still down")
        pa.page.keyboard.press("t")
        pa.page.wait_for_timeout(900)
        assert flowing(pb, A, 1000) == 0 and dbg(pa)["state"] == "idle", "typing in chat with the mic open"
        pa.close_screen()
    finally:
        pa.page.keyboard.up("v")


def test_dying_mid_call_ends_it_and_the_dead_hear_nothing(qol, trio):
    pa, pb, pc = trio
    qol.con.run("gamerule keep_inventory true")
    try:
        give(qol, A, 14)
        give(qol, B, 14)
        wait(lambda: radio(pa)["tx"] == 14 and radio(pb)["tx"] == 14, "both on 14")
        grab(pa), grab(pb)
        pa.page.keyboard.down("v")
        wait(lambda: flowing(pb, A, 500) > 5, "A is on the air")
        qol.con.run(f"kill {A}")
        wait(lambda: dbg(pa)["state"] == "idle", "a dead player stops transmitting", timeout=4)
        pa.page.wait_for_timeout(500)
        assert flowing(pb, A, 1200) == 0
        assert radio(pa)["pill"] == "", f"death screen: the radio pill is gone: {radio(pa)}"
        pa.page.keyboard.up("v")
        # B calls: the dead hear nothing (the server leaves them out; the relay forgets them with that post)
        pb.page.keyboard.down("v")
        pb.page.wait_for_timeout(700)
        assert flowing(pa, B, 1500) == 0, "the death screen still plays the radio"
        qol.con.test("state", "respawn", A)
        wait(lambda: flowing(pa, B, 500) > 5, "respawned with the radio (keepInventory): hears it again")
    finally:
        pa.page.keyboard.up("v")
        pb.page.keyboard.up("v")
        qol.con.run("gamerule keep_inventory false")


# ------------------------------------------------------------------------------------------------ item rules
def put(qol, who, ch, slot):
    """A radio on `ch` into inventory slot `slot` (via the main hand)."""
    give(qol, who, ch)
    qol.con.run(f"item replace entity {who} {slot} from entity {who} weapon.mainhand")
    qol.con.run(f"item replace entity {who} weapon.mainhand with air")


def test_five_radios_both_hands_and_every_place_one_can_sit(qol, trio):
    pa, pb, pc = trio
    for ch, slot in ((50, "container.9"), (40, "container.10"), (30, "container.17"), (20, "container.35"), (10, "container.8")):
        put(qol, A, ch, slot)
    st = server(qol, A)
    assert st["tx"] == 0 and st["rx"] == [10, 20, 30, 40], f"five carried: the four lowest channels play: {st}"
    wait(lambda: radio(pa)["rx"] == [10, 20, 30, 40] and radio(pa)["pill"] == "radio CH 10, 20, 30, 40", lambda: f"{radio(pa)}")
    # both hands: the main hand talks; the off hand alone talks too; both are heard
    qol.con.run(f"clear {A}")
    give(qol, A, 71)
    give(qol, A, 72, "off")
    assert server(qol, A)["tx"] == 71 and server(qol, A)["rx"] == [71, 72]
    qol.con.run(f"item replace entity {A} weapon.mainhand with stone")
    assert server(qol, A)["tx"] == 72, "off hand alone: talks on it"
    # places that are not "carried": armour slot counts (it is on you), a shulker box / bundle in the bag does not
    qol.con.run(f"clear {A}")
    put(qol, A, 61, "armor.head")
    assert server(qol, A)["rx"] == [61], "worn on the head: carried"
    qol.con.run(f"clear {A}")
    give(qol, A, 62)
    qol.con.run(f"item replace entity {A} enderchest.0 from entity {A} weapon.mainhand")
    qol.con.run(f"item replace entity {A} weapon.mainhand with air")
    st = server(qol, A)
    assert st["tx"] == 0 and st["rx"] == [], f"a radio in the ender chest is silent: {st}"
    qol.con.run(f"item replace entity {A} enderchest.0 with air")
    # a channel outside the dial on the item itself (an edited item) is channel 1, never a wild number
    for bad in (0, -5, 100, 100000):
        qol.con.run(f"clear {A}")
        give(qol, A, bad)
        assert server(qol, A)["tx"] == 1 and server(qol, A)["held"] == 1, (bad, server(qol, A))


def test_tuning_spam_lands_on_the_right_channel(qol, trio):
    pa, pb, pc = trio
    give(qol, A, 95)
    give(qol, B, 95)
    wait(lambda: radio(pa)["tx"] == 95, "holding 95")
    mark = qol.con.mark
    pa.open_screen(pa.use)
    x, y = pa.container_slot_xy(1, 5)
    pa.click((x, y))                                             # one careful click (pointer settles), then the spam
    for _ in range(20):
        pa.page.mouse.click(x, y)
    pa.page.wait_for_timeout(1500)
    tuned = [e for e in qol.con.logs("SMPRADIO", mark) if e.get("event") == "tuned" and e["player"] == A]
    assert len(tuned) >= 10, f"the spam clicks reached the server: {len(tuned)}"
    want = (95 - 1 + len(tuned)) % 99 + 1
    st = server(qol, A)
    assert st["held"] == want == tuned[-1]["channel"] and st["dial"]["count"] == want, (st, len(tuned))
    assert st["name"] == f"Radio · CH {want}"
    inv = qol.con.inv(A)
    papers = [v for v in inv["slots"].values() if "paper" in json.dumps(v)]
    assert len(papers) == 1 and inv["cursor"] is None, f"no look-alike left the dial: {inv}"
    pa.close_screen()
    wait(lambda: radio(pa)["tx"] == want, "the HUD follows")


def test_a_radio_is_not_paper_for_the_cartography_table(qol, trio):
    """The radio sits on paper. A map + paper in the cartography table makes a bigger map and eats the paper."""
    pa, pb, pc = trio
    qol.con.run(f"setblock {X + 2} {GROUND} {Z} cartography_table")
    try:
        qol.con.run(f"give {A} map")
        pa.aim(X, GROUND, Z, at=(X + 8, GROUND + 6, Z), dy=0.5)  # look at the sky: using the empty map draws it
        pa.use()
        wait(lambda: "filled_map" in json.dumps(qol.con.inv(A)["slots"]), "a drawn map")
        qol.con.run(f"item replace entity {A} container.1 from entity {A} weapon.mainhand")
        give(qol, A, 44)                                         # the radio in slot 1 (main hand), the map in slot 2
        pa.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.5)
        mark = qol.con.mark
        pa.open_screen(pa.use, name="CartographyTableScreen")
        # hotbar slots sit at y 142; map → top-left slot (15,15), paper → (15,52), result (145,39)
        pa.move(pa.screen_xy(8 + 18, 142), pa.screen_xy(15, 15))
        pa.move(pa.screen_xy(8, 142), pa.screen_xy(15, 52))
        pa.click(pa.screen_xy(145, 39))                          # take the result
        pa.page.wait_for_timeout(500)
        pa.close_screen()
        pa.page.wait_for_timeout(500)
        inv = qol.con.inv(A)
        radios = [v for v in list(inv["slots"].values()) + [inv["cursor"]] if v and "radio" in json.dumps(v).lower()]
        assert len(radios) == 1, f"the cartography table ate the radio as paper: {inv}"
        assert [e for e in qol.con.logs("SMPSPECIAL", mark) if e.get("event") == "map-blocked"], "the result click was refused"
    finally:
        qol.con.run(f"setblock {X + 2} {GROUND} {Z} air")
        qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..12]")


# ------------------------------------------------------------------------------------------------ the listener's controls
def test_the_listeners_own_controls_rule_the_radio(qol, trio):
    pa, pb, pc = trio
    give(qol, A, 15)
    give(qol, B, 15, "bag")
    give(qol, C, 15, "bag")
    wait(lambda: radio(pa)["tx"] == 15 and radio(pb)["rx"] == [15] and radio(pc)["rx"] == [15], "A talks, B + C carry 15")
    grab(pa)
    pa.page.keyboard.down("v")
    try:
        wait(lambda: flowing(pb, A, 500) > 5 and flowing(pc, A, 500) > 5, "both hear A")

        def gain(p):
            sp = [s for s in radio(p)["speakers"] if s["who"] == A]
            return sp[0]["gain"] if sp else None
        assert gain(pb) == 1
        setv(pb, "radioVol", "0")                                # the radio volume slider at 0: silent
        wait(lambda: gain(pb) == 0, "radio volume 0 silences the radio")
        setv(pb, "radioVol", "0.5")
        wait(lambda: gain(pb) == 0.5, "... and scales it")
        setv(pb, f"vol:{A}", "0")                                # that person muted: their radio voice too
        wait(lambda: gain(pb) == 0, "a muted player is muted on the radio too")
        setv(pb, f"vol:{A}", "1")
        setv(pb, "radioVol", "1")
        # deafened: the relay sends nothing at all
        pb.g.js("() => window.__smpVoice.toggleDeafen()")
        pb.page.wait_for_timeout(700)
        assert flowing(pb, A, 1200) == 0, "a deafened player still got radio frames"
        pb.g.js("() => window.__smpVoice.toggleDeafen()")
        wait(lambda: flowing(pb, A, 500) > 5, "undeafened: hears it again")
        # voice switched off: nothing, and no pill pretending the radio works
        setv(pc, "on", "false")
        pc.page.wait_for_timeout(700)
        assert flowing(pc, A, 1200) == 0, "voice off but the radio still arrives"
        assert radio(pc)["pill"] == "", radio(pc)
        setv(pc, "on", "true")
        wait(lambda: flowing(pc, A, 500) > 5, "voice back on: the radio too", timeout=30)
    finally:
        pa.page.keyboard.up("v")


def test_no_silent_ring_at_the_edge_of_earshot(qol, trio):
    """40 blocks from the caller the real voice is at a fifth of its volume (nothing at 48): a channel mate there gets
    the radio instead, never both; with no radio they get the faint voice as before."""
    pa, pb, pc = trio
    give(qol, A, 22)
    give(qol, B, 22, "bag")
    qol.con.run(f"tp {B} {X + 40} {GROUND} {Z}")
    qol.con.run(f"tp {C} {X + 40} {GROUND} {Z + 3}")            # C carries no radio
    wait(lambda: radio(pa)["tx"] == 22 and radio(pb)["rx"] == [22], "A holds 22, B carries 22 forty blocks away")
    time.sleep(1.5)
    v0, c0, rc0 = dbg(pb)["recv"].get(A, 0), dbg(pc)["recv"].get(A, 0), heard(pc, A)
    grab(pa)
    pa.page.keyboard.down("v")
    try:
        wait(lambda: flowing(pb, A, 500) > 5, "40 blocks away on the channel: the radio")
        pa.page.wait_for_timeout(1000)
        assert dbg(pb)["recv"].get(A, 0) == v0, "... and not the faint voice on top (no echo)"
        assert dbg(pc)["recv"].get(A, 0) > c0 + 20 and heard(pc, A) == rc0, "no radio: the real voice, as always"
    finally:
        pa.page.keyboard.up("v")


def test_that_was_x_on_your_radio_only_when_it_came_over_the_radio(qol, trio):
    """Standing next to the caller you hear their own voice, not the radio (no echo): "that was <who> on your radio"
    there is wrong, and it spends the one-time hint before the first real call."""
    pa, pb, pc = trio
    qol.con.test("hints", B)
    give(qol, A, 33)
    give(qol, B, 33, "bag")
    qol.con.run(f"tp {B} {X + 6} {GROUND} {Z}")
    wait(lambda: radio(pa)["tx"] == 33 and radio(pb)["rx"] == [33], "A holds 33, B carries 33 six blocks away")
    time.sleep(1.5)
    mark = qol.con.mark
    v0, r0 = dbg(pb)["recv"].get(A, 0), heard(pb, A)
    grab(pa)
    pa.page.keyboard.down("v")
    try:
        wait(lambda: dbg(pb)["recv"].get(A, 0) > v0 + 20, "B hears A's own voice")
        pa.page.wait_for_timeout(1500)
        assert heard(pb, A) == r0, "no radio copy next to the caller"
        said = [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "hint-radio-heard" and m["to"] == B]
        assert not said, "B heard A's own voice, and was told it came over the radio"
        qol.con.run(f"tp {B} {X + 300} {GROUND} {Z}")
        wait(lambda: flowing(pb, A, 500) > 5, "far away: now it is the radio")
        wait(lambda: [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "hint-radio-heard" and m["to"] == B],
             "the first real radio call explains itself")
    finally:
        pa.page.keyboard.up("v")


# ------------------------------------------------------------------------------------------------ pictures
def test_zz_pictures_of_the_radio_in_the_hand_from_every_side(qol, trio):
    """Not an assertion test: B walks round A (who faces east, +x) and takes pictures: main hand from the front, the
    right, the back and the left; the off hand; sneaking; in a boat; and A's own third-person view."""
    pa, pb, pc = trio
    give(qol, A, 12)
    qol.con.run(f"tp {A} {X}.5 {GROUND} {Z}.5 -90 0")
    wait(lambda: radio(pa)["tx"] == 12, "A holds it")

    def shot(name, bx, bz, by=GROUND):
        pb.aim(bx, by, bz, at=(X, GROUND + 1, Z), dy=0.0)
        pb.page.wait_for_timeout(900)
        pb.screenshot(f"sk-sr-{name}")

    try:
        shot("main-front", X + 2, Z)
        shot("main-right", X, Z + 2)
        shot("main-back", X - 2, Z)
        shot("main-left", X, Z - 2)
        shot("main-front-right-close", X + 1, Z + 1)
        qol.con.run(f"clear {A}")
        give(qol, A, 12, "off")
        shot("off-front", X + 2, Z)
        shot("off-left", X, Z - 2)
        qol.con.run(f"clear {A}")
        give(qol, A, 12)
        grab(pa)
        pa.page.keyboard.down("Shift")
        shot("sneak-front-right", X + 2, Z + 1)
        pa.page.keyboard.up("Shift")
        pa.page.keyboard.press("F5")                             # A's own view from behind
        pa.page.wait_for_timeout(900)
        pa.screenshot("sk-sr-own-third-person-back")
        pa.page.keyboard.press("F5")                             # ... and from the front
        pa.page.wait_for_timeout(900)
        pa.screenshot("sk-sr-own-third-person-front")
        pa.page.keyboard.press("F5")
        qol.con.run(f"execute at {A} run summon oak_boat ~ ~ ~ {{Rotation:[-90f,0f]}}")
        qol.con.run(f"ride {A} mount @e[type=oak_boat,x={X},y={GROUND},z={Z},distance=..3,limit=1]")
        shot("boat-front-right", X + 2, Z + 1)
        qol.con.run(f"ride {A} dismount")
    finally:
        pa.page.keyboard.up("Shift")
        qol.con.run(f"kill @e[type=oak_boat,x={X},y={GROUND},z={Z},distance=..6]")
        qol.con.run(f"tp {B} {X + 300} {GROUND} {Z}")
