"""Animal stacking when the server stops: chunk unload, restart, kill -9 around a merge and a split, saving switched off (a
backup), a server without the plugin, the world download. The same twelve animals, every uuid once, before and after."""
import shutil
import struct
import sys
import time
import zipfile
import zlib
from pathlib import Path

import pytest

import stack as stack_mod
from qol_fixtures import GROUND, SMP, WORLD

from .test_friends import wait
from .test_herds import COW, X, Z, calm, clean, count, flock, herds, pen, stack

SAVED = "Saved the game"
X2 = X + 160         # another farm, far enough that one stays unloaded without the other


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


def saved_chunks(f):
    """{slot: raw sectors} of a region file."""
    d, out = f.read_bytes(), {}
    for n in range(1024):
        loc = struct.unpack_from(">I", d, 4 * n)[0]
        if loc:
            out[n] = d[(loc >> 8) * 4096:((loc >> 8) + (loc & 255)) * 4096].ljust((loc & 255) * 4096, b"\0")   # (the file's end isn't padded)
    return out


def slot_of(x, z=Z):
    return (z >> 4 & 31) * 32 + (x >> 4 & 31)


def on_disk(raw):
    """How many animals a saved chunk holds, stacked ones too."""
    sys.path.insert(0, str(SMP / "tools"))
    import unstack_herds as u
    if raw is None:
        return 0
    size, how = struct.unpack_from(">IB", raw)
    assert how == 2
    root = u.parse(zlib.decompress(raw[5:4 + size]))
    u.unstack(root)
    return sum(e["id"][1] == b"minecraft:cow" for e in root["Entities"][1][1])


def crash_between_two_chunk_saves(qol, change, second):
    """kill -9 when the second pen's chunk was written after `change()` and the farm's wasn't. Paper decides itself when it
    writes which chunk (one nobody needs any more waited over 70 s), so: save, change, save, kill, and the farm's chunk gets
    its older bytes back. `second`: how many animals the second pen has on disk then."""
    save(qol)                                             # (while they are held: nobody needs them = written some day)
    f = next((stack_mod.STACK / "paper").glob(f"{WORLD}/**/overworld/entities/r.{X >> 9}.{Z >> 9}.mca"))
    old = saved_chunks(f)[slot_of(X)]
    assert on_disk(old) == 12
    change()
    save(qol)
    now = saved_chunks(f)
    qol.con.run("forceload remove all")                   # after the crash the test picks which chunk loads first
    save(qol)
    qol.stack.procs["paper"].p.kill()
    qol.stack.procs["paper"].p.wait(30)
    assert (on_disk(now.get(slot_of(X))), on_disk(now[slot_of(X2)])) == (12 - second, second)
    now[slot_of(X)] = old
    head, body = bytearray(8192), b""
    for n, c in now.items():
        struct.pack_into(">I", head, 4 * n, (2 + len(body) // 4096) << 8 | len(c) // 4096)
        body += c
    f.write_bytes(bytes(head) + body)
    qol.restart_server(hard=True)                         # (it is dead already: this starts it)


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
    save(qol)                                              # (Paper hides them at once and writes them when it likes)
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


def walked_and_merged(qol):
    """Twelve single cows in the farm on disk; then they are one stack in the second pen, and that is on disk too."""
    pen(qol, X2, Z)
    flock(qol)
    ids = sorted(count(qol)["ids"])

    def walk():
        for u in ids:
            qol.con.run(f"tp {u} {X2 + 0.5} {GROUND} {Z + 0.5}")
        time.sleep(0.5)
        calm(qol)
        assert (count(qol, X2)["entities"], count(qol, X2)["total"], count(qol)["total"]) == (1, 12, 0)

    crash_between_two_chunk_saves(qol, walk, 12)
    return ids


def test_kill_9_between_two_chunk_saves(qol, farm):
    """On disk all twelve are there twice. The single ones load first: the stack is the copy."""
    ids = walked_and_merged(qol)
    assert back(qol)["total"] == 12
    qol.con.run(f"execute in minecraft:overworld run forceload add {X2} {Z}")
    wait(lambda: qol.con.test("state", "herds")["duplicates"] == 12, "twelve copies found", 20)
    time.sleep(1)
    a, b = count(qol), count(qol, X2)
    assert sorted(a["ids"] + b["ids"]) == ids and (a["total"], b["total"]) == (12, 0), (a, b)
    clean(qol, X2)


def test_the_other_way_round_too(qol, farm):
    """The stack loads first: the twelve single ones are the copies."""
    ids = walked_and_merged(qol)
    assert back(qol, X2)["total"] == 12
    qol.con.run(f"execute in minecraft:overworld run forceload add {X} {Z}")
    wait(lambda: qol.con.test("state", "herds")["duplicates"] == 12, "twelve copies found", 20)
    time.sleep(1)
    a, b = count(qol), count(qol, X2)
    assert sorted(a["ids"] + b["ids"]) == ids and (a["total"], b["total"]) == (0, 12), (a, b)
    clean(qol, X2)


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


@pytest.mark.parametrize("first", ["the one", "the stack"])
def test_kill_9_after_one_was_led_away(qol, farm, first):
    """One steps out of a saved stack and is saved elsewhere, the old chunk isn't: the stack on disk still has all twelve."""
    pen(qol, X2, Z)
    h = stack(qol)
    ids = sorted([h["self"], *h["rest"]])

    def lead():
        qol.con.run(f"data merge entity {h['front']} {{CustomName:\"Walker\"}}")
        wait(lambda: count(qol)["entities"] == 2, "the named one stands alone", 5)
        time.sleep(2.5)                                    # (it gets its new uuid)
        qol.con.run(f"tp @e[type=cow,name=Walker] {X2 + 0.5} {GROUND} {Z + 0.5}")
        wait(lambda: count(qol, X2)["ids"] == [h["self"]], "it is there", 5)

    crash_between_two_chunk_saves(qol, lead, 1)
    a, b = (X2, X) if first == "the one" else (X, X2)
    assert back(qol, a)["total"] == (1 if a == X2 else 12)
    qol.con.run(f"execute in minecraft:overworld run forceload add {b} {Z}")
    wait(lambda: qol.con.test("state", "herds")["duplicates"] == 1, "one copy found", 20)
    time.sleep(1.5)
    a, b = count(qol), count(qol, X2)
    assert sorted(a["ids"] + b["ids"]) == ids, (a, b)
    clean(qol, X2)
