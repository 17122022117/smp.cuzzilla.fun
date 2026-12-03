#!/usr/bin/env python3
"""Post-process the staged webcraft site for the SMP client.

* Delete code we never want reachable (mod translator/bridge, Modrinth client, updater), all compressed variants,
  so even a console call can't load them from our server.
* Pin wasm-profiles.json to vanilla only.
* Copy curated packs (client/packs) into site/smp-packs/ with a manifest (sha256), if present.

Usage: post_stage.py <site dir> <packs dir>
"""
import hashlib
import json
import shutil
import sys
from pathlib import Path

REMOVE_PREFIXES = (
    "minecraft-web-jvm-translator.js",
    "minecraft-web-jvm-bridge.js",
    "minecraft-web-modrinth.js",
    "minecraft-web-updater.js",
)
VANILLA_PROFILES = {"profiles": [{"id": "vanilla", "name": "vanilla", "clientWasm": "wasm-gc/classes263.wasm"}]}


def main() -> None:
    site, packs = Path(sys.argv[1]), Path(sys.argv[2])
    if not (site / "index.html").is_file():
        sys.exit(f"post_stage: {site} is not a staged site")
    removed = []
    for f in site.rglob("*"):
        if f.is_file() and f.name.startswith(REMOVE_PREFIXES):
            f.unlink()
            removed.append(str(f.relative_to(site)))
    for f in site.glob("wasm-profiles.json*"):
        f.unlink()
    (site / "wasm-profiles.json").write_text(json.dumps(VANILLA_PROFILES) + "\n")
    print(f"post_stage: removed {len(removed)} files: {', '.join(sorted(removed)) or '-'}")

    out = site / "smp-packs"
    shutil.rmtree(out, ignore_errors=True)
    manifest = {"shaderpacks": [], "resourcepacks": []}
    for kind in manifest:
        src = packs / kind
        if not src.is_dir():
            continue
        (out / kind).mkdir(parents=True, exist_ok=True)
        for z in sorted(src.glob("*.zip")):
            data = z.read_bytes()
            shutil.copyfile(z, out / kind / z.name)
            manifest[kind].append({"file": z.name, "sha256": hashlib.sha256(data).hexdigest(), "size": len(data)})
    out.mkdir(parents=True, exist_ok=True)
    (out / "manifest.json").write_text(json.dumps(manifest, indent=1) + "\n")
    print(f"post_stage: packs: {len(manifest['shaderpacks'])} shader, {len(manifest['resourcepacks'])} resource")


if __name__ == "__main__":
    main()
