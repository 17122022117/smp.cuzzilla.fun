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

import gzip
import json
import os
import re
import struct
import subprocess
import time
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
    state = request.replace("drive ", "drivestate ", 1).replace("slide ", "slidestate ", 1)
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


# What this compiler (TeaVM's wasm backend and class library) is known to do differently from the JVM. The core may not
# use these forms (docs/CARS-PLAN.md § Determinism; a source scan in gradle forbids them); they stay in the probe so a
# new difference, or one that silently went away with a compiler bump, both show up here.
KNOWN_DIFFERENT = {
    "negate": "-x is compiled as 0.0 - x: -(+0.0) is +0.0",
    "round": "Math.round rounds halves away from zero (and 0.49999999999999994 up)",
    "is infinite": "Double.isInfinite is true for NaN",
    "less than": "a < b with a NaN can take the true branch",
}
# Setup-only operations (one side computes them, the core never does at run time) that happen to equal the JVM's
# bits. They come from the browser's own maths library, so the list is per engine; every operation the CORE may use
# must be equal in every engine, that rule has no list. (A car spawned at yaw 0: equal since the core's own negation.)
KNOWN_SETUP_EQUAL = {
    "chromium": {"sin(-0.0) sign", "spawn yaw 0"},
    "firefox": {"sin(-0.0) sign", "spawn yaw 0", "StrictMath.tan", "Math.acos", "Math.atan"},
}


def first_differing_input(page, jvm, index):
    """Which input an operation first differs on (the checker keeps the hash after each input)."""
    there = jvm.ask(f"optrail {index}").split()
    here = browser_ask(page, [f"optrail {index}"])[0]["answer"].split()
    if len(here) != len(there):
        return "this client build has no optrail request yet"
    at = next((i for i, (x, y) in enumerate(zip(there, here)) if x != y), None)
    if at is None:
        return "no input differs"
    return {"input": at, "a b c (raw bits)": jvm.ask(f"opinput {at}")}


def test_every_operation_the_core_uses_gives_the_same_bits(page, jvm):
    """Each arithmetic operation, rounding, conversion and comparison, over the awkward numbers (zeros of both signs,
    subnormals, halves, the int and long limits, infinities, NaN) against each other and a few thousand others. One
    hash per operation, so a difference names the operation.
    Two parts. The operations the core is allowed to use must be equal, all of them: this is the gate. The known
    differences of this compiler must be exactly the list above. The "setup:" ones (sines and the like) are used on one
    side only, where a car is created or drawn: they are reported."""
    names = jvm.ask("opnames").split("|")
    there = jvm.ask("ops").split()
    here = browser_ask(page, ["ops"])[0]
    got = here["answer"].split()
    assert len(names) == len(there) == len(got)
    core = {n: t == g for n, t, g in zip(names, there, got) if not n.startswith("setup:")}
    setup = {n[6:]: t == g for n, t, g in zip(names, there, got) if n.startswith("setup:")}
    different = sorted(n for n, same in core.items() if not same)
    REPORT["operations"] = {
        "the core may use (must be equal)": {n: same for n, same in core.items() if n not in KNOWN_DIFFERENT},
        "known differences of this compiler (the core may not use them)": {
            n: {"why": KNOWN_DIFFERENT[n], "differs": not core[n],
                "first differing input": first_differing_input(page, jvm, names.index(n)) if not core[n] else None}
            for n in KNOWN_DIFFERENT},
        "setup only (one side computes it)": {n: "equal" if same else "different" for n, same in setup.items()},
        "browser ms": round(here["ms"])}
    # the cases where a sign of zero, a NaN or a limit could go another way, bit by bit
    def spelled(text: str) -> dict:                       # "name=bits name=bits ..." (a name may hold a space)
        got = dict(re.findall(r"(\S.*?)=(nan(?:[0-9a-f]{16})?|[0-9a-f]{16})(?: |$)", text))
        assert got and " ".join(f"{k}={v}" for k, v in got.items()) == text.strip(), "the spelled cases did not parse whole"
        return got

    spelled_there = spelled(jvm.ask("bits"))
    spelled_here = spelled(browser_ask(page, ["bits"])[0]["answer"])
    assert spelled_there.keys() == spelled_here.keys()
    odd = {k: {"jvm": spelled_there[k], "browser": spelled_here[k]} for k in spelled_there if spelled_there[k] != spelled_here[k]}
    REPORT["operations"]["spelled out cases"] = len(spelled_there)
    REPORT["operations"]["spelled out cases that differ"] = odd
    new = [n for n in different if n not in KNOWN_DIFFERENT]
    assert not new, f"these operations give other bits in this browser than on the JVM: {new}"
    gone = [n for n in KNOWN_DIFFERENT if core[n]]
    assert not gone, f"this compiler no longer differs here (take them off the list, tell the core's owners): {gone}"
    engine = os.environ.get("SMP_BROWSER", "chromium")
    REPORT["operations"]["engine"] = engine
    assert engine in KNOWN_SETUP_EQUAL, f"no setup-only list for {engine} yet: {setup}"
    assert {n for n, same in setup.items() if same} == KNOWN_SETUP_EQUAL[engine], f"the setup operations changed in {engine}: {setup}"
    unexplained = [k for k in odd if not k.startswith(("setup:", "neg(", "round(", "isInfinite(", "lt(", "le(", "gt(", "ge("))]
    assert not unexplained, f"these cases give other bits in this browser: { {k: odd[k] for k in unexplained} }"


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


