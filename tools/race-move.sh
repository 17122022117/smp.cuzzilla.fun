#!/usr/bin/env bash
# Moves racing, the shooter, KitPvP, the plots or Brawl to the second computer, or back (race/SECOND-COMPUTER.md). Runs on a third computer that can ssh to both.
#
#   tools/race-move.sh there <server> <main> <second> --key-name <name>   that server runs on the second computer from now on
#   tools/race-move.sh back  <server> <main> <second>                     it runs on the main one again, with what happened since
#   tools/race-move.sh back  <main> <second> --second-is-dead             EVERY server that was there, without the second computer: each from
#                                                                         the newest copy of its backup on the main one (later things are lost),
#                                                                         or the folder that stayed, when that is newer
#   tools/race-move.sh awake <plots|brawl> <on|off> <main> <second>       it stays awake (no waiting for players), or sleeps when nobody is on
#   tools/race-move.sh sync  <main> <second> [--restart]                  after a release: the same commit, jar and private files there
#
# <server>: race, fps, kitpvp, plots or brawl; left away it is race. The last two are moved asleep or awake and are never woken for it. <main>, <second>: ssh names here. --key-name: the second computer's ssh name ON the
# main one (the key that may only run tools/race_gate.py). It only LOOKS and says what it would do. --go does it.
# The first server to go and the last one to come back: nobody may be online (velocity, gateway and bot are recreated, which throws everybody
# out). In between only that server itself must be empty, and nothing else is touched. Nothing is deleted: the folder that was copied from
# stays and is marked MOVED-AWAY, so no server starts on it; a folder in the way is renamed.
# Other folders than ~/smp: SMP_MAIN_DIR, SMP_SECOND_DIR.
set -euo pipefail
die() { echo "STOP: $*" >&2; exit 1; }
say() { echo "== $*"; }
usage() { sed -n '4,10p' "$0" | sed 's/^# \{0,1\}//'; exit 2; }

