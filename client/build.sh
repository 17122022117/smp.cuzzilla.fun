#!/usr/bin/env bash
# Reproducible webcraft client build (Prism-sourced game files + smp TeaVM fix).
#   client/build.sh [webcraft-build dir]   (default ~/webcraft-build)
set -euo pipefail
W="${1:-$HOME/webcraft-build}"
P="${PRISM_DIR:-$HOME/.local/share/PrismLauncher}"
HERE="$(cd "$(dirname "$0")" && pwd)"
JDK17=/usr/lib/jvm/java-17-openjdk JDK25=/usr/lib/jvm/java-25-openjdk
MC="$W/mc-official"   # official-launcher-style view over Prism's files (stage_site needs versions/26.3/26.3.json)
ARGS=(--minecraft-dir "$MC" --jdk17 "$JDK17" --jdk25 "$JDK25" --no-relays)
cd "$W"

# 0. official layout: versions/26.3/{26.3.jar,26.3.json}, real libraries/ from Mojang, assets symlinked to Prism
mkdir -p "$MC/versions/26.3"
# assets/ must be a REAL dir: stage_site resolves it and takes libraries/ from its parent.
[[ -L "$MC/assets" ]] && rm "$MC/assets"
mkdir -p "$MC/assets"
for d in indexes objects; do ln -sfn "$P/assets/$d" "$MC/assets/$d"; done
# hard link, not symlink: stage_site resolves symlinks and then looks for the JSON beside the real file
rm -f "$MC/versions/26.3/26.3.jar"
ln "$P/libraries/com/mojang/minecraft/26.3/minecraft-26.3-client.jar" "$MC/versions/26.3/26.3.jar" 2>/dev/null \
  || cp "$P/libraries/com/mojang/minecraft/26.3/minecraft-26.3-client.jar" "$MC/versions/26.3/26.3.jar"
if [[ ! -s "$MC/versions/26.3/26.3.json" ]]; then
  python3 - "$MC/versions/26.3/26.3.json" <<'PY'
import hashlib, json, sys, urllib.request
m = json.load(urllib.request.urlopen("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"))
v = next(x for x in m["versions"] if x["id"] == "26.3")
data = urllib.request.urlopen(v["url"]).read()
if hashlib.sha1(data).hexdigest() != v["sha1"]:
    sys.exit("26.3.json checksum mismatch")
open(sys.argv[1], "wb").write(data)
print("fetched official 26.3.json (sha1 ok)")
PY
fi
# real libraries/ exactly per the official JSON (Prism swaps some natives); sha1-verified from Mojang
python3 "$HERE/fetch_libs.py" "$MC" "$MC/versions/26.3/26.3.json"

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