RACE_SPEC_MAIN = """
import fun.cuzzilla.smp.cars.physics.CarSpec;
public class RaceSpecMain {
    public static void main(String[] a) {
        for (String s : a) for (int k = 0; k < 3; k++) {
            CarSpec m = CarSpec.decode(java.util.HexFormat.of().parseHex(s));
            System.out.println(java.util.HexFormat.of().formatHex((k == 0 ? fun.cuzzilla.smp.polish.core.race.RaceSpec.of(m)
                : fun.cuzzilla.smp.polish.core.race.DriftSpec.of(m, k == 1 ? fun.cuzzilla.smp.polish.core.race.DriftTuning.SHIPPED
                : fun.cuzzilla.smp.polish.core.race.DriftTuning.read(java.util.Map.<String, Object>of("swing-speed", 1.5, "help", 9, "turn-in", 0.8, "rear-grip", 0.75)::get, w -> { throw new Error(w); }))).encode()));
        }
    }
}
"""


@pytest.fixture(scope="module")
def race_specs(jvm, tmp_path_factory):
    """What the racing server sends for every car: [race cars, then the drift cars as shipped and with other values in the config], exact bytes as hex."""
    real, tmp = GEOMETRY.exists(), tmp_path_factory.mktemp("racespec")
    specs = [jvm.ask(f"realspec {GEOMETRY} {c}" if real else f"spec {c}") for c in CARS]
    (tmp / "RaceSpecMain.java").write_text(RACE_SPEC_MAIN)
    src = [str(p) for p in (SMP / "cars/physics/src/main/java").rglob("*.java")]
    src += [str(SMP / f"smp/polish/src/main/java/fun/cuzzilla/smp/polish/core/race/{n}.java") for n in ("RaceSpec", "RaceTuning", "Slipstream", "DriftSpec", "DriftTuning")]
    subprocess.run([f"{JAVA_HOME}/bin/javac", "--release", "17", "-nowarn", "-d", str(tmp / "out"), *src, str(tmp / "RaceSpecMain.java")], check=True)
    out = subprocess.run([f"{JAVA_HOME}/bin/java", "-cp", str(tmp / "out"), "RaceSpecMain", *specs],
                         check=True, capture_output=True, text=True).stdout.split()
    assert len(out) == 3 * len(CARS) and len(set(out + specs)) == 4 * len(CARS)
    return [out[k::3] for k in range(3)]


