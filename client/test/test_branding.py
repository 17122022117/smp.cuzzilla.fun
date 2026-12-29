"""smp.cuzzilla.fun branding of the game page (no game server needed). docs/BRANDING.md."""
from pathlib import Path

BRAND = Path(__file__).resolve().parents[2] / "brand"


def test_page_is_branded_not_webcraft_or_mojang(game, server):
    game.open()
    game.wait_booted()
    assert game.page.title() == "SMP.CUZZILLA.FUN"
    assert game.js("document.querySelector('meta[name=theme-color]').content") == "#050607"
    assert game.js("document.getElementById('logo').textContent") == "SMP.CUZZILLA.FUN"
    assert game.js("document.getElementById('boot').getAttribute('aria-label')") == "Loading smp.cuzzilla.fun"
    assert not [u for u in game.requests if "boot-logo" in u], "Mojang boot logo still requested"
    assert game.page.request.get(f"{server}/game/boot-logo.png").status == 404


def test_favicon_and_fonts_are_ours_and_self_hosted(game, server):
    fav = game.page.request.get(f"{server}/game/favicon.png")
    assert fav.status == 200 and fav.body() == (BRAND / "favicon.png").read_bytes()
    for font in ("anton.woff2", "jetbrains-mono.woff2", "arimo-bold.woff2", "noto-arabic-bold.woff2"):
        r = game.page.request.get(f"{server}/game/brand/{font}")
        assert r.status == 200 and r.body() == (BRAND / "fonts" / font).read_bytes(), font
    game.open()
    game.wait_booted()
    game.js("document.fonts.ready.then(() => true)")
    assert game.js("document.fonts.check('40px Anton')"), "Anton did not load (CSP font-src or path)"
    external_fonts = [u for u in game.requests if "fonts.g" in u]
    assert not external_fonts, external_fonts


SPLASH_PROBE = """
new MutationObserver(function (_, obs) {
  var b = document.getElementById('boot');
  if (b && b.classList.contains('gone')) { console.log('[smptest] splash gone'); obs.disconnect(); }
}).observe(document, { subtree: true, attributes: true, attributeFilter: ['class'] });
"""


def test_splash_covers_the_mojang_loading_overlay(game):
    """Webcraft hid its splash on the first frame, revealing vanilla's red Mojang loading overlay. Ours waits it out."""
    game.page.add_init_script(SPLASH_PROBE)
    game.open()
    game.wait_until(lambda: "[smptest] splash gone" in game.console, "the splash to hide", 180000)
    before = game.console[:game.console.index("[smptest] splash gone")]
    # a first visit installs the gun pack and reloads resources right after boot: that overlay is our branded reload
    # screen (qol/test_guns.py::test_resource_reload_screen_is_branded), not Mojang's; judge the boot one before it
    guns = next((i for i, c in enumerate(before) if "[smp] installed " in c and "smp-guns" in c), None)
    # (since 12-21 a first visit waits for the pack BEFORE the game starts: then it is installed before the first frame,
    # nothing reloads, and everything up to the splash hiding is the boot; the test used to cut all of it away)
    if guns is not None and not any(" frame " in c and " overlay=" in c for c in before[:guns]):
        guns = None
    if guns is not None:
        before = before[:guns]
    status = [c for c in before if " frame " in c and " overlay=" in c]
    assert status, "no frame status before the splash hid"
    if guns is None:   # (with the gun pack, its reload can be the first overlay this page logs)
        assert any("overlay=LoadingOverlay" in c for c in status), "test didn't observe the loading overlay at all"
    assert "overlay=LoadingOverlay" not in status[-1], f"splash hid while the Mojang overlay was still up: {status[-1]}"


def test_the_web_app_manifest_can_be_installed_on_android(game, server):
    """Review CIN-14: Chrome only offers a real install (fullscreen, landscape) with a 192 and a 512 icon."""
    m = game.page.request.get(f"{server}/game/manifest.webmanifest").json()
    sizes = {(i["sizes"], i.get("purpose", "any")) for i in m["icons"]}
    assert {("192x192", "any"), ("512x512", "any"), ("512x512", "maskable")} <= sizes, sizes
    assert m["id"] and m["display"] == "fullscreen"
    for i in m["icons"]:
        r = game.page.request.get(f"{server}/game/{i['src']}")
        assert r.status == 200 and r.body()[:8] == b"\x89PNG\r\n\x1a\n", i
