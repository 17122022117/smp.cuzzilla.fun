#!/usr/bin/env bash
# SMP operations helper. Run from the repo root on the homelab (except push-client, run on the build PC).
set -euo pipefail
cd "$(dirname "$0")"

die() { echo "error: $*" >&2; exit 1; }
rcon() { local c; for c in "$@"; do docker compose exec -T smp rcon-cli "$c"; done; }  # one command per arg
rand() { python3 -c 'import secrets;print(secrets.token_urlsafe(48))'; }
# where the world + backups live (.env: SMP_DATA_DIR / SMP_BACKUP_DIR; default inside the repo)
# values may be quoted in .env (compose accepts KEY="x"): the quotes are not part of the value
envval() { [[ -f .env ]] || return 0; local v; v="$(sed -n "s/^$1=//p" .env | tail -1)"
  if [[ "$v" =~ ^\"(.*)\"$ || "$v" =~ ^\'(.*)\'$ ]]; then v="${BASH_REMATCH[1]}"; fi; printf '%s\n' "$v"; }
paths() { DATA="$(envval SMP_DATA_DIR)"; DATA="${DATA:-./data}"; BACKUPS="$(envval SMP_BACKUP_DIR)"; BACKUPS="${BACKUPS:-./backups}"; }
paths
# Racing, the shooter and KitPvP can each run on a second computer (race/SECOND-COMPUTER.md): a server is away while its
# <server>/away.compose.yml is in .env's COMPOSE_FILE. RACE_SSH = that computer's ssh name here (the name is from when only racing could
# move). That key may do exactly what tools/race_gate.py lists, nothing else.
CAN_MOVE=(race fps kitpvp)
away() { [[ ":$(envval COMPOSE_FILE):" == *":$1/away.compose.yml:"* ]]; }
all_away() { local s; for s in "${CAN_MOVE[@]}"; do if away "$s"; then echo "$s"; fi; done; }
second() { ssh -o BatchMode=yes -o ConnectTimeout=8 "$(envval RACE_SSH)" "$@" </dev/null; }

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
    chmod 600 .env
    local k
    for k in SESSION_SECRET RCON_PASSWORD; do setenv "$k" "$(rand)"; done
    cmd_secrets >/dev/null
    echo "created .env: fill in PUBLIC_URL and the DISCORD_* / GUILD_ID values"
  fi
  paths
  mkdir -p "$DATA/smp" "$DATA/velocity" "$BACKUPS"
}

# "Done (" in a service's recent log? (no `| grep -q`: under pipefail its early exit makes the pipeline fail)
logs_have() { local out; out="$(docker compose logs --since "$2" "$1" 2>/dev/null || true)"; [[ "$out" == *"$3"* ]]; }

# Hide non-vanilla commands from regular players (Paper sends only permitted commands to the client).
cmd_perms() {
  local nodes=(
    bukkit.command.version bukkit.command.plugins bukkit.command.reload bukkit.command.timings
    bukkit.command.tps bukkit.command.paper bukkit.command.paper.callback paper.command.callback
    bukkit.command.mspt bukkit.command.restart bukkit.command.spark spark
    luckperms.* chunky.* tab.* placeholderapi.* squaremap.* smppolish.admin
  )
  for n in "${nodes[@]}"; do rcon "lp group default permission set $n false"; done
  rcon "lp group default permission set bukkit.command.help true"
  echo "done. Audit: join as a non-op, type '/' and Tab. Anything non-vanilla -> add its node here and re-run."
}

# Pre-season test phase vs the real season. Rewrites the world/mode keys in .env and recreates the smp container.
#   test:   flat creative world "testworld" (hard like the season, no structures, no real Nether (smp-polish gives the plot a
#           small test nether), day+night, animals but no monsters, small border)
#   season: survival world "world" (hard difficulty). Generate it fresh: ./ops.sh wipe first if one exists.
setenv() { KEY="$1" VAL="$2" python3 - <<'PY'
import os, re, sys
key, val = os.environ["KEY"], os.environ["VAL"]
if not re.fullmatch(r"[A-Z0-9_]+", key) or "\n" in val or "\r" in val:
    sys.exit("setenv: bad key or a newline in the value")
s = open(".env").read()
s = re.sub(rf"(?m)^{key}=.*$", lambda m: f"{key}={val}", s) if re.search(rf"(?m)^{key}=", s) else s + f"{key}={val}\n"
# atomic: a full disk or a kill mid-write must never leave a half .env (every secret lives there)
fd = os.open(".env.tmp", os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
with os.fdopen(fd, "w") as f:
    f.write(s)
    f.flush()
    os.fsync(f.fileno())
os.replace(".env.tmp", ".env")
PY
}
# Seed protection (DECISIONS: seed protection): a secret world seed + secret structure salts, private .env only.
# Fills only the empty ones (so it's safe to re-run). They shape terrain/structures only when chunks are first
# generated: set them BEFORE the season world exists (./ops.sh wipe if it was generated without them).
SEED_SALTS="VILLAGE DESERT IGLOO JUNGLE SWAMP MONUMENT SHIPWRECK OCEAN OUTPOST ENDCITY NETHER MANSION FOSSIL PORTAL ANCIENTCITY TRAILRUINS TRIALCHAMBERS ABANDONEDCAMP BURIEDTREASURE SLIME"
cmd_seeds() {
  local k n=0 rotate=""
  [[ "${1:-}" == "--rotate" ]] && rotate=1
  if [[ -n "$rotate" ]]; then   # new structure salts (the world seed stays); spigot.yml is re-synced on the next start
    for k in $SEED_SALTS; do setenv "CFG_SEED_$k" ""; done
    [[ -f smp/config/spigot.yml ]] && touch smp/config/spigot.yml
    echo "secret seeds: structure salts cleared for rotation"
  fi
  if [[ -z "$(envval SMP_SEED)" ]]; then
    setenv SMP_SEED "$(python3 -c 'import secrets;print(secrets.randbits(64) - 2**63)')"; n=$((n+1))
  fi
  for k in $SEED_SALTS; do
    if [[ -z "$(envval "CFG_SEED_$k")" ]]; then
      setenv "CFG_SEED_$k" "$(python3 -c 'import secrets;print(secrets.randbelow(2**31 - 1) + 1)')"; n=$((n+1))
    fi
  done
  echo "secret seeds: $n new value(s) written to .env (never commit/share them)"
  if [[ -f "$DATA/smp/world/level.dat" ]]; then
    echo "NOTE: a season world already exists ($DATA/smp/world). Chunks generated before now keep the old"
    echo "      structures/seed. If nobody has played it yet: ./ops.sh wipe, then ./ops.sh phase season."
  fi
}
seeds_set() {
  local k
  [[ -n "$(envval SMP_SEED)" ]] || return 1
  for k in $SEED_SALTS; do [[ -n "$(envval "CFG_SEED_$k")" ]] || return 1; done
}

# Web map per phase (squaremap names worlds by dimension key: test plot and season world are both minecraft:overworld):
# the test plot is never mapped, the season world is. Edits the live config (Paper/squaremap rewrite it, so a source
# change alone doesn't stick), reloads squaremap; going to the season also drops the test plot's old tiles.
map_phase() {
  local on="$1" cfg="$DATA/smp/plugins/squaremap/config.yml"
  [[ -f "$cfg" ]] || { echo "map: no live squaremap config yet (first start); skipped"; return 0; }
  CFG="$cfg" ON="$on" python3 - <<'PY'
import os, yaml
p, on = os.environ["CFG"], os.environ["ON"] == "true"
c = yaml.safe_load(open(p)) or {}
ws = c.setdefault("world-settings", {})
for k in ("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"):
    ws.setdefault(k, {}).setdefault("map", {})["enabled"] = on
for legacy in ("world", "world_nether", "world_the_end", "testworld", "testworld_nether", "testworld_the_end"):
    ws.pop(legacy, None)                      # level names mean nothing on 26.x; keep the file honest
open(p, "w").write(yaml.safe_dump(c, sort_keys=False))
print("map: " + ("season world mapped" if on else "test plot not mapped"))
PY
  if [[ "$on" == true ]]; then rm -rf "$DATA/smp/plugins/squaremap/web/tiles"/minecraft_*; fi
  rcon "squaremap reload" >/dev/null 2>&1 || true
}

# Apply the map setting for the current phase (after deploying a changed squaremap config, or any time).
cmd_map_sync() {
  if [[ "$(envval SMP_LEVEL)" == world ]]; then map_phase true; else map_phase false; fi
}

cmd_phase() {
  local phase="${1:-}"
  case "$phase" in
    test)
      setenv SMP_MUSEUM ""
      setenv SMP_LEVEL testworld; setenv SMP_LEVEL_TYPE minecraft:flat; setenv SMP_MODE creative
      setenv SMP_FORCE_GAMEMODE true; setenv SMP_DIFFICULTY hard; setenv SMP_GENERATE_STRUCTURES false
      setenv SMP_ALLOW_NETHER false
      # its own fixed, public seed: a test plot created later never shares the season's (the world map and waypoints
      # are kept per seed in the browser, so the two would merge)
      setenv SMP_TEST_SEED smp-test-plot ;;
    season)
      seeds_set || die "the season world needs its secret seeds first: ./ops.sh seeds"
      setenv SMP_MUSEUM ""; setenv SMP_TEST_SEED ""
      setenv SMP_LEVEL world; setenv SMP_LEVEL_TYPE minecraft:normal; setenv SMP_MODE survival
      setenv SMP_FORCE_GAMEMODE false; setenv SMP_DIFFICULTY hard; setenv SMP_GENERATE_STRUCTURES true
      setenv SMP_ALLOW_NETHER true ;;
    museum)
      # season over: the season world, read-only for everyone (smp-polish Museum); then ./ops.sh archive
      setenv SMP_MUSEUM on; setenv SMP_TEST_SEED ""; setenv SMP_LEVEL world; setenv SMP_LEVEL_TYPE minecraft:normal; setenv SMP_MODE adventure ;;
    *) die "usage: ./ops.sh phase test|season|museum" ;;
  esac
  docker compose up -d smp
  [[ -n "$(envval DISCORD_BRIDGE_CHANNEL_ID)" ]] && docker compose up -d bot  # status line follows the phase
  echo "waiting for the smp to start..."
  for _ in $(seq 1 60); do logs_have smp 3m "Done (" && break; sleep 5; done
  if [[ "$phase" == test ]]; then
    # the test plot: day and night (a thermal sight at night, sleeping, the light overlay's night marks; a bed skips it),
    # no weather/monsters/fire spread, 512x512 border (cheap for the CPU and the disk). Hard like
    # the season and TNT on (owner 12-22: everything testable there): /gamemode survival must feel like the season (frag
    # damage, hunger), and a lucky block's trap mobs + TNT must work. Players still can't get TNT or monsters (TestGuard).
    # Animals (owner 12-23): smp-polish sets spawn_mobs from test-guard.animals at startup, so it isn't set here.
    # 26.x gamerule names (snake_case; the old camelCase ones are gone).
    rcon "gamerule advance_time true" "time set noon" "gamerule advance_weather false" "weather clear" \
         "gamerule spawn_monsters false" "gamerule spawn_phantoms false" "gamerule spawn_patrols false" \
         "gamerule spawn_wandering_traders false" "gamerule mob_griefing false" \
         "gamerule fire_spread_radius_around_player 0" "gamerule tnt_explodes true" \
         "worldborder center 0 0" "worldborder set 512"
  fi
  # the season is hard (owner, 2026-12-05), the test plot too (12-22); difficulty also lives in the level data, so set
  # it on an existing world too
  [[ "$phase" == season || "$phase" == test ]] && rcon "difficulty hard"
  cmd_map_sync
  echo "phase: $phase"
}

