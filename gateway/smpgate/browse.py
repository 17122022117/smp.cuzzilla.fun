"""What the two browse screens share (docs/BROWSE-PLAN.md): who may ask, how often, and the only way out to other sites.

- Every /browse/ route is for logged-in, unbanned, current members (`handler`), a change also needs our own Origin.
- `Source.get` is the one door to another site: https, a fixed host list (every hop of a redirect too, at most two), a size and a time
  limit, one limit per player and one for everybody together, the same question asked twice at once goes out once, and after a few failures
  the site is left alone for a minute. Nothing about the player goes out: no cookie, no name, no address, a plain User-Agent.
- `Cache` keeps answers on disk for a short while (<db dir>/browse/cache/<source>, not in the backup), oldest out first.
What a player gets is never another site's bytes: skins.clean_png and schematics.parse + encode make our own copy first.
"""
from __future__ import annotations

import asyncio
import hashlib
import logging
import os
import re
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.parse import urljoin, urlsplit

import aiohttp
from aiohttp import web

log = logging.getLogger("smpgate.browse")

USER_AGENT = "smp-browse"
TIMEOUT = 8                       # seconds for one answer from outside
HOPS = 2                          # redirects followed, each only to a host of the same source
REST_AFTER, REST = 3, 60          # failures in a row, then how long the site is left alone
# per player and minute: lists and details, questions that really go outside, files (a page is 24 cards)
ASKS, OUTSIDE, FILES = 60, 10, 300
PAGE = 24
TOO_LARGE = -1                    # in place of an HTTP status


class Refused(Exception):
    """Not answered: the status, a code for the client and the sentence the player sees."""

    def __init__(self, status: int, code: str, text: str, wait: int = 0):
        super().__init__(text)
        self.status, self.code, self.wait = status, code, wait


def gone(text: str = "That one isn't here any more.") -> Refused:
    return Refused(404, "gone", text)


def bad(text: str) -> Refused:
    return Refused(400, "bad", text)


def text(raw, most: int) -> str:
    """Somebody else's words for a card: one line of plain text, no control characters, no § colours, at most `most` long."""
    s = re.sub(r"§.?", "", raw) if isinstance(raw, str) else ""
    s = "".join(c if c.isprintable() else " " for c in s)
    s = re.sub(r"\s+", " ", s).strip()
    return s if len(s) <= most else s[:most - 1].rstrip() + "…"


def answer(data, status: int = 200) -> web.Response:
    return web.json_response(data, status=status, headers={"Cache-Control": "no-store"})


def handler(fn):
    """A route: `fn(request, player)` for a member; a Refused becomes its JSON."""
    async def go(request: web.Request) -> web.StreamResponse:
        try:
            return await fn(request, await member(request))
        except Refused as r:
            body = {"error": str(r), "code": r.code}
            if r.wait:
                body["wait"] = r.wait
            return answer(body, r.status)
    return go


async def member(request: web.Request):
    from .gallery import member as current_member
    if request.method not in ("GET", "HEAD") and request.headers.get("Origin") != request.app["cfg"].origin:
        raise Refused(403, "origin", "That didn't come from the game.")
    player, refused = await current_member(request)
    if player is not None:
        return player
    if refused is None:
        raise Refused(401, "login", "You're logged out. Open the game again.")
    if refused.status == 503:
        raise Refused(503, "down", "Discord isn't answering. Try again in a minute.")
    raise Refused(403, "member", "Only members of the Discord server can browse.")


# ---------------------------------------------------------------- how often
class Window:
    """At most `most` times in `seconds` per key."""

    def __init__(self, most: int, seconds: float):
        self.most, self.seconds = most, seconds
        self.times: dict[str, list[float]] = {}

    def take(self, key: str = "") -> int:
        """0 = go ahead (and it counts), else the seconds to wait."""
        now = time.monotonic()
        if len(self.times) > 1000:
            self.times = {k: v for k, v in self.times.items() if v and now - v[-1] < self.seconds}
        q = self.times[key] = [t for t in self.times.get(key, ()) if now - t < self.seconds]
        if len(q) >= self.most:
            return max(1, int(self.seconds - (now - q[0])) + 1)
        q.append(now)
        return 0


