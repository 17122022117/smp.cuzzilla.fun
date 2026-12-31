"""The counter store and Airtime on a real server (docs/COUNTERS.md, docs/AIRTIME.md): what a stop and a kill -9 leave behind, a broken file, and
that nothing at all happens while counting is off. The rules themselves: CounterBookTest, FairRulesTest, CounterStoreTest, AirQueueTest.
"""
import re
import time

import pytest
import yaml

from stack import STACK

from .test_friends import Net, wait
from .test_bases import A, B

DIR = STACK / "paper" / "plugins" / "SmpPolish" / "counters"
TROUBLE = re.compile(r"smp-polish.*(Exception|Error)|\bat fun\.cuzzilla\.smp\.polish\.(Counter|core\.Counter|Air|core\.Air|Fair|core\.Fair|core\.Days)|Could not pass event|"
                     r"generated an exception|counters.*(could not|isn't)", re.I)


@pytest.fixture
def one(qol):
    """A on a raw client, in again after every restart."""
    qol.park_all()
    n = {}

    def back():
        if n:
            n[A].c.close()
            time.sleep(1.5)
        n[A] = Net(qol, A)
        return n[A]
    back()
    yield back
    n[A].c.close()
    time.sleep(1)


def numbers(qol, who=A):
    s = qol.con.test("state", "counters", who)
    return s["on"], {l.split()[0]: [int(v) for v in l.split()[1:]] for l in s["numbers"]}


def add(qol, key, n):
    assert qol.con.test("state", "counters-add", A, key, n)["ok"]


def clean_log():
    bad = [l for l in (STACK / "paper.log").read_text(errors="replace").splitlines() if TROUBLE.search(l)]
    assert not bad, bad[:5]


def test_a_count_outlives_quitting_and_a_stop(qol, one):
    on, before = numbers(qol)
    assert on
    n0 = before.get("test.stop", [0])[0]
    add(qol, "test.stop", 5)
    add(qol, "test.stop", 2)
    assert numbers(qol)[1]["test.stop"][0] == n0 + 7
    clean_log()
    qol.restart_server()
    assert numbers(qol)[1]["test.stop"][0] == n0 + 7, "without the player being back"
    one()
    assert numbers(qol)[1]["test.stop"][0] == n0 + 7
    clean_log()


def test_kill_9_costs_at_most_the_last_30_seconds(qol, one):
    n0 = numbers(qol)[1].get("test.kill", [0])[0]
    add(qol, "test.kill", 100)
    f = lambda: "".join(p.read_text() for p in DIR.glob("*.yml"))
    wait(lambda: f"test.kill {n0 + 100} " in f(), "written by itself", 40)
    add(qol, "test.kill", 1)
    qol.restart_server(hard=True)
    one()
    got = numbers(qol)[1]["test.kill"][0]
    assert got in (n0 + 100, n0 + 101), got
    clean_log()


def test_a_broken_file_is_left_alone(qol, one):
    add(qol, "test.broken", 3)
    qol.con.run(f"kick {A}")                      # (quitting writes the book)
    time.sleep(2)
    mine = next(p for p in DIR.glob("*.yml") if "test.broken" in p.read_text())
    good, torn = mine.read_text(), "format: 1\nname: x\nnumbers: [\"test.broken th"
    qol.restart_server(between=lambda paper: mine.write_text(torn))
    try:
        one()
        assert numbers(qol)[1] == {}
        qol.con.test("state", "counters-add", A, "test.broken", 1)
        qol.restart_server()
        assert mine.read_text() == torn, "never written over"
    finally:
        qol.restart_server(between=lambda paper: mine.write_text(good))
    one()
    assert numbers(qol)[1]["test.broken"][0] >= 3, "put right by hand: everything is back"


def test_off_means_nothing_happens(qol, one):
    key = f"test.off{int(time.time())}"                           # (new in this run: exactly 4)
    add(qol, key, 4)
    priv, was = qol.stack.private, qol.stack.private.read_text()
    cfg = yaml.safe_load(was) or {}
    cfg.setdefault("engage", {}).setdefault("counters", {})["enabled"] = False
    priv.write_text(yaml.safe_dump(cfg, sort_keys=False, allow_unicode=True))
    try:
        qol.restart_server()
        files = {p.name: p.read_bytes() for p in DIR.iterdir()}
        assert any(f"{key} 4".encode() in b for b in files.values())
        one()
        assert numbers(qol) == (False, {})
        qol.con.test("state", "counters-add", A, key, 9)
        one()                                                      # (out and in: quitting writes nothing either)
        qol.restart_server()
        assert {p.name: p.read_bytes() for p in DIR.iterdir()} == files, "not one byte"
        clean_log()
    finally:
        priv.write_text(was)
        qol.restart_server()
    one()
    assert numbers(qol)[1][key][0] == 4, "on again: everything still there"


def test_news_takes_turns(qol, one):
    a = one()
    b = Net(qol, B)
    try:
        t = time.time()
        for i in range(3):
            qol.con.test("state", "airtime-news", f"kind{i}", f"newsline{i}")
        heard = lambda c: [(e[0], i) for e in c.c.since(t, "chat") for i in range(3) if f"newsline{i}".encode() in e[2]]
        wait(lambda: len(heard(a)) == 3 and len(heard(b)) == 3, "all three, for both", 40)
        for c in (a, b):
            h = heard(c)
            assert [i for _, i in h] == [0, 1, 2]
            assert all(y[0] - x[0] > 7 for x, y in zip(h, h[1:])), h
    finally:
        b.c.close()


def test_what_a_count_costs(qol, one):
    ns = sorted(qol.con.test("state", "counters-cost")["ns"] for _ in range(5))
    print("ns per count", ns)
    assert ns[2] < 20_000
