#!/usr/bin/env bash
# Runs one heavy command (gradle, client build, browser tests) in one of a few machine-wide slots, so parallel workers
# don't run the PC out of memory. Waits for a free slot; the slot frees itself when the command ends, however it ends.
#   tools/heavy.sh <cmd...>           any heavy job (gradle too: worktrees don't share a build folder)
#   tools/heavy.sh --build <cmd...>   client builds only (TeaVM eats memory): also takes the single build lock
# Jobs start in the order they came. SMP_HEAVY_FIRST=1 goes ahead of the others: only for the release that goes live next.
# A slot is only used while enough memory is free (SMP_HEAVY_MIN_GB, default 10) and less than three quarters of the swap is used.
# Two jobs never start within 100 s of each other (SMP_HEAVY_GAP): a test stack takes about 7 GB, but only after a minute or two
# (12-27: five started on the same free memory and filled the PC). SMP_HEAVY_SLOTS (default 4). Locks + queue: <work folder>/.locks
# (outside the repo, survives a reboot).
set -uo pipefail
build=0
[[ ${1:-} == --build ]] && { build=1; shift; }
[[ $# -gt 0 ]] || { echo "usage: tools/heavy.sh [--build] <cmd...>" >&2; exit 2; }
locks="$("$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/workdir.sh")/.locks"
mkdir -p "$locks/queue" || exit 1
# A Gradle daemon started by a job ends after 3 idle minutes instead of 3 hours: idle ones kept over 1 GB of swap each, and with
# the swap full no job starts (12-31)
export GRADLE_OPTS="${GRADLE_OPTS:-} -Dorg.gradle.daemon.idletimeout=180000"
# the turn counts from here, also for a build that waits for the build lock first: with a ticket from after the lock every build
# waited a second time, behind all tests, while the other builds waited for it (12-30: seven builds, hours)
came=$(date +%s%N)
# the build lock first: a build waiting for another build must not sit on a slot
# Builds wait in their own line (buildq), so that the release's build (SMP_HEAVY_FIRST=1) goes before the others here too.
btkt="$([[ -n ${SMP_HEAVY_FIRST:-} ]] && echo 0 || echo 1)-$came-$$"
trap 'rm -f -- "$locks/buildq/$btkt" ${ticket:+"$locks/queue/$ticket"}' EXIT
take_build() {
  local t first
  mkdir -p "$locks/buildq"
  exec 8>"$locks/build"
  while :; do
    [[ -e $locks/buildq/$btkt ]] || : > "$locks/buildq/$btkt"
    first=1
    for t in "$locks"/buildq/[01]-*; do
      t=${t##*/}
      [[ $t == "$btkt" ]] && break
      if grep -qaF heavy.sh "/proc/${t##*-}/cmdline" 2>/dev/null; then first=0; break; fi
      rm -f -- "$locks/buildq/$t"
    done
    (( first )) && flock -n 8 && { rm -f -- "$locks/buildq/$btkt"; return; }
    sleep 2
  done
}
# true if the release's build waits for the lock that this ordinary build holds without having started yet
release_waits() {
  local t
  [[ $build == 1 && -z ${SMP_HEAVY_FIRST:-} ]] || return 1
  for t in "$locks"/buildq/0-*; do
    [[ -e $t ]] && grep -qaF heavy.sh "/proc/${t##*-}/cmdline" 2>/dev/null && return 0
  done
  return 1
}
if [[ $build == 1 ]]; then take_build; fi
# one ticket per waiting job, named so that it sorts by turn: <0 first, 1 normal>-<time>-<pid>
ticket="$([[ -n ${SMP_HEAVY_FIRST:-} ]] && echo 0 || echo 1)-$came-$$"
: > "$locks/queue/$ticket" || exit 1
my_turn() {
  local t pid
  for t in "$locks"/queue/[01]-*; do
    t=${t##*/}; pid=${t##*-}
    [[ $t == "$ticket" ]] && return 0
    grep -qaF heavy.sh "/proc/$pid/cmdline" 2>/dev/null && return 1
    rm -f -- "$locks/queue/$t"                         # that job is gone (killed, reboot)
  done
  : > "$locks/queue/$ticket"                           # somebody emptied the queue: get in line again
  return 1
}
while :; do
  # hands the lock over and lines up again with the old time, so it is next after the release
  if release_waits; then rm -f -- "$locks/queue/$ticket"; exec 8>&-; take_build; : > "$locks/queue/$ticket"; fi
  my_turn || { sleep 2; continue; }
  # no new job while the swap is nearly full, whatever is free (12-27, 12-29: the kernel killed test browsers with 9 GB free)
  read -r free swap < <(awk '/^MemAvailable/ {m=$2} /^SwapTotal/ {t=$2} /^SwapFree/ {s=$2} END {print int(m / 1048576), (t > 0 && s < t / 4)}' /proc/meminfo)
  if (( swap || free < ${SMP_HEAVY_MIN_GB:-10} )); then sleep 5; continue; fi
  for ((i = 1; i <= ${SMP_HEAVY_SLOTS:-4}; i++)); do
    exec 9>"$locks/slot$i"
    # the command doesn't inherit the locks (8, 9): a daemon it leaves behind can't hold a slot
    if flock -n 9; then
      exec 7>>"$locks/started"
      if flock -n 7 && (( $(date +%s) - $(cat "$locks/started.at" 2>/dev/null || echo 0) >= ${SMP_HEAVY_GAP:-100} )); then
        date +%s > "$locks/started.at"; exec 7>&-
        rm -f -- "$locks/queue/$ticket"
        "$@" 8>&- 9>&-; exit $?
      fi
      exec 7>&- 9>&-; break
    fi
  done
  sleep 2
done
