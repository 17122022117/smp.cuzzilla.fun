"""The test plot's animals and its small test nether (owner 2026-12-23).

The qol world becomes the live test plot (`plot()`, like test_test_plot.py): TestGuard watches it. With
`test-guard.animals` a cow spawn egg works there, a zombie egg is still refused; a tamed wolf shows its owner line and
the owner's hits don't hurt it. With `test-guard.test-nether` a nether portal on the plot leads to the plugin's own
small nether ("testnether", 256 border, a plot world too) and back to the same portal, link-back included. Before the
qol world is a plot (= the season: no test plot world loaded), the test nether doesn't exist.
"""
import time

import pytest

from qol_fixtures import GROUND, WORLD
from qol.test_test_plot import plot
from qol import test_qol4_server as q4

ME = "smptester"
X, Z = 6000, 900                       # its own chunks
NETHER = "testnether"


def count(qol, selector):
    m = qol.con.run(f"execute if entity {selector}", expect=r"Test (?:passed\. Count: (\d+)|failed)")
    return int(m.group(1)) if m.group(1) else 0


@pytest.fixture
def me(qol):
    p = qol.player(ME)
    p.close_any_screen()
    p.sneak(False)
    yield p
    p.sneak(False)
    p.close_any_screen()


@pytest.fixture
def spot(qol, me):
    me.close_any_screen()
    qol.scene.clear_inv(ME)
    qol.con.run(f"gamemode survival {ME}")
    qol.scene.clear_area(X, Z, r=10)
    qol.con.run(f"kill @e[type=!player,x={X - 10},y={GROUND - 2},z={Z - 10},dx=20,dy=12,dz=20]")
    qol.con.run(f"tp {ME} {X + 0.5} {GROUND} {Z + 0.5}")
    yield me
    qol.con.run(f"kill @e[type=!player,x={X - 10},y={GROUND - 2},z={Z - 10},dx=20,dy=12,dz=20]")


def test_no_test_nether_without_a_loaded_test_plot(qol):
    """The season case: the stack's test-guard world ("testworld") isn't loaded, so nothing is created. On a
    server started for it: test_test_plot.py makes a loaded world the plot, and the nether of that stays until a stop."""
    qol.restart_server()
    time.sleep(6)                                     # (it is made by a check every 100 ticks)
    st = qol.con.test("state", "test-nether")
    assert st["active"] is False and st["loaded"] is False, st


def use_egg(qol, p, egg):
    qol.con.run(f"item replace entity {ME} weapon.mainhand with minecraft:{egg}")
    p.key("1")
    p.aim(X, GROUND, Z, at=(X, GROUND - 1, Z + 2))
    p.use()
    p.page.wait_for_timeout(800)


def test_an_animal_egg_works_on_the_plot_and_a_zombie_egg_is_still_refused(qol, spot):
    box = f"x={X - 6},y={GROUND - 1},z={Z - 6},dx=12,dy=6,dz=12"
    with plot(qol):
        use_egg(qol, spot, "cow_spawn_egg")
        assert count(qol, f"@e[type=cow,{box}]") == 1, "a cow from its egg"
        use_egg(qol, spot, "zombie_spawn_egg")
        assert count(qol, f"@e[type=zombie,{box}]") == 0, "monsters stay out"
        qol.con.run(f"summon zombie {X + 0.5} {GROUND} {Z + 3.5}")
        qol.con.run(f"summon hoglin {X + 0.5} {GROUND} {Z + 3.5}")       # an animal AND an enemy: out
        qol.con.run(f"summon sheep {X + 2.5} {GROUND} {Z + 3.5}")
        time.sleep(0.5)
        assert count(qol, f"@e[type=zombie,{box}]") == 0 and count(qol, f"@e[type=hoglin,{box}]") == 0
        assert count(qol, f"@e[type=sheep,{box}]") == 1
        spot.screenshot("qol4-plot-animals")
    # switched off: the plot is mob-free again
    with plot(qol, {"test-guard.animals": False}):
        use_egg(qol, spot, "pig_spawn_egg")
        assert count(qol, f"@e[type=pig,{box}]") == 0


