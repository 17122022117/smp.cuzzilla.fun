"""The Browse screen's schematics (docs/BROWSE-PLAN.md). Routes, all for members only (browse.py):

GET  /browse/schem/list?tab=minemev|friends&q=&sort=popular|newest&page=   a page of cards
GET  /browse/schem/card/<id>                      everything about one: description, size, warnings, may it be added
GET  /browse/schem/pic/<id>/<n>.png[?s=1]         its post's picture, 640x360 (s=1: 320x180, for a card)
GET  /browse/schem/file/<id>.nbt                  the blocks, for the 3D preview and the materials: always our own encoding
POST /browse/schem/add/<id>                       a copy into my own schematics (schematics.py: same number, same hourly allowance)
POST /browse/schem/share/<my id> {"share": bool}  my own schematic, for the others to see or not

MineMev (minemev.com): its developers page says its API "is public and free to use" (read 2026-12-30). Only posts made there, none of the
other sites it lists; author and link are always shown; what we keep is a short cache for members, never a public copy. m-<uuid> is a post,
m-<uuid>-<number> one of its files when it has several.

Friends' builds are private until their owner shares them, and only who added a file can share it (a copy from here says where it is "from").
Shared = a row in the DB, looked up for every list, card and file, never cached: unshared is gone at once, and an unshared one answers exactly
like one that never was.
"""
from __future__ import annotations

import asyncio
import json
import logging
import os
import re
import time
from urllib.parse import quote, urlencode, urlsplit

from aiohttp import web

from . import browse, browse_work, schematics, uploads

log = logging.getLogger("smpgate.browse")

API = "https://www.minemev.com/api/v2"
POST = re.compile(r"m-([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})(?:-([0-9]{1,9}))?")
SHARE = re.compile(r"b-([0-9a-f]{16})")
LIST_AGE, POST_AGE, FILE_AGE = 15 * 60, 3600, 24 * 3600
MOST_JSON, MOST_PICTURE, MOST_PICS = 2 * 1024 * 1024, 4 * 1024 * 1024, 4
SORTS = {"popular", "newest"}
LOOKS = {"decorations", "buildings", "statues", "flowers"}           # tags of builds made to be looked at: any version will do
GAME = os.environ.get("SMP_VERSION", "26.3")


def not_here() -> browse.Refused:
    return browse.gone("That schematic isn't here any more.")


# ---------------------------------------------------------------- versions
def family(version: str) -> tuple[int, int] | None:
    """"1.20.4" -> (1, 20), "26.3" -> (26, 3), "26.x" -> (26, -1), anything else None."""
    m = re.fullmatch(r"(\d{1,3})\.(\d{1,3}|x)(?:\.(?:\d{1,3}|x))?", version.strip()) if isinstance(version, str) else None
    return (int(m[1]), -1 if m[2] == "x" else int(m[2])) if m else None


def span(versions) -> str:
    """["1.19.4", "1.20", "1.17"] -> "1.17 - 1.20"."""
    known = sorted({f for f in map(family, versions if isinstance(versions, list) else ()) if f})
    say = lambda f: f"{f[0]}.{'x' if f[1] < 0 else f[1]}"
    return "" if not known else say(known[0]) if len(known) == 1 else f"{say(known[0])} - {say(known[-1])}"


def version_warning(versions, tags) -> str:
    """What to say about a contraption that wasn't made for our version; "" when it was, or when it's only there to look nice."""
    if tags and all(t in LOOKS for t in tags):
        return ""
    known, ours = {f for f in map(family, versions if isinstance(versions, list) else ()) if f}, family(GAME)
    if not known:
        return f"Its author doesn't say which version it is for. Farms and redstone may not work in {GAME}: try it small first."
    if ours is None or ours in known or (ours[0], -1) in known:
        return ""
    return f"Made for {span(versions)}, we play {GAME}. Farms and redstone from another version may not work: try it small first."