def same_in_the_browser(page, jvm, name, specs, request, seed):
    """Every car through {request} for 5 minutes, a hash every 5 s: equal here and on the JVM."""
    table, failures = {}, []
    for n, (car, spec) in enumerate(zip(CARS, specs)):
        req = f"{request} {spec} {seed + n}"
        here = browser_ask(page, [f"{req} {STEPS} {EVERY}"])[0]["answer"].split()
        there = jvm.ask(f"{req} {STEPS} {EVERY}").split()
        assert len(here) == len(there) == STEPS // EVERY + 1
        bad = next((k for k, (a, b) in enumerate(zip(here, there)) if a != b), None)
        table[car] = {"hashes compared": len(here), "equal": bad is None, "last": here[-1]}
        if bad is not None:
            failures.append(f"{car}: window {bad}: " + (first_difference(page, jvm, req, bad) if bad else "the spawned state"))
    REPORT[name] = table
    assert not failures, f"{name} differ between this browser and the JVM:\n" + "\n".join(failures)


def test_the_race_servers_faster_cars_hash_the_same(page, jvm, race_specs):
    """The same drive with the specs the racing server sends (RaceSpec: 1.2 times the top speed, more grip, the spin
    catcher): the client takes any spec from the server, so the browser must follow them bit for bit too."""
    same_in_the_browser(page, jvm, "race cars", race_specs[0], "drive", 2000)


def test_the_race_cars_spin_catcher_hashes_the_same(page, jvm, race_specs):
    """Handbrake slide after handbrake slide (the checker's slides): the spin catcher at work most of the time."""
    same_in_the_browser(page, jvm, "race cars, handbrake slides", race_specs[0], "slide", 3000)


@pytest.mark.parametrize("which", [1, 2], ids=["as shipped", "other values in the config"])
def test_the_drift_cars_hash_the_same(page, jvm, race_specs, which):
    """The drift handling (DriftSpec), and with race.tuning.drift changed on the server only: long held slides and links, then the mixed drive over every kind of ground."""
    same_in_the_browser(page, jvm, f"drift cars {which}, slides", race_specs[which], "slide", 4000)
    same_in_the_browser(page, jvm, f"drift cars {which}, mixed drive", race_specs[which], "drive", 5000)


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


# What this compiler's class library answers differently, by value: {function: how, and why that does no harm}. A function that is not here must
# answer what Java answers (numbers to 1 part in 10^9; which zero, and which NaN, does not count).
LIBRARY_DIFFERENT = {
    "Math.round": "halves away from zero: half a pixel in the overlay; the car code has M.round",
    "Math.round float": "as Math.round",
    "Math.rint": "it is Math.round there: only asked whether a small number is whole",
    "Math.tanh": "NaN beyond 709 (e^x / e^x): asked for a steering wheel's and a gun's angle, over 25 and 70",
    "Math.hypot": "NaN instead of infinity when the other side is NaN",
    "Double.isInfinite": "true for NaN: banned in the car code, one use in a debug line that asks isNaN first",
    "Double.parseDouble": "the words NaN and Infinity throw: nothing writes them",
    "Double.toString": "asked by reading the words back, see Double.parseDouble",
    "Double.valueOf": "as Double.parseDouble",
    "Float.parseFloat": "as Double.parseDouble",
    "%": "a - (whole part of a / b) * b: another answer for b = 0 or infinite, less exact for a over 10^9; ours are angles % 360",
    "%  float": "as %",
    "less": "a NaN can take the true branch (docs/CARS-PLAN.md, Determinism, rule 4)",
}


def number(bits: str) -> float:
    return struct.unpack(">d", bytes.fromhex(bits))[0]


def same_answer(a: str, b: str) -> bool:
    if a[0] != "D" or b[0] != "D":                         # (L: a whole number, T: words, X: it throws)
        return a == b
    x, y = number(a[1:]), number(b[1:])
    return x == y or x != x and y != y or abs(x - y) <= 1e-9 * max(1e-3, abs(x), abs(y))


def quick_ask(g: Game, line: str, seconds=20) -> str | None:
    """One answer, or None: a trap (no Java exception: nothing catches it) ends the frame before the answer is given."""
    g.js("(q) => { window.__smpCarCheckOut = []; window.__smpCarCheck = q; }", [line])
    end = time.time() + seconds
    while time.time() < end:
        if out := g.js("() => window.__smpCarCheckOut"):
            return out[0]["answer"]
        g.page.wait_for_timeout(50)
    return None


