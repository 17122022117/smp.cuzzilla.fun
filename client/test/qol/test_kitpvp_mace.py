"""KitPvP mace kit (owner 2026-12-22): the mace has Wind Burst I + Density III, and under 1.8 combat the wind charges
and Wind Burst still launch like vanilla (docs/KITPVP-PLAN.md, docs/COMBAT-PLAN.md). Two real browser fighters on
/kitpvp/: the menu, the kit's items, a wind charge launch, a wind charge hit on the rival (thrown x1.6 harder,
owner 12-23), and a real falling mace smash that bounces the smasher back up.
"""
import math
import re
import time

import pytest

from qol.test_kitpvp import (FIGHTER, RIVAL, arena, fighters, give_kit, outside, put, spawn, state,  # noqa: F401 (fixtures)
                             wait_for)
from qol.test_wind_charge import Track, summary
from qol_fixtures import KITPVP_FIXTURE

pytestmark = pytest.mark.skipif(not KITPVP_FIXTURE.is_dir(), reason="no KitPvP fixture (the owner's map, not in the repo)")
MACE_SLOT = 4   # warrior, archer, tank, axe, mace, spear


def pushes(arena, since, who):
    return [p for p in arena.logs("SMPCOMBAT", since) if p["event"] == "push" and p["victim"] == who]


def slot_of(arena, name, item):
    return next(int(k) for k, v in arena.inv(name)["slots"].items() if v["type"] == item)


def hold(arena, d, item):
    d.grab()
    d.page.keyboard.press(str(slot_of(arena, d.name, item) + 1))
    d.page.wait_for_timeout(250)


def test_the_mace_kit_menu_names_the_enchantments_and_the_mace_has_them(arena, fighters):
    d = fighters[FIGHTER]
    put(arena, FIGHTER, spawn(arena))
    arena.run(f"clear {FIGHTER}")
    arena.run(f"kill {FIGHTER}")                       # a fresh life: the compass back, no kit
    wait_for(lambda: not arena.player(FIGHTER)["dead"] and state(arena)["players"][FIGHTER]["kit"] == "", "respawned without a kit")
    time.sleep(1)
    d.grab()
    d.page.keyboard.press("1")
    d.page.wait_for_timeout(200)
    d.open_screen(d.use)
    icon = arena.test("view", FIGHTER)["slots"][str(MACE_SLOT)]
    assert icon["type"] == "mace" and icon["name"] == "mace", icon
    assert any("wind burst" in l and "density III" in l for l in icon["lore"]), icon
    d.page.mouse.move(*d.container_slot_xy(1, MACE_SLOT))   # the tooltip, for the eye
    d.page.wait_for_timeout(500)
    d.screenshot("kitpvp-mace-menu")
    d.click(d.container_slot_xy(1, MACE_SLOT))
    wait_for(lambda: state(arena)["players"][FIGHTER]["kit"] == "mace", "mace kit taken", 10)
    mace = next(v for v in arena.inv(FIGHTER)["slots"].values() if v["type"] == "mace")
    comps = mace["components"]
    assert re.search(r'"?minecraft:wind_burst"?\s*:\s*1\b', comps) and re.search(r'"?minecraft:density"?\s*:\s*3\b', comps), comps
    assert "unbreakable" in comps
    hold(arena, d, "mace")
    deadline = time.time() + 10
    while not ((s := arena.test("state", "combat", FIGHTER))["hand"] == "mace" and s["handTag"]):
        assert time.time() < deadline, f"1.8 tagged the mace: {s}"
        time.sleep(0.3)
    assert s["attackSpeed"] == pytest.approx(0.6), "the mace keeps its slow speed under 1.8"
    d.screenshot("kitpvp-mace-held")


def test_a_wind_charge_at_your_feet_launches_you(arena, fighters):
    d = fighters[FIGHTER]
    x, y, z = outside(arena)
    hold(arena, d, "wind_charge")
    arena.run(f"tp {FIGHTER} {x} {y} {z} 0 90")       # straight down
    time.sleep(1)
    since = arena.mark
    with Track(arena, FIGHTER) as t:
        time.sleep(0.15)
        d.use()
    got = summary(t.path())
    blast = [p for p in pushes(arena, since, FIGHTER) if p["cause"] == "EXPLOSION"]
    print(f"\nKITPVP self launch: {got} {blast}")
    assert blast and not any(p["cancelled"] for p in blast), blast
    assert got["rise"] > 3, f"a real launch (vanilla 26.3 on this server: ~6 blocks): {got}"
    wait_for(lambda: arena.player(FIGHTER)["y"] <= y + 0.01, "landed", 10)


