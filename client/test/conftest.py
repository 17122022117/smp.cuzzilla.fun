import os
import re
import socket
import subprocess
import sys
import time
from pathlib import Path

import pytest
from playwright.sync_api import sync_playwright

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from ports import free_port  # noqa: E402
from workdir import WEBCRAFT_BUILD  # noqa: E402  (beside the repo, see workdir.py)

SITE = Path(os.environ.get("SMP_SITE", str(WEBCRAFT_BUILD / "site")))
# the webcraft checkout (patched sources): the test site lives outside it (tools/build-sites.sh, build.sh runs git clean)
TREE = Path(os.environ.get("SMP_WEBCRAFT_TREE", str(WEBCRAFT_BUILD)))
BOOT_TIMEOUT_MS = int(os.environ.get("SMP_BOOT_TIMEOUT_MS", "180000"))
SCREEN_RE = re.compile(r" screen=(\S+)")


@pytest.fixture(scope="session")
def server():
    port = free_port()
    import stack                         # (its servers die with this process: stack.die_with_parent)
    proc = subprocess.Popen([sys.executable, str(HERE / "devserver.py"), str(SITE), str(port)],
                            preexec_fn=stack.die_with_parent)
    for _ in range(100):
        try:
            socket.create_connection(("127.0.0.1", port), 0.2).close()
            break
        except OSError:
            time.sleep(0.1)
    yield f"http://127.0.0.1:{port}"
    proc.terminate()


SOFTWARE_GL = ["--enable-unsafe-swiftshader", "--use-angle=swiftshader", "--ignore-gpu-blocklist"]


@pytest.fixture(scope="session")
def browser():
    with sync_playwright() as p:
        gpu = ["--use-angle=vulkan", "--enable-features=Vulkan", "--ignore-gpu-blocklist", "--enable-gpu"] \
            if os.environ.get("SMP_GPU") == "1" else list(SOFTWARE_GL)
        if os.environ.get("SMP_UNCAP") in ("1", "2"):   # frame-time measurements (TV spike): no vsync (1: no frame cap either)
            gpu += ["--disable-gpu-vsync"] + (["--disable-frame-rate-limit"] if os.environ["SMP_UNCAP"] == "1" else [])
        other = os.environ.get("SMP_BROWSER", "chromium")
        if other in ("firefox", "webkit"):              # the car suites on the other engines; no Chromium flags there
            b = getattr(p, other).launch()
            yield b
            b.close()
            return
        b = p.chromium.launch(args=gpu + [
                                    "--mute-audio",      # never a sound on this PC (Playwright's headless default too)
                                    # proximity voice tests: a fake microphone (a steady tone), no permission prompt
                                    "--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream"])
        yield b
        b.close()


@pytest.fixture
def software_browser(browser):
    """A browser that draws WebGL on the CPU (SwiftShader) whatever SMP_GPU says: what a player with hardware
    acceleration off has. For the tests about exactly that (the browser settings card); with SMP_GPU=1 the shared
    browser has a real GPU and those tests failed (the "order-dependent" failures of the 12-21 smoke run)."""
    if os.environ.get("SMP_GPU") != "1":
        yield browser
        return
    b = browser.browser_type.launch(args=list(SOFTWARE_GL))
    try:
        yield b
    finally:
        b.close()


# Browser tabs that died during this session: (when, what the tab was, memory left on the machine). A dead tab is a
# player who silently left the server, so the tests after it fail with things like "no such player" / KeyError: the
# 12-21 smoke run's four test_fps failures were the kernel's OOM killer taking a renderer (journalctl -k), not a bug.
CRASHES: list[tuple[float, str, str]] = []


def _mem_available() -> str:
    try:
        kb = next(int(l.split()[1]) for l in open("/proc/meminfo") if l.startswith("MemAvailable:"))
        return f"{kb / 1048576:.1f} GB available"
    except Exception:  # noqa: BLE001 - not Linux
        return "memory unknown"


@pytest.hookimpl(hookwrapper=True)
def pytest_runtest_makereport(item, call):
    """A failure after a tab died says so: the run doesn't count (rerun with room; `journalctl -k | grep -i oom`)."""
    rep = (yield).get_result()
    if rep.failed and CRASHES:
        lines = [f"{time.strftime('%H:%M:%S', time.localtime(t))}  {what}  ({mem} when it died)" for t, what, mem in CRASHES]
        rep.sections.append(("BROWSER TAB CRASHED in this run (out of memory? this result doesn't count)", "\n".join(lines)))