# ---------------------------------------------------------------- MineMev
def words(tag) -> str:
    return browse.text(str(tag).replace("-", " ").replace("_", " "), 16)


def pictures_of(post: dict) -> list[str]:
    urls = post.get("images") if isinstance(post.get("images"), list) else []
    return [u for u in urls if isinstance(u, str) and len(u) < 500 and browse.allowed(u, frozenset({"cdn.minemev.com"}))][:MOST_PICS]


def tags_of(post: dict) -> list[str]:
    return [t for t in post.get("tags", []) if isinstance(t, str)] if isinstance(post.get("tags"), list) else []


def post_card(post: dict) -> dict | None:
    """One post of their answer as our card; None = not one we show."""
    if not isinstance(post, dict):
        return None
    cid = f"m-{post.get('uuid')}"
    if not POST.fullmatch(cid) or post.get("vendor", "minemev") != "minemev":
        return None
    by = browse.text(post.get("User"), 40)
    made = span(post.get("versions"))
    return {"id": cid, "title": browse.text(post.get("post_name"), 40) or "Schematic", "line": f"by {by}" if by else "",
            "second": f"for {made}" if made else "", "by": by, "tags": [w for w in map(words, tags_of(post)) if w][:4], "badge": "",
            "pic": bool(pictures_of(post)), "size": None, "blocks": None, "warn": "", "top": []}


def file_url(url) -> str | None:
    """The address of a file as they give it, if it is where their files are."""
    if not isinstance(url, str) or len(url) > 500:
        return None
    u = urlsplit(url)
    if u.scheme != "https" or u.netloc != "www.minemev.com" or not u.path.startswith("/api/minemev/download/") or ".." in u.path:
        return None
    return f"https://{u.netloc}{quote(u.path, safe='/%')}"


TOO_BIG = (f"it's too big for the building guide (at most {schematics.MAX_SIDE} blocks on a side, and as much room as "
           "128 x 128 x 128 in all)")
NOT_ONE = "its file isn't one the building guide can read"


def plainly(problem: str) -> str:
    """The parser's reason (written for somebody uploading their own file) for somebody who only looks at a card."""
    if problem.startswith("too many regions"):
        return "it has too many separate parts for the building guide"
    if problem.startswith(("a region is bigger", "too big", "a region is too far")) or "too large once unpacked" in problem:
        return TOO_BIG
    if problem.startswith("only vanilla"):
        return "it uses blocks from a mod"
    return "it's empty" if problem.endswith("is empty") else NOT_ONE


def files_of(raw) -> list[dict]:
    """The .litematic files of a post: [{"n", "name", "url", "bytes"}]."""
    out = []
    for f in raw if isinstance(raw, list) else ():
        if not isinstance(f, dict) or f.get("file_type") != "litematic" or type(f.get("id")) is not int or not 0 <= f["id"] < 10 ** 9:
            continue
        url = file_url(f.get("file"))
        if url:
            name = browse.text(re.sub(r"\.litematic$", "", str(f.get("default_file_name") or ""), flags=re.I), 40)
            out.append({"n": f["id"], "name": name or f"file {len(out) + 1}", "url": url,
                        "bytes": f["file_size"] if type(f.get("file_size")) is int else 0})
    return out[:20]


