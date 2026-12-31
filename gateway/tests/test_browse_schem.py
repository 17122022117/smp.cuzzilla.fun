"""The Browse screen's schematics (smpgate/browse_schem.py): MineMev's posts as our cards, every file through our own parser in a process of its
own, friends' builds only while they are shared. No test talks to the real site."""
import asyncio
import copy
import gzip
import io
import json
import struct
import time
from pathlib import Path

import pytest
from PIL import Image

from smpgate import browse, browse_schem, browse_work, nbt, schematics
from test_e2e import ORIGIN, session_header
from test_gallery import run
from test_schematics import STAIRS, delete, mine, upload

REAL = json.loads((Path(__file__).parent / "minemev.json").read_text())
IRON = "f0000000-5937-4378-b0d8-000000000001"
API = "https://www.minemev.com/api/v2"


def picture(fmt="JPEG", size=(1200, 675)) -> bytes:
    b = io.BytesIO()
    Image.effect_noise(size, 60).convert("RGB").save(b, fmt)
    return b.getvalue()


class Site:
    """MineMev, as far as our gateway can tell."""

    def __init__(self, app):
        self.search, self.details, self.files = copy.deepcopy(REAL["search"]), copy.deepcopy(REAL["details"]), copy.deepcopy(REAL["files"])
        self.file, self.picture, self.asked, self.status = schematics.build("Unnamed", STAIRS), picture(), [], 200
        app["browse"]["fetch"] = self.fetch

    async def fetch(self, url, max_bytes, ok):
        self.asked.append(url)
        assert ok(url), url
        if self.status != 200:
            return self.status, b""
        path = url.removeprefix(API)
        body = (json.dumps(self.search).encode() if path.startswith("/search/minemev/?") else
                json.dumps(self.details).encode() if path == f"/details/minemev/{IRON}/" else
                json.dumps(self.files).encode() if path == f"/files/minemev/{IRON}/" else
                self.file if "/api/minemev/download/" in url else
                self.picture if url.startswith("https://cdn.minemev.com/") else None)
        if body is None:
            return 404, b""
        if len(body) > max_bytes:
            raise browse.TooLarge("too large")
        return 200, body


async def get(client, path, uid="111"):
    r = await client.get("/browse/schem/" + path, headers=session_header(uid))
    return r.status, await r.json() if r.content_type == "application/json" else await r.read()


async def post(client, path, uid="111", body=None, origin=ORIGIN):
    r = await client.post("/browse/schem/" + path, json=body, headers=dict(session_header(uid), Origin=origin))
    return r.status, await r.json()


def site_test(tmp_path, fn):
    async def go(client, db, app, discord):
        await fn(client, Site(app), app, db)
    run(tmp_path, go)


# ---------------------------------------------------------------- MineMev
def test_a_page_of_cards(tmp_path):
    async def fn(client, site, app, db):
        status, page = await get(client, "list?tab=minemev&q=iron%20farm&page=0")
        assert status == 200 and page["next"] == 1 and page["note"] == ""
        assert [c["id"] for c in page["cards"]] == [f"m-{IRON}", "m-" + IRON[:-1] + "2"], "only posts made on MineMev itself"
        iron, house = page["cards"]
        assert (iron["title"], iron["line"], iron["second"]) == ("Iron Farm 70+ stacks per hour", "by somebody", "for 1.19 - 1.20")
        assert iron["pic"] is True and iron["tags"] == ["early game", "iron golem", "mob farming"]
        assert house["pic"] is False and house["second"] == ""
        assert site.asked == [API + "/search/minemev/?search=iron+farm&sort=popular&page=1&pagesize=24"]
        await get(client, "list?tab=minemev&q=iron%20farm&page=0", "222")
        assert len(site.asked) == 1, "asked once in a while, whoever asks"
        for bad in ("list?tab=nope", "list?tab=minemev&sort=x", "list?tab=minemev&page=-1"):
            assert (await get(client, bad))[0] == 400
        assert (await client.get("/browse/schem/list?tab=minemev")).status == 401
    site_test(tmp_path, fn)


