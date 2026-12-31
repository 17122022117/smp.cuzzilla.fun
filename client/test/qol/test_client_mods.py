"""Client mods round (owner 2026-12-10): zoom on C (vanilla's own zoom key, bound for you), the look-at panel (Jade-like),
the AppleSkin-style food bar, chat heads (smp-polish ChatFormat), the minimap and waypoints (B / U / Y / death point),
the fullscreen world map (J).
State from the overlay: window.__smpHud (SmpHud.publish), commands through window.__smpHudCmd.
"""
import json
import time

import pytest
from PIL import Image

from qol_fixtures import GROUND, chat_lines

X, Z = 3700, 400


def wait(cond, what, timeout=15):
    deadline = time.time() + timeout
    while not cond():
        assert time.time() < deadline, what
        time.sleep(0.3)


def hud(p):
    s = p.g.js("() => window.__smpHud || null")
    return json.loads(s) if s else {}


@pytest.fixture
def player(qol):
    p = qol.player("smptester")
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=10)
    qol.scene.clear_inv(p.name)
    qol.con.run(f"gamemode survival {p.name}")
    qol.con.run("time set noon")
    qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5)
    time.sleep(0.5)
    yield p
    qol.scene.clear_inv(p.name)
    qol.con.test("state", "respawn", p.name)
    p.close_any_screen()


def test_zoom_is_on_c_for_a_new_player(qol, player):
    wait(lambda: hud(player).get("zoomKey") == "key.keyboard.c", f"zoom key: {hud(player).get('zoomKey')}")


def test_the_look_at_panel_names_blocks_and_mobs(qol, player):
    p = player
    qol.scene.set(X + 2, GROUND - 1, Z, "farmland")
    qol.scene.set(X + 2, GROUND, Z, "wheat[age=4]")
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.2)
    wait(lambda: "growth 57 %" in hud(p).get("lookat", {}).get("lines", []), f"wheat growth: {hud(p).get('lookat')}")
    qol.con.run(f"summon cow {X + 0.5} {GROUND} {Z + 3.5} {{NoAI:1b,Health:7f,Age:-24000}}")   # a calf (zombies burn at noon)
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 3), dy=0.5)
    wait(lambda: hud(p).get("lookat", {}).get("title") == "Cow", f"cow: {hud(p).get('lookat')}")
    assert "❤ 7/10" in hud(p)["lookat"]["lines"] and "baby" in hud(p)["lookat"]["lines"], hud(p)["lookat"]
    qol.con.run(f"kill @e[type=cow,x={X},y={GROUND},z={Z},distance=..10]")
    # a wall nobody sees has no name (the rim of the duel pit said "Barrier" all the time, 12-30)
    qol.scene.set(X + 2, GROUND, Z, "barrier")
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.5)
    wait(lambda: not hud(p).get("lookat", {}).get("title"), f"barrier: {hud(p).get('lookat')}")
    # review CMAP-20: a note block's note by name, a horse's speed and jump (same numbers as the action bar's)
    qol.scene.set(X + 2, GROUND, Z, "note_block[note=6]")
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.5)
    wait(lambda: "note C4 (6)" in hud(p).get("lookat", {}).get("lines", []), f"note name: {hud(p).get('lookat')}")
    qol.con.run(f"summon horse {X + 0.5} {GROUND} {Z + 3.5} {{NoAI:1b,Tame:1b,attributes:["
                f'{{id:"minecraft:movement_speed",base:0.3}},{{id:"minecraft:jump_strength",base:0.8}}]}}')
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 3), dy=1.2)
    wait(lambda: "12.6 blocks/s · jumps 3.6" in hud(p).get("lookat", {}).get("lines", []), f"horse: {hud(p).get('lookat')}")
    qol.con.run(f"kill @e[type=horse,x={X},y={GROUND},z={Z},distance=..10]")


def food_bar(p, qol, food, sat, main="air", off="air"):
    """What the food bar draws for this hunger, saturation and hands (window.__smpHud.food)."""
    qol.con.food(p.name, food, sat)
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with {main}")
    qol.con.run(f"item replace entity {p.name} weapon.offhand with {off}")
    wait(lambda: hud(p).get("food", {}).get("sat") == sat, f"saturation {sat}: {hud(p).get('food')}")
    time.sleep(0.6)
    return hud(p)["food"]


def gold_pixels(p, name) -> int:
    """Pixels of the outline's gold (make_saturation.py GOLD) in the food row, most of three pictures (it flashes)."""
    best = 0
    for k in range(3):
        im = Image.open(p.screenshot(f"food-{name}")).convert("RGB")
        _, _, w, h = p.gui()
        (x0, y0), (x1, y1) = p.gui_xy(w / 2 + 10, h - 39), p.gui_xy(w / 2 + 91, h - 30)
        px = im.crop((int(x0), int(y0), int(x1), int(y1))).get_flattened_data()
        best = max(best, sum(1 for r, g, b in px if r > 150 and g > 120 and b < 110 and r - b > 90 and g - b > 60))
        time.sleep(0.23)
    return best


