"""Bound Minecraft name for a Discord user, read from the gateway's SQLite DB (read-only connection)."""
from __future__ import annotations

import logging
import sqlite3

log = logging.getLogger("smpbot.names")


def bound_name(db_path: str, discord_id: int | str) -> str | None:
    try:
        conn = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=2)
        try:
            row = conn.execute("SELECT mc_name FROM players WHERE discord_id=? AND NOT banned", (str(discord_id),)).fetchone()
        finally:
            conn.close()
    except sqlite3.Error as e:
        log.warning("gateway DB lookup failed: %s", e)
        return None
    return row[0] if row else None
