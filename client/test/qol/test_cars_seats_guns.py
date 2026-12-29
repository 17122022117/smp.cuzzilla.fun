"""Cars: guns and grenades from the seats, what bullets and blasts do to a car, the side servers, and the discovery path
(docs/CARS-PLAN.md § Survival; owner decision 3 "passengers only, never the driver"; "survival only"; "each hint once").

Same stack and helpers as test_cars.py (imported, not copied: one way to park, seat and read a car). Riders are seated by
CarBot (the server-side scripted car client); shots are real clicks in the browser where the test says so, and smp:gun
messages through `state gun-raw` (test_guns_forged's way) where the server's rule itself is pinned. A grenade's
right-click goes through `state grenade-use` for the same reason: a throw that is refused leaves no trace, so only a
click that surely arrived proves the refusal.

The side-server tests run when the stack has that server (its fixture folder under the stack's fixtures/, see
qol_fixtures.SEASON0_FIXTURE / KITPVP_FIXTURE); on a machine short of memory run them one server at a time.
"""
import json
import math
import os
import re
import struct
import time
from pathlib import Path

import pytest
import yaml

from conftest import Game
from qol_fixtures import GROUND, KITPVP_PLAYERS, MUSEUM_PLAYER, PLAYERS, VIEW, Driver, HarnessError, cap_frames, chat_lines

from .test_cars import (A, B, C, X, Z, aim_exact, bot, build, car, cars, events, garage, held_car,   # noqa: F401 (cars: the fixture)
                        look_at_car, msgs, park, seat_in, settled, wait)
from .test_gamepad import RS, STUB, Pad

