"""Not a test: the car stack kept up for trying a car by hand on this machine (docs/CARS-PLAN.md § Driving client).

    SMP_CAR_KEEP=1 SMP_STACK=stack-keep SMP_GPU=1 SMP_SITE=<the built site> .venv/bin/python -m pytest -q -s cars/test_keep.py

Starts the suite's own stack on local ports (Paper with the plugin built from this tree, Velocity, the gateway),
opens a browser window already logged in as the test player, puts three cars in front of them, prints the address
and the keys, and waits until the window is closed or Ctrl-C; then everything is taken down. Nothing leaves this
machine. SMP_CAR_KEEP_MODELS="a,b,c" picks the cars; SMP_CAR_KEEP_SECONDS=n ends by itself (the check of this file).
"""
import os
import time

import pytest

from qol_fixtures import PLAYERS

from qol_fixtures import Driver

from .carkit import car_of, get_in, get_out, spawn, state, wait

KEEP = os.environ.get("SMP_CAR_KEEP", "") == "1"
MODELS = [m for m in os.environ.get("SMP_CAR_KEEP_MODELS", "diplomat,quad,thunderclap").split(",") if m]
SECONDS = float(os.environ.get("SMP_CAR_KEEP_SECONDS", "0"))
KEYS = """
  right-click a car      get in: the seat nearest to where you click (the driver's door = you drive)
  W / S                  throttle / brake, then reverse
  A / D                  steer            Space  handbrake
  F5                     seat -> chase -> front view
  H horn   K lights      R car menu (nothing in hand)
  Left Shift             get out
  gamepad: RT/LT pedals, left stick steers, d-pad right = view, X = menu
"""


@pytest.mark.skipif(not KEEP, reason="SMP_CAR_KEEP=1 keeps the car stack up to drive by hand")
def test_keep_the_stack_up_to_drive_by_hand(cars, browser):
    from conftest import Game
    env = cars
    uid, name = PLAYERS[0]
    headless = SECONDS > 0
    # the window for a person: on the graphics card (as SMP_GPU=1 gives the suites), at the screen's own size
    gpu = ["--use-angle=vulkan", "--enable-features=Vulkan", "--ignore-gpu-blocklist", "--enable-gpu"]
    window = browser if headless else browser.browser_type.launch(headless=False, args=gpu + ["--start-maximized"])
    ctx = window.new_context(viewport={"width": 1280, "height": 720}) if headless else window.new_context(no_viewport=True)
    try:
        ctx.add_cookies([env.stack.cookie(uid)])
        g = Game(ctx.new_page(), env.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{name} being in the world")
        for cmd in ("gamerule spawn_mobs false", "time set 6000", "weather clear", f"gamemode survival {name}"):
            env.con.run(cmd)
        x, z = 20000.5, 3000.5
        made = []
        for i, model in enumerate(MODELS):                # side by side, 5 blocks apart, 6 ahead of where the player ends up
            env.con.run(f"tp {name} {x + 5 * (i - (len(MODELS) - 1) / 2)} -60 {z} 0 10")
            g.page.wait_for_timeout(500)
            made.append((model, spawn(env, name, model, 6)))
        env.con.run(f"tp {name} {x} -60 {z} 0 10")
        print(f"\n\nCARS TO DRIVE BY HAND\n  address   {env.stack.base}/game/   (this window is logged in as {name}; another browser has no session)"
              f"\n  cars      {', '.join(m for m, _ in made)}, in front of you{KEYS}"
              f"  close the window or press Ctrl-C here to end.\n", flush=True)
        assert all("car" in m for _, m in made), f"a car did not spawn: {made}"
        if headless:                                      # the check of this file: the cars are there and one click seats
            d = Driver(g, name, env.con)
            for model, m in made:
                wait(lambda: car_of(state(d), m["car"]) and car_of(state(d), m["car"])["loaded"], 90, why=f"{model} never arrived")
            first = made[0][1]["car"]
            took = get_in(d, first, 0, env)
            fuel = state(d)["hud"]["fuel"]
            get_out(d)
            print(f"KEEP CHECK: in the world, {len(made)} cars loaded, seated {took:.2f} s after one click, fuel {fuel:.2f}", flush=True)
            assert fuel > 0.9, f"the tank is not full: {fuel}"
        end = time.time() + SECONDS if SECONDS > 0 else None
        try:
            while not g.page.is_closed() and (end is None or time.time() < end):
                g.page.wait_for_timeout(500)
        except KeyboardInterrupt:
            pass
        except Exception as e:                            # the window was closed under the wait
            if "closed" not in str(e).lower():
                raise
    finally:
        try:
            ctx.close()
        except Exception:
            pass
        if window is not browser:
            window.close()