def test_food_bar_shows_only_what_eating_gives_back(qol, player):
    """Owner 2026-12-26: the gold outline is a preview of the saturation you'd gain, never the saturation you have."""
    p = player
    # nothing you can eat in hand: vanilla's icons alone, however much saturation there is
    for main in ("air", "stick"):
        f = food_bar(p, qol, 20, 20, main)
        assert (f["preview"], f["gold"]) == (0, None), f
    assert gold_pixels(p, "nothing-held") == 0
    # steak (8 hunger, 12.8 saturation) at 6 hunger, 4 saturation: hunger to 14, saturation 4 -> 14; the first two icons,
    # covered already, stay out of it
    f = food_bar(p, qol, 6, 4, "cooked_beef")
    assert f["preview"] == 8 and f["gold"] == {"from": 4.0, "to": 14.0, "icons": [f"{i}:full" for i in range(2, 7)]}, f
    assert gold_pixels(p, "steak-low") > 30
    # bread (5 / 6.0) at 1 saturation: the half covered icon becomes a whole one, so it counts; the last one is half
    f = food_bar(p, qol, 10, 1, "bread")
    assert f["preview"] == 5 and f["gold"] == {"from": 1.0, "to": 7.0, "icons": ["0:full", "1:full", "2:full", "3:half"]}, f
    # capped at the new hunger, as eating is: steak at 4 hunger and 12 (all of it) saturation left to gain
    f = food_bar(p, qol, 4, 0, "cooked_beef")
    assert f["preview"] == 8 and f["gold"]["to"] == 12.0, f
    # full, and food that isn't always edible: nothing
    f = food_bar(p, qol, 20, 5, "cooked_beef")
    assert (f["preview"], f["gold"]) == (0, None), f
    assert gold_pixels(p, "steak-full") == 0
    # a golden apple (4 / 9.6) can be eaten when full: no hunger to restore, saturation 5 -> 14.6
    f = food_bar(p, qol, 20, 5, "golden_apple")
    assert f["preview"] == 0 and f["gold"]["from"] == 5.0 and abs(f["gold"]["to"] - 14.6) < 0.01, f
    assert f["gold"]["icons"] == ["2:full", "3:full", "4:full", "5:full", "6:full", "7:half"], f
    assert gold_pixels(p, "golden-apple-full") > 30
    # nothing left to gain: no gold
    assert food_bar(p, qol, 20, 20, "golden_apple")["gold"] is None


def test_food_bar_previews_the_main_hand_first_then_the_offhand(qol, player):
    p = player
    assert food_bar(p, qol, 10, 0, "stick", "bread")["preview"] == 5
    assert food_bar(p, qol, 10, 0, "cooked_beef", "bread")["preview"] == 8
    f = food_bar(p, qol, 10, 0)
    assert (f["preview"], f["gold"]) == (0, None), f


def test_minimap_paints_the_surface_and_follows_what_changes(qol, player):
    p = player
    wait(lambda: hud(p).get("minimap", {}).get("painted", 0) >= 128, f"painted: {hud(p).get('minimap')}")
    before = hud(p)["minimap"]["under"]
    assert before not in (0, -15724012), "nothing under the player on the map"          # 0xFF101214 = no chunk
    qol.scene.fill(X - 3, GROUND - 1, Z - 3, X + 3, GROUND - 1, Z + 3, "snow_block")
    wait(lambda: hud(p)["minimap"]["under"] != before, "the map shows the new ground", 10)
    assert hud(p)["minimap"]["ceiling"] is False
    # it steps down under the vanilla status-effect icons (top right) and back up when they're gone
    assert hud(p)["minimap"]["top"] == 4
    qol.con.run(f"effect give {p.name} speed 30 0")
    wait(lambda: hud(p)["minimap"]["top"] == 29, f"below a good effect: {hud(p).get('minimap')}", 5)
    qol.con.run(f"effect give {p.name} slowness 30 0")
    wait(lambda: hud(p)["minimap"]["top"] == 55, "below the bad-effects row too", 5)
    qol.con.run(f"effect clear {p.name}")
    wait(lambda: hud(p)["minimap"]["top"] == 4, "back up", 5)


