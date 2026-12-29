#!/usr/bin/env bash
# Reproducible SMP client build:
#   pinned upstream webcraft → TeaVM fixes → SMP lockdown (overlay + anchored edits) → build.py → post-stage
#   client/build.sh [webcraft-build dir]   (default: webcraft-build beside the main checkout, tools/workdir.sh)
set -euo pipefail
WEBCRAFT_COMMIT="${WEBCRAFT_COMMIT:-7852f0e72294c99cf772c73f90d1de1174e4d26f}"   # bump per client/UPSTREAM.md (env override: pin-move trials in a second checkout)

HERE="$(cd "$(dirname "$0")" && pwd)"
W="${1:-$("$HERE/../tools/workdir.sh")/webcraft-build}"
P="${PRISM_DIR:-$HOME/.local/share/PrismLauncher}"
JDK17=/usr/lib/jvm/java-17-openjdk JDK25=/usr/lib/jvm/java-25-openjdk
MC="$W/mc-official"   # official-launcher-style view over Prism's files (stage_site needs versions/26.3/26.3.json)
ARGS=(--minecraft-dir "$MC" --jdk17 "$JDK17" --jdk25 "$JDK25" --no-relays)
cd "$W"

# 0a. clean upstream at the pinned commit. Tracked edits are reverted and untracked files (our overlay copies)
#     removed; ignored build caches/generated sources are kept (-fd, not -fdx).
git fetch -q origin "$WEBCRAFT_COMMIT" 2>/dev/null || true
git reset -q --hard "$WEBCRAFT_COMMIT"
git clean -q -fd -e mc-official/ -e '*.log'

# 0b. official layout: versions/26.3/{26.3.jar,26.3.json}, real libraries/ from Mojang,
#     assets/ a real dir with indexes+objects symlinked to Prism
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

# 2. smp TeaVM fix + republish the compiler when needed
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

# 3. SMP lockdown: overlay files + anchored edits. Mojang-class patches are regenerated from build/raw,
#    so make sure the decompiled sources exist (first build on a machine).
[[ -f build/raw/net/minecraft/client/gui/Gui.java ]] || python build.py sources "${ARGS[@]}"
python3 "$HERE/apply_smp.py" "$W" "${ARGS[@]}"

# 4. everything else
python build.py all "${ARGS[@]}"
python3 "$HERE/apply_smp.py" --verify "$W"     # nothing of ours was overwritten on the way

# 5. the gun pack from the pinned TaCZ release (reproducible zip; post_stage ships it)
python3 "$HERE/../tools/guns_pack.py" "$HERE/guns/smp-guns.zip"

# 5b. the car pack from the pinned Immersive Vehicles packs (private: needs the gitignored source map and the cached jars;
#     CI and other machines build a client without cars). post_stage ships it as loose files behind the login.
CARS_MISSING=$(python3 -I - "$HERE" <<'PY'
import hashlib, json, pathlib, sys
here = pathlib.Path(sys.argv[1]); cfg = json.loads((here / "cars.json").read_text())
miss = [] if (here / "cars.local.json").is_file() else ["client/cars.local.json"]
for ns, s in cfg["sources"].items():
    p = pathlib.Path.home() / ".cache/smp-cars" / f"{ns}-{s['version_id']}.jar"
    if not p.is_file() or hashlib.sha512(p.read_bytes()).hexdigest() != s["sha512"]:
        miss.append(str(p))
print(" ".join(miss))
PY
)
if [[ -z "$CARS_MISSING" ]]; then
  python3 -I "$HERE/../tools/cars_pack.py" build "$HERE/cars/smp-cars.zip"
else
  rm -f "$HERE/cars/smp-cars.zip"
  echo "build.sh: building WITHOUT cars (missing: $CARS_MISSING)"
fi

# 6. post-stage: remove shipped code we don't want reachable, add curated packs
if [[ -n "${PACKS_DIR:-}" ]]; then   # tests: local test packs only, no Modrinth pins
  python3 "$HERE/post_stage.py" "$W/site" "$PACKS_DIR"
else
  python3 "$HERE/post_stage.py" "$W/site" "$HERE/packs" "$HERE/packs.json"
fi
