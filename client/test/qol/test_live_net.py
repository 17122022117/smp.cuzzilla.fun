"""Live player activity, the server's half (docs/DECISIONS.md § Live activity): who is sent what.

Raw protocol clients (mcclient, like test_friends.py): every claim here is about the bytes a player received. The hard rule:
somebody who isn't a friend is never sent an item, not even its id.
"""
import struct
import time

import pytest

from qol.test_friends import ACCEPT, END, Net, book, pairs, wait
from qol_fixtures import GROUND

X, Z = 1500, 300
A, B, C = "live_a", "live_b", "live_c"             # A is watched; B is a friend of A's, C isn't
LIVE, ACTIVITY = 12, 7
MODE, CURSOR, KEYS = range(3)
S_MENU, S_ITEMS, S_CURSOR, S_KEYS, S_FLY, S_WHO = range(6)
CHAT, CONTAINER, OWN, WRITING, NONE = 1, 2, 6, 9, 0
CHEST, INVENTORY = 2, 1
SECRETS = (b"diamond", b"emerald", b"stone", b"secret")


def live(p, op, body=b""):
    p.c.plugin("smp:qol", bytes([LIVE, op]) + body)


def busy(p, what):
    p.c.plugin("smp:qol", bytes([ACTIVITY, what]))


def cursor(p, x, y, ms=0, clicks=0, down=0):
    live(p, CURSOR, struct.pack(">hhhBB", x, y, ms, clicks, down))


def raw(p, since=0.0):
    """Every LIVE message this player was sent."""
    return [(t, d) for t, ch, d in list(p.c.payloads) if ch == "smp:qol" and t >= since and d[:1] == bytes([LIVE])]


def got(p, op, since=0.0):
    return [d[2:] for _, d in raw(p, since) if d[1] == op]


def look(d, i):
    n = struct.unpack(">H", d[i:i + 2])[0]
    key = d[i + 2:i + 2 + n].decode()
    i += 2 + n
    if not key:
        return ("", 0), i
    count, f = d[i], d[i + 1]
    i += 2
    if f & 2:
        i += 2 + struct.unpack(">H", d[i:i + 2])[0]
    i += (1 if f & 4 else 0) + (4 if f & 8 else 0)
    return (key, count), i


def shown(p, since=0.0):
    """The items on the floating menu as this player's client would have them: {slot: (key, count)}."""
    m = {}
    for _, d in raw(p, since):
        if d[1] == S_MENU and (d[6] == 0 or not d[8] & 1):
            m = {}
        if d[1] == S_ITEMS:
            i = 7
            for _ in range(d[6]):
                slot = d[i]
                it, i = look(d, i + 1)
                if it[0]:
                    m[slot] = it
                else:
                    m.pop(slot, None)
            assert i == len(d), "nothing after the last item"
    return m


def menu(p, since=0.0):
    """(kind, rows, flags) of the last MENU, or None."""
    m = got(p, S_MENU, since)
    return tuple(m[-1][4:7]) if m else None


def no_items(p, since=0.0):
    ms = raw(p, since)
    assert not [d for _, d in ms if d[1] in (S_ITEMS, S_FLY)], f"{p.name} was sent items"
    for _, d in ms:
        assert not any(s in d for s in SECRETS), (p.name, d)


@pytest.fixture(scope="module")
def nets(qol):
    qol.park_all()
    n = {name: Net(qol, name) for name in (A, B, C)}
    yield n
    for x in n.values():
        x.c.close()
    time.sleep(1)


@pytest.fixture
def three(qol, nets):
    con = qol.con
    for name, n in list(nets.items()):
        if n.c.closed:
            nets[name] = Net(qol, name)
    a, b, c = nets[A], nets[B], nets[C]
    con.test("reset", "friends")
    con.test("state", "qol-reset")
    qol.scene.clear_area(X, Z, r=10)
    qol.scene.fill(X - 10, GROUND - 1, Z - 10, X + 10, GROUND - 1, Z + 10, "bedrock")
    for i, name in enumerate((A, B, C)):
        if con.player(name).get("dead"):
            con.test("state", "respawn", name)
        con.run(f"gamemode survival {name}")
        con.run(f"effect clear {name}")
        qol.scene.clear_inv(name)
        con.run(f"execute in minecraft:overworld run tp {name} {X + 3 * i}.5 {GROUND} {Z}.5")
    qol.scene.set(X, GROUND, Z + 2, "chest")
    con.run(f"item replace block {X} {GROUND} {Z + 2} container.0 with diamond 5")
    con.run(f"item replace block {X} {GROUND} {Z + 2} container.13 with emerald 3")
    a.ask(B)
    wait(lambda: book(qol)["requests"], "asked")
    b.who(ACCEPT, A)
    wait(lambda: pairs(qol) == [[A, B]], "friends")
    for n in (a, b, c):
        busy(n, NONE)
        live(n, MODE, b"\0")
    time.sleep(1.0)
    yield a, b, c
    busy(a, NONE)
    time.sleep(0.3)


