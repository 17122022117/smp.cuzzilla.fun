"""Gateway self-backup (found by the backup restore drill: the gateway DB was in no backup). The DB holds every
Discord ↔ Minecraft name binding (+ bans, uploaded skins next to it): losing it means everyone's identity.

Every BACKUP_HOURS, SQLite's online backup API writes a consistent copy (safe while the gateway writes; copying the
file under WAL is not) to BACKUP_DIR/gateway-<UTC stamp>.db, keeping the newest BACKUP_KEEP; skins are mirrored to
BACKUP_DIR/gateway-skins/, and the newest stats snapshots (stats-*.json: the only off-server copy of the kitpvp arena's
kills/streaks, whose server keeps nothing else worth a world backup) to BACKUP_DIR/gateway-stats/. No BACKUP_DIR = off.
"""
from __future__ import annotations

import asyncio
import logging
import shutil
import sqlite3
import time
from pathlib import Path

log = logging.getLogger("smpgate.backup")


def backup_once(conn: sqlite3.Connection, db_path: str, dest_dir: str, keep: int, now: float | None = None) -> Path:
    dest = Path(dest_dir)
    dest.mkdir(parents=True, exist_ok=True)
    stamp = time.strftime("%Y%m%d-%H%M%S", time.gmtime(now if now is not None else time.time()))
    target = dest / f"gateway-{stamp}.db"
    tmp = target.with_suffix(".db.tmp")
    out = sqlite3.connect(tmp)
    try:
        conn.backup(out)
    finally:
        out.close()
    tmp.replace(target)
    for old in sorted(dest.glob("gateway-*.db"))[:-keep]:
        old.unlink(missing_ok=True)
    skins = Path(db_path).resolve().parent / "skins"
    if skins.is_dir():
        mirror = dest / "gateway-skins"
        mirror.mkdir(exist_ok=True)
        live = {p.name for p in skins.glob("*.png")}
        for p in skins.glob("*.png"):
            m = mirror / p.name
            if not m.exists() or m.stat().st_mtime < p.stat().st_mtime:
                shutil.copy2(p, m)
        for m in mirror.glob("*.png"):          # a skin reset/removed live goes from the mirror too
            if m.name not in live:
                m.unlink()
    snaps = sorted(Path(db_path).resolve().parent.glob("stats-*.json"))
    if snaps:
        sdir = dest / "gateway-stats"
        sdir.mkdir(exist_ok=True)
        for p in snaps:
            shutil.copy2(p, sdir / p.name)
    return target


async def backup_loop(app) -> None:
    cfg = app["cfg"]
    if not cfg.backup_dir:
        return
    while True:
        try:
            path = await asyncio.to_thread(backup_once, app["db"].conn, cfg.db_path, cfg.backup_dir, cfg.backup_keep)
            log.info("gateway backup: %s", path.name)
        except Exception as e:                  # never take the gateway down over a backup
            log.warning("gateway backup failed: %s", e)
        await asyncio.sleep(cfg.backup_hours * 3600)