SMP = Path(__file__).resolve().parents[3]
CONFIG = yaml.safe_load((SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml").read_text())
HELP = yaml.safe_load((SMP / "smp" / "config" / "help.yml").read_text())
EYE = 1.62
GUN = "glock_17"
REFUSAL = "car-hands-full"            # "both hands on the wheel · passengers can shoot"


# ---------------------------------------------------------------------------------------------- helpers

def spawn(q, model="cagouille", owner=A, at=(X + 2, Z)):
    """A parked car facing +x, no item, nobody near it. Returns its registry id."""
    cid = q.con.test("state", "garage-spawn", owner, model, at[0], GROUND, at[1])["id"]
    settled(q, cid, f"the {model} where it was spawned")
    return cid


def side_of(c, seat):
    """+1 / -1: the side (in world z; the car faces +x) a seat is on."""
    return 1 if c["seatsAt"][seat][2] > c["z"] else -1


def look(q, who, target):
    """Turn a player's head (seated or not) to look from their eye at `target`; waits until the server has it."""
    st = q.con.player(who)
    dx, dy, dz = target[0] - st["x"], target[1] - (st["y"] + EYE), target[2] - st["z"]
    yaw = -math.degrees(math.atan2(dx, dz))
    pitch = -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
    q.con.run(f"rotate {who} {yaw:.3f} {pitch:.3f}")

    def there():
        s = q.con.player(who)
        return abs((s["yaw"] - yaw + 180) % 360 - 180) < 0.5 and abs(s["pitch"] - pitch) < 0.5
    wait(there, f"{who} looks at {target}")
    return yaw, pitch


def husk(q, x, z, tag="csg"):
    q.con.run(f'summon husk {x:.2f} {GROUND} {z:.2f} {{NoAI:1b,Silent:1b,PersistenceRequired:1b,IsBaby:0b,Tags:["{tag}"],'
              f'Health:2000f,attributes:[{{id:"minecraft:max_health",base:2000}}]}}')
    wait(lambda: husk_health(q, tag) is not None, "the husk stands")


def husk_health(q, tag="csg"):
    try:
        m = q.con.run(f"data get entity @e[type=husk,tag={tag},limit=1] Health", expect=r"entity data: ([\d.]+)f|No entity was found",
                      timeout=5)
    except HarnessError:
        return None
    return float(m.group(1)) if m.group(1) else None


def arm(q, who, what=GUN):
    """The gun (or `frag N`) into hotbar 0, selected. Returns the rounds in its magazine (guns)."""
    q.con.run(f"clear {who}")
    q.con.run(f"item replace entity {who} hotbar.8 with stone")           # (so slot 0 takes it)
    if what.startswith("frag"):
        assert q.con.test("state", "grenade-give", f"{who} {what}")["given"]
    else:
        assert q.con.test("state", "gun-give", f"{who} {what}")["given"]
    wait(lambda: "0" in q.con.inv(who)["slots"], f"{who} holds {what}")
    if q.con.inv(who)["held"] != 0:
        q.player(who).key("1")
        wait(lambda: q.con.inv(who)["held"] == 0, f"{who} has slot 1 selected")
    return mag(q, who)


def mag(q, who):
    held = q.con.inv(who)["slots"].get("0")
    m = re.search(r'gun-mag"?\s*:\s*(\d+)', str(held["components"])) if held else None
    return int(m.group(1)) if m else -1


def amount(q, who, kind):
    return sum(it["amount"] for it in q.con.inv(who)["slots"].values() if it["type"] == kind)


def forged_shot(q, who, seq, gun=GUN):
    """A smp:gun shot as `who`'s client sends it, from where the server has their eye, along their look."""
    st = q.con.player(who)
    g = gun.encode()
    data = (b"\x01" + struct.pack(">i", seq) + struct.pack(">H", len(g)) + g
            + struct.pack(">dddffbi", st["x"], st["y"] + EYE, st["z"], st["yaw"], st["pitch"], 1, 0))
    return q.con.test("state", "gun-raw", f"{who} {data.hex()}")


def gun_log(q, mark, who, *kinds):
    return [l for l in q.con.logs("SMPGUN", mark) if l.get("player") == who and (not kinds or l.get("event") in kinds)]


def nades(q, mark, who, kind="thrown"):
    return [l for l in q.con.logs("SMPGRENADE", mark) if l.get("player") == who and l["event"] == kind]


def watch(q, seconds, count, what, most=1):
    """Nothing more for `seconds`: `count()` is polled the whole time and never goes over `most`."""
    deadline = time.time() + seconds
    while time.time() < deadline:
        n = count()
        assert n <= most, f"{what}: {n} (at most {most})"
        time.sleep(0.2)
    return count()


def far(q, *who):
    """Out of the way: nobody stands between a shooter and a car, nobody near a blast."""
    for i, n in enumerate(who):
        q.con.run(f"tp {n} {X - 30.5} {GROUND} {Z - 6.5 + 3 * i}")


@pytest.fixture
def range_(cars):
    cars.con.run("kill @e[type=husk,tag=csg]")
    cars.con.run("kill @e[type=creeper]")
    yield cars
    cars.con.run("kill @e[type=husk,tag=csg]")
    cars.con.run("kill @e[type=creeper]")
    for n in (A, B, C):
        cars.con.run(f"clear {n}")
        cars.con.run(f"effect give {n} minecraft:instant_health 1 5")


# ---------------------------------------------------------------------------------------------- guns from the seats

def test_a_passenger_shoots_from_the_seat_and_hits_what_they_aim_at(range_):
    """The server's rule, with a shot the passenger's client would send: it goes off, it hits the husk beside the car
    (not the car they sit in, not the driver), one round is gone."""
    q = range_
    cid = spawn(q)
    seat_in(q, A, cid, 0)
    seat_in(q, B, cid, 1)
    c = car(q, cid)
    side = side_of(c, 1)
    sx, _, sz = c["seatsAt"][1]
    husk(q, sx, sz + side * 6)
    rounds = arm(q, B)
    assert rounds > 0
    look(q, B, (sx, GROUND + 1.0, sz + side * 6))
    hp0, car0, a0 = husk_health(q), car(q, cid)["health"], q.con.player(A)["health"]
    mark = q.con.mark
    forged_shot(q, B, 2001)
    shot = wait(lambda: gun_log(q, mark, B, "hit", "miss", "refused", "hit-car"), "the passenger's shot is answered")[0]
    assert shot["event"] == "hit" and shot["victim"] == "Husk", f"the shot from the seat hits the husk it is aimed at: {shot}"
    assert shot["damage"] > 0
    wait(lambda: husk_health(q) < hp0, "the husk lost health")
    assert mag(q, B) == rounds - 1, f"one round used: {rounds} → {mag(q, B)}"
    assert car(q, cid)["health"] == car0, "their own car is not in the bullet's way"
    assert q.con.player(A)["health"] == a0, "nor the driver beside them"
    assert car(q, cid)["riders"][1] == B, "still seated"
    print(f"PASSENGER SHOT: damage {shot['damage']}, husk {hp0} → {husk_health(q)}, mag {rounds} → {mag(q, B)}")


def test_a_passenger_fires_with_a_real_click_in_the_browser(range_):
    """The same from the browser: the passenger's own client, seated by the server, left click."""
    q = range_
    cid = spawn(q)
    seat_in(q, B, cid, 1)
    c = car(q, cid)
    side = side_of(c, 1)
    sx, _, sz = c["seatsAt"][1]
    husk(q, sx, sz + side * 6)
    rounds = arm(q, B)
    p = q.player(B)
    p.key("1")
    p.page.wait_for_timeout(1500)                            # the draw animation and the AMMO answer
    look(q, B, (sx, GROUND + 1.0, sz + side * 6))
    p.page.wait_for_timeout(500)                             # the client has the new look
    hp0 = husk_health(q)
    mark = q.con.mark
    p.attack_hold(60)
    shot = wait(lambda: gun_log(q, mark, B, "hit", "miss", "refused", "hit-car"),
                f"a click in the passenger's browser fires (car clicks seen: {events(q, mark, 'entity-click')})", timeout=8)[0]
    assert shot["event"] == "hit" and shot["victim"] == "Husk", shot
    wait(lambda: husk_health(q) < hp0, "the husk lost health")
    assert mag(q, B) == rounds - 1
    assert car(q, cid)["riders"][1] == B
    print(f"PASSENGER CLICK: damage {shot['damage']}, husk {hp0} → {husk_health(q)}")


def test_the_driver_cannot_shoot_and_is_told_once(range_):
    """Owner decision 3: never the driver. Nothing fires, no round is used, the husk is untouched, and the driver reads
    the refusal line (config.yml `car-hands-full`) once, not once per bullet of a held trigger."""
    q = range_
    cid = spawn(q)
    seat_in(q, A, cid, 0)
    c = car(q, cid)
    side = side_of(c, 0)
    sx, _, sz = c["seatsAt"][0]
    husk(q, sx, sz + side * 6)
    rounds = arm(q, A)
    look(q, A, (sx, GROUND + 1.0, sz + side * 6))
    hp0 = husk_health(q)
    mark = q.con.mark
    for i in range(3):                                       # a held trigger: three shots within a moment
        forged_shot(q, A, 3001 + i)
    refused = wait(lambda: len(gun_log(q, mark, A, "refused")) == 3 and gun_log(q, mark, A, "refused"), "all three are answered")
    assert [r["why"] for r in refused] == ["not-allowed"] * 3, refused
    assert gun_log(q, mark, A, "hit", "miss", "hit-car") == [], "nothing fired"
    assert mag(q, A) == rounds, f"no round used: {rounds} → {mag(q, A)}"
    assert husk_health(q) == hp0, "the husk is untouched"
    # and from the browser: the driver's own click fires nothing either
    p = q.player(A)
    p.key("1")
    p.page.wait_for_timeout(1500)
    p.attack_hold(60)
    watch(q, 2.0, lambda: len(gun_log(q, mark, A, "hit", "miss", "hit-car")), "the driver's click fired", most=0)
    assert mag(q, A) == rounds and husk_health(q) == hp0
    told = watch(q, 1.0, lambda: len(msgs(q, mark, A, REFUSAL)), "the refusal line per refused shot")
    print(f"DRIVER SHOT: refused {len(gun_log(q, mark, A, 'refused'))}, '{REFUSAL}' lines {told}, all lines to the driver "
          f"{[m['key'] for m in msgs(q, mark, A)]}")
    assert told == 1, f"the driver is told why nothing fired ('{REFUSAL}'), once: {told} lines"


def test_a_passenger_throws_a_grenade_and_the_driver_cannot(range_):
    """The server's rule for a right-click with a frag (Grenades asks the guns' mayShoot): the passenger's is thrown and
    one is gone; the driver's is not, none is gone, and the driver reads the refusal line once."""
    q = range_
    cid = spawn(q)
    seat_in(q, A, cid, 0)
    seat_in(q, B, cid, 1)
    c = car(q, cid)
    for who, seat in ((A, 0), (B, 1)):
        arm(q, who, "frag 3")
        sx, _, sz = c["seatsAt"][seat]
        look(q, who, (sx, GROUND + 6, sz + side_of(c, seat) * 12))     # out of their window, up: it lands well away
    assert amount(q, A, "firework_star") == 3 and amount(q, B, "firework_star") == 3
    mark = q.con.mark
    assert q.con.test("state", "grenade-use", B)["grenade"]
    wait(lambda: nades(q, mark, B), "the passenger's frag is thrown")
    assert amount(q, B, "firework_star") == 2, "one frag gone"
    assert car(q, cid)["riders"][1] == B
    for _ in range(2):                                       # the driver tries twice
        assert q.con.test("state", "grenade-use", A)["grenade"]
    watch(q, 1.5, lambda: len(nades(q, mark, A)), "the driver's frag was thrown", most=0)
    assert amount(q, A, "firework_star") == 3, "none of the driver's is gone"
    wait(lambda: nades(q, mark, B, "frag"), "the passenger's frag went off", timeout=10)
    told = len(msgs(q, mark, A, REFUSAL))
    print(f"DRIVER GRENADE: thrown {len(nades(q, mark, A))}, '{REFUSAL}' lines {told}, lines to the driver {[m['key'] for m in msgs(q, mark, A)]}")
    assert told >= 1, f"the driver is told why nothing was thrown ('{REFUSAL}'): {told} lines"
    assert told <= 2, "at most once per try"


def test_a_passenger_throws_a_grenade_with_a_real_right_click(range_):
    """From the browser: the passenger's own right-click with a frag in hand, seated by the server."""
    q = range_
    cid = spawn(q)
    seat_in(q, B, cid, 1)
    c = car(q, cid)
    arm(q, B, "frag 3")
    p = q.player(B)
    p.key("1")
    sx, _, sz = c["seatsAt"][1]
    look(q, B, (sx, GROUND + 6, sz + side_of(c, 1) * 12))
    p.page.wait_for_timeout(500)
    mark = q.con.mark
    p.use()
    try:
        wait(lambda: nades(q, mark, B), "thrown", timeout=6)
    except AssertionError:
        clicks = events(q, mark, "entity-click")
        raise AssertionError(f"the passenger's right-click with a frag threw nothing; frags left {amount(q, B, 'firework_star')}; "
                             f"right-clicks on an entity that reached the server: {clicks}") from None
    assert amount(q, B, "firework_star") == 2
    wait(lambda: nades(q, mark, B, "frag"), "it went off", timeout=10)
    assert car(q, cid)["riders"][1] == B


def test_the_drivers_swallowed_click_with_a_weapon_is_answered_once_a_drive(cars):
    """Protocol 5: the driving client swallows a driver's clicks, so a click with a gun in hand never reaches the server
    as a shot; the client says so (C_NOTE, reason 1 = armed click) and the server answers with the hands-full line, once
    per drive. It is a client's word: a passenger's note, or a driver's with bread in hand, is ignored without a word."""
    q = cars
    cid = spawn(q)
    seat_in(q, A, cid, 0)
    seat_in(q, B, cid, 1)
    arm(q, A)
    arm(q, B)
    note = "0801"                                            # C_NOTE, NOTE_ARMED_CLICK
    mark = q.con.mark
    bot(q, A, "raw", note)
    wait(lambda: len(msgs(q, mark, A, REFUSAL)) == 1, "the driver reads the hands-full line")
    time.sleep(1.2)                                          # (the net layer passes one note a second per player)
    bot(q, A, "raw", note)
    watch(q, 1.5, lambda: len(msgs(q, mark, A, REFUSAL)), "the line again in the same drive")
    bot(q, B, "raw", note)
    watch(q, 1.5, lambda: len(msgs(q, mark, B, REFUSAL)), "the line to a passenger for their note", most=0)
    # the gun in the other hand, bread in the main one: still a weapon in hand; a new drive, so told again
    bot(q, A, "out")
    wait(lambda: A not in car(q, cid)["riders"], "A is out")
    q.con.run(f"item replace entity {A} weapon.offhand from entity {A} hotbar.0")
    q.con.run(f"item replace entity {A} hotbar.0 with bread")
    wait(lambda: q.con.inv(A)["slots"].get("0", {}).get("type") == "bread", "bread in A's hand")
    seat_in(q, A, cid, 0)
    bot(q, A, "raw", note)
    wait(lambda: len(msgs(q, mark, A, REFUSAL)) == 2, "told again on the next drive (the gun in the off hand)")
    # bread only: nothing, however often
    bot(q, A, "out")
    wait(lambda: A not in car(q, cid)["riders"], "A is out again")
    q.con.run(f"item replace entity {A} weapon.offhand with air")
    seat_in(q, A, cid, 0)
    m2 = q.con.mark
    for _ in range(2):
        bot(q, A, "raw", note)
        time.sleep(1.2)
    watch(q, 1.0, lambda: len(msgs(q, m2, A, REFUSAL)), "the line to a driver with bread in hand", most=0)
    # and someone on foot who says they are a driver
    bot(q, A, "out")
    wait(lambda: A not in car(q, cid)["riders"], "A is out for good")
    arm(q, A)
    m3 = q.con.mark
    bot(q, A, "raw", note)
    watch(q, 1.5, lambda: len(msgs(q, m3, A, REFUSAL)), "the line to someone on foot", most=0)


# ---------------------------------------------------------------------------------------------- hits on the car

def test_a_bullet_from_outside_hurts_the_car_and_not_who_sits_in_it(range_):
    """§ Damage and repair: guns hurt a car like any entity; § Ramming: players inside a closed car are not hit, the
    car is. One Glock round at 6 blocks is 5.5 on a bare target."""
    q = range_
    cid = spawn(q)
    c = car(q, cid)
    h0 = c["health"]
    far(q, A, B)
    aim_exact(q, C, (c["x"], GROUND, c["z"] + 6.5), (c["x"], c["y"], c["z"]))
    rounds = arm(q, C)
    look(q, C, (c["x"], c["y"], c["z"]))
    mark = q.con.mark
    forged_shot(q, C, 4001)
    hit = wait(lambda: gun_log(q, mark, C, "hit", "miss", "refused", "hit-car"), "the shot at the car is answered")[0]
    assert hit["event"] == "hit-car", hit
    hurt = wait(lambda: [e for e in events(q, mark, "hurt") if e["car"] == cid], "the car is hurt")
    assert len(hurt) == 1 and hurt[0]["how"] == "bullet" and hurt[0]["by"] == C, hurt
    assert hurt[0]["amount"] == pytest.approx(hit["damage"]) and hit["damage"] == pytest.approx(5.5, abs=0.01), (hit, hurt)
    assert car(q, cid)["health"] == pytest.approx(h0 - hit["damage"]), f"{h0} → {car(q, cid)['health']}"
    assert mag(q, C) == rounds - 1
    print(f"BULLET ON CAR: {hit['damage']} damage, health {h0} → {car(q, cid)['health']}")

    # someone sits in it, the next round is aimed at their head through the window: the car takes it
    seat_in(q, B, cid, 1)
    q.con.run(f"tp {C} {c['x']:.2f} {GROUND} {c['z'] + 6.5:.2f}")        # (seat_in is done from beside the car)
    sx, sy, sz = car(q, cid)["seatsAt"][1]
    st = q.con.player(B)
    b0, h1 = st["health"], car(q, cid)["health"]
    look(q, C, (st["x"], st["y"] + 1.5, st["z"]))
    mark = q.con.mark
    forged_shot(q, C, 4002)
    hit = wait(lambda: gun_log(q, mark, C, "hit", "miss", "refused", "hit-car"), "the shot at the passenger is answered")[0]
    assert hit["event"] == "hit-car", f"the car takes the round meant for its passenger: {hit}"
    wait(lambda: car(q, cid)["health"] < h1, "the car is hurt again")
    assert q.con.player(B)["health"] == b0, "the passenger is unhurt"
    assert car(q, cid)["riders"][1] == B


def creeper_beside(q, cid, c):
    """A creeper goes off 5 blocks beside the car's centre line. Returns (mark, the car's hurt events)."""
    mark = q.con.mark
    q.con.run(f"summon creeper {c['x']:.2f} {GROUND} {c['z'] + 5:.2f} {{ignited:1b,Fuse:10,NoAI:1b,Silent:1b,PersistenceRequired:1b}}")
    return mark, wait(lambda: [e for e in events(q, mark, "hurt") if e["car"] == cid], "the blast hurts the car", timeout=10)


def mend_ground(q, c):
    """The crater of a creeper beside the car (the flat world: grass on two of dirt on bedrock)."""
    x, z = int(c["x"]), int(c["z"]) + 5
    q.scene.fill(x - 7, GROUND - 3, z - 7, x + 7, GROUND - 2, z + 7, "dirt")
    q.scene.fill(x - 7, GROUND - 1, z - 7, x + 7, GROUND - 1, z + 7, "grass_block")
    q.con.run(f"kill @e[type=item,x={x - 9},y={GROUND - 4},z={z - 9},dx=18,dy=10,dz=18]")


def test_an_explosion_next_to_the_car_hurts_it_once_and_shields_who_sits_in_it(range_):
    """§ Damage and repair: explosions hurt a car like any entity (vanilla's falloff at the car's nearest point). A
    creeper going off 5 blocks beside it; then again with a passenger inside, who is unhurt."""
    q = range_
    cid = spawn(q, model="hippo")
    c = car(q, cid)
    h0 = c["health"]
    far(q, A, B, C)
    try:
        mark, hurt = creeper_beside(q, cid, c)
        watch(q, 1.0, lambda: len([e for e in events(q, mark, "hurt") if e["car"] == cid]), "one blast, hurt events")
        assert hurt[0]["how"] == "explosion", hurt
        hx = c["outline"][3]                                 # half its width: the blast is 5 from its centre line
        r, dist = 6.0, 5 - hx
        i = 1 - dist / r
        expected = (i * i + i) / 2 * 7 * r + 1               # vanilla: power 3 → radius 6
        print(f"BLAST ON CAR: {hurt[0]['amount']:.2f} damage (vanilla's formula at {dist:.2f} blocks: {expected:.2f}), health {h0} → {car(q, cid)['health']}")
        assert hurt[0]["amount"] == pytest.approx(expected, rel=0.25), (hurt, expected)
        assert car(q, cid)["health"] == pytest.approx(max(0.0, h0 - hurt[0]["amount"]))
        mend_ground(q, c)

        seat_in(q, B, cid, 1)
        b0, h1 = q.con.player(B)["health"], car(q, cid)["health"]
        assert h1 > 0, "still not a wreck (the second blast must be able to hurt it)"
        mark, hurt = creeper_beside(q, cid, c)
        n = watch(q, 1.0, lambda: len([e for e in events(q, mark, "hurt") if e["car"] == cid]), "hurt events with a passenger", most=9)
        took = h1 - car(q, cid)["health"]
        print(f"BLAST WITH A PASSENGER: {n} hurt events {[(e['how'], round(e['amount'], 2)) for e in events(q, mark, 'hurt')]}, the car took {took:.2f}")
        assert q.con.player(B)["health"] == b0, "the passenger in a closed car is unhurt"
        assert car(q, cid)["riders"][1] == B
        assert n == 1, f"one blast hurts the car once, passenger or not: {[(e['how'], e['amount']) for e in events(q, mark, 'hurt')]}"
    finally:
        mend_ground(q, c)


def test_a_blast_that_breaks_no_blocks_hurts_the_car_too(range_):
    """The same creeper with the mob_griefing rule off (a server setting; the blast still hurts every entity near it):
    the car is hurt like any entity."""
    q = range_
    cid = spawn(q, model="hippo")
    c = car(q, cid)
    far(q, A, B, C)
    q.con.run("gamerule mob_griefing false")
    try:
        husk(q, c["x"] + 3, c["z"] + 5)                      # a witness 3 blocks from it: the blast happened
        hp0 = husk_health(q)
        mark = q.con.mark
        q.con.run(f"summon creeper {c['x']:.2f} {GROUND} {c['z'] + 5:.2f} {{ignited:1b,Fuse:10,NoAI:1b,Silent:1b,PersistenceRequired:1b}}")
        wait(lambda: husk_health(q) < hp0, "the creeper went off (the husk 3 blocks from it is hurt)", timeout=10)
        hurt = watch(q, 1.5, lambda: len([e for e in events(q, mark, "hurt") if e["car"] == cid]), "hurt events", most=9)
        print(f"BLAST WITHOUT GRIEFING: husk {hp0} → {husk_health(q)}, the car's hurt events {hurt}, health {c['health']} → {car(q, cid)['health']}")
        assert hurt == 1 and car(q, cid)["health"] < c["health"], "the car is hurt by a blast that breaks no blocks"
    finally:
        q.con.run("gamerule mob_griefing true")


def test_tnt_next_to_the_car_hurts_it_once(range_):
    """Primed TNT 5 blocks beside the car (vanilla power 4): one hurt event, an explosion's."""
    q = range_
    cid = spawn(q, model="hippo")
    c = car(q, cid)
    far(q, A, B, C)
    try:
        mark = q.con.mark
        q.con.run(f"summon tnt {c['x']:.2f} {GROUND} {c['z'] + 5:.2f} {{fuse:10}}")
        wait(lambda: [e for e in events(q, mark, "hurt") if e["car"] == cid], "the TNT hurts the car", timeout=10)
        n = watch(q, 1.5, lambda: len([e for e in events(q, mark, "hurt") if e["car"] == cid]), "hurt events for one TNT", most=9)
        hurt = [e for e in events(q, mark, "hurt") if e["car"] == cid]
        print(f"TNT ON CAR: {[(e['how'], round(e['amount'], 2)) for e in hurt]}")
        assert n == 1 and hurt[0]["how"] == "explosion", hurt
    finally:
        mend_ground(q, c)


# ---------------------------------------------------------------------------------------------- side servers

SIDE = {"kitpvp": ("/kitpvp/", KITPVP_PLAYERS[0]), "museum": ("/season0/", MUSEUM_PLAYER)}
CAR_ITEM = 'paper[custom_data={PublicBukkitValues:{"smppolish:car-id":1,"smppolish:car-gen":1}},max_stack_size=1]'


def side_page(qol, uid, path, until=None):
    """A browser on a side server's page (the same client files; its page guard connects to that server). `until`: polled
    while the page loads, until it returns true (what the smp does in the meantime)."""
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(uid)])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open(path)
    try:
        deadline = time.time() + 240
        while until is not None and not until():
            assert time.time() < deadline, f"timed out while {path} loads"
            g.page.wait_for_timeout(250)                     # (through Playwright: its events keep flowing)
        g.wait_until(lambda: g.in_world, f"in the world behind {path}", 240000)
    except AssertionError:
        ctx.close()
        raise
    g.page.wait_for_timeout(2500)
    return ctx, g


