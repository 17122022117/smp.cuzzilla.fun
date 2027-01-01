#!/bin/bash
# The plot server's container (docker-compose.yml, service plots; docs/PLOTWORLD-PLAN.md § 4): mostly asleep. It starts
# Minecraft when somebody wants it, and packs a backup when it has stopped again (smp-polish stops it after 10 min empty).
# Brawl's container (docs/BRAWL-PLAN.md) runs the same script with SLEEPER=brawl: no FastAsyncWorldEdit, a backup without the
# world (the wins and settings are all that lasts), and no start without its map, $DATA/brawl-map. Every start plays on a new copy of that. smp-polish already drops
# everything unsaved at a stop (measured: no chunk of the arenas is written), but Paper itself would save, so one stop without
# the plugin in the middle of a fight would leave its damage there for good, and the arenas' repair would take it for the map.
#
# The start signal is the TIME of one file, $WAKE, here in the container: bell.py touches it when the gateway rings over Docker's network
# (from this computer or another one, race/SECOND-COMPUTER.md). Nothing is ever read from that file or passed on, so whoever controls the
# gateway can start this server and do nothing else to it.
#
# With SLEEPER_AWAKE=1 (.env: PLOTS_AWAKE, BRAWL_AWAKE) it doesn't sleep: it starts by itself, after the servers that never sleep, and
# comes back after a crash. When nobody is on it starts anew once a night (the cleanest backup, and nothing can pile up), and it
# stops when the computer runs short of memory. See "awake" below.
#
# $STATE says what goes on, for tools/watchdog.py and (through bell.py) the gateway's waiting page:
# "<asleep|starting|running|stopping|backup|broken|full> <since, unix time> <why>".
# A server that was killed or crashed also leaves "<when, unix time> <why>" in the file `crashed` beside it.
set -uo pipefail

NAME="${SLEEPER:-plots}"
WAKE="${PLOTS_WAKE:-/tmp/wake-$NAME}" STATE="${PLOTS_STATE:-/run-state/state}" DATA="${PLOTS_DATA:-/data}" BACKUPS="${PLOTS_BACKUPS:-/backups}"
START="${PLOTS_START:-/start}"                          # itzg's own entrypoint
FAWE="${PLOTS_FAWE:-/plugins/FastAsyncWorldEdit-Paper-2.16.3.jar}"
KEEP=14                                                 # backups
START_SECONDS="${PLOTS_START_SECONDS:-300}"             # longer than this and the start is given up
LIVE_BACKUP_SECONDS="${PLOTS_LIVE_BACKUP_SECONDS:-21600}"      # up for this long without a stop: a backup while it runs
# The computer is shared and close to full: with less than this left (MemAvailable) nothing starts, or Linux would have to end
# somebody's server a minute later. One of these servers takes about 1.5 GB; the rest stays for everybody else.
ROOM_MB="${SLEEPER_ROOM_MB:-2500}"
MEMINFO="${PLOTS_MEMINFO:-/proc/meminfo}"               # the whole computer's, also in a container without a limit
FULL_SECONDS="${PLOTS_FULL_SECONDS:-30}"                # nobody asked for this long: "full" is forgotten
REST_SECONDS="${PLOTS_REST_SECONDS:-600}"               # after three failed starts in a row
OWNER="${UID_GID:-1000:1000}"
BELL_PORT="${PLOTS_BELL_PORT:-8099}"                    # the gateway's PLOTS_BELL / BRAWL_BELL say the same

# The folder a server was moved away from (tools/race-move.sh, the same rule as race/run.sh): never a second server on it. It ends instead
# of sleeping: a container that stayed up would answer to the same name beside the real one.
if [[ -e "$DATA/MOVED-AWAY" ]]; then
  echo "[$NAME] NOT STARTING: this server moved to another computer ($(head -c 200 "$DATA/MOVED-AWAY" | tr -d '\n')). The way back: tools/race-move.sh back" >&2
  exit 78
fi