class MineMev:
    def __init__(self) -> None:
        self.api = browse.Source("MineMev", ("www.minemev.com", "cdn.minemev.com"), 60, per_player="builds")
        self.pics = browse.Source("MineMev pictures", ("cdn.minemev.com",), 120, cache_mb=96, per_player="pictures")

    async def json(self, app, player, path: str, age: float):
        """Their answer to a question, from the cache while it is fresh. None: they say there is no such thing."""
        cache, url = self.api.cache(app), API + path
        raw = cache.get(url, age)
        fresh = raw is None
        if fresh:
            raw = await self.api.get(app, player, url, MOST_JSON)
            if raw is None:
                return None
        try:
            data = json.loads(raw)
        except (ValueError, RecursionError):
            raise self.api.down() from None
        if fresh:
            cache.put(url, raw)
        return data

    async def list(self, app, player, q: str, sort: str, page: int) -> dict:
        d = await self.json(app, player, "/search/minemev/?" + urlencode({"search": q, "sort": sort, "page": page + 1, "pagesize": browse.PAGE}),
                            LIST_AGE)
        if d is None:                                               # a page after the last one
            return {"cards": [], "next": None, "note": ""}
        if not isinstance(d, dict) or not isinstance(d.get("posts"), list):
            raise self.api.down()
        app["browse_seen"].note(d["posts"][:browse.PAGE])
        cards = [c for c in map(post_card, d["posts"][:browse.PAGE]) if c]
        pages = d.get("total_pages")
        return {"cards": cards, "next": page + 1 if type(pages) is int and page + 1 < min(pages, 1000) else None, "note": ""}

    async def post(self, app, player, uuid: str) -> tuple[dict, list[dict]]:
        post, files = await asyncio.gather(*(self.json(app, player, f"/{what}/minemev/{uuid}/", POST_AGE) for what in ("details", "files")))
        if not isinstance(post, dict) or post.get("uuid") != uuid:
            raise not_here()
        return post, files_of(files)

    async def build(self, app, player, uuid: str, title: str, file: dict) -> tuple[dict | None, bytes, str]:
        """One file as (what it is, our own encoding, "") or (None, b"", why not). The answer is kept, a refusal too."""
        if file["bytes"] > schematics.MAX_UPLOAD:
            return None, b"", f"the file is larger than {schematics.MAX_UPLOAD // (1024 * 1024)} MB"
        cache, key = self.api.cache(app), f"build|{uuid}|{file['n']}|{file['url']}|{title}"
        kept = cache.get(key, FILE_AGE)
        if kept is None:
            try:
                raw = await self.api.get(app, player, file["url"], schematics.MAX_UPLOAD)
                if raw is None:
                    raise not_here()
                if raw[:2] == b"PK":                                # some call a zip a litematic
                    info, data, problem = None, b"", "it's a zip with several files. Get it from its page, unpack it, then use Add file"
                else:
                    info, data, problem = await work(app, browse_work.schematic, raw, title)
                    problem = problem and plainly(problem)
            except browse.Refused as e:
                if e.code != "large":
                    raise
                info, data, problem = None, b"", f"the file is larger than {schematics.MAX_UPLOAD // (1024 * 1024)} MB"
            cache.put(key, json.dumps({"info": info, "problem": problem}).encode() + b"\n" + data)
            return info, data, problem
        head, _, data = kept.partition(b"\n")
        d = json.loads(head)
        return d["info"], data, d["problem"]

    async def picture(self, app, player, uuid: str, n: int, small: bool) -> bytes:
        cache = self.pics.cache(app)
        keys = [f"{uuid}|{n}|{s}" for s in ("card", "full")]
        kept = cache.get(keys[not small], FILE_AGE)
        if kept is None:
            urls = pictures_of(await self._listed(app, player, uuid) or {})
            if n >= len(urls):
                raise not_here()
            try:
                raw = await self.pics.get(app, player, urls[n], MOST_PICTURE)
            except browse.Refused as e:
                if e.code != "large":
                    raise
                raw = None
            both = await work(app, browse_work.pictures, raw) if raw else None
            both = both or (b"", b"")                               # remembered too: no use asking again today
            for k, data in zip(keys, both):
                cache.put(k, data)
            kept = both[not small]
        if not kept:
            raise browse.gone("There is no picture of it.")
        return kept

    async def _listed(self, app, player, uuid: str):
        """The post, for its pictures' addresses: from a list somebody just looked at when there is one (24 cards, no 24 questions)."""
        return app["browse_seen"].get(uuid) or await self.json(app, player, f"/details/minemev/{uuid}/", POST_AGE)