def count(con, selector):
    m = con.run(f"execute if entity {selector}", expect=r"Test (?:passed\. Count: (\d+)|failed)")
    return int(m.group(1)) if m.group(1) else 0


def car_entities(con):
    return {t: count(con, f"@e[type={t}]") for t in ("interaction", "item_display", "armor_stand", "block_display")}


def online(con, name):
    try:
        con.player(name)
        return True
    except HarnessError:
        return False


@pytest.fixture
def side(qol):
    """For the side-server tests: only B on the smp (two game pages at most on this machine), a clean garage."""
    for n in (A, C):
        qol.forget(n)
    qol.player(B)
    qol.con.test("reset", "car-bot")
    qol.con.test("reset", "garage")
    qol.scene.clear_area(X, Z, r=40, h=14)
    qol.con.run(f"ride {B} dismount")
    qol.scene.clear_inv(B)
    qol.con.run(f"gamemode survival {B}")
    unsound0 = qol.con.test("state", "car-unsound")["unsound"]
    yield qol
    u = qol.con.test("state", "car-unsound")
    assert u["unsound"] == unsound0, f"unsound state handed to a driver: {u['why']} {u['exact']}"
    qol.con.test("reset", "car-bot")
    qol.con.test("reset", "garage")


@pytest.mark.parametrize("server", ["kitpvp", "museum"])
def test_a_car_item_cannot_be_parked_on_a_side_server(side, server):
    """Owner: survival only. A car item that got there anyway (an op's /give) is right-clicked on the ground: no car,
    nothing in the registry, the item stays, and the player reads `car-not-here` once (a museum visitor is a spectator,
    who can use no item anyway: no line owed there)."""
    q = side
    con = getattr(q.stack, server)
    if con is None:
        pytest.skip(f"no {server} server in this stack (its fixture folder is not in the stack's fixtures/)")
    path, (uid, name) = SIDE[server]
    ctx, g = side_page(q, uid, path)
    try:
        d = Driver(g, name, con)
        g0 = con.test("state", "garage")
        assert g0["on"] is False and g0["cars"] == [] and not g0["recipes"], g0
        # (the museum's visitors are spectators and the server keeps them so: `gamemode survival` did not take. They
        #  click as what they are; kitpvp's fighters are in adventure mode, standing on the ground)
        last = [None]

        def landed():
            y, was = con.player(name)["y"], last[0]
            last[0] = y
            return y == was
        wait(landed, f"{name} stands still", timeout=20, step=0.5)
        if server == "kitpvp":                               # the click arrives in this pose: the kit compass opens its menu
            d.grab()
            d.page.keyboard.press("1")
            d.page.wait_for_timeout(300)
            d.open_screen(d.use)
            d.close_screen()
        d.grab()
        con.run(f"execute as {name} at @s run rotate @s ~ 90")           # straight down at the block they stand on
        wait(lambda: con.player(name)["pitch"] > 89, "looking down")
        slot = con.inv(name)["held"]
        con.run(f"item replace entity {name} weapon.mainhand with {CAR_ITEM}")
        wait(lambda: "car-id" in str(con.inv(name)["slots"].get(str(slot), {}).get("components", "")), "the car item is in hand")
        before = car_entities(con)
        mark = con.mark
        d.use()
        lines = lambda: [m for m in con.logs("SMPMSG", mark) if m["to"] == name]       # noqa: E731
        told = watch(q, 2.0, lambda: len([m for m in lines() if m["key"] == "car-not-here"]), "car-not-here lines for one click")
        held = con.inv(name)["slots"].get(str(slot), {})
        print(f"SIDE {server}: lines to {name} after the click: {[m['key'] for m in lines()]}; entities {before} → {car_entities(con)}; held {held.get('type')}")
        assert "car-id" in str(held.get("components", "")) and held["amount"] == 1, f"the item stays (not used up, not wreckage): {held}"
        assert car_entities(con) == before, "no car entity appeared"
        g1 = con.test("state", "garage")
        assert g1["on"] is False and g1["cars"] == [], g1
        if server == "kitpvp":                               # (a spectator can use no item at all: no line owed, never two)
            assert told == 1, f"the player is told cars don't drive here ('car-not-here'), once: {told} lines"
    finally:
        ctx.close()


