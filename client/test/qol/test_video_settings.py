"""Options screens in the browser (owner 2026-12-23): settings that do nothing in a browser or break our mods are hidden
(overlay SmpOptions via webcraft's WebOptionsList; pinned values: test_client_qol.py), including Video Settings' "Exclusive
Fullscreen Mode" slider, which showed a made-up "1920x1080@60 (24bit)" on a 240 Hz screen. The Fullscreen ON/OFF button
stays: browser fullscreen works. And no screen is left with a half row (a lone half-width button next to a gap)."""
import json
import time

A = "smptester"
# English captions (the test profile is en_us); "<caption>:" is how a value button starts
HIDDEN = ["Max Framerate", "Reduce fps when", "Improved Transparency", "Simulation Distance", "Autosave Indicator",
          "Exclusive Fullscreen", "Narrator/Voice", "Directional Audio", "Narrator", "Narrator Hotkey",
          "Only Show Secure Chat", "High Contrast", "Quit Shortcuts", "Monochrome Logo", "Hide Splash Texts",
          "Panorama Scroll Speed", "Rotate with Minecarts", "Cape", "V-Sync", "VSync"]
SCREENS = {"video": "VideoSettingsScreen", "sound": "SoundOptionsScreen", "controls": "SmpControls",
           "chat": "ChatOptionsScreen", "accessibility": "AccessibilityOptionsScreen", "skin": "SkinCustomizationScreen",
           "mouse": "MouseSettingsScreen"}
KEEP = {"video": ["Fullscreen:", "GUI Scale:", "Brightness:", "Chunk Fade:"], "sound": ["Master Volume:", "Closed Captions:"],
        "chat": ["Chat:"], "accessibility": ["High Contrast Block Outlines:", "View Bobbing:"], "skin": ["Hat:", "Main Hand:"]}


def hud_state(p):
    return json.loads(p.g.js("() => window.__smpHud || '{}'"))


def cmd(p, c):
    p.g.js("(c) => { window.__smpHudCmd = c; }", c)


def test_options_screens_hide_the_browser_settings_and_pair_up(qol):
    p = qol.player(A)
    p.close_any_screen()
    try:
        for name, cls in SCREENS.items():
            cmd(p, f"options {name}")
            p.g.wait_until(lambda: (p.g.screens or ["-"])[-1] == cls and hud_state(p).get("labels"), f"{cls} open", 10000)
            time.sleep(0.8)                                    # the state is published every 15 frames
            st = hud_state(p)
            got = st["labels"]
            p.screenshot(f"options-{name}")
            shown = [l for l in got for h in HIDDEN if l == h or l.startswith(h + ":")]
            assert not shown, f"{cls} shows hidden settings: {shown} (all: {got})"
            for k in KEEP.get(name, []):
                assert any(l.startswith(k) for l in got), f"{cls} lost {k!r}: {got}"
            half = [r for r in st["rows"] if len(r) == 1 and r[0] < 200]   # rows of buttons only (headers left out)
            assert not half, f"{cls} has a half row (a lone small button): {st['rows']}"
            p.close_screen()
            p.g.wait_until(lambda: (p.g.screens or ["-"])[-1] == "-", f"{cls} closed", 5000)
    finally:
        if (p.g.screens or ["-"])[-1] != "-":
            p.close_screen()
