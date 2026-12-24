"""The car lab and what the car sheets need (qol/test_car_sheets.py): cars put into the world by the client itself
(SmpCarLabHook: window.__smpCarLab, only on a page from this machine), a camera, picture checks. The pictures show other
people's models: they stay in the (gitignored) stack folder."""
import io
import json
import math

import numpy as np
from PIL import Image

from gun_sheets import look

VIEW = (1280, 720)
FOV = 70.0                       # vertical, the game's default


class Lab:
    """One browser player whose client draws lab cars; the player is the camera (spectator, HUD off)."""

    def __init__(self, qol, driver):
        self.qol, self.p, self.page, self.name = qol, driver, driver.g.page, driver.name
        self.cars, self.time, self.seq = [], None, 0
        self.cam = None

    # ---- cars
    def show(self, *cars, time=None, fov=None):
        """cars: dicts as in SmpCarLabHook ("id" is filled in). Returns once they're drawn with their own paint."""
        self.cars = [{"id": i + 1, "ypr": [0, 0, 0], **c} for i, c in enumerate(cars)]
        self.time = time
        self.seq += 1
        self.page.evaluate("s => { window.__smpCarLab = s; }", json.dumps({"seq": self.seq, "time": time, "cars": self.cars, **({"fov": fov} if fov else {})}))
        for _ in range(300):
            s = self.state()
            if s and s.get("seq") == self.seq and len(s["on"]) == len(self.cars) and all(c and c["paint"] for c in s["on"].values()) and not s["loading"] \
                    and s.get("cars") == s["ready"]:
                break
            self.page.wait_for_timeout(100)
        else:
            raise AssertionError(f"lab cars never came up: {self.state()}")
        assert not any(c["failed"] for c in s["on"].values()), [c for c in self.p.g.console if "[smp] car" in c][-5:]
        self.settle()
        return self.state()

    def state(self):
        s = self.page.evaluate("() => window.__smpCars || null")
        return json.loads(s) if s else None

    def settle(self, frames=3):
        self.page.evaluate("n => new Promise(r => { const f = () => n-- > 0 ? requestAnimationFrame(f) : r(); f(); })", frames)

    # ---- camera
    def look(self, eye, at):
        if self.cam != (eye, at):
            look(self.qol, self.name, eye, at)
            self.cam = (eye, at)
            self.page.wait_for_timeout(250)
        self.settle()

    def turn(self, eye, yaw, pitch):
        self.qol.con.run(f"tp {self.name} {eye[0]:.5f} {eye[1] - 1.62:.5f} {eye[2]:.5f} {yaw:.4f} {pitch:.4f}")
        self.cam = None
        self.page.wait_for_timeout(250)
        self.settle()

    def shot(self) -> Image.Image:
        return Image.open(io.BytesIO(self.page.screenshot(timeout=120000))).convert("RGB")


def orbit(centre, dist, yaw, pitch):
    """An eye `dist` from `centre`: yaw 0 = in front of a car with yaw 0 (it faces +z), 90 = its left side."""
    y, p = math.radians(yaw), math.radians(pitch)
    return (centre[0] + math.sin(y) * math.cos(p) * dist, centre[1] + math.sin(p) * dist, centre[2] + math.cos(y) * math.cos(p) * dist)


def project(points, eye, at, view=VIEW, fov=FOV):
    """World points to pixels for an eye looking at `at` (no roll)."""
    e, f = np.asarray(eye, float), np.asarray(at, float) - np.asarray(eye, float)
    f /= np.linalg.norm(f)
    r = np.cross(f, [0, 1, 0])
    r /= np.linalg.norm(r)
    u = np.cross(r, f)
    d = np.asarray(points, float) - e
    z = d @ f
    k = view[1] / 2 / math.tan(math.radians(fov) / 2)
    return np.stack([view[0] / 2 + d @ r / z * k, view[1] / 2 - d @ u / z * k], axis=1)


def changed(a, b, by=14):
    """Where two pictures differ (bool, h x w)."""
    d = np.abs(np.asarray(a, np.int16) - np.asarray(b, np.int16)).max(axis=2)
    return d > by


def magenta(im) -> int:
    """Pixels of the game's missing texture (0xF800F8)."""
    a = np.asarray(im, np.int16)
    return int(((a[..., 0] > 150) & (a[..., 2] > 150) & (a[..., 1] < 40) & (np.abs(a[..., 0] - a[..., 2]) < 12)).sum())


def flicker(shots, mask=None):
    """Pixels that jump between pictures taken a hair's breadth apart, edges left out (an edge moves by a pixel, a z-fight
    jumps inside a plane). Returns (count, bool picture)."""
    s = np.stack([np.asarray(i, np.int16) for i in shots])
    jump = (s.max(axis=0) - s.min(axis=0)).max(axis=2) > 36
    # an edge: a strong step to a neighbour within one picture
    e = np.zeros(jump.shape, bool)       # (grown by a pixel below: a texel edge moves by up to one)
    for a in (s[0], s[-1]):
        gx = np.abs(np.diff(a, axis=1)).max(axis=2) > 24
        gy = np.abs(np.diff(a, axis=0)).max(axis=2) > 24
        e[:, 1:] |= gx
        e[:, :-1] |= gx
        e[1:] |= gy
        e[:-1] |= gy
    from PIL import ImageFilter
    e = np.asarray(Image.fromarray((e * 255).astype(np.uint8)).filter(ImageFilter.MaxFilter(3))) > 0
    # inside a z-fight there are "edges" everywhere: a patch where most of a 5x5 window jumps counts whatever its edges
    j = Image.fromarray((jump * 255).astype(np.uint8))
    dense = np.asarray(j.filter(ImageFilter.BoxBlur(2))) > 110
    bad = (jump & ~e) | (jump & dense)
    if mask is not None:
        bad &= mask
    return int(bad.sum()), bad
