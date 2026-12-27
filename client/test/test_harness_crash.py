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


def test_a_failure_after_a_dead_tab_says_so(pytester, monkeypatch):
    monkeypatch.setenv("PYTHONPATH", str(conftest.HERE))     # the copied conftest imports workdir.py from here
    pytester.makeconftest((conftest.HERE / "conftest.py").read_text())    # the real hook, in a scratch run
    pytester.makepyfile("""
import time, conftest
def test_victim():
    conftest.CRASHES.append((time.time(), "http://x/fps/", "0.3 GB available"))
    assert {}["smpsniper"]
""")
    out = pytester.runpytest_subprocess("-p", "no:cacheprovider")
    out.stdout.fnmatch_lines(["*BROWSER TAB CRASHED in this run*", "*http://x/fps/*0.3 GB available*"])


def test_a_killed_test_run_takes_its_servers_with_it(tmp_path):
    """A pytest run that is killed (a timeout, the session ending) used to leave its Paper/Velocity servers running for
    good: on 12-22 two such stacks, 17 hours old, held 4.6 GB of swap, the swap was full and the kernel killed browser
    tabs of whatever test was running. Every server the harness starts now dies with the process that started it."""
    import os
    import signal
    import subprocess
    import sys
    script = tmp_path / "run.py"
    script.write_text(
        "import os, sys, time\n"
        f"sys.path.insert(0, {str(conftest.HERE)!r})\n"
        f"os.environ['SMP_STACK'] = {str(tmp_path / 'stack')!r}\n"
        "import stack\n"
        "stack.STACK.mkdir(exist_ok=True)\n"
        "p = stack.Proc('sleeper', ['sleep', '600'], '.')\n"
        "print(p.p.pid, flush=True)\n"
        "time.sleep(600)\n")
    run = subprocess.Popen([sys.executable, str(script)], stdout=subprocess.PIPE, text=True)
    child = int(run.stdout.readline())
    try:
        os.kill(child, 0)                                    # running
        run.send_signal(signal.SIGKILL)                      # no chance to clean up
        run.wait(10)
        deadline = time.time() + 10
        while time.time() < deadline:
            try:
                os.kill(child, 0)
            except ProcessLookupError:
                return
            # a zombie adopted by init counts as gone once reaped; give it a moment
            time.sleep(0.1)
        raise AssertionError("the server outlived the test run that started it")
    finally:
        try:
            os.kill(child, signal.SIGKILL)
        except ProcessLookupError:
            pass


def test_a_stopped_stack_leaves_no_server_behind(tmp_path, monkeypatch):
    """Stopping a stack stops every server it started, side servers included: the race server was missing from a list of
    names, so each racing run left one behind (12-27: five of them, up to 7 hours old, held 7.7 GB of swap)."""
    import qol_fixtures
    import stack as stack_mod
    monkeypatch.setattr(stack_mod, "STACK", tmp_path)
    s = object.__new__(qol_fixtures.QolStack)
    names = ("paper", "museum", "kitpvp", "fps", "race", "a-server-added-later")
    # like Paper: quits on "stop"
    s.procs = {n: stack_mod.Proc(n, ["sh", "-c", 'while read l; do [ "$l" = stop ] && exit 0; done'], tmp_path, stdin=True) for n in names}
    procs = dict(s.procs)
    try:
        s.stop()
        assert [n for n, p in procs.items() if p.p.poll() is None] == []
        assert {n: p.p.returncode for n, p in procs.items()} == dict.fromkeys(names, 0), "asked to stop, not killed"
    finally:
        for p in procs.values():
            if p.p.poll() is None:
                p.p.kill()
