"""The menu backgrounds: client/menu_background.py puts them into a built site, client/smp-menu.js chooses and fetches one,
tools/panorama/cube.py joins and measures them. No browser, no server (in the real client: test_menu_background.py)."""
import gzip
import hashlib
import io
import json
import re
import shutil
import subprocess
import sys
import types
import zlib
from pathlib import Path

import numpy as np
import pytest
from PIL import Image

REPO = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(REPO / "client"), str(REPO / "tools")]
import menu_background as menu  # noqa: E402
from panorama import cube, legible  # noqa: E402

SETS = REPO / "client" / "menu-background"
sha = lambda b: hashlib.sha256(b).hexdigest()


@pytest.fixture
def site(tmp_path, monkeypatch):
    """A tiny staged site: the page, the bundle, its index of lengths, the checksums. (brotli is a build-machine module.)"""
    monkeypatch.setitem(sys.modules, "brotli", types.SimpleNamespace(compress=lambda d, **k: zlib.compress(d, 9)))
    files = {"assets/a.json": b"{}", **{f"{menu.PREFIX}{i}.png": b"old face %d" % i for i in range(6)},
             "assets/minecraft/textures/gui/title/background/panorama_overlay.png": b"overlay", "data/z.nbt": b"zz"}
    s = tmp_path / "site"
    s.mkdir()
    blob, index = b"".join(files.values()), json.dumps({k: len(v) for k, v in files.items()}, separators=(",", ":")).encode()
    for name, data in (("assets.bin", blob), ("assets_index.json", index)):
        (s / f"{name}.gz").write_bytes(gzip.compress(data)), (s / f"{name}.br").write_bytes(b"old")
    (s / "shard_meta.json").write_text(json.dumps({"assetsSha256": sha(blob), "indexSha256": sha(index), "bakedSha256": "x"}))
    (s / "index.html").write_text(f'<script>var SETS = "{menu.MARK}";</script>')
    return s, files


def make_set(folder: Path, name: str, sizes=(8,) * 6, lossless=True) -> Path:
    (folder / name).mkdir(parents=True)
    for i, n in enumerate(sizes):
        Image.new("RGB", (n, n), (i * 40, 90, len(name))).save(folder / name / f"{i}.webp", lossless=lossless)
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


def test_the_bundle_gets_plain_faces_and_the_sets_are_files_of_their_own(site, tmp_path):
    s, files = site
    names = menu.stage(s, make_set(make_set(tmp_path / "sets", "one"), "two"))
    got = read(s)
    assert list(got) == list(files)
    for k, v in files.items():
        if re.fullmatch(re.escape(menu.PREFIX) + r"\d\.png", k):
            im = Image.open(io.BytesIO(got[k]))
            assert im.size == (16, 16) and im.convert("RGB").getcolors() == [(256, menu.DARK)] and len(got[k]) < 200
        else:
            assert got[k] == v, k
    assert [n.split("-")[0] for n in names] == ["one", "two"]
    for n in names:
        for i in range(6):
            assert (s / "objects/menu" / n / f"{i}.webp").read_bytes() == (tmp_path / "sets" / n.split("-")[0] / f"{i}.webp").read_bytes()
    assert (s / "index.html").read_text() == f'<script>var SETS = "{" ".join(names)}";</script>'


def test_a_changed_picture_gets_another_address(site, tmp_path):
    """objects/ is cached forever: the same address must never hold two different pictures."""
    sets = make_set(make_set(tmp_path / "sets", "one"), "two")
    before = list(menu.read_sets(sets))
    Image.new("RGB", (8, 8), (1, 2, 3)).save(sets / "two" / "4.webp", lossless=True)
    after = list(menu.read_sets(sets))
    assert before[0] == after[0] and before[1] != after[1]


def test_what_is_wrong_stops_the_build(site, tmp_path):
    s, _ = site
    with pytest.raises(SystemExit, match="square and equal"):
        menu.stage(s, make_set(tmp_path / "bad", "x", (8, 8, 8, 8, 8, 16)))
    with pytest.raises(SystemExit, match="lossless"):
        menu.stage(s, make_set(tmp_path / "lossy", "x", lossless=False))
    (make_set(tmp_path / "five", "x") / "x" / "3.webp").unlink()
    with pytest.raises(SystemExit, match="exactly"):
        menu.stage(s, tmp_path / "five")
    page = (s / "index.html").read_text()
    good = make_set(tmp_path / "good", "x")
    (s / "index.html").write_text("no marker")
    with pytest.raises(SystemExit, match="not once"):
        menu.stage(s, good)
    (s / "index.html").write_text(page)
    (s / "assets.bin.gz").write_bytes(gzip.compress(b"something else"))
    with pytest.raises(SystemExit, match="doesn't match"):
        menu.stage(s, good)


def test_without_sets_nothing_changes(site, tmp_path):
    s, files = site
    before = {f.name: f.read_bytes() for f in s.iterdir()}
    assert menu.stage(s, tmp_path / "none") == []
    assert {f.name: f.read_bytes() for f in s.iterdir()} == before


def test_the_sets_we_ship():
    sets = menu.read_sets(SETS)
    assert len(sets) >= 2                                       # one alone would repeat
    for name, faces in sets.items():
        assert {menu.webp_size(f) for f in faces} == {(768, 768)}, name
        assert sum(map(len, faces)) < 2_500_000, name


