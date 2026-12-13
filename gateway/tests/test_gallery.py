"""Screenshot gallery (smpgate/gallery.py): uploads are re-encoded, members only everywhere, posters and the owner can
delete, the bot gets a post (and a delete) for #general, rate limits hold, nothing user-written reaches HTML raw."""
import asyncio
import dataclasses
import io
from urllib.parse import quote

from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer
from PIL import Image

from smpgate import gallery
from smpgate.app import create_app
from smpgate.db import DB
from test_e2e import ORIGIN, FakeDiscord, make_cfg, session_header

BOT_SECRET = "b" * 32


def shot_png(w=2560, h=1440, trailer=b"") -> bytes:
    im = Image.new("RGB", (w, h))
    im.putdata([((x * 7) % 256, (y * 3) % 256, 90) for y in range(h) for x in range(w)]) if w * h <= 200_000 else \
        im.paste((40, 160, 90), (0, 0, w, h))
    out = io.BytesIO()
    im.save(out, "PNG")
    return out.getvalue() + trailer


def jpeg_size(data: bytes):
    with Image.open(io.BytesIO(data)) as im:
        assert im.format == "JPEG"
        return im.size


# ---------------------------------------------------------------- pure parts
def test_uploads_are_re_encoded_and_shrunk():
    (full, thumb, w, h), problem = gallery.encode(shot_png(trailer=b"<script>alert(1)</script>"))
    assert problem is None
    assert jpeg_size(full) == (1920, 1080) == (w, h) and jpeg_size(thumb) == (480, 270)
    assert b"<script>" not in full and b"<script>" not in thumb
    small, _ = gallery.encode(shot_png(320, 200))
    assert jpeg_size(small[0]) == (320, 200), "never upscaled"


def test_bad_uploads_are_refused():
    assert gallery.encode(b"GIF89a" + b"\0" * 100)[1] == "not a PNG file"
    assert gallery.encode(shot_png(320, 200)[:80])[1] == "not a valid PNG image"
    assert "4096" in gallery.encode(shot_png(5000, 20))[1]
    assert "too large" in gallery.encode(b"\x89PNG\r\n\x1a\n" + b"\0" * (gallery.MAX_BYTES + 1))[1]


def test_captions_are_plain_one_line_text():
    assert gallery.clean_caption("  our\nbase ​at‮ night  ") == "our base at night"
    assert gallery.clean_caption("ｆｕｌｌ width") == "full width"
    assert len(gallery.clean_caption("x" * 500)) == gallery.CAPTION_MAX


def test_rate_limits():
    assert gallery.rate_problem([], 1000) is None
    assert "20 seconds" in gallery.rate_problem([990], 1000)
    assert gallery.rate_problem([970], 1000) is None
    assert "tomorrow" in gallery.rate_problem([900 - i for i in range(gallery.PER_DAY)], 1000)


# ---------------------------------------------------------------- the app
def run(tmp_path, fn, bot=None, owner="333"):
    async def go():
        db = DB(str(tmp_path / "g.db"))
        db.login("111", "steve")
        db.login("222", "alex")
        db.login("333", "theowner")
        cfg = dataclasses.replace(make_cfg(tmp_path, 1), owner_id=owner)
        bot_srv = None
        if bot is not None:
            bot_srv = TestServer(bot)
            await bot_srv.start_server()
            cfg = dataclasses.replace(cfg, voice_secret=BOT_SECRET, bot_url=str(bot_srv.make_url("")))
        discord = FakeDiscord()
        discord.members |= {"333"}
        app = create_app(cfg, discord=discord, db=db)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            await fn(client, db, app, discord)
        finally:
            await client.close()
            if bot_srv:
                await bot_srv.close()
    asyncio.run(go())


async def post_shot(client, uid="111", caption="", server="smp", data=None):
    hdr = dict(session_header(uid), **{"X-Caption": quote(caption), "X-Server": server})
    return await client.post("/gallery/upload", data=data or shot_png(320, 200), headers=hdr)


