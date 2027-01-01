# Servers on a second computer: racing, the shooter, KitPvP

Without anything in `.env` every server runs on one computer, and nothing on this page matters. With a second computer in the same
house racing (`race`), the shooter (`fps`) and KitPvP (`kitpvp`) can run there, each on its own, in any mix: the main computer gets
1.5 to 2 GB of memory back for each, and players notice nothing (same page, same records, same chat, tab list, voice, stats).
Brawl and the plots can't: they sleep, and the gateway wakes them through a folder on the main computer's disk.
(Many names here say "race" because racing was the first that could move.)

## How it works
- Both computers are in one Docker swarm (the main one is its only manager) and share an attachable overlay network, `smp-link`. Names work
  across it: velocity, the gateway and the bot still say `race`, `fps`, `kitpvp`, and those still say `gateway` and `bot`. No port is
  published, nothing is forwarded on the router.
- **The one setting** that says where a server runs is the main computer's `COMPOSE_FILE` in `.env`: `docker-compose.yml`, plus
  `<server>/away.compose.yml` for each one that is away, in the order race, fps, kitpvp. Such a server has 0 containers there, and velocity,
  the gateway and the bot join `smp-link`. Beside it `RACE_SSH=<ssh name of the second computer>` (`ops.sh` and the watchdog ask there).
  `tools/race-move.sh` writes both.
- Second computer, `.env`: `COMPOSE_FILE=compose.second.yml`, `COMPOSE_PROFILES=<the servers that live there, with commas>` (written by the same
  script; without it a plain `docker compose up -d` starts nothing) and an empty `RCON_PASSWORD=` (else compose warns about it each time).
  The servers themselves are described once, in `docker-compose.yml`.
- **Two servers on the same records can't happen:** the folder that was copied FROM gets a file `MOVED-AWAY`, and `race/run.sh` (all
  three start with it) starts no server on such a folder, however it is started. On the main computer compose makes no container for a server
  that is away (`docker compose up -d fps` too), and the watchdog reports one that runs on the wrong side.
- Never set `COMPOSE_FILE=` to nothing: compose then finds no file at all. Back to normal is `COMPOSE_FILE=docker-compose.yml` or no line.

## Once, by hand
1. Main: `docker swarm init --advertise-addr <its LAN address>`; second: the `docker swarm join ...` line it prints; main:
   `docker network create -d overlay --attachable smp-link`. Firewall on the main one, from the second one only: 2377/tcp, 7946/tcp+udp, 4789/udp.
2. Second: a clone of this repo in `~/smp`, `.env` with `COMPOSE_FILE`, `SMP_DATA_DIR`, `SMP_BACKUP_DIR` and the same values as the main
   one for what the servers there read (`RACE_*`, `FPS_*`, `KITPVP_*`, `RCON_PASSWORD_RACE`, `_FPS`, `_KITPVP`, `*_LIVE`, `SMP_VERSION`, `SMP_OPS`...; `race-move.sh` names the ones that differ,
   never their values). `tools/race-move.sh sync` brings the jar and the private files.
3. Second: `tools/keep-up.sh` every 20 s (a systemd user timer, `loginctl enable-linger`): see its first lines.
4. The key. The main computer has to ask the second one how its servers are, restart them, kick a banned player and fetch the backups. Its key may
   do exactly that and nothing else: no shell, no files, no forwarding (`tools/race_gate.py` is the whole list).
   On the main one: `ssh-keygen -t ed25519 -N '' -f ~/.ssh/racing -C racing`, then in `~/.ssh/config`:

       Host racing
         HostName <LAN address of the second one>
         User <user there>
         IdentityFile ~/.ssh/racing
         IdentitiesOnly yes

   On the second one, one line in `~/.ssh/authorized_keys` (the key is the line in `~/.ssh/racing.pub`):

       command="python3 $HOME/smp/tools/race_gate.py",restrict ssh-ed25519 AAAA... racing

   Then once on the main one `ssh racing status` (say yes to the host key). `ssh racing ls` must answer "not something this key may do".
5. Main: `./ops.sh watchdog-schedule` again (adds the daily copy of the backups, 05:40).

## Moving (from a third computer that can ssh to both)
    tools/race-move.sh there <server> <main> <second> --key-name racing   only looks; the same with --go does it
    tools/race-move.sh back  <server> <main> <second>                     the way back, with everything that happened since
    tools/race-move.sh back  <main> <second> --second-is-dead             when the second one is gone for good: EVERY server that was there,
                                                                          each from the newest copy of its backup

`<server>` is race, fps or kitpvp. Its settings have to be in the second computer's `.env` first. They hold passwords, so copy them without
looking, e.g. for the shooter: `ssh <main> "grep -E '^(FPS_|RCON_PASSWORD_FPS=)' smp/.env" | ssh <second> 'cat >> smp/.env'` (once: twice makes
double lines). The look names what still differs.

It stops the server cleanly, copies its folder, compares every file's checksum, marks the old folder, starts the other side and asks from
inside the containers whether everyone finds everyone. If it stops halfway it prints the lines that undo what it did so far. Nothing is
deleted. **Who may be online:** for the first server to go and the last one to come back nobody at all (velocity, the gateway and the bot
are recreated). In between only that server has to be empty; people on the smp and the others stay and notice nothing.

## After every release
Main computer first (`git pull`, its usual steps), then `tools/race-move.sh sync <main> <second> --restart --go`: same commit, jar and
private files, then a restart of each server there (not while somebody is on it). Between the two nothing stops: what runs keeps running,
only `./ops.sh <server> list|restart` may be refused by the older key gate for that long. Until the sync the watchdog says "the second
computer runs another smp-polish". New medal times or another change in `smp/private/polish.yml` need it too.

## When the second computer is off
The smp and all other servers go on. `/race/`, `/fps/` and `/kitpvp/` show "... isn't answering" and let the player in by themselves when the
server is back and really ready; somebody who was playing there gets that line after about 25 seconds. The watchdog sends one message, about the computer.

## Everyday
`./ops.sh race|fps|kitpvp status|list|logs|restart|backup|fetch` and `race-laps` work wherever the server runs, `players ban` kicks there
too. Any other console command of a server that is away: on the second computer, `docker compose exec <server> rcon-cli <command>`. A new map
(`fps-install`, `kitpvp-install`): bring the server back first; ops.sh refuses otherwise.
Backups: packed daily on the second one (5 days), fetched daily by the main one into `$SMP_BACKUP_DIR-<server>` (newest 14, each checked whole),
looked at by the weekly restore drill. Putting one back: stop the server there (`docker compose stop <server>`), move its folder aside, unpack the
archive into a new one, copy `*.jar`, `cache`, `libraries` and `versions` over from the old one, `docker compose up -d <server>`.
