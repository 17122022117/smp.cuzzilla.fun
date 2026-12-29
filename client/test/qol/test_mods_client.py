"""Mod-style pack, client parts (owner 2026-12-10): shulker box previews in the tooltip (SmpTooltips) and the schematics
building guide (gateway schematics.py + SmpSchematics): a stored .litematic, loaded and placed in the game,
ghost blocks for what's left to build, red for wrong blocks, layers, the material list. (The screen itself, its file picker and its 3D
preview: test_schematics_screen.py.)
"""
import json
import time

import pytest

from qol_fixtures import GROUND
from schem_files import litematic

X, Z = 3500, 260


def wait(cond, what, timeout=15):
    deadline = time.time() + timeout
    while not cond():
        assert time.time() < deadline, what
        time.sleep(0.3)


# ------------------------------------------------------------------ shulker previews
def test_hovering_a_shulker_box_shows_its_contents_as_a_grid(qol):
    p = qol.player("smptester")
    p.close_any_screen()
    qol.scene.clear_inv(p.name)
    qol.con.run(f'item replace entity {p.name} inventory.11 with shulker_box[container=[{{slot:0,item:{{id:"minecraft:diamond",count:3}}}},'
                f'{{slot:13,item:{{id:"minecraft:oak_log",count:64}}}},{{slot:26,item:{{id:"minecraft:apple",count:5}}}}]]')
    p.g.js("() => { window.__smpTooltip = null; }")
    p.key("e")
    time.sleep(1)
    p.page.mouse.move(*p.player_inv_slot_xy(20))                       # main inventory slot 20 = inventory.11
    wait(lambda: p.g.js("() => window.__smpTooltip") == "27:3", "the 27-slot grid with 3 stacks", 8)
    p.screenshot("mods-shulker-preview")
    p.close_screen()
    qol.scene.clear_inv(p.name)


# ------------------------------------------------------------------ schematics
def state(p):
    s = p.g.js("() => window.__smpSchematic || null")
    return json.loads(s) if s else {}


def cmd(p, c):
    p.g.js(f"() => {{ window.__smpSchemCmd = {json.dumps(c)}; }}")
    time.sleep(0.4)


def test_upload_a_schematic_place_it_and_build_along(qol):
    p = qol.player("smptester")
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=8)
    qol.scene.clear_inv(p.name)
    qol.con.run(f"gamemode survival {p.name}")
    stone = ("minecraft:stone", {})
    blocks = {(x, 0, z): stone for x in range(3) for z in range(3)}
    blocks[(1, 1, 1)] = ("minecraft:oak_stairs", {"facing": "north", "half": "bottom", "shape": "straight", "waterlogged": "false"})
    blocks[(0, 1, 0)] = ("minecraft:glass", {})
    data = litematic("Tiny Hut", blocks)
    r = p.page.request.post(qol.stack.base + "/schematics/upload", data=data, max_redirects=0,
                            headers={"Origin": qol.stack.base, "X-Schem-Name": "tiny_hut.litematic", "Content-Type": "application/octet-stream"})
    assert r.status == 200 and r.json()["ok"], (r.status, r.text())
    cmd(p, "list")
    wait(lambda: any("Tiny Hut" in e for e in state(p).get("list", [])), f"the upload in the list: {state(p)}")
    sid = next(e for e in state(p)["list"] if "Tiny Hut" in e).split("|")[0]
    cmd(p, f"load {sid}")
    wait(lambda: state(p).get("loaded") == "Tiny Hut", f"loaded: {state(p)}")
    qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5)
    time.sleep(0.8)
    cmd(p, "place")
    wait(lambda: state(p).get("placed") and state(p).get("ghosts") == 11, f"11 ghosts: {state(p)}")
    s = state(p)
    assert s["origin"] == [X, GROUND, Z] and s["missing"] == 11 and s["wrong"] == 0, s
    # [item, needed, carried, still to place]
    assert ["stone", 9, 0, 9] in s["materials"] and ["oak_stairs", 1, 0, 1] in s["materials"], s["materials"]
    # build one right, one wrong
    qol.scene.tp(p.name, X + 0.5, GROUND + 3, Z - 3.5)                  # out of the way, still close
    qol.scene.set(X + 1, GROUND, Z + 1, "stone")
    qol.scene.set(X, GROUND, Z, "dirt")
    wait(lambda: state(p).get("missing") == 9 and state(p).get("wrong") == 1, f"one built, one wrong: {state(p)}")
    assert state(p)["ghosts"] == 10, "the wrong block keeps a (red) ghost, the right one loses its own"
    qol.con.run(f"give {p.name} stone 4")
    wait(lambda: ["stone", 9, 4, 8] in state(p)["materials"], f"carried stone counted: {state(p)['materials']}")
    cmd(p, "materials-missing")
    assert state(p)["missingOnly"] is True
    cmd(p, "materials-missing")
    # the way to the next missing block (review COVL-15): from 3 m off, an arrow and a distance
    s = state(p)
    assert s["nearest"] is not None and s["arrow"] and " m to the next block" in s["arrow"], s
    # hidden ghosts leave the footprint as an outline: 12 edges, gone again when shown
    cmd(p, "hide")
    wait(lambda: state(p).get("ghosts") == 0 and state(p).get("outline") == 12, f"outline while hidden: {state(p)}")
    p.page.keyboard.press("F1")
    time.sleep(1.0)
    p.screenshot("mods-schematic-outline")
    p.page.keyboard.press("F1")
    cmd(p, "show")
    wait(lambda: state(p).get("outline") == 0 and state(p).get("ghosts") == 10, f"ghosts back, outline gone: {state(p)}")
    # one layer at a time
    cmd(p, "layer 1")
    wait(lambda: state(p).get("layer") == 1 and state(p).get("ghosts") == 2, f"only the top layer: {state(p)}")
    p.page.keyboard.press("F1")
    time.sleep(1.5)
    p.screenshot("mods-schematic")
    p.page.keyboard.press("F1")
    cmd(p, "layer all")
    wait(lambda: state(p).get("ghosts") == 10, "all layers again")
    # a reload (or a server hop) brings it back where it was, turned the same way (review COVL-15)
    cmd(p, "nudge 0 0 0")
    cmd(p, "rotate")
    wait(lambda: state(p).get("rot") == 1, "turned")
    p.g.open()
    wait(lambda: p.name in qol.con.run("list", expect=r"players online:(.*)").group(1), "back on the server", 60)
    p.g.wait_until(lambda: p.g.in_world, "back in the world after the reload", 60000)
    wait(lambda: state(p).get("loaded") == "Tiny Hut" and state(p).get("placed"), f"the schematic is back: {state(p)}", 30)
    s = state(p)
    assert s["origin"] == [X, GROUND, Z] and s["rot"] == 1 and "back where you left it" in s["status"], s
    cmd(p, "remove")
    wait(lambda: state(p).get("ghosts") == 0 and not state(p).get("placed"), "removed")
    qol.scene.clear_inv(p.name)


