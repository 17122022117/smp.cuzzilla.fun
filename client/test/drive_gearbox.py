#!/usr/bin/env python3
"""Drive the cars with their new gears by hand, automatic or manual, on this machine only.

    client/test/drive.sh            starts everything and prints the address to open in your own browser; Ctrl-C ends it

A test gateway, Velocity, a small smp and the racing server, all on 127.0.0.1. Whoever opens the address is logged in as the test
player on the smp, beside three cars at the end of a long road. Enter in this terminal moves you to the racing server and back.
Nothing leaves this machine, no browser is opened. SMP_SITE: the built client (from this same code). SMP_DRIVE_SECONDS=n: ends by itself (tests).
SMP_DRIVE=offroad: only the quad and the prospector, a hill close by and the block steps, two minutes.
"""
import os
import select
import signal
import sys
import time
from pathlib import Path

os.environ.setdefault("SMP_STACK", "stack-drive")
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import stack as stack_mod                                                          # noqa: E402
from qol_fixtures import GROUND, RACE_PLAYERS, QolStack                            # noqa: E402
from workdir import WEBCRAFT_SITES, WORKDIR                                        # noqa: E402

UID, ME = RACE_PLAYERS[0][0], RACE_PLAYERS[0][1]
REAL = WORKDIR / "smp" / "smp" / "private" / "cars-geometry.json"
OFFROAD = os.environ.get("SMP_DRIVE") == "offroad"
ROAD_X, ROAD_Z, LONG, HILL, YARD = 0, 0, 360 if OFFROAD else 900, 120 if OFFROAD else 620, 120
MODELS = ("prospector", "quad") if OFFROAD else ("thunderclap", "diplomat", "quad")
OFFROAD_TEXT = """
  READY. Open this in your browser:   {base}/dev-login

  Two minutes, one question: do the off-roaders pull away right? They now start in 2nd on flat ground and take their
  slow 1st gear by themselves where it is hard. The quad is in front of you, the prospector behind you. Right-click its side, then W.
    1. Flat: drive off and stop again, two or three times.
    2. Uphill: {hill} blocks down the road is a gentle hill. Stop on it and drive off again.
    3. Block steps: beside the start, to the right. Drive slowly against the first one, then up.
  Then the same with the other car.

  Ctrl-C here: stop everything.
"""
TEXT = """
  READY. Open this in your browser:   {base}/dev-login

  The acceleration is the calm one you chose, on both servers.

  On the smp (you start here): three cars at the start of a {long}-block road along +x. Right-click a car's side to drive
    it (its back is the trunk). W to the end; after {hill} blocks comes a gentle hill.
    R -> Gearbox: manual. Left click or X = up, right click or Z = down.
    Beside the start, to the right: block steps, for the quad.
    The handbrake (Space): beside the road, to the left after {yard} blocks, is a wide paved yard with grass all round it. At speed, on both:
    a short tap in a bend, a long pull with the key held, and a turn on purpose. It should spin you by accident less often than before, and
    still turn the car round when you want it to.

  Enter in THIS window: to the racing server, Enter again: back.
    lobby -> time trial -> Foundry.
    lobby -> "Proving ground": the drag strip, always manual.
    The medals still belong to the old cars: not to be judged yet.

  Phone or controller: buttons and RB / LB do the same.   Ctrl-C here: stop everything.
"""


class DriveStack(QolStack):
    def cookie(self, uid=UID):
        return super().cookie(uid)


def with_real_cars():
    """The servers get the pack's real geometry when it is here (the tests' invented one doesn't fit the models)."""
    plain = stack_mod.Proc

    def proc(name, cmd, cwd, env=None, **kw):
        if env and name in ("paper", "race"):
            if REAL.is_file():
                env = dict(env, SMP_CARS_GEOMETRY=str(REAL))
        return plain(name, cmd, cwd, env=env, **kw)
    stack_mod.Proc = proc


def road(con):
    con.run(f"forceload add {ROAD_X - 16} {ROAD_Z - 16} {ROAD_X + 200} {ROAD_Z + 16}")
    for x in range(ROAD_X - 10, ROAD_X + LONG, 180):
        con.run(f"forceload add {x} {ROAD_Z - 16} {x + 190} {ROAD_Z + 16}")
        time.sleep(1.5)
        con.run(f"fill {x} {GROUND - 1} {ROAD_Z - 6} {x + 179} {GROUND - 1} {ROAD_Z + 6} gray_concrete")
        con.run(f"fill {x} {GROUND} {ROAD_Z - 6} {x + 179} {GROUND + 4} {ROAD_Z + 6} air")