def test_the_text_is_readable_over_every_set():
    """All the way round, on the Low preset (no blur): WCAG contrast 4.5 for the reason and the small print."""
    shade = legible.shade()
    assert shade.min() > 0.4 and shade[:20].min() == 1 and shade[120, [0, -1]].min() > 0.99       # soft, behind the text only
    java = (REPO / "client/overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp/SmpMenu.java").read_text()
    assert "h / 2 - 92, h / 2 + 26, 0.45f)" in java and java.count("0x8C000000 | DARK") == 2     # what legible.shade draws
    assert "DARK = 0x%02x%02x%02x;" % menu.DARK in java
    for name in sorted(d.name for d in SETS.iterdir()):
        for line, c in legible.contrasts(legible.load(SETS / name), step=9).items():
            assert c.min() >= 4.5, (name, line, c.min())


PAGE = r"""
const fs = require("fs"), vm = require("vm");
const src = fs.readFileSync(process.argv[2], "utf8").replace("@@SMP_MENU_SETS@@", process.argv[3]);
const store = {}, asked = [], open = new Set(), warned = [];
let now = 1000, missing = new Set(), storageBroken = false, hold = null;
function load() {                                              // one page load
  const w = {};
  vm.runInNewContext(src, { window: w, Object, Math, Promise, Error, AbortController, console: { warn: m => warned.push(m) },
    performance: { now: () => now },
    localStorage: { getItem: k => { if (storageBroken) throw 1; return k in store ? store[k] : null; },
                    setItem: (k, v) => { if (storageBroken) throw 1; store[k] = v; } },
    fetch: async (url, o) => { asked.push(url); if (hold) await hold; const set = url.split("/")[4];
      if (missing.has(set) || missing.has(url)) return { ok: false, status: 404 };
      return { ok: true, blob: async () => ({ url }) }; },
    createImageBitmap: async (b, how) => { const n = how.resizeWidth || 768, m = { url: b.url, width: n, height: n, close: () => open.delete(m) };
      open.add(m); return m; } });
  return w;
}
const tick = () => new Promise(r => setTimeout(r, 0));
async function show(w, px = 0) {                                // what SmpMenu does each frame
  for (let i = 0; i < 40; i++) {
    const n = w.__smpMenu.poll(px);
    if (n > 0) {
      w.__smpMenu.take();
      const b = w.__minecraftPanoramaBitmaps, set = b.bitmaps[0].url.split("/")[4];
      const order = b.bitmaps.map(x => x.url.split("/")[5]).join();
      b.bitmaps.forEach(x => x.close());
      w.__smpMenu.shown();
      return { set: set.split("-")[0], size: b.width, order };
    }
    await tick();
  }
  return null;
}
(async () => { const out = await (async () => { %s })(); console.log(JSON.stringify(out)); })();
"""
NAMES = "aa-000000000000 bb-000000000001 cc-000000000002"


@pytest.fixture
def page(tmp_path):
    node = shutil.which("node")
    if not node:
        pytest.skip("no node here")

    def run(body: str, sets: str = NAMES):
        f = tmp_path / "page.js"
        f.write_text(PAGE.replace("%s", body))
        r = subprocess.run([node, str(f), str(REPO / "client" / "smp-menu.js"), sets], capture_output=True, text=True, timeout=60)
        assert r.returncode == 0, r.stderr
        return json.loads(r.stdout)
    return run


def test_never_the_same_twice_in_a_row(page):
    """Over page loads and over menus in one page, also with a browser that keeps nothing; every set gets its turn."""
    for broken, new_page in ((False, True), (False, False), (True, False)):
        seen = page("storageBroken = %s; const got = []; let w = load(); for (let i = 0; i < 300; i++) { if (%s) w = load();"
                    " got.push((await show(w)).set); } return got;" % (str(broken).lower(), str(new_page).lower()))
        assert len(seen) == 300 and all(a != b for a, b in zip(seen, seen[1:])), seen[:20]
        assert min(seen.count(n) for n in ("aa", "bb", "cc")) > 50


def test_the_faces_arrive_whole_and_in_the_games_order(page):
    r = page("const w = load(); return [await show(w), await show(w, 512), asked.length, open.size, warned];")
    assert r[0]["order"] == "1.webp,3.webp,5.webp,4.webp,0.webp,2.webp" and (r[0]["size"], r[1]["size"]) == (768, 512)
    assert r[2:] == [12, 0, []]


def test_a_missing_file_means_another_set_and_nothing_at_all_means_dark(page):
    r = page("store['smp.menu-set'] = 'aa'; missing.add('/game/objects/menu/bb-000000000001/4.webp'); const got = [];"
             " for (let i = 0; i < 40; i++) { store['smp.menu-set'] = 'aa'; got.push((await show(load())).set); }"
             " await tick(); return [got, open.size, warned.length];")
    assert set(r[0]) == {"cc"} and r[1] == 0 and r[2] > 0
    r = page("NAMES = process.argv[3].split(' '); NAMES.forEach(n => missing.add(n)); const w = load(); const a = await show(w), n = asked.length;"
             " const b = await show(w), same = asked.length === n; missing.clear(); now += 61000; return [a, n, b, same, !!(await show(w)), open.size];"
             .replace("NAMES = ", "const NAMES = "))
    assert r == [None, 18, None, True, True, 0]           # each set once, then quiet for a minute, then it works again


def test_going_into_a_world_before_it_is_there_keeps_nothing(page):
    """The download runs on into the browser's cache, but nothing is decoded or kept; the next menu shows that very set."""
    r = page("let go; hold = new Promise(r => go = r); const w = load(); w.__smpMenu.poll(0); const first = asked[0].split('/')[4].split('-')[0];"
             " w.__smpMenu.drop(); go(); hold = null; for (let i = 0; i < 9; i++) await tick(); const kept = open.size;"
             " return [kept, first === (await show(w)).set, asked.length, open.size, 'smp.menu-set' in store];")
    assert r == [0, True, 12, 0, True]


def test_a_page_without_sets_never_asks(page):
    assert page("const r = await show(load()); return [r, asked.length];", "@@SMP_MENU_SETS@@") == [None, 0]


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
