"""The Browse screen's skins (docs/BROWSE-PLAN.md). Routes, all for members only (browse.py):

GET  /browse/skins/list?tab=famous|friends|ours&q=&page=   a page of cards
GET  /browse/skins/find?name=                              the skin of any Minecraft account, by its name (Mojang)
GET  /browse/skins/file/<id>.png                           a card's skin, always our own re-encoded PNG
GET  /browse/skins/copy, POST {"copy": bool}               may friends copy the skin I wear?

Famous: PNGs + index.json in <db dir>/browse/famous (other people's art, so not in the public repo; no folder, no cards). Ours: drawn by us,
smpgate/collection. Friends: what they wear here. The wearer's switch is read from the DB for every list and every file, so off is off at once;
it takes the skin out of the browser, it can't take back the picture every client needs to draw that player.
"""
from __future__ import annotations

import base64
import binascii
import json
import logging
import re
from pathlib import Path

from aiohttp import web

from . import browse, skins

log = logging.getLogger("smpgate.browse")

NAME = re.compile(r"[A-Za-z0-9_]{1,16}")
UUID = re.compile(r"[0-9a-f]{32}")
TEXTURE = re.compile(r"https?://textures\.minecraft\.net/texture/([0-9a-f]{32,64})")
FILE_ID = re.compile(r"[a-z0-9_]{1,40}")
HOUR = 3600
NAME_AGE, NOBODY_AGE, PROFILE_AGE, TEXTURE_AGE = HOUR, 600, HOUR, 30 * 24 * HOUR
COLLECTION = Path(__file__).parent / "collection"
MOJANG = ("api.mojang.com", "sessionserver.mojang.com", "textures.minecraft.net")


def card(cid: str, title: str, line: str, model: str, **more) -> dict:
    return {"id": cid, "title": browse.text(title, 40), "line": browse.text(line, 60), "second": "", "by": "", "tags": [], "badge": "",
            "pic": False, "model": "slim" if model == "slim" else "classic", "take": True, **more}


