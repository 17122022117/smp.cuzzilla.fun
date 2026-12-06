"""Branded gateway pages: CSP, self-hosted brand assets, no stray external links, every error page in the frame."""
import re

from test_e2e import run, session_header

EXTERNAL_OK = {"https://github.com/17122022117/smp.cuzzilla.fun"}


def externals(html):
    return set(re.findall(r'(?:href|src)="(https?://[^"]+)"', html))


def assert_branded(r, text):
    csp = r.headers["Content-Security-Policy"]
    assert "default-src 'none'" in csp and "style-src 'self'" in csp and "script-src 'self';" in csp
    assert "unsafe-inline" not in csp and "form-action 'self'" in csp
    scripts = re.findall(r"<script[^>]*>", text)
    assert all('src="/brand/' in t for t in scripts), "no inline JS: same-origin files only"
    assert " style=" not in text, "pages must work under the CSP: no inline CSS"
    assert '/brand/gate.css' in text and "smp.cuzzilla.fun" in text
    assert externals(text) <= EXTERNAL_OK, externals(text)
    assert 'rel="noopener noreferrer"' in text


def test_login_page_is_branded(tmp_path):
    async def fn(client, *_):
        r = await client.get("/", allow_redirects=False)
        t = await r.text()
        assert r.status == 200
        assert_branded(r, t)
        assert '<i>SMP.</i>CUZZILLA<span>.FUN</span>' in t and 'href="/login"' in t
    run(tmp_path, fn)


def test_error_pages_are_branded(tmp_path):
    async def fn(client, vel, discord, db, vport):
        # not a member (logged in, then left Discord)
        db.login("999", "rando")
        r = await client.get("/", headers=session_header("999"), allow_redirects=False)
        assert r.status == 403
        t = await r.text()
        assert_branded(r, t)
        assert "Not in the Discord" in t and "/logout" in t
        # banned
        db.login("111", "Steve.Builder")
        db.set_banned("111", True)
        r = await client.get("/", headers=session_header("111"), allow_redirects=False)
        assert r.status == 403
        t = await r.text()
        assert_branded(r, t)
        assert "You will not return" in t
        # expired / tampered login state
        r = await client.get("/callback?state=x&code=y", allow_redirects=False)
        assert r.status == 400
        assert_branded(r, await r.text())
    run(tmp_path, fn)


def test_brand_assets_are_served_from_an_allowlist(tmp_path):
    async def fn(client, *_):
        for path, ctype in (("/brand/gate.css", "text/css"), ("/brand/favicon.svg", "image/svg+xml"),
                            ("/brand/favicon.png", "image/png"), ("/brand/fonts/anton.woff2", "font/woff2"),
                            ("/brand/fonts/jetbrains-mono.woff2", "font/woff2")):
            r = await client.get(path)
            assert r.status == 200, path
            assert r.headers["Content-Type"].startswith(ctype), path
            assert len(await r.read()) > 100, path
        for path in ("/brand/", "/brand/README.md", "/brand/fonts/OFL-Anton.txt", "/brand/../smpgate/app.py",
                     "/brand/%2e%2e/smpgate/app.py", "/brand/fonts/../../gateway/Dockerfile"):
            r = await client.get(path)
            assert r.status == 404, path
    run(tmp_path, fn)


def test_css_only_references_self_hosted_fonts():
    from pathlib import Path
    css = (Path(__file__).resolve().parents[2] / "brand" / "gate.css").read_text()
    urls = re.findall(r'url\("?([^")]+)"?\)', css)
    assert urls and all(u.startswith("/brand/") for u in urls), urls


def test_discord_server_name_comes_from_config(tmp_path):
    """The Discord server is a friend's server with its own name (GUILD_NAME), never 'smp.cuzzilla.fun'."""
    from smpgate.app import guild_label
    from test_e2e import make_cfg
    cfg = make_cfg(tmp_path, 1)
    assert guild_label(cfg) == "the Discord server"
    cfg.guild_name = "Some <Server>"
    assert guild_label(cfg) == "the <b>Some &lt;Server&gt;</b> Discord server"

    async def fn(client, *_):
        t = await (await client.get("/")).text()
        assert "smp.cuzzilla.fun</b> server" not in t and "the Discord server" in t
    run(tmp_path, fn)



def test_browser_check_script_is_served_and_detects_wasm_gc():
    from smpgate.app import BRAND_FILES, _brand_dir
    assert BRAND_FILES["check.js"] == "text/javascript"
    js = (_brand_dir() / "check.js").read_text()
    assert "WebAssembly.validate" in js and "0, 97, 115, 109" in js and "innerHTML" not in js
