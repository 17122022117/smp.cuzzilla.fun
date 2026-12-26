#!/bin/bash
# Build the car lab (CarLab.java + the overlay's plain-Java car classes) into $1; prints the classpath.
set -e
out="$1"; here="$(cd "$(dirname "$0")" && pwd)"; repo="$(cd "$here/../../.." && pwd)"
src="$repo/client/overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp"
libs="${WEBCRAFT_BUILD:-$("$repo/tools/workdir.sh")/webcraft-build}/mc-official/libraries"
mkdir -p "$out/classes"
cp="$(ls "$libs"/org/joml/joml/*/joml-*.jar | head -1):$(ls "$libs"/com/google/code/gson/gson/*/gson-*.jar | head -1)"
javac --release 21 -nowarn -d "$out/classes" -cp "$cp" "$here"/net/minecraft/client/web/smp/CarLab.java \
  "$src"/{SmpCarAnim,SmpCarDef,SmpCarVars,SmpCarScene}.java >&2
echo "$out/classes:$cp"
