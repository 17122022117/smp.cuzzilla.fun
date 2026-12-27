import struct
import time

import pytest

from smpgate import mcproto, names, sessions
from smpgate.db import DB


# ---------------------------------------------------------------- mcproto

@pytest.mark.parametrize("v", [0, 1, 127, 128, 255, 25565, 2097151, 2147483647, -1])
def test_varint_roundtrip(v):
    enc = mcproto.write_varint(v)
    assert mcproto.read_varint(enc, 0) == (v, len(enc))


def test_varint_incomplete_and_too_long():
    with pytest.raises(mcproto.Incomplete):
        mcproto.read_varint(b"\x80\x80", 0)
    with pytest.raises(mcproto.ProtocolError):
        mcproto.read_varint(b"\x80\x80\x80\x80\x80\x01", 0)


def test_offline_uuid_matches_java():
    # Well-known offline-mode UUID for "Notch"
    assert mcproto.uuid_str(mcproto.offline_uuid("Notch")) == "b50ad385-829d-3141-a216-7e7d7539ba7f"


def handshake(addr="wss://play.test:8443/connect", port=25565, intent=2, proto=775):
    return mcproto.frame(mcproto.build_handshake(proto, addr, port, intent))


def login_start(name="Notch", uuid=b"\x11" * 16):
    return mcproto.frame(b"\x00" + mcproto.write_string(name) + uuid)


def test_rewriter_login_forces_name():
    rw = mcproto.LoginRewriter("player1", "play.test", 25577)
    out = rw.feed(handshake() + login_start("Notch"))
    assert rw.done and rw.intent == 2 and rw.client_name == "Notch"
    body, p = mcproto.read_frame(out, 0)
    assert mcproto.parse_handshake(body) == (775, "play.test", 25577, 2)
    body, p2 = mcproto.read_frame(out, p)
    name, uuid = mcproto.parse_login_start(body)
    assert name == "player1" and uuid == mcproto.offline_uuid("player1")
    assert out[p2:] == b""
    # held until Velocity answers, then everything flows untouched
    assert rw.feed(b"early") == b""
    assert rw.server_spoke() == b"early"
    assert rw.feed(b"more") == b"more"
    assert rw.server_spoke() == b""


def test_rewriter_refuses_bytes_after_login_start_in_same_buffer():
    # one WS message carrying a second Login Start must never reach Velocity's initial login handler
    with pytest.raises(mcproto.ProtocolError):
        mcproto.LoginRewriter("p", "h", 1).feed(handshake() + login_start("x") + login_start("victim"))
    with pytest.raises(mcproto.ProtocolError):
        mcproto.LoginRewriter("p", "h", 1).feed(handshake() + login_start("x") + b"\x01")


def test_rewriter_holds_a_second_login_start_until_the_server_spoke():
    rw = mcproto.LoginRewriter("p", "h", 1)
    rw.feed(handshake() + login_start("x"))
    assert rw.feed(login_start("victim")) == b""        # a separate WS message: held, not forwarded
    assert rw.server_spoke() == login_start("victim")  # only after Velocity left its initial handler


def test_rewriter_hold_is_bounded():
    rw = mcproto.LoginRewriter("p", "h", 1)
    rw.feed(handshake() + login_start("x"))
    with pytest.raises(mcproto.ProtocolError):
        rw.feed(b"x" * (mcproto.MAX_PREAMBLE + 1))


def test_rewriter_byte_by_byte():
    data = handshake() + login_start("evil")
    rw = mcproto.LoginRewriter("good_guy", "h", 1)
    out = b"".join(rw.feed(data[i:i + 1]) for i in range(len(data)))
    ref = mcproto.LoginRewriter("good_guy", "h", 1).feed(data)
    assert out == ref and rw.done


def test_rewriter_status_passthrough():
    rw = mcproto.LoginRewriter("x" * 3, "play.test", 25577)
    ping = mcproto.frame(b"\x00")
    out = rw.feed(handshake(intent=1) + ping)
    assert rw.done and rw.intent == 1
    body, p = mcproto.read_frame(out, 0)
    assert mcproto.parse_handshake(body)[3] == 1
    assert out[p:] == ping


