"""Cars in the client (docs/CARS-PLAN.md § Client), without a browser:
  staging   post_stage ships the private car pack as loose files behind the login (and nothing without it)
  credit    the README credits the Immersive Vehicles authors in the agreed wording
  carlab    the overlay's plain-Java car classes (animation ops, clocks, modifiers, lights, assembly) against
            hand-computed values (carlab/CarLab.java), and every car of the real pack assembled at rest and posed"""
import gzip
import importlib.util
import json
import math
import subprocess
import zipfile
from pathlib import Path

import pytest

SMP = Path(__file__).resolve().parents[2]
PACK = SMP / "client/cars/smp-cars.zip"


def _post_stage():
    spec = importlib.util.spec_from_file_location("post_stage", SMP / "client/post_stage.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def test_staging_unpacks_the_pack_with_gz_twins(tmp_path, monkeypatch):
    ps = _post_stage()
    here = tmp_path / "client"
    (here / "cars").mkdir(parents=True)
    with zipfile.ZipFile(here / "cars/smp-cars.zip", "w") as z:
        z.writestr("assets/smpcars/index.json", '{"format": 1, "cars": []}')
        z.writestr("assets/smpcars/cars/x/body.bin", b"\0" * 64)
        z.writestr("assets/smpcars/cars/x/paint/0.png", b"png")
        z.writestr("CREDITS.txt", "credits")
    monkeypatch.setattr(ps, "HERE", here)
    site = tmp_path / "site"
    (site / "smp-cars/stale").mkdir(parents=True)
    ps.stage_cars(site)
    out = site / "smp-cars"
    assert not (out / "stale").exists()
    assert (out / "assets/smpcars/index.json").read_text() == '{"format": 1, "cars": []}'
    assert gzip.decompress((out / "assets/smpcars/cars/x/body.bin.gz").read_bytes()) == b"\0" * 64
    assert (out / "assets/smpcars/index.json.gz").is_file()
    assert not (out / "assets/smpcars/cars/x/paint/0.png.gz").exists()     # PNGs are compressed already
    assert (out / "CREDITS.txt").is_file()


def test_staging_without_a_pack_ships_no_cars(tmp_path, monkeypatch):
    ps = _post_stage()
    monkeypatch.setattr(ps, "HERE", tmp_path)
    site = tmp_path / "site"
    (site / "smp-cars").mkdir(parents=True)
    ps.stage_cars(site)
    assert not (site / "smp-cars").exists()


def test_staging_refuses_paths_outside_the_folder(tmp_path, monkeypatch):
    ps = _post_stage()
    (tmp_path / "cars").mkdir()
    with zipfile.ZipFile(tmp_path / "cars/smp-cars.zip", "w") as z:
        z.writestr("../evil.txt", "x")
    monkeypatch.setattr(ps, "HERE", tmp_path)
    with pytest.raises(SystemExit):
        ps.stage_cars(tmp_path / "site")


def test_readme_credits_the_car_authors():
    text = " ".join((SMP / "README.md").read_text().split())
    assert ("Cars: Immersive Vehicles Official Content Pack by DonBruce64 and the Immersive Vehicles team, and Official "
            "Automobile Pack by Mr_Mulle and the Immersive Vehicles team. Used with the authors' permission on this "
            "private server only") in text


def test_build_builds_cars_only_with_the_private_inputs():
    text = (SMP / "client/build.sh").read_text()
    assert "cars.local.json" in text and ".cache/smp-cars" in text and "building WITHOUT cars" in text


# ------------------------------------------------------------------------------------------------ the plain-Java core
@pytest.fixture(scope="module")
def carlab(tmp_path_factory):
    out = tmp_path_factory.mktemp("carlab")
    r = subprocess.run([SMP / "client/test/carlab/build.sh", out], capture_output=True, text=True, timeout=180)
    assert r.returncode == 0, r.stderr[-3000:]
    return r.stdout.strip().splitlines()[-1]


def _run(cp, *args):
    r = subprocess.run(["java", "-Xmx1g", "-XX:+UseSerialGC", "-cp", cp, "net.minecraft.client.web.smp.CarLab", *map(str, args)],
                       capture_output=True, text=True, timeout=300)
    return r.returncode, r.stdout if r.returncode == 0 else r.stderr + r.stdout


def test_carlab_unit(carlab):
    rc, out = _run(carlab, "unit")
    assert rc == 0 and out.strip().endswith("OK"), out[-4000:]


RANGES = {"tick": (0, 900), "speed": (0, 30), "velocity": (0, 30), "engine_rpm": (700, 6500), "engine_temp": (20, 115), "electric_power": (0, 14),
          "engine_temp_ambient": (-10, 45), "time": (0, 24000), "rudder": (-45, 45), "engine_gear": (-1, 5), "engine_hours": (0, 900),
          "engine_rpm_safe": (4000, 6500), "slip": (-75, 75), "slip_degrees": (-40, 40), "pitch": (-30, 30), "roll": (-20, 20),
          "acceleration": (-0.05, 0.05), "lateral_acceleration": (-12, 12), "vertical_speed": (-5, 5), "terrain_distance": (0, 3),
          "engine_rotation": (0, 900), "engine_driveshaft_rotation": (0, 900), "ground_rotation": (0, 900),
          "ground_angular_velocity": (-90, 90), "turn_indicator": (-5, 5), "rain_strength": (0, 2), "engine_sin": (-1, 1),
          "engine_cos": (-1, 1), "engine_driveshaft_sin": (-1, 1), "engine_driveshaft_cos": (-1, 1)}
FRACTION = {"throttle", "brake", "fuel", "fuel_percent", "random", "engine_rpm_percent", "engine_rpm_percent_safe",
            "engine_rpm_percent_revlimit", "engine_gearshift", "engine_gearshift_hvertical", "engine_gearshift_hhorizontal"}


def _state(cp, j, body, meshes, on, k):
    """The car in one whole state, by the pack tool: every variable its animations read at some value, one tick of the
    modifiers, then everything drawn, lit and shown on the dashboard."""
    import random
    rng = random.Random(f"{j['id']} {k}")
    names, timed = set(), set()

    def walk(o):
        if isinstance(o, dict):
            if isinstance(o.get("var"), str) and o.get("op"):
                n = o["var"].removeprefix("parent_")
                names.add(n)
                if any(o.get(x) for x in ("dur", "fdelay", "rdelay", "skip_f", "skip_r")):
                    timed.add(n)                       # a timed op reads on or off
            for a, b in o.items():
                if a != "sounds":
                    walk(b)
        elif isinstance(o, list):
            for b in o:
                walk(b)
    walk(j)
    own = {m["var"] for x in (j, *j["parts"].values()) for m in x.get("modifiers") or []}
    values = dict(on)
    for n in sorted((names | {"engine_hours", "electric_power"}) - own - {"cycle"} - set(on)):
        if n.startswith("part_"):
            continue
        lo, hi = RANGES.get(n, (0, 1))
        v = rng.uniform(lo, hi) if n in RANGES or n in FRACTION else float(rng.random() < 0.5)
        values[n] = float(v > 0) if n in timed else round(v) * 1.0 if n == "engine_gear" else round(v, 4)
    tick = [0, 7, 12, 23, 41][k]
    after = cp.eval_modifiers(j.get("modifiers"), values, tick)
    mods = {f"0 {m['var']}": after.get(m["var"], 0.0) for m in j.get("modifiers") or []}
    mats = cp.object_matrices(j["objects"], after, tick)
    items, gauges, lights = [], [], {}
    for s in [None] + [s for s in j["slots"] if s.get("part")]:
        for w in cp.scene({**j, "slots": [s] if s else []}, body, meshes, values, tick=tick):
            if (w["src"] == "body") == (s is None):
                items.append([s["slot"] if s else 0, w["obj"], *[float(x) for x in w["M"][:3].ravel()], w["alpha"]])
        if s:
            info = j["parts"][s["part"]]
            got = cp.eval_modifiers(info.get("modifiers"), {**after, **cp.instance_values(s)}, tick)
            mods.update({f"{s['slot']} {m['var']}": got.get(m["var"], 0.0) for m in info.get("modifiers") or []})
    levels = cp.light_levels(j, after, tick, with_level=True)
    for s in [None] + [s for s in j["slots"] if s.get("part")]:
        for (src, obj), (col, level, _) in levels.items():
            if src == ("body" if s is None else s["part"]):
                lights[f"{s['slot'] if s else 0} {obj}"] = [*[float(x) for x in col], min(1.0, float(level))]
    lit = cp.instruments_lit(j, after)
    for s in j["instruments"]:
        d = j["instrument_defs"].get(s["instrument"])
        pre, vis = mats.get(s.get("after"), (cp._move([0, 0, 0]), True))
        m, shown = cp.ops_matrix(s.get("ops"), after, tick=tick)
        if not d or not vis or not shown:
            continue
        base = pre @ m @ cp.slot_matrix({"pos": s["pos"], "rot": s["rot"]}) @ cp._rot([0, 1, 0], 180) @ cp._scale([s["scale"] / 16] * 3)
        for i, c in enumerate(d["components"]):
            local, shown, uv = cp.component_quad(c, after, tick)
            if shown:
                gauges.append({"layer": i, "m": [float(x) for x in (base @ local)[:3].ravel()], "overlay": bool(c.get("overlay")),
                               "lit": bool(lit and c.get("lights_up") or c.get("always_lit")),
                               **({"text": cp.instrument_text(c, after)} if "text" in c else {"uv": [float(x) for x in uv.ravel()]})})
    return {"name": f"state {k}", "tick": tick, "values": values, "mods": mods, "items": items, "lights": lights, "gauges": gauges}


def _reference_poses(path):
    """Every car assembled by the pack tool's own `scene` (tools/cars_pack.py, the reference in § Pack "Assembly") in a few
    poses, before any modifier tick: item = [slot, object, the 3x4 matrix row by row]."""
    import importlib.util as iu
    spec = iu.spec_from_file_location("cars_pack", SMP / "tools/cars_pack.py")
    cp = iu.module_from_spec(spec)
    spec.loader.exec_module(cp)
    modifiers = cp.eval_modifiers
    out = {}
    with zipfile.ZipFile(PACK) as z:
        read = lambda p: z.read(f"assets/smpcars/{p}")
        for c in json.loads(read("index.json"))["cars"]:
            j = json.loads(read(c["car"]))
            meshes = {k: cp.mesh_from_bin(p["mesh"]["objects"], read(p["mesh"]["bin"])) for k, p in j["parts"].items()}
            body = cp.mesh_from_bin(j["mesh"]["objects"], read(j["mesh"]["bin"]))
            doors = sorted({v for v in j["initial"] if v.startswith("door_")})
            on = {v: 1.0 for v in j["initial"] if not v.startswith("door_")}
            cp.eval_modifiers = lambda mods, values, tick=0: dict(values)          # poses, not a tick of the modifiers
            poses = []
            for name, open_, rudder, lit in (("rest", 0.0, 0.0, False), ("doors open", 1.0, 0.0, False),
                                             ("full lock, lights", 0.0, 40.0, True)):
                values = {**on, **{d: open_ for d in doors}, "rudder": rudder, "electric_power": 12.0,
                          "engine_temp_ambient": 20.0, "engine_temp": 20.0, "fuel": 1.0, "fuel_percent": 1.0, "engine_cos": 1.0,
                          **{k: float(lit) for k in ("headlight", "left_turn_signal", "right_turn_signal", "brake", "engine_magneto")}}
                items = []
                for s in [None] + [s for s in j["slots"] if s.get("part")]:       # slot by slot: scene() names parts, not slots
                    one = {**j, "slots": [s] if s else [], "objects": j["objects"]}
                    for w in cp.scene(one, body, meshes, values):
                        if (w["src"] == "body") == (s is None):
                            items.append([s["slot"] if s else 0, w["obj"], *[float(x) for x in w["M"][:3].ravel()]])
                poses.append({"name": name, "doors": {d: open_ for d in doors}, "rudder": rudder, "lights": lit, "items": items})
            cp.eval_modifiers = modifiers
            out[c["id"]] = {"poses": poses, "states": [_state(cp, j, body, meshes, on, k) for k in range(5)],
                            "lean": _lean_series(cp, j)}
    path.write_text(json.dumps(out))


def _lean_series(cp, j):
    """cars_pack.lean_drive's synthetic drive, tick by tick at full precision, for CarLab to match to the last digit:
    the car's whole modifier list (the "delta" rule included) with the TRUE lean inputs (CARS-PLAN Later owner
    decisions, item 14), a 5 s corner at 8 m/s² and 10 m/s then 5 s straight, and from fresh a 1 s stop at 8 m/s² then
    4 s standing. Each tick: the inputs, then every lean variable of the car and of each part slot."""
    lat, speed, brake = 8.0, 10.0, 8.0
    yaw = math.degrees(lat / speed) / 20
    lean = set(cp.LEAN_INPUTS)
    grew = True
    while grew:
        grew = False
        for m in j.get("modifiers") or []:
            if m["var"] not in lean and any(o.get("var") in lean for o in m.get("ops", [])):
                lean.add(m["var"])
                grew = True
    watch = sorted(lean - set(cp.LEAN_INPUTS))
    slots = [(s["slot"], s["part"]) for s in j["slots"] if s.get("part") and any(
        any(o.get("var") in cp.LEAN_INPUTS for o in m.get("ops", [])) for m in j["parts"][s["part"]].get("modifiers") or [])]

    def run(inputs):
        vals, parts, out = {"engine_reversed": 0.0, "pitch": 0.0, "roll": 0.0}, {s: {} for s, _ in slots}, []
        for li, ti, ac in inputs:
            vals.update(lateral_acceleration=li, turn_indicator=ti, acceleration=ac)
            vals = cp.eval_modifiers(j.get("modifiers") or [], vals)
            row = {"in": [li, ti, ac], "car": {v: vals.get(v, 0.0) for v in watch}}
            for s, key in slots:
                pv = cp.eval_modifiers(j["parts"][key]["modifiers"], {**vals, **parts[s]})
                parts[s] = {m["var"]: pv[m["var"]] for m in j["parts"][key]["modifiers"]}
                row[str(s)] = dict(parts[s])
            out.append(row)
        return out
    return {"corner": run([(lat, yaw, 0.0)] * 100 + [(0.0, 0.0, 0.0)] * 100),
            "stop": run([(0.0, 0.0, -brake / cp.LEAN_ACCEL_PER)] * 20 + [(0.0, 0.0, 0.0)] * 80)}


@pytest.mark.skipif(not PACK.exists(), reason="no car pack here (tools/cars_pack.py, private)")
def test_carlab_every_car(carlab, tmp_path):
    """Every car: wheels roll forwards, steer to the asked angle, travel; and the assembly equals the pack tool's,
    in fixed poses and in five whole states each (modifiers, lights and gauges too)."""
    _reference_poses(tmp_path / "poses.json")
    rc, out = _run(carlab, "pack", PACK, tmp_path / "poses.json")
    assert rc == 0 and out.strip().endswith("OK"), out[-4000:]
    # what each driver holds (CarLab.bars): the quad's handlebars, ten steering wheels
    assert out.count("steering: handlebars") == 1 and out.count("steering: wheel") == 10, out[-4000:]


@pytest.mark.skipif(not PACK.exists(), reason="no car pack here (tools/cars_pack.py, private)")
def test_every_decal_layer_has_its_own_depth_offset():
    """A mesh's layer k is drawn at depth offset k, k + 1 (translucent, or an emissive lamp's glow over it) or k + 2 (the
    pane over a covered lamp) in SmpCars; SmpRenderTypes clamps the offset to CAR_LAYERS - 1, so a deeper layer would
    silently share its offset with the one below and fight it again. The pack's deepest layer (cars_pack
    DECAL_LAYERS_MAX) + 2 must stay under CAR_LAYERS."""
    import re
    src = (SMP / "client/overlay/target_teavm_263/src/main/java/net/minecraft/client/renderer/rendertype/SmpRenderTypes.java").read_text()
    car_layers = int(re.search(r"CAR_LAYERS = (\d+);", src).group(1))
    cars = (SMP / "client/overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp/SmpCars.java").read_text()
    assert "k + (over ? 1 : 0)" in cars and "CAR_LIT, k + 1," in cars and "CAR_TRANSLUCENT, k + 2," in cars, \
        "the offsets SmpCars draws a layer at changed: update this test's + 2"
    deepest = {}
    with zipfile.ZipFile(PACK) as z:
        for name in z.namelist():
            if name.endswith("/car.json") and "/cars/" in name:
                j = json.loads(z.read(name))
                heads = [j["mesh"]["objects"]] + [p["mesh"]["objects"] for p in j.get("parts", {}).values() if p.get("mesh")]
                deepest[j["id"]] = max(len(h.get("layers") or [0]) - 1 for hs in heads for h in hs.values())
    assert len(deepest) == 11, deepest
    assert max(deepest.values()) + 2 < car_layers, f"a layer deeper than CAR_LAYERS {car_layers} allows: {deepest}"


def _mips(alpha):
    """SmpCarTexture's levels of one texture's alpha (edges clamp), at most MIPS more and while both sides can halve."""
    import numpy as np
    out = [alpha.astype(np.int64)]
    a = out[0]
    h0, w0 = a.shape
    while len(out) <= 4 and (w0 >> len(out)) > 0 and (h0 >> len(out)) > 0:
        h, w = a.shape
        h2, w2 = max(1, h >> 1), max(1, w >> 1)
        ys, xs = np.arange(h2) * 2, np.arange(w2) * 2
        y1, x1 = np.minimum(h - 1, ys + 1), np.minimum(w - 1, xs + 1)
        q = [a[np.ix_(ys, xs)], a[np.ix_(ys, x1)], a[np.ix_(y1, xs)], a[np.ix_(y1, x1)]]
        on = [k >= 26 for k in q]
        solid = sum(o.astype(np.int64) for o in on)
        drawn = sum(np.where(o, k, 0) for o, k in zip(on, q))
        # SmpCarTexture.mean: drawn when two of four were (their mean alpha), else kept under the cut
        a = np.where(solid >= 2, (drawn + solid // 2) // np.maximum(solid, 1), np.minimum(25, (sum(q) + 2) // 4))
        out.append(a)
    return out


@pytest.mark.skipif(not PACK.exists(), reason="no car pack here (tools/cars_pack.py, private)")
def test_no_invisible_triangle_shows_at_a_distance():
    """A triangle the client draws (the pack's drawn-triangle masks applied, as SmpCarDef.mesh does, for every texture it
    can wear) that is see-through at full size must stay see-through at every mip level of SmpCarTexture: the
    alpha-weighted mips would otherwise give it a faint ghost from a distance (a police light bar on a roof). Exact rule
    (cars_pack.tri_drawn: every texel the UV triangle overlaps), cut 26, 1 for blended overlays."""
    import sys
    import numpy as np
    sys.path.insert(0, str(SMP / "tools"))
    import cars_pack
    cfg = cars_pack.config()
    if not cfg["private"]:
        pytest.skip("no client/cars.local.json (tools/cars_pack.py)")
    packs = cars_pack.Packs(cfg, fetch=False)
    bad, masked = [], 0
    for e in cfg["launch"]:
        cr = cars_pack.CarRender(packs, cfg, e)
        car, j = cr.j["id"], cr.j
        levels = {}
        for b in cr.world({}):
            if b["kind"] == "window" or "image" in b or b["src"] == "instrument":
                continue
            texs = cars_pack.object_textures(j, b["src"]) if b["src"] == "body" or b["tex"] == "paint" else \
                [b["tex"]] if b["tex"] else None
            if not texs:
                continue
            own = j["masks"] if b["src"] == "body" else j["parts"].get(b["src"], {}).get("masks", {})
            cut = cars_pack.alpha_cut(b["kind"])
            for path in texs:
                entry = next((x for x in own.get(b["obj"], []) if path in x["textures"]), None)
                draws = cars_pack.mask_bits(entry, len(b["UV"])) if entry else np.ones(len(b["UV"]), bool)
                masked += int((~draws).sum())
                if (path, cut) not in levels:
                    levels[path, cut] = [a >= cut for a in _mips(cr.texture(path)[..., 3])]
                full = cars_pack.tri_drawn(b["UV"], levels[path, cut][0])
                for k, m in enumerate(levels[path, cut][1:], 1):
                    ghost = draws & ~full & cars_pack.tri_drawn(b["UV"], m)
                    if ghost.any():
                        bad.append(f"{car} {b['src']}/{b['obj']} in {path.split('/')[-1]}: {int(ghost.sum())} "
                                   f"see-through triangles show at mip level {k}")
                        break
    objs = sorted({" ".join(m.split(" in ")[0].split()[:2]) for m in bad})
    assert not bad, f"{len(bad)} ghosts in {len(objs)} objects: {objs}; e.g. {bad[:6]}"
    assert masked > 0, "the masks hide nothing: are they in the pack?"
