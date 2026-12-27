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


class Unreadable(Exception):
    """The gateway DB can't be read: nobody can be told apart (banned, bound, unbound)."""


def lookup_checked(db_path: str, discord_id: int | str) -> tuple[str, bool] | None:
    """(bound name, banned), None when unbound; raises Unreadable when the DB can't be read."""
    row, ok = _query(db_path, "SELECT mc_name, banned FROM players WHERE discord_id=?", (str(discord_id),))
    if not ok:
        raise Unreadable(db_path)
    return (row[0], bool(row[1])) if row else None


def lookup(db_path: str, discord_id: int | str) -> tuple[str, bool] | None:
    """(bound name, banned) for a Discord user, None when unbound (or the DB can't be read)."""
    try:
        return lookup_checked(db_path, discord_id)
    except Unreadable:
        return None


def bound_name(db_path: str, discord_id: int | str) -> str | None:
    found = lookup(db_path, discord_id)
    return found[0] if found and not found[1] else None


def discord_id_of(db_path: str, name: str) -> int | None:
    """The Discord user bound to this Minecraft name (any case); None when nobody is, they're banned, or no DB."""
    row, _ = _query(db_path, "SELECT discord_id, banned FROM players WHERE lower(mc_name)=lower(?)", (name,))
    return int(row[0]) if row and not row[1] and str(row[0]).isdigit() else None


# letters the Minecraft font draws like Latin ones (Cyrillic, Greek): a nickname built from them reads as a player's name
_CONFUSABLE = str.maketrans({
    "а": "a", "в": "b", "е": "e", "ё": "e", "к": "k", "м": "m", "н": "h", "о": "o", "р": "p", "с": "c", "т": "t",
    "у": "y", "х": "x", "і": "i", "ї": "i", "ј": "j", "ѕ": "s", "ԁ": "d", "ԛ": "q", "ԝ": "w", "һ": "h", "ӏ": "l",
    "α": "a", "β": "b", "ε": "e", "η": "n", "ι": "i", "κ": "k", "ν": "v", "ο": "o", "ρ": "p", "τ": "t", "υ": "u",
    "χ": "x", "ɡ": "g", "ı": "i",
})


def skeleton(name: str) -> str:
    """What a name looks like: NFKC (fullwidth, math letters), case-folded, look-alikes mapped, only [a-z0-9_] kept."""
    import unicodedata
    s = unicodedata.normalize("NFKC", name or "").casefold().translate(_CONFUSABLE)
    s = unicodedata.normalize("NFKD", s)
    return "".join(c for c in s if c.isascii() and (c.isalnum() or c == "_"))


def is_player_name(db_path: str, name: str) -> bool:
    """True when `name` looks like some player's bound name (case, width and look-alike letters ignored), or when the DB
    can't be read (assume taken)."""
    try:
        conn = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True, timeout=2)
        try:
            rows = conn.execute("SELECT mc_name FROM players").fetchall()
        finally:
            conn.close()
    except sqlite3.Error as e:
        log.warning("gateway DB lookup failed: %s", e)
        return True
    want = skeleton(name)
    return bool(want) and any(skeleton(r[0]) == want for r in rows)
