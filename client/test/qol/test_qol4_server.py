"""QoL batch 4, server group (docs/QOL4-PLAN.md): portals link back, half slabs, pet protection, double doors + knock,
ladders placed downward, invisible item frames, death recap, auto-refill and the look-at lines. Real browser players in
the flat survival QoL world; setups with vanilla commands, results read back through the test hooks.

Exploit focus: nothing appears or vanishes (ledger) when a half slab breaks, a ladder goes down or a stack refills;
protections (a cancelled click) stop the partner door and the ladder; the owner can't hurt a pet by accident, anyone
else still can; the look-at lines need reach and a real look.
"""
import hashlib
import math
import struct
import time
import uuid

import pytest

from qol_fixtures import GROUND, WORLD, Box

ME, ALT = "smptester", "smpalt"
X, Z = 720, 0


def offline_uuid(name: str) -> uuid.UUID:
    h = bytearray(hashlib.md5(f"OfflinePlayer:{name}".encode()).digest())
    h[6] = (h[6] & 0x0F) | 0x30
    h[8] = (h[8] & 0x3F) | 0x80
    return uuid.UUID(bytes=bytes(h))


def int_array(u: uuid.UUID) -> str:
    return "[I;" + ",".join(str(v) for v in struct.unpack(">iiii", u.bytes)) + "]"


def look_at_point(p, stand, point, sneaking=False):
    """Stand at block `stand` (feet) and look at an exact world point (x, y, z floats)."""
    p.grab()
    fx, fy, fz = stand[0] + 0.5, stand[1], stand[2] + 0.5
    eye = fy + (1.27 if sneaking else 1.62)
    dx, dy, dz = point[0] - fx, point[1] - eye, point[2] - fz
    yaw = -math.degrees(math.atan2(dx, dz))
    pitch = -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
    p.con.run(f"tp {p.name} {fx} {fy} {fz} {yaw:.3f} {pitch:.3f}")
    p.page.wait_for_timeout(500)


def logs(qol, kind, mark):
    return qol.con.logs(kind, mark)