@pytest.mark.parametrize("server", ["kitpvp", "museum"])
def test_switching_to_a_side_server_from_the_wheel_leaves_the_car_and_puts_the_rider_out(side, server):
    """A player opens a side server's page (pause menu → Server Links) while driving: the smp session ends (newest tab
    wins). The car brakes to a stop where it is, nobody in it, once in the registry; the side server has no car and
    the player rides nothing there; back on the smp they stand on the ground and are not put back into the seat."""
    q = side
    con = getattr(q.stack, server)
    if con is None:
        pytest.skip(f"no {server} server in this stack (its fixture folder is not in the stack's fixtures/)")
    path, _ = SIDE[server]
    uid = next(u for u, n in PLAYERS if n == B)
    cid = spawn(q, owner=B)
    seat_in(q, B, cid, 0)
    bot(q, B, "drive", 0.35, 1.0)                            # slow circles: still driving when the other page is in
    wait(lambda: car(q, cid)["speed"] > 1, "B drives")
    speeds = []

    def left():                                              # the car's speed, sampled until B's smp session has ended
        if not online(q.con, B):
            return True
        speeds.append(car(q, cid)["speed"])
        return False
    ctx, g = side_page(q, uid, path, until=left)
    try:
        moving = speeds[-1]
        assert moving > 1, f"B was driving when the other page took the session over: last speeds {speeds[-5:]}"
        wait(lambda: online(con, B), f"B is on {server}")
        wait(lambda: all(r == "" for r in car(q, cid)["riders"]), f"nobody in the car: {car(q, cid)['riders']}")
        wait(lambda: car(q, cid)["speed"] < 0.3, "the car braked to a stop", timeout=20)
        c = car(q, cid)
        print(f"SWITCH to {server}: speed just before {moving:.2f}, the car stopped at {c['x']:.1f} {c['z']:.1f}, {math.hypot(c['x'] - X - 2, c['z'] - Z):.1f} blocks from where it started")
        assert c["state"] == "PLACED" and c["live"] and c["owner"] == B, c
        assert [x["id"] for x in garage(q)["cars"]] == [cid], "once in the registry"
        assert con.player(B)["vehicle"] is None, f"B rides nothing on {server}"
        gs = con.test("state", "garage")
        assert gs["on"] is False and gs["cars"] == [], gs
    finally:
        ctx.close()
    q.forget(B)                                              # (its page was kicked: a fresh one)
    q.player(B)
    st = q.con.player(B)
    assert st["vehicle"] is None, f"back on the smp B is not put back into a seat: {st}"
    assert all(r == "" for r in car(q, cid)["riders"])
    below = q.con.block(math.floor(st["x"]), math.floor(st["y"] - 0.01), math.floor(st["z"]))["type"]
    assert abs(st["y"] - GROUND) <= 1.01 and not below.endswith("air"), f"B stands on the ground: {st}, on {below}"
    c2 = car(q, cid)
    assert c2["state"] == "PLACED" and c2["live"] and math.hypot(c2["x"] - c["x"], c2["z"] - c["z"]) < 0.5, "the car is where it stopped"


