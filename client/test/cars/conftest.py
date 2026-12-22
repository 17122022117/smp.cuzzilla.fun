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
        def write_configs(self):
            super().write_configs()
            cfg = yaml.safe_load(self.private.read_text()) or {}
            cfg["cars"] = {"enabled": True}
            self.private.write_text(yaml.safe_dump(cfg, sort_keys=False, allow_unicode=True))

        def start_museum(self):          # the side servers aren't part of this (memory)
            pass

        def start_kitpvp(self):
            pass

        def start_paper(self):
            os.environ["SMP_CARS_GEOMETRY"] = str(GEOMETRY)
            super().start_paper()

    s = CarStack(SITE)
    s.start()
    env = qol_fixtures.QolEnv(s, browser)
    try:
        yield env
    finally:
        env.close()
        s.stop()
