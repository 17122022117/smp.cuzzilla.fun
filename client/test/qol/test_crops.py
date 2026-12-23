"""Crops: right-click harvest + replant, trample protection, discovery hint. Real browser input throughout.

Exploit focus: replanting must consume exactly one seed (item ledger == plugin-reported drops minus one seed), no
double harvest per click, immature crops and sneak-clicks untouched, farmland survives players and mobs.
"""
import pytest

from qol_fixtures import GROUND, Box

X, Z = 40, 0
CROP = (X, GROUND, Z + 2)          # the crop block; farmland/soil below it
STAND = (X, GROUND, Z)
AREA = Box(X - 8, GROUND - 3, Z - 8, X + 8, GROUND + 8, Z + 8)

# crop → (block state when grown, soil, extra setup, aim height inside the block)
CROPS = {
    "wheat": ("wheat[age=7]", "farmland", None, 0.4),
    "carrots": ("carrots[age=7]", "farmland", None, 0.25),
    "potatoes": ("potatoes[age=7]", "farmland", None, 0.25),
    "beetroots": ("beetroots[age=3]", "farmland", None, 0.25),
    "nether_wart": ("nether_wart[age=3]", "soul_sand", None, 0.4),
    # cocoa hangs on a jungle log south of it, one block up so it isn't on the ground
    "cocoa": ("cocoa[age=2,facing=south]", "grass_block", "jungle_log", 0.5),
}


def setup_crop(qol, crop, grown=True):
    s = qol.scene
    s.clear_area(X, Z)
    state, soil, log, _ = CROPS[crop]
    if crop == "cocoa":
        s.set(CROP[0], CROP[1] + 1, CROP[2] + 1, log)
        pos = (CROP[0], CROP[1] + 1, CROP[2])
    else:
        s.set(CROP[0], CROP[1] - 1, CROP[2], soil)
        pos = CROP
    if not grown:
        state = state.replace("age=7", "age=3").replace("age=3]", "age=1]").replace("age=2,", "age=0,")
    s.set(*pos, state)
    return pos


def harvest_count(qol):
    try:
        return qol.con.test("state", "crops-last")
    except AssertionError:
        return {}


def totals_of(entries):
    out = {}
    for e in entries:
        out[e["type"]] = out.get(e["type"], 0) + e["amount"]
    return out


@pytest.fixture
def farmer(qol):
    p = qol.player("smptester")
    qol.scene.clear_inv(p.name)
    qol.con.food(p.name, 20)   # full food + health: healing would add exhaustion during hunger checks
    p.sneak(False)
    return p


@pytest.mark.parametrize("crop", list(CROPS))
def test_right_click_harvests_and_replants(qol, farmer, crop):
    pos = setup_crop(qol, crop)
    led = qol.ledger(AREA)
    before = led.totals()
    farmer.aim(*STAND, at=pos, dy=CROPS[crop][3])
    farmer.use()
    block = qol.con.block(*pos)
    assert block["type"] == crop and ("age=0" in block["data"]), f"not replanted: {block}"
    if crop == "cocoa":
        assert "facing=south" in block["data"], block
    last = qol.con.test("state", "crops-last")
    assert last["crop"] == crop and last["player"] == farmer.name, last
    drops, give = totals_of(last["drops"]), totals_of(last["give"])
    seed = last["seed"]
    assert drops.get(seed, 0) >= 1, last
    expect = dict(drops)
    expect[seed] -= 1
    assert {k: v for k, v in expect.items() if v} == give, last
    qol.con.run("tp {} {} {} {}".format(farmer.name, pos[0] + 0.5, GROUND, pos[2] - 0.5))  # walk over the drops
    farmer.page.wait_for_timeout(1500)
    led.assert_conserved(before, allowed=give)


def test_immature_crop_and_sneak_click_stay_vanilla(qol, farmer):
    before_last = harvest_count(qol)
    pos = setup_crop(qol, "wheat", grown=False)
    led = qol.ledger(AREA)
    before = led.totals()
    farmer.aim(*STAND, at=pos, dy=0.2)
    farmer.use()
    assert "age=1" in qol.con.block(*pos)["data"]
    pos = setup_crop(qol, "wheat")
    farmer.sneak(True)
    try:
        farmer.aim(*STAND, at=pos, dy=0.4, sneaking=True)
        farmer.use()
    finally:
        farmer.sneak(False)
    assert "age=7" in qol.con.block(*pos)["data"], "sneak + right-click harvested"
    assert harvest_count(qol) == before_last
    led.assert_conserved(before)


