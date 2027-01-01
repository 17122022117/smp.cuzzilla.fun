# Deploy runbook (homelab)

Order matters: bring each layer up and test it before adding the next, so a failure is easy to locate.

## 0. Prereqs
- `docs/SETUP.md` done (Discord app/bot, Cloudflare DNS + token, router forwards 8443).
- Homelab: Docker + compose plugin, nginx, python3, rsync. Repo cloned to `~/smp`.

## 0b. Root setup in one go (Arch homelab)
`ssh -t <user>@<homelab> 'sudo bash ~/smp/deploy/homelab-root.sh'` does steps 1 and 3 below plus the docker group,
the compose plugin, `/var/www/mc/game`, ufw 8443 and a narrow sudoers rule (nginx -t / reload). Repo lives in `~/smp`.
World + backups belong on a disk with room: `.env` `SMP_DATA_DIR=<data root>/data`, `SMP_BACKUP_DIR=<data root>/backups`
(run the root script with `SMP_DATA_ROOT=<data root>`, e.g. `/mnt/smp`; it creates it owned by your user).

## 1. TLS cert (DNS-01, no inbound ports needed)
```sh
sudo apt install certbot python3-certbot-dns-cloudflare     # or your distro's equivalent
sudo install -m 600 /dev/null /root/.cloudflare.ini
echo "dns_cloudflare_api_token = <TOKEN>" | sudo tee /root/.cloudflare.ini
sudo certbot certonly --dns-cloudflare --dns-cloudflare-credentials /root/.cloudflare.ini \
     --dns-cloudflare-propagation-seconds 30 -d play.smp.cuzzilla.fun
sudo certbot renew --dry-run
```
Add a deploy hook so nginx picks up renewals: `--deploy-hook "systemctl reload nginx"`, or put the same reload in `/etc/letsencrypt/renewal-hooks/deploy/`.

## 2. Stack
```sh
cd ~/smp
./ops.sh init                 # secrets/forwarding.secret + .env with generated secrets
$EDITOR .env                  # PUBLIC_URL, SMP_MEMORY, ...
./ops.sh discord              # all DISCORD_* / GUILD_* values (hidden secrets), checked with Discord
docker compose up -d --build
./ops.sh logs                 # watch for errors; first Paper start downloads + generates the world
```
Check: `docker compose ps` shows everything healthy, and `curl -s 127.0.0.1:8765/healthz` returns `ok`.

## 3. nginx
Edit `nginx/mc.conf` (replace `play.smp.cuzzilla.fun`), install it, then run `sudo nginx -t && sudo systemctl reload nginx`.
Check from **mobile data**: `https://play.smp.cuzzilla.fun:8443` shows the login page with a valid cert.

## 4. Client
On the build PC: build webcraft at the pinned commit (see CLAUDE.md), then:
`./ops.sh push-client <webcraft>/site <user@homelab>`. The target dir `/var/www/mc/game` must exist and be writable.
Check: `curl -sI -b '__Host-smp_session=…' https://play.smp.cuzzilla.fun:8443/game/wasm-gc/classes263.wasm` gives
`Content-Type: application/wasm`. Without the cookie the same request returns a 302 to `/`.

