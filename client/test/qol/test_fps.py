"""FPS deathmatch (docs/GUNS-PLAN.md § Deathmatch server; smp-polish Deathmatch.java): its own server behind the same
gateway + Velocity, reached at /fps/. Two real browsers: spawn with the default loadout in the placeholder arena,
spawn protection, a real kill with real clicks, the kill feed, respawn away from the killer, a round ending.
The respawn screen (owner 2026-12-21, "pick before spawning"): joining, dying and a round's end leave you WAITING,
unseen and unhittable with the loadout menu open, until you click Deploy or the timer runs out.
"""
import math

import pytest

from conftest import Game
from qol_fixtures import FPS_PLAYERS, VIEW, Driver, cap_frames

G, S = FPS_PLAYERS[0][1], FPS_PLAYERS[1][1]   # gunner, target
FLOOR = 64


def wait_for(cond, what, timeout=15):
    import time
    deadline = time.time() + timeout
    while True:
        v = cond()
        if v:
            return v
        assert time.time() < deadline, f"{what}: {v}"
        time.sleep(0.3)


@pytest.fixture(scope="module")
def fps(qol):
    return qol.stack.start_fps()


@pytest.fixture(scope="module")
def players(qol, fps):
    qol.park_all()                 # the smp players wait closed: fewer game pages on the one software compositor
    out, ctxs = {}, []
    for uid, name in FPS_PLAYERS:
        ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
        ctx.add_cookies([qol.stack.cookie(uid)])
        g = Game(ctx.new_page(), qol.stack.base)
        g.open("/fps/")
        g.wait_until(lambda: g.in_world, f"{name} in the deathmatch", 240000)
        g.page.wait_for_timeout(2500)
        out[name] = Driver(g, name, fps)
        ctxs.append(ctx)
    yield out
    for c in ctxs:
        c.close()


def state(fps):
    return fps.test("state", "fps")


def me(fps, name):
    return state(fps)["players"][name]


DEPLOY = 50                                                 # the DEPLOY row: slots 48-53, the bottom row of 6


def deploy(fps, name):
    """Out of the respawn screen by the ops command (the click itself is tested in its own tests)."""
    wait_for(lambda: me(fps, name)["waiting"], f"{name} waits on the respawn screen", 10)
    fps.run(f"fps deploy {name}")
    wait_for(lambda: not me(fps, name)["waiting"] and not fps.player(name)["dead"], f"{name} deployed", 10)


def assert_waiting(fps, name, other):
    st = me(fps, name)
    assert st["waiting"] and st["flying"], st
    assert st["seenBy"] == [], f"{other} can't see {name} while they pick: {st}"
    assert list(fps.inv(name)["slots"]) == ["8"], "nothing in hand but the loadout compass"


def test_joining_goes_through_the_respawn_screen(fps, players):
    """Mid-round join: first the loadout menu, unseen; G clicks Deploy, S waits out the timer."""
    assert state(fps)["spawns"] >= 12, "the placeholder arena's spawn points"
    for name, other in ((G, S), (S, G)):
        assert_waiting(fps, name, other)
        assert fps.player(name)["open"] != "CRAFTING", f"{name}: the loadout menu is open"
        # nothing touched since joining: no clock (an idle player is never put on the map by it, owner 12-22)
        assert me(fps, name)["held"], me(fps, name)
    g = players[G]
    g.page.wait_for_timeout(1500)
    g.screenshot("fps-deploy-menu")
    mark = fps.mark
    g.click(g.container_slot_xy(6, 48))                     # any slot of the row: its left end
    wait_for(lambda: not me(fps, G)["waiting"], "G's Deploy click put them on the map", 10)
    assert [l for l in fps.logs("SMPFPS", mark) if l["event"] == "deploy" and l["player"] == G]
    st = me(fps, G)
    assert st["protected"] and not st["flying"] and st["seenBy"] == [S], st
    assert fps.player(G)["open"] == "CRAFTING", "the menu closed on deploying"
    assert me(fps, S)["waiting"], "S still picking"
    mark = fps.mark
    fps.test("clock", 61)                                   # S touched nothing: the clock doesn't put them on the map
    players[S].g.page.wait_for_timeout(1500)
    assert me(fps, S)["waiting"] and me(fps, S)["held"], f"an idle player was auto-deployed (a free kill): {me(fps, S)}"
    assert me(fps, S)["seenBy"] == [], "S stays out of sight"
    assert not [l for l in fps.logs("SMPFPS", mark) if l["event"] == "deploy" and l["player"] == S]
    players[S].g.page.keyboard.press("Escape")              # S closes the menu: they are there, the clock starts
    wait_for(lambda: not me(fps, S)["held"] and 1 <= me(fps, S)["deployS"] <= 60, "S's key press started the clock", 6)
    fps.test("clock", 61)                                   # S's time runs out: in by themselves
    wait_for(lambda: not me(fps, S)["waiting"], "S deployed by the timer", 6)
    assert me(fps, G)["seenBy"] == [S] and me(fps, S)["seenBy"] == [G], "both see each other on the map"


