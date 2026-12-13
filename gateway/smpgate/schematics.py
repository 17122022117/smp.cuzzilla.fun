"""Schematics (owner 2026-12-10, mod-style pack: a Litematica-style building guide). Members upload .litematic files
here; the game client (overlay SmpSchematics) lists them and shows one as a see-through guide in the world plus its
material list. Allowed by the owner: the ghost overlay, layers and the material list. Not: Easy Place, a printer,
saving from the world or pasting; so nothing here ever reaches the game server.

GET  /schematics                  your schematics (name, size, blocks, date, delete) + the upload form
POST /schematics/upload           (form, same origin, multipart "file") -> back to /schematics
GET  /schematics/mine.json        [{id, name, size: [x, y, z], blocks, regions, created}] for the client
GET  /schematics/file/<id>.nbt    the stored schematic (gzip NBT), yours only
POST /schematics/<id>/delete      (form, same origin) yours only

Per player: files live in <db dir>/schematics/<discord id>/<id>.nbt + <id>.json; a forgotten player's folder goes
with the forget (cli). What's stored is never the upload: it is parsed (strictly, with size caps), checked (Litematica layout,
vanilla block names only, every packed index inside its palette) and written back as our own minimal NBT (regions,
palettes, packed states, a name): no tile entities, entities or anything else the upload carried.
"""
from __future__ import annotations

import array
import asyncio
import html
import json
import logging
import re
import secrets
import shutil
import time
from pathlib import Path
from urllib.parse import quote

from aiohttp import web

from . import nbt, sessions, uploads

log = logging.getLogger("smpgate.schematics")

MAX_UPLOAD = 4 * 1024 * 1024
MAX_INFLATED = 32 * 1024 * 1024
MAX_REGIONS = 4
MAX_SIDE = 256
MAX_VOLUME = 2_097_152            # all regions together (128³): decoding stays well under a second
MAX_PALETTE = 4096               # different block states in one region (review GW-15: 1.5M fit in 32 MB)
MAX_POS = 1 << 20                 # |region Position|: Litematica's are relative to the origin (small)
SKIP = frozenset({"TileEntities", "Entities", "PendingBlockTicks", "PendingFluidTicks", "PreviewImageData"})  # never kept
PER_PLAYER = 50
PER_HOUR = 20
ATTEMPTS_PER_HOUR = 30            # refused files count too (uploads.Slots)
NAME_MAX = 40
SCHEM_ID = re.compile(r"^[0-9a-f]{16}$")
IDENT = re.compile(r"^[a-z0-9_]{1,64}$")
VALUE = re.compile(r"^[a-z0-9_]{1,64}$")
AIR = {"minecraft:air", "minecraft:cave_air", "minecraft:void_air"}


# ---------------------------------------------------------------- packed states (Litematica's LitematicaBitArray)
def bits_for(palette_len: int) -> int:
    return max(2, (palette_len - 1).bit_length())


def unpack(longs: list[int], bits: int, count: int):
    """Values packed back to back across 64-bit words (a value may span two words), lowest bits first."""
    mask = (1 << bits) - 1
    words = [w & 0xFFFFFFFFFFFFFFFF for w in longs]
    for i in range(count):
        start = i * bits
        w, off = start >> 6, start & 63
        v = words[w] >> off
        if off + bits > 64:
            v |= words[w + 1] << (64 - off)
        yield v & mask


def pack(values: list[int], bits: int) -> list[int]:
    n = (len(values) * bits + 63) // 64
    words = [0] * n
    for i, v in enumerate(values):
        start = i * bits
        w, off = start >> 6, start & 63
        words[w] |= (v << off) & 0xFFFFFFFFFFFFFFFF
        if off + bits > 64:
            words[w + 1] |= v >> (64 - off)
    return [w - (1 << 64) if w >= 1 << 63 else w for w in words]


# ---------------------------------------------------------------- parse + check + re-encode
def clean_name(raw: str) -> str:
    s = re.sub(r"\.(litematic|nbt|schem)$", "", raw or "", flags=re.I)
    s = re.sub(r"[^\w .,'()+-]", " ", s, flags=re.UNICODE)
    s = re.sub(r"\s+", " ", s).strip()
    return s[:NAME_MAX] or "schematic"