# If memory does run out, Linux ends the one with the most points: the Java started here, never the season's server. Only Java
# gets them: this waiting shell with 500 points would be ended first and free nothing.
OOM_POINTS="${SLEEPER_OOM_POINTS:-500}"

# ---- staying awake
case "${SLEEPER_AWAKE:-0}" in 1|true|yes) AWAKE=1 ;; *) AWAKE=0 ;; esac
AFTER="${SLEEPER_AFTER-smp race fps kitpvp}"            # after a start of the computer these come first; who isn't on this network doesn't count
if [[ "$NAME" == brawl ]]; then case "${PLOTS_AWAKE:-0}" in 1|true|yes) AFTER+=" plots" ;; esac; fi
FIRST_SECONDS="${SLEEPER_FIRST_SECONDS:-20}" AFTER_SECONDS="${SLEEPER_AFTER_SECONDS:-300}"     # never earlier, never waiting longer for them
AWAKE_ROOM_MB="${SLEEPER_AWAKE_ROOM_MB:-4000}"          # starting because nobody asked needs more room than starting for somebody
LOW_MB="${SLEEPER_LOW_MB:-1500}"                        # less than this left and nobody on: it stops, the others need it more
[[ "$NAME" == brawl ]] && LOW_LOOKS=2 || LOW_LOOKS=4    # ... at the so manieth look in a row: Brawl first, perhaps that is enough
LOOK_SECONDS="${SLEEPER_LOOK_SECONDS:-60}"
NIGHT_HOUR="${SLEEPER_NIGHT_HOUR:-0}"                   # UTC; for three hours from then on, Brawl twenty minutes later than the plots
NIGHT_LOOKS="${SLEEPER_NIGHT_LOOKS:-10}"                # empty for so many looks in a row
NIGHT_UP_SECONDS="${SLEEPER_NIGHT_UP_SECONDS:-21600}"   # up for less: not again
DAY_SECONDS="${SLEEPER_DAY_SECONDS:-86400}"             # the newest backup is older: one while it runs, as soon as nobody is on ...
DAY_LATE_SECONDS="${SLEEPER_DAY_LATE_SECONDS:-10800}"   # ... or anyway, this much later
QUICK_SECONDS=600                                       # crashed this soon three times in a row: it rests, unless somebody asks

child="" packing="" bell="" leaving=0 failed=0 trouble="" crash=0
now() { date +%s; }
say() { echo "[$NAME] $*"; }
state() { printf '%s %s %s\n' "$1" "$(now)" "${2:-}" > "$STATE.tmp" && chmod 644 "$STATE.tmp" && mv "$STATE.tmp" "$STATE"; }
signal() { stat -c %.9Y -- "$WAKE" 2>/dev/null || echo 0; }
nap() { bell; sleep "${1:-1}" & wait $! 2>/dev/null; }       # (a wait, so that a signal gets through at once)
# The bell rings as long as this script waits for anything; if it ends, the next nap hangs up a new one.
bell() {
  [[ -n "${SMP_BOT_SECRET:-}" ]] || return 0
  [[ -n "$bell" ]] && kill -0 "$bell" 2>/dev/null && return 0
  [[ -n "$bell" ]] && say "the bell stopped: a new one"
  python3 -I "${BASH_SOURCE[0]%/*}/bell.py" serve "$BELL_PORT" "$WAKE" "$STATE" & bell=$!
}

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

# What has to be there before a start; says what is missing.
ready() {
  if [[ "$NAME" == plots ]]; then fawe_ok; return; fi
  [[ -f "$DATA/$NAME-map/.smp-arena" ]] || { echo "the map isn't installed (./ops.sh $NAME-install <map.zip>)"; return 1; }
}

# Brawl's world, new from its map. Half a copy never starts: this fails, and the next try begins again.
fresh() {
  [[ "$NAME" == plots ]] && return
  rm -rf "${DATA:?}/$NAME" && cp -a "$DATA/$NAME-map" "$DATA/$NAME" || { say "could not copy the map (disk full?)"; return 1; }
}

