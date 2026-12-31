"""Gateway self-backup (found by the backup restore drill: the gateway DB was in no backup). The DB holds every
Discord ↔ Minecraft name binding (+ bans, uploaded skins next to it): losing it means everyone's identity.

Every BACKUP_HOURS, SQLite's online backup API writes a consistent copy (safe while the gateway writes; copying the
file under WAL is not) to BACKUP_DIR/gateway-<UTC stamp>.db (0600), keeping the newest BACKUP_KEEP (≥ 1) plus the last copy of each of the last
14 days; a copy with less than half the players of any kept copy prunes nothing. No copy at startup when the newest is
younger than BACKUP_HOURS (a crash loop must not rotate the good copies out). Skins are mirrored to
BACKUP_DIR/gateway-skins/ (removed ones move to removed/, never deleted), screenshots to gateway-gallery/ and
schematics to gateway-schematics/<discord id>/ (deleted ones wait in removed/ for DAILY_DAYS), and the stats snapshots (stats-*.json: the only
off-server copy of the kitpvp arena's kills/streaks and Brawl's wins) to a dated BACKUP_DIR/gateway-stats/<day>/. No BACKUP_DIR = off.
"""
from __future__ import annotations

import asyncio
import logging
import os
import shutil
import sqlite3
import time
from pathlib import Path

log = logging.getLogger("smpgate.backup")


DAILY_DAYS = 14          # besides the newest `keep`, the last copy of each day is kept this long
DROP_GUARD = 0.5         # a copy with fewer than half the players of any kept copy prunes nothing (data loss?)


def _players(path: Path) -> int | None:
    try:
        c = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
        try:
            return c.execute("SELECT COUNT(*) FROM players").fetchone()[0]
        finally:
            c.close()
    except sqlite3.Error:
        return None


def _prune(dest: Path, keep: int, now: float) -> None:
    copies = sorted(dest.glob("gateway-*.db"))           # names sort by time (UTC stamp)
    keepers = set(copies[-keep:])
    cutoff = time.strftime("%Y%m%d", time.gmtime(now - DAILY_DAYS * 86400))
    by_day: dict[str, Path] = {}
    for p in copies:
        day = p.name[len("gateway-"):len("gateway-") + 8]
        if day >= cutoff:
            by_day[day] = p                              # last copy of that day wins
    keepers |= set(by_day.values())
    for p in copies:
        if p not in keepers:
            p.unlink(missing_ok=True)


def backup_once(conn: sqlite3.Connection, db_path: str, dest_dir: str, keep: int, now: float | None = None) -> Path:
    now = now if now is not None else time.time()
    keep = max(1, keep)
    dest = Path(dest_dir)
    dest.mkdir(parents=True, exist_ok=True)
    stamp = time.strftime("%Y%m%d-%H%M%S", time.gmtime(now))
    target = dest / f"gateway-{stamp}.db"
    tmp = target.with_suffix(".db.tmp")
    previous = sorted(dest.glob("gateway-*.db"))
    try:
        out = sqlite3.connect(tmp)
        try:
            conn.backup(out)
        finally:
            out.close()
        tmp.chmod(0o600)                                 # Discord IDs: not world-readable
        tmp.replace(target)
    finally:
        tmp.unlink(missing_ok=True)
    before, after = max((_players(p) or 0 for p in previous), default=0), _players(target)
    if after is not None and before >= 4 and after < before * DROP_GUARD:
        log.warning("gateway backup: %s has %d players, an older copy %d: keeping every copy (data loss? delete old "
                    "copies by hand once it's understood)", target.name, after, before)
    else:
        _prune(dest, keep, now)
    skins = Path(db_path).resolve().parent / "skins"
    if skins.is_dir():
        mirror = dest / "gateway-skins"
        removed = mirror / "removed"
        removed.mkdir(parents=True, exist_ok=True)
        live = {p.name for p in skins.glob("*.png")}
        for p in skins.glob("*.png"):
            m = mirror / p.name
            if not m.exists() or m.stat().st_mtime < p.stat().st_mtime:
                shutil.copy2(p, m)
        for m in mirror.glob("*.png"):          # reset/removed live: out of the mirror, but kept aside (not deleted)
            if m.name not in live:
                m.replace(removed / m.name)
    shots = Path(db_path).resolve().parent / "gallery"
    if shots.is_dir():                          # screenshots: deleted ones wait in removed/ for DAILY_DAYS, then go
        mirror = dest / "gateway-gallery"
        removed = mirror / "removed"
        removed.mkdir(parents=True, exist_ok=True)
        live = {p.name for p in shots.glob("*.jpg")}
        for p in shots.glob("*.jpg"):
            if not (mirror / p.name).exists():
                shutil.copy2(p, mirror / p.name)
        for m in mirror.glob("*.jpg"):
            if m.name not in live:
                m.replace(removed / m.name)
                os.utime(removed / m.name, (now, now))
        for m in removed.glob("*.jpg"):
            if now - m.stat().st_mtime > DAILY_DAYS * 86400:
                m.unlink(missing_ok=True)
    _mirror_schematics(Path(db_path).resolve().parent / "schematics", dest / "gateway-schematics", now)
    snaps = sorted(Path(db_path).resolve().parent.glob("stats-*.json"))
    if snaps:
        sdir = dest / "gateway-stats" / stamp[:8]        # one dated copy per day: a bad snapshot can't overwrite history
        sdir.mkdir(parents=True, exist_ok=True)
        for p in snaps:
            shutil.copy2(p, sdir / p.name)
        days = sorted(d for d in (dest / "gateway-stats").iterdir() if d.is_dir())
        for d in days[:-DAILY_DAYS]:
            shutil.rmtree(d, ignore_errors=True)
    return target


