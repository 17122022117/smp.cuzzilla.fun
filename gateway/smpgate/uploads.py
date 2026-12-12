"""Shared guard rails for the member uploads (gallery.py screenshots, schematics.py .litematic files).

- One worker thread for every upload decode/parse (`run`). asyncio's default executor also resolves "velocity" for
  every /connect (bridge.py: open_connection -> getaddrinfo): heavy uploads there would starve new game connections.
- One upload in flight per player and kind (`Slots.hold`): the quota is checked and the result stored while holding it,
  so parallel requests can't all pass the same "before" count. A second one at the same time is refused at once.
- Attempts are logged in memory (`Slots.attempts`), refused files included: a stream of bad files costs a player their
  hourly allowance like good ones do.
"""
from __future__ import annotations

import asyncio
import contextlib
import time
from concurrent.futures import ThreadPoolExecutor

POOL_KEY = "upload_pool"


def pool(app) -> ThreadPoolExecutor:
    if app.get(POOL_KEY) is None:
        raise RuntimeError("upload pool not started")
    return app[POOL_KEY]


def start(app) -> None:
    app[POOL_KEY] = ThreadPoolExecutor(max_workers=1, thread_name_prefix="upload")


def stop(app) -> None:
    p = app.get(POOL_KEY)
    if p is not None:
        p.shutdown(wait=False, cancel_futures=True)


async def run(app, fn, *args):
    return await asyncio.get_running_loop().run_in_executor(pool(app), fn, *args)


class Busy(Exception):
    """This player already has an upload of this kind in flight."""


class Slots:
    WINDOW = 86400

    def __init__(self) -> None:
        self.busy: set[str] = set()
        self.log: dict[str, list[float]] = {}

    @contextlib.contextmanager
    def hold(self, key: str):
        if key in self.busy:
            raise Busy(key)
        self.busy.add(key)
        try:
            yield
        finally:
            self.busy.discard(key)

    def attempt(self, key: str, now: float | None = None) -> None:
        now = time.time() if now is None else now
        times = [t for t in self.log.get(key, ()) if t > now - self.WINDOW]
        times.append(now)
        self.log[key] = times

    def attempts(self, key: str, since: float) -> list[float]:
        """Attempt times since `since`, newest first."""
        return sorted((t for t in self.log.get(key, ()) if t > since), reverse=True)
