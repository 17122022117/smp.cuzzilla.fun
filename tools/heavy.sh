#!/usr/bin/env bash
# Runs one heavy command (gradle, client build, browser tests) in one of a few machine-wide slots, so parallel workers
# don't run the PC out of memory. Waits for a free slot; the slot frees itself when the command ends, however it ends.
#   tools/heavy.sh <cmd...>           any heavy job
#   tools/heavy.sh --build <cmd...>   gradle / client builds: also takes the single build lock
# SMP_HEAVY_SLOTS (default 3). Locks: <work folder>/.locks (outside the repo, survives a reboot).
set -uo pipefail
build=0
[[ ${1:-} == --build ]] && { build=1; shift; }
[[ $# -gt 0 ]] || { echo "usage: tools/heavy.sh [--build] <cmd...>" >&2; exit 2; }
locks="$("$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/workdir.sh")/.locks"
mkdir -p "$locks" || exit 1
# the build lock first: a build waiting for another build must not sit on a slot
if [[ $build == 1 ]]; then exec 8>"$locks/build"; flock 8; fi
while :; do
  for ((i = 1; i <= ${SMP_HEAVY_SLOTS:-3}; i++)); do
    exec 9>"$locks/slot$i"
    # the command doesn't inherit the locks (8, 9): a daemon it leaves behind can't hold a slot
    if flock -n 9; then "$@" 8>&- 9>&-; exit $?; fi
  done
  sleep 2
done