# Discord setup: re-enter every Discord value (secrets hidden; never through chat, git or shell history),
# check them against Discord, then recreate the gateway so it picks them up.
ask() {  # ask KEY "label" req|opt [hidden]
  local key="$1" label="$2" kind="$3" hidden="${4:-}" cur shown val
  cur="$(envval "$key")"
  if [[ -n "$hidden" ]]; then shown="${cur:+set, hidden}"; else shown="$cur"; fi
  while true; do
    if [[ -n "$hidden" ]]; then read -rsp "  $label [${shown:-empty}]: " val; echo
    else read -rp "  $label [${shown:-empty}]: " val; fi
    val="$(printf '%s' "$val" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')"
    if [[ "$val" == "-" && "$kind" == opt ]]; then setenv "$key" ""; return; fi
    if [[ -n "$val" ]]; then setenv "$key" "$val"; return; fi
    [[ -n "$cur" || "$kind" == opt ]] && return
    echo "    required"
  done
}
discord_check() { python3 - <<'PY'
import base64, json, urllib.error, urllib.parse, urllib.request
env = {}
for line in open(".env"):
    if "=" in line and not line.lstrip().startswith("#"):
        k, v = line.rstrip("\n").split("=", 1); env[k.strip()] = v.strip()
API = "https://discord.com/api/v10"
UA = "DiscordBot (https://github.com/17122022117/smp.cuzzilla.fun, 1)"
cid, secret, token = env.get("DISCORD_CLIENT_ID", ""), env.get("DISCORD_CLIENT_SECRET", ""), env.get("DISCORD_BOT_TOKEN", "")
gid, role = env.get("GUILD_ID", ""), env.get("REQUIRED_ROLE_ID", "")
redirect = env.get("PUBLIC_URL", "").rstrip("/") + "/callback"
chan = env.get("DISCORD_BRIDGE_CHANNEL_ID", "")
# View Channel + Send Messages + Embed Links (the bot posts in the bridge channel)
invite = f"https://discord.com/oauth2/authorize?client_id={cid}&scope=bot&permissions=19456"
fails = 0
def call(path, auth, data=None):
    req = urllib.request.Request(API + path, data=data, headers={"Authorization": auth, "User-Agent": UA})
    if data: req.add_header("Content-Type", "application/x-www-form-urlencoded")
    try:
        with urllib.request.urlopen(req, timeout=15) as r: return r.status, json.load(r)
    except urllib.error.HTTPError as e:
        try: body = json.load(e)
        except Exception: body = {}
        return e.code, body
    except Exception as e:
        return 0, {"error": str(e)}
def ok(msg): print(f"  ✓ {msg}")
def bad(msg, hint):
    global fails; fails += 1; print(f"  ✗ {msg}\n      -> {hint}")
bot = f"Bot {token}"
print("\nChecking with Discord:")
st, me = call("/users/@me", bot)
bot_ok = st == 200
if bot_ok: ok(f"bot token works (bot: {me.get('username')})")
else: bad(f"bot token rejected (HTTP {st})", "Developer Portal -> your app -> Bot -> Reset Token, then run this again")
if st == 200:
    st, app = call("/oauth2/applications/@me", bot)
    if st == 200 and app.get("id") == cid: ok(f"token belongs to the app with client ID {cid}")
    elif st == 200: bad(f"token belongs to app {app.get('id')}, not client ID {cid}", "client ID and bot token must come from the same app")
    if st == 200:
        if redirect in (app.get("redirect_uris") or []): ok(f"redirect registered: {redirect}")
        else: bad(f"redirect not registered: {redirect}", "Developer Portal -> OAuth2 -> Redirects -> add it exactly, then Save")
        # bot/ reads #general for the chat bridge: GATEWAY_MESSAGE_CONTENT (1<<18) or _LIMITED (1<<19)
        if (app.get("flags") or 0) & (1 << 18 | 1 << 19): ok("Message Content intent is on (chat bridge)")
        else: bad("Message Content intent is off", "Developer Portal -> Bot -> Privileged Gateway Intents -> Message Content Intent -> Save")
basic = base64.b64encode(f"{cid}:{secret}".encode()).decode()
st, _ = call("/oauth2/token", f"Basic {basic}", urllib.parse.urlencode({"grant_type": "client_credentials", "scope": "identify"}).encode())
if st == 200: ok("client secret matches the client ID")
else: bad(f"client ID/secret rejected (HTTP {st})", "Developer Portal -> OAuth2 -> Reset Secret, copy Client ID + Secret again")
st, g = call(f"/guilds/{gid}", bot) if bot_ok else (0, {})
if not bot_ok: print("  - server check skipped (fix the bot token first)")
elif st == 200: ok(f"bot is in the server \"{g.get('name')}\" (GUILD_NAME on the login page: \"{env.get('GUILD_NAME', '')}\")")
else: bad(f"bot can't see server {gid} (HTTP {st})", f"wrong server ID, or the bot isn't in it yet. Invite: {invite}")
if role and st == 200:
    st, roles = call(f"/guilds/{gid}/roles", bot)
    if st == 200 and any(r.get("id") == role for r in roles): ok(f"required role exists: {next(r['name'] for r in roles if r['id'] == role)}")
    else: bad(f"role {role} not found in the server", "right-click the role (Developer Mode) -> Copy Role ID, or '-' to clear it")
if chan and bot_ok:
    st, c = call(f"/channels/{chan}", bot)
    if st == 200 and c.get("guild_id") == gid: ok(f"bot can see the bridge channel #{c.get('name')}")
    elif st == 200: bad(f"channel {chan} is in another server", "copy the channel ID from the right server")
    else: bad(f"bot can't see channel {chan} (HTTP {st})", f"the server owner must let the bot View + Send + Embed in that channel (or re-invite: {invite})")
elif not chan: print("  - no DISCORD_BRIDGE_CHANNEL_ID: the bot (chat bridge, transmissions) can't start")
print()
raise SystemExit(1 if fails else 0)
PY
}
cmd_discord() {
  [[ -f .env ]] || die ".env missing: run ./ops.sh init first"
  echo "Discord setup for $(envval PUBLIC_URL). Enter keeps the current value, '-' clears an optional one."
  ask DISCORD_CLIENT_ID     "Client ID (OAuth2 page)" req
  ask DISCORD_CLIENT_SECRET "Client secret (OAuth2 page)" req hidden
  ask DISCORD_BOT_TOKEN     "Bot token (Bot page)" req hidden
  ask GUILD_ID              "Server ID (right-click server -> Copy Server ID)" req
  ask GUILD_NAME            "Server name for the login page (optional)" opt
  ask REQUIRED_ROLE_ID      "Role ID needed to play (optional, empty = any member)" opt
  ask DISCORD_BRIDGE_CHANNEL_ID "Bot channel ID: chat bridge + transmissions (right-click channel -> Copy Channel ID)" opt
  ask DISCORD_OWNER_ID      "Your own user ID: lag/anti-nuisance notes by DM (right-click yourself -> Copy User ID) (optional)" opt
  cmd_secrets >/dev/null
  chmod 600 .env
  if ! discord_check; then
    read -rp "Some checks failed. Restart the gateway with these values anyway? [y/N] " ok
    [[ "$ok" == [yY]* ]] || { echo "saved to .env, gateway NOT restarted. Fix the above and run ./ops.sh discord again."; return 1; }
  fi
  docker compose up -d gateway
  local h=""
  for _ in $(seq 1 30); do
    h="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$(docker compose ps -q gateway)")"
    [[ "$h" == healthy ]] && break; sleep 2
  done
  echo "gateway: ${h:-unknown}. Log in at $(envval PUBLIC_URL)/  (logs: ./ops.sh logs gateway)"
  if [[ -n "$(envval DISCORD_BRIDGE_CHANNEL_ID)" ]]; then
    docker compose up -d --build bot
    echo "bot: (re)started (logs: ./ops.sh logs bot). If BOT_EVENT_SECRET was just created, also: docker compose up -d smp"
  fi
}

