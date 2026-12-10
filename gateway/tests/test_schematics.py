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
        assert r.status == 303 and "error=" in r.headers["Location"]
        page = await (await client.get(r.headers["Location"], headers=session_header("111"))).text()
        assert "not a .litematic file" in page
        assert await (await client.get("/schematics/mine.json", headers=session_header("111"))).json() == []
    run(tmp_path, fn)


def test_forgotten_players_folders_are_swept(tmp_path):
    async def fn(client, db, app, discord):
        assert (await upload(client)).status == 303
        (schematics.root_dir(app) / "999").mkdir()
        assert schematics.sweep(app) == 1
        assert (schematics.root_dir(app) / "111").is_dir()
    run(tmp_path, fn)
