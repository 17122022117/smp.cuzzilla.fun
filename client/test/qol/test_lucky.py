"""Lucky blocks (owner 2026-12-21, docs/LUCKY-PLAN.md): a crafted gamble, "addictive but not necessarily worth it, like
CS2 cases" (smp-polish LuckyBlocks + core/LuckyTable).

Real crafting clicks and real breaking in the browser client. Every outcome is forced through the test hook
(`state lucky-next`) and then opened by hand, so the whole path runs: the break, the opening (spin, ticks, near miss),
the reveal (tier, tier sound), the outcome itself, the log, the tally, and the announcement for jackpots and odd
results (chat + the bot's /event). Then the protections: only a hand break opens it, nothing moves or dupes it, the
cooldown, trap mobs that only hunt the opener and leave, the side servers that never have it, and the discovery hints
(each once, at its moment). The openers here have the reel (the strip, test_reel*.py), so an opening takes 6.5 s. Pictures for the owner go to the stack's shots/ dir (and to SMP_SEND_DIR when set).
"""
import os
import re
import shutil
import time

import pytest

from qol_fixtures import GROUND, WORLD

X, Z = 4200, 600                 # its own chunks, far from every other QoL scene
RECIPE = ["gold_block", "diamond", "gold_block",
          "ender_pearl", "dropper", "amethyst_block",
          "gold_block", "diamond", "gold_block"]
TIER_OF = {"metals": "common", "food": "common", "gadget": "common", "loader": "jackpot", "sheep": "common", "confetti": "common", "dead-bush": "common",
           "pearls": "uncommon", "discs": "uncommon", "guns": "uncommon", "cars": "uncommon", "books": "rare", "diamonds": "rare",
           "tool": "epic", "netherite": "jackpot", "totem": "jackpot",
           **{t: "trap" for t in ("coal", "zombies", "blind", "launch", "creeper", "lava", "cage", "pit", "tnt")}}
# the forced results: every outcome, guns and cars in each of their three shapes
FORCED = [o for o in TIER_OF if o not in ("guns", "cars", "gadget")] + [
    "guns:parts", "guns:ammo", "guns:grenades", "cars:part", "cars:wheels", "cars:service",
    "gadget:glider", "gadget:radio", "gadget:elevators"]
ANNOUNCED = {"netherite", "totem", "loader", "sheep", "confetti", "dead-bush"}
SOUNDS = {"trap": "entity.elder_guardian.curse", "common": "entity.item.pickup", "uncommon": "block.note_block.chime",
          "rare": "entity.player.levelup", "epic": "ui.toast.challenge_complete", "jackpot": "item.totem.use"}
NEAR_MISS = {"trap": "rare", "common": "uncommon", "uncommon": "rare", "rare": "epic", "epic": "epic", "jackpot": "epic"}
REVEAL_PICTURES = {"metals", "pearls", "diamonds", "tool", "netherite", "lava"}      # one per tier
SEND = os.environ.get("SMP_SEND_DIR")


def picture(p, name):
    shot = p.screenshot(f"lucky-{name}")
    if SEND:
        os.makedirs(SEND, exist_ok=True)
        shutil.copy(shot, os.path.join(SEND, f"lucky-{name}.png"))
    return shot


@pytest.fixture
def opener(qol):
    p = qol.player("smptester")
    qol.con.test("reset", "lucky")
    qol.scene.clear_inv(p.name)
    qol.con.run(f"effect clear {p.name}")
    p.close_any_screen()
    yield p
    qol.con.run("kill @e[type=minecraft:tnt]")
    qol.con.run("tick sprint stop")
    qol.con.test("state", "respawn", p.name)
    qol.con.run(f"gamemode survival {p.name}")
    qol.con.run(f"effect clear {p.name}")
    p.close_any_screen()
    qol.con.test("reset", "lucky")


def lucky(qol):
    return qol.con.test("state", "lucky")