# Owner notes (season guard, lag watch) by Discord DM: ask for the owner's user ID only, then rebuild the bot.
cmd_owner() {
  [[ -f .env ]] || die ".env missing: run ./ops.sh init first"
  echo "Discord: Settings -> Advanced -> Developer Mode on, then right-click yourself -> Copy User ID."
  echo "Enter keeps the current value, '-' clears it (notes then only go to the server log)."
  while true; do
    ask DISCORD_OWNER_ID "Your Discord user ID" opt
    local v; v="$(envval DISCORD_OWNER_ID)"
    [[ -z "$v" || "$v" =~ ^[0-9]{15,21}$ ]] && break
    echo "    that's not a user ID (15-21 digits)"; setenv DISCORD_OWNER_ID ""
  done
  chmod 600 .env
  docker compose up -d --build bot
  if [[ -n "$v" ]]; then echo "bot rebuilt; owner notes go to user $v by DM (the bot must share a server with you)."
  else echo "bot rebuilt; owner notes off (server log only)."; fi
}

# Throwaway Paper (same jar as the smp, no network) on a work dir that already holds the world folder <level>: it starts
# once so Paper migrates the folder layout and level data, runs the given console commands (a "sleep N" entry waits),
# then stops and saves. Paper 26 has no --forceUpgrade: chunks convert when loaded (a forceload converts them for good).
throwaway_paper() {
  local work="$1" level="$2" name="smp-upgrade-$2" jar c; shift 2
  jar="$(ls "$DATA"/smp/paper-*.jar 2>/dev/null | sort -V | tail -1 || true)"; [[ -n "$jar" ]] || die "no paper jar in $DATA/smp"
  docker rm -f "$name" >/dev/null 2>&1 || true
  cp "$jar" "$work/paper.jar"
  for c in libraries cache versions; do [[ -d "$DATA/smp/$c" ]] && cp -a "$DATA/smp/$c" "$work/"; done
  echo "eula=true" > "$work/eula.txt"
  printf '%s\n' "level-name=$level" online-mode=false server-port=25599 server-ip=127.0.0.1 generate-structures=false \
    view-distance=2 simulation-distance=2 spawn-protection=0 enable-rcon=false max-players=1 > "$work/server.properties"
  echo "starting a throwaway Paper on the copy... log: $work/upgrade.log"
  : > "$work/upgrade.log"; : > "$work/console.in"
  docker run -d --name "$name" --network none --user "$(id -u):$(id -g)" -v "$work:/srv" -w /srv \
    eclipse-temurin:25-jre sh -c 'tail -f console.in | java -Xms2G -Xmx4G -jar paper.jar --nogui >> upgrade.log 2>&1' >/dev/null
  local t=0
  until grep -q "Done (" "$work/upgrade.log"; do
    [[ "$(docker inspect -f '{{.State.Running}}' "$name" 2>/dev/null)" == true ]] || { tail -5 "$work/upgrade.log"; docker rm -f "$name" >/dev/null; die "the throwaway Paper stopped early"; }
    (( t++ > 360 )) && { docker rm -f "$name" >/dev/null; die "no Done after 30 min"; }
    sleep 5
  done
  for c in "$@"; do
    if [[ "$c" == sleep\ * ]]; then sleep "${c#sleep }"; else echo "$c" >> "$work/console.in"; sleep 1; fi
  done
  echo stop >> "$work/console.in"
  t=0; until grep -q "All RegionFile I/O tasks to complete" "$work/upgrade.log" || (( t++ > 60 )); do sleep 2; done
  sleep 5; docker rm -f "$name" >/dev/null 2>&1 || true
  rm -f "$work/console.in" "$work/paper.jar"
  grep -E "Done \(|ERROR" "$work/upgrade.log" | tail -5
}

# Season 0 museum (docs/QOL3-PLAN.md M): prepare the imported old world (deploy/import-old-smp.sh) for the current
# Minecraft version on a COPY (throwaway_paper). season0-import/ stays as the untouched backup.
# Result: $DATA/season0-upgrade/season0.
cmd_season0_upgrade() {
  local src="$DATA/season0-import" work="$DATA/season0-upgrade"
  [[ -f "$src/world/level.dat" ]] || die "no import at $src: the owner runs deploy/import-old-smp.sh first"
  rm -rf "$work"; mkdir -p "$work"
  echo "copying the import (keeps it as the backup)..."
  cp -a "$src/world" "$work/season0"
  [[ -d "$src/world_nether" ]] && cp -a "$src/world_nether" "$work/season0_nether"
  [[ -d "$src/world_the_end" ]] && cp -a "$src/world_the_end" "$work/season0_the_end"
  throwaway_paper "$work" season0
  python3 tools/season0_void.py "$work/season0" || die "could not set the void generators"
  echo "prepared: $work/season0 ($(du -sh "$work/season0" | cut -f1))"
}

