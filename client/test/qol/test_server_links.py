"""Server Links from a side server, on the real origin (owner 12-22, deathmatch → Esc → Server Links → "back to the smp"):
every click opened a NEW tab (which then kicked the old one: newest tab wins) and a PC got the phone's "open" button.

The live link is https://play.smp.cuzzilla.fun:8443/ (smp-polish config `side-server-links`, https only), so the game
page has to run on that origin for the link to count as ours: a local TLS proxy on 127.0.0.1:8443 forwards to the test
stack, and Chromium resolves play.smp.cuzzilla.fun to 127.0.0.1 (self-signed cert, ignored). Proxy and browser die
with the test."""
import asyncio
import ssl
import subprocess
import threading
import time

import pytest

from conftest import SOFTWARE_GL, Game
from qol_fixtures import FPS_PLAYERS, VIEW, cap_frames

HOST = "play.smp.cuzzilla.fun"
PUBLIC = f"https://{HOST}:8443"
NAME, UID = FPS_PLAYERS[0][1], FPS_PLAYERS[0][0]
HOP = {"connection", "keep-alive", "transfer-encoding", "upgrade", "proxy-connection", "te", "trailer", "host",
       "content-length"}

# the phone's "tap to open" box (smp-guard.js section 9) is logged the moment it appears, on every page of the context
SPY_OPEN_BOX = """(() => { const seen = () => { if (document.getElementById('smp-open') && !window.__sawOpenBox) {
    window.__sawOpenBox = true; console.log('[test] smp-open box shown'); } };
  new MutationObserver(seen).observe(document, {childList: true, subtree: true}); })();"""


class TlsProxy:
    """https://play.smp.cuzzilla.fun:8443 → the test stack (HTTP + WebSockets), rewritten the way production differs
    from the stack: Origin (the gateway checks it) back to the stack's, redirects and the CSP's ws:// forward to it."""

    def __init__(self, base: str, cert: str, key: str):
        import aiohttp
        from aiohttp import web
        self.base = base
        self.ws_base = base.replace("http://", "ws://")
        ctx = ssl.create_default_context(ssl.Purpose.CLIENT_AUTH)
        ctx.load_cert_chain(cert, key)
        self.loop = asyncio.new_event_loop()
        ready = threading.Event()
        errors = []

        def out(v: str) -> str:
            return v.replace(self.ws_base, f"wss://{HOST}:8443").replace(self.base, PUBLIC)

        async def handle(request: web.Request):
            headers = {k: v for k, v in request.headers.items() if k.lower() not in HOP}
            if "Origin" in headers:
                headers["Origin"] = self.base
            url = request.path_qs
            if request.headers.get("Upgrade", "").lower() == "websocket":
                headers = {k: v for k, v in headers.items() if not k.lower().startswith("sec-websocket")}
                ws_in = web.WebSocketResponse(max_msg_size=0)
                await ws_in.prepare(request)
                async with self.session.ws_connect(self.ws_base + url, headers=headers, max_msg_size=0,
                                                   autoping=True) as ws_out:
                    async def pump(a, b):
                        async for msg in a:
                            if msg.type == aiohttp.WSMsgType.BINARY:
                                await b.send_bytes(msg.data)
                            elif msg.type == aiohttp.WSMsgType.TEXT:
                                await b.send_str(msg.data)
                            else:
                                break
                        await b.close()
                    await asyncio.gather(pump(ws_in, ws_out), pump(ws_out, ws_in), return_exceptions=True)
                return ws_in
            body = await request.read()
            async with self.session.request(request.method, self.base + url, headers=headers, data=body or None,
                                            allow_redirects=False) as r:
                resp = web.StreamResponse(status=r.status)
                for k, v in r.headers.items():
                    if k.lower() in HOP:
                        continue
                    if k.lower() in ("location", "content-security-policy"):
                        v = out(v)
                    resp.headers.add(k, v)
                if r.content_length is not None:
                    resp.content_length = r.content_length
                await resp.prepare(request)
                async for chunk in r.content.iter_chunked(1 << 16):
                    await resp.write(chunk)
                await resp.write_eof()
                return resp

        async def start():
            self.session = aiohttp.ClientSession(auto_decompress=False, connector=aiohttp.TCPConnector(limit=0))
            app = web.Application(client_max_size=64 << 20)
            app.router.add_route("*", "/{tail:.*}", handle)
            self.runner = web.AppRunner(app)
            await self.runner.setup()
            await web.TCPSite(self.runner, "127.0.0.1", 8443, ssl_context=ctx).start()

        def run():
            asyncio.set_event_loop(self.loop)
            try:
                self.loop.run_until_complete(start())
            except Exception as e:  # noqa: BLE001 - reported to the test
                errors.append(e)
                ready.set()
                return
            ready.set()
            self.loop.run_forever()

        self.thread = threading.Thread(target=run, daemon=True)
        self.thread.start()
        ready.wait(15)
        if errors:
            raise errors[0]

    def close(self):
        async def stop():
            await self.runner.cleanup()
            await self.session.close()
        asyncio.run_coroutine_threadsafe(stop(), self.loop).result(15)
        self.loop.call_soon_threadsafe(self.loop.stop)
        self.thread.join(10)


