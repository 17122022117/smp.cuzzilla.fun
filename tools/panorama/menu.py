#!/usr/bin/env python3
"""Photographs the real menu of a built client site with its background turning (no server needed: the page is told the server
refuses the login, which is the screen a player sees when kicked or refused).

  SMP_SITE=<site> tools/heavy.sh client/test/.venv/bin/python tools/panorama/menu.py <out folder> dirs loop sizes [--blur N]

dirs   four pictures, a quarter turn apart, 1920x1080
loop   one whole turn (about 180 s) as frames, joined into loop.mp4 at twelve times the speed
sizes  desktop, tablet and phone shapes at several GUI scales, plus Options and the connecting screen
"""
from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import time
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
TEST = REPO / "client" / "test"
sys.path.insert(0, str(TEST))
import stack as stack_mod  # noqa: E402
from conftest import SITE, Game  # noqa: E402

REASON = "You're not in the Discord server any more."
TURN = 180.0                              # seconds for 360 degrees at the default speed (0.1 degrees a tick)
SIZES = [                                 # name, css width, height, pixel ratio, touch, GUI scale (0 = automatic)
    ("desktop-1920-auto", 1920, 1080, 1, False, 0), ("desktop-1920-gui2", 1920, 1080, 1, False, 2),
    ("desktop-1920-gui3", 1920, 1080, 1, False, 3), ("desktop-1280-auto", 1280, 720, 1, False, 0),
    ("ultrawide-2560", 2560, 1080, 1, False, 0), ("tablet-1180", 1180, 820, 2, True, 0),
    ("phone-landscape", 844, 390, 3, True, 0), ("phone-landscape-gui2", 844, 390, 3, True, 2), ("phone-portrait", 390, 844, 3, True, 0),
]


class Menu:
    def __init__(self, browser, base, w, h, dpr=1, touch=False, gui=0, blur=None, refuse=True):
        opts = ["version:5023", 'graphicsPreset:"custom"', f"guiScale:{gui}", "tutorialStep:none"]
        if blur is not None:
            opts.append(f"menuBackgroundBlurriness:{blur}")
        self.ctx = browser.new_context(viewport={"width": w, "height": h}, device_scale_factor=dpr, has_touch=touch, is_mobile=touch)
        self.ctx.add_init_script("localStorage.setItem('minecraft_web:defaults', '3'); if (!localStorage.getItem('mc:/options.txt'))"
                                 f" localStorage.setItem('mc:/options.txt', {json.dumps(chr(10).join(opts) + chr(10))});")
        page = self.ctx.new_page()
        if refuse:
            page.route("**/connect-status*", lambda r: r.fulfill(json={"ok": False, "reason": REASON}))
        self.w, self.h, self.page = w, h, page
        self.g = Game(page, base).open()
        self.g.wait_until(lambda: any(s != "-" for s in self.g.screens) and self.g.guns_state in ("", "done", "installed"), "the first screen")

    def settle(self):
        """Waits until the refusal is on screen: the last screen the game reported doesn't change for a while."""
        seen, since = None, time.time()
        while time.time() - since < 6:
            self.page.wait_for_timeout(300)
            now = len(self.g.screens)
            if now != seen or self.g.overlay:
                seen, since = now, time.time()
        return self.g.screens[-1]

    def shot(self, path):
        self.page.screenshot(path=str(path))

    def close(self):
        self.ctx.close()


def main() -> None:
    a = argparse.ArgumentParser()
    a.add_argument("out", type=Path)
    a.add_argument("what", nargs="+", choices=["dirs", "loop", "sizes"])
    a.add_argument("--blur", type=int)
    a = a.parse_args()
    a.out.mkdir(parents=True, exist_ok=True)
    port = stack_mod.free_port()
    srv = subprocess.Popen([sys.executable, str(TEST / "devserver.py"), str(SITE), str(port)], preexec_fn=stack_mod.die_with_parent)
    time.sleep(2)
    base = f"http://127.0.0.1:{port}"
    from playwright.sync_api import sync_playwright
    try:
        with sync_playwright() as p:
            b = p.chromium.launch(args=["--use-angle=vulkan", "--enable-features=Vulkan", "--ignore-gpu-blocklist", "--enable-gpu", "--mute-audio"])
            if "dirs" in a.what or "loop" in a.what:
                m = Menu(b, base, 1920, 1080, blur=a.blur)
                print("screen:", m.settle(), flush=True)
                t0 = time.time()
                if "loop" in a.what:
                    frames = a.out / "frames"
                    shutil.rmtree(frames, ignore_errors=True)
                    frames.mkdir()
                    n = 360
                    for i in range(n):
                        while time.time() - t0 < i * TURN / n:
                            m.page.wait_for_timeout(5)
                        m.page.screenshot(path=str(frames / f"{i:04d}.jpg"), type="jpeg", quality=92)
                    late = time.time() - t0 - (n - 1) * TURN / n
                    print(f"loop: {n} frames, last one {late * 1000:.0f} ms late", flush=True)
                    for k in range(4):
                        shutil.copy(frames / f"{k * n // 4:04d}.jpg", a.out / f"dir{k + 1}.jpg")
                    subprocess.run(["ffmpeg", "-v", "error", "-y", "-framerate", "24", "-i", str(frames / "%04d.jpg"), "-vf", "scale=1280:-2",
                                    "-c:v", "libx264", "-crf", "20", "-pix_fmt", "yuv420p", "-movflags", "+faststart", str(a.out / "loop.mp4")], check=True)
                else:
                    for k in range(4):
                        while time.time() - t0 < k * TURN / 4:
                            m.page.wait_for_timeout(20)
                        m.shot(a.out / f"dir{k + 1}.png")
                m.close()
            if "sizes" in a.what:
                for name, w, h, dpr, touch, gui in SIZES:
                    m = Menu(b, base, w, h, dpr, touch, gui, a.blur)
                    print(name, m.settle(), flush=True)
                    m.shot(a.out / f"size-{name}.png")
                    m.close()
            b.close()
    finally:
        srv.terminate()


if __name__ == "__main__":
    main()
