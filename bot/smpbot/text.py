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


def cut16(s: str, n: int) -> str:
    """At most n UTF-16 units (Java String.length(), what smp-polish checks): an emoji counts 2, never split."""
    out, used = [], 0
    for c in s:
        w = 2 if ord(c) > 0xFFFF else 1
        if used + w > n:
            break
        out.append(c)
        used += w
    return "".join(out)


def len16(s: str) -> int:
    return sum(2 if ord(c) > 0xFFFF else 1 for c in s)


def not_a_player(name: str) -> str:
    """An unbound Discord user whose display name equals a player's name: marked so they can't pass as that player."""
    return cut16(name, MAX_NAME - 10) + " (discord)"


_SPOILER = re.compile(r"\|\|(.+?)\|\|", re.S)
_FENCE = re.compile(r"```(?:[a-zA-Z0-9_+-]*\n)?(.*?)```", re.S)
_PAIRED = re.compile(r"(\*\*\*|\*\*|__|~~|`)(?=\S)(.+?)(?<=\S)\1", re.S)
_QUOTE = re.compile(r"^(>>> |> )", re.M)
_HEADING = re.compile(r"^-?#{1,3} ", re.M)


def _plain(s: str) -> str:
    """Discord markdown → what a reader would see: no **, __, ~~, `code` or > quote marks; spoilers stay hidden."""
    s = _SPOILER.sub("[spoiler]", s)
    s = _FENCE.sub(lambda m: m.group(1), s)
    for _ in range(3):                           # nested (**__x__**)
        s = _PAIRED.sub(lambda m: m.group(2), s)
    s = _QUOTE.sub("", s)
    return _HEADING.sub("", s)


def _attachment(content_type: str, voice: bool) -> str:
    t = (content_type or "").lower()
    if t.startswith("image/"):
        return "[image]"
    if t.startswith("video/"):
        return "[video]"
    if t.startswith("audio/"):
        return "[voice message]" if voice else "[audio]"
    return "[file]"


def to_game(content: str, attachments: list[str] = (), stickers: int = 0, voice: bool = False,
            forwarded: str | None = None, poll: str | None = None, reply_to: str | None = None) -> str:
    """`content` = discord.py clean_content (mentions already resolved to @name). attachments = content types.
    forwarded: a forwarded message's text; poll: a poll's question; reply_to: the name the message answers."""
    parts = [_CUSTOM_EMOJI.sub(r":\1:", _plain(content or ""))]
    if forwarded is not None:
        parts.append("[forwarded] " + _CUSTOM_EMOJI.sub(r":\1:", _plain(forwarded)))
    if poll:
        parts.append("[poll] " + _plain(poll))
    parts += [_attachment(t, voice) for t in attachments] + ["[sticker]"] * stickers
    s = _clean(" ".join(parts))
    if s and reply_to:
        s = f"↪ {display_name(reply_to)}: {s}"
    return s if len16(s) <= MAX_MSG else cut16(s, MAX_MSG - 1) + "…"


def display_name(name: str) -> str:
    s = cut16(_clean(name), MAX_NAME).strip()
    return s or "someone"


def rcon_command(name: str, msg: str) -> str:
    """`smppolish discord "<name>" <message>` (brigadier quoted string + greedy rest)."""
    q = name.replace("\\", "\\\\").replace('"', '\\"')
    return f'smppolish discord "{q}" {msg}'


def relay_safe(s: str) -> str:
    """One line of plain text for an RCON command: no control characters (a newline in a name drew a second, fake chat
    line; a NUL ends the command early on the server), no half emoji (can't be encoded: the relay task died), no § codes.
    Game chat never has any of these (the server refuses them); a side server's /event could send them."""
    return _clean(s)


# An [item] card's code from smp-polish (core/ItemCard.encode: base64url, at most 1200 characters).
ITEM_CODE = re.compile(r"[A-Za-z0-9_-]{1,1200}")


def server_command(where: str, name: str, msg: str, item: str | None = None) -> str:
    """`smppolish fromserver <smp|arena> "<name>" <message>`: the other server's game chat (one line, plugin caps 256).
    With an [item] card: `smppolish fromserveritem <where> "<name>" <code> <message>` (the plugin re-checks the code)."""
    q = relay_safe(name).replace("\\", "\\\\").replace('"', '\\"')
    flat = relay_safe(msg)[:256]
    if item is not None and ITEM_CODE.fullmatch(item):
        return f'smppolish fromserveritem {where} "{q}" {item} {flat}'
    return f'smppolish fromserver {where} "{q}" {flat}'
