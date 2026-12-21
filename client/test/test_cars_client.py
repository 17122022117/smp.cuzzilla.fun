"""Cars in the client (docs/CARS-PLAN.md § Client), without a browser:
  staging   post_stage ships the private car pack as loose files behind the login (and nothing without it)
  credit    the README credits the Immersive Vehicles authors in the agreed wording
  carlab    the overlay's plain-Java car classes (animation ops, clocks, modifiers, lights, assembly) against
            hand-computed values (carlab/CarLab.java), and every car of the real pack assembled at rest and posed"""
import gzip
import importlib.util
import json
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


def _reference_poses(path):
    """Every car assembled by the pack tool's own `scene` (tools/cars_pack.py, the reference in § Pack "Assembly") in a few
    poses, before any modifier tick: item = [slot, object, the 3x4 matrix row by row]."""
    import importlib.util as iu
    spec = iu.spec_from_file_location("cars_pack", SMP / "tools/cars_pack.py")
    cp = iu.module_from_spec(spec)
    spec.loader.exec_module(cp)
    cp.eval_modifiers = lambda mods, values: dict(values)          # poses, not a tick of the modifiers
    out = {}
    with zipfile.ZipFile(PACK) as z:
        read = lambda p: z.read(f"assets/smpcars/{p}")
        for c in json.loads(read("index.json"))["cars"]:
            j = json.loads(read(c["car"]))
            meshes = {k: cp.mesh_from_bin(p["mesh"]["objects"], read(p["mesh"]["bin"])) for k, p in j["parts"].items()}
            body = cp.mesh_from_bin(j["mesh"]["objects"], read(j["mesh"]["bin"]))
            doors = sorted({v for v in j["initial"] if v.startswith("door_")})
            on = {v: 1.0 for v in j["initial"] if not v.startswith("door_")}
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
            out[c["id"]] = poses
    path.write_text(json.dumps(out))


@pytest.mark.skipif(not PACK.exists(), reason="no car pack here (tools/cars_pack.py, private)")
def test_carlab_every_car(carlab, tmp_path):
    """Every car: wheels roll forwards, steer to the asked angle, travel; and the assembly equals the pack tool's."""
    _reference_poses(tmp_path / "poses.json")
    rc, out = _run(carlab, "pack", PACK, tmp_path / "poses.json")
    assert rc == 0 and out.strip().endswith("OK"), out[-4000:]