def test_everything_about_one_and_adding_it(tmp_path):
    async def fn(client, site, app, db):
        cid = f"m-{IRON}"
        status, d = await get(client, f"card/{cid}")
        assert status == 200 and d["size"] == [3, 3, 4] and d["blocks"] == 4 and d["can_add"] is True and d["taken"] is False
        assert d["description"] == "Four villages.\nStand 30 blocks away." and d["version"] == "1.19 - 1.20" and d["pics"] == 1 and d["files"] == []
        assert d["link"] == f"https://www.minemev.com/p/minemev/{IRON}/"
        assert [w["level"] for w in d["warnings"]] == ["note"] and "Made for 1.19 - 1.20, we play 26.3" in d["warnings"][0]["text"]
        status, data = await get(client, f"file/{cid}.nbt")
        s, problem = schematics.parse(data)
        assert status == 200 and problem is None and s["blocks"] == 4 and s["name"] == "Iron Farm 70+ stacks per hour"
        assert sum("/download/" in u for u in site.asked) == 1, "fetched and read once"
        status, got = await post(client, f"add/{cid}")
        assert status == 200 and got["had"] is False
        have = await mine(client)
        assert [(m["id"], m["name"], m["by"], m["own"], m["shared"]) for m in have] == \
            [(got["id"], "Iron Farm 70+ stacks per hour", "somebody", False, False)]
        assert (await post(client, f"add/{cid}"))[1] == {"ok": True, "id": got["id"], "had": True} and len(await mine(client)) == 1
        d = (await get(client, f"card/{cid}"))[1]
        assert d["taken"] is True and d["my_id"] == got["id"]
        assert (await get(client, f"card/{cid}", "222"))[1]["taken"] is False
        assert (await post(client, f"add/{cid}", origin="https://evil.example"))[0] == 403
        status, no = await post(client, f"share/{got['id']}", body={"share": True})
        assert status == 403 and "by somebody" in no["error"], "only who added a file themselves can share it"
        # nothing that says who asked ever went out
        assert not any(w in u for u in site.asked for w in ("111", "222", "steve", "alex"))
    site_test(tmp_path, fn)


def test_a_post_with_several_files(tmp_path):
    async def fn(client, site, app, db):
        two = dict(site.files[0], id=648, default_file_name="Small one.litematic")
        site.files = [dict(site.files[0], id=1, file_type="zip"), site.files[0], two, dict(two, id=649, file="https://evil.example/x.litematic"),
                      dict(two, id=650, file="https://www.minemev.com/api/minemev/download/../../admin/x"), "x", None]
        d = (await get(client, f"card/m-{IRON}"))[1]
        assert [(f["id"], f["name"]) for f in d["files"]] == [(f"m-{IRON}-647", "Iron farm 3-4kh"), (f"m-{IRON}-648", "Small one")]
        status, d = await get(client, f"card/m-{IRON}-648")
        assert status == 200 and d["id"] == f"m-{IRON}-648"
        await post(client, f"add/m-{IRON}-648")
        assert (await mine(client))[0]["name"].endswith("Small one")
        assert (await get(client, f"card/m-{IRON}-650"))[0] == 404
        assert not any("evil" in u or "admin" in u for u in site.asked)
    site_test(tmp_path, fn)


def bomb() -> bytes:
    return gzip.compress(b"\0" * (schematics.MAX_INFLATED + 10))


def deep() -> bytes:
    return gzip.compress(b"\x0a\0\0" + b"\x0a\0\1a" * 5000)


def huge() -> bytes:
    box = {k: (nbt.COMPOUND, {a: (nbt.INT, v) for a in "xyz"}) for k, v in (("Position", 0), ("Size", 30_000_000))}
    return nbt.write_gzip({"Version": (nbt.INT, 6), "Regions": (nbt.COMPOUND, {"r": (nbt.COMPOUND, box)})})


def modded() -> bytes:
    return schematics.encode({"name": "x", "data_version": 1, "regions": [{"pos": (0, 0, 0), "size": (1, 1, 1), "palette": [("create:cog", {})],
                                                                           "states": [0], "blocks": 1}]})


