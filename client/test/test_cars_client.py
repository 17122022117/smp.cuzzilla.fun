"""Cars in the client (docs/CARS-PLAN.md § Client), without a browser:
  staging   post_stage ships the private car pack as loose files behind the login (and nothing without it)
  credit    the README credits the Immersive Vehicles authors in the agreed wording
  carlab    the overlay's plain-Java car classes (animation ops, clocks, modifiers, lights, assembly) against
            hand-computed values (carlab/CarLab.java), and every car of the real pack assembled at rest and posed"""
import gzip
import importlib.util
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
    return r.returncode, r.stdout + r.stderr


def test_carlab_unit(carlab):
    rc, out = _run(carlab, "unit")
    assert rc == 0 and out.strip().endswith("OK"), out[-4000:]


@pytest.mark.skipif(not PACK.exists(), reason="no car pack here (tools/cars_pack.py, private)")
def test_carlab_every_car(carlab):
    rc, out = _run(carlab, "pack", PACK)
    assert rc == 0 and out.strip().endswith("OK"), out[-4000:]
