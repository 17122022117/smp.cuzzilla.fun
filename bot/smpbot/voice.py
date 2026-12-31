"""Everything the bot says, in the smp.cuzzilla.fun voice (docs/BRANDING.md). Public lines only: never a player name
before the site reveals it, never what the countdown is for."""
from __future__ import annotations

import math
import re

SITE = "smp.cuzzilla.fun"
GAME_SITE = "https://play.smp.cuzzilla.fun:8443"     # the map, stats, gallery (behind the Discord login)
MAX_POST = 1900
REDACTED = "█" * 10  # fixed length: says nothing about the name

TRANSMISSION_LINES = [
    "a familiar signal.",
    "decoding complete.",
    "someone answered.",
    "the frequency is getting crowded.",
    "origin confirmed.",
    "you know this one.",
]


def transmission(n: int, url: str) -> str:
    """Cryptic post for transmission n (1-based). No name, no mention: the site does the reveal."""
    line = TRANSMISSION_LINES[(n - 1) % len(TRANSMISSION_LINES)]
    return (f"▚▚ **TRANSMISSION {n:02d} RECEIVED** ▚▚\n"
            f"`{REDACTED}` WILL RETURN IN {SITE.upper()}\n"
            f"-# {line}\n{url}")


def status_lines(state: dict | None, now_ms: int, test_phase: bool) -> list[str]:
    """Custom status rotation. `state` is the public /api/state (None when the site was unreachable)."""
    lines = ["▚ receiving transmissions", SITE]
    if test_phase:
        lines.append("▚ signal test in progress")
    if state:
        target = state.get("target")
        if isinstance(target, (int, float)) and target > now_ms:
            lines.insert(0, f"T-{math.ceil((target - now_ms) / 86_400_000)}")
        elif state.get("finale"):
            lines = ["▚ signal acquired", SITE]
    return lines


def recap(day: int, length: int, lines: list[str], final: bool = False) -> list[str]:
    """End-of-day post (season), split into Discord-sized messages. `lines` are smp-polish's daily title lines as plain
    text. final: the season-end post (its own header, so it never reads as one more "DAY n / n")."""
    if final:
        head = "▚▚ **SEASON OVER** ▚▚"
    elif day == length + 1 and length > 0:      # the recap the day after the end: the season's last hours
        head = "▚ **THE LAST HOURS** ▚"
    else:
        head = f"▚ **DAY {day} / {length}** ▚" if 0 < day <= length else f"▚ **DAY {day}** ▚"
    rows = [f"› {escape_md(l)}"[:MAX_POST] for l in lines if l.strip()] or ["› a quiet day."]
    out, cur = [], head
    for r in rows + [f"-# {SITE}"]:
        if len(cur) + 1 + len(r) > MAX_POST:
            out.append(cur)
            cur = r
        else:
            cur += "\n" + r
    out.append(cur)
    return out


def signal_drop(event: str, x: int, z: int, unlock: int = 0, player: str | None = None) -> str:
    """Signal Drops (smp-polish SignalDrops): a supply pod came down / was claimed / went quiet."""
    if event == "detected":
        return (f"▚▚ **SIGNAL DETECTED** ▚▚\n"
                f"a supply pod came down at **{x}, {z}** · it opens in {unlock} min · first to take something claims it\n"
                f"-# the map: <{GAME_SITE}/map/>")
    if event == "claimed":
        return f"▚ **{escape_md(player or 'someone')}** claimed the signal pod at {x}, {z}"
    return "▚ the signal went quiet · the pod is gone" + (f" (claimed by **{escape_md(player)}**)" if player else " (nobody got to it)")


_LUCKY = {
    "netherite": "▚▚ **JACKPOT** ▚▚ **{p}** opened a lucky block · 3 netherite ingots",
    "totem": "▚▚ **JACKPOT** ▚▚ **{p}** opened a lucky block · a totem of undying",
    "loader": "▚▚ **JACKPOT** ▚▚ **{p}** opened a lucky block · a chunk loader",
    "sheep": "▚ **{p}** opened a lucky block · it was sheep. sixteen of them, every colour",
    "confetti": "▚ **{p}** opened a lucky block · confetti. just confetti",
    "dead-bush": "▚ **{p}** opened a lucky block · a chest with one dead bush in it",
}


def lucky(outcome: str, player: str) -> str:
    """Lucky blocks: a jackpot, or one of the odd results worth a laugh (events.py checks the outcome)."""
    return _LUCKY[outcome].format(p=escape_md(player))


def base_raid() -> str:
    """Bases (smp-polish BaseRaids): the DM to a base's owner when somebody starts breaking its block."""
    return (f"▚▚ **YOUR BASE IS BEING RAIDED** ▚▚\n"
            f"someone is breaking your base block on smp.cuzzilla.fun right now, you have about 8 minutes\n"
            f"-# get in there: <{GAME_SITE}/>")


