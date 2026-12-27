#!/usr/bin/env python3
"""Zip a Minecraft world for download (used by ./ops.sh archive; tested in client/test/test_configs.py).

archive_world.py <server dir> <out.zip> <world name> [more worlds...]

Keeps everything a singleplayer copy needs (level.dat, dimensions/, region/, entities/, poi/, data/, datapacks/,
legacy world_nether/world_the_end folders if present) and leaves out the lock file, server-only junk and
Paper's per-world config (it would hold the random feature seeds: the season's secrets stay secret even after).
Stacked animals (smp-polish) come apart in the copy: in a vanilla game the others would stay hidden (unstack_herds.py).
"""
import sys
import zipfile
from pathlib import Path

from unstack_herds import region

SKIP_NAMES = {"session.lock", "uid.dat", "paper-world.yml"}
SKIP_SUFFIXES = (".tmp", ".old~")


def main(server: Path, out: Path, worlds: list[str]) -> int:
    count = apart = 0
    with zipfile.ZipFile(out, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for name in worlds:
            for base in [server / name, server / f"{name}_nether", server / f"{name}_the_end"]:
                if not base.is_dir():
                    continue
                for f in sorted(base.rglob("*")):
                    if not f.is_file() or f.name in SKIP_NAMES or f.name.endswith(SKIP_SUFFIXES):
                        continue
                    name_in = Path(base.name) / f.relative_to(base)
                    data, came = region(f) if f.parent.name == "entities" and f.suffix == ".mca" else (b"", 0)
                    if came:
                        z.writestr(zipfile.ZipInfo.from_file(f, name_in), data, zipfile.ZIP_DEFLATED, 6)
                        apart += came
                    else:
                        z.write(f, name_in)
                    count += 1
    if not count:
        print(f"no world files found under {server} for {worlds}", file=sys.stderr)
        out.unlink(missing_ok=True)
        return 1
    print(f"{count} files -> {out}" + (f" ({apart} stacked animals back on their own feet)" if apart else ""))
    return 0


if __name__ == "__main__":
    if len(sys.argv) < 4:
        sys.exit(__doc__)
    sys.exit(main(Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3:]))
