"""The tab list on the racing server: the same as everywhere (test_tab_everywhere), with racing's own numbers. The footer has the track you are
on and your best there, a name its wins or, on a drift map, its best run. Beside it: the sidebar, a hidden admin, commands nobody sees.

The records are written by hand between two starts, under the keys the first start gave the boards.
"""
import hashlib
import json
import time
import uuid

import stack as stack_mod
from qol_fixtures import RACE_PLAYERS
from race_rival import Rival

from .test_hidden_commands import VANILLA, check, run_hidden
from .test_race import D, R, SHOTS, act, bot_off, run_of, wait_for
from .test_race_medals import drive                                                                          # noqa: F401 (a fixture)
from .test_tab_everywhere import shared_look, tab

FOLDER = stack_mod.STACK / "race" / "plugins" / "SmpPolish"
THIRD = RACE_PLAYERS[2][1]


def offline(name):
    return str(uuid.UUID(bytes=hashlib.md5(f"OfflinePlayer:{name}".encode()).digest(), version=3))


def records():
    f = FOLDER / "race-records.json"
    d = json.loads(f.read_text())
    lap = {"uuid": offline(D), "name": D, "lap": 62.346, "splits": [20.0, 40.0, 62.346], "at": 1, "manual": False}
    d["best"].setdefault("foundry", {})["diplomat"] = {offline(D): lap}
    d["tally"] = {offline(n): {"name": n, "races": r, "wins": w, "podiums": p, "km": 9.5} for n, r, w, p in ((D, 12, 3, 7), (R, 9, 1, 4), (THIRD, 2, 0, 1))}
    f.write_text(json.dumps(d))
    f = FOLDER / "drift-records.json"
    d = json.loads(f.read_text())
    boards = d["boards"]["dockyard"]
    car = sorted(boards)[0]
    boards[car]["best"] = {offline(D): {"uuid": offline(D), "name": D, "car": car, "points": 12340.4, "at": 1}}
    f.write_text(json.dumps(d))


def picture(d, name):
    SHOTS.mkdir(parents=True, exist_ok=True)
    d.page.keyboard.down("Tab")
    try:
        d.page.wait_for_timeout(900)
        d.page.screenshot(path=str(SHOTS / f"{name}.png"))
    finally:
        d.page.keyboard.up("Tab")


def footer(con, want, what):
    deadline = time.time() + 12
    while want not in (t := tab(con, D))["footer"]:
        assert time.time() < deadline, f"{what}: {want!r}, now {t['footer']!r}"
        time.sleep(0.3)
    return t


def test_the_racing_server_has_the_tab_list(qol, drive):                                                     # noqa: F811
    con, d = drive({"menus": {"cards": False}})
    drive.stop()
    records()
    con, d = drive({"menus": {"cards": False}})
    rivals = [Rival(con, qol.stack.procs["velocity"], qol.stack.ports["velocity"], n) for n in (R, THIRD)]
    try:
        t = footer(con, "racing  ·  12 races  ·  3 wins  ·  7 podiums", "the lobby")
        shared_look(t)
        assert "3 online" in t["footer"], t["footer"]
        assert "BELOW_NAME" not in t["slots"], f"nothing over a car's roof: {t['slots']}"
        want = {D: "🏆 3", R: "🏆 1", THIRD: "🏆 0"}
        assert {n: t["list"][n].split(n)[-1].strip() for n in want} == want, t["list"]
        teams = [t["tags"][n]["team"] for n in sorted(want)]
        assert teams == sorted(teams) and len(set(teams)) == 3, f"by name, as everywhere: {t['tags']}"
        d.grab()
        picture(d, "tab-race-lobby")

        bot_off(con, D)
        act(con, D, "trial", "foundry")
        t = footer(con, "racing  ·  Foundry Loop  ·  your best lap 1:02.346  ·", "a time trial")
        assert t["list"][D].endswith("🏆 3"), t["list"]
        wait_for(lambda: len(run_of(con, D)["sidebar"]) >= 3, "the sidebar is there as before", 10)
        time.sleep(3)
        picture(d, "tab-race-trial")
        act(con, D, "lobby")

        act(con, D, "trial", "dockyard")
        t = footer(con, "your best run 12,340  ·", "a drift map")
        assert t["list"][D].endswith("drift 12,340") and t["list"][R].endswith("🏆 1"), t["list"]
        time.sleep(3)
        picture(d, "tab-race-drift")
        act(con, D, "lobby")

        rivals[0].join("foundry")
        act(con, D, "open", "foundry")
        footer(con, "racing  ·  Foundry Loop  ·  your best race lap none yet  ·", "a race")
        d.page.wait_for_timeout(3000)
        picture(d, "tab-race-race")
        act(con, D, "lobby")
        footer(con, "racing  ·  12 races", "the lobby again")

        lines, log = run_hidden(d, con, D)
        check(lines, log, D, con)
        tree = set(con.test("tree", D)["commands"])
        assert tree <= VANILLA | {"race", "spawn", "lobby"}, sorted(tree - VANILLA)

        con.test("state", "turret-admin", R, "each")                  # an admin hides: gone from the list, and TAB doesn't bring them back
        wait_for(lambda: R not in tab(con, D)["list"], "gone from the others' list", 5)
        for _ in range(8):
            time.sleep(0.5)
            assert R not in tab(con, D)["list"], tab(con, D)["list"]
        con.test("state", "turret-admin", R, "off")
        wait_for(lambda: R in tab(con, D)["list"], "shown again", 10)
        # (its number: only the picture tells. TAB writes it into the server's own packet after the tap has seen that one)
        d.page.wait_for_timeout(1500)
        picture(d, "tab-race-shown-again")
    finally:
        for r in rivals:
            r.client.close()