def often(app, player, kind: str) -> None:
    """One more of these by this player ("asks", "files"), or Refused."""
    wait = app["browse"]["windows"][kind].take(player.discord_id)
    if wait:
        raise Refused(429, "slow", f"That was quick. Try again in {wait} seconds.", wait)


# ---------------------------------------------------------------- the cache
class Cache:
    def __init__(self, folder: Path, most_bytes: int):
        self.folder, self.most = folder, most_bytes

    def _path(self, key: str) -> Path:
        return self.folder / hashlib.sha256(key.encode()).hexdigest()

    def get(self, key: str, max_age: float) -> bytes | None:
        p = self._path(key)
        try:
            return p.read_bytes() if time.time() - p.stat().st_mtime < max_age else None
        except OSError:
            return None

    def put(self, key: str, data: bytes) -> None:
        """A full disk costs the cache, never the answer."""
        try:
            self.folder.mkdir(parents=True, exist_ok=True)
            p = self._path(key)
            tmp = p.with_suffix(".tmp")
            tmp.write_bytes(data)
            tmp.replace(p)
            self._prune()
        except OSError as e:
            log.warning("browse: cache not written: %s", e)

    def drop(self, key: str) -> None:
        self._path(key).unlink(missing_ok=True)

    def _prune(self) -> None:
        files = sorted(((f.stat().st_mtime, f.stat().st_size, f) for f in self.folder.iterdir()), key=lambda t: t[:2])
        total = sum(size for _, size, _ in files)
        for _, size, f in files[:-1]:
            if total <= self.most:
                break
            f.unlink(missing_ok=True)
            total -= size


def folder(app) -> Path:
    return Path(app["cfg"].db_path).resolve().parent / "browse"


# ---------------------------------------------------------------- the worker
def _behind() -> None:
    """This thread only gets the processor when the game servers don't need it (Linux: niceness is per thread)."""
    try:
        os.setpriority(os.PRIO_PROCESS, threading.get_native_id(), 15)
    except (OSError, AttributeError):
        pass


async def run(app, fn, *args):
    """Decoding and parsing: one at a time, in its own thread behind everything else (uploads keep theirs)."""
    return await asyncio.get_running_loop().run_in_executor(app["browse"]["worker"], fn, *args)


# ---------------------------------------------------------------- the way out
class Failed(Exception):
    """The site didn't answer, or not with something usable."""


class TooLarge(Failed):
    """It answered, with more than we take: nothing wrong with the site."""


def allowed(url: str, hosts: frozenset[str]) -> bool:
    u = urlsplit(url)
    return u.scheme == "https" and u.netloc in hosts                # netloc: so no port and no user part either


async def fetch(session: aiohttp.ClientSession, url: str, max_bytes: int, ok) -> tuple[int, bytes]:
    """(status, body) of one GET. Redirects only to addresses `ok` says yes to. Failed when it takes too long, is too large or breaks."""
    try:
        async with asyncio.timeout(TIMEOUT):
            for _ in range(HOPS + 1):
                async with session.get(url, allow_redirects=False) as r:
                    if r.status in (301, 302, 303, 307, 308):
                        url = urljoin(url, r.headers.get("Location", ""))
                        if not ok(url):
                            raise Failed("a redirect to somewhere else")
                        continue
                    if r.content_length and r.content_length > max_bytes:
                        raise TooLarge("too large")
                    body = bytearray()
                    async for chunk in r.content.iter_chunked(16384):
                        body += chunk
                        if len(body) > max_bytes:
                            raise TooLarge("too large")
                    return r.status, bytes(body)
            raise Failed("too many redirects")
    except (aiohttp.ClientError, asyncio.TimeoutError, OSError, ValueError) as e:
        raise Failed(type(e).__name__) from e


