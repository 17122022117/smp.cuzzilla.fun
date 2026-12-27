#!/usr/bin/env bash
# How the plot server does on this machine (./ops.sh plots-measure): start time, memory, edit speed and tick time, in a
# throwaway container without network. It borrows the smp's Paper files (copies them), touches nothing live and deletes its
# folder. About five minutes; it loads two cores, so run it while nobody plays.
set -euo pipefail
cd "$(dirname "$0")/.."
die() { echo "error: $*" >&2; exit 1; }
val() { [[ -f .env ]] && sed -n "s/^$1=//p" .env | tail -1 | tr -d "\"'" || true; }
DATA="$(val SMP_DATA_DIR)"; DATA="${DATA:-./data}"
work="$(realpath "$DATA")/plots-measure" name=smp-plots-measure mem="${1:-1G}"
jar="$(ls "$DATA"/smp/paper-*.jar 2>/dev/null | sort -V | tail -1 || true)"; [[ -n "$jar" ]] || die "no paper jar in $DATA/smp"
fawe="$DATA/plots-jars/FastAsyncWorldEdit-Paper-2.16.3.jar"; [[ -f "$fawe" ]] || die "run ./ops.sh plots-install first"
want="$(sed -n 's/^ *FAWE_SHA512: *\([0-9a-f]*\) *$/\1/p' docker-compose.yml)"
[[ "$(sha512sum < "$fawe")" == "$want  -" ]] || die "FastAsyncWorldEdit isn't the pinned file (./ops.sh plots-install)"
online="$(docker compose exec -T smp rcon-cli list 2>/dev/null | head -1 || true)"; echo "smp: ${online:-not answering}"
if [[ "$online" =~ are\ ([1-9][0-9]*)\  && "${FORCE:-}" != 1 ]]; then die "somebody is playing: later (or FORCE=1)"; fi

clean() { docker rm -f "$name" >/dev/null 2>&1 || true; rm -rf "$work"; }
trap clean EXIT; clean
mkdir -p "$work/plugins"
cp "$jar" "$work/paper.jar"; cp "$fawe" smp/plugins/smp-polish.jar "$work/plugins/"
for d in cache versions libraries; do [[ -d "$DATA/smp/$d" ]] && cp -a "$DATA/smp/$d" "$work/"; done
cp -r plots/config/plugins/. "$work/plugins/"; cp plots/config/bukkit.yml plots/config/spigot.yml plots/polish.yml "$work/"
echo eula=true > "$work/eula.txt"
python3 - "$work/server.properties" <<'PY'
import re, sys
text = open("docker-compose.yml").read()
layers = re.search(r"GENERATOR_SETTINGS: '(\{\"layers\":\[\{\"block\":\"minecraft:bedrock.*?\})'", text).group(1)
open(sys.argv[1], "w").write("\n".join([
    "level-name=plots", "level-type=minecraft\\:flat", "generator-settings=" + layers.replace(":", "\\:"), "generate-structures=false",
    "online-mode=false", "server-port=25597", "gamemode=creative", "difficulty=peaceful", "view-distance=8", "simulation-distance=4"]) + "\n")
PY
: > "$work/log"; mkfifo "$work/in"
start() {
  docker run -d --name "$name" --network none --user "$(id -u):$(id -g)" -v "$work:/srv" -w /srv -e SMP_POLISH_TEST=1 -e SMP_PLOTS_IDLE_MINUTES=0 \
    -e SMP_POLISH_PRIVATE=/srv/polish.yml eclipse-temurin:25-jre \
    sh -c "exec java -Xms$mem -Xmx$mem -XX:+UseG1GC -jar paper.jar --nogui <>in >> log 2>&1" >/dev/null
  local t; t=$(date +%s%N)
  until grep -q "Done (" "$work/log"; do
    [[ "$(docker inspect -f '{{.State.Running}}' "$name" 2>/dev/null)" == true ]] || { tail -20 "$work/log"; die "it didn't start"; }
    (( $(date +%s%N) - t > 600000000000 )) && die "not up after 10 min"
    sleep 0.5
  done
  echo "$1: $(( ($(date +%s%N) - t) / 1000000000 )) s"
}
say() { docker exec "$name" sh -c 'echo "$1" > in' _ "$1"; }
ask() { say "smppolish test state m$1 $2"; for _ in {1..60}; do grep -o "SMPTEST m$1 .*" "$work/log" | tail -1 | cut -d' ' -f3- | grep . && return; sleep 0.5; done; echo "no answer to $2"; }
bench() {     # <plots at once>
  local before; before="$(grep -c '"bench"' "$work/log" || true)"
  say "smppolish test state b$1 plot-bench $1"
  for _ in {1..600}; do [[ "$(grep -c '"bench"' "$work/log" || true)" -gt "$before" ]] && break; sleep 0.5; done
  echo "100,000 blocks on $1 plot(s) at once: $(grep -o '{.*"bench".*}' "$work/log" | tail -1)"
  echo "  ticks (last 100, ms): $(ask "t$1$RANDOM" plot-ticks)"
}
echo "== plot server on this machine, heap $mem"
start "first start (new world)"
bench 1; bench 1; bench 1; bench 5; bench 10
echo "memory: $(docker stats --no-stream --format '{{.MemUsage}}' "$name")"
sleep 30; echo "idle: $(docker stats --no-stream --format '{{.CPUPerc}} of one core' "$name"), ticks $(ask idle plot-ticks)"
say stop; t=$(date +%s); docker wait "$name" >/dev/null; echo "stopping: $(( $(date +%s) - t )) s"
docker rm "$name" >/dev/null; grep -E "ERROR|Exception" "$work/log" | head -5 || true; : > "$work/log"
start "second start (what players wait for)"
say stop; docker wait "$name" >/dev/null
echo "== done, nothing left behind"