@pytest.mark.parametrize("data,why", [(bomb(), "too big"), (deep(), "can read"), (huge(), "at most 256"), (modded(), "from a mod"), (b"PK\3\4" + b"x" * 99, "a zip"),
                                      (b"<html>not found</html>", "can read"), (gzip.compress(b"\x0a\0\0")[:-9], "can read"),
                                      (b"\x1f\x8b" + b"\0" * (4 * 1024 * 1024), "larger than 4 MB")])
def test_hostile_files_are_a_sentence_not_a_problem(tmp_path, data, why):
    async def fn(client, site, app, db):
        site.file = data
        t = time.monotonic()
        status, d = await get(client, f"card/m-{IRON}")
        assert status == 200 and time.monotonic() - t < 10
        assert d["can_add"] is False and d["size"] is None and [w["level"] for w in d["warnings"]] == ["stop"]
        assert "can't be added" in d["warnings"][0]["text"] and why in d["warnings"][0]["text"]
        assert (await get(client, f"file/m-{IRON}.nbt"))[0] == 404
        status, no = await post(client, f"add/m-{IRON}")
        assert status == 400 and "can't be added" in no["error"] and await mine(client) == []
    site_test(tmp_path, fn)


@pytest.mark.parametrize("answer", [[], None, {"posts": 3}, {"posts": [None, 1, "x", {}, {"uuid": 5}, {"uuid": "../../x", "vendor": "minemev"}]}])
def test_nonsense_answers(tmp_path, answer):
    async def fn(client, site, app, db):
        site.search = answer
        status, got = await get(client, "list?tab=minemev")
        assert (status, got.get("code")) == (502, "down") or got["cards"] == []
        for key, junk in (("versions", 7), ("tags", {"a": 1}), ("images", "x"), ("User", None), ("post_name", ["§ka\n\x00"]), ("description", 9)):
            site.details[key] = junk
        site.files = [{"file_type": "litematic", "id": "1", "file": 3}, {"file_type": "litematic"}]
        status, d = await get(client, f"card/m-{IRON}")
        assert status == 200 and d["can_add"] is False and d["title"] == "Schematic" and d["pics"] == 0
    site_test(tmp_path, fn)


def test_down_is_said_and_friends_go_on(tmp_path):
    async def fn(client, site, app, db):
        site.status = 500
        status, got = await get(client, "list?tab=minemev")
        assert status == 502 and "MineMev isn't answering" in got["error"]
        assert (await get(client, "list?tab=friends"))[0] == 200
        site.status = 404
        assert (await get(client, f"card/m-{IRON}", "222"))[0] == 404
    site_test(tmp_path, fn)


def test_pictures_are_small_and_ours(tmp_path):
    async def fn(client, site, app, db):
        await get(client, "list?tab=minemev")
        status, small = await get(client, f"pic/m-{IRON}/0.png?s=1")
        assert status == 200 and Image.open(io.BytesIO(small)).size == (320, 180) and Image.open(io.BytesIO(small)).format == "PNG"
        full = (await get(client, f"pic/m-{IRON}/0.png", "222"))[1]
        assert Image.open(io.BytesIO(full)).size == (640, 360)
        assert len(site.asked) == 2, "one list, one picture: both sizes from one download"
        assert (await get(client, f"pic/m-{IRON}/3.png"))[0] == 404
    site_test(tmp_path, fn)


def test_pictures_that_are_none():
    assert browse_work.pictures(b"<svg/>") is None and browse_work.pictures(b"") is None
    assert browse_work.pictures(picture("GIF", (64, 64))) is None
    assert browse_work.pictures(picture("PNG", (3000, 2000))) is None, "too many pixels to decode"
    assert browse_work.pictures(picture("JPEG", (3840, 2160))) is not None, "a JPEG is decoded small"
    head = picture("PNG", (64, 64))
    lies = head[:16] + struct.pack(">II", 60000, 60000) + head[24:]
    assert browse_work.pictures(lies) is None