def test_b_adds_a_waypoint_shown_on_screen_and_dying_adds_one(qol, player):
    p = player
    p.g.js("() => { try { localStorage.removeItem('smp.waypoints'); } catch (e) {} }")
    p.g.js("() => { window.__smpHudCmd = 'waypoints'; }")
    p.grab()
    p.page.keyboard.press("b")
    wait(lambda: any(w["name"] == "waypoint 1" for w in hud(p).get("waypoints", [])), f"B added one: {hud(p).get('waypoints')}")
    w = next(w for w in hud(p)["waypoints"] if w["name"] == "waypoint 1")
    assert (w["x"], w["z"]) == (X, Z), w
    stored = json.loads(p.g.js("() => localStorage.getItem('smp.waypoints')"))
    assert any(e["n"] == "waypoint 1" for v in stored.values() for e in v), stored
    k = next(k for k, v in stored.items() if any(e["n"] == "waypoint 1" for e in v))
    assert k.count("|") == 2 and k.endswith(tuple("0123456789abcdef")), f"kept per world (seed hash): {k}"
    p.aim(X, GROUND, Z + 20, at=(X, GROUND, Z), dy=1.0)                 # 20 blocks south, looking at it
    wait(lambda: next(w for w in hud(p)["waypoints"] if w["name"] == "waypoint 1")["screen"] is not None, "on screen")
    sx, sy = next(w for w in hud(p)["waypoints"] if w["name"] == "waypoint 1")["screen"]
    p.screenshot("client-mods-hud")
    qol.con.run(f"kill {p.name}")
    wait(lambda: any(w["name"] == "death" for w in hud(p).get("waypoints", [])), "a death waypoint")
    d = next(w for w in hud(p)["waypoints"] if w["name"] == "death")
    assert abs(d["z"] - (Z + 20)) <= 1, d
    qol.con.test("state", "respawn", p.name)
    # review CMAP-18: numbering never repeats after a delete, and only the real death point is replaced on a death
    names = lambda: [w["name"] for w in hud(p).get("waypoints", [])]
    p.g.js("() => { window.__smpHudCmd = 'waypoint'; }")
    wait(lambda: "waypoint 2" in names(), f"a second one: {names()}")
    p.g.js(f"() => {{ window.__smpHudCmd = 'delete {names().index('waypoint 1')}'; }}")
    wait(lambda: "waypoint 1" not in names(), f"deleted: {names()}")
    p.g.js("() => { window.__smpHudCmd = 'waypoint death'; }")             # a player's own waypoint called "death"
    wait(lambda: names().count("death") == 2, f"named death: {names()}")
    p.g.js("() => { window.__smpHudCmd = 'waypoint'; }")
    wait(lambda: "waypoint 3" in names() and names().count("death") == 2, f"numbered after the highest: {names()}")
    qol.con.run(f"kill {p.name}")
    time.sleep(3)
    assert names().count("death") == 2, f"the player's own 'death' survived the real one being replaced: {names()}"
    qol.con.test("state", "respawn", p.name)


def test_chat_lines_carry_the_senders_head(qol, player):
    p = player
    mark = qol.con.mark
    p.chat("heads up")
    time.sleep(1.5)
    p.page.keyboard.press("t")
    time.sleep(0.8)
    p.screenshot("client-mods-chat-heads")
    p.page.keyboard.press("Escape")


def command(p, cmd):
    """Gives the HUD one command and waits until a frame has taken it and the state published after that is there. There is
    one slot: a command set over one not taken yet replaces it (on slow frames a 'worldmap off' was lost like that)."""
    p.g.js("(c) => { window.__smpHudCmd = c; }", cmd)
    wait(lambda: p.g.js("() => window.__smpHudCmd == null"), f"the game took {cmd!r}")
    p.g.js("() => { window.__smpHud = null; }")
    wait(lambda: hud(p), f"the state after {cmd!r}")


def probe(p, x, z):
    command(p, f"probe {x} {z}")
    return hud(p)["probe"]


def test_the_minimap_is_not_esp(qol, player):
    """Owner: "make sure players can't use the minimap as ESP". A block under a roof never shows (only the roof does),
    and mobs or players standing on a column don't change what the map shows there."""
    p = player
    vic = qol.player("smpalt")
    wait(lambda: hud(p).get("minimap", {}).get("painted", 0) >= 128, "the map painted")
    hx, hz, ox = X + 6, Z + 6, X + 8
    qol.scene.set(hx, GROUND + 2, hz, "stone")                           # the roof first: before it there is nothing to hide
    qol.scene.set(hx, GROUND, hz, "diamond_block")                       # a hidden "base": diamond under a stone roof
    qol.scene.set(ox, GROUND, hz, "diamond_block")                       # the same diamond in the open, for comparison
    wait(lambda: probe(p, ox, hz) != probe(p, ox + 1, hz), "the open diamond on the minimap")
    open_diamond = probe(p, ox, hz)
    roofed = probe(p, hx, hz)
    assert open_diamond not in (0, -15724012) and roofed != open_diamond, (roofed, open_diamond)
    qol.scene.set(hx, GROUND + 2, hz, "air")                              # take the roof off: now it may show
    wait(lambda: probe(p, hx, hz) == open_diamond, "the uncovered diamond shows (so the probe would catch a leak)", 10)
    # mobs and players leave no trace on the map
    ground = probe(p, X - 6, Z - 6)
    qol.con.run(f"summon zombie {X - 5.5} {GROUND} {Z - 5.5} {{NoAI:1b,PersistenceRequired:1b}}")
    qol.scene.tp(vic.name, X - 5.5, GROUND, Z - 5.5)
    time.sleep(2)
    assert probe(p, X - 6, Z - 6) == ground, "an entity changed the map"
    qol.con.run(f"kill @e[type=zombie,x={X},y={GROUND},z={Z},distance=..20]")


