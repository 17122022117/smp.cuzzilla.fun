"""One name per car, ours, everywhere (owner 2026-12-29). The private pack has names of its own; here the invented test geometry's
"Test vandal" stands for them. Items made before that day carry such a name: they are put right wherever somebody meets them, a name a
player gave on an anvil stays, nothing is doubled or lost, and a chest shop takes the old item and the new one as the same.
"""
import json
import re
import subprocess
import time
from pathlib import Path

import pytest

from .test_cars import A, GROUND, X, Z, _hover, cars, wait   # noqa: F401
from .test_cars_plot import WX, WZ, _chest_slot

ROOT = Path(__file__).resolve().parents[3]
LAUNCH = {c["id"]: c["name"] for c in json.loads((ROOT / "client" / "cars.json").read_text())["launch"]}
HOTBAR0 = 9 + 27


def said(qol, who=A):
    """Everything written on what the player holds, by slot."""
    return {int(s): it["components"] for s, it in qol.con.inv(who)["slots"].items()}


def old_things(qol, model="vandal"):
    """The car item, the player-named one, the shulker box and the letter as they were before that day, in hotbar 0-3."""
    qol.con.test("state", "garage-old", "off")
    r = qol.con.test("state", "garage-old", A, model)
    have = said(qol)
    assert len(have) == 4 and sum(r["was"] in c for c in have.values()) == 3, have
    return r


def right(qol, r, have, model="vandal"):
    """The four things, each once: the pack's name nowhere, ours on three, the player's own name untouched."""
    assert len(have) == 4, have
    assert not [c for c in have.values() if r["was"] in c], f"the pack's name is still there: {have}"
    assert sum(LAUNCH[model] in c for c in have.values()) == 3, have
    named = [c for c in have.values() if "my baby" in c]
    assert len(named) == 1 and LAUNCH[model] not in named[0], named
    assert sum("sports car" in c for c in have.values()) == 2, "the kind is on the item and on the one in the box, not on the player's own"


@pytest.fixture
def old(qol, cars):
    yield old_things(qol)
    qol.con.test("state", "garage-old", "on")


def test_a_shop_takes_the_old_item_and_the_new_one_as_the_same(qol, old):
    assert old["shop"] is True


def test_they_are_put_right_when_they_move_into_an_inventory(qol, old):
    p = qol.player(A)
    qol.con.run(f"setblock {X} {GROUND} {Z} chest")
    p.aim(X - 3, GROUND, Z, at=(X, GROUND, Z))
    p.open_screen(p.use)
    for i in range(4):
        p.move(p.container_slot_xy(3, 27 + 27 + i), p.container_slot_xy(3, i))
    time.sleep(0.4)
    p.close_screen()
    chest = {int(i): s["components"] for i, s in qol.con.container(X, GROUND, Z)["slots"].items()}
    assert len(chest) == 4 and sum(old["was"] in c for c in chest.values()) == 3, f"laid in as they were: {chest}"
    qol.con.test("state", "garage-old", "on")
    p.open_screen(p.use)                                          # looking into the chest is enough
    time.sleep(0.4)
    for i in range(4):
        p.move(p.container_slot_xy(3, i), p.container_slot_xy(3, 27 + 27 + i))
    time.sleep(0.4)
    p.close_screen()
    right(qol, old, said(qol))


def test_the_vault(qol, old):
    qol.con.clock(60)
    qol.con.test("reset", "vaults")
    p = qol.player(A)
    p.open_screen(lambda: p.chat("/vault"))
    for i in range(4):
        p.move(p.container_slot_xy(1, HOTBAR0 + i), p.container_slot_xy(1, i))
    time.sleep(0.4)
    p.close_screen()
    assert said(qol) == {}
    qol.con.test("state", "garage-old", "on")
    p.open_screen(lambda: p.chat("/vault"))
    for i in range(4):
        p.move(p.container_slot_xy(1, i), p.container_slot_xy(1, HOTBAR0 + i))
    time.sleep(0.4)
    p.close_screen()
    right(qol, old, said(qol))
    assert [s for s in qol.con.test("state", "vault", A)["slots"] if s] == [], "nothing doubled"