def test_upload_shows_up_for_members_only(tmp_path):
    async def fn(client, db, app, discord):
        r = await post_shot(client, caption="<b>our base</b> & co")
        body = await r.json()
        assert r.status == 200 and body["ok"] and body["url"] == f"/gallery/{body['id']}"
        sid = body["id"]
        grid = await (await client.get("/gallery", headers=session_header("222"))).text()
        assert f"/gallery/img/{sid}.thumb.jpg" in grid and "steve" in grid
        assert "<b>our base</b>" not in grid and "&lt;b&gt;our base&lt;/b&gt; &amp; co" in grid
        one = await (await client.get(f"/gallery/{sid}", headers=session_header("222"))).text()
        assert f"/gallery/img/{sid}.jpg" in one and "Delete this screenshot" not in one, "not alex's to delete"
        img = await client.get(f"/gallery/img/{sid}.jpg", headers=session_header("222"))
        assert img.status == 200 and img.headers["Content-Type"] == "image/jpeg" and "private" in img.headers["Cache-Control"]
        th = await client.get(f"/gallery/img/{sid}.thumb.jpg", headers=session_header("222"))
        assert th.status == 200 and jpeg_size(await th.read()) == (320, 200), "every tile of the grid needs its thumbnail"
        # outsiders: no page, no picture
        assert (await client.get("/gallery", allow_redirects=False)).status == 302
        assert (await client.get(f"/gallery/{sid}", allow_redirects=False)).status == 302
        assert (await client.get(f"/gallery/img/{sid}.jpg")).status == 401
        assert (await client.get(f"/gallery/img/{sid}.thumb.jpg")).status == 401
        discord.members.discard("222")
        discord.cache.clear()
        assert (await client.get("/gallery", headers=session_header("222"))).status == 403
        assert (await client.get(f"/gallery/img/{sid}.jpg", headers=session_header("222"))).status == 403
        # a banned poster's screenshots are hidden
        db.set_banned("111", True)
        assert (await client.get(f"/gallery/img/{sid}.jpg", headers=session_header("333"))).status == 404
        assert sid not in await (await client.get("/gallery", headers=session_header("333"))).text()
    run(tmp_path, fn)


def test_upload_rejections_and_rate_limit(tmp_path):
    async def fn(client, db, app, discord):
        assert (await client.post("/gallery/upload", data=shot_png(320, 200), headers={"Origin": ORIGIN})).status == 401
        evil = dict(session_header("111"), Origin="https://evil.example")
        assert (await client.post("/gallery/upload", data=shot_png(320, 200), headers=evil)).status == 403
        assert (await post_shot(client, server="creative")).status == 400
        assert (await post_shot(client, data=b"not a png at all")).status == 400
        bad = dict(session_header("111"), **{"X-Caption": "%ff%fe"})
        assert (await client.post("/gallery/upload", data=shot_png(320, 200), headers=bad)).status == 400
        assert (await post_shot(client)).status == 200
        r = await post_shot(client)
        assert r.status == 429 and "20 seconds" in (await r.json())["error"]
        assert (await post_shot(client, uid="222")).status == 200, "limits are per player"
    run(tmp_path, fn)


def test_poster_and_owner_can_delete_nobody_else(tmp_path):
    async def fn(client, db, app, discord):
        a = (await (await post_shot(client)).json())["id"]
        db.conn.execute("UPDATE shots SET created_at = created_at - 60")
        b = (await (await post_shot(client)).json())["id"]
        alex = session_header("222")
        assert (await client.post(f"/gallery/{a}/delete", headers=alex, allow_redirects=False)).status == 403
        evil = dict(session_header("111"), Origin="https://evil.example")
        assert (await client.post(f"/gallery/{a}/delete", headers=evil, allow_redirects=False)).status == 403
        mine = await (await client.get(f"/gallery/{a}", headers=session_header("111"))).text()
        assert "Delete this screenshot" in mine
        assert (await client.post(f"/gallery/{a}/delete", headers=session_header("111"), allow_redirects=False)).status == 303
        assert (await client.post(f"/gallery/{b}/delete", headers=session_header("333"), allow_redirects=False)).status == 303
        assert db.shots() == [] and list(gallery.gallery_dir(app).glob("*.jpg")) == []
    run(tmp_path, fn)


