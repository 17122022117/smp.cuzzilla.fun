"""The browse screens' gateway side (docs/BROWSE-PLAN.md): browse.py (the way out, limits, cache) and browse_skins.py."""
import asyncio
import base64
import json
import os
import time

import aiohttp
import pytest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer

from smpgate import browse, browse_skins, skins
from smpgate.app import create_app
from smpgate.db import DB
from test_e2e import FakeDiscord, make_cfg, session_header
from test_skins import png, same_pixels

UUID, HASH = "0123456789abcdef0123456789abcdef", "ab" * 32


def profile(url=f"http://textures.minecraft.net/texture/{HASH}", slim=True, skin=True) -> bytes:
    tex = {"SKIN": {"url": url, **({"metadata": {"model": "slim"}} if slim else {})}} if skin else {}
    return json.dumps({"id": UUID, "name": "Somebody", "properties": [
        {"name": "textures", "value": base64.b64encode(json.dumps({"textures": tex}).encode()).decode()}]}).encode()


class Outside:
    """Mojang, faked at the one door out."""

    def __init__(self):
        self.asked, self.gate = [], None
        self.answers = {
            "https://api.mojang.com/users/profiles/minecraft/somebody": (200, json.dumps({"id": UUID, "name": "Somebody"}).encode()),
            f"https://sessionserver.mojang.com/session/minecraft/profile/{UUID}": (200, profile()),
            f"https://textures.minecraft.net/texture/{HASH}": (200, png(extra=50) + b"<script>"),
        }

    async def fetch(self, url, max_bytes, ok):
        self.asked.append(url)
        if self.gate:
            await self.gate.wait()
        a = self.answers.get(url, (404, b""))
        if isinstance(a, Exception):
            raise a
        return a


def run(tmp_path, fn):
    async def go():
        db = DB(str(tmp_path / "g.db"))
        db.login("111", "steve")
        db.login("222", "alex")
        app = create_app(make_cfg(tmp_path, 1), discord=FakeDiscord(), db=db)
        out = Outside()
        app["browse"]["fetch"] = out.fetch
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            await fn(client, db, out)
        finally:
            await client.close()
    asyncio.run(go())


ME, ALEX = session_header("111"), session_header("222")


async def get(client, url, who=ME):
    r = await client.get(url, headers=who)
    return r.status, await r.json()


def ids(page):
    return [c["id"] for c in page["cards"]]


def routes(client, method):
    return [r.resource.canonical for r in client.app.router.routes()
            if r.resource and r.resource.canonical.startswith("/browse/") and r.method == method]


def test_every_route_is_for_members_only(tmp_path):
    async def fn(client, db, out):
        paths = [p.replace("{id}", "f-x").replace("{n}", "0") for p in routes(client, "GET")]
        assert len(paths) >= 4
        db.login("999", "outsider")
        for p in paths:
            assert (await client.get(p)).status == 401, p
            assert (await get(client, p, session_header("999")))[0] == 403, p     # an account, not a member
        for p in routes(client, "POST"):
            r = await client.post(p.replace("{id}", "0" * 16), json={}, headers={**ME, "Origin": "https://evil.example"})
            assert r.status == 403 and (await r.json())["code"] == "origin", p
        assert out.asked == []
    run(tmp_path, fn)


def test_a_minecraft_name_gives_a_card_and_our_own_copy_of_the_skin(tmp_path):
    async def fn(client, db, out):
        code, page = await get(client, "/browse/skins/find?name=somebody")
        assert code == 200 and ids(page) == [f"n-{UUID}"] and page["cards"][0]["title"] == "Somebody"
        assert page["cards"][0]["model"] == "slim" and page["cards"][0]["take"] is True
        r = await client.get(f"/browse/skins/file/n-{UUID}.png", headers=ME)
        data = await r.read()
        assert r.status == 200 and same_pixels(data, png()) and b"script" not in data and b"tEXt" not in data
        assert len(out.asked) == 3
        await get(client, "/browse/skins/find?name=SOMEBODY", ALEX)              # from the cache, for everybody
        assert (await client.get(f"/browse/skins/file/n-{UUID}.png", headers=ALEX)).status == 200
        assert len(out.asked) == 3
    run(tmp_path, fn)