def open_chest(a):
    a.click_block(X, GROUND, Z + 2)
    time.sleep(0.25)
    busy(a, CONTAINER)


def test_a_friend_gets_the_real_contents_and_a_stranger_not_one_item(qol, three):
    a, b, c = three
    t = time.time()
    open_chest(a)
    wait(lambda: menu(b, t) and menu(c, t), "both see a menu")
    assert menu(b, t)[:2] == (CHEST, 3) and menu(c, t)[:2] == (CHEST, 3)
    wait(lambda: shown(b, t) == {0: ("diamond", 5), 13: ("emerald", 3)}, lambda: f"{shown(b, t)}")
    qol.con.run(f"item replace block {X} {GROUND} {Z + 2} container.1 with stone 64")          # live: only the change goes out
    wait(lambda: shown(b, t).get(1) == ("stone", 64), "a change while it is open")
    assert got(b, S_ITEMS, t)[-1][4] == 1, "one slot, not the chest again"
    cursor(a, 60, 40, 5, 1, 1)
    wait(lambda: [d for d in got(c, S_CURSOR, t) if struct.unpack(">hh", d[4:8]) == (60, 40) and d[10] == 1], "a stranger sees the hand and the click")
    time.sleep(1.2)
    assert not menu(c, t)[2] & 1
    no_items(c, t)
    busy(a, NONE)
    wait(lambda: menu(b, t)[0] == 0 and menu(c, t)[0] == 0, "closed for both")
    assert not got(a, S_MENU, 0), "never told about yourself"


def test_a_name_lore_or_book_text_never_leaves_the_server(qol, three):
    a, b, c = three
    qol.con.run(f"item replace block {X} {GROUND} {Z + 2} container.2 with "
                "written_book[written_book_content={title:\"secret\",author:\"secret\",pages:[\"secret\"]},custom_name=\"secret\",lore=[\"secret\"]]")
    qol.con.run(f"item replace block {X} {GROUND} {Z + 2} container.3 with bundle[bundle_contents=[{{id:\"emerald\",count:1}}],custom_name=\"secret\"]")
    qol.con.run(f"item replace block {X} {GROUND} {Z + 2} container.13 with air")
    t = time.time()
    open_chest(a)
    wait(lambda: {2, 3} <= set(shown(b, t)), lambda: f"{shown(b, t)}")
    assert shown(b, t)[2] == ("written_book", 1) and shown(b, t)[3] == ("bundle", 1)
    for _, d in raw(b, t):
        assert b"secret" not in d and b"emerald" not in d, d


def test_unfriending_stops_the_items_at_once(qol, three):
    a, b, c = three
    t = time.time()
    open_chest(a)
    wait(lambda: shown(b, t), "a friend's view")
    a.who(END, B)
    wait(lambda: menu(b, t)[2] & 1 == 0, "blanked")
    assert shown(b, t) == {}
    after = time.time()
    qol.con.run(f"item replace block {X} {GROUND} {Z + 2} container.4 with emerald 9")
    time.sleep(1.5)
    no_items(b, after)
    assert menu(b, after)[0] == CHEST, "the empty menu stays"


def test_what_moves_flies_and_what_a_hopper_takes_does_not(qol, three):
    a, b, c = three
    t = time.time()
    open_chest(a)
    wait(lambda: shown(b, t), "open")
    time.sleep(0.3)
    # one tick: out of the chest and into the hands, as a shift-click does it
    qol.con.test("state", "live-swap", A)
    wait(lambda: got(b, S_FLY, t), "it flies")
    f = got(b, S_FLY, t)[0]
    assert f[4] == 1, "to the player"
    x, y, z = struct.unpack(">ddd", f[5:29])
    assert abs(x - X - 0.5) < 0.01 and abs(z - Z - 2.5) < 0.01 and GROUND <= y <= GROUND + 1.2
    assert look(f, 29)[0] == ("diamond", 5)
    n = len(got(b, S_FLY, t))
    qol.con.run(f"item replace block {X} {GROUND} {Z + 2} container.13 with air")           # gone, but not to this player
    time.sleep(0.8)
    assert len(got(b, S_FLY, t)) == n
    no_items(c, t)