def test_versions():
    span, warn = browse_schem.span, browse_schem.version_warning
    assert span(["1.20.4", "1.9", "junk", None, "1.21.x"]) == "1.9 - 1.21" and span(["26.x"]) == "26.x" and span("1.2") == span([]) == ""
    assert warn(["26.3"], ["storage"]) == warn(["26.x", "1.21"], []) == warn(["26.3.1"], []) == ""
    assert "Made for 26.1 - 26.2" in warn(["26.1", "26.2"], ["iron-golem"]) and "doesn't say" in warn(["Unknown"], [])
    assert warn(["1.12"], ["decorations"]) == "", "a house is a house in any version"


def test_old_block_names_become_todays():
    new = browse_work.todays
    assert new("minecraft:grass", {}, 2000)[0] == "minecraft:short_grass" and new("minecraft:chain", {"axis": "y"}, 0) == ("minecraft:iron_chain", {"axis": "y"})
    assert new("minecraft:stone_slab", {}, 1631)[0] == "minecraft:smooth_stone_slab" and new("minecraft:stone_slab", {}, 3953)[0] == "minecraft:stone_slab"
    assert new("minecraft:cauldron", {"level": "3"}, 1631) == ("minecraft:water_cauldron", {"level": "3"})
    assert new("minecraft:cobblestone_wall", {"north": "true", "up": "true", "east": "false"}, 2230)[1] == {"north": "low", "up": "true", "east": "none"}
    assert new("minecraft:oak_wall_sign", {"facing": "north"}, 2230) == ("minecraft:oak_wall_sign", {"facing": "north"})


# ---------------------------------------------------------------- the process
def test_a_job_that_never_ends_is_given_up_and_the_next_one_works(monkeypatch):
    monkeypatch.setattr(browse_work, "JOB_SECONDS", 2)

    async def go():
        w = browse_work.Worker()
        with pytest.raises(browse_work.Overloaded):
            await w.run(time.sleep, 60)
        monkeypatch.setattr(browse_work, "JOB_SECONDS", 30)
        assert (await w.run(browse_work.top_of, schematics.build("x", STAIRS)))[0][1] == 2
        t, ticks = asyncio.create_task(w.run(time.sleep, 0.5)), 0
        while not t.done():
            await asyncio.sleep(0.01)
            ticks += 1
        assert ticks > 25, "the gateway goes on meanwhile"
        w.stop()
    asyncio.run(go())


# ---------------------------------------------------------------- friends
def test_a_friends_build_is_there_only_while_it_is_shared(tmp_path):
    async def fn(client, site, app, db):
        sid = (await (await upload(client)).json())["id"]
        assert (await mine(client))[0]["shared"] is False and (await mine(client))[0]["own"] is True
        never = await get(client, "card/b-" + "0" * 16, "222")

        async def nothing():
            for uid in ("111", "222"):
                assert await get(client, "list?tab=friends", uid) == (200, {"cards": [], "next": None, "note": ""})
        await nothing()
        assert (await post(client, f"share/{sid}", "222", {"share": True}))[0] == 404, "not theirs to share"
        assert (await post(client, f"share/{sid}", body={"share": "yes"}))[0] == 400
        assert await post(client, f"share/{sid}", body={"share": True}) == (200, {"ok": True, "share": True})
        card = (await get(client, "list?tab=friends&q=STEVE%20tow", "222"))[1]["cards"][0]
        cid = card["id"]
        assert sid not in json.dumps(card) and "111" not in json.dumps(card), "neither the file's own id nor whose Discord it is"
        assert (card["title"], card["line"], card["size"], card["blocks"], card["badge"]) == ("Tower", "by steve", [3, 3, 4], 4, "")
        assert sum(n for _, n in card["top"]) == 4 and (await get(client, "list?tab=friends"))[1]["cards"][0]["badge"] == "yours"
        assert (await get(client, "list?tab=friends&q=castle", "222"))[1]["cards"] == []
        assert (await get(client, f"card/{cid}", "222"))[1]["can_add"] is True and (await get(client, f"card/{cid}"))[1]["can_add"] is False
        assert (await get(client, f"card/{cid}"))[1]["my_id"] == sid and (await get(client, f"card/{cid}", "222"))[1]["my_id"] == ""
        r = await client.get(f"/browse/schem/file/{cid}.nbt", headers=session_header("222"))
        assert r.status == 200 and r.headers["Cache-Control"] == "no-store" and schematics.parse(await r.read())[0]["blocks"] == 4
        # taken back: gone at once, and exactly like one that never was
        assert (await post(client, f"share/{sid}", body={"share": False}))[0] == 200
        await nothing()
        for uid in ("111", "222"):
            assert await get(client, f"card/{cid}", uid) == never
            assert (await get(client, f"file/{cid}.nbt", uid)) == never
            assert (await post(client, f"add/{cid}", uid)) == never
        assert await mine(client, "222") == []
        # shared again: a new address, the old one stays dead
        await post(client, f"share/{sid}", body={"share": True})
        again = (await get(client, "list?tab=friends", "222"))[1]["cards"][0]["id"]
        assert again != cid and await get(client, f"card/{cid}", "222") == never
        # a copy is the taker's own, but not theirs to share; deleting the original takes the card away
        got = (await post(client, f"add/{again}", "222"))[1]
        assert (await post(client, f"share/{got['id']}", "222", {"share": True}))[0] == 403
        assert (await delete(client, sid)).status == 200
        await nothing()
        assert db.own_shares("111") == set() and len(await mine(client, "222")) == 1
        assert site.asked == [], "friends' builds never go outside"
    site_test(tmp_path, fn)


