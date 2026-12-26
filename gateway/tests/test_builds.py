"""Saved builds (smpgate/builds.py): the plot server posts a player's build, it lands in their own schematics through the
upload's checks. Refused: other servers, the internet, players who aren't on the plot server, anything uploads refuse."""
import asyncio
import dataclasses
from pathlib import Path

import aiohttp

from smpgate import builds, schematics
from smpgate.bridge import Conn
from test_e2e import session_header
from test_gallery import run

PLOTS = "p" * 40
FORM = 'multipart/form-data; boundary=smp-build-7c1f0b5e9d3a4286b1e0'
HUT = Path(__file__).parents[2] / "smp/polish/src/test/resources/build-hut.litematic"     # written by LitematicWriter.java


def on(app, uid, name, server="plots"):
    app["conns"].setdefault(uid, set()).add(Conn(None, name, server))


def off(app):
    app["conns"].clear()


def body(data: bytes) -> bytes:
    """Byte for byte what core/schem/SavePost.java sends (LitematicWriterTest checks its side)."""
    mark = b"--smp-build-7c1f0b5e9d3a4286b1e0"
    return (mark + b'\r\nContent-Disposition: form-data; name="file"; filename="build.litematic"\r\n'
            b"Content-Type: application/octet-stream\r\n\r\n" + data + b"\r\n" + mark + b"--\r\n")


async def save(client, name="steve", data=None, secret=PLOTS, **headers):
    hdr = {"Content-Type": FORM, "X-SMP-Player": name, **({"X-SMP-Secret": secret} if secret else {}), **headers}
    return await client.post("/internal/schematics/save", data=body(HUT.read_bytes() if data is None else data), headers=hdr)


async def mine(client, uid="111"):
    return await (await client.get("/schematics/mine.json", headers=session_header(uid))).json()


def with_plots(tmp_path, fn, **cfg):
    async def go(client, db, app, discord):
        app["cfg"].plots_secret = PLOTS
        app["cfg"].voice_secret = "s" * 40
        app["cfg"].race_secret = "r" * 40
        try:
            await fn(client, db, app, discord)
        finally:
            off(app)                                       # (our stand-in connections have no socket to close)
    run(tmp_path, go)


def test_what_the_plugin_writes_is_what_the_parser_takes():
    s, problem = schematics.parse(HUT.read_bytes())
    assert problem is None, problem
    assert s["name"] == "Hut" and s["blocks"] == 4 and s["data_version"] == 5000 and schematics.enclosing(s) == (3, 3, 4)
    r = s["regions"][0]
    cells = list(schematics.unpack(r["states"], schematics.bits_for(len(r["palette"])), 36))
    at = lambda x, y, z: r["palette"][cells[(y * 4 + z) * 3 + x]]
    assert at(0, 0, 0) == ("minecraft:stone", {})
    assert at(1, 0, 0) == ("minecraft:oak_stairs", {"facing": "north", "half": "bottom", "shape": "straight", "waterlogged": "false"})
    assert at(2, 1, 3)[0] == "minecraft:glass" and at(0, 2, 1)[0] == "minecraft:chest"
    assert at(1, 1, 1)[0] == "minecraft:air"


def test_a_saved_build_is_the_players_and_nobody_elses(tmp_path):
    async def fn(client, db, app, discord):
        on(app, "111", "steve")
        r = await save(client)
        assert r.status == 201, await r.text()
        got = await r.json()
        assert got["name"] == "Hut" and got["blocks"] == 4
        listed = await mine(client)
        assert [(m["id"], m["name"], m["size"]) for m in listed] == [(got["id"], "Hut", [3, 3, 4])]
        f = await client.get(f"/schematics/file/{got['id']}.nbt", headers=session_header("111"))
        assert f.status == 200 and schematics.parse(await f.read())[0]["blocks"] == 4
        assert await mine(client, "222") == []
        # the same name again: a second file, the first one is untouched (like uploads)
        again = await (await save(client)).json()
        assert again["id"] != got["id"] and [m["name"] for m in await mine(client)] == ["Hut", "Hut"]
    with_plots(tmp_path, fn)


