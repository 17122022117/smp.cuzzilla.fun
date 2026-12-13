"""Schematics (smpgate/schematics.py + nbt.py): strict .litematic parsing (bombs, sizes, foreign blocks, bad packing
refused), our own re-encoding, members-only pages, per-player files, same-origin uploads/deletes."""
import gzip
import io
import random

import aiohttp
import pytest

from smpgate import nbt, schematics
from test_e2e import ORIGIN, session_header
from test_gallery import run


def said(app, location: str) -> str:
    """The message a /schematics redirect carries (signed by the gateway, review GW-11), or ''."""
    from urllib.parse import parse_qs, urlparse
    from smpgate import sessions
    tok = parse_qs(urlparse(location).query).get("e", [None])[0]
    got = sessions.verify(app["cfg"].session_secret, "schem-error", tok, 600) if tok else None
    return (got or {}).get("m", "")

STAIRS = {(0, 0, 0): "minecraft:stone", (1, 0, 0): "minecraft:oak_stairs[facing=north,half=bottom]",
          (2, 1, 3): "minecraft:glass", (0, 2, 1): "minecraft:stone"}


# ---------------------------------------------------------------- packing + parsing
@pytest.mark.parametrize("bits", [2, 3, 5, 7, 12])
def test_pack_unpack_round_trip_across_word_boundaries(bits):
    rnd = random.Random(bits)
    values = [rnd.randrange(1 << bits) for _ in range(301)]
    assert list(schematics.unpack(schematics.pack(values, bits), bits, len(values))) == values


def test_bits_follow_litematica():
    assert [schematics.bits_for(n) for n in (1, 2, 4, 5, 16, 17)] == [2, 2, 2, 3, 4, 5]


def test_a_built_schematic_parses_back():
    s, problem = schematics.parse(schematics.build("Tower", STAIRS))
    assert problem is None, problem
    assert s["name"] == "Tower" and s["blocks"] == 4 and len(s["regions"]) == 1
    assert schematics.enclosing(s) == (3, 3, 4)
    r = s["regions"][0]
    assert ("minecraft:oak_stairs", {"facing": "north", "half": "bottom"}) in r["palette"]
    again, _ = schematics.parse(schematics.encode(s))
    assert again["blocks"] == 4 and again["regions"][0]["palette"] == r["palette"], "re-encoding keeps everything we use"


def raw(root: dict) -> bytes:
    return nbt.write_gzip(root)


def region(palette, states, size=(2, 1, 1)):
    return (nbt.COMPOUND, {
        "Position": (nbt.COMPOUND, {k: (nbt.INT, 0) for k in "xyz"}),
        "Size": (nbt.COMPOUND, {k: (nbt.INT, v) for k, v in zip("xyz", size)}),
        "BlockStatePalette": (nbt.LIST, (nbt.COMPOUND, [{"Name": (nbt.STRING, n)} for n in palette])),
        "BlockStates": (nbt.LONG_ARRAY, states)})


def litematic(regions: dict, extra=None) -> bytes:
    return raw({"Version": (nbt.INT, 6), "MinecraftDataVersion": (nbt.INT, 4556),
                "Metadata": (nbt.COMPOUND, {"Name": (nbt.STRING, "x")}), "Regions": (nbt.COMPOUND, regions), **(extra or {})})


def test_bad_uploads_are_refused():
    assert "gzip" in schematics.parse(b"PK\x03\x04 a zip")[1]
    assert "Regions" in schematics.parse(raw({"Version": (nbt.INT, 6)}))[1]
    bomb = gzip.compress(b"\x0a\x00\x00" + b"\x00" * (schematics.MAX_INFLATED + 10))
    assert "too large once unpacked" in schematics.parse(bomb)[1]
    mod = litematic({"r": region(["minecraft:air", "create:shaft"], schematics.pack([1, 1], 2))})
    assert "vanilla" in schematics.parse(mod)[1]
    outside = litematic({"r": region(["minecraft:air", "minecraft:stone"], schematics.pack([3, 1], 2))})
    assert "outside its palette" in schematics.parse(outside)[1]
    short = litematic({"r": region(["minecraft:air", "minecraft:stone"], [], size=(64, 64, 64))})
    assert "doesn't match" in schematics.parse(short)[1]
    huge = litematic({"r": region(["minecraft:air"], [0], size=(300, 1, 1))})
    assert "256" in schematics.parse(huge)[1]
    big = litematic({f"r{i}": region(["minecraft:air"], [0], size=(200, 200, 30)) for i in range(2)})
    assert "too big" in schematics.parse(big)[1]
    empty = litematic({"r": region(["minecraft:air", "minecraft:stone"], schematics.pack([0, 0], 2))})
    assert "empty" in schematics.parse(empty)[1]
    many = litematic({f"r{i}": region(["minecraft:stone"], schematics.pack([0, 0], 2)) for i in range(5)})
    assert "regions" in schematics.parse(many)[1]