def test_names_nobody_has_default_skins_and_nonsense(tmp_path):
    async def fn(client, db, out):
        code, page = await get(client, "/browse/skins/find?name=nobody_here")
        assert (code, page["cards"], page["note"]) == (200, [], "Nobody is called nobody_here.")
        await get(client, "/browse/skins/find?name=nobody_here")
        assert len(out.asked) == 1, "remembered"
        for name in ("", "a" * 17, "../etc", "a b", "x%0ay", "é"):
            code, d = await get(client, f"/browse/skins/find?name={name}")
            assert code == 400 and d["code"] == "bad", name
        assert len(out.asked) == 1, "nonsense never goes out"
        out.answers[f"https://sessionserver.mojang.com/session/minecraft/profile/{UUID}"] = (200, profile(skin=False))
        code, page = await get(client, "/browse/skins/find?name=somebody")
        assert code == 200 and page["cards"] == [] and "default skin" in page["note"]
    run(tmp_path, fn)


@pytest.mark.parametrize("url", ["https://evil.example/texture/" + HASH, "http://textures.minecraft.net/other/" + HASH,
                                 "http://textures.minecraft.net.evil.example/texture/" + HASH, "http://textures.minecraft.net/texture/../" + HASH,
                                 "http://textures.minecraft.net/texture/" + HASH + "\n"])
def test_a_profile_never_chooses_where_we_go(tmp_path, url):
    async def fn(client, db, out):
        out.answers[f"https://sessionserver.mojang.com/session/minecraft/profile/{UUID}"] = (200, profile(url))
        code, d = await get(client, "/browse/skins/find?name=somebody")
        assert code == 502 and d["code"] == "down" and len(out.asked) == 2
    run(tmp_path, fn)


def test_a_site_that_is_down_rests_and_the_other_tabs_go_on(tmp_path):
    async def fn(client, db, out):
        for i in range(3):
            out.answers[f"https://api.mojang.com/users/profiles/minecraft/n{i}"] = browse.Failed("x") if i else (500, b"")
            code, d = await get(client, f"/browse/skins/find?name=n{i}")
            assert code == 502 and d["code"] == "down" and "Mojang" in d["error"]
        assert (await get(client, "/browse/skins/find?name=somebody"))[0] == 502 and len(out.asked) == 3, "left alone"
        assert (await get(client, "/browse/skins/list?tab=ours"))[0] == 200
        client.app["browse_mojang"].rest_until = 0
        assert (await get(client, "/browse/skins/find?name=somebody"))[0] == 200
    run(tmp_path, fn)


def test_too_large_is_not_the_sites_fault(tmp_path):
    async def fn(client, db, out):
        for i in range(4):
            out.answers[f"https://api.mojang.com/users/profiles/minecraft/n{i}"] = browse.TooLarge("too large")
            code, d = await get(client, f"/browse/skins/find?name=n{i}")
            assert code == 413 and d["code"] == "large"
        assert (await get(client, "/browse/skins/find?name=somebody"))[0] == 200
    run(tmp_path, fn)


def test_limits_per_player_and_for_everybody(tmp_path):
    async def fn(client, db, out):
        for i in range(browse.OUTSIDE):
            assert (await get(client, f"/browse/skins/find?name=x{i}"))[0] == 200
        code, d = await get(client, "/browse/skins/find?name=y")
        assert code == 429 and d["code"] == "slow" and 0 < d["wait"] <= 61
        assert (await get(client, "/browse/skins/find?name=y", ALEX))[0] == 200, "one player's hurry isn't the others'"
        client.app["browse_mojang"].window.most = len(out.asked)
        code, d = await get(client, "/browse/skins/find?name=z", ALEX)
        assert code == 429 and d["code"] == "slow"
        assert len(out.asked) == browse.OUTSIDE + 1
    run(tmp_path, fn)


def test_the_same_question_at_once_goes_out_once_even_if_the_first_leaves(tmp_path):
    async def fn(client, db, out):
        out.gate = asyncio.Event()
        app = client.app
        src, url = app["browse_mojang"], "https://api.mojang.com/users/profiles/minecraft/somebody"
        a, b = (asyncio.create_task(src.get(app, db.get(p), url, 4096)) for p in ("111", "222"))
        await asyncio.sleep(0.01)
        a.cancel()
        out.gate.set()
        assert json.loads(await b)["name"] == "Somebody" and out.asked == [url]
        await asyncio.sleep(0)
        assert src.flying == {}
    run(tmp_path, fn)


def test_switched_off(tmp_path, monkeypatch):
    monkeypatch.setenv("BROWSE_OUTSIDE", "0")

    async def fn(client, db, out):
        code, d = await get(client, "/browse/skins/find?name=somebody")
        assert code == 503 and d["code"] == "off" and out.asked == []
        assert (await get(client, "/browse/skins/list?tab=friends"))[0] == 200
    run(tmp_path, fn)


