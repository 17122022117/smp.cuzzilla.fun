"""config.yml is parsed at startup and on a reload, never in between.

The file is 170 KB of YAML: one parse holds the server thread for 16 ms and more (a tick has 50). The test plot's timer
used to parse it every 5 s on every server without a test nether, and every command tree sent (a join) parsed it too.
That a reload still takes effect: here for the count, a public default and a private override; for the timer itself in
test_test_plot_world.py (a reload makes the world a plot, and its nether appears).
"""
import time

ME = "smptester"


def reads(con):
    return con.test("state", "config-reads")["reads"]


def switch(con, path):
    st = con.test("state", f"config-reads {path}")
    return st["public"], st["on"]


def test_no_timer_parses_the_config(qol):
    n = reads(qol.con)
    time.sleep(16)                                       # three rounds of the slowest suspect (100 ticks)
    assert reads(qol.con) - n == 0


def test_asking_whether_the_test_nether_is_on_does_not_parse_the_config(qol):
    """What the timer and the portal handlers ask (also when this stack has a test nether, whose timer then rests)."""
    n = reads(qol.con)
    qol.con.test("state", "test-nether")
    assert reads(qol.con) - n == 0


def test_sending_a_command_tree_does_not_parse_the_config(qol):
    qol.player(ME)
    n = reads(qol.con)
    tree = set(qol.con.test("tree", ME)["commands"])
    assert reads(qol.con) - n == 0
    assert "stats" in tree and not tree & {"tab", "papi", "lp"}, tree    # hide-commands still applies


def test_a_reload_reads_the_config_once_and_takes_effect(qol):
    assert switch(qol.con, "test-guard.animals") == (True, True)
    n = reads(qol.con)
    with qol.override({"test-guard.animals": False}):
        assert reads(qol.con) - n == 1
        assert switch(qol.con, "test-guard.animals") == (True, False)    # the private file wins, the default stays
    assert switch(qol.con, "test-guard.animals") == (True, True)