SERVERS=(race fps kitpvp plots brawl)
sleeper() { [[ "$1" == plots || "$1" == brawl ]]; }                           # mostly asleep (plots/run.sh); packs its own backups
parts() { if sleeper "$1"; then echo "$1"; else echo "$1 $1-backup"; fi; }    # its containers on the second computer
[[ $# -ge 3 ]] || usage
way="$1" s=race onoff=""; shift
if [[ " ${SERVERS[*]} " == *" $1 "* ]]; then s="$1"; shift; fi
if [[ "$way" == awake ]]; then sleeper "$s" && [[ "$1" == on || "$1" == off ]] || usage; onoff="$1"; shift; fi
[[ $# -ge 2 ]] || usage
main="$1" second="$2"; shift 2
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
[[ "$way" =~ ^(there|back|sync|awake)$ ]] || usage
[[ "$dead" == 0 || "$way" == back ]] || die "--second-is-dead belongs to back"
mdir="${SMP_MAIN_DIR:-smp}" sdir="${SMP_SECOND_DIR:-smp}"
opts=(-o BatchMode=yes -o ConnectTimeout=10)
M() { ssh "${opts[@]}" "$main" "cd '$mdir' || exit 1; $1" </dev/null; }        # look (or, inside act, do) on the main computer
S() { ssh "${opts[@]}" "$second" "cd '$sdir' || exit 1; $1" </dev/null; }
act() {   # act "what" command...: the only way anything is changed
  if [[ $go == 1 ]]; then say "$1"; "${@:2}"; else echo "   would: $1"; fi
}

has() { [[ " $1 " == *" $2 "* ]]; }                                           # has "race fps" fps
layers() { local f=docker-compose.yml x; for x in "${SERVERS[@]}"; do has "$1" "$x" && f+=":$x/away.compose.yml"; done; echo "$f"; }   # COMPOSE_FILE with these away
with() { local o="" x; for x in "${SERVERS[@]}"; do if has "$1" "$x" || [[ "$x" == "$2" ]]; then o+=" $x"; fi; done; echo "${o# }"; }
without() { local o="" x; for x in $1; do [[ "$x" == "$2" ]] || o+=" $x"; done; echo "${o# }"; }
SETTING='v() { sed -n "s/^$1=//p" .env | tail -1 | sed "s/^[\"'"'"']//; s/[\"'"'"']\$//"; }; d="$(v SMP_DATA_DIR)"; d="${d:-./data}"; b="$(v SMP_BACKUP_DIR)"; b="${b:-./backups}";'
# what these servers are made of and must be equal on both: one line "<hash> <file>" each, sorted
FILES='find docker-compose.yml compose.second.yml race fps kitpvp plots brawl smp/plugins/TAB smp/plugins/smp-polish.jar smp/private/polish.yml smp/private/cars-geometry.json secrets/forwarding.secret -type f ! -name "*.md" ! -name "*.pyc" -print0 | LC_ALL=C sort -z | xargs -0 sha256sum'
# its settings, each value as a hash: "<setting> <hash>"
envs() { echo "docker compose config --format json $1 | python3 -c 'import hashlib,json,sys
s=json.load(sys.stdin)[\"services\"][\"$1\"]
for k,v in sorted(s[\"environment\"].items())+[(\"image\",s[\"image\"])]: print(k,hashlib.sha256(str(v).encode()).hexdigest())'"; }
TREE='find . -type f ! -name MOVED-AWAY -print0 | LC_ALL=C sort -z | xargs -0 sha256sum'
RECORDS='cd plugins/SmpPolish && find . -maxdepth 1 -name "*.json" -printf "%f\n" | LC_ALL=C sort | xargs -r sha256sum'     # records, medal times, kills
STAMP="$(date +%Y%m%d-%H%M%S)"

online() {   # online M|S service...: names of the servers somebody is on
  # a sleeper says itself whether anybody waits for it; only while it is up there is somebody to ask
  "$1" "$SETTING"' for s in '"${*:2}"'; do case "$s" in plots|brawl) case "$(head -c 200 "$d/$s-run/state" 2>/dev/null)" in
    "running "*) ;; "starting "*"by itself"*) echo "$s: it is starting by itself, a minute please"; continue ;; *"staying awake needs"*) echo "$s ?"; continue ;; "stopping "*) echo "$s: it is stopping for its backup, a minute please"; continue ;;
    "starting "*|"full "*) echo "$s: somebody waits for it to start"; continue ;; "backup "*) echo "$s: it is packing its backup, a minute please"; continue ;; *) echo "$s ?"; continue ;; esac ;; esac
    '"l=\"\$(docker compose exec -T \$s rcon-cli list 2>/dev/null </dev/null || true)\"; case \"\$l\" in *'There are 0 of'*) ;; *'There are '*) echo \"\$s: \$l\" ;; *) echo \"\$s ?\" ;; esac; done"
}
nobody() {   # nobody <server>...: on none of these, each asked where it runs
  local who="" x
  for x in "$@"; do
    if has "$gone" "$x"; then [[ $dead == 1 ]] || who+="$(online S "$x")"$'\n'; else who+="$(online M "$x")"$'\n'; fi
  done
  # a server that doesn't answer has nobody on it, except the smp: that one must answer
  grep -q '^smp ?' <<<"$who" && die "the smp doesn't answer, so nobody knows who is online"
  who="$(grep -v ' ?$' <<<"$who" | sed '/^$/d' || true)"
  if [[ -n "$who" ]]; then
    if [[ $go == 1 ]]; then die "somebody is online: $who"; fi
    echo "   somebody is online right now, --go would stop here: $who"
  else echo "   nobody is online${quiet:+ on $s (who plays elsewhere stays: nothing else is touched)}"; fi
}
same() {   # same <label> <list from main> <list from second>: both lists equal, or which lines differ (names only)
  [[ -n "$2" && -n "$3" ]] || die "$1: nothing to compare"
  [[ "$2" == "$3" ]] && { echo "   $1: equal on both"; return 0; }
  echo "   $1: NOT equal:"; diff <(echo "$2") <(echo "$3") | sed -n 's/^[<>] //p' | sed -E 's/\b[0-9a-f]{64}\b *//' | sort -u | sed 's/^/      /'
  return 1
}
healthy() {   # healthy M|S <server>: it is up there and answers (a sleeper: its bell does, and nobody woke it)
  local t=$SECONDS
  while (( SECONDS - t < 600 )); do
    if sleeper "$2"; then
      if "$1" "docker compose exec -T $2 python3 -I /plots/bell.py state $BELL_PORT" 2>/dev/null; then echo "   $2 is there (after $((SECONDS - t)) s)"; return 0; fi
    elif "$1" 'id="$(docker compose ps -q '"$2"')"; [ -n "$id" ] && [ "$(docker inspect -f "{{.State.Health.Status}}" "$id")" = healthy ] && docker compose exec -T '"$2"' rcon-cli list | grep -q "players online"' 2>/dev/null; then
      echo "   $2 is up (after $((SECONDS - t)) s)"; return 0
    fi
    sleep 3
  done
  return 1
}
BELL_PORT=8099               # plots/run.sh
STOP='docker compose stop X && [ "$(docker inspect -f "{{.State.ExitCode}}" "$(docker compose ps -aq X)")" = 0 ]'
THREE='docker compose up -d --no-deps velocity gateway bot'      # they talk to these servers: they get (or lose) the shared network
recreate() { M "$THREE"; }
reached() {   # reached M|S <server>: every pair of names that matters, asked from inside the containers
  local i x="$2" ask
  ask='docker compose exec -T gateway python -c "import asyncio,sys; from smpgate.plots import answers, reaches; sys.exit(0 if reaches(\"'"$x"'\") and asyncio.run(answers(\"smp\", 25565, 5)) else 3)"'
  for ((i = 0; i < 60; i++)); do M "$ask" 2>/dev/null && break; sleep 2; done      # (they may just have been recreated)
  M "$ask" || die "the gateway doesn't reach $x and smp"
  M 'for n in '"$x"' smp limbo museum; do docker compose exec -T velocity getent hosts $n >/dev/null || { echo "velocity does not know $n"; exit 1; }; done' || die "velocity doesn't know a name"
  M "docker compose exec -T bot getent hosts $x >/dev/null" || die "the bot doesn't know $x"
  "$1" 'for n in gateway bot; do docker compose exec -T '"$x"' getent hosts $n >/dev/null || { echo "it does not know $n"; exit 1; }; done' || die "$x doesn't know a name"
  echo "   gateway, velocity, bot and $x find each other"
}
settle() { echo "./ops.sh setenv COMPOSE_FILE '$(layers "$1")' && ./ops.sh setenv RACE_SSH '$2'"; }      # settle "<servers that are away>" <key name>
# what a plain 'up -d' starts there; and an empty RCON_PASSWORD (the smp's, which has no business there), or compose warns about it every time
profiles() { echo "./ops.sh setenv COMPOSE_PROFILES '${1// /,}' && { grep -q '^RCON_PASSWORD=' .env || ./ops.sh setenv RCON_PASSWORD ''; }"; }

