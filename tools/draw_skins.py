#!/usr/bin/env python3
"""Draws our own skins (the "Our own" tab under Browse skins) into gateway/smpgate/collection/. All art here is ours: this file is the source.

  gateway/.venv/bin/python tools/draw_skins.py

A skin is a 64x64 net of six boxes with a second layer. A part's face is painted in its own coordinates: (0, 0) is the top left as you
look AT that face. "left" and "right" are the wearer's."""
import json
import random
from pathlib import Path

from PIL import Image

OUT = Path(__file__).resolve().parents[1] / "gateway" / "smpgate" / "collection"
# part: (u, v, u of the second layer, v of it, width, height, depth); the arms are 4 wide
PARTS = {"head": (0, 0, 32, 0, 8, 8, 8), "body": (16, 16, 16, 32, 8, 12, 4), "rarm": (40, 16, 40, 32, 4, 12, 4), "larm": (32, 48, 48, 48, 4, 12, 4),
         "rleg": (0, 16, 0, 32, 4, 12, 4), "lleg": (16, 48, 0, 48, 4, 12, 4)}
SIDES = ("right", "front", "left", "back")
ARMS, LEGS = ("rarm", "larm"), ("rleg", "lleg")


def rgb(c):
    return tuple(int(c[i:i + 2], 16) for i in (1, 3, 5))


def shade(c, k):
    return tuple(max(0, min(255, round(v * k))) for v in c)


class Skin:
    def __init__(self, name, line, tags):
        self.name, self.line, self.tags = name, line, tags
        self.im = Image.new("RGBA", (64, 64))
        self.rnd = random.Random(name)

    def face(self, part, side, over=False):
        """Where a face starts in the net, and its size."""
        u, v, u2, v2, w, h, d = PARTS[part]
        if over:
            u, v = u2, v2
        return {"right": (u, v + d, d, h), "front": (u + d, v + d, w, h), "left": (u + d + w, v + d, d, h), "back": (u + 2 * d + w, v + d, w, h),
                "top": (u + d, v, w, d), "bottom": (u + d + w, v, w, d)}[side]

    def px(self, part, side, x, y, c, over=False):
        fx, fy, w, h = self.face(part, side, over)
        if 0 <= x < w and 0 <= y < h:
            self.im.putpixel((fx + x, fy + y), (*(rgb(c) if isinstance(c, str) else c), 255))

    def rect(self, part, side, x0, y0, x1, y1, c, over=False, grain=0.05):
        """x1, y1 are not painted. Grain: how much the pixels differ, so cloth doesn't look like plastic."""
        base = rgb(c) if isinstance(c, str) else c
        for y in range(y0, y1):
            for x in range(x0, x1):
                self.px(part, side, x, y, shade(base, 1 + self.rnd.uniform(-grain, grain)), over)

    def fill(self, part, c, over=False, y0=0, y1=99, grain=0.05, ends=True):
        """All the way round between two heights, a little darker at the sides, the back and towards the ground."""
        base = rgb(c) if isinstance(c, str) else c
        for side in SIDES:
            _, _, w, h = self.face(part, side, over)
            for y in range(y0, min(y1, h)):
                k = {"front": 1.0, "back": .93}.get(side, .88) * (1.05 - .12 * y / h)
                self.rect(part, side, 0, y, w, y + 1, shade(base, k), over, grain)
        if ends:
            for side, at, k in (("top", y0 == 0, 1.08), ("bottom", y1 >= PARTS[part][5], .75)):
                if at:
                    _, _, w, h = self.face(part, side, over)
                    self.rect(part, side, 0, 0, w, h, shade(base, k), over, grain)

    def rows(self, part, side, art, colours, x=0, y=0, over=False):
        """Pixel art as text: a letter is a colour, a dot leaves the pixel."""
        for j, line in enumerate(art):
            for i, ch in enumerate(line):
                if ch != ".":
                    self.px(part, side, x + i, y + j, colours[ch], over)

    def eyes(self, iris, y=4, white="#f4f4f0"):
        self.rows("head", "front", ["wi..iw"], {"w": white, "i": iris}, 1, y)

    def people(self, skin, shirt, trousers, shoes, sleeves=12):
        self.fill("head", skin, grain=.03)
        self.fill("body", shirt)
        for a in ARMS:
            self.fill(a, skin, grain=.03)
            self.fill(a, shirt, y1=sleeves)
            if sleeves < 12:
                self.rect(a, "bottom", 0, 0, 4, 4, skin, grain=.03)
        for part in LEGS:
            self.fill(part, trousers)
            self.fill(part, shoes, y0=9)

    def hair(self, c, back=6, sides=4, fringe=2):
        self.fill("head", c, y1=1, grain=.1)
        for side, n in (("front", fringe), ("right", sides), ("left", sides), ("back", back)):
            self.rect("head", side, 0, 0, 8, n, c, grain=.1)

    def save(self):
        for part in PARTS:                             # what isn't painted on the first layer would be a hole
            for side in (*SIDES, "top", "bottom"):
                x, y, w, h = self.face(part, side)
                assert all(self.im.getpixel((x + i, y + j))[3] == 255 for i in range(w) for j in range(h)), (self.name, part, side)
        self.im.save(OUT / f"{self.id}.png", optimize=True)

    @property
    def id(self):
        return self.name.lower().replace(" ", "_")


