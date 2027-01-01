"""The front doors of the servers that sleep until somebody wants them: the plots (docs/PLOTWORLD-PLAN.md § 4) and Brawl
(docs/BRAWL-PLAN.md).

/plots/ is the game page like /race/, but only once the server answers: until then nginx shows /plots-wait, which wakes it
and lets the player in by itself. /brawl/ is the same with /brawl-wait and /brawl-status.

/race/, /fps/ and /kitpvp/ have the last step only: those servers are always up, so the page is shown while one doesn't answer
(app.race_closed, app.side_closed), and nothing is woken.

GET /plots-wait    the waiting page (or "not open yet" while PLOTS_LIVE / BRAWL_LIVE is off)
GET /plots-status  its script asks every two seconds: {"up", "seconds", "usual", "late"}, and "full" while
                   the computer has too little memory for a start (run.sh says so)

Waking it = ringing its bell (plots/bell.py), a small thing in its container that listens on Docker's network, on this computer or a
second one: POST /wake, answered with the one line that says what the server is doing. It knows the gateway by the secret the two share
and can do nothing else. The gateway has no say over Docker.
"""
from __future__ import annotations

import asyncio
import json
import logging
import time
from dataclasses import dataclass

import aiohttp
from aiohttp import web

from .discord import DiscordError

log = logging.getLogger("smpgate.plots")

RING_EVERY = 1.0         # however many wait and ask: the bell rings at most this often
UP_FOR = 2.0             # seconds an answer to "is it up?" counts
FORGET = 30.0            # nobody asked for this long: the next one starts a new wait
QUIET = 10.0             # these servers post their voice positions several times a second, from its main thread: silent for longer = not ready
MUTE = 60.0              # ... unless it answers pings for this long and never said a word: voice is switched off there
MUTED = 300.0            # ... or stopped talking this long ago (longer than any start takes): switched off since
LATE = 180.0             # after this the page says that something is wrong


@dataclass(frozen=True)
class Place:
    """One sleeping server: its name (page, settings, bell) and what its waiting page says."""
    name: str
    closed: str
    soon: str
    waking: str
    wait: str
    late: str
    full: str


PLOTS = Place("plots", "The plots aren't open yet", "They will show up in the pause menu's <b>Server Links</b> when they are.",
              "Waking up the plots",
              "Nobody was here, so the server went to sleep. It takes about a minute, and you get in by yourself.",
              "The plots aren't waking up. The owner gets a message; try again later.",
              "The computer is full right now because of the other servers, so the plots can't start yet. "
              "Stay here: they start by themselves as soon as there is room.")
BRAWL = Place("brawl", "Brawl isn't open yet", "It will show up in the pause menu's <b>Server Links</b> when it is.",
              "Waking up Brawl",
              "Nobody was here, so the server went to sleep. It takes about a minute, and you get in by yourself. "
              "Then: step on a colour, pick a fighter, press an arena's button. Last one standing wins.",
              "Brawl isn't waking up. The owner gets a message; try again later.",
              "The computer is full right now because of the other servers, so Brawl can't start yet. "
              "Stay here: it starts by itself as soon as there is room.")
# Racing never sleeps, but it may run on a second computer (race/SECOND-COMPUTER.md), and that one can be off.
RACE = Place("race", "Racing isn't open yet", "It will show up in the pause menu's <b>Server Links</b> when it is.",
             "Racing isn't answering",
             "The racing server is restarting, or its computer is off. Your records are safe. Stay here and you get in by yourself "
             "as soon as it is back; the smp and the other servers run as always.",
             "Racing is still away. The owner gets a message; try again later.", "")
FPS = Place("fps", "", "", "The deathmatch isn't answering",
            "Its server is restarting, or its computer is off. Stay here and you get in by yourself as soon as it is back; "
            "the smp and the other servers run as always.",
            "The deathmatch is still away. The owner gets a message; try again later.", "")
KITPVP = Place("kitpvp", "", "", "The KitPvP arena isn't answering",
               "Its server is restarting, or its computer is off. Your kills are safe. Stay here and you get in by yourself as soon as "
               "it is back; the smp and the other servers run as always.",
               "The arena is still away. The owner gets a message; try again later.", "")
ALWAYS_UP = (RACE, FPS, KITPVP)          # nobody wakes these (Brawl and the plots sleep); the last two are open to everyone, no switch
PLACES = (PLOTS, BRAWL, *ALWAYS_UP)


def live(cfg, name: str) -> bool:
    return name in ("fps", "kitpvp") or bool(getattr(cfg, name + "_live", False))