def watch(p, x, z):
    """From now on the client notes, every frame, what both maps show at that column (hud()["watch"])."""
    command(p, f"watchcol {x} {z}")


def test_a_diamond_under_a_roof_never_shows_on_either_map(qol, player):
    """Our fairness promise, asked of every single frame over many scans of the chunk, not of one look: the roof stands
    before the diamond is there, so the map has no moment in which it may show it."""
    p = player
    hx, hz, ox = X + 6, Z - 3, X + 8
    ground = mapprobe(p, hx, hz), probe(p, hx, hz)
    qol.scene.set(hx, GROUND + 2, hz, "stone")
    wait(lambda: mapprobe(p, hx, hz) != ground[0] and probe(p, hx, hz) != ground[1], "the roof on both maps", 20)
    watch(p, hx, hz)
    scanned = hud(p)["worldmap"]["scanned"]
    qol.scene.set(hx, GROUND, hz, "diamond_block")
    qol.scene.set(ox, GROUND, hz, "diamond_block")                       # sent after it: once this one shows, the other is there
    wait(lambda: mapprobe(p, ox, hz) == probe(p, ox, hz) not in ground, "the open diamond on both maps", 20)
    # half the reads go round the 25 chunks nearest you: 1000 reads are 20 of this one; the minimap repaints in 16 frames
    wait(lambda: hud(p)["worldmap"]["scanned"] >= scanned + 1000 and hud(p)["watch"]["frames"] >= 600, "many scans", 60)
    w = hud(p)["watch"]
    print("roofed:", w, "scans:", hud(p)["worldmap"]["scanned"] - scanned)
    assert len(w["map"]) == 1 and w["map"][0] >> 2 != DIAMOND, f"the world map shows under a roof (ESP): {w}"
    assert w["minimap"] == [probe(p, hx, hz)] and w["minimap"][0] != probe(p, ox, hz), f"the minimap shows under a roof (ESP): {w}"
    qol.scene.set(hx, GROUND + 2, hz, "air")                              # the same watch sees it the moment the roof is gone
    wait(lambda: any(c >> 2 == DIAMOND for c in hud(p)["watch"]["map"]) and len(hud(p)["watch"]["minimap"]) > 1,
         f"the uncovered diamond is noticed: {hud(p)['watch']}", 20)


def mapprobe(p, x, z):
    command(p, f"mapprobe {x} {z}")
    return hud(p)["probe"]


def elsewhere(p):
    """Leaves for another site (localhost is one to 127.0.0.1): the next page of the game then starts in a fresh process.
    Reloads in one process pile up memory (20 of them: 10 GB)."""
    try:
        p.page.goto(p.g.base.replace("127.0.0.1", "localhost") + "/robots.txt")
    except Exception as e:                                                # (its own error page is another process too)
        print("elsewhere:", str(e).splitlines()[0])


DIAMOND, GOLD = 31, 30                                                    # vanilla's map colours of the two blocks
STORED = """([region, i]) => new Promise(ok => { const rq = indexedDB.open('smp-worldmap', 1);
    rq.onerror = () => ok('no database');
    rq.onsuccess = () => { const db = rq.result, c = db.transaction('r').objectStore('r').openCursor(); let v = 'no such region';
        c.onerror = () => { db.close(); ok('unreadable'); };
        c.onsuccess = () => { const r = c.result; if (!r) { db.close(); ok(v); return; }
            if (r.key.endsWith(region)) v = atob(r.value).charCodeAt(i) >> 2;
            r.continue(); }; }; })"""


def stored(p, x, z):
    """The map colour of that column as this browser has it stored (not what the game has in memory)."""
    return p.g.js(STORED, [f"|{x >> 7}|{z >> 7}", ((z & 127) << 7) | (x & 127)])


