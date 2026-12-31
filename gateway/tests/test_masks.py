"""Brawl's four masks (smpgate/masks.py): asked for like a player's skin, fetched from Mojang once, checked, kept."""
import hashlib
import re
import uuid
from pathlib import Path

from aiohttp import web
from aiohttp.test_utils import TestServer

from smpgate import masks
from test_e2e import run

CONFIG = Path(__file__).resolve().parents[2] / "smp/polish/src/main/resources/config.yml"
PNG = b"\x89PNG not really, but nobody here looks inside"


def test_the_same_masks_as_the_plugin():
    block = re.search(r"(?m)^  masks:.*\n((?:    \w+: [0-9a-f]{64}\n)+)", CONFIG.read_text())
    assert masks.TEXTURES == dict(line.strip().split(": ") for line in block.group(1).split("\n    ") if line.strip())


def test_a_heads_uuid_is_javas():
    """UUID.nameUUIDFromBytes: version 3 of the bare bytes (no namespace)."""
    u = uuid.UUID(masks.head("spider"))
    assert u.version == 3 and u.variant == uuid.RFC_4122
    assert len(masks.HEADS) == 4


def mojang(answers):
    asked = []

    async def texture(request):
        asked.append(request.match_info["id"])
        return web.Response(body=answers.pop(0) if len(answers) > 1 else answers[0])
    app = web.Application()
    app.router.add_get("/{id}", texture)
    return TestServer(app), asked


def with_mask(monkeypatch, tmp_path, answers, check):
    good, uid = hashlib.sha256(PNG).hexdigest(), masks.head("spider")
    monkeypatch.setitem(masks.HEADS, uid, good)

    async def fn(client, vel, discord, db, vport):
        server, asked = mojang(answers)
        await server.start_server()
        try:
            client.app["masks"].folder, client.app["masks"].source = tmp_path / "masks", str(server.make_url("/"))
            await check(client, uid, asked)
        finally:
            await server.close()
    run(tmp_path, fn)


def test_fetched_once_then_from_our_disk(monkeypatch, tmp_path):
    async def check(client, uid, asked):
        for _ in range(3):
            r = await client.get(f"/skins/{uid}.png")
            assert r.status == 200 and await r.read() == PNG and r.content_type == "image/png"
        assert len(asked) == 1
        assert (await (await client.get(f"/skins/{uid}.json")).json())["model"] == "classic"
        assert (await client.get(f"/skins/{'0' * 32}.png")).status == 404, "nobody else gets in this way"
    with_mask(monkeypatch, tmp_path, [PNG], check)


def test_a_wrong_picture_is_never_shown_or_kept(monkeypatch, tmp_path):
    async def check(client, uid, asked):
        assert (await client.get(f"/skins/{uid}.png")).status == 503
        assert not list((tmp_path / "masks").glob("*")) if (tmp_path / "masks").exists() else True
        assert (await client.get(f"/skins/{uid}.png")).status == 503
        assert len(asked) == 1, "asking again and again doesn't make us ask Mojang each time"
        client.app["masks"]._again.clear()          # a minute later
        assert (await client.get(f"/skins/{uid}.png")).status == 200, "then it tries again"
        assert len(asked) == 2
    with_mask(monkeypatch, tmp_path, [b"something else", PNG], check)
