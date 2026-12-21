#!/usr/bin/env python3
"""Build the client's gun resource pack (smp-guns.zip) from the pinned TaCZ release. docs/GUNS-PLAN.md

    tools/guns_pack.py [out.zip]      (default client/guns/smp-guns.zip, gitignored)

TaCZ's default gun pack assets are CC BY-NC-ND 4.0 (TACZ Dev Team): every file is copied byte for byte, only moved
into our pack's layout (namespace "smpguns"); the files we add ourselves (pack.mcmeta, sounds.json, item models,
CREDITS.txt) are ours. The zip is reproducible (fixed order and timestamps), so its sha1 only moves when inputs do.

Pack layout (all under assets/smpguns/):
  geo/<tacz id>.json        Bedrock geometry          anim/<name>.json     Bedrock animations (+ the two defaults)
  display/<tacz id>.json    TaCZ display config       textures/gun/<id>.png, textures/item/gun/<id>.png (slot icon), hud/<id>.png
  lua/<module>.lua          TaCZ's animation scripts (what plays when): SmpGunMachine runs them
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
SERVER_DATA = ROOT / "smp" / "polish" / "src" / "main" / "resources" / "attachments.yml"
SERVER_ACTIONS = ROOT / "smp" / "polish" / "src" / "main" / "resources" / "gun-actions.yml"
CACHE = Path.home() / ".cache" / "smp-guns"
PACK = "assets/tacz/custom/tacz_default_gun/assets/tacz/"
FIXED = (1980, 1, 1, 0, 0, 0)
SOUND_REF = re.compile(r'"tacz:([a-z0-9_]+)/([a-z0-9_.\-]+)"')


def loose_json(blob: bytes) -> dict:
    """TaCZ's data files carry // and /* */ comments (also after values) and trailing commas."""
    text = re.sub(r'("(?:[^"\\]|\\.)*")|//[^\n]*|/\*.*?\*/', lambda m: m.group(1) or "", blob.decode("utf-8-sig"), flags=re.S)
    return json.loads(re.sub(r",(\s*[}\]])", r"\1", text))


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


ATTACH_TYPES = ("scope", "muzzle", "grip", "laser", "extended_mag", "stock")


def attachment_tags(z, names) -> dict[str, list[str]]:
    """TaCZ attachment tags (data/tacz/tacz_tags/attachments/**): tag name -> attachment ids, nested tags opened."""
    root = "assets/tacz/custom/tacz_default_gun/data/tacz/tacz_tags/attachments/"
    raw = {n[len(root):-5]: loose_json(z.read(n)) for n in names if n.startswith(root) and n.endswith(".json")}

    def expand(entries, seen):
        out = []
        for e in entries:
            if e.startswith("#"):
                tag = e[1:].split(":", 1)[-1]
                if tag not in seen and tag in raw:
                    out += expand(raw[tag], seen | {tag})
            else:
                out.append(e.split(":", 1)[-1])
        return out
    return {k: sorted(set(expand(v, {k}))) for k, v in raw.items()}


# What a sound does, from its name (first match wins). TaCZ names them after the CoD rips they came from.
SOUND_KINDS = [("magout", ("magout", "mag_out")), ("maghit", ("maghit", "mag_hit")), ("magin", ("magin", "mag_in")),
               ("drop", ("drop", "bounce")),
               ("bolt", ("bolt", "charge", "chamber", "slide", "pull", "release", "rack", "pump", "breech")),
               ("shell", ("shell", "insert", "load")), ("raise", ("raise", "start", "up")), ("end", ("end", "rattle")),
               ("move", ("mvmnt", "movemnt", "movement", "cloth", "foley", "lift", "grab")),
               ("draw", ("draw",)), ("put_away", ("put_away", "holster"))]


def sound_kind(name: str) -> str | None:
    n = name.rsplit("/", 1)[-1].lower()
    return next((k for k, words in SOUND_KINDS if any(w in n for w in words)), None)


