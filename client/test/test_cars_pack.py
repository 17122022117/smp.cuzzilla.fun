"""tools/cars_pack.py: the private Immersive Vehicles car pack (docs/CARS-PLAN.md § Pack).

The pack tests need the pinned jars in ~/.cache/smp-cars (tools/cars_pack.py downloads them) and the private
client/cars.local.json (which IV vehicle each of our ids is built from); they are skipped without them (CI). The format,
assembly, decal, leak and brand-word tests always run. The IV assets are all rights reserved, used with the authors'
permission for this private server only: nothing from them may ever be tracked in git."""
import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path

import numpy as np
import pytest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import cars_pack  # noqa: E402

CFG = cars_pack.config()
IDS = [e["id"] for e in CFG["launch"]]
JARS = [cars_pack.CACHE / f"{ns}-{s['version_id']}.jar" for ns, s in CFG["sources"].items()]
needs_jars = pytest.mark.skipif(not all(p.is_file() for p in JARS) or not CFG["private"],
                                reason="no IV jars cached or no client/cars.local.json (tools/cars_pack.py)")
OPS = set(cars_pack.OPS.values())


@pytest.fixture(scope="module")
def packs():
    return cars_pack.Packs(CFG, fetch=False)


@pytest.fixture(scope="module")
def built(packs):
    return {e["id"]: cars_pack.car(packs, CFG, e) for e in CFG["launch"]}


# ------------------------------------------------------------------------------------------------------ always (CI)
def test_the_tracked_config_holds_pins_and_neutral_ids_only():
    raw = json.loads((ROOT / "client" / "cars.json").read_text())
    for ns, s in raw["sources"].items():
        assert re.fullmatch(r"[0-9a-f]{128}", s["sha512"]), ns
        assert s["url"].startswith("https://cdn.modrinth.com/") and s["version_id"] in s["url"]
        assert s["credit"]
    assert 8 <= len(raw["launch"]) <= 12
    for e in raw["launch"]:
        assert set(e) == {"id", "name"}, "upstream pointers live in the private client/cars.local.json"
        assert re.fullmatch(r"[a-z][a-z0-9_]{2,23}", e["id"]) and e["name"]
    assert len({e["id"] for e in raw["launch"]}) == len(raw["launch"])
    assert "road" not in raw and "wheels" not in raw
    ex = json.loads((ROOT / "client" / "cars.example.json").read_text())
    assert set(ex) >= {"road", "cars"} and all("source" in c for c in ex["cars"].values())


def test_no_iv_asset_or_private_file_is_ever_tracked():
    """Permission condition: the IV files stay in the private, gitignored pack; the source map and the server's
    geometry file are private too."""
    tracked = subprocess.run(["git", "ls-files"], cwd=ROOT, capture_output=True, text=True, check=True).stdout.split("\n")
    assert not [t for t in tracked if t.startswith("client/cars/")]
    assert not [t for t in tracked if t.endswith(".jar") and not t.endswith("gradle-wrapper.jar")]
    iv = re.compile(r"(mtsofficialpack|oamp|smpcars)/(objmodels|textures|sounds|jsondefs|cars|parts)/|smp-cars\.zip$")
    assert not [t for t in tracked if iv.search(t)]
    for private in ("client/cars/smp-cars.zip", "client/cars.local.json", "smp/private/cars-geometry.json"):
        assert private not in tracked
        assert subprocess.run(["git", "check-ignore", "-q", private], cwd=ROOT).returncode == 0, private


# Real car brands and models from the packs' vehicle names (cars worker B, 2026-12-21), as sha256 prefixes so this
# test doesn't spell them. WHOLE: short words matched as whole words; SUB: (length, hash) matched anywhere inside a
# lower-cased alphanumeric token (camelCase and ids included). The same words are in the gitignored
# docs/leak-patterns.local.md for the pre-push scan.
WHOLE = {"3bc175e9ce56d1fc", "96e3955426b1ce0c", "b2808c947ea04c19", "b942714f0ecb8e42", "cbff49e8baaa6fac"}
SUB = {(5, "42b43812398b0f63"), (6, "69d4211f8999a5de"), (6, "b54e9b94d54566b6"), (6, "e15111c1fd75d9f5"),
       (7, "573abb3ca06e6abb"), (7, "62262770a95d9e8c"), (7, "642e70238bceefca"), (7, "a92f6bdb75789bcc"),
       (7, "bc5d416e8df605df"), (7, "e417e8673d1c4465"), (7, "f5977f78d0f7e817"), (8, "39abbea5fcf5bb6f"),
       (8, "917ebb3396b2ff2e"), (8, "ad87d60c18b5bc11"), (9, "69e57086fff46042"), (9, "9e48bad6e31c1282"),
       (10, "aa59343f9ebb354f"), (11, "e30e77b560e50a52")}


def _h(w: str) -> str:
    return hashlib.sha256(w.encode()).hexdigest()[:16]


def brand_hits(text: str) -> list[str]:
    low = text.lower()
    hits = [w for w in set(re.findall(r"[a-z]+", low)) if _h(w) in WHOLE]
    lengths = {n for n, _ in SUB}
    subs = {h for _, h in SUB}
    for tok in set(re.findall(r"[a-z0-9]+", low)):
        for n in lengths:
            for i in range(len(tok) - n + 1):
                if _h(tok[i:i + n]) in subs:
                    hits.append(tok)
    return hits


def test_the_brand_word_check_works():
    assert brand_hits("a neutral car, the Diplomat, with wheellarge and carseat_black") == []
    assert not brand_hits("we can afford it")                       # whole-word entries only match whole words


def test_no_tracked_file_names_a_real_car_brand():
    """Every tracked file uses our neutral ids and names (owner 2026-12-21); so does everything players see (owner 2026-12-29:
    CarNamesTest, qol/test_car_names.py)."""
    tracked = subprocess.run(["git", "ls-files"], cwd=ROOT, capture_output=True, text=True, check=True).stdout.split("\n")
    bad = {}
    for t in tracked:
        p = ROOT / t
        if not t or not p.is_file() or p.stat().st_size > 4_000_000:
            continue
        blob = p.read_bytes()
        if b"\0" in blob[:8192]:
            continue
        hits = brand_hits(blob.decode("utf-8", "replace"))
        if hits:
            bad[t] = len(hits)
    assert not bad, f"brand words in tracked files (counts): {bad}"


def test_loose_json_reads_ivs_lenient_json():
    blob = b'{"a": [00, -05, 1.05], // c\n "b": "x//y", /* d */ "c": {"e": 0.5,},}'
    assert cars_pack.loose_json(blob) == {"a": [0, -5, 1.05], "b": "x//y", "c": {"e": 0.5}}


def test_translate_keeps_runtime_variables_and_folds_the_rest():
    fold = cars_pack.Fold({1, 2}, keep={"hasOpenTop"})
    ops, hidden = cars_pack.translate([
        {"animationType": "rotation", "variable": "rudder", "centerPoint": [1, 0, 2], "axis": [0, -1, 0]},
        {"animationType": "visibility", "variable": "part_present_1", "clampMin": 1, "clampMax": 1},   # folded: shown
        {"animationType": "rotation", "variable": "!door_l", "axis": [0, 60, 0], "duration": 10},
        {"animationType": "translation", "variable": "engine_rpm_1", "axis": [0, 0.001, 0]},
        {"animationType": "visibility", "variable": "10_10_0_cycle", "clampMin": 1, "clampMax": 1},
        {"animationType": "visibility", "variable": "hasOpenTop", "clampMin": 1, "clampMax": 1},      # a modifier's
        {"animationType": "visibility", "variable": "parent_brake", "clampMin": 1, "clampMax": 1},
        {"animationType": "visibility", "variable": "engine_powered", "clampMin": 1, "clampMax": 1},
        {"animationType": "rotation", "variable": "door_tailgate_8", "axis": [-90, 0, 0]},
    ], fold)
    assert not hidden
    assert [o.get("var") for o in ops] == ["rudder", "door_l", "engine_rpm", "cycle", "hasOpenTop", "brake",
                                           "engine_powered", "door_tailgate_8"]
    assert ops[1]["inv"] is True and ops[1]["dur"] == 10 and ops[3]["cycle"] == [10, 10, 0]
    _, hidden = cars_pack.translate([{"animationType": "visibility", "variable": "part_present_7", "clampMin": 1,
                                      "clampMax": 1}], fold)
    assert hidden, "a slot we leave empty hides what needs it"
    _, hidden = cars_pack.translate([{"animationType": "visibility", "variable": "config_innerwindows", "clampMin": 1,
                                      "clampMax": 1}], fold)
    assert not hidden, "the packs' inner glass is on"
    ops, hidden = cars_pack.translate([
        {"animationType": "inhibitor", "variable": "engines_running", "clampMin": 0, "clampMax": 0},
        {"animationType": "visibility", "variable": "Siren", "clampMin": 1, "clampMax": 1}], fold)
    assert not hidden and ops[1] == {"op": "show", "const": 0.0, "min": 1.0, "max": 1.0}, \
        "after a stop/go a constant visibility stays an op (the gate decides at run time)"
    ops, _ = cars_pack.translate([{"animationType": "rotation", "variable": "engine_rpm_2", "axis": [1, 0, 0]}], fold)
    assert ops == [], "a second engine we don't have moves nothing"


