#!/usr/bin/env python3
"""Build the client's car pack (smp-cars.zip) from the pinned Immersive Vehicles packs. docs/CARS-PLAN.md § Pack

    python3 -I tools/cars_pack.py [build] [out.zip]   default client/cars/smp-cars.zip (gitignored)
    python3 -I tools/cars_pack.py survey              every road vehicle in both packs: polygons, textures, sounds, size
    python3 -I tools/cars_pack.py preview out_dir     depth-buffered, textured pictures of the launch set (numpy, Pillow)

PERMISSION (binding, owner 2026-12-21): the IV packs are all rights reserved. Their authors (DonBruce64, Mr_Mulle)
allowed use on this PRIVATE server only: the pack this script writes stays gitignored, is only served behind the Discord
login, is never published as a mod or pack, and credits them (CREDITS.txt inside the pack). Never commit anything this
script reads or writes except client/cars.json (pins, no assets).

The IV pack format is read from its data and its public wiki (Pack-Making-JSON-*). Some exact rules the wiki leaves
open (the edges of blink cycles, how clamps and scaling apply, the order inside variable modifiers, how dashboard gauges
are laid out and lit, what ambient temperature is) were taken from reading IV's source: those parts are our own Python,
written after reading it, with the permission of IV's authors DonBruce64 and Mr_Mulle (owner, 2026-12-21: private server
only; no code of theirs is copied here). Textures, models' geometry and sounds are copied unmodified; the JSON describing each car
is our own intermediate format (docs/CARS-PLAN.md § Pack), translated from IV's vehicle and part definitions.

The jars are untrusted data: they are read in-process as zip archives (nothing is extracted or executed); run with -I.
"""
import hashlib
import io
import json
import math
import re
import struct
import sys
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CONFIG = ROOT / "client" / "cars.json"
CACHE = Path.home() / ".cache" / "smp-cars"
FIXED = (1980, 1, 1, 0, 0, 0)
FORMAT = 1
NS = "smpcars"

# ---------------------------------------------------------------------------------------------------------------- JSON
_TOK = re.compile(r'("(?:[^"\\]|\\.)*")|//[^\n]*|/\*.*?\*/|(?<![\w.])(-?)0+(\d)', re.S)


def loose_json(blob) -> dict:
    """IV's JSON is read leniently (Gson): // and /* */ comments, trailing commas, numbers with leading zeros (00)."""
    text = blob.decode("utf-8-sig") if isinstance(blob, bytes) else blob
    text = _TOK.sub(lambda m: m.group(1) if m.group(1) is not None else (m.group(2) + m.group(3) if m.group(3) else ""), text)
    return json.loads(re.sub(r",(\s*[}\]])", r"\1", text), strict=False)


# --------------------------------------------------------------------------------------------------------- the sources
LOCAL = ROOT / "client" / "cars.local.json"


def config(local: Path | None = None) -> dict:
    """client/cars.json (tracked: pins, our ids and names) + client/cars.local.json (private: the upstream vehicle each
    id is built from). Without the private file the launch entries have no `source` and building stops."""
    cfg = json.loads(CONFIG.read_text())
    local = local or LOCAL
    cfg["private"] = local.is_file()
    if cfg["private"]:
        priv = json.loads(local.read_text())
        cfg["road"] = priv.get("road", [])
        for e in cfg["launch"]:
            e.update(priv.get("cars", {}).get(e["id"], {}))
    else:
        cfg["road"] = []
    return cfg


def need_private(cfg: dict):
    missing = [e["id"] for e in cfg["launch"] if not e.get("source")]
    if not cfg.get("private") or missing:
        sys.exit(f"cars_pack: {LOCAL.relative_to(ROOT)} is missing" + (f" or lacks {', '.join(missing)}" if cfg.get("private") else "")
                 + ": it maps each car id to its Immersive Vehicles vehicle (shape: client/cars.example.json; "
                 "private, never commit it)")


class Packs:
    """Both pinned jars, by IV pack id (namespace)."""

    def __init__(self, cfg: dict, cache: Path = CACHE, fetch: bool = True):
        self.zips = {}
        for ns, src in cfg["sources"].items():
            path = cache / f"{ns}-{src['version_id']}.jar"
            if not path.is_file() or hashlib.sha512(path.read_bytes()).hexdigest() != src["sha512"]:
                if not fetch:
                    raise FileNotFoundError(path)
                cache.mkdir(parents=True, exist_ok=True)
                print(f"downloading {src['url']}", flush=True)
                data = urllib.request.urlopen(urllib.request.Request(src["url"], headers={"User-Agent": "smp-cars-pack/1"})).read()
                if hashlib.sha512(data).hexdigest() != src["sha512"]:
                    sys.exit(f"cars_pack: {ns} checksum mismatch")
                path.write_bytes(data)
            self.zips[ns] = zipfile.ZipFile(path)
        self.names = {ns: set(z.namelist()) for ns, z in self.zips.items()}

    def has(self, ns: str, rel: str) -> bool:
        return ns in self.names and f"assets/{ns}/{rel}" in self.names[ns]

    def read(self, ns: str, rel: str) -> bytes:
        return self.zips[ns].read(f"assets/{ns}/{rel}")

    def size(self, ns: str, rel: str) -> int:
        return self.zips[ns].getinfo(f"assets/{ns}/{rel}").file_size


def split_ref(ref: str) -> tuple[str, str]:
    ns, _, name = ref.partition(":")
    return ns, name


def find_def(packs: Packs, ref: str, kind: str):
    """'ns:name' -> (ns, base name, subName, definition dict). A part ref may carry a sub-definition suffix
    (mtsofficialpack:wheellarge_whitewall = wheellarge with subName _whitewall). None for parts outside our packs
    (IV's own mts:invisible_* helpers)."""
    ns, name = split_ref(ref)
    if ns not in packs.zips:
        return None
    if packs.has(ns, f"jsondefs/{kind}/{name}.json"):
        return ns, name, "", loose_json(packs.read(ns, f"jsondefs/{kind}/{name}.json"))
    for cut in range(len(name) - 1, 0, -1):
        if name[cut] == "_" and packs.has(ns, f"jsondefs/{kind}/{name[:cut]}.json"):
            d = loose_json(packs.read(ns, f"jsondefs/{kind}/{name[:cut]}.json"))
            if any(x.get("subName") == name[cut:] for x in d.get("definitions", [])):
                return ns, name[:cut], name[cut:], d
    return None


# -------------------------------------------------------------------------------------------------------------- models
def parse_obj(text: str) -> dict:
    """Wavefront OBJ -> {object name: {"v": [x,y,z,...], "uv": [u,v,...], "n": [...], "i": [tri indices]}}.
    Polygons are fanned into triangles; vertices are shared per object by their (position, uv, normal) triple."""
    pos, tex, nor = [], [], []
    objects, cur = {}, None
    for line in text.splitlines():
        parts = line.split()
        if not parts:
            continue
        tag = parts[0]
        if tag == "v":
            pos.append(tuple(float(x) for x in parts[1:4]))
        elif tag == "vt":
            tex.append((float(parts[1]), float(parts[2]) if len(parts) > 2 else 0.0))
        elif tag == "vn":
            nor.append(tuple(float(x) for x in parts[1:4]))
        elif tag in ("o", "g"):
            name = line[len(tag):].strip()
            cur = objects.setdefault(name, {"v": [], "uv": [], "n": [], "i": [], "_k": {}})
        elif tag == "f":
            if cur is None:
                cur = objects.setdefault("", {"v": [], "uv": [], "n": [], "i": [], "_k": {}})
            idx = []
            for c in parts[1:]:
                f = c.split("/")
                vi = int(f[0]); ti = int(f[1]) if len(f) > 1 and f[1] else 0; ni = int(f[2]) if len(f) > 2 and f[2] else 0
                vi = vi - 1 if vi > 0 else len(pos) + vi
                ti = (ti - 1 if ti > 0 else len(tex) + ti) if ti else -1
                ni = (ni - 1 if ni > 0 else len(nor) + ni) if ni else -1
                key = (vi, ti, ni)
                k = cur["_k"].get(key)
                if k is None:
                    k = cur["_k"][key] = len(cur["v"]) // 3
                    cur["v"].extend(round(x, 5) for x in pos[vi])
                    cur["uv"].extend(round(x, 5) for x in (tex[ti] if ti >= 0 else (0.0, 0.0)))
                    cur["n"].extend(round(x, 4) for x in (nor[ni] if ni >= 0 else (0.0, 1.0, 0.0)))
                idx.append(k)
            for j in range(1, len(idx) - 1):
                cur["i"].extend((idx[0], idx[j], idx[j + 1]))
    for o in objects.values():
        del o["_k"]
    return {k: v for k, v in objects.items() if v["i"]}


