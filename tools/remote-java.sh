#!/usr/bin/env bash
# Runs the Java suite (gradle check jar) of THIS worktree on another PC over ssh, at the same time as the browser
# tests here: an extra lane, so nothing queues behind the Java suite. CPU only.
#   tools/remote-java.sh <ssh host> [gradle args...]      default args: check jar
# That PC has a job of its own: lowest CPU + disk priority, SMP_REMOTE_CORES cores (default 6 of its
# threads), a memory cap, one run at a time. Files there: ~/Projects/smp-tests/ (JDK, gradle cache, tree/<worktree>).
# Results come back to smp/polish/build/remote-test-results/. Exit code = gradle's.
# Car shapes: the private ones (smp/private/cars-geometry.json, a file or a link to one); without them it stops. The built-in
# ones, as on GitHub: SMP_REMOTE_SHAPES=builtin. The first and the last line say which ones the run had.
# Other private files the tests read: their names, one a line, in smp/private/for-tests.txt (gitignored like all of that folder; "#"
# starts a comment). They go along with the private shapes; with builtin none does, as GitHub has none. The folder there then
# holds exactly these: an old file left there once made a test red. Never list a config or a secret: that PC has no use for one.
set -euo pipefail
host=${1:?usage: tools/remote-java.sh <ssh host> [gradle args...]}; shift
[[ $# -gt 0 ]] || set -- check jar
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"; name="$(basename "$root")"; cores=${SMP_REMOTE_CORES:-6}
jdk="$("$root/tools/workdir.sh")/.cache/jdk25-generic"; base=Projects/smp-tests
# a generic JDK 25 (Temurin), not this PC's: CachyOS builds its own for AVX-512 CPUs ("illegal instruction" on others)
[[ -x $jdk/bin/java ]] || { echo "put a Temurin JDK 25 (linux x64) into $jdk" >&2; exit 2; }
shapes="$root/smp/private/cars-geometry.json"
case "${SMP_REMOTE_SHAPES:-private}" in
  private)
    if [[ ! -s $shapes ]]; then
      if [[ -L $shapes ]]; then why="is a dead link (to $(readlink "$shapes"))"; elif [[ -e $shapes ]]; then why="is empty"; else why="is missing"; fi
      echo "remote-java: no private car shapes: $shapes $why." >&2
      echo "  Copy or link the file there, or ask for the built-in shapes (as on GitHub): SMP_REMOTE_SHAPES=builtin tools/remote-java.sh ..." >&2
      exit 2
    fi
    sum="$(sha256sum < "$shapes" | cut -c1-12)"; used="PRIVATE ($sum)" ;;
  builtin) sum=""; used="BUILT-IN, as on GitHub" ;;
  *) echo "remote-java: SMP_REMOTE_SHAPES is private or builtin, not '$SMP_REMOTE_SHAPES'" >&2; exit 2 ;;