# Are the plugins of MODRINTH_PROJECTS all here, in the versions asked for? The image keeps a list of what it downloaded. Then it
# isn't told to look again: it would ask Modrinth first and give the start up when there is no answer (2026-12-31). Paper needs
# no such care, the image goes on with the one it has.
plugins_here() {
  local list="$DATA/.modrinth-manifest.json" file files
  [[ -n "${MODRINTH_PROJECTS:-}" && -s "$list" ]] || return 1
  jq -e --arg want "$MODRINTH_PROJECTS" '($want | [splits("[,\n]") | gsub("^\\s+|\\s+$"; "") | select(. != "")] | sort) == (.projects | sort)' "$list" >/dev/null 2>&1 || return 1
  files="$(jq -er '.files[]' "$list" 2>/dev/null)" || return 1
  while read -r file; do [[ -s "$DATA/$file" ]] || return 1; done <<< "$files"
}

# Is everybody in OPS an operator already? The image asks Mojang about each name at every start, and gives up without an answer too.
ops_here() {
  [[ -n "${OPS:-}" && -s "$DATA/ops.json" ]] || return 1
  jq -e --arg want "$OPS" '[.[] | .name, .uuid | ascii_downcase] as $have | [$want | splits("[,\\s]+") | select(. != "") | ascii_downcase] - $have == []' "$DATA/ops.json" >/dev/null 2>&1
}

# Is there memory for a start (room), or to stay awake (room awake)? Says how much is missing. A computer that doesn't say counts as yes.
left() { awk '$1 == "MemAvailable:" { print int($2 / 1024) }' "$MEMINFO" 2>/dev/null; }
room() {
  local left need="$ROOM_MB" what="a start needs"
  [[ "${1:-}" == awake ]] && need="$AWAKE_ROOM_MB" what="staying awake needs"
  left="$(left)"
  [[ -z "$left" ]] || (( left >= need )) || { echo "$left MB free, $what $need"; return 1; }
}

# pack <live|stopped|crashed>: the world and the plugins' data, never binaries or logs. Given up when somebody wants to play.
# Of Brawl no world: every start takes a clean one from its map, and nothing ever changes that.
# A world whose server was killed may be cut off in the middle: "crashed-plots-...", counted apart, so it pushes no good one out.
pack() {
  local out before rc given_up=0 name="$NAME" keep="$KEEP" worlds=()
  [[ "$1" == crashed ]] && name="crashed-$NAME" keep=3
  [[ "$NAME" == plots ]] || worlds=(--exclude="./$NAME" --exclude="./$NAME-map")
  out="$BACKUPS/$name-$(date +%Y%m%d-%H%M%S).tar.gz"
  before="$(signal)"
  nice -n 19 tar -C "$DATA" -czf "$out.part" --exclude='*.jar' --exclude='./cache' --exclude='./logs' --exclude='./libraries' \
    --exclude='./versions' --exclude='*.tmp' --exclude='./plugins/FastAsyncWorldEdit/history' --exclude='./plugins/FastAsyncWorldEdit/clipboard' "${worlds[@]}" . &
  packing=$!
  while kill -0 "$packing" 2>/dev/null; do
    if [[ "$1" != live && "$(signal)" != "$before" ]]; then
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
    ls -1 "$BACKUPS/$name"-*.tar.gz | sort | head -n -"$keep" | while read -r old; do rm -f -- "$old"; done
  else
    rm -f "$out.part"
    say "no backup this time (tar: $rc)"
    (( given_up || leaving )) || trouble="the last backup failed (docker compose logs $NAME)"
  fi
}

# While it runs. Brawl has nothing to save first: its world is thrown away, and its files are always whole. If this script dies in
# between, its container and the server end with it, and a server always starts with saving on.
live_backup() {
  if [[ "$NAME" == brawl ]]; then pack live; return; fi
  if rcon-cli save-off >/dev/null 2>&1 && rcon-cli save-all flush >/dev/null 2>&1; then pack live
  else trouble="the last backup failed: the server didn't answer"; fi
  for _ in {1..5}; do rcon-cli save-on >/dev/null 2>&1 && return; nap; done
  say "could not switch saving back on"; trouble="saving is still off after the last backup (restart it)"
}