def anim_sounds(blob: bytes) -> list[tuple[str, str]]:
    """(animation, effect) for every timed sound in a TaCZ animation file."""
    out = []
    for name, a in (loose_json(blob).get("animations") or {}).items():
        for v in (a.get("sound_effects") or {}).values():
            fx = v[0] if isinstance(v, list) else v
            if isinstance(fx, dict) and fx.get("effect"):
                out.append((name, fx["effect"]))
    return out


def sound_aliases(anims: dict, events: dict, roster: dict, meta: dict) -> None:
    """Some TaCZ animations name sounds the release never shipped (aa12, mk14, ump45, uzi, db_short, rpg7: silent reloads
    in TaCZ too). We don't touch their files; meta.json gets an alias per missing name -> a real sound of the same kind
    from a similar gun (client/guns.json sound_donors, else sound_donor_default). A name that is only cut short (the MP7's
    "..._rel ") gets the gun's own sound it stands for (sound_typos). SmpGuns plays the alias."""
    donors = roster.get("sound_donors", {})
    have = lambda e: e.removeprefix("tacz:") in events
    for tid, blob in sorted(anims.items()):
        missing = sorted({e for _, e in anim_sounds(blob) if not have(e)})
        if not missing:
            continue
        pool = {}
        for donor in [donors.get(tid), roster.get("sound_donor_default")]:
            if donor in anims:
                for anim, e in anim_sounds(anims[donor]):
                    if have(e) and (k := sound_kind(e)):
                        pool.setdefault((anim, k), e)
                        pool.setdefault((None, k), e)
        alias = {e: "smpguns:" + v for e, v in roster.get("sound_typos", {}).get(tid, {}).items() if e in missing}
        anim_of = {e: a for a, e in anim_sounds(blob)}
        for e in missing:
            if e in alias:
                continue
            k = sound_kind(e)
            pick = pool.get((anim_of.get(e), k)) or pool.get((None, k))
            if pick:
                alias[e] = "smpguns:" + pick.removeprefix("tacz:")
        if alias:
            meta.setdefault(tid, {})["sound_alias"] = alias
        quiet = len(missing) - len(alias)
        print(f"guns_pack: {tid}: {len(alias)} missing sounds aliased" + (f", {quiet} left silent" if quiet else ""))


# reload_xmag_1_feed -> feed_1, empty_cooldown -> empty_cool_0 (core/ReloadPlan's keys, level 0 = the standard magazine)
def reload_times(data: dict) -> dict[str, float]:
    """The gun's reload timeline in seconds (core/ReloadPlan): a magazine (feed_N = the rounds are in, cool_N = it may fire
    again, empty_ = with an empty chamber, N = extended magazine level) or a tube (TaCZ's script_param, as it is)."""
    p = data.get("script_param") or {}
    if "loop" in p:
        return {k: float(p[k]) for k in ("intro", "intro_empty", "intro_empty_feed", "loop", "loop_feed", "loop_2",
                                         "loop_feed_2", "ending", "clip_load", "clip_load_feed") if k in p and not (
                k == "intro_empty_feed" and "clip_load" in p)}      # (the Kar98k's script never reads that one)
    r = data["reload"]
    out = {}
    for n in range(4):
        for kind, ours in (("tactical", "reload"), ("empty", "empty")):
            pre = "empty_" if kind == "empty" else ""
            stem = ours if n == 0 else f"{ours}_xmag_{n}"
            for what, short in (("feed", "feed"), ("cooldown", "cool")):
                # (the M320 has no tactical time: one round, it is either loaded or empty)
                plain = r[what].get(kind, r[what]["empty"])
                out[f"{pre}{short}_{n}"] = float(p.get(f"{stem}_{what}", plain) if "xmag" in data.get("script", "") else plain)
    return out