# KitPvP arena (docs/KITPVP-PLAN.md): the owner's map zip (a world folder, any old version) → $DATA/kitpvp/kitpvp.
# Unzipped untouched into kitpvp-import/, upgraded on a copy: void generators FIRST (nothing outside the map can ever
# generate), then the throwaway Paper force-loads the arena so every chunk is converted once and saved. The arena box
# comes from the map's schematic offsets (KITPVP_BOX="x1 z1 x2 z2" overrides). --force replaces an installed world.
arena_install() {   # arena_install <kitpvp|fps|brawl> [map.zip] [--force]
  local name="$1"; shift
  if away "$name"; then die "$name runs on the second computer: bring it back first (tools/race-move.sh back $name ...), install, move it again"; fi
  local zip="${1:-}" imp="$DATA/$name-import" work="$DATA/$name-upgrade" dst="$DATA/$name" box boxvar="${name^^}_BOX"
  local world="$dst/$name"
  [[ "$name" == brawl ]] && world="$dst/brawl-map"        # kept clean: plots/run.sh copies it to $dst/brawl for every start
  [[ "$zip" == --force ]] && zip=""
  if [[ -n "$zip" ]]; then
    [[ -f "$zip" ]] || die "no such zip: $zip"
    rm -rf "$imp"; mkdir -p "$imp"; python3 -I -m zipfile -e "$zip" "$imp" || die "could not unzip $zip"
  fi
  local lvl; lvl="$(find "$imp" -maxdepth 3 -name level.dat -printf '%h\n' 2>/dev/null | head -1 || true)"   # no import dir yet = no map
  if [[ -z "$lvl" && "$name" == fps && -z "$zip" ]]; then   # no map picked yet: the plugin builds a placeholder arena
    docker compose up -d fps
    echo "fps up with the placeholder arena (./ops.sh fps-install <map.zip> later). Velocity needs a restart once."
    return 0
  fi
  [[ -n "$lvl" ]] || die "no world in $imp: ./ops.sh $name-install <map.zip>"
  # installed = our marker (or the arena box file from before markers), not just any generated "$name" world
  if [[ -f "$world/level.dat" && ( -f "$world/.smp-arena" || -f "$dst/plugins/SmpPolish/$name-arena.txt" ) \
        && " $* " != *" --force "* ]]; then
    echo "arena installed ($world), kept (--force replaces it)"
  else
    if [[ "$name" == brawl ]]; then box="$BRAWL_AREAS"
    else box="${!boxvar:-$(python3 -I tools/kitpvp_box.py "$imp")}" || die "no arena box (set $boxvar=\"x1 z1 x2 z2\")"; fi
    echo "arena box: $box"
    rm -rf "$work"; mkdir -p "$work"; cp -a "$lvl" "$work/$name"
    find "$work/$name" \( -name session.lock -o -name uid.dat \) -delete
    if [[ "$name" == brawl ]]; then          # its command blocks and redstone go before anything can run them
      rm -rf "$work/$name/players"           # (whoever once played in the file: not ours to keep)
      python3 -I tools/brawl_world.py "$work/$name" && python3 -I tools/brawl_world.py --check "$work/$name" || die "machines left in the map"
    fi
    throwaway_paper "$work" "$name"                       # migrate the folder layout (old worlds: legacy region/)
    python3 tools/season0_void.py "$work/$name" || die "could not set the void generators"
    local load=() part; local -a parts; IFS=';' read -ra parts <<< "$box"
    for part in "${parts[@]}"; do load+=("forceload add $part"); done
    throwaway_paper "$work" "$name" "${load[@]}" "sleep 30" "save-all flush" "sleep 5" "forceload remove all"
    grep -q "to be force loaded" "$work/upgrade.log" || die "the arena wasn't loaded (box: $box)"
    docker compose stop "$name" >/dev/null 2>&1 || true
    mkdir -p "$dst"; rm -rf "$world"; cp -a "$work/$name" "$world"
    find "$world" \( -name paper-world.yml -o -name session.lock -o -name uid.dat \) -delete
    mkdir -p "$dst/plugins/SmpPolish"; echo "$box" > "$dst/plugins/SmpPolish/$name-arena.txt"   # the plugin's go-ahead
    touch "$world/.smp-arena"
    echo "arena installed: $(du -sh "$world" | cut -f1)"
  fi
  docker compose up -d "$name"
  if [[ "$name" == brawl ]]; then
    echo "brawl is asleep until somebody opens /brawl/. Next: brawl/README.md (secrets, nginx, client build, then BRAWL_LIVE=1)"
    return 0
  fi
  local t=0
  until logs_have "$name" 10m "Done ("; do (( t++ > 120 )) && die "$name didn't start (./ops.sh logs $name)"; sleep 5; done
  echo "$name up. Velocity needs a restart once to learn the new server: docker compose up -d velocity"
}
cmd_kitpvp_install() { arena_install kitpvp "$@"; }
# FPS deathmatch (docs/GUNS-PLAN.md): the same steps for the guns test range; without a map the plugin builds a
# placeholder arena itself on first start (Deathmatch.java).
cmd_fps_install() { arena_install fps "$@"; }
# Brawl (docs/BRAWL-PLAN.md): six arenas 1000 blocks apart + the rooms around 0/0, every part that has blocks. The map zip is
# SethBling's own download; it never comes into the repo.
BRAWL_AREAS="-80 -64 64 64;970 -64 1080 48;1970 -48 2100 40;2970 -64 3075 48;3970 -48 4070 48;4970 -32 5085 32;5970 -48 6100 40"
# Its container is always up and sleeps like the plots' (plots/run.sh): the start signal's folder belongs to the gateway.
cmd_brawl_install() {
  mkdir -p "$DATA/brawl" "$DATA/brawl-wake" "$DATA/brawl-run"
  docker run --rm -v "$(realpath "$DATA/brawl-wake"):/d" eclipse-temurin:25-jre chown 10001:10001 /d
  arena_install brawl "$@"
}

# Season 0: set up the museum server's data dir from the prepared copy (season0-upgrade): the world, the landmark
# meta for smp-polish, the old spawn; then start it and render its web map once. --force replaces the world copy.
cmd_season0_install() {
  local prep="$DATA/season0-upgrade/season0" meta="$DATA/season0-import/meta" dst="$DATA/museum"
  [[ -f "$prep/level.dat" ]] || die "run ./ops.sh season0-upgrade first"
  mkdir -p "$dst"
  # installed = our marker (or this install's plugin data from before markers): a plain `up -d` generates an ordinary
  # "season0" world that must NOT count as installed
  if [[ ( -f "$dst/season0/.smp-season0" || -d "$dst/plugins/SmpPolish/season0" ) && -d "$dst/season0" && "${1:-}" != --force ]]; then
    echo "world copy exists ($dst/season0), kept (--force replaces it)"
  else
    docker compose stop museum >/dev/null 2>&1 || true
    rm -rf "$dst/season0"; cp -a "$prep" "$dst/season0"
    find "$dst/season0" \( -name paper-world.yml -o -name session.lock -o -name uid.dat \) -delete
    python3 tools/season0_void.py "$dst/season0" >/dev/null
    touch "$dst/season0/.smp-season0"
    echo "world copied: $(du -sh "$dst/season0" | cut -f1)"
  fi
  local m="$dst/plugins/SmpPolish/season0"; mkdir -p "$m"
  rm -rf "$m/warps"; [[ -d "$meta/warps" ]] && cp -a "$meta/warps" "$m/warps"
  local f; for f in usercache.json logs.txt; do [[ -f "$meta/$f" ]] && cp "$meta/$f" "$m/$f"; done
  rm -rf "$m/imageframe"; [[ -d "$meta/imageframe/data" ]] && { mkdir -p "$m/imageframe"; cp -a "$meta/imageframe/data" "$m/imageframe/data"; }
  python3 - "$prep/level.dat" "$m/spawn.txt" <<'PY'
import gzip, struct, sys
d = gzip.open(sys.argv[1]).read()
i = d.find(b"\x0b\x00\x03pos")             # 26.x level.dat: spawn: {pos: [I; x, y, z]}
x, y, z = struct.unpack(">iii", d[i + 10:i + 22])
open(sys.argv[2], "w").write(f"{x} {y} {z}\n")
print(f"old spawn: {x} {y} {z}")
PY
  echo "landmarks: $(ls "$m/warps" 2>/dev/null | wc -l) warps"
  docker compose up -d museum
  echo "waiting for the museum server..."
  local t=0
  until logs_have museum 10m "Done ("; do (( t++ > 120 )) && die "museum didn't start (./ops.sh logs museum)"; sleep 5; done
  docker compose exec -T museum rcon-cli "squaremap fullrender season0" "squaremap fullrender season0_nether" \
    "squaremap fullrender season0_the_end" || true
  echo "season0 museum up. Web map renders in the background (./ops.sh logs museum). Velocity needs a restart once to"
  echo "learn the new server: docker compose up -d velocity"
}

