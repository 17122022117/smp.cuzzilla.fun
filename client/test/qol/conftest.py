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
