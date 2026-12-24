"""Proximity voice end to end: two real browser players with fake microphones (Chromium's test tone), the gateway
relay and the smp-polish position feed. docs/QOL3-PLAN.md V.

What each test proves happens across the WHOLE path (mic → Opus → /voice → server-side range gate → the other
browser's decoder → the mic beside the name tag): near players hear each other, far / other-world / deafened ones don't,
the talk modes and keys work, and the listener's client draws the mic beside the speaker's name tag in the game's own
name-tag pass (SmpVoiceTags, owner 2026-12-23; before that a glyph in the name via TAB, which showed in chat too).
"""
import io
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
    """Who smp-polish says talks / is muted (the gateway's view; radios use it): {"mark": talking|muted|""}."""
    return qol.con.test("state", "voice-tags").get(name, {})


def marks(p):
    """What P's name-tag pass drew beside other players' tags last frame: {name: talking|muted|deafened[:sneak]}."""
    return dbg(p).get("tags") or {}


def no_glyph_in_names(qol, viewer):
    """The old mic glyphs (U+E103 / U+E104) are in no name: not the tab list, not team prefixes / suffixes (TabTap)."""
    t = json.dumps(qol.con.test("tab", viewer), ensure_ascii=False)
    assert "\ue103" not in t and "\ue104" not in t, t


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
    # the mic is drawn beside A's name tag by B's own client (SmpVoiceTags, owner 2026-12-23), never inside a name
    wait(lambda: marks(pb).get(A) == "talking", f"mic beside A's tag on B's screen: {dbg(pb).get('tags')}", timeout=5)
    no_glyph_in_names(qol, B)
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


def test_push_to_talk_with_the_inventory_open_but_not_while_typing(qol, pair):
    pa, _ = pair
    setv(pa, "mode", "ptt")
    pa.open_screen(lambda: pa.page.keyboard.press("e"), name="InventoryScreen")
    time.sleep(0.5)
    n = dbg(pa)["sent"]
    pa.page.keyboard.down("v")
    wait(lambda: dbg(pa)["sent"] > n + 20, "V talks with the inventory open")
    pa.page.keyboard.up("v")
    pa.close_screen()
    pa.page.keyboard.press("t")
    time.sleep(1)
    n = dbg(pa)["sent"]
    pa.page.keyboard.down("v")
    time.sleep(1.5)
    pa.page.keyboard.up("v")
    sent = dbg(pa)["sent"]
    pa.page.keyboard.press("Escape")                          # close the chat before judging: the next tests need the mouse
    time.sleep(0.6)
    assert sent <= n + 2, "a V typed into chat isn't push-to-talk"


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
    wait(lambda: marks(pb).get(A) == "muted", f"struck mic beside A's tag on B's screen: {dbg(pb).get('tags')}", timeout=5)
    pa.page.keyboard.press("m")                                  # unmute
    wait(lambda: dbg(pa)["state"] == "talking", "A talking again")
    pb.page.keyboard.press("n")                                  # B deafens: hears nothing
    wait(lambda: dbg(pb)["state"] == "deafened", "B deafened")
    time.sleep(0.5)
    n = recv_from(pb, A)
    time.sleep(1.5)
    assert recv_from(pb, A) == n, "a deafened player still got audio"
    wait(lambda: tag(qol, B).get("mark") == "muted", f"deafened (the server's view): {tag(qol, B)}", timeout=5)
    wait(lambda: marks(pa).get(B) == "deafened", f"struck headset beside B's tag on A's screen: {dbg(pa).get('tags')}", timeout=5)
    pb.page.keyboard.press("n")
    wait(lambda: B not in marks(pa), "undeafened: B's mark gone", timeout=5)


def test_the_mic_beside_a_name_tag_follows_the_tags_own_rules(qol, pair):
    """Vanilla decides when a name tag shows; the mic beside it is asked only then (SmpVoiceTags). B muted (a mark with
    no microphone involved), seen from A: sneaking draws it like a sneaking tag (dimmed, hidden behind walls), an
    invisible, a spectator, F1 and your own (third person) show none. Someone who muted before walking up shows it too."""
    pa, pb = pair
    qol.con.run(f"tp {B} {X + 120} {GROUND} {Z}")                # far away first ...
    time.sleep(1)
    pb.page.keyboard.press("m")
    wait(lambda: dbg(pb)["state"] == "muted", "B muted")
    time.sleep(1)
    pb.aim(X + 10, GROUND, Z, at=(X, GROUND + 1, Z), dy=0.8)    # ... then near: the gateway tells A (state_sync)
    f1 = False
    try:
        wait(lambda: marks(pa).get(B) == "muted", f"B's struck mic on A's screen: {dbg(pa).get('tags')}")
        pb.page.keyboard.down("Shift")
        wait(lambda: marks(pa).get(B) == "muted:sneak", f"drawn like a sneaking tag: {dbg(pa).get('tags')}")
        pb.page.keyboard.up("Shift")
        wait(lambda: marks(pa).get(B) == "muted", "standing again")
        qol.con.run(f"effect give {B} minecraft:invisibility 60 0 true")
        wait(lambda: B not in marks(pa), f"invisible: no mark: {dbg(pa).get('tags')}")
        qol.con.run(f"effect clear {B} minecraft:invisibility")
        wait(lambda: marks(pa).get(B) == "muted", "visible again")
        pa.page.keyboard.press("F1")
        f1 = True
        wait(lambda: B not in marks(pa), f"F1: no mark: {dbg(pa).get('tags')}")
        pa.screenshot("voice-tag-f1")
        pa.page.keyboard.press("F1")
        f1 = False
        wait(lambda: marks(pa).get(B) == "muted", "F1 off")
        pa.page.keyboard.press("m")                              # A muted too, looking at itself in third person
        pa.page.keyboard.press("F5")
        pa.page.keyboard.press("F5")
        time.sleep(1.5)
        assert A not in marks(pa), f"your own mark over your head: {dbg(pa).get('tags')}"
        pa.page.keyboard.press("F5")
        pa.page.keyboard.press("m")
        no_glyph_in_names(qol, A)
    finally:
        if f1:                                                   # never leave the next test without a HUD
            pa.page.keyboard.press("F1")
        pb.page.keyboard.up("Shift")
        qol.con.run(f"effect clear {B}")
        pb.page.keyboard.press("m")


