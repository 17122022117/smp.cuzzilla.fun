"""FPS deathmatch (docs/GUNS-PLAN.md § Deathmatch server; smp-polish Deathmatch.java): its own server behind the same
gateway + Velocity, reached at /fps/. Two real browsers: spawn with the default loadout in the placeholder arena,
spawn protection, a real kill with real clicks, the kill feed, respawn away from the killer, a round ending.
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


def test_both_spawn_in_the_arena_with_the_default_loadout(fps, players):
    s = state(fps)
    assert s["spawns"] >= 12, "the placeholder arena's spawn points"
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
    fps.run(f"kill {S}")                                    # S respawns: protected (6 s on the test stack, 2 s live)
    wait_for(lambda: (st := state(fps)["players"][S])["deaths"] == deaths + 1 and st["protectedMs"] > 4000 and st,
             "S died, was respawned by the server and is protected again", 10)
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
    # respawned far from the killer, protected again
    wait_for(lambda: not fps.player(S)["dead"], "S respawns")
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
    players[S].g.page.wait_for_timeout(1200)
    players[S].screenshot("fps-round-end")
    health = st["players"][S]["health"]
    fps.run(f"damage {S} 5 minecraft:generic")
    assert state(fps)["players"][S]["health"] == health, "no damage at the end of a round"
    wait_for(lambda: [l for l in fps.logs("SMPFPS", mark) if l["event"] == "round-start"], "the next round starts", 20)
    st = state(fps)
    assert not st["resting"] and st["players"][G]["kills"] == 0, "scores reset for the next round"
    assert '"smp:gun/m4a1"' in fps.inv(G)["slots"]["0"]["components"], "guns back"


def test_dying_as_the_round_ends_still_respawns(fps, players):
    """Owner 2026-12: "sometimes stuck with everyone invincible". Whoever the last kill of a round killed was healed while
    still dead: the server then ignored their respawn and they could never die again. They must be able to die."""
    wait_for(lambda: not state(fps)["resting"], "the last round's end is over", 20)
    fps.run(f"kill {S}")
    fps.run("fps round end")                                # within the two ticks before the server-side respawn
    wait_for(lambda: not fps.player(S)["dead"] and state(fps)["players"][S]["health"] == 20, "S is back", 10)
    wait_for(lambda: not state(fps)["resting"], "the next round starts", 20)
    before = state(fps)["players"][S]["deaths"]
    fps.run(f"kill {S}")
    wait_for(lambda: state(fps)["players"][S]["deaths"] == before + 1, "S can die in the new round", 8)
    wait_for(lambda: not fps.player(S)["dead"], "S respawns again", 8)


def test_the_loadout_menu_survives_dying(fps, players):
    """Owner 2026-12: killed while picking a gun closed the menu. It comes back on the same page after the respawn, and a
    pick then is equipped at once."""
    wait_for(lambda: not state(fps)["resting"], "between rounds", 20)
    s = players[S]
    s.close_any_screen()
    s.key("9")
    s.open_screen(s.use)
    s.click(s.screen_xy(8, 18 + 5 * 18, h=222))             # slot 45: the primary's attachments
    s.g.page.wait_for_timeout(800)
    deaths = state(fps)["players"][S]["deaths"]
    fps.run(f"kill {S}")
    wait_for(lambda: state(fps)["players"][S]["deaths"] == deaths + 1 and not fps.player(S)["dead"], "S respawned", 10)
    s.g.page.wait_for_timeout(2000)
    s.screenshot("fps-menu-after-death")
    s.click(s.screen_xy(8 + 18, 18 + 18, h=168))            # still the attachment overview: slot 10 = Optic
    s.g.page.wait_for_timeout(800)
    s.click(s.screen_xy(8, 18 + 18, h=222))                 # the first optic
    wait_for(lambda: "scope=" in fps.inv(S)["slots"]["0"]["components"], "the optic is on the gun in hand", 8)
    s.close_any_screen()


WHIZZ_JS = """() => { if (window.__wz) return; window.__wz = []; const B = window.AudioBufferSourceNode.prototype; const st = B.start;
    B.start = function () { if (this.context === window.__smpFxCtx && this.buffer) window.__wz.push(this.buffer.duration);
      return st.apply(this, arguments); }; }"""


def test_a_near_miss_cracks_past_the_target(fps, players):
    """A bullet that passes about a block from S's head: S hears the crack + whizz (SmpGunFx.nearMiss, synthesised);
    the shooter doesn't."""
    g, s = players[G], players[S]
    for p in (g, s):                                        # after a round ends both are respawned: wait to be back in
        for _ in range(80):
            if p.g.in_world and (p.g.screens[-1] if p.g.screens else "-") == "-":
                break
            p.g.page.wait_for_timeout(250)
        p.g.page.wait_for_timeout(1000)
        p.g.page.evaluate(WHIZZ_JS)
        p.grab()                                            # a gesture on the page: the effects AudioContext exists
    fps.run(f"effect give {S} minecraft:resistance 30 4")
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
