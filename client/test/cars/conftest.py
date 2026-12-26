"""The driving client's e2e suite (docs/CARS-PLAN.md § Driving client): the QoL stack's Paper + Velocity + gateway with
cars on, real launch cars on the private pack's geometry, browser players who drive them. Its own stack folder
(SMP_STACK) keeps it apart from the other suites. No private file here (other machines, CI): everything skips."""
import os
from pathlib import Path

import pytest
import yaml

from conftest import SITE

SMP = Path(__file__).resolve().parents[3]
GEOMETRY = SMP / "smp" / "private" / "cars-geometry.json"
SHOTS = Path(os.environ.get("SMP_CAR_SHOTS", ""))       # where the (private) pictures go; unset = none are kept
# SMP_CAR_LAG=1: every player's link runs through a relay the tests can slow down (cars/lagproxy.py); the suites that
# need it skip without it, the others run the same either way
LAG = os.environ.get("SMP_CAR_LAG", "") == "1"


def pytest_collection_modifyitems(config, items):
    if GEOMETRY.exists() and (SITE / "smp-cars").is_dir():
        return
    skip = pytest.mark.skip(reason="no car pack here (tools/cars_pack.py and a client built with it; private)")
    for item in items:
        if "/cars/" in str(item.fspath):
            item.add_marker(skip)


@pytest.fixture(scope="package")
def cars(browser):
    """The stack with cars.enabled and the test hook's real cars, and browser players (qol_fixtures.QolEnv)."""
    import qol_fixtures
    import stack as stack_mod

    class CarStack(qol_fixtures.QolStack):
        def start_museum(self):          # the side servers aren't part of this (memory)
            pass

        def start_kitpvp(self):
            pass

        def start_paper(self):
            os.environ["SMP_CARS_GEOMETRY"] = str(GEOMETRY)
            super().start_paper()

        def write_configs(self):
            super().write_configs()          # (Velocity's own config has its real port by now)
            cfg = yaml.safe_load(self.private.read_text()) or {}
            cfg["cars"] = {"enabled": True}
            self.private.write_text(yaml.safe_dump(cfg, sort_keys=False, allow_unicode=True))
            if LAG:                           # the gateway reaches Velocity through the relay: a link we can make bad
                from .lagproxy import LagProxy
                self.lag = LagProxy(self.ports["velocity"])
                self.lag.start()
                self.ports["velocity"] = self.lag.port

    # put back at the end: the QoL suite after it in the same run would get the real cars instead of its test ones
    # (11 trunk and push tests red on 12-26, when both suites shared a run)
    geometry_before = os.environ.get("SMP_CARS_GEOMETRY")
    s = CarStack(SITE)
    s.lag = None
    s.start()
    env = qol_fixtures.QolEnv(s, browser)
    env.lag = s.lag
    try:
        yield env
    finally:
        env.close()
        s.stop()
        if s.lag is not None:
            s.lag.stop()
        if geometry_before is None:
            os.environ.pop("SMP_CARS_GEOMETRY", None)
        else:
            os.environ["SMP_CARS_GEOMETRY"] = geometry_before
