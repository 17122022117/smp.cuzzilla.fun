"""A Chromium on a virtual screen of its own (Dockerfile here), pressed and clicked by the window system (xdotool) and asked through plain
DevTools messages. No Playwright: it pretends the page has the focus and runs every script as if the player had just clicked, so a page would
get fullscreen that a player's browser refuses. Here a right that needs a click needs a click (test_hop_fullscreen.py checks that first).
"""
import asyncio
import json
import subprocess
import threading
import time
import urllib.request
from pathlib import Path

import aiohttp

IMAGE, HIGH = "smp-x11", 800
# a controller of the system's own (pad.py), where the machine lets us make one
PAD = ("--device", "/dev/uinput", "--device-cgroup-rule", "c 13:* rmw", "-v", "/dev/input:/dev/input", "-v", "/run/udev:/run/udev:ro")


class Loop:
    """An asyncio loop in a thread: the DevTools socket, and a test's own web server."""

    def __init__(self):
        self.loop = asyncio.new_event_loop()
        threading.Thread(target=self.loop.run_forever, daemon=True).start()

    def __call__(self, coro, timeout=60):
        return asyncio.run_coroutine_threadsafe(coro, self.loop).result(timeout)


class Screen:
    def __init__(self, port, run=None, flags=""):
        self.port, self.name, self.run = port, f"smp-x11-{port}", run or Loop()
        self.pad = Path("/dev/uinput").exists()
        subprocess.run(["docker", "build", "-q", "-t", IMAGE, str(Path(__file__).parent)], check=True, capture_output=True, timeout=600)
        subprocess.run(["docker", "run", "-d", "--rm", "--init", "--network", "host", "--shm-size", "2g", *(PAD if self.pad else ()), "--name", self.name, IMAGE],
                       check=True, capture_output=True)
        time.sleep(3)
        self.sh(f"chromium --no-sandbox --mute-audio --no-first-run --user-data-dir=/tmp/p --enable-unsafe-swiftshader {flags}"
                f" --remote-debugging-port={port} about:blank >/tmp/chromium.log 2>&1", "-d")
        self.log, self.n, self.waiting, self.dialogs = [], 0, {}, []
        for _ in range(60):
            try:
                page = self.tabs()[0]
                break
            except (OSError, IndexError):
                time.sleep(0.5)
        self.run(self._open(page["webSocketDebuggerUrl"]))
        for d in ("Page", "Runtime", "Network"):
            self.cdp(d + ".enable")

    def tabs(self):
        with urllib.request.urlopen(f"http://127.0.0.1:{self.port}/json/list", timeout=3) as r:
            return [t for t in json.load(r) if t["type"] == "page"]

    async def _open(self, url):
        self.http = aiohttp.ClientSession()
        self.ws = await self.http.ws_connect(url, max_msg_size=0)
        self.reader = asyncio.ensure_future(self._read())

    async def _read(self):
        async for m in self.ws:
            d = json.loads(m.data)
            if "id" in d:
                f = self.waiting.pop(d["id"], None)
                if f and not f.done():
                    f.set_result(d)
            elif d["method"] == "Runtime.consoleAPICalled":
                self.log.append(" ".join(str(a.get("value", a.get("description", ""))) for a in d["params"]["args"]))
            elif d["method"] == "Page.javascriptDialogOpening":
                self.dialogs.append(d["params"]["type"])

    async def _ask(self, method, params):
        self.n += 1
        f = self.waiting[self.n] = asyncio.get_running_loop().create_future()
        await self.ws.send_json({"id": self.n, "method": method, "params": params})
        return await asyncio.wait_for(f, 50)

    def cdp(self, method, **params):
        r = self.run(self._ask(method, params))
        assert "error" not in r, (method, r)
        return r["result"]

    def js(self, expr):
        """What the page says, without lending it a click (userGesture stays off)."""
        r = self.cdp("Runtime.evaluate", expression=expr, returnByValue=True, awaitPromise=True)
        assert "exceptionDetails" not in r, r["exceptionDetails"]
        return r["result"].get("value")

    def sh(self, line, *flags):
        return subprocess.run(["docker", "exec", *flags, "-e", "DISPLAY=:9", self.name, "bash", "-c", line], check=True, capture_output=True,
                              text=True, timeout=40).stdout

    def close(self):
        subprocess.run(["docker", "rm", "-f", self.name], capture_output=True)

    # ---- the player's hands
    def key(self, *keys):
        self.sh("xdotool key " + " ".join(keys))

    def click(self, x=12, y=HIGH - 12):
        self.sh(f"xdotool mousemove {x} {y} click 1")

    def press_a(self):
        """A on a controller that is plugged in for it (about 3 s)."""
        subprocess.run(["docker", "cp", str(Path(__file__).with_name("pad.py")), self.name + ":/pad.py"], check=True, capture_output=True)
        self.sh("python3 /pad.py")

    def shot(self, path):
        import base64
        Path(path).write_bytes(base64.b64decode(self.cdp("Page.captureScreenshot")["data"]))

    # ---- what came of it
    def full(self):
        s = self.js("[!!document.fullscreenElement, matchMedia('(display-mode: fullscreen)').matches, innerHeight]")
        return "page" if s[0] else "browser" if s[1] or s[2] >= HIGH else "window"

    def until(self, cond, what, seconds=10):
        end = time.time() + seconds
        while time.time() < end:
            try:
                if cond():
                    return
            except (AssertionError, asyncio.TimeoutError):      # between two pages
                pass
            time.sleep(0.1)
        raise AssertionError(f"not {what}; at {self.js('location.href')}, {self.full()}; {self.log[-8:]}")

    def is_(self, want, what, seconds=6, stays=1.0):
        end = time.time() + seconds
        while self.full() != want and time.time() < end:
            time.sleep(0.1)
        time.sleep(stays)
        got = self.full()
        print(f"{what}: {got}")
        assert got == want, f"{what}: {got}, not {want}"