def test_ops_follow_ivs_semantics():
    m, vis = cars_pack.ops_matrix([{"op": "rot", "var": "door_l", "center": [1, 0, 0], "axis": [0, 90, 0]}],
                                  {"door_l": 1.0})
    p = m @ [2, 0, 0, 1]
    assert vis and np.allclose(p[:3], [1, 0, -1]), "90° about +y (right hand) around the centre point"
    m, vis = cars_pack.ops_matrix([{"op": "move", "var": "x", "axis": [0, 2, 0], "min": 0.0, "max": 1.5}], {"x": 1.0})
    assert np.allclose(m[:3, 3], [0, 1.5, 0]), "clamped to max"
    _, vis = cars_pack.ops_matrix([{"op": "show", "var": "x", "min": 1.0, "max": 1.0}], {"x": 0.0})
    assert not vis
    _, vis = cars_pack.ops_matrix([{"op": "stop", "var": "x", "min": 0.0, "max": 0.0},
                                   {"op": "show", "const": 0.0, "min": 1.0, "max": 1.0}], {"x": 0.0})
    assert vis, "an active inhibitor skips what follows"
    v = cars_pack.eval_modifiers([{"var": "top", "max": 1, "ops": [{"op": "move", "var": "door_l", "axis": [0, 0, 1.0]},
                                                                    {"op": "move", "var": "door_r", "axis": [0, 1.0, 0]}]}],
                                 {"door_l": 1.0, "door_r": 1.0})
    assert v["top"] == 1.0, "z sets, y adds, then clamped"


def test_a_part_slot_never_mirrors_geometry():
    """wiki Pack-Making-JSON-Part-Slots: isMirrored only flags the part; right-side wheels are turned by rot."""
    m = cars_pack.slot_matrix({"pos": [-1, 0, 2], "rot": [0, 180, 0], "mirrored": True, "scale": [0.5, 0.5, 0.5]})
    assert np.allclose(m[:3, :3] @ [1, 0, 0], [-0.5, 0, 0]) and np.allclose(m[:3, 3], [-1, 0, 2])
    assert np.linalg.det(m[:3, :3]) > 0
    assert cars_pack.instance_values({"pos": [-1, 0, 2]})["part_ismirrored"] == 1.0
    assert cars_pack.instance_values({"pos": [1, 0, 2], "mirrored": True, "inverse_mirroring": True})["part_ismirrored"] == 0


def _quad(z, u, name, src="body", normal=1.0):
    P = np.array([[[0, 0, z], [1, 0, z], [1, 1, z]], [[0, 0, z], [1, 1, z], [0, 1, z]]], float)
    if normal < 0:
        P = P[:, ::-1]
    return {"src": src, "obj": name, "kind": "solid", "tex": "t", "P": P, "UV": np.full((2, 3, 2), u),
            "N": np.tile([0, 0, normal], (2, 1)), "layer": np.zeros(2)}


def test_the_coplanar_check_finds_decals_and_ignores_what_cannot_fight():
    def colour(b, uvs):                                        # u 0.1 blue, 0.5 red; one texture, one level
        uvs = np.asarray(uvs).reshape(-1, 2)
        return np.where((uvs[:, :1] > 0.4), [255, 0, 0, 255], [0, 0, 255, 255]).reshape(1, 1, -1, 4)
    pairs, tops = cars_pack.coplanar_pairs([_quad(0, 0.1, "panel"), _quad(0.0005, 0.5, "badge")], colour)
    assert [(p["a"][1], p["b"][1], p["kind"]) for p in pairs] == [("badge", "panel", "decal")]
    assert abs(pairs[0]["gap_min"] - 0.0005) < 1e-9 and abs(pairs[0]["area"] - 1.0) < 1e-6
    layers = cars_pack.decal_layers([_quad(0, 0.1, "panel"), _quad(0.0005, 0.5, "badge")], tops)
    assert layers == {("body", "badge"): {0: 1, 1: 1}}
    same, _ = cars_pack.coplanar_pairs([_quad(0, 0.1, "a"), _quad(0, 0.12, "b")], colour)
    assert [p["kind"] for p in same] == ["same_look"], "the same colour where they overlap cannot show a fight"
    back, _ = cars_pack.coplanar_pairs([_quad(0, 0.1, "out"), _quad(0, 0.5, "in", normal=-1.0)], colour)
    assert back == [], "opposite faces never fight (back faces are culled)"
    far, _ = cars_pack.coplanar_pairs([_quad(0, 0.1, "a"), _quad(0.005, 0.5, "b")], colour)
    assert [p["kind"] for p in far] == ["near"], "a 0.005 gap holds in a 24-bit depth buffer at play range"


def test_binary_meshes_round_trip_with_layers():
    m = {"o": {"v": [0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 1, 0], "uv": [0, 0, 1, 0, 1, 1, 0, 1], "n": [0, 0, 1] * 4,
               "i": [0, 1, 2, 0, 2, 3]}}
    cars_pack.set_layers(m["o"], {0: 1})
    assert m["o"]["i"] == [0, 2, 3, 0, 1, 2] and m["o"]["L"] == [0, 1]
    head, blob = cars_pack.mesh_bin(m)
    assert head["o"]["layers"] == [1, 1] and len(blob) % 4 == 0
    back = cars_pack.mesh_from_bin(head, blob)["o"]
    assert back["i"] == m["o"]["i"] and np.allclose(back["v"], m["o"]["v"]) and np.allclose(back["uv"], m["o"]["uv"])


def test_paint_labels_and_display_names_come_from_the_variant_names():
    names = ["Blue Roadster", "OCP™ Butter Roadster", "Red Roadster [Stripe]"]
    assert cars_pack.paint_label(names) == ["Blue", "Butter", "Red [Stripe]"]
    assert cars_pack.model_name(names) == "Roadster"


def test_building_without_the_private_map_stops_with_a_clear_message(tmp_path):
    cfg = cars_pack.config(local=tmp_path / "missing.json")
    assert not cfg["private"] and not cfg["road"]
    with pytest.raises(SystemExit, match="cars.local.json is missing"):
        cars_pack.need_private(cfg)


# ------------------------------------------------------------------------------------------- with the jars (local)
@needs_jars
def test_the_cached_jars_match_the_pins(packs):
    for ns, s in CFG["sources"].items():
        path = cars_pack.CACHE / f"{ns}-{s['version_id']}.jar"
        assert hashlib.sha512(path.read_bytes()).hexdigest() == s["sha512"]


