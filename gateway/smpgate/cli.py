"""Admin CLI.  docker compose exec gateway python -m smpgate.cli <command>

  list                      show all players
  rename <who> <new_name>   change a player's locked MC name
  ban <who> / unban <who>   block or allow a player (kicked within RECHECK_SECONDS)
  forget <who>              delete the record + their screenshots, schematics, skin (fresh name on next login)
  skin-reset <who>          remove a player's uploaded skin
  logout <who>              end every login session of a player (they click "Enter" again)
  loadtest <n>              create n bot accounts (loadbot1..n) and print their session cookies (one per line);
                            they only count as members while LOADTEST_UNTIL (in .env) is in the future
  loadtest-clean            delete every bot account
  gallery [who]             the newest 30 screenshots (of one player)
  gallery-delete <id>       delete a screenshot (and the bot's post about it in the Discord)
  gallery-archive           launch day: move every screenshot (files + an index.json) to <db dir>/archive/gallery-<time>/
                            and empty the gallery; the Discord posts stay up

<who> = Discord user ID or current MC name.
"""
from __future__ import annotations

import os
import sys
import time
from pathlib import Path

from .db import DB


def forget_files(db_dir: Path, discord_id: str, shot_ids: list[str]) -> None:
    """What a forgotten player leaves on disk: their screenshots, schematics and skin (the backups' removed/ copies
    age out on their own)."""
    from . import schematics
    for sid in shot_ids:
        for name in (f"{sid}.jpg", f"{sid}.thumb.jpg"):
            (db_dir / "gallery" / name).unlink(missing_ok=True)
    schematics.forget(db_dir, discord_id)
    if discord_id.isdigit():
        (db_dir / "skins" / f"{discord_id}.png").unlink(missing_ok=True)


def archive_gallery(db: DB, db_dir: Path, now: float | None = None) -> tuple[int, Path | None]:
    """Move every screenshot out of the gallery (test phase → season, owner 2026-12-13). Files first, then the rows,
    so a crash halfway leaves the rest in the gallery (run it again) and never a row without its file."""
    import json
    rows = [dict(zip(("id", "discord_id", "caption", "server", "width", "height", "created_at", "discord_message"), r))
            for r in db.conn.execute("SELECT id, discord_id, caption, server, width, height, created_at, discord_message "
                                     "FROM shots ORDER BY created_at")]
    if not rows:
        return 0, None
    dest = db_dir / "archive" / ("gallery-" + time.strftime("%Y%m%d-%H%M%S", time.gmtime(time.time() if now is None else now)))
    dest.mkdir(parents=True, exist_ok=True)
    index = dest / "index.json"
    old = json.loads(index.read_text()) if index.exists() else []
    index.write_text(json.dumps(old + rows, indent=1))
    src = db_dir / "gallery"
    for r in rows:
        for name in (f"{r['id']}.jpg", f"{r['id']}.thumb.jpg"):
            if (src / name).exists():
                os.replace(src / name, dest / name)
        db.delete_shot(r["id"])
    return len(rows), dest


def _unpost(message_id: str) -> bool:
    """Ask the bot to delete its #general post about a screenshot."""
    import json
    import urllib.request
    secret = os.environ.get("BOT_EVENT_SECRET", "")
    if not secret:
        return False
    req = urllib.request.Request(os.environ.get("BOT_URL", "http://bot:8090").rstrip("/") + "/event",
                                 data=json.dumps({"type": "gallery-delete", "message_id": message_id}).encode(),
                                 headers={"X-SMP-Secret": secret, "Content-Type": "application/json"})
    try:
        return urllib.request.urlopen(req, timeout=20).status in (200, 204)
    except Exception:  # noqa: BLE001
        return False


def main(argv: list[str]) -> int:
    if not argv or argv[0] in ("-h", "--help", "help"):
        print(__doc__)
        return 0
    db = DB(os.environ.get("DB_PATH", "/data/gateway.db"))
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
    if cmd == "gallery" and len(args) <= 1:
        who = db.find(args[0]) if args else None
        if args and who is None:
            print(f"no player matching {args[0]!r}")
            return 1
        shots = db.shots(who.mc_name if who else None, limit=30)
        for sh in shots:
            when = time.strftime("%Y-%m-%d %H:%M", time.localtime(sh["created_at"]))
            print(f"{sh['id']}  {when}  {sh['mc_name']:<16} {sh['caption']}")
        print(f"{len(shots)} screenshot(s) (newest first; banned players' are hidden)")
        return 0
    if cmd == "gallery-delete" and len(args) == 1:
        sh = db.shot(args[0]) or next((dict(zip(("id", "discord_message"), r)) for r in db.conn.execute(
            "SELECT id, discord_message FROM shots WHERE id=?", (args[0],))), None)
        if sh is None:
            print(f"no screenshot {args[0]!r}")
            return 1
        db.delete_shot(sh["id"])
        d = Path(os.environ.get("DB_PATH", "/data/gateway.db")).resolve().parent / "gallery"
        for name in (f"{sh['id']}.jpg", f"{sh['id']}.thumb.jpg"):
            (d / name).unlink(missing_ok=True)
        print(f"screenshot {sh['id']} deleted" + ("" if not sh.get("discord_message") else
              (" and its Discord post" if _unpost(sh["discord_message"]) else "; the Discord post is still up (bot unreachable)")))
        return 0
    if cmd == "gallery-archive" and not args:
        n, dest = archive_gallery(db, Path(os.environ.get("DB_PATH", "/data/gateway.db")).resolve().parent)
        print(f"{n} screenshot(s) archived to {dest}" if n else "the gallery is already empty")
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
                (Path(os.environ.get("DB_PATH", "/data/gateway.db")).resolve().parent / "skins" / f"{p.discord_id}.png").unlink(missing_ok=True)
                db.set_skin(p.discord_id, None)
                print(f"skin of {p.mc_name} removed")
            elif cmd == "logout":
                db.end_sessions(p.discord_id)
                print(f"every session of {p.mc_name} ended (they log in again with one click; open games are not kicked)")
            elif cmd == "forget":
                shots = [r[0] for r in db.conn.execute("SELECT id FROM shots WHERE discord_id=?", (p.discord_id,))]
                db.delete(p.discord_id)
                forget_files(Path(os.environ.get("DB_PATH", "/data/gateway.db")).resolve().parent, p.discord_id, shots)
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