def test_rewriter_transfer_intent_is_rewritten():
    rw = mcproto.LoginRewriter("player1", "h", 1)
    out = rw.feed(handshake(intent=3) + login_start("Notch"))
    body, p = mcproto.read_frame(out, 0)
    body, _ = mcproto.read_frame(out, p)
    assert mcproto.parse_login_start(body)[0] == "player1"


@pytest.mark.parametrize("bad", [
    mcproto.frame(b"\x05abc"),                                    # not a handshake
    handshake(intent=7),                                           # bad intent
    mcproto.frame(mcproto.build_handshake(1, "a", 1, 2) + b"x"),   # trailing bytes
    b"\xFE\x01\xFA",                                               # legacy ping
])
def test_rewriter_rejects_garbage(bad):
    with pytest.raises(mcproto.ProtocolError):
        mcproto.LoginRewriter("p", "h", 1).feed(bad)


def test_rewriter_rejects_unknown_login_layout():
    with pytest.raises(mcproto.ProtocolError):
        mcproto.LoginRewriter("p", "h", 1).feed(handshake() + mcproto.frame(b"\x00" + mcproto.write_string("Notch")))


def test_rewriter_rejects_oversized_preamble():
    rw = mcproto.LoginRewriter("p", "h", 1)
    rw.feed(handshake())
    with pytest.raises(mcproto.ProtocolError):
        rw.feed(mcproto.write_varint(5000))


def test_probe_detection():
    assert mcproto.is_handshake_start(handshake())
    assert mcproto.is_handshake_start(handshake() + login_start())
    assert mcproto.is_handshake_start(handshake()[:4])          # split frame
    assert not mcproto.is_handshake_start(b"\x01\x02\x00\x01\x00\x03")  # eagler client version
    assert not mcproto.is_handshake_start(b"")


def test_proxy_v2_header():
    h = mcproto.proxy_v2_header("203.0.113.7", 5555, "10.0.0.2", 25577)
    assert h.startswith(mcproto.PROXY_V2_SIG) and h[12] == 0x21 and h[13] == 0x11
    assert struct.unpack(">H", h[14:16])[0] == 12
    assert h[16:20] == bytes([203, 0, 113, 7]) and struct.unpack(">HH", h[24:28]) == (5555, 25577)
    h6 = mcproto.proxy_v2_header("2001:db8::1", 1, "127.0.0.1", 2)
    assert h6[13] == 0x21 and struct.unpack(">H", h6[14:16])[0] == 36


# ---------------------------------------------------------------- names

@pytest.mark.parametrize("given,expected", [
    ("cuzzilla.daspinna", "cuzzilla_daspinn"),
    ("Steve", "steve"),
    ("a", "a__"),
    ("..", "player"),
    ("x__y", "x_y"),
    ("élan", "lan"),
    ("averyveryverylongusername", "averyveryverylon"),
])
def test_sanitize(given, expected):
    out = names.sanitize(given)
    assert out == expected and names.is_valid(out)


def test_allocate_collisions():
    taken = {"bob", "bob2"}
    assert names.allocate("bob", taken.__contains__) == "bob3"
    taken = {"abcdefghijklmnop"}
    assert names.allocate("abcdefghijklmnopq", taken.__contains__) == "abcdefghijklmno2"


@pytest.mark.parametrize("given,expected", [
    ("bob", "bob"), ("Steve", "steve"), ("steve.builder", "steve_builder"), ("x__y", "x_y"),
    ("bob.", "bob2"), ("_bob", "bob2"), ("bob_", "bob2"), (".bob.", "bob2"), ("a", "a__2"), ("..", "player2"),
    ("averyveryverylongusername.", "averyveryverylo2"),
])
def test_allocate_lookalikes_never_get_the_plain_name(given, expected):
    out = names.allocate(given, set().__contains__)
    assert out == expected and names.is_valid(out)


def test_lookalike_first_does_not_squat_the_real_name(tmp_path):
    db = DB(str(tmp_path / "g.db"), reserved=frozenset())
    assert db.login("1", "bob.").mc_name == "bob2"
    assert db.login("2", "_bob").mc_name == "bob3"
    assert db.login("3", "bob").mc_name == "bob", "a lookalike took the real player's name"


