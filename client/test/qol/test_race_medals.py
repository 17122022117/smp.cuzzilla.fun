"""Time-trial medals (race.medals, race.medal-times; core/race/Medals.java). Off: no word of them in the sidebar, the menus, the cards, the chat,
the hints or /help. On: a lap driven while they were off has its medal. Their times are changed on the running server with somebody in the car:
the sidebar, the menu, the cards and the next lap go by the new ones, nobody is thrown out, no record moves and nobody loses a medal.
The server is started again for each, so this file has a session of its own.

    SMP_STACK=<stack> SMP_GPU=1 .venv/bin/python -m pytest -q -s qol/test_race_medals.py
"""
import json
import re

import pytest
import stack as stack_mod
import yaml

from qol_fixtures import RACE_PLAYERS, VIEW, cap_frames

from .test_drift import join
from .test_race import D, TRACK, Pursuit, act, bot, bot_off, events, game, mark, path, run_of, seated, shot, wait_for

PAGES = ("racing", "rules", "modes", "driving")
CAR, OTHER = "diplomat", "diplomat_estate"
WORDS = re.compile(r"medal|bronze|silver|\bgold\b", re.I)


SHARED = stack_mod.STACK / "race-shared.yml"
FILE = stack_mod.STACK / "race" / "plugins" / "SmpPolish" / "race-records.json"


@pytest.fixture(scope="module")
def drive(qol):
    """drive(settings) -> (console, driver) on a racing server started with these settings; the best laps stay."""
    if getattr(qol.stack, "race", None) is not None:
        pytest.skip("this stack's racing server already runs with other settings")
    qol.park_all()
    SHARED.unlink(missing_ok=True)
    open_ctx = []

    def stop():
        while open_ctx:
            open_ctx.pop().close()
        if getattr(qol.stack, "race", None) is not None:
            qol.stack.procs["race"].stop("stop")

    def start(settings):
        stop()
        qol.stack.race_config(settings)
        con = qol.stack.start_race()
        wait_for(lambda: game(con)["built"], "every track built", 900)
        ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
        open_ctx.append(ctx)
        return con, join(qol, con, ctx, D, RACE_PLAYERS[0][0])
    start.stop = stop
    yield start
    stop()


def trial(con, car):
    bot_off(con, D)
    act(con, D, "lobby")
    bot(con, D, "on")
    act(con, D, "trial", TRACK, car)
    seated(con, D)
    return " | ".join(wait_for(lambda: (lambda s: s if len(s) >= 3 else None)(run_of(con, D)["sidebar"]), "the sidebar", 10))


def lobby_menu(con):
    """What the race menu says, tips too (the first button: this track and car again)."""
    bot_off(con, D)
    act(con, D, "lobby")
    since = mark(con)
    act(con, D, "menu")
    return wait_for(lambda: events(con, since, "screen", D), "the race menu", 15)[-1]["text"]


def help_page(con, page):
    """The page as the server writes it (asked for by the console: the same lines a player gets)."""
    since = mark(con)
    con.run(f"help {page}")
    wait_for(lambda: [l for l in con.logs("SMPHELP", since) if l["key"] == "help-back"], f"/help {page}", 10)
    return " | ".join(l["plain"] for l in con.logs("SMPHELP", since))


def a_lap(con, since):
    """One valid lap from where the car stands, then it stands again."""
    drv = Pursuit(con, D, path(con, run_of(con, D)["copy"])["points"], v=12.0)
    drv.until(lambda r: events(con, since, "lap", D), "a lap", 240)
    # a brake held past standstill is reverse gear: the last bit with the handbrake, then nothing pressed (test_race_restart)
    drv.stop()
    wait_for(lambda: run_of(con, D)["speed"] < 2, "braking", 8)
    bot(con, D, "drive", 0, 0, 0, 1)
    wait_for(lambda: run_of(con, D)["speed"] < 0.3, "standing", 5)
    bot(con, D, "drive", 0, 0, 0)
    lap = events(con, since, "lap", D)[0]
    assert lap["valid"] and lap["pb"], lap
    return lap["time"]


def shown(seconds):
    ms = round(seconds * 1000)
    return f"{ms // 60000}:{ms % 60000 // 1000:02d}.{ms % 1000:03d}" if ms >= 60000 else f"{ms // 1000}.{ms % 1000:03d}"


def change(con, times):
    """New times in the smp's private file, and the console's reload: what the operator does on the live server. Returns its log lines."""
    SHARED.write_text(yaml.safe_dump({"race": {"medal-times": {TRACK: times}}}))
    n = len(con.proc.lines)
    con.run("smppolish reload", "reloaded")
    return wait_for(lambda: (lambda l: l if any("medal times for" in x for x in l) else None)(list(con.proc.lines[n:])), "the times read", 10)


def side(con):
    return " | ".join(run_of(con, D)["sidebar"])


