"""Cube-map maths for the title-screen faces: directions, seamless sampling, seam measurement, blur on the sphere.

A cube is a float array (6, n, n, 3), rows from the top. Face order and orientation are the game's own (Panorama /
CubeMapTexture): 0 front, 1 = 90 degrees to the right, 2 back, 3 left, 4 up, 5 down; the bottom of "up" meets the top of 0.
"""
from __future__ import annotations

import numpy as np

_Y = np.array([0.0, 1.0, 0.0])
FRAMES = []                                            # (forward, right, up) of each face, Minecraft axes, yaw 0 = +z
for _t in (0, 90, 180, 270):
    _s, _c = round(np.sin(np.radians(_t))), round(np.cos(np.radians(_t)))
    FRAMES.append((np.array([-_s, 0.0, _c]), np.array([-_c, 0.0, -_s]), _Y))
FRAMES += [(_Y, np.array([-1.0, 0, 0]), np.array([0, 0, -1.0])), (-_Y, np.array([-1.0, 0, 0]), np.array([0, 0, 1.0]))]
F, R, U = (np.array([f[i] for f in FRAMES]) for i in range(3))


def directions(face: int, n: int, pad: int = 0) -> np.ndarray:
    """Unit directions through the pixel centres of a face, optionally with `pad` pixels beyond its edges."""
    a = (np.arange(-pad, n + pad) + 0.5) / n * 2 - 1
    u, v = np.meshgrid(a, -a)
    d = F[face] + u[..., None] * R[face] + v[..., None] * U[face]
    return d / np.linalg.norm(d, axis=-1, keepdims=True)


def locate(d: np.ndarray, only: int | None = None):
    """direction -> (face, column, row) with column/row in 0..1."""
    dots = d @ F.T
    face = dots.argmax(-1) if only is None else np.full(d.shape[:-1], only)
    m = np.take_along_axis(dots, face[..., None], -1)[..., 0]
    u = (d * R[face]).sum(-1) / m
    v = (d * U[face]).sum(-1) / m
    return face, (u + 1) / 2, (1 - v) / 2


def pad(cube: np.ndarray) -> np.ndarray:
    """Each face with a one-pixel border taken from its neighbours, so bilinear sampling never sees an edge."""
    n = cube.shape[1]
    out = np.zeros((6, n + 2, n + 2, cube.shape[3]), cube.dtype)
    out[:, 1:-1, 1:-1] = cube
    for f in range(6):
        d = directions(f, n, 1)
        rim = np.ones((n + 2, n + 2), bool)
        rim[1:-1, 1:-1] = False
        g, c, r = locate(d[rim])
        out[f][rim] = cube[g, np.clip((r * n).astype(int), 0, n - 1), np.clip((c * n).astype(int), 0, n - 1)]
    return out


def sample(cube: np.ndarray, d: np.ndarray, padded: np.ndarray | None = None) -> np.ndarray:
    p = pad(cube) if padded is None else padded
    n = p.shape[1] - 2
    f, c, r = locate(d)
    x, y = np.clip(c * n + 0.5, 0, n + 0.999), np.clip(r * n + 0.5, 0, n + 0.999)
    i, j = x.astype(int), y.astype(int)
    a, b = (x - i)[..., None].astype(np.float32), (y - j)[..., None].astype(np.float32)
    return (p[f, j, i] * (1 - a) + p[f, j, i + 1] * a) * (1 - b) + (p[f, j + 1, i] * (1 - a) + p[f, j + 1, i + 1] * a) * b


def shrink(cube: np.ndarray, n: int) -> np.ndarray:
    k = cube.shape[1] // n
    assert k * n == cube.shape[1], (cube.shape, n)
    return cube.reshape(6, n, k, n, k, cube.shape[3]).mean((2, 4))


def blur(cube: np.ndarray, sigma_deg: float) -> np.ndarray:
    """Gaussian blur on the sphere: the kernel depends on the direction only, so the result has no seams."""
    n = cube.shape[1]
    p = pad(cube)
    out = np.zeros_like(cube)
    s = np.radians(sigma_deg)
    rings = np.sqrt(-2 * np.log(1 - (np.arange(8) + 0.5) / 8)) * s                     # equal-weight radii of a 2D gaussian
    for f in range(6):
        d = directions(f, n)
        t = np.cross(d, np.where(np.abs(d[..., 1:2]) > 0.9, [1.0, 0, 0], [0, 1.0, 0]))
        t /= np.linalg.norm(t, axis=-1, keepdims=True)
        q = np.cross(d, t)
        for i, a in enumerate(rings):
            for k in range(14):
                w = (k + 0.5 * (i % 2)) * np.pi / 7
                e = d * np.cos(a) + (t * np.cos(w) + q * np.sin(w)) * np.sin(a)
                out[f] += sample(cube, e, p)
    return out / 112


