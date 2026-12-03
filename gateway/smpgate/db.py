"""SQLite store: Discord ID <-> locked Minecraft name."""
from __future__ import annotations

import sqlite3
import time
from dataclasses import dataclass

from . import names

SCHEMA = """
CREATE TABLE IF NOT EXISTS players (
    discord_id       TEXT PRIMARY KEY,
    discord_username TEXT NOT NULL,
    mc_name          TEXT NOT NULL UNIQUE COLLATE NOCASE,
    banned           INTEGER NOT NULL DEFAULT 0,
    created_at       INTEGER NOT NULL,
    last_login       INTEGER NOT NULL
);
"""
# added later; applied with ALTER TABLE when missing
MIGRATIONS = [
    ("skin_model", "ALTER TABLE players ADD COLUMN skin_model TEXT"),
    ("skin_updated", "ALTER TABLE players ADD COLUMN skin_updated INTEGER"),
]


@dataclass
class Player:
    discord_id: str
    discord_username: str
    mc_name: str
    banned: bool
    created_at: int
    last_login: int


class DB:
    def __init__(self, path: str):
        self.conn = sqlite3.connect(path, isolation_level=None, check_same_thread=False)
        self.conn.execute("PRAGMA journal_mode=WAL")
        self.conn.execute("PRAGMA busy_timeout=5000")
        self.conn.executescript(SCHEMA)
        cols = {r[1] for r in self.conn.execute("PRAGMA table_info(players)")}
        for col, sql in MIGRATIONS:
            if col not in cols:
                self.conn.execute(sql)

    def _row(self, row) -> Player | None:
        if row is None:
            return None
        return Player(row[0], row[1], row[2], bool(row[3]), row[4], row[5])

    def get(self, discord_id: str) -> Player | None:
        return self._row(self.conn.execute(
            "SELECT discord_id, discord_username, mc_name, banned, created_at, last_login FROM players WHERE discord_id=?",
            (discord_id,)).fetchone())

    def find(self, ident: str) -> Player | None:
        """Look up by Discord ID or MC name (case-insensitive)."""
        return self.get(ident) or self._row(self.conn.execute(
            "SELECT discord_id, discord_username, mc_name, banned, created_at, last_login FROM players WHERE mc_name=?",
            (ident,)).fetchone())

    def name_taken(self, name: str, except_id: str | None = None) -> bool:
        row = self.conn.execute("SELECT discord_id FROM players WHERE mc_name=?", (name,)).fetchone()
        return row is not None and row[0] != except_id

    def login(self, discord_id: str, discord_username: str) -> Player:
        """Record a login; allocates a locked name on first login."""
        now = int(time.time())
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            p = self.get(discord_id)
            if p is None:
                name = names.allocate(discord_username, self.name_taken)
                self.conn.execute(
                    "INSERT INTO players (discord_id, discord_username, mc_name, banned, created_at, last_login)"
                    " VALUES (?,?,?,0,?,?)", (discord_id, discord_username, name, now, now))
            else:
                self.conn.execute("UPDATE players SET discord_username=?, last_login=? WHERE discord_id=?",
                                  (discord_username, now, discord_id))
            self.conn.execute("COMMIT")
        except BaseException:
            self.conn.execute("ROLLBACK")
            raise
        return self.get(discord_id)  # type: ignore[return-value]

    def rename(self, discord_id: str, new_name: str) -> None:
        if not names.is_valid(new_name):
            raise ValueError("invalid Minecraft name (3-16 chars, A-Z a-z 0-9 _)")
        if self.name_taken(new_name, except_id=discord_id):
            raise ValueError("name already taken")
        cur = self.conn.execute("UPDATE players SET mc_name=? WHERE discord_id=?", (new_name, discord_id))
        if cur.rowcount == 0:
            raise KeyError(discord_id)

    def set_banned(self, discord_id: str, banned: bool) -> None:
        cur = self.conn.execute("UPDATE players SET banned=? WHERE discord_id=?", (int(banned), discord_id))
        if cur.rowcount == 0:
            raise KeyError(discord_id)

    def delete(self, discord_id: str) -> None:
        self.conn.execute("DELETE FROM players WHERE discord_id=?", (discord_id,))

    def all(self) -> list[Player]:
        rows = self.conn.execute(
            "SELECT discord_id, discord_username, mc_name, banned, created_at, last_login FROM players ORDER BY mc_name")
        return [self._row(r) for r in rows]  # type: ignore[misc]

    # ------------------------------------------------------------ skins
    def set_skin(self, discord_id: str, model: str | None) -> None:
        """model None = no skin."""
        self.conn.execute("UPDATE players SET skin_model=?, skin_updated=? WHERE discord_id=?",
                          (model, int(time.time()) if model else None, discord_id))

    def skins(self) -> list[tuple[str, str, str, int]]:
        """(discord_id, mc_name, model, updated) for players with a skin."""
        return list(self.conn.execute(
            "SELECT discord_id, mc_name, skin_model, skin_updated FROM players WHERE skin_model IS NOT NULL AND banned=0"))