def _mirror_schematics(live_root: Path, mirror: Path, now: float) -> None:
    """<discord id>/<id>.nbt + .json, copied when new or changed; ones gone from the live dir (deleted, forgotten) move
    to removed/<discord id>/ and are deleted DAILY_DAYS later."""
    if not live_root.is_dir():
        return
    removed = mirror / "removed"
    removed.mkdir(parents=True, exist_ok=True)
    live = set()
    for p in live_root.glob("*/*"):
        if not p.parent.name.isdigit() or p.suffix not in (".nbt", ".json"):
            continue                                     # *.tmp mid-write, stray files
        rel = p.relative_to(live_root)
        live.add(rel)
        m = mirror / rel
        if not m.exists() or m.stat().st_mtime < p.stat().st_mtime:
            m.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(p, m)
    for m in mirror.glob("*/*"):
        rel = m.relative_to(mirror)
        if rel.parts[0] == "removed" or rel in live:
            continue
        gone = removed / rel
        gone.parent.mkdir(parents=True, exist_ok=True)
        m.replace(gone)
        os.utime(gone, (now, now))
    for m in removed.glob("*/*"):
        if now - m.stat().st_mtime > DAILY_DAYS * 86400:
            m.unlink(missing_ok=True)
    for d in list(mirror.iterdir()) + list(removed.iterdir()):
        if d.is_dir() and d != removed and not any(d.iterdir()):
            d.rmdir()


def seconds_until_due(dest_dir: str, hours: float, now: float | None = None) -> float:
    """0 when no copy is younger than `hours`; else how long to wait. A restart (or a crash loop) must not make a
    fresh copy each time: after a data loss that would rotate the good copies out."""
    now = now if now is not None else time.time()
    newest = max((p.stat().st_mtime for p in Path(dest_dir).glob("gateway-*.db")), default=0)
    return max(0.0, newest + hours * 3600 - now)


async def backup_loop(app) -> None:
    cfg = app["cfg"]
    if not cfg.backup_dir:
        return
    wait = seconds_until_due(cfg.backup_dir, cfg.backup_hours)
    if wait:
        log.info("gateway backup: newest copy is recent, next in %.0f min", wait / 60)
        await asyncio.sleep(wait)
    while True:
        try:
            path = await asyncio.to_thread(backup_once, app["db"].conn, cfg.db_path, cfg.backup_dir, cfg.backup_keep)
            log.info("gateway backup: %s", path.name)
        except Exception as e:                  # never take the gateway down over a backup
            log.warning("gateway backup failed: %s", e)
        await asyncio.sleep(cfg.backup_hours * 3600)