def test_the_bot_posts_and_unposts(tmp_path):
    got = []

    async def event(req):
        assert req.headers["X-SMP-Secret"] == BOT_SECRET
        d = await req.json()
        got.append(d)
        return web.json_response({"message_id": "123456"}) if d["type"] == "gallery" else web.Response(status=204)
    bot = web.Application()
    bot.router.add_post("/event", event)

    async def fn(client, db, app, discord):
        sid = (await (await post_shot(client, caption="sunset")).json())["id"]
        for _ in range(50):
            if db.shot(sid)["discord_message"]:
                break
            await asyncio.sleep(0.05)
        assert got[0] == {"type": "gallery", "id": sid, "name": "steve", "caption": "sunset",
                          "url": f"{ORIGIN}/gallery/{sid}"}
        assert db.shot(sid)["discord_message"] == "123456"
        # the #general embed comes from the link: Discord's fetcher gets a preview card + the picture, nothing more
        discordbot = {"User-Agent": "Mozilla/5.0 (compatible; Discordbot/2.0; +https://discordapp.com)"}
        r = await client.get(f"/gallery/{sid}", headers=discordbot, allow_redirects=False)
        card = await r.text()
        assert r.status == 200 and 'property="og:title" content="steve posted a screenshot"' in card, card
        assert f'property="og:image" content="{ORIGIN}/gallery/img/{sid}.jpg"' in card and "sunset" in card
        assert "Delete" not in card and "/gallery?by=" not in card
        r = await client.get(f"/gallery/img/{sid}.jpg", headers=discordbot)
        assert r.status == 200 and jpeg_size(await r.read()) == (320, 200)
        assert (await client.get(f"/gallery/img/{sid}.thumb.jpg", headers=discordbot)).status == 401
        assert (await client.get("/gallery", headers=discordbot, allow_redirects=False)).status == 302   # no grid
        assert (await client.get("/gallery/0123456789abcdef", headers=discordbot)).status == 404
        # anyone else still has to log in
        assert (await client.get(f"/gallery/{sid}", allow_redirects=False)).status == 302
        assert (await client.get(f"/gallery/img/{sid}.jpg")).status == 401
        assert (await client.get(f"/internal/gallery/{sid}.jpg", headers={"X-SMP-Secret": BOT_SECRET})).status == 404
        await client.post(f"/gallery/{sid}/delete", headers=session_header("111"), allow_redirects=False)
        for _ in range(50):
            if len(got) == 2:
                break
            await asyncio.sleep(0.05)
        assert got[1] == {"type": "gallery-delete", "message_id": "123456"}
    run(tmp_path, fn, bot=bot)


def test_forget_takes_the_files_and_the_sweep_only_sets_leftovers_aside(tmp_path):
    async def fn(client, db, app, discord):
        sid = (await (await post_shot(client, uid="222")).json())["id"]
        keep = (await (await post_shot(client, uid="111")).json())["id"]
        from smpgate.cli import forget_files
        db.delete("222")                                                          # players forget alex
        forget_files(gallery.gallery_dir(app).parent, "222", [sid])
        assert db.shot(sid) is None and not list(gallery.gallery_dir(app).glob(f"{sid}*"))
        orphan = gallery.gallery_dir(app) / "0123456789abcdef.jpg"               # e.g. a DB restored from an older copy
        orphan.write_bytes(b"x")
        t = 1_900_000_000
        assert gallery.sweep(app, now=t) == 1
        swept = gallery.gallery_dir(app).parent / "swept" / "gallery"
        assert not orphan.exists() and (swept / orphan.name).read_bytes() == b"x", "set aside, not deleted"
        assert len(list(gallery.gallery_dir(app).glob(f"{keep}*"))) == 2, "files with a row stay"
        gallery.sweep(app, now=t + gallery.SWEPT_DAYS * 86400 - 60)
        assert (swept / orphan.name).exists()
        gallery.sweep(app, now=t + gallery.SWEPT_DAYS * 86400 + 60)
        assert not (swept / orphan.name).exists(), "then really gone"
    run(tmp_path, fn)


def test_a_parallel_burst_posts_once(tmp_path, monkeypatch):
    import threading
    import time
    real, threads = gallery.encode, []

    def slow(data):
        threads.append(threading.current_thread().name)
        time.sleep(0.2)
        return real(data)
    monkeypatch.setattr(gallery, "encode", slow)
    got = []

    async def event(req):
        got.append(await req.json())
        return web.json_response({"message_id": "1"})
    bot = web.Application()
    bot.router.add_post("/event", event)

    async def fn(client, db, app, discord):
        rs = await asyncio.gather(*(post_shot(client) for _ in range(25)))
        codes = sorted(r.status for r in rs)
        assert codes.count(200) == 1 and codes.count(429) == 24, codes
        assert len(db.shots()) == 1
        assert threads and all(t.startswith("upload") for t in threads)
        await asyncio.sleep(0.3)
        assert [g["type"] for g in got] == ["gallery"], "one #general post"
    run(tmp_path, fn, bot=bot)


def test_refused_files_count_toward_the_daily_attempts(tmp_path, monkeypatch):
    monkeypatch.setattr(gallery, "ATTEMPTS_PER_DAY", 3)

    async def fn(client, db, app, discord):
        for _ in range(3):
            assert (await post_shot(client, data=b"\x89PNG\r\n\x1a\n broken")).status == 400
        r = await post_shot(client)
        assert r.status == 429 and "tomorrow" in (await r.json())["error"]
        assert (await post_shot(client, uid="222")).status == 200, "per player"
    run(tmp_path, fn)