## 4b. Java gate before every release
On the exact commit that gets released, with a clean tree, both runs:
1. `tools/remote-java.sh <host> check jar`: the first and the last line must say **`car shapes: PRIVATE`**, and the last one
   `exit 0` and the usual number after `tests run:` (over 1,500; a handful means the suite didn't run). Without that line the run doesn't count: with the built-in stand-in shapes many car tests are skipped or judge
   other cars, so a green run says nothing about the cars players drive. (The script stops when the private file is missing;
   a run by hand with gradle falls back to the stand-ins without a word.) Stopping the script here, or losing the connection,
   also stops the run on the other PC within half a minute; one that was still waiting for its turn never starts.
   Private test data besides the shapes goes along only if its name stands in `smp/private/for-tests.txt` of that worktree
   (gitignored; test data only, never a config or a secret). Tests whose private file isn't there are skipped.
2. `SMP_REMOTE_SHAPES=builtin tools/remote-java.sh <host> check jar`: the same suite as GitHub runs it (`car shapes:` names the
   built-in ones). Red here means GitHub goes red after the push.

## 5. First join + hardening
1. Log in through the browser. You join the SMP.
2. Put your own gateway-assigned name (`./ops.sh players list`) in `SMP_OPS`, then run `docker compose up -d smp`.
3. Run `./ops.sh perms`, then do the command audit with a non-op account (`/` + Tab shows only vanilla commands).
4. Run `./ops.sh pregen 5000`. It takes a while on a weak CPU, so do it days before launch. Then
   `./ops.sh map-render` (web map of everything generated; also slow, runs in the background).
5. Point the smp.cuzzilla.fun Worker's launch page at `https://play.smp.cuzzilla.fun:8443/` and test it (no mc. Redirect Rule).

## 6. Web map (/map/) and season QoL checks
- nginx: `sudo nginx -t && sudo systemctl reload nginx` after updating `nginx/mc.conf` (the /map/ locations).
- Without a session: `curl -sI https://play.smp.cuzzilla.fun:8443/map/` and `.../map/tiles/players.json` → 302 to `/`
  (players.json once answered 200 without a login: `return` runs before `auth_request`; now a named location).
- With a session cookie: `/map/` → 200 with the CSP header; `/map/tiles/players.json` → `{"players":[],"max":0}`.
- The squaremap port is local only: `ss -ltn | grep 8124` shows `127.0.0.1:8124`.
- `/mspt` via `./ops.sh console` with players on and someone veinmining: our work is capped at 2 ms per tick
  (`veinminer.tick-budget-ms`); a sudden jump means look at `./ops.sh logs smp`.

## 7. Backups and restoring
- World + server data: the `backup` container, every 6 h, `$SMP_BACKUP_DIR/world-*.tar.gz` (pruned after 5 days).
  The watchdog `gzip -t`s each new one once, alerts on one much smaller than the one before, and keeps a weekly copy
  in `$SMP_BACKUP_DIR-weekly/` (newest 8; hard links, so no extra space until the original is pruned).
- Name bindings + skins: the gateway backs itself up every 6 h (SQLite online backup) into `$SMP_BACKUP_DIR-gateway/`
  (newest 20 + the last copy of each of 14 days, 0600; skins mirror with removed ones under `removed/`; screenshots and
  schematics mirrored, deleted ones kept 14 days under `removed/`; stats per day).
  A restart doesn't make a copy when the newest is recent, and a copy with under half the players prunes nothing.
  First time on a box: `./ops.sh gateway-backup-dir`.
- The restore drill runs from cron every Monday 04:30 (`watchdog-schedule` installs it); the watchdog alerts when it
  failed or is over 8 days old. Last result: `$SMP_DATA_DIR/watchdog/restore-drill.{json,log}`.
- Servers on a second computer (racing, the shooter, KitPvP, the plots, Brawl): packed there daily, a checked copy lands in `$SMP_BACKUP_DIR-<server>/` (05:40, `./ops.sh race|fps|kitpvp|plots|brawl fetch` by hand;
  newest 14), the drill reads the newest one. All of it, moving and the way back: `race/SECOND-COMPUTER.md`.
- Season 0 isn't backed up on purpose: rebuild it from the import with `./ops.sh season0-upgrade` + `season0-install`.
- Drill (touches nothing live): `./ops.sh restore-test [file]` boots the newest (or given) world backup in a
  throwaway Paper with no network, checks smp-polish's data files (chest shop files included), the newest gateway
  backup and that every mirrored schematic parses. Chest shops: backups are taken with the shops frozen
  (`tools/backup-hooks`, wired in docker-compose.yml), so the boot's shop recovery must report nothing to repair; any
  `[shops]` line in the drill's log fails it. After a REAL restore, the first boot's recovery settles every shop
  against the restored player files on its own; `smppolish shops audit` on the console lists every item the shops hold. **Always restore the world AND `plugins/` (SmpPolish/shops/) from the same backup**: a world restored without the shop files (or shop files without their world) can't be detected by the shops (the realm id lives in the world, the shops in plugins/), so items could exist twice or vanish. The backup service copies all of /data, which holds both. Expect ~10 log lines
  about unreachable Mojang/Paper hosts: that's the missing network, not damage.
- Real restore of the smp: `./ops.sh restore <world-*.tar.gz>`. It checks the archive (gzip -t, level.dat), shows
  who's online, asks, stops `backup` + `smp`, moves `$SMP_DATA_DIR/smp` aside to `smp.before-restore-<stamp>`, unpacks,
  copies the server/plugin jars back from the old dir (backups leave out `*.jar`), starts both. Pick from
  `$SMP_BACKUP_DIR` or the weekly copies in `$SMP_BACKUP_DIR-weekly`.
- Cars: the registry `plugins/SmpPolish/cars-<level>.yml` (one per world set: `cars-world.yml` in the season) and the
  players' `world/playerdata` hold the car items between them: restore them together, from the same archive (a whole
  `./ops.sh restore` does). One without the other can show a car twice, or lose one.