# ---- awake
empty() { rcon-cli list 2>/dev/null | grep -q "There are 0 of"; }
# The servers that never sleep come first after a start of the computer.
others_up() {
  local h up=$(( $(now) - born ))
  (( up >= FIRST_SECONDS )) || return 1
  (( up < AFTER_SECONDS )) || return 0
  for h in $AFTER; do
    getent hosts "$h" >/dev/null 2>&1 || continue
    mc-monitor status --host "$h" --port 25565 --timeout 2s >/dev/null 2>&1 || return 1
  done
}
night() {
  local late=0; [[ "$NAME" == brawl ]] && late=1200
  (( $(now) - began >= NIGHT_UP_SECONDS && ($(now) + 86400 - NIGHT_HOUR * 3600 - late) % 86400 < 10800 ))
}
# Once a minute while it is up: is there a reason to stop or to pack? Only then the server is asked whether it is empty.
look() {
  local left night=0 due=0 s
  (( $(now) - looked >= LOOK_SECONDS )) || return 0
  looked="$(now)"
  left="$(left)"
  if [[ -n "$left" ]] && (( left < LOW_MB )); then (( ++low )); else low=0; fi
  night && night=1
  (( $(now) - packed > DAY_SECONDS )) && due=1
  (( low || night || due )) || { quiet=0; return 0; }
  s="$(signal)"                                         # somebody on the waiting page counts as well
  if [[ "$s" == "$rung" ]] && empty; then (( ++quiet )); else quiet=0; fi
  rung="$s"
  if (( low >= LOW_LOOKS && quiet )); then goodbye "$left MB free: making room for the others"
  elif (( night && quiet >= NIGHT_LOOKS )); then goodbye "nobody is on: starting anew for the night"
  elif (( due )) && (( quiet || $(now) - packed > DAY_SECONDS + DAY_LATE_SECONDS )); then
    packed="$(now)"; live_backup; state running "$trouble"
    [[ -z "$trouble" ]] || packed=$(( $(now) - DAY_SECONDS + 3600 ))     # again in an hour
  fi
}
goodbye() {
  say "$1"; state stopping "$1"; stopping="$(now)"
  rcon-cli stop >/dev/null 2>&1 || kill -TERM "$child" 2>/dev/null
}

# One run of the server, from start to stop; run "by itself" when nobody asked. 0 = it was up (and has stopped by itself or crashed), 1 = it never got there.
run() {
  local why up=0 packed code here=0 known=0 looked=0 low=0 quiet=0 rung stopping=0
  if ! why="$(ready)"; then say "$why"; state broken "$why"; failed=3; return 1; fi
  [[ "$NAME" == plots ]] && rm -f "$DATA"/plugins/FastAsyncWorldEdit*.jar         # the image copies the pinned one in again
  began="$(now)"; packed="$began"
  rung="$(signal)"
  state starting "${1:-}"
  say "starting"
  fresh || return 1
  plugins_here && here=1
  ops_here && known=1
  ( (( here )) && unset MODRINTH_PROJECTS
    (( known )) && unset OPS
    (( AWAKE )) && export SMP_PLOTS_IDLE_MINUTES=0 SMP_BRAWL_IDLE_MINUTES=0     # (smp-polish: never stop because it is empty)
    { echo "$OOM_POINTS" > "/proc/$BASHPID/oom_score_adj"; } 2>/dev/null; exec "$START" ) & child=$!
  while kill -0 "$child" 2>/dev/null; do
    seen="$(signal)"                                    # whoever rings while it is up needs no other start afterwards
    if (( ! up )); then
      if mc-monitor status --host localhost --port 25565 --timeout 2s >/dev/null 2>&1; then
        up=1; failed=0; state running "$trouble"; say "up after $(( $(now) - began )) s"
      elif (( $(now) - began > START_SECONDS )); then
        say "not up after $START_SECONDS s: stopping it"
        kill -TERM "$child"; for _ in {1..60}; do kill -0 "$child" 2>/dev/null || break; nap; done
        kill -KILL "$child" 2>/dev/null
      fi
    elif (( stopping )); then
      (( $(now) - stopping < 120 )) || { stopping="$(now)"; kill -TERM "$child" 2>/dev/null; }
    elif (( AWAKE )); then
      (( leaving )) || look
    elif [[ "$NAME" == plots ]] && (( ! leaving && $(now) - packed > LIVE_BACKUP_SECONDS )); then
      packed="$(now)"; live_backup
    fi
    nap
  done
  wait "$child"; code=$?; child=""
  (( up )) || return 1
  crash=0                                               # (itzg's entrypoint passes Java's code on: 0 = stopped properly)
  if (( code && ! leaving )); then
    # a file of its own: whoever was playing rings again at once, and the state says "starting" before the watchdog looks
    crash=1; why="it ended unexpectedly (code $code)"; say "$why"
    echo "$(now) $why" > "$STATE.tmp" && chmod 644 "$STATE.tmp" && mv "$STATE.tmp" "${STATE%/*}/crashed"
  fi
  return 0
}