class Door:
    """Is it up, and since when is somebody waiting?"""

    def __init__(self, cfg, now=time.monotonic, name: str = "plots"):
        self.name = name
        self.host, self.port, self.bell = (getattr(cfg, f"{name}_{k}", d) for k, d in (("server", name), ("port", 25565), ("bell", "")))
        self.secret = getattr(cfg, f"{name}_secret", "")
        self.now = now
        self._up, self._asked = False, -1e9
        self._heard, self._pings = None, None    # the ones that are always up: its last word, and since when it answers pings
        self._lock, self._ringing = asyncio.Lock(), asyncio.Lock()
        self._rung, self.said = -1e9, ""         # when the bell rang last, and the sleeper's line about what it is doing
        self.since = self.last = None            # this wait's start, and when somebody last asked
        self.usual: float | None = None          # how long the last start took

    async def up(self) -> bool:
        async with self._lock:
            if self.now() - self._asked >= UP_FOR:
                self._up = await answers(self.host, self.port)
                self._asked = self.now()
                if any(p.name == self.name for p in ALWAYS_UP):
                    self._pings = (self._pings or self._asked) if self._up else None
                    self._up = self._up and self._ready()
            return self._up

    def hear(self) -> None:
        self._heard = self.now()

    def _ready(self) -> bool:
        """It answers pings, but those come from the first seconds of its start on; the world is read after that."""
        if self._heard is None:
            return self.now() - self._pings >= MUTE
        quiet = self.now() - self._heard
        return quiet < QUIET or quiet >= MUTED

    async def want(self) -> float:
        """Somebody waits: ring the bell. How long this wait has lasted."""
        now = self.now()
        if self.last is None or now - self.last > FORGET:
            self.since = now
        self.last = now
        await self.ring()
        return now - self.since

    def full(self) -> bool:
        """Is the start put off because the computer has no memory left? The wait then counts from when there is some."""
        is_full = self.said.startswith("full ")
        if is_full:
            self.since = self.now()
        return is_full

    def arrived(self) -> None:
        if self.since is not None:
            if self.last is not None and self.now() - self.last <= FORGET:
                self.usual = self.now() - self.since
            self.since = self.last = None

    async def ring(self) -> None:
        """A ring that gets lost is no harm: the waiting page asks every two seconds, and each time it rings again."""
        if not self.bell:
            return
        async with self._ringing:
            if self.now() - self._rung >= RING_EVERY:
                self.said = await ask_bell(self.bell, self.secret, wake=True)
                self._rung = self.now()
                if not self.said:
                    log.warning("the %s server's bell doesn't answer", self.name)


async def ask_bell(url: str, secret: str, wake: bool = False, timeout: float = 2.0) -> str:
    """What the sleeper is doing (plots/run.sh's line), and with `wake` it is woken. "" = no answer."""
    try:
        async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=timeout)) as s, \
                s.request("POST" if wake else "GET", url + ("/wake" if wake else "/state"), headers={"X-SMP-Secret": secret},
                          allow_redirects=False) as r:
            return (await r.content.read(300)).decode(errors="replace").strip() if r.status == 200 else ""
    except (aiohttp.ClientError, asyncio.TimeoutError, OSError, ValueError):
        return ""


def reaches(name: str) -> bool:
    """Does this container reach that server? For tools/watchdog.py and tools/race-move.sh. A sleeper is asked by its bell, and isn't woken."""
    from .config import Config
    door = Door(Config.from_env(), name=name)
    if door.bell:
        return bool(asyncio.run(ask_bell(door.bell, door.secret, timeout=5)))
    return asyncio.run(answers(door.host, door.port, 5))


async def answers(host: str, port: int, timeout: float = 2.0) -> bool:
    """Does Minecraft answer a server-list ping there? (An open port isn't enough: it opens long before the world is ready.)"""
    def varint(n: int) -> bytes:
        out = b""
        while n > 127:
            out, n = out + bytes([n & 127 | 128]), n >> 7
        return out + bytes([n])

    async def ask() -> bool:
        reader, writer = await asyncio.open_connection(host, port)
        try:
            h = host.encode()
            hello = b"\0" + varint(0) + varint(len(h)) + h + port.to_bytes(2, "big") + b"\1"
            writer.write(varint(len(hello)) + hello + b"\1\0")
            await writer.drain()
            head = await reader.readexactly(3)
            return len(head) == 3
        finally:
            writer.close()
    try:
        return await asyncio.wait_for(ask(), timeout)
    except (OSError, asyncio.TimeoutError, asyncio.IncompleteReadError):
        return False


async def _member(request: web.Request) -> bool:
    from .app import current_player
    player = current_player(request)
    if player is None or player.banned:
        return False
    try:
        return await request.app["discord"].is_member(player.discord_id)
    except DiscordError:
        return False


def pages(place: Place):
    """The waiting page and the question its script asks, for one server."""
    name = place.name

    async def wait_page(request: web.Request) -> web.Response:
        from .app import PAGE_CSP, message
        if not live(request.app["cfg"], name):
            return message(place.closed, place.soon,
                           '<a class="alt" href="/">Back to smp.cuzzilla.fun</a>', 404, "Not open yet")
        if not await _member(request):
            raise web.HTTPFound("/")
        await request.app[name].want()
        r = message(place.waking, f'{place.wait}<br><span id="plots-wait" data-place="{name}" data-late="{place.late}" data-full="{place.full}"></span>',
                    '<a class="alt" href="/">Back to smp.cuzzilla.fun</a><script src="/brand/plots.js" defer></script>',
                    200, "One moment", "")
        r.headers["Content-Security-Policy"] = PAGE_CSP + "; connect-src 'self'"
        return r

    async def status(request: web.Request) -> web.Response:
        if not live(request.app["cfg"], name) or not await _member(request):
            return web.json_response({"error": "no"}, status=403)
        door: Door = request.app[name]
        if await door.up():
            door.arrived()
            out = {"up": True}
        else:
            waited = await door.want()
            out = {"up": False, "seconds": int(waited), "usual": int(door.usual) if door.usual else None, "late": waited > LATE}
            if door.full():
                out |= {"seconds": 0, "late": False, "full": True}
        return web.Response(text=json.dumps(out), content_type="application/json", headers={"Cache-Control": "no-store"})

    return wait_page, status


def setup(app: web.Application) -> None:
    for place in PLACES:
        app[place.name] = Door(app["cfg"], name=place.name)
        wait_page, status = pages(place)
        app.router.add_get(f"/{place.name}-wait", wait_page)
        app.router.add_get(f"/{place.name}-status", status)