@pytest.fixture(scope="module")
def public(qol, browser, tmp_path_factory):
    """(browser with play.smp.cuzzilla.fun → 127.0.0.1, the proxy) for the module."""
    d = tmp_path_factory.mktemp("tls")
    cert, key = str(d / "cert.pem"), str(d / "key.pem")
    subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-subj", f"/CN={HOST}",
                    "-addext", f"subjectAltName=DNS:{HOST}", "-keyout", key, "-out", cert],
                   check=True, capture_output=True)
    proxy = TlsProxy(qol.stack.base, cert, key)
    import os
    gpu = ["--use-angle=vulkan", "--enable-features=Vulkan", "--ignore-gpu-blocklist", "--enable-gpu"] \
        if os.environ.get("SMP_GPU") == "1" else list(SOFTWARE_GL)
    b = browser.browser_type.launch(args=gpu + [f"--host-resolver-rules=MAP {HOST} 127.0.0.1"])
    try:
        yield b
    finally:
        b.close()
        proxy.close()


def wait_for(cond, what, timeout=15, page=None):
    """With a page: waits through Playwright, so its events (console, dialogs, new tabs) keep being handled."""
    deadline = time.time() + timeout
    while True:
        v = cond()
        if v:
            return v
        assert time.time() < deadline, f"{what}: {v}"
        page.wait_for_timeout(300) if page is not None else time.sleep(0.3)


def open_server_link(g: Game, index: int = 0):
    """Esc (until the pause menu) → Server Links… → link `index` → vanilla's "Open link?" → Open."""
    for _ in range(6):
        if g.screens and g.screens[-1] == "PauseScreen":
            break
        g.page.keyboard.press("Escape")
        g.page.wait_for_timeout(1200)
    g.wait_screen(lambda s: s == "PauseScreen", 15000)
    assert g.screens[-1] == "PauseScreen", g.screens[-6:]
    n = len(g.screens)
    for _ in range(4):                    # from the end: Disconnect, World Options, Options, Server Links…
        g.page.keyboard.press("Shift+Tab")
        g.page.wait_for_timeout(150)
    g.page.keyboard.press("Enter")
    g.wait_until(lambda: len(g.screens) > n and g.screens[-1] not in ("PauseScreen", "-"), "the server links dialog", 15000)
    g.page.wait_for_timeout(500)
    for _ in range(index + 1):
        g.page.keyboard.press("Tab")
    g.page.keyboard.press("Enter")
    g.wait_screen(lambda s: s == "ConfirmLinkScreen", 15000)
    g.page.wait_for_timeout(500)
    g.page.keyboard.press("Enter")        # "Open" has the initial focus


