#!/usr/bin/env bash
# Moves the racing server to the second computer, or back (race/SECOND-COMPUTER.md). Runs on a third computer that can ssh to both.
#
#   tools/race-move.sh there <main> <second> --key-name <name>   racing runs on the second computer from now on
#   tools/race-move.sh back  <main> <second>                     racing runs on the main one again, with what was driven since
#   tools/race-move.sh back  <main> <second> --second-is-dead    the same without the second computer: the newest copy of its backup that
#                                                                lies on the main one (laps driven since that backup are lost)
#   tools/race-move.sh sync  <main> <second> [--restart]         after a release: the same commit, jar and private files on the second one
#
# It only LOOKS and says what it would do. --go does it. <main>, <second>: ssh names here. --key-name: the second computer's ssh name ON
# the main one (the key that may only run tools/race_gate.py).
# Nobody may be online (velocity, gateway and bot are recreated: everybody would be thrown out). Nothing is deleted: the folder that was
# copied from stays and is marked MOVED-AWAY, so no server starts on it; a folder in the way is renamed.
# Other folders than ~/smp: SMP_MAIN_DIR, SMP_SECOND_DIR.
set -euo pipefail
die() { echo "STOP: $*" >&2; exit 1; }
say() { echo "== $*"; }
usage() { sed -n '4,11p' "$0" | sed 's/^# \{0,1\}//'; exit 2; }

[[ $# -ge 3 ]] || usage
way="$1" main="$2" second="$3"; shift 3
go=0 key="" dead=0 restart=0
while (($#)); do
  case "$1" in
    --go) go=1 ;;
    --key-name) key="${2:?--key-name needs a name}"; shift ;;
    --second-is-dead) dead=1 ;;
    --restart) restart=1 ;;
    *) usage ;;
  esac
  shift
done
[[ "$way" =~ ^(there|back|sync)$ ]] || usage
[[ "$dead" == 0 || "$way" == back ]] || die "--second-is-dead belongs to back"
mdir="${SMP_MAIN_DIR:-smp}" sdir="${SMP_SECOND_DIR:-smp}"
opts=(-o BatchMode=yes -o ConnectTimeout=10)
M() { ssh "${opts[@]}" "$main" "cd '$mdir' || exit 1; $1" </dev/null; }        # look (or, inside act, do) on the main computer
S() { ssh "${opts[@]}" "$second" "cd '$sdir' || exit 1; $1" </dev/null; }
act() {   # act "what" command...: the only way anything is changed
  if [[ $go == 1 ]]; then say "$1"; "${@:2}"; else echo "   would: $1"; fi
}

