import asyncio
import struct
import zlib

from aiohttp.test_utils import TestClient, TestServer

from smpgate import mcproto, skins
from test_e2e import ORIGIN, FakeDiscord, make_cfg, session_header
from smpgate.app import create_app
from smpgate.db import DB


def png(w=64, h=64, extra=0) -> bytes:
    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    raw = b"".join(b"\x00" + b"\x7f" * (w * 4) for _ in range(h))
    body = chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw))
    if extra:
        body += chunk(b"tEXt", b"x" * extra)
    return b"\x89PNG\r\n\x1a\n" + body + chunk(b"IEND", b"")


def same_pixels(a: bytes, b: bytes) -> bool:
    import io
    from PIL import Image
    with Image.open(io.BytesIO(a)) as x, Image.open(io.BytesIO(b)) as y:
        return x.size == y.size and x.convert("RGBA").tobytes() == y.convert("RGBA").tobytes()


def test_uploads_are_re_encoded_no_extra_chunks_or_trailing_payload():
    evil = png(extra=200) + b"<html><script>alert(1)</script></html>"     # tEXt chunk + data after IEND
    out, problem = skins.clean_png(evil)
    assert problem is None and same_pixels(out, png())
    assert b"tEXt" not in out and b"<script>" not in out and out.endswith(b"IEND\xaeB`\x82")
    assert skins.clean_png(png()[:60])[1] == "not a valid PNG image"            # truncated


def test_validate_png():
    assert skins.validate_png(png()) is None
    assert skins.validate_png(png(64, 32)) is None
    assert "64x64" in skins.validate_png(png(128, 128))
    assert skins.validate_png(b"GIF89a" + b"\0" * 40) == "not a PNG file"
    assert "too large" in skins.validate_png(png(extra=70000))


def run(tmp_path, fn):
    async def go():
        db = DB(str(tmp_path / "g.db"))
        app = create_app(make_cfg(tmp_path, 1), discord=FakeDiscord(), db=db)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            await fn(client, db)
        finally:
            await client.close()
    asyncio.run(go())


def test_upload_serve_and_reset(tmp_path):
    async def fn(client, db):
        db.login("111", "steve")
        db.login("222", "alex")
        uid = mcproto.offline_uuid("steve").hex()
        hdr = dict(session_header("111"), **{"X-Skin-Model": "slim"})

        r = await client.post("/skin", data=png(), headers=hdr)
        assert r.status == 200 and (await r.json())["uuid"] == uid

        r = await client.get(f"/skins/{uid}.png")  # public, no cookie
        served = await r.read()
        assert r.status == 200 and r.headers["Content-Type"] == "image/png" and same_pixels(served, png())
        assert (await client.get(f"/skins/{uid}.json")).status == 401, "skin data is for logged-in players only"
        assert (await client.get("/skins/index.json")).status == 401
        me = session_header("111")
        assert (await (await client.get(f"/skins/{uid}.json", headers=me)).json()) == {"model": "slim"}
        idx = await (await client.get("/skins/index.json", headers=me)).json()
        assert list(idx) == [uid]

        # alex has no skin; junk ids 404
        assert (await client.get(f"/skins/{mcproto.offline_uuid('alex').hex()}.png")).status == 404
        assert (await client.get("/skins/not-a-uuid.png")).status == 404
        assert (await client.get("/skins/../g.db")).status == 404

        # delete
        r = await client.delete("/skin", headers=session_header("111"))
        assert r.status == 200
        assert (await client.get(f"/skins/{uid}.png")).status == 404

        # banned players' skins are hidden
        await client.post("/skin", data=png(), headers=session_header("111"))
        db.set_banned("111", True)
        assert (await client.get(f"/skins/{uid}.png")).status == 404
    run(tmp_path, fn)


def test_upload_rejections(tmp_path):
    async def fn(client, db):
        db.login("111", "steve")
        assert (await client.post("/skin", data=png(), headers={"Origin": ORIGIN})).status == 401
        bad_origin = dict(session_header("111"), Origin="https://evil.example")
        assert (await client.post("/skin", data=png(), headers=bad_origin)).status == 403
        r = await client.post("/skin", data=png(128, 128), headers=session_header("111"))
        assert r.status == 400 and "64x64" in (await r.json())["error"]
        assert (await client.post("/skin", data=b"not png at all", headers=session_header("111"))).status == 400
        assert (await client.post("/skin", data=png(extra=70000), headers=session_header("111"))).status in (400, 413)
        hdr = dict(session_header("111"), **{"X-Skin-Model": "giant"})
        assert (await client.post("/skin", data=png(), headers=hdr)).status == 400
        assert (await (await client.get("/skins/index.json", headers=session_header("111"))).json()) == {}
    run(tmp_path, fn)


def test_only_current_members_can_upload(tmp_path):
    async def fn(client, db):
        db.login("999", "leaver")                     # not in FakeDiscord.members
        r = await client.post("/skin", data=png(), headers=session_header("999"))
        assert r.status == 403 and not list((tmp_path / "skins").glob("*.png")) if (tmp_path / "skins").exists() else r.status == 403
    run(tmp_path, fn)



def test_a_chunked_upload_is_stored_whole(tmp_path):
    async def fn(client, db):
        db.login("111", "steve")
        data = png()

        async def gen():                               # no Content-Length: chunked transfer, in small pieces
            for i in range(0, len(data), 7):
                yield data[i:i + 7]
        r = await client.post("/skin", data=gen(), headers=session_header("111"))
        assert r.status == 200, await r.text()
        uid = mcproto.offline_uuid("steve").hex()
        assert same_pixels(await (await client.get(f"/skins/{uid}.png")).read(), data)
    run(tmp_path, fn)
