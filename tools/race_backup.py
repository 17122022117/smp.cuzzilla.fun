#!/usr/bin/env python3
"""Is a backup of a server that runs on the second computer whole? Used by ./ops.sh race-backup-cron (each copy) and restore-test (weekly drill).

    python3 tools/race_backup.py check <race-*.tgz | fps-*.tgz | kitpvp-*.tgz | plots-*.tar.gz | brawl-*.tar.gz>

Reads the whole archive (a cut-off one fails): the world's level.dat must be there, every
records and stats file readable, and racing's records not empty. Of the plots tools/plots_backup.py knows more, and Brawl's has no world
in it (every start takes a clean one from its map). Nothing is unpacked to disk.
"""
import gzip
import json
import re
import sys
import tarfile
from pathlib import Path

HOME = "plugins/SmpPolish/"
RECORDS = HOME + "race-records.json"
NAMES = {"race": "racing", "fps": "the shooter", "kitpvp": "KitPvP", "plots": "the plots", "brawl": "Brawl"}


def check(path: str) -> str:
    """A line about it; raises ValueError when it can't be used."""
    seen, level, settings = {}, False, False
    server = re.match(r"(?:\.part-)?([a-z]+)-", Path(path).name)
    if not server or (server := server[1]) not in NAMES:
        raise ValueError("whose backup is it? (race-*, fps-*, kitpvp-*, plots-*, brawl-*)")
    if server == "plots":
        import plots_backup
        return plots_backup.check(path)
    try:
        with gzip.open(path) as z, tarfile.open(fileobj=z, mode="r|") as t:
            for m in t:
                name = m.name.removeprefix("./")
                if name.startswith("/") or ".." in name.split("/"):
                    raise ValueError(f"unexpected entry {m.name!r}")
                if not m.isfile():
                    continue
                if name.startswith(HOME) and name.endswith(".json") and "/" not in name[len(HOME):]:
                    seen[name] = json.loads(t.extractfile(m).read())
                elif name == server + "/level.dat":
                    level = len(gzip.decompress(t.extractfile(m).read())) > 100
                elif name == "server.properties":
                    settings = m.size > 0
            while z.read(1 << 20):               # to the very end: gzip's own checksum stands there
                pass
    except (tarfile.TarError, EOFError, OSError, ValueError) as e:
        raise ValueError(f"{type(e).__name__}: {e}") from e
    if server == "race" and not seen.get(RECORDS):
        raise ValueError("no race records in it")
    if server == "brawl":
        if not settings:
            raise ValueError("no settings in it")
        return f"  ok  backup of Brawl: {len(seen)} records file(s) readable (its world is made new at every start)"
    if not level:
        raise ValueError("no world in it")
    return f"  ok  backup of {NAMES[server]}: {len(seen)} records file(s) readable, world there"


if __name__ == "__main__":
    if len(sys.argv) != 3 or sys.argv[1] != "check":
        sys.exit(__doc__)
    try:
        print(check(sys.argv[2]))
    except ValueError as e:
        sys.exit(f"{sys.argv[2]}: {e}")
