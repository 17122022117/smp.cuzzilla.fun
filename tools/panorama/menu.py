#!/usr/bin/env python3
"""Photographs the real menu of a built client site with its background turning (no server needed: the page is told the server
refuses the login, which is the screen a player sees when kicked or refused).

  SMP_SITE=<site> tools/heavy.sh client/test/.venv/bin/python tools/panorama/menu.py <out folder> dirs loop sizes others world [--preset fast|fancy|fabulous] [--set harbour]

dirs   four pictures, a quarter turn apart, 1920x1080
loop   one whole turn (about 180 s) as frames, joined into loop.mp4 at twelve times the speed
sizes  desktop, tablet and phone shapes at several GUI scales
others Options outside a world with two of its pages, and the connecting screen
world  with a test server: joining (loading terrain), being kicked out of the world, joining again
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
sys.path[:0] = [str(TEST), str(REPO / "tools")]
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
    def __init__(self, browser, base, w, h, dpr=1, touch=False, gui=0, preset="fast", refuse=True, cookie=None, only=None, before=None):
        opts = ["version:5023", f'graphicsPreset:"{preset}"', f"guiScale:{gui}", "tutorialStep:none"]
        self.ctx = browser.new_context(viewport={"width": w, "height": h}, device_scale_factor=dpr, has_touch=touch, is_mobile=touch)
        self.ctx.add_init_script("localStorage.setItem('minecraft_web:defaults', '3'); if (!localStorage.getItem('mc:/options.txt'))"
                                 f" localStorage.setItem('mc:/options.txt', {json.dumps(chr(10).join(opts) + chr(10))});")
        if cookie:
            self.ctx.add_cookies([cookie])
        page = self.ctx.new_page()
        self.only = only                                                   # a set's name: the client can't get the others
        page.route("**/objects/menu/*/*", lambda r: r.continue_() if self.only in (None, r.request.url.split("/")[-2].split("-")[0])
                   else r.fulfill(status=404))
        if before:
            before(page)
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

    def picture(self):
        """The set behind the menu, once it is there and has faded in."""
        shown = "() => localStorage.getItem('smp.menu-set')"
        self.g.wait_until(lambda: self.page.evaluate(shown), "a menu background")
        self.page.wait_for_timeout(1200)
        return self.page.evaluate(shown)

    def shot(self, path):
        self.page.screenshot(path=str(path))

    def close(self):
        self.ctx.close()


def others(browser, base, out, preset, only) -> None:
    m = Menu(browser, base, 1920, 1080, gui=3, preset=preset, only=only)                # 640x360 GUI pixels
    m.settle()
    m.picture()
    m.page.mouse.click(960, (180 + 48 + 10) * 3)
    m.g.wait_until(lambda: "OptionsScreen" in m.g.screens[-1], "Options")
    m.page.wait_for_timeout(1500)
    m.shot(out / "options.png")
    m.close()
    m = Menu.__new__(Menu)                                               # connecting: the server is said to be up, its socket never answers
    m.ctx = browser.new_context(viewport={"width": 1920, "height": 1080})
    m.page = m.ctx.new_page()
    m.page.route("**/connect-status*", lambda r: r.fulfill(json={"ok": True}))
    m.page.route_web_socket("**/*", lambda ws: None)
    m.g = Game(m.page, base).open()
    m.g.wait_until(lambda: any("ConnectScreen" in s for s in m.g.screens), "the connecting screen")
    m.page.wait_for_timeout(2500)
    print("others:", m.g.screens, flush=True)
    m.shot(out / "connecting.png")
    m.close()


def world(browser, out, preset, only) -> None:
    """The background is thrown out of video memory when a world opens and read again afterwards: is it whole when it is back?"""
    from panorama.render import SetStack
    s = SetStack(SITE, {})
    try:
        s.start()
        m = Menu(browser, s.base, 1920, 1080, gui=3, preset=preset, refuse=False, cookie=s.cookie(), only=only)
        for f in out.glob("join-*.jpg"):
            f.unlink()
        n = 0
        while not m.g.in_world and n < 600:
            m.page.screenshot(path=str(out / f"join-{n:03d}.jpg"), type="jpeg", quality=85)
            print("join", n, m.g.screens[-1], flush=True)
            n += 1
        assert m.g.in_world, m.g.screens
        m.page.wait_for_timeout(3000)
        for turn in ("kick1", "kick2"):
            s.procs["paper"].send(f"kick {stack_mod.PLAYER_NAME} Kicked for the picture")
            for k in range(12):
                m.page.screenshot(path=str(out / f"{turn}-{k:02d}.jpg"), type="jpeg", quality=85)
                m.page.wait_for_timeout(100)
            print(turn, m.g.screens[-4:], flush=True)
            if turn == "kick1":
                seen = len(m.g.screens)
                m.page.mouse.click(960, (180 + 24 + 10) * 3)             # Reconnect
                m.g.wait_until(lambda: len(m.g.screens) > seen and m.g.screens[-1] == "-", "being back in the world")
                m.page.wait_for_timeout(5000)
        m.close()
    finally:
        s.stop()


def main() -> None:
    a = argparse.ArgumentParser()
    a.add_argument("out", type=Path)
    a.add_argument("what", nargs="+", choices=["dirs", "loop", "sizes", "others", "world"])
    a.add_argument("--preset", default="fast", choices=["fast", "fancy", "fabulous"], help="Low (what a new player has: no menu blur), Medium (2), High (5)")
    a.add_argument("--set", help="only this one (default: whichever the client picks)")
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
                m = Menu(b, base, 1920, 1080, preset=a.preset, only=a.set)
                print("screen:", m.settle(), m.picture(), flush=True)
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
                    m = Menu(b, base, w, h, dpr, touch, gui, a.preset, only=a.set)
                    print(name, m.settle(), m.picture(), flush=True)
                    m.shot(a.out / f"size-{name}.png")
                    m.close()
            if "others" in a.what:
                others(b, base, a.out, a.preset, a.set)
            if "world" in a.what:
                world(b, a.out, a.preset, a.set)
            b.close()
    finally:
        srv.terminate()


if __name__ == "__main__":
    main()
