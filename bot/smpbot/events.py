"""Internal HTTP endpoint for smp-polish (docker network only) + the outbox that batches game chat for Discord."""
from __future__ import annotations

import asyncio
import re
import hmac
import logging
import time
from typing import Awaitable, Callable

from aiohttp import web

from . import voice
from .text import ITEM_CODE

log = logging.getLogger("smpbot.events")
MAX_DISCORD = 2000


class Outbox:
    """Collects chat lines and sends them in as few Discord messages as possible (Discord: 5 msgs / 5 s / channel)."""

    def __init__(self, send: Callable[[str], Awaitable[None]], max_pending: int = 200):
        self.send = send
        self.pending: list[str] = []
        self.max_pending = max_pending

    def add(self, line: str) -> None:
        if len(self.pending) >= self.max_pending:
            return  # Discord is down or way behind: drop rather than flood later
        self.pending.append(line[: MAX_DISCORD - 1])

    @staticmethod
    def pack(lines: list[str]) -> list[str]:
        msgs, cur = [], ""
        for l in lines:
            if cur and len(cur) + 1 + len(l) > MAX_DISCORD:
                msgs.append(cur)
                cur = l
            else:
                cur = f"{cur}\n{l}" if cur else l
        if cur:
            msgs.append(cur)
        return msgs

    async def flush(self) -> None:
        lines, self.pending = self.pending, []
        for m in self.pack(lines):
            try:
                await self.send(m)
            except Exception as e:  # noqa: BLE001 - keep the loop alive whatever Discord does
                log.warning("Discord send failed: %r", e)

    async def run(self, interval: float = 1.0) -> None:
        while True:
            await asyncio.sleep(interval)
            if self.pending:
                await self.flush()


SEND_TIMEOUT = 20  # seconds; launch.py waits 30


GALLERY_ID = re.compile(r"^[0-9a-f]{16}$")
RETRY_DELAYS = (10, 60, 300)   # seconds between tries of a recap / drop post (a Discord blip must not lose them)
# gallery posts in #general: at most this many per poster / in all, per hour (the gateway already allows one a day each;
# this is the bot's own backstop, so a burst can never flood the channel)
GALLERY_PER_NAME, GALLERY_PER_HOUR = 3, 12
# lucky blocks: jackpots always post; the odd (funny) results at most this often (a 10 s cooldown is no cap on its own)
LUCKY_ODD_PER_NAME, LUCKY_ODD_PER_HOUR = 2, 8
LUCKY_JACKPOTS = {"netherite", "totem", "loader"}
LUCKY_ODD = {"sheep", "confetti", "dead-bush"}
# racing (race/): a new track record posts one line (owner 12-23, records only); the plugin only sends a record that beats
# the old one by the server's clock, this is the backstop against a flood (per driver / in all, per hour)
RECORD_PER_NAME, RECORD_PER_HOUR = 6, 20
# bases: a raid on somebody's base block is a DM to them (the plugin sends at most one per base in 10 min; the backstop)
BASE_PER_NAME, BASE_PER_HOUR = 8, 60
# base alarms: the plugin sends at most eight an hour per base (and a test every 30 s). Counted apart from the raids: a busy
# base must never use up the DM that says it is being raided
ALARM_PER_NAME, ALARM_PER_HOUR = 20, 200
MC_NAME = re.compile(r"[A-Za-z0-9_]{1,16}")
CAR_ID = re.compile(r"^[a-z][a-z0-9_]{0,23}$")
CLASS_ID = re.compile(r"^[a-z][a-z0-9_-]{0,23}$")      # sport, road, off-road, heavy


class Throttle:
    """Sliding one-hour window per key plus a global one."""

    def __init__(self, per_key: int, total: int, window: float = 3600, clock=time.monotonic):
        self.per_key, self.total, self.window, self.clock = per_key, total, window, clock
        self.seen: dict[str, list[float]] = {}

    def allow(self, key: str) -> bool:
        now = self.clock()
        for k in list(self.seen):
            self.seen[k] = [t for t in self.seen[k] if now - t < self.window]
            if not self.seen[k]:
                del self.seen[k]
        if len(self.seen.get(key, [])) >= self.per_key or sum(map(len, self.seen.values())) >= self.total:
            return False
        self.seen.setdefault(key, []).append(now)
        return True


