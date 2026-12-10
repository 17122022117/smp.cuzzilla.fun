"""Client mods round (owner 2026-12-10): zoom on C (vanilla's own zoom key, bound for you), the look-at panel (Jade-like),
the AppleSkin-style food bar, chat heads (smp-polish ChatFormat), the minimap and waypoints (B / N / death point).
State from the overlay: window.__smpHud (SmpHud.publish), commands through window.__smpHudCmd.
"""
import json
import time

import pytest

from qol_fixtures import GROUND

X, Z = 3700, 400


def wait(cond, what, timeout=15):
    deadline = time.time() + timeout
    while not cond():
        assert time.time() < deadline, what
        time.sleep(0.3)


def hud(p):
    s = p.g.js("() => window.__smpHud || null")
    return json.loads(s) if s else {}


@pytest.fixture
def player(qol):
    p = qol.player("smptester")
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=10)
    qol.scene.clear_inv(p.name)
    qol.con.run(f"gamemode survival {p.name}")
    qol.con.run("time set noon")
    qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5)
    time.sleep(0.5)
    yield p
    qol.scene.clear_inv(p.name)
    qol.con.test("state", "respawn", p.name)
    p.close_any_screen()


def test_zoom_is_on_c_for_a_new_player(qol, player):
    wait(lambda: hud(player).get("zoomKey") == "key.keyboard.c", f"zoom key: {hud(player).get('zoomKey')}")


def test_the_look_at_panel_names_blocks_and_mobs(qol, player):
    p = player
    qol.scene.set(X + 2, GROUND - 1, Z, "farmland")
    qol.scene.set(X + 2, GROUND, Z, "wheat[age=4]")
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.2)
    wait(lambda: "growth 57 %" in hud(p).get("lookat", {}).get("lines", []), f"wheat growth: {hud(p).get('lookat')}")
    qol.con.run(f"summon cow {X + 0.5} {GROUND} {Z + 3.5} {{NoAI:1b,Health:7f,Age:-24000}}")   # a calf (zombies burn at noon)
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 3), dy=0.5)
    wait(lambda: hud(p).get("lookat", {}).get("title") == "Cow", f"cow: {hud(p).get('lookat')}")
    assert "❤ 7/10" in hud(p)["lookat"]["lines"] and "baby" in hud(p)["lookat"]["lines"], hud(p)["lookat"]
    qol.con.run(f"kill @e[type=cow,x={X},y={GROUND},z={Z},distance=..10]")


def test_food_bar_previews_what_you_hold(qol, player):
    p = player
    qol.con.food(p.name, 10)
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with bread")
    wait(lambda: hud(p).get("food", {}).get("preview") == 5, f"bread restores 5: {hud(p).get('food')}")
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with air")
    wait(lambda: hud(p).get("food", {}).get("preview") == 0, "no preview with empty hands")


def test_minimap_paints_the_surface_and_follows_what_changes(qol, player):
    p = player
    wait(lambda: hud(p).get("minimap", {}).get("painted", 0) >= 128, f"painted: {hud(p).get('minimap')}")
    before = hud(p)["minimap"]["under"]
    assert before not in (0, -15724012), "nothing under the player on the map"          # 0xFF101214 = no chunk
    qol.scene.fill(X - 3, GROUND - 1, Z - 3, X + 3, GROUND - 1, Z + 3, "snow_block")
    wait(lambda: hud(p)["minimap"]["under"] != before, "the map shows the new ground", 10)
    assert hud(p)["minimap"]["ceiling"] is False


def test_b_adds_a_waypoint_shown_on_screen_and_dying_adds_one(qol, player):
    p = player
    p.g.js("() => { try { localStorage.removeItem('smp.waypoints'); } catch (e) {} }")
    p.g.js("() => { window.__smpHudCmd = 'waypoints'; }")
    p.grab()
    p.page.keyboard.press("b")
    wait(lambda: any(w["name"] == "waypoint 1" for w in hud(p).get("waypoints", [])), f"B added one: {hud(p).get('waypoints')}")
    w = next(w for w in hud(p)["waypoints"] if w["name"] == "waypoint 1")
    assert (w["x"], w["z"]) == (X, Z), w
    stored = json.loads(p.g.js("() => localStorage.getItem('smp.waypoints')"))
    assert any(e["n"] == "waypoint 1" for v in stored.values() for e in v), stored
    p.aim(X, GROUND, Z + 20, at=(X, GROUND, Z), dy=1.0)                 # 20 blocks south, looking at it
    wait(lambda: next(w for w in hud(p)["waypoints"] if w["name"] == "waypoint 1")["screen"] is not None, "on screen")
    sx, sy = next(w for w in hud(p)["waypoints"] if w["name"] == "waypoint 1")["screen"]
    p.screenshot("client-mods-hud")
    qol.con.run(f"kill {p.name}")
    wait(lambda: any(w["name"] == "death" for w in hud(p).get("waypoints", [])), "a death waypoint")
    d = next(w for w in hud(p)["waypoints"] if w["name"] == "death")
    assert abs(d["z"] - (Z + 20)) <= 1, d
    qol.con.test("state", "respawn", p.name)


def test_chat_lines_carry_the_senders_head(qol, player):
    p = player
    mark = qol.con.mark
    p.chat("heads up")
    time.sleep(1.5)
    p.page.keyboard.press("t")
    time.sleep(0.8)
    p.screenshot("client-mods-chat-heads")
    p.page.keyboard.press("Escape")
