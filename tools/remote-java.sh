#!/usr/bin/env bash
# Runs the Java suite (gradle check jar) of THIS worktree on another PC over ssh, at the same time as the browser
# tests here: an extra lane, so nothing queues behind the Java suite. CPU only.
#   tools/remote-java.sh <ssh host> [gradle args...]      default args: check jar
# That PC has a job of its own: lowest CPU + disk priority, SMP_REMOTE_CORES cores (default 6 of its
# threads), a memory cap, one run at a time. Files there: ~/Projects/smp-tests/ (JDK, gradle cache, tree/<worktree>).
# Results come back to smp/polish/build/remote-test-results/. Exit code = gradle's.
set -euo pipefail
host=${1:?usage: tools/remote-java.sh <ssh host> [gradle args...]}; shift
[[ $# -gt 0 ]] || set -- check jar
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"; name="$(basename "$root")"; cores=${SMP_REMOTE_CORES:-6}
jdk="$("$root/tools/workdir.sh")/.cache/jdk25-generic"; base=Projects/smp-tests
# a generic JDK 25 (Temurin), not this PC's: CachyOS builds its own for AVX-512 CPUs ("illegal instruction" on others)
[[ -x $jdk/bin/java ]] || { echo "put a Temurin JDK 25 (linux x64) into $jdk" >&2; exit 2; }
lim=(--bwlimit=40m)      # its disk is in use
ssh "$host" "mkdir -p $base/tree/$name $base/gradle/wrapper $base/gradle/caches"
rsync -a --delete "${lim[@]}" "$jdk/" "$host:$base/jdk/"
rsync -a "${lim[@]}" "$HOME/.gradle/wrapper/" "$host:$base/gradle/wrapper/"
rsync -a "${lim[@]}" "$HOME/.gradle/caches/modules-2" "$host:$base/gradle/caches/"
# the tracked files as they are on disk now + the private car shapes the tests use; never .env, client packs or notes
(cd "$root" && { git ls-files -z -c -o --exclude-standard -- smp cars race tools docker-compose.yml client/icons client/*.json docs/*.md kitpvp fps museum
   [[ -f smp/private/cars-geometry.json ]] && printf '%s\0' smp/private/cars-geometry.json; } |
  rsync -a "${lim[@]}" --from0 --files-from=- --ignore-missing-args ./ "$host:$base/tree/$name/")
rc=0
ssh "$host" "cd $base && exec flock .lock systemd-run --user --scope -q -p CPUWeight=idle -p CPUQuota=$((cores * 100))% -p MemoryMax=7G -p MemorySwapMax=0 \
  nice -n 19 ionice -c 3 env JAVA_HOME=\$HOME/$base/jdk GRADLE_USER_HOME=\$HOME/$base/gradle SMP_CARS_GEOMETRY=\$HOME/$base/tree/$name/smp/private/cars-geometry.json \
  bash -c 'cd tree/$name/smp/polish && ./gradlew --no-daemon -PtestForks=$cores --max-workers=$cores --console=plain $*'" || rc=$?
mkdir -p "$root/smp/polish/build/remote-test-results"
rsync -a --delete "$host:$base/tree/$name/smp/polish/build/test-results/" "$root/smp/polish/build/remote-test-results/" || true
exit $rc