# ---------------------------------------------------------------- the two folders
def shelf(folder: Path) -> list[dict]:
    """A folder's index.json: [{"id", "name", "model", "line", "tags"}], those whose PNG is there. Read for every list: it is small, and a
    new file shows without a restart."""
    try:
        entries = json.loads((folder / "index.json").read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return []
    return [e for e in entries if isinstance(e, dict) and FILE_ID.fullmatch(str(e.get("id", ""))) and (folder / f"{e['id']}.png").is_file()]


def shelf_cards(prefix: str, folder: Path) -> list[dict]:
    return [card(f"{prefix}-{e['id']}", e.get("name", e["id"]), e.get("line", ""), e.get("model", ""),
                 tags=[browse.text(t, 16) for t in e.get("tags", [])][:4]) for e in shelf(folder)]


def famous_dir(app) -> Path:
    return browse.folder(app) / "famous"


def friends(app, me) -> list[dict]:
    out = []
    for discord_id, name, model, _, copy in app["db"].worn_skins():
        mine = discord_id == me.discord_id
        if copy or mine:
            out.append(card(f"p-{skins.uuid_hex(name)}", name, "" if copy else "only you see this", model,
                            badge="you" if mine else "", take=bool(copy)))
    return out


def matches(c: dict, q: str) -> bool:
    hay = " ".join([c["title"], c["line"], *c["tags"]]).lower()
    return all(w in hay for w in q.lower().split())


@browse.handler
async def listing(request: web.Request, player) -> web.Response:
    browse.often(request.app, player, "asks")
    tab, q, page = request.query.get("tab", ""), browse.query_of(request), browse.page_of(request)
    if tab == "famous":
        cards = shelf_cards("f", famous_dir(request.app))
    elif tab == "ours":
        cards = shelf_cards("o", COLLECTION)
    elif tab == "friends":
        cards = friends(request.app, player)
    else:
        raise browse.bad("There is no such tab.")
    return browse.answer(browse.cut([c for c in cards if matches(c, q)], page))


# ---------------------------------------------------------------- by name: Mojang
def _json(raw: bytes | None):
    try:
        return json.loads(raw) if raw else None
    except ValueError:
        return None


async def account(app, player, name: str) -> tuple[str, str] | None:
    """(uuid, the name as it is written) of a Minecraft account, None = nobody has that name."""
    src: browse.Source = app["browse_mojang"]
    cache, key = src.cache(app), "name:" + name.lower()
    if cache.get("nobody:" + name.lower(), NOBODY_AGE) is not None:
        return None
    raw = cache.get(key, NAME_AGE)
    fresh = raw is None
    if fresh:
        raw = await src.get(app, player, f"https://api.mojang.com/users/profiles/minecraft/{name}", 4096)
        if raw is None:
            cache.put("nobody:" + name.lower(), b"-")
            return None
    d = _json(raw)
    if not isinstance(d, dict) or not UUID.fullmatch(str(d.get("id", ""))) or not NAME.fullmatch(str(d.get("name", ""))):
        raise src.down()
    if fresh:
        cache.put(key, raw)
    return d["id"], d["name"]


def read_profile(raw: bytes) -> tuple[str, str] | None:
    """(texture hash, model) from a session server profile; None = the account has the default skin. ValueError = not a profile."""
    d = _json(raw)
    try:
        value = next(p["value"] for p in d["properties"] if p["name"] == "textures")
        skin = json.loads(base64.b64decode(value, validate=True)).get("textures", {}).get("SKIN")
        if skin is None:
            return None
        found = TEXTURE.fullmatch(skin["url"])                      # only the hash is used: the address is always built by us
        if not found:
            raise ValueError("not a texture address")
        return found[1], "slim" if (skin.get("metadata") or {}).get("model") == "slim" else "classic"
    except (KeyError, TypeError, AttributeError, StopIteration, binascii.Error) as e:
        raise ValueError(f"not a profile: {e!r}") from None


async def worn_by(app, player, uuid: str) -> tuple[str, str] | None:
    src: browse.Source = app["browse_mojang"]
    cache, key = src.cache(app), "profile:" + uuid
    raw = cache.get(key, PROFILE_AGE)
    fresh = raw is None
    if fresh:
        raw = await src.get(app, player, f"https://sessionserver.mojang.com/session/minecraft/profile/{uuid}", 16384)
        if raw is None:
            raise browse.gone("That account is gone.")
    try:
        got = read_profile(raw)
    except ValueError:
        raise src.down() from None
    if fresh:
        cache.put(key, raw)
    return got


async def texture(app, player, digest: str) -> bytes:
    src: browse.Source = app["browse_mojang"]
    cache, key = src.cache(app), "skin:" + digest
    png = cache.get(key, TEXTURE_AGE)
    if png is None:
        raw = await src.get(app, player, f"https://textures.minecraft.net/texture/{digest}", skins.MAX_BYTES)
        if raw is None:
            raise browse.gone("That skin is gone.")
        png, problem = await browse.run(app, skins.clean_png, raw)
        if problem:
            raise browse.bad("That skin can't be read: " + problem)
        cache.put(key, png)
    return png


@browse.handler
async def find(request: web.Request, player) -> web.Response:
    browse.often(request.app, player, "asks")
    name = request.query.get("name", "").strip()
    if not NAME.fullmatch(name):
        raise browse.bad("Minecraft names have up to 16 letters, numbers and _.")
    nothing = {"cards": [], "next": None}
    found = await account(request.app, player, name)
    if found is None:
        return browse.answer({**nothing, "note": f"Nobody is called {name}."})
    uuid, name = found
    skin = await worn_by(request.app, player, uuid)
    if skin is None:
        return browse.answer({**nothing, "note": f"{name} wears a default skin."})
    return browse.answer({"cards": [card(f"n-{uuid}", name, "by Minecraft name", skin[1])], "next": None, "note": ""})


# ---------------------------------------------------------------- the file of a card
@browse.handler
async def file(request: web.Request, player) -> web.StreamResponse:
    app, cid = request.app, request.match_info["id"]
    browse.often(app, player, "files")
    kind, _, rest = cid.partition("-")
    keep = "private, max-age=3600"
    if kind == "n" and UUID.fullmatch(rest):
        skin = await worn_by(app, player, rest)
        if skin is None:
            raise browse.gone()
        png = await texture(app, player, skin[0])
    elif kind == "p" and UUID.fullmatch(rest):
        row = next((r for r in app["db"].worn_skins() if skins.uuid_hex(r[1]) == rest), None)
        if row is None or not (row[4] or row[0] == player.discord_id):
            raise browse.gone()                                     # the same answer as for somebody without a skin
        try:
            png = (skins.skin_dir(app) / f"{row[0]}.png").read_bytes()
        except OSError:
            raise browse.gone() from None
        keep = "no-store"                                           # the wearer may switch it off any moment
    elif kind in ("f", "o") and FILE_ID.fullmatch(rest):
        path = (famous_dir(app) if kind == "f" else COLLECTION) / f"{rest}.png"
        try:
            png, problem = skins.clean_png(path.read_bytes())
        except OSError:
            raise browse.gone() from None
        if problem:
            log.warning("browse: %s: %s", path.name, problem)
            raise browse.gone()
    else:
        raise browse.gone()
    return web.Response(body=png, headers={"Content-Type": "image/png", "Cache-Control": keep, "X-Content-Type-Options": "nosniff"})


# ---------------------------------------------------------------- the wearer's switch
@browse.handler
async def copy_get(request: web.Request, player) -> web.Response:
    return browse.answer({"copy": request.app["db"].skin_copy(player.discord_id)})


@browse.handler
async def copy_set(request: web.Request, player) -> web.Response:
    browse.often(request.app, player, "asks")
    try:
        want = (await request.json())["copy"]
    except (ValueError, KeyError, TypeError):
        want = None
    if not isinstance(want, bool):
        raise browse.bad("yes or no?")
    request.app["db"].set_skin_copy(player.discord_id, want)
    return browse.answer({"copy": want})


def setup(app: web.Application) -> None:
    # about 200 lookups in 2 minutes are allowed per address (plan): everybody together stays at half of that
    app["browse_mojang"] = browse.Source("Mojang", MOJANG, 100, 120)
    app.router.add_get("/browse/skins/list", listing)
    app.router.add_get("/browse/skins/find", find)
    app.router.add_get(r"/browse/skins/file/{id:[a-z0-9_-]{1,64}}.png", file)
    app.router.add_get("/browse/skins/copy", copy_get)
    app.router.add_post("/browse/skins/copy", copy_set)
