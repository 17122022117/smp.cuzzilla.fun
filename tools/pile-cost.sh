#!/usr/bin/env bash
# What a pile of four cars costs the server, without the test suite: one jar with NetSimGroupTest's own scenes
# (cars/net PileCost), for this machine or any other with Java 25.
#   tools/pile-cost.sh <out.jar>      builds it from this checkout (javac alone, no gradle, no private geometry inside)
#   java -Xmx512m -jar <out.jar> 30   runs 30 passes: the test's own row, then the steady figure, load before and after
# The gradle test shows more than this: its JaCoCo agent makes the same code about 1.6 times slower.
set -euo pipefail
[[ $# -eq 1 ]] || { sed -n '2,7p' "$0" >&2; exit 2; }
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
java_home="${JAVA_HOME:-/usr/lib/jvm/java-25-openjdk}"
out="$(realpath -m "$1")"
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
mkdir "$tmp/classes"
cp=""
for j in junit-jupiter-api-5.13.4 junit-jupiter-params-5.13.4 junit-platform-commons-1.13.4 opentest4j-1.3.0 apiguardian-api-1.1.2; do
  f="$(find "$cache" -name "$j.jar" -print -quit)"
  [[ -n $f ]] || { echo "$j.jar is not in gradle's cache: run the smp/polish tests once" >&2; exit 1; }
  cp="$cp$f:"
done
find "$root/cars" -name '*.java' -print0 | xargs -0 "$java_home/bin/javac" -nowarn -d "$tmp/classes" -cp "$cp"
# the scenes assert with JUnit: its classes go in too (without the jars' own manifests and module descriptors)
IFS=: read -ra jars <<< "${cp%:}"
for f in "${jars[@]}"; do (cd "$tmp/classes" && "$java_home/bin/jar" xf "$f"); done
rm -rf "$tmp/classes/META-INF" "$tmp/classes/module-info.class"
"$java_home/bin/jar" cfe "$out" fun.cuzzilla.smp.cars.net.PileCost -C "$tmp/classes" .
echo "$out"