AWAY="docker-compose.yml:race/away.compose.yml"
SETTING='v() { sed -n "s/^$1=//p" .env | tail -1 | sed "s/^[\"'"'"']//; s/[\"'"'"']\$//"; }; d="$(v SMP_DATA_DIR)"; d="${d:-./data}"; b="$(v SMP_BACKUP_DIR)"; b="${b:-./backups}";'
# what the race container is made of and must be equal on both: one line "<hash> <file>" each, sorted
FILES='find docker-compose.yml compose.second.yml race smp/plugins/TAB smp/plugins/smp-polish.jar smp/private/polish.yml smp/private/cars-geometry.json secrets/forwarding.secret -type f ! -name "*.md" -print0 | LC_ALL=C sort -z | xargs -0 sha256sum'
# its settings, each value as a hash: "<setting> <hash>"
ENVS='docker compose config --format json race | python3 -c "import hashlib,json,sys
s=json.load(sys.stdin)[\"services\"][\"race\"]
for k,v in sorted(s[\"environment\"].items())+[(\"image\",s[\"image\"])]: print(k,hashlib.sha256(str(v).encode()).hexdigest())"'
TREE='find . -type f ! -name MOVED-AWAY -print0 | LC_ALL=C sort -z | xargs -0 sha256sum'
RECORDS='cd plugins/SmpPolish && sha256sum race-records.json drift-records.json race-medal-times.json data.yml'
STAMP="$(date +%Y%m%d-%H%M%S)"

online() {   # online M|S service...: names of the servers somebody is on
  "$1" "for s in ${*:2}; do l=\"\$(docker compose exec -T \$s rcon-cli list 2>/dev/null </dev/null || true)\"; case \"\$l\" in *'There are 0 of'*) ;; *'There are '*) echo \"\$s: \$l\" ;; *) echo \"\$s ?\" ;; esac; done"
}
nobody() {
  local who; who="$(online M smp museum kitpvp fps plots brawl "$@")"
  if [[ "$way" == back && $dead == 0 ]]; then who+=$'\n'"$(online S race)"; fi
  # a server that doesn't answer has nobody on it, except the smp: that one must answer
  grep -q '^smp ?' <<<"$who" && die "the smp doesn't answer, so nobody knows who is online"
  who="$(grep -v ' ?$' <<<"$who" | sed '/^$/d' || true)"
  if [[ -n "$who" ]]; then
    if [[ $go == 1 ]]; then die "somebody is online: $who"; fi
    echo "   somebody is online right now, --go would stop here: $who"
  else echo "   nobody is online"; fi
}
same() {   # same <label> <list from main> <list from second>: both lists equal, or which lines differ (names only)
  [[ -n "$2" && -n "$3" ]] || die "$1: nothing to compare"
  [[ "$2" == "$3" ]] && { echo "   $1: equal on both"; return 0; }
  echo "   $1: NOT equal:"; diff <(echo "$2") <(echo "$3") | sed -n 's/^[<>] //p' | sed -E 's/\b[0-9a-f]{64}\b *//' | sort -u | sed 's/^/      /'
  return 1
}
healthy() {   # healthy M|S: the racing server there is up and answers
  local t=$SECONDS
  while (( SECONDS - t < 600 )); do
    if "$1" 'id="$(docker compose ps -q race)"; [ -n "$id" ] && [ "$(docker inspect -f "{{.State.Health.Status}}" "$id")" = healthy ] && docker compose exec -T race rcon-cli list | grep -q "players online"' 2>/dev/null; then
      echo "   it is up (after $((SECONDS - t)) s)"; return 0
    fi
    sleep 3
  done
  return 1
}
recreate() {   # the three that talk to racing get (or lose) the shared network
  M 'docker compose up -d --no-deps velocity gateway bot'
}
ASK='docker compose exec -T gateway python -c "import asyncio,sys; from smpgate.plots import answers; sys.exit(0 if all(asyncio.run(answers(h, 25565, 5)) for h in (\"race\", \"smp\")) else 3)"'
reached() {   # every pair of names that matters, asked from inside the containers
  local i; for ((i = 0; i < 60; i++)); do M "$ASK" 2>/dev/null && break; sleep 2; done      # (they have just been recreated)
  M "$ASK" || die "the gateway doesn't reach race and smp"
  M 'for n in race smp limbo museum; do docker compose exec -T velocity getent hosts $n >/dev/null || { echo "velocity does not know $n"; exit 1; }; done' || die "velocity doesn't know a name"
  M 'docker compose exec -T bot getent hosts race >/dev/null' || die "the bot doesn't know race"
  "$1" 'for n in gateway bot; do docker compose exec -T race getent hosts $n >/dev/null || { echo "race does not know $n"; exit 1; }; done' || die "race doesn't know a name"
  echo "   gateway, velocity, bot and race find each other"
}

undo=""
trap 'rc=$?; if [[ $rc != 0 && $go == 1 && -n "$undo" ]]; then printf "\nIT STOPPED HALFWAY. To undo:\n%s\n" "$undo" >&2; fi' EXIT

[[ $go == 1 ]] && say "$way, for real" || say "$way: only looking (--go does it)"
say "looking"
M 'test -f race/away.compose.yml -a -f race/run.sh && docker compose version >/dev/null' || die "the main computer doesn't answer or has no release with race/away.compose.yml"
here="$(M "$SETTING"' v RACE_SSH')"
if [[ $dead == 0 ]]; then
  S 'test -f compose.second.yml -a -f race/run.sh && docker compose version >/dev/null' || die "the second computer doesn't answer or has no release with compose.second.yml"
  [[ "$(S "$SETTING"' v COMPOSE_FILE')" == compose.second.yml ]] || die "the second computer's .env needs COMPOSE_FILE=compose.second.yml"
  sdata="$(S "$SETTING"' cd "$d" && pwd')" || die "the second computer has no data folder yet (SMP_DATA_DIR)"
fi
mdata="$(M "$SETTING"' cd "$d" && pwd')"

# ------------------------------------------------------------------ sync
if [[ "$way" == sync ]]; then
  want="$(M 'git rev-parse HEAD')"; have="$(S 'git rev-parse HEAD')"
  [[ -z "$(S 'git status --porcelain --untracked-files=no')" ]] || die "the second computer's repo has changes of its own"
  if [[ "$want" == "$have" ]]; then echo "   the same commit on both"
  else act "the second computer's repo: ${have:0:8} -> ${want:0:8}" S "git fetch -q origin && git merge --ff-only -q $want"; fi
  for f in smp/plugins/smp-polish.jar smp/private/polish.yml smp/private/cars-geometry.json secrets/forwarding.secret; do
    sum="$(M "sha256sum < $f")"
    if [[ "$sum" == "$(S "sha256sum < $f 2>/dev/null || true")" ]]; then echo "   $f: equal"; continue; fi
    put() {   # into the same file, never a new one: compose mounts the file itself (race/README.md)
      # shellcheck disable=SC2029
      ssh "${opts[@]}" "$main" "cat '$mdir/$f'" </dev/null | ssh "${opts[@]}" "$second" "cd '$sdir' && umask 022 && cat > '$f.new' && [ \"\$(sha256sum < '$f.new')\" = '$sum' ] && cat '$f.new' > '$f' && rm '$f.new'"
    }
    act "copy $f" put
  done
  if [[ $go == 1 ]]; then same "files" "$(M "$FILES")" "$(S "$FILES")" || die "still different"; fi
  same "settings" "$(M "COMPOSE_FILE=docker-compose.yml $ENVS")" "$(S "$ENVS")" || die "the .env on the second computer needs the same values (by hand)"
  if [[ $restart == 1 && -n "$here" ]]; then
    who="$(online S race | grep -v ' ?$' || true)"
    if [[ -n "$who" && $go == 1 ]]; then die "somebody is racing: $who"; fi
    act "restart racing" S 'docker compose up -d --force-recreate --no-deps race'
    if [[ $go == 1 ]]; then healthy S || die "racing didn't come up: docker compose logs race"; fi
  elif [[ -n "$here" ]]; then echo "   racing still runs the old version until it is restarted (--restart)"; fi
  exit 0
fi

copy() {   # copy <from: main|second> <its folder> <to: main|second> <its folder>: a whole racing folder, then every file compared
  local a="$1" ad="$2" b="$3" bd="$4" x y
  ssh "${opts[@]}" "$b" "mkdir '$bd/race.incoming'"
  ssh "${opts[@]}" "$a" "tar -C '$ad/race' --exclude=./MOVED-AWAY -cf - ." </dev/null | ssh "${opts[@]}" "$b" "tar -C '$bd/race.incoming' -xpf -"
  x="$(ssh "${opts[@]}" "$a" "cd '$ad/race' && $TREE" </dev/null)"; y="$(ssh "${opts[@]}" "$b" "cd '$bd/race.incoming' && $TREE" </dev/null)"
  same "$(wc -l <<<"$x") files" "$x" "$y" || die "the copy isn't the same"
  ssh "${opts[@]}" "$b" "cd '$bd/race.incoming' && $RECORDS" </dev/null | cut -c1-16,65- | sed 's/^/      /'
  ssh "${opts[@]}" "$b" "cd '$bd' && if [ -e race ]; then mv race race.before-$STAMP; fi && mv race.incoming race" </dev/null
}
records() { ssh "${opts[@]}" "$1" "cd '$2/race' && $RECORDS | head -2" </dev/null; }
mark() { ssh "${opts[@]}" "$1" "echo '$STAMP $3' > '$2/race/MOVED-AWAY'" </dev/null; }

# ------------------------------------------------------------------ there
if [[ "$way" == there ]]; then
  [[ -z "$here" ]] || die "racing is on the second computer already (.env RACE_SSH=$here)"
  [[ "$key" =~ ^[A-Za-z0-9_.@-]+$ ]] || die "--key-name <the second computer's ssh name on the main one> is missing"
  M "ssh -o BatchMode=yes -o ConnectTimeout=8 '$key' status </dev/null" | grep -q '"services"' || die "the main computer can't ask the second one how it is (ssh $key status): the key, race/SECOND-COMPUTER.md"
  echo "   the main computer's key works"
  link="$(M "$SETTING"' v SMP_LINK')"; link="${link:-smp-link}"
  M "docker network inspect '$link' >/dev/null" || die "the main computer has no network $link"
  ok=1
  same "files" "$(M "$FILES")" "$(S "$FILES")" || ok=0
  same "settings" "$(M "$ENVS")" "$(S "$ENVS")" || ok=0
  using="$(S "ids=\"\$(docker ps -q)\"; [ -z \"\$ids\" ] || docker inspect -f '{{.Name}} {{range .Mounts}}{{.Source}} {{end}}' \$ids | grep -F '$sdata/race ' | cut -d' ' -f1 || true")"
  if [[ -n "$using" ]]; then echo "   a container on the second computer uses $sdata/race already: $using (stop it first)"; ok=0; fi
  for side in M S; do
    twin="$($side "docker ps -q | xargs -r docker inspect -f '{{with index .NetworkSettings.Networks \"$link\"}}{{range .Aliases}} {{.}} {{end}}{{end}}|{{.Name}}' | sed -n 's/^.* race .*|//p'")"
    if [[ -n "$twin" ]]; then echo "   another container answers to the name race on $link: $twin"; ok=0; fi
  done
  need="$(M "du -sm '$mdata/race' | cut -f1")" free="$(S "df -Pm '$sdata' | tail -1 | awk '{print \$4}'")"
  (( free > need * 3 )) || die "too little room on the second computer"
  echo "   $need MB to copy, $free MB free there"
  [[ $ok == 1 ]] || { [[ $go == 0 ]] || die "see above"; echo "   --go would stop here"; }
  nobody race
  act "get the images on the second computer" S 'docker compose pull -q'

  undo="  ssh $main: cd $mdir && rm -f '$mdata/race/MOVED-AWAY' && docker compose up -d race"
  t0=$SECONDS
  act "stop racing on the main computer" M 'docker compose stop race && [ "$(docker inspect -f "{{.State.ExitCode}}" "$(docker compose ps -aq race)")" = 0 ]'
  act "copy its folder and compare every file" copy "$main" "$mdata" "$second" "$sdata"
  act "mark the old folder: no server starts on it" mark "$main" "$mdata" "to the second computer"
  if [[ $go == 1 ]]; then before="$(records "$main" "$mdata")"; fi
  undo="  ssh $second: cd $sdir && docker compose down
$undo"
  act "start racing on the second computer" S 'docker compose up -d'
  if [[ $go == 1 ]]; then healthy S || die "racing didn't come up there"; fi
  undo="  tools/race-move.sh back $main $second --go     (or by hand, without the laps driven since:)
  ssh $second: cd $sdir && docker compose down
  ssh $main: cd $mdir && ./ops.sh setenv COMPOSE_FILE docker-compose.yml && ./ops.sh setenv RACE_SSH '' && rm -f '$mdata/race/MOVED-AWAY' && docker compose up -d race && docker compose up -d --no-deps velocity gateway bot"
  act "take the old container away, tell .env" M "docker compose rm -sf race && ./ops.sh setenv COMPOSE_FILE '$AWAY' && ./ops.sh setenv RACE_SSH '$key'"
  act "recreate velocity, gateway and bot (the smp keeps running)" recreate
  if [[ $go == 1 ]]; then
    say "checking"; reached S
    same "records" "$before" "$(records "$second" "$sdata")" || echo "   (the server wrote them again at its start: compare with the log)"
    say "done: racing was away for $((SECONDS - t0)) s. It runs on the second computer."
    echo "   its old folder: $mdata/race (marked MOVED-AWAY, untouched)"
    echo "   next: ./ops.sh watchdog-show on the main computer. Undo:"; echo "  tools/race-move.sh back $main $second --go"
  fi
  exit 0
fi

# ------------------------------------------------------------------ back
[[ -n "$here" ]] || die "racing runs on the main computer already"
if [[ $dead == 1 ]]; then
  if ssh "${opts[@]}" "$second" true 2>/dev/null </dev/null; then die "the second computer answers: leave --second-is-dead away"; fi
  copyfile="$(M "$SETTING"' ls -t "$b"-race/race-*.t*gz 2>/dev/null | head -1')"
  [[ -n "$copyfile" ]] || die "no copy of racing's backup on the main computer; its folder from before the move is $mdata/race (remove MOVED-AWAY, see race/SECOND-COMPUTER.md)"
  M "python3 tools/race_backup.py check '$copyfile' && ls -l '$copyfile'" || die "that backup is damaged"
fi
nobody
undo="  ssh $second: cd $sdir && rm -f '${sdata:-<data>}/race/MOVED-AWAY' && docker compose up -d     (racing stays there; nothing changed on the main computer)"
t0=$SECONDS
if [[ $dead == 1 ]]; then
  unpack() {   # backups leave out the jars and libraries: from the folder that stayed here
    M "set -e; mkdir '$mdata/race.incoming'; tar -C '$mdata/race.incoming' -xzf '$copyfile'
       cd '$mdata/race'; for d in cache libraries versions; do [ ! -d \$d ] || cp -a \$d '$mdata/race.incoming/'; done; find . -name '*.jar' -exec cp -n --parents {} '$mdata/race.incoming/' \;
       cd '$mdata' && mv race race.before-$STAMP && mv race.incoming race"
  }
  act "unpack $copyfile, keep the folder that is there" unpack
else
  act "stop racing on the second computer" S 'docker compose stop race && [ "$(docker inspect -f "{{.State.ExitCode}}" "$(docker compose ps -aq race)")" = 0 ]'
  act "copy its folder and compare every file" copy "$second" "$sdata" "$main" "$mdata"
  act "mark the folder there: no server starts on it" mark "$second" "$sdata" "to the main computer"
  act "take the containers there away" S 'docker compose down'
fi
undo="  ssh $main: cd $mdir && docker compose stop race; then, for racing on the second computer as before:
  ssh $main: cd $mdir && docker compose rm -sf race; ./ops.sh setenv COMPOSE_FILE '$AWAY'; ./ops.sh setenv RACE_SSH '$here'; docker compose up -d --no-deps velocity gateway bot
$undo"
act "tell .env, start racing here" M "./ops.sh setenv COMPOSE_FILE docker-compose.yml && ./ops.sh setenv RACE_SSH '' && docker compose up -d race"
if [[ $go == 1 ]]; then healthy M || die "racing didn't come up here"; fi
act "recreate velocity, gateway and bot" recreate
if [[ $go == 1 ]]; then
  say "checking"; reached M
  say "done: racing was away for $((SECONDS - t0)) s. It runs on the main computer."
  echo "   what lay in its place: $mdata/race.before-$STAMP"
  if [[ $dead == 1 ]]; then
    echo "   the second computer, when it is back: 'docker compose down' there. Until then its server may start, but nothing here talks to it any more."
  else echo "   the other copy: $sdata/race on the second computer (marked MOVED-AWAY)"; fi
fi