# ---------------------------------------------------------------- sessions

def test_sessions_roundtrip_and_tamper():
    s = "k" * 32
    t = sessions.sign(s, "session", {"uid": "1"})
    assert sessions.verify(s, "session", t, 60)["uid"] == "1"
    assert sessions.verify(s, "state", t, 60) is None           # wrong purpose
    assert sessions.verify("x" * 32, "session", t, 60) is None  # wrong key
    raw, mac = t.split(".")
    assert sessions.verify(s, "session", raw[:-2] + "AA." + mac, 60) is None
    assert sessions.verify(s, "session", None, 60) is None
    assert sessions.verify(s, "session", "garbage", 60) is None


def test_sessions_expiry(monkeypatch):
    s = "k" * 32
    t = sessions.sign(s, "session", {"uid": "1"})
    monkeypatch.setattr(time, "time", lambda: 10**12)
    assert sessions.verify(s, "session", t, 60) is None


# ---------------------------------------------------------------- db

def test_db_login_locks_name(tmp_path):
    db = DB(str(tmp_path / "g.db"))
    a = db.login("1", "Steve")
    b = db.login("2", "steve")
    assert a.mc_name == "steve" and b.mc_name == "steve2"
    again = db.login("1", "renamed_on_discord")
    assert again.mc_name == "steve"                    # locked
    db.rename("1", "Alex")
    assert db.find("alex").discord_id == "1"
    with pytest.raises(ValueError):
        db.rename("2", "ALEX")                          # case-insensitive clash
    with pytest.raises(ValueError):
        db.rename("2", "no spaces")
    db.set_banned("2", True)
    assert db.get("2").banned


# ---------------------------------------------------------------- self-backup (found by the restore drill)
def test_gateway_backup_is_consistent_rotates_and_mirrors_skins(tmp_path):
    from smpgate.backup import backup_once
    from smpgate.db import DB
    import sqlite3
    db_path = tmp_path / "data" / "gateway.db"
    db_path.parent.mkdir()
    db = DB(str(db_path))
    db.login("111", "steve")
    skins = db_path.parent / "skins"
    skins.mkdir()
    (skins / "111.png").write_bytes(b"png")
    (db_path.parent / "stats-kitpvp.json").write_text('{"server": "kitpvp"}')   # the arena's only off-server copy
    out = tmp_path / "backups"
    paths = [backup_once(db.conn, str(db_path), str(out), keep=3, now=1_700_000_000 + i) for i in range(5)]
    kept = sorted(p.name for p in out.glob("gateway-*.db"))
    assert kept == sorted(p.name for p in paths[-3:]), kept               # newest 3
    restored = sqlite3.connect(paths[-1])
    assert restored.execute("SELECT mc_name FROM players WHERE discord_id='111'").fetchone() == ("steve",)
    assert (out / "gateway-skins" / "111.png").read_bytes() == b"png"
    assert (out / "gateway-stats" / "20231114" / "stats-kitpvp.json").read_text() == '{"server": "kitpvp"}'
    (skins / "111.png").unlink()                                          # a skin reset reaches the mirror
    backup_once(db.conn, str(db_path), str(out), keep=3, now=1_800_000_000)
    assert not (out / "gateway-skins" / "111.png").exists()
    assert (out / "gateway-skins" / "removed" / "111.png").read_bytes() == b"png", "kept aside, not deleted"
    assert not list(out.glob("*.tmp"))
    assert all(p.stat().st_mode & 0o077 == 0 for p in out.glob("gateway-*.db")), "Discord IDs world-readable"


