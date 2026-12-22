"""The cars' physics core computes the same bits in the browser as on the server's JVM (docs/CARS-PLAN.md § Driving
client, § Determinism). The whole server validation rests on it: an honest driver's report must match the server's
re-simulation bit for bit.

The same checker class (cars/check CarCheck) is compiled into the client (TeaVM → WebAssembly) and run here on the JVM:
  - the core's own golden scenarios (DeterminismTest's table, recorded on HotSpot),
  - every launch car's spec calibrated in the browser (the calibration is itself a simulation),
  - a 5 minute scripted drive of every car over a course with every kind of ground, hashed every 5 s, on the real pack
    geometry when the private file is here (else the generic bodies),
  - two cars pushing through the net layer's own loop.
No tolerance anywhere: a difference fails, and the failure names the first step and the first state byte that differ.

No game server: the checker runs in the page's frame loop (SmpCarCheck, local pages only).
SMP_CHECK_BROWSER=firefox runs it in Firefox instead (if Playwright has it).
"""
from __future__ import annotations

import json
import os
import re
import subprocess
from pathlib import Path

import pytest

from conftest import Game, SITE

SMP = Path(__file__).resolve().parents[2]
JAVA_HOME = os.environ.get("JAVA_HOME", "/usr/lib/jvm/java-25-openjdk")
GEOMETRY = SMP / "smp" / "private" / "cars-geometry.json"
CARS = ["quad", "cagouille", "crocodile", "prospector", "diplomat", "diplomat_estate", "hippo", "thunderclap", "vandal",
        "highwayman", "longhauler"]
GOLDEN = ["launch", "slalom", "drift", "jump", "crash", "stairs", "truck"]
STEPS, EVERY = 36000, 600          # 5 minutes of 120 Hz steps, a hash every 5 s
REPORT: dict = {}

pytestmark = pytest.mark.skipif(not SITE.exists(), reason="no built client")


class Jvm:
    """The checker on the JVM: cars/check's runner, compiled here from the same sources the client build takes."""

    def __init__(self, out: Path):
        out.mkdir(parents=True, exist_ok=True)
        src = [str(p) for part in ("physics", "net", "check") for p in (SMP / "cars" / part / "src" / "main" / "java").rglob("*.java")]
        src += [str(SMP / "cars/check/src/test/java/fun/cuzzilla/smp/cars/physics/CarCheckMain.java"),
                str(SMP / "cars/physics/src/test/java/fun/cuzzilla/smp/cars/physics/Json.java")]
        subprocess.run([f"{JAVA_HOME}/bin/javac", "--release", "17", "-nowarn", "-d", str(out), *src], check=True)
        self.p = subprocess.Popen([f"{JAVA_HOME}/bin/java", "-cp", str(out), "fun.cuzzilla.smp.cars.physics.CarCheckMain"],
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, bufsize=1)

    def ask(self, line: str) -> str:
        self.p.stdin.write(line + "\n")
        self.p.stdin.flush()
        return self.p.stdout.readline().strip()

    def close(self):
        self.p.stdin.close()
        self.p.wait(10)


@pytest.fixture(scope="module")
def jvm(tmp_path_factory):
    j = Jvm(tmp_path_factory.mktemp("carcheck"))
    yield j
    j.close()


@pytest.fixture(scope="module")
def page(request, server):
    kind = os.environ.get("SMP_CHECK_BROWSER", "")
    pw = None
    if kind:                                     # another engine: our own Playwright (the session's browser is Chromium)
        from playwright.sync_api import sync_playwright
        pw = sync_playwright().start()
        b = getattr(pw, kind).launch()
    else:
        b = request.getfixturevalue("browser")
    ctx = b.new_context(viewport={"width": 1280, "height": 720})
    g = Game(ctx.new_page(), server)
    g.open()
    g.wait_booted()
    REPORT["browser"] = g.js("() => navigator.userAgent")
    yield g
    ctx.close()
    if pw:
        b.close()
        pw.stop()
    out = SMP / "client" / "test" / os.environ.get("SMP_STACK", "stack")
    if out.is_dir():
        (out / f"car-determinism{'-' + kind if kind else ''}.json").write_text(json.dumps(REPORT, indent=1))
    print("\nCAR DETERMINISM " + json.dumps(REPORT, indent=1))