esac
private="$root/smp/private" list="$root/smp/private/for-tests.txt" names=() stage="$(mktemp -d)"; trap 'rm -rf -- "${stage:?}"' EXIT
if [[ -n $sum ]]; then
  if [[ -e $list ]]; then mapfile -t names < <(sed 's/#.*//; s/^[[:space:]]*//; s/[[:space:]]*$//; /^$/d' "$list"); fi
  for n in "${names[@]}"; do
    case "${n,,}" in
      */*|.*|-*|polish.yml|*.env|*.key|*.pem|*secret*|*token*|*passw*) echo "remote-java: '$n' in $list: plain names of test data only, no config and no secret" >&2; exit 2 ;;
    esac
    [[ -f $private/$n && -s $private/$n ]] || { echo "remote-java: $list names '$n', but $private has no such file (or it is empty)" >&2; exit 2; }
    cp -L -- "$private/$n" "$stage/"
  done
  cp -L -- "$shapes" "$stage/cars-geometry.json"
fi
# one number for the folder's files, names and contents
folder='{ sha256sum -- * 2>/dev/null || true; } | LC_ALL=C sort -k2 | sha256sum | cut -c1-12'
want="$(cd "$stage" && bash -c "$folder")"
echo "remote-java: $name on $host, car shapes: $used${names[*]:+, with ${#names[@]} more private file(s)}"
lim=(--bwlimit=40m)      # its disk is in use
ssh "$host" "mkdir -p $base/tree/$name $base/gradle/wrapper $base/gradle/caches"
rsync -a --delete "${lim[@]}" "$jdk/" "$host:$base/jdk/"
rsync -a "${lim[@]}" "$HOME/.gradle/wrapper/" "$host:$base/gradle/wrapper/"
rsync -a "${lim[@]}" "$HOME/.gradle/caches/modules-2" "$host:$base/gradle/caches/"
# the tracked files as they are on disk now; never .env, client packs or notes
(cd "$root" && git ls-files -z -c -o --exclude-standard -- smp cars race tools docker-compose.yml client/icons client/links client/*.json docs/*.md kitpvp fps museum brawl |
  rsync -a "${lim[@]}" --from0 --files-from=- --ignore-missing-args ./ "$host:$base/tree/$name/")
# the private files, and nothing else in that folder: an earlier run's must not lie there (the tests look for them)
far="$base/tree/$name/smp/private"
ssh "$host" "mkdir -p $far"; rsync -a --delete "${lim[@]}" "$stage/" "$host:$far/"
rc=0
# Without a terminal the far side hears nothing when this ssh is gone (a stopped task): it kept its place at the lock, ran for
# hours and nobody read the result (twice on 2026-12-30). So it looks at its ssh session itself, and stops its own unit only.
# (the private files are looked at again once the lock is ours, right before the tests: another run may have used the folder meanwhile)
ssh "$host" bash -s <<EOF || rc=$?
session=\$PPID unit=remote-java-\$\$-\$(date +%s)
cd ~/$base && exec 9>>.lock && flock 9 || exit 1
kill -0 \$session 2>/dev/null || exit 4
there="\$(cd tree/$name/smp/private && bash -c '$folder')"
[ "\$there" = "$want" ] || { echo "remote-java: the private files on $host are not the ones asked for (there: \${there:-none}, here: $want)" >&2; exit 3; }
if [ -n "$sum" ]; then export SMP_CARS_GEOMETRY=\$PWD/tree/$name/smp/private/cars-geometry.json; else unset SMP_CARS_GEOMETRY; fi
export JAVA_HOME=\$PWD/jdk GRADLE_USER_HOME=\$PWD/gradle
cd tree/$name/smp/polish || exit 1
rm -rf build/test-results      # so every test asked for really runs: gradle calls a green run of before "up to date"
( exec 9>&- < /dev/null > /dev/null 2>&1
  while kill -0 \$session; do sleep 10; done
  for i in 1 2 3; do systemctl --user stop \$unit.scope; sleep 5; done ) &
exec systemd-run --user --scope -q --unit=\$unit -p CPUWeight=idle -p CPUQuota=$((cores * 100))% -p MemoryMax=7G -p MemorySwapMax=0 nice -n 19 ionice -c 3 \
  ./gradlew --no-daemon -PtestForks=$cores --max-workers=$cores --console=plain $* < /dev/null
EOF
res="$root/smp/polish/build/remote-test-results"; rm -rf "${res:?}"; mkdir -p "$res"      # only this run's results
if [[ $rc == 3 ]]; then used="not the ones asked for"; else rsync -a "$host:$base/tree/$name/smp/polish/build/test-results/" "$res/" || true; fi
ran="$(find "$res" -name 'TEST-*.xml' -exec grep -hom1 '<testsuite [^>]*' {} + |
  awk '{ if (match($0, / tests="[0-9]+/)) n += substr($0, RSTART + 8, RLENGTH - 8) } END { print n + 0 }')"
echo "remote-java: $name on $host done, exit $rc, tests run: $ran, car shapes: $used${names[*]:+, with ${#names[@]} more private file(s)}"
exit $rc
