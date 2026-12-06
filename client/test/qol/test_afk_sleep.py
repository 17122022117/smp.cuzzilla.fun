"""AFK detection + sleeping at a % of the non-AFK players. Three real browser players.

Exploit focus: passive movement (pistons, water) must not count as input, so an AFK player can't be kept "awake";
an AFK player can't block the night; the game rule the plugin sets is what vanilla actually uses (real beds).
"""
import re
import time

import pytest

from qol_fixtures import GROUND, Box

X, Z = 80, 0
NAMES = ("smptester", "smpalt", "smpthird")


@pytest.fixture
def three(qol):
    ps = [qol.player(n) for n in NAMES]
    for p in ps:
        p.sneak(False)
        qol.scene.clear_inv(p.name)
    return ps


def afk(qol):
    return qol.con.test("state", "afk")


def wait_afk(qol, expect: dict, timeout=6.0):
    deadline = time.time() + timeout
    while True:
        st = afk(qol)
        if all(st.get(k) == v for k, v in expect.items()):
            return st
        if time.time() > deadline:
            raise AssertionError(f"afk state {st} != {expect}")
        time.sleep(0.3)


def make_all_afk(qol):
    qol.con.clock(301)
    wait_afk(qol, {n: True for n in NAMES})


def wake(p):
    """A real input that doesn't move anything: switch hotbar slots (sneaking no longer counts: a macro can do it)."""
    p.key("3")
    p.key("1")


def papi_afk(qol, name):
    m = qol.con.run(f"papi parse {name} %smppolish_afk%", expect=r"INFO\]:\s?(.*)$")
    return m.group(1)


def test_idle_players_become_afk_and_the_tab_list_shows_it(qol, three):
    for p in three:
        wake(p)
    wait_afk(qol, {n: False for n in NAMES})
    assert "zzz" not in papi_afk(qol, "smpalt")
    make_all_afk(qol)
    assert "zzz" in papi_afk(qol, "smpalt")
    wake(three[0])
    wait_afk(qol, {"smptester": False, "smpalt": True, "smpthird": True})


@pytest.mark.parametrize("how", ["look", "chat", "hotbar", "inventory"])
def test_each_real_input_clears_afk(qol, three, how):
    p = three[1]
    make_all_afk(qol)
    if how == "look":
        p.grab()
        p.page.mouse.move(p._pos[0] + 60, p._pos[1] + 10)  # pointer lock: this turns the head
        p.page.mouse.move(*p._pos)
    elif how == "chat":
        p.chat("brb")
    elif how == "hotbar":
        p.key("3")
        p.key("1")
    elif how == "inventory":
        p.key("e")
        p.click(p.player_inv_slot_xy(20))
        p.click(p.player_inv_slot_xy(20))
        p.close_screen()
    wait_afk(qol, {"smpalt": False, "smpthird": True})


def test_sneaking_alone_is_not_input(qol, three):
    """Audit DUPE-13: a sneak (or autoclick) macro used to count as awake and raise the sleepers needed."""
    p = three[1]
    make_all_afk(qol)
    for _ in range(3):
        p.sneak(True)
        p.sneak(False)
    time.sleep(2)
    assert "zzz" in papi_afk(qol, "smpalt"), "sneaking woke an AFK player"


def test_being_pushed_is_not_input(qol, three):
    """A piston shoves an AFK player and water carries them: they stay AFK (an AFK pool can't fake activity)."""
    s = qol.scene
    s.clear_area(X, Z)
    p = three[2]
    s.tp(p.name, X + 0.5, GROUND, Z + 0.5)
    make_all_afk(qol)
    start = qol.con.player(p.name)
    s.set(X - 1, GROUND, Z, "piston[facing=east]")
    s.set(X - 2, GROUND, Z, "redstone_block")
    time.sleep(1.5)
    pushed = qol.con.player(p.name)
    assert pushed["x"] - start["x"] > 0.5, f"the piston didn't push: {start['x']} -> {pushed['x']}"
    s.set(X + 1, GROUND, Z + 1, "water")          # flowing water around the player
    time.sleep(2.5)
    assert afk(qol)[p.name] is True, "passive movement counted as input"