def yard(con):
    """100 x 80 blocks of pavement along the road's left (towards -z), and 30 of open grass round it."""
    con.run(f"forceload add {ROAD_X + YARD - 32} {ROAD_Z - 120} {ROAD_X + YARD + 132} {ROAD_Z - 7}")
    time.sleep(3)
    for z in range(ROAD_Z - 86, ROAD_Z - 6, 20):
        con.run(f"fill {ROAD_X + YARD} {GROUND - 1} {z} {ROAD_X + YARD + 99} {GROUND - 1} {z + 19} gray_concrete")


def level(con, x0, x1, z0, z1, half):
    """Ground from x0 to x1 whose top is half blocks / 2 above the road's."""
    if half >= 2:
        con.run(f"fill {x0} {GROUND} {z0} {x1} {GROUND + half // 2 - 1} {z1} gray_concrete")
    if half % 2:
        con.run(f"fill {x0} {GROUND + half // 2} {z0} {x1} {GROUND + half // 2} {z1} smooth_stone_slab")


def ups_and_downs(con):
    """A hill across the road, half a block every 4 up to 5 blocks, and beside the start four full block steps and a way down."""
    for k in range(1, 11):
        level(con, ROAD_X + HILL + 4 * k, ROAD_X + HILL + 4 * k + 3, ROAD_Z - 6, ROAD_Z + 6, k)
        level(con, ROAD_X + HILL + 104 - 4 * k, ROAD_X + HILL + 107 - 4 * k, ROAD_Z - 6, ROAD_Z + 6, k)
    level(con, ROAD_X + HILL + 44, ROAD_X + HILL + 63, ROAD_Z - 6, ROAD_Z + 6, 10)
    x, z0, z1 = ROAD_X + 20, ROAD_Z + 9, ROAD_Z + 15
    con.run(f"fill {x - 14} {GROUND - 1} {z0} {x + 70} {GROUND - 1} {z1} gray_concrete")
    con.run(f"fill {x - 14} {GROUND} {z0} {x + 70} {GROUND + 6} {z1} air")
    for k in range(1, 5):
        level(con, x + 6 * k, x + 6 * k + 5, z0, z1, 2 * k)
    for k in range(1, 9):
        level(con, x + 62 - 4 * k, x + 65 - 4 * k, z0, z1, k)


def online(con):
    m = con.run("list", expect=r"players online:(.*)$", timeout=10)
    return ME in m.group(1)


def main():
    for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):                    # also when started from a script, or its window is closed
        signal.signal(sig, signal.default_int_handler)
    site = Path(os.environ.get("SMP_SITE", str(WEBCRAFT_SITES / "gearbox-test2")))
    if not (site / "index.html").is_file():
        sys.exit(f"no built client in {site}: set SMP_SITE")
    with_real_cars()
    s = DriveStack(site, manual=True)
    cars, racing, end = [], False, time.time() + float(os.environ.get("SMP_DRIVE_SECONDS", "1e9"))
    try:
        print("starting (two to four minutes) ...", flush=True)
        s.start()
        if not OFFROAD:
            s.start_race()
        road(s.console)
        ups_and_downs(s.console)
        if not OFFROAD:
            yard(s.console)
        print((OFFROAD_TEXT if OFFROAD else TEXT).format(base=s.base, long=LONG, hill=HILL, yard=YARD), flush=True)
        while time.time() < end:
            try:
                if not cars and online(s.console):
                    time.sleep(3)
                    s.console.run(f"tp {ME} {ROAD_X + (2 if OFFROAD else 4)} {GROUND} {ROAD_Z - 2} 0 {30 if OFFROAD else 20}")          # (at the diplomat's driver's door: behind a car the click opens its trunk)
                    for k, model in enumerate(MODELS):
                        cars.append(s.console.test("state", "garage-spawn", ME, model, ROAD_X + 2, GROUND, ROAD_Z - 4 + 4 * k)["id"])
                for cid in cars:                                                   # never out of fuel on a test drive
                    s.console.test("state", "garage-set", cid, "fuel", 16)
                if not OFFROAD and sys.stdin.isatty() and select.select([sys.stdin], [], [], 0)[0]:
                    sys.stdin.readline()
                    racing = not racing
                    s.procs["velocity"].send(f"send {ME} {'race' if racing else 'smp'}")
                    print("  -> " + ("racing" if racing else "smp"), flush=True)
            except Exception as e:                                                 # noqa: BLE001 - a drive by hand goes on
                print(f"  ({type(e).__name__}: {str(e)[:200]})", flush=True)
            time.sleep(1.5)
    except KeyboardInterrupt:
        pass
    finally:
        print("\nstopping ...", flush=True)
        s.stop()
        print("stopped.", flush=True)


if __name__ == "__main__":
    main()
