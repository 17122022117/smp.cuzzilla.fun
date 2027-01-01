"""Racing may run on a second computer (race/SECOND-COMPUTER.md). While it doesn't answer, /race/ says so and lets the player in by
itself afterwards; the game's own files, the other pages and a race that is already running are never touched by that."""
import aiohttp
from smpgate import plots
from test_e2e import run, session_header
from test_plots import Mc


def racing(client, port=1, live=True, heard=True):
    cfg = client.app["cfg"]
    cfg.race_live, cfg.race_server, cfg.race_port = live, "127.0.0.1", port
    client.app["race"] = plots.Door(cfg, name="race")
    if heard:
        client.app["race"].hear()


def page(uri, uid="111"):
    return {**session_header(uid), "X-SMP-Area": "race", "X-SMP-Uri": uri}


def test_the_page_says_it_is_away_and_opens_by_itself(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        racing(client)
        for uri in ("/race/", "/race/?x=1", "/race/index.html"):
            assert (await client.get("/_auth", headers=page(uri))).status == 403, uri
        r = await client.get("/race-closed", headers=session_header("111"))
        t = (await r.text()).replace("&#x27;", "'")
        assert r.status == 200 and "Racing isn't answering" in t and "smp" in t and 'data-place="race"' in t and "/brand/plots.js" in t
        assert "isn't open yet" not in t and "asleep" not in t and "went to sleep" not in t
        r = await client.get("/race-status", headers=session_header("111"))
        assert r.status == 200 and (await r.json())["up"] is False
        mc = Mc()
        racing(client, await mc.start())
        assert (await (await client.get("/race-status", headers=session_header("111"))).json())["up"] is True
        assert (await client.get("/_auth", headers=page("/race/"))).status == 204
    run(tmp_path, fn)


def test_a_server_that_only_answers_pings_is_not_ready_yet(tmp_path):
    """Paper answers the server list for half a minute and more while the tracks are still being read, and whoever joins then hangs.
    Its voice positions come from its main thread, several a second, also with nobody on it: they say that the start is over."""
    async def fn(client, vel, discord, db, vport):
        mc, now = Mc(), [1000.0]
        cfg = client.app["cfg"]
        cfg.race_secret = "r" * 40
        racing(client, await mc.start(), heard=False)
        d = client.app["race"]
        d.now = lambda: now[0]
        assert await d.up() is False and mc.asked == 1
        post = lambda secret: client.post("/internal/voice/positions", json={"players": []}, headers={"X-SMP-Secret": secret})
        now[0] += 3
        assert (await post("wrong")).status == 403 and await d.up() is False
        now[0] += 3
        assert (await post("r" * 40)).status == 200 and await d.up() is True
        now[0] += 15
        assert await d.up() is False, "it went quiet: restarting"
        now[0] += 100
        assert await d.up() is False, "still: a start can take that long"
        now[0] += 200
        assert await d.up() is True, "voice was switched off there"
        racing(client, mc.server.sockets[0].getsockname()[1], heard=False)
        d = client.app["race"]
        d.now = lambda: now[0]
        assert await d.up() is False
        now[0] += 61
        assert await d.up() is True, "a server without voice never says a word: a minute of answered pings is enough"
    run(tmp_path, fn)


def test_only_the_page_itself_waits_never_a_file_of_the_game(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        racing(client)
        for uri in ("/race/objects/ab/cd", "/race/wasm-gc/classes263.wasm", "/race/smp-guard.js"):
            assert (await client.get("/_auth", headers=page(uri))).status == 204, uri
        assert (await client.get("/_auth", headers={**session_header("111"), "X-SMP-Area": "race"})).status == 204, "an nginx without the new line"
        assert (await client.get("/_auth", headers={**session_header("111"), "X-SMP-Uri": "/race/"})).status == 204, "the smp's own page"
        assert (await client.get("/_auth", headers={"X-SMP-Area": "race", "X-SMP-Uri": "/race/"})).status == 401, "the login first"
    run(tmp_path, fn)


def test_shut_stays_shut_and_strangers_learn_nothing(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        racing(client, live=False)
        r = await client.get("/race-closed", headers=session_header("111"))
        assert r.status == 404 and "isn't open yet" in (await r.text()).replace("&#x27;", "'")
        assert (await client.get("/race-status", headers=session_header("111"))).status == 403
        racing(client)
        assert (await client.get("/race-status")).status == 403
        r = await client.get("/race-closed", allow_redirects=False)
        assert r.status == 302 and r.headers["Location"] == "/"
    run(tmp_path, fn)


def test_the_shooter_and_kitpvp_do_the_same(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        mc = Mc()
        port = await mc.start()
        for name, title in (("fps", "The deathmatch isn't answering"), ("kitpvp", "The KitPvP arena isn't answering")):
            def ask(uri):
                return {**session_header("111"), "X-SMP-Area": "side", "X-SMP-Uri": uri}
            cfg = client.app["cfg"]
            setattr(cfg, name + "_secret", name * 12)
            setattr(cfg, name + "_server", "127.0.0.1"), setattr(cfg, name + "_port", 1)
            client.app[name] = plots.Door(cfg, name=name)
            for uri in (f"/{name}/", f"/{name}/?x=1", f"/{name}/index.html"):
                assert (await client.get("/_auth", headers=ask(uri))).status == 403, uri
            for uri in (f"/{name}/classes.js", f"/{name}/objects/x", "/game/", ""):
                assert (await client.get("/_auth", headers=ask(uri))).status == 204, uri
            r = await client.get("/side-closed", headers=ask(f"/{name}/?x=1"))
            t = (await r.text()).replace("&#x27;", "'")
            assert r.status == 200 and title in t and f'data-place="{name}"' in t and "isn't open" not in t
            assert (await (await client.get(f"/{name}-status", headers=session_header("111"))).json())["up"] is False
            setattr(cfg, name + "_port", port)
            client.app[name] = plots.Door(cfg, name=name)
            assert (await client.get("/_auth", headers=ask(f"/{name}/"))).status == 403, "it only answers pings: still starting"
            client.app[name] = plots.Door(cfg, name=name)
            post = await client.post("/internal/voice/positions", json={"players": []}, headers={"X-SMP-Secret": name * 12})
            assert post.status == 200 and (await client.get("/_auth", headers=ask(f"/{name}/"))).status == 204
            assert (await client.get(f"/{name}-status", headers=session_header("999"))).status == 403, "strangers learn nothing"
        assert (await client.get("/side-closed", headers=session_header("111"))).status == 404
    run(tmp_path, fn)
