"""Season end: museum mode (read-only world) + the world archive, with a real browser player.

The read-only rules are tested in SURVIVAL (museum.adventure off): adventure mode alone already stops block breaking
in the vanilla client, so these tests prove the server refuses each change type by itself.
"""
import subprocess
import sys
import time
import zipfile
from pathlib import Path

import pytest

from qol_fixtures import GROUND, WORLD

X, Z = 720, 0
ME = "smptester"
SMP = Path(__file__).resolve().parents[3]


@pytest.fixture
def museum(qol):
    p = qol.player(ME)
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=8)
    qol.scene.clear_inv(ME)
    qol.con.run(f"gamemode survival {ME}")
    qol.con.food(ME, 20)
    with qol.override({"museum.mode": "on", "museum.adventure": False}):
        assert qol.con.test("state", "museum")["active"]
        yield p
    p.close_any_screen()
    qol.con.run(f"gamemode survival {ME}")
    for rule in ("mob_griefing", "tnt_explodes", "spawn_mobs", "spawn_phantoms"):
        qol.con.run(f"gamerule {rule} true")
    qol.con.run("gamerule spawn_mobs false")      # the QoL world's own default (peaceful test world)


def keys(qol, mark):
    return [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == ME]


def held(qol):
    out = {}
    for v in qol.con.inv(ME)["slots"].values():
        out[v["type"]] = out.get(v["type"], 0) + v["amount"]
    return out


def count(qol, selector):
    m = qol.con.run(f"execute if entity {selector}", expect=r"Test (?:passed\. Count: (\d+)|failed)")
    return int(m.group(1)) if m.group(1) else 0


def test_blocks_cannot_be_broken_or_placed(qol, museum):
    qol.scene.set(X + 2, GROUND, Z, "oak_planks")
    museum.aim(X, GROUND, Z, at=(X + 2, GROUND, Z))
    museum.attack_hold(3000)
    assert qol.con.block(X + 2, GROUND, Z)["type"] == "oak_planks"
    qol.scene.give(ME, "stone", 4)
    museum.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.95)      # top face → would place on top
    museum.use()
    time.sleep(0.5)
    assert qol.con.block(X + 2, GROUND + 1, Z)["type"] == "air"
    assert held(qol) == {"stone": 4}


def test_containers_open_read_only(qol, museum):
    qol.scene.set(X + 2, GROUND, Z, "chest")
    qol.con.run(f"item replace block {X + 2} {GROUND} {Z} container.0 with diamond 3")
    museum.aim(X, GROUND, Z, at=(X + 2, GROUND, Z))
    museum.open_screen(museum.use)
    museum.click(museum.container_slot_xy(3, 0), shift=True)       # try to take them
    time.sleep(0.5)
    museum.click(museum.container_slot_xy(3, 0))
    time.sleep(0.5)
    museum.close_screen()
    assert held(qol) == {}, held(qol)
    slots = qol.con.container(X + 2, GROUND, Z)["slots"]
    assert [(v["type"], v["amount"]) for v in slots.values()] == [("diamond", 3)], slots


def test_no_drops_no_pickups_no_buckets(qol, museum):
    qol.scene.give(ME, "emerald", 5)
    qol.scene.give(ME, "water_bucket", 1)
    museum.grab()
    museum.key("q")                                                  # drop (selected slot = emeralds)
    time.sleep(0.5)
    assert held(qol).get("emerald") == 5
    qol.con.run(f"summon item {X}.5 {GROUND} {Z}.5 {{Item:{{id:\"minecraft:gold_ingot\",count:2}}}}")
    time.sleep(1.5)
    assert "gold_ingot" not in held(qol)
    qol.con.run(f"item replace entity {ME} weapon.mainhand with water_bucket")
    museum.aim(X, GROUND, Z, at=(X + 2, GROUND - 1, Z), dy=0.95)
    museum.use()
    time.sleep(0.5)
    assert qol.con.block(X + 2, GROUND, Z)["type"] == "air"


def test_no_damage_no_entity_changes_no_explosions(qol, museum):
    qol.con.run(f"summon armor_stand {X + 2}.5 {GROUND} {Z}.5")
    museum.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=1.0)
    for _ in range(3):
        museum.attack_hold(150)
        time.sleep(0.3)
    assert count(qol, f"@e[type=armor_stand,x={X - 8},y={GROUND - 2},z={Z - 8},dx=16,dy=10,dz=16]") == 1
    qol.con.run(f"tp {ME} {X}.5 {GROUND + 12} {Z}.5")                 # a fall that would hurt
    time.sleep(3)
    assert qol.con.player(ME)["health"] >= 20
    time.sleep(5)                                                   # the museum tick sets the gamerules
    qol.scene.fill(X - 4, GROUND, Z + 4, X + 4, GROUND, Z + 4, "stone")
    qol.con.run(f"summon tnt {X}.5 {GROUND + 1} {Z + 5}.5 {{fuse:1}}")
    time.sleep(1.5)
    assert qol.con.count(__import__("qol_fixtures").Box(X - 4, GROUND, Z + 4, X + 4, GROUND, Z + 4), "stone") == 9


def test_adventure_chat_and_closed_commands(qol, museum):
    with qol.override({"museum.mode": "on", "museum.adventure": True}):
        deadline = time.time() + 10
        while qol.con.player(ME)["gamemode"] != "ADVENTURE":
            assert time.time() < deadline, "not switched to adventure"
            time.sleep(0.5)
        mark = qol.con.mark
        museum.chat("still here")
        qol.con.run("list")                                          # flush
        time.sleep(1)
        assert any("still here" in l for l in qol.con.proc.lines[mark:]), "chat must keep working"
        museum.chat("/trade smpalt")
        time.sleep(1)
        assert "museum-closed" in keys(qol, mark)
        qol.brand.assert_ok([m for m in qol.con.logs("SMPMSG", mark) if m["key"].startswith("museum")])


def test_the_archive_has_the_world_and_no_secrets(qol, tmp_path):
    qol.con.run("save-all flush", expect=r"(?i)saved")
    paper = Path(__import__("stack").STACK) / "paper"
    out = tmp_path / "season.zip"
    r = subprocess.run([sys.executable, str(SMP / "tools" / "archive_world.py"), str(paper), str(out), WORLD],
                       capture_output=True, text=True)
    assert r.returncode == 0, r.stderr
    names = zipfile.ZipFile(out).namelist()
    assert f"{WORLD}/level.dat" in names
    assert any(n.endswith(".mca") for n in names), names[:20]
    assert not [n for n in names if n.endswith(("session.lock", "paper-world.yml", "uid.dat"))]
    with zipfile.ZipFile(out) as z:
        assert z.testzip() is None
    r = subprocess.run([sys.executable, str(SMP / "tools" / "archive_world.py"), str(paper), str(tmp_path / "x.zip"), "nope"],
                       capture_output=True, text=True)
    assert r.returncode == 1 and not (tmp_path / "x.zip").exists()
