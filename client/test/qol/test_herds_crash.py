"""Animal stacking when the server stops: chunk unload, restart, kill -9 around a merge and a split, saving switched off (a
backup), a server without the plugin, the world download. The same twelve animals, every uuid once, before and after."""
import shutil
import sys
import time
import zipfile
from pathlib import Path

import pytest

import stack as stack_mod
from qol_fixtures import GROUND, SMP, WORLD

from .test_friends import wait
from .test_herds import COW, X, Z, calm, clean, count, flock, herds, pen, stack

SAVED = "Saved the game"
UNLOAD = 25          # Paper keeps a chunk nobody needs for 10 s (delay-chunk-unloads-by), then it writes it


@pytest.fixture
def farm(qol):
    qol.park_all()
    pen(qol)
    qol.con.run(f"execute in minecraft:overworld run forceload add {X} {Z}")
    yield
    clean(qol)
    qol.con.run("forceload remove all")


def save(qol):
    qol.con.run("save-all flush", expect=SAVED, timeout=60)


def only(qol, x, z=Z):
    """Just this chunk stays loaded (pen() keeps a 5 x 5 around it)."""
    qol.con.run("forceload remove all")
    qol.con.run(f"execute in minecraft:overworld run forceload add {x} {z}")


def save_unforced(qol, *xs):
    """Saves with no chunk marked to stay loaded: after the crash the test decides which one loads first."""
    n = count(qol)["total"]
    qol.con.run("forceload remove all")
    save(qol)
    for x in xs:
        qol.con.run(f"execute in minecraft:overworld run forceload add {x} {Z}")
    wait(lambda: count(qol)["total"] == n, "still (or again) loaded", 20)


def back(qol, x=X, z=Z):
    qol.con.run(f"execute in minecraft:overworld run forceload add {x} {z}")
    wait(lambda: count(qol, x, z)["entities"] > 0, "the farm's chunk is loaded", 20)
    time.sleep(1.5)
    return count(qol, x, z)


def test_the_chunk_goes_and_comes_back(qol, farm):
    h = stack(qol, "chicken")
    ids, eggs = sorted([h["self"], *h["rest"]]), herds(qol)[0]["eggs"]
    qol.con.run("forceload remove all")
    wait(lambda: count(qol)["entities"] == 0, "unloaded", 90)
    assert qol.con.test("state", "herds")["kept"] == 0
    c = back(qol)
    assert (c["total"], c["entities"]) == (12, 1) and sorted(c["ids"]) == ids, c
    now = herds(qol)[0]
    assert now["tag"] == "×12" and now["riding"] and all(0 <= a - b < 1200 for a, b in zip(eggs, now["eggs"])), (eggs, now)


def test_a_restart(qol, farm):
    h = stack(qol)
    qol.restart_server()
    c = back(qol)
    assert (c["total"], c["entities"]) == (12, 1) and sorted(c["ids"]) == sorted([h["self"], *h["rest"]]), c


def test_kill_9_after_a_merge_that_was_not_saved(qol, farm):
    flock(qol)
    ids = sorted(count(qol)["ids"])
    save(qol)
    calm(qol)
    assert count(qol)["entities"] == 1
    qol.restart_server(hard=True)
    c = back(qol)
    assert (c["total"], c["entities"]) == (12, 12) and sorted(c["ids"]) == ids, c


def test_kill_9_after_a_split_that_was_not_saved(qol, farm):
    h = stack(qol)
    save(qol)
    qol.con.test("state", "herd-hurt", h["front"], "fall", 5)
    assert count(qol)["entities"] == 12
    qol.restart_server(hard=True)
    c = back(qol)
    assert (c["total"], c["entities"], c["hurt"]) == (12, 1, 0) and sorted(c["ids"]) == sorted([h["self"], *h["rest"]]), c


def test_kill_9_after_a_kill_that_was_not_saved(qol, farm):
    """The dead one is back and its beef is gone, like an animal that never was in a stack."""
    h = stack(qol)
    save(qol)
    qol.con.test("state", "herd-hurt", h["front"], "mob_attack", 50)
    wait(lambda: count(qol)["total"] == 11 and count(qol)["items"].get("beef"), "one dies", 5)
    qol.restart_server(hard=True)
    c = back(qol)
    assert (c["total"], c["items"]) == (12, {}), c


