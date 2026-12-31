#!/usr/bin/env python3
"""Post-process the staged webcraft site for the SMP client.

* Delete code we never want reachable (mod translator/bridge, Modrinth client, updater), all compressed variants,
  so even a console call can't load them from our server.
* Pin wasm-profiles.json to vanilla only.
* Brand the page (docs/BRANDING.md): smp.cuzzilla.fun favicon, self-hosted fonts in site/brand/, no Mojang boot logo.
* Our own menu backgrounds (client/menu-background/, client/menu_background.py): in place of the game's panorama.
* Write site/smp-packs/manifest.json: pinned Modrinth packs (client/packs.json) + local zips (client/packs/).

Usage: post_stage.py <site dir> <packs dir> [packs.json]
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
    "mc-classes.zip",  # upstream 7852f0e: Minecraft's own classes for the mod translator (deleted above): 13.6 MB nobody loads
    "boot-logo.png",  # the splash shows the smp.cuzzilla.fun wordmark instead (client/smp-brand.css)
    "minecraft-web-touch.js",  # touch controls are ours (client/smp-touch.js)
)
HERE = Path(__file__).resolve().parent
BRAND = HERE.parent / "brand"
VANILLA_PROFILES = {"profiles": [{"id": "vanilla", "name": "vanilla", "clientWasm": "wasm-gc/classes263.wasm"}]}


def main() -> None:
    site, packs = Path(sys.argv[1]), Path(sys.argv[2])
    pins = Path(sys.argv[3]) if len(sys.argv) > 3 else None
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
    # home-screen app (iPhone: no browser bars): its manifest, and its link in index.html
    (site / "manifest.webmanifest").write_text(json.dumps({
        "name": "smp.cuzzilla.fun", "short_name": "smp.cuzzilla.fun", "start_url": "/game/", "scope": "/",
        "display": "fullscreen", "orientation": "landscape", "background_color": "#050607", "theme_color": "#050607",
        # Android installs only with a 192 and a 512 icon (review CIN-14); the maskable one keeps the mark inside the
        # safe zone when the launcher crops it to a circle
        "id": "/game/",
        "icons": [{"src": "favicon.png", "sizes": "192x192", "type": "image/png"},
                  {"src": "icon-512.png", "sizes": "512x512", "type": "image/png"},
                  {"src": "icon-maskable-512.png", "sizes": "512x512", "type": "image/png", "purpose": "maskable"}]},
        indent=1) + "\n")
    index = site / "index.html"
    html = index.read_text(encoding="utf-8")
    anchor = '\t<meta name="theme-color" content="#050607" />\n'
    if "manifest.webmanifest" not in html:
        if html.count(anchor) != 1:
            sys.exit("post_stage: index.html theme-color anchor not found once (manifest link)")
        html = html.replace(anchor, anchor + '\t<link rel="manifest" href="manifest.webmanifest" crossorigin="use-credentials" />\n')
        index.write_text(html, encoding="utf-8")
    for f in site.glob("index.html.*"):  # precompressed copies of the old index.html would be served stale
        f.unlink()
    for f in site.glob("favicon.png*"):  # drop any precompressed variants of the jar-drawn grass icon
        f.unlink()
    shutil.copyfile(BRAND / "favicon.png", site / "favicon.png")
    for icon in ("icon-512.png", "icon-maskable-512.png"):
        for f in site.glob(icon + "*"):
            f.unlink()
        shutil.copyfile(BRAND / icon, site / icon)
    shutil.copyfile(HERE / "smp-limiter.js", site / "smp-limiter.js")   # the end of all game sound (overlay SmpOut)
    (site / "brand").mkdir(exist_ok=True)
    for font in ("anton.woff2", "jetbrains-mono.woff2", "arimo-bold.woff2", "noto-arabic-bold.woff2"):
        shutil.copyfile(BRAND / "fonts" / font, site / "brand" / font)
    print(f"post_stage: removed {len(removed)} files: {', '.join(sorted(removed)) or '-'}")

    import menu_background
    menu_background.stage(site, HERE / "menu-background")

    out = site / "smp-packs"
    shutil.rmtree(out, ignore_errors=True)
    manifest = {"shaderpacks": [], "resourcepacks": []}
    # 1. pinned Modrinth files (browser downloads them from cdn.modrinth.com; licence-friendly)
    if pins and pins.is_file():
        for kind, entries in json.loads(pins.read_text()).items():
            for e in entries:
                manifest[kind].append({"file": e["file"], "url": e["url"], "sha1": e["sha1"], "size": e["size"],
                                       "project": e.get("project"), "version": e.get("version")})
    # 2. local zips (test packs, or packs whose licence allows self-hosting)
    for kind in manifest:
        src = packs / kind
        if not src.is_dir():
            continue
        (out / kind).mkdir(parents=True, exist_ok=True)
        for z in sorted(src.glob("*.zip")):
            data = z.read_bytes()
            shutil.copyfile(z, out / kind / z.name)
            manifest[kind].append({"file": z.name, "url": f"smp-packs/{kind}/{z.name}",
                                   "sha1": hashlib.sha1(data).hexdigest(), "size": len(data)})
    # 3. the gun pack (tools/guns_pack.py, TaCZ assets CC BY-NC-ND 4.0: same origin, behind the login like /game/)
    guns = HERE / "guns" / "smp-guns.zip"
    if guns.is_file():
        (out / "resourcepacks").mkdir(parents=True, exist_ok=True)
        data = guns.read_bytes()
        shutil.copyfile(guns, out / "resourcepacks" / guns.name)
        manifest["resourcepacks"].append({"file": guns.name, "url": f"smp-packs/resourcepacks/{guns.name}",
                                          "sha1": hashlib.sha1(data).hexdigest(), "size": len(data)})
    out.mkdir(parents=True, exist_ok=True)
    (out / "manifest.json").write_text(json.dumps(manifest, indent=1) + "\n")
    print(f"post_stage: packs: {len(manifest['shaderpacks'])} shader, {len(manifest['resourcepacks'])} resource")
    stage_cars(site)
    stage_race_cards(site)
    stage_link_cards(site)


def stage_cars(site: Path) -> None:
    """The car pack (tools/cars_pack.py, Immersive Vehicles assets: all rights reserved, used with the authors' permission
    on this private server only) as loose files under site/smp-cars/, behind the login like everything in /game/. The
    client fetches index.json and each car's up-front files after join, and a paint texture only when a car wearing it
    comes into view (docs/CARS-PLAN.md § Client). Meshes and JSON also get a .gz twin (nginx gzip_static)."""
    import gzip
    import zipfile
    out = site / "smp-cars"
    shutil.rmtree(out, ignore_errors=True)
    pack = HERE / "cars" / "smp-cars.zip"
    if not pack.is_file():
        print("post_stage: no car pack (client/cars/smp-cars.zip): the client has no cars")
        return
    n = 0
    with zipfile.ZipFile(pack) as z:
        for info in z.infolist():
            if info.is_dir():
                continue
            rel = Path(info.filename)
            if rel.is_absolute() or ".." in rel.parts:
                sys.exit(f"post_stage: bad path in the car pack: {info.filename}")
            dst = out / rel
            dst.parent.mkdir(parents=True, exist_ok=True)
            data = z.read(info)
            dst.write_bytes(data)
            if dst.suffix in (".json", ".bin"):
                dst.with_name(dst.name + ".gz").write_bytes(gzip.compress(data, 9, mtime=0))
            n += 1
    print(f"post_stage: car pack: {n} files in smp-cars/")


def stage_race_cards(site: Path) -> None:
    """The race menu's pictures (race/tracks/<id>.card.png, 640 x 360, tracked) as site/smp-race/<id>.png: SmpCards asks for them when the
    menu opens. A track without one is a grey card with its name."""
    out = site / "smp-race"
    shutil.rmtree(out, ignore_errors=True)
    out.mkdir(parents=True)
    n = 0
    for f in sorted((HERE.parent / "race" / "tracks").glob("*.card.png")):
        shutil.copyfile(f, out / f.name.replace(".card.png", ".png"))
        n += 1
    print(f"post_stage: race cards: {n} pictures in smp-race/")


def stage_link_cards(site: Path) -> None:
    """The Server Links page's pictures (client/links/<name>.png, 640 x 360, tracked) as site/smp-links/<name>.png: SmpLinks asks for them when
    the page opens. Which link has which: smp-polish config.yml, server-links → card."""
    out = site / "smp-links"
    shutil.rmtree(out, ignore_errors=True)
    out.mkdir(parents=True)
    pictures = sorted((HERE / "links").glob("*.png"))
    for f in pictures:
        shutil.copyfile(f, out / f.name)
    print(f"post_stage: link cards: {len(pictures)} pictures in smp-links/")


if __name__ == "__main__":
    main()
