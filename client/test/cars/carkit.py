"""What the driving tests share: the client's own car state (SmpCarDebug: window.__smpCar, window.__smpCarTrace), the
server's (the netcode's test hook), keys, pictures."""
from __future__ import annotations

import json
import math
import time
from pathlib import Path

from qol_fixtures import GROUND


def state(d) -> dict | None:
    """The page's car state this frame (None before the channel is up)."""
    s = d.g.js("() => window.__smpCar || null")
    return json.loads(s) if s else None


def wait(what, timeout=20.0, every=0.1, why="timed out"):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        last = what()
        if last:
            return last
        time.sleep(every)
    raise AssertionError(why() if callable(why) else why)


def server(env) -> dict:
    return env.con.test("state", "cars")


def spawn(env, player: str, model: str, ahead: float = 6) -> dict:
    return env.con.test("state", "car-spawn", player, model, ahead, timeout=60)


def hands_off(d):
    """Every driving key up: a case that failed with a pedal down must not drive (or walk) the next one."""
    for k in ("w", "s", "a", "d", "Space", "Shift", "h"):
        d.page.keyboard.up(k)


def place(env, d, x, z, yaw=0.0, pitch=0.0):
    """A player standing at x, z on the flat world's ground, looking along yaw. The game has the mouse first: taking
    it afterwards can turn the view (seen: the first capture of a session left the player looking at the sky, and
    their click on the car then met nothing)."""
    hands_off(d)
    if not d.locked():
        d.grab()
    env.con.run(f"tp {d.name} {x} {GROUND} {z} {yaw} {pitch}")
    d.page.wait_for_timeout(600)


def car_of(st: dict, car: int) -> dict | None:
    return next((c for c in st["cars"] if c["id"] == car), None) if st else None


def trace_start(d):
    d.g.js("() => { window.__smpCarTrace = []; }")


def trace_take(d, car: int) -> list[list[float]]:
    rows = d.g.js("() => { const t = window.__smpCarTrace || []; window.__smpCarTrace = null; return t; }")
    return [r for r in rows if r[1] == car]