def _xyz(c) -> tuple[int, int, int]:
    if not isinstance(c, dict) or not all(isinstance(c.get(k), int) for k in "xyz"):
        raise nbt.NbtError("bad x/y/z")
    return c["x"], c["y"], c["z"]


def parse(data: bytes, filename: str = "") -> tuple[dict | None, str | None]:
    """Upload bytes -> ({name, data_version, regions: [{name, pos, size, palette, states, blocks}], blocks}, None)
    or (None, problem)."""
    if len(data) > MAX_UPLOAD:
        return None, f"too large (max {MAX_UPLOAD // (1024 * 1024)} MB)"
    if data[:2] != b"\x1f\x8b":
        return None, "not a .litematic file (expected gzip NBT)"
    try:
        _, root = nbt.read(nbt.inflate(data, MAX_INFLATED), SKIP)
        regions = root.get("Regions")
        if not isinstance(regions, dict) or not regions or not isinstance(root.get("Version"), int):
            return None, "not a Litematica schematic (no Regions)"
        if len(regions) > MAX_REGIONS:
            return None, f"too many regions (max {MAX_REGIONS})"
        meta = root.get("Metadata") if isinstance(root.get("Metadata"), dict) else {}
        total_volume = 0
        for r in regions.values():                                   # sizes first: nothing big gets decoded
            if not isinstance(r, dict):
                return None, "bad region"
            sx, sy, sz = (abs(v) for v in _xyz(r.get("Size")))
            if not (0 < sx <= MAX_SIDE and 0 < sy <= MAX_SIDE and 0 < sz <= MAX_SIDE):
                return None, f"a region is bigger than {MAX_SIDE} blocks on a side"
            total_volume += sx * sy * sz
        if total_volume > MAX_VOLUME:
            return None, f"too big (max {MAX_VOLUME:,} blocks of space; 128x128x128)"
        boxes = [{"pos": _xyz(r.get("Position")), "size": _xyz(r.get("Size"))} for r in regions.values()]
        if any(abs(v) > MAX_POS for b in boxes for v in b["pos"]):
            return None, "a region is too far from the schematic's origin"
        ex, ey, ez = enclosing({"regions": boxes})                   # the client allocates this whole box
        if max(ex, ey, ez) > MAX_SIDE or ex * ey * ez > MAX_VOLUME:
            return None, f"too big: its regions span {ex}x{ey}x{ez} (max {MAX_SIDE} a side, {MAX_VOLUME:,} blocks of space)"
        out, total_blocks = [], 0
        for rname, r in regions.items():
            pos, size = _xyz(r.get("Position")), _xyz(r.get("Size"))
            sx, sy, sz = (abs(v) for v in size)
            pal_raw = r.get("BlockStatePalette")
            if not isinstance(pal_raw, list) or not pal_raw:
                return None, "a region has no block palette"
            palette = []
            for e in pal_raw:
                name = e.get("Name") if isinstance(e, dict) else None
                if not isinstance(name, str) or not name.startswith("minecraft:") or not IDENT.match(name[10:]):
                    return None, "only vanilla blocks (minecraft:...) can be in a schematic"
                props = e.get("Properties", {})
                if not isinstance(props, dict) or not all(isinstance(v, str) and IDENT.match(k) and VALUE.match(v)
                                                          for k, v in props.items()):
                    return None, "bad block properties"
                palette.append((name, dict(sorted(props.items()))))
                if len(palette) > MAX_PALETTE:
                    return None, f"too many different blocks in one region (max {MAX_PALETTE})"
            states = r.get("BlockStates")
            bits = bits_for(len(palette))
            vol = sx * sy * sz
            if not isinstance(states, array.array) or states.typecode != "q" or len(states) != (vol * bits + 63) // 64:
                return None, "the block data doesn't match the region size"
            air = {i for i, (n, _) in enumerate(palette) if n in AIR}
            blocks = 0
            for v in unpack(states, bits, vol):
                if v >= len(palette):
                    return None, "the block data points outside its palette"
                if v not in air:
                    blocks += 1
            total_blocks += blocks
            out.append({"name": str(rname)[:64], "pos": pos, "size": size, "palette": palette, "states": states,
                        "blocks": blocks})
        if total_blocks == 0:
            return None, "the schematic is empty"
        name = clean_name(meta.get("Name") if isinstance(meta.get("Name"), str) and meta.get("Name").strip() else filename)
        dv = root.get("MinecraftDataVersion") if isinstance(root.get("MinecraftDataVersion"), int) else 0
        return {"name": name, "data_version": dv, "regions": out, "blocks": total_blocks}, None
    except nbt.NbtError as e:
        return None, f"not a valid schematic ({e})"
    except Exception:  # noqa: BLE001 - a shape we didn't foresee is the uploader's file, never a 500
        log.warning("schematics: unexpected parse error", exc_info=True)
        return None, "not a valid schematic"