def test_kill_9_with_a_kill_that_was_saved(qol, farm):
    h = stack(qol)
    qol.con.test("state", "herd-hurt", h["front"], "mob_attack", 50)
    beef = wait(lambda: count(qol)["items"].get("beef"), "one dies", 5)
    save(qol)
    qol.restart_server(hard=True)
    c = back(qol)
    assert (c["total"], c["entities"], c["items"].get("beef")) == (11, 1, beef), c


def test_kill_9_while_a_dead_one_still_falls_over(qol, farm):
    """Saved in the second between its death and its body going: it doesn't take the others with it, or bring them twice."""
    h = stack(qol)
    qol.con.run("tick freeze")
    qol.con.test("state", "herd-hurt", h["front"], "mob_attack", 50)
    save(qol)
    qol.restart_server(hard=True)
    qol.con.run("tick unfreeze")
    time.sleep(3)
    c = back(qol)
    assert c["total"] == 11 and sorted(c["ids"]) == sorted(h["rest"]), c


def test_kill_9_between_two_chunk_saves(qol, farm):
    """Twelve animals saved in one chunk walk into another, merge there, and only that one is saved before the crash: on
    disk they are all there twice. Every one of them exists once afterwards."""
    x2 = X + 160
    pen(qol, x2, Z)
    qol.con.run(f"execute in minecraft:overworld run forceload add {x2} {Z}")
    flock(qol)
    ids = sorted(count(qol)["ids"])
    save_unforced(qol, X, x2)
    qol.con.run("save-off")
    for u in ids:
        qol.con.run(f"tp {u} {x2 + 0.5} {GROUND} {Z + 0.5}")
    time.sleep(0.5)
    calm(qol)
    assert (count(qol, x2)["entities"], count(qol)["total"]) == (1, 0)
    qol.con.run("save-on")
    only(qol, X)                                                         # unloading saves the second chunk alone
    wait(lambda: count(qol, x2)["entities"] == 0, "the second chunk is unloaded", 90)
    time.sleep(UNLOAD)
    qol.restart_server(hard=True)
    first = back(qol)
    assert first["total"] == 12, first
    qol.con.run(f"execute in minecraft:overworld run forceload add {x2} {Z}")
    time.sleep(5)
    a, b = count(qol), count(qol, x2)
    assert sorted(a["ids"] + b["ids"]) == ids, (a, b)
    assert (a["total"], b["total"]) == (12, 0) and qol.con.test("state", "herds")["duplicates"] == 12
    clean(qol, x2)


def test_the_other_way_round_too(qol, farm):
    """The same crash, and the chunk with the stack loads first: the twelve single copies go."""
    x2 = X + 160
    pen(qol, x2, Z)
    qol.con.run(f"execute in minecraft:overworld run forceload add {x2} {Z}")
    flock(qol)
    ids = sorted(count(qol)["ids"])
    save_unforced(qol, X, x2)
    for u in ids:
        qol.con.run(f"tp {u} {x2 + 0.5} {GROUND} {Z + 0.5}")
    time.sleep(0.5)
    calm(qol)
    only(qol, X)
    wait(lambda: count(qol, x2)["entities"] == 0, "the second chunk is unloaded", 90)
    time.sleep(UNLOAD)
    qol.restart_server(hard=True)
    assert back(qol, x2)["total"] == 12
    qol.con.run(f"execute in minecraft:overworld run forceload add {X} {Z}")
    time.sleep(5)
    a, b = count(qol), count(qol, x2)
    assert sorted(a["ids"] + b["ids"]) == ids and (a["total"], b["total"]) == (0, 12), (a, b)
    assert qol.con.test("state", "herds")["duplicates"] == 12
    clean(qol, x2)


def test_while_a_backup_has_saving_switched_off(qol, farm):
    h = stack(qol)
    ids = sorted([h["self"], *h["rest"]])
    save(qol)
    qol.con.run("save-off")
    qol.con.test("state", "herd-hurt", h["front"], "fall", 5)
    calm(qol)
    c = count(qol)
    assert (c["total"], c["entities"]) == (12, 1) and sorted(c["ids"]) == ids, "merging doesn't need a save"
    qol.con.run("save-on")
    save(qol)
    qol.restart_server(hard=True)
    c = back(qol)
    assert (c["total"], c["hurt"]) == (12, 1) and sorted(c["ids"]) == ids, c