class Source:
    """One site: its name for the player, its hosts, and how many requests everybody together may cause."""

    def __init__(self, name: str, hosts: tuple[str, ...], most: int, seconds: float = 60, cache_mb: int = 64, per_player: str = "outside"):
        self.name, self.hosts, self.cache_mb = name, frozenset(hosts), cache_mb
        self.window, self.per_player = Window(most, seconds), per_player      # (the name of one of app["browse"]["windows"])
        self.fails, self.rest_until = 0, 0.0
        self.flying: dict[str, asyncio.Task] = {}

    def cache(self, app) -> Cache:
        return Cache(folder(app) / "cache" / re.sub(r"[^a-z0-9]", "", self.name.lower()), self.cache_mb * 1024 * 1024)

    def ok(self, url: str) -> bool:
        return allowed(url, self.hosts)

    def down(self) -> Refused:
        return Refused(502, "down", f"{self.name} isn't answering right now. The other tabs still work.")

    async def get(self, app, player, url: str, max_bytes: int, none=(404, 204, 410)) -> bytes | None:
        """The body of a 200, None when the site says there is no such thing (`none`: not a failure), else Refused. Ask the cache first."""
        if not self.ok(url):
            raise ValueError(f"not an address of {self.name}")
        if not app["browse"]["outside"]:
            raise Refused(503, "off", f"{self.name} is switched off at the moment.")
        task = self.flying.get(url)
        if task is None:
            if time.monotonic() < self.rest_until:
                raise self.down()
            wait = app["browse"]["windows"][self.per_player].take(player.discord_id)
            if wait:
                raise Refused(429, "slow", f"That was quick. Try again in {wait} seconds.", wait)
            wait = self.window.take()
            if wait:
                raise Refused(429, "slow", f"Everybody is searching at once. Try again in {wait} seconds.", wait)
            task = self.flying[url] = asyncio.create_task(self._ask(app, url, max_bytes))
            task.add_done_callback(lambda t: (self.flying.pop(url, None), t.cancelled() or t.exception()))
        status, body = await asyncio.shield(task)                   # (one player leaving doesn't end it for the others)
        if status == 200:
            return body
        if status == TOO_LARGE:
            raise Refused(413, "large", "That one is too large for us.")
        if status in none:
            return None
        if status == 429:
            raise Refused(429, "slow", f"{self.name} wants us to slow down. Try again in a minute.", REST)
        raise self.down()

    async def _ask(self, app, url: str, max_bytes: int) -> tuple[int, bytes]:
        """Once per request that goes out, however many players wait for it: the failures are counted here. Status 0 = no answer."""
        try:
            status, body = await app["browse"]["fetch"](url, max_bytes, self.ok)
            why = f"status {status}"
        except TooLarge:
            status, body, why = TOO_LARGE, b"", ""
        except Failed as e:
            status, body, why = 0, b"", str(e)
        if status == 429:
            self.rest_until = time.monotonic() + REST
        elif 200 <= status < 300 or status in (404, 410, TOO_LARGE):
            self.fails = 0
        else:
            self.fails += 1
            if self.fails >= REST_AFTER:
                self.fails, self.rest_until = 0, time.monotonic() + REST
            log.warning("browse: %s: %s", urlsplit(url).netloc, why)    # (the path says what somebody looked for: not logged)
        return status, body


def page_of(request: web.Request) -> int:
    raw = request.query.get("page", "0")
    if not raw.isascii() or not raw.isdigit() or len(raw) > 4:
        raise bad("There is no such page.")
    return int(raw)


def query_of(request: web.Request) -> str:
    return text(request.query.get("q", ""), 40)


def cut(cards: list[dict], page: int, note: str = "") -> dict:
    """One page of a list we hold ourselves."""
    a = page * PAGE
    return {"cards": cards[a:a + PAGE], "next": page + 1 if a + PAGE < len(cards) else None, "note": note}


def setup(app: web.Application) -> None:
    state = app["browse"] = {
        "outside": os.environ.get("BROWSE_OUTSIDE", "1").strip() != "0",
        "windows": {"asks": Window(ASKS, 60), "outside": Window(OUTSIDE, 60), "files": Window(FILES, 60)},
        "worker": ThreadPoolExecutor(max_workers=1, thread_name_prefix="browse", initializer=_behind),
        "session": None,
    }

    async def out(url: str, max_bytes: int, ok) -> tuple[int, bytes]:
        if state["session"] is None:
            state["session"] = aiohttp.ClientSession(cookie_jar=aiohttp.DummyCookieJar(), headers={"User-Agent": USER_AGENT})
        return await fetch(state["session"], url, max_bytes, ok)
    state["fetch"] = out                                            # (tests put their own here)

    async def cleanup(_app) -> None:
        state["worker"].shutdown(wait=False, cancel_futures=True)
        if state["session"] is not None:
            await state["session"].close()
    app.on_cleanup.append(cleanup)

    from . import browse_skins
    browse_skins.setup(app)
    from . import browse_schem
    browse_schem.setup(app)
