"""The pictures behind the menus in the real client: which one, when it can't be fetched, in and out of a world, on a phone.
(The choice itself over hundreds of loads, and the files in the site: test_panorama.py.)

  SMP_GPU=1 SMP_STACK=stack-panorama SMP_SITE=<built site> tools/heavy.sh .venv/bin/python -m pytest -q test_menu_background.py
"""
import functools
import io
import sys
from pathlib import Path

import numpy as np
import pytest
from PIL import Image

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "tools"))
from conftest import SITE  # noqa: E402
from panorama import cube, legible  # noqa: E402
from panorama.menu import Menu  # noqa: E402

SETS = {d.name: d for d in sorted((REPO / "client" / "menu-background").iterdir())}
STAGED = SITE / "objects" / "menu"
SKY = slice(8, 40)                                  # GUI rows above the text and its shade at 1920x1080

# every cube texture alive on the GPU: its side. (The game's own dummy in a world is 1 px, the bundle's plain faces 16.)
CUBES = """(() => { const P = WebGL2RenderingContext.prototype, live = new Map(), CUBE = 0x8513; let most = 0;
  const bound = gl => gl.getParameter(gl.TEXTURE_BINDING_CUBE_MAP);
  const note = (gl, w) => { const t = bound(gl); if (t) { live.set(t, w); most = Math.max(most, [...live.values()].filter(n => n > 16).length); } };
  const st = P.texStorage2D, im = P.texImage2D, del = P.deleteTexture;
  P.texStorage2D = function (t, l, f, w, h) { if (t === CUBE) note(this, w); return st.apply(this, arguments); };
  P.texImage2D = function (t, l, f, w, h) { if (t > CUBE && t < CUBE + 8 && l === 0 && arguments.length > 6) note(this, w); return im.apply(this, arguments); };
  P.deleteTexture = function (t) { live.delete(t); return del.apply(this, arguments); };
  window.__testCubes = () => ({ live: [...live.values()].sort((a, b) => a - b), most }); })();"""


def look(m) -> np.ndarray:
    im = Image.open(io.BytesIO(m.page.screenshot())).convert("RGB")
    return np.asarray(im.resize((legible.W, legible.H), Image.BOX), np.float32)


def dark(m) -> bool:
    """The plain faces: near-black everywhere above the text, not a spot of anything else (purple, white, one face)."""
    return look(m)[SKY].max() <= 9


@functools.cache
def small_turn(name: str):
    """The whole turn of a set in thumbnails, every 2 degrees: to find where the menu is looking."""
    faces = cube.shrink(legible.load(SETS[name]), 96)
    return [cube.view(faces, 120, 68, yaw, 10)[2:10] * legible.DARK for yaw in range(0, 360, 2)]


def difference(shot: np.ndarray, name: str) -> float:
    """How far the menu is from that set seen from its middle, at the direction that fits best: all faces in their places, or not."""
    thumb = np.asarray(Image.fromarray(shot.astype(np.uint8)).resize((120, 68), Image.BOX), np.float32)[2:10]
    best = 2 * int(np.argmin([np.abs(v - thumb).mean() for v in small_turn(name)]))
    faces = legible.load(SETS[name])
    at, off = float(best), {}
    for reach, step in ((2, 0.5), (0.4, 0.1), (0.08, 0.02)):        # finer and finer: skyline is thin bright lines, a perfect
        for d in np.arange(-reach, reach + step / 2, step):         # picture a quarter of a degree beside the guess was "off" by 4.5
            off[at + d] = float(np.abs(legible.menu_view(faces, at + d)[SKY] - shot[SKY]).mean())
        at = min(off, key=off.get)
    return off[at]


def assert_whole(m, name: str) -> None:
    shot = look(m)
    off = {n: round(difference(shot, n), 2) for n in SETS}
    print(name, off)
    assert off[name] < 2.5 and off[name] == min(off.values()), off


