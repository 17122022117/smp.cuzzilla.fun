"""SQLite store: Discord ID <-> locked Minecraft name."""
from __future__ import annotations

import os
import secrets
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
-- names freed by rename/forget: never handed to someone else (same name = same offline UUID = same inventory)
CREATE TABLE IF NOT EXISTS retired_names (
    name       TEXT PRIMARY KEY COLLATE NOCASE,
    discord_id TEXT NOT NULL,
    retired_at INTEGER NOT NULL
);
-- the screenshot gallery (gallery.py): files live in <db dir>/gallery/<id>.jpg + <id>.thumb.jpg
CREATE TABLE IF NOT EXISTS shots (
    id         TEXT PRIMARY KEY,
    discord_id TEXT NOT NULL,
    caption    TEXT NOT NULL DEFAULT '',
    server     TEXT NOT NULL DEFAULT 'smp',
    width      INTEGER NOT NULL,
    height     INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    discord_message TEXT
);
CREATE INDEX IF NOT EXISTS shots_by_player ON shots(discord_id, created_at);
-- schematics their owner shares with the others (browse_schem.py). A row = shared; unsharing deletes it, and sharing again makes
-- a new id, so an address from before the unsharing never works again. The files: schematics.py
CREATE TABLE IF NOT EXISTS shared_schematics (
    id         TEXT PRIMARY KEY,
    discord_id TEXT NOT NULL,
    sid        TEXT NOT NULL,
    top        TEXT NOT NULL DEFAULT '[]',
    shared_at  INTEGER NOT NULL,
    UNIQUE (discord_id, sid)
);
"""
# added later; applied with ALTER TABLE when missing
MIGRATIONS = [
    ("skin_model", "ALTER TABLE players ADD COLUMN skin_model TEXT"),
    ("skin_updated", "ALTER TABLE players ADD COLUMN skin_updated INTEGER"),
    # bumped by `players logout`: every session issued before is dead (sessions are signed cookies, so this is the
    # only server-side way to end them)
    ("session_gen", "ALTER TABLE players ADD COLUMN session_gen INTEGER NOT NULL DEFAULT 0"),
    ("skin_copy", "ALTER TABLE players ADD COLUMN skin_copy INTEGER NOT NULL DEFAULT 1"),   # may friends copy it (browse_skins.py)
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
    def __init__(self, path: str, reserved: frozenset | None = None):
        self.reserved = reserved if reserved is not None else names.reserved_from_env(os.environ.get("SMP_OPS", ""))
        self.conn = sqlite3.connect(path, isolation_level=None, check_same_thread=False)
        self.conn.execute("PRAGMA journal_mode=WAL")
        self.conn.execute("PRAGMA busy_timeout=1000")   # sync calls on the event loop: never stall it for long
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
        """Bound to someone else, or retired by someone else (a player may take back their own old name)."""
        row = self.conn.execute("SELECT discord_id FROM players WHERE mc_name=?", (name,)).fetchone()
        if row is not None and row[0] != except_id:
            return True
        row = self.conn.execute("SELECT discord_id FROM retired_names WHERE name=?", (name,)).fetchone()
        return row is not None and row[0] != except_id

    def _unavailable_for_newcomer(self, name: str) -> bool:
        return name.lower() in self.reserved or self.name_taken(name)

    def _retire(self, name: str, discord_id: str) -> None:
        self.conn.execute("INSERT OR REPLACE INTO retired_names (name, discord_id, retired_at) VALUES (?,?,?)",
                          (name, discord_id, int(time.time())))

    def login(self, discord_id: str, discord_username: str) -> Player:
        """Record a login; allocates a locked name on first login."""
        now = int(time.time())
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            p = self.get(discord_id)
            if p is None:
                name = names.allocate(discord_username, self._unavailable_for_newcomer)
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
        """Owner action. The old name is retired (never given to anyone else). Reserved names are allowed here."""
        if not names.is_valid(new_name):
            raise ValueError("invalid Minecraft name (3-16 chars, A-Z a-z 0-9 _)")
        p = self.get(discord_id)
        if p is None:
            raise KeyError(discord_id)
        if new_name == p.mc_name:
            return
        if new_name.lower() == p.mc_name.lower():
            raise ValueError("a case-only rename changes the player's offline UUID: they would lose everything")
        if self.name_taken(new_name, except_id=discord_id):
            raise ValueError("name already taken (or retired by another player)")
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            self._retire(p.mc_name, discord_id)
            self.conn.execute("DELETE FROM retired_names WHERE name=? AND discord_id=?", (new_name, discord_id))
            self.conn.execute("UPDATE players SET mc_name=? WHERE discord_id=?", (new_name, discord_id))
            self.conn.execute("COMMIT")
        except BaseException:
            self.conn.execute("ROLLBACK")
            raise

    def set_banned(self, discord_id: str, banned: bool) -> None:
        cur = self.conn.execute("UPDATE players SET banned=? WHERE discord_id=?", (int(banned), discord_id))
        if cur.rowcount == 0:
            raise KeyError(discord_id)

    def delete(self, discord_id: str) -> None:
        """Forget a player. Refused for a banned one (forgetting would lift the ban); the name is retired."""
        p = self.get(discord_id)
        if p is None:
            return
        if p.banned:
            raise ValueError("player is banned: unban first if you really mean to forget them (that lifts the ban)")
        self.conn.execute("BEGIN IMMEDIATE")
        try:
            self._retire(p.mc_name, discord_id)
            self.conn.execute("DELETE FROM players WHERE discord_id=?", (discord_id,))
            self.conn.execute("DELETE FROM shots WHERE discord_id=?", (discord_id,))   # files: cli forget
            self.conn.execute("DELETE FROM shared_schematics WHERE discord_id=?", (discord_id,))
            self.conn.execute("COMMIT")
        except BaseException:
            self.conn.execute("ROLLBACK")
            raise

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

    def worn_skins(self) -> list[tuple[str, str, str, int, int]]:
        """Like skins(), newest first, with the wearer's "friends may copy it"."""
        return list(self.conn.execute(
            "SELECT discord_id, mc_name, skin_model, skin_updated, skin_copy FROM players"
            " WHERE skin_model IS NOT NULL AND banned=0 ORDER BY skin_updated DESC, mc_name"))

    def skin_copy(self, discord_id: str) -> bool:
        row = self.conn.execute("SELECT skin_copy FROM players WHERE discord_id=?", (discord_id,)).fetchone()
        return bool(row[0]) if row else True

    def set_skin_copy(self, discord_id: str, yes: bool) -> None:
        self.conn.execute("UPDATE players SET skin_copy=? WHERE discord_id=?", (int(yes), discord_id))

    def session_gen(self, discord_id: str) -> int:
        row = self.conn.execute("SELECT session_gen FROM players WHERE discord_id=?", (discord_id,)).fetchone()
        return int(row[0]) if row else 0

    def end_sessions(self, discord_id: str) -> None:
        self.conn.execute("UPDATE players SET session_gen = session_gen + 1 WHERE discord_id=?", (discord_id,))

    # ------------------------------------------------------------ gallery
    def add_shot(self, shot_id: str, discord_id: str, caption: str, server: str, width: int, height: int,
                 created_at: int | None = None) -> None:
        self.conn.execute("INSERT INTO shots (id, discord_id, caption, server, width, height, created_at) "
                          "VALUES (?, ?, ?, ?, ?, ?, ?)",
                          (shot_id, discord_id, caption, server, width, height, created_at or int(time.time())))

    _SHOT = ("SELECT s.id, s.discord_id, p.mc_name, s.caption, s.server, s.width, s.height, s.created_at, "
             "s.discord_message FROM shots s JOIN players p ON p.discord_id = s.discord_id")

    def shot(self, shot_id: str) -> dict | None:
        row = self.conn.execute(self._SHOT + " WHERE s.id=? AND p.banned=0", (shot_id,)).fetchone()
        return self._shot(row)

    def shots(self, mc_name: str | None = None, before: int | None = None, limit: int = 60) -> list[dict]:
        """Newest first; banned players' shots are hidden (not deleted: an unban brings them back)."""
        sql, args = self._SHOT + " WHERE p.banned=0", []
        if mc_name:
            sql += " AND p.mc_name=?"
            args.append(mc_name)
        if before:
            sql += " AND s.created_at<?"
            args.append(before)
        sql += " ORDER BY s.created_at DESC, s.id LIMIT ?"
        args.append(limit)
        return [self._shot(r) for r in self.conn.execute(sql, args)]

    def shots_since(self, discord_id: str, since: int) -> list[int]:
        """Upload times (newest first) of one player since `since`: the rate limits."""
        return [r[0] for r in self.conn.execute(
            "SELECT created_at FROM shots WHERE discord_id=? AND created_at>=? ORDER BY created_at DESC", (discord_id, since))]

    def set_shot_message(self, shot_id: str, message_id: str | None) -> None:
        self.conn.execute("UPDATE shots SET discord_message=? WHERE id=?", (message_id, shot_id))

    def delete_shot(self, shot_id: str) -> None:
        self.conn.execute("DELETE FROM shots WHERE id=?", (shot_id,))

    # ------------------------------------------------------------ shared schematics
    def share_schematic(self, discord_id: str, sid: str, top: str) -> None:
        """Shared already = nothing changes (the same id stays)."""
        self.conn.execute("INSERT INTO shared_schematics (id, discord_id, sid, top, shared_at) VALUES (?,?,?,?,?) "
                          "ON CONFLICT (discord_id, sid) DO NOTHING",
                          (secrets.token_hex(8), discord_id, sid, top, int(time.time())))

    def unshare_schematic(self, discord_id: str, sid: str) -> None:
        self.conn.execute("DELETE FROM shared_schematics WHERE discord_id=? AND sid=?", (discord_id, sid))

    def own_shares(self, discord_id: str) -> set[str]:
        return {r[0] for r in self.conn.execute("SELECT sid FROM shared_schematics WHERE discord_id=?", (discord_id,))}

    _SHARED = ("SELECT s.id, s.discord_id, s.sid, s.top, s.shared_at, p.mc_name FROM shared_schematics s "
               "JOIN players p ON p.discord_id = s.discord_id WHERE p.banned=0")

    def shared_schematics(self) -> list[dict]:
        """Newest first; a banned player's are hidden."""
        return [self._shared(r) for r in self.conn.execute(self._SHARED + " ORDER BY s.shared_at DESC, s.rowid DESC")]

    def shared_schematic(self, share_id: str) -> dict | None:
        row = self.conn.execute(self._SHARED + " AND s.id=?", (share_id,)).fetchone()
        return self._shared(row) if row else None

    @staticmethod
    def _shared(row) -> dict:
        return dict(zip(("id", "discord_id", "sid", "top", "shared_at", "mc_name"), row))

    @staticmethod
    def _shot(row) -> dict | None:
        if row is None:
            return None
        keys = ("id", "discord_id", "mc_name", "caption", "server", "width", "height", "created_at", "discord_message")
        return dict(zip(keys, row))

    def close(self) -> None:
        self.conn.close()