def test_both_spawn_in_the_arena_with_the_default_loadout(fps, players):
    for name in (G, S):
        p = fps.player(name)
        assert p["gamemode"] == "ADVENTURE" and abs(p["y"] - FLOOR) < 1.5, p
        assert abs(p["x"]) < 30 and abs(p["z"]) < 30, f"inside the arena walls: {p}"
        slots = fps.inv(name)["slots"]
        comps = {k: v.get("components", "") for k, v in slots.items()}     # the item's component string
        assert '"smp:gun/m4a1"' in comps.get("0", "") and '"smp:gun/glock_17"' in comps.get("1", ""), comps
    a, b = fps.player(G), fps.player(S)
    assert math.hypot(a["x"] - b["x"], a["z"] - b["z"]) > 20, "the second spawn is far from the first player"


def face_off(fps, players):
    """S stands in the open; G 8 blocks west of S, sighted in on S's chest."""
    fps.run(f"tp {S} 14.5 {FLOOR} -9.5 90 0")           # z = -10: the gap in the lane wall at x = 9
    players[G].aim(6, FLOOR, -10, at=(14, FLOOR, -10), stand_y=FLOOR, dy=1.0)
    players[G].g.page.wait_for_timeout(800)


def test_spawn_protection_then_a_real_kill_with_the_feed(fps, players):
    g = players[G]
    deaths = state(fps)["players"][S]["deaths"]
    fps.run(f"kill {S}")
    wait_for(lambda: (st := me(fps, S))["deaths"] == deaths + 1 and st["waiting"] and st,
             "S died, was respawned by the server onto the respawn screen", 10)
    assert_waiting(fps, S, G)
    # waiting: G can't see S, a bullet at S passes through, nothing hurts them
    face_off(fps, players)
    mark = fps.mark
    g.attack_hold(200)
    g.g.page.wait_for_timeout(300)
    assert not [l for l in fps.logs("SMPGUN", mark) if l.get("event") == "hit" and l.get("victim") == S], "S is not on the map"
    fps.run(f"damage {S} 5 minecraft:generic")
    fps.run(f"kill {S}")
    assert me(fps, S)["health"] == 20 and me(fps, S)["deaths"] == deaths + 1, "nothing reaches a waiting player"
    voice = lambda: fps.test("state", "voice-positions")
    sent = voice()["sent"]
    wait_for(lambda: voice()["sent"] > sent + 1, "the voice feed reaches the gateway", 5)
    assert S not in voice()["names"] and G in voice()["names"], f"no proximity voice from the respawn screen: {voice()}"
    deploy(fps, S)
    wait_for(lambda: S in voice()["names"], "S's voice is back on the map", 5)                                          # protected now (6 s on the test stack, 2 s live)
    assert me(fps, S)["protectedMs"] > 4000, me(fps, S)
    face_off(fps, players)
    mark = fps.mark
    g.attack_hold(200)                                      # inside the protection: nothing lands
    g.g.page.wait_for_timeout(300)
    assert not [l for l in fps.logs("SMPGUN", mark) if l.get("event") == "hit" and l.get("victim") == S]
    wait_for(lambda: not state(fps)["players"][S]["protected"], "protection runs out", 10)
    mark = fps.mark
    # short aimed bursts, back on target between them, like a player pulling against the recoil (one long hold
    # climbs off the target since the owner's +30 % recoil, 2026-12-15)
    for _ in range(8):
        if [l for l in fps.logs("SMPFPS", mark) if l["event"] == "death" and l["player"] == S]:
            break
        face_off(fps, players)
        g.page.mouse.down(button="right")                   # aim down sights
        g.g.page.wait_for_timeout(400)
        g.attack_hold(350)
        g.page.mouse.up(button="right")
        g.g.page.wait_for_timeout(300)
    death = wait_for(lambda: [l for l in fps.logs("SMPFPS", mark) if l["event"] == "death" and l["player"] == S],
                     "S dies to the M4", 10)[0]
    assert death["killer"] == G and death["gun"] == "m4a1"
    for _ in range(40):                                     # page waits, not time.sleep: the console arrives via the pump
        feed = [line for line in players[S].g.console if f"{G} [M4A1] {S}" in line]
        if feed:
            break
        players[S].g.page.wait_for_timeout(250)
    assert feed, "the kill feed line reached the victim's chat"
    st = state(fps)["players"]
    assert st[G]["kills"] >= 1 and st[S]["deaths"] >= 1
    # the camera stays where S died, looking at the killer; then deployed far from them
    wait_for(lambda: me(fps, S)["waiting"], "S waits after the kill")
    players[S].g.page.wait_for_timeout(1200)
    players[S].screenshot("fps-waiting-after-death")
    deploy(fps, S)
    a, b = fps.player(G), fps.player(S)
    assert math.hypot(a["x"] - b["x"], a["z"] - b["z"]) > 15, (a, b)


