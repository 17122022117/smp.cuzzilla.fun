"""Watching a TV with NORMAL browsers (docs/TV-PLAN.md): what an automated one can't show, because YouTube gives it only a video's first
60 s. Starts a small server on this PC with a TV that already plays at 2:00, and prints two links. One command, from the repo root:

    SMP_SITE=<client build>/site client/test/.venv/bin/python client/test/tv_check.py

It opens nothing by itself and is reachable from this PC only. A second PC: ssh -N -L 8770:127.0.0.1:8770 <this PC>, then the same links there.
The TV starts at 10 % volume in a fresh browser (0 with --mute). Ctrl+C ends everything.
"""
import argparse
import os
import signal
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
args = argparse.ArgumentParser()
args.add_argument("--mute", action="store_true", help="the TV starts without sound")
args.add_argument("--film", default="aqz-KE-bpKQ", help="a YouTube id (default: Big Buck Bunny, 10 min, CC BY)")
args.add_argument("--at", type=int, default=120, help="where it stands when the first player comes, in seconds")
args.add_argument("--tier", type=int, default=1, choices=range(5), help="0 small ... 4 the Colossus")
args.add_argument("--dry-run", action="store_true", help="set everything up, say so, end (for the test of this script)")

STEPS = """
  READY.  Player 1, a NORMAL window:   {base}/dev-login
          Player 2, a PRIVATE window:  {base}/dev-login?as=2

  1. Open both links. If a TV asks whether YouTube may play: right-click it, say yes, press Esc.
     -> the film runs from about {at} in both.
  2. Reload the NORMAL window three times. If the TV says "click to watch", click once, anywhere in the game.
     -> the film comes back by itself, at the running moment, with sound. No full screen, no clicking around.
  3. The same three times in the PRIVATE window.

  If it is slow: just wait. The TV says what is going on. Please note its words and which window it was; if it gives up, right-click
  the TV: "Try again". A number from YouTube is in the browser's console (F12), in the line "[smp] tv: YouTube error".

  If the view doesn't follow the mouse, click once into the game. Ctrl+C here ends it.
"""


def main():
    a = args.parse_args()
    os.environ["SMP_DEV_TV"] = f"0,{0 if a.mute else 0.1}"
    import qol_fixtures as qf
    from conftest import SITE
    from qol.test_tv import PLAY, SEEK, Viewer, tvs
    s = qf.QolStack(SITE, manual=True)
    os.environ["SMP_DEV_COOKIE_2"] = s.cookie(qf.PLAYERS[1][0])["value"]
    names, x, z, g = [n for _, n in qf.PLAYERS[:2]], 1700, 700, qf.GROUND
    stopped = []

    def ctrl_c(*_):
        stopped.append(1)
        raise KeyboardInterrupt
    signal.signal(signal.SIGINT, ctrl_c)
    print("\n  Starting the servers and putting up the TV. This takes about two minutes ...", flush=True)
    try:
        s.start()
        q = qf.QolEnv(s, None)
        with q.override({"tvs.enabled": True}):
            q.restart_server()                                  # (recipes and the plastic's colours are set up at a start)
            con, bot = q.con, Viewer(q, "tv_builder")
            con.test("state", "tv-lookup", "on")
            con.run("time set 6000")
            con.run("gamerule doDaylightCycle false")
            q.scene.clear_area(x, z, r=16)
            con.run("gamemode survival tv_builder")
            con.test("state", "tv-item", "tv_builder", a.tier)
            con.run(f"execute in minecraft:overworld run tp tv_builder {x + 0.5} {g} {z - 3.5} 0 20")
            time.sleep(1)
            bot.click_block(x, g - 1, z)
            until(lambda: tvs(q), "the TV stands")
            q.scene.set(x, g, z + 1, "redstone_block")
            n = until(lambda: tvs(q)[0]["powered"] and tvs(q)[0]["play"].get("number"), "the TV has power")
            con.run(f"execute in minecraft:overworld run tp tv_builder {x + 9.5} {g} {z + 6.5}")

            def film(at):
                bot.link(n, f"https://youtu.be/{a.film}")
                until(lambda: tvs(q)[0]["play"].get("video") == a.film, "the film is on", 20)
                bot.act(n, SEEK, at * 1000)
            film(a.at)
            print(STEPS.format(base=s.base, at=f"{a.at // 60}:{a.at % 60:02d}"), flush=True)
            here, first = set(), True
            while not a.dry_run:
                time.sleep(1)
                if bot.c.closed:
                    bot = Viewer(q, "tv_builder")
                if not tvs(q)[0]["play"].get("video"):
                    film(0)                                     # it ended: once more
                for i, name in enumerate(names):
                    try:
                        con.player(name)
                    except (qf.HarnessError, AssertionError):
                        here.discard(name)
                        continue
                    if name in here:
                        continue
                    here.add(name)
                    con.test("state", "friends-make", "tv_builder", name)
                    con.run(f"gamemode survival {name}")
                    con.run(f"effect give {name} minecraft:resistance infinite 4 true")
                    con.run(f"execute in minecraft:overworld run tp {name} {x - 0.5 + 2 * i} {g} {z - 3.4} 0 -5")      # (a right-click reaches 4.5 blocks)
                    if first:
                        bot.act(n, SEEK, a.at * 1000)
                        bot.act(n, PLAY)
                        first = False
                    print(f"  {name} is here", flush=True)
            print("TVCHECK", tvs(q)[0]["play"], flush=True)
            bot.c.close()
    except BaseException:                                   # Ctrl+C reaches the servers too: whatever fails after it is no news
        signal.signal(signal.SIGINT, signal.SIG_IGN)
        if not stopped:
            raise
    finally:
        signal.signal(signal.SIGINT, signal.SIG_IGN)
        print("\n  Ending: the servers are being stopped ...", flush=True)
        s.stop()
        print("  Done. Everything is stopped.", flush=True)


def until(cond, what, timeout=10):
    end = time.time() + timeout
    while time.time() < end:
        r = cond()
        if r:
            return r
        time.sleep(0.2)
    raise SystemExit(f"not ready: {what}")


if __name__ == "__main__":
    main()