def enclosing(s: dict) -> tuple[int, int, int]:
    lo, hi = [None] * 3, [None] * 3
    for r in s["regions"]:
        for a in range(3):
            p, n = r["pos"][a], r["size"][a]
            a0, a1 = (p, p + n - 1) if n > 0 else (p + n + 1, p)
            lo[a] = a0 if lo[a] is None else min(lo[a], a0)
            hi[a] = a1 if hi[a] is None else max(hi[a], a1)
    return tuple(hi[a] - lo[a] + 1 for a in range(3))


def encode(s: dict) -> bytes:
    """Our own minimal Litematica file (Version 6): what the client reads, nothing else from the upload."""
    regions = {}
    for i, r in enumerate(s["regions"]):
        pal = [{"Name": (nbt.STRING, n), **({"Properties": (nbt.COMPOUND, {k: (nbt.STRING, v) for k, v in p.items()})} if p else {})}
               for n, p in r["palette"]]
        regions[f"r{i}"] = (nbt.COMPOUND, {     # names never merge regions (the client doesn't show them; GW-7)
            "Position": (nbt.COMPOUND, {k: (nbt.INT, v) for k, v in zip("xyz", r["pos"])}),
            "Size": (nbt.COMPOUND, {k: (nbt.INT, v) for k, v in zip("xyz", r["size"])}),
            "BlockStatePalette": (nbt.LIST, (nbt.COMPOUND, pal)),
            "BlockStates": (nbt.LONG_ARRAY, r["states"]),
        })
    return nbt.write_gzip({
        "Version": (nbt.INT, 6),
        "MinecraftDataVersion": (nbt.INT, s["data_version"]),
        "Metadata": (nbt.COMPOUND, {"Name": (nbt.STRING, s["name"])}),
        "Regions": (nbt.COMPOUND, regions),
    })


def build(name: str, blocks: dict, data_version: int = 4556) -> bytes:
    """Tests (and examples): {(x, y, z): "minecraft:oak_stairs[facing=north]"} -> a one-region .litematic."""
    xs, ys, zs = zip(*blocks)
    sx, sy, sz = max(xs) + 1, max(ys) + 1, max(zs) + 1
    palette, index = [("minecraft:air", {})], {"minecraft:air": 0}
    values = [0] * (sx * sy * sz)
    for (x, y, z), state in blocks.items():
        if state not in index:
            n, _, rest = state.partition("[")
            props = dict(kv.split("=") for kv in rest.rstrip("]").split(",")) if rest else {}
            index[state] = len(palette)
            palette.append((n, props))
        values[(y * sz + z) * sx + x] = index[state]
    s = {"name": name, "data_version": data_version, "blocks": len(blocks), "regions": [
        {"name": name, "pos": (0, 0, 0), "size": (sx, sy, sz), "palette": palette,
         "states": pack(values, bits_for(len(palette))), "blocks": len(blocks)}]}
    return encode(s)


# ---------------------------------------------------------------- storage (per player)
def root_dir(app) -> Path:
    d = Path(app["cfg"].db_path).resolve().parent / "schematics"
    d.mkdir(parents=True, exist_ok=True)
    return d


def player_dir(app, discord_id: str) -> Path:
    if not discord_id.isdigit():
        raise ValueError("bad id")
    return root_dir(app) / discord_id


def has_dir(discord_id: str) -> bool:
    """Load-test accounts ("loadtest-N") have no folder of their own (review GW-12): no schematics, never a 500."""
    return discord_id.isdigit()


def listing(app, discord_id: str) -> list[dict]:
    if not has_dir(discord_id):
        return []
    d = player_dir(app, discord_id)
    out = []
    for f in d.glob("*.json") if d.is_dir() else []:
        try:
            out.append(json.loads(f.read_text()))
        except (OSError, ValueError):
            continue
    return sorted(out, key=lambda m: m.get("created", 0), reverse=True)


