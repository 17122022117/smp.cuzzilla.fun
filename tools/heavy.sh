#!/usr/bin/env bash
# Runs one heavy command (gradle, client build, browser tests) in one of a few machine-wide slots, so parallel workers
# don't run the PC out of memory. Waits for a free slot; the slot frees itself when the command ends, however it ends.
#   tools/heavy.sh <cmd...>           any heavy job (gradle too: worktrees don't share a build folder)
#   tools/heavy.sh --build <cmd...>   client builds only (TeaVM eats memory): also takes the single build lock
# A slot is only used while enough memory is free (SMP_HEAVY_MIN_GB, default 10) and less than three quarters of the swap is used.
# Two jobs never start within 100 s of each other: a test stack takes about 7 GB, but only after a minute or two (12-27: five
# started on the same free memory and filled the PC). SMP_HEAVY_SLOTS (default 4). Locks: <work folder>/.locks (outside the repo, survives a reboot).
set -uo pipefail
build=0
[[ ${1:-} == --build ]] && { build=1; shift; }
[[ $# -gt 0 ]] || { echo "usage: tools/heavy.sh [--build] <cmd...>" >&2; exit 2; }
locks="$("$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/workdir.sh")/.locks"
mkdir -p "$locks" || exit 1
# the build lock first: a build waiting for another build must not sit on a slot
if [[ $build == 1 ]]; then exec 8>"$locks/build"; flock 8; fi
while :; do
  # no new job while the swap is nearly full, whatever is free (12-27, 12-29: the kernel killed test browsers with 9 GB free)
  read -r free swap < <(awk '/^MemAvailable/ {m=$2} /^SwapTotal/ {t=$2} /^SwapFree/ {s=$2} END {print int(m / 1048576), (t > 0 && s < t / 4)}' /proc/meminfo)
  if (( swap || free < ${SMP_HEAVY_MIN_GB:-10} )); then sleep 5; continue; fi
  for ((i = 1; i <= ${SMP_HEAVY_SLOTS:-4}; i++)); do
    exec 9>"$locks/slot$i"
    # the command doesn't inherit the locks (8, 9): a daemon it leaves behind can't hold a slot
    if flock -n 9; then
      exec 7>>"$locks/started"
      if flock -n 7 && (( $(date +%s) - $(cat "$locks/started.at" 2>/dev/null || echo 0) >= 100 )); then
        date +%s > "$locks/started.at"; exec 7>&-
        "$@" 8>&- 9>&-; exit $?
      fi
      exec 7>&- 9>&-; break
    fi
  done
  sleep 2
done
