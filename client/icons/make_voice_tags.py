"""The voice mic beside other players' name tags (overlay SmpVoiceTags, owner 2026-12-23) as the bitmap font smp:voice:
U+E120..U+E125 talking at voice level 1..6 (the mic's capsule fills with brand glow from the bottom), U+E126 muted (red
strike), U+E127 deafened (headset, red strike). 16x16 cells drawn at font height 8 (two pixels per font pixel, so the
icon is as tall as the name's letters). The pictures come straight from the HUD badge's grids in SmpVoiceHud.java and the
palette in SmpHudKit.java (one look for both), each with its computed black outline. Run to regenerate."""
import json
import re
from pathlib import Path

from PIL import Image

HERE = Path(__file__).parent
SMP = HERE.parent / "overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp"
SRC = (SMP / "SmpVoiceHud.java").read_text(encoding="utf-8") + (SMP / "SmpHudKit.java").read_text(encoding="utf-8")
GRIDS = {m.group(1): re.findall(r'"([^"]*)"', m.group(2))
         for m in re.finditer(r"static final String\[\] (\w+) = \{(.*?)\};", SRC, re.S)}
PAL = {k: int(v, 16) for k, v in re.findall(r"case '(.)' -> 0x([0-9A-Fa-f]{8})", SRC)}
GLOW, GLOW_DARK = 0xFF8FD19E, 0xFF5FA46F


def rgba(a):
    return (a >> 16) & 255, (a >> 8) & 255, a & 255, 255


def layer(img, rows, ox, lit=0):
    """Same as SmpVoiceHud.layer: shape pixels, then a black outline on empty neighbours of any shape pixel."""
    px = {(x, y): c for y, r in enumerate(rows) for x, c in enumerate(r) if c != "."}
    for (x, y) in px:
        for q in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
            if q not in px and 0 <= q[0] < 16 and 0 <= q[1] < 16:
                img.putpixel((ox + q[0], q[1]), (0, 0, 0, 255))
    for (x, y), c in px.items():
        a = PAL[c]
        if c in "DH" and lit and y >= 9 - lit:
            a = GLOW if (c == "H" or x != 9) else GLOW_DARK
        img.putpixel((ox + x, y), rgba(a))


def main():
    cells = [[("MIC", lvl)] for lvl in range(1, 7)] + [[("MIC", 0), ("STRIKE", 0)], [("HEADSET", 0), ("STRIKE", 0)]]
    img = Image.new("RGBA", (16 * len(cells), 16), (0, 0, 0, 0))
    for i, layers in enumerate(cells):
        for name, lit in layers:
            layer(img, GRIDS[name], i * 16, lit)
    img.save(HERE / "assets/smp/textures/font/voice_tags.png")
    font = {"providers": [{"type": "bitmap", "file": "smp:font/voice_tags.png", "ascent": 7, "height": 8,
                           "chars": ["".join(chr(0xE120 + i) for i in range(len(cells)))]}]}
    (HERE / "assets/smp/font/voice.json").write_text(json.dumps(font, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