def forget(db_dir: Path, discord_id: str) -> None:
    """A forgotten player's folder goes (smpgate.cli forget). There is no startup sweep on purpose: after a restore to
    an older DB copy it would delete the folders of everyone who registered since; they log in again and get them back."""
    if discord_id.isdigit():
        shutil.rmtree(Path(db_dir) / "schematics" / discord_id, ignore_errors=True)


# ---------------------------------------------------------------- handlers
async def _member(request):
    from .gallery import member
    return await member(request)


def _same_origin(request) -> bool:
    return request.headers.get("Origin") == request.app["cfg"].origin


async def upload(request: web.Request) -> web.StreamResponse:
    if not _same_origin(request):
        raise web.HTTPForbidden()
    player, refused = await _member(request)
    if player is None:
        if refused is None:
            raise web.HTTPFound("/")
        return refused

    def back(problem: str | None) -> web.StreamResponse:
        # the message travels signed (review GW-11): a crafted ?error= link can't put words on the real site
        if problem:
            token = sessions.sign(request.app["cfg"].session_secret, "schem-error", {"m": problem[:200]})
            raise web.HTTPSeeOther("/schematics?e=" + quote(token))
        raise web.HTTPSeeOther("/schematics?ok=1")

    if request.content_length and request.content_length > MAX_UPLOAD + 64 * 1024:
        back(f"too large (max {MAX_UPLOAD // (1024 * 1024)} MB)")
    slots: uploads.Slots = request.app["schematic_slots"]
    try:
        with slots.hold(player.discord_id):                  # quota checked and file stored under one hold
            s, sid = await _receive(request, player, slots, back)
    except uploads.Busy:
        back("one upload at a time: wait for the last one to finish")
    log.info("schematics: %s uploaded %s (%s, %d blocks)", player.mc_name, sid, s["name"], s["blocks"])
    back(None)


async def _receive(request, player, slots, back) -> tuple[dict, str]:
    if not has_dir(player.discord_id):
        back("this account can't keep schematics")
    mine = listing(request.app, player.discord_id)
    if len(mine) >= PER_PLAYER:
        back(f"you have {PER_PLAYER} schematics already: delete one first")
    now = int(time.time())
    if (sum(1 for m in mine if m.get("created", 0) > now - 3600) >= PER_HOUR
            or len(slots.attempts(player.discord_id, now - 3600)) >= ATTEMPTS_PER_HOUR):
        back("that's a lot of uploads: try again in an hour")
    try:
        reader = await request.multipart()
        part = await reader.next()
        while part is not None and getattr(part, "name", None) != "file":
            part = await reader.next()
        if part is None:
            back("choose a .litematic file first")
        filename = part.filename or ""
        body = bytearray()
        while chunk := await part.read_chunk(65536):
            body += chunk
            if len(body) > MAX_UPLOAD:
                back(f"too large (max {MAX_UPLOAD // (1024 * 1024)} MB)")
    except (ValueError, AssertionError):
        back("that upload didn't come through, try again")
    slots.attempt(player.discord_id, now)
    s, problem = await uploads.run(request.app, parse, bytes(body), filename)
    if problem:
        back(problem)
    data = await uploads.run(request.app, encode, s)
    sid = secrets.token_hex(8)
    if not has_dir(player.discord_id):
        raise web.HTTPNotFound()
    d = player_dir(request.app, player.discord_id)
    d.mkdir(parents=True, exist_ok=True)
    meta = {"id": sid, "name": s["name"], "size": list(enclosing(s)), "blocks": s["blocks"],
            "regions": len(s["regions"]), "created": now, "data_version": s["data_version"]}
    for name, content in ((f"{sid}.nbt", data), (f"{sid}.json", json.dumps(meta).encode())):
        tmp = d / (name + ".tmp")
        tmp.write_bytes(content)
        tmp.replace(d / name)
    return s, sid


def _when(ts: int) -> str:
    return time.strftime("%d %b %Y", time.gmtime(ts))