def wait_logs(qol, kind, mark, n=1, timeout=8.0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        got = logs(qol, kind, mark)
        if len(got) >= n:
            return got
        time.sleep(0.15)
    return logs(qol, kind, mark)


def held(qol, name=ME) -> dict:
    out = {}
    for v in qol.con.inv(name)["slots"].values():
        out[v["type"]] = out.get(v["type"], 0) + v["amount"]
    return out


def block(qol, x, y, z, world=WORLD):
    return qol.con.block(x, y, z, world)


@pytest.fixture
def me(qol):
    p = qol.player(ME)
    p.close_any_screen()
    p.sneak(False)
    qol.con.run(f"gamemode survival {ME}")
    qol.scene.clear_inv(ME)
    yield p
    p.sneak(False)
    p.close_any_screen()


# ================================================================== #5 half slabs
SX = X
SLAB = (SX, GROUND, Z + 2)
SLAB_BOX = Box(SX - 6, GROUND - 2, Z - 4, SX + 6, GROUND + 6, Z + 8)


@pytest.fixture
def slab(qol, me):
    qol.scene.clear_area(SX, Z, r=6)
    qol.con.test("reset", "slabs")
    yield me


def face_point(half_top: bool):
    """A point on the slab's north face, in the half asked for."""
    return (SLAB[0] + 0.5, SLAB[1] + (0.8 if half_top else 0.2), SLAB[2] + 0.001)


@pytest.mark.parametrize("top", [True, False])
def test_a_double_slab_loses_only_the_half_aimed_at_and_drops_one_slab(qol, slab, top):
    qol.scene.set(*SLAB, "stone_slab[type=double]")
    qol.scene.give(ME, "diamond_pickaxe")
    led = qol.ledger(SLAB_BOX)
    t0 = led.totals()
    look_at_point(slab, (SX, GROUND, Z), face_point(top))
    mark = qol.con.mark
    r = qol.con.test("break", ME, *SLAB)
    assert r["broke"] is False, r                    # the vanilla break is cancelled: we did it by hand
    left = block(qol, *SLAB)
    assert left["type"] == "stone_slab" and f"type={'bottom' if top else 'top'}" in left["data"], left
    ev = wait_logs(qol, "SMPSLAB", mark)
    assert ev and ev[-1]["half"] == ("top" if top else "bottom") and ev[-1]["dropped"] == 1, ev
    time.sleep(0.5)
    led.assert_conserved(t0, allowed={"stone_slab": 1})          # the slab half on the ground, nothing more
    inv = qol.con.inv(ME)["slots"]
    pick = next(v for v in inv.values() if v["type"] == "diamond_pickaxe")
    assert pick.get("damage") == 1, pick                       # the tool wears like for any block
    # the second half breaks the vanilla way (a single slab): one more slab
    look_at_point(slab, (SX, GROUND, Z), (SLAB[0] + 0.5, SLAB[1] + 0.5, SLAB[2] + 0.001))
    qol.con.test("break", ME, *SLAB)
    assert block(qol, *SLAB)["type"] == "air"
    time.sleep(0.5)
    led.assert_conserved(t0, allowed={"stone_slab": 2})


def test_looking_straight_down_takes_the_top_and_the_wrong_tool_drops_nothing(qol, slab):
    qol.scene.set(SLAB[0], SLAB[1], SLAB[2], "stone_slab[type=double]")
    # standing on a block next to it, looking down onto its top face
    qol.scene.set(SX, GROUND, Z + 1, "stone")
    led = qol.ledger(SLAB_BOX)
    t0 = led.totals()
    look_at_point(slab, (SX, GROUND + 1, Z + 1), (SLAB[0] + 0.5, SLAB[1] + 1.0, SLAB[2] + 0.6))
    mark = qol.con.mark
    qol.con.test("break", ME, *SLAB)                            # bare hand on stone: no drop (vanilla tool rule)
    assert "type=bottom" in block(qol, *SLAB)["data"]
    ev = wait_logs(qol, "SMPSLAB", mark)
    assert ev[-1]["face"] == "UP" and ev[-1]["half"] == "top" and ev[-1]["dropped"] == 0, ev
    time.sleep(0.4)
    led.assert_conserved(t0)


def test_sneaking_breaks_the_whole_double_slab_the_vanilla_way(qol, slab):
    qol.scene.set(*SLAB, "oak_slab[type=double]")
    led = qol.ledger(SLAB_BOX)
    t0 = led.totals()
    slab.sneak(True)
    look_at_point(slab, (SX, GROUND, Z), face_point(True), sneaking=True)
    mark = qol.con.mark
    r = qol.con.test("break", ME, *SLAB)
    slab.sneak(False)
    assert r["broke"] is True and block(qol, *SLAB)["type"] == "air", r
    assert not logs(qol, "SMPSLAB", mark)
    time.sleep(0.5)
    led.assert_conserved(t0, allowed={"oak_slab": 2})


def test_creative_removes_the_half_without_drops(qol, slab):
    qol.con.run(f"gamemode creative {ME}")
    qol.scene.set(*SLAB, "oak_slab[type=double]")
    led = qol.ledger(SLAB_BOX)
    t0 = led.totals()
    look_at_point(slab, (SX, GROUND, Z), face_point(False))
    qol.con.test("break", ME, *SLAB)
    assert "type=top" in block(qol, *SLAB)["data"]
    time.sleep(0.4)
    led.assert_conserved(t0)
    qol.con.run(f"gamemode survival {ME}")


def test_real_mining_in_the_browser_takes_one_half(qol, slab):
    """The same with real input: hold the mouse on the top half of a double oak slab until it changes."""
    qol.scene.set(*SLAB, "oak_slab[type=double]")
    qol.scene.give(ME, "iron_axe")
    led = qol.ledger(SLAB_BOX)
    t0 = led.totals()
    look_at_point(slab, (SX, GROUND, Z), face_point(True))
    slab.page.mouse.down(button="left")
    try:
        deadline = time.time() + 8
        while time.time() < deadline and "double" in block(qol, *SLAB)["data"]:
            time.sleep(0.05)
    finally:
        slab.page.mouse.up(button="left")
    slab.page.wait_for_timeout(400)
    after = block(qol, *SLAB)
    assert after["type"] == "oak_slab" and "type=bottom" in after["data"], after
    time.sleep(0.5)
    led.assert_conserved(t0, allowed={"oak_slab": 1})
    slab.screenshot("qol4-slab-half")


# ================================================================== #18 double doors + knock
DX = X + 20
DOOR = (DX, GROUND, Z + 2)          # the left door (facing north, hinge left): its partner stands east of it
PARTNER = (DX + 1, GROUND, Z + 2)


def door(qol, pos, kind="oak_door", facing="north", hinge="left", open_=False):
    o = "true" if open_ else "false"
    qol.scene.set(pos[0], pos[1] + 1, pos[2], "air")            # both halves out first: a half of another door left
    qol.scene.set(pos[0], pos[1], pos[2], "air")                # behind would reshape (or drop) the new one
    qol.scene.set(pos[0], pos[1], pos[2], f"{kind}[facing={facing},hinge={hinge},half=lower,open={o}]")
    qol.scene.set(pos[0], pos[1] + 1, pos[2], f"{kind}[facing={facing},hinge={hinge},half=upper,open={o}]")


def is_open(qol, pos):
    return "open=true" in block(qol, *pos)["data"]


@pytest.fixture
def doors(qol, me):
    qol.scene.clear_area(DX, Z, r=6)
    qol.con.test("reset", "doors")
    yield me


def click_door(p, pos=DOOR, sneaking=False):
    """Aims at the hinge corner: the one part of a door that is the same open or shut (the centre of an open door is
    empty air, the click went through it). DOOR's hinge is west (hinge=left on a north-facing door), PARTNER's east."""
    hx = pos[0] + (0.08 if pos == DOOR else 0.92)
    look_at_point(p, (DX, GROUND, Z), (hx, pos[1] + 0.8, pos[2] + 0.92), sneaking=sneaking)
    p.use()
    p.page.wait_for_timeout(300)


def test_a_door_pair_opens_and_closes_together(qol, doors):
    door(qol, DOOR)
    door(qol, PARTNER, hinge="right")
    mark = qol.con.mark
    click_door(doors)
    assert is_open(qol, DOOR) and is_open(qol, PARTNER), (block(qol, *DOOR), block(qol, *PARTNER))
    assert "open=true" in block(qol, PARTNER[0], PARTNER[1] + 1, PARTNER[2])["data"], "the upper half follows"
    doors.screenshot("qol4-double-door-open")
    click_door(doors, PARTNER)                                   # either door closes both
    assert not is_open(qol, DOOR) and not is_open(qol, PARTNER)
    assert len(logs(qol, "SMPDOOR", mark)) == 2


def test_copper_doors_pair_too_but_not_iron(qol, doors):
    door(qol, DOOR, kind="copper_door")
    door(qol, PARTNER, kind="copper_door", hinge="right")
    click_door(doors)
    assert is_open(qol, DOOR) and is_open(qol, PARTNER)
    door(qol, DOOR, kind="iron_door")
    door(qol, PARTNER, kind="iron_door", hinge="right")
    click_door(doors)
    assert not is_open(qol, DOOR) and not is_open(qol, PARTNER)


def test_sneaking_a_mismatched_pair_and_redstone_move_one_door(qol, doors):
    door(qol, DOOR)
    door(qol, PARTNER, hinge="right")
    doors.sneak(True)
    click_door(doors, sneaking=True)
    doors.sneak(False)
    assert is_open(qol, DOOR) and not is_open(qol, PARTNER), "sneaking opens just the one"
    click_door(doors)                                            # open/closed already differ: no pair any more
    assert not is_open(qol, DOOR) and not is_open(qol, PARTNER)
    door(qol, PARTNER, hinge="left")                             # same hinge: not a pair
    click_door(doors)
    assert is_open(qol, DOOR) and not is_open(qol, PARTNER)
    door(qol, DOOR)
    door(qol, PARTNER, hinge="right")
    qol.scene.set(DX - 1, GROUND, Z + 2, "redstone_block")      # powers the left door only
    time.sleep(0.5)
    assert is_open(qol, DOOR) and not is_open(qol, PARTNER), "redstone stays vanilla"
    qol.scene.set(DX - 1, GROUND, Z + 2, "air")


def test_a_refused_click_moves_neither_door(qol, doors):
    door(qol, DOOR)
    door(qol, PARTNER, hinge="right")
    with qol.override({"qol4-server.doors.double": False}):
        click_door(doors)
        assert is_open(qol, DOOR) and not is_open(qol, PARTNER), "switched off: vanilla"
    door(qol, DOOR)
    # a click vanilla refuses (a spectator can't open doors): the partner never moves on its own
    qol.con.run(f"gamemode spectator {ME}")
    click_door(doors)
    qol.con.run(f"gamemode survival {ME}")
    assert not is_open(qol, DOOR) and not is_open(qol, PARTNER)


def test_knocking_plays_a_sound_with_a_rate_limit(qol, doors):
    door(qol, DOOR)
    doors.aim(DX, GROUND, Z, at=DOOR, dy=0.8)
    mark = qol.con.mark
    doors.page.mouse.down(button="left")
    doors.page.wait_for_timeout(60)
    doors.page.mouse.up(button="left")
    doors.page.wait_for_timeout(80)
    doors.page.mouse.down(button="left")                         # a second knock 0.15 s later: limited
    doors.page.wait_for_timeout(60)
    doors.page.mouse.up(button="left")
    doors.page.wait_for_timeout(600)
    k = logs(qol, "SMPKNOCK", mark)
    assert len(k) == 1 and k[0]["sound"].endswith(".hit"), k
    doors.page.mouse.down(button="left")
    doors.page.wait_for_timeout(60)
    doors.page.mouse.up(button="left")
    doors.page.wait_for_timeout(400)
    assert len(logs(qol, "SMPKNOCK", mark)) == 2
    assert block(qol, *DOOR)["type"] == "oak_door", "a knock never breaks the door"
    qol.scene.give(ME, "stick")                                  # an item in hand: no knock
    m2 = qol.con.mark
    doors.page.mouse.down(button="left")
    doors.page.wait_for_timeout(60)
    doors.page.mouse.up(button="left")
    doors.page.wait_for_timeout(400)
    assert not logs(qol, "SMPKNOCK", m2)


# ================================================================== #21 ladders placed downward
LX = X + 40
WALL_Z = Z + 3                     # the wall; ladders hang on its north side (facing=north) at z = Z + 2
LZ = Z + 2
LBOX = Box(LX - 6, GROUND - 2, Z - 4, LX + 6, GROUND + 10, Z + 8)


@pytest.fixture
def ladders(qol, me):
    qol.scene.clear_area(LX, Z, r=6)
    qol.scene.fill(LX - 2, GROUND, WALL_Z, LX + 2, GROUND + 6, WALL_Z, "stone")
    for y in (GROUND + 3, GROUND + 4):
        qol.scene.set(LX, y, LZ, "ladder[facing=north]")
    qol.con.test("reset", "ladders")
    yield me


def click_top_ladder(p):
    p.aim(LX, GROUND, Z, at=(LX, GROUND + 4, LZ), dy=0.5)
    p.use()


def ladder_ys(qol):
    return [y for y in range(GROUND - 1, GROUND + 6) if block(qol, LX, y, LZ)["type"] == "ladder"]


def test_ladders_go_down_from_the_top_one_at_a_time_and_cost_one_each(qol, ladders):
    qol.scene.give(ME, "ladder", 5)
    led = qol.ledger(LBOX)
    t0 = led.totals()
    mark = qol.con.mark
    for want in (GROUND + 2, GROUND + 1, GROUND):
        click_top_ladder(ladders)
        assert want in ladder_ys(qol), (want, ladder_ys(qol))
    click_top_ladder(ladders)                                    # the ground: nothing more below
    assert ladder_ys(qol) == [GROUND, GROUND + 1, GROUND + 2, GROUND + 3, GROUND + 4]
    assert held(qol).get("ladder") == 2, held(qol)
    assert [e["y"] for e in logs(qol, "SMPLADDER", mark)] == [GROUND + 2, GROUND + 1, GROUND]
    led.assert_conserved(t0, allowed={"ladder": -3})           # three ladders became blocks (blocks aren't counted)
    ladders.screenshot("qol4-ladders-down")


def test_a_gap_in_the_wall_stops_it_creative_is_free_and_sneaking_is_vanilla(qol, ladders):
    qol.scene.set(LX, GROUND + 1, WALL_Z, "air")
    qol.scene.give(ME, "ladder", 4)
    click_top_ladder(ladders)
    click_top_ladder(ladders)
    assert ladder_ys(qol) == [GROUND + 2, GROUND + 3, GROUND + 4], "no wall at y+1: stops above the gap"
    assert held(qol).get("ladder") == 3
    qol.con.run(f"gamemode creative {ME}")
    qol.scene.set(LX, GROUND + 1, WALL_Z, "stone")
    click_top_ladder(ladders)
    assert GROUND + 1 in ladder_ys(qol)
    assert held(qol).get("ladder") == 3, "creative uses none"
    qol.con.run(f"gamemode survival {ME}")
    mark = qol.con.mark
    ladders.sneak(True)
    ladders.aim(LX, GROUND, Z, at=(LX, GROUND + 4, LZ), dy=0.5, sneaking=True)
    ladders.use()
    ladders.sneak(False)
    assert not logs(qol, "SMPLADDER", mark), "sneak + click is the vanilla placement"


# ================================================================== #20 invisible frames (plain; pictures: test_image.py)
FX = X + 60
FWALL = Z + 3
FSPOT = (FX, GROUND + 1, FWALL - 1)


def frames_here(qol):
    return qol.con.test("state", "image-frames", f"{WORLD} {FX - 3} {GROUND} {FWALL - 2} {FX + 3} {GROUND + 4} {FWALL}")["frames"]


@pytest.fixture
def frames(qol, me):
    qol.scene.clear_area(FX, Z, r=6)
    qol.scene.fill(FX - 3, GROUND, FWALL, FX + 3, GROUND + 4, FWALL, "stone")
    qol.con.test("reset", "frames")
    yield me


def summon_frame(qol, pos, kind="item_frame", item='{id:"minecraft:diamond",count:1}'):
    extra = f",Item:{item}" if item else ""
    qol.con.run(f"summon {kind} {pos[0]} {pos[1]} {pos[2]} {{Facing:2b{extra}}}")
    time.sleep(0.3)


def shear(p, pos=FSPOT):
    p.sneak(True)
    p.aim(FX, GROUND, Z, at=(pos[0], pos[1], FWALL), dy=0.5, sneaking=True)
    p.use()
    p.sneak(False)


def test_shears_hide_and_show_a_frame_and_wear_one_point(qol, frames):
    summon_frame(qol, FSPOT)
    qol.scene.give(ME, "shears")
    mark = qol.con.mark
    shear(frames)
    fs = frames_here(qol)
    assert len(fs) == 1 and fs[0]["visible"] is False and fs[0]["item"] == "diamond", fs
    ev = logs(qol, "SMPFRAME", mark)
    assert ev and ev[-1]["hidden"] is True and ev[-1]["picture"] is False, ev
    shears = next(v for v in qol.con.inv(ME)["slots"].values() if v["type"] == "shears")
    assert shears.get("damage") == 1, shears
    frames.screenshot("qol4-invisible-frame")
    shear(frames)
    assert frames_here(qol)[0]["visible"] is True
    assert frames_here(qol)[0]["item"] == "diamond", "the item never rotated out or changed"


def test_an_empty_frame_is_refused_and_a_glow_frame_works(qol, frames):
    summon_frame(qol, FSPOT, item=None)
    qol.scene.give(ME, "shears")
    mark = qol.con.mark
    shear(frames)
    fs = frames_here(qol)
    assert fs[0]["visible"] is True and fs[0]["item"] == "air", "refused, and no shears were put in the frame"
    assert "frames-empty" in [m["key"] for m in logs(qol, "SMPMSG", mark)]
    assert held(qol).get("shears") == 1
    qol.con.run(f"kill @e[type=item_frame,x={FX - 3},y={GROUND},z={FWALL - 2},dx=6,dy=4,dz=2]")
    summon_frame(qol, FSPOT, kind="glow_item_frame")
    shear(frames)
    fs = frames_here(qol)
    assert fs[0]["glow"] is True and fs[0]["visible"] is False, fs


def test_an_invisible_frame_that_loses_its_item_turns_visible_and_breaks_normally(qol, frames):
    summon_frame(qol, FSPOT)
    qol.scene.give(ME, "shears")
    shear(frames)
    assert frames_here(qol)[0]["visible"] is False
    box = Box(FX - 4, GROUND - 1, FWALL - 4, FX + 4, GROUND + 5, FWALL + 1)
    led = qol.ledger(box)
    t0 = led.totals()
    frames.aim(FX, GROUND, Z, at=(FSPOT[0], FSPOT[1], FWALL), dy=0.5)
    frames.attack_hold(80)                                       # knocks the diamond out
    time.sleep(0.4)
    fs = frames_here(qol)
    assert fs and fs[0]["item"] == "air" and fs[0]["visible"] is True, fs
    frames.attack_hold(80)                                       # breaks the empty frame: a normal frame item
    time.sleep(0.5)
    assert not frames_here(qol)
    led.assert_conserved(t0, allowed={"item_frame": 1, "diamond": 1})    # both were in the world, not counted


# ================================================================== #17 pet protection + #13 look-at lines
PX = X + 80


@pytest.fixture
def pets(qol, me):
    qol.scene.clear_area(PX, Z, r=8)
    qol.con.test("reset", "pets")
    qol.con.run(f"kill @e[type=!player,x={PX - 8},y={GROUND - 2},z={Z - 8},dx=16,dy=10,dz=16]")
    yield me


def summon_wolf(qol, tag, owner=ME, pos=(PX, GROUND, Z + 2)):
    own = f"Owner:{int_array(offline_uuid(owner))}," if owner else ""
    # a tamed wolf has 40 max health, a wild one 8 (vanilla sets it from the tame state)
    qol.con.run(f"summon wolf {pos[0] + 0.5} {pos[1]} {pos[2] + 0.5} {{{own}NoAI:1b,Health:40f,Tags:[\"{tag}\"]}}")
    time.sleep(0.3)


def health(qol, tag):
    m = qol.con.run(f"data get entity @e[tag={tag},limit=1] Health", expect=r"has the following entity data: ([\d.]+)f")
    return float(m.group(1))


def hit(p, at, sneaking=False):
    p.aim(PX, GROUND, Z, at=at, dy=0.4, sneaking=sneaking)
    p.attack_hold(60)
    p.page.wait_for_timeout(700)                # past the target's hurt time (10 ticks), so the next hit counts in full


def hit_until_hurt(qol, p, tag, at, sneaking=False, tries=3):
    """Real clicks until the health drops (a click can land in the hurt time of the one before); the health seen."""
    before = health(qol, tag)
    for _ in range(tries):
        hit(p, at, sneaking)
        if health(qol, tag) < before:
            break
    return before, health(qol, tag)


def test_the_owner_cannot_hurt_their_pet_but_a_sneak_attack_and_others_can(qol, pets):
    qol.player(ALT)                                              # "someone else" must be online for /damage ... by
    summon_wolf(qol, "pet")
    qol.scene.give(ME, "iron_sword")
    before = health(qol, "pet")
    mark = qol.con.mark
    hit(pets, (PX, GROUND, Z + 2))
    assert health(qol, "pet") == before, "the owner's hit hurt their wolf"
    ev = logs(qol, "SMPPET", mark)
    assert ev and ev[-1]["owner"] == ME and ev[-1]["pet"] == "wolf", ev
    # an arrow the owner shot (a summoned arrow owned by them, falling onto it)
    qol.con.run(f"summon arrow {PX + 0.5} {GROUND + 2.5} {Z + 2.5} {{Owner:{int_array(offline_uuid(ME))},Motion:[0d,-1.5d,0d],damage:4d}}")
    time.sleep(1.0)
    assert health(qol, "pet") == before, "the owner's arrow hurt their wolf"
    for _ in range(2):                                           # a few more tries: never a scratch
        hit(pets, (PX, GROUND, Z + 2))
    assert health(qol, "pet") == before, "the owner's hit hurt their wolf"
    pets.sneak(True)
    b, a = hit_until_hurt(qol, pets, "pet", (PX, GROUND, Z + 2), sneaking=True)
    pets.sneak(False)
    assert a < b, "a sneak-attack is deliberate: it hurts"
    time.sleep(0.7)
    mid = health(qol, "pet")
    qol.con.run(f"damage @e[tag=pet,limit=1] 3 minecraft:player_attack by {ALT}")
    assert health(qol, "pet") < mid, "someone else's hit stays vanilla"


def test_an_untamed_wolf_takes_the_hit(qol, pets):
    summon_wolf(qol, "wild", owner=None)
    time.sleep(0.5)
    b, a = hit_until_hurt(qol, pets, "wild", (PX, GROUND, Z + 2))
    assert a < b, (b, a)


def test_look_at_lines_breeding_babies_owner_reach_and_looking(qol, pets):
    qol.con.run(f'summon cow {PX + 0.5} {GROUND} {Z + 2.5} {{NoAI:1b,Age:6000,Tags:["cow"]}}')
    qol.con.run(f'summon cow {PX + 2.5} {GROUND} {Z + 2.5} {{NoAI:1b,Age:-24000,Tags:["calf"]}}')
    qol.con.run(f'summon cow {PX - 1.5} {GROUND} {Z + 2.5} {{NoAI:1b,Tags:["ready"]}}')
    qol.con.run(f'summon cow {PX + 0.5} {GROUND} {Z + 9.5} {{NoAI:1b,Tags:["far"]}}')
    summon_wolf(qol, "pet2", pos=(PX + 4, GROUND, Z + 2))
    time.sleep(0.5)

    def lines(tag, at):
        pets.aim(PX, GROUND, Z, at=at, dy=0.6)
        return qol.con.test("state", "look-info", f"{ME} @e[tag={tag},limit=1]")["lines"]

    got = lines("cow", (PX, GROUND, Z + 2))
    assert len(got) == 1 and got[0].startswith("breed again in 4:") or got == ["breed again in 5:00"], got
    assert lines("calf", (PX + 2, GROUND, Z + 2))[0].startswith("grows up in"), "baby"
    assert lines("ready", (PX - 2, GROUND, Z + 2)) == ["ready to breed"]
    owner = lines("pet2", (PX + 4, GROUND, Z + 2))
    assert owner[0] == f"owner: {ME}", owner
    assert lines("far", (PX, GROUND, Z + 9)) == [], "out of reach: no answer"
    # looking at the calf but asking about the adult: not looked at, no answer
    pets.aim(PX, GROUND, Z, at=(PX + 2, GROUND, Z + 2), dy=0.6)
    assert qol.con.test("state", "look-info", f"{ME} @e[tag=ready,limit=1]")["lines"] == []
    # love mode
    qol.con.run("data merge entity @e[tag=ready,limit=1] {InLove:600}")
    assert lines("ready", (PX - 2, GROUND, Z + 2)) == ["in love"]
    # behind a wall: no answer
    qol.scene.fill(PX - 3, GROUND, Z + 1, PX - 1, GROUND + 2, Z + 1, "stone")
    assert lines("ready", (PX - 2, GROUND, Z + 2)) == []


# ================================================================== #16 death recap
RX = X + 100


@pytest.fixture
def victim(qol, me):
    qol.scene.clear_area(RX, Z, r=6)
    qol.con.test("reset", "death-recap")
    qol.player(ALT)
    qol.scene.tp(ME, RX + 0.5, GROUND, Z + 0.5)
    qol.scene.tp(ALT, RX + 2.5, GROUND, Z + 0.5)
    qol.con.run(f"effect clear {ME}")
    qol.con.run(f"item replace entity {ALT} weapon.mainhand with minecraft:diamond_sword")
    qol.con.food(ME, 20)
    yield me
    qol.player(ME)                                               # respawns if still dead
    qol.con.run(f"clear {ALT}")


def recap_msgs(qol, mark):
    return [m for m in logs(qol, "SMPMSG", mark) if m["to"] == ME and (m["key"].startswith("recap") or m["key"].startswith("death-"))]


def test_a_player_kill_gets_a_recap_after_the_grave_line(qol, victim):
    qol.con.run(f'summon zombie {RX + 0.5} {GROUND} {Z - 3.5} {{NoAI:1b,Tags:["rz"]}}')
    mark = qol.con.mark
    # 0.8 s apart: within a target's hurt time (10 ticks) a smaller hit doesn't count, a bigger one only by the difference
    qol.con.run(f"damage {ME} 5 minecraft:mob_attack by @e[tag=rz,limit=1]")
    time.sleep(0.8)
    qol.con.run(f"damage {ME} 4 minecraft:fall")
    time.sleep(0.8)
    qol.con.run(f"damage {ME} 6 minecraft:player_attack by {ALT}")
    time.sleep(0.8)
    qol.con.run(f"damage {ME} 30 minecraft:player_attack by {ALT}")
    ev = wait_logs(qol, "SMPRECAP", mark)
    assert ev, "no recap built"
    r = ev[-1]
    assert r["how"] == "killed" and r["killer"] == ALT and r["weapon"] == "Diamond Sword", r
    # the zombie's hit scales with the difficulty; the parts always add up to the 20 health lost (10 hearts)
    assert any(p.startswith("") and p.endswith(f"{ALT} (2 hits, Diamond Sword)") for p in r["parts"]), r["parts"]
    assert any(p.endswith(" Zombie") for p in r["parts"]) and "2♥ fall" in r["parts"], r["parts"]
    assert sum(float(p.split("♥")[0]) for p in r["parts"]) == 10, r["parts"]
    qol.player(ME)                                               # presses Respawn
    deadline = time.time() + 6
    while time.time() < deadline and len([m for m in recap_msgs(qol, mark) if m["key"].startswith("recap")]) < 2:
        time.sleep(0.2)
    keys = [m["key"] for m in recap_msgs(qol, mark)]
    assert keys[0].startswith("death-") and keys[1:3] == ["recap-killed-with", "recap-parts"], keys
    head = next(m for m in recap_msgs(qol, mark) if m["key"] == "recap-killed-with")
    assert f"killed by {ALT} with Diamond Sword" in head["plain"], head
    qol.brand.assert_ok([m for m in logs(qol, "SMPMSG", mark) if m["key"].startswith("recap")])
    victim.page.wait_for_timeout(800)
    victim.screenshot("qol4-death-recap")


def test_knocked_into_a_fall_is_doomed_and_a_plain_fall_just_died(qol, victim):
    mark = qol.con.mark
    qol.con.run(f"damage {ME} 4 minecraft:player_attack by {ALT}")
    time.sleep(0.8)
    qol.con.run(f"damage {ME} 40 minecraft:fall")
    ev = wait_logs(qol, "SMPRECAP", mark)
    assert ev[-1]["how"] == "doomed" and ev[-1]["killer"] == ALT, ev
    qol.player(ME)
    time.sleep(1.5)
    mark = qol.con.mark
    qol.con.run(f"damage {ME} 40 minecraft:fall")
    ev = wait_logs(qol, "SMPRECAP", mark)
    assert ev[-1]["how"] == "died" and ev[-1]["killer"] == "fall", ev


# ================================================================== #8 auto-refill
FILLX = X + 120


@pytest.fixture
def refill(qol, me):
    qol.scene.clear_area(FILLX, Z, r=6)
    qol.con.test("reset", "refill")
    me.key("1")
    yield me


def fill_box():
    return Box(FILLX - 6, GROUND - 2, Z - 6, FILLX + 6, GROUND + 6, Z + 6)


def test_the_last_block_placed_refills_the_same_slot_exactly(qol, refill):
    con = qol.con
    con.run(f"item replace entity {ME} hotbar.0 with minecraft:cobblestone 1")
    con.run(f"item replace entity {ME} inventory.11 with minecraft:cobblestone 40")    # inventory slot 20
    con.run(f"item replace entity {ME} inventory.3 with minecraft:cobblestone 7")      # slot 12: the smaller one goes first
    led = qol.ledger(fill_box())
    t0 = led.totals()
    mark = con.mark
    refill.aim(FILLX, GROUND, Z, at=(FILLX, GROUND - 1, Z + 2), dy=1.0)
    refill.use()
    time.sleep(0.4)
    slots = con.inv(ME)["slots"]
    assert slots.get("0", {}).get("amount") == 7 and "12" not in slots, slots
    assert slots["20"]["amount"] == 40
    ev = logs(qol, "SMPREFILL", mark)
    assert ev and ev[-1]["from"] == 12 and ev[-1]["slot"] == 0, ev
    led.assert_conserved(t0, allowed={"cobblestone": -1})     # one became a block


def test_a_broken_tool_is_replaced_by_the_same_kind(qol, refill):
    con = qol.con
    con.run(f"item replace entity {ME} hotbar.0 with minecraft:iron_pickaxe[damage=249,enchantments={{efficiency:2}}]")
    con.run(f"item replace entity {ME} inventory.0 with minecraft:iron_pickaxe")
    con.run(f"item replace entity {ME} inventory.1 with minecraft:iron_pickaxe[damage=100,enchantments={{efficiency:2}}]")
    con.run(f"item replace entity {ME} inventory.2 with minecraft:stone_pickaxe[enchantments={{efficiency:2}}]")
    qol.scene.set(FILLX, GROUND, Z + 2, "stone")
    time.sleep(1.0)                                              # 1.8 combat stamps tools within half a second
    refill.aim(FILLX, GROUND, Z, at=(FILLX, GROUND, Z + 2))
    mark = con.mark
    con.test("break", ME, FILLX, GROUND, Z + 2)
    time.sleep(0.4)
    slots = con.inv(ME)["slots"]
    assert slots["0"]["type"] == "iron_pickaxe" and slots["0"].get("damage") == 100, slots.get("0")
    assert "10" not in slots and slots["9"]["type"] == "iron_pickaxe", "the enchanted one came, the plain one stayed"
    assert logs(qol, "SMPREFILL", mark)


def test_the_last_pearl_thrown_refills_and_creative_never_does(qol, refill):
    con = qol.con
    con.run(f"item replace entity {ME} hotbar.0 with minecraft:snowball 1")
    con.run(f"item replace entity {ME} inventory.5 with minecraft:snowball 16")
    refill.aim(FILLX, GROUND, Z, at=(FILLX, GROUND + 3, Z + 6))
    refill.use()
    time.sleep(0.4)
    assert con.inv(ME)["slots"].get("0", {}).get("amount") == 16
    con.run(f"clear {ME}")
    con.run(f"gamemode creative {ME}")
    con.run(f"item replace entity {ME} hotbar.0 with minecraft:dirt 1")
    con.run(f"item replace entity {ME} inventory.5 with minecraft:dirt 16")
    mark = con.mark
    qol.scene.set(FILLX, GROUND, Z + 2, "air")
    refill.aim(FILLX, GROUND, Z, at=(FILLX, GROUND - 1, Z + 2), dy=1.0)
    refill.use()
    time.sleep(0.4)
    assert not logs(qol, "SMPREFILL", mark)
    con.run(f"gamemode survival {ME}")


def test_the_last_potion_drunk_swaps_with_the_next_one(qol, refill):
    con = qol.con
    con.run(f"item replace entity {ME} hotbar.0 with minecraft:potion[potion_contents={{potion:\"minecraft:water\"}}]")
    con.run(f"item replace entity {ME} inventory.4 with minecraft:potion[potion_contents={{potion:\"minecraft:water\"}}]")
    refill.aim(FILLX, GROUND, Z, at=(FILLX, GROUND + 3, Z + 6))
    refill.grab()
    refill.page.mouse.down(button="right")
    refill.page.wait_for_timeout(2200)                          # drinking takes 1.6 s
    refill.page.mouse.up(button="right")
    time.sleep(0.4)
    slots = con.inv(ME)["slots"]
    assert slots["0"]["type"] == "potion" and slots["13"]["type"] == "glass_bottle", slots


# ================================================================== #2 nether portals link back
NETHER = f"{WORLD}_nether"
OX = 4000                         # overworld portals far from everything else; nether = OX/8
NX, NY = OX // 8, 70


def portal(qol, x, y, z, dim=None):
    """A lit 2x3 portal along x with its obsidian frame; inner blocks x..x+1, y..y+2."""
    pre = f"execute in {dim} run " if dim else ""
    qol.con.run(f"{pre}fill {x - 1} {y - 1} {z} {x + 2} {y + 3} {z} obsidian")
    qol.con.run(f"{pre}fill {x} {y} {z} {x + 1} {y + 2} {z} nether_portal[axis=x]")


@pytest.fixture
def portals(qol, me):
    con = qol.con
    con.run(f"forceload add {OX - 40} {-40} {OX + 40} {80}")
    con.run(f"execute in minecraft:the_nether run forceload add {NX - 24} {-24} {NX + 24} {24}")
    qol.scene.clear_area(OX, 0, r=12)
    qol.scene.clear_area(OX, 40, r=6)
    con.run(f"execute in minecraft:the_nether run fill {NX - 6} {NY - 1} {-6} {NX + 6} {NY - 1} {6} obsidian")
    con.run(f"execute in minecraft:the_nether run fill {NX - 6} {NY} {-6} {NX + 6} {NY + 6} {6} air")
    portal(qol, NX, NY, 0, "minecraft:the_nether")
    portal(qol, OX, GROUND, 0)                     # A1: right over the nether portal (vanilla's pick on the way back)
    portal(qol, OX, GROUND, 40)                    # A2: 40 blocks away, still lands on the same nether portal
    con.test("reset", "portals")
    yield me
    con.run(f"tp {ME} {X} {GROUND} {Z}")


def go_through(qol, p, x, y, z, world_to, timeout=25):
    qol.con.run(f"execute in {'minecraft:the_nether' if world_to == WORLD else 'minecraft:overworld'} run tp {p.name} {x + 1} {y} {z + 0.5}")
    deadline = time.time() + timeout
    while time.time() < deadline:
        st = qol.con.player(p.name)
        if st["world"] == world_to:
            time.sleep(1.0)
            return qol.con.player(p.name)
        time.sleep(0.5)
    raise AssertionError(f"{p.name} never reached {world_to}: {qol.con.player(p.name)}")


def step_out(qol, p, world_dim, x, y, z):
    qol.con.run(f"execute in {world_dim} run tp {p.name} {x + 0.5} {y} {z + 3.5}")
    time.sleep(1.0)


def test_going_back_leads_to_the_portal_you_came_from(qol, portals):
    mark = qol.con.mark
    # through A2 into the nether: vanilla finds the one nether portal
    st = go_through(qol, portals, OX, GROUND, 40, NETHER)
    assert abs(st["x"] - (NX + 1)) < 3 and abs(st["z"]) < 3, st
    step_out(qol, portals, "minecraft:the_nether", NX, NY, 0)
    # back: vanilla would pick A1 (closest to x8), the link brings us to A2
    st = go_through(qol, portals, NX, NY, 0, WORLD)
    assert abs(st["z"] - 40.5) < 3 and abs(st["x"] - (OX + 1)) < 3, f"came out at {st}, not at the portal we left from"
    ev = [e["event"] for e in logs(qol, "SMPPORTAL", mark)]
    assert "stored" in ev and "linked" in ev, ev
    links = qol.con.test("state", "portal-links", ME)["links"]
    assert any(f"{NETHER}|x|{NX}|{NY}|0|2|3>" in l for l in links), links
    # the same from A1: back to A1
    step_out(qol, portals, "minecraft:overworld", OX, GROUND, 40)
    go_through(qol, portals, OX, GROUND, 0, NETHER)
    step_out(qol, portals, "minecraft:the_nether", NX, NY, 0)
    st = go_through(qol, portals, NX, NY, 0, WORLD)
    assert abs(st["z"] - 0.5) < 3, st
    portals.screenshot("qol4-portal-back")


def test_a_broken_source_portal_falls_back_to_vanilla_and_is_forgotten(qol, portals):
    go_through(qol, portals, OX, GROUND, 40, NETHER)
    step_out(qol, portals, "minecraft:the_nether", NX, NY, 0)
    qol.con.run(f"fill {OX} {GROUND} 40 {OX + 1} {GROUND + 2} 40 air")      # A2 goes out
    mark = qol.con.mark
    st = go_through(qol, portals, NX, NY, 0, WORLD)
    assert abs(st["z"] - 0.5) < 3, f"vanilla picks A1: {st}"
    assert "stale" in [e["event"] for e in logs(qol, "SMPPORTAL", mark)]


# ================================================================== #15 [item] in chat
def test_item_in_chat_shows_the_held_item_and_the_card_rides_to_the_bot(qol, me):
    qol.con.run(f"item replace entity {ME} weapon.mainhand with minecraft:diamond_sword[enchantments={{sharpness:5,unbreaking:3}},damage=61]")
    me.key("1")
    events = len(qol.stack.bot_events)
    mark = qol.con.mark
    me.chat("look at this [item] lads")
    ev = wait_logs(qol, "SMPITEMCHAT", mark)
    assert ev, "no [item] card"
    c = ev[-1]
    assert c["name"] == "Diamond Sword" and c["rarity"] == "rare", c          # enchanted: vanilla's rarity bump
    assert "Sharpness V" in c["lines"] and "Unbreaking III" in c["lines"] and "durability 1500 / 1561" in c["lines"], c
    deadline = time.time() + 5
    chat = []
    while time.time() < deadline and not chat:
        chat = [e for e in qol.stack.bot_events[events:] if e.get("type") == "chat"]
        time.sleep(0.2)
    assert chat and chat[-1]["msg"] == "look at this [Diamond Sword] lads" and chat[-1].get("item"), chat
    # what another server does with it: the same card on the relayed line (the plugin re-checks the code)
    mark = qol.con.mark
    qol.con.run(f'smppolish fromserveritem arena "bob" {chat[-1]["item"]} {chat[-1]["msg"]}')
    relay = wait_logs(qol, "SMPRELAY", mark)
    assert relay[-1]["item"] == "Diamond Sword" and "Sharpness V" in relay[-1]["itemLines"], relay
    mark = qol.con.mark
    qol.con.run('smppolish fromserveritem arena "bob" AAAA hi [Diamond Sword]')            # decodes to junk
    qol.con.run('smppolish fromserveritem arena "bob" Zm9yZ2Vk hi')          # base64 of junk: no card
    relay = wait_logs(qol, "SMPRELAY", mark, n=2)
    assert len(relay) == 2 and all("item" not in r for r in relay), relay
    me.page.wait_for_timeout(500)
    me.screenshot("qol4-item-chat")


def test_item_in_chat_caps_a_giant_odd_item_and_an_empty_hand_stays_text(qol, me):
    lore = ",".join(['"' + ("lore " + str(i) + " ") * 40 + '"' for i in range(40)])
    qol.con.run(f"item replace entity {ME} weapon.mainhand with minecraft:paper[custom_name='\"{'W' * 120}\"',lore=[{lore}]] 12")
    me.key("1")
    mark = qol.con.mark
    me.chat("[item]")
    ev = wait_logs(qol, "SMPITEMCHAT", mark)
    assert ev, "no card"
    c = ev[-1]
    assert len(c["name"]) <= 40 and c["lines"][0] == "× 12" and len(c["lines"]) == 1 + 6, c
    assert all(len(l) <= 64 for l in c["lines"]), c
    qol.scene.clear_inv(ME)
    mark = qol.con.mark
    me.chat("nothing [item] here")
    time.sleep(1.0)
    assert not logs(qol, "SMPITEMCHAT", mark)


# ================================================================== #19 armor stand poser
QX = X + 140


@pytest.fixture
def poser(qol, me):
    qol.scene.clear_area(QX, Z, r=6)
    qol.con.test("reset", "poser")
    qol.con.run(f"kill @e[type=armor_stand,x={QX - 6},y={GROUND - 2},z={Z - 6},dx=12,dy=10,dz=12]")
    yield me
    qol.con.test("state", "poser", f"{ME} done")


def test_sneak_click_opens_the_poser_and_every_answer_poses_the_stand(qol, poser):
    qol.con.run(f'summon armor_stand {QX + 0.5} {GROUND} {Z + 2.5} {{Tags:["st"],Rotation:[180f,0f]}}')
    time.sleep(0.4)
    mark = qol.con.mark
    poser.sneak(True)
    poser.aim(QX, GROUND, Z, at=(QX, GROUND, Z + 2), dy=1.0, sneaking=True)
    poser.use()
    poser.sneak(False)
    ev = wait_logs(qol, "SMPPOSER", mark)
    assert ev and ev[-1]["event"] == "dialog", ev
    poser.page.wait_for_timeout(800)
    poser.screenshot("qol4-poser-dialog")
    st = qol.con.test("state", "poser", f"{ME} preset wave")
    assert st["editing"] and st["pose"]["right_arm"] == [-160.0, 0.0, 25.0], st
    st = qol.con.test("state", "poser", f"{ME} part right_leg 43 -999 12")
    assert st["pose"]["right_leg"] == [45.0, -180.0, 10.0], st                  # snapped to 5°, clamped
    assert st["pose"]["right_arm"] == [-160.0, 0.0, 25.0], "other parts stay"
    st = qol.con.test("state", "poser", f"{ME} toggles true true false true")
    assert st["arms"] and st["small"] and not st["base"] and not st["name"], st  # no custom name: nothing to show
    for name in ("stand", "walk", "sit", "salute", "zombie", "point"):
        st = qol.con.test("state", "poser", f"{ME} preset {name}")
        assert st["editing"], name
    assert st["pose"]["right_arm"] == [-90.0, -20.0, 0.0], st
    poser.close_screen()
    st = qol.con.test("state", "poser", f"{ME} done")
    assert not st["editing"]


def test_a_plugin_stand_is_refused_and_a_far_stand_stops_answering(qol, poser):
    qol.con.run(f'summon armor_stand {QX + 0.5} {GROUND} {Z + 2.5} {{Tags:["inv"],Invulnerable:1b}}')
    time.sleep(0.4)
    mark = qol.con.mark
    poser.sneak(True)
    poser.aim(QX, GROUND, Z, at=(QX, GROUND, Z + 2), dy=1.0, sneaking=True)
    poser.use()
    poser.sneak(False)
    ev = wait_logs(qol, "SMPPOSER", mark)
    assert ev and ev[-1]["event"] == "refused", ev
    qol.con.run("kill @e[tag=inv]")
    qol.con.run(f'summon armor_stand {QX + 0.5} {GROUND} {Z + 2.5} {{Tags:["st2"]}}')
    time.sleep(0.4)
    poser.sneak(True)
    poser.aim(QX, GROUND, Z, at=(QX, GROUND, Z + 2), dy=1.0, sneaking=True)
    poser.use()
    poser.sneak(False)
    poser.close_screen()
    qol.scene.tp(ME, QX + 0.5, GROUND, Z + 20.5)                               # walked away: answers do nothing
    time.sleep(0.5)
    st = qol.con.test("state", "poser", f"{ME} preset zombie")
    assert not st["editing"], st
