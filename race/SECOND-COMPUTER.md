# Racing on a second computer

Without anything in `.env` the racing server runs beside all the others, and nothing on this page matters. With a second computer in the
same house it can run there: the main computer gets about 2 GB of memory and the cars' physics back, and players notice nothing (same
page, same records, same chat, tab list, voice, stats).

## How it works
- Both computers are in one Docker swarm (the main one is its only manager) and share an attachable overlay network, `smp-link`. Names work
  across it: velocity, the gateway and the bot still say `race`, racing still says `gateway` and `bot`. No port is published, nothing is
  forwarded on the router.
- Main computer, `.env`: `COMPOSE_FILE=docker-compose.yml:race/away.compose.yml` (racing has 0 containers there, the three others join
  `smp-link`) and `RACE_SSH=<ssh name of the second one>` (`ops.sh` and the watchdog ask there). `tools/race-move.sh` sets both, always together.
- Second computer, `.env`: `COMPOSE_FILE=compose.second.yml` (racing and its daily backup, nothing else). The server itself is
  described once, in `docker-compose.yml`.
- **Two servers on the records can't happen:** the folder that was copied FROM gets a file `MOVED-AWAY`, and `race/run.sh` starts no server on
  such a folder, however it is started. On the main computer compose makes no racing container at all (`docker compose up -d race`
  too), and the watchdog reports one that runs anyway.
- Never set `COMPOSE_FILE=` to nothing: compose then finds no file at all. Back to normal is `COMPOSE_FILE=docker-compose.yml` or no line.

## Once, by hand
1. Main: `docker swarm init --advertise-addr <its LAN address>`; second: the `docker swarm join ...` line it prints; main:
   `docker network create -d overlay --attachable smp-link`. Firewall on the main one, from the second one only: 2377/tcp, 7946/tcp+udp, 4789/udp.
2. Second: a clone of this repo in `~/smp`, `.env` with `COMPOSE_FILE`, `SMP_DATA_DIR`, `SMP_BACKUP_DIR` and the same values as the main
   one for what racing reads (`RACE_*`, `RCON_PASSWORD_RACE`, `*_LIVE`, `SMP_VERSION`, `SMP_OPS`...; `race-move.sh` names the ones that differ,
   never their values). `tools/race-move.sh sync` brings the jar and the private files.
3. Second: `tools/keep-up.sh` every 20 s (a systemd user timer, `loginctl enable-linger`): see its first lines.
4. The key. The main computer has to ask the second one how racing is, restart it, kick a banned player and fetch the backups. Its key may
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
5. Main: `./ops.sh watchdog-schedule` again (adds the daily copy of racing's backup, 05:40).

## Moving (from a third computer that can ssh to both)
    tools/race-move.sh there <main> <second> --key-name racing          only looks; the same with --go does it
    tools/race-move.sh back  <main> <second>                            the way back, with everything driven since
    tools/race-move.sh back  <main> <second> --second-is-dead           when the second one is gone for good: from the newest copy of its backup

Nobody may be online (the script checks): velocity, the gateway and the bot are recreated. It stops racing cleanly, copies the folder,
compares every file's checksum, marks the old folder, starts the other side, recreates those three, and asks from inside the containers
whether everyone finds everyone. If it stops halfway it prints the lines that undo what it did so far. Nothing is deleted.

## After every release
`tools/race-move.sh sync <main> <second> --restart --go`: same commit, jar and private files, then a restart of racing (not while
somebody races). Until then the watchdog says "the second computer runs another smp-polish". New medal times or another change in
`smp/private/polish.yml` need it too (the README's `smppolish reload` then goes into the console on the second computer).

## When the second computer is off
The smp and all other servers go on. `/race/` shows "Racing isn't answering" and lets the player in by itself when it is back; somebody who was
driving gets that line after about 25 seconds. The watchdog sends one message, about the computer.

## Everyday
`./ops.sh race status|list|logs|restart|backup|fetch` and `race-laps` work wherever racing runs, `players ban` kicks there too.
Backups: packed daily on the second one (5 days), fetched daily by the main one into `$SMP_BACKUP_DIR-race` (newest 14, each checked whole),
looked at by the weekly restore drill. Putting one back: stop racing there (`docker compose stop race`), move `race` aside, unpack the
archive into a new `race`, copy `*.jar`, `cache`, `libraries` and `versions` over from the old one, `docker compose up -d`.