def test_the_stored_file_drops_everything_else():
    up = litematic({"r": region(["minecraft:air", "minecraft:chest"], schematics.pack([1, 0], 2))},
                   extra={"Evil": (nbt.STRING, "<script>")})
    s, problem = schematics.parse(up, "base.litematic")
    assert problem is None
    stored = gzip.decompress(schematics.encode(s))
    assert b"Evil" not in stored and b"<script>" not in stored


def test_names_are_plain():
    assert schematics.clean_name("my <b>base</b>.litematic") == "my b base b"
    assert schematics.clean_name("") == "schematic"
    assert len(schematics.clean_name("x" * 200)) == schematics.NAME_MAX


# ---------------------------------------------------------------- the app
async def upload(client, uid="111", data=None, name="tower.litematic", origin=ORIGIN):
    form = aiohttp.FormData()
    form.add_field("file", io.BytesIO(data or schematics.build("Tower", STAIRS)), filename=name,
                   content_type="application/octet-stream")
    hdr = dict(session_header(uid), Origin=origin)
    return await client.post("/schematics/upload", data=form, headers=hdr, allow_redirects=False)


def test_upload_list_fetch_delete_per_player(tmp_path):
    async def fn(client, db, app, discord):
        r = await upload(client)
        assert r.status == 303 and r.headers["Location"] == "/schematics?ok=1"
        mine = await (await client.get("/schematics/mine.json", headers=session_header("111"))).json()
        assert len(mine) == 1 and mine[0]["name"] == "Tower" and mine[0]["size"] == [3, 3, 4] and mine[0]["blocks"] == 4
        sid = mine[0]["id"]
        f = await client.get(f"/schematics/file/{sid}.nbt", headers=session_header("111"))
        assert f.status == 200 and schematics.parse(await f.read())[0]["blocks"] == 4
        page = await (await client.get("/schematics", headers=session_header("111"))).text()
        assert "Tower" in page and "3×3×4" in page and f"/schematics/{sid}/delete" in page
        # someone else: nothing of steve's
        assert await (await client.get("/schematics/mine.json", headers=session_header("222"))).json() == []
        assert (await client.get(f"/schematics/file/{sid}.nbt", headers=session_header("222"))).status == 404
        d = await client.post(f"/schematics/{sid}/delete", headers=dict(session_header("222"), Origin=ORIGIN), allow_redirects=False)
        assert d.status == 404
        # outsiders and other sites
        assert (await client.get("/schematics/mine.json")).status == 401
        assert (await client.get("/schematics", allow_redirects=False)).status == 302
        assert (await upload(client, origin="https://evil.example")).status == 403
        evil = dict(session_header("111"), Origin="https://evil.example")
        assert (await client.post(f"/schematics/{sid}/delete", headers=evil, allow_redirects=False)).status == 403
        # the owner of the file deletes it
        d = await client.post(f"/schematics/{sid}/delete", headers=dict(session_header("111"), Origin=ORIGIN), allow_redirects=False)
        assert d.status == 303
        assert await (await client.get("/schematics/mine.json", headers=session_header("111"))).json() == []
    run(tmp_path, fn)


def test_a_bad_file_comes_back_as_a_message(tmp_path):
    async def fn(client, db, app, discord):
        r = await upload(client, data=b"not a schematic")
        assert r.status == 303 and "?e=" in r.headers["Location"]
        page = await (await client.get(r.headers["Location"], headers=session_header("111"))).text()
        assert "not a .litematic file" in page
        # review GW-11: a crafted message isn't shown (it has to be the gateway's own, signed)
        fake = await (await client.get("/schematics?error=Your+account+is+flagged", headers=session_header("111"))).text()
        assert "flagged" not in fake
        forged = await (await client.get("/schematics?e=eyJtIjoiZmxhZ2dlZCJ9.bad", headers=session_header("111"))).text()
        assert "flagged" not in forged
        assert await (await client.get("/schematics/mine.json", headers=session_header("111"))).json() == []
    run(tmp_path, fn)