async def work(app, fn, *args):
    try:
        return await app["browse_worker"].run(fn, *args)
    except browse_work.Overloaded as e:
        log.warning("browse: %s: %s", fn.__name__, e)
        raise browse.Refused(503, "slow", "The server is busy with other previews. Try again in a moment.", 10) from e


# ---------------------------------------------------------------- friends
def shared_build(app, share_id: str) -> tuple[dict, dict]:
    """(the share, the file's own notes) or "gone": the DB and the file are asked every time."""
    row = app["db"].shared_schematic(share_id)
    meta = own_meta(app, row["discord_id"], row["sid"]) if row else None
    if meta is None:
        raise not_here()
    return row, meta


def own_meta(app, discord_id: str, sid: str) -> dict | None:
    if not schematics.has_dir(discord_id) or not schematics.SCHEM_ID.fullmatch(sid):
        return None
    d = schematics.player_dir(app, discord_id)
    try:
        meta = json.loads((d / f"{sid}.json").read_text())
    except (OSError, ValueError):
        return None
    return meta if (d / f"{sid}.nbt").is_file() else None


def friend_card(row: dict, meta: dict, me) -> dict:
    size = meta["size"]
    return {"id": f"b-{row['id']}", "title": browse.text(meta["name"], 40), "line": f"by {row['mc_name']}",
            "second": "{}x{}x{}, {:,} blocks".format(*size, meta["blocks"]), "by": row["mc_name"], "tags": [],
            "badge": "yours" if row["discord_id"] == me.discord_id else "", "pic": False, "size": size, "blocks": meta["blocks"], "warn": "",
            "top": json.loads(row["top"])}


def friends(app, me, q: str) -> list[dict]:
    out = []
    for row in app["db"].shared_schematics():
        meta = own_meta(app, row["discord_id"], row["sid"])
        if meta is not None:
            card = friend_card(row, meta, me)
            hay = f"{card['title']} {card['by']}".lower()
            if all(w in hay for w in q.lower().split()):
                out.append(card)
    return out


# ---------------------------------------------------------------- one of either kind
async def find(app, player, cid: str) -> dict:
    """{"card", "info" (None: can't be read), "data": our encoding, "problem", "post", "files", "link"} for an id, or "gone"."""
    m = SHARE.fullmatch(cid)
    if m:
        row, meta = shared_build(app, m[1])
        path = schematics.player_dir(app, row["discord_id"]) / f"{row['sid']}.nbt"
        try:
            data = path.read_bytes()
        except OSError:
            raise not_here() from None
        info = {k: meta[k] for k in ("name", "size", "blocks", "regions", "data_version") if k in meta}
        return {"card": friend_card(row, meta, player), "info": info, "data": data, "problem": "", "post": None, "files": [], "link": "",
                "mine": row["discord_id"] == player.discord_id, "sid": row["sid"] if row["discord_id"] == player.discord_id else ""}
    m = POST.fullmatch(cid)
    if not m:
        raise not_here()
    site: MineMev = app["browse_minemev"]
    post, files = await site.post(app, player, m[1])
    card = post_card({**post, "vendor": "minemev"})
    if card is None:
        raise not_here()
    at = next((i for i, f in enumerate(files) if m[2] and f["n"] == int(m[2])), None if m[2] else 0)
    if at is None:
        raise not_here()
    info, data, problem = None, b"", "it has no .litematic file, and the building guide reads no other kind"
    if files:
        title = card["title"] if len(files) == 1 else browse.text(f"{card['title'][:24]} {files[at]['name']}", 40)
        info, data, problem = await site.build(app, player, m[1], title, files[at])
    card.update(id=cid, size=info and info["size"], blocks=info and info["blocks"], top=info["top"] if info else [])
    return {"card": card, "info": info, "data": data, "problem": problem, "post": post, "files": files, "mine": False,
            "link": f"https://www.minemev.com/p/minemev/{m[1]}/", "uuid": m[1]}


