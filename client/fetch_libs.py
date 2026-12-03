#!/usr/bin/env python3
"""Populate <mc>/libraries exactly as the official launcher would for a version JSON (Linux rules),
downloading from Mojang with sha1 verification. Also adds plain LWJGL lwjgl-freetype 3.4.3 from Maven Central,
which webcraft's manifest expects (Mojang ships 3.4.3-mojang-2.15.0 instead).

Usage: fetch_libs.py <mc-dir> <version-json>
"""
import hashlib
import json
import sys
import urllib.request
from pathlib import Path

EXTRA = [  # (path, url, sha1)
    ("org/lwjgl/lwjgl-freetype/3.4.3/lwjgl-freetype-3.4.3.jar",
     "https://repo1.maven.org/maven2/org/lwjgl/lwjgl-freetype/3.4.3/lwjgl-freetype-3.4.3.jar",
     "d2b12961d44f92860fb1ab501f9c69b7a2975236"),
]


def allowed(rules) -> bool:
    if not rules:
        return True
    ok = False
    for r in rules:
        os_ = r.get("os")
        if os_ and os_.get("name") not in (None, "linux"):
            continue
        ok = r["action"] == "allow"
    return ok


def sha1(p: Path) -> str:
    return hashlib.sha1(p.read_bytes()).hexdigest()


def fetch(base: Path, path: str, url: str, want: str) -> bool:
    dest = base / path
    if dest.is_file() and sha1(dest) == want:
        return False
    dest.parent.mkdir(parents=True, exist_ok=True)
    data = urllib.request.urlopen(url).read()
    if hashlib.sha1(data).hexdigest() != want:
        sys.exit(f"sha1 mismatch for {url}")
    tmp = dest.with_suffix(dest.suffix + ".part")
    tmp.write_bytes(data)
    tmp.replace(dest)
    return True


def main() -> None:
    mc, vjson = Path(sys.argv[1]), Path(sys.argv[2])
    base = mc / "libraries"
    if base.is_symlink():
        base.unlink()
    base.mkdir(parents=True, exist_ok=True)
    v = json.loads(vjson.read_text())
    todo = []
    for lib in v["libraries"]:
        if not allowed(lib.get("rules")):
            continue
        a = lib.get("downloads", {}).get("artifact")
        if a:
            todo.append((a["path"], a["url"], a["sha1"]))
    todo += EXTRA
    got = sum(fetch(base, *t) for t in todo)
    print(f"libraries: {len(todo)} required, {got} downloaded, {len(todo) - got} already present")


if __name__ == "__main__":
    main()