def test_a_tamed_wolf_on_the_plot_shows_its_owner_and_the_owner_cannot_hurt_it(qol, spot):
    with plot(qol):
        q4.summon_wolf(qol, "plotpet", pos=(X, GROUND, Z + 2))
        assert count(qol, "@e[tag=plotpet]") == 1, "a tamed wolf on the plot"
        spot.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), dy=0.4)
        lines = qol.con.test("state", "look-info", f"{ME} @e[tag=plotpet,limit=1]")["lines"]
        assert any(l == f"owner: {ME}" for l in lines), lines
        before = q4.health(qol, "plotpet")
        for _ in range(2):
            spot.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), dy=0.4)
            spot.attack_hold(60)
            spot.page.wait_for_timeout(700)
        assert q4.health(qol, "plotpet") == before, "the owner's hit hurt their wolf on the plot"


# ------------------------------------------------------------------ the test nether
PX, PZ = 64, 900 // 8 * 8 + 40         # plot portal (overworld); its nether side lands near PX/8, PZ/8


@pytest.fixture
def plot_portal(qol, me):
    qol.con.run(f"gamemode creative {ME}")                  # creative: through a portal in a tick, like the plot
    qol.con.run(f"forceload add {PX - 16} {PZ - 16} {PX + 16} {PZ + 16}")
    qol.scene.clear_area(PX, PZ, r=8)
    q4.portal(qol, PX, GROUND, PZ)
    qol.con.test("reset", "portals")
    yield me
    qol.con.run(f"execute in minecraft:overworld run tp {ME} {X + 0.5} {GROUND} {Z + 0.5}")
    qol.con.run(f"gamemode survival {ME}")


def wait_world(qol, name, world, timeout=40):
    deadline = time.time() + timeout
    while time.time() < deadline:
        st = qol.con.player(name)
        if st["world"] == world:
            time.sleep(1.5)
            return qol.con.player(name)
        time.sleep(0.5)
    raise AssertionError(f"{name} never reached {world}: {qol.con.player(name)}")


def test_a_plot_portal_goes_to_the_test_nether_and_back_to_the_same_portal(qol, plot_portal):
    with plot(qol):
        # the plot is active now: the test nether is made ahead of time (never inside a portal tick), within seconds
        deadline = time.time() + 40
        while time.time() < deadline and not qol.con.test("state", "test-nether")["loaded"]:
            time.sleep(1)
        assert qol.con.test("state", "test-nether")["loaded"], "the test nether never came"
        mark = qol.con.mark
        qol.con.run(f"tp {ME} {PX + 1} {GROUND} {PZ + 0.5}")
        try:
            st = wait_world(qol, ME, NETHER)
        except AssertionError as e:
            raise AssertionError(f"{e}; routing: {qol.con.logs('SMPTESTNETHER', mark)}; "
                                 f"{qol.con.test('state', 'test-nether')}") from None
        nst = qol.con.test("state", "test-nether")
        assert nst["loaded"] and nst["environment"] == "NETHER" and nst["border"] == 256.0 and nst["plot"], nst
        assert nst["spawn_monsters"] is False, nst
        assert abs(st["x"] - PX / 8) < 20 and abs(st["z"] - PZ / 8) < 20, f"nether scale: {st}"
        plot_portal.screenshot("qol4-test-nether")
        # step off the exit portal vanilla built/found, then walk back in
        qol.con.run(f"execute in minecraft:{NETHER} run tp {ME} {st['x']} {st['y']} {st['z'] + 3}")
        time.sleep(1.0)
        exit_portal = st
        qol.con.run(f"execute in minecraft:{NETHER} run tp {ME} {exit_portal['x']} {exit_portal['y']} {exit_portal['z']}")
        back = wait_world(qol, ME, WORLD)
        assert abs(back["x"] - (PX + 1)) < 3 and abs(back["z"] - (PZ + 0.5)) < 3, f"not back at the plot portal: {back}"
        ev = [e["event"] for e in qol.con.logs("SMPPORTAL", mark)]
        assert "stored" in ev, ev
        links = qol.con.test("state", "portal-links", ME)["links"]
        assert any(l.startswith(f"{NETHER}|") for l in links), links
        # the nether lives with the plot's world data (Paper keeps a plugin world under the level's dimensions)
        assert NETHER in nst["folder"], nst["folder"]
        print("test nether folder:", nst["folder"])