async def index(request: web.Request) -> web.StreamResponse:
    from .app import page
    player, refused = await _member(request)
    if player is None:
        if refused is None:
            raise web.HTTPFound("/")
        return refused
    note = ""
    if request.query.get("ok"):
        note = '<p class="lead ok">Uploaded. In the game: Options › Schematics…</p>'
    elif request.query.get("e"):
        msg = sessions.verify(request.app["cfg"].session_secret, "schem-error", request.query["e"], 600)
        if msg and isinstance(msg.get("m"), str):
            note = f'<p class="lead warn">{html.escape(msg["m"][:200])}</p>'
    rows = "".join(
        f'<li><b>{html.escape(m["name"])}</b> <span class="meta">{m["size"][0]}×{m["size"][1]}×{m["size"][2]} · '
        f'{m["blocks"]:,} blocks · {_when(m["created"])}</span>'
        f'<form method="post" action="/schematics/{m["id"]}/delete" class="inline"><button class="alt">Delete</button></form></li>'
        for m in listing(request.app, player.discord_id) if SCHEM_ID.match(str(m.get("id", ""))))
    body = ('<div class="schematics"><h1 class="title">Schematics</h1>'
            '<p class="lead">Upload a <b>.litematic</b> file (from Litematica or a schematic site). In the game, '
            '<b>Options › Schematics…</b> shows it as a see-through guide where you stand, layer by layer, with the '
            'blocks you still need. You build it yourself: it never places anything.</p>' + note +
            '<form method="post" action="/schematics/upload" enctype="multipart/form-data" class="upload">'
            '<input type="file" name="file" accept=".litematic" required> <button>Upload</button></form>'
            f'<p class="meta">Up to {MAX_UPLOAD // (1024 * 1024)} MB, 128×128×128, {PER_PLAYER} schematics. Only you see yours.</p>'
            + (f'<ul class="schem-list">{rows}</ul>' if rows else '<p class="lead">No schematics yet.</p>') + '</div>')
    return page("Schematics", body, 200, "Building guide")


async def mine(request: web.Request) -> web.Response:
    player, refused = await _member(request)
    if player is None:
        return web.json_response({"error": "not logged in"}, status=401 if refused is None else 403)
    items = [{k: m[k] for k in ("id", "name", "size", "blocks", "regions", "created")}
             for m in listing(request.app, player.discord_id) if SCHEM_ID.match(str(m.get("id", "")))]
    return web.json_response(items, headers={"Cache-Control": "no-store"})


async def file(request: web.Request) -> web.StreamResponse:
    player, refused = await _member(request)
    if player is None:
        raise web.HTTPUnauthorized() if refused is None else web.HTTPForbidden()
    sid = request.match_info["id"]
    if not has_dir(player.discord_id):
        raise web.HTTPNotFound()
    path = player_dir(request.app, player.discord_id) / f"{sid}.nbt"
    if not SCHEM_ID.match(sid) or not path.is_file():
        raise web.HTTPNotFound()
    return web.FileResponse(path, headers={"Content-Type": "application/octet-stream", "X-Content-Type-Options": "nosniff",
                                           "Cache-Control": "private, max-age=86400"})


async def delete(request: web.Request) -> web.StreamResponse:
    if not _same_origin(request):
        raise web.HTTPForbidden()
    player, refused = await _member(request)
    if player is None:
        if refused is None:
            raise web.HTTPFound("/")
        return refused
    sid = request.match_info["id"]
    if not has_dir(player.discord_id):
        raise web.HTTPNotFound()
    d = player_dir(request.app, player.discord_id)
    if not SCHEM_ID.match(sid) or not (d / f"{sid}.json").is_file():
        raise web.HTTPNotFound()
    for name in (f"{sid}.nbt", f"{sid}.json"):
        (d / name).unlink(missing_ok=True)
    log.info("schematics: %s deleted %s", player.mc_name, sid)
    raise web.HTTPSeeOther("/schematics")


def setup(app: web.Application) -> None:
    app["schematic_slots"] = uploads.Slots()
    app.router.add_get("/schematics", index)
    app.router.add_post("/schematics/upload", upload)
    app.router.add_get("/schematics/mine.json", mine)
    app.router.add_get(r"/schematics/file/{id:[0-9a-f]{16}}.nbt", file)
    app.router.add_post(r"/schematics/{id:[0-9a-f]{16}}/delete", delete)