def gamerule_value(qol, world_hint=None):
    m = qol.con.run("gamerule players_sleeping_percentage", expect=r"players_sleeping_percentage.*?(\d+)\s*$")
    return int(m.group(1))


def test_the_game_rule_follows_the_awake_players(qol, three):
    for p in three:
        wake(p)
    time.sleep(1.5)
    st = qol.con.test("state", "sleep")["qolworld"]
    assert st["active"] == 3 and st["nonAfk"] == 3 and st["needed"] == 1, st
    assert gamerule_value(qol) == st["rule"]
    make_all_afk(qol)
    time.sleep(1.5)
    st = qol.con.test("state", "sleep")["qolworld"]
    assert st["nonAfk"] == 0 and st["needed"] == 1 and gamerule_value(qol) == st["rule"], st


# ---------------------------------------------------------------------------- real beds, real night skip
def set_percent(qol, pct):
    """Edit the test private config as YAML (merge, never append: a second `sleep:` block would silently replace the
    first one, e.g. a mutation run's `sleep.enabled: false`) and reload smp-polish."""
    import yaml
    priv = qol.stack.private
    cfg = yaml.safe_load(priv.read_text()) or {}
    sleep = cfg.setdefault("sleep", {})
    if pct is None:
        sleep.pop("percent", None)
        if not sleep:
            cfg.pop("sleep")
    else:
        sleep["percent"] = pct
    priv.write_text(yaml.safe_dump(cfg, sort_keys=False, allow_unicode=True))
    qol.con.run("smppolish reload", expect=r"reloaded")


def beds(qol):
    s = qol.scene
    s.clear_area(X, Z, r=10)
    for i in range(3):
        s.set(X + 3 * i, GROUND, Z + 3, "red_bed[facing=south,part=foot]")
        s.set(X + 3 * i, GROUND, Z + 4, "red_bed[facing=south,part=head]")


def sleep_in(qol, p, i):
    p.aim(X + 3 * i, GROUND, Z + 1, at=(X + 3 * i, GROUND, Z + 3), dy=0.3)
    p.use()


def daytime(qol):
    return qol.con.test("world", "qolworld")["time"]


def test_afk_players_cannot_block_the_night(qol, three):
    """100% of the awake: smpthird is AFK, so 2 of 2 awake players are enough (vanilla alone would need all 3)."""
    beds(qol)
    set_percent(qol, 100)
    try:
        make_all_afk(qol)
        wake(three[0])
        wake(three[1])
        wait_afk(qol, {"smptester": False, "smpalt": False, "smpthird": True})
        qol.con.run("gamerule advance_time true")
        qol.con.run("time set 14000")
        time.sleep(1.5)
        st = qol.con.test("state", "sleep")["qolworld"]
        assert st["needed"] == 2 and st["nonAfk"] == 2 and st["active"] == 3, st
        sleep_in(qol, three[0], 0)
        time.sleep(6)                       # well past vanilla's 100 ticks of sleep
        assert 13000 < daytime(qol) < 23000, "one of two awake sleepers skipped the night"
        sleep_in(qol, three[1], 1)
        deadline = time.time() + 15
        while not (daytime(qol) < 2000):
            assert time.time() < deadline, f"two of two awake sleepers didn't skip the night (time {daytime(qol)})"
            time.sleep(0.5)
    finally:
        qol.con.run("gamerule advance_time false")
        qol.con.run("time set 1000")
        set_percent(qol, None)


def test_sleep_hint_once_per_player_on_the_first_shared_night(qol, three):
    for p in three:
        qol.con.test("hints", p.name)
        wake(p)
    mark = qol.con.mark
    qol.con.run("time set 14000")
    time.sleep(3)
    qol.con.run("time set 1000")
    qol.con.run("time set 14000")
    time.sleep(3)
    qol.con.run("time set 1000")
    msgs = [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "hint-sleep"]
    assert sorted(m["to"] for m in msgs) == sorted(NAMES), msgs
    assert all("30%" in m["plain"] for m in msgs), msgs
    qol.brand.assert_ok(msgs)
