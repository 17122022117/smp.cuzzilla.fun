#!/usr/bin/env bash
# What "whose land is this" costs per event (water, pistons, blasts...), for this machine or any other with Java 25.
#   tools/base-cost.sh <out.jar>    builds it from this checkout (javac alone, no gradle)
#   java -Xmx128m -jar <out.jar>    a few seconds on one core
set -euo pipefail
[[ $# -eq 1 ]] || { sed -n '2,4p' "$0" >&2; exit 2; }
src="$(cd "$(dirname "${BASH_SOURCE[0]}")/../smp/polish/src" && pwd)"
java_home="${JAVA_HOME:-/usr/lib/jvm/java-25-openjdk}"
out="$(realpath -m "$1")"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
core=java/fun/cuzzilla/smp/polish/core
"$java_home/bin/javac" -d "$tmp" "$src/main/$core/BaseLand.java" "$src/test/$core/LandCost.java"
"$java_home/bin/jar" cfe "$out" fun.cuzzilla.smp.polish.core.LandCost -C "$tmp" .
echo "$out"
