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
SITE = Path(os.environ.get("SMP_SITE", str(Path.home() / "webcraft-build" / "site")))
# the webcraft checkout (patched sources): the test site lives outside it (tools/build-sites.sh, build.sh runs git clean)
TREE = Path(os.environ.get("SMP_WEBCRAFT_TREE", str(Path.home() / "webcraft-build")))
BOOT_TIMEOUT_MS = int(os.environ.get("SMP_BOOT_TIMEOUT_MS", "180000"))
SCREEN_RE = re.compile(r" screen=(\S+)")


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


@pytest.fixture(scope="session")
def server():
    port = free_port()
    proc = subprocess.Popen([sys.executable, str(HERE / "devserver.py"), str(SITE), str(port)])
    for _ in range(100):
        try:
            socket.create_connection(("127.0.0.1", port), 0.2).close()
            break
        except OSError:
            time.sleep(0.1)
    yield f"http://127.0.0.1:{port}"
    proc.terminate()


@pytest.fixture(scope="session")
def browser():
    with sync_playwright() as p:
        gpu = ["--use-angle=vulkan", "--enable-features=Vulkan", "--ignore-gpu-blocklist", "--enable-gpu"] \
            if os.environ.get("SMP_GPU") == "1" else ["--enable-unsafe-swiftshader", "--use-angle=swiftshader", "--ignore-gpu-blocklist"]
        b = p.chromium.launch(args=gpu + [
                                    # proximity voice tests: a fake microphone (a steady tone), no permission prompt
                                    "--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream"])
        yield b
        b.close()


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
        page.on("console", self._on_console)
        page.on("dialog", self._on_dialog)
        page.on("request", lambda r: self.requests.append(r.url))

    def _on_console(self, msg):
        text = msg.text
        self.console.append(text)
        m = SCREEN_RE.search(text)
        if m and (not self.screens or self.screens[-1] != m.group(1)):
            self.screens.append(m.group(1))
        if " frame " in text and " screen=" in text:
            self.in_world = " level=true player=true" in text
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
        raise AssertionError(f"timed out waiting for {what}; screens: {self.screens[-15:]}; console: {self.console[-10:]}")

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