def browser_ask(g: Game, lines: list[str], timeout_s=600) -> list[dict]:
    """The checker's answers in the page, in order ({answer, ms})."""
    g.js("(q) => { window.__smpCarCheckOut = []; window.__smpCarCheck = q; }", lines)
    g.wait_until(lambda: g.js("() => (window.__smpCarCheckOut || []).length") >= len(lines), f"{len(lines)} checker answers",
                 timeout_ms=timeout_s * 1000)
    out = g.js("() => window.__smpCarCheckOut")
    bad = [o for o in out if o["answer"].startswith("error") or o["answer"] == "?"]
    assert not bad, bad[:3]
    return out


def first_difference(g: Game, jvm: Jvm, request: str, window: int) -> str:
    """The first step where the browser and the JVM part ways in a drive ("drive spec seed" without steps/every), given
    the first differing window of EVERY steps, and what differs in the state there."""
    end = (window) * EVERY
    here = browser_ask(g, [f"{request} {end} 1"])[0]["answer"].split()
    there = jvm.ask(f"{request} {end} 1").split()
    step = next(i for i, (a, b) in enumerate(zip(here, there)) if a != b)
    state = request.replace("drive ", "drivestate ", 1)
    a = bytes.fromhex(browser_ask(g, [f"{state} {step}"])[0]["answer"])
    b = bytes.fromhex(jvm.ask(f"{state} {step}"))
    diff = [i for i in range(min(len(a), len(b))) if a[i] != b[i]]
    doubles = sorted({i // 8 for i in diff})
    return (f"first differing step {step} (of 120 a second; hash index 0 = the spawned state); state bytes that differ: {diff[:24]}"
            f" (8-byte fields {doubles[:8]}); browser {a.hex()[:64]}… jvm {b.hex()[:64]}…")


def test_the_cores_golden_scenarios_in_the_browser(page, jvm):
    """DeterminismTest's seven scenarios: the browser's hash = the JVM's = the number recorded in the core's test."""
    src = (SMP / "cars/physics/src/test/java/fun/cuzzilla/smp/cars/physics/DeterminismTest.java").read_text()
    recorded = {m[1]: m[2] for m in re.finditer(r'GOLDEN\.put\("(\w+)", 0x([0-9a-f]{16})L\)', src)}
    assert sorted(recorded) == sorted(GOLDEN)
    out = browser_ask(page, [f"golden {i} 0" for i in range(len(GOLDEN))])
    table = {}
    for i, name in enumerate(GOLDEN):
        there = jvm.ask(f"golden {i} 0")
        table[name] = {"recorded": recorded[name], "jvm": there, "browser": out[i]["answer"], "browser ms": round(out[i]["ms"], 1)}
    REPORT["golden"] = table
    wrong = {n: t for n, t in table.items() if not (t["recorded"] == t["jvm"] == t["browser"])}
    if wrong:
        # where does it start? the running hash every 10 ticks
        for name in wrong:
            i = GOLDEN.index(name)
            a, b = browser_ask(page, [f"golden {i} 10"])[0]["answer"].split(), jvm.ask(f"golden {i} 10").split()
            wrong[name]["first differing 10-tick window"] = next((k for k, (x, y) in enumerate(zip(a, b)) if x != y), None)
    assert not wrong, f"the physics core differs between this browser and the JVM: {wrong}"


def test_every_operation_the_core_uses_gives_the_same_bits(page, jvm):
    """Each arithmetic operation, rounding, conversion and comparison the step, the state bytes and the wire use, over
    the awkward numbers (zeros of both signs, subnormals, halves, the int and long limits, infinities, NaN) against
    each other and a few thousand others. One hash per operation, so a difference names the operation.
    The "setup:" ones (sines and the like) are used on one side only, where a car is created or drawn: they are
    reported, and may differ."""
    names = jvm.ask("opnames").split("|")
    there = jvm.ask("ops").split()
    here = browser_ask(page, ["ops"])[0]
    got = here["answer"].split()
    assert len(names) == len(there) == len(got)
    core = {n: {"jvm": t, "browser": g} for n, t, g in zip(names, there, got) if not n.startswith("setup:")}
    setup = {n[6:]: ("equal" if t == g else "DIFFERENT (one side only computes it: by design)")
             for n, t, g in zip(names, there, got) if n.startswith("setup:")}
    REPORT["operations"] = {"the step, the state and the wire (must be equal)": {n: v["jvm"] == v["browser"] for n, v in core.items()},
                            "setup only (told, not required)": setup, "browser ms": round(here["ms"])}
    # the cases where a sign of zero, a NaN or a limit could go another way, bit by bit
    spelled_there = dict(kv.split("=") for kv in jvm.ask("bits").split())
    spelled_here = dict(kv.split("=") for kv in browser_ask(page, ["bits"])[0]["answer"].split())
    assert spelled_there.keys() == spelled_here.keys()
    odd = {k: {"jvm": spelled_there[k], "browser": spelled_here[k]} for k in spelled_there if spelled_there[k] != spelled_here[k]}
    REPORT["operations"]["spelled out cases"] = len(spelled_there)
    REPORT["operations"]["spelled out cases that differ"] = odd
    assert not [k for k in odd if not k.startswith("setup:")], f"these cases give other bits in this browser: {odd}"
    different = [n for n, v in core.items() if v["jvm"] != v["browser"]]
    assert not different, f"these operations give other bits in this browser than on the JVM: {different}"


def test_specs_are_calibrated_to_the_same_bytes_in_the_browser(page, jvm):
    """Cars.spec(id) solves each car's torque scale by running the simulation: the browser gets the same bytes."""
    out = browser_ask(page, [f"spec {c}" for c in CARS])
    wrong = [c for c, o in zip(CARS, out) if o["answer"] != jvm.ask(f"spec {c}")]
    REPORT["specs calibrated in the browser"] = {"cars": len(CARS), "different": wrong,
                                                 "browser ms": [round(o["ms"]) for o in out]}
    assert not wrong, f"calibrated specs differ: {wrong}"


def test_a_long_mixed_drive_of_every_car_hashes_the_same(page, jvm):
    """5 minutes per car over the course (surfaces, half steps, stairs, kerbs, posts, walls, pits, water, lava, the
    unloaded edge), the controls from an integer script: the same hash after every 5 s, for every car."""
    real = GEOMETRY.exists()
    table = {}
    failures = []
    for n, car in enumerate(CARS):
        spec = jvm.ask(f"realspec {GEOMETRY} {car}" if real else f"spec {car}")
        assert re.fullmatch(r"[0-9a-f]+", spec), spec[:200]
        req = f"drive {spec} {1000 + n}"
        here = browser_ask(page, [f"{req} {STEPS} {EVERY}"])[0]
        there = jvm.ask(f"{req} {STEPS} {EVERY}").split()
        got = here["answer"].split()
        assert len(got) == len(there) == STEPS // EVERY + 1
        bad = next((k for k, (a, b) in enumerate(zip(got, there)) if a != b), None)
        table[car] = {"hashes compared": len(got), "equal": bad is None, "last": got[-1], "browser ms": round(here["ms"]),
                      "browser µs per step": round(here["ms"] * 1000 / STEPS, 1)}
        if bad is not None:
            why = first_difference(page, jvm, req, bad) if bad > 0 else "the spawned state itself differs (hash index 0)"
            table[car]["first differing window"] = bad
            table[car]["detail"] = why
            failures.append(f"{car}: window {bad}: {why}")
    REPORT["drive"] = {"geometry": "the private pack's (real cars)" if real else "generic bodies (no private geometry file here)",
                       "steps per car": STEPS, "cars": table}
    assert not failures, "the physics core differs between this browser and the JVM:\n" + "\n".join(failures)


def test_two_cars_pushing_hash_the_same(page, jvm):
    """The net layer's own loop (PhysCar + Push, the core's car-against-car solver inside): a driven car and a standing
    one, 60 s, three pairs."""
    real = GEOMETRY.exists()
    table = {}
    failures = []
    for a, b in (("diplomat", "hippo"), ("longhauler", "quad"), ("thunderclap", "thunderclap")):
        sa, sb = (jvm.ask(f"realspec {GEOMETRY} {c}" if real else f"spec {c}") for c in (a, b))
        req = f"pair {sa} {sb} 77 7200 120"
        here = browser_ask(page, [req])[0]
        got, there = here["answer"].split(), jvm.ask(req).split()
        bad = next((k for k, (x, y) in enumerate(zip(got, there)) if x != y), None)
        table[f"{a} into {b}"] = {"hashes compared": len(got), "equal": bad is None, "browser ms": round(here["ms"])}
        if bad is not None:
            failures.append(f"{a} into {b}: first differing second {bad}")
    REPORT["pairs"] = table
    assert not failures, failures