def around(qol, x, y, z, r=6, who=""):
    return qol.con.test("state", "lucky-around", f"{x} {y} {z} {r} {who}".strip())


def count(qol, x1, y1, z1, x2, y2, z2, match):
    return qol.con.test("count", WORLD, x1, y1, z1, x2, y2, z2, match)["total"]


def site(qol, i, platform=0):
    """A clean spot of its own for scene i; the player stands 2 west of the lucky block. platform: blocks of stone to
    stand on (the pit needs depth)."""
    bx, bz = X + 32 * i, Z
    qol.scene.clear_area(bx, bz, r=8, h=24 + platform)
    y = GROUND
    if platform:
        qol.scene.fill(bx - 6, GROUND, bz - 4, bx + 2, GROUND + platform - 1, bz + 4, "stone")
        y = GROUND + platform
    qol.con.test("state", "lucky-place", f"{bx} {y} {bz}")
    return bx, y, bz


def open_it(qol, p, bx, y, bz, pick=None, mid_spin=None, at_reveal=None):
    """Break the block by hand (shears: wool goes in a blink). Returns this opening's SMPLUCKY logs once it ran."""
    if pick:
        qol.con.test("state", "lucky-next", pick)
    qol.con.run(f"item replace entity {p.name} hotbar.0 with shears")
    p.aim(bx - 2, y, bz, at=(bx, y, bz), dy=0.5)
    mark = qol.con.mark
    p.mine_until_gone((bx, y, bz))
    if mid_spin:
        p.page.wait_for_timeout(700)
        picture(p, mid_spin)
    deadline = time.time() + 15
    while time.time() < deadline:
        logs = qol.con.logs("SMPLUCKY", mark)
        if at_reveal and any(l["event"] == "reveal" for l in logs):
            picture(p, at_reveal)
            at_reveal = None
        if any(l["event"] == "opened" for l in logs):
            return logs
        time.sleep(0.05)
    raise AssertionError(f"never opened: {qol.con.logs('SMPLUCKY', mark)}")


def opened(logs):
    return next(l for l in logs if l["event"] == "opened")


def hints(qol, mark, key, who):
    return [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == key and m["to"] == who]


# ------------------------------------------------------------------ crafting, look, discovery

def test_the_recipe_crafts_a_tagged_lucky_block(qol, opener):
    p = opener
    assert lucky(qol)["recipe"], "the recipe is registered on the season server"
    table = (X, GROUND, Z + 6)
    qol.scene.clear_area(X, Z + 6, r=4)
    qol.scene.set(*table, "crafting_table")
    for cell, item in enumerate(RECIPE):
        qol.con.run(f"item replace entity {p.name} inventory.{cell} with {item}")
    p.aim(X, GROUND, Z + 4, at=table, dy=0.6)
    p.open_screen(p.use, name="CraftingScreen")

    def cursor():
        return (qol.con.inv(p.name).get("cursor") or {}).get("type")
    for cell in range(9):
        r, c = divmod(cell, 3)
        p.click_until(p.screen_xy(8 + (cell % 9) * 18, 84), lambda: cursor() == RECIPE[cell])
        p.click_until(p.screen_xy(30 + c * 18, 17 + r * 18), lambda: cursor() is None)
    p.page.wait_for_timeout(400)
    picture(p, "crafting")
    p.click_until(p.screen_xy(124, 35), lambda: cursor() == "yellow_wool")      # the result
    p.click_until(p.screen_xy(8, 142), lambda: cursor() is None)               # -> hotbar 0
    p.close_screen()
    inv = qol.con.inv(p.name)["slots"]
    held = [v for v in inv.values() if v["type"] == "yellow_wool"]
    comps = str(held[0].get("components")) if held else ""
    assert len(held) == 1 and "lucky-block" in comps and "lucky_block" in comps, inv
    assert "a gamble" in comps, "the lore says what it is in one line"
    assert not any(v["type"] in set(RECIPE) for v in inv.values()), f"ingredients left over: {inv}"