def test_what_is_carried_is_put_right_at_login(qol, old):
    qol.con.test("state", "garage-old", "on")
    qol.forget(A)
    time.sleep(1.5)
    qol.player(A)
    wait(lambda: not [c for c in said(qol).values() if old["was"] in c], "put right at login", 15)
    right(qol, old, said(qol))


def test_the_item_and_the_panel_say_our_names(qol, cars):
    """A newly built car, and the look-at panel in the real client."""
    p = qol.player(A)
    qol.con.test("state", "garage-build", A, "diplomat")
    item = next(iter(said(qol).values()))
    assert "Diplomat" in item and "sedan" in item and "Test " not in item, item
    qol.con.run(f"clear {A}")
    qol.con.test("state", "garage-spawn", A, "diplomat", X, GROUND, Z)
    p.aim(X - 4, GROUND, Z, at=(X, GROUND, Z), dy=0.8)
    look = wait(lambda: (h := json.loads(p.g.js("() => window.__smpHud || null") or "{}").get("lookat") or {}).get("title") and h, "the panel names the car", 20)
    p.screenshot("car-names-panel")
    assert look["title"] == "Diplomat" and "sedan" in json.dumps(look), look


def test_the_workshop_lists_our_names(qol, cars):
    """Every car of the workshop's Cars tab by our name, with its kind; the pack's names nowhere on the screen."""
    p = qol.player(A)
    qol.con.test("state", "car-workshop-item", A)
    p.key("1")
    p.aim(WX - 4, GROUND, WZ, at=(WX - 2, GROUND - 1, WZ), dy=1.0)
    p.use()
    time.sleep(1.0)
    p.close_any_screen()
    p.aim(WX - 4, GROUND, WZ, at=(WX - 2, GROUND, WZ))
    p.open_screen(p.use)
    p.click(_chest_slot(p, 1))                                    # the Cars tab
    p.page.wait_for_timeout(600)
    slots = qol.con.test("view", A)["slots"]
    said_there = {s["name"]: s["lore"] for s in slots.values()}
    assert not [n for n in LAUNCH.values() if n not in said_there], said_there
    assert "sedan" in " ".join(said_there["Diplomat"]) and "Test " not in json.dumps(slots), slots
    _hover(p, _chest_slot(p, next(int(i) for i, s in slots.items() if s["name"] == "Diplomat")))
    p.screenshot("car-names-workshop")
    p.close_any_screen()


def test_the_packs_real_names_are_in_no_tracked_file():
    """The names come out of the private geometry, never out of the repo."""
    f = ROOT / "smp" / "private" / "cars-geometry.json"
    if not f.is_file():
        pytest.skip("no private geometry here")
    kinds = set(re.findall(r'", "([a-z -]+)"}', (ROOT / "cars/physics/src/main/java/fun/cuzzilla/smp/cars/physics/CarNames.java").read_text()))
    assert "sedan" in kinds
    names = [c["display"] for i, c in json.loads(f.read_text())["cars"].items()               # (one is only the word for its kind)
             if c.get("display") and c["display"] != LAUNCH.get(i) and c["display"].lower() not in kinds]
    assert names, "the private geometry has names of its own"
    files = subprocess.run(["git", "ls-files", "-co", "--exclude-standard"], cwd=ROOT, capture_output=True, text=True, check=True).stdout.split()
    bad = set()
    for t in files:
        q = ROOT / t
        if q.is_file() and q.stat().st_size < 4_000_000 and b"\0" not in (b := q.read_bytes())[:8192]:
            text = b.decode("utf-8", "replace").lower()
            bad |= {t for n in names if n.lower() in text}
    assert not bad, f"a real car name in {sorted(bad)}"
