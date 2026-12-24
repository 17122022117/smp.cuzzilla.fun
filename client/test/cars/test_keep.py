"""Not a test: the car stack kept up for trying a car by hand on this machine (docs/CARS-PLAN.md § Driving client).

    SMP_CAR_KEEP=1 SMP_STACK=stack-keep SMP_GPU=1 SMP_SITE=<the built site> .venv/bin/python -m pytest -q -s cars/test_keep.py

Starts the suite's own stack on local ports (Paper with the plugin built from this tree, Velocity, the gateway),
opens a browser window already logged in as the test player, puts three cars in front of them, prints the address
and the keys, and waits until the window is closed or Ctrl-C; then everything is taken down. Nothing leaves this
machine. SMP_CAR_KEEP_MODELS="a,b,c" picks the cars; SMP_CAR_KEEP_SECONDS=n ends by itself (the check of this file).
"""
import json
import os
import time
from pathlib import Path

import pytest

from qol_fixtures import PLAYERS

from qol_fixtures import Driver

from .carkit import car_of, get_in, get_out, shot, state, to_door, wait

KEEP = os.environ.get("SMP_CAR_KEEP", "") == "1"
MODELS = [m for m in os.environ.get("SMP_CAR_KEEP_MODELS", "diplomat,quad,thunderclap").split(",") if m]
SECONDS = float(os.environ.get("SMP_CAR_KEEP_SECONDS", "0"))
KEYS = """
  right-click a car      get in, with an EMPTY hand: a door = that seat, the nose or the tail = the wheel
                         (coal in the hand refuels instead; a repair kit or a tyre is used on the car)
  W / S                  throttle / brake, then reverse
  A / D                  steer            Space  handbrake
  F5                     seat -> chase -> front view   (new: the chase view follows a slide, and pulls
                         back and widens a little near top speed)
  H horn   K lights      R car menu (nothing in hand)
  Left Shift             get out
  gamepad: RT/LT pedals, left stick steers, d-pad right = view, X = menu
"""


def road(env, x: int, z: int):
    """A road beside the cars, to feel it against the grass: 7 wide, 130 blocks north to south on the player's left
    hand side (x + 14), a bend of radius 30, then 90 blocks more."""
    import math
    y, block = -61, "gray_concrete"
    env.con.run(f"forceload add {x} {z - 30} {x + 150} {z + 150}")
    env.con.run(f"fill {x + 14} {y} {z - 20} {x + 20} {y} {z + 110} {block}")
    cx, cz = x + 17 + 30, z + 110
    for deg in range(0, 91, 3):                           # the bend, from heading +z round to heading +x
        a = math.radians(deg)
        px, pz = round(cx - 30 * math.cos(a)), round(cz + 30 * math.sin(a))
        env.con.run(f"fill {px - 3} {y} {pz - 3} {px + 3} {y} {pz + 3} {block}")
    env.con.run(f"fill {cx} {y} {cz + 27} {cx + 90} {y} {cz + 33} {block}")
    env.con.run(f"forceload remove {x} {z - 30} {x + 150} {z + 150}")


def kit(env, name: str):
    """What the survival side of a car takes: fuel, repairs, a workshop, paint, something for the trunk."""
    # the hand stays empty (slot 1): a right-click with fuel or a kit in the hand is that item's use, not getting in
    env.con.run(f"item replace entity {name} hotbar.0 with stick")
    env.con.test("state", "garage-part", name, "repair_kit", "3")
    env.con.test("state", "garage-part", name, "tyre", "4")
    env.con.test("state", "car-workshop-item", name, "1")
    for cmd in (f"give {name} coal 16", f"give {name} cooked_beef 8", f"give {name} diamond 8", f"give {name} red_dye 4",
                f"give {name} blue_dye 4", f"give {name} white_dye 4", f"give {name} black_dye 4",
                f"item replace entity {name} hotbar.0 with air"):
        env.con.run(cmd)


