"""What nothing in the world leads to is said once, when there is a reason (smp-polish Nudges), and three things that used
to fail without a word say why: a lone elevator, R with nothing left to load, a glider somebody was given."""
import time

import pytest

from qol_fixtures import GROUND

from .test_shops import wait

X, Z = 60, 44                                             # near spawn: the map's hint is about being far from it
A = "smptester"


@pytest.fixture
def me(qol):
    p = qol.player(A)
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=6)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.con.run(f"tp {A} {X}.5 {GROUND} {Z}.5")
    qol.con.test("clock", 30)
    qol.con.test("hints", A)
    time.sleep(0.5)
    yield p
    qol.con.test("reset", "elevators")
    qol.con.test("state", "nudges", A, 0)


def told(qol, mark):
    return [m["key"] for m in qol.con.logs("SMPMSG", mark) if m.get("to") == A]


def test_far_from_spawn_the_map_and_never_again(qol, me):
    mark = qol.con.mark
    assert "map" not in qol.con.test("state", "nudges", A, 0)["met"]
    assert "hint-map" not in told(qol, mark)
    qol.scene.clear_area(300, 0, r=4)
    qol.con.run(f"tp {A} 300.5 {GROUND} 0.5")
    time.sleep(0.5)
    qol.con.test("state", "nudges", A)
    wait(lambda: "hint-map" in told(qol, mark), "the map's hint")
    me.screenshot("nudge-map")
    qol.con.test("state", "nudges", A)
    time.sleep(1)
    assert told(qol, mark).count("hint-map") == 1


def test_the_quiet_ones_come_with_playing_time_one_a_round(qol, me):
    mark = qol.con.mark
    met = qol.con.test("state", "nudges", A, 49)["met"]
    assert not {"zoom", "flair", "skins"} & set(met), met
    met = qol.con.test("state", "nudges", A, 75)["met"]
    assert {"zoom", "flair", "skins"} <= set(met), met
    for _ in range(8):                                     # (each waits for the one before it to be read)
        qol.con.test("state", "nudges", A)
        time.sleep(1.5)
    keys = told(qol, mark)
    assert all(keys.count(k) == 1 for k in ("hint-zoom", "hint-flair", "hint-skins")), keys


def test_in_turn_only_one_of_them_in_eight_minutes(qol, me):
    qol.con.test("hints-spaced", A)                # as for everyone: the hints take turns
    me.walk("w", 200)                              # (a test before may have jumped the clock: who is away gets no hints at all)
    # one from the test before may still wait for the action bar (3 s each): not this test's
    end = time.time() + 20
    while True:
        mark = qol.con.mark
        time.sleep(4)
        if not told(qol, mark):
            break
        assert time.time() < end, f"hints without end: {told(qol, mark)}"
    qol.con.test("state", "nudges", A, 75)
    time.sleep(1)
    assert told(qol, mark) == [], "nothing in the first minutes after joining"
    assert not qol.con.test("state", "afk")[A], "away: this run says nothing about the turns"


def test_a_lone_elevator_says_so_three_times_at_most(qol, me):
    qol.con.test("reset", "elevators")
    qol.con.test("state", "elevator-at", X, GROUND, Z, A)
    qol.con.run(f"tp {A} {X}.5 {GROUND + 1} {Z}.5")
    time.sleep(0.6)
    mark = qol.con.mark
    me.grab()
    me.jump(2)
    assert told(qol, mark).count("elevator-alone") == 1, told(qol, mark)
    me.screenshot("elevator-alone")
    for _ in range(4):
        qol.con.clock(11)
        me.jump()
    assert told(qol, mark).count("elevator-alone") == 3, told(qol, mark)


def test_reloading_with_nothing_left_says_what_is_missing(qol, me):
    assert qol.con.test("state", "gun-give", f"{A} glock_17").get("given")
    me.key("1")
    time.sleep(1.5)
    qol.con.test("state", "gun-mag", f"{A} 0")
    time.sleep(0.5)
    mark = qol.con.mark
    me.grab()
    me.attack_hold(200)                                    # an empty gun: looked at in the picture
    me.screenshot("empty-gun-fired")
    me.key("r")
    wait(lambda: "gun-no-ammo" in told(qol, mark), "what is missing")
    me.screenshot("empty-gun-reload")
    text = [m["plain"] for m in qol.con.logs("SMPMSG", mark) if m["key"] == "gun-no-ammo"][0]
    assert "gunpowder" in text and "<" not in text, text


def test_a_glider_from_a_friend_explains_itself_in_the_hand(qol, me):
    mark = qol.con.mark
    qol.con.test("state", "glider-item", A)
    qol.con.run(f"item replace entity {A} hotbar.3 from entity {A} weapon.offhand")
    qol.con.run(f"item replace entity {A} weapon.offhand with air")
    me.grab()
    me.key("4")
    wait(lambda: "hint-glider" in told(qol, mark), "the glider's hint")
