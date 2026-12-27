"""The menu background: client/menu_background.py puts six faces into a built site's asset bundle, tools/panorama/cube.py joins and
measures them. No browser, no server."""
import gzip
import hashlib
import io
import json
import sys
import types
import zlib
from pathlib import Path

import numpy as np
import pytest
from PIL import Image

REPO = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(REPO / "client"), str(REPO / "tools")]
import menu_background as bundle  # noqa: E402
import post_stage  # noqa: E402
from panorama import cube  # noqa: E402

sha = lambda b: hashlib.sha256(b).hexdigest()


@pytest.fixture
def site(tmp_path, monkeypatch):
    """A tiny staged site: the bundle, its index of lengths, the checksums. (brotli is a build-machine module.)"""
    monkeypatch.setitem(sys.modules, "brotli", types.SimpleNamespace(compress=lambda d, **k: zlib.compress(d, 9)))
    files = {"assets/a.json": b"{}", **{f"{bundle.PREFIX}{i}.png": b"old face %d" % i for i in range(6)},
             "assets/minecraft/textures/gui/title/background/panorama_overlay.png": b"overlay", "data/z.nbt": b"zz"}
    s = tmp_path / "site"
    s.mkdir()
    blob, index = b"".join(files.values()), json.dumps({k: len(v) for k, v in files.items()}, separators=(",", ":")).encode()
    for name, data in (("assets.bin", blob), ("assets_index.json", index)):
        (s / f"{name}.gz").write_bytes(gzip.compress(data)), (s / f"{name}.br").write_bytes(b"old")
    (s / "shard_meta.json").write_text(json.dumps({"assetsSha256": sha(blob), "indexSha256": sha(index), "bakedSha256": "x"}))
    return s, files


def faces(folder: Path, sizes=(8,) * 6) -> Path:
    folder.mkdir()
    for i, n in enumerate(sizes):
        Image.new("RGB", (n, n), (i * 40, 90, 60)).save(folder / f"panorama_{i}.png")
    return folder


def read(s: Path) -> dict:
    blob, index = gzip.decompress((s / "assets.bin.gz").read_bytes()), gzip.decompress((s / "assets_index.json.gz").read_bytes())
    meta = json.loads((s / "shard_meta.json").read_text())
    assert (sha(blob), sha(index), meta["bakedSha256"]) == (meta["assetsSha256"], meta["indexSha256"], "x")
    assert zlib.decompress((s / "assets.bin.br").read_bytes()) == blob and zlib.decompress((s / "assets_index.json.br").read_bytes()) == index
    out, at = {}, 0
    for k, n in json.loads(index).items():
        out[k], at = blob[at:at + n], at + n
    assert at == len(blob)
    return out


def test_only_the_six_faces_change(site, tmp_path):
    s, files = site
    new = faces(tmp_path / "set")
    bundle.install(s, new)
    got = read(s)
    assert list(got) == list(files)
    for k, v in files.items():
        i = k.removeprefix(bundle.PREFIX).removesuffix(".png")
        assert got[k] == ((new / f"panorama_{i}.png").read_bytes() if i.isdigit() else v), k
    assert Image.open(io.BytesIO(got[f"{bundle.PREFIX}3.png"])).size == (8, 8)


def test_unequal_faces_and_a_damaged_bundle_are_refused(site, tmp_path):
    s, _ = site
    with pytest.raises(SystemExit, match="square and equal"):
        bundle.install(s, faces(tmp_path / "bad", (8, 8, 8, 8, 8, 16)))
    (s / "assets.bin.gz").write_bytes(gzip.compress(b"something else"))
    with pytest.raises(SystemExit, match="doesn't match"):
        bundle.install(s, faces(tmp_path / "good"))


def test_the_chosen_background_is_there():
    """PANORAMA in post_stage.py names a complete set (or nothing: the game's own background)."""
    if post_stage.PANORAMA:
        for i in range(6):
            assert (REPO / "client" / "menu-background" / post_stage.PANORAMA / f"panorama_{i}.png").is_file()


def test_seams_are_measured_where_faces_meet():
    """A smooth function of the direction joins cleanly on all twelve edges; one face a little brighter shows on its four."""
    c = np.stack([np.sin(cube.directions(f, 64) * 3 + [0, 1, 2]) * 100 + 100 for f in range(6)]).astype(np.float32)
    rows = cube.seams(c)
    assert len({r["edge"] for r in rows}) == 12 and all(r["seam"] <= r["inside"] and r["worst"] <= 0 for r in rows)
    c[4] += 12
    broken = {r["edge"] for r in cube.seams(c) if r["seam"] > r["inside"] + 5}
    assert broken == {"4-0", "4-1", "4-2", "4-3"}


def test_the_glow_has_no_seams():
    c = np.zeros((6, 64, 64, 3), np.float32)
    c[0, 28:36, 60:64] = 255                      # a light right beside the edge between faces 0 and 1
    b = cube.blur(c, 6.0)
    assert b[1, 32, 0, 0] > 20                     # it glows on the neighbour too
    _, _, ra, ca, rb, cb = cube.edge_strips(64)[0]                       # edge 0-1: the step across it is no bigger than
    across = np.abs(b[0][ra[0], ca[0]] - b[1][rb[0], cb[0]]).max()        # the steps between neighbours inside the glow
    assert across < np.abs(np.diff(b[0, :, 32:], axis=1)).max(), across