def test_nothing_out_of_range_or_of_an_unseen_player(qol, three):
    a, b, c = three
    con = qol.con
    con.run(f"tp {B} {X + 45}.5 {GROUND} {Z}.5")
    time.sleep(0.5)
    t = time.time()
    open_chest(a)
    wait(lambda: menu(c, t), "C is near")
    time.sleep(1.3)
    assert not raw(b, t), "out of range: nothing at all"
    con.run(f"tp {B} {X + 20}.5 {GROUND} {Z}.5")
    wait(lambda: menu(b, t), "walks up to a menu that is already open")
    time.sleep(0.6)
    no_items(b, t)                                                                          # 20 blocks: the panel, too far to read
    con.run(f"tp {B} {X + 4}.5 {GROUND} {Z}.5")
    wait(lambda: shown(b, t), "near enough")
    for hide, back in ((f"effect give {A} invisibility 60 0 true", f"effect clear {A}"), (f"gamemode spectator {A}", f"gamemode survival {A}")):
        con.run(hide)
        wait(lambda: menu(b)[0] == 0 and menu(c)[0] == 0, hide)
        m = time.time() + 0.2
        time.sleep(1.4)
        assert not [d for d in raw(b, m) + raw(c, m) if d[1][1] != S_WHO], hide
        con.run(back)
        time.sleep(0.4)


def test_death_world_change_and_leaving_end_it(qol, three, nets):
    a, b, c = three
    con = qol.con
    for end in (f"kill {A}", f"execute in minecraft:the_nether run tp {A} 0 100 0"):
        t = time.time()
        open_chest(a)
        wait(lambda: menu(b, t) and menu(b, t)[0] == CHEST, "open")
        con.run(end)
        wait(lambda: menu(b, t)[0] == 0 and menu(c, t)[0] == 0, end)
        busy(a, NONE)
        if con.player(A).get("dead"):
            con.test("state", "respawn", A)
        con.run(f"execute in minecraft:overworld run tp {A} {X}.5 {GROUND} {Z}.5")
        time.sleep(3.5)                                        # the server ignores a client's clicks until it has loaded the world (3 s)
    t = time.time()
    open_chest(a)
    wait(lambda: menu(b, t) and menu(b, t)[0] == CHEST, "open")
    a.c.close()
    wait(lambda: menu(b, t)[0] == 0, "gone with its player")
    assert A not in con.test("state", "live", B).get("viewers", {})


def test_keys_make_arms_and_a_name_but_only_in_a_text_field(qol, three):
    a, b, c = three
    t = time.time()
    live(a, KEYS, b"\3")                                       # no text field open: refused
    time.sleep(0.5)
    assert not got(b, S_KEYS, t) and not got(b, S_WHO, t)
    busy(a, CHAT)
    time.sleep(0.4)
    live(a, KEYS, b"\3")
    wait(lambda: got(b, S_KEYS, t), "the arms")
    assert got(b, S_KEYS, t)[-1][4:] == b"\3"
    wait(lambda: got(c, S_WHO, t) and A.encode() in got(c, S_WHO, t)[-1], "the name reaches everybody who gets the chat")
    wait(lambda: got(c, S_WHO, t)[-1] == b"\0", "three seconds without a key: gone", 6)
    live(a, KEYS, b"\3")
    wait(lambda: A.encode() in got(c, S_WHO, t)[-1], "again")
    m = time.time()
    live(a, KEYS, b"\0")                                       # became a command
    wait(lambda: got(c, S_WHO, m) and got(c, S_WHO, m)[-1] == b"\0", "gone at once", 1.0)
    busy(a, WRITING)
    time.sleep(0.4)
    m = time.time()
    live(a, KEYS, b"\2")
    wait(lambda: got(b, S_KEYS, m), "a sign moves the arms")
    time.sleep(0.6)
    assert all(d == b"\0" for d in got(c, S_WHO, m)), "a sign or book is not chat"