# ---------------------------------------------------------------------------------------------- discovery: each hint once

def fresh(q, *who):
    """Forget these players' hints (smppolish test hints): the next trigger is their first."""
    for n in who:
        q.con.test("hints", n)
        q.con.test("state", "card", n, "known")         # (the hints are new again, not the how-it-works cards)


def hints(q, mark, who, hint):
    return msgs(q, mark, who, "hint-" + hint)


def first(q, mark, who, hint, timeout=20):
    """Once, with its own text. (Hints share the action bar, 3 s each, and `test hints` lets the ones that would take turns come too: four can
    be in line before this one, and the gearbox's starts 5 s into the drive.) On whichever channel the Hints class picks (the action bar, or chat for a hint wider
    than the action bar: the owner's decision, on `integrate`)."""
    got = wait(lambda: hints(q, mark, who, hint), f"hint-{hint} for {who}", timeout)
    assert len(got) == 1 and got[0]["channel"] in ("ACTIONBAR", "CHAT"), got
    mm = re.sub(r"</?(?:glow|text|iron)>", "", CONFIG["messages"]["hint-" + hint])
    if "<" not in mm:                                        # (a hint with a placeholder, <owner>: not compared)
        plain = got[0]["plain"]
        if got[0]["channel"] == "CHAT":                       # (chat lines carry the [SMP] tag: qol_fixtures checks it)
            plain = plain.removeprefix("[SMP] ")
        assert plain.split() == mm.split(), (got[0]["plain"], mm)
    return got[0]


def in_line(q, mark, who, hint, after):
    """The long wait in first() must not hide a hint that is simply late: by the server's own clock it came `after`
    seconds after `who` last took the wheel, and only the hints shown just before it (3 s each) made it later."""
    at = lambda l: sum(int(n) * k for n, k in zip(re.search(r"\[(\d\d):(\d\d):(\d\d)", l).groups(), (3600, 60, 1)))
    lines = q.con.proc.lines[mark:]
    end = next(i for i, l in enumerate(lines) if "SMPMSG" in l and f'"to":"{who}"' in l and f'"key":"hint-{hint}"' in l)
    seat = max(at(l) for l in lines[:end] if "SMPCAR" in l and '"event":"seat"' in l and '"seat":0' in l
               and f'"player":"{who}"' in l and '"in":true' in l)
    due = seat + after
    line = [l for l in lines[:end] if "SMPMSG" in l and f'"to":"{who}"' in l and '"key":"hint-' in l
            and '"ACTIONBAR"' in l and at(l) > due - 3]
    late = at(lines[end]) - due
    print(f"hint-{hint}: {late} s after it was due, {len(line)} hints in line before it")
    assert -1 <= late <= 3 * len(line) + 1, (late, line)


def never_again(q, mark, who, hint, seconds=1.0):
    n = watch(q, seconds, lambda: len(hints(q, mark, who, hint)), f"hint-{hint} for {who} after repeating its trigger")
    assert n == 1


def test_hint_cars_on_the_first_iron_block_once(cars):
    q = cars
    fresh(q, A)
    mark = q.con.mark
    for n in (1, 2):
        q.con.run(f'execute at {A} run summon item ~ ~ ~ {{Item:{{id:"minecraft:iron_block",count:1}},PickupDelay:0s}}')
        wait(lambda: amount(q, A, "iron_block") == n, f"A picked up iron block {n}")
        first(q, mark, A, "cars")
    never_again(q, mark, A, "cars")


def test_hint_car_workshop_on_placing_it_once(cars):
    q = cars
    fresh(q, A)
    mark = q.con.mark
    p = q.player(A)
    for i in (0, 1):
        q.con.run(f"clear {A}")
        q.con.test("state", "car-workshop-item", A)
        slot = wait(lambda: next(iter(q.con.inv(A)["slots"]), None), "the workshop item")
        if slot != "0":
            q.con.run(f"item replace entity {A} hotbar.0 from entity {A} container.{slot}")
            q.con.run(f"item replace entity {A} container.{slot} with air")
        p.aim(X - 4, GROUND, Z + 3 * i, at=(X - 2, GROUND - 1, Z + 3 * i), dy=1.0)
        m2 = q.con.mark
        p.use()
        wait(lambda: events(q, m2, "workshop-placed"), f"workshop {i + 1} placed")
        p.close_any_screen()                                 # (a click held a moment longer opens the block it just placed, as vanilla does)
        first(q, mark, A, "car-workshop")
    never_again(q, mark, A, "car-workshop")


def test_hint_car_built_once(cars):
    q = cars
    fresh(q, A)
    mark = q.con.mark
    build(q)
    first(q, mark, A, "car-built")
    build(q)
    never_again(q, mark, A, "car-built", seconds=2.0)        # (it waits for a closed screen: checked every half second)


def test_car_card_on_parking_and_the_hint_on_walking_up_to_someone_elses(cars):
    """Parking your own car opens the how-it-works card once, which says how to get in; the hint is for everyone else."""
    q = cars
    fresh(q, A, C)
    q.con.test("state", "card", A, "new")
    mark = q.con.mark
    build(q)
    park(q)
    opened = lambda: [e["card"] for e in q.con.logs("SMPCARD", mark) if e["player"] == A and e["event"] == "open"]
    wait(lambda: opened() == ["car"], "the card after parking")
    p = q.player(A)
    p.g.wait_until(lambda: "Dialog" in p.g.screens[-1], "it being on A's screen", 8000)
    p.page.keyboard.press("Escape")
    wait(lambda: q.con.test("state", "card", A)["open"] == "", "closed")
    build(q)
    park(q, at=(X, Z + 10))
    watch(q, 3.0, lambda: len(opened()), "a second card")     # (also the "a car is near" check, every 2 s)
    assert opened() == ["car"] and hints(q, mark, A, "car-enter") == []
    c = car(q, garage(q)["cars"][0]["id"])
    for _ in (1, 2):                                         # C walks up to a parked car, away, and up to it again
        q.con.run(f"tp {C} {c['x']:.2f} {GROUND} {c['z'] - 4:.2f}")
        first(q, mark, C, "car-enter")
        watch(q, 3.0, lambda: len(hints(q, mark, C, "car-enter")), "hint-car-enter for C standing at the car")
        q.con.run(f"tp {C} {X - 30.5} {GROUND} {Z + 0.5}")
        wait(lambda: abs(q.con.player(C)["x"] - (X - 30.5)) < 1, "C away")
    assert len(hints(q, mark, C, "car-enter")) == 1


def test_hint_car_drive_on_the_first_click_into_a_seat_once(cars):
    q = cars
    cid = spawn(q)
    fresh(q, B)
    mark = q.con.mark
    for i in (1, 2):
        p = look_at_car(q, B, cid, side=1)
        p.use()
        wait(lambda: B in car(q, cid)["riders"], f"B sits in the car ({i})")
        first(q, mark, B, "car-drive")
        p.sneak(True)
        wait(lambda: B not in car(q, cid)["riders"], "B is out")
        p.sneak(False)
    never_again(q, mark, B, "car-drive")


def test_hint_car_keys_on_taking_the_wheel_once(cars):
    q = cars
    cid = spawn(q)
    fresh(q, A)
    mark = q.con.mark
    for _ in (1, 2):
        seat_in(q, A, cid, 0)
        first(q, mark, A, "car-keys")
        bot(q, A, "out")
        wait(lambda: car(q, cid)["riders"][0] == "", "out")
    never_again(q, mark, A, "car-keys")
    seat_in(q, B, cid, 1)                                    # a passenger is not told the driving keys
    assert hints(q, mark, B, "car-keys") == []


