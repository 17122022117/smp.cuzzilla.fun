#!/usr/bin/env python3
"""Build the client's gun resource pack (smp-guns.zip) from the pinned TaCZ release. docs/GUNS-PLAN.md

    tools/guns_pack.py [out.zip]      (default client/guns/smp-guns.zip, gitignored)

TaCZ's default gun pack assets are CC BY-NC-ND 4.0 (TACZ Dev Team): every file is copied byte for byte, only moved
into our pack's layout (namespace "smpguns"); the files we add ourselves (pack.mcmeta, sounds.json, item models,
CREDITS.txt) are ours. The zip is reproducible (fixed order and timestamps), so its sha1 only moves when inputs do.

Pack layout (all under assets/smpguns/):
  geo/<tacz id>.json        Bedrock geometry          anim/<name>.json     Bedrock animations (+ the two defaults)
  display/<tacz id>.json    TaCZ display config       textures/gun/<id>.png, textures/item/gun/<id>.png (slot icon), hud/<id>.png
  sounds/<dir>/<name>.ogg   + sounds.json: event "smpguns:<dir>/<name>" for every "tacz:<dir>/<name>" the guns use
and assets/smp/items/gun/<our id>.json + models/item/gun/<our id>.json (inventory icon = TaCZ's slot texture).
"""
import hashlib
import io
import json
import re
import sys
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ROSTER = ROOT / "client" / "guns.json"
CACHE = Path.home() / ".cache" / "smp-guns"
PACK = "assets/tacz/custom/tacz_default_gun/assets/tacz/"
FIXED = (1980, 1, 1, 0, 0, 0)
SOUND_REF = re.compile(r'"tacz:([a-z0-9_]+)/([a-z0-9_.\-]+)"')


def jar(source: dict) -> zipfile.ZipFile:
    path = CACHE / source["url"].rsplit("/", 1)[-1]
    if not path.is_file() or hashlib.sha1(path.read_bytes()).hexdigest() != source["sha1"]:
        CACHE.mkdir(parents=True, exist_ok=True)
        print(f"downloading {source['url']}", flush=True)
        data = urllib.request.urlopen(source["url"]).read()
        if hashlib.sha1(data).hexdigest() != source["sha1"]:
            sys.exit("guns_pack: TaCZ jar checksum mismatch")
        path.write_bytes(data)
    return zipfile.ZipFile(path)