def test_one_click_is_one_harvest_even_with_an_offhand_item(qol, farmer):
    qol.con.run(f"item replace entity {farmer.name} weapon.offhand with minecraft:shield")
    pos = setup_crop(qol, "wheat")
    led = qol.ledger(AREA)
    before = led.totals()
    farmer.aim(*STAND, at=pos, dy=0.4)
    farmer.use()
    assert "age=0" in qol.con.block(*pos)["data"]
    last = qol.con.test("state", "crops-last")
    qol.con.run(f"tp {farmer.name} {pos[0] + 0.5} {GROUND} {pos[2] - 0.5}")
    farmer.page.wait_for_timeout(1500)
    # exactly one harvest's worth of items (shield untouched), and no second harvest of the age-0 crop
    led.assert_conserved(before, allowed=totals_of(last["give"]))
    assert qol.con.inv(farmer.name)["slots"].get("40", {}).get("type") == "shield"


def test_fortune_hoe_and_hunger_parity(qol, farmer):
    qol.scene.give(farmer.name, "netherite_hoe[enchantments={fortune:3}]")
    pos = setup_crop(qol, "potatoes")
    led = qol.ledger(AREA)
    before = led.totals()
    ex0 = qol.con.player(farmer.name)["exhaustion"]
    farmer.aim(*STAND, at=pos, dy=0.25)
    farmer.use()
    ex1 = qol.con.player(farmer.name)["exhaustion"]
    assert abs(((ex1 - ex0) % 4.0) - 0.005) < 1e-4, (ex0, ex1)
    last = qol.con.test("state", "crops-last")
    hoe = qol.con.inv(farmer.name)["slots"]["0"]
    assert hoe["type"] == "netherite_hoe" and hoe.get("damage", 0) == 0, "harvest by hand must not wear the tool"
    qol.con.run(f"tp {farmer.name} {pos[0] + 0.5} {GROUND} {pos[2] - 0.5}")
    farmer.page.wait_for_timeout(1500)
    led.assert_conserved(before, allowed=totals_of(last["give"]))


# ---------------------------------------------------------------------------- trample protection
def farmland_row(qol):
    s = qol.scene
    s.clear_area(X, Z)
    # hydrated (moisture 7 + water within 4): dry farmland turns to dirt on random ticks, which isn't trampling
    s.fill(X - 1, GROUND - 1, Z + 2, X + 1, GROUND - 1, Z + 4, "farmland[moisture=7]")
    s.set(X + 3, GROUND - 1, Z + 3, "water")
    s.set(X, GROUND, Z + 3, "wheat[age=2]")


def test_player_cannot_trample_farmland(qol, farmer):
    farmland_row(qol)
    farmer.grab()
    qol.con.run(f"tp {farmer.name} {X + 0.5} {GROUND + 4} {Z + 2.5}")      # fall 4 blocks onto bare farmland
    farmer.page.wait_for_timeout(2000)
    st = qol.con.player(farmer.name)
    assert abs(st["y"] - (GROUND - 1 + 0.9375)) < 0.05, f"didn't land on the farmland: {st}"
    farmer.jump(3)
    qol.con.run(f"tp {farmer.name} {X + 0.5} {GROUND + 4} {Z + 3.5}")      # and onto the planted one
    farmer.page.wait_for_timeout(2000)
    farmer.jump(3)
    for dz in (2, 3, 4):
        assert qol.con.block(X, GROUND - 1, Z + dz)["type"] == "farmland", f"farmland at z+{dz} trampled"
    assert qol.con.block(X, GROUND, Z + 3)["type"] == "wheat"


def test_mobs_cannot_trample_farmland(qol):
    farmland_row(qol)
    for i, mob in enumerate(("cow", "zombie", "pig")):
        qol.con.run(f"summon {mob} {X - 1 + i + 0.5} {GROUND + 4} {Z + 2.5} {{PersistenceRequired:1b}}")
    qol.con.run(f"summon cow {X + 0.5} {GROUND + 4} {Z + 3.5}")
    import time
    time.sleep(3)
    for dx in (-1, 0, 1):
        for dz in (2, 3, 4):
            assert qol.con.block(X + dx, GROUND - 1, Z + dz)["type"] == "farmland", f"mob trampled {dx},{dz}"
    assert qol.con.block(X, GROUND, Z + 3)["type"] == "wheat"
    qol.con.run(f"kill @e[type=!player,x={X - 8},y={GROUND - 3},z={Z - 8},dx=16,dy=12,dz=16]")


# ---------------------------------------------------------------------------- discovery hint + branding
def test_hint_shows_once_on_first_hand_harvest_and_is_branded(qol, farmer):
    qol.con.test("hints", farmer.name)
    mark = qol.con.mark
    for _ in range(2):
        pos = setup_crop(qol, "wheat")
        farmer.aim(*STAND, at=pos, dy=0.4)
        farmer.attack_hold(400)  # breaking a grown crop by hand (the slow vanilla way)
        assert qol.con.block(*pos)["type"] == "air"
    msgs = [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == farmer.name]
    msgs = [m for m in msgs if m["key"] == "hint-crops"]      # other one-time hints may arrive meanwhile
    assert len(msgs) == 1, msgs
    assert msgs[0]["channel"] == "CHAT"       # too wide for the action bar (ConfigTest.WIDE_HINTS): whole, in chat
    qol.brand.assert_ok(msgs)