@pytest.mark.skipif(not KEEP, reason="SMP_CAR_KEEP=1 keeps the car stack up to drive by hand")
def test_keep_the_stack_up_to_drive_by_hand(cars, browser):
    from conftest import Game
    env = cars
    uid, name = PLAYERS[0]
    headless = SECONDS > 0
    # the window for a person: on the graphics card (as SMP_GPU=1 gives the suites), at the screen's own size
    # headed window on the desktop: ANGLE OpenGL (Vulkan flags give no WebGL2 on the X11 desktop: "WebGL2 unavailable")
    gpu = ["--use-angle=gl", "--ignore-gpu-blocklist", "--enable-gpu"]
    window = browser if headless else browser.browser_type.launch(headless=False, args=gpu + ["--start-maximized"])
    ctx = window.new_context(viewport={"width": 1280, "height": 720}) if headless else window.new_context(no_viewport=True)
    try:
        ctx.add_cookies([env.stack.cookie(uid)])
        g = Game(ctx.new_page(), env.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{name} being in the world")
        # a new browser profile is a first-time player: vanilla's "Look around" / "Move" toasts would sit over the
        # first drive. Whoever drives here has played before, so this profile has too (its options say so), and the
        # game is loaded again with them. Nothing in the client changes: a first-time player on the real site sees them.
        done = g.page.evaluate("""() => { let n = 0; for (let i = 0; i < localStorage.length; i++) { const k = localStorage.key(i);
            if (!k.startsWith('mc:') || !k.endsWith('options.txt')) continue;
            const t = localStorage.getItem(k).split('\\n').filter(l => !l.startsWith('tutorialStep:'));
            while (t.length && t[t.length - 1] === '') t.pop();
            localStorage.setItem(k, t.join('\\n') + '\\ntutorialStep:none\\n'); n++; } return n; }""")
        assert done == 1, f"the client's options were not found in this profile ({done})"
        g.in_world = False
        g.open()
        g.wait_until(lambda: g.in_world, f"{name} being in the world again")
        for cmd in ("gamerule spawn_mobs false", "time set 6000", "weather clear", f"gamemode survival {name}"):
            env.con.run(cmd)
        x, z = 20000.5, 3000.5
        env.con.run(f"tp {name} {x} -60 {z} 0 10")
        g.page.wait_for_timeout(800)
        road(env, int(x), int(z))
        made = []
        for i, model in enumerate(MODELS):                # side on, 7 blocks ahead, 6 apart: real survival cars, the player's own
            got = env.con.test("state", "garage-spawn", name, model, str(x + 6 * (i - (len(MODELS) - 1) / 2)), "-60", str(z + 7))
            made.append((model, {"car": got["net"], "id": got["id"]} if got and "net" in got else {"error": got}))
        kit(env, name)
        print(f"\n\nCARS TO DRIVE BY HAND\n  address   {env.stack.base}/game/   (this window is logged in as {name}; another browser has no session)"
              f"\n  cars      {', '.join(m for m, _ in made)}, in front of you, yours; a road on your left (grey), grass everywhere else"
              f"\n  your hand is empty (slot 1): keep it so to get in. In your inventory: coal (right-click a car from outside = fuel), repair kits and tyres (right-click a damaged car / a worn"
              f"\n  wheel), a workshop (place it, right-click), dyes (the workshop's paint tab), diamonds for a trunk (click a car's back){KEYS}"
              f"  close the window or press Ctrl-C here to end.\n", flush=True)
        assert all("car" in m for _, m in made), f"a car did not spawn: {made}"
        if headless:                                      # the check of this file: the cars are there and one click seats
            d = Driver(g, name, env.con)
            shot(d, Path(os.environ["SMP_CAR_SHOTS"]), "keep-first-look") if os.environ.get("SMP_CAR_SHOTS") else None
            for model, m in made:
                wait(lambda: car_of(state(d), m["car"]) and car_of(state(d), m["car"])["loaded"], 90, why=f"{model} never arrived")
            first = made[0][1]["car"]
            took = get_in(d, first, 0, env)
            fuel = state(d)["hud"]["fuel"]
            get_out(d)
            # the other thing a right-click on a car is: with coal in the hand it is fuel, not the seat, and it says so
            env.con.run(f"item replace entity {name} weapon.mainhand with coal 4")
            d.page.wait_for_timeout(500)
            to_door(env, d, first, 0)
            panel = (json.loads(d.g.js("() => window.__smpHud || null")).get("lookat") or {}).get("lines", [])
            assert any("refuel" in str(l) for l in panel), f"with coal in the hand the look-at panel does not say what the click does: {panel}"
            d.use()
            if os.environ.get("SMP_CAR_SHOTS"):
                shot(d, Path(os.environ["SMP_CAR_SHOTS"]), "keep-coal-in-hand-click")
            d.page.wait_for_timeout(1500)
            assert not state(d)["car"], f"a click with coal in the hand seated the player: {state(d)}"
            env.con.run(f"item replace entity {name} weapon.mainhand with air")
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