class Game:
    """A booted game page plus everything it logged and requested."""

    def __init__(self, page, base):
        self.page = page
        self.base = base
        self.console: list[str] = []
        self.screens: list[str] = []
        self.requests: list[str] = []
        self.in_world = False
        self.in_world_ever = False
        self.dialogs: list[str] = []
        # A fresh browser profile is a first visit: the game waits for the gun pack (~35 MB) before it starts (SmpPacks
        # .beforeBoot), so resources load once. When that wait gives up (60 s), the pack is stored later and reloads
        # resources while the player is already in the world; "in the world" waits for that too (a slow machine otherwise
        # lands the reload in the middle of a test).
        self.guns_state = ""                       # "" | "fetching" | "installed" | "reloading" | "done"
        self._last_frame = ""
        self.overlay = False                       # a loading overlay (resource reload) is up
        self.crashed = False
        page.on("console", self._on_console)
        page.on("dialog", self._on_dialog)
        page.on("request", self._on_request)
        page.on("crash", self._on_crash)

    def _on_crash(self, page):
        self.crashed = True
        CRASHES.append((time.time(), page.url, _mem_available()))

    def _on_request(self, r):
        self.requests.append(r.url)
        if "smp-guns" in r.url and not self.guns_state:
            self.guns_state = "fetching"

    def _on_console(self, msg):
        text = msg.text
        self.console.append(text)
        m = SCREEN_RE.search(text)
        if m and (not self.screens or self.screens[-1] != m.group(1)):
            self.screens.append(m.group(1))
        if "[smp] installed " in text and "smp-guns" in text:
            self.guns_state = "installed"
        if "[smp] gun pack ready before the game started" in text:   # first visit waited for it: no reload coming
            self.guns_state = "done"
        elif "[smp] gun pack:" in text:          # enabling it failed: nothing more is coming
            self.guns_state = "done"
        if " frame " in text and " screen=" in text:
            self._last_frame = text
        else:
            return
        overlay = " overlay=-" not in text
        self.overlay = overlay
        if overlay and self.guns_state == "installed":
            self.guns_state = "reloading"
        elif not overlay and self.guns_state == "reloading":
            self.guns_state = "done"
        settled = not overlay and self.guns_state in ("", "done")
        self.in_world = " level=true player=true" in text and settled
        self.in_world_ever = self.in_world_ever or self.in_world

    def _on_dialog(self, dialog):
        # record every dialog; let a leave-page (beforeunload) prompt through so reloads/navigations still work
        self.dialogs.append(dialog.type)
        dialog.accept() if dialog.type == "beforeunload" else dialog.dismiss()

    def open(self, path="/game/"):
        self.page.goto(self.base + path)
        return self

    def wait_screen(self, predicate, timeout_ms=BOOT_TIMEOUT_MS):
        deadline = time.time() + timeout_ms / 1000
        while time.time() < deadline:
            if any(predicate(s) for s in self.screens):
                return
            self.page.wait_for_timeout(250)
        raise AssertionError(f"screen not reached; seen: {self.screens[-20:]}; last console: {self.console[-15:]}")

    def wait_until(self, cond, what, timeout_ms=BOOT_TIMEOUT_MS):
        deadline = time.time() + timeout_ms / 1000
        while time.time() < deadline:
            if cond():
                return
            self.page.wait_for_timeout(250)
        frames = [c for c in self.console if " frame " in c or "[smp] " in c][-12:]
        raise AssertionError(f"timed out waiting for {what}; screens: {self.screens[-15:]}; gun pack: {self.guns_state!r}; "
                             f"frames/packs: {frames}; console: {self.console[-10:]}")

    def wait_booted(self):
        # any rendered screen (the shell's frame log) means the engine is up
        self.wait_screen(lambda s: s != "-")

    def js(self, expr, arg=None):
        return self.page.evaluate(expr, arg)


@pytest.fixture
def game(browser, server):
    ctx = browser.new_context(viewport={"width": 1280, "height": 720})
    page = ctx.new_page()
    g = Game(page, server)
    yield g
    ctx.close()


@pytest.fixture
def shared_context(browser, server):
    """A context that persists IndexedDB/localStorage across several page loads in one test."""
    ctx = browser.new_context(viewport={"width": 1280, "height": 720})
    yield ctx, server
    ctx.close()
