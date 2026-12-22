"""The chat relay's RCON commands under hostile text (hard-test phase, skeptic "sx").

A line reaches a game server as ONE RCON packet holding ONE command, `smppolish discord "<name>" <message>` or
`smppolish fromserver <tag> "<name>" <message>`. What could go wrong, and why it can't:
  * a second command: Minecraft's RCON runs a packet's body as a single command (no `;`, no newline splitting), reads
    it up to the first NUL, and drops a connection whose packet is over 1460 bytes. So the body must hold no NUL, be
    one line and stay under that size.
  * another argument: the name is a Brigadier quoted string (only `\\` and `\"` are escapes), the message is the
    greedy rest. The parser below is Brigadier's (StringReader.readStringUntil / readUnquotedString), in Python.
"""
import random
import struct

import pytest

from smpbot import rcon, text

MC_RCON_MAX = 1460          # net.minecraft.server.rcon.thread.RconClient: one read of at most this many bytes


def brigadier(cmd: str, literals: list[str], word: bool) -> tuple[str | None, str, str]:
    """Parse `<literals...> [word] "<quoted>" <greedy>` like Brigadier would; raises ValueError where it would refuse."""
    pos = 0
    for lit in literals:
        if not cmd.startswith(lit + " ", pos):
            raise ValueError("literal")
        pos += len(lit) + 1
    where = None
    if word:
        end = pos
        while end < len(cmd) and (cmd[end].isascii() and (cmd[end].isalnum() or cmd[end] in "_-.+")):
            end += 1
        where, pos = cmd[pos:end], end
        if cmd[pos:pos + 1] != " ":
            raise ValueError("separator after the word")
        pos += 1
    if cmd[pos:pos + 1] != '"':
        raise ValueError("the name is always quoted")
    pos += 1
    out, escaped = [], False
    while True:
        if pos >= len(cmd):
            raise ValueError("unterminated quote")
        c = cmd[pos]
        pos += 1
        if escaped:
            if c not in '"\\':
                raise ValueError("bad escape")
            out.append(c)
            escaped = False
        elif c == "\\":
            escaped = True
        elif c == '"':
            break
        else:
            out.append(c)
    if cmd[pos:pos + 1] != " ":
        raise ValueError("separator after the name")
    return where, "".join(out), cmd[pos + 1:]


HOSTILE = ['"', '\\', '\\"', '" smppolish reload', '"\nop me', "\n", "\r\n", ";", "; op me", "\x00", "\x00op me",
           "§c", "<red>", "<click:run_command:/op me>x</click>", "\u202e", "\u200b", "a" * 600, "😀" * 300,
           '\\\\"', "\\n", "'", "`", "$(x)", "/op me", " ", "\t", "\x1b[2J", "\ud83d", "\udc00x", "\u2028", "\x85"]


def pieces(rng):
    n = rng.randint(1, 4)
    return "".join(rng.choice(HOSTILE + ["bob", "hi there", "x"]) for _ in range(n))


def one_packet_one_command(cmd: str) -> None:
    body = cmd.encode("utf-8")                    # (what rcon.packet does; must not raise)
    assert b"\x00" not in body, "a NUL would end the command early on the server"
    assert "\n" not in cmd and "\r" not in cmd, "one line"
    p = rcon.packet(7, 2, cmd)
    assert len(p) <= MC_RCON_MAX, f"{len(p)} bytes: the server drops the connection past {MC_RCON_MAX}"
    assert struct.unpack("<i", p[:4])[0] == len(p) - 4 and p.endswith(b"\x00\x00")


def test_another_servers_chat_is_always_one_command_with_the_text_as_data():
    rng = random.Random(20261222)
    for i in range(4000):
        name, msg = pieces(rng)[:32], pieces(rng)[:512]          # what events.py lets through from /event
        cmd = text.server_command("arena", name, msg)
        one_packet_one_command(cmd)
        where, got_name, got_msg = brigadier(cmd, ["smppolish", "fromserver"], word=True)
        assert where == "arena"
        assert got_name == text.relay_safe(name) and got_msg == text.relay_safe(msg)[:256], (name, msg, cmd)
        assert not any(ord(c) < 32 or 0xD800 <= ord(c) <= 0xDFFF for c in got_name + got_msg), (name, msg)


def test_a_discord_line_is_always_one_command_with_the_text_as_data():
    rng = random.Random(4)
    for i in range(4000):
        name = text.display_name(pieces(rng))
        msg = text.to_game(pieces(rng))
        if not msg:
            continue
        cmd = text.rcon_command(name, msg)
        one_packet_one_command(cmd)
        where, got_name, got_msg = brigadier(cmd, ["smppolish", "discord"], word=False)
        assert (got_name, got_msg) == (name, msg), (name, msg, cmd)


@pytest.mark.parametrize("name,msg", [
    ("bob\n[SMP] someone", "hi"),                 # a second, fake chat line under the first
    ("bob", "hi\x00smppolish reload"),            # the server reads the command up to the NUL
    ("bob\ud83d", "half an emoji \udc00"),        # can't be encoded: the relay task died with UnicodeEncodeError
    ("b\x00b", "x"),
])
def test_control_characters_from_a_side_server_never_reach_the_command(name, msg):
    cmd = text.server_command("arena", name, msg)
    one_packet_one_command(cmd)
    _, got_name, got_msg = brigadier(cmd, ["smppolish", "fromserver"], word=True)
    assert all(ord(c) >= 32 for c in got_name + got_msg)


def test_half_an_emoji_never_reaches_discord_either():
    """The same lone surrogate on the way to Discord: the whole batch (other players' lines of that second too) would be
    refused with it. Game chat can't hold one; a side server's /event can."""
    from smpbot import voice
    line = voice.chat_line("half\ud83d", "text \ude00 more", "fl\udc00", None, "season 0")
    assert not [c for c in line if 0xD800 <= ord(c) <= 0xDFFF], ascii(line)
    line.encode("utf-8")
    assert "text" in line and "more" in line and "half" in line
