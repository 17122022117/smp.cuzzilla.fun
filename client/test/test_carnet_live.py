"""Cars, live: the real smp-polish CarNet on a real Paper server behind the real Velocity, no browser.

Two bare protocol clients (mcclient.py) join through Velocity: a vanilla observer that knows nothing about cars, and a
driver whose smp:car plugin messages are produced by the real client-side netcode (Predictor + the physics core,
cars/net LiveDriver, a JVM beside the test). Checks: a car placed by the test hook, what the vanilla observer is told,
tracking and untracking, a scripted drive over the real plugin channel with no corrections and the same end position on
both sides, the exact state across a chunk unload and across a server restart.

Its own stack (Paper + Velocity only; the gateway is not in this path). The numbers it measures are printed (-s) and
written to client/test/<stack>/carnet-live.json.
"""
from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
import threading
import time
from pathlib import Path

import pytest
import yaml

import stack as stack_mod
from mcclient import McClient
from qol_fixtures import Console

SMP = Path(__file__).resolve().parents[2]
CLASSES = SMP / "smp" / "polish" / "build" / "classes" / "java"
FLOOR = -60                       # the top of the grass in Minecraft's default flat world
SPOT = (1000.5, FLOOR, 1000.5)    # away from the spawn, untouched ground
DRIVER, WATCHER = "smptester", "smpwatcher"
REPORT: dict = {}


class CarStack(stack_mod.Stack):
    def write_configs(self):
        super().write_configs()
        paper = stack_mod.STACK / "paper"
        props = (paper / "server.properties").read_text() + "level-name=carnet\n"
        (paper / "server.properties").write_text(props)
        for suffix in ("", "_nether", "_the_end"):
            shutil.rmtree(paper / f"carnet{suffix}", ignore_errors=True)
        cfg = yaml.safe_load(self.private.read_text()) or {}
        cfg["cars"] = {"enabled": True}
        self.private.write_text(yaml.safe_dump(cfg, sort_keys=False))

    def start_paper(self):
        self.procs["paper"] = stack_mod.Proc(
            "paper", [stack_mod.JAVA, "-Xms1G", "-Xmx3G", "-jar", str(stack_mod.STACK / "jars" / "paper.jar"), "--nogui"],
            stack_mod.STACK / "paper", env=dict(os.environ, SMP_POLISH_PRIVATE=str(self.private), SMP_POLISH_TEST="1"), stdin=True)
        self.procs["paper"].wait_for("Done (", timeout=600)
        self.console = Console(self.procs["paper"])

    def start(self):
        stack_mod.STACK.mkdir(exist_ok=True)
        stack_mod.fetch_jars()
        self.write_configs()
        self.start_paper()
        self.start_velocity()


@pytest.fixture(scope="module")
def env():
    subprocess.run([str(stack_mod.POLISH / "gradlew"), "-q", "jar", "testClasses"], cwd=stack_mod.POLISH, check=True,
                   env=dict(os.environ, JAVA_HOME=stack_mod.JAVA_HOME))
    s = CarStack(Path("."))
    s.start()
    try:
        yield s
    finally:
        s.stop()
        (stack_mod.STACK / "carnet-live.json").write_text(json.dumps(REPORT, indent=1))
        print("\nCARNET LIVE " + json.dumps(REPORT, indent=1))


def join(s, name, channels=()):
    c = McClient(s.ports["velocity"], name, channels)
    c.loaded.wait(60)
    time.sleep(1.5)                                  # a bad packet gets the client kicked a moment later
    if c.trace is not None:
        (stack_mod.STACK / f"trace-{name}.txt").write_text("\n".join(map(str, c.trace)))
    assert c.loaded.is_set() and not c.closed, f"{name} did not get into the world: {c.kicked} {c.events[-3:]}"
    return c


def tp(s, c, x, y, z, yaw=0):
    s.console.run(f"tp {c.name} {x} {y} {z} {yaw} 0")
    deadline = time.time() + 10
    while time.time() < deadline:
        if c.pos and abs(c.pos[0] - x) < 0.01 and abs(c.pos[2] - z) < 0.01:
            return
        time.sleep(0.05)
    raise AssertionError(f"{c.name} was not teleported: {c.pos}")