def tris(mesh: dict) -> int:
    return sum(len(o["i"]) // 3 for o in mesh.values())


# ---------------------------------------------------------------------------------------------------------- animations
# Variables our client provides at run time (IV names, docs/CARS-PLAN.md § Pack). Everything else is folded at build time.
RUNTIME = {
    "speed", "rudder", "body_roll", "body_pitch", "throttle", "brake", "p_brake", "horn", "headlight",
    "left_turn_signal", "right_turn_signal", "engines_running", "damage_totaled", "rain_strength", "ground_rotation",
    "ground_rotation_normalized", "door",
    "engine_running", "engine_rpm", "engine_rpm_percent", "engine_rpm_percent_safe", "engine_rpm_percent_revlimit",
    "engine_gear", "engine_gearshift", "engine_reversed", "engine_sin", "engine_cos", "engine_starter",
    "engine_magneto", "engine_rotation", "engine_driveshaft_rotation", "engine_driveshaft_sin", "engine_driveshaft_cos",
    "engine_clutch_upshift", "engine_clutch_downshift", "engine_revlimit_backfire", "engine_gearshift_hvertical",
    "engine_gearshift_hhorizontal",
    "cycle", "electric_power", "vertical_speed", "terrain_distance", "random", "fuel", "fuel_percent",
    # per part instance (the same part model sits in several slots): set by the client from the slot
    "part_ismirrored", "part_isonfront", "part_isspare", "seat_occupied",
    # engine state and events, wheel contact, motion (wiki Pack-Making-JSON-Animation-Variables)
    "engine_powered", "engine_temp", "engine_backfired", "engine_badshift", "ground_onground", "velocity",
    "acceleration", "lateral_acceleration", "tick", "slip_degrees", "turn_indicator", "snowfall_strength",
    "engine_temp_ambient", "slip", "ground_angular_velocity", "time", "pitch", "roll", "engine_hours", "engine_rpm_safe",
}
# The packs' frost build-up reads `temp_ambient`, which IV never defines (so there it is 0 and frosts every parked car,
# in any biome, in minutes). Its numbers are degrees C with the turning point at 6: the engine's ambient temperature.
ALIAS = {"temp_ambient": "engine_temp_ambient"}
DEFAULTS = {"engine_temp_ambient": 25.0}       # a variable nobody set: 0, except these (in IV: 25 * biome temperature + 5)
DOOR = re.compile(r"^door_[a-z]+(?:_\d+)?$")   # door_X_N: door X of the part in slot N
SURFACE = re.compile(r"^(?:terrain_|ground_)?blockmaterial_[a-z]+$")   # 1 when the block under the car/wheel is that material
PISTON = re.compile(r"^engine_piston_(\d+)_(\d+)_(\d+)_(crank|cam)(?:_(\d+))?$")   # 1 while the crank is in sector X of Y
CYCLE = re.compile(r"^(\d+)_(\d+)_(\d+)_cycle$")
NUMBERED = re.compile(r"^(.*?)_(\d+)$")
OPS = {"rotation": "rot", "translation": "move", "scaling": "scale", "visibility": "show", "inhibitor": "stop",
       "activator": "go"}
TIMING = {"duration": "dur", "forwardsDelay": "fdelay", "reverseDelay": "rdelay", "forwardsEasing": "ease_f",
          "reverseEasing": "ease_r", "skipForwardsMovement": "skip_f", "skipReverseMovement": "skip_r",
          "forwardsStartSound": "snd_fs", "forwardsEndSound": "snd_fe", "reverseStartSound": "snd_rs",
          "reverseEndSound": "snd_re"}


# IV client config switches the packs test, and the value we build with
IV_CONFIG = {"config_innerwindows": 1.0}    # the packs' glass seen from inside (wound the other way): on


class Fold:
    """Build-time values of the variables we don't simulate, and a log of what was folded."""

    def __init__(self, present: set[int], keep=frozenset()):
        self.present = present          # 1-based part slots that hold a part in our build
        self.keep = frozenset(keep)     # variables the JSON's own variable modifiers compute (run time)
        self.folded = {}                # variable -> value used

    def static(self, name: str) -> float:
        m = NUMBERED.match(name)
        if m and m.group(1) == "part_present":
            v = 1.0 if int(m.group(2)) in self.present else 0.0
        elif name in IV_CONFIG:
            v = IV_CONFIG[name]
        else:
            v = 0.0                     # config_*, mud/frost overlays, cursor/interaction, sirens, custom switches: off
        self.folded[name] = v
        return v


def variable(raw: str, keep: frozenset = frozenset()):
    """IV variable -> (our runtime name or None, slot index or None, extra params or None). `keep`: the variables the
    car's own variable modifiers compute (evaluated by the client from car.json `modifiers`). A part's `parent_X`
    reads the vehicle's X."""
    name = raw.lstrip("!")
    name = ALIAS.get(name, name)
    if name.startswith("parent_") and name not in keep:
        inner, idx, extra = variable(name[len("parent_"):], keep)
        return (f"parent_{inner}" if inner in keep and inner not in RUNTIME else inner), idx, extra
    if name in keep:
        return name, None, None
    m = CYCLE.match(name)
    if m:
        return "cycle", None, [int(m.group(1)), int(m.group(2)), int(m.group(3))]
    m = PISTON.match(name)
    if m:
        return "engine_piston", int(m.group(5)) if m.group(5) else None, [int(m.group(1)), int(m.group(2)),
                                                                          int(m.group(3)), m.group(4)]
    if DOOR.match(name) or SURFACE.match(name):
        return name, None, None
    m = NUMBERED.match(name)
    if m and m.group(1) in RUNTIME and m.group(1).startswith("engine_"):
        return m.group(1), int(m.group(2)), None
    if name in RUNTIME:
        return name, None, None
    return None, None, None


def translate(anims, fold: Fold, engines: int = 1, blend: bool = False, keep: frozenset = frozenset()):
    """IV animation list -> (our ops, hidden). Ops keep IV's semantics (wiki Pack-Making-JSON-Animations): rot/move/scale
    = value * axis + offset, clamped (clamp_amount: a clamp of 0 is no clamp), show/stop/go = active when
    clampMin <= value <= clampMax ("blend": visibility fades between the clamps). A variable we don't simulate becomes
    "const"; a const visibility that can be decided before any stop/go is folded away (or hides the object)."""
    ops, gated = [], False
    keep = keep or fold.keep
    for a in anims or []:
        op = OPS.get(a.get("animationType"))
        if op is None:
            continue
        raw = a.get("variable", "")
        inv, absolute = raw.startswith("!"), bool(a.get("absolute"))
        name, idx, cyc = variable(raw, keep)
        if name and name.startswith("engine_") and idx and idx > engines:
            name = None                 # a second engine we don't have
        lo, hi = float(a.get("clampMin", 0.0)), float(a.get("clampMax", 0.0))
        o = {"op": op}
        if name:
            o["var"] = name
            if cyc and name == "cycle":
                o["cycle"] = cyc
            elif cyc:
                o["piston"] = cyc
        else:
            v = fold.static(raw.lstrip("!"))
            if inv:
                v = 1.0 if v == 0 else 0.0
            if absolute:
                v = abs(v)
            if op == "show" and not gated:
                if blend and hi > lo:
                    alpha = min(1.0, max(0.0, (v - lo) / (hi - lo)))
                    if alpha <= 0.0:
                        return ops, True
                    if alpha >= 1.0:
                        continue
                elif lo <= v <= hi:
                    continue
                else:
                    return ops, True
            if op in ("rot", "move") and v == 0 and not a.get("offset") and lo <= 0 <= hi:
                continue                # moves nothing
            o["const"] = v
            inv = absolute = False
        if inv:
            o["inv"] = True
        if absolute:
            o["abs"] = True
        if op in ("rot", "scale") and "centerPoint" in a:
            o["center"] = a["centerPoint"]
        if op in ("rot", "move", "scale"):
            o["axis"] = a.get("axis", [0, 0, 0])
            if a.get("offset"):
                o["offset"] = a["offset"]
        if lo or hi:
            o["min"], o["max"] = lo, hi
        for k, short in TIMING.items():
            if k in a:
                o[short] = a[k]
        if a.get("inverted"):
            o["inverted"] = True
        if op in ("stop", "go"):
            gated = True
        ops.append(o)
    return ops, False


# -------------------------------------------------------------------------------------------------------------- a car
SOUND_KEEP = ("minDistance", "minDistanceVolume", "middleDistance", "middleDistanceVolume", "maxDistance",
              "maxDistanceVolume", "looping", "isInterior", "isExterior", "pos", "conicalAngle", "conicalVector",
              "forceSound", "canPlayOnPartialTicks", "forwardsDelay", "reverseDelay")
LIGHT_KEEP = ("color", "emissive", "covered", "isElectric", "isBeam")
COMPONENT_KEEP = ("pos", "axis", "flareHeight", "flareWidth", "beamDiameter", "beamLength", "isDynamicLight",
                  "beamIntensity", "beamSoftness", "lightReach", "lightAngle", "bloomIntensity", "lightBeamLength")


def kind(name: str, lights: set[str]) -> str:
    """window = IV's auto-mapped glass (untextured); glass = the packs' own textured glass, named "wlndow" (lowercase L)
    on purpose so IV does not replace it with its glass: drawn like any solid object (alpha cut-out, no blending)."""
    low = name.lower()
    if "window" in low:
        return "window"
    if "wlndow" in low:
        return "glass"
    if name in lights or name.startswith("&"):
        return "light"
    if "translucent" in low:
        return "translucent"
    return "solid"


def modifiers_of(mods, fold: Fold, engines: int) -> list[dict]:
    """IV variableModifiers (wiki Pack-Making-JSON-Variable-Modifiers), evaluated by the client every tick in this
    order: start from the variable's current value (setValue replaces it, addValue adds), apply the ops (move: axis x
    multiplies by x*V, y adds y*V, z sets z*V, x+y: C*(xV)^y, y+z: C+(yV)^z; rot: C *= x sin(V+X) + y cos(V+Y) +
    z tan(V+Z), `inverted` = the inverse functions; show false = the modifier does nothing this tick; stop/go as in
    animations), then clamp to min/max."""
    out = []
    for m in mods or []:
        if "variable" not in m:
            continue
        ops, _ = translate(m.get("animations"), fold, engines)
        d = {"var": m["variable"]}
        for k, short in (("setValue", "set"), ("addValue", "add"), ("minValue", "min"), ("maxValue", "max")):
            if k in m:
                d[short] = m[k]
        if ops:
            d["ops"] = ops
        delta = delta_inputs(d)
        if delta:
            d["delta"] = delta
        out.append(d)
    return out


def delta_inputs(m: dict) -> list[str]:
    """The lean inputs a modifier sums (docs/CARS-PLAN.md § Pack, `modifiers`, "delta"). The client feeds the true
    values, and the direct readers (the mirror ornament's pull) want exactly those. A modifier that adds an input
    every tick with no set value, no term of its own and no op that sets the result (`sideways_movement_math`) would sum
    the true value without bound, so it reads the input's change since last tick and its sum follows the true value.
    Not for other inputs: the odometer sums `speed` and must accumulate."""
    ops = m.get("ops") or []
    if m.get("set") or any(o.get("var") == m["var"] for o in ops):
        return []
    if any(o["op"] == "move" and not (o.get("axis") or [0])[0] and not (list(o.get("axis", [])) + [0, 0])[1]
           and (list(o.get("axis", [])) + [0, 0, 0])[2] for o in ops):
        return []                                       # a z-only move sets the result: nothing accumulates
    return [v for v in LEAN_INPUTS if any(o.get("var") == v for o in ops)]


def objects_of(mesh: dict, rendering: dict, fold: Fold, engines: int, stats: dict) -> list[dict]:
    """The model's objects with their kind, parent and translated animations; objects that are always hidden in our
    build (mud/frost overlays, police light bars, interaction outlines) are left out."""
    anim = {a["objectName"]: a for a in rendering.get("animatedObjects", []) if "objectName" in a}
    lights = {l["objectName"] for l in rendering.get("lightObjects", []) if "objectName" in l}
    out = []
    for name in sorted(mesh):
        a = anim.get(name, {})
        blend = bool(a.get("blendedAnimations"))
        ops, hidden = translate(a.get("animations"), fold, engines, blend)
        if hidden:
            stats["hidden_objects"] = stats.get("hidden_objects", 0) + 1
            continue
        o = {"name": name, "kind": kind(name, lights), "mesh": name}
        if a.get("applyAfter"):
            o["after"] = a["applyAfter"]
        if blend:
            o["blend"] = True
        if ops:
            o["ops"] = ops
        out.append(o)
    return out


def lights_of(rendering: dict, fold: Fold, engines: int, keep: set[str]) -> list[dict]:
    out = []
    for l in rendering.get("lightObjects", []):
        if l.get("objectName") not in keep:
            continue
        ops, hidden = translate(l.get("brightnessAnimations"), fold, engines)
        if hidden:
            continue
        d = {"object": l["objectName"], **{k: l[k] for k in LIGHT_KEEP if k in l}}
        if l.get("applyAfter"):
            d["after"] = l["applyAfter"]
        if ops:
            d["brightness"] = ops
        comps = [{k: c[k] for k in COMPONENT_KEEP if k in c} for c in l.get("blendableComponents", [])]
        if comps:
            d["components"] = comps
        out.append(d)
    return out


INSTRUMENT_SHEET = 1024     # IV: every instrument sheet is 1024 x 1024 px; component regions are in its pixels
INSTRUMENT_LAYER = 0.001 / 16      # blocks between two components of a gauge in IV (RenderableVertices.Z_BUFFER_OFFSET)


def instruments_of(packs: Packs, slots, fold: Fold, engines: int, files: dict) -> tuple[list[dict], dict]:
    """(the gauges in their dashboard slots, {instrument key: definition}) of a car's IV `instruments` section. A slot
    IV ships empty (no defaultInstrument) keeps `instrument: null`. Schema: docs/CARS-PLAN.md § Pack, Instruments."""
    out, defs = [], {}
    for i, sl in enumerate(slots or []):
        ops, hidden = translate(sl.get("animations"), fold, engines)
        if hidden:
            continue
        s = {"slot": i, "pos": sl["pos"], "rot": sl.get("rot", [0, 0, 0]), "scale": sl.get("scale", 1.0), "instrument": None,
             "hud": {"x": sl.get("hudX", 0), "y": sl.get("hudY", 0), "scale": sl.get("hudScale", 1.0),
                     "panel": bool(sl.get("placeOnPanel"))}}
        if sl.get("optionalPartNumber"):
            s["engine"] = sl["optionalPartNumber"]
        if sl.get("applyAfter"):
            s["after"] = sl["applyAfter"]
        if ops:
            s["ops"] = ops
        ref = sl.get("defaultInstrument")
        if ref:
            s["instrument"] = key = part_key(ref, "instrument")
            if key not in defs:
                defs[key] = instrument_def(packs, ref, engines, files)
        out.append(s)
    return out, defs


def instrument_def(packs: Packs, ref: str, engines: int, files: dict) -> dict:
    found = find_def(packs, ref, "instruments")
    if not found:
        sys.exit(f"cars_pack: a dashboard slot asks for an instrument our packs don't have ({ref})")
    ns, _, _, d = found
    rel = f"textures/{d.get('textureName') or 'instruments.png'}"
    tex = f"instruments/{hashlib.sha1(packs.read(ns, rel)).hexdigest()[:12]}.png"
    files[f"assets/{NS}/{tex}"] = (ns, rel)
    comps, fold = [], Fold(set())
    for c in d["components"]:
        ops, hidden = translate(c.get("animations"), fold, engines)
        if hidden:
            continue
        # IV: a scale of 0 or none means 1
        o = {"center": [c.get("xCenter", 0), c.get("yCenter", 0)], "scale": c.get("scale") or 1.0}
        t = c.get("textObject")
        if t:
            raw = t["variableName"]
            name, _, _ = variable(raw, frozenset({"odometer"}))
            if not name:
                sys.exit(f"cars_pack: instrument {ref} prints a variable we don't have ({raw})")
            o["text"] = {"var": name, "factor": t.get("variableFactor", 0.0), "offset": t.get("variableOffset", 0.0),
                         "format": t["variableFormat"], "pos": t.get("pos", [0, 0, 0])[:2], "scale": t.get("scale", 1.0),
                         "align": ("center", "left", "right")[t.get("renderPosition", 0)], "color": t.get("color", "FFFFFF")}
        else:
            o["tex"] = [c["textureXCenter"], c["textureYCenter"], c["textureWidth"], c["textureHeight"]]
        for k, short in (("rotateWindow", "rotate_window"), ("extendWindow", "extend_window"),
                         ("moveComponent", "move_component"), ("lightUpTexture", "lights_up"), ("alwaysLit", "always_lit"),
                         ("overlayTexture", "overlay")):
            if c.get(k):
                o[short] = True
        if ops:
            o["ops"] = ops
        comps.append(o)
    out = {"name": d.get("general", {}).get("name", ""), "texture": tex, "components": comps}
    if fold.folded:
        out["folded"] = dict(sorted(fold.folded.items()))
    return out


def is_seat(typ: str, slot: dict, part: str | None) -> bool:
    """A slot someone can ride in: a seat slot with a part in it (a seat model, or IV's built-in invisible seat, as on
    the quad) that stands upright. Left out: the saloons' trunk slot, a permanent built-in standing seat laid on its side
    (rot -90/-90), which would put a rider lying in the closed, dark trunk."""
    rx, _, rz = (list(slot.get("rot") or [0, 0, 0]) + [0, 0, 0])[:3]
    return typ.startswith("seat") and bool(part) and abs(rx) < 30 and abs(rz) < 30


def is_trunk_seat(typ: str, slot: dict, part: str | None) -> bool:
    """The saloons' joke place: a seat slot with a part that is laid on its side, so the rider lies down (in the trunk)."""
    return typ.startswith("seat") and bool(part) and not is_seat(typ, slot, part)


def trunk_seat_of(slots, objects: list[dict]) -> dict | None:
    """car.json `trunk_seat` (docs/CARS-PLAN.md § Pack): the lying place, and the lid that opens onto it (the object
    turned by a door variable with "trunk" in its name)."""
    found = [(i, p, part) for i, typ, p, part in slots if is_trunk_seat(typ, p, part)]
    if not found:
        return None
    if len(found) > 1:
        sys.exit(f"cars_pack: more than one lying seat slot ({[i for i, _, _ in found]}); only one trunk seat is supported")
    i, p, part = found[0]
    lid = next(((o["name"], op["var"]) for o in objects for op in o.get("ops", [])
                if op["op"] == "rot" and op.get("var", "").startswith("door") and "trunk" in op["var"]), None)
    if not lid:
        sys.exit(f"cars_pack: a lying seat (slot {i}) but no trunk lid opened by a door variable")
    out = {"slot": i, "pos": p.get("pos", [0, 0, 0]), "rot": p.get("rot", [0, 0, 0]), "part": part,
           "lid": lid[0], "lid_var": lid[1]}
    for k, short in (("partScale", "scale"), ("applyAfter", "after")):
        if k in p:
            out[short] = p[k]
    return out


def sounds_of(rendering: dict, fold: Fold, engines: int, owner: str, files: dict, packs: Packs, missing: set) -> list[dict]:
    out = []
    for s in rendering.get("sounds", []):
        active, hidden = translate(s.get("activeAnimations"), fold, engines)
        if hidden:
            continue
        names = s.get("soundVariations") or [s["name"]]
        shipped = []
        for n in names:
            ns, path = split_ref(n)
            if packs.has(ns, f"sounds/{path}.ogg"):
                files[f"assets/{NS}/sounds/{ns}/{path}.ogg"] = (ns, f"sounds/{path}.ogg")
                shipped.append(f"{ns}/{path}")
            else:
                missing.add(n)
        if not shipped:
            continue
        d = {"owner": owner, "sounds": shipped, **{k: s[k] for k in SOUND_KEEP if k in s}}
        if active:
            d["active"] = active
        for key, short in (("volumeAnimations", "volume"), ("pitchAnimations", "pitch")):
            ops, _ = translate(s.get(key), fold, engines)
            if ops:
                d[short] = ops
        out.append(d)
    return out


def texture(packs: Packs, ns: str, folder: str, name: str):
    rel = f"textures/{folder}/{name}.png"
    return (ns, rel) if packs.has(ns, rel) else None


def png_size(blob: bytes) -> tuple[int, int]:
    return int.from_bytes(blob[16:20], "big"), int.from_bytes(blob[20:24], "big")


def entry_of(cfg: dict, ref_or_entry) -> dict:
    """A launch entry {id, name, source, wheel?, seat?}, or a bare IV ref (survey) made into one."""
    if isinstance(ref_or_entry, dict):
        return ref_or_entry
    return {"id": split_ref(ref_or_entry)[1], "name": None, "source": ref_or_entry}


def part_key(ref: str, typ: str) -> str:
    """Our neutral file name for an installed part (IV part names can carry real brands)."""
    return f"{typ}_{hashlib.sha1(ref.encode()).hexdigest()[:8]}"


def mesh_bin(mesh: dict) -> tuple[dict, bytes]:
    """Binary mesh: per object, little-endian float32 positions (xyz), uvs (uv) and normals (xyz), then uint16 triangle
    indices, each block 4-byte aligned. Header: {object: {verts, tris, pos, uv, n, i}} (byte offsets)."""
    head, buf = {}, bytearray()
    for name in sorted(mesh):
        m = mesh[name]
        nv = len(m["v"]) // 3
        if nv > 65535:
            raise ValueError(f"{name}: {nv} vertices do not fit uint16 indices")
        h = {"verts": nv, "tris": len(m["i"]) // 3}
        if m.get("L"):
            h["layers"] = [m["L"].count(k) for k in range(max(m["L"]) + 1)]   # triangles per layer, in index order
        for key, fmt, vals in (("pos", "f", m["v"]), ("uv", "f", m["uv"]), ("n", "f", m["n"]), ("i", "H", m["i"])):
            h[key] = len(buf)
            buf += struct.pack(f"<{len(vals)}{fmt}", *vals)
            buf += b"\0" * (-len(buf) % 4)
        head[name] = h
    return head, bytes(buf)


def set_layers(m: dict, tri_layers: dict):
    """Reorder an object's triangles by layer (stable) and record the layer of each ("L")."""
    old = m.get("L") or [0] * (len(m["i"]) // 3)
    lay = [max(old[k], tri_layers.get(k, 0)) for k in range(len(old))]
    order = sorted(range(len(lay)), key=lambda k: lay[k])
    m["i"] = [m["i"][3 * k + c] for k in order for c in range(3)]
    m["L"] = [lay[k] for k in order]
    if not any(m["L"]):
        del m["L"]


MIPS = 4                        # the client's mip levels below the full size, at most (SmpCarTexture.MIPS)
_MIPS: dict = {}                # mip chains by texture source (jar entry or the bytes' sha1), for the whole run


def mip_half(src):
    """One coarser mip level, exactly as the client builds it (SmpCarTexture.half and .mean): each texel from the 2 x 2
    below it (the last row/column repeated on an odd size). Drawn (alpha >= ALPHA_CUT) when at least two of the four
    are drawn: the drawn ones' mean alpha and alpha-weighted colour. Otherwise the mean alpha of all four held under
    the cut and their alpha-weighted colour (plain mean if all are clear). Integer rounding as in the client."""
    np = _np()
    h, w = src.shape[:2]
    w2, h2 = max(1, w >> 1), max(1, h >> 1)
    x0 = 2 * np.arange(w2)
    y0 = 2 * np.arange(h2)
    x1, y1 = np.minimum(w - 1, x0 + 1), np.minimum(h - 1, y0 + 1)
    s = src.astype(np.int64)
    four = np.stack([s[y0][:, x0], s[y0][:, x1], s[y1][:, x0], s[y1][:, x1]])          # 4 x h2 x w2 x 4
    al = four[..., 3]
    solid = (al >= ALPHA_CUT).sum(0)
    drawn = solid >= 2
    use = ~(drawn[None] & (al < ALPHA_CUT))
    used = use.sum(0)
    a = (al * use).sum(0)
    c = (four[..., :3] * (al * use)[..., None]).sum(0)
    plain = (four[..., :3] * use[..., None]).sum(0)
    rgb = np.where((a > 0)[..., None], (c + (a // 2)[..., None]) // np.maximum(a, 1)[..., None],
                   (plain + (used // 2)[..., None]) // used[..., None])
    alpha = np.where(drawn, (a + used // 2) // used, np.minimum(ALPHA_CUT - 1, (al.sum(0) + 2) // 4))
    return np.concatenate([rgb, alpha[..., None]], -1).astype(np.uint8)


def mip_chain(rgba) -> list:
    """The levels the client draws: the texture, then halves while both sides stay at least 1, MIPS at most."""
    h, w = rgba.shape[:2]
    out, levels = [rgba], 1
    while levels <= MIPS and (w >> levels) > 0 and (h >> levels) > 0:
        out.append(mip_half(out[-1]))
        levels += 1
    return out


def texture_sampler(packs: Packs, files: dict, j: dict):
    """sample(batch, uvs) -> rgba array (textures x levels x points x 4): every texture the batch's object can wear
    (object_textures: the body and painted parts every texture of every paint, in one order shared by all of them),
    at every mip level the client draws (padded to 1 + MIPS with the smallest level, which is what draws beyond)."""
    from PIL import Image
    np = _np()
    cache, stacks = {}, {}
    glass = np.array([150, 185, 210, 255], np.uint8).reshape(1, 1, 1, 4)

    def levels(path):
        if path not in cache:
            src = files[f"assets/{NS}/{path}"]
            key = src if isinstance(src, tuple) else hashlib.sha1(src).digest()
            if key not in _MIPS:
                img = np.asarray(Image.open(io.BytesIO(packs.read(*src) if isinstance(src, tuple) else src)).convert("RGBA"))
                chain = mip_chain(img)
                _MIPS[key] = chain + [chain[-1]] * (1 + MIPS - len(chain))
            cache[path] = _MIPS[key]
        return cache[path]

    def sample(batch, uvs):
        uvs = np.asarray(uvs, float).reshape(-1, 2)
        src = "body" if batch["src"] == "body" or batch["tex"] == "paint" else batch["src"]
        paths = object_textures(j, src) if src == "body" or src in j["parts"] else ([batch["tex"]] if batch["tex"] else None)
        if batch["kind"] == "window" or not paths:
            return np.broadcast_to(glass, (1, 1, len(uvs), 4))
        key = tuple(paths)
        if key not in stacks:                           # per level: the textures stacked, when they share a size
            per = [levels(path) for path in paths]
            stacks[key] = [np.stack([lv[k] for lv in per]) if len({lv[k].shape for lv in per}) == 1 else None
                           for k in range(1 + MIPS)]
        out = np.empty((len(paths), 1 + MIPS, len(uvs), 4), np.uint8)
        u, v = uvs[:, 0] % 1.0, 1 - uvs[:, 1] % 1.0
        for k, st in enumerate(stacks[key]):
            if st is not None:
                h, w = st.shape[1:3]
                out[:, k] = st[:, np.minimum((v * h).astype(int), h - 1), np.minimum((u * w).astype(int), w - 1)]
                continue
            for i, path in enumerate(paths):
                tex = levels(path)[k]
                h, w = tex.shape[:2]
                out[i, k] = tex[np.minimum((v * h).astype(int), h - 1), np.minimum((u * w).astype(int), w - 1)]
        return out
    return sample


ALPHA_CUT = 26                  # texels below this alpha are discarded (cut-out at 0.1, as the preview draws them)


def alpha_cut(kind: str) -> int:
    """The alpha a texel needs to be drawn: cut-out objects discard below 26 (0.1); blended translucent overlays (mud,
    frost) draw any texel with alpha at all."""
    return 1 if kind == "translucent" else ALPHA_CUT


_COVER: dict = {}               # tri_cover results, most recent last (the same UVs are tested against many textures)


def tri_cover(uv, h: int, w: int):
    """(triangle, texel) pairs for UV triangles (T x 3 x 2) on an h x w texture: every texel whose square overlaps the
    triangle (separating axes: the square's two axes, the triangle's three edge normals), with wrap-around, texel rows
    counted from the top as the sampler reads them. Returns (triangle index, flat texel index row * w + column), both
    int arrays. Independent of the texels' values, so cached for the last few UV sets."""
    import hashlib
    np = _np()
    uv = np.ascontiguousarray(uv, float)
    key = (hashlib.blake2b(uv.tobytes(), digest_size=16).digest(), uv.shape, h, w)
    if key in _COVER:
        _COVER[key] = _COVER.pop(key)
        return _COVER[key]
    t = np.stack([uv[..., 0] * w, (1 - uv[..., 1]) * h], -1)            # T x 3 x 2, texel units
    x0, y0 = np.floor(t.min(1)).astype(int).T
    x1, y1 = np.floor(t.max(1)).astype(int).T
    bw, bh = x1 - x0 + 1, y1 - y0 + 1
    # the triangle's edge normals and its extent along each, once per triangle
    n = np.stack([t[:, :, 1] - np.roll(t, -1, 1)[:, :, 1], np.roll(t, -1, 1)[:, :, 0] - t[:, :, 0]], -1)   # T x 3e x 2
    pt = np.einsum("tvd,ted->tev", t, n)
    tmin, tmax = pt.min(2) - 1e-9, pt.max(2) + 1e-9                     # T x 3e
    nx, ny = n[..., 0], n[..., 1]
    span = np.abs(nx) + np.abs(ny)                                      # a unit square's extent along each normal ...
    off = np.minimum(nx, 0) + np.minimum(ny, 0)                         # ... starts this far from its corner's
    tris, texels = [], []
    for chunk in np.array_split(np.arange(len(t)), max(1, int((bw * bh).sum() // 2_000_000) + 1)):
        cnt = bw[chunk] * bh[chunk]
        tri = np.repeat(chunk, cnt)
        k = np.arange(len(tri)) - np.repeat(np.cumsum(cnt) - cnt, cnt)
        px, py = x0[tri] + k % bw[tri], y0[tri] + k // bw[tri]
        lo = px[:, None] * nx[tri] + py[:, None] * ny[tri] + off[tri]   # the square's interval on each normal
        ok = ~((lo + span[tri] < tmin[tri]) | (lo > tmax[tri])).any(1)
        tris.append(tri[ok])
        texels.append((py[ok] % h) * w + px[ok] % w)
    out = (np.concatenate(tris) if tris else np.zeros(0, int), np.concatenate(texels) if texels else np.zeros(0, int))
    _COVER[key] = out
    while len(_COVER) > 48:
        _COVER.pop(next(iter(_COVER)))
    return out


def tri_drawn(uv, mask):
    """Per UV triangle (T x 3 x 2), whether it covers a texel that `mask` (h x w bools) marks drawn (the texels
    tri_cover gives). Any level-0 sample inside a triangle falls in one of those texels, so a triangle marked not drawn
    shows nothing at level 0, from any view."""
    np = _np()
    uv = np.asarray(uv, float)
    out = np.zeros(len(uv), bool)
    if not len(uv):
        return out
    tri, texel = tri_cover(uv, *mask.shape)
    out[tri[mask.ravel()[texel]]] = True
    return out


_ALPHA: dict = {}               # decoded alpha channels by source (jar entry or the bytes' sha1), for the whole run


def texture_alpha(packs: Packs, files: dict):
    """alpha(path, cut) -> h x w bools, cached."""
    from PIL import Image
    np = _np()
    cache = {}

    def alpha(path, cut):
        if (path, cut) not in cache:
            src = files[f"assets/{NS}/{path}"]
            key = src if isinstance(src, tuple) else hashlib.sha1(src).digest()
            if key not in _ALPHA:
                _ALPHA[key] = np.asarray(Image.open(io.BytesIO(packs.read(*src) if isinstance(src, tuple) else src)).convert("RGBA"))[..., 3]
            cache[path, cut] = _ALPHA[key] >= cut
        return cache[path, cut]
    return alpha


def object_textures(j: dict, src: str) -> list[str] | None:
    """Every texture an object of `src` ("body" or a part key) can wear: the body (and parts painted with the car's
    paint) every texture of every paint we ship, textureIndex swaps included; a part its own texture. None: untextured."""
    if src == "body" or j["parts"].get(src, {}).get("texture") == "paint":
        return sorted({t for v in j["variants"] for t in v["textures"]})
    tex = j["parts"].get(src, {}).get("texture")
    return [tex] if tex else None


def drawn_triangles(world: list[dict], packs: Packs, files: dict, j: dict) -> list:
    """Per batch, which triangles are drawn at rest in at least one paint we ship (its main texture, textureIndex 0):
    tri_drawn against the texture's texels at alpha_cut. Untextured windows always. Objects the packs keep fully
    transparent outside the variants we leave out (the police light bar) or until a part changes texture (snow chains)
    are not drawn at all."""
    np = _np()
    alpha = texture_alpha(packs, files)
    paints = [v["textures"][0] for v in j["variants"] if v["textures"]]
    out = []
    for b in world:
        if b["kind"] == "window" or "image" in b:
            out.append(np.ones(len(b["P"]), bool))
            continue
        paths = paints if b["src"] == "body" or b["tex"] == "paint" else [b["tex"]] if b["tex"] else []
        seen = np.zeros(len(b["P"]), bool) if paths else np.ones(len(b["P"]), bool)
        for path in paths:
            seen |= tri_drawn(b["UV"], alpha(path, alpha_cut(b["kind"])))
        out.append(seen)
    return out


def mesh_masks(j: dict, src: str, mesh: dict, objects: list[dict], alpha) -> dict:
    """{object: [{textures, drawn}]} for one mesh (docs/CARS-PLAN.md § Pack, "Drawn-triangle masks"): for each texture
    the object can wear, which of its triangles (in the stored order) are drawn; textures under which every triangle is
    drawn are left out, textures with the same mask share one entry, objects with no entry are left out."""
    import base64
    np = _np()
    texs = object_textures(j, src)
    out = {}
    if not texs:
        return out
    for o in objects:
        m = mesh.get(o.get("mesh", o["name"]))
        if not m or not m["i"] or o["kind"] == "window" or o["name"] in out:
            continue
        uv = np.asarray(m["uv"], float).reshape(-1, 2)[np.asarray(m["i"], int).reshape(-1, 3)]
        groups = {}
        for path in texs:
            d = tri_drawn(uv, alpha(path, alpha_cut(o["kind"])))
            if not d.all():
                groups.setdefault(np.packbits(d, bitorder="little").tobytes(), []).append(path)
        if groups:
            out[o["name"]] = [{"textures": paths, "drawn": base64.b64encode(bits).decode()} for bits, paths in groups.items()]
    return out


def mask_bits(entry: dict, n: int):
    """A mask entry -> n bools (triangle k drawn)."""
    import base64
    np = _np()
    return np.unpackbits(np.frombuffer(base64.b64decode(entry["drawn"]), np.uint8), bitorder="little")[:n].astype(bool)


FLOOR_CELL = 1 / 16          # blocks: the underside height map's cells
FLOOR_AREA = 0.25            # blocks²: how much underside must reach a height for it to be the floor


def underside_map(world: list[dict], drawn: list, keep) -> dict:
    """{(cell x, cell z): lowest y} of the drawn triangles of the batches `keep` accepts, seen from below: each triangle
    projected on the ground, y taken at the centre of every 1/16-block cell the projection covers. Vertical faces cover
    no cell."""
    np = _np()
    out = {}
    for b, d in zip(world, drawn):
        if not keep(b) or not d.any():
            continue
        P = b["P"][d]
        xz = P[..., [0, 2]] / FLOOR_CELL
        lo, hi = np.floor(xz.min(1)).astype(int), np.ceil(xz.max(1)).astype(int)
        for t in range(len(P)):
            (a, c, e), y = xz[t], P[t, :, 1]
            den = (c[1] - e[1]) * (a[0] - e[0]) + (e[0] - c[0]) * (a[1] - e[1])
            if abs(den) < 1e-12:
                continue
            gx, gz = np.meshgrid(np.arange(lo[t, 0], hi[t, 0]) + 0.5, np.arange(lo[t, 1], hi[t, 1]) + 0.5)
            l0 = ((c[1] - e[1]) * (gx - e[0]) + (e[0] - c[0]) * (gz - e[1])) / den
            l1 = ((e[1] - a[1]) * (gx - e[0]) + (a[0] - e[0]) * (gz - e[1])) / den
            l2 = 1 - l0 - l1
            ins = (l0 >= -1e-9) & (l1 >= -1e-9) & (l2 >= -1e-9)
            for x, z, h in zip(np.floor(gx[ins]).astype(int), np.floor(gz[ins]).astype(int),
                               (l0 * y[0] + l1 * y[1] + l2 * y[2])[ins]):
                if h < out.get((x, z), 1e9):
                    out[(x, z)] = float(h)
    return out


def floor_of(world: list[dict], drawn: list) -> float | None:
    """The body's floor for the physics hull (docs/CARS-PLAN.md § Pack, private geometry): the height the lowest
    FLOOR_AREA of the underside of the model's object named `body` reaches. Parts (engines, seats), the axles and other
    objects, the wheels and the mud overlays are not counted, so a sump or a mudflap hanging below the floor pan does
    not raise the hull's bottom."""
    ys = sorted(underside_map(world, drawn, lambda b: b["src"] == "body" and b["obj"] == "body").values())
    if not ys:
        return None
    k = min(len(ys), max(1, round(FLOOR_AREA / FLOOR_CELL ** 2))) - 1
    return round(ys[k], 4)


def drawn_bbox(world: list[dict], drawn: list, keep=lambda b: True):
    """(min, max) of the drawn triangles of the batches `keep` accepts; None when there are none."""
    np = _np()
    pts = [b["P"][d].reshape(-1, 3) for b, d in zip(world, drawn) if keep(b) and d.any()]
    if not pts:
        return None
    pts = np.concatenate(pts)
    return pts.min(0), pts.max(0)


def mesh_from_bin(head: dict, blob: bytes) -> dict:
    out = {}
    for name, h in head.items():
        nv, ni = h["verts"], h["tris"] * 3
        out[name] = {"v": list(struct.unpack_from(f"<{3 * nv}f", blob, h["pos"])),
                     "uv": list(struct.unpack_from(f"<{2 * nv}f", blob, h["uv"])),
                     "n": list(struct.unpack_from(f"<{3 * nv}f", blob, h["n"])),
                     "i": list(struct.unpack_from(f"<{ni}H", blob, h["i"]))}
    return out


def paint_label(names: list[str]) -> list[str]:
    """IV variant names are "<colour> <model name>": keep the colour part (the model's own name, often a real brand,
    is the word(s) every variant shares)."""
    words = [n.replace("™", "").split() for n in names]
    common = set(words[0]).intersection(*map(set, words[1:])) if len(words) > 1 else set()
    out = []
    for w in words:
        rest = [x for x in w if x not in common and not re.fullmatch(r"OCP|OAmP", x)]
        out.append(" ".join(rest) or "Standard")
    return out


def model_name(names: list[str]) -> str:
    """The pack's own name for the car: the words all its variant names share ("<colour> <name>")."""
    words = [n.replace("™", "").split() for n in names if n]
    if not words:
        return ""
    common = set(words[0]).intersection(*map(set, words[1:]))
    return " ".join(w for w in words[0] if w in common and not re.fullmatch(r"OCP|OAmP", w)) or names[0]


def paint_rgb(blobs: list[bytes]) -> list[list[int]]:
    """Representative colour per variant: the average of the paint area = the opaque texels that differ between the
    car's variants (all opaque texels when there is only one)."""
    from PIL import Image
    import numpy as np
    imgs = [np.asarray(Image.open(io.BytesIO(b)).convert("RGBA"), dtype=np.int32) for b in blobs]
    shape = imgs[0].shape
    same = [i for i in imgs if i.shape == shape]
    opaque = np.all([i[..., 3] > 127 for i in same], axis=0)
    if len(same) > 1:
        stack = np.stack([i[..., :3] for i in same])
        mask = opaque & (np.abs(stack - stack[0]).sum(-1).max(0) > 24)
    else:
        mask = opaque
    if mask.sum() < 16:
        mask = opaque
    res = []
    for i in imgs:
        m = mask if i.shape == shape else i[..., 3] > 127
        res.append([int(round(float(x))) for x in i[..., :3][m].mean(0)] if m.any() else [128, 128, 128])
    return res


def hub_out(s: dict) -> None:
    """Put a road wheel the way the packs' own convention has it: a wheel model's hub faces +x, so a left wheel (x > 0)
    has no yaw and is not mirrored, a right wheel (x < 0) is turned by rot y 180 and mirrored (IV then negates its
    ground_rotation, so it rolls forward). A few slots break this (the crocodile: rear-left turned 180, rear-right
    and front-right not turned, front-left flagged mirrored); in IV those wheels show their back face outward and
    three of them spin backwards. We rewrite them to the convention and mark the slot `hub_fixed`."""
    right = s["pos"][0] < 0
    rot = list(s.get("rot") or [0.0, 0.0, 0.0])
    want = 180.0 if right else 0.0
    mirrored = (right or bool(s.get("mirrored"))) != bool(s.get("inverse_mirroring"))
    if round(rot[1] % 360, 3) == want and mirrored == right:
        return
    rot[1] = want
    s["rot"] = rot
    s.pop("inverse_mirroring", None)
    if right:
        s["mirrored"] = True
    else:
        s.pop("mirrored", None)
    s["hub_fixed"] = True


def car(packs: Packs, cfg: dict, ref, variants: int | None = None) -> dict:
    """One vehicle -> {"json": our car.json, "files": {pack path: (ns, rel) or bytes}, "stats", "body", "part_meshes",
    "geometry"}. `ref` is a launch entry (or a bare IV ref for the survey)."""
    entry = entry_of(cfg, ref)
    found = find_def(packs, entry["source"], "vehicles")
    if not found:
        raise KeyError(entry["source"])
    ns, name, _, d = found
    cid = entry["id"]
    base = f"cars/{cid}"
    files, missing, stats = {}, set(), {"id": cid, "source": entry["source"]}
    defaults = cfg.get("defaults", {})
    seat_ref = entry.get("seat", defaults.get("seat"))
    wheel_ref = entry.get("wheel", defaults.get("wheel"))

    # 1. what goes in each part slot
    slots, chosen = [], {}
    for i, p in enumerate(d.get("parts", []), start=1):
        typ = (p.get("types") or ["generic"])[0]
        part = p.get("defaultPart")
        if not part and typ == "ground_wheel":
            low = p.get("minValue", 0.0) or 0.0
            part = wheel_ref if low >= 0.5 else None          # 0.1-1.0 slots are optional spares: left empty
        if not part and typ == "seat":
            part = seat_ref
        if part and part.startswith("mts:"):
            chosen[i] = None                                 # IV's own invisible helpers: a slot without a model
        elif part:
            chosen[i] = part
        slots.append((i, typ, p, part))
    present = {i for i, _, _, part in slots if part}
    engines = sum(1 for _, typ, _, part in slots if typ.startswith("engine") and part)
    vmods = frozenset(m["variable"] for m in d.get("variableModifiers", []) if "variable" in m)
    fold = Fold(present, vmods)

    # 2. the parts we install, once each
    part_models, part_info, part_defs = {}, {}, {}
    for i, typ, p, part in slots:
        if not part or chosen.get(i) is None or part in part_models:
            continue
        pf = find_def(packs, part, "parts")
        if not pf:
            missing.add(part)
            continue
        pns, pname, psub, pd = pf
        if not psub and not any(x.get("subName", "") == "" for x in pd.get("definitions", [])):
            psub = pd.get("definitions", [{}])[0].get("subName", "")   # a part ref without a colour = its first one
        model_rel = f"objmodels/parts/{pd.get('general', {}).get('modelName', pname)}.obj"
        if not packs.has(pns, model_rel):
            missing.add(f"{part} model")
            continue
        mesh = parse_obj(packs.read(pns, model_rel).decode("utf-8", "replace"))
        ptype = pd.get("generic", {}).get("type", typ)
        key = part_key(part, ptype)
        paint = bool(pd.get("generic", {}).get("useVehicleTexture"))     # drawn with the car's paint texture
        tex = None if paint else (texture(packs, pns, "parts", pname + psub) or texture(packs, pns, "parts", pname))
        if paint:
            pass
        elif tex:
            files[f"assets/{NS}/parts/{key}.png"] = tex
        else:
            missing.add(f"{part} texture")
        pfold = Fold(set(), vmods | {m["variable"] for m in pd.get("variableModifiers", []) if "variable" in m})
        rendering = pd.get("rendering", {})
        movement, _ = translate(pd.get("generic", {}).get("movementAnimations"), pfold, 1)
        head, blob = mesh_bin(mesh)
        files[f"assets/{NS}/parts/{key}.bin"] = blob
        info = {"ref": part, "type": ptype, "name": pd.get("general", {}).get("name", pname),
                "mesh": {"bin": f"parts/{key}.bin", "objects": head},
                "texture": "paint" if paint else (f"parts/{key}.png" if tex else None),
                "objects": objects_of(mesh, rendering, pfold, 1, stats), "lights": [], "tris": tris(mesh)}
        info["lights"] = lights_of(rendering, pfold, 1, {o["name"] for o in info["objects"]})
        if movement:
            info["movement"] = movement
        if "ground" in pd:
            g = pd["ground"]
            info["ground"] = {k: g[k] for k in ("isWheel", "isTread", "width", "height", "flatHeight", "climbHeight",
                                                 "motiveFriction", "lateralFriction", "wetFrictionPenalty",
                                                 "frictionModifiers") if k in g}
        if "engine" in pd:
            e = pd["engine"]
            info["engine"] = {k: e[k] for k in ("type", "isAutomatic", "maxRPM", "maxSafeRPM", "idleRPM", "startRPM",
                                                 "revlimitRPM", "stallRPM", "gearRatios", "fuelConsumption", "fuelType",
                                                 "shiftSpeed", "clutchTime", "revResistance", "starterPower") if k in e}
        if "seat" in pd and pd["seat"]:
            info["seat"] = {k: v for k, v in pd["seat"].items()}
        info["sounds"] = sounds_of(rendering, pfold, 1, key, files, packs, missing)
        pm = modifiers_of(pd.get("variableModifiers"), pfold, 1)
        if pm:
            info["modifiers"] = pm
        if pfold.folded:
            info["folded"] = dict(sorted(pfold.folded.items()))
        part_models[part] = {"mesh": mesh, "key": key}
        part_info[key] = info
        part_defs[part] = pd
        stats.setdefault("part_tris", 0)
        stats["part_tris"] += info["tris"]

    # 3. the body
    rendering = d.get("rendering", {})
    model_rel = f"objmodels/vehicles/{d.get('general', {}).get('modelName', name)}.obj"
    body = parse_obj(packs.read(ns, model_rel).decode("utf-8", "replace"))
    stats["body_tris"] = tris(body)
    objects = objects_of(body, rendering, fold, max(engines, 1), stats)
    keep = {o["name"] for o in objects}

    # 4. colours: every one IV offers (many only through its paint gun), never its police variants (constants such as
    # is_police: light bars, sirens). One file per texture, so the client loads a paint when a car wearing it is in view.
    defs = [v for v in d.get("definitions", []) if not v.get("constants")]
    shown = defs if variants is None else defs[:variants]
    labels = paint_label([v.get("name", name) for v in shown])
    var_out, by_hash, paint_blobs, tex_dims = [], {}, [], set()
    upfront_tex = 0
    for k, v in enumerate(shown):
        names = v.get("textureNames") or [name + v.get("subName", "")]
        paths, sizes = [], []
        for j, t in enumerate(names):
            tx = texture(packs, ns, "vehicles", t)
            if not tx:
                missing.add(f"texture {t}")
                continue
            blob = packs.read(*tx)
            h = hashlib.sha1(blob).hexdigest()
            if h not in by_hash:
                by_hash[h] = f"{base}/paint/{k}.png" if j == 0 else f"{base}/paint/{k}_{j}.png"
                files[f"assets/{NS}/{by_hash[h]}"] = tx
                tex_dims.add(png_size(blob))
            paths.append(by_hash[h])
            sizes.append(len(blob))
            if j == 0:
                paint_blobs.append(blob)
        var_out.append({"sub": v.get("subName", ""), "paint": labels[k], "textures": paths, "bytes": sum(sizes)})
    for v, rgb in zip(var_out, paint_rgb(paint_blobs) if paint_blobs else []):
        v["rgb"] = rgb

    # 5. slots, decals, collisions
    rideable = {i for i, typ, p, part in slots if is_seat(typ, p, part)}
    slot_out = []
    for i, typ, p, part in slots:
        ops, _ = translate(p.get("animations"), fold, max(engines, 1))
        s = {"slot": i, "type": typ, "pos": p.get("pos", [0, 0, 0])}
        for k, short in (("rot", "rot"), ("partScale", "scale"), ("isMirrored", "mirrored"), ("inverseMirroring", "inverse_mirroring"),
                         ("turnsWithSteer", "steers"), ("isController", "driver"), ("applyAfter", "after"),
                         ("isSpare", "spare"), ("minValue", "min"), ("maxValue", "max")):
            if k in p:
                s[short] = p[k]
        if chosen.get(i) and chosen[i] in part_models:
            s["part"] = part_models[chosen[i]]["key"]
        if ops:
            s["ops"] = ops
        if typ == "ground_wheel" and not s.get("spare"):
            hub_out(s)
        slot_out.append(s)

    collisions = []
    for g in d.get("collisionGroups", []):
        ops, hidden = translate(g.get("animations"), fold, max(engines, 1))
        if hidden:
            continue
        c = {"boxes": [{k: b[k] for k in ("pos", "width", "height", "collisionTypes") if k in b} for b in g.get("collisions", [])]}
        for k, short in (("isInterior", "interior"), ("collisionTypes", "types"), ("applyAfter", "after")):
            if k in g:
                c[short] = g[k]
        if ops:
            c["ops"] = ops
        collisions.append(c)

    # 6. wheels by axle (z), dual wheels (two on one side of one axle) marked inner/outer
    wheels = []
    for s in slot_out:
        if s["type"] != "ground_wheel" or not s.get("part"):
            continue
        g = part_info[s["part"]].get("ground", {})
        sc = s.get("scale", [1, 1, 1])
        wheels.append({"slot": s["slot"], "pos": s["pos"], "part": s["part"], "steers": bool(s.get("steers")),
                       "side": "left" if s["pos"][0] > 0 else "right",
                       "mirrored": (bool(s.get("mirrored")) or s["pos"][0] < 0) != bool(s.get("inverse_mirroring")),
                       "radius": round(g.get("height", 1.0) * sc[1] / 2, 5), "width": round(g.get("width", 0.5) * sc[0], 5)})
    zs = sorted({round(w["pos"][2], 3) for w in wheels}, reverse=True)
    for w in wheels:
        w["axle"] = zs.index(round(w["pos"][2], 3))         # 0 = front-most
    for w in wheels:
        mates = [o for o in wheels if o["axle"] == w["axle"] and o["side"] == w["side"]]
        if len(mates) > 1:
            outer = max(mates, key=lambda o: abs(o["pos"][0]))
            w["dual"] = "outer" if w is outer else "inner"

    instruments, instrument_defs = instruments_of(packs, d.get("instruments"), fold, max(engines, 1), files)
    m = d.get("motorized", {})
    initial = list(dict.fromkeys(d.get("initialVariables", [])))
    car_json = {
        "format": FORMAT, "id": cid, "name": entry.get("name") or name,
        "display": model_name([v.get("name", "") for v in defs]) or entry.get("name") or name,
        "source": {"pack": ns, "file": f"jsondefs/vehicles/{name}.json"},
        "credit": cfg["sources"][ns]["credit"],
        "description": re.sub(r"§.", "", d.get("general", {}).get("description", "")),
        "units": "blocks; +x = the car's left, +y up, +z forward; origin = the rear axle's centre (hub height; IV model space)",
        "mesh": {"bin": f"{base}/body.bin", "objects": None}, "variants": var_out,
        "physics": {**{k: m[k] for k in ("emptyMass", "fuelCapacity", "axleRatio", "brakingFactor", "dragCoefficient",
                                         "steeringForceFactor", "crashSpeedMin", "crashSpeedMax", "crashSpeedDestroyed",
                                         "hasHeadlights", "hasTurnSignals", "isFrontWheelDrive", "isRearWheelDrive",
                                         "maxSteeringAngle") if k in m},
                    "health": d.get("general", {}).get("health")},
        "objects": objects, "lights": lights_of(rendering, fold, max(engines, 1), keep), "slots": slot_out,
        "parts": part_info, "collisions": collisions,
        "seats": [{"slot": s["slot"], "pos": s["pos"], **({"driver": True} if s.get("driver") else {})}
                  for s in sorted((s for s in slot_out if s["slot"] in rideable), key=lambda s: not s.get("driver"))],
        "trunk_seat": trunk_seat_of(slots, objects),
        "wheels": wheels,
        "initial": initial,
        "modifiers": modifiers_of(d.get("variableModifiers"), fold, max(engines, 1)),
        "instruments": instruments, "instrument_defs": instrument_defs, "instruments_lit_by": m.get("litVariable") or None,
        "sounds": sounds_of(rendering, fold, max(engines, 1), "vehicle", files, packs, missing),
        "folded": dict(sorted(fold.folded.items())),
    }
    # decals: triangles drawn on another face closer than ZFIGHT_GAP with a different look get a layer (polygon offset
    # in the client); the triangles of each object are stored layer by layer
    world = scene(car_json, body, {v["key"]: v["mesh"] for v in part_models.values()}, {})
    pairs, tops = coplanar_pairs(world, texture_sampler(packs, files, car_json))
    for (src, obj), tri_layers in decal_layers(world, tops).items():
        mesh = body if src == "body" else next(v["mesh"] for v in part_models.values() if v["key"] == src)
        set_layers(mesh[obj], tri_layers)
    stats["coplanar"] = pairs
    alpha = texture_alpha(packs, files)
    car_json["masks"] = mesh_masks(car_json, "body", body, car_json["objects"], alpha)
    for v in part_models.values():
        part_info[v["key"]]["masks"] = mesh_masks(car_json, v["key"], v["mesh"], part_info[v["key"]]["objects"], alpha)
    for v in part_models.values():                  # part meshes are written after their layers are known
        head, blob = mesh_bin(v["mesh"])
        part_info[v["key"]]["mesh"]["objects"] = head
        files[f"assets/{NS}/parts/{v['key']}.bin"] = blob

    head, blob = mesh_bin(body)
    car_json["mesh"]["objects"] = head
    files[f"assets/{NS}/{base}/body.bin"] = blob
    files[f"assets/{NS}/{base}/car.json"] = json.dumps(car_json, indent=1, sort_keys=True).encode()
    snd = sum(packs.size(*src) for p, src in files.items() if p.endswith(".ogg"))
    stats.update({"name": car_json["name"], "variants_total": len(defs), "variants": len(shown),
                  "variant_bytes": [v["bytes"] for v in var_out],
                  "tex_dims": sorted(tex_dims), "sound_bytes": snd, "sound_files": sum(1 for p in files if p.endswith(".ogg")),
                  "missing": sorted(missing), "seats": len(car_json["seats"]), "mass": m.get("emptyMass")})
    return {"json": car_json, "files": files, "stats": stats, "body": body,
            "part_meshes": {v["key"]: v["mesh"] for v in part_models.values()}, "part_defs": part_defs,
            "geometry": geometry(car_json, body, part_models, part_defs, world,
                                 drawn_triangles(world, packs, files, car_json))}


# ---------------------------------------------------------------------------------------------------- sound coverage
SOUND_ROLES = ("engine_loop", "starter", "horn", "door", "skid", "crash")


def _vars(ops) -> set:
    return {o.get("var") for o in ops or [] if o.get("var")}


def sound_roles(j: dict) -> dict:
    """role -> sound files the car has for it: engine run loops (looping, gated by engine_powered/engine_running),
    starter (engine_starter), horn, door (door_* gates or a door op's start/end sound), skid (wheel slip/skid sounds),
    crash (crash, totalled, explosion sounds)."""
    roles = {r: set() for r in SOUND_ROLES}
    entries = list(j["sounds"]) + [s for info in j["parts"].values() for s in info.get("sounds", [])]
    for s in entries:
        vs = _vars(s.get("active"))
        files = set(s["sounds"])
        names = " ".join(files).lower()
        if s.get("looping") and vs & {"engine_powered", "engine_running"} and "cooling" not in names:
            roles["engine_loop"] |= files
        if "engine_starter" in vs or "crank" in names:
            roles["starter"] |= files
        if "horn" in vs or "horn" in names:
            roles["horn"] |= files
        if any(DOOR.match(v) for v in vs) or "door" in names:
            roles["door"] |= files
        if "skid" in names or "slip" in vs:
            roles["skid"] |= files
        if re.search(r"crash|totaled|boom|explo|impact", names) or "damage_totaled" in vs:
            roles["crash"] |= files
    for o in walk_ops_static(j):
        for k in ("snd_fs", "snd_fe", "snd_rs", "snd_re"):
            if o.get(k) and DOOR.match(str(o.get("var", ""))):
                roles["door"].add(str(o[k]))
    return {r: sorted(v) for r, v in roles.items()}


def walk_ops_static(node, out=None):
    out = [] if out is None else out
    if isinstance(node, dict):
        if "op" in node:
            out.append(node)
        for v in node.values():
            walk_ops_static(v, out)
    elif isinstance(node, list):
        for v in node:
            walk_ops_static(v, out)
    return out


# ------------------------------------------------------------------------------------------------- the rest pose (numpy)
# How a car is assembled, as the client must do it (docs/CARS-PLAN.md § Pack, "Assembly"). Used by the decal check, the
# private geometry output and the preview.
def _np():
    import numpy as np
    return np


def _rot(axis, deg):
    np = _np()
    a = np.asarray(axis, float)
    n = np.linalg.norm(a)
    m = np.eye(4)
    if n == 0 or deg == 0:
        return m
    x, y, z = a / n
    c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
    t = 1 - c
    m[:3, :3] = [[t * x * x + c, t * x * y - s * z, t * x * z + s * y],
                 [t * x * y + s * z, t * y * y + c, t * y * z - s * x],
                 [t * x * z - s * y, t * y * z + s * x, t * z * z + c]]
    return m


def _move(v):
    m = _np().eye(4)
    m[:3, 3] = v
    return m


def _scale(v):
    return _np().diag([v[0], v[1], v[2], 1.0])


def op_value(o: dict, values: dict, tick: int = 0) -> float:
    if "const" in o:
        return float(o["const"])
    if o["var"] == "cycle":
        # XXX_YYY_ZZZ_cycle: off, on, off again. As IV computes it, both ends are exclusive: on
        # for ticks XXX+1 .. XXX+YYY-1, one tick less than its wiki says.
        before, on, after = o["cycle"]
        v = 1.0 if before < tick % max(before + on + after, 1) < before + on else 0.0
    else:
        v = float(values.get(o["var"], DEFAULTS.get(o["var"], 0.0)))
    if o.get("inv"):
        v = 1.0 if v == 0 else 0.0
    if o.get("abs"):
        v = abs(v)
    return v


def _pow(a: float, b: float) -> float:
    return a ** b if a > 0 or (float(b).is_integer() and (a or b > 0)) else 0.0


def clamp_amount(o: dict, v: float, k: float) -> float:
    """value * factor + offset, clamped as IV does it: the lower and the upper clamp
    apply on their own, and one that is 0 (or missing) does not apply at all."""
    a, lo, hi = v * k + o.get("offset", 0.0), o.get("min", 0.0), o.get("max", 0.0)
    if lo and a < lo:
        return lo
    return hi if hi and a > hi else a


LEAN_INPUTS = ("acceleration", "lateral_acceleration", "turn_indicator")   # fed from physics (CARS-PLAN § Pack, "modifiers")
DELTA_PREV = "~prev"            # values key suffix: a `delta` input's value at the previous tick
LEAN_ACCEL_PER = 400            # acceleration input = m/s² ÷ this per tick (blocks/tick; item 14 said blocks/s = 20)


def lean_uses(j: dict) -> dict:
    """Where a car reads the three lean inputs or anything computed from them, outside the vehicle's own lean chains
    (its modifiers that compute from them: sideways_movement_math, acceleration_modified, acceleration_math, body_roll,
    body_pitch). {place: sorted variables}, place = "objects/<name>", "slots/<n>", "instruments/<n>",
    "parts/<key>/<what>", "lights/<n>", "sounds/<n>", ... Feeding the inputs 0 freezes every one of these."""
    vars_ = set(LEAN_INPUTS)
    mods = list(j.get("modifiers") or []) + [m for p in j.get("parts", {}).values() for m in p.get("modifiers") or []]
    grew = True
    while grew:
        grew = False
        for m in mods:
            if m["var"] not in vars_ and any(o.get("var") in vars_ for o in m.get("ops", [])):
                vars_.add(m["var"])
                grew = True
    chain = {id(m) for m in j.get("modifiers") or [] if m["var"] in vars_}
    out: dict = {}

    def walk(x, place):
        if isinstance(x, dict):
            if id(x) in chain:
                return
            if x.get("var") in vars_ and "ops" not in x:        # a modifier's own `var` is what it writes
                out.setdefault(place, set()).add(x["var"])
            for k, v in x.items():
                if isinstance(v, (dict, list)):
                    walk(v, place if place.count("/") >= (3 if place.startswith("parts/") else 1) else f"{place}/{k}")
        elif isinstance(x, list):
            for i, v in enumerate(x):
                label = next((v[k] for k in ("name", "var", "slot") if isinstance(v, dict) and v.get(k) is not None), i)
                walk(v, f"{place}/{label}" if place.count("/") < (3 if place.startswith("parts/") else 1) else place)
    for k, v in j.items():
        if k == "parts":
            for key, part in v.items():
                walk(part, f"parts/{key}")
        elif k != "folded":
            walk(v, k)
    return {k: sorted(v) for k, v in sorted(out.items())}


def lean_drive(j: dict, lat: float = 8.0, speed: float = 10.0, brake: float = 8.0) -> dict:
    """The car's own lean chains (its modifiers computed from LEAN_INPUTS, `delta` honoured) and its parts' modifiers
    that read the inputs directly, run with the TRUE inputs the client feeds (CARS-PLAN "Later owner decisions" 14):
    lateral_acceleration in m/s², acceleration = the change of forward speed per tick in blocks/tick (m/s² ÷
    LEAN_ACCEL_PER), turn_indicator = the yaw rate in degrees per tick. Manoeuvres: a 5 s corner at `lat` m/s² and
    `speed` m/s, then straight; a 1 s stop at `brake` m/s². Returns the plateaus, the peaks, how long after each
    manoeuvre ends the value stays more than 0.05 from 0 (s), the clamps, the cross-talk, what turn_indicator adds to
    the roll, and the parts' direct readers at the corner's and the stop's plateau."""
    vars_ = set(LEAN_INPUTS)
    grew = True
    while grew:
        grew = False
        for m in j.get("modifiers") or []:
            if m["var"] not in vars_ and any(o.get("var") in vars_ for o in m.get("ops", [])):
                vars_.add(m["var"])
                grew = True
    chain = [m for m in j.get("modifiers") or [] if m["var"] in vars_]
    direct = {f"{key}/{m['var']}": (key, m) for key, part in j.get("parts", {}).items() for m in part.get("modifiers") or []
              if any(o.get("var") in LEAN_INPUTS for o in m.get("ops", []))}
    clamp = {m["var"]: (m.get("min", 0), m.get("max", 0)) for m in chain}
    yaw = math.degrees(lat / speed) / 20

    def run(true_lat, true_yaw, dv, ti_off=False):
        vals, out = {}, []
        for k in range(len(true_lat)):
            vals.update(lateral_acceleration=true_lat[k], turn_indicator=0.0 if ti_off else true_yaw[k],
                        acceleration=dv[k], engine_reversed=0.0, pitch=0.0, roll=0.0)
            vals = eval_modifiers(chain, vals)
            pulls = {name: eval_modifiers([m], vals)[m["var"]] for name, (key, m) in direct.items()}
            out.append((vals.get("body_roll", 0.0), vals.get("body_pitch", 0.0), pulls))
        return out

    def settle(xs, end):
        late = [k for k in range(end, len(xs)) if abs(xs[k]) > 0.05]
        return round((max(late) + 1 - end) / 20, 2) if late else 0.0
    shape = ([lat] * 100 + [0.0] * 100, [yaw] * 100 + [0.0] * 100, [0.0] * 200)
    turn, plain = run(*shape), run(*shape, ti_off=True)
    stop = run([0.0] * 100, [0.0] * 100, [-brake / LEAN_ACCEL_PER] * 20 + [0.0] * 80)
    roll, pitch = [r for r, _, _ in turn], [q for _, q, _ in stop]
    return {"roll": round(roll[99], 3), "pitch": round(pitch[19], 3),
            "roll_peak": round(max(map(abs, roll)), 3), "pitch_peak": round(max(map(abs, pitch)), 3),
            "roll_settle": settle(roll, 100), "pitch_settle": settle(pitch, 20),
            "roll_clamp": clamp.get("body_roll"), "pitch_clamp": clamp.get("body_pitch"),
            "pitch_still_on_roll": round(max(abs(q) for _, q, _ in turn), 6),
            "roll_still_on_stop": round(max(abs(r) for r, _, _ in stop), 6),
            "turn_indicator_roll": round(roll[99] - plain[99][0], 4),
            "direct_corner": {k: round(v, 4) for k, v in turn[99][2].items()},
            "direct_stop": {k: round(v, 4) for k, v in stop[19][2].items()}}


def eval_modifiers(mods, values: dict, tick: int = 0) -> dict:
    """One tick of variable modifiers (modifiers_of) from the given values; returns the values with the results."""
    np = _np()
    vals = dict(values)
    prev = {}
    for m in mods or []:
        c = float(m["set"]) if m.get("set") else float(vals.get(m["var"], 0.0)) + float(m.get("add", 0.0))
        gated, active = False, True
        seen = vals
        if m.get("delta"):                              # these inputs as their change since the previous tick
            seen = dict(vals)
            for k in m["delta"]:
                prev[k] = float(vals.get(k, 0.0))
                seen[k] = prev[k] - float(vals.get(k + DELTA_PREV, 0.0))
        for o in m.get("ops", []):
            v = op_value(o, seen, tick)
            lo, hi = o.get("min", 0.0), o.get("max", 0.0)
            inside = lo <= v <= hi
            if o["op"] == "stop":
                gated = gated or inside
                continue
            if o["op"] == "go":
                gated = gated and not inside
                continue
            if gated:
                continue
            if o["op"] == "show":
                if not inside:
                    active = False
                    break
                continue
            x, y, z = (list(o.get("axis", [0, 0, 0])) + [0, 0, 0])[:3]
            if o["op"] == "move":                       # as in IV: x wins over y, y over z
                if x:
                    a = clamp_amount(o, v, x)
                    c *= _pow(a, y) if y else a
                elif y:
                    a = clamp_amount(o, v, y)
                    c += _pow(a, z) if z else a
                else:
                    c = clamp_amount(o, v, z)
            elif o["op"] == "rot":
                cx, cy, cz = (list(o.get("center", [0, 0, 0])) + [0, 0, 0])[:3]
                a = clamp_amount(o, v, 1.0)
                c *= ((x * math.sin(math.radians(a + cx)) if x else 0.0) + (y * math.cos(math.radians(a + cy)) if y else 0.0)
                      + (z * math.tan(math.radians(a + cz)) if z else 0.0))
        if not active:
            continue
        lo, hi = float(m.get("min", 0.0)), float(m.get("max", 0.0))
        if lo or hi:                                    # unlike an op's clamps, these two work as a pair
            c = min(max(c, lo), hi)
        vals[m["var"]] = c
    for k, v in prev.items():                           # remembered for the next tick's change
        vals[k + DELTA_PREV] = v
    return vals


def ops_matrix(ops, values: dict, blend: bool = False, tick: int = 0):
    """(4x4 matrix, visible) of an op list at the given variable values (no easing: the values are the eased ones).
    Matrices compose in list order (the first op is the outermost transform), as a matrix stack does."""
    np = _np()
    m, gated = np.eye(4), False
    for o in ops or []:
        v = op_value(o, values, tick)
        lo, hi = o.get("min", 0.0), o.get("max", 0.0)
        inside = lo <= v <= hi
        if o["op"] == "stop":
            gated = gated or inside
            continue
        if o["op"] == "go":
            gated = gated and not inside
            continue
        if gated:
            continue
        if o["op"] == "show":
            if blend and hi > lo:
                if v <= lo:
                    return m, False
            elif not inside:
                return m, False
            continue
        axis = np.asarray(o.get("axis", [0, 0, 0]), float)
        length = float(np.linalg.norm(axis))
        amount = clamp_amount(o, v, length)
        if length == 0:
            continue
        if o["op"] == "scale":
            s = [a if a else 1.0 for a in axis / length * amount]        # IV: a factor of 0 counts as 1
            c = np.asarray(o.get("center", [0, 0, 0]), float)
            m = m @ _move(c) @ _scale(s) @ _move(-c)
            continue
        if o["op"] == "rot":
            c = np.asarray(o.get("center", [0, 0, 0]), float)
            m = m @ _move(c) @ _rot(axis, amount) @ _move(-c)
        elif o["op"] == "move":
            m = m @ _move(axis / length * amount)
    return m, True


def slot_matrix(s: dict):
    """Part placement: pos, then rot (degrees, applied Y then X then Z), then partScale. isMirrored does NOT flip the
    geometry (wiki Pack-Making-JSON-Part-Slots: it only sets part_ismirrored); the packs turn right-side wheels by
    rot [0, 180, 0]."""
    rx, ry, rz = s.get("rot", [0, 0, 0])
    return (_move(s["pos"]) @ _rot([0, 1, 0], ry) @ _rot([1, 0, 0], rx) @ _rot([0, 0, 1], rz)
            @ _scale(s.get("scale", [1, 1, 1])))


def instance_values(s: dict) -> dict:
    mirrored = (s["pos"][0] < 0 or bool(s.get("mirrored"))) != bool(s.get("inverse_mirroring"))
    return {"part_ismirrored": float(mirrored), "part_isonfront": float(s["pos"][2] > 0),
            "part_isspare": float(bool(s.get("spare")))}


def blend_alpha(ops, values: dict, tick: int = 0) -> float:
    """A `blend` object's opacity: its visibility ops fade it in between their clamps."""
    a = 1.0
    for o in ops or []:
        if o["op"] == "show":
            lo, hi = o.get("min", 0.0), o.get("max", 0.0)
            if hi > lo:
                a = min(a, max(0.0, min(1.0, (op_value(o, values, tick) - lo) / (hi - lo))))
    return a


def object_matrices(objects: list[dict], values: dict, tick: int = 0) -> dict:
    """name -> (matrix, visible) with applyAfter chains (the parent's ops first)."""
    np = _np()
    by = {o["name"]: o for o in objects}
    out = {}

    def get(name, depth=0):
        if name in out:
            return out[name]
        o = by.get(name)
        if o is None or depth > 16:
            return np.eye(4), True                      # not animated (or not in this build): identity
        m, vis = ops_matrix(o.get("ops"), values, o.get("blend", False), tick)
        if o.get("after") and o["after"] != name:
            pm, pv = get(o["after"], depth + 1)
            m, vis = pm @ m, vis and pv
        out[name] = (m, vis)
        return out[name]

    for o in objects:
        get(o["name"])
    return out


def scene(j: dict, body: dict, part_meshes: dict, values: dict, instruments: bool = False,
          tick: int = 0) -> list[dict]:
    """Every visible object in world space at the given variable values: [{src, obj, kind, layer, tex, P (n,3,3),
    UV (n,3,2), N (n,3)}]. `src` is "body" or the part key; `tex` the pack path of its texture (body: None = the
    variant's paint)."""
    np = _np()
    out = []
    vals_of = {}

    def add(src, mesh, objs, tex, mats, pre):
        for o in objs:
            m = mesh.get(o["mesh"] if "mesh" in o else o["name"])
            if not m or not m["i"]:
                continue
            mm, vis = mats.get(o["name"], (np.eye(4), True))
            if not vis:
                continue
            full = pre @ mm
            v = np.asarray(m["v"], float).reshape(-1, 3)
            idx = np.asarray(m["i"], int).reshape(-1, 3)
            vw = v @ full[:3, :3].T + full[:3, 3]
            nrm = np.asarray(m["n"], float).reshape(-1, 3)
            nw = nrm @ np.linalg.inv(full[:3, :3]).T
            fn = nw[idx].sum(1)
            fn /= np.maximum(np.linalg.norm(fn, axis=1, keepdims=True), 1e-12)
            out.append({"src": src, "obj": o["name"], "kind": o["kind"],
                        "alpha": blend_alpha(o.get("ops"), vals_of[src], tick) if o.get("blend") else 1.0, "layer": np.asarray(m.get("L") or [0] * len(idx)), "tex": tex,
                        "P": vw[idx], "UV": np.asarray(m["uv"], float).reshape(-1, 2)[idx], "N": fn, "M": full})

    values = eval_modifiers(j.get("modifiers"), values, tick)
    vals_of["body"] = values
    mats = object_matrices(j["objects"], values, tick)
    add("body", body, j["objects"], None, mats, np.eye(4))
    for s in j["slots"]:
        key = s.get("part")
        if not key or key not in part_meshes:
            continue
        info = j["parts"][key]
        vals = eval_modifiers(info.get("modifiers"), {**values, **instance_values(s)}, tick)
        vals.update({f"parent_{k}": v for k, v in values.items()})
        pre = np.eye(4)
        if s.get("after"):
            pre = mats.get(s["after"], (np.eye(4), True))[0]
            if not mats.get(s["after"], (None, True))[1]:
                continue
        sm, svis = ops_matrix(s.get("ops"), vals, tick=tick)
        if not svis:
            continue
        mv, mvis = ops_matrix(info.get("movement"), vals, tick=tick)
        vals_of[key] = vals
        pre = pre @ sm @ slot_matrix(s) @ mv
        add(key, part_meshes[key], info["objects"], info.get("texture"), object_matrices(info["objects"], vals, tick), pre)
    return out + (instrument_batches(j, values, mats, tick) if instruments else [])


def instruments_lit(j: dict, values: dict) -> bool:
    """IV: dashboard lighting is on while the car's litVariable (the headlights) is on and the battery has over 3 V."""
    by = j.get("instruments_lit_by")
    return bool(by) and float(values.get(by, 0.0)) > 0 and float(values.get("electric_power", 0.0)) > 3


def component_quad(c: dict, values: dict, tick: int = 0):
    """(4x4 matrix in gauge pixels (x right, y up), visible, the 4 corners' sheet pixels) of one gauge component, as IV
    lays it out. Corners: top left, bottom left, bottom right, top right."""
    np = _np()
    cx, cy = c["center"]
    m, gated = np.eye(4), False
    w, h = c["tex"][2:] if "tex" in c else (0, 0)
    uv = np.array([[-w / 2, -h / 2], [-w / 2, h / 2], [w / 2, h / 2], [w / 2, -h / 2]], float)
    for o in c.get("ops", []):
        v = op_value(o, values, tick)
        inside = o.get("min", 0.0) <= v <= o.get("max", 0.0)
        if o["op"] == "stop":
            gated = gated or inside
        elif o["op"] == "go":
            gated = gated and not inside
        elif gated:
            continue
        elif o["op"] == "show":
            if not inside:
                return m, False, uv
        elif o["op"] == "rot":
            a = -clamp_amount(o, v, o["axis"][2])              # degrees about the axis towards the viewer: > 0 = clockwise
            px, py = (list(o.get("center", [0, 0])) + [0, 0])[:2]
            if c.get("rotate_window"):
                r, p = math.radians(a), np.array([px, py], float)
                uv = (uv + p) @ np.array([[math.cos(r), math.sin(r)], [-math.sin(r), math.cos(r)]]) - p
            else:
                p = np.array([cx + px, -(cy + py), 0.0])
                m = m @ _move(p) @ _rot([0, 0, 1], a) @ _move(-p)
        elif o["op"] == "move":
            dx, dy = (clamp_amount(o, v, k) for k in o["axis"][:2])
            if c.get("extend_window"):
                for axis, d in ((0, dx), (1, dy)):
                    if o["axis"][axis]:
                        side = uv[:, axis] < 0 if o["axis"][axis] < 0 else uv[:, axis] > 0
                        uv[side, axis] += d
            elif c.get("move_component") or "text" in c:
                m = m @ _move([dx, dy, 0.0])
            else:
                uv = uv + [dx if o["axis"][0] else 0.0, dy if o["axis"][1] else 0.0]
    if "text" in c:
        return m @ _scale([c["scale"]] * 3) @ _move([*c["text"]["pos"], 0.0]), True, uv
    return m @ _move([cx, -cy, 0.0]) @ _scale([c["scale"]] * 3), True, uv + c["tex"][:2]


def instrument_text(c: dict, values: dict) -> str:
    t = c["text"]
    return t["format"] % (float(values.get(t["var"], DEFAULTS.get(t["var"], 0.0))) * t["factor"] + t["offset"])


# 5 x 7 digits for the previews' odometers (the client uses the game's font: capitals 7 px high in an 8 px line)
_DIGITS = {"0": "699BD996", "1": "26222227", "2": "6911248F", "3": "69121196", "4": "1359F111", "5": "F88E1196",
           "6": "688E9996", "7": "F1122444", "8": "69969996", "9": "69997116", ".": "00000066", "-": "000E0000"}


def _text_texture(text: str):
    np = _np()
    img = np.zeros((8, 6 * len(text), 4))
    for k, ch in enumerate(text):
        for y, row in enumerate(_DIGITS.get(ch, "00000000")):
            for x in range(4):
                if int(row, 16) >> (3 - x) & 1:
                    img[y, 6 * k + x + 1] = 255
    return img


def instrument_batches(j: dict, values: dict, mats: dict, tick: int = 0) -> list[dict]:
    """The gauges at the given (already modified) values, as `scene` batches: src "instrument", kind solid or overlay."""
    np = _np()
    out, lit = [], instruments_lit(j, values)
    for s in j.get("instruments", []):
        d = j["instrument_defs"].get(s["instrument"])
        pre, vis = mats.get(s.get("after"), (np.eye(4), True))
        m, shown = ops_matrix(s.get("ops"), values, tick=tick)
        if not d or not vis or not shown:
            continue
        # after pos and rot, IV turns every instrument by 180 about y (they face the rear) and works in 1/16 blocks
        base = pre @ m @ slot_matrix({"pos": s["pos"], "rot": s["rot"]}) @ _rot([0, 1, 0], 180)
        for i, c in enumerate(d["components"]):
            local, shown, uv = component_quad(c, values, tick)
            if not shown:
                continue
            full = base @ _move([0, 0, i * INSTRUMENT_LAYER]) @ _scale([s["scale"] / 16] * 3) @ local
            extra = {}
            if "text" in c:
                img = _text_texture(instrument_text(c, values))
                w, h = img.shape[1] * c["text"]["scale"], 8 * c["text"]["scale"]
                x0 = {"center": -w / 2, "left": 0.0, "right": -w}[c["text"]["align"]]
                quad, uv, size = [[x0, 0], [x0, -h], [x0 + w, -h], [x0 + w, 0]], np.array([[0, 0], [0, 1], [1, 1], [1, 0]], float), 1.0
                img[..., :3] = [int(c["text"]["color"].lstrip("#")[k:k + 2], 16) for k in (0, 2, 4)]
                extra["image"] = img
            else:
                w, h = c["tex"][2:]
                quad, size = [[-w / 2, h / 2], [-w / 2, -h / 2], [w / 2, -h / 2], [w / 2, h / 2]], INSTRUMENT_SHEET
            p = np.array([[*q, 0.0] for q in quad]) @ full[:3, :3].T + full[:3, 3]
            t = np.stack([uv[:, 0] / size, 1 - uv[:, 1] / size], 1)
            n = full[:3, :3] @ [0, 0, 1.0]
            idx = [[0, 1, 2], [0, 2, 3]]
            out.append({"src": "instrument", "obj": f"{s['slot']}/{i}", "kind": "overlay" if c.get("overlay") else "solid",
                        "alpha": 1.0, "layer": np.array([i, i]), "tex": d["texture"], "P": p[idx], "UV": t[idx],
                        "N": np.tile(n / np.linalg.norm(n), (2, 1)), "M": full,
                        "lit": bool((lit and c.get("lights_up")) or c.get("always_lit")), **extra})
    return out


# ---------------------------------------------------------------------------------------------- near-coplanar faces
ZFIGHT_GAP = 0.002     # blocks: below this, two same-facing overlapping faces fight in a 24-bit depth buffer at play range
NEAR_GAP = 0.01        # reported up to here


def _clip(a, b):
    """(overlap area, overlap polygon) of two 2-D triangles (convex clipping)."""
    def inside(p, e0, e1, sgn):
        return sgn * ((e1[0] - e0[0]) * (p[1] - e0[1]) - (e1[1] - e0[1]) * (p[0] - e0[0])) >= -1e-12

    def cross(p, q, e0, e1):
        dx, dy = q[0] - p[0], q[1] - p[1]
        ex, ey = e1[0] - e0[0], e1[1] - e0[1]
        den = dx * ey - dy * ex
        if abs(den) < 1e-18:
            return p
        t = ((e0[0] - p[0]) * ey - (e0[1] - p[1]) * ex) / den
        return (p[0] + t * dx, p[1] + t * dy)

    def area(poly):
        return 0.5 * sum(poly[i - 1][0] * poly[i][1] - poly[i][0] * poly[i - 1][1] for i in range(len(poly)))

    sgn = 1 if area(b) >= 0 else -1
    poly = list(a)
    for k in range(3):
        e0, e1 = b[k], b[(k + 1) % 3]
        if not poly:
            break
        res = []
        for i in range(len(poly)):
            p, q = poly[i - 1], poly[i]
            pin, qin = inside(p, e0, e1, sgn), inside(q, e0, e1, sgn)
            if qin:
                if not pin:
                    res.append(cross(p, q, e0, e1))
                res.append(q)
            elif pin:
                res.append(cross(p, q, e0, e1))
        poly = res
    return (abs(area(poly)), poly) if len(poly) >= 3 else (0.0, [])


def coplanar_pairs(world: list[dict], sample=None, gap_max: float = NEAR_GAP):
    """Same-facing faces that overlap with a gap below gap_max (opposite-facing pairs never fight: IV culls back faces).
    `sample(batch, uvs) -> rgba (textures x levels x points x 4)` reads the textures; pairs that look the same where they
    overlap in every texture and mip level (the packs' boxy
    tyres and frames: several boxes' sides in one plane) cannot show a fight. Returns (pairs, tops):
    pairs = one entry per object pair {a: top (src, obj), b: under, gap_min, area, tris, kind, at} with kind
    same_look | decal (different colours, gap < ZFIGHT_GAP: would fight) | near (gap >= ZFIGHT_GAP: holds at play range);
    tops = [(top batch, top tri, under batch, under tri)] of the decal pairs, for decal_layers."""
    np = _np()
    if not world:
        return [], []
    P = np.concatenate([w["P"] for w in world])
    UV = np.concatenate([w["UV"] for w in world])
    owner = np.concatenate([np.full(len(w["P"]), k) for k, w in enumerate(world)])
    local = np.concatenate([np.arange(len(w["P"])) for w in world])
    n = np.cross(P[:, 1] - P[:, 0], P[:, 2] - P[:, 0])
    ar = np.linalg.norm(n, axis=1)
    ok = (ar > 1e-9) & np.array([w["kind"] != "translucent" for w in world for _ in range(len(w["P"]))], bool)
    n[ok] /= ar[ok, None]
    d = (n * P[:, 0]).sum(1)
    lo, hi = P.min(1), P.max(1)
    keys = np.round(n * 30).astype(int)
    buckets = {}
    for t in np.nonzero(ok)[0]:
        buckets.setdefault(tuple(keys[t]), []).append(t)

    def bary(p, tri):
        (ax, ay), (bx, by), (cx, cy) = tri
        den = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy)
        l0 = ((by - cy) * (p[0] - cx) + (cx - bx) * (p[1] - cy)) / den
        l1 = ((cy - ay) * (p[0] - cx) + (ax - cx) * (p[1] - cy)) / den
        return l0, l1, 1 - l0 - l1

    def cen_world(a, b):
        """A point on the top face inside the overlap: the top triangle's vertex mean pulled toward the other's."""
        ca, cb = a.mean(0), b.mean(0)
        return ca + ((cb - ca) - np.dot(cb - ca, n_of(a)) * n_of(a)) * 0.5

    def n_of(tri):
        v = np.cross(tri[1] - tri[0], tri[2] - tri[0])
        return v / (np.linalg.norm(v) or 1)

    found, tops = {}, []
    for _, idx in buckets.items():
        if len(idx) < 2:
            continue
        idx = np.asarray(idx)
        idx = idx[np.argsort(d[idx])]
        # candidate pairs (x < y, in that order): the next faces up to gap_max further out (d sorted, so a run), facing
        # the same way, boxes within gap_max of each other
        end = np.searchsorted(d[idx], d[idx] + gap_max + 1e-9, "right")
        cnt = end - np.arange(len(idx)) - 1
        xs = np.repeat(np.arange(len(idx)), cnt)
        ys = np.arange(len(xs)) - np.repeat(np.cumsum(cnt) - cnt, cnt) + xs + 1
        I, J = idx[xs], idx[ys]
        keep = ((d[J] - d[I]) <= gap_max) & ((n[I] * n[J]).sum(1) >= 0.999) \
            & ~(lo[I] > hi[J] + gap_max).any(1) & ~(lo[J] > hi[I] + gap_max).any(1)
        I, J = I[keep], J[keep]
        same = owner[I] == owner[J]                     # one batch's duplicate faces (same UVs) are one face
        same[same] = np.isclose(np.sort(UV[I[same]], 1), np.sort(UV[J[same]], 1), rtol=1e-5, atol=1e-5).all((1, 2))
        I, J = I[~same], J[~same]
        E1 = P[I, 1] - P[I, 0]                          # both triangles in the plane of the first: its edge, its normal
        E1 /= np.sqrt((E1 * E1).sum(1))[:, None]
        E2 = np.cross(n[I], E1)
        A2 = np.stack([np.einsum("tvd,td->tv", P[I] - P[I, :1], E1), np.einsum("tvd,td->tv", P[I] - P[I, :1], E2)], -1)
        B2 = np.stack([np.einsum("tvd,td->tv", P[J] - P[I, :1], E1), np.einsum("tvd,td->tv", P[J] - P[I, :1], E2)], -1)
        for i, j, a2, b2 in zip(I, J, A2.tolist(), B2.tolist()):
            gap = d[j] - d[i]
            wa, wb = world[owner[i]], world[owner[j]]
            ov, poly = _clip(a2, b2)
            if ov < 1e-6 or ov < 0.02 * min(ar[i], ar[j]) / 2:
                continue
            look = "decal"
            if sample is not None:
                # the same look at every point, in every texture both can wear and at every mip level the client
                # draws: a pair that matches at full size can differ further off, where it would fight
                cen = np.mean(poly, 0)
                qs = [cen] + [cen + (np.asarray(v) - cen) * 0.7 for v in poly]
                ua = np.array([sum(l * UV[i, k] for k, l in enumerate(bary(q, a2))) for q in qs])
                ub = np.array([sum(l * UV[j, k] for k, l in enumerate(bary(q, b2))) for q in qs])
                ca, cb = sample(wa, ua).astype(np.int32), sample(wb, ub).astype(np.int32)
                both = (ca[..., 3] >= ALPHA_CUT) & (cb[..., 3] >= ALPHA_CUT)        # cut out: nothing to fight
                diff = np.abs(ca[..., :3] - cb[..., :3]).sum(-1)
                if not both.any() or int(diff[both].max()) < 30:
                    look = "same_look"
            if look == "decal" and abs(gap) >= ZFIGHT_GAP:
                look = "near"
            # on top: the face further out along the normal; at gap 0 the smaller one (a detail on a panel)
            if abs(gap) > 1e-6:
                ti, ui = j, i
            else:
                # equal areas (to rounding: the same mesh drawn at several places) go by the mesh's own order, so
                # every instance of a part agrees and the layers per mesh triangle can hold for all of them
                if abs(ar[i] - ar[j]) > 1e-6 * max(ar[i], ar[j]):
                    ti, ui = (i, j) if ar[i] < ar[j] else (j, i)
                else:
                    ki = (world[owner[i]]["src"], world[owner[i]]["obj"], int(local[i]))
                    kj = (world[owner[j]]["src"], world[owner[j]]["obj"], int(local[j]))
                    ti, ui = (i, j) if ki > kj else (j, i)
            top, under = world[owner[ti]], world[owner[ui]]
            key = ((top["src"], top["obj"]), (under["src"], under["obj"]), look)
            f = found.setdefault(key, {"a": list(key[0]), "b": list(key[1]), "kind": look, "gap_min": abs(gap),
                                       "area": 0.0, "tris": 0, "at": None, "n": None, "best": 0.0})
            f["gap_min"] = min(f["gap_min"], abs(gap))
            f["area"] += ov
            f["tris"] += 1
            if ov > f["best"] + 1e-9:               # where to look: the largest single overlap (the first of equal ones,
                                                    # mirrored left/right pairs differ only by rounding)
                f["best"], f["at"], f["n"] = ov, cen_world(P[ti], P[ui]), n[ti]
            if look == "decal":
                tops.append((int(owner[ti]), int(local[ti]), int(owner[ui]), int(local[ui])))
    out = []
    for f in found.values():
        f["at"] = [round(float(x), 4) for x in f["at"]]
        f["n"] = [round(float(x), 4) for x in f["n"]]
        del f["best"]
        f["gap_min"] = round(float(f["gap_min"]), 6)
        f["area"] = round(float(f["area"]), 6)
        out.append(f)
    return sorted(out, key=lambda f: (f["kind"] != "decal", -f["area"], f["a"], f["b"])), tops


DECAL_LAYERS_MAX = 7            # the client draws mesh layer k at depth offset k (+1 translucent or lit, +2 a lamp
                                # behind glass), clamped at 9 (SmpRenderTypes.CAR_LAYERS = 10): 7 holds for every kind


def decal_layers(world: list[dict], tops) -> dict:
    """(src, object) -> {triangle index: layer} for the triangles that sit on another face closer than ZFIGHT_GAP
    with a different look (badges, stripes, grille bars, lamp lenses, the packs' layered boxes). Layer = 1 + the
    highest layer of what it sits on, repeated until nothing changes (stacks of any depth up to DECAL_LAYERS_MAX). The
    geometry is left exactly as the authors made it: the client draws layer k with polygon offset (-k, -k)."""
    layer = {}                                          # per mesh triangle: a part's instances share their layers
    rel = {((world[tb]["src"], world[tb]["obj"]), tt, (world[ub]["src"], world[ub]["obj"]), ut) for tb, tt, ub, ut in tops}
    for _ in range(DECAL_LAYERS_MAX + 1):
        changed = False
        for ot, tt, ou, ut in sorted(rel):
            want = min(layer.get((ou, ut), 0) + 1, DECAL_LAYERS_MAX)
            if layer.get((ot, tt), 0) < want:
                layer[ot, tt] = want
                changed = True
        if not changed:
            break
    out = {}
    for (key, t), v in layer.items():
        out.setdefault(key, {})[t] = v
    return out


# ------------------------------------------------------------------------------------- private geometry for the server
def steer_ratio(j: dict, slot: int) -> float:
    """Wheel angle per unit of rudder from the slot's rudder rotation (IV: rotation about -y): 1 = steers with the
    steering wheel, -1 = rear steer the other way, 0 = fixed."""
    s = next(x for x in j["slots"] if x["slot"] == slot)
    for o in s.get("ops", []):
        if o["op"] == "rot" and o.get("var") == "rudder":
            return round(-float(o["axis"][1]), 4)
    return 0.0


def box(b: dict) -> dict:
    x, y, z = b["pos"]
    w, h = b.get("width", 0.0), b.get("height", 0.0)
    return {"pos": b["pos"], "width": w, "height": h,
            "min": [round(x - w / 2, 5), round(y - h / 2, 5), round(z - w / 2, 5)],
            "max": [round(x + w / 2, 5), round(y + h / 2, 5), round(z + w / 2, 5)]}


# A seated player's eyes above the seat slot: Minecraft's player is 1.8 tall with eyes at 1.62 and legs 0.75 long, so
# seated on the slot point (IV seats the rider there) the eyes are 1.62 - 0.75 = 0.87 above it. Our assumption: the
# wiki gives no number; the driver's-eye pictures check it against each steering wheel.
EYE_ABOVE_SEAT = 0.87


def geometry(j: dict, body: dict, part_models: dict, part_defs: dict, world: list[dict], drawn: list) -> dict:
    """The private geometry for the server. The boxes cover what is drawn at rest (every variable 0: doors closed),
    triangle by triangle (drawn_triangles)."""
    np = _np()
    wheel = {s["part"] for s in j["slots"] if s["type"] == "ground_wheel" and s.get("part")}
    lo, hi = drawn_bbox(world, drawn) or (np.zeros(3), np.zeros(3))
    boxes = {"bbox_body": drawn_bbox(world, drawn, lambda b: b["src"] not in wheel),
             "bbox_wheels": drawn_bbox(world, drawn, lambda b: b["src"] in wheel)}

    def rnd(box):
        return None if box is None else {"min": [round(float(x), 4) for x in box[0]], "max": [round(float(x), 4) for x in box[1]]}
    seats = []
    for s in j["seats"]:
        slot = next(x for x in j["slots"] if x["slot"] == s["slot"])
        info = j["parts"].get(slot.get("part"), {})
        seat = {"slot": s["slot"], "pos": s["pos"], "driver": bool(s.get("driver")),
                "eye": [round(s["pos"][0], 4), round(s["pos"][1] + EYE_ABOVE_SEAT, 4), round(s["pos"][2], 4)]}
        for k in ("dismountPos", "playerScale", "standing"):
            if k in slot:
                seat[k] = slot[k]
        if info.get("seat"):
            seat["seat_part"] = info["seat"]
        seats.append(seat)
    ph = j["physics"]
    return {
        "name": j["name"], "display": j["display"],
        "frame": j["units"],
        "mass": ph.get("emptyMass"), "fuel_capacity": ph.get("fuelCapacity"), "health": ph.get("health"),
        "drive": ({"front": bool(ph.get("isFrontWheelDrive")), "rear": bool(ph.get("isRearWheelDrive"))}
                  if "isFrontWheelDrive" in ph or "isRearWheelDrive" in ph else None),   # None: the pack does not say
        "max_steering_angle": ph.get("maxSteeringAngle"),
        "bbox": rnd((lo, hi)), **{k: rnd(v) for k, v in boxes.items()}, "floor": floor_of(world, drawn),
        "centre_offset": [round(float(x), 4) for x in (lo + hi) / 2],
        "wheels": [{**{k: w[k] for k in ("slot", "pos", "radius", "width", "steers", "side", "axle", "dual") if k in w},
                    "steer_ratio": steer_ratio(j, w["slot"])} for w in j["wheels"]],
        "axle_ratio": ph.get("axleRatio"), "braking_factor": ph.get("brakingFactor"), "drag": ph.get("dragCoefficient"),
        "engine": next((dict(j["parts"][s["part"]]["engine"]) for s in j["slots"]
                        if s["type"].startswith("engine") and s.get("part") and j["parts"][s["part"]].get("engine")), None),
        "seats": seats,
        "trunk_seat": j.get("trunk_seat"),
        "collisions": [{"boxes": [box(b) for b in c["boxes"]],
                        **({"interior": True} if c.get("interior") else {}),
                        **({"moves_with": c["after"]} if c.get("after") else {}),
                        **({"animated": True} if c.get("ops") else {})}
                       for c in j["collisions"]],
    }


# --------------------------------------------------------------------------------------------------------- the pack
CREDITS = """Cars in this pack: Immersive Vehicles (formerly Minecraft Transport Simulator) official packs
  - Immersive Vehicles - Official Content Pack [OCP]: DonBruce64 and the Immersive Vehicles team
    https://modrinth.com/mod/immersive-vehicles-official-content-pack
  - IV - Official Automobile Pack [OAmP]: Mr_Mulle and the Immersive Vehicles team
    https://modrinth.com/mod/immersive-vehicles-official-automobile-pack
  Models, textures and sounds are theirs, all rights reserved, used unmodified with the authors' permission for the
  private smp.cuzzilla.fun server only. This pack is not a mod, is not published and must not be redistributed.
  The JSON files describing the cars (cars/*/car.json) are smp.cuzzilla.fun's own format, made from the packs' data.
"""


def files_bytes(packs: Packs, files: dict) -> dict[str, bytes]:
    return {p: (packs.read(*src) if isinstance(src, tuple) else src) for p, src in files.items()}


GEOMETRY = ROOT / "smp" / "private" / "cars-geometry.json"


def build(out: Path, cfg: dict | None = None, packs: Packs | None = None, geometry_out: Path | None = GEOMETRY) -> bytes:
    cfg = cfg or config()
    packs = packs or Packs(cfg)
    need_private(cfg)
    launch = cfg["launch"]
    files, index, geo = {}, [], {}
    for e in launch:
        c = car(packs, cfg, e)
        files.update(c["files"])
        j = c["json"]
        snd = sorted(p for p in c["files"] if p.endswith(".ogg"))
        index.append({"id": j["id"], "name": j["name"], "display": j["display"], "car": f"cars/{j['id']}/car.json",
                      "sound_bytes": sum(packs.size(*c["files"][p]) for p in snd),
                      "variants": [{"paint": v["paint"], "rgb": v.get("rgb"), "textures": v["textures"], "bytes": v["bytes"]}
                                   for v in j["variants"]]})
        # the server's dye → paint match and paint names: the same order as the pack's variants (paint index = position)
        geo[j["id"]] = {**c["geometry"], "paints": [{"paint": v["paint"], "rgb": v.get("rgb")} for v in j["variants"]]}
    blobs = files_bytes(packs, files)
    events = {p.split("/sounds/", 1)[1][:-4]: {"sounds": [{"name": f"{NS}:{p.split('/sounds/', 1)[1][:-4]}", "stream": False}]}
              for p in blobs if p.endswith(".ogg")}
    blobs[f"assets/{NS}/sounds.json"] = json.dumps(events, indent=0, sort_keys=True).encode()
    paint = {p for p in blobs if "/paint/" in p}
    sounds = {p for p in blobs if p.endswith(".ogg")}
    upfront = sum(len(b) for p, b in blobs.items() if p not in paint and p not in sounds)
    blobs[f"assets/{NS}/index.json"] = json.dumps({"format": FORMAT, "cars": index, "upfront_bytes": upfront,
                                                    "sound_bytes": sum(len(blobs[p]) for p in sounds)},
                                                   indent=1, sort_keys=True).encode()
    blobs["pack.mcmeta"] = json.dumps({"pack": {
        "description": "smp.cuzzilla.fun cars (Immersive Vehicles official packs, private server only, see CREDITS.txt)",
        "pack_format": 97, "min_format": 97, "max_format": 999}}).encode()
    blobs["CREDITS.txt"] = CREDITS.encode()
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as w:
        for name in sorted(blobs):
            info = zipfile.ZipInfo(name, FIXED)
            info.compress_type = zipfile.ZIP_STORED if name.endswith((".ogg", ".png")) else zipfile.ZIP_DEFLATED
            w.writestr(info, blobs[name])
    data = buf.getvalue()
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_bytes(data)
    up_zip = zipped_size({p: b for p, b in blobs.items() if p not in paint and p not in sounds})
    print(f"cars_pack: {out} {len(data) / 1e6:.1f} MB, {len(launch)} cars, {sum(len(c['variants']) for c in index)} paints, "
          f"{len(events)} sounds; up front {up_zip / 1e6:.1f} MB, on demand: paints "
          f"{sum(len(blobs[p]) for p in paint) / 1e6:.1f} MB, sounds {sum(len(blobs[p]) for p in sounds) / 1e6:.1f} MB; "
          f"sha1 {hashlib.sha1(data).hexdigest()}")
    if geometry_out:
        geometry_out.parent.mkdir(parents=True, exist_ok=True)
        geometry_out.write_text(json.dumps({"format": FORMAT, "source": "tools/cars_pack.py (private: never commit)",
                                            "cars": geo}, indent=1, sort_keys=True) + "\n")
        print(f"cars_pack: {geometry_out}")
    if up_zip > cfg.get("budget_upfront_mb", 15) * 1e6:
        sys.exit(f"cars_pack: up-front download over the {cfg['budget_upfront_mb']} MB budget")
    return data


def zipped_size(blobs: dict[str, bytes]) -> int:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as w:
        for name in sorted(blobs):
            info = zipfile.ZipInfo(name, FIXED)
            info.compress_type = zipfile.ZIP_STORED if name.endswith((".ogg", ".png")) else zipfile.ZIP_DEFLATED
            w.writestr(info, blobs[name])
    return len(buf.getvalue())


def survey(cfg: dict | None = None, packs: Packs | None = None) -> list[dict]:
    cfg = cfg or config()
    packs = packs or Packs(cfg)
    need_private(cfg)
    rows, shared = [], {}
    for ref in cfg["road"]:
        c = car(packs, cfg, ref)
        blobs = files_bytes(packs, c["files"])
        s = c["stats"]
        s["zip_bytes"] = zipped_size(blobs)
        for p, b in blobs.items():
            if "/parts/" in p or "/sounds/" in p:
                shared[p] = len(b)
        rows.append(s)
    print("| car | name | seats | mass kg | body tris | part tris | colours (of) | texture MB | sizes | sounds | sound MB | zip MB |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|")
    for s in rows:
        dims = ", ".join(f"{w}x{h}" for w, h in s["tex_dims"])
        print(f"| {s['id']} | {s['name']} | {s['seats']} | {s['mass']} | {s['body_tris']} | {s.get('part_tris', 0)} | "
              f"{s['variants']} ({s['variants_total']}) | {sum(s['variant_bytes']) / 1e6:.1f} | {dims} | {s['sound_files']} | "
              f"{s['sound_bytes'] / 1e6:.1f} | {s['zip_bytes'] / 1e6:.1f} |")
    for s in rows:
        if s["missing"]:
            print(f"  {s['id']}: not in our packs (left out): {', '.join(s['missing'][:12])}"
                  + (" ..." if len(s["missing"]) > 12 else ""))
    print(f"shared parts + sounds across all: {sum(shared.values()) / 1e6:.1f} MB (counted once per car above)")
    return rows


# ------------------------------------------------------------------------------------------------------------ preview
class Raster:
    """Small numpy software rasteriser for the offline previews: per-pixel depth buffer, perspective-correct UVs,
    nearest texel sampling with alpha cut-out (IV's solid pass), back faces culled (IV culls: the packs model the inside
    of glass as separate faces wound the other way), flat lambert + ambient light from the models' own normals,
    blended passes for IV glass (`window`) and `translucent` objects. `layer` objects get a depth offset (the client's
    polygon offset) unless offset=False."""

    def __init__(self, w: int, h: int, bg=(206, 210, 216), quantize: float = 0.0):
        np = _np()
        self.q = quantize
        self.w, self.h = w, h
        self.z = np.full((h, w), np.inf)
        self.rgb = np.empty((h, w, 3))
        self.rgb[:] = bg
        self.covered = np.zeros((h, w), bool)
        self.ambient = 1.0                                         # < 1: night (unlit surfaces darkened)

    def camera(self, eye, target, up=(0, 1, 0), fov=None, span=None):
        """fov (degrees) = perspective; span (blocks across the shorter side) = orthographic."""
        np = _np()
        eye, target = np.asarray(eye, float), np.asarray(target, float)
        f = target - eye
        f /= np.linalg.norm(f)
        r = np.cross(f, np.asarray(up, float))
        if np.linalg.norm(r) < 1e-6:
            r = np.cross(f, [0, 0, 1.0])
        r /= np.linalg.norm(r)
        u = np.cross(r, f)
        self.eye, self.fwd, self.right, self.up = eye, f, r, u
        self.fov, self.span = fov, span
        self.light = np.asarray([0.45, 0.8, 0.4]) / np.linalg.norm([0.45, 0.8, 0.4])

    def _project(self, p):
        np = _np()
        q = p - self.eye
        x, y, z = q @ self.right, q @ self.up, q @ self.fwd
        s = min(self.w, self.h)
        if self.fov:
            k = s / 2 / math.tan(math.radians(self.fov) / 2)
            zc = np.maximum(z, 1e-4)
            return self.w / 2 + x / zc * k, self.h / 2 - y / zc * k, z
        k = s / self.span
        return self.w / 2 + x * k, self.h / 2 - y * k, z

    def draw(self, batch, tex, emissive=None, offset=True, mode="solid"):
        """mode solid: depth-tested and written, alpha cut-out; blend: depth-tested against what is drawn, alpha
        blended far to near, depth not written. Vectorised over every (triangle, pixel) pair of the batch."""
        np = _np()
        P, UV, N = batch["P"], batch["UV"], batch["N"]
        if not len(P):
            return
        sx, sy, sz = self._project(P.reshape(-1, 3))
        sx, sy, sz = sx.reshape(-1, 3), sy.reshape(-1, 3), sz.reshape(-1, 3)
        if self.fov:
            keep = (((self.eye - P[:, 0]) * N).sum(1) > 0) & (sz > 0.05).all(1)
        else:
            keep = (N @ -self.fwd) > 0
        x0 = np.clip(np.floor(sx.min(1)), 0, self.w - 1).astype(int)
        x1 = np.clip(np.ceil(sx.max(1)), 0, self.w - 1).astype(int)
        y0 = np.clip(np.floor(sy.min(1)), 0, self.h - 1).astype(int)
        y1 = np.clip(np.ceil(sy.max(1)), 0, self.h - 1).astype(int)
        den = (sy[:, 1] - sy[:, 2]) * (sx[:, 0] - sx[:, 2]) + (sx[:, 2] - sx[:, 1]) * (sy[:, 0] - sy[:, 2])
        keep &= (np.abs(den) > 1e-12) & (x1 >= x0) & (y1 >= y0) & (sx.max(1) >= 0) & (sy.max(1) >= 0) \
            & (sx.min(1) < self.w) & (sy.min(1) < self.h)
        tris = np.nonzero(keep)[0]
        if not len(tris):
            return
        shade = 0.5 + 0.5 * np.clip(N @ self.light, 0, 1)
        layers = batch.get("layer")
        unit = 2e-4 * (self.span or 4) if offset else 0.0
        th, tw = (tex.shape[0], tex.shape[1]) if tex is not None else (1, 1)
        bw, bh = x1 - x0 + 1, y1 - y0 + 1
        for chunk in np.array_split(tris, max(1, int((bw[tris] * bh[tris]).sum() // 2_000_000) + 1)):
            cnt = bw[chunk] * bh[chunk]
            t = np.repeat(chunk, cnt)
            start = np.repeat(np.cumsum(cnt) - cnt, cnt)
            k = np.arange(len(t)) - start
            px = x0[t] + k % bw[t]
            py = y0[t] + k // bw[t]
            gx, gy = px + 0.5, py + 0.5
            ax, ay, bx, by, cx, cy = sx[t, 0], sy[t, 0], sx[t, 1], sy[t, 1], sx[t, 2], sy[t, 2]
            l0 = ((by - cy) * (gx - cx) + (cx - bx) * (gy - cy)) / den[t]
            l1 = ((cy - ay) * (gx - cx) + (ax - cx) * (gy - cy)) / den[t]
            l2 = 1 - l0 - l1
            inside = (l0 >= -1e-9) & (l1 >= -1e-9) & (l2 >= -1e-9)
            t, px, py, l0, l1, l2 = t[inside], px[inside], py[inside], l0[inside], l1[inside], l2[inside]
            if self.fov:
                w0, w1, w2 = l0 / sz[t, 0], l1 / sz[t, 1], l2 / sz[t, 2]
                ws = w0 + w1 + w2
                z = 1 / ws
                b0, b1, b2 = w0 / ws, w1 / ws, w2 / ws
            else:
                z = l0 * sz[t, 0] + l1 * sz[t, 1] + l2 * sz[t, 2]
                b0, b1, b2 = l0, l1, l2
            if self.q:
                # as a GPU does it: depth interpolated per triangle in float32 from that triangle's own vertices,
                # stored at 24-bit precision (steps of self.q), compared with LESS (ties keep what was drawn first)
                f = np.float32
                z = (l0.astype(f) * sz[t, 0].astype(f) + l1.astype(f) * sz[t, 1].astype(f)
                     + l2.astype(f) * sz[t, 2].astype(f)).astype(float)
                z = np.round(z / self.q) * self.q
            if layers is not None:
                z = z - layers[t] * unit
            vis = z < self.z[py, px]
            t, px, py, z, b0, b1, b2 = t[vis], px[vis], py[vis], z[vis], b0[vis], b1[vis], b2[vis]
            if tex is not None:
                u = b0 * UV[t, 0, 0] + b1 * UV[t, 1, 0] + b2 * UV[t, 2, 0]
                v = b0 * UV[t, 0, 1] + b1 * UV[t, 1, 1] + b2 * UV[t, 2, 1]
                col = tex[np.clip(((1 - v % 1.0) * th).astype(int), 0, th - 1),
                          np.clip(((u % 1.0) * tw).astype(int), 0, tw - 1)].astype(float)
            else:
                col = np.tile(np.array([150.0, 185, 210, 90]), (len(t), 1))
            if mode == "solid":
                ok = col[:, 3] >= 26                                  # alpha cut-out (< 0.1 discarded)
                t, px, py, z, col = t[ok], px[ok], py[ok], z[ok], col[ok]
                if batch.get("lit"):
                    lit = col[:, :3]
                elif emissive is not None and self.ambient < 1:
                    # IV: an emissive light keeps its texture and gets its colour laid over it at the light's brightness;
                    # any other lit light shows its own texture at full brightness
                    em, level, coloured = np.asarray(emissive[:3]), emissive[3], emissive[4]
                    lit = (col[:, :3] * shade[t, None] * self.ambient * (1 - level) + em * 255 * level if coloured
                           else col[:, :3])
                elif emissive is not None:
                    lit = np.clip(col[:, :3] * 0.5 + np.asarray(emissive) * 255 * 0.7, 0, 255)
                else:
                    lit = col[:, :3] * shade[t, None] * self.ambient
                pix = py * self.w + px
                order = np.lexsort((z, pix))
                pix, z, lit = pix[order], z[order], lit[order]
                first = np.ones(len(pix), bool)
                first[1:] = pix[1:] != pix[:-1]
                pix, z, lit = pix[first], z[first], lit[first]
                zf = self.z.reshape(-1)
                win = z < zf[pix]
                zf[pix[win]] = z[win]
                self.rgb.reshape(-1, 3)[pix[win]] = lit[win]
                self.covered.reshape(-1)[pix[win]] = True
            else:
                pix = py * self.w + px
                order = np.argsort(-z, kind="stable")                # far to near
                rgbf = self.rgb.reshape(-1, 3)
                a = col[order, 3:4] / 255.0 * batch.get("alpha", 1.0)
                c = col[order, :3] * (1.0 if batch.get("lit") else shade[t[order], None] * self.ambient)
                for p_, a_, c_ in zip(pix[order], a, c):
                    rgbf[p_] = rgbf[p_] * (1 - a_) + c_ * a_

    def image(self, ss: int = 1):
        from PIL import Image
        np = _np()
        img = Image.fromarray(np.clip(self.rgb, 0, 255).astype("uint8"))
        return img.resize((self.w // ss, self.h // ss), Image.LANCZOS) if ss > 1 else img


def light_levels(j: dict, values: dict, tick: int = 0, with_level: bool = False) -> dict:
    """light object -> (r, g, b) emissive colour when on (wiki Pack-Making-JSON-Lights: brightness starts at 0;
    move y adds, x multiplies, z sets; visibility gates; rot sets the colour; a light with no active translation is
    on at 100%). Keys are (source, object): source "body" or the installed part's key (a part's lights read the
    car's variables, as IV's parts fall through to their vehicle). with_level: (colour, brightness 0..1, light dict)."""
    np = _np()
    out = {}
    pvals = {**values, **{f"parent_{k}": v for k, v in values.items()}}
    for src, l in _all_lights(j):
        vals = values if src == "body" else pvals
        _light(out, src, l, vals, tick, with_level, np)
    return out


def _all_lights(j: dict):
    for l in j["lights"]:
        yield "body", l
    for key, info in sorted(j.get("parts", {}).items()):
        for l in info.get("lights", []):
            yield key, l


def _light(out, src, l, values, tick, with_level, np):
    """One light into out (see light_levels)."""
    b, gated, colour = 0.0, False, None
    on, moved = True, False
    for o in l.get("brightness", []):
        v = op_value(o, values, tick)
        lo, hi = o.get("min", 0.0), o.get("max", 0.0)
        inside = lo <= v <= hi
        if o["op"] == "stop":
            gated = gated or inside
            continue
        if o["op"] == "go":
            gated = gated and not inside
            continue
        if gated:
            continue
        if o["op"] == "show" and not inside:
            on = False
            break
        ax = o.get("axis", [0, 0, 0])
        if o["op"] == "move":
            moved = True
            if ax[0]:
                b *= clamp_amount(o, v, ax[0])
            elif ax[1]:
                b += clamp_amount(o, v, ax[1])
            else:
                b = clamp_amount(o, v, ax[2])
        elif o["op"] == "rot":
            c = np.clip(np.asarray(ax) * v + o.get("offset", 0.0), 0, 1)
            colour = c if colour is None else np.clip(colour + c, 0, 1)
    if not moved:
        b = 1.0
    if l.get("isElectric"):
        b *= min(values.get("electric_power", 0.0) / 12.0, 1.0)
    if on and b > 0.05:
        if colour is None:
            hexc = str(l.get("color", "#FFFFFF")).lstrip("#")
            try:
                colour = np.array([int(hexc[k:k + 2], 16) / 255 for k in (0, 2, 4)])
            except ValueError:
                colour = np.ones(3)
        level = min(b, 1.0)
        rgb = tuple(float(x) * level for x in colour)
        out[(src, l["object"])] = (tuple(float(x) for x in colour), level, l) if with_level else rgb


def light_kinds(j: dict) -> dict:
    """light object -> kind, from what switches it (the packs name their variables, not their lamps):
    head (headlight), brake, tail+brake (dim with the ignition or lights, bright when braking), reverse (engine_reversed), indicator (turn signals), tail (on with the ignition,
    behind the cabin), interior (buttons/dash: player_interacting, or ignition lights inside the cabin),
    beacon (cycle only), always (no switch)."""
    kinds = {}
    for src, l in _all_lights(j):
        vs = {o.get("var") for o in l.get("brightness", [])} - {None}
        name = l["object"].lower()
        if vs & {"left_turn_signal", "right_turn_signal"}:
            k = "indicator"
        elif "brake" in vs:
            k = "tail+brake" if vs & {"engine_magneto", "headlight", "running_light"} else "brake"
        elif "headlight" in vs or "running_light" in vs:
            k = "head"
        elif "engine_reversed" in vs:
            k = "reverse"
        elif vs & {"player_interacting", "player_cursor_hovered"} or "glovebox" in name or "dash" in name:
            k = "interior"
        elif "engine_magneto" in vs:
            k = "tail" if ("tail" in name or "rear" in name or "back" in name) else "running"
        elif vs == {"cycle"}:
            k = "beacon"
        elif not vs:
            k = "always"
        else:
            k = "other"
        kinds[l["object"] if src == "body" else f"{src}/{l['object']}"] = k
    return kinds


LIGHTS_ON = {"headlight": 1.0, "running_light": 1.0, "electric_power": 12.0, "engines_running": 1.0,
             "engine_running": 1.0, "engine_magneto": 1.0, "brake": 1.0, "left_turn_signal": 1.0,
             "right_turn_signal": 1.0}
# night tiles: (label, yaw, values, tick); tick 12 is in the on part of a [10, 10, 0] blinker and of the last lamp of
# a sequential one ([0, 5, 15], [5, 5, 10], [10, 5, 5]: ticks 2, 7 and 12 light them one after another)
_NIGHT_BASE = {"electric_power": 12.0, "engines_running": 1.0, "engine_running": 1.0, "engine_magneto": 1.0}
_HAZARDS = {"left_turn_signal": 1.0, "right_turn_signal": 1.0}
NIGHT = [("night: front, headlights", 30, {**_NIGHT_BASE, "headlight": 1.0, "running_light": 1.0}, 0),
         ("night: rear, lights on", 150, {**_NIGHT_BASE, "headlight": 1.0, "running_light": 1.0}, 0),
         ("night: rear, braking", 150, {**_NIGHT_BASE, "headlight": 1.0, "running_light": 1.0, "brake": 1.0}, 0),
         ("night: rear, reversing", 210, {**_NIGHT_BASE, "headlight": 1.0, "running_light": 1.0,
                                         "engine_reversed": 1.0}, 0),
         ("night: hazards (blink on)", 330, {**_NIGHT_BASE, **_HAZARDS}, 12),
         ("night: rear, hazards tick 2", 150, {**_NIGHT_BASE, **_HAZARDS}, 2),
         ("night: rear, hazards tick 7", 150, {**_NIGHT_BASE, **_HAZARDS}, 7),
         ("night: rear, hazards tick 12", 150, {**_NIGHT_BASE, **_HAZARDS}, 12)]


class CarRender:
    """A converted car, ready to draw at any pose."""

    def __init__(self, packs: Packs, cfg: dict, entry):
        from PIL import Image
        np = _np()
        self.c = car(packs, cfg, entry)
        self.j = self.c["json"]
        self.files = self.c["files"]
        self.packs = packs
        self._tex = {}
        self.Image = Image

    def texture(self, path):
        np = _np()
        if path not in self._tex:
            src = self.files[f"assets/{NS}/{path}"]
            blob = self.packs.read(*src) if isinstance(src, tuple) else src
            self._tex[path] = np.asarray(self.Image.open(io.BytesIO(blob)).convert("RGBA"))
        return self._tex[path]

    def world(self, values, tick=0):
        return scene(self.j, self.c["body"], self.c["part_meshes"], values, instruments=True, tick=tick)

    def bounds(self, world):
        np = _np()
        pts = np.concatenate([w["P"].reshape(-1, 3) for w in world])
        return pts.min(0), pts.max(0)

    def draw(self, r: Raster, world, variant=0, lights=None, offset=True, highlight=None, overlays=True, masks=True):
        """masks: draw only the triangles the drawn-triangle masks keep for the texture worn, as the client does."""
        paint = self.j["variants"][variant]["textures"][0] if self.j["variants"] else None
        blend = []
        for b in world:
            if not overlays and b["kind"] == "translucent":
                continue
            path = paint if b["src"] == "body" or b["tex"] == "paint" else b["tex"]
            if masks and "image" not in b and b["src"] != "instrument":
                own = self.j["masks"] if b["src"] == "body" else self.j["parts"].get(b["src"], {}).get("masks", {})
                entry = next((e for e in own.get(b["obj"], []) if path in e["textures"]), None)
                if entry:
                    keep = mask_bits(entry, len(b["P"]))
                    if not keep.any():
                        continue
                    b = {**b, **{k: b[k][keep] for k in ("P", "UV", "N", "layer")}}
            tex = b["image"] if "image" in b else self.texture(path) if path else None
            if b["kind"] == "window":
                blend.append((b, None))
                continue
            if b["kind"] in ("translucent", "overlay"):
                blend.append((b, tex))
                continue
            em = lights.get((b["src"], b["obj"])) if lights else None
            if highlight and (b["src"], b["obj"]) in highlight:
                em = highlight[(b["src"], b["obj"])]
            r.draw(b, tex, emissive=em, offset=offset)
        for b, tex in blend:
            r.draw(b, tex, offset=offset, mode="blend")


def _view(r: Raster, lo, hi, yaw: float, pitch: float, span_pad=1.12):
    np = _np()
    c = (lo + hi) / 2
    yr, pr = math.radians(yaw), math.radians(pitch)
    d = np.array([math.sin(yr) * math.cos(pr), math.sin(pr), math.cos(yr) * math.cos(pr)])
    up = (0, 1, 0) if abs(pitch) < 89 else (0, 0, 1)
    ext = hi - lo
    r.camera(c + d * 20, c, up=up, span=float(max(ext)) * span_pad)


def render_car(cr: CarRender, view: str, size=(360, 270), ss=2, variant=0, values=None, offset=True, focus=None,
               lights=False):
    """One picture. view: yaw:<deg> (0 = from the front, 90 = from the car's left), top, under, interior, close."""
    np = _np()
    values = dict(values or {})
    if lights:
        values.update(LIGHTS_ON)
    world = cr.world(values)
    lo, hi = cr.bounds(cr.world({}))
    # raw close-ups emulate a 24-bit depth buffer seen from 32 blocks (near plane 0.05): steps of 32^2 / (0.05 * 2^24)
    r = Raster(size[0] * ss, size[1] * ss, quantize=0.0 if offset else 32 ** 2 / (0.05 * 2 ** 24))
    if view.startswith("yaw:"):
        _view(r, lo, hi, float(view[4:]), 22)
    elif view == "top":
        _view(r, lo, hi, 0, 90)
    elif view == "under":
        _view(r, lo, hi, 0, -90)
    elif view == "interior":
        seat = cr.j["seats"][0]["pos"] if cr.j["seats"] else [0.5, 0.5, 1.0]
        eye = np.array(seat, float) + [0, EYE_ABOVE_SEAT, 0]
        r.camera(eye, eye + [0, -0.3, 1.0], fov=80)
    elif view == "close":
        at, n, span = focus
        at = np.asarray(at, float)
        n = np.asarray(n, float)
        r.camera(at + n * 6, at, up=(0, 1, 0) if abs(n[1]) < 0.9 else (0, 0, 1), span=span)
    cr.draw(r, world, variant, light_levels(cr.j, values) if lights else None, offset=offset)
    return r.image(ss)


def draw_flares(r: Raster, world, levels: dict) -> int:
    """IV's flares: a soft disc per lit blendable component with a flare size, at its pos (moved with its light's
    object), seen only from in front of its axis and only where nothing nearer hides it. Returns how many were drawn."""
    np = _np()
    yy, xx = np.mgrid[0:r.h, 0:r.w]
    drawn = 0
    for b in world:
        if (b["src"], b["obj"]) not in levels:
            continue
        colour, level, l = levels[(b["src"], b["obj"])]
        m = b["M"]
        if level <= 0.05:
            continue
        for c in l.get("components", []):
            if not c.get("flareWidth"):
                continue
            pos = m[:3, :3] @ np.asarray(c["pos"], float) + m[:3, 3]
            axis = m[:3, :3] @ np.asarray(c.get("axis", [0, 0, 1]), float)
            to_eye = (r.eye - pos) if r.fov else -r.fwd
            facing = float(axis @ to_eye) / max(np.linalg.norm(axis) * np.linalg.norm(to_eye), 1e-9)
            if facing <= 0.05:
                continue
            sx, sy, sz = (a[0] for a in r._project(pos[None, :]))
            if not (0 <= sx < r.w and 0 <= sy < r.h):
                continue
            span = 2 * math.tan(math.radians(r.fov) / 2) * sz if r.fov else r.span
            rx = c["flareWidth"] / 2 / span * r.w                # IV: a camera-facing quad, width x height
            ry = c.get("flareHeight", c["flareWidth"]) / 2 / span * r.w
            if r.z[int(sy), int(sx)] < sz - max(0.15, 0.02 * (r.span or 4)):
                continue                                   # behind something
            d2 = ((xx - sx) / max(rx, 1.0)) ** 2 + ((yy - sy) / max(ry, 1.0)) ** 2
            g = (np.clip(1 - np.sqrt(d2), 0, 1) ** 1.5 * level * facing)[..., None]
            r.rgb = r.rgb + np.asarray(colour) * 255 * g          # IV blends flares additively
            drawn += 1
    r.rgb = np.clip(r.rgb, 0, 255)
    return drawn


NIGHT_BG = (14, 16, 22)


def _night_lamps(levels: dict) -> dict:
    """light_levels(with_level) -> Raster.draw's night lamps: (r, g, b, brightness, coloured overlay?)."""
    return {k: (*col, lv, float(bool(l.get("emissive")))) for k, (col, lv, l) in levels.items()}


def render_night(cr: CarRender, yaw: float, values: dict, tick: int = 0, size=(300, 225), ss=2):
    """A night picture: dark sky, unlit surfaces at 18 %, the lit lights and their flares."""
    lo, hi = cr.bounds(cr.world({}))
    world = cr.world(values, tick)
    r = Raster(size[0] * ss, size[1] * ss, bg=NIGHT_BG)
    r.ambient = 0.18
    _view(r, lo, hi, yaw, 18)
    levels = light_levels(cr.j, values, tick, with_level=True)
    cr.draw(r, world, 0, _night_lamps(levels))
    draw_flares(r, world, levels)
    return r.image(ss)


def dash_values(j: dict, state: str) -> dict:
    """What the gauges read in the dashboard tiles: idle, or high (95 % of the engine's safe rpm at 30 blocks/s)."""
    e = next(p["engine"] for p in j["parts"].values() if "engine" in p)
    v = {"engine_rpm_safe": e["maxSafeRPM"], "engines_running": 1.0, "engine_running": 1.0, "engine_magneto": 1.0,
         "odometer": 1234.5, "engine_hours": 12.3, "engine_temp_ambient": 25.0}
    if state == "idle":
        return {**v, "engine_rpm": e["idleRPM"], "speed": 0.0, "fuel": 0.9, "engine_temp": 70.0, "electric_power": 12.0,
                "engine_gear": 0.0, "time": 6000.0}
    return {**v, "engine_rpm": 0.95 * e["maxSafeRPM"], "speed": 30.0, "fuel": 0.25, "engine_temp": 110.0,
            "electric_power": 14.0, "engine_gear": 3.0, "time": 1500.0}


def render_dash(cr: CarRender, values: dict, driver=True, night=False, size=(300, 225), ss=3):
    """The dashboard gauges straight on, from just in front of them: those by the driver, or
    the others (a clock in the middle of the dash), without whatever stands in front. None when the car has none there."""
    np = _np()
    world = cr.world(values)
    seat = cr.j["seats"][0]["pos"][0]
    groups = {}
    for b in world:
        if b["src"] == "instrument" and b["obj"].endswith("/0"):
            groups.setdefault(abs(b["P"].mean((0, 1))[0] - seat) < 0.45, []).append(b)
    dials = groups.get(driver)
    if not dials:
        return None
    pts = np.concatenate([b["P"].reshape(-1, 3) for b in dials])
    n = np.mean([b["N"][0] for b in dials], 0)
    at = (pts.min(0) + pts.max(0)) / 2
    half = np.linalg.norm(pts.max(0) - pts.min(0)) / 2
    r = Raster(size[0] * ss, size[1] * ss, **({"bg": NIGHT_BG} if night else {}))
    if night:
        r.ambient = 0.18
    fov = 70
    up = (0, 1, 0) if abs(n[1]) / np.linalg.norm(n) < 0.9 else (0, 0, 1)
    r.camera(at + n / np.linalg.norm(n) * max(half / math.tan(math.radians(fov / 2)) * 1.15, 0.1), at, up=up, fov=fov)
    r.span = 0.2                                                 # the decal offset scale for a view this close
    # cut away what stands between the camera and the dash (the steering wheel); the driver's-eye tile keeps it
    front = r.fwd @ at - max(0.06, half * 0.25)
    cut = []
    for b in world:
        keep = (b["P"] @ r.fwd).min(1) > front
        if b["src"] == "instrument" or keep.all():
            cut.append(b)
        elif keep.any():
            cut.append({**b, **{k: b[k][keep] for k in ("P", "UV", "N", "layer")}})
    cr.draw(r, cut, 0, _night_lamps(light_levels(cr.j, values, with_level=True)) if night else None)
    return r.image(ss)


def overlay_check(cr: CarRender, size=(200, 150)) -> float:
    """How much the translucent layers (mud, frost, snow build-up) change a clean car at rest: the mean colour
    difference over the car's pixels between a side view with them and one without (0 = nothing shows). A whole-body
    overlay drawn by mistake shows up as tens of levels."""
    np = _np()
    world = cr.world({})
    lo, hi = cr.bounds(world)
    out = []
    for overlays in (True, False):
        r = Raster(*size)
        _view(r, lo, hi, 60, 22)
        cr.draw(r, world, overlays=overlays)
        out.append((r.rgb.copy(), r.covered.copy()))
    mask = out[0][1] | out[1][1]
    return float(np.abs(out[0][0][mask] - out[1][0][mask]).mean()) if mask.any() else 0.0


def _sheet(cells, cols, cell, labels, title_rows=None, pad=6, head=0):
    from PIL import Image, ImageDraw, ImageFont
    try:
        small = ImageFont.truetype("/usr/share/fonts/TTF/DejaVuSans.ttf", 12)
        bold = ImageFont.truetype("/usr/share/fonts/TTF/DejaVuSans-Bold.ttf", 15)
    except OSError:
        small = bold = ImageFont.load_default()
    rows = (len(cells) + cols - 1) // cols
    sheet = Image.new("RGB", (cols * (cell[0] + pad) + pad, rows * (cell[1] + pad) + pad + head), (24, 24, 28))
    d = ImageDraw.Draw(sheet)
    for k, (im, lab) in enumerate(zip(cells, labels)):
        x, y = pad + (k % cols) * (cell[0] + pad), head + pad + (k // cols) * (cell[1] + pad)
        sheet.paste(im, (x, y))
        lines, cur = [], ""
        for word in lab.split(" "):                       # wrap to the cell
            if cur and d.textlength(cur + " " + word, font=small) > cell[0] - 10:
                lines.append(cur)
                cur = word
            else:
                cur = f"{cur} {word}".strip()
        lines.append(cur)
        for i, line in enumerate(lines):
            d.rectangle((x, y + 15 * i, x + d.textlength(line, font=small) + 8, y + 15 * i + 15), fill=(24, 24, 28))
            d.text((x + 4, y + 1 + 15 * i), line, font=small, fill=(235, 235, 235))
    return sheet, d, bold, small


def seen_from_outside(world, at, n) -> bool:
    """Can a player see the point `at` (a face looking along n)? True when a ray from it, along n or tilted 35° from
    n, leaves the car without hitting another face (Moller-Trumbore over every triangle)."""
    np = _np()
    P = np.concatenate([w["P"] for w in world])
    at, n = np.asarray(at, float), np.asarray(n, float)
    a = np.cross(n, [0, 1.0, 0]) if abs(n[1]) < 0.9 else np.cross(n, [1.0, 0, 0])
    a /= np.linalg.norm(a)
    b = np.cross(n, a)
    dirs = [n] + [n * math.cos(math.radians(35)) + v * math.sin(math.radians(35)) for v in (a, -a, b, -b)]
    e1, e2 = P[:, 1] - P[:, 0], P[:, 2] - P[:, 0]
    for d in dirs:
        o = at + d * 0.004
        h = np.cross(d, e2)
        det = (e1 * h).sum(1)
        ok = np.abs(det) > 1e-12
        f = np.where(ok, 1 / np.where(ok, det, 1), 0)
        s = o - P[:, 0]
        u = f * (s * h).sum(1)
        q = np.cross(s, e1)
        v = f * (q @ d)
        tt = f * (e2 * q).sum(1)
        hit = ok & (u >= 0) & (v >= 0) & (u + v <= 1) & (tt > 1e-4)
        if not hit.any():
            return True
    return False


def worst_area(cr: CarRender):
    """Where to look closest: the biggest overlap that would fight and that a player can see from outside.
    Returns (pick, focus or None, hidden pairs)."""
    pairs = sorted((p for p in cr.c["stats"]["coplanar"] if p["kind"] == "decal"),
                   key=lambda p: (p["a"][0] != "body", -p["area"]))      # the body's own first: what players look at
    if not pairs:
        return None, None, []
    world = cr.world({})
    hidden = []
    for p in pairs:
        if seen_from_outside(world, p["at"], p["n"]):
            span = max(0.5, min(1.6, math.sqrt(p["area"]) * 4))
            return p, (p["at"], p["n"], span), hidden
        hidden.append(p)
    return None, None, hidden


def preview(out_dir: Path, cfg: dict | None = None, packs: Packs | None = None, entries=None, detail=True):
    """Pictures of the launch set into out_dir: cars-pack-preview-v2.jpg (3 angles per car), cars-pack-closeups.jpg
    (the worst near-coplanar area per car, raw depth vs the client's decal offset) and, with detail, one sheet per car
    in sheets/<id>.jpg (8 yaws, top, under, interior, doors open, lights on, every paint)."""
    from PIL import Image, ImageDraw
    cfg = cfg or config()
    packs = packs or Packs(cfg)
    need_private(cfg)
    entries = entries or cfg["launch"]
    out_dir.mkdir(parents=True, exist_ok=True)
    cell = (360, 270)
    rows, closeups, report, light_report = [], [], {}, {}
    for e in entries:
        cr = CarRender(packs, cfg, e)
        j = cr.j
        opened = {v: 1.0 for v in j["initial"]}
        imgs = [render_car(cr, "yaw:35", cell), render_car(cr, "yaw:90", cell), render_car(cr, "yaw:215", cell, values=opened)]
        rows.append((j, imgs))
        pick, focus, hidden = worst_area(cr)
        if pick:
            closeups.append((j, pick, [render_car(cr, "close", (300, 300), 3, focus=focus, offset=False),
                                       render_car(cr, "close", (300, 300), 3, focus=focus, offset=True)], hidden))
        else:
            closeups.append((j, None, [], hidden))
        if detail:
            views = [(f"yaw:{y}", f"yaw {y}") for y in range(0, 360, 45)] + [("top", "top"), ("under", "underside"),
                                                                             ("interior", "driver's eye")]
            cells = [render_car(cr, v, (300, 225)) for v, _ in views]
            labels = [lab for _, lab in views]
            cells.append(render_car(cr, "yaw:215", (300, 225), values=opened)); labels.append("doors open (spawn: initial)")
            cells.append(render_car(cr, "yaw:30", (300, 225), lights=True)); labels.append("lights on")
            cells.append(render_car(cr, "yaw:150", (300, 225), lights=True)); labels.append("lights on, rear")
            for driver, where in ((True, "gauges"), (False, "other gauges")):
                for state, extra, lab in (("idle", {}, "idle"), ("high", {}, "95 % of safe rpm, 30 blocks/s"),
                                          ("high", {"headlight": 1.0}, "the same at night, headlights on")):
                    im = render_dash(cr, {**dash_values(j, state), **extra}, driver, bool(extra))
                    if im:
                        cells.append(im); labels.append(f"{where}: {lab}")
            kinds = light_kinds(j)
            for label, yaw, vals, tick in NIGHT:
                cells.append(render_night(cr, yaw, vals, tick))
                lit = {}
                for (src, obj), (_, lv, _) in light_levels(j, vals, tick, with_level=True).items():
                    k = kinds[obj if src == "body" else f"{src}/{obj}"]
                    lit[k] = max(lit.get(k, 0.0), lv)
                labels.append(label + ": " + (", ".join(f"{k} {lv:.0%}" for k, lv in sorted(lit.items())) or "none"))
            sheet, d, bold, small = _sheet(cells, 4, (300, 225), labels, head=30)
            counts = {k: list(kinds.values()).count(k) for k in dict.fromkeys(sorted(kinds.values()))}
            light_list = ", ".join(f"{k} {n}" for k, n in counts.items()) or "none"
            d.text((8, 7), f"{j['id']}  ·  {j['name']}  ·  {len(j['variants'])} paints  ·  lights: {light_list}",
                   font=bold, fill=(255, 230, 120))
            light_report[j["id"]] = {"kinds": counts, "objects": kinds}
            (out_dir / "sheets").mkdir(exist_ok=True)
            sheet.save(out_dir / "sheets" / f"{j['id']}.jpg", quality=90)
            sw = [render_car(cr, "yaw:35", (150, 112), 2, variant=k) for k in range(len(j["variants"]))]
            ssheet, d, bold, small = _sheet(sw, 8, (150, 112), [v["paint"][:18] for v in j["variants"]], head=30)
            d.text((8, 7), f"{j['id']}: every paint (rgb = index.json's representative colour)", font=bold, fill=(255, 230, 120))
            for k, v in enumerate(j["variants"]):
                x, y = 6 + (k % 8) * 156 + 130, 30 + 6 + (k // 8) * 118 + 92
                d.rectangle((x, y, x + 16, y + 16), fill=tuple(v.get("rgb", [0, 0, 0])), outline=(0, 0, 0))
            ssheet.save(out_dir / "sheets" / f"{j['id']}-paints.jpg", quality=90)
        report[j["id"]] = cr.c["stats"]["coplanar"]
        print(f"preview: {j['id']}", flush=True)
    # the overview
    from PIL import ImageFont
    sheet = Image.new("RGB", (3 * (cell[0] + 6) + 6 + 230, len(rows) * (cell[1] + 6) + 6), (24, 24, 28))
    d = ImageDraw.Draw(sheet)
    try:
        bold = ImageFont.truetype("/usr/share/fonts/TTF/DejaVuSans-Bold.ttf", 16)
        small = ImageFont.truetype("/usr/share/fonts/TTF/DejaVuSans.ttf", 12)
    except OSError:
        bold = small = ImageFont.load_default()
    for k, (j, imgs) in enumerate(rows):
        for c, im in enumerate(imgs):
            sheet.paste(im, (6 + c * (cell[0] + 6), 6 + k * (cell[1] + 6)))
        x0, y0 = 6 + 3 * (cell[0] + 6) + 4, 10 + k * (cell[1] + 6)
        d.text((x0, y0), j["name"], font=bold, fill=(255, 230, 120))
        pairs = report[j["id"]]
        dec = sum(sum(h.get("layers", [0])[1:]) for h in j["mesh"]["objects"].values())
        ov = overlay_check(cr)
        if ov > 2.0:
            print(f"preview: WARNING {j['id']}: translucent overlays change the clean car by {ov:.1f} levels", flush=True)
        lines = [j["id"], f"{len(j['variants'])} paints · {len(j['seats'])} seats", f"glass objects: {sum(1 for o in j['objects'] if o['kind'] in ('glass', 'window'))}",
                 f"decal triangles (layer>0): {dec}", f"would fight: {sum(1 for q in pairs if q['kind'] == 'decal')} object pairs",
                 f"overlay check: {ov:.2f} (0 = clean)", "3/4 front · left side · rear (doors open)",
                 "depth-buffered, textured, culled"]
        for i, line in enumerate(lines):
            d.text((x0, y0 + 24 + 16 * i), line, font=small, fill=(220, 220, 220))
    sheet.save(out_dir / "cars-pack-preview-v2.jpg", quality=90)
    # close-ups
    cs = (300, 300)
    sheet = Image.new("RGB", (2 * (cs[0] + 6) + 6 + 330, len(closeups) * (cs[1] + 6) + 6), (24, 24, 28))
    d = ImageDraw.Draw(sheet)
    for k, (j, pick, imgs, hidden) in enumerate(closeups):
        for c, im in enumerate(imgs):
            sheet.paste(im, (6 + c * (cs[0] + 6), 6 + k * (cs[1] + 6)))
        x0, y0 = 6 + 2 * (cs[0] + 6) + 4, 10 + k * (cs[1] + 6)
        d.text((x0, y0), j["name"], font=bold, fill=(255, 230, 120))
        if pick:
            lines = ["left: 24-bit depth at 32 blocks, no offset", "right: with the decal layers (client)", f"top:   {pick['a'][1][:34]}", f"under: {pick['b'][1][:34]}",
                     f"({pick['a'][0][:14]} / {pick['b'][0][:14]})", f"gap {pick['gap_min']:.5f} blocks · {pick['kind']}",
                     f"overlap {pick['area']:.4f} blocks² in {pick['tris']} tris"]
        else:
            lines = ["no overlap that would fight is visible from outside"]
        if hidden:
            lines.append(f"{len(hidden)} bigger pairs: largest overlap inside the body")
        for i, line in enumerate(lines):
            d.text((x0, y0 + 24 + 16 * i), line, font=small, fill=(220, 220, 220))
    sheet.save(out_dir / "cars-pack-closeups.jpg", quality=90)
    (out_dir / "coplanar.json").write_text(json.dumps(report, indent=1))
    if light_report:
        (out_dir / "lights.json").write_text(json.dumps(light_report, indent=1))
    print(f"cars_pack: previews in {out_dir}")


if __name__ == "__main__":
    args = sys.argv[1:]
    cmd = args[0] if args and args[0] in ("build", "survey", "preview") else "build"
    rest = args[1:] if args and args[0] in ("build", "survey", "preview") else args
    if cmd == "survey":
        survey()
    elif cmd == "preview":
        preview(Path(rest[0]) if rest else Path("cars-preview"), detail="--quick" not in rest)
    else:
        build(Path(rest[0]) if rest else ROOT / "client" / "cars" / "smp-cars.zip")