undo=""
trap 'rc=$?; if [[ $rc != 0 && $go == 1 && -n "$undo" ]]; then printf "\nIT STOPPED HALFWAY. To undo:\n%s\n" "$undo" >&2; fi' EXIT

[[ $go == 1 ]] && say "$way, for real" || say "$way: only looking (--go does it)"
say "looking"
M 'test -f plots/away.compose.yml -a -f race/run.sh && docker compose version >/dev/null' || die "the main computer doesn't answer or has no release with plots/away.compose.yml"
here="$(M "$SETTING"' v RACE_SSH')" cf="$(M "$SETTING"' v COMPOSE_FILE')" gone=""
for x in "${SERVERS[@]}"; do if [[ ":$cf:" == *":$x/away.compose.yml:"* ]]; then gone+=" $x"; fi; done
gone="${gone# }"
[[ -z "$cf" || "$cf" == "$(layers "$gone")" ]] || die "COMPOSE_FILE on the main computer has something this script doesn't know: $cf"
[[ -z "$gone" || -n "$here" ]] || die "$gone should be away, but RACE_SSH is empty: .env on the main computer"
echo "   on the second computer now: ${gone:-none}"
if [[ $dead == 0 ]]; then
  S 'test -f compose.second.yml -a -f race/run.sh && docker compose version >/dev/null' || die "the second computer doesn't answer or has no release with compose.second.yml"
  [[ "$(S "$SETTING"' v COMPOSE_FILE')" == compose.second.yml ]] || die "the second computer's .env needs COMPOSE_FILE=compose.second.yml"
  sdata="$(S "$SETTING"' cd "$d" && pwd')" || die "the second computer has no data folder yet (SMP_DATA_DIR)"
  [[ "$way" == sync ]] || S 'test -f plots/away.compose.yml' || die "the second computer has an older release: tools/race-move.sh sync first"