def test_the_class_library_answers_what_java_answers(page, jvm):
    """Every library function the cars and our layer use (LibCheckTest holds that list complete), on awkward numbers, by VALUE. The bits test
    above only told "different": Math.IEEEremainder stood there as allowed while it gave 6.2 for -0.08 and threw cars off the road."""
    there, here, traps = [], [], []
    k = 0
    while rows := jvm.ask(f"library {k}"):
        there += rows.strip(";").split(";")
        name = rows.split("|")[0]
        if (got := quick_ask(page, f"library {k}")) is None:
            traps.append(name)
            here += [r.rsplit("|", 1)[0] + "|Xtraps" for r in rows.strip(";").split(";")]
        else:
            here += got.strip(";").split(";")
        k += 1
    assert k > 50 and len(there) == len(here) > 5000
    odd = {}
    for a, b in zip(there, here):
        n, x, y, want = a.split("|")
        got = b.split("|")
        assert got[:3] == [n, x, y], (a, b)
        if not same_answer(want, got[3]):
            show = lambda v: repr(number(v[1:])) if v[0] == "D" else str(int(v[1:], 16)) if v[0] == "L" else v[1:]
            odd.setdefault(n, []).append(f"({number(x)!r}, {number(y)!r}): java {show(want)}, browser {show(got[3])}")
    REPORT["library"] = {"answers compared": len(there), "different": odd, "traps": traps}
    new = {n: v[:12] for n, v in odd.items() if n not in LIBRARY_DIFFERENT}
    assert not new, f"these functions answer something else in the browser: {json.dumps(new, indent=1)}"
    # the one whole division WebAssembly refuses: it must stay the only kind (a client that did it would lose that frame)
    assert jvm.ask("divide -2147483648 -1") == "-2147483648" and quick_ask(page, "divide 7 -2") == "-3"
    assert quick_ask(page, "divide -2147483648 -1", 5) is None, "no trap any more: put the pair back into LibCheck.table"
    assert not (gone := set(LIBRARY_DIFFERENT) - set(odd)), f"no longer different, take them off the list: {gone}"


def test_a_recorded_race_is_drawn_the_same(page, jvm):
    """One driver's whole race at 300 ms (cars/check/src/test/resources, LibCheckTest records it) through the client's netcode: messages in, a
    picture a frame. Every car stands where the JVM draws it, to a millimetre."""
    tape = gzip.decompress((SMP / "cars/check/src/test/resources/race-300.tape.gz").read_bytes()).hex()
    there = jvm.ask("race " + tape).strip(";").split(";")
    here = browser_ask(page, ["race " + tape])[0]
    got = here["answer"].strip(";").split(";")
    assert len(there) == len(got) > 2000
    worst, at, turn = 0.0, None, 0.0
    for f, (a, b) in enumerate(zip(there, got)):
        x, y = a.split(), b.split()
        assert len(x) == len(y) and x[::8] == y[::8], f"other cars in frame {f}"
        for i in range(0, len(x), 8):
            p, q = [number(v) for v in x[i + 1:i + 8]], [number(v) for v in y[i + 1:i + 8]]
            d = max(abs(u - v) for u, v in zip(p[:3], q[:3]))
            if not d <= worst:
                worst, at = d, f"frame {f}, car {x[i]}: java {p[:3]}, browser {q[:3]}"
            turn = max(turn, min(max(abs(u - v) for u, v in zip(p[3:], q[3:])), max(abs(u + v) for u, v in zip(p[3:], q[3:]))))
    REPORT["recorded race"] = {"frames": len(got), "worst (blocks)": worst, "where": at, "worst turn (quaternion)": turn, "browser ms": round(here["ms"])}
    assert worst < 0.001 and turn < 0.001, f"the browser draws the recorded race differently: {worst} blocks, {turn}; {at}"