def test_hint_car_gearbox_on_the_next_drive_once(cars):
    """The first drive has the keys; the next one says that you can change gear yourself; then nothing more."""
    q = cars
    cid = spawn(q)
    fresh(q, A)
    mark = q.con.mark
    for i in (1, 2, 3):
        seat_in(q, A, cid, 0)
        if i == 1:
            first(q, mark, A, "car-keys")
            assert hints(q, mark, A, "car-gearbox") == [], "one hint a drive"
        else:
            first(q, mark, A, "car-gearbox")
            if i == 2:
                in_line(q, mark, A, "car-gearbox", after=5)
        bot(q, A, "out")
        wait(lambda: car(q, cid)["riders"][0] == "", "out")
    never_again(q, mark, A, "car-gearbox")


GREETING = "Controller connected."


def greeted(g, since):
    return [l for l in chat_lines(g, since) if GREETING in l]


def test_the_long_controller_greeting_waits_until_the_car_stands(cars):
    """Its four lines lay over the road (seen in a race). The first press of a pad in a moving car: nothing yet; it
    comes once, when the car has stood for a few seconds. (The race car's half is in test_race.py.)"""
    q = cars
    cid = spawn(q, at=(X - 30, Z))
    p = q.player(B)
    p.page.evaluate("() => localStorage.removeItem('smp.gamepad.greeted')")
    p.page.reload(wait_until="commit")                       # (greeted or not is asked once a page)
    p.page.wait_for_timeout(1000)
    p.g.wait_until(lambda: p.g.in_world, "B back in the world", 180000)
    seat_in(q, A, cid, 0)
    q.con.test("state", "garage-seat", B, cid, 1)            # (not CarBot: it would stand in for B's own client)
    inside = lambda: json.loads(p.g.js("() => window.__smpCar || '{}'"))
    p.g.wait_until(lambda: inside().get("car"), "B's own client is in the car", 10000)
    pad = Pad(p)
    p.g.js(STUB)
    n = len(p.g.console)
    try:
        bot(q, A, "drive", 0.4, 0, 0)
        p.g.wait_until(lambda: inside()["hud"]["speed"] > 10, "B sees the car moving", 10000)
        pad.tap(RS)
        t0 = time.time()
        while time.time() - t0 < 4:
            p.page.wait_for_timeout(200)
            assert inside()["hud"]["speed"] > 5, "still driving, or this proves nothing"
            assert greeted(p.g, n) == []
        p.screenshot("controller-greeting-driving")
        bot(q, A, "drive", 0, 0, 1)
        p.g.wait_until(lambda: inside()["hud"]["speed"] == 0, "the car stands", 10000)
        bot(q, A, "drive", 0, 0, 0)
        trail, t0 = [], time.time()
        while time.time() - t0 < 15 and not greeted(p.g, n):
            c = inside()
            trail.append((round(time.time() - t0, 1), c["hud"]["speed"], [k.get("speed") for k in c["cars"] if k["id"] == c["car"]]))
            p.page.wait_for_timeout(300)
        assert greeted(p.g, n), f"the greeting, once the car stands; km/h shown and the car's speed since: {trail}"
        p.screenshot("controller-greeting-standing")
        pad.tap(RS)
        p.page.wait_for_timeout(2000)
        assert len(greeted(p.g, n)) == 1
    finally:
        pad.neutral()
        p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")


def test_hint_car_fuel_when_the_tank_runs_low_once(cars):
    q = cars
    cid = spawn(q)
    seat_in(q, A, cid, 0)
    tank = car(q, cid)["fuel"]
    fresh(q, A)
    mark = q.con.mark
    for low in (0.15, 0.10):
        q.con.test("state", "garage-set", cid, "fuel", tank * low)
        wait(lambda: car(q, cid)["fuel"] < tank * 0.2, "the tank is low")
        first(q, mark, A, "car-fuel")
        never_again(q, mark, A, "car-fuel")
        q.con.test("state", "garage-set", cid, "fuel", tank)
        wait(lambda: car(q, cid)["fuel"] > tank * 0.5, "refilled")


def test_hint_car_tyres_when_one_wears_out_once(cars):
    q = cars
    cid = spawn(q)
    seat_in(q, A, cid, 0)
    fresh(q, A)
    mark = q.con.mark
    for worn in (0.7, 0.9):
        q.con.test("state", "garage-set", cid, "wear", worn)
        wait(lambda: max(car(q, cid)["wear"]) >= 0.6, "a worn tyre")
        first(q, mark, A, "car-tyres")
        never_again(q, mark, A, "car-tyres")
        q.con.test("state", "garage-set", cid, "wear", 0)
        wait(lambda: max(car(q, cid)["wear"]) < 0.1, "new tyres")


def test_hint_car_wrecked_for_everyone_in_it_once(range_):
    """The last bullet wrecks it: driver and passenger are told once; the driver getting into the wreck again is not."""
    q = range_
    cid = spawn(q)
    seat_in(q, A, cid, 0)
    seat_in(q, B, cid, 1)
    c = car(q, cid)
    q.con.test("state", "garage-set", cid, "health", 1)
    aim_exact(q, C, (c["x"], GROUND, c["z"] + 6.5), (c["x"], c["y"], c["z"]))
    arm(q, C)
    look(q, C, (c["x"], c["y"] - 0.3, c["z"]))               # the door, below the windows
    fresh(q, A, B)
    mark = q.con.mark
    forged_shot(q, C, 5001)
    wait(lambda: car(q, cid)["health"] == 0, f"wrecked: {gun_log(q, mark, C)}")
    first(q, mark, A, "car-wrecked")
    first(q, mark, B, "car-wrecked")
    bot(q, A, "out")
    wait(lambda: car(q, cid)["riders"][0] == "", "A out")
    seat_in(q, A, cid, 0)                                    # into the wreck again
    never_again(q, mark, A, "car-wrecked")
    never_again(q, mark, B, "car-wrecked", seconds=0.4)
    x0 = car(q, cid)["x"]
    bot(q, A, "drive", 1.0, 0)
    watch(q, 2.0, lambda: int(abs(car(q, cid)["x"] - x0) > 1.0), "a wreck drove", most=0)
    bot(q, A, "drive", 0, 0, 0)


def test_hint_car_not_yours_once_then_the_plain_line(cars):
    q = cars
    cid = spawn(q)
    fresh(q, B)
    mark = q.con.mark
    for i in (1, 2):
        m2 = q.con.mark
        p = look_at_car(q, B, cid, side=1, sneaking=True)
        p.sneak(True)
        p.use()
        p.sneak(False)
        wait(lambda: msgs(q, m2, B, "hint-car-not-yours" if i == 1 else "car-not-yours"), f"B told it isn't theirs ({i})")
    never_again(q, mark, B, "car-not-yours")
    assert car(q, cid)["state"] == "PLACED" and not held_car(q, B)


def test_hint_car_steep_on_stairs_too_steep_for_it_once(cars):
    """Owner decision 1: a road car stalls on a 45° stair flight; the driver reads "build hill roads from slabs" once,
    however long they keep the pedal down (the server looks every 1.5 s)."""
    q = cars
    sx = X + 12
    for i in range(8):                                       # 8 up, 9 wide
        q.scene.fill(sx + i, GROUND, Z - 4, sx + i, GROUND + i, Z + 4, "stone")
        q.con.run(f"fill {sx + i} {GROUND + i} {Z - 4} {sx + i} {GROUND + i} {Z + 4} stone_stairs[facing=east]")
    cid = spawn(q)
    seat_in(q, A, cid, 0)
    fresh(q, A)
    mark = q.con.mark
    bot(q, A, "drive", 1.0, 0)
    try:
        first(q, mark, A, "car-steep", timeout=25)
        c = car(q, cid)
        print(f"STEEP: stalled at x {c['x']:.1f} (the flight starts at {sx}), y {c['y']:.2f}, speed {c['speed']:.2f}")
        never_again(q, mark, A, "car-steep", seconds=5.0)    # three more looks of the server
        assert car(q, cid)["speed"] < 1.5, "still stuck on the stairs the whole time"
    finally:
        bot(q, A, "drive", 0, 0, 1)