@pytest.mark.parametrize("name", list(SETS))
def test_the_measure_itself(name):
    """A perfect picture from any direction is far below the limit of 2.5, one with a face missing above it."""
    faces = legible.load(SETS[name])
    for yaw in (12.25, 126.27, 174.71, 318.13):
        assert difference(legible.menu_view(faces, yaw), name) < 0.6, yaw
        ahead = max(range(6), key=lambda i: difference_without(faces, i, yaw))
        off = difference(legible.menu_view(np.where(np.arange(6)[:, None, None, None] == ahead, 0, faces), yaw), name)
        assert off > 2.5, (yaw, off)


def difference_without(faces, i: int, yaw: float) -> float:
    """How much of this view is face i."""
    less = faces.copy()
    less[i] = 0
    return float(np.abs(legible.menu_view(less, yaw)[SKY] - legible.menu_view(faces, yaw)[SKY]).mean())


def cubes(m) -> dict:
    return m.page.evaluate("window.__testCubes()")


def menu(browser, server, w=1920, h=1080, **kw):
    def before(page):
        page.add_init_script(CUBES)
        kw_before and kw_before(page)
    kw_before = kw.pop("before", None)
    return Menu(browser, server, w, h, before=before, **kw)


def fetched(m) -> list[str]:
    return [u.split("/objects/menu/")[1] for u in m.g.requests if "/objects/menu/" in u]


def test_another_one_at_every_load(browser, server):
    m = menu(browser, server)
    try:
        seen = []
        for i in range(6):
            m.settle()
            seen.append(m.picture())
            assert {u.split("-")[0] for u in fetched(m)} == {seen[-1]} and len(fetched(m)) == 6      # one set, once
            assert_whole(m, seen[-1])
            assert cubes(m) == {"live": [768], "most": 1}
            m.g.requests.clear(), m.g.screens.clear()
            m.page.evaluate("sessionStorage.clear()")
            old = seen[-1]
            m.page.reload()
            m.g.wait_until(lambda: m.page.evaluate("localStorage.getItem('smp.menu-set')") != old, f"another set than {old}")
        assert all(a != b for a, b in zip(seen, seen[1:])), seen
    finally:
        m.close()


def test_a_picture_is_kept_by_the_browser_and_has_its_own_address():
    """nginx caches objects/ forever: every set's folder carries the hash of what is in it."""
    sys.path.insert(0, str(REPO / "client"))
    import menu_background
    assert sorted(d.name for d in STAGED.iterdir()) == sorted(menu_background.read_sets(REPO / "client" / "menu-background"))
    html = (SITE / "index.html").read_text()
    assert menu_background.MARK not in html and " ".join(sorted(d.name for d in STAGED.iterdir())) in html
    conf = (REPO / "nginx" / "mc.conf").read_text()
    block = conf[conf.index("location /game/objects/ {"):].split("}")[0]
    assert "immutable" in block and "private" in block
    before_it = conf[:conf.index("location /game/objects/ {")]
    assert before_it.rindex("auth_request /_auth;") > before_it.rindex("location /game/ {")           # inherited: behind the login


@pytest.mark.parametrize("how", ["missing", "login page", "no connection"])
def test_no_picture_is_harmless(browser, server, how):
    """Files gone after an update or a rollback, a login that ran out, no line: the plain dark background, and a menu that works."""
    def before(page):
        page.route("**/objects/menu/*/*", {
            "missing": lambda r: r.fulfill(status=404),
            "login page": lambda r: r.fulfill(status=200, content_type="text/html", body="<!doctype html><title>login</title>"),
            "no connection": lambda r: r.abort()}[how])
    m = menu(browser, server, before=before)
    try:
        m.settle()
        m.g.wait_until(lambda: sum("menu background" in c for c in m.g.console) >= 3, "all three sets tried")
        m.page.wait_for_timeout(1500)
        assert dark(m) and cubes(m) == {"live": [16], "most": 0}
        assert m.page.evaluate("localStorage.getItem('smp.menu-set')") is None
        n = len(fetched(m))
        m.page.wait_for_timeout(5000)
        assert len(fetched(m)) == n, "keeps asking"
        m.page.mouse.click(960, (135 + 48 + 10) * 4)
        m.g.wait_until(lambda: "OptionsScreen" in m.g.screens[-1], "Options")
    finally:
        m.close()