def actions(data: dict) -> dict:
    """What the gun's actions take (ms) and which rules it follows, from TaCZ's data file. Balance (damage, rate of fire,
    magazine sizes) stays ours: config.yml."""
    p = data.get("script_param") or {}
    ms = lambda s: round(float(s) * 1000)
    a = {"bolt": data.get("bolt", "closed_bolt"), "draw": ms(data["draw_time"]), "put_away": ms(data["put_away_time"]),
         "aim": ms(data["aim_time"]), "sprint": ms(data["sprint_time"])}
    if a["bolt"] == "manual_action":
        a["kick"] = round(60000 / data["rpm"])                     # the bolt/pump starts when the shot's kick is over
        a["bolt_ms"] = ms(p.get("bolt_time", data.get("bolt_action_time", 0.8)))
        a["bolt_feed"] = ms(p.get("bolt_feed_time", p.get("bolt_time", data.get("bolt_action_time", 0.8))))
    if data.get("force_aim_exit_on_reload"):
        a["exit_aim_on_reload"] = True
    if c := (data.get("charging") or {}).get("semi"):             # the revolver's hammer: held this long before it falls
        a["charge"] = round(c["fire_threshold"] / c["increase_per_tick"]) * 50
    a["reload"] = reload_times(data)
    return a


def finish_model(blob: bytes, fix: dict) -> bytes:
    """An optic TaCZ ships half done (client/guns.json attachment_fixes): bones renamed, or dropped with all under them."""
    geo = loose_json(blob)
    g = geo["minecraft:geometry"][0]
    gone = set(fix.get("drop_bones", []))
    missing = (gone | set(fix.get("rename_bones", {}))) - {b["name"] for b in g["bones"]}
    if missing:
        sys.exit(f"guns_pack: attachment_fixes names bones that aren't there: {sorted(missing)}")
    while more := {b["name"] for b in g["bones"] if b.get("parent") in gone} - gone:
        gone |= more
    name = lambda n: fix.get("rename_bones", {}).get(n, n)
    g["bones"] = [{**b, "name": name(b["name"]), **({"parent": name(b["parent"])} if "parent" in b else {})}
                  for b in g["bones"] if b["name"] not in gone]
    return json.dumps(geo, separators=(",", ":")).encode()