def test_a_round_ends_with_a_ranking(fps, players):
    mark = fps.mark
    fps.run("fps round end")
    r = wait_for(lambda: [l for l in fps.logs("SMPFPS", mark) if l["event"] == "round"], "the round ends", 10)[0]
    assert r["ranking"][0] == G, r
    # ten seconds of result: no guns, nothing hurts, the loadout item in hand, everyone's own score on screen
    st = state(fps)
    assert st["resting"] and st["players"][G]["kills"] >= 1, "the score stands while the result shows"
    slots = fps.inv(S)["slots"]
    assert list(slots) == ["8"] and slots["8"]["type"] == "compass", slots
    for name, other in ((G, S), (S, G)):
        assert_waiting(fps, name, other)                    # everyone off the map while the result shows
    players[S].g.page.wait_for_timeout(1200)
    players[S].screenshot("fps-round-end")
    health = st["players"][S]["health"]
    fps.run(f"damage {S} 5 minecraft:generic")
    assert state(fps)["players"][S]["health"] == health, "no damage at the end of a round"
    s = players[S]                                          # the menu works, but Deploy waits for the next round
    if fps.player(S)["open"] == "CRAFTING":                 # (any key already brings it back while waiting)
        s.open_screen(s.use)
    s.g.page.wait_for_timeout(600)
    s.click(s.container_slot_xy(6, DEPLOY))
    s.g.page.wait_for_timeout(800)
    assert me(fps, S)["waiting"], "no deploying while the result shows"
    s.screenshot("fps-round-end-menu")
    wait_for(lambda: [l for l in fps.logs("SMPFPS", mark) if l["event"] == "round-start"], "the next round starts", 20)
    wait_for(lambda: not me(fps, G)["waiting"] and not me(fps, S)["waiting"], "everyone deploys at the round start", 5)
    st = state(fps)
    assert not st["resting"] and st["players"][G]["kills"] == 0, "scores reset for the next round"
    assert '"smp:gun/m4a1"' in fps.inv(G)["slots"]["0"]["components"], "guns back"
    assert fps.player(S)["open"] == "CRAFTING", "the menu closed on deploying"


