"""Somebody to race against, without a second browser: a player over a raw connection (mcclient) whose car is driven by the
server's CarBot along the track's middle, as fast as its bends allow. For the slipstream's test and the drive by hand."""
import math
import time

from mcclient import McClient


class Rival:
    """`pace`: its speed, as a share of what the bends and its car allow."""

    def __init__(self, race, velocity, port: int, name: str, pace=0.92, grip=15.0, brake=9.0, top=34.0):
        self.race, self.name, self.pace = race, name, pace
        self.grip, self.brake, self.top = grip, brake, top
        self.client = McClient(port, name)
        if not self.client.loaded.wait(60):
            raise RuntimeError(f"{name} did not get in: {self.client.kicked}")
        self.pts, self.i, self.track = None, 0, None
        self.limit = 99.0                                      # never faster than this (b/s): to stay just ahead of somebody
        velocity.send(f"send {name} race")
        deadline = time.time() + 60
        while name not in race.test("state", "race")["players"]:
            if time.time() > deadline:
                raise RuntimeError(f"{name} never reached the racing server")
            time.sleep(0.5)
        time.sleep(1)
        self.race.test("state", "car-bot", name, "on")

    def run(self):
        return self.race.test("state", "race-game")["runs"].get(self.name)

    def join(self, track: str):
        """Into the race that is forming on this track, and ready."""
        self.race.test("state", "race-do", self.name, "open", track)
        deadline = time.time() + 30
        while not (self.race.test("state", "car-bot", self.name).get("driving")):
            if time.time() > deadline:
                raise RuntimeError(f"{self.name} never got its car")
            time.sleep(0.3)
        self.plan(track)
        self.race.test("state", "race-do", self.name, "ready")

    def plan(self, track: str):
        """The speed at every point: what the bend there allows, less where a slower one comes up."""
        if self.track == track:
            return
        self.pts = self.race.test("state", "race-path", track, 0, 2.0)["points"]
        n = len(self.pts)
        self.v = [min(self.top, math.sqrt(self.grip / max(1e-4, abs(p[4])))) for p in self.pts]
        for k in range(2 * n - 1, -1, -1):
            a, b = self.pts[k % n], self.pts[(k + 1) % n]
            d = math.hypot(b[0] - a[0], b[2] - a[2])
            self.v[k % n] = min(self.v[k % n], math.sqrt(self.v[(k + 1) % n] ** 2 + 2 * self.brake * d))
        self.track, self.i = track, 0

    def along(self, r) -> int:
        """Which of the track's points (every 2 blocks) this run is at."""
        return min(range(len(self.pts)), key=lambda k: (self.pts[k][0] - r["x"]) ** 2 + (self.pts[k][2] - r["z"]) ** 2)

    def stay_ahead_of(self, mine, blocks=12.0, least=6.0) -> float:
        """Slower when the other car falls back, as fast as it can when that one is close. Returns the gap in blocks, + = the rival is ahead."""
        his, n = self.run(), len(self.pts)
        gap = 2.0 * ((self.along(his) - self.along(mine) + n // 2) % n - n // 2)
        self.limit = max(least, mine["speed"] + (blocks - gap) * 0.7)
        return gap

    def step(self, r=None):
        """One look and one move; call it 10 to 20 times a second."""
        r = r or self.run()
        if not r or r.get("carId", -1) < 0 or self.pts is None:
            return None
        n, x, z, v = len(self.pts), r["x"], r["z"], r["speed"]
        near = min(range(n), key=lambda k: (self.pts[k][0] - x) ** 2 + (self.pts[k][2] - z) ** 2)
        k, along, ahead = near, 0.0, 6 + 0.45 * v
        while along < ahead:
            a, b = self.pts[k % n], self.pts[(k + 1) % n]
            along += math.hypot(b[0] - a[0], b[2] - a[2])
            k += 1
        t = self.pts[k % n]
        yaw = math.radians(r["yaw"])
        fx, fz = -math.sin(yaw), math.cos(yaw)
        dx, dz = t[0] - x, t[2] - z
        angle = math.atan2(dx * fz - dz * fx, max(0.1, dx * fx + dz * fz))        # + = to the left
        want = min(self.limit, self.pace * self.v[(near + int(0.1 * v / 2)) % n])
        self.race.test("state", "car-bot", self.name, "drive", 1 if v < want else 0.2 if v < want + 1 else 0,
                       round(max(-1.0, min(1.0, -1.6 * angle)), 3), 0 if v < want + 1.5 else min(1, 0.2 * (v - want)))
        return r

    def close(self):
        self.client.close()
