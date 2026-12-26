#!/usr/bin/env python3
"""Browser tests side by side: whole files are dealt out over N test stacks (own server, ports and folder each), the
longest first. Every shard takes a tools/heavy.sh slot. Nothing is skipped or retried: exit 0 only if every shard is green.

  SMP_GPU=1 SMP_SITE=<site> tools/e2e.py [-n 3] [--name x] qol/test_a.py qol/test_b.py ... [-- extra pytest args]

Files that must share one stack in order: join them with a comma (qol/test_a.py,qol/test_b.py). Durations are remembered in
<work folder>/.locks/e2e-times.json. Logs + junit: client/test/<stack>-logs/ (stacks: stack-<name>1..N)."""
import argparse, json, os, shutil, subprocess, sys, time
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TEST = ROOT / "client" / "test"
WORK = Path(subprocess.check_output([ROOT / "tools" / "workdir.sh"], text=True).strip())
TIMES = WORK / ".locks" / "e2e-times.json"


def main():
    argv, extra = sys.argv[1:], []
    if "--" in argv:
        i = argv.index("--")
        argv, extra = argv[:i], argv[i + 1:]
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("-n", type=int, default=3)
    ap.add_argument("--name", default="e2e")
    ap.add_argument("files", nargs="+")
    a = ap.parse_args(argv)
    units = [u.split(",") for u in a.files]
    for f in (f for u in units for f in u):
        if not (TEST / f).is_file():
            sys.exit(f"no such test file: {f}")
    times = json.loads(TIMES.read_text()) if TIMES.exists() else {}
    cost = lambda u: sum(times.get(f, 60) for f in u)
    shards = [[] for _ in range(min(a.n, len(units)))]
    for u in sorted(units, key=cost, reverse=True):
        min(shards, key=lambda s: sum(map(cost, s))).append(u)
    logs = TEST / f"stack-{a.name}-logs"
    shutil.rmtree(logs, ignore_errors=True)
    logs.mkdir()
    # once, before the shards: the plugin jars (every stack builds them, here only the first time counts) and the server
    # jars, copied from any other test stack instead of downloaded (stack.py checks the pinned ones' sums)
    for d in ("smp/polish", "velocity-return"):
        subprocess.run(["./gradlew", "-q", "jar"], cwd=ROOT / d, check=True,
                       env={**os.environ, "JAVA_HOME": os.environ.get("JAVA_HOME", "/usr/lib/jvm/java-25-openjdk")})
    old = sorted(WORK.glob("smp*/client/test/stack*/jars/paper.jar"), key=lambda f: f.stat().st_mtime, reverse=True)
    for i in range(1, len(shards) + 1):
        jars = TEST / f"stack-{a.name}{i}" / "jars"
        if old and not jars.exists():
            jars.parent.mkdir(exist_ok=True)
            subprocess.run(["cp", "-a", "--reflink=auto", str(old[0].parent), str(jars)], check=True)
    procs, t0 = [], time.time()
    for i, s in enumerate(shards, 1):
        files = [f for u in s for f in u]
        stack = f"stack-{a.name}{i}"
        log = open(logs / f"{i}.log", "w")
        cmd = [str(ROOT / "tools" / "heavy.sh"), ".venv/bin/python", "-m", "pytest", "-q", "-p", "no:cacheprovider",
               f"--junitxml={logs}/{i}.xml", *files, *extra]
        procs.append((i, files, subprocess.Popen(cmd, cwd=TEST, env={**os.environ, "SMP_STACK": stack},
                                                 stdout=log, stderr=subprocess.STDOUT)))
        print(f"shard {i} ({stack}): {' '.join(files)}", flush=True)
    bad = 0
    for i, files, p in procs:
        rc = p.wait()
        bad |= rc != 0
        x = logs / f"{i}.xml"
        if not x.exists():
            print(f"shard {i}: rc={rc}, NO RESULT (crashed?): {logs}/{i}.log")
            bad = 1
            continue
        n = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0}
        per = {}
        for suite in ET.parse(x).getroot().iter("testsuite"):
            for k in n:
                n[k] += int(suite.get(k, 0))
            for c in suite.iter("testcase"):
                f = next((f for f in files if c.get("classname", "").startswith(f[:-3].replace("/", "."))), None)
                if f:
                    per[f] = per.get(f, 0) + float(c.get("time", 0))
                if c.find("failure") is not None or c.find("error") is not None:
                    print(f"  FAILED {c.get('classname')}::{c.get('name')}")
        if not extra:
            times.update({f: round(t) for f, t in per.items()})
        print(f"shard {i}: rc={rc} {n['tests']} tests, {n['failures']} failed, {n['errors']} errors, {n['skipped']} skipped, "
              f"{sum(per.values()):.0f} s of tests  {logs}/{i}.log", flush=True)
    TIMES.parent.mkdir(exist_ok=True)
    TIMES.write_text(json.dumps(times, indent=1, sort_keys=True))
    print(f"{'RED' if bad else 'GREEN'} in {time.time() - t0:.0f} s")
    return int(bad)


if __name__ == "__main__":
    sys.exit(main())