def test_gateway_backup_mirrors_the_gallery_and_lets_deleted_shots_go_later(tmp_path):
    from smpgate.backup import backup_once, DAILY_DAYS
    from smpgate.db import DB
    db_path = tmp_path / "data" / "gateway.db"
    db_path.parent.mkdir()
    db = DB(str(db_path))
    shots = db_path.parent / "gallery"
    shots.mkdir()
    for n in ("aa.jpg", "aa.thumb.jpg"):
        (shots / n).write_bytes(b"jpg")
    out, t = tmp_path / "backups", 1_800_000_000
    backup_once(db.conn, str(db_path), str(out), keep=3, now=t)
    assert sorted(p.name for p in (out / "gateway-gallery").glob("*.jpg")) == ["aa.jpg", "aa.thumb.jpg"]
    for n in ("aa.jpg", "aa.thumb.jpg"):                                 # the poster deleted it
        (shots / n).unlink()
    backup_once(db.conn, str(db_path), str(out), keep=3, now=t + 3600)
    assert not list((out / "gateway-gallery").glob("*.jpg"))
    assert len(list((out / "gateway-gallery" / "removed").glob("*.jpg"))) == 2, "kept aside for a while"
    backup_once(db.conn, str(db_path), str(out), keep=3, now=t + 3600 + DAILY_DAYS * 86400 + 60)
    assert not list((out / "gateway-gallery" / "removed").glob("*.jpg")), "then really gone"


def test_gateway_backup_mirrors_schematics_and_keeps_deleted_ones_a_while(tmp_path):
    from smpgate.backup import backup_once, DAILY_DAYS
    from smpgate.db import DB
    db_path = tmp_path / "data" / "gateway.db"
    db_path.parent.mkdir()
    db = DB(str(db_path))
    mine = db_path.parent / "schematics" / "111"
    mine.mkdir(parents=True)
    for n in ("aaaaaaaaaaaaaaaa.nbt", "aaaaaaaaaaaaaaaa.json", "bbbbbbbbbbbbbbbb.nbt", "bbbbbbbbbbbbbbbb.json", "x.nbt.tmp"):
        (mine / n).write_bytes(b"v1")
    out, t = tmp_path / "backups", 1_800_000_000
    m = out / "gateway-schematics"
    backup_once(db.conn, str(db_path), str(out), keep=3, now=t)
    assert sorted(p.name for p in (m / "111").iterdir()) == ["aaaaaaaaaaaaaaaa.json", "aaaaaaaaaaaaaaaa.nbt",
                                                              "bbbbbbbbbbbbbbbb.json", "bbbbbbbbbbbbbbbb.nbt"]
    for n in ("bbbbbbbbbbbbbbbb.nbt", "bbbbbbbbbbbbbbbb.json"):           # the player deleted one
        (mine / n).unlink()
    backup_once(db.conn, str(db_path), str(out), keep=3, now=t + 3600)
    assert sorted(p.name for p in (m / "111").iterdir()) == ["aaaaaaaaaaaaaaaa.json", "aaaaaaaaaaaaaaaa.nbt"]
    assert len(list((m / "removed" / "111").iterdir())) == 2, "kept aside for a while"
    backup_once(db.conn, str(db_path), str(out), keep=3, now=t + 3600 + DAILY_DAYS * 86400 + 60)
    assert not (m / "removed" / "111").exists(), "then really gone"
    assert (m / "111" / "aaaaaaaaaaaaaaaa.nbt").read_bytes() == b"v1"


def _gw_db(tmp_path, n):
    from smpgate.db import DB
    db_path = tmp_path / "data" / "gateway.db"
    db_path.parent.mkdir(exist_ok=True)
    db = DB(str(db_path), reserved=frozenset())
    for i in range(n):
        db.login(str(100 + i), f"player{i:02d}x")
    return db, db_path


def test_gateway_backup_keeps_daily_copies_and_at_least_one(tmp_path):
    from smpgate.backup import backup_once
    db, db_path = _gw_db(tmp_path, 1)
    out = tmp_path / "backups"
    day = 86400
    t0 = 1_900_000_000 - 1_900_000_000 % day            # midnight UTC
    for d in range(20):                                   # 4 copies a day for 20 days
        for h in (0, 6, 12, 18):
            backup_once(db.conn, str(db_path), str(out), keep=3, now=t0 + d * day + h * 3600)
    kept = sorted(p.name for p in out.glob("gateway-*.db"))
    days = {n[8:16] for n in kept}
    assert len(days) == 15 and len(kept) == 15 + 2, kept  # newest 3 (2 share today's) + one per day, 14 days back
    backup_once(db.conn, str(db_path), str(out), keep=0, now=t0 + 30 * day)
    assert list(out.glob("gateway-*.db")), "keep=0 must still keep a copy"


