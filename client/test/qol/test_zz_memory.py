"""Phone memory check (GUNS-PLAN § open items): one phone-emulated page (touch, 844x390 at 3x, iPhone user agent, 4 cores)
joins, holds every gun, fits attachments, aims every optic kind, turns a shader pack on and off, then plays ~10 minutes.
For numbers, not asserts, so it only runs when asked:

    SMP_MEMORY=1 [SMP_GPU=1] SMP_SITE=<workdir>/webcraft-sites/glassreal .venv/bin/python -m pytest -q -s qol/test_zz_memory.py

Samples (every phase + every 10 s of play, after a forced GC): renderer + GPU process RSS/PSS, JS heap (incl. the wasm GC
heap), wasm linear memories, and what the page asked the GPU to hold (qol/memhook.js counts every allocation call).
Written to <stack>/shots/memory-<gpu|soft>.json.
"""
import json
import os
import re
import time
from pathlib import Path

import pytest

from qol_fixtures import GROUND, PLAYERS, Driver
from stack import SMP, STACK

pytestmark = pytest.mark.skipif(os.environ.get("SMP_MEMORY") != "1", reason="SMP_MEMORY not set")
MODE = "gpu" if os.environ.get("SMP_GPU") == "1" else "soft"
PLAY_S = int(os.environ.get("SMP_MEMORY_PLAY_S", "600"))
SHADER = os.environ.get("SMP_MEMORY_SHADER", "MakeUp-UltraFast-9.6b.zip")
PROFILE = os.environ.get("SMP_MEMORY_PROFILE") == "1"   # quick mode: join + settle, then who holds the heap
JOIN_MS = int(os.environ.get("SMP_MEMORY_JOIN_MS", "2000"))   # join sampling (500: catches a short reload peak)
HOOK = (Path(__file__).parent / "memhook.js").read_text()
UA = ("Mozilla/5.0 (iPhone; CPU iPhone OS 18_2 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.2 "
      "Mobile/15E148 Safari/604.1")
NAME = PLAYERS[2][1]
X, Z = 700, 300
MB = 1 << 20


def proc_mem(pid):
    out = {}
    try:
        for line in Path(f"/proc/{pid}/smaps_rollup").read_text().splitlines():
            k, *v = line.split()
            if k in ("Rss:", "Pss:"):
                out[k[:-1].lower()] = int(v[0]) * 1024
    except OSError:
        pass
    return out


def gun_list():
    text = (SMP / "smp/polish/src/main/resources/attachments.yml").read_text()
    return re.findall(r"^  (\w+): \[", text, re.M)


