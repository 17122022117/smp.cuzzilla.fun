#!/bin/bash
# Build the gun lab (GunLab.java + the overlay's plain-Java gun classes) into $1; prints the classpath.
set -e
out="$1"; here="$(cd "$(dirname "$0")" && pwd)"; repo="$(cd "$here/../../.." && pwd)"
src="$repo/client/overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp"
libs="${WEBCRAFT_BUILD:-$("$repo/tools/workdir.sh")/webcraft-build}/mc-official/libraries"
mkdir -p "$out/classes"
jar=$(ls "$HOME"/.cache/smp-guns/tacz-*.jar | head -1)
[ -f "$out/luaj.jar" ] || unzip -p "$jar" META-INF/jarjar/luaj-core-3.0.8-figura.jar > "$out/luaj.jar"
cp="$out/luaj.jar:$(ls "$libs"/org/joml/joml/*/joml-*.jar | head -1):$(ls "$libs"/com/google/code/gson/gson/*/gson-*.jar | head -1)"
javac --release 21 -nowarn -d "$out/classes" -cp "$cp" "$here"/net/minecraft/client/web/smp/GunLab.java \
  "$src"/{SmpLua,SmpGunAnim,SmpGunMachine,SmpGunActions,SmpGunTiming,ReloadPlan}.java >&2
echo "$out/classes:$cp"
