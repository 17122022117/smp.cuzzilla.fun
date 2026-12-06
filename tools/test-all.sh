#!/usr/bin/env bash
# Every test suite. Fast ones by default (~1 min); --slow adds the real-server e2e (QoL, polish, flows: ~25+ min).
set -uo pipefail
cd "$(dirname "$0")/.."
fail=0
run() { echo "== $1"; (cd "$2" && shift 2 && "$@") || { echo "!! $1 FAILED"; fail=1; }; }
run gateway  gateway      .venv/bin/python -m pytest -q
run bot      bot          .venv/bin/python -m pytest -q
run tools    client/test  .venv/bin/python -m pytest -q test_configs.py test_watchdog.py test_launch.py
run teaser   teaser       npm test --silent
run heartbeat heartbeat   npm test --silent
run polish   smp/polish   env JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew -q check
run return   velocity-return env JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew -q test
if [[ "${1:-}" == --slow ]]; then
  run e2e    client/test  .venv/bin/python -m pytest -q qol test_polish.py test_client_qol.py test_server_flows.py \
                          test_branding.py test_lockdown.py
fi
exit $fail