def test_one_missing_face_means_another_set(browser, server):
    m = menu(browser, server, before=lambda page: page.route(
        "**/objects/menu/*/*", lambda r: r.fulfill(status=404) if "/harbour-" not in r.request.url and r.request.url.endswith("/2.webp") else r.fallback()))
    try:
        m.settle()
        assert m.picture() == "harbour"
        assert_whole(m, "harbour")
    finally:
        m.close()


def test_a_slow_line_shows_the_dark_one_until_all_six_are_there(browser, server):
    held = []
    m = menu(browser, server, only="skyline", before=lambda page: page.route(
        "**/objects/menu/skyline-*/*", lambda r: held.append(r) if len(held) < 2 and r.request.url[-6] in "04" else r.fallback()))
    try:
        m.settle()
        m.g.wait_until(lambda: len(held) == 2, "two faces held back")
        for i in range(8):                             # four faces are there, two are not
            assert dark(m) and cubes(m) == {"live": [16], "most": 0}, i
            m.page.wait_for_timeout(250)
        held[0].fallback()
        m.page.wait_for_timeout(1000)
        assert dark(m)
        held[1].fallback()
        assert m.picture() == "skyline"
        assert_whole(m, "skyline")
    finally:
        m.close()


@pytest.mark.parametrize("w,h", [(390, 844), (844, 390), (360, 640), (820, 1180)])
def test_on_phones_and_tablets(browser, server, w, h):
    """A smaller cube, and the small print beside the keyboard button instead of under it."""
    m = menu(browser, server, w, h, dpr=3 if w != 820 else 2, touch=True)
    try:
        m.settle()
        m.picture()
        assert cubes(m) == {"live": [512], "most": 1}
        b = m.page.evaluate("(() => { const r = document.querySelector('#smp-touch .tc-kb').getBoundingClientRect(); return [r.left, r.right, r.width]; })()")
        assert b[2] > 20, b
        im = np.asarray(Image.open(io.BytesIO(m.page.screenshot(scale="css"))).convert("L"), np.float32)
        foot = im[h - 9:h - 1]                          # the credit's own line, below the button
        assert foot[:, :int(b[1])].max() < 90 and foot[:, int(b[1]):].max() > 110, (foot[:, :int(b[1])].max(), foot.max())
    finally:
        m.close()


def test_in_and_out_of_a_world_with_every_set(browser):
    """In a world the picture leaves video memory; back in a menu it's another one, whole. Each set once on both sides."""
    import stack as stack_mod
    s = stack_mod.Stack(SITE)
    try:
        s.start()
        order = list(SETS)
        m = menu(browser, s.base, only=order[0], refuse=False, cookie=s.cookie())
        try:
            m.g.wait_until(lambda: m.g.in_world, "being in the world")
            m.page.wait_for_timeout(3000)
            for i in range(1, 7):
                assert cubes(m)["live"] == [1], cubes(m)
                m.only = order[i % 3]
                before = m.page.evaluate("localStorage.getItem('smp.menu-set')")
                s.procs["paper"].send(f"kick {stack_mod.PLAYER_NAME} Kicked for the test")
                m.g.wait_until(lambda: "SmpScreen" in m.g.screens[-1], "the kicked screen")
                m.g.wait_until(lambda: m.page.evaluate("localStorage.getItem('smp.menu-set')") == m.only, f"{m.only} after {before}")
                m.page.wait_for_timeout(1300)
                assert_whole(m, m.only)
                assert cubes(m) == {"live": [768], "most": 1}
                seen = len(m.g.screens)
                m.page.mouse.click(960, (135 + 24 + 10) * 4)              # Reconnect
                m.g.wait_until(lambda: len(m.g.screens) > seen and m.g.screens[-1] == "-", "being back in the world")
                m.page.wait_for_timeout(3000)
        finally:
            m.close()
    finally:
        s.stop()
