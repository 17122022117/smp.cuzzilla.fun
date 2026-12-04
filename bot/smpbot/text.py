"""Discord -> game text cleanup and the RCON command that shows it in game."""
from __future__ import annotations

import re
import unicodedata

MAX_MSG = 256
MAX_NAME = 24
_CUSTOM_EMOJI = re.compile(r"<a?:(\w{1,32}):\d+>")
_SPACES = re.compile(r"\s+")


def _clean(s: str) -> str:
    s = "".join(" " if unicodedata.category(c).startswith("C") else c for c in s)
    return _SPACES.sub(" ", s).strip()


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