- Trades: `plugins/SmpPolish/trades.yml` holds trades that count but aren't in both players' files yet; almost always
  `open: []`. It belongs to the player files: restore both from the same archive. A player file older than an open trade gets
  nothing from it: the admin note and the server log list what was not handed out, give it back by hand if it is owed.
  **"trading is OFF: trades.yml can't be read":** nobody can trade, and things waiting from a trade stay with their owners,
  unseen. Stop the smp, repair the file (a copy lies beside it as `trades.yml.corrupt-<time>`), start it. Only
  delete it if `open:` was empty: an entry in it is one half of somebody's trade.
- The web map's tiles are not in the backups (regenerable): run `./ops.sh map-render` after a world restore.
- Real restore of the name bindings: `./ops.sh restore-gateway <gateway-*.db>` (integrity check, asks, stops the
  gateway, keeps the old DB in the volume's `before-restore-<stamp>/`, drops `-wal`/`-shm`, copies the skins mirror
  back and any screenshots/schematics missing from the volume (never overwriting), starts it). Everyone is
  disconnected while it runs. Screenshot files the restored DB has no row for are set aside in the volume's
  `swept/gallery/` for 14 days, not deleted.

## 8. Griefer runbook
1. `./ops.sh players ban <name or discord id>`: banned at the gateway (no login, no game, no voice) and kicked from
   smp, museum and kitpvp at once. The name stays bound to them; `players forget` refuses a banned player.
2. In-game `/kick` and vanilla `/ban` also work now: an smp kick disconnects (only restarts park people in the
   waiting room). Prefer step 1: a vanilla ban alone still lets them log in to the site.
3. Damage: restore from the newest world backup (§ 7) if needed; `./ops.sh players skin-reset <name>` for a bad skin.
4. Undo: `./ops.sh players unban <name>`.

## Troubleshooting map (most likely first)
| Symptom | Likely cause | Fix |
|---|---|---|
| Velocity: "unsupported protocol" / client "outdated server" | Velocity `latest` lacks 26.3 | `VELOCITY_VERSION=4.3.2-SNAPSHOT` (or newer) in .env |
| Gateway log: `unexpected login start layout` | 26.3 changed the Login Start packet | capture bytes, update `parse_login_start` in `gateway/smpgate/mcproto.py` |
| Velocity log: PROXY / haproxy decode errors | something connects without the PROXY header (e.g. a healthcheck) | `HEALTH_USE_PROXY` is set; check what else connects |
| Paper: "If you wish to use IP forwarding, please enable it in your BungeeCord config" / forwarding errors | secret mismatch or paper-global not applied | `docker compose exec smp cat /data/config/paper-global.yml`; the secret must match `secrets/forwarding.secret` |
| Bot log: `PrivilegedIntentsRequired` | Message Content intent off | Developer Portal → Bot → Message Content Intent; `docker compose restart bot` |
| Bot online but no game chat in Discord | smp started before BOT_EVENT_SECRET existed | `docker compose up -d smp` (smp log: `discord relay: on`) |
| Discord messages don't reach the game | RCON (bot log `not relayed`) or bot can't read the channel | `./ops.sh discord` checks channel access + intent |
| Edits to `smp/config/*` ignored | itzg only syncs files newer than the copy in data/ | edit `data/smp/...` directly, or delete that file and restart |
| Browser: endless "Connecting" then fail | WS not reaching gateway | browser devtools → Network → WS `/connect` status: 401=cookie, 403=origin/member, 502=gateway down |
| Gateway log: closes right after connect, client retries forever | Eagler probe/raw fallback not happening | check webcraft console; the probe close is expected exactly once per page load |
| Game page 401 loop | cookie not sent on `/game/` | cookie is `Secure`, so the site must be https; check `PUBLIC_URL` matches the URL in the browser exactly (incl. `:8443`) |
| Discord "Invalid redirect_uri" | redirect not registered exactly | Discord app → OAuth2 → Redirects must be `https://play.smp.cuzzilla.fun:8443/callback` |
| Non-member admitted / member rejected | bot not in guild, wrong GUILD_ID, or REQUIRED_ROLE_ID | gateway log shows HTTP status from Discord |
| Slow first load | 250 MB engine | make sure `.gz` siblings exist in the web root (`gzip_static`); consider brotli_static |
| Limbo crashes on start | NanoLimbo can't read secret / settings | `docker compose logs limbo`; the secret file must be readable (ops.sh sets 644) |