mkdir -p "$BACKUPS"; rm -f "$BACKUPS"/*.part
( set -C; : > "$WAKE" ) 2>/dev/null                      # new and empty, or it is there already; never through a link
[[ -n "${SMP_BOT_SECRET:-}" ]] || say "no secret, so no bell: nobody can wake this server (./ops.sh secrets)"
seen="$(signal)" full=0                                 # full = when a start was last put off for lack of memory
born="$(now)" began=0 next=0 first="$AWAKE" quick=0      # awake: when to start by itself, and whether it waits for the others first
say "asleep"; state asleep "$( (( AWAKE )) && echo "starts by itself after the others")"
while (( ! leaving )); do
  nap
  s="$(signal)" by="" need=""
  if (( AWAKE )) && [[ "$s" == "$seen" ]]; then
    (( $(now) >= next )) || continue
    if (( first )); then others_up || continue; fi
    by="by itself" need=awake next=$(( $(now) + FULL_SECONDS ))     # no room now: it looks again then
  elif [[ "$s" == "$seen" ]]; then
    (( full && $(now) - full > FULL_SECONDS )) && { full=0; state asleep; }
    continue
  fi
  seen="$s"
  if ! why="$(room $need)"; then                              # not a failed start: the page keeps ringing, each ring looks again
    (( full )) || say "not starting: $why"
    full="$(now)"; state full "$why"
    continue
  fi
  full=0 first=0
  if run "$by"; then
    state backup
    # leaving (compose stop, a reboot): no time for it, the next stop packs one
    (( leaving )) || pack "$( (( crash )) && echo crashed || echo stopped)"
    state asleep "$trouble"
    next=0
    if (( crash && $(now) - began < QUICK_SECONDS )); then (( ++quick )); else quick=0; fi
    if (( AWAKE && quick >= 3 )); then
      quick=0 next=$(( $(now) + REST_SECONDS ))
      say "resting for $REST_SECONDS s, unless somebody asks"; state broken "it crashed three times in a row soon after its start (docker compose logs $NAME)"
    fi
  elif (( ! leaving )); then
    (( ++failed ))
    if (( failed >= 3 )); then
      [[ "$(cat "$STATE")" == broken* ]] || state broken "three starts in a row failed (docker compose logs $NAME)"
      say "resting for $REST_SECONDS s"
      for (( i = 0; i < REST_SECONDS && ! leaving; i++ )); do nap; done
      failed=0
      seen="$(signal)"
    fi
    (( leaving )) || state asleep
  fi
done
[[ -n "$bell" ]] && kill "$bell" 2>/dev/null
state asleep "$trouble"                                  # (the file outlives the container: never "running" about nothing)
say "bye"