# ---------------------------------------------------------------- your own badge, in the game's HUD (owner 2026-12-23)
def hud(p):
    """What SmpVoiceHud says the HUD shows: {hidden, chat, scale, drawn: {kind, level, icon: [x, y, size], label, ...}}."""
    return dbg(p).get("hud") or {}


def badge_pixels(p, kind="red"):
    """Pixels of the badge's colours in the page screenshot where the HUD draws it (GUI px → page px). red: the strike;
    glow: the lit capsule; outline: pure black next to white."""
    from PIL import Image
    _, density, _, _ = p.gui()
    scale = hud(p).get("scale") or p.gui()[0]                 # the game's real GUI scale (a forced one too)
    ch = p.g.js("() => document.getElementById('game_frame').height")
    gh = -(-ch // scale)
    x0, y0 = 2 * scale / density, (gh - 18) * scale / density
    side = 16 * scale / density
    png = p.page.screenshot(clip={"x": x0, "y": y0, "width": side, "height": side})
    im = Image.open(io.BytesIO(png)).convert("RGB")
    def match(c):
        r, g, b = c
        if kind == "red":
            return r > 170 and g < 110 and b < 100
        if kind == "glow":
            return abs(r - 0x8f) < 30 and abs(g - 0xd1) < 30 and abs(b - 0x9e) < 30
        return r > 225 and g > 225 and b > 225            # the white rim
    return sum(1 for c in im.getdata() if match(c))


def own_dom(p):
    """Page elements of ours over the game on desktop: none (the badge, radio label and hints are in the HUD)."""
    return p.g.js("() => [...document.querySelectorAll('[id^=smp-voice], [id^=smp-radio]')].map(e => e.id)"
                  ".filter(id => id !== 'smp-voice-choice')")


def test_own_badge_is_in_the_hud_hides_with_f1_and_under_the_chat(qol, pair):
    pa, pb = pair
    assert own_dom(pa) == [], f"voice elements over the game: {own_dom(pa)}"
    setv(pa, "mode", "always")
    wait(lambda: hud(pa).get("drawn", {}).get("kind") == "talking", f"talking badge in the HUD: {hud(pa)}")
    d = hud(pa)["drawn"]
    assert d["icon"][0] == 2 and d["icon"][2] == 16 and d["icon"][1] == d["gui"][1] - 18, d   # bottom left, GUI pixels
    assert d["level"] >= 0 and hud(pa)["hidden"] is False
    wait(lambda: badge_pixels(pa, "white") > 15 and badge_pixels(pa, "glow") > 0, "the talking mic on screen")
    pa.page.keyboard.press("m")                                  # muted: the struck mic
    wait(lambda: hud(pa).get("drawn", {}).get("kind") == "muted", f"muted badge: {hud(pa)}")
    wait(lambda: badge_pixels(pa) > 8, "the red strike on screen")
    try:
        pa.page.keyboard.press("F1")                             # hide the HUD: the badge goes with it
        wait(lambda: hud(pa).get("hidden") is True, f"F1: {hud(pa)}")
        wait(lambda: badge_pixels(pa) == 0 and badge_pixels(pa, "white") < 4, "F1 hides the badge")
    finally:
        pa.page.keyboard.press("F1")
    wait(lambda: hud(pa).get("hidden") is False and badge_pixels(pa) > 8, "back with the HUD")
    pa.page.keyboard.press("t")                                  # chat open: its box owns the corner
    try:
        wait(lambda: hud(pa).get("chat") is True and hud(pa).get("drawn") == {}, f"no badge under the chat: {hud(pa)}")
    finally:
        pa.page.keyboard.press("Escape")
    wait(lambda: hud(pa).get("drawn", {}).get("kind") == "muted", "badge back after the chat")
    pa.page.keyboard.press("n")                                  # deafened: the struck headset
    wait(lambda: hud(pa).get("drawn", {}).get("kind") == "deafened", f"deafened badge: {hud(pa)}")
    pa.page.keyboard.press("n")
    pa.page.keyboard.press("m")
    wait(lambda: hud(pa).get("drawn", {}).get("kind") == "talking", "talking again")
    setv(pa, "mode", "ptt")
    wait(lambda: "icon" not in hud(pa).get("drawn", {}), f"idle: no badge: {hud(pa)}")
    assert own_dom(pa) == []


def test_the_badge_scales_with_the_gui_scale(qol, pair):
    pa, _ = pair
    pa.page.keyboard.press("m")
    try:
        for gs in (2, 3):
            pa.g.js("(c) => { window.__smpHudCmd = c; }", f"guiscale {gs}")
            wait(lambda: hud(pa).get("scale") == gs and hud(pa).get("drawn", {}).get("kind") == "muted", f"GUI scale {gs}: {hud(pa)}")
            wait(lambda: badge_pixels(pa) > 8 * gs, f"the strike at GUI scale {gs}")   # one icon pixel = one GUI pixel
    finally:
        pa.g.js("(c) => { window.__smpHudCmd = c; }", "guiscale 0")
        pa.page.keyboard.press("m")
    wait(lambda: hud(pa).get("drawn", {}).get("kind") != "muted", "unmuted")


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


# ---------------------------------------------------------------- voice acoustics (owner 2026-12-10)
def heard(p, name):
    sp = [s for s in dbg(p)["speakers"] if s["name"] == name]
    return sp[0] if sp else {}


def b_talks(qol, pair):
    pa, pb = pair
    setv(pb, "mode", "always")
    wait(lambda: recv_from(pa, B) > 5, "A hears B first")
    return pa, pb


def test_underwater_voices_are_muffled(qol, pair):
    pa, pb = b_talks(qol, pair)
    assert heard(pa, B).get("lowpass") == 20000 and heard(pa, B).get("los") is True, heard(pa, B)
    try:
        qol.scene.fill(X + 9, GROUND, Z - 1, X + 11, GROUND + 2, Z + 1, "water")
        wait(lambda: heard(pa, B).get("lowpass") == 700, f"B's voice from under water: {heard(pa, B)}")
    finally:
        qol.scene.fill(X + 9, GROUND, Z - 1, X + 11, GROUND + 2, Z + 1, "air")
    wait(lambda: heard(pa, B).get("lowpass") == 20000, "clear again on land")


def test_a_wall_between_muffles_less(qol, pair):
    pa, pb = b_talks(qol, pair)
    try:
        qol.scene.fill(X + 5, GROUND, Z - 3, X + 5, GROUND + 4, Z + 3, "stone")
        wait(lambda: heard(pa, B).get("los") is False and heard(pa, B).get("lowpass") == 1800, f"through a wall: {heard(pa, B)}")
    finally:
        qol.scene.fill(X + 5, GROUND, Z - 3, X + 5, GROUND + 4, Z + 3, "air")


def test_caves_echo(qol, pair):
    pa, pb = b_talks(qol, pair)
    try:
        # a closed stone room around A (below sea level in the flat test world: a cave)
        qol.scene.fill(X - 2, GROUND, Z - 2, X + 2, GROUND + 3, Z + 2, "stone")
        qol.scene.fill(X - 1, GROUND, Z - 1, X + 1, GROUND + 2, Z + 1, "air")
        wait(lambda: dbg(pa)["env"]["cave"] and heard(pa, B).get("wet", 0) > 0.2, f"echo in the cave: {dbg(pa)['env']} {heard(pa, B)}")
    finally:
        qol.scene.fill(X - 2, GROUND, Z - 2, X + 2, GROUND + 3, Z + 2, "air")
    wait(lambda: heard(pa, B).get("wet") == 0, "no echo in the open")


def test_the_edge_of_range_crackles_and_acoustics_can_be_switched_off(qol, pair):
    pa, pb = b_talks(qol, pair)
    assert heard(pa, B).get("noise") == 0
    try:
        qol.con.run(f"tp {B} {X + 45} {GROUND} {Z}")
        wait(lambda: heard(pa, B).get("noise", 0) > 0.01, f"static near the edge: {heard(pa, B)}")
        setv(pa, "acoustics", "false")
        wait(lambda: heard(pa, B).get("noise") == 0 and heard(pa, B).get("lowpass") == 20000, "acoustics off: plain voice")
    finally:
        setv(pa, "acoustics", "true")
        qol.con.run(f"tp {B} {X + 10} {GROUND} {Z}")


def test_a_fading_signal_crackles_every_voice(qol, pair):
    """The finale's signal (gateway {"t":"signal"}) adds static to everyone; 1 = clear again."""
    pa, pb = b_talks(qol, pair)
    try:
        pa.g.js("() => window.__smpVoice.signal(0.2)")
        wait(lambda: heard(pa, B).get("noise", 0) > 0.05, f"static at signal 0.2: {heard(pa, B)}")
    finally:
        pa.g.js("() => window.__smpVoice.signal(1)")
    wait(lambda: heard(pa, B).get("noise") == 0, "clear signal")