def miner():
    s = Skin("Deep Miner", "lamp and overalls", ["miner", "cave", "work", "job"])
    s.people("#c98f6b", "#8a3f35", "#3f4f66", "#2c2622", 8)
    s.hair("#3a2a20", 4, 3, 1)
    s.eyes("#3b6b4a")
    s.rows("head", "front", ["bbbbbb", "bb..bb", "bbbbbb"], {"b": "#4a3324"}, 1, 5)
    s.rows("body", "front", ["o......o", "o......o", "oooooooo", "oboooobo", "oooooooo", "oopppooo", "oopppooo", "oooooooo", "oooooooo", "kkkkkkkk"],
           {"o": "#43546d", "b": "#d8b45a", "p": "#38465b", "k": "#2c2622"}, 0, 2)
    s.rows("body", "back", ["o......o", ".o....o.", "..o..o..", "...oo...", "oooooooo", "oooooooo", "oooooooo"], {"o": "#3d4c63"}, 0, 4)
    for side in ("right", "left"):
        s.rect("body", side, 0, 7, 4, 11, "#3b4a60")
        s.rect("body", side, 0, 11, 4, 12, "#2c2622")
    s.rect("body", "back", 0, 11, 8, 12, "#2c2622")
    s.fill("head", "#e0a92e", True, y1=2)
    s.rect("head", "front", 0, 2, 8, 3, "#b98518", True)
    s.rows("head", "front", ["gggg", "gwwg", "gyyg"], {"g": "#4d5358", "w": "#fffbe0", "y": "#ffe88a"}, 2, 0, True)
    for a in ARMS:
        s.fill(a, "#6b5138", y0=10)
    return s


def lumberjack():
    s = Skin("Lumberjack", "a very big beard", ["wood", "forest", "axe", "winter", "job"])
    s.people("#e0ab86", "#a32f2b", "#39424f", "#5a3d26")
    for part in ("body", *ARMS):
        for side in SIDES:
            for y in range(12):
                for x in range(s.face(part, side)[2]):
                    a, b = x % 4 < 2, y % 4 < 2
                    if a or b:
                        s.px(part, side, x, y, shade(rgb("#a32f2b"), .28 if a and b else .62))
    for a in ARMS:
        s.fill(a, "#e0ab86", y0=10, grain=.03)
    s.rows("body", "front", ["b......b"] * 9 + ["kkkyykkk"], {"b": "#4b3524", "k": "#4b3524", "y": "#d4b04c"}, 0, 2)
    s.hair("#7a4424", 6, 3, 0)
    s.eyes("#54748c", 3)
    s.rows("head", "front", ["b......b", "bbbbbbbb", "bbb..bbb", "bbbbbbbb"], {"b": "#7a4424"}, 0, 4)
    s.rect("head", "right", 4, 4, 8, 8, "#74401f", grain=.12)
    s.rect("head", "left", 0, 4, 4, 8, "#74401f", grain=.12)
    s.rows("body", "front", [".bbbbbb.", "..bbbb.."], {"b": "#7a4424"}, 0, 0, True)
    s.fill("head", "#2f5a44", True, y1=2, grain=.1)
    for side in SIDES:
        for x in range(8):
            s.px("head", side, x, 2, "#dfe4dc" if x % 2 else "#c6cdc4", True)
    return s