def walk_ops(node, out):
    if isinstance(node, dict):
        if "op" in node:
            out.append(node)
        for v in node.values():
            walk_ops(v, out)
    elif isinstance(node, list):
        for v in node:
            walk_ops(v, out)
    return out


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_every_launch_car_parses_completely(built, packs, cid):
    c = built[cid]
    j, files = c["json"], c["files"]
    assert j["id"] == cid and j["name"] and j["display"]
    assert j["objects"] and j["slots"] and j["wheels"] and j["collisions"] and j["physics"]["emptyMass"]
    assert j["seats"] and (j["seats"][0].get("driver") or cid == "quad")
    for h in j["mesh"]["objects"].values():
        assert h["verts"] and h["tris"]
    assert f"assets/{cars_pack.NS}/{j['mesh']['bin']}" in files
    assert all(set(v) >= {"sub", "paint", "rgb", "textures", "bytes"} for v in j["variants"])
    assert all(f"assets/{cars_pack.NS}/{t}" in files for v in j["variants"] for t in v["textures"])
    assert all(t.startswith(f"cars/{cid}/paint/") for v in j["variants"] for t in v["textures"])
    for key, info in j["parts"].items():
        assert re.fullmatch(r"[a-z_]+_[0-9a-f]{8}", key)
        assert f"assets/{cars_pack.NS}/{info['mesh']['bin']}" in files
        if info["texture"] and info["texture"] != "paint":
            assert f"assets/{cars_pack.NS}/{info['texture']}" in files
    assert j["sounds"] and all(f"assets/{cars_pack.NS}/sounds/{s}.ogg" in files for d in j["sounds"] for s in d["sounds"])
    keep = {m["var"] for m in j["modifiers"]} | {f"parent_{m['var']}" for m in j["modifiers"]}
    for info in j["parts"].values():
        keep |= {m["var"] for m in info.get("modifiers", [])}
    for o in walk_ops(j, []):
        assert o["op"] in OPS
        if "var" in o:
            v = o["var"]
            assert (v in cars_pack.RUNTIME or v in keep or v == "engine_piston" or cars_pack.DOOR.match(v)
                    or cars_pack.SURFACE.match(v)), v
        else:
            assert isinstance(o["const"], float), o
    assert len(j["initial"]) == len(set(j["initial"])), "initial variables are listed once"
    assert not any(k.startswith(("engine_", "ground_onground", "door_")) for k in j["folded"]), j["folded"]
    defs = cars_pack.find_def(packs, CFG["launch"][IDS.index(cid)]["source"], "vehicles")[3]["definitions"]
    assert len(j["variants"]) == sum(1 for v in defs if not v.get("constants")), "every colour, never police ones"


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_the_frame_is_right_handed_with_the_driver_on_the_left(built, cid):
    """+x = the car's left, +z forward: left-hand-drive cars put the driver and the steering wheel at x > 0, and the
    front wheels (z > 0 side, the ones that steer) are ahead of the rear axle at the origin."""
    j = built[cid]["json"]
    if cid != "quad":
        assert j["seats"][0]["pos"][0] > 0
        steer = [o for o in j["objects"] if re.fullmatch(r"\$?steering(_?wheel)?", o["name"].lower())]
        assert steer, "a steering wheel object"
        world = cars_pack.scene(j, built[cid]["body"], built[cid]["part_meshes"], {})
        pts = np.concatenate([b["P"].reshape(-1, 3) for b in world if b["obj"] == steer[0]["name"]])
        assert pts[:, 0].mean() > 0
    steering = [w for w in j["wheels"] if w["steers"]]
    assert steering and all(w["pos"][2] > 0 for w in steering)
    assert min(abs(w["pos"][2]) for w in j["wheels"]) < 0.2, "origin at the rear axle"


@needs_jars
@pytest.mark.parametrize("cid", [i for i in IDS if i != "quad"])
def test_closed_cars_have_glass(built, cid):
    assert [o for o in built[cid]["json"]["objects"] if o["kind"] in ("glass", "window")]


@needs_jars
def test_dual_rear_wheels_are_grouped_by_axle(built):
    w = built["longhauler"]["json"]["wheels"]
    assert len(w) == 10
    duals = [x for x in w if "dual" in x]
    assert len(duals) == 8 and {x["axle"] for x in duals} == {1, 2}
    for axle in (1, 2):
        for side in ("left", "right"):
            pair = [x for x in duals if x["axle"] == axle and x["side"] == side]
            assert sorted(x["dual"] for x in pair) == ["inner", "outer"]
            assert abs(next(x for x in pair if x["dual"] == "outer")["pos"][0]) > abs(
                next(x for x in pair if x["dual"] == "inner")["pos"][0])


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_parts_using_the_cars_paint_are_drawn_with_it(built, packs, cid):
    j = built[cid]["json"]
    for key, info in j["parts"].items():
        pd = built[cid]["part_defs"][info["ref"]]
        assert (info["texture"] == "paint") == bool(pd.get("generic", {}).get("useVehicleTexture"))


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_every_overlap_that_would_fight_has_a_decal_layer(built, cid):
    """Near-coplanar overlapping faces (gap < ZFIGHT_GAP, different look) are the packs' own modelling (decals, lamp
    lenses, layered boxes): each one's top triangles carry layer > 0 so the client's polygon offset draws them right.
    The counts are pinned so a change in the conversion that adds overlaps (a misplaced part) shows up here."""
    c = built[cid]
    pairs = c["stats"]["coplanar"]
    decals = [p for p in pairs if p["kind"] == "decal"]
    layered = {name for name, h in c["json"]["mesh"]["objects"].items() if len(h.get("layers", [])) > 1}
    for info in c["json"]["parts"].values():
        layered |= {name for name, h in info["mesh"]["objects"].items() if len(h.get("layers", [])) > 1}
    for p in decals:
        assert p["a"][1] in layered, p
    assert len(decals) <= 20, [(p["a"], p["b"]) for p in decals]
    assert all(p["gap_min"] < cars_pack.NEAR_GAP for p in pairs)


@needs_jars
def test_the_pack_is_reproducible_within_budget_and_credits_the_authors(packs, tmp_path):
    a = cars_pack.build(tmp_path / "a.zip", CFG, packs, geometry_out=tmp_path / "geo.json")
    b = cars_pack.build(tmp_path / "b.zip", CFG, packs, geometry_out=None)
    assert a == b, "byte-identical rebuilds"
    import io
    import zipfile
    z = zipfile.ZipFile(io.BytesIO(a))
    credits = z.read("CREDITS.txt").decode()
    assert "DonBruce64" in credits and "Mr_Mulle" in credits and "private" in credits
    index = json.loads(z.read(f"assets/{cars_pack.NS}/index.json"))
    assert [c["id"] for c in index["cars"]] == IDS
    assert all(c["display"] and c["variants"] and all(len(v["rgb"]) == 3 for v in c["variants"]) for c in index["cars"])
    assert index["upfront_bytes"] < CFG["budget_upfront_mb"] * 1e6
    assert json.loads(z.read(f"assets/{cars_pack.NS}/sounds.json"))
    geo = json.loads((tmp_path / "geo.json").read_text())["cars"]
    assert sorted(geo) == sorted(IDS)
    for cid, g in geo.items():
        assert g["mass"] and g["wheels"] and g["collisions"] and g["bbox"]["min"][1] < g["bbox"]["max"][1]
        assert all(w["radius"] > 0.2 and w["width"] > 0.1 and "steer_ratio" in w and "axle" in w for w in g["wheels"])
        assert g["seats"][0]["driver"] or cid == "quad"
        assert all(s["eye"][1] > s["pos"][1] for s in g["seats"])
        assert all("min" in b and "max" in b for c in g["collisions"] for b in c["boxes"])
        shipped = next(c["variants"] for c in index["cars"] if c["id"] == cid)
        assert g["paints"] == [{"paint": v["paint"], "rgb": v["rgb"]} for v in shipped], "the server's paint n is the pack's variant n"


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_every_car_has_a_sound_for_each_role(built, cid):
    """Engine run loops, starter, horn, doors, skids and crashes: the client's sounds-by-rpm can't have holes."""
    roles = cars_pack.sound_roles(built[cid]["json"])
    assert all(roles[r] for r in cars_pack.SOUND_ROLES), {r: len(v) for r, v in roles.items()}


OVERLAY = re.compile(r"mudacc|frostacc|snowacc|dirt|rust", re.I)


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_build_up_overlays_are_invisible_on_a_clean_car(built, cid):
    """Mud, frost and snow build-up (IV variable modifiers driving blended translucent objects) start at 0: at the
    rest state every such object is hidden or fully transparent, and a rendered side view is unchanged by them."""
    c = built[cid]
    world = cars_pack.scene(c["json"], c["body"], c["part_meshes"], {})
    shown = [(b["src"], b["obj"], round(b["alpha"], 3)) for b in world
             if (b["kind"] == "translucent" or OVERLAY.search(b["obj"])) and b["alpha"] > 0]
    assert not shown, shown
    vals = cars_pack.eval_modifiers(c["json"]["modifiers"], {})
    assert all(vals.get(v, 0.0) == 0.0 for v in ("mudAcc", "frostAcc", "snowAcc"))
    cr = cars_pack.CarRender.__new__(cars_pack.CarRender)
    cr.c, cr.j, cr.files, cr._tex = c, c["json"], c["files"], {}
    cr.packs = cars_pack.Packs(CFG, fetch=False)
    from PIL import Image
    cr.Image = Image
    assert cars_pack.overlay_check(cr, (120, 90)) < 1.0


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_road_wheels_face_out_and_roll_forward(built, cid):
    """Every road wheel shows its hub outward: left (x > 0) unturned and not mirrored, right turned by yaw 180 and
    mirrored (IV negates a mirrored ground device's rotation, so both sides roll forward)."""
    j = built[cid]["json"]
    for s in j["slots"]:
        if s["type"] != "ground_wheel" or s.get("spare") or not s.get("part"):
            continue
        right = s["pos"][0] < 0
        vals = cars_pack.instance_values(s)
        assert round((s.get("rot") or [0, 0, 0])[1] % 360, 3) == (180.0 if right else 0.0), s
        mirrored = (right or bool(s.get("mirrored"))) != bool(s.get("inverse_mirroring"))
        assert mirrored == right, s
        assert vals["part_ismirrored"] == float(right)