def base_alarm(people: int, base: str | None = None) -> str:
    """Bases (smp-polish BaseAlarm): the DM when somebody who isn't a friend came onto that land. Never who it was. base: whose
    base, for a friend of theirs who asked to be told too; None = the reader's own."""
    whose, block = (f"{escape_md(base)}'s base", "the base alarm there") if base else ("your base", "your base alarm")
    who = "someone who isn't a friend" if people == 1 else f"{people} people who aren't friends"
    head = "SOMEONE IS" if people == 1 else f"{people} PEOPLE ARE"
    return (f"▚ **{head} IN {'A FRIEND' + chr(39) + 'S' if base else 'YOUR'} BASE** ▚\n"
            f"{who} just came into {whose} on smp.cuzzilla.fun\n"
            f"they can't break, build or open chests there without a raid, and that only starts while the owner or a friend is online\n"
            f"-# play: <{GAME_SITE}/> · no more of these: click {block} in the game")


def base_alarm_test(base: str | None = None) -> str:
    """The alarm menu's "send a test"."""
    return (f"▚ **BASE ALARM TEST** ▚\n"
            f"this works: a message like this comes when someone who isn't a friend is in {escape_md(base) + chr(39) + 's' if base else 'your'} base on smp.cuzzilla.fun")


def lap_time(v: float) -> str:
    """1:02.345 (minutes only when there are any)."""
    ms = int(round(v * 1000))
    m, rest = divmod(ms, 60000)
    return f"{m}:{rest // 1000:02d}.{rest % 1000:03d}" if m else f"{rest // 1000}.{rest % 1000:03d}"


RECORD_BOARDS = {"trial": "time trial ", "race": "race lap "}


def track_record(player: str, track: str, car: str, lap: float, cls: str | None = None, board: str | None = None,
                 called: str | None = None) -> str:
    """Racing: a new track record (records only, owner 12-23). `called`: the car's name and kind as the server sends them
    ("Diplomat (sedan)"; CarNames is the table); None: a race server from before 12-29, then the id in capitals. The class when it was one; the
    board it fell on (time trials and races have records of their own; None: a race server from before 12-27)."""
    kind = RECORD_BOARDS.get(board, "" if cls else "track ")
    what = f"the {escape_md(cls)} {kind}record" if cls else f"the {kind}record"
    return (f"▚ **{escape_md(player)}** set {what} on **{escape_md(track)}** · {escape_md(called or car.replace('_', ' ').title())} · "
            f"**{lap_time(lap)}**")


_MD = set("\\*_~`|>[]()#")
_URL = re.compile(r"(?i)\b(?:https?://|www\.)[^\s<>“”]+")


def escape_md(s: str) -> str:
    """Escape Discord markdown and defuse mentions (allowed_mentions=none is the real guard; this keeps it readable)."""
    out = "".join("\\" + c if c in _MD else c for c in s)
    out = out.replace("@", "@​")
    if out.startswith("-"):
        out = "\\" + out
    return out


def _flat(s: str) -> str:
    """One plain line: NFKC folds look-alike letters (math bold 𝐒 -> S), line/paragraph separators and format controls
    (RLO, zero-width) go, so a chat message can't draw a fake second line under someone else's name."""
    import unicodedata
    s = unicodedata.normalize("NFKC", s or "")
    return "".join(" " if unicodedata.category(c) in ("Zl", "Zp", "Cc", "Cf", "Cs") else c for c in s)


# input badges (smp-polish InputBadges): the game shows pixel icons from the client's own font; Discord gets emoji
INPUT_EMOJI = {"kbm": "⌨️", "pad": "🎮", "touch": "📱"}


def chat_line(name: str, msg: str, flair: str | None = None, input_mode: str | None = None, where: str | None = None) -> str:
    """Game chat as posted in Discord (same order as in game: ✦flair✦ [input] name » msg). where: the side server it
    came from ("kitpvp", "brawl", "season 0"), shown first; None = the smp itself."""
    name, msg, flair = _flat(name), _flat(msg), _flat(flair) if flair else flair
    pre = f"`{where}` " if where else ""
    pre += f"✦{escape_md(flair)}✦ " if flair and flair.strip() else ""
    badge = INPUT_EMOJI.get(input_mode or "")
    if badge:
        pre += badge + " "
    return f"{pre}**{escape_md(name)}** » {escape_md(msg)}"


def _caption(caption: str) -> str:
    """Markdown-escaped, except links: those are kept verbatim inside <…>, which Discord shows without a preview."""
    out, at = [], 0
    for m in _URL.finditer(caption):
        out.append(escape_md(caption[at:m.start()]))
        out.append("<" + m.group(0).replace("@", "%40") + ">")
        at = m.end()
    out.append(escape_md(caption[at:]))
    return "".join(out)


def gallery_line(name: str, caption: str, url: str) -> str:
    """The #general post when someone posts a screenshot to the gallery (owner: a normal message; the picture comes
    from the link's own preview, no attachment; the gateway serves Discord a preview card for it)."""
    name, caption = _flat(name).strip(), _flat(caption).strip()
    line = f"📸 **{escape_md(name)}** posted a screenshot in the gallery"
    if caption:
        # a link in the caption stays text: <url> gets no preview, so only the gallery link below embeds
        line += f": “{_caption(caption)}”"
    return f"{line}\n{url}"
