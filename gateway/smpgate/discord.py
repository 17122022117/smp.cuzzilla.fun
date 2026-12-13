"""Discord OAuth2 + guild membership checks (bot token)."""
from __future__ import annotations

import asyncio
import logging
import time
from dataclasses import dataclass
from urllib.parse import urlencode

import aiohttp

from .config import Config

API = "https://discord.com/api/v10"
log = logging.getLogger("smpgate.discord")


class DiscordError(Exception):
    """Discord is unreachable or returned something unexpected."""


@dataclass
class DiscordUser:
    id: str
    username: str


class Discord:
    def __init__(self, cfg: Config, http: aiohttp.ClientSession):
        self.cfg = cfg
        self.http = http
        self._cache: dict[str, tuple[bool, float]] = {}
        self._inflight: dict[str, "asyncio.Future[bool]"] = {}   # one Discord lookup per user at a time (REG-10)

    def authorize_url(self, state: str) -> str:
        q = urlencode({
            "client_id": self.cfg.discord_client_id,
            "response_type": "code",
            "redirect_uri": self.cfg.redirect_uri,
            "scope": "identify",
            "state": state,
            "prompt": "none",
        })
        return f"https://discord.com/oauth2/authorize?{q}"

    async def exchange_code(self, code: str) -> DiscordUser:
        data = {"grant_type": "authorization_code", "code": code, "redirect_uri": self.cfg.redirect_uri}
        auth = aiohttp.BasicAuth(self.cfg.discord_client_id, self.cfg.discord_client_secret)
        try:
            async with self.http.post(f"{self.cfg.discord_api_base}/oauth2/token", data=data, auth=auth) as r:
                if r.status != 200:
                    raise DiscordError(f"token exchange failed: HTTP {r.status}")
                token = (await r.json())["access_token"]
                if not isinstance(token, str):
                    raise DiscordError("token exchange: unexpected reply")
            async with self.http.get(f"{self.cfg.discord_api_base}/users/@me", headers={"Authorization": f"Bearer {token}"}) as r:
                if r.status != 200:
                    raise DiscordError(f"/users/@me failed: HTTP {r.status}")
                me = await r.json()
            if not isinstance(me, dict) or "id" not in me:
                raise DiscordError("/users/@me: unexpected reply")
        except DiscordError:
            raise
        # aiohttp's total timeout raises the builtin TimeoutError, not a ClientError
        except (aiohttp.ClientError, TimeoutError, KeyError, ValueError, TypeError) as e:
            raise DiscordError(f"{type(e).__name__}: {e}") from e
        return DiscordUser(id=str(me["id"]), username=str(me.get("username") or ""))

    async def _fetch_member(self, user_id: str) -> bool:
        url = f"{self.cfg.discord_api_base}/guilds/{self.cfg.guild_id}/members/{user_id}"
        try:
            async with self.http.get(url, headers={"Authorization": f"Bot {self.cfg.discord_bot_token}"}) as r:
                if r.status == 404:
                    return False
                if r.status != 200:
                    raise DiscordError(f"member lookup failed: HTTP {r.status}")
                member = await r.json()
        except DiscordError:
            raise
        except (aiohttp.ClientError, TimeoutError, ValueError, TypeError) as e:
            raise DiscordError(f"{type(e).__name__}: {e}") from e
        if not isinstance(member, dict):
            raise DiscordError("member lookup: unexpected reply")
        if member.get("pending"):           # hasn't passed the server's membership screening yet: not in
            return False
        if self.cfg.required_role_id:
            roles = member.get("roles") or []
            if not isinstance(roles, list):
                raise DiscordError("member lookup: unexpected roles")
            return self.cfg.required_role_id in roles
        return True

    async def is_member(self, user_id: str, force: bool = False) -> bool:
        # load test bots (cli `loadtest`): members only inside the LOADTEST_UNTIL window, never asked of Discord
        if user_id.startswith("loadtest-"):
            return self.cfg.loadtest_until > time.time()
        now = time.monotonic()
        cached = self._cache.get(user_id)
        if cached and not force and now - cached[1] < self.cfg.member_cache_seconds:
            return cached[0]
        # a page with 48 gallery thumbnails asks 48 times at once when the cache expires: they share one lookup
        running = self._inflight.get(user_id)
        if running is not None:
            return await asyncio.shield(running)
        fut = asyncio.get_running_loop().create_future()
        self._inflight[user_id] = fut
        try:
            ok = await self._lookup(user_id, cached, now)
        except BaseException as e:
            fut.set_exception(e)
            fut.exception()                      # retrieved: no "never retrieved" warning when nobody else waited
            raise
        else:
            fut.set_result(ok)
            return ok
        finally:
            self._inflight.pop(user_id, None)

    async def _lookup(self, user_id: str, cached, now: float) -> bool:
        try:
            ok = await self._fetch_member(user_id)
        except DiscordError as e:
            if cached and cached[0] and now - cached[1] < self.cfg.member_grace_seconds:
                log.warning("Discord check failed for %s, using cached membership: %s", user_id, e)
                return True
            raise
        if len(self._cache) > 5000:         # bounded: drop entries past their grace period
            self._cache = {k: v for k, v in self._cache.items() if now - v[1] < self.cfg.member_grace_seconds}
        self._cache[user_id] = (ok, now)
        return ok

    # ---- the cache survives a gateway restart (audit SYSTEM-9): without it, a restart during a Discord outage locked
    # everyone out, since the grace period only covers members we had already seen
    def dump(self) -> dict:
        now_m, now_w = time.monotonic(), time.time()
        return {uid: [ok, now_w - (now_m - at)] for uid, (ok, at) in self._cache.items()
                if ok and now_m - at < self.cfg.member_grace_seconds and not uid.startswith("loadtest-")}

    def load(self, d: dict) -> int:
        now_m, now_w = time.monotonic(), time.time()
        n = 0
        for uid, v in (d or {}).items():
            try:
                ok, wall = bool(v[0]), float(v[1])
            except (TypeError, ValueError, IndexError):
                continue
            age = now_w - wall
            if ok and 0 <= age < self.cfg.member_grace_seconds and isinstance(uid, str) and uid.isdigit():
                self._cache[uid] = (True, now_m - age)
                n += 1
        return n