@pytest.mark.parametrize("cycle, on", [
    ([10, 10, 0], range(11, 20)), ([0, 10, 10], range(1, 10)), ([5, 5, 10], range(6, 10)),
    ([0, 5, 15], range(1, 5)), ([10, 5, 5], range(11, 15)), ([5, 10, 40], range(6, 15))])
def test_cycle_is_off_on_off(cycle, on):
    """XXX_YYY_ZZZ_cycle = XXX ticks off, YYY on, ZZZ off, then again (wiki Animation-Variables: period X+Y+Z); on for
    X < t < X+Y, as IV itself computes it."""
    period, o = sum(cycle), {"var": "cycle", "cycle": cycle}
    assert {t for t in range(period) if cars_pack.op_value(o, {}, t)} == set(on)
    assert all(cars_pack.op_value(o, {}, t) == cars_pack.op_value(o, {}, t + period) for t in range(period))


def test_clamps_and_scales_as_iv_computes_them():
    """As in IV: each clamp on its own, 0 = no clamp; scaling: a factor of 0 counts as 1."""
    amt = cars_pack.clamp_amount
    assert amt({"min": -0.05, "max": 0.0, "offset": 0.021}, 0.0, -0.0035) == 0.021     # max 0 does not cap
    assert amt({"min": -0.05, "max": 0.0, "offset": 0.021}, 40.0, -0.0035) == -0.05
    assert amt({"min": 0.0, "max": 1.0}, -3.0, 1.0) == -3.0 and amt({"min": 0.0, "max": 1.0}, 3.0, 1.0) == 1.0
    m, vis = cars_pack.ops_matrix([{"op": "scale", "var": "speed", "axis": [0, 2, 0]}], {"speed": 0})
    assert vis and [m[i][i] for i in range(3)] == [1, 1, 1]
    m, _ = cars_pack.ops_matrix([{"op": "scale", "var": "speed", "axis": [0, 2, 0]}], {"speed": 1.5})
    assert [m[i][i] for i in range(3)] == [1, 3, 1]
    out = cars_pack.eval_modifiers([{"var": "a", "min": 0, "max": 2, "ops": [{"op": "move", "const": 9, "axis": [0, 1, 0]}]},
                                    {"var": "b", "set": 3, "ops": [{"op": "move", "const": 2, "axis": [1, 2, 0]}]}], {})
    assert out["a"] == 2 and out["b"] == 12                                            # 3 * (1*2)^2


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_nothing_a_car_really_has_is_folded_to_a_constant(built, cid):
    """A physical variable (speed, slip, temperature, time...) folded to 0 silently kills sounds and effects."""
    real = re.compile(r"^(?:parent_)?(?:speed|slip|slip_degrees|velocity|time|pitch|roll|fuel|odometer|rudder|throttle|"
                      r"brake|electric_power|rain_strength|temp_ambient|engine_.*|ground_(?!isflat).*)$")
    j = built[cid]["json"]
    folded = set(j["folded"]) | {k for p in j["parts"].values() for k in p.get("folded", {})}
    assert not {k for k in folded if real.match(k)}


@needs_jars
def test_frost_needs_cold(built):
    """A parked car frosts over below about 6 C and stays clean above it; a warm engine melts it."""
    mods = built["diplomat"]["json"]["modifiers"]

    def run(ticks, vals, frost=0.0):
        for _ in range(ticks):
            frost = cars_pack.eval_modifiers(mods, {**vals, "frostAcc": frost})["frostAcc"]
        return frost
    assert run(200, {}) == 0 and run(200, {"engine_temp_ambient": 10.0}) == 0
    cold = run(200, {"engine_temp_ambient": -5.0})
    assert cold > 5
    assert run(200, {"engine_temp_ambient": -5.0, "engines_running": 1.0, "engine_temp": 80.0}, cold) == 0


def test_light_brightness_rules():
    """wiki Pack-Making-JSON-Lights: visibility gates; no active translation = 100 %; y adds, x multiplies, z sets."""
    j = {"lights": [
        {"object": "&tail", "color": "FF0000", "brightness": [{"op": "show", "var": "engine_magneto", "min": 1.0, "max": 1.0}]},
        {"object": "&brake", "color": "FF0000", "brightness": [{"op": "move", "var": "engine_magneto", "axis": [0, 0.5, 0]},
                                                               {"op": "move", "var": "brake", "axis": [0, 0.75, 0]}]},
        {"object": "&mul", "color": "FFFFFF", "brightness": [{"op": "move", "var": "headlight", "axis": [2, 0, 0]}]}],
        "parts": {}}
    off = cars_pack.light_levels(j, {}, with_level=True)
    assert ("body", "&tail") not in off and ("body", "&brake") not in off
    on = cars_pack.light_levels(j, {"engine_magneto": 1.0}, with_level=True)
    assert on[("body", "&tail")][1] == 1.0
    assert on[("body", "&brake")][1] == 0.5
    braking = cars_pack.light_levels(j, {"engine_magneto": 1.0, "brake": 1.0}, with_level=True)
    assert braking[("body", "&brake")][1] == 1.0
    assert ("body", "&mul") not in cars_pack.light_levels(j, {"headlight": 1.0})       # 0 * 2: starts at 0


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_sequential_indicators_light_one_after_another(built, cid):
    """Lamps of one side with different cycles never overlap (the thunderclap's sweep); plain blinkers all agree."""
    sides = {}
    for src, l in cars_pack._all_lights(built[cid]["json"]):
        ops = l.get("brightness", [])
        for side in ("left_turn_signal", "right_turn_signal"):
            if any(o.get("var") == side for o in ops):
                sides.setdefault(side, set()).update(tuple(o["cycle"]) for o in ops if o.get("var") == "cycle")
    assert len(sides) == 2 and sides["left_turn_signal"] == sides["right_turn_signal"]
    steps = [c for c in sides["left_turn_signal"] if c != (10, 10, 0)]
    assert len(steps) == (3 if cid == "thunderclap" else 0)
    for t in range(20):
        lit = [c for c in steps if cars_pack.op_value({"var": "cycle", "cycle": c}, {}, t)]
        assert len(lit) == (1 if steps and t < 15 and t % 5 else 0), (t, lit)


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_lights_come_on(built, cid):
    """Every car has headlights and indicators; whatever rear lights it has light up in the night presets, part lights
    (a pickup's bed) included."""
    j = built[cid]["json"]
    kinds = cars_pack.light_kinds(j)
    assert "head" in kinds.values() and "indicator" in kinds.values(), kinds
    lit = set()
    for _, _, vals, tick in cars_pack.NIGHT:
        for t in ([tick] if not tick else range(40)):        # blinkers: somewhere in a whole blink cycle
            lit |= {k for k, (_, lv, _) in cars_pack.light_levels(j, vals, t, with_level=True).items() if lv > 0.05}
    names = {(o if "/" not in o else o.split("/", 1)[1]) for o in kinds}
    for src, l in cars_pack._all_lights(j):
        k = kinds[l["object"] if src == "body" else f"{src}/{l['object']}"]
        if k in ("head", "tail", "tail+brake", "brake", "reverse", "indicator"):
            assert (src, l["object"]) in lit, (k, src, l["object"])
    assert names


# ---- dashboard instruments
GAUGE_VARS = {"speed", "fuel", "engine_rpm", "engine_rpm_safe", "engine_temp", "electric_power", "engine_gear", "time",
              "odometer", "engine_hours"}


