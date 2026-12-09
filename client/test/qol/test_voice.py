"""Proximity voice end to end: two real browser players with fake microphones (Chromium's test tone), the gateway
relay and the smp-polish position feed. docs/QOL3-PLAN.md V.

What each test proves happens across the WHOLE path (mic → Opus → /voice → server-side range gate → the other
browser's decoder → name tag mark): near players hear each other, far / other-world / deafened ones don't, the talk
modes and keys work, and the speaker's name tag carries the mic (smp-polish VoiceTags via TAB's tagsuffix; owner
2026-12-09: replaces the client-drawn icon over heads, which lagged).
"""
import json
import time

import pytest

from qol_fixtures import GROUND

A, B = "smptester", "smpalt"
X, Z = 900, 0


def dbg(p):
    return json.loads(p.g.js("() => window.__smpVoice.debug()"))


def setv(p, k, v):
    p.g.js("([k, v]) => window.__smpVoice.set(k, v)", [k, v])


def recv_from(p, name):
    return dbg(p)["recv"].get(name, 0)


def tag(qol, name):
    """What smp-polish puts in NAME's name tag: {"mark": talking|muted|"", "placeholder": TAB tagsuffix text}."""
    return qol.con.test("state", "voice-tags").get(name, {})


def wait(cond, what, timeout=20):
    deadline = time.time() + timeout
    while not cond():
        assert time.time() < deadline, what
        time.sleep(0.3)


@pytest.fixture
def pair(qol):
    pa, pb = qol.player(A), qol.player(B)
    for p in (pa, pb):
        p.close_any_screen()
        setv(p, "on", "true")
        setv(p, "mode", "ptt")
    qol.scene.clear_area(X, Z, r=4)
    # face each other, 10 blocks apart, A looking at B's head
    pa.aim(X, GROUND, Z, at=(X + 10, GROUND + 1, Z), dy=0.8)
    pb.aim(X + 10, GROUND, Z, at=(X, GROUND + 1, Z), dy=0.8)
    for p in (pa, pb):                     # mic permission (fake device) + audio context need a gesture: the grab click
        p.grab()
        p.g.js("() => window.__smpVoice.askMic()")
    wait(lambda: dbg(pa)["mic"] == "ok" and dbg(pa)["ws"] and dbg(pb)["ws"], f"voice ready: {dbg(pa)} {dbg(pb)}")
    time.sleep(1.5)                        # positions reach the relay (5 Hz) and both are 'near'
    yield pa, pb
    for p in (pa, pb):
        qol.con.test("state", "respawn", p.name)           # a failed test must not leave a death screen behind
        setv(p, "mode", "ptt")
        p.page.keyboard.up("v")


def test_a_near_player_hears_and_sees_the_talking_icon(qol, pair):
    pa, pb = pair
    before = recv_from(pb, A)
    setv(pa, "mode", "always")
    wait(lambda: recv_from(pb, A) > before + 20, f"B receives A's voice: {dbg(pb)}")
    assert dbg(pa)["codec"] in (1, 2) and dbg(pa)["state"] == "talking"
    wait(lambda: tag(qol, A).get("mark") == "talking", f"mic in A's name tag: {tag(qol, A)}", timeout=5)
    assert tag(qol, A)["placeholder"] == " &#8fd19e\ue103", tag(qol, A)       # brand glow mic after the name
    assert not dbg(pb)["icons"], "no client-drawn icons over heads any more"
    # Chromium's fake microphone beeps (silence in between): some decoded frame must carry the tone
    def loud():
        sp = [s for s in dbg(pb)["speakers"] if s["name"] == A]
        return sp and sp[0]["level"] > 0.001
    wait(loud, "decoded audio isn't silence", timeout=6)


def test_far_away_or_another_world_hears_nothing(qol, pair):
    pa, pb = pair
    setv(pa, "mode", "always")
    wait(lambda: recv_from(pb, A) > 5, "near first")
    qol.con.run(f"tp {B} {X + 120} {GROUND} {Z}")            # 120 blocks: out of range
    time.sleep(2)
    n = recv_from(pb, A)
    time.sleep(2)
    assert recv_from(pb, A) == n, "audio crossed 120 blocks"
    qol.con.run(f"tp {B} {X + 6} {GROUND} {Z}")
    wait(lambda: recv_from(pb, A) > n + 5, "back in range")
    qol.con.run(f"execute in minecraft:the_nether run setblock {X + 6} 119 {Z} glass")   # something to stand on
    qol.con.run(f"execute in minecraft:the_nether run tp {B} {X + 6} 120 {Z}")
    time.sleep(2)
    n = recv_from(pb, A)
    time.sleep(2)
    assert recv_from(pb, A) == n, "audio crossed dimensions"
    qol.con.run(f"execute in minecraft:overworld run tp {B} {X + 10} {GROUND} {Z}")