def test_grass_and_dirt_count_as_each_other_and_a_long_build_says_what_you_see(qol):
    """Grass dies under a finished floor and grows back over open dirt: not the builder's mistake. A build that reaches
    further than the ghosts are shown says so; a small one doesn't."""
    p = qol.player("smptester")
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=8)
    qol.scene.tp(p.name, X + 0.5, GROUND, Z - 1.5)
    ids = {}
    for name, length in (("Long Row", 40), ("Short Row", 4)):
        blocks = {(x, 0, 0): ("minecraft:stone", {}) for x in range(2, length)}
        blocks[(0, 0, 0)], blocks[(1, 0, 0)] = ("minecraft:grass_block", {"snowy": "false"}), ("minecraft:dirt", {})
        r = p.page.request.post(qol.stack.base + "/schematics/upload", data=litematic(name, blocks), max_redirects=0,
                                headers={"Origin": qol.stack.base, "X-Schem-Name": name.replace(" ", "_") + ".litematic",
                                         "Content-Type": "application/octet-stream"})
        assert r.status == 200 and r.json()["ok"], (r.status, r.text())
        cmd(p, "list")
        wait(lambda: any(name in e for e in state(p).get("list", [])), f"{name} in the list: {state(p)}")
        ids[name] = next(e for e in state(p)["list"] if name in e).split("|")[0]
    cmd(p, f"load {ids['Long Row']}")
    wait(lambda: state(p).get("loaded") == "Long Row", f"loaded: {state(p)}")
    cmd(p, "place")
    wait(lambda: state(p).get("missing") == 40, f"all to build: {state(p)}")
    ox, oy, oz = state(p)["origin"]
    qol.scene.tp(p.name, ox + 0.5, GROUND, oz - 3.5)
    qol.scene.set(ox, oy, oz, "dirt")                                    # where grass belongs
    qol.scene.set(ox + 1, oy, oz, "grass_block")                         # where dirt belongs
    qol.scene.set(ox + 2, oy, oz, "dirt")                                # where stone belongs: wrong as ever
    wait(lambda: state(p).get("missing") == 37 and state(p).get("wrong") == 1, f"two right, one wrong: {state(p)}")
    assert state(p)["cutOff"] is True, state(p)
    cmd(p, "screen")
    p.g.wait_screen(lambda s: s == "SmpSchematicScreen", 8000)
    p.page.wait_for_timeout(800)
    p.screenshot("mods-schematic-reach")
    p.close_screen()
    cmd(p, "remove")
    cmd(p, f"load {ids['Short Row']}")
    wait(lambda: state(p).get("loaded") == "Short Row", f"loaded: {state(p)}")
    cmd(p, "place")
    wait(lambda: state(p).get("placed"), f"placed: {state(p)}")
    assert state(p)["cutOff"] is False, state(p)
    cmd(p, "remove")
    qol.scene.clear_area(X, Z, r=8)