def test_dying_as_the_round_ends_still_respawns(fps, players):
    """Owner 2026-12: "sometimes stuck with everyone invincible". Whoever the last kill of a round killed was healed while
    still dead: the server then ignored their respawn and they could never die again. They must be able to die."""
    wait_for(lambda: not state(fps)["resting"], "the last round's end is over", 20)
    fps.run(f"kill {S}")
    fps.run("fps round end")                                # within the two ticks before the server-side respawn
    wait_for(lambda: not fps.player(S)["dead"] and me(fps, S)["health"] == 20 and me(fps, S)["waiting"], "S is back, waiting", 10)
    wait_for(lambda: not state(fps)["resting"], "the next round starts", 20)
    wait_for(lambda: not me(fps, S)["waiting"], "S deployed with everyone", 5)
    before = state(fps)["players"][S]["deaths"]
    fps.run(f"kill {S}")
    wait_for(lambda: state(fps)["players"][S]["deaths"] == before + 1, "S can die in the new round", 8)
    wait_for(lambda: not fps.player(S)["dead"] and me(fps, S)["waiting"], "S respawns onto the respawn screen", 8)
    deploy(fps, S)


def test_the_loadout_menu_survives_dying(fps, players):
    """Owner 2026-12: killed while picking a gun closed the menu. It comes back on the same page after the respawn (now on
    the respawn screen); a menu closed by accident comes back with any key; Deploy hands out what was picked."""
    wait_for(lambda: not state(fps)["resting"], "between rounds", 20)
    s = players[S]
    if me(fps, S)["waiting"]:
        deploy(fps, S)
    s.close_any_screen()
    s.key("9")
    s.open_screen(s.use)
    s.click(s.screen_xy(8, 18 + 5 * 18, h=222))             # slot 45: the primary's attachments
    s.g.page.wait_for_timeout(800)
    deaths = state(fps)["players"][S]["deaths"]
    fps.run(f"kill {S}")
    wait_for(lambda: me(fps, S)["deaths"] == deaths + 1 and not fps.player(S)["dead"] and me(fps, S)["waiting"], "S respawned", 10)
    s.g.page.wait_for_timeout(2000)
    s.screenshot("fps-menu-after-death")
    s.click(s.screen_xy(8 + 18, 18 + 18, h=168))            # still the attachment overview: slot 10 = Optic
    s.g.page.wait_for_timeout(800)
    s.click(s.screen_xy(8, 18 + 18, h=222))                 # the first optic
    s.g.page.wait_for_timeout(800)
    s.close_screen()                                        # closed by accident: nothing strands them ...
    wait_for(lambda: fps.player(S)["open"] == "CRAFTING", "the menu is closed", 5)
    assert me(fps, S)["waiting"]
    s.page.keyboard.down("w")                               # ... any key brings the loadout menu back (held a few
    s.page.wait_for_timeout(250)                            # ticks like a real tap: a press inside one tick sends no input)
    s.page.keyboard.up("w")
    try:
        wait_for(lambda: fps.player(S)["open"] != "CRAFTING", "the loadout menu came back on a key press", 6)
    except Exception as e:
        raise AssertionError(f"{e}; screens {s.g.screens[-6:]}; console {s.g.console[-25:]}") from e
    s.page.wait_for_timeout(600)
    s.click(s.container_slot_xy(6, DEPLOY))
    wait_for(lambda: not me(fps, S)["waiting"], "deployed with the Deploy button", 8)
    wait_for(lambda: "scope=" in fps.inv(S)["slots"]["0"]["components"], "the optic picked while waiting is on the gun", 8)
    s.close_any_screen()