def attachments(z, names, files, roster, take, meta) -> None:
    """Attachments (docs/GUNS-PLAN.md § Attachments): models, textures, slot icons and what the client needs to mount and
    aim through them (attachments.json), each gun's allow list (in meta.json), item models smp:attachment/<id>."""
    idx_root = "assets/tacz/custom/tacz_default_gun/data/tacz/index/attachments/"
    tags = attachment_tags(z, names)
    info = {}
    for n in sorted(names):
        if not (n.startswith(idx_root) and n.endswith(".json")):
            continue
        aid = n[len(idx_root):-5]
        index = loose_json(z.read(n))
        if index.get("type") not in ATTACH_TYPES or aid.startswith("ammo_mod"):   # ammo mods: not in v1
            continue
        disp = f"{PACK}display/attachments/{aid}_display.json"
        if disp not in names:
            continue
        d = loose_json(z.read(disp))
        fix = roster.get("attachment_fixes", {}).get(aid, {})
        geo = f"{PACK}geo_models/{d['model'].split(':', 1)[1]}.json" if "model" in d else None
        tex = f"{PACK}textures/{d['texture'].split(':', 1)[1]}.png" if "texture" in d else None
        slot = f"{PACK}textures/{d['slot'].split(':', 1)[1]}.png" if "slot" in d else None
        has_model = bool(geo) and geo in names and tex in names
        # extended mags only switch the gun's own mag bones; a stock or cover can be one of the gun's own parts ("adapter")
        if not has_model and index["type"] != "extended_mag" and "adapter" not in d:
            continue
        if has_model:
            take(geo, f"geo/attachment/{aid}.json")
            take(tex, f"textures/attachment/{aid}.png")
            if fix:
                files[f"assets/smpguns/geo/attachment/{aid}.json"] = finish_model(z.read(geo), fix)
        if slot in names:
            take(slot, f"textures/item/attachment/{aid}.png")
            files[f"assets/smp/items/attachment/{aid}.json"] = json.dumps(
                {"model": {"type": "minecraft:model", "model": f"smp:item/attachment/{aid}"}}).encode()
            files[f"assets/smp/models/item/attachment/{aid}.json"] = json.dumps(
                {"parent": "minecraft:item/generated", "textures": {"layer0": f"smpguns:item/attachment/{aid}"}}).encode()
        keep = {k: d[k] for k in ("zoom", "scope", "sight", "fov", "muzzle_flash_offset", "idle_scope_height_adjust",
                                  "views", "views_fov", "laser", "adapter", "show_mount", "show_muzzle", "scope_lens",
                                  "text_show") if k in d and k not in fix.get("drop_keys", [])}
        info[aid] = {"type": index["type"], "sort": index.get("sort", 0), "model": has_model, **keep}
        data = f"assets/tacz/custom/tacz_default_gun/data/tacz/data/attachments/{aid}_data.json"
        if data in names:
            info[aid]["data"] = loose_json(z.read(data))             # extended_mag_level, modifiers (a guide for ours)
    files["assets/smpguns/attachments.json"] = json.dumps(info, sort_keys=True).encode()
    allow_root = "assets/tacz/custom/tacz_default_gun/data/tacz/tacz_tags/attachments/allow_attachments/"
    for tid in set(roster["guns"].values()):
        if f"{allow_root}{tid}.json" in names:
            ids = []
            for e in loose_json(z.read(f"{allow_root}{tid}.json")):
                ids += tags.get(e[1:].split(":", 1)[-1], []) if e.startswith("#") else [e.split(":", 1)[-1]]
            # parts of the gun itself (its OEM stocks, covers) show by default, they aren't picked in the menu
            meta.setdefault(tid, {})["attachments"] = sorted({i for i in ids if i in info and not (
                info[i].get("adapter") and not info[i]["model"])})
    # the server's copy (ids, types, extended-mag levels, allow lists: no art), committed so the plugin builds without
    # the TaCZ jar; ours = theirs is checked by GunsmithRulesTest-style tests
    ours = {tid: our for our, tid in roster["guns"].items()}
    lines = ["# GENERATED by tools/guns_pack.py from the pinned TaCZ jar: attachment ids/types and which fit which gun.",
             "# Don't edit by hand (rerun the tool). Stats are ours: config.yml guns.attachments.", "types:"]
    for aid in sorted(info):
        if info[aid].get("adapter") and not info[aid]["model"]:
            continue
        lvl = (info[aid].get("data") or {}).get("extended_mag_level", 0)
        lines.append(f"  {aid}: {info[aid]['type']}" + (f"/{lvl}" if lvl else ""))
    # thermal sights: what their display shows (scope_lens.vision_mode), for the menu's "+ White Hot Thermal Imaging"
    lines.append("vision:")
    for aid in sorted(info):
        mode = (info[aid].get("scope_lens") or {}).get("vision_mode") or "NORMAL"
        if mode != "NORMAL" and not (info[aid].get("adapter") and not info[aid]["model"]):
            lines.append(f"  {aid}: {mode}")
    lines.append("allow:")
    for tid in sorted(t for t in meta if ours.get(t)):
        lines.append(f"  {ours[tid]}: [{', '.join(meta[tid].get('attachments', []))}]")
    SERVER_DATA.write_text("\n".join(lines) + "\n")
    print(f"guns_pack: {len(info)} attachments")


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
    anims: dict[str, bytes] = {}       # TaCZ gun id -> its animation file (for sound aliases below)
    meta: dict[str, dict] = {}         # TaCZ gun id -> what SmpGuns needs beyond the display: shell, action, ejection
    data_dir = "assets/tacz/custom/tacz_default_gun/data/tacz/data/guns/"
    acts: dict[str, dict] = {}         # our gun id -> its action timings (the server's copy; it tells the client)
    scripts = {"default_state_machine_v2"}
    for our, tid in sorted(roster["guns"].items()):
        display = take(f"{PACK}display/guns/{tid}_display.json", f"display/{tid}.json")
        d = json.loads(re.sub(r"(?m)^\s*//.*$", "", display.decode("utf-8")))
        res = lambda rid, folder, ext: f"{PACK}{folder}{rid.split(':', 1)[1]}{ext}"   # tacz:gun/x -> <folder>gun/x<ext>
        take(res(d["model"], "geo_models/", ".json"), f"geo/{tid}.json")
        anim = take(res(d["animation"], "animations/", ".animation.json"), f"anim/{tid}.json")
        anims[tid] = anim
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
        data = loose_json(z.read(f"{data_dir}{tid}_data.json")) if f"{data_dir}{tid}_data.json" in names else {}
        m = meta.setdefault(tid, {})
        m["bolt"] = data.get("bolt", "closed_bolt")            # manual_action: the bolt/pump cycles after each shot
        params = d.get("state_machine_param") or {}
        acts[our] = actions(data)
        m["script"] = d.get("state_machine", "tacz:default_state_machine_v2").split(":", 1)[1]
        scripts.add(m["script"])
        m["params"] = params
        m["can_slide"] = data.get("can_slide", True)
        builtin = data.get("builtin_attachments") or {}       # parts shown while their slot is empty
        part = lambda v: v if isinstance(v, str) else v.get("display_attachment") or v.get("default_attached")
        m["default_parts"] = {k: part(v).split(":", 1)[1] for k, v in builtin.items() if part(v)}
        if m["bolt"] == "manual_action" and "bolt_shell_ejecting_time" in params:
            m["eject"], m["eject_s"] = "bolt", params["bolt_shell_ejecting_time"]   # the case flies out mid-cycle
        else:
            m["eject"] = "none" if tid in roster.get("no_eject", []) else "shot"
        # the ejected shell: the gun's own shell model, else its ammo's (TaCZ ShellRender's order)
        if isinstance(d.get("shell"), dict):
            model, texture = d["shell"].get("model"), d["shell"].get("texture")
            if not (model and texture):
                ammo = data.get("ammo")
                ad = f"{PACK}display/ammo/{ammo.split(':', 1)[1]}_display.json" if ammo else None
                if ad in names:
                    sh = loose_json(z.read(ad)).get("shell") or {}
                    model, texture = sh.get("model"), sh.get("texture")
            if model and texture:
                gm, tx = res(model, "geo_models/", ".json"), res(texture, "textures/", ".png")
                if gm in names and tx in names:
                    gname, tname = model.split(":", 1)[1].rsplit("/", 1)[-1], texture.split(":", 1)[1].rsplit("/", 1)[-1]
                    take(gm, f"geo/shell/{gname}.json")
                    take(tx, f"textures/shell/{tname}.png")
                    m["shell"] = {"geo": gname, "texture": tname}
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
    attachments(z, names, files, roster, take, meta)
    todo = sorted(scripts)
    while todo:                        # the scripts, and every one they `require`
        name = todo.pop()
        src = take(f"{PACK}scripts/{name}.lua", f"lua/{name}.lua").decode("utf-8")
        for dep in re.findall(r'require\("tacz_([a-z0-9_]+)"\)', src):
            if f"assets/smpguns/lua/{dep}.lua" not in files:
                todo.append(dep)
    files["assets/smpguns/ads.json"] = z.read(f"{PACK}ads_presets/renew.json") if f"{PACK}ads_presets/renew.json" in names else b"{}"
    lines = ["# GENERATED by tools/guns_pack.py from the pinned TaCZ jar: what each gun's actions take (ms; reload: s) and",
             "# which rules it follows (docs/GUNS-PLAN.md § Actions). Don't edit by hand. Balance is ours: config.yml.", "guns:"]
    for our in sorted(acts):
        lines.append(f"  {our}: {json.dumps(acts[our])}")
    SERVER_ACTIONS.write_text("\n".join(lines) + "\n")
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
    sound_aliases(anims, events, roster, meta)
    files["assets/smpguns/roster.json"] = json.dumps(roster["guns"], sort_keys=True).encode()   # ours: id -> TaCZ id
    files["assets/smpguns/meta.json"] = json.dumps(meta, sort_keys=True).encode()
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
