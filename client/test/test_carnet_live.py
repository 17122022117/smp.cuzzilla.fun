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
import struct
import time
from pathlib import Path

import pytest
import yaml

import stack as stack_mod
from mcclient import McClient
from qol_fixtures import Console

SMP = Path(__file__).resolve().parents[2]
# the protocol version, from the netcode itself (a hard-coded 6 went stale with protocol 7)
NET_VERSION = int(re.search(r"VERSION = (\d+);", (SMP / "cars/net/src/main/java/fun/cuzzilla/smp/cars/net/Net.java").read_text()).group(1))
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


def unwatched(exact):
    """A car's exact bytes without rockTimer: a stopwatch (how long an empty car has rocked on the spot) that starts anew
    whenever a car is woken (CarState.wake), so also when it comes back. It stands at 0 or not when the car is saved,
    depending on how long its driver sat still before getting out. Every other bit counts."""
    b = bytes.fromhex(exact)
    assert b[0] == 3, "CarState's format changed: is rockTimer still where this looks?"
    at = 2 + (13 + 3 * b[1] + 11) * 8 + 4 + 4 + 1 + 5 * 8       # (CarState.encode, up to the gearbox's part)
    assert 0 <= struct.unpack(">d", b[at:at + 8])[0] <= 3
    return (b[:at] + b[at + 8:]).hex()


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

    def __init__(self, c: McClient, gas: float, brake: float, car: int = 0, idle: bool = False):
        self.c, self.info, self.done, self.sent, self.got, self.state = c, [], None, 0, 0, None
        self.t0 = time.time()
        cp = f"{CLASSES / 'main'}:{CLASSES / 'test'}"
        self.p = subprocess.Popen([stack_mod.JAVA, "-cp", cp, "fun.cuzzilla.smp.cars.net.LiveDriver", str(FLOOR), str(gas), str(brake),
                                   str(car), "idle" if idle else "drive"],
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
        c.on_payload = self.to_driver
        # the client already said hello in this session (and so was already told which cars it sees): hand the driver
        # those S_ADD / S_REMOVE in order (only the last S_ADD when it wants "the first car")
        seen = [p[2] for p in c.payloads if p[1] == "smp:car" and p[2][:1] in (b"\x03", b"\x04")]
        if not car:
            seen = [m for m in seen if m[:1] == b"\x03"][-1:]
        for m in seen:
            self.to_driver("smp:car", m)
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
                self.info.append(f"{time.time() - self.t0:6.2f} {line}")      # (seconds since this driver started)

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
        m = re.search(r"adds (\d+) snaps (\d+) seats (\d+) reports (\d+) corrections (\d+) at (\S+) (\S+) (\S+)"
                      r" tows (\d+) joints (\d+) ends (\d+) agreed (\d+) replays (\d+) cars (\S*)", self.done)
        seen = {int(c.split(":")[0]): [float(x) for x in c.split(":")[1:]] for c in m[14].split(",") if c}
        return {"adds": int(m[1]), "snaps": int(m[2]), "reports": int(m[4]), "corrections": int(m[5]),
                "at": [float(m[6]), float(m[7]), float(m[8])], "tows": int(m[9]), "joints begun": int(m[10]), "joints ended": int(m[11]),
                "joint states as predicted": int(m[12]), "replayed": int(m[13]), "cars as drawn": seen}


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
    # root + 2 seats; the click boxes are a row of 4 to 6 by the body's length since 8a3cf555 (the sedan: 5)
    assert kinds == ["interaction"] * 5 + ["item_display"] * 3, kinds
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
    # first as a browser with an older cached client: the survival layer is told once (Rules.mismatched, counted by
    # the test hook) and gets not one car message, whatever it sends
    t2 = time.time()
    driver.plugin("smp:car", bytes([0, 0, 0, 0, 3]))                 # C_HELLO, an old version: not the server's
    wait(lambda: cars(s)["net"]["outdated"] == 1)
    driver.plugin("smp:car", bytes([0, 0, 0, 0, 2]))
    driver.plugin("smp:car", bytes([2, 1, 255]))                      # C_ENTER car 1, any seat: not read
    time.sleep(1.5)
    assert car_msgs(t2) == [], f"an outdated client got car messages: {car_msgs(t2)}"
    assert cars(s)["net"]["outdated"] == 1, "told once"
    REPORT["outdated client"] = {"car messages": 0, "told": 1}
    t2 = time.time()
    driver.plugin("smp:car", bytes([0, 0, 0, 0, NET_VERSION]))       # C_HELLO, the server's own version (Net.VERSION)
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
    # (dropped 1: the C_ENTER it sent while it was an outdated client, above)
    assert after["accepted"] >= res["reports"] - 2 and after["dropped"] == 1 and after["malformed"] == 0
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
    assert unwatched(cars(s)["restored"][uuid]) == unwatched(saved), "restored bit for bit, before any step"
    time.sleep(4)
    again = cars(s)["cars"][0]
    assert unwatched(again["exact"]) == unwatched(saved), f"a car at rest is the same car 4 s after it came back: mode {again['mode']}"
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
    assert unwatched(cars(s)["restored"][uuid]) == unwatched(saved), "restored bit for bit after a restart, before any step"
    time.sleep(4)
    again = cars(s)["cars"]
    assert unwatched(again[0]["exact"]) == unwatched(saved), f"a car at rest is the same car 4 s after a restart: mode {again[0]['mode']}"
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


def test_pushing_on_a_real_server(env):
    """Two clients that speak smp:car, two cars nose to tail: a driver pushes an empty car, then a car whose driver sits
    in it and touches nothing (the two cars are then one simulation on the server and both clients predict it)."""
    s = env
    con = s.console
    con.test("echo")
    pusher = join(s, DRIVER, ("smp:car",))
    time.sleep(4.5)
    other = join(s, WATCHER, ("smp:car",))
    for c in (pusher, other):
        con.run(f"gamemode creative {c.name}")
    x, z = SPOT[0], SPOT[2] + 200                    # fresh ground, away from the first test's car
    tp(s, pusher, x, FLOOR, z)                       # yaw 0: looking along +z
    tp(s, other, x + 4, FLOOR, z + 6)
    time.sleep(2)
    a = con.test("state", "car-spawn", DRIVER)["car"]              # 4 blocks ahead of the pusher
    tp(s, pusher, x, FLOOR, z + 8)
    time.sleep(0.5)
    b = con.test("state", "car-spawn", DRIVER)["car"]              # 8 blocks further on, the same way round
    tp(s, pusher, x - 3, FLOOR, z + 2)
    time.sleep(2)

    def car(i):
        return [c for c in cars(s)["cars"] if c["car"] == i][0]

    def apart(drawn, i):
        c = car(i)
        return max(abs(c["x"] - drawn[i][0]), abs(c["y"] - drawn[i][1]), abs(c["z"] - drawn[i][2]))
    a0, b0 = car(a), car(b)
    gap = b0["z"] - a0["z"]
    assert abs(b0["x"] - a0["x"]) < 0.01 and 7.9 < gap < 8.1, (a0, b0)
    net0 = cars(s)["net"]
    before = cars(s)

    # ---- an empty car
    d = Drive(pusher, gas=3, brake=3, car=a)
    d.state = lambda: cars(s)
    res = d.finish()
    time.sleep(1)
    after = cars(s)
    a1, b1 = car(a), car(b)
    REPORT["push an empty car"] = {
        "pusher's client": res, "server": after["net"], "driver info": d.info[:8],
        "pusher moved (blocks)": round(a1["z"] - a0["z"], 2), "pushed car moved (blocks)": round(b1["z"] - b0["z"], 2),
        "corrections": after["corrected"] - before["corrected"],
        "pusher's car: client and server apart at the end (blocks)": apart(res["cars as drawn"], a),
        "pushed car: as the pusher drew it and the server's, apart at the end (blocks)": apart(res["cars as drawn"], b)}
    assert after["net"]["tows"] > net0["tows"] and res["tows"] >= 1, "the server handed the empty car to the pusher"
    assert after["corrected"] == before["corrected"] and res["corrections"] == 0, "pushing an empty car is never corrected, live too"
    assert after["dropped"] == before["dropped"] and after["malformed"] == 0
    assert b1["z"] - b0["z"] > 3, f"the empty car was pushed along: {b1['z'] - b0['z']}"
    assert b1["z"] - a1["z"] > 3.5, "and never through"
    assert apart(res["cars as drawn"], a) < 1e-3
    assert apart(res["cars as drawn"], b) < 0.05, "the pushed car stands where the pusher's screen has it"

    # ---- a car with a driver in it who touches nothing
    car(b)
    wait(lambda: car(a)["mode"] == 4 and car(b)["mode"] == 4, 30, 0.5)       # both asleep
    a1, b1 = car(a), car(b)
    tp(s, other, b1["x"] + 3, FLOOR, b1["z"])         # (getting in needs to be within 6 blocks)
    time.sleep(1)
    # The pusher's next driver is a fresh process that is handed the S_ADDs of this session; a real client would know
    # where its own drive left both cars. Out of sight and back: the server tells it again, with where they stand now.
    # SMP_CARNET_STALE=1 leaves this out: the pusher's picture of the other car is then 8 blocks stale, it "touches" it
    # at once, and the server must correct that (until 2026-12-22 it was accepted: 16 m/s from rest, through the car).
    STALE = os.environ.get("SMP_CARNET_STALE") == "1"
    if not STALE:
        seen_before = sum(1 for p in pusher.payloads if p[1] == "smp:car" and p[2][:1] == b"\x03")
        tp(s, pusher, a1["x"] + 300, FLOOR, a1["z"])
        wait(lambda: sum(1 for p in pusher.payloads if p[1] == "smp:car" and p[2][:1] == b"\x04") >= 2, 15)
        tp(s, pusher, a1["x"] - 3, FLOOR, a1["z"])
        wait(lambda: sum(1 for p in pusher.payloads if p[1] == "smp:car" and p[2][:1] == b"\x03") >= seen_before + 2, 15)
        time.sleep(1)
    before = cars(s)
    sitter = Drive(other, gas=0, brake=13, car=b, idle=True)
    wait(lambda: car(b)["driver"] != 0, 10)
    time.sleep(1.5)
    d = Drive(pusher, gas=3.5, brake=3, car=a)
    track = []                                       # both cars on the server, 4 times a second (where it went wrong)

    def sample():
        while d.done is None and len(track) < 200:
            c2 = cars(s)
            row = {c["car"]: round(c["z"], 2) for c in c2["cars"] if c["car"] in (a, b)}
            track.append((round(time.time() - d.t0, 2), row.get(a), row.get(b), c2["corrected"]))
            time.sleep(0.25)
    threading.Thread(target=sample, daemon=True).start()
    res = d.finish()
    sat = sitter.finish()
    time.sleep(1)
    after = cars(s)
    a2, b2 = car(a), car(b)
    REPORT["push a car whose driver touches nothing"] = {
        "pusher's client": res, "pushed driver's client": sat, "server": after["net"], "pusher info": d.info[:8], "pushed driver info": sitter.info[:8],
        "pusher moved (blocks)": round(a2["z"] - a1["z"], 2), "pushed car moved (blocks)": round(b2["z"] - b1["z"], 2),
        "corrections": after["corrected"] - before["corrected"], "messages dropped": after["dropped"] - before["dropped"],
        "pusher's car: its client and the server apart at the end (blocks)": apart(res["cars as drawn"], a),
        "pushed car: its driver's client and the server apart at the end (blocks)": apart(sat["cars as drawn"], b),
        "pusher info (all, seconds)": d.info, "pushed driver info (all, seconds)": sitter.info,
        "server z of (pusher, pushed) and corrections so far, by seconds since the pusher started": track}
    if STALE:
        assert after["corrected"] > before["corrected"], "a touch with a car that is not there is corrected"
        assert a2["z"] < b2["z"] - 3.5, f"and the server's car never went through the other: {a2['z']} / {b2['z']}"
        pusher.close()
        other.close()
        return
    n0, n1 = before["net"], after["net"]
    assert n1["jointsBegun"] > n0["jointsBegun"] and n1["jointsEnded"] > n0["jointsEnded"], "the two cars were one simulation, and it ended"
    assert res["joints begun"] >= 1 and sat["joints begun"] >= 1 and res["joints ended"] >= 1 and sat["joints ended"] >= 1
    # (the sitter may be handed the empty car standing at its bumper until that car gets its own driver: that is the
    # only hand-over there may be)
    assert res["tows"] == 0, "a car with a driver is not handed to the pusher"
    assert n1["tows"] - n0["tows"] == sat["tows"] <= 1, (n0, n1, sat["tows"])
    assert n1["takeovers"] == n0["takeovers"]
    assert after["corrected"] == before["corrected"] and res["corrections"] == 0 and sat["corrections"] == 0, "nobody is corrected"
    assert after["malformed"] == 0
    assert b2["z"] - b1["z"] > 3, f"the car was pushed along with its driver in it: {b2['z'] - b1['z']}"
    assert b2["z"] - a2["z"] > 3.5, "and never through"
    assert apart(res["cars as drawn"], a) < 1e-3 and apart(sat["cars as drawn"], b) < 1e-3
    assert n1["jointLateSteps"] - n0["jointLateSteps"] <= 60, "both drivers' inputs were there for (nearly) every step"
    pusher.close()
    other.close()