def test_hint_car_steep_never_for_a_wall(cars):
    """The slab-road hint is for a climb the car can't make; a wall it drives into is no climb (supervisor 2026-12-22)."""
    q = cars
    wx = X + 12
    q.scene.fill(wx, GROUND, Z - 4, wx, GROUND + 4, Z + 4, "stone")
    cid = spawn(q)
    seat_in(q, A, cid, 0)
    fresh(q, A)
    mark = q.con.mark
    bot(q, A, "drive", 1.0, 0)
    try:
        wait(lambda: car(q, cid)["x"] > wx - 4 and car(q, cid)["speed"] < 1.0, "pressed against the wall", timeout=15)
        watch(q, 5.0, lambda: len(hints(q, mark, A, "car-steep")), "car-steep against a wall", most=0)
    finally:
        bot(q, A, "drive", 0, 0, 1)
        q.scene.fill(wx, GROUND, Z - 4, wx, GROUND + 4, Z + 4, "air")


def test_hint_back_out_of_a_wall_until_they_know_it(cars):
    """Nose at a wall, gas held: "hold S to back out" (the action bar, vanilla's name of the bound key), gone as soon as
    the car moves, at most every 10 s; whoever backed out unasked three times never reads it again."""
    q = cars
    wx = X + 12
    q.scene.fill(wx, GROUND, Z - 4, wx, GROUND + 4, Z + 4, "stone")
    cid = spawn(q)
    seat_in(q, A, cid, 0)
    fresh(q, A)
    mark = q.con.mark
    page = q.player(A).page
    bar = lambda: (json.loads(page.evaluate("() => window.__smpHud || '{}'")).get("overlay") or {})

    def to_the_wall():
        bot(q, A, "drive", 1.0, 0)
        wait(lambda: car(q, cid)["x"] > wx - 5 and car(q, cid)["speed"] < 0.4, "at the wall", timeout=20)

    def back():
        x = car(q, cid)["x"]
        bot(q, A, "drive", 0, 0, 1)
        wait(lambda: car(q, cid)["x"] < x - 1.5, "backing out", timeout=10)

    said = lambda: hints(q, mark, A, "car-wall")
    try:
        to_the_wall()
        wait(said, "the hint at the wall", timeout=6)
        shown = time.time()
        assert said()[0]["channel"] == "ACTIONBAR" and "to back out" in said()[0]["plain"], said()
        wait(lambda: bar().get("text") == "▚ hold S to back out", "drawn, with the key's own name", timeout=2)
        if os.environ.get("RACE_SHOTS"):
            page.screenshot(path=os.path.join(os.environ["RACE_SHOTS"], "hint-wall-smp.png"))
        back()
        tick = bar()["tick"]
        page.wait_for_timeout(600)
        assert bar()["text"] != "▚ hold S to back out" or bar()["tick"] <= tick + 6, f"gone with the car moving: {bar()}"
        to_the_wall()                                         # at once again: not a second time within 10 s
        while time.time() < shown + 9:
            assert len(said()) == 1, said()
            time.sleep(0.25)
        wait(lambda: len(said()) == 2, "still at the wall after 10 s: again", timeout=6)
        back()
        n = len(said())
        for i in range(3):                                    # out by themselves, before the hint is due
            to_the_wall()
            time.sleep(0.7)
            back()
        assert len(said()) == n, said()
        time.sleep(10)
        to_the_wall()
        watch(q, 5.0, lambda: len(said()) - n, "the hint for someone who knows", most=0)
    finally:
        bot(q, A, "drive", 0, 0, 0)
        q.scene.fill(wx, GROUND, Z - 4, wx, GROUND + 4, Z + 4, "air")


@pytest.mark.parametrize("mode,hint,says", [("pad", "car-wall-pad", "hold LT"), ("touch", "car-wall-touch", "hold the brake pedal")])
def test_the_back_out_hint_names_what_they_drive_with(cars, mode, hint, says):
    q = cars
    wx = X + 12
    q.scene.fill(wx, GROUND, Z - 4, wx, GROUND + 4, Z + 4, "stone")
    cid = spawn(q)
    seat_in(q, A, cid, 0)
    fresh(q, A)
    p = q.player(A).page
    # the page keeps saying what they use (its real detection: test_input_badges); the gateway hands it to the server
    p.evaluate("(m) => { window.__wallMode = setInterval(() => window.__smpInputUsed(m), 200); }", mode)
    try:
        time.sleep(12)                                        # the report's spacing and the way back (positions post)
        mark = q.con.mark
        bot(q, A, "drive", 1.0, 0)
        got = wait(lambda: hints(q, mark, A, hint), f"the hint for {mode}", timeout=20)
        assert says + " to back out" in got[0]["plain"], got
        assert not hints(q, mark, A, "car-wall"), "only their own"
    finally:
        p.evaluate("() => { clearInterval(window.__wallMode); window.__smpInputUsed('kbm'); }")
        bot(q, A, "drive", 0, 0, 0)
        q.scene.fill(wx, GROUND, Z - 4, wx, GROUND + 4, Z + 4, "air")


def test_no_back_out_hint_behind_a_parked_car(cars):
    q = cars
    cid = spawn(q)
    seat_in(q, A, cid, 0)
    fresh(q, A)
    mark = q.con.mark
    spawn(q, owner=B, at=(X + 9, Z))
    try:
        bot(q, A, "drive", 0.55, 0)                           # (they may push it: no wall in front either way)
        watch(q, 6.0, lambda: len(msgs(q, mark, A, "hint-car-wall")), "the wall hint at another car", most=0)
    finally:
        bot(q, A, "drive", 0, 0, 0)


def test_hint_car_overturned_on_clicking_a_car_on_its_roof_once(cars):
    q = cars
    cid = spawn(q)
    q.con.test("state", "garage-pose", cid, X + 10, GROUND + 1.2, Z, -90, 0, 180)
    c = settled(q, cid, "the car on its roof")
    wait(lambda: car(q, cid)["offWheels"], "off its wheels (still for a second)")
    fresh(q, C)
    mark = q.con.mark
    for i in (1, 2):
        m2 = q.con.mark
        p = aim_exact(q, C, (c["x"], GROUND, c["z"] + 2.5), (c["x"], c["y"], c["z"]))
        p.use()
        wait(lambda: [e for e in events(q, m2, "entity-click") if e["player"] == C and e["car"] >= 0], f"C's click {i} on the car arrived")
        first(q, mark, C, "car-overturned")
        p.close_any_screen()
        q.con.run(f"ride {C} dismount")
        wait(lambda: C not in car(q, cid)["riders"], "C is out of it")
    never_again(q, mark, C, "car-overturned")


def test_hint_car_trunk_seat_on_climbing_in_once(cars):
    q = cars
    cid = spawn(q)
    fresh(q, B)
    mark = q.con.mark
    for i in (1, 2):
        p = look_at_car(q, B, cid, back=True)
        p.open_screen(p.use)
        p.click(p.container_slot_xy(2, 9))
        wait(lambda: car(q, cid)["riders"][4] == B, f"B lies in the trunk ({i})")
        first(q, mark, B, "car-trunk-seat")
        p.sneak(True)
        wait(lambda: car(q, cid)["riders"][4] == "", "B is out")
        p.sneak(False)
    never_again(q, mark, B, "car-trunk-seat")


def test_hint_car_radio_for_a_passenger_who_sits_a_while_once(cars):
    """A passenger has nothing to do: after 5 s in a seat (not the hint that seated them) the car radio. Never the driver
    (who got the keys), never the trunk place."""
    q = cars
    cid = spawn(q)
    fresh(q, A, B)
    mark = q.con.mark
    for i in (1, 2):
        seat_in(q, B, cid, 1)
        if i == 1:
            watch(q, 3.5, lambda: len(hints(q, mark, B, "car-radio")), "the radio hint within the first moments", most=0)
            first(q, mark, B, "car-radio", timeout=6)
        else:
            time.sleep(6)
        bot(q, B, "out")
        wait(lambda: B not in car(q, cid)["riders"], f"B out ({i})")
    never_again(q, mark, B, "car-radio")
    seat_in(q, A, cid, 0)
    watch(q, 6.5, lambda: len(hints(q, mark, A, "car-radio")), "the radio hint for the driver", most=0)