fi
mdata="$(M "$SETTING"' cd "$d" && pwd')"
ALL=(smp museum kitpvp fps race plots brawl)

worldedit() {   # the one jar of the plots that isn't in the image, the repo or their folder; run.sh checks it against its pinned hash
  local jar sum
  jar="$(M "cd '$mdata' && ls plots-jars/*.jar | tail -1")"; sum="$(M "sha256sum < '$mdata/$jar'")"
  bring() {
    # shellcheck disable=SC2029
    ssh "${opts[@]}" "$main" "cat '$mdata/$jar'" </dev/null | ssh "${opts[@]}" "$second" "mkdir -p '$sdata/plots-jars' && cat > '$sdata/$jar.new' && [ \"\$(sha256sum < '$sdata/$jar.new')\" = '$sum' ] && mv '$sdata/$jar.new' '$sdata/$jar'"
  }
  [[ "$sum" == "$(S "cat '$sdata/$jar' 2>/dev/null | sha256sum")" ]] || act "copy the plots' WorldEdit jar" bring
}

# ------------------------------------------------------------------ awake
if [[ "$way" == awake ]]; then
  quiet=1 key="${s^^}_AWAKE" value=0; if [[ "$onoff" == on ]]; then value=1; fi
  side=M; if has "$gone" "$s"; then side=S; fi
  for x in M S; do "$x" "grep -q SLEEPER_AWAKE plots/run.sh" || die "an older release on one of the two: sync first"; done
  nobody "$s"
  # in both .env files: a server that moves later stays what it is, and the two are compared at every sync
  act "$key=$value in .env on the main computer" M "./ops.sh setenv $key $value"
  act "$key=$value in .env on the second computer" S "./ops.sh setenv $key $value"
  act "recreate $s where it runs" "$side" "docker compose up -d --no-deps $s"
  if [[ $go == 1 ]]; then healthy "$side" "$s" || die "$s didn't come up: docker compose logs $s"; "$side" "$SETTING"' cat "$d/'"$s"'-run/state"'; fi
  exit 0
fi

# ------------------------------------------------------------------ sync
if [[ "$way" == sync ]]; then
  want="$(M 'git rev-parse HEAD')"; have="$(S 'git rev-parse HEAD')"
  [[ -z "$(S 'git status --porcelain --untracked-files=no')" ]] || die "the second computer's repo has changes of its own"
  if [[ "$(S "$SETTING"' v COMPOSE_PROFILES')" != "${gone// /,}" ]] || ! S "grep -q '^RCON_PASSWORD=' .env"; then act "tell its .env what runs there (${gone:-nothing})" S "$(profiles "$gone")"; fi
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
  if has "$gone" plots; then worldedit; fi
  if [[ $go == 1 ]]; then same "files" "$(M "$FILES")" "$(S "$FILES")" || die "still different"; fi
  for x in $gone; do
    same "settings of $x" "$(M "COMPOSE_FILE=docker-compose.yml $(envs "$x")")" "$(S "$(envs "$x")")" || die "the .env on the second computer needs the same values (by hand)"
  done
  if [[ $restart == 1 && -n "$gone" ]]; then
    for x in $gone; do      # one after the other, each only when nobody is on it
      who="$(online S "$x" | grep -v ' ?$' || true)"
      if [[ -n "$who" && $go == 1 ]]; then die "somebody is on it, not restarted: $who"; fi
      act "restart $x" S "docker compose up -d --force-recreate --no-deps $x"
      if [[ $go == 1 ]]; then healthy S "$x" || die "$x didn't come up: docker compose logs $x"; fi
    done
  elif [[ -n "$gone" ]]; then echo "   they still run the old version until they are restarted (--restart)"; fi
  exit 0
fi

copy() {   # copy <from: main|second> <its folder> <to: main|second> <its folder>: a server's whole folder, then every file compared
  local a="$1" ad="$2" b="$3" bd="$4" x y
  ssh "${opts[@]}" "$b" "mkdir '$bd/$s.incoming'" </dev/null
  ssh "${opts[@]}" "$a" "tar -C '$ad/$s' --exclude=./MOVED-AWAY -cf - ." </dev/null | ssh "${opts[@]}" "$b" "tar -C '$bd/$s.incoming' -xpf -"
  x="$(ssh "${opts[@]}" "$a" "cd '$ad/$s' && $TREE" </dev/null)"; y="$(ssh "${opts[@]}" "$b" "cd '$bd/$s.incoming' && $TREE" </dev/null)"
  same "$(wc -l <<<"$x") files" "$x" "$y" || die "the copy isn't the same"
  ssh "${opts[@]}" "$b" "cd '$bd/$s.incoming' && $RECORDS" </dev/null | cut -c1-16,65- | sed 's/^/      /'
  ssh "${opts[@]}" "$b" "cd '$bd' && if [ -e $s ]; then mv $s $s.before-$STAMP; fi && mv $s.incoming $s" </dev/null
}
records() { ssh "${opts[@]}" "$1" "cd '$2/$s' && $RECORDS" </dev/null; }
mark() { ssh "${opts[@]}" "$1" "echo '$STAMP $3' > '$2/$s/MOVED-AWAY'" </dev/null; }

# ------------------------------------------------------------------ there
if [[ "$way" == there ]]; then
  has "$gone" "$s" && die "$s is on the second computer already"
  key="${key:-$here}"
  [[ "$key" =~ ^[A-Za-z0-9_.@-]+$ ]] || die "--key-name <the second computer's ssh name on the main one> is missing"
  quiet="${gone:+1}" three=""; [[ -n "$quiet" ]] || three=" && $THREE"
  then_gone="$(with "$gone" "$s")"
  M "ssh -o BatchMode=yes -o ConnectTimeout=8 '$key' status </dev/null" | grep -q "\"$s\": {\"moved_away" || die "the main computer can't ask the second one how it is (ssh $key status): the key, race/SECOND-COMPUTER.md"
  echo "   the main computer's key works"
  link="$(M "$SETTING"' v SMP_LINK')"; link="${link:-smp-link}"
  M "docker network inspect '$link' >/dev/null" || die "the main computer has no network $link"
  ok=1
  same "files" "$(M "$FILES")" "$(S "$FILES")" || ok=0
  same "settings" "$(M "$(envs "$s")")" "$(S "$(envs "$s")")" || ok=0
  using="$(S "ids=\"\$(docker ps -q)\"; [ -z \"\$ids\" ] || docker inspect -f '{{.Name}} {{range .Mounts}}{{.Source}} {{end}}' \$ids | grep -F '$sdata/$s ' | cut -d' ' -f1 || true")"
  if [[ -n "$using" ]]; then echo "   a container on the second computer uses $sdata/$s already: $using (stop it first)"; ok=0; fi
  for side in M S; do
    twin="$($side "docker ps -q | xargs -r docker inspect -f '{{with index .NetworkSettings.Networks \"$link\"}}{{range .Aliases}} {{.}} {{end}}{{end}}|{{.Name}}' | sed -n 's/^.* $s .*|//p'")"
    if [[ -n "$twin" ]]; then echo "   another container answers to the name $s on $link: $twin"; ok=0; fi
  done
  need="$(M "du -sm '$mdata/$s' | cut -f1")" free="$(S "df -Pm '$sdata' | tail -1 | awk '{print \$4}'")"
  (( free > need * 3 )) || die "too little room on the second computer"
  echo "   $need MB to copy, $free MB free there"
  [[ $ok == 1 ]] || { [[ $go == 0 ]] || die "see above"; echo "   --go would stop here"; }
  if [[ -n "$quiet" ]]; then nobody "$s"; else nobody "${ALL[@]}"; fi
  act "get the images on the second computer" S "docker compose pull -q $(parts "$s")"
  if [[ "$s" == plots ]]; then worldedit; fi

  undo="  ssh $main: cd $mdir && rm -f '$mdata/$s/MOVED-AWAY' && docker compose up -d $s"
  t0=$SECONDS
  act "stop $s on the main computer" M "${STOP//X/$s}"
  act "copy its folder and compare every file" copy "$main" "$mdata" "$second" "$sdata"
  act "mark the old folder: no server starts on it" mark "$main" "$mdata" "to the second computer"
  if [[ $go == 1 ]]; then before="$(records "$main" "$mdata")"; fi
  undo="  ssh $second: cd $sdir && docker compose rm -sf $(parts "$s") && ./ops.sh setenv COMPOSE_PROFILES '${gone// /,}'
$undo"
  act "start $s on the second computer" S "$SETTING"' mkdir -p "$b-'"$s"'" "$d/'"$s"'-run" && '"$(profiles "$then_gone") && docker compose up -d $(parts "$s")"
  if [[ $go == 1 ]]; then healthy S "$s" || die "$s didn't come up there"; fi
  undo="  tools/race-move.sh back $s $main $second --go     (or by hand, without what happened there since:)
  ssh $second: cd $sdir && docker compose rm -sf $(parts "$s") && ./ops.sh setenv COMPOSE_PROFILES '${gone// /,}'
  ssh $main: cd $mdir && $(settle "$gone" "$here") && rm -f '$mdata/$s/MOVED-AWAY' && docker compose up -d $s$three"
  act "take the old container away, tell .env" M "docker compose rm -sf $s && $(settle "$then_gone" "$key")"
  if [[ -z "$quiet" ]]; then act "recreate velocity, gateway and bot (the smp keeps running)" recreate; fi
  if [[ $go == 1 ]]; then
    say "checking"; reached S "$s"
    after="$(records "$second" "$sdata")"
    if [[ -z "$before$after" ]]; then echo "   no records or stats files yet"
    else same "records" "$before" "$after" || echo "   (the server wrote them again at its start: compare with the log)"; fi
    say "done: $s was away for $((SECONDS - t0)) s. It runs on the second computer."
    echo "   its old folder: $mdata/$s (marked MOVED-AWAY, untouched)"
    echo "   next: ./ops.sh watchdog-show on the main computer. Undo:"; echo "  tools/race-move.sh back $s $main $second --go"
  fi
  exit 0
fi

# ------------------------------------------------------------------ back
list="$s"
if [[ $dead == 1 ]]; then list="$gone"; fi          # all at once: one left over would meet its twin when that computer wakes up after all
[[ -n "$list" ]] && { [[ $dead == 1 ]] || has "$gone" "$s"; } || die "$s runs on the main computer already"
still=""; if [[ $dead == 0 ]]; then still="$(without "$gone" "$s")"; fi
quiet="${still:+1}" three=""; [[ -n "$quiet" ]] || three=" && $THREE"
declare -A copyfile=()
if [[ $dead == 1 ]]; then
  if ssh "${opts[@]}" "$second" true 2>/dev/null </dev/null; then die "the second computer answers: leave --second-is-dead away"; fi
  for s in $list; do
    copyfile[$s]="$(M "$SETTING"' ls -t "$b"-'"$s/$s"'-*.t*gz 2>/dev/null | head -1')"
    if M "[ -f '$mdata/$s/MOVED-AWAY' ] && { [ -z '${copyfile[$s]}' ] || [ '$mdata/$s/MOVED-AWAY' -nt '${copyfile[$s]}' ]; }"; then
      copyfile[$s]=""; echo "   $s: no backup came over since it moved, so its folder from that day counts"; continue
    fi
    [[ -n "${copyfile[$s]}" ]] || die "no copy of the backup of $s on the main computer; its folder from before the move is $mdata/$s (remove MOVED-AWAY, see race/SECOND-COMPUTER.md)"
    M "python3 tools/race_backup.py check '${copyfile[$s]}' && ls -l '${copyfile[$s]}'" || die "that backup is damaged"
  done
fi
if [[ -n "$quiet" ]]; then nobody "$s"; else nobody "${ALL[@]}"; fi
undo=""
if [[ $dead == 0 ]]; then undo="  ssh $second: cd $sdir && rm -f '$sdata/$s/MOVED-AWAY' && ./ops.sh setenv COMPOSE_PROFILES '${gone// /,}' && docker compose up -d $(parts "$s")     ($s stays there)"; fi
t0=$SECONDS
unpack() {   # backups leave out the jars and libraries: from the folder that stayed here
  M "set -e; mkdir '$mdata/$s.incoming'; tar -C '$mdata/$s.incoming' -xzf '${copyfile[$s]}'
     cd '$mdata/$s'; for d in cache libraries versions brawl-map; do [ ! -d \$d ] || cp -a \$d '$mdata/$s.incoming/'; done; find . -name '*.jar' -exec cp -n --parents {} '$mdata/$s.incoming/' \;
     cd '$mdata' && mv $s $s.before-$STAMP && mv $s.incoming $s"
}
last_backup() {      # packed when it fell asleep, perhaps not fetched yet; what is here already stays
  local sb mb f; sb="$(S "$SETTING"' cd "$b-'"$s"'" && pwd')"; mb="$(M "$SETTING"' mkdir -p "$b-'"$s"'" && cd "$b-'"$s"'" && pwd')"
  f="$(S "cd '$sb' && ls -t | grep '^$s-.*gz\$' | head -1")"
  [[ -n "$f" ]] || { echo "   none was packed there"; return 0; }
  # shellcheck disable=SC2029
  ssh "${opts[@]}" "$second" "tar -C '$sb' -cf - '$f'" </dev/null | ssh "${opts[@]}" "$main" "tar -C '$mb' -xpf - --skip-old-files"
}
for s in $list; do
  if [[ $dead == 1 && -z "${copyfile[$s]}" ]]; then act "take the folder of $s that stayed" M "rm '$mdata/$s/MOVED-AWAY'"; continue; fi
  if [[ $dead == 1 ]]; then act "unpack ${copyfile[$s]}, keep the folder that is there" unpack; continue; fi
  act "stop $s on the second computer" S "${STOP//X/$s}"
  act "copy its folder and compare every file" copy "$second" "$sdata" "$main" "$mdata"
  act "mark the folder there: no server starts on it" mark "$second" "$sdata" "to the main computer"
  if sleeper "$s"; then act "bring its newest backup along" last_backup; fi
  act "take its containers there away" S "docker compose rm -sf $(parts "$s") && $(profiles "$still")"
done
undo="  ssh $main: cd $mdir && docker compose stop $list; then, for the second computer as before:
  ssh $main: cd $mdir && docker compose rm -sf $list; $(settle "$gone" "$here")$three
$undo"
act "tell .env, start $list here" M "$SETTING"' mkdir -p "$d/plots-run" "$d/brawl-run" "$b-brawl"; '"$(settle "$still" "${still:+$here}") && docker compose up -d $list"
if [[ $go == 1 ]]; then for s in $list; do healthy M "$s" || die "$s didn't come up here"; done; fi
if [[ -z "$quiet" ]]; then act "recreate velocity, gateway and bot" recreate; fi
if [[ $go == 1 ]]; then
  say "checking"; for s in $list; do reached M "$s"; done
  say "done: $list away for $((SECONDS - t0)) s. Now on the main computer."
  for s in $list; do if [[ $dead == 0 || -n "${copyfile[$s]}" ]]; then echo "   what lay in its place: $mdata/$s.before-$STAMP"; fi; done
  if [[ $dead == 1 ]]; then
    echo "   the second computer, when it is back: 'docker compose --profile \"*\" down' there. Until then its servers may start, but nothing here talks to them any more."
  else echo "   the other copy: $sdata/$s on the second computer (marked MOVED-AWAY)"; fi
fi
