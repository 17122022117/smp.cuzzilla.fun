"""Nobody forgets a side server. The owner's rule for a new one: cross chat, the tab list, /online, the bans, the watchdog, the
picture gallery, voice and the rest work on it from the first day. kitpvp was the first side server and is named everywhere such a
thing is set up, so: whatever names kitpvp has to name brawl too, or say here why it doesn't.

Two nets. A file that names kitpvp names brawl. And a passage that lists servers (kitpvp together with another side server, a line or
its neighbours) lists brawl as well: a file that knows brawl in one place and forgot it in another is the usual mistake."""
from __future__ import annotations

import re
import subprocess
from pathlib import Path

SMP = Path(__file__).resolve().parents[2]
OLD, NEW = re.compile(r"kitpvp", re.I), re.compile(r"brawl", re.I)
OTHERS = re.compile(r"\b(fps|race|plots|deathmatch|racing|museum|season.?0)\b", re.I)
NEAR = 2                       # lines above and below that still belong to a list

# Files about something else. The reason has to be true: a new entry here is a decision, not a way to get green.
NOT_ABOUT_SERVERS = {
    r"docs/.*": "plans and history: they tell what was, not what is wired",
    r"kitpvp/.*": "the arena's own files",
    r"(fps|race|plots)/README\.md": "another server's own page, kitpvp is only its example",
    r"client/UPSTREAM\.md": "history of the client's patches",
    r"client/test/.*|gateway/tests/.*|bot/tests/.*|.*/src/test/.*": "tests: brawl has its own, and these compare fixed lists",
    r"tools/kitpvp_box\.py": "reads the arena's map",
    r"smp/polish/.*/(KitPvp|KitDuels|Combat|RaceHud|PolishCommands)\.java": "the arena's game and duels, its 1.8 combat and its commands",
    r"smp/polish/.*/core/(KitSpec|Streaks|Duel|DuelPit|SpawnLine|CommandNames)\.java": "the arena's kits, streaks, duels and spawn edge, a comment",
    r"compose\.second\.yml|race/run\.sh|race/SECOND-COMPUTER\.md|tools/race(-move\.sh|_gate\.py|_backup\.py)": "Brawl and the plots can't move: they are woken through a folder on the main computer's disk",
    r"smp/polish/.*/WorldRules\.java": "a comment; the rules hold on every server",
}
# Single passages: file, a piece of the line, why
FINE = [
    ("CLAUDE.md", "docs/KITPVP-PLAN.md", "which plan is which"),
    ("CLAUDE.md", "batch 3 `docs/QOL3-PLAN.md`", "which plan is which"),
    ("gateway/smpgate/app.py", "Visit season 0", "the page before a season opens: only what is open to everybody by then"),
    ("gateway/smpgate/app.py", '("race", "fps", "kitpvp")', "the pages of the servers that are always up; the sleepers have /brawl-wait and /plots-wait"),
    ("gateway/smpgate/app.py", "(race|fps|kitpvp)", "the same"),
    ("gateway/smpgate/app.py", "page for /fps/ and /kitpvp/", "the same"),
    ("gateway/smpgate/app.py", 'if name not in ("fps", "kitpvp")', "the same"),
    ("gateway/smpgate/plots.py", 'return name in ("fps", "kitpvp") or', "the two without a switch; Brawl has BRAWL_LIVE"),
    ("nginx/mc.conf", "# /fps/ and /kitpvp/: like /game/", "the same pages; Brawl has @brawl_wait"),
    ("ops.sh", "can each run on a second computer", "Brawl and the plots can't move: they are woken through a folder on the main computer's disk"),
    ("ops.sh", "CAN_MOVE=(race fps kitpvp)", "the same"),
    ("ops.sh", "cmd_side", "the same"),
    ("ops.sh", "race|fps|kitpvp status|list", "the same"),
    ("tools/watchdog.py", "CAN_MOVE = ", "the same"),
    ("tools/watchdog.py", 'for s in ("smp", "museum", "kitpvp", "fps", "race"):', "RCON of the servers that are always up; a sleeper has check_sleeper"),
]


def tracked() -> list[str]:
    out = subprocess.run(["git", "ls-files", "-co", "--exclude-standard"], cwd=SMP, capture_output=True, text=True, check=True).stdout
    return [f for f in out.splitlines() if (SMP / f).is_file()]


def forgotten(name: str, text: str) -> list[str]:
    """What this file forgot, or nothing."""
    if any(re.fullmatch(p, name) for p in NOT_ABOUT_SERVERS) or not OLD.search(text):
        return []
    if not NEW.search(text):
        return [f"{name}: names kitpvp but never brawl"]
    lines, out = text.splitlines(), []
    for i, line in enumerate(lines):
        if not OLD.search(line) or any(f == name and piece in line for f, piece, _ in FINE):
            continue
        around = "\n".join(lines[max(0, i - NEAR):i + NEAR + 1])
        if OTHERS.search(OLD.sub("", line)) and not NEW.search(around):
            out.append(f"{name}:{i + 1}: a list of servers without brawl: {line.strip()[:140]}")
    return out


def test_every_place_that_names_kitpvp_knows_brawl():
    bad = []
    for f in tracked():
        try:
            bad += forgotten(f, (SMP / f).read_text())
        except UnicodeDecodeError:
            continue
    assert not bad, f"{len(bad)} places forget the Brawl server:\n" + "\n".join(bad)


def test_the_net_catches_what_it_is_for():
    assert forgotten("a.py", 'SIDES = ("kitpvp", "fps")') == ["a.py: names kitpvp but never brawl"]
    assert len(forgotten("a.py", 'A = ("kitpvp", "fps", "brawl")\n\n\n\nB = ("kitpvp", "fps")')) == 1
    assert not forgotten("a.py", 'for s in ("kitpvp", "fps",\n          "brawl"):')
    assert not forgotten("docs/X.md", "kitpvp and fps")


def test_the_exceptions_still_exist():
    files = tracked()
    for p in NOT_ABOUT_SERVERS:
        assert any(re.fullmatch(p, f) for f in files), f"no such file any more: {p}"
    for name, piece, _ in FINE:
        assert piece in (SMP / name).read_text(), f"{name}: {piece} is gone"
