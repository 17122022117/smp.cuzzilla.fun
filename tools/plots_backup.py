#!/usr/bin/env python3
"""Is a backup of the plot server whole? Used by ./ops.sh restore-test (weekly drill) and plots-restore.

    python3 tools/plots_backup.py check <plots-*.tar.gz>

Reads the whole archive (a cut-off one fails), and checks what matters: the list of plots, level.dat, and that every region
file is a region file. Nothing is unpacked to disk.
"""
import gzip
import json
import sys
import tarfile

LIST = "plugins/SmpPolish/plots.json"


def check(path: str) -> str:
    """A line about it; raises ValueError when it can't be used."""
    plots, level, regions = None, False, 0
    try:
        with tarfile.open(path, "r|gz") as t:
            for m in t:
                name = m.name.removeprefix("./")
                if not (m.isfile() or m.isdir()) or name.startswith("/") or ".." in name.split("/"):
                    raise ValueError(f"unexpected entry {m.name!r}")
                if not m.isfile():
                    continue
                if name == LIST:
                    plots = json.loads(t.extractfile(m).read())
                elif name == "plots/level.dat":
                    level = len(gzip.decompress(t.extractfile(m).read())) > 100
                elif name.endswith(".mca") and "/region/" in name:
                    if m.size and m.size < 8192:
                        raise ValueError(f"{name} is cut off")
                    regions += 1
    except (tarfile.TarError, EOFError, OSError, json.JSONDecodeError) as e:
        raise ValueError(f"{type(e).__name__}: {e}") from e
    if plots is None or not isinstance(plots.get("plots"), list):
        raise ValueError("no list of plots in it")
    if not level or not regions:
        raise ValueError("no world in it")
    return f"  ok  plots backup: {len(plots['plots'])} plot(s), {regions} region file(s)"


if __name__ == "__main__":
    if len(sys.argv) != 3 or sys.argv[1] != "check":
        sys.exit(__doc__)
    try:
        print(check(sys.argv[2]))
    except ValueError as e:
        sys.exit(f"{sys.argv[2]}: {e}")