def test_the_wearers_switch_works_at_once(tmp_path):
    async def fn(client, db, out):
        assert (await client.post("/skin", data=png(), headers={**ALEX, "X-Skin-Model": "slim"})).status == 200
        code, page = await get(client, "/browse/skins/list?tab=friends")
        cid = f"p-{skins.uuid_hex('alex')}"
        assert ids(page) == [cid] and page["cards"][0]["title"] == "alex" and page["cards"][0]["model"] == "slim"
        r = await client.get(f"/browse/skins/file/{cid}.png", headers=ME)
        assert r.status == 200 and r.headers["Cache-Control"] == "no-store" and same_pixels(await r.read(), png())
        assert (await get(client, "/browse/skins/copy", ALEX))[1] == {"copy": True}
        r = await client.post("/browse/skins/copy", json={"copy": False}, headers=ALEX)
        assert r.status == 200 and await r.json() == {"copy": False}
        assert ids((await get(client, "/browse/skins/list?tab=friends"))[1]) == []
        code, off = await get(client, f"/browse/skins/file/{cid}.png")
        never = await get(client, f"/browse/skins/file/p-{skins.uuid_hex('stranger')}.png")
        assert code == 404 and never == (404, off), "the same answer as for somebody without a skin"
        mine = (await get(client, "/browse/skins/list?tab=friends", ALEX))[1]["cards"][0]
        assert mine["take"] is False and mine["badge"] == "you"
        # a new skin doesn't switch it on again, the wearer does
        await client.post("/skin", data=png(), headers={**ALEX, "X-Skin-Model": "classic"})
        assert ids((await get(client, "/browse/skins/list?tab=friends"))[1]) == []
        await client.post("/browse/skins/copy", json={"copy": True}, headers=ALEX)
        assert ids((await get(client, "/browse/skins/list?tab=friends"))[1]) == [cid]
        db.conn.execute("UPDATE players SET banned=1 WHERE discord_id='222'")
        assert ids((await get(client, "/browse/skins/list?tab=friends"))[1]) == []
        for body in ("", "[]", '{"copy": 1}', '{"copy": "no"}', "{}"):
            r = await client.post("/browse/skins/copy", data=body, headers={**ME, "Content-Type": "application/json"})
            assert r.status == 400, body
    run(tmp_path, fn)


def test_famous_search_pages_and_bad_files(tmp_path):
    d = tmp_path / "browse" / "famous"
    d.mkdir(parents=True)
    index = [{"id": f"p{i:02}", "name": f"Player {i}", "model": "classic", "line": "builder" if i % 2 else "", "tags": ["2013"]} for i in range(30)]
    index += [{"id": "../../g", "name": "up"}, {"id": "nofile", "name": "x"}, "junk", {"id": "broken", "name": "Broken"}]
    (d / "index.json").write_text(json.dumps(index))
    for i in range(30):
        (d / f"p{i:02}.png").write_bytes(png())
    (d / "broken.png").write_bytes(b"no picture")

    async def fn(client, db, out):
        code, a = await get(client, "/browse/skins/list?tab=famous")
        code, b = await get(client, "/browse/skins/list?tab=famous&page=1")
        assert len(a["cards"]) == browse.PAGE and a["next"] == 1 and b["next"] is None and len(set(ids(a) + ids(b))) == 31
        assert ids((await get(client, "/browse/skins/list?tab=famous&q=player 7 2013"))[1]) == ["f-p07", "f-p17", "f-p27"]
        assert len(ids((await get(client, "/browse/skins/list?tab=famous&q=BUILDER"))[1])) == 15
        assert (await client.get("/browse/skins/file/f-p07.png", headers=ME)).status == 200
        for cid in ("f-broken", "f-nofile", "f-index", "x-p07", "p07", "o-p07"):
            assert (await client.get(f"/browse/skins/file/{cid}.png", headers=ME)).status == 404, cid
        for page in ("-1", "x", "99999", "%C2%B2"):
            assert (await get(client, f"/browse/skins/list?tab=famous&page={page}"))[0] == 400, page
        assert (await get(client, "/browse/skins/list?tab=famous&page=500"))[1]["cards"] == []
    run(tmp_path, fn)


