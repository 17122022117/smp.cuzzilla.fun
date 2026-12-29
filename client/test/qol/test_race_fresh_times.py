"""The first start of the racing server after its cars were changed: every lap time starts over. The old ones are in the archive, whole; no menu,
card, sidebar or stats page shows one; the race counts stay; the medals won with the old times stay; and who had a time is told once why it's gone.

    SMP_STACK=<stack> SMP_GPU=1 .venv/bin/python -m pytest -q -s qol/test_race_fresh_times.py
    SMP_OLD_RECORDS=<race-records.json>: a real file instead of the made-up one (it is only read; keep it out of the repo, it has players in it)
"""
import json
import os
import re
from pathlib import Path

import stack as stack_mod

from .test_race import D, TRACK, act, bot_off, events, game, mark, run_of, wait_for
from .test_race_medals import drive, lobby_menu, shown, trial                                               # noqa: F401 (drive: a fixture)

HINT = "hint-race-fresh-times"
FILE = stack_mod.STACK / "race" / "plugins" / "SmpPolish" / "race-records.json"


def best(uuid, name, lap):
    return {"uuid": uuid, "name": name, "lap": lap, "splits": [lap / 3, lap * 2 / 3, lap], "at": 1, "trace": "AAAA"}


def old_file():
    """As the racing server wrote it before (no "boards"); one board has no key: older still."""
    if os.environ.get("SMP_OLD_RECORDS"):
        return json.loads(Path(os.environ["SMP_OLD_RECORDS"]).read_text())
    a, b = "00000000-0000-0000-0000-00000000000a", "00000000-0000-0000-0000-00000000000b"
    return {"format": 1,
            "best": {TRACK: {"diplomat": {a: best(a, "olda", 42.555), b: best(b, "oldb", 72.222)}, "highwayman": {b: best(b, "oldb", 83.333)}},
                     "ridgeway": {"vandal": {a: best(a, "olda", 94.444)}}},
            "tally": {a: {"name": "olda", "races": 5, "wins": 2, "podiums": 4, "km": 1.5}, b: {"name": "oldb", "races": 3, "wins": 1, "podiums": 3, "km": 0.5}},
            "layouts": {TRACK: {"diplomat": "7307ddcc90eea804:11111111:b1"}, "ridgeway": {"vandal": "0123456789abcdef:22222222:b1"}},
            "archive": [{"track": TRACK, "car": "diplomat", "layout": "0123456789abcdef:00000000:b1", "archivedAt": 7, "board": {a: best(a, "olda", 75.555)}}]}


def boards(d):
    """{(board, track, car): {uuid: best}} of what counts now."""
    kinds = {"trial": d.get("best", {}), **d.get("boards", {})}
    return {(k, t, c): b for k, tr in kinds.items() for t, cars in tr.items() for c, b in cars.items() if b}


# the bot laps gold (1.00), silver (1.05) and bronze (1.12) were measured by then, for the tracks (hash) of then
BEFORE = {"7307ddcc90eea804": {"cagouille": 59.78, "diplomat": 40.98, "diplomat_estate": 43.31, "highwayman": 42.34},
          "db70e34d4bc6c074": {"cagouille": 60.26, "diplomat": 44.35, "diplomat_estate": 46.06, "highwayman": 44.32, "thunderclap": 39.9, "vandal": 40.02},
          "85070f688eb359da": {"quad": 87.38, "crocodile": 84.33, "prospector": 72.76}}


def medals(d):
    """{(track, car, uuid): medal} a file from before had on show: worked out from its boards."""
    out = {}
    for (_, t, c), board in boards(d).items():
        lap = BEFORE.get(d["layouts"].get(t, {}).get(c, "").split(":")[0], {}).get(c)
        for u, b in board.items() if lap else ():
            m = next((m for m, x in (("GOLD", 1.0), ("SILVER", 1.05), ("BRONZE", 1.12)) if b["lap"] <= round(lap * x, 3)), None)
            if m:
                out[t, c, u] = m
    return out


def same(new, old):
    """Every old field as it was (the new file may say more: "manual")."""
    return new.keys() == old.keys() and all(all(new[u].get(k) == v for k, v in b.items()) for u, b in old.items())


def told(con, since):
    return [m for m in con.logs("SMPMSG", since) if m["to"] == D and m["key"] == HINT]