def test_gauge_component_maths():
    """As in IV: needles turn clockwise for a growing value, a plain translation moves the texture window."""
    needle = {"center": [0, 2], "scale": 1.0, "tex": [917, 192, 4, 128],
              "ops": [{"op": "rot", "var": "speed", "axis": [0, 0, 6.0], "offset": -120.0}]}

    def tip(speed):
        m, vis, _ = cars_pack.component_quad(needle, {"speed": speed})
        assert vis
        return (m @ [0, 64, 0, 1])[:2]
    assert tip(20)[1] > 60 and abs(tip(20)[0]) < 1e-6                 # mid scale: straight up
    assert tip(0)[0] < -50 and tip(40)[0] > 50                         # left of centre at 0, right at full scale
    gear = {"center": [0, 0], "scale": 2.0, "tex": [524, 960, 40, 40],
            "ops": [{"op": "move", "var": "engine_gear", "axis": [40, 0, 0], "min": -120.0, "max": 480.0}]}
    for g, left in ((0, 504), (3, 624), (-1, 464), (99, 984)):
        m, _, uv = cars_pack.component_quad(gear, {"engine_gear": g})
        assert uv[0].tolist() == [left, 940] and m[0][3] == 0, g
    fixed = {**gear, "move_component": True}
    m, _, uv = cars_pack.component_quad(fixed, {"engine_gear": 1})
    assert uv[0].tolist() == [504, 940] and m[0][3] == 40
    wider = {**gear, "extend_window": True}
    _, _, uv = cars_pack.component_quad(wider, {"engine_gear": 1})
    assert uv[0].tolist() == [504, 940] and uv[2].tolist() == [584, 980]
    text = {"text": {"var": "odometer", "factor": 1.0, "offset": 0.0, "format": "%06.1f"}}
    assert cars_pack.instrument_text(text, {"odometer": 12.34}) == "0012.3"


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_dashboard_instruments(built, cid):
    c = built[cid]
    j = c["json"]
    empty = [s["slot"] for s in j["instruments"] if not s["instrument"]]
    assert len(j["instruments"]) >= 2 and empty == ([4, 5] if cid == "prospector" else [])   # empty in the pack too
    assert {s["instrument"] for s in j["instruments"]} - {None} == set(j["instrument_defs"])
    assert not [ref for ref, d in c["part_defs"].items() if d.get("instruments")], "a part's gauges would be dropped"
    assert j["instruments_lit_by"] == "headlight"
    own = {m["var"] for m in j["modifiers"]}
    for key, d in j["instrument_defs"].items():
        assert d["components"] and "folded" not in d, key
        assert f"assets/{cars_pack.NS}/{d['texture']}" in c["files"], key
        for comp in d["components"]:
            assert comp["scale"] > 0 and ("tex" in comp) != ("text" in comp)
            used = {o["var"] for o in comp.get("ops", [])} | ({comp["text"]["var"]} if "text" in comp else set())
            assert used <= GAUGE_VARS and ("odometer" not in used or "odometer" in own), used
            if "tex" in comp:
                x, y, w, h = comp["tex"]
                assert 0 <= x - w / 2 and x + w / 2 <= 1024 and 0 <= y - h / 2 and y + h / 2 <= 1024, comp
    assert {"speed", "odometer"} <= {o["var"] for d in j["instrument_defs"].values() for k in d["components"]
                                     for o in [*k.get("ops", []), *([k["text"]] if "text" in k else [])]}


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_gauges_sit_in_the_car_and_face_the_driver(built, cid):
    c = built[cid]
    j = c["json"]
    world = cars_pack.scene(j, c["body"], c["part_meshes"], cars_pack.dash_values(j, "idle"), instruments=True)
    lo, hi = zip(*[(b["P"].min((0, 1)), b["P"].max((0, 1))) for b in world if b["src"] == "body"])
    lo, hi = np.min(lo, 0), np.max(hi, 0)
    dials = [b for b in world if b["src"] == "instrument" and b["obj"].endswith("/0")]
    assert len(dials) == len([s for s in j["instruments"] if s["instrument"]])
    for b in dials:
        at, n = b["P"].mean((0, 1)), b["N"][0]
        assert (at > lo).all() and (at < hi).all()
        eye = np.array(j["seats"][0]["pos"]) + [0, cars_pack.EYE_ABOVE_SEAT, 0]
        assert n @ (eye - at) > 0, "the driver would look at its back"
        size = np.ptp(b["P"].reshape(-1, 3), 0).max()
        assert 0.05 < size < 0.4


@needs_jars
def test_instrument_sheet_is_1024(built):
    import io

    from PIL import Image
    packs = cars_pack.Packs(CFG, fetch=False)
    seen = {}
    for c in built.values():
        for d in c["json"]["instrument_defs"].values():
            seen[d["texture"]] = c["files"][f"assets/{cars_pack.NS}/{d['texture']}"]
    assert len(seen) == 1                                             # one sheet, shared by every gauge
    for src in seen.values():
        assert Image.open(io.BytesIO(packs.read(*src))).size == (1024, 1024)


@needs_jars
def test_blinking_objects_follow_the_tick(built):
    """The sequential indicators' own visibility blinks too, not only their brightness."""
    c = built["thunderclap"]
    values = {"electric_power": 12.0, "left_turn_signal": 1.0}
    want = {0: set(), 2: {"&taillight_lll"}, 7: {"&taillight_ll"}, 12: {"&taillight_l"}, 17: set()}
    for tick, names in want.items():
        drawn = {b["obj"] for b in cars_pack.scene(c["json"], c["body"], c["part_meshes"], values, tick=tick)}
        assert {n for n in drawn if n.startswith("&taillight_")} == names, tick
        lit = {o for _, o in cars_pack.light_levels(c["json"], values, tick)}
        assert {n for n in lit if n.startswith("&taillight_")} == names, tick


SEATS = {"quad": 1, "prospector": 2, "crocodile": 2, "cagouille": 4, "diplomat": 4, "diplomat_estate": 6, "hippo": 6,
         "thunderclap": 2, "vandal": 4, "highwayman": 2, "longhauler": 2}
TRUNK_SEAT = {"cagouille", "diplomat"}                  # the owner's joke seat: lying in the trunk


def test_seat_rule():
    assert cars_pack.is_seat("seat", {}, "some:carseat")
    assert cars_pack.is_seat("seat", {"rot": [0, 180, 0]}, "mts:invisible_seat")       # turned round is still upright
    assert not cars_pack.is_seat("seat", {}, None)                                      # an empty slot
    assert not cars_pack.is_seat("seat", {"rot": [-90.0, 0.0, -90.0]}, "mts:invisible_standing")   # laid in the trunk
    assert not cars_pack.is_seat("ground_wheel", {}, "some:wheel")


def test_seat_counts_in_the_docs():
    """Every table in § Pack and the plan with a seats column states the counts the pack has."""
    found, col = {}, None
    for line in (ROOT / "docs" / "CARS-PLAN.md").read_text().splitlines():
        cells = [c.strip().strip("`") for c in line.strip().strip("|").split("|")] if line.startswith("|") else None
        if not cells:
            col = None
        elif col is None:
            col = next((k for k, c in enumerate(cells) if c.lower() == "seats"), -1)
        elif col >= 0 and cells[0] in SEATS:
            found.setdefault(cells[0], []).append(cells[col])
    want = {cid: {f"{n} + trunk" if cid in TRUNK_SEAT else str(n)} for cid, n in SEATS.items()}
    assert {cid: set(v) for cid, v in found.items()} == want


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_seats_are_real_and_inside_the_cabin(built, cid):
    c = built[cid]
    j = c["json"]
    assert len(j["seats"]) == SEATS[cid]
    assert j["seats"][0].get("driver") and sum(1 for s in j["seats"] if s.get("driver")) == 1
    slots = {s["slot"]: s for s in j["slots"]}
    world = cars_pack.scene(j, c["body"], c["part_meshes"], {})
    pts = np.concatenate([b["P"].reshape(-1, 3) for b in world if b["src"] == "body"])
    lo, hi = pts.min(0), pts.max(0)
    for seat in j["seats"]:
        s = slots[seat["slot"]]
        assert s["type"] == "seat"
        part = j["parts"].get(s.get("part"))
        assert part is None and cid == "quad" or part["type"].startswith("seat"), seat   # the quad: IV's invisible seat
        rx, _, rz = (list(s.get("rot") or [0, 0, 0]) + [0, 0, 0])[:3]
        assert abs(rx) < 30 and abs(rz) < 30, seat
        assert (np.array(seat["pos"]) > lo).all() and (np.array(seat["pos"]) < hi).all(), seat
    geo = c["geometry"]["seats"]
    assert [s["slot"] for s in geo] == [s["slot"] for s in j["seats"]]