# Automatic launch day (docs/LAUNCH-PLAN.md, tools/launch.py): cron runs launch-tick every 5 minutes.
CRON_TAG="# smp.cuzzilla.fun launch"
cmd_launch_plan() { python3 tools/launch.py plan; }
cmd_launch_status() { python3 tools/launch.py status; tail -20 "$DATA/launch/launch.log" 2>/dev/null || true; }
cmd_launch_tick() {
  mkdir -p "$DATA/launch"
  exec 9>"$DATA/launch/.lock"
  flock -n 9 || { echo "launch: busy (the previous tick is still running)"; return 0; }   # a prepare tick can take >5 min
  local out rc=0; out="$(python3 tools/launch.py tick 2>&1)" || rc=$?; echo "$out"
  if [[ "$out" != "launch: waiting" || $rc -ne 0 ]]; then                  # two months of "waiting" aren't news
    printf '%s\n' "$out" >> "$DATA/launch/launch.log"
    [[ $rc -eq 0 ]] || echo "$(date -u '+%F %T') launch.py exited $rc" >> "$DATA/launch/launch.log"
  fi
  if [[ "$out" == *"launch: finished"* ]]; then cmd_launch_unschedule; fi
  return 0
}
cmd_launch_schedule() {
  mkdir -p "$DATA/launch"
  python3 tools/launch.py plan
  local here; here="$(pwd)"; [[ "$here$DATA" != *[%\']* ]] || die "a path has a % or ' in it: cron can't use it"
  local line="*/5 * * * * cd '$here' && ./ops.sh launch-tick >>'$DATA/launch/cron.log' 2>&1 $CRON_TAG"
  local cur; cur="$(cron_without "$CRON_TAG")" || exit 1; cron_set "$cur"$'\n'"$line"
  echo "scheduled: every 5 minutes (crontab -l to see it; ./ops.sh launch-unschedule to stop)"
}
cmd_launch_unschedule() {
  local cur; cur="$(cron_without "$CRON_TAG")" || exit 1; cron_set "$cur"
  echo "launch schedule removed"
}

# Load test (client/test/loadtest.py): bot accounts count as members only inside a time window.
cmd_loadtest_start() {
  local n="${1:?how many bots}" min="${2:?minutes}"
  [[ "$n" =~ ^[0-9]+$ && "$min" =~ ^[0-9]+$ ]] || die "numbers only: loadtest-start <bots> <minutes>"
  setenv LOADTEST_UNTIL "$(( $(date +%s) + (min + 15) * 60 ))"      # + 15 min to join and wind down
  docker compose up -d gateway >/dev/null 2>&1
  sleep 4
  docker compose exec -T gateway python -m smpgate.cli loadtest "$n"
}
cmd_loadtest_stop() {
  setenv LOADTEST_UNTIL ""
  docker compose up -d gateway >/dev/null 2>&1
  sleep 4
  docker compose exec -T gateway python -m smpgate.cli loadtest-clean
}

# The crontab minus our lines tagged $1. Fails (instead of wiping the user's crontab) when crontab -l itself fails.
# Always capture it first (cron_set): in `cron_without | crontab -` a failure would install an EMPTY crontab.
cron_set() { local new; new="$1"; printf '%s\n' "$new" | sed '/^$/d' | crontab -; }
cron_without() {
  local cur
  if ! cur="$(crontab -l 2>&1)"; then
    [[ "$cur" == *"no crontab"* ]] || die "crontab -l failed, not touching it: $cur"
    cur=""
  fi
  printf '%s\n' "$cur" | grep -vF "$1" || true
}

# Health watchdog (tools/watchdog.py): cron every 5 min, owner DM on breakage + recovery (Discord API directly).
WD_TAG="# smp.cuzzilla.fun watchdog"
cmd_watchdog() { python3 tools/watchdog.py check; }
# cron entry point: logs into the data dir, or into the repo when the data disk is gone (a failed redirect would
# stop cron from running the watchdog at all, exactly when it's needed)
cmd_watchdog_cron() {
  local log="$DATA/watchdog/cron.log"
  [[ -d "$DATA/watchdog" ]] || log="./watchdog-cron.local.log"
  python3 tools/watchdog.py check >> "$log" 2>&1
  cmd_prune_logs >> "$log" 2>&1 || true
}
# Server logs name every player's IP (Paper, Velocity): kept 14 days (owner default, audit 2026-12-06), then deleted.
cmd_prune_logs() {
  local d
  for d in smp museum kitpvp fps race plots brawl velocity; do
    [[ -d "$DATA/$d/logs" ]] && find "$DATA/$d/logs" -maxdepth 1 -type f -name '*.log.gz' -mtime +14 -delete
  done
  return 0
}
cmd_watchdog_show() { python3 tools/watchdog.py show; }
cmd_watchdog_schedule() {
  # remember which disk the data lives on, so the watchdog notices when it isn't mounted
  local mnt; mnt="$(findmnt -T "$DATA" -no TARGET 2>/dev/null || true)"
  if [[ -n "$mnt" && "$mnt" != "/" ]]; then setenv SMP_DATA_MOUNT "$mnt"; echo "data disk: $mnt"; fi
  python3 tools/watchdog.py show
  local here; here="$(pwd)"; [[ "$here" != *[%\']* ]] || die "the repo path has a % or ' in it: cron can't use it"
  local line="*/5 * * * * cd '$here' && ./ops.sh watchdog-cron $WD_TAG"
  # a copy of the backups from the second computer, daily (does nothing while no server is away)
  local race="40 5 * * * cd '$here' && ./ops.sh race-backup-cron $WD_TAG (racing's backup)"
  local drill="30 4 * * 1 cd '$here' && ./ops.sh restore-drill-cron $WD_TAG (restore drill)"
  mkdir -p "$DATA/watchdog"
  local cur; cur="$(cron_without "$WD_TAG")" || exit 1; cron_set "$cur"$'\n'"$line"$'\n'"$drill"$'\n'"$race"
  echo "watchdog scheduled (every 5 minutes; restore drill Mondays 04:30; ./ops.sh watchdog-unschedule to stop)"
}
cmd_watchdog_unschedule() { local cur; cur="$(cron_without "$WD_TAG")" || exit 1; cron_set "$cur"; echo "watchdog unscheduled"; }

# Build the smp-polish plugin in a throwaway JDK container (no Java needed on the homelab) into smp/plugins/.
# The whole repo is mounted: the plugin compiles the cars physics + netcode from cars/ (smp/polish/build.gradle.kts).
cmd_build_polish() {
  docker run --rm -u "$(id -u):$(id -g)" -v "$PWD:/src" -w /src/smp/polish -e GRADLE_USER_HOME=/src/smp/polish/.gradle \
    eclipse-temurin:25-jdk ./gradlew -q test jar
  cp smp/polish/build/libs/smp-polish.jar smp/plugins/smp-polish.jar
  [[ -f smp/private/polish.yml ]] || echo "note: smp/private/polish.yml missing (copy it from the build PC; public defaults are used meanwhile)"
  echo "built smp/plugins/smp-polish.jar. Restart the smp to load it: docker compose restart smp"
  if [[ -n "$(all_away)" ]]; then echo "on the second computer and still with the old one: $(all_away | xargs). tools/race-move.sh sync (from the build PC)"; fi
}

# smp-return (Velocity plugin: players in the limbo go back to the smp by themselves once it's up again)
cmd_build_return() {
  docker run --rm -u "$(id -u):$(id -g)" -v "$PWD/velocity-return:/src" -w /src -e GRADLE_USER_HOME=/src/.gradle \
    eclipse-temurin:25-jdk ./gradlew -q test jar
  mkdir -p velocity-plugins
  cp velocity-return/build/libs/smp-return.jar velocity-plugins/smp-return.jar
  echo "built velocity-plugins/smp-return.jar. Restart the proxy to load it (kicks everyone): docker compose restart velocity"
}

cmd_pregen() {
  local radius="${1:-5000}"
  rcon "chunky world world" "chunky center 0 0" "chunky radius $radius" "chunky start"
  echo "pre-generation started (radius $radius). Progress: ./ops.sh console -> 'chunky progress'"
}

# Web map: render what exists (after pregen, before launch). squaremap also renders new chunks in the background.
cmd_map_render() {
  # squaremap on 26.x names worlds by dimension key
  rcon "squaremap fullrender minecraft:overworld" "squaremap fullrender minecraft:the_nether" "squaremap fullrender minecraft:the_end"
  echo "full map render started (slow on a weak CPU; it runs in the background). Progress shows in ./ops.sh logs smp"
}

cmd_players() {
  if [[ "${1:-}" != ban ]]; then docker compose exec gateway python -m smpgate.cli "$@"; return; fi
  # a ban takes effect now: kick them from every server (smp-return turns an smp kick into a disconnect)
  local out rc=0 name s; out="$(docker compose exec -T gateway python -m smpgate.cli "$@")" || rc=$?; echo "$out"
  name="${out%% banned*}"
  if [[ $rc -eq 0 && "$name" =~ ^[A-Za-z0-9_]{3,16}$ ]]; then
    for s in smp museum kitpvp fps race plots brawl; do docker compose exec -T "$s" rcon-cli kick "$name" "banned" >/dev/null 2>&1 || true; done
    if [[ -n "$(all_away)" ]]; then
      second kick "$name" >/dev/null 2>&1 || echo "the second computer didn't answer: if $name is playing there, the gateway closes it at its next recheck"
    fi
    echo "kicked $name everywhere (voice and any leftover sockets close at the next gateway recheck)"
  fi
  return $rc
}

# Backup restore drill: unpack a backup (default: the newest) into a scratch dir, boot it in a throwaway Paper
# (same jar, no network), and check the worlds load and smp-polish's data files are intact. Touches nothing live.
cmd_restore_test() {
  local file="${1:-$(ls -t "$BACKUPS"/*.tar.gz 2>/dev/null | head -1)}" work="$DATA/restore-test" name=smp-restore-test jar
  [[ -f "$file" ]] || die "no backup found in $BACKUPS"
  jar="$(ls "$DATA"/smp/paper-*.jar 2>/dev/null | sort -V | tail -1 || true)"; [[ -n "$jar" ]] || die "no paper jar in $DATA/smp"
  docker rm -f "$name" >/dev/null 2>&1 || true
  rm -rf "$work"; mkdir -p "$work"
  echo "restoring $(basename "$file") ($(du -h "$file" | cut -f1)) into $work"
  tar xzf "$file" -C "$work"
  local lvl; lvl="$(sed -n 's/^level-name=//p' "$work/server.properties" 2>/dev/null)"; lvl="${lvl:-world}"
  [[ -f "$work/$lvl/level.dat" ]] || die "backup has no $lvl/level.dat"
  cp "$jar" "$work/paper.jar"
  # the server binary's own downloads aren't world data (not in backups): borrow them, the drill has no network
  local d; for d in cache versions libraries; do rm -rf "$work/$d"; [[ -d "$DATA/smp/$d" ]] && cp -a "$DATA/smp/$d" "$work/"; done
  sed -i 's/^enable-rcon=.*/enable-rcon=false/; s/^server-port=.*/server-port=25598/' "$work/server.properties"
  python3 - "$work/plugins/SmpPolish" <<'PY' || die "plugin data damaged"
import sys, yaml, pathlib
d = pathlib.Path(sys.argv[1])
for f in sorted(d.glob("*.yml")):
    yaml.safe_load(f.read_text())          # raises on a truncated/damaged file
    print(f"  ok  {f.name} ({f.stat().st_size} B)")
imgs = list((d / "images").glob("*.bin")) if (d / "images").is_dir() else []
bad = [p.name for p in imgs if p.stat().st_size != 128 * 128]
if bad: sys.exit(f"damaged image maps: {bad}")
print(f"  ok  {len(imgs)} image map(s)")
shops = sorted((d / "shops").glob("*.yml")) if (d / "shops").is_dir() else []
for f in shops:
    yaml.safe_load(f.read_text())          # chest shops: one file per shop (+ index.yml), same check
print(f"  ok  {len(shops)} chest shop file(s)")
PY
  : > "$work/restore.log"
  docker run -d -i --name "$name" --network none --user "$(id -u):$(id -g)" -v "$work:/srv" -w /srv \
    eclipse-temurin:25-jre sh -c 'exec java -Xms1G -Xmx3G -jar paper.jar --nogui >> restore.log 2>&1' >/dev/null
  local t=0
  until grep -q "Done (" "$work/restore.log"; do
    [[ "$(docker inspect -f '{{.State.Running}}' "$name" 2>/dev/null)" == true ]] || { tail -5 "$work/restore.log"; docker rm -f "$name" >/dev/null; die "the restored server didn't start"; }
    (( t++ > 120 )) && { docker rm -f "$name" >/dev/null; die "no Done after 10 min"; }
    sleep 5
  done
  echo stop | docker attach --no-stdin=false "$name" >/dev/null 2>&1 || docker exec "$name" sh -c 'kill -TERM 1'
  docker wait "$name" >/dev/null 2>&1 || true; docker rm -f "$name" >/dev/null 2>&1 || true
  local errors; errors="$(grep -ciE "\] ERROR|Exception" "$work/restore.log" || true)"
  grep -E "Done \(|Preparing level|SmpPolish\] (graves|vault|image|shops:)" "$work/restore.log" | cut -c1-160 | head -7
  # chest shops: the backup was taken frozen (tools/backup-hooks), so recovery at boot must find nothing to repair
  if grep -qE "\[shops\]|closed for repairs" "$work/restore.log"; then
    grep -E "\[shops\]|closed for repairs" "$work/restore.log" | cut -c1-200 | head -5
    die "chest shops need attention after the restore (see above)"
  fi
  local gw; gw="$(ls -t "${BACKUPS%/}-gateway"/gateway-*.db 2>/dev/null | head -1 || true)"
  if [[ -n "$gw" ]]; then
    local n; n="$(gw_db_check "$gw")" || die "gateway backup damaged: $gw"
    echo "  ok  gateway backup $(basename "$gw") ok $n player(s)"
    local sm="${BACKUPS%/}-gateway/gateway-schematics"
    if [[ -d "$sm" ]]; then
      n="$(docker compose run --rm --no-deps -T -v "$(realpath "$sm"):/m:ro" --entrypoint python gateway -c \
        "import pathlib; from smpgate import schematics as s; fs=[p for p in pathlib.Path('/m').glob('[0-9]*/*.nbt')]; bad=[p.name for p in fs if s.parse(p.read_bytes())[1]]; assert not bad, bad; print(len(fs))")" \
        || die "schematics mirror damaged: $sm"
      echo "  ok  schematics mirror: $n file(s), all parse"
    fi
  else
    echo "  !!  no gateway backup yet (name bindings + skins): ./ops.sh gateway-backup-dir, rebuild the gateway"
  fi
  gw="$(ls -t "${BACKUPS%/}-plots"/plots-*.tar.gz 2>/dev/null | head -1 || true)"
  if [[ -n "$gw" ]]; then python3 tools/plots_backup.py check "$gw" || die "plots backup damaged: $gw"; fi
  local side; for side in "${CAN_MOVE[@]}"; do
    gw="$(ls -t "${BACKUPS%/}-$side/$side"-*.t*gz 2>/dev/null | head -1 || true)"
    if [[ -n "$gw" ]]; then python3 tools/race_backup.py check "$gw" || die "the backup of $side is damaged: $gw"; fi
  done
  echo "restore drill: $(basename "$file") boots ($lvl), plugin data intact, $errors error/exception line(s) in the log"
  echo "(scratch copy left in $work for a look; delete it when done)"
}
# Check a gateway backup (integrity + player count) inside the gateway image: the copies belong to its user and are
# 0600 (Discord IDs), so the host's python can't open them. Prints the player count.
gw_db_check() {
  local f; f="$(realpath "${1:?file}")"
  docker compose run --rm --no-deps -T -v "$f:/check.db:ro" --entrypoint python gateway -c \
    "import sqlite3; c=sqlite3.connect('file:/check.db?mode=ro&immutable=1', uri=True); assert c.execute('pragma integrity_check').fetchone()[0]=='ok'; print(c.execute('select count(*) from players').fetchone()[0])"
}
# weekly from cron (watchdog-schedule): the result lands in $DATA/watchdog/restore-drill.json, the watchdog alerts
# when it failed or is over 8 days old. The scratch copy is removed afterwards.
cmd_restore_drill_cron() {
  mkdir -p "$DATA/watchdog"
  local log="$DATA/watchdog/restore-drill.log" rc=0
  ( cmd_restore_test ) > "$log" 2>&1 || rc=$?
  rm -rf "$DATA/restore-test"
  RC="$rc" LOG="$log" OUT="$DATA/watchdog/restore-drill.json" python3 - <<'PY'
import json, os, time
lines = [l for l in open(os.environ["LOG"], errors="replace").read().splitlines() if l.strip()]
json.dump({"at": time.time(), "ok": os.environ["RC"] == "0", "last": (lines[-2:] or ["(no output)"])},
          open(os.environ["OUT"], "w"))
PY
}

# The gateway backs itself up (smpgate/backup.py) into $SMP_BACKUP_DIR-gateway, as its container user (uid 10001).
cmd_gateway_backup_dir() {
  local d="${BACKUPS%/}-gateway"
  mkdir -p "$d"
  docker run --rm -v "$d:/d" eclipse-temurin:25-jre chown 10001:10001 /d   # docker can, no sudo needed
  echo "gateway backups: $d (owned by the gateway's uid 10001)"
}

# The plot server (docs/PLOTWORLD-PLAN.md, plots/README.md): its folders and the pinned FastAsyncWorldEdit (url and hash from
# docker-compose.yml's FAWE_SHA512; plots/run.sh checks the hash again before every start). Safe to run again.
cmd_plots_install() {
  local want jar got name=FastAsyncWorldEdit-Paper-2.16.3.jar
  want="$(sed -n 's/^ *FAWE_SHA512: *\([0-9a-f]\{128\}\) *$/\1/p' docker-compose.yml)"; [[ -n "$want" ]] || die "no FAWE_SHA512 in docker-compose.yml"
  mkdir -p "$DATA/plots" "$DATA/plots-wake" "$DATA/plots-run" "$DATA/plots-jars" "${BACKUPS%/}-plots"
  jar="$DATA/plots-jars/$name"
  if [[ ! -f "$jar" || "$(sha512sum < "$jar")" != "$want  -" ]]; then
    curl -fsSL -o "$jar.part" "https://cdn.modrinth.com/data/z4HZZnLr/versions/lmHhJ4ZF/$name" || die "download failed"
    got="$(sha512sum < "$jar.part")"
    [[ "$got" == "$want  -" ]] || { rm -f "$jar.part"; die "$name isn't the pinned file (sha512 ${got%% *}): not installed"; }
    mv "$jar.part" "$jar"
  fi
  chmod 644 "$jar"
  # the gateway (uid 10001) touches the start signal in here; the plot server sees this folder read-only
  docker run --rm -v "$(realpath "$DATA/plots-wake"):/d" eclipse-temurin:25-jre chown 10001:10001 /d
  echo "plots: $name ok, folders ready. Next: plots/README.md (secrets, nginx, client build, then PLOTS_LIVE=1)"
}
# One plots backup back in place (keeps what it replaces; asks first).
cmd_plots_restore() {
  local file="${1:?usage: ./ops.sh plots-restore <plots-*.tar.gz> [--yes]}" aside
  [[ "${2:-}" == --yes ]] && YES=1
  python3 tools/plots_backup.py check "$file" || die "$file is damaged"
  confirm "This stops the plot server and replaces $DATA/plots with $(basename "$file") (the current one is kept aside)."
  docker compose stop plots
  aside="$DATA/plots.before-restore-$(date +%Y%m%d-%H%M%S)"
  mv "$DATA/plots" "$aside"; mkdir -p "$DATA/plots"
  tar xzf "$file" -C "$DATA/plots"
  docker compose up -d plots
  echo "restored; it wakes up when somebody opens /plots/. The old one: $aside (delete it when all is well)"
}
# Start time, memory and edit speed on this machine (tools/plots-measure.sh): throwaway containers, nothing live is touched.
cmd_plots_measure() { bash tools/plots-measure.sh "$@"; }

# Read-only: the laps really driven on the racing server beside the medal times (race/README.md)
cmd_race_laps() { if away race; then second laps; else python3 tools/race_laps.py "$DATA/race"; fi; }

# A server that can move, wherever it runs
cmd_side() {   # cmd_side <race|fps|kitpvp> <what>
  local s="$1"
  case "${2:-status}" in
    status) if away "$s"; then echo "$s runs on the second computer"; second status; else docker compose ps "$s"; fi ;;
    list) if away "$s"; then second list "$s"; else docker compose exec -T "$s" rcon-cli list; fi ;;
    logs) cmd_logs "$s" ;;
    restart) if away "$s"; then second restart "$s"; else docker compose restart "$s"; fi ;;
    backup) away "$s" || die "$s runs here: it has no backup container of its own"; second backup-now "$s" ;;
    fetch) cmd_side_fetch "$s" ;;
    *) die "usage: ./ops.sh race|fps|kitpvp status|list|logs|restart|backup|fetch" ;;
  esac
}
SIDE_COPIES=14
# The newest backup of a server on the second computer, into $SMP_BACKUP_DIR-<server>: whole (size, hash, readable) or not at all.
cmd_side_fetch() {
  local s="$1"
  away "$s" || { echo "$s runs here: nothing to fetch"; return 0; }
  local dir="${BACKUPS%/}-$s" all name size sum old
  all="$(second backups "$s")" || die "the second computer doesn't answer"
  [[ -n "$all" ]] || die "the second computer has no finished backup of $s yet (a new one counts after two minutes)"
  read -r name size sum <<<"$(tail -1 <<<"$all")"
  [[ "$name" =~ ^$s-[0-9A-Za-z_-]+\.(tgz|tar\.gz)$ && "$size" =~ ^[0-9]+$ && "$sum" =~ ^[0-9a-f]{64}$ ]] || die "unexpected answer from the second computer"
  mkdir -p "$dir"
  if [[ -f "$dir/$name" ]]; then echo "already here: $name"; return 0; fi
  rm -f "$dir"/.part-*
  second backup-get "$name" > "$dir/.part-$name" || die "the copy broke off"
  [[ "$(stat -c %s "$dir/.part-$name")" == "$size" && "$(sha256sum < "$dir/.part-$name" | cut -d' ' -f1)" == "$sum" ]] || die "the copy of $name isn't the same as the original"
  python3 tools/race_backup.py check "$dir/.part-$name" || die "the backup $name is damaged"
  mv "$dir/.part-$name" "$dir/$name"
  ls -t "$dir/$s"-*.t*gz | tail -n +$((SIDE_COPIES + 1)) | while read -r old; do rm -f -- "$old"; done
  echo "fetched $name ($((size / 1048576)) MB)"
}
cmd_race_backup_cron() {   # every server that is away (the name stands in the crontab)
  [[ -n "$(all_away)" ]] || return 0
  mkdir -p "$DATA/watchdog"
  { date '+%F %T'; second prune-logs || true
    local s rc=0; for s in $(all_away); do ( cmd_side_fetch "$s" ) || rc=1; done; [[ $rc == 0 ]]; } >> "$DATA/watchdog/race-backup.log" 2>&1
}

