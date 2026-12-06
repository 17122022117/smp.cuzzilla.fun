"""Discord -> game text cleanup and the RCON command that shows it in game."""
from __future__ import annotations

import re
import unicodedata

MAX_MSG = 256
MAX_NAME = 24
_CUSTOM_EMOJI = re.compile(r"<a?:(\w{1,32}):\d+>")
_SPACES = re.compile(r"\s+")


# blank-looking letters people use to pad fake lines, and the section sign (legacy colour codes)
_INVISIBLE = set("\u3164\u115f\u1160\uffa0\u2800\u180e\u17b4\u17b5")


def _clean(s: str) -> str:
    s = "".join(" " if unicodedata.category(c).startswith("C") or c in _INVISIBLE else c for c in s)
    s = s.replace("§", "")
    return _SPACES.sub(" ", s).strip()


def not_a_player(name: str) -> str:
    """An unbound Discord user whose display name equals a player's name: marked so they can't pass as that player."""
    return name[: MAX_NAME - 10] + " (discord)"


def to_game(content: str, attachments: list[str] = (), stickers: int = 0) -> str:
    """`content` = discord.py clean_content (mentions already resolved to @name). attachments = content types."""
    s = _CUSTOM_EMOJI.sub(r":\1:", content)
    tags = [("[image]" if (t or "").startswith("image/") else "[file]") for t in attachments] + ["[sticker]"] * stickers
    s = _clean(" ".join([s, *tags]))
    return s if len(s) <= MAX_MSG else s[: MAX_MSG - 1] + "…"


def display_name(name: str) -> str:
    s = _clean(name)[:MAX_NAME].strip()
    return s or "someone"


def rcon_command(name: str, msg: str) -> str:
    """`smppolish discord "<name>" <message>` (brigadier quoted string + greedy rest)."""
    q = name.replace("\\", "\\\\").replace('"', '\\"')
    return f'smppolish discord "{q}" {msg}'
