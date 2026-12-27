#!/usr/bin/env python3
"""Puts our own title-screen background into a staged client: the six faces replace the game's inside the asset bundle.

The game's six 1024x1024 faces are 4.1 MB of the ~5.7 MB bundle every player downloads, so replacing them there (and not
adding a resource pack on top) makes the client smaller. The bundle is one file plus an index of lengths plus a checksum
file; nothing else in the site refers to it, so this also works on a site that is already built:

  client/menu_background.py <site> <folder with panorama_0.png .. panorama_5.png>

post_stage.py calls it when PANORAMA names a folder in client/menu-background/. The sets come from tools/panorama/.
"""
from __future__ import annotations

import gzip
import hashlib
import json
import struct
import sys
from pathlib import Path

PREFIX = "assets/minecraft/textures/gui/title/background/panorama_"


def png_size(data: bytes) -> tuple[int, int]:
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise SystemExit("panorama: a face is not a PNG")
    return struct.unpack(">II", data[16:24])


def install(site: Path, faces: Path) -> dict:
    import brotli                                      # build machine only
    new = {f"{PREFIX}{i}.png": (faces / f"panorama_{i}.png").read_bytes() for i in range(6)}
    sizes = {png_size(d) for d in new.values()}
    if len(sizes) != 1 or len(set(next(iter(sizes)))) != 1:
        raise SystemExit(f"panorama: the six faces must be square and equal, got {sizes}")      # the client refuses others
    meta = json.loads((site / "shard_meta.json").read_text())
    if "assetsV2" in meta:
        raise SystemExit("panorama: this site has the extreme asset pack too, which isn't rewritten here")
    assets = gzip.decompress((site / "assets.bin.gz").read_bytes())
    index_raw = gzip.decompress((site / "assets_index.json.gz").read_bytes())
    if hashlib.sha256(assets).hexdigest() != meta["assetsSha256"] or hashlib.sha256(index_raw).hexdigest() != meta["indexSha256"]:
        raise SystemExit("panorama: the asset bundle doesn't match shard_meta.json")
    index, parts, at, found = json.loads(index_raw), [], 0, 0
    for name, size in index.items():
        if not isinstance(size, int):
            raise SystemExit("panorama: the index has offsets now, not only lengths: adapt this script")
        data = assets[at:at + size]
        at += size
        if name in new:
            data, found = new[name], found + 1
            index[name] = len(data)
        parts.append(data)
    if found != 6 or at != len(assets):
        raise SystemExit(f"panorama: {found} of 6 faces in the bundle, {at} of {len(assets)} bytes walked")
    before = {n: (site / n).stat().st_size for n in ("assets.bin.br", "assets.bin.gz")}
    assets, index_raw = b"".join(parts), json.dumps(index, separators=(",", ":")).encode()
    for name, data in (("assets.bin", assets), ("assets_index.json", index_raw)):
        for ext, packed in ((".gz", gzip.compress(data, 9, mtime=0)), (".br", brotli.compress(data, quality=11, lgwin=24))):
            f = site / (name + ext)
            f.unlink(missing_ok=True)                  # a new file: a test copy of a site may be hard links
            f.write_bytes(packed)
    meta["assetsSha256"], meta["indexSha256"] = hashlib.sha256(assets).hexdigest(), hashlib.sha256(index_raw).hexdigest()
    (site / "shard_meta.json").unlink()
    (site / "shard_meta.json").write_text(json.dumps(meta, separators=(",", ":")) + "\n")
    after = {n: (site / n).stat().st_size for n in before}
    print(f"panorama: {faces.name}, {next(iter(sizes))[0]} px, {sum(map(len, new.values())) / 1000:.0f} KB; assets.bin.br "
          f"{before['assets.bin.br'] / 1000:.0f} -> {after['assets.bin.br'] / 1000:.0f} KB")
    return {"before": before, "after": after}


if __name__ == "__main__":
    install(Path(sys.argv[1]), Path(sys.argv[2]))