def test_gateway_backup_after_a_big_player_drop_prunes_nothing(tmp_path):
    from smpgate.backup import backup_once
    db, db_path = _gw_db(tmp_path, 10)
    out = tmp_path / "backups"
    for i in range(3):
        backup_once(db.conn, str(db_path), str(out), keep=3, now=1_900_000_000 + i * 3600)
    db.conn.execute("DELETE FROM players WHERE discord_id != '100'")        # data loss
    db.conn.commit()
    for i in range(5):
        backup_once(db.conn, str(db_path), str(out), keep=3, now=1_900_100_000 + i * 3600)
    assert len(list(out.glob("gateway-*.db"))) == 8, "the good copies were rotated out after the loss"


def test_gateway_backup_waits_when_the_newest_copy_is_recent(tmp_path):
    from smpgate.backup import backup_once, seconds_until_due
    db, db_path = _gw_db(tmp_path, 1)
    out = tmp_path / "backups"
    assert seconds_until_due(str(out), 6) == 0
    backup_once(db.conn, str(db_path), str(out), keep=3)
    assert 6 * 3600 - 60 < seconds_until_due(str(out), 6) <= 6 * 3600


def test_loadtest_bots_are_members_only_inside_their_window_and_never_asked_of_discord():
    import asyncio
    import time
    from types import SimpleNamespace
    from smpgate.discord import Discord, DiscordError

    cfg = SimpleNamespace(loadtest_until=0.0, member_cache_seconds=60, member_grace_seconds=600, required_role_id=None)
    d = Discord.__new__(Discord)
    d.cfg, d._cache, d._inflight = cfg, {}, {}
    asked = []

    async def fetch(uid):
        asked.append(uid)
        raise DiscordError("offline")
    d._fetch_member = fetch

    async def go():
        assert await d.is_member("loadtest-1") is False                 # no window: outsider
        cfg.loadtest_until = time.time() + 600
        assert await d.is_member("loadtest-1") is True
        cfg.loadtest_until = time.time() - 1
        assert await d.is_member("loadtest-1", force=True) is False     # expired
        try:
            await d.is_member("111")                                    # real IDs still go to Discord
            raise AssertionError("expected the Discord lookup")
        except DiscordError:
            pass
    asyncio.run(go())
    assert asked == ["111"], "bot accounts must never be looked up on Discord"


# ---------------------------------------------------------------- identity hardening (2026-12-06)
def test_freed_names_are_never_reissued(tmp_path):
    db = DB(str(tmp_path / "g.db"), reserved=frozenset())
    db.login("1", "bob")
    db.rename("1", "robert")
    assert db.login("2", "bob").mc_name != "bob", "a renamed player's old name went to a newcomer"
    db.login("3", "carl")
    db.delete("3")
    assert db.login("4", "carl").mc_name != "carl", "a forgotten player's name went to a newcomer"
    db.rename("1", "bob")                             # but the player can take their own old name back
    assert db.get("1").mc_name == "bob"


def test_case_only_rename_is_refused(tmp_path):
    db = DB(str(tmp_path / "g.db"), reserved=frozenset())
    db.login("1", "bob")
    with pytest.raises(ValueError, match="case-only"):
        db.rename("1", "Bob")


def test_forget_refuses_a_banned_player(tmp_path):
    db = DB(str(tmp_path / "g.db"), reserved=frozenset())
    db.login("1", "griefer")
    db.set_banned("1", True)
    with pytest.raises(ValueError, match="banned"):
        db.delete("1")
    assert db.get("1").banned


def test_reserved_and_op_names_are_not_auto_assigned(tmp_path):
    db = DB(str(tmp_path / "g.db"), reserved=names.reserved_from_env("TheOwner, other_op"))
    assert db.login("1", "admin").mc_name != "admin"
    assert db.login("2", "theowner").mc_name != "theowner", "an op name went to whoever logged in first"
    assert db.login("3", "Other.Op").mc_name != "other_op"
    db.rename("2", "TheOwner")                         # the owner can still bind it on purpose
    assert db.get("2").mc_name == "TheOwner"