def make_app(secret: str, outbox: Outbox, post: Callable[[str], Awaitable[None]],
             notify: Callable[[str], Awaitable[None]] | None = None,
             gallery_post: Callable[[str, str], Awaitable[str | None]] | None = None,
             gallery_delete: Callable[[str], Awaitable[None]] | None = None,
             public_url: str = "", side_secrets: dict[str, str] | None = None,
             mirror: Callable[..., Awaitable[None]] | None = None,
             dm_player: Callable[[str, str], Awaitable[bool]] | None = None,
             post_small: Callable[[str], Awaitable[None]] | None = None) -> web.Application:
    """notify: owner notes from smp-polish (season guard, lag watch) -> the owner's DMs, never the public channel.
    dm_player(minecraft name, text): a private message to that player's Discord account (a raid on their base,
    their base alarm). False: it can't reach them (DMs closed, no account); it raises when Discord failed.
    gallery_post(shot_id, text) -> message id: the gateway's "X posted a screenshot" post (the link embeds the picture)."""
    post_small = post_small or post              # small news (lucky blocks, records, how a drop ended): main.py picks where
    background: set[asyncio.Task] = set()        # kept: an unreferenced task can be garbage collected mid-run
    gallery_throttle = Throttle(GALLERY_PER_NAME, GALLERY_PER_HOUR)
    lucky_throttle = Throttle(LUCKY_ODD_PER_NAME, LUCKY_ODD_PER_HOUR)
    record_throttle = Throttle(RECORD_PER_NAME, RECORD_PER_HOUR)
    base_throttle = Throttle(BASE_PER_NAME, BASE_PER_HOUR)
    alarm_throttle = Throttle(ALARM_PER_NAME, ALARM_PER_HOUR)

    async def dm_quietly(player: str, text: str) -> None:
        """A raid alarm is only worth something now: one try, no retries, and never a word in the channel."""
        try:
            await asyncio.wait_for(dm_player(player, text), SEND_TIMEOUT)
        except Exception as e:  # noqa: BLE001 - DMs closed, Discord down: the in-game line is still there
            log.warning("raid DM failed: %r", e)

    def keep(coro) -> None:
        t = asyncio.get_running_loop().create_task(coro)
        background.add(t)
        t.add_done_callback(background.discard)

    async def post_retrying(what: str, messages: list[str], everyone: bool = False, small: bool = False) -> None:
        """Recaps and drop posts answer 204 at once (smp-polish doesn't wait), so the retries happen here."""
        for i, m in enumerate(messages):
            for attempt, delay in enumerate((0, *RETRY_DELAYS)):
                await asyncio.sleep(delay)
                try:
                    await (post(m, everyone=True) if everyone and i == 0 else (post_small if small else post)(m))
                    break
                except Exception as e:  # noqa: BLE001 - Discord down, a 5xx, a timeout: try again later
                    log.warning("%s post failed (try %d): %r", what, attempt + 1, e)
            else:
                log.error("%s post lost after %d tries", what, len(RETRY_DELAYS) + 1)
                return

    async def delete_late(task: asyncio.Task) -> None:
        """A gallery post that landed after we answered 502: the gateway never learns its id, so nobody could take it
        down later (moderation, the poster's delete). It goes again; the screenshot stays in the gallery."""
        try:
            mid = await task
        except Exception:  # noqa: BLE001 - it never landed: nothing to undo
            return
        if mid and gallery_delete is not None:
            try:
                await gallery_delete(str(mid))
                log.info("late gallery post %s removed", mid)
            except Exception as e:  # noqa: BLE001
                log.warning("late gallery post %s could not be removed: %r", mid, e)
    def side_server(given: str) -> str | None:
        """The side server (kitpvp, brawl, Season 0) whose own secret this is, or None."""
        found = None
        for s, label in (side_secrets or {}).items():
            if len(s) >= 32 and hmac.compare_digest(given.encode(), s.encode()):
                found = label
        return found

    async def event(req: web.Request) -> web.Response:
        given = req.headers.get("X-SMP-Secret", "")
        where = None
        if not hmac.compare_digest(given.encode(), secret.encode()):
            where = side_server(given)
            if where is None:
                return web.Response(status=403)
        try:
            d = await req.json()
            kind = d["type"]
            if where is not None and kind not in ("chat", "admin") and not (where == "racing" and kind == "record"):
                return web.Response(status=403)    # side servers: their chat + owner notes, never posts/pings/gallery
            if kind == "record" and where != "racing":
                return web.Response(status=403)    # track records come from the racing server only
            if kind == "chat":
                name, msg = str(d["name"])[:32], str(d["msg"])[:512]
                flair = str(d["flair"])[:32] if d.get("flair") else None
                if msg.strip():
                    outbox.add(voice.chat_line(name, msg, flair, d.get("input") if isinstance(d.get("input"), str) else None, where))
                    if mirror is not None:
                        # an [item] card (smp-polish ItemChat, QoL batch 4 #15): an opaque code, only passed on when it
                        # looks like one (the plugin decodes and re-checks it); anything else: the plain line
                        item = d.get("item")
                        if isinstance(item, str) and ITEM_CODE.fullmatch(item):
                            keep(mirror(where, name, msg, item))
                        else:
                            keep(mirror(where, name, msg))   # to every other game server (owner 2026-12-21)
            elif kind == "daily":
                raw = d.get("lines") or []
                day, length = d["day"], d["length"]
                if not isinstance(raw, list) or not all(isinstance(v, int) and not isinstance(v, bool) and 0 <= v < 10000
                                                        for v in (day, length)):
                    return web.Response(status=400)
                lines = [str(l)[:300] for l in raw][:10]
                keep(post_retrying("recap", voice.recap(day, length, lines, final=d.get("final") is True)))
            elif kind == "announce":
                # launch day (tools/launch.py): a public line in the bot channel
                # awaited: the caller (launch.py) must learn when the post did NOT go out (502) and fall back
                note = str(d["text"]).strip()[:500]
                if note:
                    try:
                        if d.get("everyone") is True:      # launch only: the ping is added here, never from the text
                            await asyncio.wait_for(post("@everyone ▚ **smp.cuzzilla.fun** · " + note, everyone=True), SEND_TIMEOUT)
                        else:
                            await asyncio.wait_for(post("▚ **smp.cuzzilla.fun** · " + note), SEND_TIMEOUT)
                    except Exception as e:
                        log.warning("announce failed: %r", e)
                        return web.Response(status=502)
            elif kind == "drop":
                # Signal Drops: the "detected" post pings @here (owner 2026-12-10: pull the lazy friends in); never others
                ev = str(d["event"])
                x, z = d["x"], d["z"]
                unlock = d.get("unlock", 0)
                if ev not in ("detected", "claimed", "gone") or not all(
                        isinstance(v, int) and not isinstance(v, bool) and abs(v) < 30_000_000 for v in (x, z, unlock)):
                    return web.Response(status=400)
                player = str(d["player"])[:16] if isinstance(d.get("player"), str) else None
                text = voice.signal_drop(ev, x, z, unlock, player)
                if ev == "detected":
                    keep(post_retrying("drop", ["@here " + text], everyone=True))
                else:
                    keep(post_retrying("drop", [text], small=True))
            elif kind == "lucky":
                # lucky blocks (smp-polish LuckyBlocks): a jackpot or an odd result; the words are ours, never the plugin's
                outcome = str(d["outcome"])
                player = d.get("player")
                if outcome not in LUCKY_JACKPOTS | LUCKY_ODD or not isinstance(player, str) or not player.strip():
                    return web.Response(status=400)
                player = player[:16]
                if outcome in LUCKY_ODD and not lucky_throttle.allow(player.lower()):
                    return web.Response(status=429)
                keep(post_retrying("lucky", [voice.lucky(outcome, player)], small=True))
            elif kind == "base-raid":
                # bases (smp-polish BaseRaids): a DM to the base's owner and nobody else; the words are ours
                player = d.get("player")
                if not isinstance(player, str) or not MC_NAME.fullmatch(player):
                    return web.Response(status=400)
                if not base_throttle.allow(player.lower()):
                    return web.Response(status=429)
                if dm_player is not None:
                    keep(dm_quietly(player, voice.base_raid()))
            elif kind == "base-alarm":
                # bases (smp-polish BaseAlarm): somebody is in a base. A DM to one player, never the channel. Awaited: the
                # plugin has to know whether it got there (204), can't (409: their DMs are closed, or nobody is bound to that
                # name) or didn't (502), because then the game tells them instead
                player, base, people = d.get("player"), d.get("base"), d.get("people")
                if not isinstance(player, str) or not MC_NAME.fullmatch(player) \
                        or (base is not None and (not isinstance(base, str) or not MC_NAME.fullmatch(base))) \
                        or isinstance(people, bool) or not isinstance(people, int) or not 0 < people < 1000:
                    return web.Response(status=400)
                if not alarm_throttle.allow(player.lower()):
                    return web.Response(status=429)
                if dm_player is None:
                    return web.Response(status=502)
                text = voice.base_alarm_test(base) if d.get("test") is True else voice.base_alarm(people, base)
                try:
                    there = await asyncio.wait_for(dm_player(player, text), SEND_TIMEOUT)
                except Exception as e:  # noqa: BLE001 - Discord down or slow
                    log.warning("alarm DM failed: %r", e)
                    return web.Response(status=502)
                if not there:
                    return web.Response(status=409)
            elif kind == "record":
                # racing: a new track record (the plugin's own clock); one line, the words are ours
                player, track, car, lap = d.get("player"), d.get("track"), d.get("car"), d.get("lap")
                cls, board, called = d.get("class"), d.get("board"), d.get("carName")
                if not isinstance(player, str) or not player.strip() or not isinstance(track, str) or not track.strip() \
                        or not isinstance(car, str) or not CAR_ID.match(car) or isinstance(lap, bool) \
                        or not isinstance(lap, (int, float)) or not 0 < lap < 100000 \
                        or (cls is not None and (not isinstance(cls, str) or not CLASS_ID.match(cls))) \
                        or (called is not None and (not isinstance(called, str) or not 0 < len(called) <= 48 or not called.isprintable())) \
                        or (board is not None and (not isinstance(board, str) or board not in voice.RECORD_BOARDS)):
                    return web.Response(status=400)
                player = player[:16]
                if not record_throttle.allow(player.lower()):
                    return web.Response(status=429)
                keep(post_retrying("record", [voice.track_record(player, track[:40], car, float(lap), cls, board, called)], small=True))
            elif kind == "gallery":
                # from the gateway (gallery.py): who posted, the caption; the link is rebuilt here from the id
                shot_id, name, caption = str(d["id"]), str(d["name"])[:16], str(d.get("caption") or "")[:100]
                if not GALLERY_ID.match(shot_id) or not name.strip() or gallery_post is None:
                    return web.Response(status=400)
                if not gallery_throttle.allow(name.lower()):
                    log.info("gallery post throttled: %s", name)
                    return web.Response(status=429)    # the screenshot is in the gallery; just no #general post
                send = asyncio.ensure_future(
                    gallery_post(shot_id, voice.gallery_line(name, caption, f"{public_url}/gallery/{shot_id}")))
                try:
                    mid = await asyncio.wait_for(asyncio.shield(send), SEND_TIMEOUT)
                except asyncio.TimeoutError:
                    log.warning("gallery post timed out: removed if it lands later")
                    keep(delete_late(send))
                    return web.Response(status=502)
                except Exception as e:
                    log.warning("gallery post failed: %r", e)
                    return web.Response(status=502)
                return web.json_response({"message_id": str(mid) if mid else None})
            elif kind == "gallery-delete":
                mid = str(d["message_id"])
                if not mid.isdigit() or gallery_delete is None:
                    return web.Response(status=400)
                try:
                    await asyncio.wait_for(gallery_delete(mid), SEND_TIMEOUT)
                except Exception as e:
                    log.warning("gallery delete failed: %r", e)
                    return web.Response(status=502)
            elif kind == "admin":
                note = ("(" + where + ") " if where else "") + str(d["text"])[:500]
                log.info("owner note: %s", note)
                if notify is not None and note.strip():
                    try:
                        ok = await asyncio.wait_for(notify("▚ smp.cuzzilla.fun: " + note), SEND_TIMEOUT)
                    except Exception as e:
                        log.warning("owner note failed: %r", e)
                        ok = False
                    if ok is False:
                        return web.Response(status=502)
            else:
                return web.Response(status=400)
        except (ValueError, KeyError, TypeError):
            return web.Response(status=400)
        return web.Response(status=204)

    async def healthz(_: web.Request) -> web.Response:
        return web.Response(text="ok")

    app = web.Application(client_max_size=16 * 1024)
    app.router.add_post("/event", event)
    app.router.add_get("/healthz", healthz)
    return app
