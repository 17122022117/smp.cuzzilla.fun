"""The gun engine without a browser (gunlab/GunLab.java, docs/GUNS-PLAN.md § Actions), for every gun in the roster:
  diff    our Lua runner plays TaCZ's animation scripts exactly like luaj (TaCZ's own) does
  matrix  every action followed by every other at several moments: nothing gets stuck, the ammo adds up, the client's
          reload steps match the server's, a reload and a sprint never cancel each other
Needs the TaCZ jar cache and the gun pack (tools/guns_pack.py); skipped without them (CI)."""
import json
import subprocess
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import pytest
import yaml

SMP = Path(__file__).resolve().parents[2]
PACK = SMP / "client/guns/smp-guns.zip"
ACTIONS = SMP / "smp/polish/src/main/resources/gun-actions.yml"
pytestmark = pytest.mark.skipif(not PACK.exists() or not list((Path.home() / ".cache/smp-guns").glob("tacz-*.jar")),
                                reason="no gun pack / TaCZ jar here (tools/guns_pack.py)")


@pytest.fixture(scope="module")
def lab(tmp_path_factory):
    out = tmp_path_factory.mktemp("lab")
    r = subprocess.run([SMP / "client/test/gunlab/build.sh", out], capture_output=True, text=True, timeout=120)
    assert r.returncode == 0, r.stderr[-3000:]
    data = yaml.safe_load(ACTIONS.read_text())
    (out / "actions.json").write_text(json.dumps(data))
    return r.stdout.strip().splitlines()[-1], out / "actions.json", sorted(data["guns"])


@pytest.mark.parametrize("mode", ["diff", "matrix"])
def test_every_gun(lab, mode):
    cp, actions, guns = lab

    def run(i):
        r = subprocess.run(["java", "-Xmx1g", "-XX:+UseSerialGC", "-cp", cp, "net.minecraft.client.web.smp.GunLab", PACK, actions,
                            mode, ",".join(guns[i::8])], capture_output=True, text=True, timeout=240)
        out = r.stdout.strip()
        return None if r.returncode == 0 and out.endswith("OK") and "PROBLEM" not in out else (out + r.stderr)[-2500:]
    with ThreadPoolExecutor(8) as pool:
        bad = [b for b in pool.map(run, range(8)) if b]
    assert not bad, "\n".join(bad)