def test_a_wind_charge_hit_pushes_the_rival(arena, fighters):
    d = fighters[FIGHTER]
    x0, y, z0 = outside(arena)
    x3, _, z3 = outside(arena, 3)
    arena.run(f"effect give {RIVAL} resistance 60 4 true")
    put(arena, RIVAL, (x3, y, z3), face=(x0, y, z0))
    hold(arena, d, "wind_charge")
    yaw = -math.degrees(math.atan2(x3 - x0, z3 - z0))
    pitch = math.degrees(math.atan2(1.62 - 1.1, math.hypot(x3 - x0, z3 - z0)))   # from the eyes to the rival's chest
    arena.run(f"tp {FIGHTER} {x0} {y} {z0} {yaw:.2f} {pitch:.2f}")
    time.sleep(0.5)
    since = arena.mark
    with Track(arena, RIVAL) as t:
        time.sleep(0.15)
        d.use()
    got = summary(t.path())
    ps = pushes(arena, since, RIVAL)
    print(f"\nKITPVP direct hit: {got} {ps}")
    blast = [p for p in ps if p["cause"] == "EXPLOSION" and not p["cancelled"]]
    assert blast, ps
    # owner 12-23 (wind-charge.push-others 1.6): someone else's burst throws as hard as a self-launch (~1.09);
    # vanilla's burst on a direct hit is ~0.62 (qol/test_wind_charge.py)
    assert 0.9 < sum(c * c for c in blast[0]["push"]) ** 0.5 < 1.3, f"x1.6 vanilla's burst: {ps}"
    assert got["rise"] > 4 and got["moved"] > 3, f"thrown harder than vanilla (flat QoL world: ~4 up, ~4 back): {got}"


def test_a_falling_mace_smash_bounces_back_up_with_wind_burst(arena, fighters):
    d = fighters[FIGHTER]
    x0, y, z0 = outside(arena)
    x2, _, z2 = outside(arena, 2)
    arena.run(f"clear {RIVAL}")
    arena.run(f"effect clear {RIVAL}")
    arena.run(f"effect give {RIVAL} instant_health 1 8 true")
    arena.run(f"attribute {RIVAL} minecraft:max_health base set 1000")
    arena.run(f"effect give {RIVAL} instant_health 1 8 true")   # 1024 healed: the smash is measured, not lethal
    put(arena, RIVAL, (x2, y, z2))
    wait_for(lambda: arena.player(RIVAL)["health"] >= 999, "rival at 1000", 5)
    hold(arena, d, "mace")
    top = y + 7
    with Track(arena, FIGHTER, seconds=3.5) as t:
        arena.run(f"tp {FIGHTER} {x2} {top} {z2} 0 90")   # straight above the rival, looking down
        d.page.wait_for_timeout(150)
        for _ in range(16):                                # click through the fall: the first one in reach is the smash
            d.page.mouse.down(button="left")
            d.page.wait_for_timeout(25)
            d.page.mouse.up(button="left")
            d.page.wait_for_timeout(25)
    health = arena.player(RIVAL)["health"]
    path = [p[1] for p in t.path()]
    i_hit = next((i for i in range(1, len(path)) if path[i] > path[i - 1] + 0.05 and path[i - 1] < top - 0.5), None)
    bounce = max(path[i_hit:]) - path[i_hit - 1] if i_hit else 0
    print(f"\nKITPVP smash: rival took {1000 - health:.1f}, bounce {bounce:.2f}, path {[round(v, 2) for v in path]}")
    # a smash, not 1.8's flat mace hit (6, x1.5 crit = 9). How much depends on when the click landed in the fall (the
    # air clicks before it also shrink the base part), so Density is pinned by the item's data above; one run where the
    # hit came late in a 7-block drop dealt 33, more than a plain mace can from there (6 + 12 + 2 x 4 = 26)
    assert 1000 - health > 15, f"a mace smash (1.8 plain hit: 6): took {1000 - health}"
    # (Wind Burst's blast has no attacker for Paper, so it never reached our knockback rules: no push line here)
    assert bounce > 3, f"Wind Burst I bounced the smasher back up (vanilla: ~7 blocks): {bounce}, {path}"
    d.screenshot("kitpvp-mace-bounce")
    arena.run(f"attribute {RIVAL} minecraft:max_health base set 20")
