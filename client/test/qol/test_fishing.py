"""Fishing like 1.15: treasure outside open water at vanilla's odds.

The odds are checked statistically through the same code path (test hook: category roll + vanilla treasure table);
a real cast/bite/reel in the browser client proves the actual fishing event goes through it in a 1×1 water hole.
"""
import math
import time

import pytest

from qol_fixtures import GROUND

X, Z = 400, 0
TREASURE = {"bow", "enchanted_book", "fishing_rod", "name_tag", "nautilus_shell", "saddle"}


@pytest.mark.parametrize("luck,p", [(0, 0.05), (3, 11 / 97)])
def test_treasure_odds_match_vanilla_open_water(qol, luck, p):
    angler = qol.player("smptester")
    n = 4000
    r = qol.con.test("fish", angler.name, n, luck, timeout=60)
    share = r["treasure"] / n
    sigma = math.sqrt(p * (1 - p) / n)
    assert abs(share - p) < 4 * sigma, (share, p)
    assert set(r["kinds"]) <= TREASURE and "enchanted_book" in r["kinds"], r["kinds"]


def test_a_real_catch_in_a_one_block_hole_goes_through_the_rule(qol):
    p = qol.player("smptester")
    s = qol.scene
    s.clear_area(X, Z, r=6)
    s.clear_inv(p.name)
    s.set(X, GROUND - 1, Z + 3, "water")                       # 1×1×1: never "open water"
    qol.con.run(f"item replace entity {p.name} hotbar.0 with fishing_rod[enchantments={{lure:3}}]")
    p.aim(X, GROUND, Z, at=(X, GROUND - 1, Z + 3), dy=0.9)
    mark = qol.con.mark
    p.use()                                                     # cast
    deadline = time.time() + 45
    while not [l for l in qol.con.logs("SMPFISH", mark) if l["event"] == "bite"]:
        assert time.time() < deadline, "no bite within 45 s"
        time.sleep(0.1)
    p.use()                                                     # reel in
    time.sleep(1.5)
    caught = [l for l in qol.con.logs("SMPFISH", mark) if l["event"] == "caught"]
    assert caught and caught[0]["openWater"] is False, caught
    assert caught[0]["result"] in ("vanilla", "treasure")