def my_copy(app, player, cid: str) -> str:
    """The id of the schematic in my own list that this one became, or ""."""
    return next((m["id"] for m in schematics.listing(app, player.discord_id) if m.get("from") == cid), "")


@browse.handler
async def listing(request: web.Request, player) -> web.Response:
    app = request.app
    browse.often(app, player, "asks")
    tab, q, page = request.query.get("tab", ""), browse.query_of(request), browse.page_of(request)
    sort = request.query.get("sort", "popular")
    if sort not in SORTS:
        raise browse.bad("It can't be sorted like that.")
    if tab == "friends":
        return browse.answer(browse.cut(friends(app, player, q), page))
    if tab != "minemev":
        raise browse.bad("There is no such tab.")
    return browse.answer(await app["browse_minemev"].list(app, player, q, sort, page))


@browse.handler
async def card(request: web.Request, player) -> web.Response:
    app, cid = request.app, request.match_info["id"]
    browse.often(app, player, "asks")
    b = await find(app, player, cid)
    post, warnings, have = b["post"], [], b.get("sid") or my_copy(app, player, cid)
    if b["problem"]:
        warnings.append({"level": "stop", "text": f"This one can't be added: {b['problem']}."})
    elif post is not None:
        w = version_warning(post.get("versions"), tags_of(post))
        if w:
            warnings.append({"level": "note", "text": w})
    lines = str(post.get("description") or "").splitlines() if post else []
    description = "\n".join(t for t in (browse.text(line, 400) for line in lines[:60]) if t)[:1200]
    return browse.answer({
        **b["card"], "description": description, "version": span(post.get("versions")) if post else "", "link": b["link"],
        "pics": len(pictures_of(post)) if post else 0, "warnings": warnings, "can_add": b["info"] is not None and not b["mine"],
        "taken": bool(have) and not b["mine"], "mine": b["mine"], "my_id": have,
        "files": [{"id": f"m-{b['uuid']}-{f['n']}", "name": f["name"]} for f in b["files"]] if len(b["files"]) > 1 else []})


@browse.handler
async def file(request: web.Request, player) -> web.Response:
    browse.often(request.app, player, "files")
    b = await find(request.app, player, request.match_info["id"])
    if b["info"] is None:
        raise not_here()
    return web.Response(body=b["data"], headers={"Content-Type": "application/octet-stream", "X-Content-Type-Options": "nosniff",
                                                 "Cache-Control": "no-store"})


@browse.handler
async def picture(request: web.Request, player) -> web.Response:
    browse.often(request.app, player, "files")
    m = POST.fullmatch(request.match_info["id"])
    if not m:
        raise not_here()
    data = await request.app["browse_minemev"].picture(request.app, player, m[1], int(request.match_info["n"]), request.query.get("s") == "1")
    return web.Response(body=data, headers={"Content-Type": "image/png", "X-Content-Type-Options": "nosniff",
                                            "Cache-Control": "private, max-age=3600"})


@browse.handler
async def add(request: web.Request, player) -> web.Response:
    app, cid = request.app, request.match_info["id"]
    browse.often(app, player, "asks")
    slots: uploads.Slots = app["schematic_slots"]
    try:
        with slots.hold(player.discord_id):                         # two quick presses are one copy
            now = int(time.time())
            have = my_copy(app, player, cid)
            if have:
                return browse.answer({"ok": True, "id": have, "had": True})
            schematics.room(app, player, slots, now)
            b = await find(app, player, cid)
            if b["mine"]:
                raise browse.bad("That one is yours: it's in your list already.")
            if b["info"] is None:
                raise browse.bad(f"This one can't be added: {b['problem']}.")
            info = {k: v for k, v in b["info"].items() if k != "top"}
            sid = schematics.put(app, player.discord_id, {**info, "from": cid, "by": b["card"]["by"], "link": b["link"]}, b["data"], now)
    except uploads.Busy:
        raise browse.Refused(429, "slow", "One at a time: wait for the last one to finish.", 3) from None
    except schematics.Refused as e:
        text = str(e)
        raise browse.Refused(e.status, {409: "full", 429: "slow"}.get(e.status, "bad"), text[:1].upper() + text[1:] + ".") from None
    log.info("browse: %s added a schematic (%s)", player.mc_name, "MineMev" if b["post"] else "a friend's")
    return browse.answer({"ok": True, "id": sid, "had": False})


