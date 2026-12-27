"""Schematics (smpgate/schematics.py + nbt.py): strict .litematic parsing (bombs, sizes, foreign blocks, bad packing
refused), our own re-encoding, members only, per-player files, same-origin uploads/deletes from the in-game screen, the
full .litematic download, and no website page any more."""
import gzip
import io
import random

import aiohttp
import pytest

from smpgate import nbt, schematics
from test_e2e import ORIGIN, session_header
from test_gallery import run


async def why(r) -> str:
    """The reason a refused request carries, or ''."""
    return (await r.json()).get("error", "")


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
    from urllib.parse import quote
    hdr = dict(session_header(uid), Origin=origin, **{"X-Schem-Name": quote(name), "Content-Type": "application/octet-stream"})
    return await client.post("/schematics/upload", data=data or schematics.build("Tower", STAIRS), headers=hdr, allow_redirects=False)


async def delete(client, sid, uid="111", origin=ORIGIN):
    return await client.delete(f"/schematics/{sid}", headers=dict(session_header(uid), Origin=origin), allow_redirects=False)


async def mine(client, uid="111"):
    return await (await client.get("/schematics/mine.json", headers=session_header(uid))).json()


def test_upload_list_fetch_delete_per_player(tmp_path):
    async def fn(client, db, app, discord):
        r = await upload(client)
        got = await r.json()
        assert r.status == 200 and got["ok"] is True
        listed = await mine(client)
        assert len(listed) == 1 and listed[0]["name"] == "Tower" and listed[0]["size"] == [3, 3, 4] and listed[0]["blocks"] == 4
        sid = listed[0]["id"]
        assert got["id"] == sid, "the screen selects the new one"
        f = await client.get(f"/schematics/file/{sid}.nbt", headers=session_header("111"))
        assert f.status == 200 and schematics.parse(await f.read())[0]["blocks"] == 4
        # someone else: nothing of steve's
        assert await mine(client, "222") == []
        for ext in ("nbt", "litematic"):
            assert (await client.get(f"/schematics/file/{sid}.{ext}", headers=session_header("222"))).status == 404
            assert (await client.get(f"/schematics/file/{sid}.{ext}")).status == 401
        assert (await delete(client, sid, "222")).status == 404
        # outsiders and other sites
        assert (await client.get("/schematics/mine.json")).status == 401
        assert (await client.post("/schematics/upload", data=b"x", headers={"Origin": ORIGIN})).status == 401
        assert (await client.delete(f"/schematics/{sid}", headers={"Origin": ORIGIN})).status == 401
        assert (await upload(client, origin="https://evil.example")).status == 403
        assert (await delete(client, sid, origin="https://evil.example")).status == 403
        no_origin = {k: v for k, v in session_header("111").items() if k != "Origin"}
        assert (await client.post("/schematics/upload", data=schematics.build("T", STAIRS), headers=no_origin)).status == 403
        assert (await client.delete(f"/schematics/{sid}", headers=no_origin)).status == 403
        assert len(await mine(client)) == 1
        # the owner of the file deletes it
        assert (await delete(client, sid)).status == 200
        assert await mine(client) == []
        assert (await delete(client, sid)).status == 404
    run(tmp_path, fn)


def test_people_who_left_the_discord_can_do_nothing(tmp_path):
    async def fn(client, db, app, discord):
        sid = (await (await upload(client)).json())["id"]
        discord.members.discard("111")
        discord.cache.clear()                                 # the 5 min membership cache ran out
        r = await upload(client)
        assert r.status == 403 and await why(r) == "not in the Discord server"
        assert (await delete(client, sid)).status == 403
        for path in ("mine.json", f"file/{sid}.nbt", f"file/{sid}.litematic"):
            assert (await client.get(f"/schematics/{path}", headers=session_header("111"))).status == 403
        assert len(schematics.listing(app, "111")) == 1
    run(tmp_path, fn)