def test_off_and_read_send_nothing(qol, three):
    a, b, c = three
    for mode in (b"\1", b"\2"):
        live(a, MODE, b"\0")
        t = time.time()
        time.sleep(0.2)
        open_chest(a)
        wait(lambda: menu(b, t) and menu(b, t)[0] == CHEST, "on")
        live(a, MODE, mode)
        wait(lambda: menu(b, t)[0] == 0, "switched off")
        m = time.time() + 0.1
        cursor(a, 10, 10, 1, 1)
        busy(a, CHAT)
        time.sleep(0.4)
        live(a, KEYS, b"\5")
        time.sleep(1.3)
        assert not raw(b, m), raw(b, m)
        assert qol.con.test("state", "activity", A)["id"] == 0, "nor the icon"
        busy(a, NONE)
        time.sleep(0.4)
    live(a, MODE, b"\0")
    live(b, MODE, b"\2")                                       # B doesn't want to see it
    time.sleep(0.3)
    t = time.time()
    open_chest(a)
    wait(lambda: menu(c, t), "C does")
    time.sleep(1.2)
    assert not raw(b, t)


def test_whatever_a_modified_client_sends(qol, three):
    a, b, c = three
    con = qol.con
    t = time.time()
    open_chest(a)
    wait(lambda: menu(b, t), "open")
    before = con.test("state", "live", A)["cursor"]
    for hexes in ("0c", "0c00", "0c0003", "0c00ff", "0c0000ff", "0c01", "0c01000100", "0c01" + "7fff" * 3 + "0000", "0c01" + "8000" * 3 + "0000",
                  "0c01" + "0010" * 3 + "ff00", "0c01" + "0010" * 3 + "0002", "0c01" + "0010" * 3 + "000000", "0c02", "0c0229", "0c02ff", "0c020101",
                  "0c03", "0cff", "0c" + "00" * 40, "0c04" + "00" * 14):
        r = con.test("state", "qol-raw", A, hexes)
        assert r["thrown"] == "" and r["online"], hexes
    st = con.test("state", "live", A)
    assert st["mode"] == 0 and st["cursor"] == before, st
    con.test("state", "qol-reset")
    m = time.time()
    r = con.test("state", "qol-raw", A, "0c01" + "0010" * 3 + "0100", 3000)                 # a flood
    assert r["online"] and r["thrown"] == ""
    time.sleep(1)
    assert len(got(b, S_CURSOR, m)) <= 16, "what it costs others is capped here, not by the client"
    con.test("state", "qol-reset")


@pytest.mark.parametrize("who, friend, stranger", [("everyone", True, True), ("nobody", False, False), ("typo", False, False)])
def test_the_owners_one_switch_for_who_sees_items(qol, three, who, friend, stranger):
    a, b, c = three
    with qol.override({"qol4-client.live.items": who}):
        time.sleep(0.3)
        for n in (a, b, c):
            live(n, MODE, b"\0")
        t = time.time()
        open_chest(a)
        wait(lambda: menu(b, t) and menu(c, t), "open")
        time.sleep(0.6)
        assert bool(shown(b, t)) == friend and bool(shown(c, t)) == stranger
        busy(a, NONE)
        time.sleep(0.3)


@pytest.mark.parametrize("part, op", [("menu", S_MENU), ("typing-pose", S_KEYS), ("typing-names", S_WHO)])
def test_each_part_has_its_own_switch(qol, three, part, op):
    a, b, c = three
    with qol.override({f"qol4-client.live.{part}.enabled": False}):
        for n in (a, b, c):
            live(n, MODE, b"\0")
        time.sleep(0.5)
        t = time.time()
        open_chest(a)
        time.sleep(1.0)
        busy(a, CHAT)
        time.sleep(0.4)
        live(a, KEYS, b"\3")
        time.sleep(0.8)
        assert not got(b, op, t)
        assert [d for d in raw(b, t) if d[1][1] != op], "the others go on"


def test_the_sound_switch_travels_with_the_menu(qol, three):
    a, b, c = three
    for on in (True, False):
        with qol.override({"qol4-client.live.sounds.enabled": on}):
            for n in (a, b, c):
                live(n, MODE, b"\0")
            t = time.time()
            open_chest(a)
            wait(lambda: menu(b, t), "open")
            assert bool(menu(b, t)[2] & 4) == on
            busy(a, NONE)
            time.sleep(0.3)