cmd_backup() { docker compose exec backup backup now; ls -lh "$BACKUPS" | tail -5; }

# Internal secrets (docker network only), one per sender: the smp's smp-polish + launch.py (BOT_EVENT_SECRET: bot events,
# incl. announcements), Season 0's and the arena's smp-polish (their own voice positions + stats only). Generated here,
# never typed or printed. Fills only the missing ones.
cmd_secrets() {
  local k n=0
  # a side server's RCON password is its own: a compromised arena can't RCON the season server (review REG-13)
  for k in BOT_EVENT_SECRET MUSEUM_EVENT_SECRET KITPVP_EVENT_SECRET FPS_EVENT_SECRET RACE_EVENT_SECRET PLOTS_EVENT_SECRET BRAWL_EVENT_SECRET RCON_PASSWORD_MUSEUM RCON_PASSWORD_KITPVP RCON_PASSWORD_FPS RCON_PASSWORD_RACE RCON_PASSWORD_PLOTS RCON_PASSWORD_BRAWL; do
    [[ -n "$(envval "$k")" ]] || { setenv "$k" "$(rand)"; echo "created $k"; n=$((n+1)); }
  done
  chmod 600 .env
  echo "internal secrets: $n created (recreate the gateway, smp, museum, kitpvp, fps, race, plots, brawl and bot to use new ones)"
}

