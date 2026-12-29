#!/usr/bin/env python3
"""The pictures behind the menus, put into a staged client (post_stage.py calls this last on every build).

Every folder in client/menu-background/ is one set: 0.webp .. 5.webp, the six faces of the game's panorama (made by
tools/panorama/). The client shows another one each time a player lands on the reconnect screen (client/smp-menu.js, overlay
SmpMenu):

- the asset bundle every player downloads gets six tiny plain dark faces instead of the game's own (4.1 MB of its 5.7).
  Nothing reads them: the plain dark until a picture is there, or when none can be fetched, is made in the client;
- each set goes to objects/menu/<set>-<hash>/: behind the login like all of /game/, and nginx lets a browser keep
  objects/ forever (a changed picture gets another folder name), so a set is downloaded once;
- the names go into index.html, in place of smp-menu.js's marker.

Also works on a site that is already built:  client/menu_background.py <site> [<folder with the sets>]
"""
from __future__ import annotations

import gzip
import hashlib
import json
import re
import shutil
import struct
import subprocess
import sys
import zlib
from pathlib import Path

PREFIX = "assets/minecraft/textures/gui/title/background/panorama_"
MARK = "@@SMP_MENU_SETS@@"
DARK = (0x05, 0x06, 0x07)                              # SmpMenu.DARK, the page's splash colour: the picture fades in from it


def plain_face(n: int = 16) -> bytes:
    chunk = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d))
    rows = (b"\0" + bytes(DARK) * n) * n
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", n, n, 8, 2, 0, 0, 0)) \
        + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b"")


def webp_size(data: bytes) -> tuple[int, int]:
    """Width and height of a lossless WebP (the only kind we ship)."""
    if data[:4] != b"RIFF" or data[8:16] != b"WEBPVP8L":
        raise SystemExit("menu background: a face is not a lossless WebP")
    bits = struct.unpack("<I", data[21:25])[0]
    return (bits & 0x3FFF) + 1, (bits >> 14 & 0x3FFF) + 1


def read_sets(folder: Path) -> dict[str, list[bytes]]:
    sets = {}
    for d in sorted(p for p in folder.iterdir() if p.is_dir()) if folder.is_dir() else []:
        if not re.fullmatch("[a-z]+", d.name) or sorted(f.name for f in d.iterdir()) != [f"{i}.webp" for i in range(6)]:
            raise SystemExit(f"menu background: {d} must be a plain lower-case name holding exactly 0.webp .. 5.webp")
        faces = [(d / f"{i}.webp").read_bytes() for i in range(6)]
        sizes = {webp_size(f) for f in faces}
        if len(sizes) != 1 or len(set(next(iter(sizes)))) != 1:
            raise SystemExit(f"menu background: {d.name}: the six faces must be square and equal, got {sizes}")
        sets[f"{d.name}-{hashlib.sha256(b''.join(faces)).hexdigest()[:12]}"] = faces
    return sets


def rewrite(f: Path, data: bytes) -> None:
    f.unlink(missing_ok=True)                          # a new file: a test copy of a site may be hard links
    f.write_bytes(data)


def gz(data: bytes) -> bytes:
    """What players download (nginx gzip_static): packed as tightly as webcraft's own stage_site does, when 7z is there."""
    if tool := shutil.which("7z"):
        out = subprocess.run([tool, "a", "-tgzip", "-mx=9", "-mfb=258", "-mpass=15", "-si", "-so", "x"], input=data, capture_output=True, check=True).stdout
        if gzip.decompress(out) == data:
            return out
    return gzip.compress(data, 9, mtime=0)


def bundle_faces(site: Path, face: bytes) -> None:
    """The bundle is one file plus an index of lengths plus a checksum file; nothing else in the site refers to it."""
    meta = json.loads((site / "shard_meta.json").read_text())
    if "assetsV2" in meta:
        raise SystemExit("menu background: this site has the extreme asset pack too, which isn't rewritten here")
    assets = gzip.decompress((site / "assets.bin.gz").read_bytes())
    index_raw = gzip.decompress((site / "assets_index.json.gz").read_bytes())
    if hashlib.sha256(assets).hexdigest() != meta["assetsSha256"] or hashlib.sha256(index_raw).hexdigest() != meta["indexSha256"]:
        raise SystemExit("menu background: the asset bundle doesn't match shard_meta.json")
    index, parts, at, found = json.loads(index_raw), [], 0, 0
    ours = {f"{PREFIX}{i}.png" for i in range(6)}
    for name, size in index.items():
        if not isinstance(size, int):
            raise SystemExit("menu background: the index has offsets now, not only lengths: adapt this script")
        data = assets[at:at + size]
        at += size
        if name in ours:
            data, found = face, found + 1
            index[name] = len(face)
        parts.append(data)
    if found != 6 or at != len(assets):
        raise SystemExit(f"menu background: {found} of 6 faces in the bundle, {at} of {len(assets)} bytes walked")
    if b"".join(parts) == assets:
        return
    import brotli                                      # build machine only
    before = (site / "assets.bin.gz").stat().st_size
    assets, index_raw = b"".join(parts), json.dumps(index, separators=(",", ":")).encode()
    for name, data in (("assets.bin", assets), ("assets_index.json", index_raw)):
        rewrite(site / f"{name}.gz", gz(data))
        rewrite(site / f"{name}.br", brotli.compress(data, quality=11, lgwin=24))
    meta["assetsSha256"], meta["indexSha256"] = hashlib.sha256(assets).hexdigest(), hashlib.sha256(index_raw).hexdigest()
    rewrite(site / "shard_meta.json", (json.dumps(meta, separators=(",", ":")) + "\n").encode())
    print(f"menu background: assets.bin.gz {before / 1000:.0f} -> {(site / 'assets.bin.gz').stat().st_size / 1000:.0f} KB")


def stage(site: Path, folder: Path) -> list[str]:
    out = site / "objects" / "menu"
    shutil.rmtree(out, ignore_errors=True)
    sets = read_sets(folder)
    if not sets:
        print("menu background: no sets: the game's own panorama stays")
        return []
    html = (site / "index.html").read_text(encoding="utf-8")
    if html.count(MARK) != 1:
        raise SystemExit(f"menu background: {MARK} is {html.count(MARK)}x in index.html, not once (client/smp-menu.js)")
    bundle_faces(site, plain_face())
    for name, faces in sets.items():
        (out / name).mkdir(parents=True)
        for i, data in enumerate(faces):
            (out / name / f"{i}.webp").write_bytes(data)
    rewrite(site / "index.html", html.replace(MARK, " ".join(sets)).encode())
    print("menu background: " + ", ".join(f"{n} {sum(map(len, f)) / 1000:.0f} KB" for n, f in sets.items()))
    return list(sets)


if __name__ == "__main__":
    stage(Path(sys.argv[1]), Path(sys.argv[2]) if len(sys.argv) > 2 else Path(__file__).resolve().parent / "menu-background")