def test_hint_car_pickup_then_car_trunk_on_getting_out_once(cars):
    """Getting out of your own car: how to pick it up; the next time out: the trunk. Someone else's car: the trunk only
    (only its owner can pick it up). Neither on a seat change."""
    q = cars
    cid = spawn(q, owner=A)
    fresh(q, A, B)
    mark = q.con.mark
    for i in (1, 2, 3):
        seat_in(q, A, cid, 0)
        bot(q, A, "out")
        wait(lambda: A not in car(q, cid)["riders"], f"A out ({i})")
        if i == 1:
            first(q, mark, A, "car-pickup")
            assert hints(q, mark, A, "car-trunk") == []
        if i == 2:
            first(q, mark, A, "car-trunk")
    never_again(q, mark, A, "car-pickup")
    never_again(q, mark, A, "car-trunk")
    seat_in(q, B, cid, 1)
    bot(q, B, "in", car(q, cid)["net"], 2)                  # a seat change: out of one seat and into another
    wait(lambda: car(q, cid)["riders"][2] == B, "B moved over")
    watch(q, 1.0, lambda: len(hints(q, mark, B, "car-trunk")), "the trunk hint on a seat change", most=0)
    bot(q, B, "out")
    wait(lambda: B not in car(q, cid)["riders"], "B out")
    first(q, mark, B, "car-trunk")
    assert hints(q, mark, B, "car-pickup") == [], "not B's car: they can't pick it up"


def test_hint_car_paint_at_the_workshop_once_you_have_a_car(cars):
    """The Paint tab: told when someone opens a workshop (on closing it: hints wait for the screen) and has a car to
    paint; nobody without a car."""
    q = cars
    fresh(q, A)
    q.con.test("reset", "garage")
    p = q.player(A)
    q.con.run(f"clear {A}")
    q.con.test("state", "car-workshop-item", A)
    slot = wait(lambda: next(iter(q.con.inv(A)["slots"]), None), "the workshop item")
    if slot != "0":
        q.con.run(f"item replace entity {A} hotbar.0 from entity {A} container.{slot}")
        q.con.run(f"item replace entity {A} container.{slot} with air")
    p.aim(X - 4, GROUND, Z, at=(X - 2, GROUND - 1, Z), dy=1.0)
    m2 = q.con.mark
    p.use()
    wait(lambda: events(q, m2, "workshop-placed"), "the workshop placed")
    p.close_any_screen()
    mark = q.con.mark
    p.aim(X - 4, GROUND, Z, at=(X - 2, GROUND, Z))
    p.open_screen(p.use)                                     # no car yet
    p.close_any_screen()
    watch(q, 2.0, lambda: len(hints(q, mark, A, "car-paint")), "the paint hint with no car", most=0)
    build(q)
    for _ in (1, 2):
        p.open_screen(p.use)
        p.close_any_screen()
        first(q, mark, A, "car-paint")
    never_again(q, mark, A, "car-paint", seconds=2.0)        # (it waits for a closed screen: checked every half second)


def test_hint_car_new_land_when_the_world_is_not_made_ahead_once(cars):
    """The chunk-ahead governor's hint. In the flat test world chunks are made faster than a car drives, so the
    governor may never engage here: then there is nothing to count (skipped, said so)."""
    q = cars
    cid = spawn(q, model="quad")
    seat_in(q, A, cid, 0)
    fresh(q, A)
    mark = q.con.mark
    q.con.test("state", "garage-unmade", X + 40)            # land from 40 blocks east counts as not made yet (a test hook:
    bot(q, A, "drive", 1.0, 0)                               # the flat world is made faster than any car drives) east, flat out
    try:
        deadline = time.time() + 12
        while time.time() < deadline and not hints(q, mark, A, "car-new-land"):
            time.sleep(0.2)
        c = car(q, cid)
        if not hints(q, mark, A, "car-new-land"):
            pytest.skip(f"the governor never engaged: after 12 s flat out the quad is at x {c['x']:.0f} (started at {X + 2}), "
                        f"speed {c['speed']:.1f}; the flat world's chunks 48 blocks ahead were always loaded (view distance 4)")
        first(q, mark, A, "car-new-land")
        never_again(q, mark, A, "car-new-land", seconds=5.0)
    finally:
        q.con.test("state", "garage-unmade", "off")
        bot(q, A, "drive", 0, 0, 1)
        wait(lambda: car(q, cid)["speed"] < 0.3, "stopped", timeout=20)
        bot(q, A, "out")
        q.con.run(f"tp {A} {X - 4.5} {GROUND} {Z + 0.5}")


# ---------------------------------------------------------------------------------------------- discovery: the texts

# what the client's keys are (docs/CARS-PLAN.md § Driving controls): the word after the key, as the texts put it
KEYS = {"horn": "H", "lights": "K", "car menu": "R"}
CAR_HINTS = {k: v for k, v in CONFIG["messages"].items() if (k == "hint-cars" or k.startswith("hint-car-")) and not k.endswith(("-touch", "-pad"))}   # (the keyboard's)
HELP_CARS = HELP["general-topics"]["Cars"]["fullText"].strip().split("\n")


def plain(mm):
    return re.sub(r"<[^>]+>", "", mm)


def wrong_keys(text):
    """Every place a text names a key for a car action, with a key other than the client's."""
    bad = []
    for action, key in KEYS.items():
        for m in re.finditer(rf"(\S+) {action}\b", text):
            if m.group(1) != key:
                bad.append(f"'{m.group(0)}' (the key is {key})")
    for m in re.finditer(r"(\S+) gets out", text):
        if m.group(1) != "Shift":
            bad.append(f"'{m.group(0)}' (the key is Left Shift)")
    for m in re.finditer(r"(\S+) (?:view|camera)\b", text):
        if m.group(1) != "F5":
            bad.append(f"'{m.group(0)}' (the key is F5)")
    for m in re.finditer(r"[^·;:]*\bto get in\b", text):
        if "right-click" not in m.group(0):
            bad.append(f"'{m.group(0).strip()}' (getting in is a right-click)")
    return bad


def test_every_car_hint_has_its_trigger_test_here():
    """A new hint in config.yml without a once-only test in this file fails here."""
    src = Path(__file__).read_text()
    tested = set(re.findall(r'"(cars|car-[a-z-]+)"', src))
    missing = sorted(k[len("hint-"):] for k in CAR_HINTS if k[len("hint-"):] not in tested)
    assert not missing, f"car hints without a test: {missing}"


def test_no_car_hint_names_a_wrong_key():
    bad = {k: wrong_keys(plain(v)) for k, v in CAR_HINTS.items()}
    bad = {k: v for k, v in bad.items() if v}
    assert not bad, f"hints naming a wrong key: {bad}"
    keys = plain(CAR_HINTS["hint-car-keys"])
    for needle in ("W/S drive", "R car menu", "Shift gets out"):          # (H, K and F5: the card and /help driving)
        assert needle in keys, f"hint-car-keys names '{needle}': {keys}"
    # the get-in wording (supervisor ruling 2026-12-22: a click drives unless it is on a door)
    assert "right-click a car to drive it" in plain(CAR_HINTS["hint-car-enter"])
    assert "click a door to take that seat" in plain(CAR_HINTS["hint-car-enter"])


def test_help_cars_names_every_key_the_client_uses(cars):
    """/help cars and /help driving (linked from it) as a player gets them (the server's help.yml through our
    HelpCommand): each at most 9 lines, no wrong key, and every car key is on one of them: R car menu, H horn, K lights,
    F5 view, Shift gets out, and how to get in (right-click a car to drive it; click a door to take that seat: the
    supervisor's wording of 2026-12-22). The page was split into cars / driving / upkeep for main's closed-chat rule."""
    q = cars
    p = q.player(A)
    pages = {}
    for page in ("cars", "driving"):
        mark = q.con.mark
        p.chat(f"/help {page}")
        wait(lambda: [l for l in q.con.logs("SMPHELP", mark) if l["key"] == "help-topic-line"], f"the {page} page")
        time.sleep(0.5)
        pages[page] = [l["plain"].lstrip("· ") for l in q.con.logs("SMPHELP", mark) if l["key"] == "help-topic-line"]
        print(f"HELP {page.upper()}:\n" + "\n".join(pages[page]))
        assert len(pages[page]) <= 9, f"/help {page} fits the closed chat (9 lines): {len(pages[page])}"
    assert any(l.startswith("/help driving") for l in pages["cars"]), "/help cars links /help driving"
    text = "\n".join(pages["cars"] + pages["driving"])
    assert wrong_keys(text) == [], wrong_keys(text)
    missing = [what for what, rx in (("R car menu", r"\bR car menu"), ("H horn", r"\bH horn"), ("K lights", r"\bK lights"),
                                     ("F5 view", r"\bF5\b"), ("Shift gets out", r"Shift gets out"),
                                     ("right-click a car to drive it", r"right-click a car to drive it"),
                                     ("click a door to take that seat", r"click a door to take that seat"))
               if not re.search(rx, text)]
    assert not missing, f"/help cars + driving don't name: {missing}"