def smoothness(rows: list[list[float]]) -> dict:
    """How the drawn car moved from frame to frame: the largest change of its on-screen velocity between two frames
    (m/s; the simulator's "jerk" measure), the frame times, the distance."""
    v, dts, jumps = [], [], []
    for a, b in zip(rows, rows[1:]):
        dt = (b[0] - a[0]) / 1000
        if dt <= 0:
            continue
        dts.append(dt)
        v.append([(b[i] - a[i]) / dt for i in (2, 3, 4)])
    for a, b in zip(v, v[1:]):
        jumps.append(math.dist(a, b))
    dist = sum(math.dist(a[2:5], b[2:5]) for a, b in zip(rows, rows[1:]))
    dts_sorted = sorted(dts)
    return {"frames": len(rows), "distance": round(dist, 2),
            "frame ms median": round(dts_sorted[len(dts) // 2] * 1000, 1) if dts else None,
            "frame ms worst": round(dts_sorted[-1] * 1000, 1) if dts else None,
            "largest velocity change in a frame (m/s)": round(max(jumps), 3) if jumps else None,
            "p99 velocity change (m/s)": round(sorted(jumps)[int(len(jumps) * 0.99)], 3) if jumps else None}


def shot(d, folder: Path, name: str):
    """A (private) picture of what this player sees; nothing when no folder was asked for."""
    if not str(folder) or str(folder) == ".":
        return None
    folder.mkdir(parents=True, exist_ok=True)
    p = folder / f"{name}.jpg"
    d.page.screenshot(path=str(p), type="jpeg", quality=80, timeout=120000)
    return p


def strip(d, folder: Path, name: str, frames: int, every_ms: int = 250):
    """A (private) strip of pictures of what this player sees while something happens: name-00.jpg, name-01.jpg ..."""
    out = []
    for i in range(frames):
        out.append(shot(d, folder, f"{name}-{i:02d}"))
        d.page.wait_for_timeout(every_ms)
    return [str(p) for p in out if p]


def clicks(env) -> list[dict]:
    """Every right-click on an entity the server saw since the last ask (the test hook car-clicks)."""
    return env.con.test("state", "car-clicks")["clicks"]


def picks(env) -> list[dict]:
    """Every pick of a car a client sent (C_PICK) and what the server judged, since the last ask (test hook car-picks)."""
    return env.con.test("state", "car-picks")["picks"]


def seats_of(model: str) -> list:
    """The model's seats as the server numbers them (the driver's first): [left, up, forward] from the model's origin."""
    import os
    with open(os.environ["SMP_CARS_GEOMETRY"]) as f:
        seats = json.load(f)["cars"][model]["seats"]
    return [s["pos"] for s in seats if s.get("driver")] + [s["pos"] for s in seats if not s.get("driver")]


def to_door(env, d, car: int, seat: int):
    """Stands the player beside the car at that seat's door, looking at it: the server seats a click by where on the
    car the look lands (the nearest free seat to that point)."""
    row = next(c for c in env.con.test("state", "cars")["cars"] if c["car"] == car)
    num = r"(-?[\d.]+(?:E-?\d+)?)[df]"
    pos = env.con.run(f"data get entity {row['uuid']} Pos", expect=rf"\[{num}, {num}, {num}\]")
    rot = env.con.run(f"data get entity {row['uuid']} Rotation", expect=rf"\[{num}, {num}\]")
    ox, oy, oz, yaw = float(pos.group(1)), float(pos.group(2)), float(pos.group(3)), math.radians(float(rot.group(1)))
    left, up, fwd = seats_of(car_of(state(d), car)["model"])[seat]
    side = 1 if left >= 0 else -1
    out = side * 2.3                                              # (left of the car is +x when it heads along +z)
    x = ox + out * math.cos(yaw) - fwd * math.sin(yaw)
    z = oz + out * math.sin(yaw) + fwd * math.cos(yaw)
    eye = GROUND + 1.62
    pitch = math.degrees(math.atan2(eye - (oy + up + 0.35), 2.3 - abs(left)))
    place(env, d, x, z, yaw=math.degrees(yaw) + 90 * side, pitch=max(-30.0, min(50.0, pitch)))
    d.page.wait_for_timeout(400)


def get_in(d, car: int, seat: int | None = 0, env=None, within: float = 3.0):
    """One right-click on the car in front of the player, as a player in the game does it (the mouse already
    captured), then that seat (the driver's also the wheel) within moments. Never clicks twice. `seat` None = any:
    the player clicks from where they stand; a number = they first walk to that seat's door (needs `env`)."""
    if seat is not None:
        assert env is not None, "a named seat needs env: the player goes to that door first"
        to_door(env, d, car, seat)
    d.grab()
    wait(lambda: d.locked(), 5, why=f"{d.name}: the game never captured the mouse")
    hud = d.g.js("() => window.__smpHud || null")
    looking = json.loads(hud).get("lookat") if hud else None
    if env is not None:
        clicks(env)
    t0 = time.time()
    d.use()

    def why():
        seen = clicks(env) if env is not None else "(not asked)"
        import os
        if os.environ.get("SMP_CAR_SHOTS"):                    # what the player was looking at
            shot(d, Path(os.environ["SMP_CAR_SHOTS"]), f"fail-get-in-{d.name}")
        return (f"{d.name} clicked the car and was not seated within {within} s.\n looking at: {looking}\n clicks the server saw: {seen}"
                f"\n mouse still captured: {d.locked()}\n client: {state(d)}")

    wait(lambda: state(d)["car"] == car and (seat is None or state(d)["seat"] == seat), within, why=why)
    took = time.time() - t0
    if state(d)["seat"] == 0:
        wait(lambda: state(d)["driving"] == car, 5, why=lambda: f"{d.name} never got the wheel (S_DRIVE): {state(d)}")
    return took


def get_out(d):
    d.sneak(True)
    wait(lambda: state(d)["car"] == 0 and state(d)["driving"] == 0, why=lambda: f"{d.name} is still in the car: {state(d)}")
    d.sneak(False)


def stop(d, car: int, timeout: float = 30):
    """Handbrake until the car stands."""
    kb = d.page.keyboard
    for k in ("w", "s", "a", "d"):
        kb.up(k)
    kb.down("Space")
    wait(lambda: car_of(state(d), car)["speed"] < 0.05, timeout, why=lambda: f"the car never stopped: {car_of(state(d), car)}")
    kb.up("Space")


def ask(d, what: str):
    """A request through the client's test hook: "enter <car> <seat>", "exit", "menu"."""
    d.g.js("(w) => { window.__smpCarAsk = w; }", what)


def fill(env, x1, y1, z1, x2, y2, z2, block: str):
    env.con.run(f"fill {int(x1)} {int(y1)} {int(z1)} {int(x2)} {int(y2)} {int(z2)} {block}")


def server_car(env, car: int) -> dict:
    return next(c for c in server(env)["cars"] if c["car"] == car)


def outside(env, name: str, d, car: int, body=(1.1, 2.6, -1.6)) -> dict:
    """Where a player who just left this car stands, in the car's axes: beside or behind it, feet on the ground, never
    on or in it. `body` = half width, nose and tail from the model's origin (generous: the saloon's)."""
    me = env.con.player(name)
    c = car_of(state(d), car)
    yaw = math.radians(c["yaw"])
    dx, dz = me["x"] - c["x"], me["z"] - c["z"]
    # the car's forward is (-sin yaw, cos yaw) (Minecraft's yaw), its left (cos yaw, sin yaw)
    fwd, left = -math.sin(yaw) * dx + math.cos(yaw) * dz, math.cos(yaw) * dx + math.sin(yaw) * dz
    return {"left": round(left, 2), "forward": round(fwd, 2), "above the car's origin": round(me["y"] - c["y"], 2),
            "in the car's footprint": abs(left) < body[0] and body[2] < fwd < body[1]}
