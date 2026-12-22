"""Season-QoL e2e suite (docs/QOL-PLAN.md). One stack for the whole package, torn down before other suites run
(they share client/test/stack/paper). Skip with SMP_SKIP_SERVER=1."""
import os

import pytest

from conftest import SITE


@pytest.fixture(scope="package")
def qol(browser):
    """Survival stack with smp-polish test hooks + up to three browser players (qol_fixtures.QolEnv)."""
    if os.environ.get("SMP_SKIP_SERVER") == "1":
        pytest.skip("SMP_SKIP_SERVER=1")
    import qol_fixtures
    s = qol_fixtures.QolStack(SITE)
    s.start()
    env = qol_fixtures.QolEnv(s, browser)
    try:
        yield env
    finally:
        env.close()
        s.stop()


@pytest.fixture(autouse=True, scope="module")
def module_baseline(request):
    """Review TEST-6: each module leaves the shared stack as it found it. Force-loaded chunks (Scene.clear_area adds
    them) are dropped, so they don't pile up over the session (the perf module then runs on a clean set), and no
    player is left in a GUI. (Every qol module uses the package's stack, so asking for it starts nothing new.)"""
    yield
    if os.environ.get("SMP_SKIP_SERVER") == "1":
        return
    env = request.getfixturevalue("qol")
    try:
        env.con.run("forceload remove all")
    except Exception:  # noqa: BLE001 - a module that stopped the server leaves nothing to clean
        pass
    for d in list(getattr(env, "_drivers", {}).values()):
        try:
            d.close_any_screen()
            # ... and holding hotbar 1 again: /give and "hotbar.0" land there, and a module that ended on another slot
            # (the gun tests press 5) made the next one mine and place with an empty hand (full suite 2026-12-22: 24
            # failures in the mailbox, drop and vein miner files, all with 'held': 4)
            d.key("1")
        except Exception:  # noqa: BLE001 - a closed phone / browser page
            pass
