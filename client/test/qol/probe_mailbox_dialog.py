"""Probe (not a test of record): how long the letter dialog takes on a fresh browser profile, and what the client
draws between the click on "send the letter" / "add items…" and the game or parcel screen (frame by frame).
Run: pytest -q -s qol/probe_mailbox_dialog.py   (writes frames + a report under $SM_OUT)"""
import base64
import json
import os
import time
from pathlib import Path

from qol_fixtures import GROUND

from .test_mailbox import A, B, BOX, X, Z, close_dialog, dialog_xy, events, place_box, write
from .test_mailbox import mb  # noqa: F401  (fixture)

OUT = Path(os.environ.get("SM_OUT", "/tmp/sm-out"))


class Tap:
    """Every screen change the client logs (with its frame number), timestamped."""

    def __init__(self, p):
        self.lines = []
        p.page.on("console", lambda m: self.lines.append((time.time(), m.text)) if " frame " in m.text and " screen=" in m.text else None)

    def since(self, t):
        out = []
        for ts, text in self.lines:
            if ts >= t:
                frame = text.split(" frame ")[1].split(" ")[0]
                screen = text.split(" screen=")[1].split(" ")[0]
                out.append((round(ts - t, 3), int(frame), screen))
        return out


class Cast:
    """Every frame the page presents (DevTools screencast), timestamped."""

    def __init__(self, p, name):
        self.dir = OUT / name
        self.dir.mkdir(parents=True, exist_ok=True)
        self.cdp = p.page.context.new_cdp_session(p.page)
        self.frames = []
        self.cdp.on("Page.screencastFrame", self._frame)

    def _frame(self, ev):
        self.frames.append((time.time(), ev["data"]))
        try:
            self.cdp.send("Page.screencastFrameAck", {"sessionId": ev["sessionId"]})
        except Exception:
            pass

    def start(self):
        self.frames.clear()
        self.cdp.send("Page.startScreencast", {"format": "jpeg", "quality": 70, "everyNthFrame": 1})

    def stop(self, t0):
        self.cdp.send("Page.stopScreencast")
        out = []
        for i, (ts, data) in enumerate(self.frames):
            f = self.dir / f"{i:03d}_{int((ts - t0) * 1000):+05d}ms.jpg"
            f.write_bytes(base64.b64decode(data))
            out.append(f.name)
        return out


def open_timed(qol, p, tap):
    x, y, z = BOX
    p.aim(x + 2, y, z, at=BOX, dy=0.5)
    p.grab()
    mark = qol.con.mark
    t0 = time.time()
    p.page.mouse.down(button="right")
    p.page.wait_for_timeout(120)
    p.page.mouse.up(button="right")
    server = client = None
    deadline = t0 + 90
    while time.time() < deadline and (server is None or client is None):
        if server is None and events(qol, mark, "dialog"):
            server = time.time() - t0
        if client is None:
            hit = [s for s in tap.since(t0) if "Dialog" in s[2]]
            if hit:
                client = hit[0][0]
        p.page.wait_for_timeout(20)
    return server, client


def test_probe_dialog(qol, mb):  # noqa: F811
    pa, pb = mb
    OUT.mkdir(parents=True, exist_ok=True)
    report = {"open": [], "send": [], "items": [], "cancel": []}
    place_box(qol, pa)
    qol.con.run(f"tp {A} {X - 30.5} {GROUND} {Z + 0.5}")
    # 1. click-to-dialog on fresh profiles
    for profile in range(3):
        qol.forget(B)
        time.sleep(1.5)
        pb = qol.player(B)
        tap = Tap(pb)
        for n in range(3):
            server, client = open_timed(qol, pb, tap)
            report["open"].append({"profile": profile, "open": n, "server_s": server, "client_s": client})
            print("OPEN", report["open"][-1], flush=True)
            pb.page.wait_for_timeout(600)
            if n == 0 and profile == 0:
                pb.page.screenshot(path=str(OUT / "dialog-first-open.png"))
            close_dialog(pb)
            pb.page.wait_for_timeout(800)
    # 2. what is drawn after each button
    tap = Tap(pb)
    cast = Cast(pb, "frames")
    for what, button, letter in (("send", "letter", "frame check"), ("cancel", "cancel", ""), ("items", "items", "with items"),
                                 ("send", "letter", "frame check two"), ("items", "items", "")):
        open_timed(qol, pb, tap)
        write(pb, letter)
        xy = dialog_xy(pb, 0, button)
        pb.page.mouse.move(*xy)
        pb.page.wait_for_timeout(300)
        cast.dir = OUT / f"frames-{what}-{len(report[what])}"
        cast.dir.mkdir(parents=True, exist_ok=True)
        cast.start()
        pb.page.wait_for_timeout(300)
        t0 = time.time()
        pb.page.mouse.click(*xy)
        pb.page.wait_for_timeout(2500)
        files = cast.stop(t0)
        report[what].append({"screens": tap.since(t0), "frames": len(files)})
        print(what.upper(), report[what][-1], flush=True)
        close_dialog(pb)
        pb.close_any_screen()
        pb.page.wait_for_timeout(600)
    (OUT / "report.json").write_text(json.dumps(report, indent=1))
