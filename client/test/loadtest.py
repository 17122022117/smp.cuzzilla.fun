#!/usr/bin/env python3
"""Load test against the REAL homelab: N headless browser bots play while the server side is sampled.

  ./ops.sh loadtest-start N MINUTES      (homelab: opens a bot window, prints "name cookie" lines)
  loadtest.py --cookies FILE --lan IP [--minutes M] [--talkers K]   (this PC)
  ./ops.sh loadtest-stop                 (homelab: closes the window, deletes the bot accounts)

The bots go through the whole real path (nginx TLS → gateway → Velocity → Paper, voice relay), mapped to the
homelab's LAN address so the real certificate checks out (--lan; homelab details stay out of the repo). Each bot
walks, jumps, breaks and places (creative test plot), chats now and then; K of them talk on voice nonstop (Chromium's
fake mic); every few minutes each is teleported somewhere new to load fresh chunks. A side thread samples Paper's tick
times (/mspt) and every container's CPU/memory over ssh. Writes loadtest-report.json and prints a summary.
"""
from __future__ import annotations

import argparse
import json
import random
import re
import statistics
import subprocess
import threading
import time
from pathlib import Path

from playwright.sync_api import sync_playwright

HOST = "play.smp.cuzzilla.fun"
SITE = f"https://{HOST}:8443"


def ssh(cmd: str, timeout=30) -> str:
    try:
        return subprocess.run(["ssh", "homelab", cmd], capture_output=True, text=True, timeout=timeout).stdout
    except subprocess.TimeoutExpired:
        return ""


def sampler(stop: threading.Event, out: list, every: float):
    while not stop.is_set():
        t = time.time()
        mspt = ssh("cd ~/smp && docker compose exec -T smp rcon-cli mspt")
        stats = ssh("docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}}'")
        players = ssh("cd ~/smp && docker compose exec -T smp rcon-cli list")
        nums = [float(x) for x in re.findall(r"(\d+\.\d+)", re.sub(r"\x1b\[[0-9;]*m|§.", "", mspt))]
        cpu = {}
        for line in stats.splitlines():
            parts = line.split()
            if len(parts) >= 2 and parts[1].endswith("%"):
                cpu[parts[0]] = float(parts[1][:-1])
        m = re.search(r"There are (\d+)", players)
        out.append({"t": round(t), "mspt": nums[:3], "cpu": cpu, "online": int(m.group(1)) if m else None})
        stop.wait(every)


def bot(browser, name, cookie, talk: bool, minutes: float, lan: str, results: dict, idx: int):
    ctx = browser.new_context(viewport={"width": 854, "height": 480}, ignore_https_errors=False)
    ctx.add_cookies([{"name": "__Host-smp_session", "value": cookie, "domain": HOST, "path": "/", "secure": True,
                      "httpOnly": True, "sameSite": "Lax"}])
    page = ctx.new_page()
    log = {"name": name, "joined": None, "actions": 0, "chats": 0, "errors": 0, "voice_sent": 0}
    results[name] = log
    seen_world = {"v": False}
    page.on("console", lambda m: seen_world.__setitem__("v", seen_world["v"] or " level=true player=true" in m.text))
    try:
        page.goto(SITE + "/game/", timeout=120000)
        deadline = time.time() + 300
        while not seen_world["v"]:
            if time.time() > deadline:
                raise RuntimeError("never reached the world")
            page.wait_for_timeout(1000)
        log["joined"] = round(time.time())
        page.wait_for_timeout(2000)
        page.mouse.click(427, 240)                                   # pointer lock / audio gesture
        if talk:
            page.evaluate("() => { window.__smpVoice.set('mode', 'always'); window.__smpVoice.askMic(); }")
        end = time.time() + minutes * 60
        rnd = random.Random(idx)
        while time.time() < end:
            act = rnd.random()
            if act < 0.45:
                k = rnd.choice(["w", "a", "s", "d"])
                page.keyboard.down(k)
                page.wait_for_timeout(rnd.randint(800, 3000))
                page.keyboard.up(k)
            elif act < 0.6:
                page.keyboard.press("Space")
            elif act < 0.75:
                page.mouse.click(427, 240)                           # break (creative: instant)
            elif act < 0.9:
                page.mouse.click(427, 240, button="right")          # place / use
            elif act < 0.95:
                page.keyboard.press("t")
                page.wait_for_timeout(300)
                page.keyboard.type(f"load test {rnd.randint(1, 999)}")
                page.keyboard.press("Enter")
                log["chats"] += 1
                page.wait_for_timeout(400)
                page.mouse.click(427, 240)
            else:
                page.wait_for_timeout(1500)
            log["actions"] += 1
            page.wait_for_timeout(rnd.randint(200, 700))
        if talk:
            log["voice_sent"] = json.loads(page.evaluate("() => window.__smpVoice.debug()"))["sent"]
    except Exception as e:
        log["errors"] += 1
        log["error"] = str(e)[:200]
    finally:
        ctx.close()


