"""What a player is busy with, beside their name tag (QoL batch 4 #1, overlay SmpActivity) as the bitmap font
smp:activity: U+E130 typing, U+E131 a container, U+E132 crafting, U+E133 a book, U+E134 the map, U+E135 the inventory,
U+E136 away. 16x16 cells drawn at font height 8 (two pixels per font pixel, as tall as the name's letters), each with a
computed 1-px black outline, the same way as the voice mic tags (make_voice_tags.py on the voice HUD branch). Run to
regenerate."""
import json
from pathlib import Path

from PIL import Image

HERE = Path(__file__).parent
PAL = {
    "W": 0xFFF2F2F2, "L": 0xFFB9BDC2, "D": 0xFF474B51, "H": 0xFF676D75,    # the HUD kit's greys
    "B": 0xFF9A6A35, "b": 0xFF6A4520, "Y": 0xFFE8B83A,                       # wood, dark wood, gold latch
    "P": 0xFFE9E1C8, "p": 0xFFC4B996, "R": 0xFFB8463F,                       # paper, its shade, the book's cover
    "G": 0xFF8FD19E, "U": 0xFF5C8FD6,                                        # brand glow, map water
}

TYPING = [
    "................",
    "................",
    "................",
    "..WWWWWWWWWWWW..",
    ".WLLLLLLLLLLLLW.",
    ".WLLLLLLLLLLLLW.",
    ".WLLDDLLDDLLDDW.",
    ".WLLDDLLDDLLDDW.",
    ".WLLLLLLLLLLLLW.",
    ".WLLLLLLLLLLLLW.",
    "..WWWWLLWWWWWW..",
    ".....WLW........",
    ".....WW.........",
    "................",
    "................",
    "................",
]
CHEST = [
    "................",
    "................",
    "..bbbbbbbbbbbb..",
    ".bBBBBBBBBBBBBb.",
    ".bBBBBBBBBBBBBb.",
    ".bBBBBBBBBBBBBb.",
    ".bbbbbbYYbbbbbb.",
    ".bBBBBBYYBBBBBb.",
    ".bBBBBBBBBBBBBb.",
    ".bBBBBBBBBBBBBb.",
    ".bBBBBBBBBBBBBb.",
    ".bBBBBBBBBBBBBb.",
    "..bbbbbbbbbbbb..",
    "................",
    "................",
    "................",
]
CRAFT = [
    "................",
    "................",
    "..bbbbbbbbbbbb..",
    ".bBBBBbBBBbBBBb.",
    ".bBHHBbBBBbBHBb.",
    ".bBHHBbBBBbHBBb.",
    ".bbbbbbbbbbbbbb.",
    ".bBBBBbBBBbBBBb.",
    ".bBBBBbBLBbBBBb.",
    ".bBBBBbBBBbBBBb.",
    ".bbbbbbbbbbbbbb.",
    ".bBBBBbBBBbBBBb.",
    "..bbbbbbbbbbbb..",
    "................",
    "................",
    "................",
]
BOOK = [
    "................",
    "................",
    "................",
    "..RRRRRR.RRRRRR.",
    ".RPPPPPPRPPPPPPR",
    ".RPDDDDPRPDDDDPR",
    ".RPPPPPPRPPPPPPR",
    ".RPDDDDPRPDDDPPR",
    ".RPPPPPPRPPPPPPR",
    ".RPDDDPPRPDDDDPR",
    ".RPPPPPPRPPPPPPR",
    ".RpppppppppppppR",
    "..RRRRRRRRRRRRR.",
    "................",
    "................",
    "................",
]
MAP = [
    "................",
    "................",
    "..pppppppppppp..",
    ".pPPPPPPUUUPPPp.",
    ".pPGGPPUUUUPPPp.",
    ".pPGGGPPUUPPPPp.",
    ".pPPGPPPPPPDPPp.",
    ".pPPPPPPPPDRDPp.",
    ".pPPUUPPPPPDPPp.",
    ".pPUUUUPPGGPPPp.",
    ".pPPUUPPGGGPPPp.",
    ".pPPPPPPPPPPPPp.",
    "..pppppppppppp..",
    "................",
    "................",
    "................",
]
BAG = [
    "................",
    "................",
    ".....bbbbbb.....",
    "....b......b....",
    "....b......b....",
    "..bbbbbbbbbbbb..",
    ".bBBBBBBBBBBBBb.",
    ".bBBBBBBBBBBBBb.",
    ".bBBBBbYYbBBBBb.",
    ".bBBBBbYYbBBBBb.",
    ".bBBBBBBBBBBBBb.",
    ".bBBBBBBBBBBBBb.",
    "..bbbbbbbbbbbb..",
    "................",
    "................",
    "................",
]
AWAY = [
    "................",
    "................",
    ".........WWWWW..",
    "............W...",
    "...........W....",
    "..........WWWWW.",
    "................",
    "..LLLLLLL.......",
    ".......L........",
    "......L.........",
    ".....L..........",
    "....L...........",
    "...L............",
    "..LLLLLLL.......",
    "................",
    "................",
]
GLYPHS = (TYPING, CHEST, CRAFT, BOOK, MAP, BAG, AWAY)


def rgba(a):
    return (a >> 16) & 255, (a >> 8) & 255, a & 255, 255


def main():
    img = Image.new("RGBA", (16 * len(GLYPHS), 16), (0, 0, 0, 0))
    for i, rows in enumerate(GLYPHS):
        assert len(rows) == 16 and all(len(r) == 16 for r in rows), i
        px = {(x, y): c for y, r in enumerate(rows) for x, c in enumerate(r) if c != "."}
        for (x, y) in px:
            for q in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
                if q not in px and 0 <= q[0] < 16 and 0 <= q[1] < 16:
                    img.putpixel((i * 16 + q[0], q[1]), (0, 0, 0, 255))
        for (x, y), c in px.items():
            img.putpixel((i * 16 + x, y), rgba(PAL[c]))
    (HERE / "assets/smp/textures/font").mkdir(parents=True, exist_ok=True)
    img.save(HERE / "assets/smp/textures/font/activity.png")
    img.resize((16 * len(GLYPHS) * 8, 16 * 8), Image.NEAREST).save(HERE / "preview-activity.png")
    font = {"providers": [{"type": "bitmap", "file": "smp:font/activity.png", "ascent": 7, "height": 8,
                           "chars": ["".join(chr(0xE130 + i) for i in range(len(GLYPHS)))]}]}
    (HERE / "assets/smp/font/activity.json").write_text(json.dumps(font, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
