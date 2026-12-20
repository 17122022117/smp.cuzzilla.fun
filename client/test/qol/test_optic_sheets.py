"""Screenshot sheets of every optic (docs/GUNS-PLAN.md § Attachments): at the hip, opening, half aimed, sighted in, and in
the middle of running and reloading. For eyes, not for asserts, so it only runs when asked:

    SMP_SHEETS=all SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q qol/test_optic_sheets.py
    SMP_SHEETS=scope_acog_ta31,sight_rmr ...

Frames come from a DevTools screencast: a screenshot takes longer than the whole aim does.
"""
import base64
import io
import os
import re
import time

import pytest
from PIL import Image, ImageDraw

from qol_fixtures import GROUND, PLAYERS
from stack import SMP, STACK

WANT = os.environ.get("SMP_SHEETS", "")
pytestmark = pytest.mark.skipif(not WANT, reason="SMP_SHEETS not set")
A = PLAYERS[0][1]
X, Z = 760, 400
OUT = STACK / "shots" / "optics"


class Cast:
    """The page's frames with the time each was shown."""

    def __init__(self, page):
        self.page, self.frames = page, []
        self.cdp = page.context.new_cdp_session(page)
        self.cdp.on("Page.screencastFrame", self._got)

    def _got(self, e):
        self.frames.append((e["metadata"]["timestamp"], e["data"]))
        self.cdp.send("Page.screencastFrameAck", {"sessionId": e["sessionId"]})

    def __enter__(self):
        self.frames.clear()
        self.cdp.send("Page.startScreencast", {"format": "jpeg", "quality": 92, "everyNthFrame": 1})
        self.page.wait_for_timeout(150)
        self.start = time.time()
        return self

    def __exit__(self, *a):
        self.cdp.send("Page.stopScreencast")

    def at(self, secs):
        t, data = min(self.frames, key=lambda f: abs(f[0] - self.start - secs))
        return Image.open(io.BytesIO(base64.b64decode(data))).convert("RGB"), t - self.start


def optics():
    """(optic, a gun that takes it), from the server's own table."""
    text = (SMP / "smp/polish/src/main/resources/attachments.yml").read_text()
    names = re.findall(r"^  (\w+): scope$", text, re.M)
    fits = {g: set(v.split(", ")) for g, v in re.findall(r"^  (\w+): \[(.*)\]$", text, re.M)}
    first = ["m4a1", "m700", "glock_17"] + sorted(fits)
    out = [(n, next((g for g in first if n in fits[g]), None)) for n in names]
    return [o for o in out if o[1] and (WANT == "all" or o[0] in WANT.split(","))]


def test_sheets(qol):
    a = qol.player(A)
    a.close_any_screen()
    qol.scene.clear_area(X, Z, r=12)
    qol.con.run(f"gamemode survival {A}")
    qol.con.run("time set 6000")
    for i in range(-3, 4):                                        # something to look at: coloured posts at 14 blocks
        for y in range(4):
            qol.scene.set(X + i * 3, GROUND + y, Z + 14, ["red_concrete", "white_concrete", "blue_concrete"][(i + y) % 3])
    OUT.mkdir(parents=True, exist_ok=True)
    page = a.g.page
    for optic, gun in optics():
        qol.scene.clear_inv(A)
        qol.con.test("state", "gun-give", f"{A} {gun}")
        qol.con.test("state", "gun-give", f"{A} ammo rifle 64")
        a.key("1")
        a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 14), stand_y=GROUND, dy=0.5)
        assert qol.con.test("state", "gun-attach", f"{A} scope={optic}")["ok"]
        page.wait_for_timeout(1500)
        a.grab()
        shots = []
        with Cast(page) as c:
            page.wait_for_timeout(200)
            t0 = time.time() - c.start
            page.mouse.down(button="right")
            page.wait_for_timeout(1500)
            page.mouse.up(button="right")
            page.wait_for_timeout(500)
        shots += [(n, *c.at(t0 + d)) for n, d in (("hip", -0.1), ("aim +0.08", 0.08), ("aim +0.14", 0.14), ("aim +0.22", 0.22),
                                                  ("sighted in", 1.3))]
        a.attack_hold(60)                                        # one round gone, so there's something to reload
        page.wait_for_timeout(700)
        with Cast(page) as c:
            page.keyboard.press("r")
            page.wait_for_timeout(1800)
        shots += [("reload +0.5", *c.at(0.5)), ("reload +1.2", *c.at(1.2))]
        page.wait_for_timeout(1500)
        with Cast(page) as c:
            page.keyboard.down("w")
            page.wait_for_timeout(60)
            page.keyboard.up("w")
            page.wait_for_timeout(60)
            page.keyboard.down("w")                              # double tap: sprint
            page.wait_for_timeout(1300)
            page.keyboard.up("w")
        shots += [("run +0.8", *c.at(0.8)), ("run +1.2", *c.at(1.2))]
        w, h = 560, 350
        sheet = Image.new("RGB", (w * 3, (h + 16) * 3), "black")
        draw = ImageDraw.Draw(sheet)
        for i, (name, im, t) in enumerate(shots):
            iw, ih = im.size                                     # the middle and the bottom right, where the gun is
            k = min(iw / 16, ih / 10) * 0.82
            cx, cy = iw * 0.56, ih * 0.56
            crop = im.crop((int(cx - 8 * k), int(cy - 5 * k), int(cx + 8 * k), int(cy + 5 * k))).resize((w, h))
            x, y = i % 3 * w, i // 3 * (h + 16)
            sheet.paste(crop, (x, y + 16))
            draw.text((x + 4, y + 2), f"{optic} · {gun} · {name} ({t:.2f} s)", fill="white")
        sheet.save(OUT / f"{optic}.png")
    errors = [c for c in a.g.console if "[smp] gun" in c or "INVALID" in c]
    assert not errors, errors[-3:]
