"""Guns against a modified client (hard-test phase, skeptic "sx"): what the server does with smp:gun messages no honest
client sends. The harness has no raw protocol client, so the bytes go in through the test hook `state gun-raw <player>
<hex>`, which calls the plugin's own message handler (Guns.onPluginMessageReceived) for that player on the real server:
handler-level, everything after Paper's packet decoding is real (the player, the world, the ray trace, the damage).
"""
import json
import math
import re
import struct
import time

import pytest

from qol_fixtures import GROUND, PLAYERS

A = PLAYERS[0][1]
X, Z = 820, 460
EYE = 1.62


def utf(s: str) -> bytes:
    b = s.encode()
    return struct.pack(">H", len(b)) + b


def shoot(seq, gun, ex, ey, ez, yaw=0.0, pitch=0.0, aiming=1, seed=0) -> bytes:
    return b"\x01" + struct.pack(">i", seq) + utf(gun) + struct.pack(">dddffbi", ex, ey, ez, yaw, pitch, aiming, seed)


def raw(qol, data: bytes, times=1) -> dict:
    return qol.con.test("state", "gun-raw", f"{A} {data.hex()} {times}" if data else A)


def gun_log(qol, mark, event=None):
    return [l for l in qol.con.logs("SMPGUN", mark) if l.get("player") == A and (event is None or l.get("event") == event)]


def mag(qol) -> int:
    held = qol.con.inv(A)["slots"]["0"]
    return int(re.search(r'gun-mag"?\s*:\s*(\d+)', str(held["components"])).group(1))


@pytest.fixture
def range_(qol):
    """A stands at (X.5, Z.69) facing +z (yaw 0), a husk that can't move 3 blocks ahead at eye height."""
    p = qol.player(A)
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=10)
    qol.scene.clear_inv(A)
    qol.con.run("kill @e[type=husk]")
    qol.con.run(f"gamemode survival {A}")
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.69} 0 0")
    time.sleep(0.8)
    yield p
    qol.con.run("kill @e[type=husk,tag=sx]")
    qol.scene.clear_area(X, Z, r=10)
    qol.scene.clear_inv(A)


def give(qol, gun):
    qol.scene.clear_inv(A)
    qol.con.run(f"item replace entity {A} hotbar.8 with stone")       # (so the held slot 0 takes the gun)
    assert qol.con.test("state", "gun-give", f"{A} {gun}")["given"]
    time.sleep(0.4)
    assert qol.con.inv(A)["held"] == 0 and "0" in qol.con.inv(A)["slots"], qol.con.inv(A)


def husk(qol):
    qol.con.run("kill @e[type=husk,tag=sx]")
    qol.con.run(f'summon husk {X + 0.5} {GROUND} {Z + 3.5} {{NoAI:1b,Silent:1b,PersistenceRequired:1b,IsBaby:0b,Tags:["sx"],'
                f'Health:2000f,attributes:[{{id:"minecraft:max_health",base:2000}}]}}')
    time.sleep(0.5)


def test_a_claimed_eye_behind_a_wall_does_not_shoot_through_it(qol, range_):
    give(qol, "glock_17")
    husk(qol)
    ours = (X + 0.5, GROUND + EYE, Z + 0.69)
    # honest, open ground: a hit
    mark = qol.con.mark
    assert raw(qol, shoot(1, "glock_17", *ours))["thrown"] == ""
    assert gun_log(qol, mark, "hit"), f"an honest shot at the husk: {gun_log(qol, mark)}"
    # a wall between them, one block thick: an honest shot stops at it
    qol.scene.fill(X - 1, GROUND, Z + 1, X + 1, GROUND + 2, Z + 1, "stone")
    time.sleep(0.4)
    mark = qol.con.mark
    raw(qol, shoot(2, "glock_17", *ours))
    assert gun_log(qol, mark, "miss") and not gun_log(qol, mark, "hit"), gun_log(qol, mark)
    # the modified client: "my eye is 1.45 blocks further on" (within guns.eye-tolerance 1.5), which is past the wall
    time.sleep(0.3)
    mark = qol.con.mark
    raw(qol, shoot(3, "glock_17", ours[0], ours[1], ours[2] + 1.45))
    got = gun_log(qol, mark)
    assert not [l for l in got if l["event"] == "refused"], f"(within the tolerance, so not refused: {got})"
    assert not [l for l in got if l["event"] == "hit"], f"shot through a one-block wall: {got}"
    assert [l for l in got if l["event"] == "miss"], got
    # honest again, an eye the server is a moment behind on (crouching: 0.35 lower, nothing in between): still a shot
    time.sleep(0.3)
    mark = qol.con.mark
    raw(qol, shoot(4, "glock_17", ours[0], ours[1] - 0.35, ours[2]))
    assert gun_log(qol, mark, "miss") and not gun_log(qol, mark, "eye-behind-a-block"), gun_log(qol, mark)