def test_phone_memory(qol):
    cdp = qol.browser.new_browser_cdp_session()
    ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, device_scale_factor=3, is_mobile=True,
                                  has_touch=True, user_agent=UA)
    ctx.add_init_script("Object.defineProperty(navigator, 'hardwareConcurrency', {get: () => 4});"
                        "try { localStorage.setItem('smp.voice', JSON.stringify({mode: 'off'})) } catch (e) {}")
    ctx.add_init_script(HOOK)
    from conftest import Game
    uid = next(u for u, n in PLAYERS if n == NAME)
    ctx.add_cookies([qol.stack.cookie(uid)])
    page = ctx.new_page()
    pcdp = ctx.new_cdp_session(page)
    pcdp.send("HeapProfiler.enable")
    if PROFILE:
        pcdp.send("HeapProfiler.startSampling", {"samplingInterval": 32768})
    g = Game(page, qol.stack.base)
    samples, t0 = [], time.time()

    def sample(phase, gc=False):
        if gc:
            try:
                pcdp.send("HeapProfiler.collectGarbage")
            except Exception:
                pass
        procs = cdp.send("SystemInfo.getProcessInfo")["processInfo"]
        rend = max((dict(proc_mem(p["id"]), pid=p["id"]) for p in procs if p["type"] == "renderer"),
                   key=lambda m: m.get("rss", 0), default={})
        gpu = next((proc_mem(p["id"]) for p in procs if p["type"] == "GPU"), {})
        try:
            js = page.evaluate("() => window.__smpMemRead && window.__smpMemRead()") or {}
            hu = pcdp.send("Runtime.getHeapUsage")
            js["heap"], js["heapTotal"] = hu["usedSize"], hu["totalSize"]
        except Exception:
            js = {}
        s = {"t": round(time.time() - t0, 1), "phase": phase, "renderer": rend, "gpu": gpu,
             **{k: js.get(k) for k in ("tex", "buf", "rb", "ntex", "nbuf", "wasm", "nmem", "heap", "heapTotal", "canvas",
                                       "uploads", "uploadBytes", "peak", "audio", "audioN", "audioAll")}}
        samples.append(s)
        print(f"{s['t']:7.1f} {phase:28s} rss {rend.get('rss', 0) / MB:6.0f} pss {rend.get('pss', 0) / MB:6.0f} "
              f"gpu {gpu.get('rss', 0) / MB:6.0f} heap {(s['heap'] or 0) / MB:5.0f} wasm {(s['wasm'] or 0) / MB:5.0f} "
              f"tex {(s['tex'] or 0) / MB:5.0f} buf {(s['buf'] or 0) / MB:5.0f} rb {(s['rb'] or 0) / MB:4.0f} "
              f"audio {(s['audio'] or 0) / MB:4.0f}/{s['audioN'] or 0}", flush=True)
        return js

    try:
        g.open()
        while not g.in_world:                                 # the join, first visit (gun pack download + reload)
            if time.time() - t0 > 400:
                raise AssertionError(f"never in the world: {g.console[-10:]}")
            sample("join" + (" (gun pack " + g.guns_state + ")" if g.guns_state else ""))
            page.wait_for_timeout(JOIN_MS)
        page.wait_for_timeout(5000)
        js = sample("in world", gc=True)
        big0 = js.get("big")
        qol.con.run(f"gamemode survival {NAME}")
        qol.scene.clear_area(X, Z, r=10)
        qol.scene.tp(NAME, X, GROUND, Z)
        qol.con.run("time set 6000")
        page.wait_for_timeout(15000)
        d = Driver(g, NAME, qol.con)
        d._pos = (422, 195)

        def grab():
            try:
                d.grab()
            except AssertionError as e:
                print("   no pointer lock:", str(e)[:200], flush=True)
        sample("settled 15 s", gc=True)
        if PROFILE:
            prof = pcdp.send("HeapProfiler.stopSampling")["profile"]
            by_fn, by_stack = {}, {}

            def walk(n, stack):
                f = n["callFrame"]
                name = (f["functionName"] or "(anon)") + " " + f["url"].rsplit("/", 1)[-1] + ":" + str(f["lineNumber"])
                st = stack + [name]
                if n["selfSize"]:
                    by_fn[name] = by_fn.get(name, 0) + n["selfSize"]
                    key = " < ".join(reversed(st[-5:]))
                    by_stack[key] = by_stack.get(key, 0) + n["selfSize"]
                for c in n.get("children", []):
                    walk(c, st)
            walk(prof["head"], [])
            total = sum(by_fn.values())
            print(f"   sampled live heap: {total / MB:.0f} MB", flush=True)
            for k, v in sorted(by_fn.items(), key=lambda x: -x[1])[:40]:
                print(f"   fn {v / MB:7.1f} MB  {k[:160]}", flush=True)
            for k, v in sorted(by_stack.items(), key=lambda x: -x[1])[:40]:
                print(f"   st {v / MB:7.1f} MB  {k[:400]}", flush=True)
            (STACK / "shots").mkdir(parents=True, exist_ok=True)
            (STACK / "shots" / f"heap-profile-{MODE}.json").write_text(json.dumps(prof))
            return

        guns = gun_list()
        for i, gun in enumerate(guns):                        # every gun in the hand (models, textures, animations)
            qol.scene.clear_inv(NAME)
            qol.con.test("state", "gun-give", f"{NAME} {gun}")
            grab()
            page.keyboard.press("1")
            page.wait_for_timeout(1800)
            if i % 6 == 5:
                sample(f"guns {i + 1}/{len(guns)}")
        sample("after every gun", gc=True)

        qol.scene.clear_inv(NAME)
        qol.con.test("state", "gun-give", f"{NAME} m4a1")
        qol.con.test("state", "gun-give", f"{NAME} ammo rifle 64")
        page.keyboard.press("1")
        page.wait_for_timeout(1500)
        qol.con.test("state", "gun-attach", f"{NAME} muzzle=muzzle_silencer_ursus;grip=grip_magpul_afg;laser=laser_peq15;"
                     "stock=stock_moe;extended_mag=extended_mag_2")
        optics = ["scope_acog_ta31", "scope_c79", "scope_hamr", "scope_elcan_4x", "scope_lpvo_1_6", "scope_vudu",
                  "scope_xm157", "scope_reap_ir", "scope_amg_10", "scope_qmk152", "sight_exp3", "sight_t2", "sight_uh1",
                  "sight_okp7", "oem_sight_1"]
        for i, o in enumerate(optics):                       # every optic kind on the phone: stencil + the lens copy
            qol.con.test("state", "gun-attach", f"{NAME} scope={o}")
            grab()
            page.wait_for_timeout(800)
            page.mouse.down(button="right")
            page.wait_for_timeout(1500)
            page.mouse.up(button="right")
            page.wait_for_timeout(400)
            if i % 5 == 4:
                sample(f"optics {i + 1}/{len(optics)}")
        js = sample("after optics", gc=True)
        for label, n in js.get("big") or []:
            print(f"   texture {n / MB:6.1f} MB  {label}", flush=True)

        if SHADER:
            page.evaluate("(n) => window.__shaderPack(n)", SHADER)
            g.wait_until(lambda: (page.evaluate("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip()
                         == "Active", "the shader pack active", 120000)
            page.wait_for_timeout(8000)
            sample("shader pack on", gc=True)
            page.mouse.down(button="right")
            page.wait_for_timeout(1500)
            sample("shader pack, aimed")
            page.mouse.up(button="right")
            page.evaluate("() => window.__shaderPack(null)")
            page.wait_for_timeout(10000)
            sample("shader pack off", gc=True)

        start = time.time()                                   # ~10 minutes of play: guns, aiming, walking, turning
        k = 0
        play = [x for x in guns if x not in ("rpg7", "m320")]  # launchers: a blast at our feet would end the run
        while time.time() - start < PLAY_S:
            gun = play[k % len(play)]
            qol.scene.clear_inv(NAME)
            qol.con.test("state", "gun-give", f"{NAME} {gun}")
            for kind in ("rifle", "pistol", "shell", "sniper"):           # no rockets: a blast at our feet
                qol.con.test("state", "gun-give", f"{NAME} ammo {kind} 64")
            grab()
            page.keyboard.press("1")
            page.wait_for_timeout(700)
            page.mouse.down()
            page.wait_for_timeout(500)
            page.mouse.up()
            page.keyboard.press("r")
            page.wait_for_timeout(2500)
            if k % 3 == 0:
                page.keyboard.press("i")                    # inspect (the longest sounds)
                page.wait_for_timeout(2000)
            page.keyboard.down("w")
            page.mouse.move(300 + (k % 7) * 60, 200)
            page.wait_for_timeout(1200)
            page.keyboard.up("w")
            page.mouse.down(button="right")
            page.wait_for_timeout(900)
            page.mouse.up(button="right")
            if k % 4 == 0:
                qol.scene.tp(NAME, X + (k % 5) * 40 - 80, GROUND, Z + (k % 3) * 40)   # new chunks now and then
            k += 1
            if k % 4 == 0:
                sample(f"play {int(time.time() - start)} s", gc=True)
        js = sample("end", gc=True)
        page.close()
        page = ctx.new_page()
        pcdp = ctx.new_cdp_session(page)
        g = Game(page, qol.stack.base)
        t1 = time.time()
        g.open()
        while not g.in_world:
            if time.time() - t1 > 300:
                raise AssertionError(f"second visit never in the world: {g.console[-10:]}")
            sample("visit 2: join")
            page.wait_for_timeout(2000)
        page.wait_for_timeout(5000)
        sample("visit 2: in world", gc=True)
        page.wait_for_timeout(20000)
        sample("visit 2: settled", gc=True)
        out = STACK / "shots" / f"memory-{MODE}.json"
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps({"samples": samples, "big_start": big0, "big_end": js.get("big"),
                                   "console_tail": [c for c in g.console if "[smp]" in c][-30:]}, indent=1))
        print("written", out)
    finally:
        ctx.close()