def test_a_bad_file_comes_back_as_a_reason(tmp_path):
    async def fn(client, db, app, discord):
        r = await upload(client, data=b"not a schematic")
        assert r.status == 400 and "not a .litematic file" in await why(r)
        r = await upload(client, data=b"\x1f\x8b" + b"x" * schematics.MAX_UPLOAD)
        assert r.status == 413 and "too large (max 4 MB)" in await why(r)

        async def chunks():                                  # no Content-Length: counted while it arrives
            for _ in range(schematics.MAX_UPLOAD // 65536 + 2):
                yield b"x" * 65536
        r = await client.post("/schematics/upload", data=chunks(), headers=session_header("111"))
        assert r.status == 413 and "too large" in await why(r)
        r = await client.post("/schematics/upload", data=b"", headers=session_header("111"))
        assert r.status == 400 and await why(r)
        assert await mine(client) == []
    run(tmp_path, fn)


def test_the_file_name_is_used_when_the_schematic_has_none(tmp_path):
    async def fn(client, db, app, discord):
        for name, want in (("Château d'été.litematic", "Château d'été"), ("%zz\x7f<b>.litematic", "zz b"), ("", "schematic")):
            assert (await upload(client, data=schematics.build("", STAIRS), name=name)).status == 200
            assert want in [m["name"] for m in await mine(client)]
    run(tmp_path, fn)


# ---------------------------------------------------------------- the website page is gone
def test_an_old_bookmark_goes_into_the_game(tmp_path):
    async def fn(client, db, app, discord):
        for path in ("/schematics", "/schematics/", "/schematics?ok=1", "/schematics?e=x"):
            r = await client.get(path, headers=session_header("111"), allow_redirects=False)
            assert r.status == 302 and r.headers["Location"] == "/", path         # "/" checks membership, then opens the game
        r = await client.get("/schematics", allow_redirects=False)
        assert r.status == 302 and r.headers["Location"] == "/"
    run(tmp_path, fn)


def test_a_client_from_before_the_deploy_is_told_where_it_went(tmp_path):
    """Its Server Link opens /schematics in a second tab, and a second game tab would throw the first one out: a note
    instead of the redirect. A form page still open from before gets the same note, its file isn't silently dropped."""
    async def fn(client, db, app, discord):
        link = dict(session_header("111"), **{"Sec-Fetch-Site": "same-origin"})
        r = await client.get("/schematics", headers=link, allow_redirects=False)
        text = await r.text()
        assert r.status == 200 and "SMP Settings" in text and "<form" not in text and "http-equiv" not in text
        form = aiohttp.FormData()
        form.add_field("file", io.BytesIO(schematics.build("Tower", STAIRS)), filename="t.litematic")
        r = await client.post("/schematics/upload", data=form, headers=session_header("111"), allow_redirects=False)
        assert r.status == 410 and "SMP Settings" in await r.text()
        sid = (await (await upload(client)).json())["id"]
        r = await client.post(f"/schematics/{sid}/delete", headers=session_header("111"), allow_redirects=False)
        assert r.status == 410 and "SMP Settings" in await r.text()
        assert len(await mine(client)) == 1, "nothing happened to the files"
    run(tmp_path, fn)


# ---------------------------------------------------------------- "Save as file": a real .litematic
def _shape(v):
    return {k: _shape(x) for k, x in v.items()} if isinstance(v, dict) else type(v).__name__


def test_the_download_is_a_complete_litematica_file(tmp_path):
    """What Litematica writes itself and reads back (LitematicaSchematic.writeToData, SchematicMetadata.writeData;
    checked against its 26.3 and 1.20.2 sources 12-27): version 6 opens in every release since 1.14."""
    async def fn(client, db, app, discord):
        two = litematic({"a": region(["minecraft:air", "minecraft:stone"], schematics.pack([1, 1], 2)),
                         "b": region(["minecraft:air", "minecraft:chest"], schematics.pack([1, 0], 2), size=(-2, 1, 1))})
        sid = (await (await upload(client, data=two, name="My castle.litematic")).json())["id"]
        r = await client.get(f"/schematics/file/{sid}.litematic", headers=session_header("111"))
        data = await r.read()
        assert r.status == 200 and r.headers["X-Content-Type-Options"] == "nosniff"
        assert r.headers["Content-Disposition"] == "attachment; filename=\"x.litematic\"; filename*=UTF-8''x.litematic"
        parsed, problem = schematics.parse(data)
        stored, _ = schematics.parse((schematics.player_dir(app, "111") / f"{sid}.nbt").read_bytes())
        assert problem is None and parsed == stored, "our strict parser reads the very same build back"
        _, root = nbt.read(gzip.decompress(data))
        assert root["Version"] == 6 and root["MinecraftDataVersion"] == 4556
        m = root["Metadata"]
        assert m["Name"] == "x" and m["Author"] == "" and m["Description"] == ""
        assert (m["RegionCount"], m["TotalVolume"], m["TotalBlocks"]) == (2, 4, 3)
        assert m["EnclosingSize"] == {"x": 3, "y": 1, "z": 1}
        now = __import__("time").time() * 1000
        assert m["TimeCreated"] == m["TimeModified"] and now - 60_000 < m["TimeCreated"] <= now, "milliseconds"
        for reg in root["Regions"].values():
            assert _shape(reg) == {"Position": {"x": "int", "y": "int", "z": "int"}, "Size": {"x": "int", "y": "int", "z": "int"},
                                   "BlockStatePalette": "list", "BlockStates": "array", "TileEntities": "list",
                                   "Entities": "list", "PendingBlockTicks": "list", "PendingFluidTicks": "list"}
    run(tmp_path, fn)


def test_a_file_stored_before_this_version_downloads_too(tmp_path):
    """The stored form didn't change: a file and its json written by the old upload page."""
    import json

    async def fn(client, db, app, discord):
        d = schematics.player_dir(app, "111")
        d.mkdir(parents=True)
        s, _ = schematics.parse(schematics.build("Old one", STAIRS, data_version=0))
        (d / "00112233445566aa.nbt").write_bytes(schematics.encode(s))
        (d / "00112233445566aa.json").write_text(json.dumps({"id": "00112233445566aa", "name": "Old one", "size": [3, 3, 4],
                                                              "blocks": 4, "regions": 1, "created": 1_765_000_000}))
        assert [m["name"] for m in await mine(client)] == ["Old one"]
        data = await (await client.get("/schematics/file/00112233445566aa.litematic", headers=session_header("111"))).read()
        _, root = nbt.read(gzip.decompress(data))
        assert schematics.parse(data)[0]["blocks"] == 4 and root["Metadata"]["TimeCreated"] == 1_765_000_000_000
        assert "MinecraftDataVersion" not in root, "unknown stays unknown: Litematica then uses its own default"
    run(tmp_path, fn)


def test_download_names_are_safe():
    assert schematics.disposition('a"b\\c\r\nX: y') == "attachment; filename=\"a_b_c__X_ y.litematic\"; filename*=UTF-8''a_b_c__X_%20y.litematic"
    assert schematics.disposition("Château") == "attachment; filename=\"Ch_teau.litematic\"; filename*=UTF-8''Ch%C3%A2teau.litematic"


def test_forget_takes_the_folder_and_startup_never_sweeps(tmp_path):
    stranger = tmp_path / "schematics" / "999"        # e.g. registered after the DB copy a restore went back to
    stranger.mkdir(parents=True)
    (stranger / "0123456789abcdef.nbt").write_bytes(b"x")

    async def fn(client, db, app, discord):            # the app has started (and run its startup jobs) by now
        assert (stranger / "0123456789abcdef.nbt").exists(), "a restored older DB must not cost anyone their files"
        assert (await upload(client)).status == 200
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
        said = [(r.status, await why(r)) for r in got]
        assert sum(code == 200 for code, _ in said) == 1, said
        assert all(code == 429 and "one upload at a time" in text for code, text in said if code != 200)
        assert len(schematics.listing(app, "111")) == 1
        assert threads and all(t.startswith("upload") for t in threads), "never on asyncio's default executor"
        assert (await upload(client)).status == 200, "the hold is released afterwards"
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
            assert (await upload(client, data=b"\x1f\x8b junk")).status == 400
        r = await upload(client)
        assert r.status == 429 and "lot of uploads" in await why(r)
        assert schematics.listing(app, "111") == []
        assert (await upload(client, uid="222")).status == 200, "per player"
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


def test_a_full_list_refuses_the_next_one_until_a_delete(tmp_path, monkeypatch):
    monkeypatch.setattr(schematics, "PER_PLAYER", 2)

    async def fn(client, db, app, discord):
        ids = [(await (await upload(client)).json())["id"] for _ in range(2)]
        r = await upload(client)
        assert r.status == 409 and "delete one first" in await why(r)
        assert (await delete(client, ids[0])).status == 200
        assert (await upload(client)).status == 200
    run(tmp_path, fn)
