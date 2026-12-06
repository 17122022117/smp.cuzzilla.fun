"""Bound Minecraft name for a Discord user, read from the gateway's SQLite DB (read-only connection)."""
from __future__ import annotations

import logging
import sqlite3

log = logging.getLogger("smpbot.names")


def _query(db_path: str, sql: str, args: tuple):
    try:
        conn = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=2)
        try:
            return conn.execute(sql, args).fetchone(), True
        finally:
            conn.close()
    except sqlite3.Error as e:
        log.warning("gateway DB lookup failed: %s", e)
        return None, False


def lookup(db_path: str, discord_id: int | str) -> tuple[str, bool] | None:
    """(bound name, banned) for a Discord user, None when unbound (or the DB can't be read)."""
    row, _ = _query(db_path, "SELECT mc_name, banned FROM players WHERE discord_id=?", (str(discord_id),))
    return (row[0], bool(row[1])) if row else None


def bound_name(db_path: str, discord_id: int | str) -> str | None:
    found = lookup(db_path, discord_id)
    return found[0] if found and not found[1] else None


def is_player_name(db_path: str, name: str) -> bool:
    """True when `name` is some player's bound name (case-insensitive), or when the DB can't be read (assume taken)."""
    row, ok = _query(db_path, "SELECT 1 FROM players WHERE mc_name=? COLLATE NOCASE", (name,))
    return row is not None or not ok
