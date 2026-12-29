#!/usr/bin/env python3
"""The racing update by hand, on this machine only: every track, time trials, races and drifting, automatic or manual, with medals switched on.

    client/test/drive.sh race       starts everything and prints the address to open in your own browser; Ctrl-C ends it

A test gateway, Velocity, a small smp and the racing server, all on 127.0.0.1. Whoever opens the address is logged in as the test
player and moved to the racing server. Nothing leaves this machine, no browser is opened. When you start a race, a computer driver
joins it. The medals are on only here (race.medals ships off): the laps driven are kept in WEBCRAFT_SITES/race-laps/<time>/, written
after every lap, to set the medal times by. SMP_SITE: the built client (from this same code). SMP_DRIVE_NOTE: a line shown with the address.
SMP_DRIVE_SECONDS=n: ends by itself (tests).
"""
import json
import os
import signal
import sys
import threading
import time
from pathlib import Path

import drive_drift as dd                                                           # noqa: E402 (sets the stack's name and the path)
import stack as stack_mod                                                          # noqa: E402
from race_rival import Rival                                                       # noqa: E402
from workdir import WEBCRAFT_SITES, WORKDIR                                        # noqa: E402

TEXT = """
  READY. Open this in your browser:   {base}/dev-login
  (you load into a flat test world first and are moved to the racing lobby after a few seconds)
{note}
  1. MEDAL LAPS, the important part: time trial, 3 to 5 clean laps each, as well as you can:
       {foundry}, {diplomat}      and      {ridgeway}, {vandal}
     The medal times are a first guess and on only here. Your laps decide the real ones.
  2. Gears: R -> Gearbox: manual. Left click or X = up, right click or Z = down. Do you feel each gear?
  3. One race: a computer driver joins by itself. Countdown, passing, the results.
  4. Drift: "The Lot", then a road ("Dockyard"). Space + a direction, stay on the gas. Look at the points and the words over them.
  5. The menu with the track pictures, and the lines above the hotbar: is anything in the way or hard to read?

  R in the car: car menu.   Ctrl-C here: stop everything (every lap is saved as you drive it).
"""


def titles() -> dict:
    import yaml
    out = {}
    for t in ("foundry", "ridgeway"):
        out[t] = yaml.safe_load((stack_mod.SMP / "race" / "tracks" / f"{t}.yml").read_text())["name"]
    return out


def cars() -> dict:
    launch = {c["id"]: c["name"] for c in json.loads((stack_mod.SMP / "client" / "cars.json").read_text())["launch"]}
    return {c: launch[c] for c in ("diplomat", "vandal")}


class Laps:
    """The laps driven, in a folder of this drive: written again after every lap, so nothing is lost however the drive ends (the next
    stack deletes the server's own files)."""

    def __init__(self, race):
        self.race, self.seen, self.laps, self.lines = race, 0, 0, []
        self.out = WEBCRAFT_SITES / "race-laps" / time.strftime("%m%d-%H%M%S")

    def look(self):
        """Call it often. What the racing server logged since (every start, lap, reset and cut); a new lap: to the disk."""
        now = len(self.race.proc.lines)
        new = [x for x in self.race.proc.lines[self.seen:now] if "SMPRACE" in x]
        self.seen = now
        self.lines += new
        more = sum('"lap"' in x for x in new)
        if more:
            self.laps += more
            self.save()
            dd.say(f"  {self.laps} laps saved in {self.out}")

    def save(self):
        self.out.mkdir(parents=True, exist_ok=True)
        records = stack_mod.STACK / "race" / "plugins" / "SmpPolish" / "race-records.json"      # (the server writes it with every best lap)
        for name, text in (("laps.log", "\n".join(self.lines) + "\n"), ("race-records.json", records.read_text() if records.is_file() else "")):
            if text:
                part = self.out / (name + ".part")
                with open(part, "w") as f:
                    f.write(text)
                    f.flush()
                    os.fsync(f.fileno())
                part.replace(self.out / name)


def main():
    for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):                    # also when started from a script, or its window is closed
        signal.signal(sig, signal.default_int_handler)
    site = Path(os.environ.get("SMP_SITE", ""))
    if not (site / "index.html").is_file():
        sys.exit("SMP_SITE: the built client to drive with")
    real = WORKDIR / "smp" / "smp" / "private" / "cars-geometry.json"
    note = os.environ.get("SMP_DRIVE_NOTE", "")
    s = dd.DriveStack(site, manual=True)
    laps, rival, sent, end = None, None, 0.0, time.time() + float(os.environ.get("SMP_DRIVE_SECONDS", "1e9"))
    try:
        print("starting (two to four minutes: it builds twelve tracks) ...", flush=True)
        s.start()
        s.race_config({"drift-trial": True, "instances": 1, "medals": True, "menus": {"cards": True}})   # (one copy of each track: a quicker start)
        race = s.start_race(geometry=real if real.is_file() else None)
        laps = Laps(race)
        while not race.test("state", "race-game")["built"]:
            time.sleep(1)
        print(TEXT.format(base=s.base, note=f"\n  {note}\n" if note else "", **titles(), **cars()), flush=True)
        threading.Thread(target=dd.typed, args=(s,), daemon=True).start()
        while time.time() < end:
            try:
                laps.look()
                on = race.test("state", "race")["players"]
                if dd.ME not in on and time.time() > sent + 8 and any(p.get("name") == dd.ME for p in dd.online(s)):
                    time.sleep(3)
                    s.procs["velocity"].send(f"send {dd.ME} race")
                    sent = time.time()
                g = race.test("state", "race-game")
                track = dd.forming(g)
                if track:
                    rival = rival or Rival(race, s.procs["velocity"], s.ports["velocity"], dd.OTHER)
                    rival.join(track)
                elif rival and g["runs"].get(dd.OTHER, {}).get("carId", -1) >= 0:
                    rival.step(g["runs"][dd.OTHER])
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
        for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):                 # the laps first, and nothing cuts this short (as drive_drift.py)
            signal.signal(sig, signal.SIG_IGN)
        if laps:
            laps.look()
            if laps.laps:
                laps.save()
        dd.say("\nstopping ...")
        try:
            if rival:
                rival.close()
        finally:
            s.stop()
        dd.say(f"your laps: {laps.out}" if laps and laps.laps else "no lap was driven.")
        dd.say("stopped.")


if __name__ == "__main__":
    main()
