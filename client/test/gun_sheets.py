"""Shared by the screenshot sheets (test_gun_sheets.py, test_optic_sheets.py): a screencast with timestamps (a screenshot
takes longer than a whole aim does) and a labelled grid."""
import base64
import io
import math
import re
import time

from PIL import Image, ImageDraw

from stack import SMP


def past_tutorial(p):
    """Walk, jump and look around once, in survival: Minecraft's tutorial pop-up would sit in the pictures."""
    p.grab()
    page = p.g.page
    page.keyboard.down("w")
    for i in range(6):
        page.keyboard.press("Space")
        page.mouse.move(300 + 80 * (i % 2), 250 + 30 * (i % 2))
        page.wait_for_timeout(500)
    page.keyboard.up("w")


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

    def some(self, timeout_s=10):
        """A heavy shader pack may take a while for its next frame."""
        end = time.time() + timeout_s
        while not self.frames and time.time() < end:
            self.page.wait_for_timeout(50)

    def __exit__(self, *a):
        self.cdp.send("Page.stopScreencast")

    def now(self):
        return time.time() - self.start

    def at(self, secs):
        t, data = min(self.frames, key=lambda f: abs(f[0] - self.start - secs))
        return Image.open(io.BytesIO(base64.b64decode(data))).convert("RGB"), t - self.start


def crop(im, cx=0.56, cy=0.56, size=0.82, w=560, h=350):
    """A 16:10 part of the frame around (cx, cy), `size` of its height."""
    iw, ih = im.size
    k = min(iw / 16, ih / 10) * size
    x, y = iw * cx, ih * cy
    return im.crop((int(x - 8 * k), int(y - 5 * k), int(x + 8 * k), int(y + 5 * k))).resize((w, h))


def grid(shots, path, cols, w=560, h=350):
    """shots: (label, image)"""
    rows = (len(shots) + cols - 1) // cols
    sheet = Image.new("RGB", (w * cols, (h + 16) * rows), "black")
    draw = ImageDraw.Draw(sheet)
    for i, (name, im) in enumerate(shots):
        x, y = i % cols * w, i // cols * (h + 16)
        sheet.paste(im if im.size == (w, h) else crop(im, w=w, h=h), (x, y + 16))
        draw.text((x + 4, y + 2), name, fill="white")
    path.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(path)


def server_table():
    """(attachment -> type, gun -> what fits it) from the server's own file."""
    text = (SMP / "smp/polish/src/main/resources/attachments.yml").read_text()
    types = dict(re.findall(r"^  (\w+): (\w+)(?:/\d)?$", text, re.M))
    fits = {g: [a for a in v.split(", ") if a] for g, v in re.findall(r"^  (\w+): \[(.*)\]$", text, re.M)}
    return types, fits


def look(qol, who, eye, at):
    """Eyes at `eye`, looking at `at` (tp ... facing aims from the feet)."""
    dx, dy, dz = (at[i] - eye[i] for i in range(3))
    yaw, pitch = -math.degrees(math.atan2(dx, dz)), -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
    qol.con.run(f"tp {who} {eye[0]:.3f} {eye[1] - 1.62:.3f} {eye[2]:.3f} {yaw:.2f} {pitch:.2f}")