def test_back_to_the_smp_from_the_deathmatch_stays_in_this_tab(qol, public):
    fps = qol.stack.start_fps()
    qol.park_all()
    links = fps.test("state", "server-links")["links"]
    assert links[0]["url"] == PUBLIC + "/" and "back to the smp" in links[0]["label"], links
    ctx = cap_frames(public.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}, ignore_https_errors=True))
    ctx.add_init_script(SPY_OPEN_BOX)
    ctx.route("https://github.com/**", lambda r: r.fulfill(status=200, body="<title>repo</title>"))
    cookie = dict(qol.stack.cookie(UID), domain=HOST, secure=True)
    ctx.add_cookies([cookie])
    pages = []
    ctx.on("page", lambda p: pages.append(p))
    try:
        page = ctx.new_page()
        g = Game(page, PUBLIC)
        g.open("/fps/")
        g.wait_until(lambda: g.in_world, f"{NAME} in the deathmatch", 240000)
        wait_for(lambda: NAME in fps.test("state", "fps")["players"], "on the deathmatch server", 30, page)
        page.wait_for_timeout(3000)
        assert page.url == PUBLIC + "/fps/", page.url
        hist, doc = page.evaluate("() => [history.length, performance.timeOrigin]")
        mark, nreq = len(g.console), len(g.requests)

        open_server_link(g, 0)            # "smp.cuzzilla.fun (back to the smp)"
        try:
            wait_for(lambda: page.url.startswith(PUBLIC + "/game/"), "this tab going back to the smp", 30, page)
        except AssertionError as e:
            raise AssertionError(f"{e}; url {page.url}; screens {g.screens[-8:]}; tabs {[p.url for p in ctx.pages]}; "
                                 f"dialogs {g.dialogs}; requests {g.requests[nreq:][-15:]}; "
                                 f"console {[l for l in g.console[mark:] if ' frame ' not in l][-25:]}") from None
        g.in_world = False
        g.wait_until(lambda: g.in_world, f"{NAME} back in the smp", 240000)
        wait_for(lambda: NAME in qol.con.run("list", expect=r"online:(.*)").group(1), "on the smp server", 60, page)
        wait_for(lambda: NAME not in fps.test("state", "fps")["players"], "the deathmatch let go of us", 30, page)
        after = g.console[mark:]
        assert any("[smp] hop: disconnecting" in l for l in after), "the game disconnected before the page switched"
        assert not any("[test] smp-open box shown" in l for l in after), "no phone button on a PC"
        assert pages == [page] and ctx.pages == [page], f"no new tab: {[p.url for p in ctx.pages]}"
        hist2, doc2 = page.evaluate("() => [history.length, performance.timeOrigin]")
        assert doc2 != doc, "a new document in the same tab"
        assert hist2 == hist, f"replaced, not stacked ({hist} → {hist2}): back doesn't lead into a dead deathmatch page"
        assert g.dialogs == [], g.dialogs

        # on the smp, an outside link (the GitHub repo, the last one) still opens a new tab, and still no phone button
        page.wait_for_timeout(2000)
        links = qol.con.test("state", "server-links")["links"]
        repo = next(i for i, l in enumerate(links) if "github.com" in l["url"])
        mark = len(g.console)
        open_server_link(g, repo)
        wait_for(lambda: len(ctx.pages) == 2, "the repo's new tab", 15, page)
        tab = ctx.pages[1]
        tab.wait_for_load_state()
        assert tab.url.startswith("https://github.com/"), tab.url
        assert tab.evaluate("window.opener") is None
        page.wait_for_timeout(2500)
        assert not any("[test] smp-open box shown" in l for l in g.console[mark:]), "no phone button on top of the new tab"
        assert page.url.startswith(PUBLIC + "/game/"), "the game tab stayed"
        tab.close()
        for _ in range(3):
            if g.screens[-1] == "-":
                break
            page.keyboard.press("Escape")
            page.wait_for_timeout(500)
    finally:
        ctx.close()