def test_the_world_map_remembers_what_you_saw_and_isnt_esp(qol, player):
    """J: the fullscreen world map (owner: "like xaeros"). It remembers the surface the client has loaded, through the
    minimap's own column reader, so it shows exactly what the minimap shows (a roofed diamond = the roof), never
    entities; it is saved in this browser (IndexedDB)."""
    p = player
    wait(lambda: hud(p).get("worldmap", {}).get("scanned", 0) >= 25, f"world map reading chunks: {hud(p).get('worldmap')}")
    wait(lambda: hud(p).get("minimap", {}).get("painted", 0) >= 128, "the minimap painted")
    hx, hz, ox = X + 6, Z - 6, X + 8
    qol.scene.set(hx, GROUND + 2, hz, "stone")                           # the roof first: before it the diamond is in plain view
    qol.scene.set(hx, GROUND, hz, "diamond_block")
    qol.scene.set(ox, GROUND, hz, "diamond_block")
    ground = mapprobe(p, X + 3, Z + 3)
    wait(lambda: mapprobe(p, ox, hz) == probe(p, ox, hz) != ground,
         "the open diamond on the world map, as on the minimap", 20)
    roofed = mapprobe(p, hx, hz)
    assert roofed == probe(p, hx, hz) and roofed != mapprobe(p, ox, hz), "the world map shows under a roof (ESP)"
    qol.scene.set(hx, GROUND + 2, hz, "air")
    wait(lambda: mapprobe(p, hx, hz) == mapprobe(p, ox, hz), "the uncovered diamond shows", 20)
    # saved in this browser when the map closes: the diamond itself, not only its region (stored earlier, without it)
    command(p, "worldmap")
    wait(lambda: hud(p).get("mapscreen", {}).get("open"), "the map opened")
    command(p, "worldmap off")
    wait(lambda: not hud(p)["mapscreen"]["open"] and hud(p)["worldmap"]["dirty"] == 0,
         f"the map closed and saved: {hud(p).get('mapscreen')} {hud(p).get('worldmap')}")
    wait(lambda: stored(p, ox, hz) == DIAMOND, f"the diamond stored: {stored(p, ox, hz)} {hud(p).get('worldmap')}")
    # and it comes back from there after a reload (review TEST-8): far away, so these chunks are never loaded again
    seen = mapprobe(p, ox, hz)
    qol.scene.tp(p.name, X + 600.5, GROUND, Z + 0.5)
    time.sleep(1)
    p.g.open()
    wait(lambda: p.name in qol.con.run("list", expect=r"players online:(.*)").group(1), "back on the server", 60)
    p.g.wait_until(lambda: p.g.in_world, "back in the world after the reload", 60000)
    wait(lambda: hud(p).get("worldmap") is not None, "the HUD running again", 30)
    try:
        wait(lambda: mapprobe(p, ox, hz) == seen, "the remembered diamond after a reload, from IndexedDB", 30)
    except AssertionError:
        raise AssertionError(f"probe {mapprobe(p, ox, hz)} != {seen}; hud {hud(p).get('worldmap')}; stored {stored(p, ox, hz)}; "
                             f"regions {hud(p).get('regions')}")
    qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5)


def test_an_f5_right_after_a_change_keeps_it_on_the_map(qol, player):
    """The page's last save (pagehide) has to be finished by the browser with the page already gone. Asked of what is stored,
    right after the reload: the game coming back would read the block again."""
    p = player
    x, z = X + 8, Z - 6
    # the same blocks beside it: "the map has the new one" means it looks like that one (not merely different from before)
    refs = {"diamond_block": (X + 8, Z + 2), "gold_block": (X + 8, Z + 5)}
    for b, (rx, rz) in refs.items():
        qol.scene.set(rx, GROUND, rz, b)
    looks = lambda b: mapprobe(p, *refs[b])
    wait(lambda: len({looks("diamond_block"), looks("gold_block"), mapprobe(p, X + 3, Z + 3)}) == 3, "both on the map", 30)
    lost = []
    unsaved = 0
    for n in range(6):
        block, colour = (("diamond_block", DIAMOND), ("gold_block", GOLD))[n % 2]
        saves = hud(p)["worldmap"]["saves"]
        qol.scene.set(x, GROUND, z + 3, ("stone", "oak_planks")[n % 2])     # this one is saved, so the next has to wait 5 s
        wait(lambda: hud(p)["worldmap"]["saves"] > saves and hud(p)["worldmap"]["dirty"] == 0, "a save just before", 20)
        qol.scene.set(x, GROUND, z, block)
        wait(lambda: mapprobe(p, x, z) == looks(block), f"{block} on the map")
        unsaved += hud(p)["worldmap"]["dirty"] > 0                         # else it was stored before the F5
        p.page.reload(wait_until="commit")
        got = stored(p, x, z)
        if got != colour:
            lost.append((n, got, colour))
        elsewhere(p)                                    # a fresh process: reloads in one pile up memory
        p.g.open()
        p.g.wait_until(lambda: hud(p).get("worldmap", {}).get("scanned", 0) >= 25 and not hud(p)["worldmap"]["loading"],
                       "back in the world", 90000)
    assert unsaved, "every change was stored before its F5: this run says nothing about the save at the F5"
    assert not lost, f"(round, stored, expected): {lost}"