def test_only_the_plot_server_and_only_for_who_is_on_it(tmp_path):
    async def fn(client, db, app, discord):
        on(app, "111", "steve")
        on(app, "222", "alex", server="smp")
        for secret in (None, "", "wrong", "s" * 40, "r" * 40):
            assert (await save(client, secret=secret)).status == 403, secret
        assert (await save(client, **{"X-Real-IP": "1.2.3.4"})).status == 404, "through nginx"
        for name in ("alex", "theowner", "nobody", "", "111", "STEVE"):
            r = await save(client, name=name)
            assert r.status == 403 and "plot server" in (await r.json())["error"], name
        db.set_banned("111", True)
        assert (await save(client)).status == 403
        db.set_banned("111", False)
        discord.members.discard("111")
        discord.cache.clear()
        r = await save(client)
        assert r.status == 403 and "Discord" in (await r.json())["error"]
        app["cfg"].plots_secret = ""
        assert (await save(client, secret="")).status == 403, "no plot server set up: nobody gets in"
        assert schematics.listing(app, "111") == schematics.listing(app, "222") == []
    with_plots(tmp_path, fn)


def test_refusals_are_the_uploads_own(tmp_path):
    async def fn(client, db, app, discord):
        on(app, "111", "steve")
        on(app, "222", "alex")

        async def why(**kw):
            r = await save(client, **kw)
            assert r.status == 400
            return (await r.json())["error"]
        assert "gzip" in await why(data=b"junk")
        assert "too large" in await why(data=b"\x1f\x8b" + b"x" * schematics.MAX_UPLOAD)
        assert "empty" in await why(data=schematics.build("x", {(0, 0, 0): "minecraft:air"}))
        r = await client.post("/internal/schematics/save", data=b"no form", headers={"X-SMP-Secret": PLOTS, "X-SMP-Player": "steve"})
        assert r.status == 400 and (await r.json())["error"]
        # refused files count as attempts, together with the ones uploaded by hand
        for _ in range(schematics.ATTEMPTS_PER_HOUR):
            app["schematic_slots"].attempt("111")
        assert "an hour" in await why()
        # the shelf is full
        for i in range(schematics.PER_PLAYER):
            d = schematics.player_dir(app, "222")
            d.mkdir(parents=True, exist_ok=True)
            (d / f"{i:016x}.json").write_text('{"id": "%016x", "created": 1}' % i)
        assert "delete one first" in await why(name="alex")
        assert len(schematics.listing(app, "222")) == schematics.PER_PLAYER
    with_plots(tmp_path, fn)


def test_two_at_once_keep_one(tmp_path):
    async def fn(client, db, app, discord):
        on(app, "111", "steve")
        got = await asyncio.gather(*(save(client) for _ in range(4)))
        codes = sorted(r.status for r in got)
        assert codes.count(201) >= 1 and set(codes) <= {201, 429}
        assert len(schematics.listing(app, "111")) == codes.count(201)
        with app["schematic_slots"].hold("111"):            # an upload by hand is running
            r = await save(client)
            assert r.status == 429 and "one upload at a time" in (await r.json())["error"]
    with_plots(tmp_path, fn)


def test_leaving_the_plot_server_ends_the_right_to_save(tmp_path):
    async def fn(client, db, app, discord):
        on(app, "111", "steve")
        assert builds.on_server(app, "steve").discord_id == "111"
        off(app)
        assert builds.on_server(app, "steve") is None
        assert (await save(client)).status == 403
        on(app, "111", "steve", server="smp")                # back on the smp: the smp world is never saved
        assert (await save(client)).status == 403
    with_plots(tmp_path, fn)
