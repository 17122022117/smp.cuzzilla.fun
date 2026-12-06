"""Discord username -> Minecraft username."""
from __future__ import annotations

import re
from typing import Callable

VALID = re.compile(r"^[A-Za-z0-9_]{3,16}$")

# Never handed out automatically (the owner can still assign them with `players rename`): names that look official,
# plus every name in SMP_OPS (ops are by name on an offline server, so whoever got that name would be op).
RESERVED = frozenset({"server", "console", "admin", "administrator", "owner", "root", "system", "mod", "moderator",
                      "staff", "smp", "rcon", "player", "velocity", "paper"})


def reserved_from_env(ops: str) -> frozenset:
    return RESERVED | {n.strip().lower() for n in re.split(r"[,\s]+", ops or "") if n.strip()}


def sanitize(discord_username: str) -> str:
    """Best-effort valid MC name: lowercase, [a-z0-9_], 3..16 chars."""
    s = re.sub(r"[^a-z0-9_]", "_", (discord_username or "").lower())
    s = re.sub(r"_{2,}", "_", s).strip("_")
    s = s[:16]
    if not s:
        s = "player"
    while len(s) < 3:
        s += "_"
    return s


def lookalike(discord_username: str) -> bool:
    """True when sanitize() only got a short name by trimming symbols off the ends or padding it ("bob.", "_bob",
    "bob_", "x"): such a newcomer must not take the plain name the real "bob" would get (owner, 2026-12-06).
    Names cleaned in the middle ("steve.builder" -> "steve_builder") keep the clean name."""
    low = (discord_username or "").lower()
    if low != re.sub(r"^[^a-z0-9]+|[^a-z0-9]+$", "", low):
        return True
    core = re.sub(r"_{2,}", "_", re.sub(r"[^a-z0-9_]", "_", low)).strip("_")
    return len(core) < 3


def allocate(discord_username: str, taken: Callable[[str], bool]) -> str:
    """sanitize(), then add a numeric suffix until `taken(name)` is False. A lookalike() never gets the bare name."""
    base = sanitize(discord_username)
    if not lookalike(discord_username) and not taken(base):
        return base
    for n in range(2, 10000):
        suffix = str(n)
        candidate = base[: 16 - len(suffix)] + suffix
        if not taken(candidate):
            return candidate
    raise RuntimeError("could not allocate a username")


def is_valid(name: str) -> bool:
    return bool(VALID.match(name))