def beekeeper():
    s = Skin("Beekeeper", "one bee along", ["bees", "honey", "garden", "job"])
    s.people("#d8a27c", "#e9e4d2", "#ddd7c2", "#5b5346")
    s.hair("#5c3a22")
    s.eyes("#5a4630")
    s.rect("head", "front", 3, 6, 5, 7, "#b0705a")
    for a in ARMS:
        s.fill(a, "#c79a3c", y0=9)
    s.rect("body", "front", 3, 0, 4, 11, "#a9a28d")
    s.fill("body", "#a07a35", y0=8, y1=9, ends=False)
    s.rows("body", "front", ["ky", "yk"], {"k": "#2d2618", "y": "#f0bd32"}, 5, 3)
    s.rows("body", "front", ["ww"], {"w": "#dff1f5"}, 5, 2, True)
    s.fill("head", "#d9bf7f", True, y1=2, grain=.1)
    s.fill("head", "#b89a58", True, y0=2, y1=3, ends=False)
    for side in SIDES:
        for y in range(3, 8):
            for x in range(8):
                if (x + y) % 2 == 0 and not (side == "front" and 1 <= x <= 6 and y < 7):
                    s.px("head", side, x, y, "#4a4a42", True)
    return s


def diver():
    s = Skin("Deep Diver", "copper helmet", ["ocean", "water", "sea", "copper"])
    s.people("#c69071", "#4e5d57", "#4e5d57", "#6d6f70")
    s.eyes("#2f5f8a")
    s.fill("body", "#b56a3e", y1=3)
    s.fill("body", "#8c4d2b", y0=3, y1=4, ends=False)
    s.fill("body", "#5a4028", y0=9, y1=10, ends=False)
    for x in (1, 5):
        s.rect("body", "front", x, 5, x + 2, 7, "#8d9294")
    for a in ARMS:
        s.fill(a, "#7a5a36", y0=9)
        s.fill(a, "#b56a3e", y0=8, y1=9, ends=False)
    s.fill("head", "#c2764a", True, grain=.07)
    fx, fy, _, _ = s.face("head", "front", True)
    for y in range(2, 7):                              # the window, open to the face
        for x in range(1, 7):
            s.im.putpixel((fx + x, fy + y), (0, 0, 0, 0))
    s.rows("head", "front", [".cccccc.", "cc....cc", "c......c", "c......c", "c......c", "cc....cc", ".cccccc."], {"c": "#e0a070"}, 0, 1, True)
    for side in ("right", "left"):
        s.rows("head", side, [".ccc.", "c...c", "c...c", "c...c", ".ccc."], {"c": "#e0a070"}, 1, 2, True)
        s.rect("head", side, 2, 3, 5, 6, "#24434f", True)
        s.px("head", side, 2, 3, "#6fa5b5", True)
    s.rect("head", "back", 3, 2, 5, 5, "#7d4526", True)
    for x, y in ((2, 3), (6, 5), (5, 1), (1, 6)):
        s.px("head", "back", x, y, "#5e9a82", True)
    return s


def astronaut():
    s = Skin("Stargazer", "gold visor", ["space", "astronaut", "moon", "stars"])
    s.people("#d9a988", "#e4e7ea", "#dfe3e6", "#8f979c")
    s.fill("head", "#e8ebee")
    s.rows("head", "front", ["ddddaa", "ddaaab", "daaabb", "aaabbb", "aabbbb"], {"d": "#ffe9a0", "a": "#eab53c", "b": "#a8690f"}, 1, 2)
    s.fill("head", "#eef1f3", True, y1=1, grain=.02)
    s.rows("head", "front", ["g......g"] * 6 + ["gggggggg"], {"g": "#a9b1b7"}, 0, 1, True)
    for side in ("right", "left"):
        s.rect("head", side, 2, 3, 6, 6, "#9fa8ae", True)
        s.rect("head", side, 3, 4, 5, 5, "#d0483b", True)
    s.rows("body", "front", ["gggggg", "gkrkbg", "gkkkyg", "gggggg"], {"g": "#aeb6bb", "k": "#2b3238", "r": "#d0483b", "b": "#4c9be0", "y": "#f0c33c"}, 1, 3)
    s.fill("body", "#3a6ea5", y0=9, y1=10, ends=False)
    for part in (*ARMS, *LEGS):
        s.fill(part, "#3a6ea5", y0=3, y1=4, ends=False)
        s.fill(part, "#b9c0c5", y0=6, y1=7, ends=False)
    for a in ARMS:
        s.fill(a, "#8f979c", y0=10)
    s.rect("body", "back", 1, 1, 7, 10, "#c9cfd3", True)
    for y in (3, 6):
        s.rect("body", "back", 2, y, 6, y + 1, "#6f7980", True)
    return s