# Real restores (DEPLOY.md § 7). Both keep what they replace and ask first (or pass --yes).
confirm() { [[ "${YES:-}" == 1 ]] && return 0; local a; read -r -p "$1 Type yes to go on: " a; [[ "$a" == yes ]] || die "aborted"; }
cmd_restore() {
  local file="${1:?usage: ./ops.sh restore <world-*.tar.gz> [--yes]}" list aside
  [[ "${2:-}" == --yes ]] && YES=1
  [[ -f "$file" ]] || die "no such backup: $file"
  gzip -t "$file" || die "$file is damaged (gzip -t failed)"
  list="$(tar tzf "$file")"
  grep -q "level.dat$" <<<"$list" || die "$file has no level.dat"
  echo "online now: $(docker compose exec -T smp rcon-cli list 2>/dev/null || echo 'smp not answering')"
  confirm "This stops the smp and replaces $DATA/smp with $(basename "$file") (the current one is kept aside)."
  docker compose stop backup smp
  aside="$DATA/smp.before-restore-$(date +%Y%m%d-%H%M%S)"
  mv "$DATA/smp" "$aside"
  mkdir -p "$DATA/smp"
  tar xzf "$file" -C "$DATA/smp"
  # backups leave out *.jar (server + plugin binaries): take them from the replaced copy
  local dst; dst="$(realpath "$DATA/smp")"
  (cd "$aside" && find . -name '*.jar' -exec cp -n --parents {} "$dst/" \;)
  docker compose up -d smp backup
  echo "restored $(basename "$file"). The replaced server dir is in $aside: delete it once you're happy."
}
cmd_restore_gateway() {
  local file="${1:?usage: ./ops.sh restore-gateway <gateway-*.db> [--yes]}" mirror="${BACKUPS%/}-gateway"
  [[ "${2:-}" == --yes ]] && YES=1
  [[ -f "$file" ]] || die "no such backup: $file"
  local n; n="$(gw_db_check "$file")" || die "$file is damaged"
  echo "$n player(s) in the backup"
  confirm "This stops the gateway (everyone is disconnected) and replaces the name bindings with $(basename "$file")."
  docker compose stop gateway
  local stamp; stamp="$(date +%Y%m%d-%H%M%S)"
  docker compose run --rm --no-deps -v "$(realpath "$file"):/restore.db:ro" -v "$(realpath -m "$mirror"):/mirror:ro" \
    --entrypoint sh gateway -c "set -e; mkdir -p /data/before-restore-$stamp; cp -a /data/gateway.db* /data/before-restore-$stamp/ 2>/dev/null || true
      cp /restore.db /data/gateway.db; rm -f /data/gateway.db-wal /data/gateway.db-shm
      mkdir -p /data/skins; cp /mirror/gateway-skins/*.png /data/skins/ 2>/dev/null || true
      mkdir -p /data/gallery; cp -n /mirror/gateway-gallery/*.jpg /data/gallery/ 2>/dev/null || true
      mkdir -p /data/schematics; for d in /mirror/gateway-schematics/[0-9]*/; do [ -d \"\$d\" ] || continue
        mkdir -p /data/schematics/\$(basename \"\$d\"); cp -n \"\$d\"* /data/schematics/\$(basename \"\$d\")/ || true; done"
  docker compose up -d gateway
  echo "gateway restored from $(basename "$file") (the replaced DB is in the volume under before-restore-$stamp/;"
  echo "skins, screenshots and schematics missing from the volume were copied back from the mirrors, none overwritten)"
}

cmd_logs() { if [[ $# == 1 ]] && away "$1"; then second logs "$1"; elif (($#)); then docker compose logs -f --tail=100 "$@"; else docker compose logs -f --tail=100 gateway velocity smp limbo; fi; }

cmd_console() { docker compose exec smp rcon-cli; }

# Season end: zip the season world (all dimensions) for the friends, served behind the Discord login at
# /download/<name> (nginx/mc.conf). Saves are paused while zipping so the copy is consistent.
cmd_archive() {
  local what="season1"; [[ "${1:-}" == season0 ]] && { what=season0; shift; }
  # the zip lives on the data disk (review OPS-6: multi-GB, and "/" is small); the web dir gets a symlink to it
  local dest="${1:-$DATA/download}" web="/var/www/mc/download" name="smp.cuzzilla.fun-$what.zip"
  mkdir -p "$dest" || die "can't write $dest"
  local src="$DATA/smp"; [[ "$what" == season0 ]] && src="$DATA/season0-upgrade"
  local need free; need=$(( $(du -sk "$src" | cut -f1) * 2 )); free=$(df -Pk "$dest" | awk 'NR==2 {print $4}')
  (( free > need )) || die "not enough space on $dest: ${free} KB free, ~${need} KB needed (2x the world)"
  if [[ "$what" == season0 ]]; then
    # last year's world as a standalone world (the prepared copy never changes: no save pause needed)
    python3 tools/archive_world.py "$DATA/season0-upgrade" "$dest/$name.tmp" season0 || die "archive failed"
  else
    rcon "save-all flush" "save-off"
    trap 'rcon "save-on" >/dev/null' EXIT
    python3 tools/archive_world.py "$DATA/smp" "$dest/$name.tmp" world || die "archive failed"
    rcon "save-on"; trap - EXIT
  fi
  mv "$dest/$name.tmp" "$dest/$name"; chmod a+r "$dest/$name"
  if [[ "$(realpath -m "$dest")" != "$(realpath -m "$web")" && -d "$web" ]]; then ln -sfn "$(realpath "$dest/$name")" "$web/$name"; fi
  echo "archive: $dest/$name ($(du -h "$dest/$name" | cut -f1)); link: https://play.smp.cuzzilla.fun:8443/download/$name"
}

WORLD_DIRS="world world_nether world_the_end dimensions"   # same list as tools/launch.py WORLD_DIRS (test_configs)
# smp-polish files keyed to blocks of the world (a subset of launch.py TEST_DATA; test_configs)
WORLD_FILES="tvs.yml tvs-playing.yml graves.yml warps.yml drops.yml elevators.yml finale.yml loaders.yml lucky.yml portal-links.yml"
cmd_wipe() {
  read -rp "Delete the world and all player data (a backup is taken first)? Type 'wipe': " ok
  [[ "$ok" == "wipe" ]] || die "aborted"
  docker compose exec -T backup backup now || die "the backup before the wipe failed: nothing deleted"
  docker compose stop smp
  local d; for d in $WORLD_DIRS; do rm -rf "${DATA:?}/smp/$d"; done
  # smp-polish state that points at blocks of the deleted world (review REG-3): set aside, not deleted
  local pd="${DATA:?}/smp/plugins/SmpPolish" arch moved="" f
  arch="$pd/wiped-$(date +%Y%m%d-%H%M%S)"
  for f in $WORLD_FILES; do
    [[ -e "$pd/$f" ]] || continue
    mkdir -p "$arch" && mv "$pd/$f" "$arch/" && moved+=" $f"
  done
  [[ -n "$moved" ]] && echo "smp-polish world state set aside in $arch:$moved"
  echo "world deleted (vaults, screenshots and chat flairs are kept); 'docker compose up -d smp' creates a fresh one"
}

# On the BUILD PC: upload a staged webcraft site to the homelab web root.
#   ./ops.sh push-client <path/to/webcraft/site> <user@homelab> [/var/www/mc/game]
cmd_push_client() {
  local site="${1:?site dir}" target="${2:?user@host}" dest="${3:-/var/www/mc/game}"
  [[ -f "$site/index.html" ]] || die "$site has no index.html (did the build/stage step run?)"
  # a fresh worktree has no client/cars.local.json: build.sh then leaves the cars out and still ends well (2026-12-31)
  [[ -n "$(find "$site/smp-cars" -type f -print -quit 2>/dev/null)" || "${NO_CARS:-}" == 1 ]] || die "$site has no cars (smp-cars/ is empty; client/cars.local.json was missing at the build?). NO_CARS=1 pushes it anyway"
  [[ -f "$site/wasm-profiles.json" ]] || \
    echo '{"profiles":[{"id":"vanilla","name":"vanilla","clientWasm":"wasm-gc/classes263.wasm"}]}' > "$site/wasm-profiles.json"
  # nginx (another user) must read it, whatever the local build dir modes are
  rsync -av --delete --chmod=D755,F644 --info=progress2 "$site/" "$target:$dest/"
}

usage() {
  cat <<'EOF'
./ops.sh init                     create secrets/ and .env (first time)
./ops.sh phase test|season|museum switch between the creative test world, the season world and the read-only museum
./ops.sh archive [season0] [dest] zip the season world (or last year's) for download (default /var/www/mc/download)
./ops.sh owner                    set your Discord user ID for lag/anti-nuisance DMs, rebuild the bot
./ops.sh season0-upgrade          prepare the imported old world on a copy (Season 0 museum)
./ops.sh season0-install [--force] set up + start the Season 0 museum server, render its map
./ops.sh kitpvp-install [map.zip] [--force]  upgrade the arena map (void outside it, nothing new generates) + start kitpvp
./ops.sh brawl-install [map.zip] [--force]   the same for the Brawl map: takes its command blocks out first; the server sleeps until wanted
./ops.sh fps-install [map.zip] [--force]     same for the deathmatch map (no map yet: just start fps, it builds a placeholder)
./ops.sh plots-install            the plot server's folders + the pinned FastAsyncWorldEdit (checked by hash)
./ops.sh plots-restore <plots-*.tar.gz>  put a plots backup back (asks first; keeps the replaced dir aside)
./ops.sh plots-measure            start time, RAM and edit speed of the plot server here (throwaway, touches nothing)
./ops.sh race|fps|kitpvp status|list|logs|restart|backup|fetch   that server, wherever it runs (race/SECOND-COMPUTER.md)
./ops.sh race-laps                the laps driven per track and car beside the medal times (read-only, no names)
./ops.sh seeds                    generate the secret world seed + structure salts into .env (before the season world)
./ops.sh discord                  (re)enter all Discord values, check them with Discord, restart the gateway
./ops.sh build-polish             build the smp-polish plugin into smp/plugins/ (needs Docker only)
./ops.sh build-return             build the smp-return Velocity plugin into velocity-plugins/
./ops.sh perms                    hide non-vanilla commands (run once the smp is up)
./ops.sh pregen [radius]          pre-generate the overworld with Chunky (default 5000)
./ops.sh launch-plan              automatic launch day: dry run (times, checks, what's next); changes nothing
./ops.sh launch-schedule          run the launch automatically (cron, every 5 min); launch-unschedule / launch-status
./ops.sh loadtest-start N MIN     load test: N bot accounts for MIN minutes (prints their cookies); loadtest-stop
./ops.sh watchdog-show            health checks now (no DMs); watchdog-schedule / -unschedule (cron, owner DMs)
./ops.sh map-sync                 web map on/off for the current phase (test plot never mapped)
./ops.sh map-render               full web-map render of all three dimensions (after pregen)
./ops.sh players <list|rename|ban|unban|forget> ...   gateway player admin
./ops.sh backup                   take a backup now
./ops.sh restore-test [file]      restore drill: boot the newest (or given) backup in a throwaway server
./ops.sh restore <world-*.tar.gz> real restore of the smp (asks first; keeps the replaced dir aside)
./ops.sh secrets                  create missing internal secrets (bot events, Season 0, arena), never printed
./ops.sh restore-gateway <gateway-*.db> real restore of the name bindings + skins (asks first)
./ops.sh logs [service...]        follow logs
./ops.sh console                  RCON console on the smp
./ops.sh wipe                     delete the world (asks first)
./ops.sh push-client <site> <user@host> [dest]        (build PC) upload webcraft build
EOF
}

case "${1:-}" in
  init|perms|pregen|players|backup|logs|console|wipe|seeds|archive|owner) c="$1"; shift; "cmd_$c" "$@" ;;
  map-render) shift; cmd_map_render "$@" ;;
  map-sync) shift; cmd_map_sync "$@" ;;
  restore-test) shift; cmd_restore_test "$@" ;;
  restore) shift; cmd_restore "$@" ;;
  secrets) shift; cmd_secrets ;;
  restore-gateway) shift; cmd_restore_gateway "$@" ;;
  setenv) shift; setenv "$1" "${2:-}" ;;
  launch-plan) shift; cmd_launch_plan ;;
  watchdog) shift; cmd_watchdog ;;
  watchdog-cron) shift; cmd_watchdog_cron ;;
  prune-logs) shift; cmd_prune_logs ;;
  restore-drill-cron) shift; cmd_restore_drill_cron ;;
  watchdog-show) shift; cmd_watchdog_show ;;
  watchdog-schedule) shift; cmd_watchdog_schedule ;;
  watchdog-unschedule) shift; cmd_watchdog_unschedule ;;
  loadtest-start) shift; cmd_loadtest_start "$@" ;;
  loadtest-stop) shift; cmd_loadtest_stop ;;
  launch-status) shift; cmd_launch_status ;;
  launch-tick) shift; cmd_launch_tick ;;
  launch-schedule) shift; cmd_launch_schedule ;;
  launch-unschedule) shift; cmd_launch_unschedule ;;                     # (tools/launch.py)
  gateway-backup-dir) shift; cmd_gateway_backup_dir "$@" ;;
  season0-upgrade) shift; cmd_season0_upgrade "$@" ;;
  season0-install) shift; cmd_season0_install "$@" ;;
  kitpvp-install) shift; cmd_kitpvp_install "$@" ;;
  brawl-install) shift; cmd_brawl_install "$@" ;;
  fps-install) shift; cmd_fps_install "$@" ;;
  plots-install) shift; cmd_plots_install ;;
  plots-restore) shift; cmd_plots_restore "$@" ;;
  plots-measure) shift; cmd_plots_measure "$@" ;;
  race|fps|kitpvp) cmd_side "$@" ;;
  race-laps) shift; cmd_race_laps ;;
  race-backup-cron) shift; cmd_race_backup_cron ;;
  build-polish) shift; cmd_build_polish "$@" ;;
  build-return) shift; cmd_build_return "$@" ;;
  discord|secrets) shift; cmd_discord "$@" ;;
  phase) shift; cmd_phase "$@" ;;
  push-client) shift; cmd_push_client "$@" ;;
  *) usage ;;
esac
