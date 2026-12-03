#!/usr/bin/env bash
# Reproducible webcraft client build (Prism-sourced game files + smp TeaVM fix).
#   client/build.sh [webcraft-build dir]   (default ~/webcraft-build)
set -euo pipefail
W="${1:-$HOME/webcraft-build}"
P="${PRISM_DIR:-$HOME/.local/share/PrismLauncher}"
HERE="$(cd "$(dirname "$0")" && pwd)"
JDK17=/usr/lib/jvm/java-17-openjdk JDK25=/usr/lib/jvm/java-25-openjdk
ARGS=(--minecraft-dir "$P" --jar "$P/libraries/com/mojang/minecraft/26.3/minecraft-26.3-client.jar"
      --jdk17 "$JDK17" --jdk25 "$JDK25" --no-relays)
cd "$W"

# 1. stock patched TeaVM (skipped by build.py if already built)
python build.py compiler "${ARGS[@]}"

# 2. smp fix + republish the compiler when needed
SRC="$W/build/teavm/source" MARK="$W/build/teavm/smp-fix.txt"
python3 "$HERE/fix_teavm.py" "$SRC"
FIXSHA=$(sha256sum "$HERE/fix_teavm.py" | cut -c1-64)
if [[ ! -f "$MARK" || "$(cat "$MARK")" != "$FIXSHA" ]]; then
  VER=$(python3 -c "import json;print(json.load(open('patches/manifest.json'))['compiler']['version'])")
  (cd "$SRC" && JAVA_HOME="$JDK17" ./gradlew -p "$SRC" --no-daemon --console=plain \
     -Dmaven.repo.local="$W/build/teavm/maven" -Pteavm.project.version="$VER" -Pteavm.localNodeJS=true \
     publishToMavenLocal -x javadoc)
  echo "$FIXSHA" > "$MARK"
fi

# 3. everything else
python build.py all "${ARGS[@]}"