def test_unsharing_wins_over_a_share_still_on_its_way(tmp_path, monkeypatch):
    async def fn(client, site, app, db):
        sid = (await (await upload(client)).json())["id"]
        real, go = app["browse_worker"].run, asyncio.Event()

        async def slow(*a):
            await go.wait()
            return await real(*a)
        monkeypatch.setattr(app["browse_worker"], "run", slow)
        on = asyncio.create_task(post(client, f"share/{sid}", body={"share": True}))
        await asyncio.sleep(0.1)
        assert (await post(client, f"share/{sid}", body={"share": False}))[0] == 200
        go.set()
        assert (await on)[1]["share"] is False and db.own_shares("111") == set()
    site_test(tmp_path, fn)


def test_banned_and_forgotten_players_builds_are_hidden(tmp_path):
    async def fn(client, site, app, db):
        sid = (await (await upload(client)).json())["id"]
        await post(client, f"share/{sid}", body={"share": True})
        cid = (await get(client, "list?tab=friends", "222"))[1]["cards"][0]["id"]
        db.set_banned("111", True)
        assert (await get(client, "list?tab=friends", "222"))[1]["cards"] == [] and (await get(client, f"file/{cid}.nbt", "222"))[0] == 404
        db.set_banned("111", False)
        db.delete("111")
        assert (await get(client, "list?tab=friends", "222"))[1]["cards"] == [] and db.own_shares("111") == set()
    site_test(tmp_path, fn)


def test_a_full_list_and_two_presses(tmp_path, monkeypatch):
    async def fn(client, site, app, db):
        both = await asyncio.gather(*[post(client, f"add/m-{IRON}") for _ in range(2)])
        assert sorted(s for s, _ in both) == [200, 429] and len(await mine(client)) == 1
        monkeypatch.setattr(schematics, "PER_PLAYER", 1)
        sid = (await (await upload(client, "222")).json())["id"]
        await post(client, f"share/{sid}", "222", {"share": True})
        cid = (await get(client, "list?tab=friends"))[1]["cards"][0]["id"]
        status, no = await post(client, f"add/{cid}")
        assert status == 409 and no["code"] == "full" and "delete one first" in no["error"]
    site_test(tmp_path, fn)


def test_a_small_file_with_a_huge_picture_is_not_unpacked():
    """A progressive JPEG is held whole while it is read: 8192 x 8192 was 3 MB of file and 233 MB of memory (measured on the weak PC)."""
    import io
    from PIL import Image
    from smpgate import browse_work

    def jpeg(w, h, progressive):
        b = io.BytesIO()
        Image.new("L", (w, h), 90).save(b, "JPEG", progressive=progressive)
        return b.getvalue()
    for progressive in (True, False):
        assert browse_work.pictures(jpeg(8192, 8192, progressive)) is None
        assert browse_work.pictures(jpeg(5120, 2880, progressive)), "a large screen's picture is fine"