def test_each_hint_comes_once_at_its_moment(qol, opener):
    """Owner 2026-12-21 ("my friends are pretty stupid"): the next step spelled out, never repeated."""
    p, alt = opener, qol.player("smpalt")
    for who in (p.name, alt.name):
        qol.con.test("hints", who)
    start = qol.con.mark
    bx, y, bz = site(qol, 46)
    # 1. at a crafting table with gold blocks: the recipe in words (twice: shown once)
    table = (bx - 4, y, bz + 3)
    qol.scene.set(*table, "crafting_table")
    qol.con.run(f"item replace entity {p.name} inventory.0 with gold_block 4")
    mark = qol.con.mark
    for _ in range(2):
        p.aim(bx - 4, y, bz + 1, at=table, dy=0.6)
        p.open_screen(p.use, name="CraftingScreen")
        p.close_screen()
        time.sleep(0.5)
    rec = hints(qol, mark, "hint-lucky-recipe", p.name)
    assert len(rec) == 1 and "in the corners" in rec[0]["plain"] and rec[0]["channel"] == "CHAT" and "recipe book" in rec[0]["plain"], rec
    # 2. near someone's placed one: what it is (the bystander; within 6 blocks, in sight)
    mark = qol.con.mark
    qol.scene.tp(alt.name, bx - 4, y, bz, facing=(bx, y, bz))
    # up to 10 s: the two players 4 blocks apart also get the /trade hint (hints were reset), and a second action-bar
    # hint waits its turn behind it (3 s); it landed 5.0 s after the tp and a flat 5 s wait missed it (2026-12-22)
    deadline = time.time() + 10
    while time.time() < deadline and not hints(qol, mark, "hint-lucky-seen", alt.name):
        time.sleep(0.25)
    time.sleep(1.5)                                       # and it doesn't come twice
    seen = hints(qol, mark, "hint-lucky-seen", alt.name)
    assert len(seen) == 1 and "/help lucky" in seen[0]["plain"], seen
    # 3. placing your own: how to open it; 4. after the first opening: where every outcome and the odds are
    qol.scene.tp(alt.name, bx + 40, y, bz)
    mark = qol.con.mark
    qol.scene.clear_inv(p.name)
    qol.con.test("state", "lucky-item", p.name)
    time.sleep(0.3)
    p.aim(bx - 2, y, bz + 3, at=(bx, y - 1, bz + 3), dy=0.9)
    p.use()
    deadline = time.time() + 5        # an action-bar hint waits its turn (3 s) when another one is still up
    while time.time() < deadline and not hints(qol, mark, "hint-lucky-block", p.name):
        time.sleep(0.2)
    assert len(hints(qol, mark, "hint-lucky-block", p.name)) == 1, \
        f"block there: {qol.con.block(bx, y, bz + 3)}; to them since: {[m['key'] for m in qol.con.logs('SMPMSG', mark) if m['to'] == p.name]}"
    open_it(qol, p, bx, y, bz, "coal")
    # 4 s after the opening, up to 3 s later when another hint is up (the shops one at half an hour of playtime, which the
    # mailbox tests give this player: 2026-12-27)
    deadline = time.time() + 10
    while time.time() < deadline and not hints(qol, mark, "hint-lucky-after", p.name):
        time.sleep(0.25)
    after = hints(qol, mark, "hint-lucky-after", p.name)
    assert len(after) == 1 and "/help lucky" in after[0]["plain"], \
        f"{after}; to them since: {[(m['key'], m['channel']) for m in qol.con.logs('SMPMSG', mark) if m['to'] == p.name]}"
    qol.con.clock(11)
    open_it(qol, p, bx, y, bz + 3, "coal")
    time.sleep(4.5)
    for key in ("hint-lucky-recipe", "hint-lucky-block", "hint-lucky-after", "hint-lucky-seen"):
        assert len(hints(qol, start, key, p.name)) <= 1, f"{key} repeated"
    assert len(hints(qol, mark, "hint-lucky-after", p.name)) == 1, "the after-hint came again"