def knight():
    s = Skin("Green Knight", "eyes in the dark", ["armor", "sword", "castle", "medieval"])
    s.people("#a2abb3", "#8d969e", "#7d868e", "#5c646b")
    s.rows("head", "front", ["kkkkkkkk", "kgkkkkgk", "aaakkaaa", "aakaakaa", "aaaaaaaa", "aakaakaa"], {"k": "#15181c", "g": "#8fe0a4", "a": "#8b949c"}, 0, 2)
    for side in SIDES:
        s.rect("head", side, 0, 0, 8, 1, "#c3cad0")
    s.rect("head", "top", 3, 0, 5, 8, "#2f7a4d", True)
    s.rect("head", "back", 3, 0, 5, 7, "#2a6e45", True)
    s.rect("head", "front", 3, 0, 5, 1, "#37895a", True)
    s.fill("body", "#2f7a4d", True, y0=2, ends=False)
    s.fill("body", "#4b3524", True, y0=7, y1=8, ends=False)
    s.rows("body", "front", ["..ww..", ".wwww.", "..ww..", "..ww.."], {"w": "#dfe8df"}, 1, 3, True)
    for part in LEGS:
        for side in ("front", "back"):
            s.rect(part, side, 0, 0, 4, 3, "#2b7147", True)
        s.fill(part, "#aab3ba", y0=5, y1=7, ends=False)
    for a in ARMS:
        s.fill(a, "#aeb7be", True, y1=3)
        s.fill(a, "#5c646b", y0=9)
    return s