def test_two_sniper_shots_in_one_tick_fire_once(qol, range_):
    give(qol, "ai_awp")
    time.sleep(2.0)                                   # a pause: the old bucket banked a second shot in it
    ours = (X + 0.5, GROUND + EYE, Z + 0.69)
    before = mag(qol)
    mark = qol.con.mark
    r = raw(qol, shoot(10, "ai_awp", *ours), times=3)
    assert r["thrown"] == ""
    fired = len(gun_log(qol, mark, "miss")) + len({l["seq"] for l in gun_log(qol, mark, "hit")})
    refused = [l["why"] for l in gun_log(qol, mark, "refused")]
    assert before - mag(qol) == 1 and refused == ["rate", "rate"], f"{before - mag(qol)} rounds left the rifle at once: {gun_log(qol, mark)}"
    assert fired <= 1


HOSTILE = {
    "empty": b"",
    "type only": b"\x01",
    "unknown type": b"\x7f\x00\x00",
    "negative type": b"\xff",
    "cut short": shoot(1, "glock_17", 0, 0, 0)[:11],
    "utf length past the end": b"\x01\x00\x00\x00\x01\xff\xff" + b"a" * 20,
    "bad utf": b"\x01\x00\x00\x00\x01\x00\x02\xc0\x00" + b"\x00" * 40,
    "a gun that doesn't exist": shoot(1, "nope", X + 0.5, GROUND + EYE, Z + 0.69),
    "a gun not in hand": shoot(1, "ai_awp", X + 0.5, GROUND + EYE, Z + 0.69),
    "an 8000 character gun name": shoot(1, "g" * 8000, X + 0.5, GROUND + EYE, Z + 0.69),
    "eye NaN": shoot(1, "glock_17", math.nan, math.nan, math.nan),
    "eye infinite": shoot(1, "glock_17", math.inf, GROUND + EYE, -math.inf),
    "eye far away": shoot(1, "glock_17", X + 3.5, GROUND + EYE, Z + 3.5),
    "eye huge": shoot(1, "glock_17", 3e7, 1e300, -3e7),
    "yaw NaN": shoot(1, "glock_17", X + 0.5, GROUND + EYE, Z + 0.69, yaw=math.nan),
    "pitch infinite": shoot(1, "glock_17", X + 0.5, GROUND + EYE, Z + 0.69, pitch=math.inf),
    "aim behind": shoot(1, "glock_17", X + 0.5, GROUND + EYE, Z + 0.69, yaw=180.0),
    "seq min": shoot(-2 ** 31, "glock_17", X + 0.5, GROUND + EYE, Z + 0.69, yaw=90.0, pitch=80),
    "reload a gun not in hand": b"\x02" + utf("ai_awp"),
    "reload nothing": b"\x02" + utf(""),
    "reload cut short": b"\x02\x00",
    "cut a reload that isn't running": b"\x03" + utf("glock_17"),
    "cut for a gun not in hand": b"\x03" + utf("m870"),
    "hello cut short": b"\x00\x00",
    "hello": b"\x00\x00\x00\x00\x01",
}


def test_hostile_and_malformed_messages_throw_nothing_and_hit_nothing(qol, range_):
    give(qol, "glock_17")
    husk(qol)
    before = mag(qol)
    mark = qol.con.mark
    for name, data in HOSTILE.items():
        r = raw(qol, data)
        assert r["ok"] and r["thrown"] == "", f"{name}: {r}"
    got = gun_log(qol, mark)
    assert not [l for l in got if l["event"] in ("hit", "miss", "blast")], f"a hostile message fired the gun: {got}"
    assert mag(qol) == before
    why = {l["why"] for l in got if l["event"] == "refused"}
    assert why == {"not-held", "eye", "aim"}, why
    errors = [l for l in qol.con.proc.lines[mark:] if "Exception" in l or "ERROR" in l or "SEVERE" in l]
    assert not errors, errors[:5]