def test_a_placed_block_wears_its_look_and_breaks_into_nothing_but_the_outcome(qol, opener):
    p = opener
    bx, bz = X - 40, Z
    qol.scene.clear_area(bx, bz, r=6)
    qol.con.test("state", "lucky-item", p.name)
    time.sleep(0.3)
    p.aim(bx - 2, GROUND, bz, at=(bx, GROUND - 1, bz), dy=0.9)
    mark = qol.con.mark
    p.use()
    time.sleep(0.6)
    assert [l["event"] for l in qol.con.logs("SMPLUCKY", mark)] == ["placed"]
    st = lucky(qol)["blocks"]
    assert len(st) == 1 and st[0]["look"] and st[0]["block"] == "yellow_wool", st
    p.aim(bx - 3, GROUND, bz - 2, at=(bx, GROUND, bz), dy=0.5)
    p.page.wait_for_timeout(800)
    picture(p, "block")
    # silk touch and all: it never drops itself, only the outcome comes out
    qol.con.test("state", "lucky-next", "coal")
    qol.con.run(f"item replace entity {p.name} hotbar.0 with diamond_pickaxe[enchantments={{silk_touch:1}}]")
    p.aim(bx - 2, GROUND, bz, at=(bx, GROUND, bz), dy=0.5)
    mark = qol.con.mark
    p.mine_until_gone((bx, GROUND, bz))
    deadline = time.time() + 15
    while not any(l["event"] == "opened" for l in qol.con.logs("SMPLUCKY", mark)):
        assert time.time() < deadline, "never opened"
        time.sleep(0.1)
    time.sleep(1)
    left = around(qol, bx, GROUND, bz, r=4, who=p.name)
    coal = left["items"].get("coal", 0) + left["inv"].get("coal", 0)
    assert "yellow_wool" not in left["items"] and "yellow_wool" not in left["inv"] and coal == 2, left
    assert not lucky(qol)["blocks"]
    assert around(qol, bx, GROUND, bz, r=2)["entities"].get("item_display", 0) == 0, "the look stayed behind"


# ------------------------------------------------------------------ every outcome, with its opening and reveal