def test_a_server_without_the_plugin(qol, farm):
    """The others wait in the front's data; whatever happens to the front, they are as they were when the plugin is back."""
    h = stack(qol, "sheep")
    ids = sorted([h["self"], *h["rest"]])
    jar = stack_mod.STACK / "paper" / "plugins" / "smp-polish.jar"
    away = stack_mod.STACK / "smp-polish.away"
    qol.stack.procs["paper"].stop("stop", timeout=90)
    shutil.move(jar, away)
    try:
        qol.stack.start_paper()
        p = qol.stack.procs["paper"]
        p.send(f"execute in minecraft:overworld run forceload add {X} {Z}")
        time.sleep(4)
        p.send(f"data merge entity {h['front']} {{Color:14b}}")
        time.sleep(1)
        p.send(f"execute as {h['front']} run say still here")
        p.wait_for("still here", timeout=10)
        p.stop("stop", timeout=90)
    finally:
        shutil.move(away, jar)
    qol.restart_server()
    c = back(qol)
    wait(lambda: count(qol)["entities"] == 2, "the red one steps out of the white ones", 5)
    c = count(qol)
    assert c["kinds"] == {"sheep/RED": 1, "sheep/WHITE": 11} and sorted(c["ids"]) == ids, c


def test_the_world_download_has_single_animals(qol, farm, tmp_path):
    """./ops.sh archive: people open that world in vanilla Minecraft, where a stack would be one animal hiding eleven."""
    h = stack(qol, "chicken")
    save(qol)
    sys.path.insert(0, str(SMP / "tools"))
    import archive_world
    import unstack_herds as u
    out = tmp_path / "world.zip"
    before = {f: f.read_bytes() for f in (stack_mod.STACK / "paper").glob(f"{WORLD}/**/entities/*.mca")}
    assert archive_world.main(stack_mod.STACK / "paper", out, [WORLD]) == 0
    assert all(f.read_bytes() == b for f, b in before.items()), "the server's own files are only read"
    ids = []
    with zipfile.ZipFile(out) as z:
        for n in z.namelist():
            if "/entities/" in n and n.endswith(".mca"):
                assert b"smp:herd" not in z.read(n)
                f = tmp_path / Path(n).name
                f.write_bytes(z.read(n))
                ids += [e for e in animals(u, f) if e[0] == b"minecraft:chicken"]
    want = {x.replace("-", "") for x in [h["front"], *h["rest"]]}
    got = [i for _, i in ids if i in want]
    assert sorted(got) == sorted(want), "each of the twelve once"


def animals(u, f):
    import struct
    import zlib
    data, out = f.read_bytes(), []
    for i in range(1024):
        loc = struct.unpack_from(">I", data, 4 * i)[0]
        if loc:
            at = (loc >> 8) * 4096
            size, how = struct.unpack_from(">IB", data, at)
            assert how == 2
            root = u.parse(zlib.decompress(data[at + 5:at + 4 + size]))
            out += [(e["id"][1], e["UUID"][1].hex()) for e in root["Entities"][1][1]]
    return out


def test_kill_9_after_one_was_led_away(qol, farm):
    """One steps out of a saved stack and is saved elsewhere, the old chunk isn't: the stack on disk still has all twelve."""
    x2 = X + 160
    pen(qol, x2, Z)
    qol.con.run(f"execute in minecraft:overworld run forceload add {x2} {Z}")
    h = stack(qol)
    ids = sorted([h["self"], *h["rest"]])
    save_unforced(qol, X, x2)
    qol.con.run(f"data merge entity {h['front']} {{CustomName:\"Walker\"}}")
    wait(lambda: count(qol)["entities"] == 2, "the named one stands alone", 5)
    time.sleep(2.5)                                                      # (it gets its new uuid)
    qol.con.run(f"tp @e[type=cow,name=Walker] {x2 + 0.5} {GROUND} {Z + 0.5}")
    wait(lambda: count(qol, x2)["total"] == 1, "it is there", 5)
    assert count(qol, x2)["ids"] == [h["self"]]
    only(qol, X)
    wait(lambda: count(qol, x2)["entities"] == 0, "the second chunk is unloaded", 90)
    time.sleep(UNLOAD)
    qol.restart_server(hard=True)
    assert back(qol, x2)["total"] == 1
    qol.con.run(f"execute in minecraft:overworld run forceload add {X} {Z}")
    time.sleep(5)
    a, b = count(qol), count(qol, x2)
    assert sorted(a["ids"] + b["ids"]) == ids and qol.con.test("state", "herds")["duplicates"] == 1, (a, b)
    clean(qol, x2)