def test_forget_takes_the_folder_and_startup_never_sweeps(tmp_path):
    stranger = tmp_path / "schematics" / "999"        # e.g. registered after the DB copy a restore went back to
    stranger.mkdir(parents=True)
    (stranger / "0123456789abcdef.nbt").write_bytes(b"x")

    async def fn(client, db, app, discord):            # the app has started (and run its startup jobs) by now
        assert (stranger / "0123456789abcdef.nbt").exists(), "a restored older DB must not cost anyone their files"
        assert (await upload(client)).status == 303
        from smpgate.cli import forget_files
        forget_files(tmp_path, "111", [])
        assert not (schematics.root_dir(app) / "111").exists() and stranger.is_dir()
    run(tmp_path, fn)


# ---------------------------------------------------------------- hostile files (review batch A)
def _object_bomb(key_path=(), lists=8, n=nbt.MAX_LIST) -> bytes:
    """root{a0..a7: List<Compound>[4M] of empty compounds}: ~32 MB inflated, ~31 KB gzipped, 32M dicts if built."""
    body = b"".join(b"\x09" + len(f"a{i}").to_bytes(2, "big") + f"a{i}".encode() + b"\x0a" + n.to_bytes(4, "big")
                    + b"\x00" * n for i in range(lists))
    for key in reversed(key_path):                       # wrap: {key: {...}}
        body = b"\x0a" + len(key).to_bytes(2, "big") + key.encode() + body + b"\x00"
    return gzip.compress(b"\x0a\x00\x00" + body + b"\x00", 9)


@pytest.mark.parametrize("where", [(), ("Regions", "r", "TileEntities"), ("Metadata",)])
def test_an_object_bomb_is_refused_fast_and_small(where):
    import time
    import tracemalloc
    bomb = _object_bomb(where)
    assert len(bomb) < 64 * 1024
    tracemalloc.start()
    t = time.monotonic()
    s, problem = schematics.parse(bomb)
    took, (_, peak) = time.monotonic() - t, tracemalloc.get_traced_memory()
    tracemalloc.stop()
    assert s is None and problem, problem
    assert took < 1.0, f"{took:.2f} s"
    assert peak < 100 * 1024 * 1024, f"peak {peak // 2**20} MB"


def test_skipped_subtrees_still_count_and_real_extras_are_dropped():
    tiles = (nbt.LIST, (nbt.COMPOUND, [{"id": (nbt.STRING, "minecraft:chest"), "x": (nbt.INT, i)} for i in range(2000)]))
    reg = region(["minecraft:air", "minecraft:chest"], schematics.pack([1, 0], 2))
    reg[1]["TileEntities"] = tiles
    reg[1]["Entities"] = (nbt.LIST, (nbt.COMPOUND, [{"id": (nbt.STRING, "minecraft:pig")}]))
    s, problem = schematics.parse(litematic({"r": reg}, extra={"Metadata": (nbt.COMPOUND, {
        "Name": (nbt.STRING, "x"), "PreviewImageData": (nbt.INT_ARRAY, list(range(4096)))})}))
    assert problem is None, problem
    stored = gzip.decompress(schematics.encode(s))
    assert b"TileEntities" not in stored and b"minecraft:pig" not in stored and b"PreviewImageData" not in stored


def test_a_full_size_real_schematic_still_parses_quickly():
    import time
    rnd = random.Random(7)
    names = [f"minecraft:{n}" for n in ("air", "stone", "oak_planks", "glass", "dirt", "cobblestone")]
    values = [rnd.randrange(len(names)) for _ in range(128 ** 3)]
    up = litematic({"r": region(names, schematics.pack(values, schematics.bits_for(len(names))), size=(128, 128, 128))})
    t = time.monotonic()
    s, problem = schematics.parse(up)
    assert problem is None and s["blocks"] == sum(1 for v in values if v) and time.monotonic() - t < 5


@pytest.mark.parametrize("states", [
    (nbt.LIST, (nbt.LONG, [5])), (nbt.LIST, (nbt.DOUBLE, [1.5])), (nbt.LIST, (nbt.STRING, ["x"])),
    (nbt.LIST, (nbt.COMPOUND, [{}])), (nbt.INT_ARRAY, [5, 0]), (nbt.BYTE_ARRAY, [5]), (nbt.STRING, "x")])