def test_the_first_start_with_other_cars(drive):                                                             # noqa: F811
    on = {"medals": True, "menus": {"cards": False}}
    con, d = drive(on)
    log = "\n".join(con.proc.lines)
    me = re.search(rf"UUID of player {D} is ([0-9a-f-]{{36}})", log).group(1)

    # the old file, with its first driver being D, in place while the server is down
    was = json.loads(json.dumps(old_file()).replace(next(u for b in boards(old_file()).values() for u in b), me))
    assert any(me in b for b in boards(was).values())
    d.page.context.close()
    drive.stop()
    FILE.write_text(json.dumps(was))
    con, d = drive(on)
    first = 0

    now = json.loads(FILE.read_text())
    assert boards(now) == {}, "every board on every track and car is empty"
    new = now["archive"][len(was.get("archive", [])):]
    for a, b in zip(now["archive"], was.get("archive", [])):
        assert (a["track"], a["car"], a["layout"], a["archivedAt"]) == (b["track"], b["car"], b["layout"], b["archivedAt"]) and same(a["board"], b["board"])
    old = boards(was)
    assert {("trial", a["track"], a["car"]) for a in new} == set(old) and len(new) == len(old)
    for a in new:
        assert same(a["board"], old["trial", a["track"], a["car"]]), (a["track"], a["car"])
        assert a["layout"] == was["layouts"].get(a["track"], {}).get(a["car"], ""), a["layout"]
    assert now["tally"] == was["tally"], "races, wins, podiums and km stay"
    won = medals(was)
    assert {(t, c, u): m for t, cars in now["medals"].items() for c, b in cars.items() for u, m in b.items()} == won, "the medals of before, and no others"
    if not os.environ.get("SMP_OLD_RECORDS"):
        assert won == {(TRACK, "diplomat", me): "SILVER"}
    print(f"MEDALS kept: {sorted(won.values())}")
    print(f"RESET: {len(old)} boards with {sum(map(len, old.values()))} times archived, {len(was.get('archive', []))} older ones kept, "
          f"{len(now['tally'])} drivers' race counts as before")

    # nowhere an old time: every car they had one in, the menus (dialogs), the stats page's numbers
    times = {shown(b["lap"]) for f in (was, now) for b in [x for bd in boards(f).values() for x in bd.values()] + [x for a in f.get("archive", []) for x in a["board"].values()]}
    seen = [lobby_menu(con)]
    for _, track, car in old:
        bot_off(con, D)
        act(con, D, "lobby")
        act(con, D, "trial", track, car)
        seen.append(" | ".join(wait_for(lambda: (lambda r: r["sidebar"] if r and r["track"] == track and len(r["sidebar"]) >= 3 else None)(run_of(con, D)), "the sidebar", 40)))
        print("SIDEBAR", track, car, seen[-1])
        mine = won.get((track, car, me))
        assert seen[-1].count("✔") == {None: 0, "BRONZE": 1, "SILVER": 2, "GOLD": 3}[mine], (mine, seen[-1])
        seen.append(lobby_menu(con))
        assert ((mine or "no").lower() + " medal" in seen[-1]) == bool(mine), (mine, seen[-1])
    stats = json.loads(con.test("state", "stats-export", "now")["json"])
    assert stats["tracks"] == [], "the stats page has no lap board"
    assert sum(p["races"] for p in stats["players"]) == sum(t["races"] for t in was["tally"].values())
    seen += [json.dumps(events(con, first)), json.dumps(game(con))]
    assert not [t for t in times for s in seen if t in s], "an old time is still shown"

    # told once, at the race menu
    wait_for(lambda: told(con, first), "the line about it", 12)
    lobby_menu(con)
    d.page.wait_for_timeout(5000)
    assert len(told(con, first)) == 1, told(con, first)
    print("TOLD", told(con, first)[0]["plain"])

    # another start: nothing happens again, and the same on the picture cards
    d.page.context.close()
    con, d = drive({"menus": {"cards": True}})
    assert json.loads(FILE.read_text())["archive"] == now["archive"]
    act(con, D, "lobby")
    since = mark(con)
    act(con, D, "menu")
    c = wait_for(lambda: events(con, since, "cards", D), "the server's cards", 10)[-1]
    drawn = json.dumps(c) + str(d.g.js("() => window.__smpCar"))
    assert not [t for t in times if t in drawn], "an old time on a card"
    assert sorted(c["notes"]) == sorted(m.lower() + " medal" for (_, _, u), m in won.items() if u == me), c["notes"]
    assert not told(con, 0), "said once is enough"