def cars(s) -> dict:
    return s.console.test("state", "cars")


def wait(what, timeout=15, every=0.1):
    deadline = time.time() + timeout
    while time.time() < deadline:
        v = what()
        if v:
            return v
        time.sleep(every)
    raise AssertionError("timed out")


def per_second(c, t0, t1, ids) -> dict:
    out: dict[str, float] = {}
    for e in c.since(t0):
        if e[0] <= t1 and e[1] not in ("add", "remove", "passengers", "closed") and e[2] in ids:
            out[e[1]] = out.get(e[1], 0) + 1
    return {k: round(v / (t1 - t0), 1) for k, v in sorted(out.items())}


class Drive:
    """The real client netcode (LiveDriver, its own JVM) wired to a protocol client's smp:car channel."""

    def __init__(self, c: McClient, gas: float, brake: float):
        self.c, self.info, self.done, self.sent, self.got, self.state = c, [], None, 0, 0, None
        cp = f"{CLASSES / 'main'}:{CLASSES / 'test'}"
        self.p = subprocess.Popen([stack_mod.JAVA, "-cp", cp, "fun.cuzzilla.smp.cars.net.LiveDriver", str(FLOOR), str(gas), str(brake)],
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
        c.on_payload = self.to_driver
        # the client already said hello in this session (and so already got the car's S_ADD): hand the driver that one
        adds = [p[2] for p in c.payloads if p[1] == "smp:car" and p[2][:1] == b"\x03"]
        if adds:
            self.to_driver("smp:car", adds[-1])
        threading.Thread(target=self.pump, daemon=True).start()

    def to_driver(self, channel, data):
        if channel == "smp:car" and self.p.poll() is None:
            self.got += 1
            try:
                self.p.stdin.write("S " + data.hex() + "\n")
                self.p.stdin.flush()
            except OSError:
                pass

    def pump(self):
        for line in self.p.stdout:
            line = line.strip()
            if line.startswith("C "):
                self.sent += 1
                self.c.plugin("smp:car", bytes.fromhex(line[2:]))
            elif line.startswith("DONE"):
                self.done = line
            elif line:
                self.info.append(line)

    def finish(self, timeout=40):
        try:
            wait(lambda: self.done or self.p.poll() is not None, timeout)
        except AssertionError:
            self.p.kill()
            raise AssertionError(f"the driver never finished: {self.state() if self.state else ''} sent {self.sent}, got {self.got}, said {self.info}, "
                                 f"channels seen {sorted({p[1] for p in self.c.payloads})}") from None
        self.p.wait(10)
        self.c.on_payload = None
        assert self.done, f"the driver never finished: {self.info}"
        m = re.search(r"adds (\d+) snaps (\d+) seats (\d+) reports (\d+) corrections (\d+) at (\S+) (\S+) (\S+)", self.done)
        return {"adds": int(m[1]), "snaps": int(m[2]), "reports": int(m[4]), "corrections": int(m[5]),
                "at": [float(m[6]), float(m[7]), float(m[8])]}


def test_a_car_on_a_real_server(env):
    s = env
    con = s.console
    for cmd in ("difficulty peaceful", "gamerule spawn_mobs false", "kill @e[type=!player]"):
        con.run(cmd)
    con.test("echo")
    watcher = join(s, WATCHER)                       # vanilla: registers no channel
    time.sleep(4.5)                                  # (Velocity's login rate limit is per address)
    driver = join(s, DRIVER, ("smp:car",))
    for c in (watcher, driver):
        con.run(f"gamemode creative {c.name}")
    tp(s, driver, *SPOT)
    tp(s, watcher, SPOT[0] + 3, SPOT[1], SPOT[2] - 6)
    time.sleep(2)

    # ---- a car placed by the test hook: what a vanilla client is told
    t0 = time.time()
    made = con.test("state", "car-spawn", DRIVER)
    adds = wait(lambda: len(watcher.since(t0, "add")) >= 6 and watcher.since(t0, "add"))
    time.sleep(3)
    adds = watcher.since(t0, "add")
    kinds = sorted(a[3] for a in adds)
    ids = {a[2] for a in adds}
    assert kinds == ["interaction"] * 3 + ["item_display"] * 3, kinds          # root + 2 seats, 3 click boxes
    assert made["entity"] in ids
    REPORT["placed"] = {"entities": kinds, "vanilla packets per second at rest": per_second(watcher, t0 + 1, t0 + 3, ids),
                        "smp:car messages to the vanilla client": sum(1 for p in watcher.payloads if p[1] == "smp:car")}
    assert not any(p[1] == "smp:car" for p in watcher.payloads), "a client that never said hello gets no car messages"
    before = cars(s)
    assert len(before["cars"]) == 1 and before["cars"][0]["speed"] < 0.01

    # ---- untrack and track again
    t1 = time.time()
    tp(s, watcher, SPOT[0] + 300, SPOT[1], SPOT[2])
    gone = wait(lambda: {i for e in watcher.since(t1, "remove") for i in e[2]} >= ids)
    t2 = time.time()
    tp(s, watcher, SPOT[0] + 3, SPOT[1], SPOT[2] - 6)
    wait(lambda: {a[2] for a in watcher.since(t2, "add")} >= ids)
    back = {a[2] for a in watcher.since(t2, "add")} & ids
    assert back == ids, "the same entities come back into view"
    assert len(cars(s)["cars"]) == 1
    REPORT["untrack / track"] = {"removed": len(ids), "added again": len(back)}

    # ---- the same for a client that speaks smp:car: REMOVE when the car leaves its view, ADD when it is back
    def car_msgs(since):
        return [p[2][0] for p in driver.payloads if p[1] == "smp:car" and p[0] >= since]
    t2 = time.time()
    driver.plugin("smp:car", bytes([0, 0, 0, 0, 1]))                 # C_HELLO, version 1
    wait(lambda: 3 in car_msgs(t2))                                   # S_HELLO (0), then S_ADD (3) for the car it sees
    assert car_msgs(t2)[0] == 0
    t2 = time.time()
    tp(s, driver, SPOT[0] + 300, SPOT[1], SPOT[2])
    wait(lambda: 4 in car_msgs(t2))                                   # S_REMOVE
    t2 = time.time()
    tp(s, driver, *SPOT)
    wait(lambda: 3 in car_msgs(t2))                                   # S_ADD again
    REPORT["untrack / track"]["smp:car client"] = "REMOVE on leaving, ADD on coming back"
    time.sleep(1)

    # ---- a scripted driver over the real plugin channel
    t3 = time.time()
    d = Drive(driver, gas=4, brake=3)
    d.state = lambda: cars(s)
    res = d.finish()
    t4 = time.time()
    time.sleep(1)
    after = cars(s)
    car = after["cars"][0]
    REPORT["drive"] = {"driver's client": res, "server": after, "driver info": d.info[:6],
                       "smp:car messages client → server": d.sent, "server → client": d.got,
                       "vanilla packets per second while it drives": per_second(watcher, t3 + 2, t3 + 5, ids),
                       "passengers packets": [e[2:] for e in watcher.since(t3, "passengers")][:6],
                       "smp:car messages to the vanilla client": sum(1 for p in watcher.payloads if p[1] == "smp:car")}
    assert res["adds"] == 1 and res["reports"] > 50
    assert after["corrected"] == 0 and res["corrections"] == 0, "an honest drive is never corrected, live too"
    assert after["accepted"] >= res["reports"] - 2 and after["dropped"] == 0 and after["malformed"] == 0
    dist = ((car["x"] - before["cars"][0]["x"]) ** 2 + (car["z"] - before["cars"][0]["z"]) ** 2) ** 0.5
    assert dist > 15, f"the car drove: {dist}"
    off = max(abs(car["x"] - res["at"][0]), abs(car["y"] - res["at"][1]), abs(car["z"] - res["at"][2]))
    REPORT["drive"]["distance"] = round(dist, 2)
    REPORT["drive"]["client and server apart at the end (blocks)"] = off
    assert off < 1e-3, f"the client's car and the server's car ended {off} apart"
    # the vanilla observer saw the driver sit in the car and the car's entities move
    assert any(driver.entity_id in e[3] for e in watcher.since(t3, "passengers")), "the driver rides a seat"
    # ... and the car's entities move, as ordinary entity moves, until it is out of the observer's view
    start = [a for a in adds if a[2] == made["entity"]][0][4]
    last = watcher.where(made["entity"])
    seen_far = ((last[0] - start[0]) ** 2 + (last[2] - start[2]) ** 2) ** 0.5
    REPORT["drive"]["root entity as vanilla saw it: blocks moved before it left view"] = round(seen_far, 1)
    REPORT["drive"]["root entity events (first 12)"] = [e[1:] for e in watcher.since(t3) if len(e) > 2 and e[2] == made["entity"]][:12]
    assert seen_far > 10, f"the car's root entity moved for a vanilla client: {seen_far}"

    # ---- the chunk unloads and comes back: the exact state
    # What is compared: the bytes written when the car was shelved, against the bytes of the car right after it came
    # back and before any step (bit for bit), and against the car a few seconds later (a car at rest stays asleep: a
    # car that moved by itself on every reload would creep over a month).
    car = wait(lambda: [c for c in cars(s)["cars"] if c["mode"] == 4], 20, 0.5)[0]      # asleep: nothing moves it now
    uuid, asleep = car["uuid"], car["exact"]
    at = (car["x"], car["y"], car["z"])
    t5 = time.time()
    tp(s, driver, SPOT[0] + 600, SPOT[1], SPOT[2])
    tp(s, watcher, SPOT[0] + 600, SPOT[1], SPOT[2] + 3)
    wait(lambda: not cars(s)["cars"], 60, 1)
    shelved = time.time() - t5
    saved = cars(s)["saved"][uuid]
    assert saved == asleep, "the bytes saved are the sleeping car's"
    tp(s, driver, at[0] + 4, FLOOR, at[2])
    tp(s, watcher, at[0] + 4, FLOOR, at[2] + 3)
    wait(lambda: cars(s)["cars"], 30, 0.5)
    assert cars(s)["restored"][uuid] == saved, "restored bit for bit, before any step"
    time.sleep(4)
    again = cars(s)["cars"][0]
    assert again["exact"] == saved, f"a car at rest is the same car 4 s after it came back: mode {again['mode']}"
    REPORT["chunk unload"] = {"shelved after (s)": round(shelved, 1), "bytes compared": len(saved) // 2,
                              "saved = restored before any step (bit for bit)": True, "still the same bytes 4 s later": True}

    # ---- the server restarts
    driver.close()
    watcher.close()
    time.sleep(1)
    s.procs["paper"].stop("stop", timeout=90)
    s.start_paper()
    con = s.console
    con.test("echo")
    watcher = join(s, WATCHER)
    time.sleep(4.5)
    driver = join(s, DRIVER, ("smp:car",))
    wait(lambda: cars(s)["cars"], 30, 0.5)
    assert cars(s)["restored"][uuid] == saved, "restored bit for bit after a restart, before any step"
    time.sleep(4)
    again = cars(s)["cars"]
    assert again[0]["exact"] == saved, f"a car at rest is the same car 4 s after a restart: mode {again[0]['mode']}"
    t6 = time.time()
    d = Drive(driver, gas=1.5, brake=2)
    res = d.finish()
    time.sleep(1)
    after = cars(s)
    car = after["cars"][0]
    off = max(abs(car["x"] - res["at"][0]), abs(car["y"] - res["at"][1]), abs(car["z"] - res["at"][2]))
    REPORT["restart"] = {"saved = restored before any step (bit for bit)": True, "still the same bytes 4 s later": True, "drive after": res, "server": after, "driver info": d.info[:6],
                         "client and server apart at the end (blocks)": off}
    assert after["corrected"] == 0 and res["corrections"] == 0 and off < 1e-3
    assert len(watcher.since(t6 - 30, "add")) >= 6
    driver.close()
    watcher.close()