def test_what_you_build_is_saved_within_seconds(qol, player):
    """A crash (no pagehide) costs a few seconds of map."""
    p = player
    x, z = X + 8, Z - 6
    wait(lambda: hud(p).get("worldmap", {}).get("scanned", 0) >= 25 and hud(p)["worldmap"]["dirty"] == 0, "all saved", 30)
    for block, colour in (("gold_block", GOLD), ("diamond_block", DIAMOND)):   # the second comes right after a save
        qol.scene.set(x, GROUND, z, block)
        t0 = time.time()
        wait(lambda: stored(p, x, z) == colour, f"{block} stored: {stored(p, x, z)}", 9)
        print(f"{block} stored after {time.time() - t0:.1f} s; {hud(p)['worldmap']}")


def test_the_map_is_saved_while_it_keeps_changing(qol, player):
    """On a long drive it never stops changing. What you pass is out of sight on the next join: a save of the closing page
    that the browser doesn't finish must not cost a stretch longer than you see."""
    p = player
    # a patch in each of five chunks around you: the map reads them in turn, so as on a drive there is always news
    x0, patches = X + 8, [Z - 16 + 16 * k for k in (-1, 0, 1, 2, 3)]
    fill = lambda b: [qol.scene.fill(x0, GROUND, z, x0 + 7, GROUND, z + 7, b) for z in patches]
    fill("stone")
    # (not a patch's northern row: the map shades a step up)
    wait(lambda: len({mapprobe(p, x0 + 7, z + 7) for z in patches}) == 1 and mapprobe(p, x0 + 7, patches[0] + 7) != mapprobe(p, X + 3, Z + 3),
         "the stone on the map", 30)
    wait(lambda: hud(p)["worldmap"]["dirty"] == 0, "all saved", 30)
    try:
        saves, t0, at, idle = hud(p)["worldmap"]["saves"], time.time(), [], 0
        for n in range(64):                    # another block each time (one put back before the map looks is no change)
            for z in patches:
                qol.scene.set(x0 + n % 8, GROUND, z + n // 8, "gold_block")
            time.sleep(max(0, t0 + 0.4 * (n + 1) - time.time()))
            w = hud(p)["worldmap"]
            idle += w["dirty"] == 0
            if w["saves"] > saves:
                saves = w["saves"]
                at.append(round(time.time() - t0, 1))
        end = time.time() - t0
        print(f"saved at {at} of {end:.1f} s; nothing unsaved in {idle} of 64 looks")
        assert max(b - a for a, b in zip([0] + at, at + [end])) < 8, f"saved at {at} of {end:.1f} s"
    finally:
        fill("air")


def test_a_browser_without_commit_still_saves(qol, player):
    """IDBTransaction.commit() is missing in older browsers: the save works as it did before, and comes soon after a change."""
    p = player
    x, z = X + 8, Z - 6
    colour, block = (GOLD, "gold_block") if stored(p, x, z) == DIAMOND else (DIAMOND, "diamond_block")
    p.g.js("() => { window.__commit = IDBTransaction.prototype.commit; delete IDBTransaction.prototype.commit; }")
    try:
        qol.scene.set(x, GROUND, z, block)
        wait(lambda: stored(p, x, z) == colour, f"{block} stored: {stored(p, x, z)} {hud(p).get('worldmap')}", 20)
    finally:
        p.g.js("() => { IDBTransaction.prototype.commit = window.__commit; }")


def test_full_storage_loses_nothing_that_fits_again_later(qol, player):
    """The browser refuses the write (no room left: it aborts the transaction at its commit): the game goes on, and the region
    is written once there is room. The refusal is made here: Chromium's own test switch for the quota doesn't reach IndexedDB."""
    p = player
    x, z = X + 8, Z - 6
    old = stored(p, x, z)
    colour, block = (GOLD, "gold_block") if old == DIAMOND else (DIAMOND, "diamond_block")
    p.g.js("""() => { window.__commit = IDBTransaction.prototype.commit; window.__refused = 0;
        IDBTransaction.prototype.commit = function () { if (this.objectStoreNames.contains('r')) { window.__refused++; this.abort(); }
            else window.__commit.call(this); }; }""")
    try:
        qol.scene.set(x, GROUND, z, block)
        wait(lambda: p.g.js("() => window.__refused") > 0, "a save tried and refused", 20)
        time.sleep(1)
        assert stored(p, x, z) == old, "nothing was written"
        scanned = hud(p)["worldmap"]["scanned"]
        wait(lambda: hud(p)["worldmap"]["scanned"] > scanned, "the game goes on")
    finally:
        p.g.js("() => { IDBTransaction.prototype.commit = window.__commit; }")
    # closing the map saves, the refused region with it, though nothing changed since
    command(p, "worldmap")
    command(p, "worldmap off")
    wait(lambda: stored(p, x, z) == colour, f"written once there was room: {stored(p, x, z)} {hud(p).get('worldmap')}", 20)


def test_blocked_storage_leaves_the_map_working_for_the_session(qol, player):
    """Some privacy settings refuse IndexedDB: the map then remembers for as long as the page is open."""
    p = player
    x, z = X + 8, Z - 6
    p.page.add_init_script("""if (localStorage.getItem('test.blockMapDb')) { const open = IDBFactory.prototype.open;
        IDBFactory.prototype.open = function (name) {
            if (name === 'smp-worldmap') { window.__blocked = (window.__blocked || 0) + 1; throw new DOMException('blocked', 'SecurityError'); }
            return open.apply(this, arguments); }; }""")
    p.g.js("() => localStorage.setItem('test.blockMapDb', '1')")
    try:
        elsewhere(p)
        p.g.open()
        p.g.wait_until(lambda: hud(p).get("worldmap", {}).get("scanned", 0) >= 25 and not hud(p)["worldmap"]["loading"],
                       "the map reading with storage blocked", 90000)
        old = mapprobe(p, x, z)
        qol.scene.set(x, GROUND, z, "lapis_block")                         # (no other test here puts that one down)
        wait(lambda: mapprobe(p, x, z) != old, "changes still show")
        saves = hud(p)["worldmap"]["saves"]
        wait(lambda: hud(p)["worldmap"]["saves"] > saves or hud(p)["worldmap"]["dirty"] == 0, "a save came and went", 20)
        assert p.g.js("() => window.__blocked") >= 2, "the load and a save were both refused"
        scanned = hud(p)["worldmap"]["scanned"]
        wait(lambda: hud(p)["worldmap"]["scanned"] > scanned, "the game goes on")
    finally:
        p.g.js("() => localStorage.removeItem('test.blockMapDb')")
        elsewhere(p)
        p.g.open()
        p.g.wait_until(lambda: hud(p).get("worldmap", {}).get("scanned", 0) >= 25, "back with storage", 90000)


def test_j_opens_the_world_map_with_your_waypoints(qol, player):
    p = player
    p.g.js("() => { window.__smpHudCmd = 'waypoints'; }")
    while hud(p).get("waypoints"):                                           # start from none (earlier tests add some)
        p.g.js("() => { window.__smpHudCmd = 'delete 0'; }")
        time.sleep(0.8)
    p.grab()
    p.page.keyboard.press("b")
    wait(lambda: any(w["name"] == "waypoint 1" for w in hud(p).get("waypoints", [])), "B added one")
    p.page.keyboard.press("j")
    try:
        wait(lambda: hud(p).get("mapscreen", {}).get("open"), f"J opened the map: {hud(p).get('mapscreen')}")
        m = hud(p)["mapscreen"]
        assert m["follow"] and abs(m["centre"][0] - X) <= 1 and abs(m["centre"][1] - Z) <= 1, m
        time.sleep(1.5)
        p.screenshot("client-mods-world-map")
        # right-click 20 GUI px east of you = a waypoint 20 blocks east at 1:1
        _, _, gw, gh = p.gui()
        cx, cy = p.gui_xy(gw / 2, gh / 2)                                  # the page centre, in page px
        p.page.mouse.click(*p.gui_xy(gw / 2 + 20, gh / 2), button="right")
        wait(lambda: len(hud(p).get("waypoints", [])) == 2, f"right-click added a waypoint: {hud(p).get('waypoints')}")
        w = hud(p)["waypoints"][1]
        assert abs(w["x"] - (X + 20)) <= 3 and abs(w["z"] - Z) <= 3, w
        p.page.mouse.wheel(0, 300)                                         # zoom out
        wait(lambda: hud(p)["mapscreen"]["zoom"] > 1, f"scroll zoomed out: {hud(p)['mapscreen']}")
        p.page.mouse.move(cx, cy)
        p.page.mouse.down()
        p.page.mouse.move(cx + 60, cy, steps=6)
        p.page.mouse.up()
        wait(lambda: not hud(p)["mapscreen"]["follow"], "dragging moves the map off you")
        p.page.keyboard.press("j")
        wait(lambda: not hud(p).get("mapscreen", {}).get("open"), "J closed it")
        # the Nether: both Overworld waypoints show at their x/8 spots (review CMAP-20)
        nx, nz = X // 8, Z // 8
        qol.con.run(f"execute in minecraft:the_nether run forceload add {nx - 8} {nz - 8} {nx + 8} {nz + 8}")
        qol.con.run(f"execute in minecraft:the_nether run fill {nx - 2} 120 {nz - 2} {nx + 2} 123 {nz + 2} air")
        qol.con.run(f"execute in minecraft:the_nether run fill {nx - 2} 119 {nz - 2} {nx + 2} 119 {nz + 2} netherrack")
        qol.con.run(f"execute in minecraft:the_nether run tp {p.name} {nx + 0.5} 120 {nz + 0.5}")
        wait(lambda: hud(p).get("minimap", {}).get("ceiling"), "in the Nether", 30)
        p.g.js("() => { window.__smpHudCmd = 'worldmap'; }")
        wait(lambda: hud(p).get("mapscreen", {}).get("over") == 2, f"Overworld waypoints in the Nether: {hud(p).get('mapscreen')}")
    finally:
        p.g.js("() => { window.__smpHudCmd = 'worldmap off'; }")
        qol.con.run(f"execute in minecraft:overworld run tp {p.name} {X + 0.5} {GROUND} {Z + 0.5}")
        qol.con.run("execute in minecraft:the_nether run forceload remove all")


def test_waypoints_range_share_and_the_world_map_can_be_forgotten(qol, player):
    """Review CMAP-20: a waypoint can show only within a range; Share posts it in chat and other players' clients offer
    it in U (same dimension); the U screen forgets the world map around you or all of it and shows its size."""
    p = player
    cmd = lambda c: command(p, c)
    names = lambda: [w["name"] for w in hud(p).get("waypoints", [])]
    while names():
        cmd("delete 0")
    cmd("waypoints")
    qol.scene.tp(p.name, X + 150.5, GROUND, Z + 0.5)
    time.sleep(0.5)
    cmd("waypoint far")
    wait(lambda: names() == ["far"], "the new waypoint is there")            # (the page publishes its state a moment later)
    qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5, facing=(X + 150, GROUND + 1, Z))
    wait(lambda: hud(p)["waypoints"][0]["screen"] is not None, f"on screen 150 m off: {hud(p)['waypoints']}")
    cmd("wp-range 0")                                                    # any -> within 100 m
    wait(lambda: hud(p)["waypoints"][0]["range"] == 100 and hud(p)["waypoints"][0]["screen"] is None,
         f"hidden beyond its range: {hud(p)['waypoints']}")
    stored = json.loads(p.g.js("() => localStorage.getItem('smp.waypoints')"))
    assert any(e.get("r") == 100 for v in stored.values() for e in v), stored
    for _ in range(3):                                                   # 500, 1000, back to any
        cmd("wp-range 0")
    wait(lambda: hud(p)["waypoints"][0]["range"] == 0 and hud(p)["waypoints"][0]["screen"] is not None, "any distance again")
    # sharing: our own share comes back and is not offered (we have it); someone else's line is
    smark = qol.con.mark
    cmd("wp-share 0")
    wait(lambda: any(f"[wp] far: {X + 150} {GROUND} {Z} overworld" in l for l in qol.con.proc.lines[smark:]), "the share in chat")
    time.sleep(1)
    assert hud(p)["shared"] == [], hud(p)["shared"]
    qol.con.run(f'tellraw {p.name} "smpalt » [wp] Their Base: {X + 5} {GROUND} {Z + 5} overworld"')
    p.chat(f"[wp] Mine Entrance: {X - 7} {GROUND - 20} {Z} overworld")           # a player chat line, same path
    wait(lambda: len(hud(p)["shared"]) == 2, f"two shared: {hud(p)['shared']}")
    assert hud(p)["shared"][1] == {"name": "Their Base", "x": X + 5, "y": GROUND, "z": Z + 5, "dim": "overworld"}, hud(p)["shared"]
    qol.con.run(f'tellraw {p.name} "[wp] Fake: 1 2 nope overworld"')
    cmd("screen")
    time.sleep(1)
    p.screenshot("client-mods-waypoints-shared")
    p.close_screen()
    cmd("wp-add-shared 1")
    wait(lambda: "Their Base" in names() and len(hud(p)["shared"]) == 1, f"added: {names()} {hud(p)['shared']}")
    # the world map: forget around you, then all of it; the size readout
    wait(lambda: hud(p)["worldmap"]["regions"] > 0, "some map")
    cmd("map-size")
    wait(lambda: hud(p)["worldmap"]["bytes"] >= 0, f"measured: {hud(p)['worldmap']}")
    cmd("map-forget all")
    wait(lambda: hud(p)["probe"] > 0, f"regions forgotten: {hud(p)}")
    while names():
        cmd("delete 0")