def wizard():
    s = Skin("Night Wizard", "robe of stars", ["magic", "wizard", "stars", "robe"])
    s.people("#e2b795", "#2d2a63", "#262355", "#4a3524")
    s.hair("#dcdfe4", 7, 5, 0)
    s.eyes("#4d8fd6", 3)
    s.rows("head", "front", ["wwwwwwww", "www..www", "wwwwwwww"], {"w": "#e6e9ee"}, 0, 5)
    s.rows("body", "front", ["wwwwww", "wwwwww", ".wwww.", ".wwww.", "..ww.."], {"w": "#dfe3e8"}, 1, 0, True)
    s.fill("head", "#34307a", True, y1=2)
    s.fill("head", "#d9b84a", True, y0=2, y1=3, ends=False)
    s.fill("body", "#c8a63e", y0=8, y1=9, ends=False)
    for part in ("body", *ARMS, *LEGS):
        for side in SIDES:
            w = s.face(part, side)[2]
            for _ in range(w // 2):
                s.px(part, side, s.rnd.randrange(w), s.rnd.randrange(1, 8), s.rnd.choice(["#f4e9a8", "#9fb7f2", "#ffffff"]))
    for a in ARMS:
        s.fill(a, "#c8a63e", True, y0=9, y1=10, ends=False)
        s.fill(a, "#e2b795", y0=10, grain=.03)
    for part in LEGS:
        s.fill(part, "#c8a63e", y0=8, y1=9, ends=False)
    return s


def chef():
    s = Skin("Mess Hall Chef", "soup on the apron", ["cook", "food", "kitchen", "job"])
    s.people("#b57a55", "#eeeae2", "#3a3d44", "#22201f", 9)
    s.hair("#241a15", 5, 4, 0)
    s.eyes("#3d2a1c", 3)
    s.rows("head", "front", ["m.mm.m", ".mmmm."], {"m": "#241a15"}, 1, 5)
    s.fill("head", "#f6f3ec", True, y1=3, grain=.03)
    s.fill("head", "#d6d1c6", True, y0=2, y1=3, ends=False)
    for y in (2, 4, 6):
        for x in (2, 5):
            s.px("body", "front", x, y, "#2b2b2b")
    s.fill("body", "#b8332c", y1=1)
    s.rect("body", "front", 0, 7, 8, 12, "#cfd4d2", True, .03)
    s.fill("body", "#9aa2a0", True, y0=7, y1=8, ends=False)
    for part in LEGS:
        s.rect(part, "front", 0, 0, 4, 5, "#c8cdcb", True, .03)
    for x, y in ((2, 9), (3, 9), (3, 10), (6, 10)):
        s.px("body", "front", x, y, "#c4622d", True)
    return s


def robot():
    s = Skin("Scrap Robot", "slightly rusty", ["robot", "machine", "metal", "redstone"])
    s.people("#8f8a80", "#7d7a73", "#6e6b65", "#4a4844")
    s.rows("head", "front", ["kkkkkk", "kckkck", "kkkkkk"], {"k": "#1b2326", "c": "#63e6e2"}, 1, 2)
    s.rows("head", "front", ["kgkgkg"], {"k": "#3a3835", "g": "#c9c4b8"}, 1, 6)
    for side in ("right", "left"):
        s.rect("head", side, 3, 3, 5, 5, "#c0542f", True)
    s.rect("head", "top", 3, 3, 5, 5, "#d8392f", True)
    s.rows("body", "front", ["kkkkkk", "krrkgk", "krrkgk", "kkkkyk", "kkkkkk"], {"k": "#2a2d2e", "r": "#e0412f", "g": "#5fd07a", "y": "#e8c13a"}, 1, 2)
    for part in (*ARMS, *LEGS):
        s.fill(part, "#33322f", y0=5, y1=6, ends=False)
    s.fill("larm", "#a86a3c", y1=5)
    for part, side in (("body", "back"), ("head", "back"), ("rarm", "front"), ("lleg", "front"), ("head", "left"), ("rleg", "back")):
        w = s.face(part, side)[2]
        for _ in range(w):
            s.px(part, side, s.rnd.randrange(w), s.rnd.randrange(8), s.rnd.choice(["#a5562c", "#8c4524"]))
    for side in ("front", "back"):
        for x in range(8):
            s.px("body", side, x, 10, "#e0b32c" if x // 2 % 2 else "#26241f")
    return s


def farmer():
    s = Skin("Pumpkin Farmer", "carved with love", ["pumpkin", "halloween", "farm", "autumn"])
    s.people("#d8761f", "#6e5a35", "#4a4f5c", "#3a2a1c", 9)
    for side in SIDES:
        for x in (1, 4, 6):
            s.rect("head", side, x, 0, x + 1, 8, "#b85e14")
    s.rect("head", "top", 3, 3, 5, 5, "#4f6b2c")
    s.rows("head", "front", ["kyk..kyk", "yyk..kyy", "kk....kk", "yk.yy.ky", "yyyyyyyy", "kykkkkyk"], {"y": "#ffd95e", "k": "#5a2c0c"}, 0, 2)
    for a in ARMS:
        s.fill(a, "#d9bf6a", y0=9, grain=.15)
    s.rows("body", "front", ["g......g", "gg....gg", ".g....g."], {"g": "#d9bf6a"})
    s.rect("body", "front", 5, 6, 7, 8, "#8f3f34")
    s.fill("body", "#8a6a3a", y0=9, y1=10, ends=False)
    s.rect("rleg", "front", 1, 4, 3, 6, "#7a7440")
    s.rect("lleg", "front", 0, 6, 2, 8, "#7a7440")
    return s


def racer():
    s = Skin("Night Racer", "always the visor", ["race", "drift", "car", "helmet", "driver"])
    s.people("#e9e9e7", "#23262b", "#23262b", "#e8e8e6")
    s.rows("head", "front", ["kkkkkkkk", "kbckkkkk", "kkkkkkkk"], {"k": "#14171b", "b": "#7fb0d8", "c": "#456a86"}, 0, 2)
    s.rect("head", "right", 5, 2, 8, 5, "#14171b", grain=.02)
    s.rect("head", "left", 0, 2, 3, 5, "#14171b", grain=.02)
    for side, y1 in (("top", 8), ("back", 8), ("front", 2)):
        s.rect("head", side, 3, 0, 5, y1, "#8fd19e", grain=.03)
    s.rect("head", "front", 2, 6, 6, 7, "#9a9d9f")
    for side, x, white in (("front", 1, 3), ("back", 5, 4)):   # the same side of the body, front and back
        s.rect("body", side, x, 0, x + 2, 12, "#8fd19e", grain=.03)
        s.rect("body", side, white, 0, white + 1, 12, "#e9e9e7", grain=.03)
    s.rect("body", "front", 5, 3, 7, 4, "#e9e9e7")
    s.fill("body", "#15171a", y0=9, y1=10, ends=False)
    for part, side in (("rarm", "right"), ("larm", "left"), ("rleg", "right"), ("lleg", "left")):
        s.rect(part, side, 1, 0, 3, 9, "#8fd19e", grain=.03)
    for a in ARMS:
        s.fill(a, "#e9e9e7", y0=9)
    return s


def hoodie():
    s = Skin("Fox Hoodie", "ears up, hood on", ["fox", "animal", "hoodie", "cosy"])
    s.people("#efc4a2", "#d9712b", "#3d4a63", "#f0efec", 11)
    s.hair("#4b2e1f", 8, 8, 2)
    s.rows("head", "front", ["h.h..h.h"], {"h": "#4b2e1f"}, 0, 2)
    s.eyes("#4b7d3a")
    s.rect("head", "front", 3, 6, 5, 7, "#c98670")
    for side in ("right", "left", "back", "top"):
        s.rect("head", side, 0, 0, 8, 8, "#d9712b", True, .07)
    s.rows("head", "front", ["koooooko", "oo....oo", "o......o", "o......o", "o......o", "o......o", "o......o", "ww....ww"],
           {"k": "#2c1a12", "o": "#d9712b", "w": "#f6eee2"}, 0, 0, True)
    s.rows("head", "top", [".k....k.", "kwk..kwk"], {"k": "#2c1a12", "w": "#f6eee2"}, 0, 5, True)
    s.rows("body", "front", ["..wwww..", ".wwwwww.", ".wwwwww.", "..wwww..", "..wwww..", "...ww..."], {"w": "#f6eee2"})
    s.rect("body", "front", 1, 8, 7, 11, "#bf5f20")
    s.rect("body", "back", 3, 7, 5, 11, "#e07a32", True)
    s.rect("body", "back", 3, 11, 5, 12, "#f6eee2", True)
    for a in ARMS:
        s.fill(a, "#2c1a12", y0=9, y1=11, ends=False)
    return s


def scout():
    s = Skin("Signal Scout", "radio on the back", ["radio", "scout", "forest", "green"])
    s.people("#d3a07c", "#4f7a52", "#4a4438", "#2b2723", 11)
    s.hair("#1f1b1a", 6, 4, 2)
    s.eyes("#6b4a2c")
    s.rect("head", "front", 3, 6, 5, 7, "#b0705a")
    s.rect("head", "top", 0, 3, 8, 5, "#2a2d31", True)
    for side in ("right", "left"):
        s.rect("head", side, 3, 0, 5, 3, "#2a2d31", True)
        s.rect("head", side, 2, 3, 6, 6, "#3a3f45", True)
        s.rect("head", side, 3, 4, 5, 5, "#8fd19e", True)
    s.rows("head", "front", ["k..", "kkk"], {"k": "#2a2d31"}, 0, 5, True)
    s.rows("body", "front", ["dd.ww.dd", "...dd...", "...dd...", "pp.dd.pp", "pp.dd.pp", "...dd...", "kkkykkkk"],
           {"d": "#3c5f3f", "w": "#e9ecef", "p": "#456b48", "k": "#3a2d20", "y": "#c8a24a"})
    s.rect("body", "back", 1, 1, 7, 9, "#4b5054", True)
    s.rows("body", "back", ["gkkr", "kkkk", "gggg"], {"g": "#8fd19e", "k": "#1f2326", "r": "#c0504d"}, 2, 2, True)
    s.rect("larm", "left", 0, 2, 4, 4, "#e9ecef")
    s.rect("larm", "left", 1, 2, 3, 4, "#8fd19e")
    return s


ALL = [miner, lumberjack, beekeeper, diver, astronaut, knight, wizard, chef, robot, farmer, racer, hoodie, scout]


def main():
    OUT.mkdir(exist_ok=True)
    skins = [f() for f in ALL]
    for s in skins:
        s.save()
    (OUT / "index.json").write_text(json.dumps([{"id": s.id, "name": s.name, "model": "classic", "line": s.line, "tags": s.tags} for s in skins],
                                               indent=1) + "\n")


if __name__ == "__main__":
    main()
