#!/bin/bash
# The plot server's container (docker-compose.yml, service plots; docs/PLOTWORLD-PLAN.md § 4): mostly asleep. It starts
# Minecraft when somebody wants it, and packs a backup when it has stopped again (smp-polish stops it after 10 min empty).
#
# The start signal is the TIME of one file, $WAKE, in a folder mounted read-only: the gateway touches it. Nothing is ever read
# from that file or passed on, so whoever controls the gateway can start this server and do nothing else to it.
#
# $STATE says what goes on, for tools/watchdog.py: "<asleep|starting|running|stopping|backup|broken> <since, unix time> <why>".
set -uo pipefail

WAKE="${PLOTS_WAKE:-/wake/plots}" STATE="${PLOTS_STATE:-/run-state/state}" DATA="${PLOTS_DATA:-/data}" BACKUPS="${PLOTS_BACKUPS:-/backups}"
START="${PLOTS_START:-/start}"                          # itzg's own entrypoint
FAWE="${PLOTS_FAWE:-/plugins/FastAsyncWorldEdit-Paper-2.16.3.jar}"
KEEP=14                                                 # backups
START_SECONDS="${PLOTS_START_SECONDS:-300}"             # longer than this and the start is given up
LIVE_BACKUP_SECONDS="${PLOTS_LIVE_BACKUP_SECONDS:-21600}"      # up for this long without a stop: a backup while it runs
REST_SECONDS="${PLOTS_REST_SECONDS:-600}"               # after three failed starts in a row
OWNER="${UID_GID:-1000:1000}"

child="" packing="" leaving=0 failed=0 trouble=""
now() { date +%s; }
say() { echo "[plots] $*"; }
state() { printf '%s %s %s\n' "$1" "$(now)" "${2:-}" > "$STATE.tmp" && chmod 644 "$STATE.tmp" && mv "$STATE.tmp" "$STATE"; }
signal() { stat -c %.9Y -- "$WAKE" 2>/dev/null || echo 0; }
nap() { sleep "${1:-1}" & wait $! 2>/dev/null; }       # (a wait, so that a signal gets through at once)

leave() {
  leaving=1
  [[ -n "$packing" ]] && kill "$packing" 2>/dev/null
  [[ -n "$child" ]] && kill -TERM "$child" 2>/dev/null
}
trap leave TERM INT

# FastAsyncWorldEdit: exactly the pinned file or no start at all
fawe_ok() {
  [[ -f "$FAWE" ]] || { echo "FastAsyncWorldEdit is missing (./ops.sh plots-install)"; return 1; }
  [[ "$(sha512sum < "$FAWE")" == "${FAWE_SHA512:?} "* ]] || { echo "FastAsyncWorldEdit isn't the pinned file (./ops.sh plots-install)"; return 1; }
}

# pack <live|stopped>: the world and the plugins' data, never binaries or logs. Given up when somebody wants to play.
pack() {
  local out before rc given_up=0
  out="$BACKUPS/plots-$(date +%Y%m%d-%H%M%S).tar.gz"
  before="$(signal)"
  nice -n 19 tar -C "$DATA" -czf "$out.part" --exclude='*.jar' --exclude='./cache' --exclude='./logs' --exclude='./libraries' \
    --exclude='./versions' --exclude='*.tmp' --exclude='./plugins/FastAsyncWorldEdit/history' --exclude='./plugins/FastAsyncWorldEdit/clipboard' . &
  packing=$!
  while kill -0 "$packing" 2>/dev/null; do
    if [[ "$1" == stopped && "$(signal)" != "$before" ]]; then
      say "somebody wants to play: this backup is left for the next stop"
      given_up=1
      kill "$packing" 2>/dev/null
    fi
    nap 0.3
  done
  wait "$packing"; rc=$?; packing=""
  # 1 = a file changed while it was read: normal while the server runs
  if (( ! given_up && rc == 0 )) || [[ "$1" == live && $rc == 1 ]]; then
    mv "$out.part" "$out" && chown "$OWNER" "$out" 2>/dev/null
    say "backup: $(basename "$out")"; trouble=""
    ls -1 "$BACKUPS"/plots-*.tar.gz | sort | head -n -"$KEEP" | while read -r old; do rm -f -- "$old"; done
  else
    rm -f "$out.part"
    say "no backup this time (tar: $rc)"
    (( given_up || leaving )) || trouble="the last backup failed (docker compose logs plots)"
  fi
}

live_backup() {
  rcon-cli save-off >/dev/null 2>&1 && rcon-cli save-all flush >/dev/null 2>&1 && pack live
  rcon-cli save-on >/dev/null 2>&1 || say "could not switch saving back on"
}

# One run of the server, from start to stop. 0 = it was up (and has stopped by itself or crashed), 1 = it never got there.
run() {
  local why began up=0 packed
  if ! why="$(fawe_ok)"; then say "$why"; state broken "$why"; failed=3; return 1; fi
  rm -f "$DATA"/plugins/FastAsyncWorldEdit*.jar         # the image copies the pinned one in again
  began="$(now)"; packed="$began"
  state starting
  say "starting"
  "$START" & child=$!
  while kill -0 "$child" 2>/dev/null; do
    seen="$(signal)"                                    # whoever rings while it is up needs no other start afterwards
    if (( ! up )); then
      if mc-monitor status --host localhost --port 25565 --timeout 2s >/dev/null 2>&1; then
        up=1; failed=0; state running; say "up after $(( $(now) - began )) s"
      elif (( $(now) - began > START_SECONDS )); then
        say "not up after $START_SECONDS s: stopping it"
        kill -TERM "$child"; for _ in {1..60}; do kill -0 "$child" 2>/dev/null || break; nap; done
        kill -KILL "$child" 2>/dev/null
      fi
    elif (( ! leaving && $(now) - packed > LIVE_BACKUP_SECONDS )); then
      packed="$(now)"; live_backup
    fi
    nap
  done
  wait "$child"; child=""
  (( up )) || return 1
  return 0
}

mkdir -p "$BACKUPS"; rm -f "$BACKUPS"/*.part
seen="$(signal)"
say "asleep"; state asleep
while (( ! leaving )); do
  nap
  s="$(signal)"
  [[ "$s" == "$seen" ]] && continue
  seen="$s"
  if run; then
    state backup
    # leaving (compose stop, a reboot): no time for it, the next stop packs one
    (( leaving )) || pack stopped
    state asleep "$trouble"
  elif (( ! leaving )); then
    (( ++failed ))
    if (( failed >= 3 )); then
      [[ "$(cat "$STATE")" == broken* ]] || state broken "three starts in a row failed (docker compose logs plots)"
      say "resting for $REST_SECONDS s"
      for (( i = 0; i < REST_SECONDS && ! leaving; i++ )); do nap; done
      failed=0
      seen="$(signal)"
    fi
    (( leaving )) || state asleep
  fi
done
say "bye"