@browse.handler
async def share(request: web.Request, player) -> web.Response:
    app, sid = request.app, request.match_info["id"]
    browse.often(app, player, "asks")
    try:
        want = (await request.json()).get("share") if (request.content_length or 0) < 200 else None
    except (ValueError, AttributeError):
        want = None
    if type(want) is not bool:
        raise browse.bad("Share it or not?")
    meta = own_meta(app, player.discord_id, sid)
    if meta is None:
        raise not_here()
    wish = app["browse_wish"]
    if not want:                                                    # nothing that could fail or wait comes before this
        wish.pop((player.discord_id, sid), None)                    # (also stops a "share" that is still being counted)
        app["db"].unshare_schematic(player.discord_id, sid)
        return browse.answer({"ok": True, "share": False})
    if "from" in meta:
        raise browse.Refused(403, "bad", f"Only the one who added it can share it. This one is by {meta.get('by') or 'somebody else'}.")
    path = schematics.player_dir(app, player.discord_id) / f"{sid}.nbt"
    mark = wish[(player.discord_id, sid)] = object()
    top = await work(app, browse_work.top_of, path.read_bytes())
    if own_meta(app, player.discord_id, sid) is None:               # deleted while we counted
        raise not_here()
    if wish.get((player.discord_id, sid)) is not mark:              # taken back (or asked again) while we counted: the later one decides
        return browse.answer({"ok": True, "share": sid in app["db"].own_shares(player.discord_id)})
    del wish[(player.discord_id, sid)]
    app["db"].share_schematic(player.discord_id, sid, json.dumps(top))
    return browse.answer({"ok": True, "share": True})


class Seen(dict):
    """The pictures' addresses of the posts in the last lists: enough for a few people browsing."""

    def note(self, posts) -> None:
        for p in posts:
            if isinstance(p, dict) and isinstance(p.get("uuid"), str):
                self.pop(p["uuid"], None)
                self[p["uuid"]] = {"images": pictures_of(p)}
        while len(self) > 1000:
            del self[next(iter(self))]


def setup(app: web.Application) -> None:
    # per player and minute. Opening a build the first time asks MineMev three times (its words, its files, the file), later looks none
    app["browse"]["windows"]["pictures"], app["browse"]["windows"]["builds"] = browse.Window(72, 60), browse.Window(36, 60)
    app["browse_minemev"], app["browse_seen"], app["browse_worker"] = MineMev(), Seen(), browse_work.Worker()
    app["browse_wish"] = {}

    async def cleanup(_app) -> None:
        app["browse_worker"].stop()
    app.on_cleanup.append(cleanup)
    r = app.router
    r.add_get("/browse/schem/list", listing)
    r.add_get("/browse/schem/card/{id:[a-z0-9-]{1,64}}", card)
    r.add_get("/browse/schem/pic/{id:[a-z0-9-]{1,64}}/{n:[0-9]}.png", picture)
    r.add_get("/browse/schem/file/{id:[a-z0-9-]{1,64}}.nbt", file)
    r.add_post("/browse/schem/add/{id:[a-z0-9-]{1,64}}", add)
    r.add_post("/browse/schem/share/{id:[0-9a-f]{16}}", share)
