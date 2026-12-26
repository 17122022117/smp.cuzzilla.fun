"""No shader pack writes an error over the world (owner 2026-12-26: Complementary's "Important Error: Colored Lighting is not
supported on Optifine..."). Its VERYHIGH profile and up, and options players saved before, turn coloured lighting and
world-space reflections on; both need Iris's custom images. The client pins them off (PackOptions.smpPinOff).

Needs the real curated packs (a build without PACKS_DIR)."""
import json
import os

import pytest
from PIL import Image

from qol_fixtures import PLAYERS, stack_mod

PACK = "ComplementaryReimagined_r5.10.zip"
ME = PLAYERS[0][1]
SAVED = {"acl": "COLORED_LIGHTING=512\nWORLD_SPACE_REFLECTIONS=1\n",      # what the top profile saves for the two
         "wsr": "WORLD_SPACE_REFLECTIONS=1\n",                             # alone it prints another message
         "fresh": ""}


def saved_before(p, text):
    """The pack's options file as an earlier visit left it in the browser's storage, then the game loads again."""
    p.g.js("""([path, text]) => new Promise((ok, bad) => {
        const os = globalThis.__minecraftDb.transaction('files', 'readwrite'), f = os.objectStore('files');
        for (let i = 0; i < 3; i++) { f.delete('\\u0001' + path + '\\u0001' + i); }
        if (text) { f.put(new TextEncoder().encode(text).buffer, path); } else { f.delete(path); }
        os.oncomplete = () => ok(true); os.onerror = () => bad(os.error); })""", [f"/config/shaderpacks/{PACK}.txt", text])
    p.g.in_world = False
    p.g.open()
    p.g.wait_until(lambda: p.g.in_world, "in the world again", 240000)
    p.page.wait_for_timeout(2000)


def message_pixels(path) -> int:
    """The pack's messages are near-white text on a darkened picture, top left: count pure white pixels there."""
    im = Image.open(path).convert("RGB")
    return sum(1 for p in im.crop((0, 0, im.width * 2 // 3, im.height // 2)).get_flattened_data() if min(p) > 250)


@pytest.mark.parametrize("name", SAVED)
def test_complementary_never_prints_its_errors(qol, name):
    manifest = json.loads((qol.stack.site / "smp-packs" / "manifest.json").read_text())
    if PACK not in [e["file"] for e in manifest["shaderpacks"]]:
        if os.environ.get("SMP_REQUIRE_REAL_PACKS"):
            pytest.fail("this site has the test packs only; the real-pack tests need the production build")
        pytest.skip("site built with test packs only (PACKS_DIR); needs the curated packs")
    p = qol.player(ME)
    p.close_any_screen()
    qol.con.run(f"tp {ME} ~ ~ ~ 0 60")
    qol.con.run("time set noon")
    p.g.js("() => window.__shaderPack(null)")
    saved_before(p, SAVED[name])
    try:
        p.grab()
        p.page.keyboard.press("F1")
        p.g.js("(n) => window.__shaderPack(n)", PACK)
        p.g.wait_until(lambda: (p.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active",
                       "the shader pack active", 120000)
        p.page.wait_for_timeout(5000)
        log = p.g.js("() => window.__shaderPackStatus()")
        shots = stack_mod.STACK / "shots"
        shots.mkdir(exist_ok=True)
        path = shots / f"complementary-{name}.png"
        p.page.screenshot(path=str(path), timeout=120000)
        assert "COLORED_LIGHTING=" not in log and "WORLD_SPACE_REFLECTIONS=" not in log, log
        assert message_pixels(path) < 40, f"text over the world: {path}"
    finally:
        p.page.keyboard.press("F1")
        p.g.js("() => window.__shaderPack(null)")
        saved_before(p, "")