def test_trunk_seat_rule():
    lying = {"rot": [-90.0, 0.0, -90.0]}
    assert cars_pack.is_trunk_seat("seat", lying, "mts:invisible_standing")
    assert not cars_pack.is_trunk_seat("seat", {}, "some:carseat")                   # a normal seat
    assert not cars_pack.is_trunk_seat("seat", lying, None)                           # empty
    objs = [{"name": "trunk", "ops": [{"op": "rot", "var": "door_trunk", "axis": [60, 0, 0]}]},
            {"name": "door_l", "ops": [{"op": "rot", "var": "door_l", "axis": [0, -60, 0]}]}]
    t = cars_pack.trunk_seat_of([(10, "seat", {"pos": [1, 2, 3], **lying}, "mts:invisible_standing")], objs)
    assert t == {"slot": 10, "pos": [1, 2, 3], "rot": [-90.0, 0.0, -90.0], "part": "mts:invisible_standing",
                 "lid": "trunk", "lid_var": "door_trunk"}
    assert cars_pack.trunk_seat_of([(6, "seat", {}, "some:carseat")], objs) is None


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_trunk_seat(built, cid):
    c = built[cid]
    j = c["json"]
    t = j["trunk_seat"]
    assert c["geometry"]["trunk_seat"] == t
    if cid not in TRUNK_SEAT:
        assert t is None
        return
    assert t["slot"] not in {s["slot"] for s in j["seats"]}
    assert t["rot"] == [-90.0, 0.0, -90.0] and t["part"] == "mts:invisible_standing"
    world = cars_pack.scene(j, c["body"], c["part_meshes"], {})
    pts = np.concatenate([b["P"].reshape(-1, 3) for b in world if b["src"] == "body"])
    pos = np.array(t["pos"])
    assert (pos > pts.min(0)).all() and (pos < pts.max(0)).all()
    assert pos[2] < min(s["pos"][2] for s in j["seats"]) - 0.5               # behind the rear seats
    lid = next(o for o in j["objects"] if o["name"] == t["lid"])
    assert any(o["op"] == "rot" and o["var"] == t["lid_var"] for o in lid["ops"])
    assert t["lid_var"] == "door_trunk"


BBOX_DROPS = {"quad": {"chains"}, "cagouille": {"&lightbar"}, "diplomat": {"&button_siren", "&lightbar_l", "&lightbar_r",
              "chains"}, "thunderclap": {"&button_siren", "&lightbar", "clock_dial", "sphere", "chains"},
              "longhauler": {"chains"}}      # the vandal's switch_light shows a few texels (exact texel rule)


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_bbox_is_what_is_drawn_at_rest(built, cid):
    c = built[cid]
    j, g = c["json"], c["geometry"]
    packs = cars_pack.Packs(CFG, fetch=False)
    world = cars_pack.scene(j, c["body"], c["part_meshes"], {})
    drawn = cars_pack.drawn_triangles(world, packs, c["files"], j)
    pts = np.concatenate([b["P"][d].reshape(-1, 3) for b, d in zip(world, drawn)])
    assert g["bbox"] == {"min": [round(float(x), 4) for x in pts.min(0)], "max": [round(float(x), 4) for x in pts.max(0)]}
    lo, hi = np.array(g["bbox"]["min"]) - 1e-4, np.array(g["bbox"]["max"]) + 1e-4
    for k in ("bbox_body", "bbox_wheels"):                              # both inside the whole, together the whole
        assert (np.array(g[k]["min"]) >= lo).all() and (np.array(g[k]["max"]) <= hi).all(), k
    both = np.minimum(g["bbox_body"]["min"], g["bbox_wheels"]["min"]), np.maximum(g["bbox_body"]["max"], g["bbox_wheels"]["max"])
    assert np.allclose(both[0], g["bbox"]["min"]) and np.allclose(both[1], g["bbox"]["max"])
    assert {b["obj"] for b, d in zip(world, drawn) if not d.any()} == BBOX_DROPS.get(cid, set())
    hidden = cars_pack.object_matrices(j["objects"], cars_pack.eval_modifiers(j["modifiers"], {}))  # hidden at rest: out
    assert not [b for b in world if b["src"] == "body" and not hidden.get(b["obj"], (0, True))[1]]
    for w in g["wheels"]:                                               # the wheels' hubs and the seats lie inside
        assert (np.array(w["pos"]) > lo).all() and (np.array(w["pos"]) < hi).all()
    for s in g["seats"]:
        assert (np.array(s["pos"]) > lo).all() and (np.array(s["pos"]) < hi).all()


@needs_jars
def test_police_light_bar_is_not_in_the_diplomats_hull(built):
    g = built["diplomat"]["geometry"]
    assert g["bbox"]["max"][1] == 1.4062 and g["bbox_body"]["max"][1] == 1.4062    # the roof, not the bar (1.625)
    assert g["bbox"]["min"][1] == -0.4125                                           # the tyres, not the chains


# ---- drawn-triangle masks
def test_tri_drawn_rule():
    mask = np.zeros((16, 16), bool)
    mask[2, 13] = True                                         # one opaque texel: column 13, row 2 from the top
    def uv(*pts):                                              # texel coordinates (x, row) -> OBJ uv
        return np.array([[[x / 16, 1 - y / 16] for x, y in pts]])
    assert cars_pack.tri_drawn(uv((13.9, 2.1), (14.5, 2.1), (14.5, 2.9)), mask)[0]      # a sliver touching it
    assert not cars_pack.tri_drawn(uv((14.1, 2.1), (15.5, 2.1), (15.5, 2.9)), mask)[0]  # beside it
    assert not cars_pack.tri_drawn(uv((1, 1), (10, 1), (1, 10)), mask)[0]               # a big transparent patch
    assert cars_pack.tri_drawn(uv((29.2, 2.2), (29.8, 2.2), (29.8, 2.8)), mask)[0]      # wraps around
    big = uv((0, 0), (40, 0), (0, 40))                                                  # covers it in its corner
    assert cars_pack.tri_drawn(big, mask)[0]
    edge = uv((10, 0), (16, 6), (10, 6))                       # the diagonal passes (13, 2)-(14, 3)'s corner: touches
    assert cars_pack.tri_drawn(edge, mask)[0]
    far = uv((10, 6), (16, 6), (16, 12))                       # below the texel's row
    assert not cars_pack.tri_drawn(far, mask)[0]