def laps():
    d = json.loads(FILE.read_text())
    return {k: d[k] for k in ("best", "boards", "layouts", "archive")}


def test_off_then_on_then_other_times_on_the_running_server(drive):
    con, d = drive({"medals": False, "menus": {"cards": False}})
    first = mark(con)
    before = trial(con, CAR)
    time = a_lap(con, first)
    after = " | ".join(wait_for(lambda: run_of(con, D)["sidebar"], "the sidebar after the lap", 15))
    shot(d, "medals-off")
    said = {"sidebar": before, "after the lap": after, "menu": lobby_menu(con), "help": " | ".join(help_page(con, p) for p in PAGES),
            "chat and hints": " | ".join(l.get("plain", "") for l in con.logs("SMPMSG", first))}
    for where, text in said.items():
        print("OFF", where, ":", text)
        assert text or where == "chat and hints", f"nothing read from the {where}"
        assert not WORDS.search(text), f"medals are off, the {where} says: {text}"
    assert all(not t["medalTimes"] for t in game(con)["tracks"].values())

    # on: the lap from before the restart has its medal
    con, d = drive({"medals": True, "medal-times": {TRACK: {CAR: [30, 31, round(time + 1, 1)], OTHER: []}}})
    text = trial(con, CAR)
    shot(d, "medals-on")
    print("ON sidebar:", text)
    assert "gold 30.000" in text and "silver 31.000" in text, text
    assert re.search(r"bronze[^|]*✔", text) and text.count("✔") == 1, f"the lap of {time} driven while they were off: {text}"
    menu = lobby_menu(con)
    print("ON menu:", menu)
    assert "bronze medal" in menu and "silver at 31.000" in menu, menu
    assert "medals per track and car" in " | ".join(help_page(con, p) for p in PAGES)
    text = trial(con, OTHER)
    shot(d, "medals-none-yet")
    assert "no medal times for this car yet" in text and not re.search("gold|silver|bronze", text), text
    assert "no medal times for this car yet" in lobby_menu(con)

    # stricter, with the driver in the car: the new times at once, the medal stays, no record moves, nobody is thrown out
    trial(con, CAR)
    d.page.keyboard.press("Escape")            # the race menu from before is still open
    was, copy, since = laps(), run_of(con, D)["copy"], mark(con)
    change(con, {CAR: [32, 33, 34], OTHER: [30, 31, 110]})
    text = wait_for(lambda: (lambda s: s if "bronze 34.000" in s else None)(side(con)), "the new times in the sidebar", 5)
    shot(d, "medals-stricter")
    print("STRICTER:", text)
    assert "gold 32.000" in text and "silver 33.000" in text and re.search(r"bronze[^|]*✔", text) and text.count("✔") == 1, text
    assert run_of(con, D)["copy"] == copy and run_of(con, D)["track"] == TRACK, "still in the same car"
    assert laps() == was, "no lap time, no layout and no archive changed"
    menu = lobby_menu(con)
    assert "bronze medal" in menu and "silver at 33.000" in menu, menu

    # a car that has got its times just now: the next lap wins by them, and the chat says so
    trial(con, OTHER)
    since = mark(con)
    other = a_lap(con, since)
    won = wait_for(lambda: [m["plain"] for m in con.logs("SMPMSG", since) if m["to"] == D and m["key"] == "race-medal"], "the medal in the chat", 5)
    print("WON:", won)
    assert len(won) == 1 and "bronze" in won[0].lower() and shown(other) in won[0], won

    # a slip of the comma is not used and is said in the log; the private file's times stay in force
    said = "\n".join(change(con, {CAR: [3200, 3300, 3400]}))
    assert f"race.medal-times.{TRACK}.{CAR} [3200, 3300, 3400] is not used" in said, said
    assert game(con)["tracks"][TRACK]["medalTimes"][CAR] == [30, 31, round(time + 1, 1)]

    # easier: the lap driven already has the better medal without another lap
    was = laps()
    change(con, {CAR: [round(time + 1, 1), 100, 110]})
    text = trial(con, CAR)
    print("EASIER:", text)
    assert text.count("✔") == 3 and laps() == was, text

    # stricter again, and a new start: still gold, on the picture cards too
    change(con, {CAR: [32, 33, 34]})
    con, d = drive({"menus": {"cards": True}})
    assert trial(con, CAR).count("✔") == 3
    bot_off(con, D)
    act(con, D, "lobby")
    since = mark(con)
    act(con, D, "menu")
    notes = wait_for(lambda: events(con, since, "cards", D), "the server's cards", 10)[-1]["notes"]
    d.g.page.wait_for_timeout(1500)
    d.page.mouse.click(1160, 240)              # Foundry's card: its cars, with their times and medals
    d.g.page.wait_for_timeout(1000)
    shot(d, "medals-card")
    print("CARDS:", notes)
    assert f"{shown(time)} · gold" in notes and f"{shown(other)} · bronze" in notes, notes
    assert laps() == was
