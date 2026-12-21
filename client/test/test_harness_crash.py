"""The harness says when a browser tab died (conftest.CRASHES): a dead tab is a player who silently left, and the tests
after it used to fail with "no such player" / KeyError and no hint why (the 12-21 smoke run: the kernel's OOM killer)."""
import time

import pytest

import conftest
from conftest import Game

pytest_plugins = ["pytester"]


def test_a_tab_that_dies_is_recorded(browser, server):
    ctx = browser.new_context()
    n = len(conftest.CRASHES)
    try:
        g = Game(ctx.new_page(), server)
        g.page.goto(server + "/favicon.png")     # any file of the site: no game boot needed
        with pytest.raises(Exception):
            g.page.goto("chrome://crash")
        for _ in range(50):
            if g.crashed:
                break
            ctx.cookies()                        # a round trip: playwright delivers the crash event during API calls
            time.sleep(0.1)
        assert g.crashed and len(conftest.CRASHES) == n + 1, conftest.CRASHES
        assert "favicon.png" in conftest.CRASHES[-1][1] or "chrome" in conftest.CRASHES[-1][1], conftest.CRASHES[-1]
    finally:
        del conftest.CRASHES[n:]                 # this crash was on purpose: later failures aren't blamed on it
        ctx.close()


def test_a_failure_after_a_dead_tab_says_so(pytester):
    pytester.makeconftest("""
import sys
sys.path.insert(0, %r)
from conftest import pytest_runtest_makereport, CRASHES  # noqa: F401
""" % str(conftest.HERE))
    pytester.makepyfile("""
import time, conftest
def test_victim():
    conftest.CRASHES.append((time.time(), "http://x/fps/", "0.3 GB available"))
    assert {}["smpsniper"]
""")
    out = pytester.runpytest_subprocess("-p", "no:cacheprovider")
    out.stdout.fnmatch_lines(["*BROWSER TAB CRASHED in this run*", "*http://x/fps/*0.3 GB available*"])