# ---------------------------------------------------------------- mcproto edges (audit TEST)
@pytest.mark.parametrize("buf,err", [
    (b"\xff\xff\xff\xff\xff\x01", "varint too long"),
    (mcproto.write_varint(5) + b"ab", None),                       # declared 5 bytes, only 2: wait for more (Incomplete)
    (mcproto.write_varint(4) + b"\xff\xfe\xfd\xfc", "bad utf-8"),
    (mcproto.write_varint(-1 & 0xFFFFFFFF), "string length out of range"),
])
def test_read_string_refuses_bad_input(buf, err):
    with pytest.raises((mcproto.ProtocolError, mcproto.Incomplete)) as e:
        mcproto.read_string(buf, 0, 16)
    if err:
        assert err in str(e.value)


def test_read_string_counts_characters_not_bytes():
    s, _ = mcproto.read_string(mcproto.write_string("é" * 16), 0, 16)      # 32 bytes, 16 chars: fine
    assert s == "é" * 16
    with pytest.raises(mcproto.ProtocolError, match="too long"):
        mcproto.read_string(mcproto.write_string("x" * 17), 0, 16)


@pytest.mark.parametrize("body", [
    b"\x00",                                                         # handshake id only
    b"\x00" + mcproto.write_varint(775),                             # no address
    b"\x00" + mcproto.write_varint(775) + mcproto.write_string("h") + b"\x63",   # port cut in half
    mcproto.build_handshake(775, "h", 25565, 2) + b"\x00",            # trailing byte
    mcproto.build_handshake(775, "h", 25565, 9),                     # bad intent
])
def test_parse_handshake_refuses_truncated_or_odd_packets(body):
    with pytest.raises(mcproto.ProtocolError):
        mcproto.parse_handshake(body)


def test_read_frame_refuses_a_huge_length():
    with pytest.raises(mcproto.ProtocolError):
        mcproto.read_frame(mcproto.write_varint(1 << 30) + b"x")


def test_cli_forget_removes_the_players_files(tmp_path, monkeypatch, capsys):
    from smpgate import cli
    from smpgate.db import DB
    db_path = tmp_path / "gateway.db"
    db = DB(str(db_path))
    db.login("111", "steve")
    db.login("222", "alex")
    db.add_shot("aaaaaaaaaaaaaaaa", "111", "", "smp", 320, 200)
    db.add_shot("bbbbbbbbbbbbbbbb", "222", "", "smp", 320, 200)
    db.close()
    for d, names in (("gallery", ["aaaaaaaaaaaaaaaa.jpg", "aaaaaaaaaaaaaaaa.thumb.jpg", "bbbbbbbbbbbbbbbb.jpg"]),
                     ("skins", ["111.png", "222.png"]), ("schematics/111", ["cccccccccccccccc.nbt"]),
                     ("schematics/222", ["dddddddddddddddd.nbt"])):
        (tmp_path / d).mkdir(parents=True, exist_ok=True)
        for n in names:
            (tmp_path / d / n).write_bytes(b"x")
    monkeypatch.setenv("DB_PATH", str(db_path))
    assert cli.main(["forget", "steve"]) == 0
    left = sorted(str(p.relative_to(tmp_path)) for p in tmp_path.rglob("*") if p.is_file() and "gateway.db" not in p.name)
    assert left == ["gallery/bbbbbbbbbbbbbbbb.jpg", "schematics/222/dddddddddddddddd.nbt", "skins/222.png"]


def test_parallel_membership_checks_share_one_discord_lookup():
    """Review REG-10: a gallery page's 48 thumbnails used to ask Discord 48 times at once when the cache expired."""
    import asyncio
    from types import SimpleNamespace
    from smpgate.discord import Discord

    d = Discord.__new__(Discord)
    d.cfg = SimpleNamespace(loadtest_until=0.0, member_cache_seconds=60, member_grace_seconds=600, required_role_id=None)
    d._cache, d._inflight = {}, {}
    asked = []

    async def fetch(uid):
        asked.append(uid)
        await asyncio.sleep(0.05)
        return True
    d._fetch_member = fetch

    async def go():
        got = await asyncio.gather(*(d.is_member("111") for _ in range(48)))
        assert all(got) and asked == ["111"]
        assert await d.is_member("111") and asked == ["111"], "then the cache answers"
    asyncio.run(go())



