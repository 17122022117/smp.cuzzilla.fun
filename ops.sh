#!/usr/bin/env bash
# SMP operations helper. Run from the repo root on the homelab (except push-client, run on the build PC).
set -euo pipefail
cd "$(dirname "$0")"

die() { echo "error: $*" >&2; exit 1; }
rcon() { docker compose exec -T smp rcon-cli "$@"; }
rand() { python3 -c 'import secrets;print(secrets.token_urlsafe(48))'; }
# where the world + backups live (.env: SMP_DATA_DIR / SMP_BACKUP_DIR; default inside the repo)
envval() { [[ -f .env ]] && sed -n "s/^$1=//p" .env | tail -1; }
paths() { DATA="$(envval SMP_DATA_DIR)"; DATA="${DATA:-./data}"; BACKUPS="$(envval SMP_BACKUP_DIR)"; BACKUPS="${BACKUPS:-./backups}"; }
paths

cmd_init() {
  mkdir -p secrets
  if [[ ! -s secrets/forwarding.secret ]]; then
    umask 077; rand | tr -d '\n' > secrets/forwarding.secret
    echo "created secrets/forwarding.secret"
  fi
  # Containers run as other UIDs and must read the secret.
  chmod 644 secrets/forwarding.secret
  if [[ ! -f .env ]]; then
    cp .env.example .env
    sed -i "s|^SESSION_SECRET=.*|SESSION_SECRET=$(rand)|; s|^RCON_PASSWORD=.*|RCON_PASSWORD=$(rand)|" .env
    chmod 600 .env
    echo "created .env: fill in PUBLIC_URL and the DISCORD_* / GUILD_ID values"
  fi
  paths
  mkdir -p "$DATA/smp" "$DATA/velocity" "$BACKUPS"
}

# Hide non-vanilla commands from regular players (Paper sends only permitted commands to the client).
cmd_perms() {
  local nodes=(
    bukkit.command.version bukkit.command.plugins bukkit.command.reload bukkit.command.timings
    bukkit.command.tps bukkit.command.paper bukkit.command.paper.callback paper.command.callback
    bukkit.command.mspt bukkit.command.restart bukkit.command.spark spark
    luckperms.* chunky.* tab.* placeholderapi.* smppolish.admin
  )
  for n in "${nodes[@]}"; do rcon "lp group default permission set $n false"; done
  rcon "lp group default permission set bukkit.command.help true"
  echo "done. Audit: join as a non-op, type '/' and Tab. Anything non-vanilla -> add its node here and re-run."
}

# Type the Discord secrets straight into .env (hidden input; never through chat, git or shell history).
cmd_secrets() {
  [[ -f .env ]] || die ".env missing: run ./ops.sh init first"
  local key val
  for key in DISCORD_CLIENT_SECRET DISCORD_BOT_TOKEN; do
    read -rsp "$key (hidden, Enter keeps the current value): " val; echo
    [[ -z "$val" ]] && continue
    KEY="$key" VAL="$val" python3 - <<'PY'
import os, re
key, val = os.environ["KEY"], os.environ["VAL"].strip()
lines = open(".env").read().splitlines()
out = [f"{key}={val}" if re.match(rf"^{key}=", l) else l for l in lines]
if not any(re.match(rf"^{key}=", l) for l in lines):
    out.append(f"{key}={val}")
open(".env", "w").write("\n".join(out) + "\n")
PY
    echo "  $key saved"
  done
  chmod 600 .env
}

# Build the smp-polish plugin in a throwaway JDK container (no Java needed on the homelab) into smp/plugins/.
cmd_build_polish() {
  docker run --rm -u "$(id -u):$(id -g)" -v "$PWD/smp/polish:/src" -w /src -e GRADLE_USER_HOME=/src/.gradle \
    eclipse-temurin:25-jdk ./gradlew -q test jar
  cp smp/polish/build/libs/smp-polish.jar smp/plugins/smp-polish.jar
  [[ -f smp/private/polish.yml ]] || echo "note: smp/private/polish.yml missing (copy it from the build PC; public defaults are used meanwhile)"
  echo "built smp/plugins/smp-polish.jar. Restart the smp to load it: docker compose restart smp"
}

cmd_pregen() {
  local radius="${1:-5000}"
  rcon "chunky world world" "chunky center 0 0" "chunky radius $radius" "chunky start"
  echo "pre-generation started (radius $radius). Progress: ./ops.sh console -> 'chunky progress'"
}

cmd_players() { docker compose exec gateway python -m smpgate.cli "$@"; }

cmd_backup() { docker compose exec backup backup now; ls -lh "$BACKUPS" | tail -5; }

cmd_logs() { docker compose logs -f --tail=100 "${@:-gateway velocity smp limbo}"; }

cmd_console() { docker compose exec smp rcon-cli; }

cmd_wipe() {
  read -rp "Delete the world and all player data (backups are kept)? Type 'wipe': " ok
  [[ "$ok" == "wipe" ]] || die "aborted"
  docker compose stop smp
  rm -rf "$DATA/smp/world" "$DATA/smp/world_nether" "$DATA/smp/world_the_end" "$DATA/smp/dimensions"
  echo "world deleted; 'docker compose up -d' creates a fresh one"
}

# On the BUILD PC: upload a staged webcraft site to the homelab web root.
#   ./ops.sh push-client <path/to/webcraft/site> <user@homelab> [/var/www/mc/game]
cmd_push_client() {
  local site="${1:?site dir}" target="${2:?user@host}" dest="${3:-/var/www/mc/game}"
  [[ -f "$site/index.html" ]] || die "$site has no index.html (did the build/stage step run?)"
  [[ -f "$site/wasm-profiles.json" ]] || \
    echo '{"profiles":[{"id":"vanilla","name":"vanilla","clientWasm":"wasm-gc/classes263.wasm"}]}' > "$site/wasm-profiles.json"
  rsync -av --delete --info=progress2 "$site/" "$target:$dest/"
}

usage() {
  cat <<'EOF'
./ops.sh init                     create secrets/ and .env (first time)
./ops.sh secrets                  type the Discord client secret + bot token into .env (hidden)
./ops.sh build-polish             build the smp-polish plugin into smp/plugins/ (needs Docker only)
./ops.sh perms                    hide non-vanilla commands (run once the smp is up)
./ops.sh pregen [radius]          pre-generate the overworld with Chunky (default 5000)
./ops.sh players <list|rename|ban|unban|forget> ...   gateway player admin
./ops.sh backup                   take a backup now
./ops.sh logs [service...]        follow logs
./ops.sh console                  RCON console on the smp
./ops.sh wipe                     delete the world (asks first)
./ops.sh push-client <site> <user@host> [dest]        (build PC) upload webcraft build
EOF
}

case "${1:-}" in
  init|perms|pregen|players|backup|logs|console|wipe) c="$1"; shift; "cmd_$c" "$@" ;;
  build-polish) shift; cmd_build_polish "$@" ;;
  secrets) shift; cmd_secrets "$@" ;;
  push-client) shift; cmd_push_client "$@" ;;
  *) usage ;;
esac