def build(out: Path) -> None:
    roster = json.loads(ROSTER.read_text())
    z = jar(roster["source"])
    names = set(z.namelist())
    files: dict[str, bytes] = {}

    def take(src: str, dst: str) -> bytes:
        if src not in names:
            sys.exit(f"guns_pack: {src} not in the TaCZ jar")
        data = z.read(src)
        files["assets/smpguns/" + dst] = data
        return data

    sound_refs: set[tuple[str, str]] = set()
    for our, tid in sorted(roster["guns"].items()):
        display = take(f"{PACK}display/guns/{tid}_display.json", f"display/{tid}.json")
        d = json.loads(re.sub(r"(?m)^\s*//.*$", "", display.decode("utf-8")))
        res = lambda rid, folder, ext: f"{PACK}{folder}{rid.split(':', 1)[1]}{ext}"   # tacz:gun/x -> <folder>gun/x<ext>
        take(res(d["model"], "geo_models/", ".json"), f"geo/{tid}.json")
        anim = take(res(d["animation"], "animations/", ".animation.json"), f"anim/{tid}.json")
        take(res(d["texture"], "textures/", ".png"), f"textures/gun/{tid}.png")
        # inventory icon (item atlas: textures/item/) + HUD silhouette; if one is missing, the other stands in
        slot = res(d["slot"], "textures/", ".png") if "slot" in d else None
        hud = res(d["hud"], "textures/", ".png") if "hud" in d else None
        slot, hud = (slot if slot in names else None), (hud if hud in names else None)
        if not slot and not hud:
            sys.exit(f"guns_pack: {tid} has neither a slot nor a hud texture")
        take(slot or hud, f"textures/item/gun/{tid}.png")
        take(hud or slot, f"textures/gun/hud/{tid}.png")
        for blob in (display, anim):
            sound_refs |= set(SOUND_REF.findall(blob.decode("utf-8")))
        # inventory icon: TaCZ's slot picture as a flat item (ours: model + item definition)
        files[f"assets/smp/items/gun/{our}.json"] = json.dumps(
            {"model": {"type": "minecraft:model", "model": f"smp:item/gun/{our}"}}).encode()
        files[f"assets/smp/models/item/gun/{our}.json"] = json.dumps(
            {"parent": "minecraft:item/handheld", "textures": {"layer0": f"smpguns:item/gun/{tid}"}}).encode()
    # ammo items (ours: model + item definition; TaCZ's slot icons, unmodified)
    for kind, tacz in sorted(roster.get("ammo", {}).items()):
        take(f"{PACK}textures/ammo/slot/{tacz}.png", f"textures/item/ammo/{kind}.png")
        files[f"assets/smp/items/ammo/{kind}.json"] = json.dumps(
            {"model": {"type": "minecraft:model", "model": f"smp:item/ammo/{kind}"}}).encode()
        files[f"assets/smp/models/item/ammo/{kind}.json"] = json.dumps(
            {"parent": "minecraft:item/generated", "textures": {"layer0": f"smpguns:item/ammo/{kind}"}}).encode()
    # effects (TaCZ, unmodified): the muzzle flash and the hit marker
    take(f"{PACK}textures/flash/common_muzzle_flash.png", "textures/flash/common_muzzle_flash.png")
    files["assets/smpguns/textures/hud/hit_marker.png"] = z.read("assets/tacz/textures/crosshair/hit/hit_marker.png")
    for name in roster["default_animations"]:
        blob = z.read(f"assets/tacz/animations/{name}.animation.json")
        files[f"assets/smpguns/anim/{name}.json"] = blob
        sound_refs |= set(SOUND_REF.findall(blob.decode("utf-8")))
    sound_refs |= {("", s) for s in roster["common_sounds"]}

    events = {}
    for folder, name in sorted(sound_refs):
        rel = f"{folder}/{name}" if folder else name
        src = f"{PACK}tacz_sounds/{rel}.ogg"
        if src not in names:
            print(f"guns_pack: note: referenced sound {rel} has no file (skipped)")
            continue
        take(src, f"sounds/{rel}.ogg")
        events[rel] = {"sounds": [{"name": f"smpguns:{rel}"}], "subtitle": None}
        del events[rel]["subtitle"]
    files["assets/smpguns/roster.json"] = json.dumps(roster["guns"], sort_keys=True).encode()   # ours: id -> TaCZ id
    files["assets/smpguns/sounds.json"] = json.dumps(events, indent=0, sort_keys=True).encode()
    files["pack.mcmeta"] = json.dumps({"pack": {
        "description": "smp.cuzzilla.fun guns (models, animations, sounds: TaCZ, CC BY-NC-ND 4.0)",
        "pack_format": 97, "min_format": 97, "max_format": 999}}).encode()
    files["CREDITS.txt"] = (
        "Gun models, textures, animations and sounds: Timeless and Classics Zero (TaCZ) default gun pack\n"
        "by the TACZ Dev Team, https://modrinth.com/mod/timeless-and-classics-zero\n"
        "Licence: CC BY-NC-ND 4.0, https://creativecommons.org/licenses/by-nc-nd/4.0/\n"
        "The files are used unmodified (only placed into this pack's folders). Non-commercial use only.\n"
        "Everything else in this pack (pack.mcmeta, sounds.json, item models) belongs to smp.cuzzilla.fun.\n"
    ).encode()

    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as w:
        for name in sorted(files):
            info = zipfile.ZipInfo(name, FIXED)
            # ogg/png are already compressed: store them (cheaper to read in the browser)
            info.compress_type = zipfile.ZIP_STORED if name.endswith((".ogg", ".png")) else zipfile.ZIP_DEFLATED
            w.writestr(info, files[name])
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_bytes(buf.getvalue())
    print(f"guns_pack: {out} {len(buf.getvalue()) // 1024} KB, {len(roster['guns'])} guns, {len(events)} sounds,"
          f" sha1 {hashlib.sha1(buf.getvalue()).hexdigest()}")


if __name__ == "__main__":
    build(Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "client" / "guns" / "smp-guns.zip")