# ---------------------------------------------------------------- the real door out, against a server of our own
def outside_server(fn):
    async def go():
        seen = []

        async def h(request):
            seen.append(dict(request.headers))
            what = request.path[1:]
            if what == "big":
                r = web.StreamResponse()                                   # no length given: only counting helps
                await r.prepare(request)
                try:
                    for _ in range(100):
                        await r.write(b"x" * 1000)
                except (ConnectionError, aiohttp.ClientError):
                    pass
                return r
            if what == "slow":
                await asyncio.sleep(1)
            if what.startswith("to/"):
                raise web.HTTPFound(request.query["u"])
            return web.Response(body=b"hello", headers={"Set-Cookie": "track=1"})
        app = web.Application()
        app.router.add_get("/{x:.*}", h)
        server = TestServer(app)
        await server.start_server()
        async with aiohttp.ClientSession(cookie_jar=aiohttp.DummyCookieJar(), headers={"User-Agent": browse.USER_AGENT}) as s:
            try:
                await fn(s, str(server.make_url("/")), seen)
            finally:
                await server.close()
    asyncio.run(go())


def test_the_way_out_caps_size_and_time_and_says_nothing_about_us(monkeypatch):
    async def fn(s, base, seen):
        def ok(u):
            return u.startswith(base)
        for _ in range(2):
            assert await browse.fetch(s, base + "x", 100, ok) == (200, b"hello")
        assert set(seen[1]) == {"Host", "Accept", "Accept-Encoding", "User-Agent"} and seen[1]["User-Agent"] == "smp-browse"
        for what, most in (("x", 4), ("big", 5000)):
            with pytest.raises(browse.TooLarge):
                await browse.fetch(s, base + what, most, ok)
        monkeypatch.setattr(browse, "TIMEOUT", 0.2)
        t = time.monotonic()
        with pytest.raises(browse.Failed):
            await browse.fetch(s, base + "slow", 100, ok)
        assert time.monotonic() - t < 0.9
    outside_server(fn)


def test_redirects_only_inside_the_list_and_only_two():
    from yarl import URL

    async def fn(s, base, seen):
        def ok(u):
            return u.startswith(base)

        def to(u):
            return str(URL(base + "to/x").with_query(u=u))
        assert await browse.fetch(s, to(to("/x")), 100, ok) == (200, b"hello")
        n = len(seen)
        with pytest.raises(browse.Failed, match="somewhere else"):
            await browse.fetch(s, to("http://127.0.0.1:1/"), 100, ok)
        assert len(seen) == n + 1
        with pytest.raises(browse.Failed, match="too many"):
            await browse.fetch(s, to(to(to("/x"))), 100, ok)
    outside_server(fn)


def test_which_addresses_count():
    hosts = frozenset({"www.site.example", "cdn.site.example"})
    assert browse.allowed("https://cdn.site.example/a?b", hosts)
    for u in ("http://cdn.site.example/", "https://site.example/", "https://cdn.site.example:444/", "https://me@cdn.site.example/",
              "https://cdn.site.example.evil/", "https://cdn.site.example@evil/", "file:///etc/passwd", "//cdn.site.example/", ""):
        assert not browse.allowed(u, hosts), u


def test_text_from_others_is_one_plain_line():
    assert browse.text("§aHi\n\tthere\u202e\x00 \u200b you", 40) == "Hi there you"
    assert browse.text("x" * 50, 10) == "x" * 9 + "…"
    assert browse.text(None, 10) == "" and browse.text(["a"], 10) == ""


def test_the_cache_forgets_by_age_and_by_size(tmp_path):
    c = browse.Cache(tmp_path / "c", 2500)
    for i in range(4):
        c.put(f"k{i}", bytes(1000))
        os.utime(c._path(f"k{i}"), (time.time() - 100 + i,) * 2)
    assert [c.get(f"k{i}", 1000) is not None for i in range(4)] == [False, False, True, True]
    assert c.get("k3", 50) is None, "too old"


def test_our_own_collection_is_whole():
    """Every skin tools/draw_skins.py drew is listed, readable by our own parser, and nothing lies about unlisted."""
    entries = json.loads((browse_skins.COLLECTION / "index.json").read_text())
    assert len(entries) >= 12 and len(browse_skins.shelf(browse_skins.COLLECTION)) == len(entries)
    assert {p.stem for p in browse_skins.COLLECTION.glob("*.png")} == {e["id"] for e in entries}
    for e in entries:
        assert e["tags"] and len(e["line"]) <= 60 and len(e["name"]) <= 40, e
        skins.clean_png((browse_skins.COLLECTION / f"{e['id']}.png").read_bytes())
