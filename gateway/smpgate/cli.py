"""Admin CLI.  docker compose exec gateway python -m smpgate.cli <command>

  list                      show all players
  rename <who> <new_name>   change a player's locked MC name
  ban <who> / unban <who>   block or allow a player (kicked within RECHECK_SECONDS)
  forget <who>              delete the record (they get a fresh name on next login)
  skin-reset <who>          remove a player's uploaded skin
  logout <who>              end every login session of a player (they click "Enter" again)
  loadtest <n>              create n bot accounts (loadbot1..n) and print their session cookies (one per line);
                            they only count as members while LOADTEST_UNTIL (in .env) is in the future
  loadtest-clean            delete every bot account

<who> = Discord user ID or current MC name.
"""
from __future__ import annotations

import os
import sys
import time

from .db import DB


def main(argv: list[str]) -> int:
    db = DB(os.environ.get("DB_PATH", "/data/gateway.db"))
    if not argv or argv[0] in ("-h", "--help", "help"):
        print(__doc__)
        return 0
    cmd, args = argv[0], argv[1:]
    if cmd == "list":
        players = db.all()
        print(f"{'MC NAME':<17}{'DISCORD':<26}{'DISCORD ID':<21}{'LAST LOGIN':<17}BANNED")
        for p in players:
            last = time.strftime("%Y-%m-%d %H:%M", time.localtime(p.last_login))
            print(f"{p.mc_name:<17}{p.discord_username:<26}{p.discord_id:<21}{last:<17}{'yes' if p.banned else ''}")
        print(f"{len(players)} player(s)")
        return 0
    if cmd == "loadtest" and len(args) == 1 and args[0].isdigit() and 1 <= int(args[0]) <= 20:
        from . import sessions
        secret = os.environ.get("SESSION_SECRET", "")
        if len(secret) < 32:
            print("SESSION_SECRET missing")
            return 1
        for i in range(1, int(args[0]) + 1):
            uid = f"loadtest-{i}"
            p = db.get(uid) or db.login(uid, f"loadbot{i}")
            print(f"{p.mc_name} {sessions.sign(secret, 'session', {'uid': uid})}")
        return 0
    if cmd == "loadtest-clean":
        n = 0
        for p in db.all():
            if p.discord_id.startswith("loadtest-"):
                db.delete(p.discord_id)
                n += 1
        print(f"removed {n} bot account(s)")
        return 0
    if cmd in ("rename", "ban", "unban", "forget", "skin-reset", "logout"):
        need = 2 if cmd == "rename" else 1
        if len(args) != need:
            print(__doc__)
            return 2
        p = db.find(args[0])
        if p is None:
            print(f"no player matching {args[0]!r}")
            return 1
        try:
            if cmd == "rename":
                db.rename(p.discord_id, args[1])
                print(f"{p.mc_name} -> {args[1]} (takes effect on their next join)")
                print("note: offline UUID changes with the name, so inventory, ender chest, advancements and stats stay"
                      f" with {p.mc_name!r} (move world/playerdata/<uuid>.dat by hand if needed). The old name is retired.")
            elif cmd == "skin-reset":
                from pathlib import Path
                (Path(os.environ.get("DB_PATH", "/data/gateway.db")).resolve().parent / "skins" / f"{p.discord_id}.png").unlink(missing_ok=True)
                db.set_skin(p.discord_id, None)
                print(f"skin of {p.mc_name} removed")
            elif cmd == "logout":
                db.end_sessions(p.discord_id)
                print(f"every session of {p.mc_name} ended (they log in again with one click; open games are not kicked)")
            elif cmd == "forget":
                db.delete(p.discord_id)
                print(f"forgot {p.mc_name} (the name stays retired: nobody else will get it)")
            else:
                db.set_banned(p.discord_id, cmd == "ban")
                print(f"{p.mc_name} {'banned' if cmd == 'ban' else 'unbanned'}")
        except ValueError as e:
            print(f"error: {e}")
            return 1
        return 0
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
