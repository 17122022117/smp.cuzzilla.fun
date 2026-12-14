"""Minimal async Source RCON client (one persistent connection, reconnects on failure)."""
from __future__ import annotations

import asyncio
import struct


class RconError(Exception):
    pass


def packet(req_id: int, kind: int, body: str) -> bytes:
    data = struct.pack("<ii", req_id, kind) + body.encode("utf-8") + b"\x00\x00"
    return struct.pack("<i", len(data)) + data


SPLIT = 4096   # Minecraft's RCON reply chunk size


class Rcon:
    def __init__(self, host: str, port: int, password: str, timeout: float = 5.0):
        self.host, self.port, self.password, self.timeout = host, port, password, timeout
        self.quiet_until = 0.0          # smpbot.main.relay: a host that does not exist is left alone for a minute
        self._r: asyncio.StreamReader | None = None
        self._w: asyncio.StreamWriter | None = None
        self._lock = asyncio.Lock()
        self._id = 0

    async def _read(self) -> tuple[int, int, str]:
        n = struct.unpack("<i", await self._r.readexactly(4))[0]
        if not 10 <= n <= 1 << 16:
            raise RconError(f"bad packet length {n}")
        data = await self._r.readexactly(n)
        req_id, kind = struct.unpack("<ii", data[:8])
        return req_id, kind, data[8:-2].decode("utf-8", "replace")

    async def _connect(self) -> None:
        self._r, self._w = await asyncio.wait_for(asyncio.open_connection(self.host, self.port), self.timeout)
        self._w.write(packet(1, 3, self.password))
        await self._w.drain()
        req_id, _, _ = await asyncio.wait_for(self._read(), self.timeout)
        if req_id == -1:
            self.close()
            raise RconError("RCON password rejected")

    def close(self) -> None:
        if self._w:
            self._w.close()
        self._r = self._w = None

    async def command(self, cmd: str) -> str:
        """Run one command. Only the connection is retried: once the command is written it is never sent again (a lag
        spike longer than the timeout used to make a chat line show up twice). A reply split into full 4096-byte packets is read whole,
        so a long (split) reply can't shift every later reply by one."""
        async with self._lock:
            for attempt in (1, 2):
                try:
                    # a connection the server already closed (restart) is replaced BEFORE anything is written
                    if self._w is None or self._w.is_closing() or self._r.at_eof():
                        self.close()
                        await self._connect()
                    break
                except RconError:
                    self.close()                 # never keep a half-authenticated or desynced connection
                    raise
                except (OSError, asyncio.TimeoutError, asyncio.IncompleteReadError, struct.error) as e:
                    self.close()
                    if attempt == 2:
                        raise RconError(f"RCON unavailable: {e!r}") from e
            try:
                return await asyncio.wait_for(self._exchange(cmd), self.timeout)
            except RconError:
                self.close()                     # a malformed reply: every later one would be off, start over
                raise
            except (OSError, asyncio.TimeoutError, asyncio.IncompleteReadError, struct.error) as e:
                self.close()
                raise RconError(f"RCON reply lost (the command may have run): {e!r}") from e

    async def _exchange(self, cmd: str) -> str:
        # Minecraft splits a long reply into 4096-byte packets with the command's id, and closes the connection on any
        # packet type it doesn't know (so no end-marker packet): a full-size packet means "more may follow".
        self._id = self._id % 1_000_000 + 2
        cid = self._id
        self._w.write(packet(cid, 2, cmd))
        await self._w.drain()
        parts: list[str] = []
        while True:
            if not parts:
                req_id, _, body = await self._read()
            else:
                try:
                    req_id, _, body = await asyncio.wait_for(self._read(), 0.3)
                except asyncio.TimeoutError:
                    return "".join(parts)
            if req_id != cid:
                continue                         # a stale reply from an earlier, timed-out exchange: skipped
            parts.append(body)
            if len(body.encode("utf-8")) < SPLIT:
                return "".join(parts)
