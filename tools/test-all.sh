#!/usr/bin/env bash
# Every test suite. Fast ones by default (~1.5 min). --slow adds the real-server e2e (~25+ min) and needs both client
# builds from tools/build-sites.sh: the test-pack site for lockdown + e2e, the production site for the real-pack tests.
set -uo pipefail
cd "$(dirname "$0")/.."
slow=0
for a in "$@"; do
  case "$a" in
    --slow) slow=1 ;;
    -h|--help) echo "usage: tools/test-all.sh [--slow]"; exit 0 ;;
    *) echo "test-all: unknown argument '$a' (only --slow)" >&2; exit 2 ;;
  esac
done
fail=0
run() { echo "== $1"; (cd "$2" && shift 2 && "$@") || { echo "!! $1 FAILED"; fail=1; }; }
junit() {   # what gradle ran (a cached "up to date" task still has its last results here)
  python3 - "$1" <<'PY'
import glob, re, sys
t = f = 0
for x in glob.glob(sys.argv[1] + "/build/test-results/test/*.xml"):
    s = open(x, encoding="utf-8", errors="replace").read(2000)
    m = re.search(r'tests="(\d+)".*?failures="(\d+)"', s)
    if m: t += int(m.group(1)); f += int(m.group(2))
print(f"   {t} JUnit tests, {f} failed")
PY
}
gradle_args=(-q); [[ $slow == 1 ]] && gradle_args+=(--rerun-tasks)
run gateway  gateway      .venv/bin/python -m pytest -q
run bot      bot          .venv/bin/python -m pytest -q
run tools    client/test  .venv/bin/python -m pytest -q test_configs.py test_side_servers.py test_watchdog.py test_launch.py test_second_computer.py test_launch_rehearsal.py test_gunlab.py test_chunkgen_bench.py test_cars_pack.py test_backup_hooks.py test_panorama.py test_harness_frame_cap.py test_brawl_world.py
run fingers  client/test  .venv/bin/python -m pytest -q test_touch_fingers.py   # touch controls on a bare page (Chromium, ~30 s)
run teaser   teaser       npm test --silent
run heartbeat heartbeat   npm test --silent
run polish   smp/polish   env JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew "${gradle_args[@]}" check; junit smp/polish
run return   velocity-return env JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew "${gradle_args[@]}" test; junit velocity-return
if [[ $slow == 1 ]]; then
  WD="$(tools/workdir.sh)"; W="$WD/webcraft-build"; T="$WD/webcraft-sites/test"
  if [[ ! -f $T/smp-packs/manifest.json || ! -f $W/site/smp-packs/manifest.json ]]; then
    echo "!! --slow needs both client builds: tools/build-sites.sh"; exit 1
  fi
  # every client/test file except the fast ones and the two that need the real packs (picked up automatically)
  e2e=(qol $(cd client/test && ls test_*.py | grep -v -x -e test_configs.py -e test_side_servers.py -e test_watchdog.py -e test_second_computer.py -e test_launch.py -e test_launch_rehearsal.py -e test_gunlab.py -e test_chunkgen_bench.py -e test_cars_pack.py -e test_panorama.py -e test_harness_frame_cap.py -e test_brawl_world.py -e test_touch_fingers.py))
  run e2e    client/test  env SMP_SITE="$T" .venv/bin/python -m pytest -q --durations=30 "${e2e[@]}" \
                          --deselect qol/test_shader_glint.py --deselect qol/test_clouds.py
  run packs  client/test  env SMP_SITE="$W/site" SMP_REQUIRE_REAL_PACKS=1 .venv/bin/python -m pytest -q \
                          qol/test_shader_glint.py qol/test_clouds.py
fi
exit $fail