def _meshes(c):
    j = c["json"]
    yield "body", c["body"], j["objects"], j["masks"]
    for key, info in j["parts"].items():
        if key in c["part_meshes"]:
            yield key, c["part_meshes"][key], info["objects"], info.get("masks", {})


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_masks_match_the_rule_and_hide_nothing_drawn(built, cid):
    c = built[cid]
    j = c["json"]
    packs = cars_pack.Packs(CFG, fetch=False)
    alpha = cars_pack.texture_alpha(packs, c["files"])
    rng = np.random.default_rng(1)
    bary = rng.dirichlet([1, 1, 1], 256)
    for src, mesh, objects, masks in _meshes(c):
        texs = cars_pack.object_textures(j, src)
        assert set(masks) <= {o["name"] for o in objects}
        for o in objects:
            m = mesh.get(o.get("mesh", o["name"]))
            if not m or not m["i"]:
                continue
            uv = np.asarray(m["uv"], float).reshape(-1, 2)[np.asarray(m["i"], int).reshape(-1, 3)]
            entries = masks.get(o["name"], [])
            covered = [t for e in entries for t in e["textures"]]
            assert len(covered) == len(set(covered)) and set(covered) <= set(texs or []), (src, o["name"])
            for tex in texs or []:
                if o["kind"] == "window":
                    assert not entries
                    continue
                cut = cars_pack.alpha_cut(o["kind"])
                want = cars_pack.tri_drawn(uv, alpha(tex, cut))
                e = next((e for e in entries if tex in e["textures"]), None)
                got = cars_pack.mask_bits(e, len(uv)) if e else np.ones(len(uv), bool)
                assert (got == want).all(), (src, o["name"], tex)
                hidden = uv[~got]
                if len(hidden):                                # no opaque texel at 256 random points or the corners
                    a = alpha(tex, cut)
                    h, w = a.shape
                    pts = np.concatenate([np.einsum("kc,tcd->tkd", bary, hidden), hidden], 1) % 1.0
                    y = np.clip(((1 - pts[..., 1]) * h).astype(int), 0, h - 1)
                    x = np.clip((pts[..., 0] * w).astype(int), 0, w - 1)
                    assert not a[y, x].any(), (src, o["name"], tex)


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_masks_agree_with_the_bbox_rule(built, cid):
    c = built[cid]
    j = c["json"]
    packs = cars_pack.Packs(CFG, fetch=False)
    world = cars_pack.scene(j, c["body"], c["part_meshes"], {})
    drawn = cars_pack.drawn_triangles(world, packs, c["files"], j)
    mains = [v["textures"][0] for v in j["variants"]]
    for b, d in zip(world, drawn):
        if b["src"] == "instrument" or b["kind"] == "window":
            continue
        own = j["masks"] if b["src"] == "body" else j["parts"][b["src"]].get("masks", {})
        tex = mains if b["src"] == "body" or b["tex"] == "paint" else [b["tex"]]
        union = np.zeros(len(b["P"]), bool)
        for t in tex:
            e = next((e for e in own.get(b["obj"], []) if t in e["textures"]), None)
            union |= cars_pack.mask_bits(e, len(b["P"])) if e else True
        assert (union == d).all(), (b["src"], b["obj"])


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_masks_change_no_pixel(cid):
    packs = cars_pack.Packs(CFG, fetch=False)
    cr = cars_pack.CarRender(packs, CFG, next(e for e in CFG["launch"] if e["id"] == cid))
    j = cr.j
    opened = {**{k: 1.0 for k in j["initial"]}, "door_trunk": 1.0}
    world = {"rest": cr.world({}), "open": cr.world(opened)}
    lo, hi = cr.bounds(world["rest"])
    for state, view, variant in [(s, v, k) for s in world for v in ((35, 22), (215, 22), (0, 90))
                                 for k in (0, len(j["variants"]) - 1)]:
        pics = []
        for masks in (False, True):
            r = cars_pack.Raster(240, 180)
            cars_pack._view(r, lo, hi, *view)
            cr.draw(r, world[state], variant, masks=masks)
            pics.append(np.asarray(r.image(1)))
        assert np.array_equal(*pics), (state, view, variant)


FLOORS = {"quad": 0.125, "prospector": -0.1094, "crocodile": -0.1875, "cagouille": -0.25, "diplomat": -0.1875,
          "diplomat_estate": -0.1875, "hippo": -0.1562, "thunderclap": -0.1562, "vandal": -0.3125, "highwayman": -0.25,
          "longhauler": -0.1867}


def test_underside_map_and_floor_rule():
    def quad(y, x0, x1, z0, z1, obj="body"):                         # a flat rectangle, two triangles
        p = np.array([[[x0, y, z0], [x1, y, z0], [x1, y, z1]], [[x0, y, z0], [x1, y, z1], [x0, y, z1]]], float)
        return {"src": "body", "obj": obj, "P": p}
    pan = quad(-0.2, -1, 1, -2, 2)                                   # 16 block² of floor pan
    flap = quad(-0.4, 0.9, 1.0, 0.0, 0.5)                            # 0.05 block² hanging lower
    sump = quad(-0.4, -0.5, 0.5, 1.0, 2.0, obj="main")               # another object: not the body
    wall = {"src": "body", "obj": "body", "P": np.array([[[0, -1, 0], [0, 0, 0], [0, 0, 1]]], float)}
    world = [pan, flap, sump, wall]
    drawn = [np.ones(len(b["P"]), bool) for b in world]
    m = cars_pack.underside_map(world, drawn, lambda b: True)
    assert min(m.values()) == pytest.approx(-0.4) and len(m) == 32 * 64
    assert cars_pack.floor_of(world, drawn) == pytest.approx(-0.2)   # the flap is under 0.25 block²; the sump isn't body


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_floor(built, cid):
    g = built[cid]["geometry"]
    assert g["floor"] == FLOORS[cid]
    assert g["floor"] >= g["bbox_body"]["min"][1]
    assert g["floor"] < min(s["pos"][1] for s in g["seats"])
    assert g["floor"] > g["bbox_wheels"]["min"][1]                   # above the tyres' bottoms


def test_floor_table_in_the_docs():
    doc = (ROOT / "docs" / "CARS-PLAN.md").read_text()
    lines = [r.strip() for r in doc.splitlines()]
    rows = {r.split("|")[1].strip(): r.split("|")[2].strip() for r in lines
            if r.startswith("| ") and r.split("|")[1].strip() in FLOORS and len(r.split("|")) == 8}
    assert {k: float(v) for k, v in rows.items()} == FLOORS


# ---- the lean inputs are fed as 0 (CARS-PLAN § Pack, `modifiers`): nothing else may read them unnoticed
ORNAMENT = "parts/generic_ornament_mirror_5eb294d8"
LEAN_EXTRAS = {                     # beyond the body, its seats and its gauges: what freezes with the zero, decided
    "quad": {f"objects/{k}_{s}" for k in ("shock", "spring") for s in ("fl", "fr")} | {"objects/spring_rl", "objects/spring_rr"},
    "crocodile": {"objects/flaps_front", "objects/flaps_rear"},
    "cagouille": {"objects/antenna"}, "diplomat": {"objects/antenna"}, "diplomat_estate": {"objects/antenna"},
    "hippo": {"objects/antenna"},
    "thunderclap": {f"{ORNAMENT}/modifiers/spring{v}{n}" for v in ("ae", "positionae", "pullae") for n in ("", "2")}
                   | {f"{ORNAMENT}/movement/springpositionae", f"{ORNAMENT}/movement/springpositionae2"},
}


def test_lean_uses_rule():
    j = {"modifiers": [{"var": "sm", "ops": [{"op": "move", "var": "lateral_acceleration", "axis": [0, -0.5, 0]}]},
                       {"var": "body_roll", "ops": [{"op": "move", "var": "sm", "axis": [0, -0.25, 0]}]},
                       {"var": "odometer", "ops": [{"op": "move", "var": "speed", "axis": [0, 1, 0]}]}],
         "objects": [{"name": "body", "ops": [{"op": "rot", "var": "body_roll"}]}, {"name": "door", "ops": [{"op": "rot", "var": "door"}]}],
         "lights": [{"ops": [{"op": "show", "var": "sm"}]}],
         "parts": {"p": {"modifiers": [{"var": "swing", "ops": [{"op": "move", "var": "acceleration"}]}],
                         "movement": [{"op": "rot", "var": "swing"}]}}}
    assert cars_pack.lean_uses(j) == {"objects/body": ["body_roll"], "lights/0": ["sm"],
                                      "parts/p/modifiers/swing": ["acceleration"], "parts/p/movement/swing": ["swing"]}


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_nothing_new_reads_the_lean_inputs(built, cid):
    """The client feeds acceleration, lateral_acceleration and turn_indicator as 0. Every place that reads them, or
    anything computed from them, is listed here: the body, its seats and gauges (they lean with it) and the decided
    extras. A pack revision that adds a reader fails, so the zero never silently freezes a new animation."""
    j = built[cid]["json"]
    uses = cars_pack.lean_uses(j)
    seats = {f"slots/{s['slot']}" for s in j["slots"] if s.get("type") == "seat"}
    gauges = {f"instruments/{i['slot']}" for i in j["instruments"]}
    extras = LEAN_EXTRAS.get(cid, set())
    assert extras <= set(uses), "a decided extra is gone: update LEAN_EXTRAS and CARS-PLAN"
    for place, vs in uses.items():
        if place in extras:
            continue
        assert place == "objects/body" or place in seats or place in gauges, (place, vs)
        assert set(vs) <= {"body_roll", "body_pitch"}, (place, vs)
    assert "objects/body" in uses


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_lean_chains_stay_bounded(built, cid):
    """Decision 14: the lean inputs come from our physics (CARS-PLAN § Pack, `modifiers`). Each car's own chain, over
    a 5 s corner at 8 m/s² and a 1 s stop at 8 m/s², leans about 0.5 units per m/s², returns to 0 and never reaches a
    clamp, and the docs table holds the values."""
    d = cars_pack.lean_drive(built[cid]["json"])
    assert 3.5 < d["roll"] < 4.2 and d["roll_peak"] == d["roll"]               # about 0.5 units per m/s², no overshoot
    assert 0.1 < d["pitch"] < 0.3
    assert d["roll_peak"] < d["roll_clamp"][1] - 1 and d["pitch_peak"] < d["pitch_clamp"][1] - 1
    assert d["roll_settle"] <= (1.6 if cid == "crocodile" else 1.0) and d["pitch_settle"] <= 1.0
    assert d["pitch_still_on_roll"] == 0 and d["roll_still_on_stop"] == 0
    assert abs(d["turn_indicator_roll"]) < 0.05                                 # degrees per tick: a tiny term
    if cid == "thunderclap":                                                    # the ornament gets the true values
        pulls = {k.split("/")[1]: v for k, v in {**d["direct_corner"]}.items()}
        assert pulls == {"springpullae": 0.0, "springpullae2": 0.24}
        assert {k.split("/")[1]: v for k, v in d["direct_stop"].items()} == {"springpullae": -0.2, "springpullae2": 0.0}
    else:
        assert not d["direct_corner"]
    row = next(r.strip() for r in (ROOT / "docs" / "CARS-PLAN.md").read_text().splitlines()
               if r.strip().startswith(f"| {cid} | ") and r.count("|") == 7 and " s / " in r)
    cells = [x.strip() for x in row.split("|")[1:-1]]
    assert float(cells[1]) == d["roll"] and float(cells[3]) == d["pitch"]
    assert cells[5] == f"{d['roll_settle']} s / {d['pitch_settle']} s"


