"""Animal look-at lines (QoL batch 4, docs/QOL4-PLAN.md § 13 + § 17), end to end: worker A's LookInfo lines (breeding,
growth, a pet's owner) reach the look-at panel through LookNet (entityLines) when you look at the animal."""
import time

import pytest

from qol_fixtures import GROUND
from qol.test_chest_peek import lookat, wait_lines

X, Z = 6100, 1200                     # its own chunks
ME = "smptester"
AT = (X, GROUND, Z + 2)


@pytest.fixture
def me(qol):
    p = qol.player(ME)
    qol.scene.clear_area(X, Z, r=8)
    qol.con.run(f"kill @e[type=!player,x={X},y={GROUND},z={Z},distance=..12]")
    qol.con.run(f"gamemode survival {ME}")
    p.close_any_screen()
    yield p
    qol.con.run(f"kill @e[tag=qol4look]")


def summon(qol, what, nbt=""):
    qol.con.run(f"summon {what} {AT[0] + 0.5} {AT[1]} {AT[2] + 0.5} {{NoAI:1b,Silent:1b,Tags:[\"qol4look\"]{nbt}}}")
    time.sleep(0.5)


def test_an_adult_cow_is_ready_to_breed(qol, me):
    summon(qol, "cow")
    me.aim(X, GROUND, Z, at=AT)
    wait_lines(me, lambda l: "ready to breed" in l, "adult cow")


def test_a_calf_shows_when_it_grows_up(qol, me):
    summon(qol, "cow", ",Age:-24000")
    me.aim(X, GROUND, Z, at=AT, dy=0.3)
    got = wait_lines(me, lambda l: any(x.startswith("grows up in ") for x in l), "calf")
    assert any(x.startswith("grows up in 19:") or x == "grows up in 20:00" for x in got), got


def test_a_tamed_wolf_shows_its_owner(qol, me):
    summon(qol, "wolf")
    qol.con.run(f"data modify entity @e[tag=qol4look,limit=1] Owner set from entity {ME} UUID")
    time.sleep(0.3)
    me.aim(X, GROUND, Z, at=AT)
    wait_lines(me, lambda l: f"owner: {ME}" in l, "tamed wolf")


def test_off_by_config(qol, me):
    with qol.override({"qol4-server.look-info.enabled": False}):
        summon(qol, "cow")
        me.aim(X, GROUND, Z, at=AT)
        me.page.wait_for_timeout(2500)
        assert "ready to breed" not in lookat(me).get("lines", []), lookat(me)