EDGES = [(0, 1), (1, 2), (2, 3), (3, 0)] + [(4, k) for k in range(4)] + [(5, k) for k in range(4)]


def edge_strips(n: int, depth: int = 3):
    """For each of the 12 shared edges: pixel indices of `depth` rows on both sides, matched along the edge.
    [(face a, face b, rows a, cols a, rows b, cols b)], arrays (depth, n), row 0 = the pixels touching the edge."""
    out = []
    for a, b in EDGES:
        da = directions(a, n)
        toward = (F[b] * 1.0)
        on_a = {}
        for name, sl in (("top", (slice(0, depth), slice(None))), ("bottom", (slice(n - 1, n - 1 - depth, -1), slice(None))),
                         ("left", (slice(None), slice(0, depth))), ("right", (slice(None), slice(n - 1, n - 1 - depth, -1)))):
            on_a[name] = (da[sl] @ toward).mean(), sl
        sl = max(on_a.values(), key=lambda t: t[0])[1]
        rr, cc = np.meshgrid(np.arange(n), np.arange(n), indexing="ij")
        ra, ca = rr[sl], cc[sl]
        if ra.shape[0] != depth:
            ra, ca = ra.T, ca.T
        first = da[ra[0], ca[0]]
        # its mirror on b: the pixel of b nearest to the same point of the edge
        inward = first - (first @ F[a])[:, None] * F[a]
        fb = F[a] * np.abs(first @ F[b])[:, None] + F[b] * (first @ F[a])[:, None]
        along = first - (first @ F[a])[:, None] * F[a] - (first @ F[b])[:, None] * F[b]
        _, c, r = locate(fb + along, b)
        c0, r0 = np.clip((c * n).astype(int), 0, n - 1), np.clip((r * n).astype(int), 0, n - 1)
        step_c = int(np.sign(n / 2 - c0.mean())) if np.ptp(c0) == 0 else 0
        step_r = int(np.sign(n / 2 - r0.mean())) if np.ptp(r0) == 0 else 0
        assert (step_c == 0) != (step_r == 0), (a, b, inward.shape)
        k = np.arange(depth)[:, None]
        out.append((a, b, ra, ca, r0[None] + step_r * k, c0[None] + step_c * k))
    return out


def seams(cube: np.ndarray) -> list[dict]:
    """Per shared edge (values 0..255): `seam` = mean difference between the two pixels that touch across the edge,
    `inside` = the same between neighbouring pixels just inside both faces. A clean join has seam close to inside;
    `offset` is the mean signed step (a brightness jump), next to the same inside."""
    out = []
    for a, b, ra, ca, rb, cb in edge_strips(cube.shape[1]):
        A, B = cube[a][ra, ca], cube[b][rb, cb]
        inside = (np.abs(A[0] - A[1]).mean() + np.abs(B[0] - B[1]).mean()) / 2
        # columns of light or stars make single pixels jump; the worst 32-pixel stretch shows a local break
        d = np.abs(A[0] - B[0]).mean(-1)
        e = (np.abs(A[0] - A[1]).mean(-1) + np.abs(B[0] - B[1]).mean(-1)) / 2
        m = len(d) // 32
        run, base = d[:m * 32].reshape(m, 32).mean(1), e[:m * 32].reshape(m, 32).mean(1)
        out.append({"edge": f"{a}-{b}", "seam": float(np.abs(A[0] - B[0]).mean()), "inside": float(inside),
                    "offset": float((A[0] - B[0]).mean()), "worst": float((run - base).max())})
    return out


def view(cube: np.ndarray, w: int, h: int, yaw: float, pitch: float = 0.0, fov: float = 85.0) -> np.ndarray:
    """What a camera inside the cube sees: yaw to the right, pitch down positive (degrees), vertical field of view."""
    t = np.tan(np.radians(fov / 2))
    u, v = np.meshgrid(((np.arange(w) + 0.5) / w * 2 - 1) * t * w / h, (1 - (np.arange(h) + 0.5) / h * 2) * t)
    y, p = np.radians(yaw), np.radians(pitch)
    f = np.array([-np.sin(y) * np.cos(p), -np.sin(p), np.cos(y) * np.cos(p)])
    r = np.array([-np.cos(y), 0, -np.sin(y)])
    up = np.cross(r, f)
    d = f + u[..., None] * r + v[..., None] * up
    return sample(cube, d / np.linalg.norm(d, axis=-1, keepdims=True))