def test_delta_rule_and_evaluator():
    """`delta` (CARS-PLAN § Pack, `modifiers`): a modifier that would sum a lean input reads its change per tick, so
    its sum follows the true value; the odometer, which sums speed, still accumulates."""
    sm = {"var": "sm", "ops": [{"op": "move", "var": "lateral_acceleration", "axis": [0, -0.5, 0]},
                                {"op": "move", "var": "turn_indicator", "axis": [0, 0.005, 0]}]}
    odo = {"var": "odometer", "min": 0.0, "ops": [{"op": "move", "var": "speed", "axis": [0, 5e-05, 0]}]}
    smoothed = {"var": "am", "ops": [{"op": "move", "var": "acceleration", "axis": [0, 0.75, 0]},
                                     {"op": "move", "var": "am", "axis": [0, -0.75, 0]}]}
    pull = {"var": "pull", "ops": [{"op": "move", "var": "acceleration", "axis": [0, 0, 10]}]}
    assert cars_pack.delta_inputs(sm) == ["lateral_acceleration", "turn_indicator"]
    assert cars_pack.delta_inputs(odo) == [] and cars_pack.delta_inputs(smoothed) == [] and cars_pack.delta_inputs(pull) == []
    assert cars_pack.delta_inputs({**sm, "set": 1}) == []
    mods = [{**sm, "delta": cars_pack.delta_inputs(sm)}, odo]
    vals = {}
    for k in range(40):                                  # 20 ticks of an 8 m/s² corner at 20 b/s, then 20 straight
        vals.update(lateral_acceleration=8.0 if k < 20 else 0.0, turn_indicator=0.0, speed=20.0)
        vals = cars_pack.eval_modifiers(mods, vals)
        if k == 19:
            assert vals["sm"] == pytest.approx(-4.0)     # follows −0.5 × the true value, not 20 × it
    assert vals["sm"] == pytest.approx(0.0, abs=1e-12)   # and returns to 0 on the straight
    assert vals["odometer"] == pytest.approx(40 * 20 * 5e-05)   # 0.04 km for 40 blocks: it accumulates


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_only_the_lean_sum_is_a_delta(built, cid):
    j = built[cid]["json"]
    flagged = {m["var"]: m["delta"] for m in j["modifiers"] if m.get("delta")}
    flagged |= {f"{k}/{m['var']}": m["delta"] for k, p in j["parts"].items() for m in p.get("modifiers") or [] if m.get("delta")}
    assert flagged == {"sideways_movement_math": ["lateral_acceleration", "turn_indicator"]}
    odo = next(m for m in j["modifiers"] if m["var"] == "odometer")
    assert "delta" not in odo


# ---- z-fighting at every mip level the client draws (SmpCarTexture)
MIP_SAMPLE = [[[45, 42, 17, 90], [61, 248, 143, 20], [70, 204, 1, 26], [3, 144, 122, 26], [187, 190, 184, 20]],
              [[23, 93, 159, 0], [203, 235, 104, 0], [195, 128, 48, 255], [66, 106, 92, 20], [238, 87, 147, 255]],
              [[224, 60, 247, 90], [119, 159, 165, 20], [224, 153, 18, 90], [117, 2, 8, 90], [54, 244, 222, 20]],
              [[185, 165, 88, 255], [100, 12, 119, 20], [223, 171, 191, 90], [29, 136, 103, 255], [146, 134, 100, 26]],
              [[50, 136, 23, 90], [117, 3, 199, 0], [26, 92, 224, 20], [148, 222, 220, 26], [248, 226, 183, 0]],
              [[117, 51, 63, 20], [22, 4, 5, 90], [230, 162, 123, 0], [156, 142, 244, 255], [172, 65, 92, 0]]]
# what the client's own SmpCarTexture.half/mean give for MIP_SAMPLE (run once with javac on the renderer's code)
MIP_LEVELS = [[[[48, 79, 40, 25], [168, 136, 50, 102]], [[195, 138, 129, 173], [111, 122, 87, 131]],
               [[36, 70, 14, 90], [155, 149, 242, 141]]],
              [[[161, 132, 96, 135]]]]


def test_mip_levels_mirror_the_client():
    chain = cars_pack.mip_chain(np.array(MIP_SAMPLE, np.uint8))
    assert [lv.tolist() for lv in chain[1:]] == MIP_LEVELS
    sizes = lambda h, w: [lv.shape[:2] for lv in cars_pack.mip_chain(np.zeros((h, w, 4), np.uint8))]
    assert sizes(64, 64) == [(64, 64), (32, 32), (16, 16), (8, 8), (4, 4)]       # MIPS = 4 below the full size
    assert sizes(5, 9) == [(5, 9), (2, 4), (1, 2)] and sizes(1, 9) == [(1, 9)]
    half = cars_pack.mip_half(np.array([[[200, 0, 0, 255], [0, 0, 200, 25]], [[0, 200, 0, 25], [0, 0, 0, 0]]], np.uint8))
    assert half.tolist() == [[[167, 16, 16, 25]]]        # one of four drawn: held under the cut, alpha-weighted colour


def test_same_look_must_hold_at_every_mip_level():
    def two_levels(b, uvs):                              # equal at full size, different one level down
        k = len(np.asarray(uvs).reshape(-1, 2))
        lv0 = np.tile([90, 90, 90, 255], (k, 1))
        lv1 = np.tile([200, 0, 0, 255] if b["obj"] == "a" else [0, 0, 200, 255], (k, 1))
        return np.stack([lv0, lv1])[None]
    pairs, tops = cars_pack.coplanar_pairs([_quad(0, 0.1, "a"), _quad(0, 0.12, "b")], two_levels)
    assert [p["kind"] for p in pairs] == ["decal"] and tops


@needs_jars
@pytest.mark.parametrize("cid", IDS)
def test_every_overlap_that_differs_at_any_level_is_layered(built, cid):
    """No same-facing coplanar overlapping pair that differs in any texture it can wear, at any mip level the client
    draws, is left without a layer order: on the final meshes, every top triangle's layer is above its under's, the
    same in every instance of a part, and within what the client's render types hold."""
    c = built[cid]
    j = c["json"]
    packs = cars_pack.Packs(CFG, fetch=False)
    world = cars_pack.scene(j, c["body"], c["part_meshes"], {})
    _, tops = cars_pack.coplanar_pairs(world, cars_pack.texture_sampler(packs, c["files"], j))
    wrong = [(world[tb]["obj"], world[ub]["obj"]) for tb, tt, ub, ut in tops
             if world[tb]["layer"][tt] <= world[ub]["layer"][ut]]
    assert not wrong, wrong[:5]
    assert max(int(b["layer"].max()) for b in world if len(b["layer"])) <= cars_pack.DECAL_LAYERS_MAX