def test_a_thousand_shots_in_one_tick_cost_almost_nothing(qol, range_):
    give(qol, "hk_mp5a5")
    husk(qol)
    ours = (X + 0.5, GROUND + EYE, Z + 0.69)
    before = mag(qol)
    mark = qol.con.mark
    r = raw(qol, shoot(5, "hk_mp5a5", *ours), times=1000)
    assert r["thrown"] == ""
    allowed = 2 + int(r["ms"] / 75) + 1               # guns.burst 2, and the MP5's own rate (75 ms) while the loop ran
    assert before - mag(qol) <= allowed, f"a flood fired {before - mag(qol)} rounds in {r['ms']:.0f} ms"
    assert len(gun_log(qol, mark, "refused")) >= 1000 - allowed
    assert r["ms"] < 500, f"1000 shoot messages took {r['ms']:.0f} ms of the main thread (test mode logs each one)"
    print(f"1000 shoot messages: {r['ms']:.1f} ms")
    time.sleep(1.0)
    assert qol.con.test("echo") is not None


def test_dead_reloading_and_empty_guns_dont_fire(qol, range_):
    give(qol, "glock_17")
    ours = (X + 0.5, GROUND + EYE, Z + 0.69)
    # reloading: fire a round off first so there is something to reload
    qol.con.run(f"item replace entity {A} hotbar.1 with stone")
    assert qol.con.test("state", "gun-give", f"{A} ammo pistol 20")["given"]
    raw(qol, shoot(1, "glock_17", *ours))
    time.sleep(0.3)
    mark = qol.con.mark
    raw(qol, b"\x02" + utf("glock_17"))
    raw(qol, shoot(2, "glock_17", *ours))
    assert [l["why"] for l in gun_log(qol, mark, "refused")] == ["reloading"], gun_log(qol, mark)
    time.sleep(3.5)
    # empty
    assert qol.con.test("state", "gun-mag", f"{A} 0")["ok"]
    mark = qol.con.mark
    raw(qol, shoot(3, "glock_17", *ours))
    assert [l["why"] for l in gun_log(qol, mark, "refused")] == ["empty"], gun_log(qol, mark)
    # a spectator (how the dead look to the gun code after a respawn screen) and a real corpse
    assert qol.con.test("state", "gun-mag", f"{A} 5")["ok"]
    qol.con.run(f"gamemode spectator {A}")
    time.sleep(0.3)
    mark = qol.con.mark
    raw(qol, shoot(4, "glock_17", *ours))
    assert [l["why"] for l in gun_log(qol, mark, "refused")] == ["dead"], gun_log(qol, mark)
    qol.con.run(f"gamemode survival {A}")


def test_a_reload_cut_after_the_gun_left_the_hand_in_the_same_tick_throws_nothing(qol, range_):
    """A pump shotgun's reload can be cut short by the trigger. Reload, move the gun out of the hand and cut, all in one
    tick (the reload is only noticed gone on the next): the cut read the magazine of an empty hand."""
    give(qol, "m870")
    assert qol.con.test("state", "gun-mag", f"{A} 2")["ok"]
    qol.con.run(f"item replace entity {A} hotbar.1 with stone")
    assert qol.con.test("state", "gun-give", f"{A} ammo shell 20")["given"]
    time.sleep(0.4)
    reload_, cut = (b"\x02" + utf("m870")).hex(), (b"\x03" + utf("m870")).hex()
    for attempt in range(8):                          # three console lines in one write: usually one tick
        mark = qol.con.mark
        qol.con.proc.p.stdin.write(f"smppolish test state sxr{attempt} gun-raw {A} {reload_}\n"
                                   f"item replace entity {A} weapon.mainhand with air\n"
                                   f"smppolish test state sxc{attempt} gun-raw {A} {cut}\n")
        qol.con.proc.p.stdin.flush()
        m = qol.con.run("list", expect=rf"SMPTEST sxc{attempt} (.*)$")
        second = json.loads(m.group(1))
        first = json.loads(next(re.search(rf"SMPTEST sxr{attempt} (.*)$", l).group(1) for l in qol.con.proc.lines[mark:]
                                if f"SMPTEST sxr{attempt} " in l))
        assert second["thrown"] == "", f"the cut threw: {second}"
        if first["tick"] == second["tick"] and gun_log(qol, mark, "reload"):
            return                                    # the three ran in one tick: this attempt was the real thing
        give(qol, "m870")
        assert qol.con.test("state", "gun-mag", f"{A} 2")["ok"]
        qol.con.run(f"item replace entity {A} hotbar.1 with stone")
        qol.con.test("state", "gun-give", f"{A} ammo shell 20")
        time.sleep(0.4)
    pytest.fail("never got the three steps into one tick")