@pytest.mark.parametrize("pick", FORCED)
def test_every_outcome_opens_reveals_and_does_what_it_says(qol, opener, pick):
    p = opener
    alt = qol.player("smpalt")
    oid = pick.split(":")[0]
    sub = pick.split(":")[1] if ":" in pick else None
    bx, y, bz = site(qol, FORCED.index(pick), platform=12 if oid == "pit" else 0)
    if oid == "pit":
        qol.scene.set(bx - 1, y - 6, bz, "chest")                    # a block entity in the shaft: never dug
    qol.scene.tp(alt.name, bx + 6, y, bz + 6)                         # a bystander
    events, msgmark = len(qol.stack.bot_events), qol.con.mark
    tier = TIER_OF[oid]
    shot = oid in REVEAL_PICTURES
    logs = open_it(qol, p, bx, y, bz, pick, mid_spin=f"spin-{tier}" if shot else None,
                   at_reveal=f"reveal-{tier}" if shot else None)
    o = opened(logs)
    assert o["outcome"] == oid and o["tier"] == tier and o["player"] == p.name, o

    # the opening: a spin that slows down, the near miss, then the real tier; ticks, then the bell
    spin = [l for l in logs if l["event"] == "spin"]
    assert len(spin) >= 8, spin
    gaps = [b["tick"] - a["tick"] for a, b in zip(spin, spin[1:-1])]
    assert gaps[-1] > gaps[0], f"the ticks never slowed down: {gaps}"
    assert spin[-1]["tier"] == tier and spin[-1]["sound"].endswith("bell"), spin[-1]
    assert all(s["sound"].endswith("hat") for s in spin[:-1])
    assert spin[-2]["tier"] == NEAR_MISS[tier], f"near miss for {tier}: {spin[-2]}"
    assert all(s["tier"] != "jackpot" for s in spin[:-1]), "gold only ever shows when it is gold"
    assert 120 <= spin[-1]["tick"] <= 130, f"as long as the opener's strip: {spin[-1]}"
    rv = next(l for l in logs if l["event"] == "reveal")
    assert rv["tier"] == tier and rv["title"] == tier.upper() and rv["sound"] == SOUNDS[tier], rv
    assert (rv["heard"] >= 2) if tier == "jackpot" else rv["heard"] == 0, rv

    # what it did
    time.sleep(0.6)
    got = around(qol, bx, y, bz, r=6, who=p.name)
    ents = got["entities"]
    items = dict(got["items"])                                        # on the ground + what the opener picked up
    for k, v in got["inv"].items():
        if k != "shears":
            items[k] = items.get(k, 0) + v
    mobs = lucky(qol)["mobs"]
    if oid == "metals":
        assert 32 <= items.get("iron_ingot", 0) <= 48 and 24 <= items.get("gold_ingot", 0) <= 40, items
    elif oid == "food":
        assert items.get("golden_carrot") == 48 and 24 <= items.get("experience_bottle", 0) <= 32, items
    elif oid == "diamonds":
        assert 10 <= items.get("diamond", 0) <= 16, items
    elif oid == "books":
        assert items.get("enchanted_book") == 3, items
    elif oid == "pearls":
        assert 6 <= items.get("ender_pearl", 0) <= 10 and 4 <= items.get("golden_apple", 0) <= 6, items
    elif oid == "discs":
        assert sum(v for k, v in items.items() if k.startswith("music_disc_")) == 2, items
        assert sum(v for k, v in items.items() if k.endswith("_armor_trim_smithing_template")) == 2, items
    elif oid == "tool":
        tools = [k for k in items if k.startswith("diamond_")]
        assert len(tools) == 1 and items.get("diamond") == 3, items
    elif sub == "parts":
        assert "parts" in o["detail"] and "stock" in o["detail"] and sum(items.values()) >= 3, (o, items)
    elif sub == "ammo":
        assert sum(items.values()) == 64, items
    elif sub == "grenades":
        assert sum(items.values()) == 3, items
    elif sub == "part":
        assert re.fullmatch(r"(chassis|engine|body)_t[123]", o["detail"]) and items == {"iron_nugget": 1}, (o, items)
    elif oid == "gadget":
        assert items == {"glider": {"paper": 1}, "radio": {"paper": 1}, "elevators": {"smooth_stone": 2}}[sub], (o, items)
    elif oid == "loader":
        assert items == {"lodestone": 1}, items
    elif sub == "wheels":
        assert o["detail"] == "4 wheel, 2 seat" and items == {"iron_nugget": 6}, (o, items)
    elif sub == "service":
        assert o["detail"] == "2 tyre, 2 repair_kit" and items == {"iron_nugget": 4}, (o, items)
    elif oid == "sheep":
        assert ents.get("sheep") == 16, ents
    elif oid == "confetti":
        assert not items, items
    elif oid == "dead-bush":
        c = qol.con.container(bx, y, bz)["slots"]
        assert qol.con.block(bx, y, bz)["type"] == "chest" and list(c) == ["13"] and c["13"]["type"] == "dead_bush", c
    elif oid == "coal":
        assert items == {"coal": 2}, items
    elif oid == "zombies":
        zs = [m for m in mobs if m["type"] == "zombie"]
        assert len(zs) == 3 and all(m["target"] == p.name and m["armour"] == "leather_chestplate" for m in zs), mobs
    elif oid == "creeper":
        assert len(mobs) == 1 and mobs[0]["type"] == "creeper" and mobs[0]["powered"] and mobs[0]["target"] == p.name, mobs
        qol.con.run("kill @e[type=minecraft:creeper]")
    elif oid == "blind":
        assert "blindness:0" in got["effects"] and "slowness:1" in got["effects"], got
    elif oid == "launch":
        deadline, sf = time.time() + 6, []
        while not sf and time.time() < deadline:
            sf = [l for l in qol.con.logs("SMPLUCKY", msgmark) if l["event"] == "slow-falling"]
            time.sleep(0.2)
        assert sf and 9 <= sf[-1]["peak"] <= 14, sf
    elif oid in ("lava", "cage"):
        pl = qol.con.player(p.name)
        fx, fz = int(pl["x"] // 1), int(pl["z"] // 1)
        if oid == "lava":
            assert count(qol, fx - 2, y - 1, fz - 2, fx + 2, y - 1, fz + 2, "lava") == 15, "a sunk ring, one gap"
            time.sleep(3)                                              # lava flows every 30 ticks: it must stay put
            assert count(qol, fx - 3, y - 2, fz - 3, fx + 3, y + 1, fz + 3, "lava") == 15, "the lava spread"
            assert qol.con.block(fx, y - 1, fz)["type"] == "grass_block", "the player's own floor stays"
            p.aim(fx, y, fz, at=(fx + 2, y - 1, fz + 2), dy=0.2)
            p.page.wait_for_timeout(600)
            picture(p, "trap-lava")
            qol.scene.fill(fx - 2, y - 1, fz - 2, fx + 2, y - 1, fz + 2, "grass_block")
        else:
            assert count(qol, fx - 1, y, fz - 1, fx + 1, y + 2, fz + 1, "iron_bars") == 25
            p.page.wait_for_timeout(500)
            picture(p, "trap-cage")
    elif oid == "pit":
        fx, fz = bx - 2, bz
        assert count(qol, fx - 1, y - 9, fz - 1, fx + 1, y - 1, fz + 1, "air") == 9 * 9 - 1, "one chest stays"
        assert qol.con.block(bx - 1, y - 6, bz)["type"] == "chest", "a block entity was dug out"
        assert count(qol, fx - 1, y - 10, fz - 1, fx + 1, y - 10, fz + 1, "water") == 9
        time.sleep(2)
        pl = qol.con.player(p.name)
        assert pl["y"] < y - 5 and not pl["dead"], pl
    elif oid == "tnt":
        assert ents.get("tnt") == 1, ents
        qol.con.run("kill @e[type=minecraft:tnt]")
    elif oid == "netherite":
        assert items.get("netherite_ingot") == 3, items
    elif oid == "totem":
        assert items.get("totem_of_undying") == 1 and items.get("golden_apple") == 2, items

    # announced: jackpots + the odd ones, to everyone online and to Discord; nothing else
    ann = [m for m in qol.con.logs("SMPMSG", msgmark) if m["key"].startswith("lucky-announce")]
    lucky_events = [e for e in qol.stack.bot_events[events:] if e.get("type") == "lucky"]
    if oid in ANNOUNCED:
        assert lucky_events == [{"type": "lucky", "player": p.name, "outcome": oid}], lucky_events
        assert {p.name, alt.name} <= {m["to"] for m in ann}, ann
        key = "lucky-announce-jackpot" if tier == "jackpot" else "lucky-announce-odd"
        assert all(m["key"] == key and p.name in m["plain"] for m in ann), ann
    else:
        assert not lucky_events and not ann, (lucky_events, ann)
    tal = lucky(qol)["tally"][p.name]
    assert tal == {"opened": 1, "best": oid}, tal
    for _ in range(2):                                   # twice: the sheep, then the wool they drop (it went into the next scene's count)
        qol.con.run(f"kill @e[type=!player,x={bx - 8},y={y - 12},z={bz - 8},dx=16,dy=40,dz=16]")


# ------------------------------------------------------------------ rules + protections

def test_one_every_ten_seconds_per_player(qol, opener):
    p = opener
    a = site(qol, 40)
    b = (a[0], a[1], a[2] + 3)
    qol.con.test("state", "lucky-place", f"{b[0]} {b[1]} {b[2]}")
    open_it(qol, p, *a, "coal")
    qol.con.test("state", "lucky-next", "coal")
    mark = qol.con.mark
    p.aim(b[0] - 2, b[1], b[2], at=b, dy=0.5)
    p.attack_hold(1200)
    time.sleep(0.4)
    assert qol.con.block(*b)["type"] == "yellow_wool", "a second one opened inside the cooldown"
    waits = [l for l in qol.con.logs("SMPLUCKY", mark) if l["event"] == "wait"]
    assert waits and 0 < waits[-1]["ms"] <= 10_000, waits
    assert any(m["key"] == "lucky-block-wait" for m in qol.con.logs("SMPMSG", mark))
    qol.con.clock(11)
    logs = open_it(qol, p, *b)
    assert opened(logs)["outcome"] == "coal"
    assert lucky(qol)["tally"][p.name]["opened"] == 2


def test_trap_mobs_hunt_only_the_opener_drop_nothing_and_leave(qol, opener):
    p = opener
    alt = qol.player("smpalt")
    bx, y, bz = site(qol, 41)
    qol.scene.tp(alt.name, bx - 3, y, bz + 2)                         # right next to the opener
    qol.con.run(f"effect give {p.name} resistance 120 4 true")
    had = qol.con.player(alt.name)["health"]                          # whatever the tests before left the bystander with
    # mob-seconds shortened instead of `tick sprint`: sprinting the server while zombies knock the opener about got
    # them kicked ("floating too long": the client can't keep up with a sprinting server), every run
    with qol.override({"lucky-blocks.mob-seconds": 9}):
        open_it(qol, p, bx, y, bz, "zombies")
        time.sleep(3)
        mobs = lucky(qol)["mobs"]
        assert len(mobs) == 3 and all(m["target"] == p.name for m in mobs), mobs
        qol.con.run(f"kill @e[type=minecraft:zombie,limit=1,sort=nearest,x={bx},y={y},z={bz}]")
        time.sleep(0.6)
        items = around(qol, bx, y, bz, r=10)["items"]
        assert not any(k.startswith("leather_") or k == "rotten_flesh" for k in items), items
        assert qol.con.player(alt.name)["health"] >= had, f"a trap mob hurt the bystander (had {had})"
        assert lucky(qol)["mobs"], "they left before their time"
        deadline = time.time() + 20                                    # past mob-seconds
        while lucky(qol)["mobs"] and time.time() < deadline:
            time.sleep(0.5)
    assert not lucky(qol)["mobs"]
    assert around(qol, bx, y, bz, r=16)["entities"].get("zombie", 0) == 0


def test_the_charged_creeper_breaks_nothing(qol, opener):
    p = opener
    bx, y, bz = site(qol, 42)
    qol.con.run(f"effect give {p.name} resistance 60 4 true")
    open_it(qol, p, bx, y, bz, "creeper")
    deadline = time.time() + 12
    while lucky(qol)["mobs"] and time.time() < deadline:               # it walks up and goes off
        time.sleep(0.3)
    time.sleep(0.5)
    assert not lucky(qol)["mobs"], "the creeper never went off"
    assert count(qol, bx - 8, y - 1, bz - 8, bx + 8, y - 1, bz + 8, "*air") == 0, "the creeper broke the ground"


def test_explosions_pistons_and_fire_cant_take_it(qol, opener):
    bx, y, bz = site(qol, 43)
    qol.con.run(f"summon tnt {bx + 1} {y + 1} {bz} {{fuse:0}}")
    time.sleep(1.5)
    assert qol.con.block(bx, y, bz)["type"] == "yellow_wool", "TNT took it"
    qol.scene.fill(bx + 1, y, bz - 2, bx + 4, y + 3, bz + 2, "air")
    qol.scene.fill(bx + 1, y - 1, bz - 2, bx + 4, y - 1, bz + 2, "grass_block")
    qol.scene.set(bx + 1, y, bz, "piston[facing=west]")
    qol.scene.set(bx + 2, y, bz, "redstone_block")
    time.sleep(0.6)
    assert qol.con.block(bx, y, bz)["type"] == "yellow_wool" and qol.con.block(bx - 1, y, bz)["type"] != "yellow_wool"
    qol.scene.set(bx + 2, y, bz, "air")
    qol.scene.set(bx + 1, y, bz, "air")
    qol.scene.set(bx, y + 1, bz, "fire")
    qol.con.run("tick sprint 400")
    time.sleep(3)
    qol.con.run("tick sprint stop")
    assert qol.con.block(bx, y, bz)["type"] == "yellow_wool", "fire burned it"
    st = lucky(qol)["blocks"]
    assert len(st) == 1 and st[0]["look"], st


def test_the_crafter_never_turns_it_into_carpet(qol, opener):
    cx, cy, cz = X - 80, GROUND, Z
    qol.scene.clear_area(cx, cz, r=4)
    mark = qol.con.mark

    def run_crafter(item):
        qol.con.run(f"setblock {cx} {cy} {cz} crafter[orientation=up_north]")
        for i in (0, 1):
            qol.con.run(f"item replace block {cx} {cy} {cz} container.{i} with {item}")
        qol.con.run(f"kill @e[type=item,x={cx},y={cy},z={cz},distance=..4]")
        qol.con.run(f"setblock {cx + 1} {cy} {cz} redstone_block")
        time.sleep(1.5)
        qol.con.run(f"setblock {cx + 1} {cy} {cz} air")
        return around(qol, cx, cy + 1, cz, r=3)["items"]

    assert run_crafter("yellow_wool").get("yellow_carpet", 0) >= 1, "control: plain wool makes carpet"
    tagged = 'yellow_wool[custom_data={PublicBukkitValues:{"smppolish:lucky-block":1b}}]'
    assert "yellow_carpet" not in run_crafter(tagged), "two lucky blocks became carpet"
    assert [l for l in qol.con.logs("SMPSPECIAL", mark) if l["event"] == "crafter-blocked"]
    qol.con.run(f"setblock {cx} {cy} {cz} air")


def test_ops_read_the_honest_odds_and_every_tally(qol, opener):
    p = opener
    bx, y, bz = site(qol, 44)
    open_it(qol, p, bx, y, bz, "netherite")
    mark = qol.con.mark
    qol.con.run("smppolish lucky", expect=r"odds by tier")
    time.sleep(0.5)
    text = "\n".join(qol.con.proc.lines[mark:])
    assert "trap 45%" in text and "common 31%" in text and "jackpot 3%" in text, text
    assert "netherite 1%" in text and "tnt 5%" in text and "cars 4%" in text, text
    assert f"{p.name}: 1 opened · best jackpot netherite" in text, text


def test_the_side_servers_have_no_lucky_blocks(qol):
    cons = [c for c in (getattr(qol.stack, "kitpvp", None), getattr(qol.stack, "museum", None)) if c is not None]
    if not cons:
        pytest.skip("no side servers in this run")
    for con in cons:
        st = con.test("state", "lucky")
        assert st["recipe"] is False and st["blocks"] == [], st


def test_lucky_blocks_and_tallies_survive_a_restart(qol, opener):
    p = opener
    bx, y, bz = site(qol, 45)
    qol.con.test("state", "lucky-place", f"{bx} {y} {bz + 3}")
    open_it(qol, p, bx, y, bz, "diamonds")
    qol.restart_server()
    st = lucky(qol)
    assert len(st["blocks"]) == 1 and st["blocks"][0]["look"], st
    assert st["tally"][p.name] == {"opened": 1, "best": "diamonds"}, st["tally"]
