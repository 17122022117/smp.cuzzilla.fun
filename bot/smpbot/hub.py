"""The second Discord server (HUB_*): a bigger community with a private smp.cuzzilla.fun corner.

Who may see that corner is decided in one place, here: whoever is in the friends' server (GUILD_ID, the same rule as the
gateway's login) has the access role (HUB_ROLE_ID) on the second server, nobody else. Every change is checked against
Discord itself (REST, not the cache), and a check that fails changes nothing: neither hands out access nor takes it."""
from __future__ import annotations

import asyncio
import logging
from typing import Awaitable, Callable

import discord

log = logging.getLogger("smpbot.hub")
FULL_CHECK = 600.0          # seconds between full checks (events missed while the bot was away)
WHY = "smp.cuzzilla.fun: follows membership in the friends' server"


def belongs(member, required_role: int | None) -> bool:
    """The gateway's rule (discord.py _fetch_member): past the membership screening, with the required role if one is set."""
    if member is None or member.bot or member.pending:
        return False
    return required_role is None or any(r.id == required_role for r in member.roles)


class Access:
    def __init__(self, client: discord.Client, home: int, hub: int, role: int, required_role: int | None = None,
                 notify: Callable[[str], Awaitable[object]] | None = None):
        self.client, self.home, self.hub, self.role, self.required_role = client, home, hub, role, required_role
        self.notify = notify
        self.turn = asyncio.Lock()               # one check at a time: a join and a leave can't overtake each other
        self.failing = False

    def _guild(self, gid: int) -> discord.Guild:
        g = self.client.get_guild(gid)
        if g is None:
            raise RuntimeError(f"the bot isn't in server {gid}")
        return g

    @staticmethod
    async def _member(guild, uid: int):
        try:
            return await guild.fetch_member(uid)
        except discord.NotFound as e:
            if e.code not in (10007, 10013):     # Unknown Member / User. Any other 404 (the server itself) says nothing about them
                raise
            return None

    async def _set(self, member, want: bool) -> bool:
        has = any(r.id == self.role for r in member.roles)
        if member.bot or has == want:
            return False
        role = discord.Object(id=self.role)
        try:
            await (member.add_roles if want else member.remove_roles)(role, reason=WHY)
        except discord.NotFound:
            if await self._member(member.guild, member.id) is not None:
                raise                            # the role itself is gone
            return False                         # left the server in the meantime
        log.info("access %s: %s", "given" if want else "taken", member.id)
        return True

    async def check(self, uid: int) -> None:
        """One person, now (they joined, left, or a role changed)."""
        async with self.turn:
            there = await self._member(self._guild(self.hub), uid)
            if there is not None:
                await self._set(there, belongs(await self._member(self._guild(self.home), uid), self.required_role))

    async def check_all(self) -> int:
        async with self.turn:
            home, hub = self._guild(self.home), self._guild(self.hub)
            friends, me = set(), False
            async for m in home.fetch_members(limit=None):
                me = me or m.id == self.client.user.id
                if belongs(m, self.required_role):
                    friends.add(m.id)
            if not me:                           # the bot is always on that list: without it the list isn't whole
                raise RuntimeError("the friends' member list came back incomplete")
            changed = 0
            async for m in hub.fetch_members(limit=None):
                # the list was right a moment ago; anyone about to change is asked about again
                if any(r.id == self.role for r in m.roles) != (m.id in friends) and not m.bot:
                    there = await self._member(hub, m.id)
                    if there is not None:
                        changed += await self._set(there, belongs(await self._member(home, m.id), self.required_role))
            return changed

    async def check_soon(self, uid: int) -> None:
        """From an event: a failure is left to the next full check."""
        try:
            await self.check(uid)
        except Exception as e:  # noqa: BLE001 - Discord down, a missing permission
            log.warning("access check of %s failed, the full check tries again: %r", uid, e)

    async def run(self) -> None:
        await self.client.wait_until_ready()
        while not self.client.is_closed():
            try:
                await self.check_all()
                self.failing = False
            except Exception as e:  # noqa: BLE001 - the loop must outlive any one bad round
                log.warning("full access check failed: %r", e)
                # a missing role or permission needs a person: one DM, not one per round. Discord being down doesn't
                if isinstance(e, (discord.Forbidden, discord.NotFound, RuntimeError)) and not self.failing and self.notify:
                    self.failing = True
                    await self.notify("▚ smp.cuzzilla.fun: the bot can't keep up who sees the smp channels on the second "
                                      f"Discord server ({type(e).__name__}: {str(e)[:200]})")
            await asyncio.sleep(FULL_CHECK)