def test_block_states_must_be_a_long_array(states):
    reg = region(["minecraft:air", "minecraft:stone"], [0])
    reg[1]["BlockStates"] = states
    s, problem = schematics.parse(litematic({"r": reg}))
    assert s is None and "doesn't match" in problem


def test_far_apart_regions_are_refused_by_their_enclosing_box():
    def at(pos):
        r = region(["minecraft:air", "minecraft:stone"], schematics.pack([1], 2), size=(1, 1, 1))
        r[1]["Position"] = (nbt.COMPOUND, {k: (nbt.INT, v) for k, v in zip("xyz", pos)})
        return r
    for far in [(1500, 1500, 1500), (300, 0, 0), (100, 100, 300)]:
        s, problem = schematics.parse(litematic({"a": at((0, 0, 0)), "b": at(far)}))
        assert s is None and "too big" in problem, far
    s, problem = schematics.parse(litematic({"a": at((2_000_000_000, 0, 0))}))
    assert s is None and "origin" in problem
    s, problem = schematics.parse(litematic({"a": at((0, 0, 0)), "b": at((100, 50, 100))}))
    assert problem is None and schematics.enclosing(s) == (101, 51, 101)


def _random_tag(rnd, depth=0):
    kinds = [nbt.BYTE, nbt.SHORT, nbt.INT, nbt.LONG, nbt.FLOAT, nbt.DOUBLE, nbt.STRING, nbt.BYTE_ARRAY, nbt.INT_ARRAY,
             nbt.LONG_ARRAY] + ([nbt.LIST, nbt.COMPOUND] * 2 if depth < 4 else [])
    t = rnd.choice(kinds)
    if t in (nbt.BYTE, nbt.SHORT, nbt.INT):
        return t, rnd.randrange(-128, 128)
    if t == nbt.LONG:
        return t, rnd.randrange(-2**63, 2**63)
    if t in (nbt.FLOAT, nbt.DOUBLE):
        return t, rnd.random()
    if t == nbt.STRING:
        return t, rnd.choice(["", "minecraft:stone", "x" * 70, "é"])
    if t == nbt.BYTE_ARRAY:
        return t, [rnd.randrange(-128, 128) for _ in range(rnd.randrange(4))]
    if t in (nbt.INT_ARRAY, nbt.LONG_ARRAY):
        return t, [rnd.randrange(-2**31, 2**31) for _ in range(rnd.randrange(4))]
    if t == nbt.LIST:
        et, _ = _random_tag(rnd, depth + 1)
        return t, (et, [_random_tag_of(rnd, et, depth + 1) for _ in range(rnd.randrange(3))])
    return t, {rnd.choice(["Name", "Properties", "x", "y", "z", "Size", "Position", "BlockStates", "k"]):
               _random_tag(rnd, depth + 1) for _ in range(rnd.randrange(4))}


def _random_tag_of(rnd, t, depth):
    while True:
        got = _random_tag(rnd, depth)
        if got[0] == t:
            return got[1]


def test_structure_fuzz_never_raises():
    """Every field of a valid file swapped for a random tag of any type: parse answers, it never raises (was a 500)."""
    rnd = random.Random(2026)
    good_region = region(["minecraft:air", "minecraft:stone"], schematics.pack([1, 0], 2))[1]
    for _ in range(1500):
        reg = dict(good_region)
        reg[rnd.choice(list(reg))] = _random_tag(rnd)
        if rnd.random() < 0.3:
            sub = rnd.choice(["Position", "Size"])
            reg[sub] = (nbt.COMPOUND, dict(reg[sub][1], **{rnd.choice("xyz"): _random_tag(rnd)})) \
                if reg[sub][0] == nbt.COMPOUND else reg[sub]
        top = {"r": (nbt.COMPOUND, reg)}
        extra = {rnd.choice(["Version", "Metadata", "MinecraftDataVersion"]): _random_tag(rnd)} if rnd.random() < 0.3 else None
        s, problem = schematics.parse(litematic(top, extra))
        assert (s is None) != (problem is None)


# ---------------------------------------------------------------- uploads under load (review batch A)
def _slow(monkeypatch, module, name, seconds=0.3):
    """Make module.name slow and record which thread ran it."""
    import threading
    import time
    real, threads = getattr(module, name), []

    def slow(*a):
        threads.append(threading.current_thread().name)
        time.sleep(seconds)
        return real(*a)
    monkeypatch.setattr(module, name, slow)
    return threads