def spread(names: list, stop: threading.Event, every: float):
    """Every few minutes, send each bot somewhere new (fresh chunks), staying inside the test plot's border."""
    rnd = random.Random(7)
    while not stop.wait(every):
        for n in names:
            x, z = rnd.randint(-240, 240), rnd.randint(-240, 240)
            ssh(f"cd ~/smp && docker compose exec -T smp rcon-cli 'tp {n} {x} -60 {z}'", timeout=15)


def summary(samples: list, results: dict, n: int, talkers: int, minutes: float) -> str:
    busy = [s for s in samples if s.get("online") and s["online"] >= max(1, n - 1)]
    avg5 = [s["mspt"][0] for s in busy if s["mspt"]]
    lines = [f"load test: {n} bots ({talkers} talking), {minutes:g} min, {len(busy)} samples with the bots on"]
    if avg5:
        lines.append(f"  tick time (5 s avg): median {statistics.median(avg5):.1f} ms, worst {max(avg5):.1f} ms (50 = full speed)")
    for c in ("smp-smp-1", "smp-gateway-1", "smp-velocity-1", "smp-museum-1"):
        v = [s["cpu"].get(c) for s in busy if s["cpu"].get(c) is not None]
        if v:
            lines.append(f"  {c}: CPU median {statistics.median(v):.0f}%, worst {max(v):.0f}% (100% = one core)")
    for r in results.values():
        lines.append(f"  {r['name']}: joined={'yes' if r['joined'] else 'NO'} actions={r['actions']} chats={r['chats']}"
                     f" voice_frames={r['voice_sent']}" + (f" ERROR {r.get('error')}" if r["errors"] else ""))
    return "\n".join(lines)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cookies", required=True, help='file with "name cookie" lines (./ops.sh loadtest-start)')
    ap.add_argument("--lan", required=True, help="the homelab's LAN address (play.smp.cuzzilla.fun is mapped to it)")
    ap.add_argument("--minutes", type=float, default=10)
    ap.add_argument("--talkers", type=int, default=-1, help="bots talking nonstop (default: half)")
    ap.add_argument("--sample-every", type=float, default=10)
    a = ap.parse_args()
    bots = [l.split() for l in Path(a.cookies).read_text().splitlines() if l.strip()]
    talkers = len(bots) // 2 if a.talkers < 0 else a.talkers
    samples, results, stop = [], {}, threading.Event()
    threading.Thread(target=sampler, args=(stop, samples, a.sample_every), daemon=True).start()
    threading.Thread(target=spread, args=([b[0] for b in bots], stop, 180), daemon=True).start()
    # one browser process per bot (Playwright's sync API isn't thread-safe across contexts of one browser)
    threads = [(name, cookie, i < talkers, i) for i, (name, cookie) in enumerate(bots)]
    workers = []
    for name, cookie, talk, i in threads:
        def run(name=name, cookie=cookie, talk=talk, i=i):
            with sync_playwright() as p2:
                b = p2.chromium.launch(args=["--enable-unsafe-swiftshader", "--use-angle=swiftshader",
                                             "--ignore-gpu-blocklist", "--use-fake-device-for-media-stream",
                                             "--use-fake-ui-for-media-stream", f"--host-resolver-rules=MAP {HOST} {a.lan}"])
                bot(b, name, cookie, talk, a.minutes, a.lan, results, i)
                b.close()
        t = threading.Thread(target=run, daemon=True)
        t.start()
        workers.append(t)
        time.sleep(8)                                                # staggered joins, like real players
    for t in workers:
        t.join(timeout=a.minutes * 60 + 600)
    stop.set()
    Path("loadtest-report.json").write_text(json.dumps({"samples": samples, "bots": results}, indent=1))
    print(summary(samples, results, len(bots), talkers, a.minutes))


if __name__ == "__main__":
    main()