def test_plots_route_and_secret_are_its_own():
    from types import SimpleNamespace
    from smpgate import bridge
    from smpgate.config import internal_source
    cfg = SimpleNamespace(museum_host="a", kitpvp_host="b", fps_host="c", race_host="d", plots_host="plots.build", voice_secret="v" * 40,
                          museum_secret="", kitpvp_secret="", fps_secret="", race_secret="", plots_secret="p" * 40)
    assert bridge.side_host(cfg, "/connect/plots") == "plots.build" and bridge.server_of("/connect/plots") == "plots"
    assert internal_source(cfg, "p" * 40) == "plots" and internal_source(cfg, "") is None


def test_stats_clean_keeps_only_safe_shop_rows():
    """Chest shops block (docs/CHEST-SHOPS-PLAN.md § 3.7): only item/price/state/rough area pass, never a name or
    coordinates; control characters can't draw a fake line in the bot's reply; bad types and sizes are dropped."""
    from smpgate import stats as sp
    snap = {"server": "smp", "players": [{"name": "steve", "shopSales": 4, "shopBuys": "x"}], "shops": [
        {"kind": "sell", "item": "Netherite\nIngot", "count": 1, "pay": "Diamond", "price": 12, "state": "open", "left": 5,
         "area": "~1.2k NE of spawn", "owner": "steve", "x": 1200, "z": -40},
        {"kind": "buy", "item": "Wheat", "count": 16, "pay": "Emerald", "price": 1, "state": "paused", "left": 0},
        {"kind": "sell", "item": "A", "count": True, "pay": "B", "price": 1, "state": "open"},
        {"kind": "rob", "item": "A", "count": 1, "pay": "B", "price": 1, "state": "open"},
        {"kind": "sell", "item": "A", "count": 1, "pay": "B", "price": 0, "state": "open"},
        {"kind": "sell", "item": "A" * 99, "count": 1, "pay": "B", "price": 1, "state": "on fire"},
        "junk"]}
    out = sp.clean(snap)
    assert out["shops"] == [
        {"kind": "sell", "item": "Netherite Ingot", "count": 1,
         "pay": "Diamond", "price": 12, "state": "open", "left": 5, "area": "~1.2k NE of spawn"},
        {"kind": "buy", "item": "Wheat", "count": 16, "pay": "Emerald", "price": 1, "state": "paused", "left": 0}]
    assert "owner" not in out["shops"][0] and "x" not in out["shops"][0]
    assert out["players"][0]["shopSales"] == 4 and out["players"][0]["shopBuys"] == 0
    assert "shops" not in sp.clean({"server": "museum", "players": []})          # only when sent
    assert sp.clean({"server": "smp", "players": [], "shops": "nope"})["shops"] == []
    big = {"server": "smp", "players": [], "shops": [{"kind": "sell", "item": "I", "count": 1, "pay": "P", "price": 1,
                                                       "state": "open"}] * 1000}
    assert len(sp.clean(big)["shops"]) == sp.SHOPS_MAX


def test_race_server_route_and_secret_are_its_own():
    """The racing server (docs/RACING-PLAN.md): /connect/race -> Velocity forced host race.track, voice server "race",
    and its own event secret speaks only for itself (never for the smp or another side server)."""
    from types import SimpleNamespace
    from smpgate import bridge
    from smpgate.config import internal_source
    cfg = SimpleNamespace(museum_host="season0.museum", kitpvp_host="kitpvp.arena", fps_host="fps.arena",
                          race_host="race.track", voice_secret="v" * 40, museum_secret="", kitpvp_secret="k" * 40,
                          fps_secret="f" * 40, race_secret="r" * 40)
    assert bridge.side_host(cfg, "/connect/race") == "race.track"
    assert bridge.server_of("/connect/race") == "race"
    assert bridge.side_host(cfg, "/connect") is None and bridge.server_of("/connect") == "smp"
    assert internal_source(cfg, "r" * 40) == "race"
    assert internal_source(cfg, "f" * 40) == "fps" and internal_source(cfg, "v" * 40) == "smp"
    cfg.race_secret = ""
    assert internal_source(cfg, "") is None, "an unset secret never matches an empty header"
