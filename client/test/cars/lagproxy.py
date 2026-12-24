"""A bad link for the driving tests: a TCP relay between the gateway and Velocity that holds every chunk of bytes back
by a delay with jitter, in both directions, and now and then stalls (what a lost packet is on TCP: everything behind
it waits for the resend). Order is kept, nothing is dropped. Every player's connection goes through it, so the driver
and the watcher both have the link that is set.

    lag = LagProxy(velocity_port); lag.start(); lag.set(one_way_ms=40, jitter_ms=10, stall_chance=0.0, stall_ms=200)
"""
from __future__ import annotations

import asyncio
import random
import socket
import threading
import time


class LagProxy:
    def __init__(self, target_port: int, host: str = "127.0.0.1"):
        self.host, self.target = host, target_port
        s = socket.socket()
        s.bind((host, 0))
        self.port = s.getsockname()[1]
        s.close()
        self.one_way = self.jitter = self.stall_ms = 0.0
        self.stall_chance = 0.0
        self.chunks = self.stalls = 0
        self._rng = random.Random(7)
        self._loop: asyncio.AbstractEventLoop | None = None
        self._ready = threading.Event()
        self._thread = threading.Thread(target=self._run, name="lagproxy", daemon=True)

    def set(self, one_way_ms: float = 0, jitter_ms: float = 0, stall_chance: float = 0, stall_ms: float = 200):
        """The link from now on (chunks already held keep the delay they were given)."""
        self.one_way, self.jitter, self.stall_chance, self.stall_ms = one_way_ms, jitter_ms, stall_chance, stall_ms

    def start(self):
        self._thread.start()
        if not self._ready.wait(10):
            raise RuntimeError("the lag proxy did not start")

    def stop(self):
        if self._loop is not None:
            self._loop.call_soon_threadsafe(self._loop.stop)

    def _run(self):
        loop = self._loop = asyncio.new_event_loop()
        asyncio.set_event_loop(loop)
        server = loop.run_until_complete(asyncio.start_server(self._client, self.host, self.port))
        self._ready.set()
        try:
            loop.run_forever()
        finally:
            server.close()

    async def _client(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter):
        try:
            up_r, up_w = await asyncio.open_connection(self.host, self.target)
        except OSError:
            writer.close()
            return
        for w in (writer, up_w):
            sock = w.get_extra_info("socket")
            if sock is not None:
                sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        await asyncio.gather(self._pipe(reader, up_w), self._pipe(up_r, writer), return_exceptions=True)

    async def _pipe(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter):
        """One direction: read as it comes, send each chunk when its time is up, never before the one ahead of it."""
        queue: asyncio.Queue = asyncio.Queue()

        async def sender():
            while True:
                due, data = await queue.get()
                if data is None:
                    break
                wait = due - time.monotonic()
                if wait > 0:
                    await asyncio.sleep(wait)
                writer.write(data)
                await writer.drain()
            try:
                writer.close()
            except Exception:
                pass

        task = asyncio.ensure_future(sender())
        last = 0.0
        try:
            while True:
                data = await reader.read(65536)
                if not data:
                    break
                delay = self.one_way + (self._rng.uniform(-self.jitter, self.jitter) if self.jitter else 0)
                if self.stall_chance and self._rng.random() < self.stall_chance:
                    delay += self.stall_ms
                    self.stalls += 1
                self.chunks += 1
                due = max(last, time.monotonic() + max(0.0, delay) / 1000)
                last = due
                queue.put_nowait((due, data))
        except (OSError, asyncio.IncompleteReadError):
            pass
        finally:
            queue.put_nowait((0, None))
            await task
