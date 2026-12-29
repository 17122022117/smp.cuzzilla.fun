#!/usr/bin/env python3
"""Drive the drift car by hand, on this machine only.

    client/test/drive.sh drift            starts everything and prints the address to open in your own browser; Ctrl-C ends it

A test gateway, Velocity, a small smp and the racing server, all on 127.0.0.1. Whoever opens the address is logged in as the test
player and moved to the racing server. Nothing leaves this machine, no browser is opened. What the drift car did is written to
WEBCRAFT_SITES/drift-shots/drive-<time>.log at the end. When you start a race, a computer driver joins it, so there is somebody to follow. SMP_SITE: the built client (from this same code). SMP_DRIVE_SECONDS=n: ends by itself (tests).
"""
import json
import os
import signal
import sys
import threading
import time
from pathlib import Path

os.environ.setdefault("SMP_STACK", "stack-drive")
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import yaml                                                                        # noqa: E402
import stack as stack_mod                                                          # noqa: E402
from qol_fixtures import RACE_PLAYERS, QolStack                                    # noqa: E402
from race_rival import Rival                                                       # noqa: E402
from workdir import WEBCRAFT_SITES, WORKDIR                                        # noqa: E402

ME, OTHER = RACE_PLAYERS[0][1], RACE_PLAYERS[1][1]
TEXT = """
  READY. Open this in your browser:   {base}/dev-login
  (you load into a flat test world first and are moved to the racing lobby after a few seconds)

  Lobby -> "Drift · The Lot", the {diplomat}. W to about 60 km/h, D + a tap of Space, KEEP W DOWN, then swing left, right, left.
  Then the {quad} and the {longhauler}, and a road: "Drift · Dockyard".

  To change how it feels: race.tuning.drift in {conf} (every value is explained in smp/polish/src/main/resources/config.yml).
  Then type  smppolish reload  here and Enter, and take a new car (R -> change car).

  R: car menu.  Ctrl-C here: stop everything.
"""


class DriveStack(QolStack):
    def cookie(self, uid=RACE_PLAYERS[0][0]):
        return super().cookie(uid)


def names() -> dict:
    """What the menu calls the three cars the text recommends (client/cars.json: the game's names, CarNamesTest)."""
    launch = {c["id"]: c["name"] for c in json.loads((stack_mod.SMP / "client" / "cars.json").read_text())["launch"]}
    return {c: launch[c] for c in ("diplomat", "quad", "longhauler")}


def forming(game):
    """The track of a race that waits for its start with me in it and nobody else."""
    for r in game["races"]:
        if r.get("phase") == "FORMING" and ME in str(r) and OTHER not in str(r):
            return r["track"]
    return None


def main():
    for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):                    # also when started from a script, or its window is closed
        signal.signal(sig, signal.default_int_handler)
    site = Path(os.environ.get("SMP_SITE", str(WEBCRAFT_SITES / "drift-test2")))
    if not (site / "index.html").is_file():
        sys.exit(f"no built client in {site}: set SMP_SITE")
    real = WORKDIR / "smp" / "smp" / "private" / "cars-geometry.json"
    s = DriveStack(site, manual=True)
    rival, sent, end = None, 0.0, time.time() + float(os.environ.get("SMP_DRIVE_SECONDS", "1e9"))
    try:
        print("starting (two to four minutes: it builds twelve tracks) ...", flush=True)
        s.start()
        conf = yaml.safe_load(s.race_private.read_text()) or {}
        conf.setdefault("race", {}).update({"drift-trial": True, "instances": 1})         # one copy of each track: a quicker start
        s.race_private.write_text(yaml.safe_dump(conf))
        race = s.start_race(geometry=real if real.is_file() else None)
        while not race.test("state", "race-game")["built"]:
            time.sleep(1)
        print(TEXT.format(base=s.base, conf=s.race_private, **names()), flush=True)
        threading.Thread(target=typed, args=(s,), daemon=True).start()
        while time.time() < end:
            try:
                on = race.test("state", "race")["players"]
                if ME not in on and time.time() > sent + 8 and any(p.get("name") == ME for p in online(s)):
                    time.sleep(3)
                    s.procs["velocity"].send(f"send {ME} race")
                    sent = time.time()
                g = race.test("state", "race-game")
                track = forming(g)
                if track:
                    rival = rival or Rival(race, s.procs["velocity"], s.ports["velocity"], OTHER)
                    rival.join(track)
                elif rival and g["runs"].get(OTHER, {}).get("carId", -1) >= 0:
                    mine = g["runs"].get(ME)
                    if mine and mine.get("carId", -1) >= 0:
                        rival.stay_ahead_of(mine, blocks=14, least=10)                  # lets you catch up, so there is a tow to feel
                    rival.step(g["runs"][OTHER])
                    time.sleep(0.04)
                    continue
            except Exception as e:                                                 # noqa: BLE001 - a drive by hand goes on
                print(f"  ({type(e).__name__}: {str(e)[:200]})", flush=True)
                if rival and rival.client.closed:
                    rival = None
                time.sleep(2)
            time.sleep(0.5)
    except KeyboardInterrupt:
        pass
    finally:
        # the log first, and nothing cuts this short: a second Ctrl-C did, and so did a closed window (the next line printed failed),
        # and the owner's drive of 2026-12-27 was not saved
        for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
            signal.signal(sig, signal.SIG_IGN)
        kept = keep_log()
        say("\nstopping ...")
        try:
            if rival:
                rival.close()
        finally:
            s.stop()
        say(f"what the drift car did: {kept}" if kept else "no drift car was driven, so no log.")
        say("stopped.")


def say(text):
    try:
        print(text, flush=True)
    except OSError:                                                                # the window is gone
        pass


def typed(s):
    """What is typed here goes to the racing server's console (smppolish reload)."""
    for line in sys.stdin:
        if line.strip():
            s.procs["race"].send(line.strip())


def keep_log():
    """The drift car's lines out of the racing server's logs, which the next stack deletes."""
    lines = [x for f in sorted((stack_mod.STACK / "race").rglob("*.log")) for x in f.read_text(errors="replace").splitlines() if "SMPRACE" in x and "\"drift\"" in x]
    if lines:
        out = WEBCRAFT_SITES / "drift-shots" / time.strftime("drive-%m%d-%H%M.log")
        out.parent.mkdir(exist_ok=True)
        out.write_text("\n".join(dict.fromkeys(lines)) + "\n")
        return out
    return None


def online(s):
    """The players on the test smp, from its console."""
    m = s.console.run("list", expect=r"players online:(.*)$", timeout=10)
    return [{"name": n.strip()} for n in m.group(1).split(",")]


if __name__ == "__main__":
    main()