def test_parallel_uploads_cannot_pass_the_quota_together(tmp_path, monkeypatch):
    import asyncio
    threads = _slow(monkeypatch, schematics, "parse")

    async def fn(client, db, app, discord):
        got = await asyncio.gather(*(upload(client) for _ in range(12)))
        where = [r.headers["Location"] for r in got]
        assert where.count("/schematics?ok=1") == 1, where
        assert all("one upload at a time" in said(app, w) for w in where if w != "/schematics?ok=1")
        assert len(schematics.listing(app, "111")) == 1
        assert threads and all(t.startswith("upload") for t in threads), "never on asyncio's default executor"
        assert (await upload(client)).headers["Location"] == "/schematics?ok=1", "the hold is released afterwards"
    run(tmp_path, fn)


def test_uploads_leave_the_default_executor_free(tmp_path, monkeypatch):
    """The bridge resolves "velocity" on asyncio's default executor: it must answer while uploads are being parsed."""
    import asyncio
    import time
    _slow(monkeypatch, schematics, "parse", 1.0)

    async def fn(client, db, app, discord):
        from concurrent.futures import ThreadPoolExecutor
        loop = asyncio.get_running_loop()
        loop.set_default_executor(ThreadPoolExecutor(2))            # a small box's pool: 3 parses would fill it
        busy = [asyncio.ensure_future(upload(client, uid=u)) for u in ("111", "222", "333")]
        await asyncio.sleep(0.1)
        t = time.monotonic()
        await asyncio.wait_for(asyncio.gather(*(loop.getaddrinfo("localhost", 25565) for _ in range(40))), 0.5)
        assert time.monotonic() - t < 0.5
        await asyncio.gather(*busy)
    run(tmp_path, fn)


def test_refused_files_count_toward_the_hourly_limit(tmp_path, monkeypatch):
    monkeypatch.setattr(schematics, "ATTEMPTS_PER_HOUR", 3)

    async def fn(client, db, app, discord):
        for _ in range(3):
            assert "?e=" in (await upload(client, data=b"\x1f\x8b junk")).headers["Location"]
        r = await upload(client)
        assert "lot of uploads" in said(app, r.headers["Location"])
        assert schematics.listing(app, "111") == []
        assert (await upload(client, uid="222")).headers["Location"] == "/schematics?ok=1", "per player"
    run(tmp_path, fn)


def test_review_round_names_palettes_and_java_strings():
    # GW-7a: regions whose names share 64+ characters stay two regions after re-encoding
    long = "x" * 70
    two = litematic({long + "1": region(["minecraft:air", "minecraft:stone"], schematics.pack([1, 1], 2)),
                     long + "2": region(["minecraft:air", "minecraft:dirt"], schematics.pack([1, 0], 2))})
    s, problem = schematics.parse(two)
    assert problem is None, problem
    again, problem = schematics.parse(schematics.encode(s))
    assert problem is None and len(again["regions"]) == 2 and again["blocks"] == 3
    # GW-15: a region can't bring a huge palette
    big = [f"minecraft:stone"] + ["minecraft:oak_stairs"] * (schematics.MAX_PALETTE + 1)
    bits = schematics.bits_for(len(big))
    s, problem = schematics.parse(litematic({"r": region(big, schematics.pack([0, 0], bits))}))
    assert s is None and "too many different blocks" in problem
    # GW-7b: Java's modified UTF-8 (an emoji as two 3-byte surrogates, NUL as C0 80) decodes like Litematica wrote it
    assert nbt.java_utf8("🏰 tower".encode("utf-16", "surrogatepass").decode("utf-16").encode("utf-8")) == "🏰 tower"
    java = "\U0001F3F0".encode("utf-16-be")
    hi, lo = int.from_bytes(java[:2], "big"), int.from_bytes(java[2:], "big")
    cesu = chr(hi).encode("utf-8", "surrogatepass") + chr(lo).encode("utf-8", "surrogatepass") + b" a\xc0\x80b"
    assert nbt.java_utf8(cesu) == "\U0001F3F0 a\x00b"


def test_load_test_accounts_get_no_500_on_schematics(tmp_path):
    """Review GW-12: "loadtest-N" ids have no folder: an empty list instead of a ValueError (a 500)."""
    async def fn(client, db, app, discord):
        assert schematics.listing(app, "loadtest-1") == []
        assert not schematics.has_dir("loadtest-1") and schematics.has_dir("111")
    run(tmp_path, fn)