def test_paging_and_filter(tmp_path):
    async def fn(client, db, app, discord):
        for i in range(gallery.PAGE_SIZE + 2):
            db.add_shot(f"{i:016x}", "111" if i % 2 else "222", "", "smp", 320, 200, 1000 + i)
        first = await (await client.get("/gallery", headers=session_header("111"))).text()
        assert first.count('class="by"') == gallery.PAGE_SIZE and "older screenshots" in first
        older = await (await client.get(f"/gallery?before={1000 + 2}", headers=session_header("111"))).text()
        assert older.count('class="by"') == 2 and "older screenshots" not in older
        steve = await (await client.get("/gallery?by=steve", headers=session_header("111"))).text()
        assert steve.count('class="by"') == (gallery.PAGE_SIZE + 2) // 2 and "Screenshots by <b>steve</b>" in steve
    run(tmp_path, fn)


def test_cli_lists_and_deletes(tmp_path, monkeypatch, capsys):
    from smpgate import cli
    db_path = tmp_path / "g.db"
    monkeypatch.setenv("DB_PATH", str(db_path))
    monkeypatch.delenv("BOT_EVENT_SECRET", raising=False)
    db = DB(str(db_path))
    db.login("111", "steve")
    db.add_shot("00000000000000aa", "111", "a caption", "smp", 320, 200)
    db.set_shot_message("00000000000000aa", "999")
    d = tmp_path / "gallery"
    d.mkdir()
    (d / "00000000000000aa.jpg").write_bytes(b"x")
    assert cli.main(["gallery"]) == 0 and "00000000000000aa" in capsys.readouterr().out
    assert cli.main(["gallery", "steve"]) == 0 and "a caption" in capsys.readouterr().out
    assert cli.main(["gallery-delete", "nope"]) == 1
    capsys.readouterr()
    assert cli.main(["gallery-delete", "00000000000000aa"]) == 0
    assert "Discord post is still up" in capsys.readouterr().out, "says so when the bot couldn't take it down"
    assert db.shots() == [] and not (d / "00000000000000aa.jpg").exists()


def test_cli_archive_empties_the_gallery_for_the_season(tmp_path, monkeypatch, capsys):
    import json
    from smpgate import cli
    db_path = tmp_path / "g.db"
    monkeypatch.setenv("DB_PATH", str(db_path))
    db = DB(str(db_path))
    db.login("111", "steve")
    d = tmp_path / "gallery"
    d.mkdir()
    for i in range(3):
        sid = f"{i:016x}"
        db.add_shot(sid, "111", f"shot {i}", "smp", 320, 200, 1000 + i)
        (d / f"{sid}.jpg").write_bytes(b"x")
        (d / f"{sid}.thumb.jpg").write_bytes(b"t")
    assert cli.main(["gallery-archive"]) == 0 and "3 screenshot(s) archived" in capsys.readouterr().out
    assert db.shots() == [] and not list(d.iterdir()), "gallery and its files are empty"
    arch = next((tmp_path / "archive").glob("gallery-*"))
    assert sorted(p.name for p in arch.glob("*.jpg")) == sorted(
        [f"{i:016x}.jpg" for i in range(3)] + [f"{i:016x}.thumb.jpg" for i in range(3)])
    assert [r["caption"] for r in json.loads((arch / "index.json").read_text())] == ["shot 0", "shot 1", "shot 2"]
    assert cli.main(["gallery-archive"]) == 0 and "already empty" in capsys.readouterr().out, "a re-run is harmless"


def test_review_round_paging_cache_and_preview_card(tmp_path):
    async def fn(client, db, app, discord):
        # GW-10: an absurd ?before= is ignored, not a 500
        assert (await client.get("/gallery?before=" + "9" * 25, headers=session_header("111"))).status == 200
        # OPS-10: images are revalidated (a deleted shot is gone at once) and the card can't be framed (GW-13)
        db.login("111", "steve")
        db.add_shot("00000000000000ab", "111", "sunset", "smp", 320, 200)
        d = tmp_path / "gallery"
        d.mkdir(exist_ok=True)
        (d / "00000000000000ab.jpg").write_bytes(b"\xff\xd8\xff")
        img = await client.get("/gallery/img/00000000000000ab.jpg", headers=session_header("111"))
        assert img.status == 200 and "no-cache" in img.headers["Cache-Control"]
        card = await client.get("/gallery/00000000000000ab", headers={"User-Agent": "Mozilla/5.0 (compatible; Discordbot/2.0)"})
        if card.status == 200 and "og:image" in await card.text():
            assert "frame-ancestors 'none'" in card.headers.get("Content-Security-Policy", "")
    run(tmp_path, fn)