def test_push_to_talk_only_while_held(qol, pair):
    pa, pb = pair
    setv(pa, "mode", "ptt")
    time.sleep(1)
    n = dbg(pa)["sent"]
    time.sleep(1.5)
    assert dbg(pa)["sent"] == n, "push-to-talk sent without the key"
    pa.page.keyboard.down("v")
    wait(lambda: dbg(pa)["sent"] > n + 20, "holding V sends")
    assert dbg(pa)["state"] == "talking"
    pa.page.keyboard.up("v")
    time.sleep(0.6)
    n = dbg(pa)["sent"]
    time.sleep(1.5)
    assert dbg(pa)["sent"] <= n + 2 and dbg(pa)["state"] == "idle"
    wait(lambda: tag(qol, A).get("mark") == "", f"mic gone from A's name tag: {tag(qol, A)}", timeout=5)


def test_mute_and_deafen_keys_and_their_icons(qol, pair):
    pa, pb = pair
    setv(pa, "mode", "always")
    wait(lambda: recv_from(pb, A) > 5, "near first")
    pa.page.keyboard.press("m")                                  # mute
    wait(lambda: dbg(pa)["state"] == "muted", "A muted")
    n = recv_from(pb, A)
    time.sleep(1.5)
    assert recv_from(pb, A) <= n + 2, "a muted player was heard"
    wait(lambda: tag(qol, A).get("mark") == "muted", f"struck mic in A's name tag: {tag(qol, A)}", timeout=5)
    pa.page.keyboard.press("m")                                  # unmute
    wait(lambda: dbg(pa)["state"] == "talking", "A talking again")
    pb.page.keyboard.press("n")                                  # B deafens: hears nothing
    wait(lambda: dbg(pb)["state"] == "deafened", "B deafened")
    time.sleep(0.5)
    n = recv_from(pb, A)
    time.sleep(1.5)
    assert recv_from(pb, A) == n, "a deafened player still got audio"
    wait(lambda: tag(qol, B).get("mark") == "muted", f"deafened shows the struck mic: {tag(qol, B)}", timeout=5)
    pb.page.keyboard.press("n")


def test_voice_off_sends_nothing_and_shows_no_mark(qol, pair):
    pa, pb = pair
    setv(pa, "on", "false")
    wait(lambda: dbg(pa)["state"] == "off", "A off")
    n = dbg(pa)["sent"]
    pa.page.keyboard.down("v")
    time.sleep(1)
    pa.page.keyboard.up("v")
    assert dbg(pa)["sent"] == n
    wait(lambda: tag(qol, A).get("mark") == "", f"voice off: nothing in A's name tag: {tag(qol, A)}", timeout=5)
    setv(pa, "on", "true")


def test_per_player_volume_only_changes_that_speaker_for_me(qol, pair):
    pa, pb = pair
    setv(pa, "mode", "always")
    wait(lambda: recv_from(pb, A) > 10, "near first")
    assert A in json.loads(pb.g.js("() => window.__smpVoice.get('nearby')")), "A in B's people-nearby list"

    def gain():
        sp = [s for s in dbg(pb)["speakers"] if s["name"] == A]
        return sp[0]["gain"] if sp else None
    wait(lambda: gain() == 1, f"default volume: {dbg(pb)['speakers']}")
    pb.g.js("() => window.__smpVoice.set('vol:smptester', '0')")          # B mutes A, for B only
    wait(lambda: gain() == 0, f"A muted for B: {dbg(pb)['speakers']}")
    assert float(pb.g.js("() => window.__smpVoice.get('vol:smptester')")) == 0
    assert dbg(pa)["state"] == "talking", "A still talks (only B's playback changed)"
    pb.g.js("() => window.__smpVoice.set('vol:smptester', '1')")
    wait(lambda: gain() == 1, "back to normal")
    pb.g.js("() => window.__smpVoice.set('vol:bad name!', '0')")          # names are checked
    assert "bad name!" not in pb.g.js("() => window.__smpVoice.get('vols')")