def test_a_gun_picked_while_waiting_is_yours_on_deploy(fps, players):
    s = players[S]
    if me(fps, S)["waiting"]:
        deploy(fps, S)
    wait_for(lambda: not me(fps, S)["protected"], "spawn protection over (it blocks /kill too)", 10)
    deaths = me(fps, S)["deaths"]
    fps.run(f"kill {S}")
    wait_for(lambda: me(fps, S)["deaths"] == deaths + 1 and me(fps, S)["waiting"] and fps.player(S)["open"] != "CRAFTING",
             "S waits with the menu open", 10)
    before = (me(fps, S)["primary"], me(fps, S)["secondary"])
    s.page.wait_for_timeout(800)
    for slot in (5, 6, 7):                                  # a few guns: whichever kind each is, a pick changes
        s.click(s.container_slot_xy(6, slot))
        s.page.wait_for_timeout(500)
    after = (me(fps, S)["primary"], me(fps, S)["secondary"])
    assert after != before, (before, after)
    assert me(fps, S)["waiting"] and fps.player(S)["open"] != "CRAFTING", "picking keeps the menu open: still waiting"
    s.screenshot("fps-deploy-picked")
    s.page.set_viewport_size({"width": 844, "height": 390})  # a phone on its side: the row must still be obvious
    s.page.wait_for_timeout(2000)
    s.screenshot("fps-deploy-phone")
    s.page.set_viewport_size({"width": VIEW[0], "height": VIEW[1]})
    s.page.wait_for_timeout(2000)
    s.click(s.container_slot_xy(6, DEPLOY))
    wait_for(lambda: not me(fps, S)["waiting"], "deployed", 8)
    comps = " ".join(v.get("components", "") for v in fps.inv(S)["slots"].values())
    for gun in after:
        if gun:
            assert f'"smp:gun/{gun}"' in comps, (gun, comps[:300])


WHIZZ_JS = """() => { if (window.__wz) return; window.__wz = []; const B = window.AudioBufferSourceNode.prototype; const st = B.start;
    B.start = function () { if (this.context === window.__smpFxCtx && this.buffer) window.__wz.push(this.buffer.duration);
      return st.apply(this, arguments); }; }"""


def test_a_near_miss_cracks_past_the_target(fps, players):
    """A bullet that passes about a block from S's head: S hears the crack + whizz (SmpGunFx.nearMiss, synthesised);
    the shooter doesn't."""
    g, s = players[G], players[S]
    for name in (G, S):
        if me(fps, name)["waiting"]:
            deploy(fps, name)
    for p in (g, s):                                        # after a round ends both are respawned: wait to be back in
        for _ in range(80):
            if p.g.in_world and (p.g.screens[-1] if p.g.screens else "-") == "-":
                break
            p.g.page.wait_for_timeout(250)
        p.g.page.wait_for_timeout(1000)
        p.g.page.evaluate(WHIZZ_JS)
        p.grab()                                            # a gesture on the page: the effects AudioContext exists
    fps.run(f"effect give {S} minecraft:resistance 30 4")
    try:
        face_off(fps, players)
        # just over S's head: beside it, the line grazes the doorway and hip-fire spread put some shots into its frame
        g.aim(6, FLOOR, -10, at=(14, FLOOR + 2, -10), stand_y=FLOOR, dy=0.6)
        g.key("1")
        g.g.page.wait_for_timeout(600)
        mark = fps.mark
        g.attack_hold(60)
        wait_for(lambda: [l for l in fps.logs("SMPGUN", mark) if l.get("player") == G and l["event"] in ("hit", "miss")],
                 "the shot went off")
        wait_for(lambda: s.g.page.evaluate("() => window.__wz.length") >= 2, "S hears the near miss", 12)
        durations = s.g.page.evaluate("() => window.__wz")
        assert any(abs(d - 0.24) < 0.02 for d in durations) and any(d < 0.01 for d in durations), durations
        assert g.g.page.evaluate("() => window.__wz.length") == 0, "the shooter hears no whizz of their own bullet"
    finally:
        fps.run(f"effect clear {S} minecraft:resistance")   # the next test (or file) gets a mortal S
