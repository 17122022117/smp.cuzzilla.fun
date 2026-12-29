"""The road is free while driving (owner 12-27, option D): the minimap and the sidebar go when the car moves and come back
once it has stood for 1.75 s; the boss bar has the lap, the clock and the best meanwhile. Real keys, our client."""
import json
import math
import re
import time

import pytest

from conftest import Game
from qol.test_race import (RACE_PLAYERS, Driver, act, bot, bot_off, built, driving_real, events, game, mark, race, rival, run_of, seated, shot,  # noqa: F401
                           wait_for)
from qol.test_race_view import newcomer  # noqa: F401

UID, WHO = RACE_PLAYERS[0]
STAND = 1.75


def hud(d):
    """The client's own account of its HUD. After a page load the page is in the world a moment before the client has
    written it, so this waits; a client that never writes it fails here after 20 s."""
    return wait_for(lambda: json.loads(d.g.js("() => window.__smpHud || 'null'")), "the client draws its HUD", 20)


def stand(race, who):
    """Brake to a stop and let go of the pedal (held on, it reverses)."""
    bot(race, who, "drive", 0, 0, 1)
    wait_for(lambda: run_of(race, who)["speed"] < 0.7, f"{who} brakes", 15)
    bot(race, who, "drive", 0, 0, 0)


def both(race, d):
    """(the sidebar's rows, is the minimap drawn) as the driver sees them now."""
    return len(run_of(race, WHO)["sidebar"]), hud(d)["minimap"]["shown"]


def shown(race, d, what, timeout=4, rows=3):
    wait_for(lambda: both(race, d)[0] >= rows and both(race, d)[1], what, timeout)


def gone(race, d, what, timeout=4):
    wait_for(lambda: both(race, d) == (0, False), what, timeout)


def test_the_road_is_free_while_driving_and_the_map_is_back_when_standing(race, newcomer):
    d, keys = newcomer, newcomer.page.keyboard
    watch_action_bar(d)
    act(race, WHO, "trial", "foundry")
    driving_real(race, WHO)
    d.grab()
    shown(race, d, "standing at the start: the times and the map", 8)
    shot(d, "hud-standing")
    clear_of_each_other(d)
    action_bar_clear_of_chat(d, "desktop 1280x720")
    items = [race.run(f"data get entity {WHO} Inventory[{i}].id", r'"minecraft:(\w+)"').group(1) for i in range(2)]
    assert len(set(items)) == 2, f"the restart item and the menu look different: {items}"
    keys.down("w")
    wait_for(lambda: run_of(race, WHO)["speed"] > 2, "driving off", 10)
    gone(race, d, "both gone as the car drives off", 1.5)
    time.sleep(1)
    bar = run_of(race, WHO)["bar"]
    assert re.fullmatch(r"lap 1 · 0:\d\d\.\d · best \S+", bar), f"the bar has it all, and no hole without a delta: {bar!r}"
    shot(d, "hud-driving-first-person")
    keys.press("F5")
    time.sleep(1)
    shot(d, "hud-driving-chase")
    assert both(race, d) == (0, False), "the chase camera too"
    keys.press("F5")
    keys.press("F5")
    keys.up("w")
    keys.press("j")                                               # the big map still opens at the wheel
    wait_for(lambda: hud(d)["mapscreen"].get("open", True), "the world map opens while driving", 5)
    keys.press("Escape")
    since = mark(race)
    keys.down("s")
    wait_for(lambda: run_of(race, WHO)["speed"] < 1, "braking", 15)
    stopped = time.time()
    keys.up("s")
    keys.down(" ")
    while time.time() < stopped + 1.0:
        assert both(race, d) == (0, False), f"a short stop changes nothing ({time.time() - stopped:.1f} s)"
        time.sleep(0.1)
    shown(race, d, "back after standing", 6)
    keys.up(" ")
    assert [e["clear"] for e in events(race, since, "drive-hud", WHO)] == [False], "back once, no flicker"
    shot(d, "hud-standing-again")
    keys.down("w")
    gone(race, d, "gone again at once", 5)
    keys.up("w")
    act(race, WHO, "lobby")
    wait_for(lambda: not run_of(race, WHO), "in the lobby", 20)
    wait_for(lambda: hud(d)["minimap"]["shown"], "on foot the minimap is back", 5)


def clear_of_each_other(d):
    """Map, its coordinates, the sidebar and the car's gauges, top to bottom, none on another."""
    top, bottom, map_bottom, gauges, _ = hud(d)["side"]
    assert map_bottom <= top + 1 and bottom <= gauges, f"map to {map_bottom}, sidebar {top}-{bottom}, gauges from {gauges}"


# every round button and pedal the page shows (the row at the top aside), in GUI px: name, left, top, right, bottom
BUTTONS = """gw => { const f = document.getElementById('game_frame').getBoundingClientRect(), k = gw / f.width;
    return [...document.querySelectorAll('#smp-touch.st-on > .st-b')].map(b => [b.getAttribute('aria-label'), b.getBoundingClientRect()])
        .filter(([n, r]) => r.width > 0).map(([n, r]) => [n, (r.left - f.left) * k, (r.top - f.top) * k, (r.right - f.left) * k, (r.bottom - f.top) * k]); }"""


def off_the_buttons(bar, buttons):
    """An action bar's rectangle and every button's: none touches another, and the text is still big enough to read."""
    x0, y0, x1, y1 = bar["box"]
    on = [b[0] for b in buttons if b[3] > x0 and b[1] < x1 and b[4] > y0 and b[2] < y1]
    assert not on, f"the action bar lies under {on}: {bar}"
    assert bar["scale"] >= 70 and x0 >= -1, f"small or cut off: {bar}"


def watch_action_bar(d):
    """From now on the page keeps every action bar the client draws, with where the chat's lines were at that moment."""
    d.g.js("""() => { const seen = window.__bars = {}; let last = null; clearInterval(window.__barsTimer);
        window.__barsTimer = setInterval(() => { const h = JSON.parse(window.__smpHud || '{}'), o = h.overlay;
            if (o && last !== null && o.tick !== last) seen[o.tick] = {...o, buttons: (""" + BUTTONS + """)(h.screen[0])}; last = o ? o.tick : -1; }, 25); }""")


def action_bar_clear_of_chat(d, name):
    bars = list(d.g.js("() => window.__bars").values())
    assert bars, "getting in shows an action bar"
    near = [b for b in bars if b["chat"][0] < d_height(d) and b["box"][0] < b["chat"][1]]
    print(f"ACTION BAR {name}: {len(bars)} pictures, {len(near)} with chat lines beside or under it, "
          f"{ {b['text']: (b['box'], b['chat']) for b in bars} }")
    assert near, "the welcome is in the chat meanwhile"
    for b in near:
        assert b["box"][3] <= b["chat"][0] or b["box"][1] >= d_height(d) - 40, f"on the chat's lines: {b}"
    for b in bars:
        off_the_buttons(b, b["buttons"])


def full_sidebar(d, paper, name, rows, ranked):
    """Vanilla's own scoreboard, full. Ranked: as the race server marks its rows (RaceHud.Row): 13 drivers, you at P9, and
    the two race lap bests. Returns the rows the client shows."""
    text = [f"{i + 1}. driver_{i + 1}" + (" (you)" if i == 8 else "") for i in range(rows - 2)] + ["your race lap", "race lap record"]
    ranks = [0 if i in (0, 8) else i + 1 for i in range(rows - 2)] + [100, 101]
    paper.send('scoreboard objectives add hudtest dummy "Foundry Loop"')
    for i in range(rows):
        if ranked:
            paper.send(f'team add hudtest{i} "row:{ranks[i]}"')
            paper.send(f"team join hudtest{i} hudrow{i}")
        paper.send(f"scoreboard players set hudrow{i} hudtest {rows - i}")
        paper.send(f'scoreboard players display name hudrow{i} hudtest "{text[i]}"')
        paper.send(f"scoreboard players display numberformat hudrow{i} hudtest blank")
    paper.send("scoreboard objectives setdisplay sidebar hudtest")
    d.page.wait_for_timeout(2500)
    shot(d, f"hud-side-{name}")
    sidebar_clear_of_buttons(d, f"{name} on foot")
    now = hud(d)
    side, scale = now["sideRows"], now["sideScale"]
    print(f"ROWS {name}: {len(side)} at {scale} %: {side}")
    paper.send("scoreboard objectives remove hudtest")
    if ranked:
        for i in range(rows):
            paper.send(f"team remove hudtest{i}")
    assert scale >= 70, "small enough"
    if len(side) == rows:
        assert side == text
    elif ranked:
        keep = sorted(sorted(range(rows), key=lambda i: ranks[i])[:len(side)])
        assert side == [text[i] for i in keep], "the bests go first, then the drivers from behind; the order stays"
        assert text[0] in side and text[8] in side, "the leader and you"
    else:
        assert side[:-1] == text[:len(side) - 1] and side[-1] == f"+{rows - len(side) + 1} more", side
    return side


LONG = "a hint as long as they get · it reaches far to both sides of the screen"


def everything_at_once(d, paper, name, phone):
    """On the smp: a long action bar over a chat full of news while items come in (the pickup feed ends above it); then the
    same one without chat, at vanilla's own place."""
    height = d_height(d)
    for i in range(5):
        paper.send(f'tellraw {WHO} "news number {i}"')
    for item in ("dirt", "oak_log", "torch"):
        paper.send(f'execute at {WHO} run summon item ~ ~ ~ {{Item:{{id:"minecraft:{item}",count:3}},PickupDelay:0}}')
    time.sleep(1)
    paper.send(f'title {WHO} actionbar "{LONG}"')
    now = wait_for(lambda: (h := hud(d))["overlay"] and h["overlay"]["text"] == LONG and h["feed"] and h, "action bar and feed", 5)
    time.sleep(0.3)
    now = hud(d)
    shot(d, f"hud-all-at-once-{name}")
    bar, chat, feed = now["overlay"]["box"], now["overlay"]["chat"], now["feed"]
    buttons = d.g.js(BUTTONS, now["screen"][0])
    assert len(buttons) >= 3 or not phone, f"the page's buttons are there: {buttons}"
    print(f"ALL AT ONCE {name}: action bar {bar} at {now['overlay']['scale']} %, chat from {chat[0]} to x {chat[1]}, feed {feed}")
    assert len(now["pickupFeed"]) == 3, now["pickupFeed"]
    assert chat[0] <= height - 40 - 5 * 9 and bar[3] <= chat[0], "above the chat"
    assert feed[3] <= bar[1] or feed[0] >= bar[2], "the feed is clear of the action bar"
    off_the_buttons(now["overlay"], buttons)
    paper.send(f"title {WHO} times 0 60 0")
    paper.send(f'title {WHO} subtitle "second line"')
    paper.send(f'title {WHO} title "P1"')
    paper.send(f'title {WHO} actionbar "{LONG}"')
    time.sleep(1)
    shot(d, f"hud-all-and-a-title-{name}")
    titled = hud(d)["overlay"]
    off_the_buttons(titled, buttons)
    box = titled["box"]
    assert box[3] <= height / 2 - 40 or box[1] >= height / 2 + 28, f"on the big title: {box}"
    paper.send(f"title {WHO} reset")
    time.sleep(12)                                                # the chat's lines have faded
    paper.send(f'title {WHO} actionbar "{LONG}"')
    wait_for(lambda: hud(d)["overlay"]["tick"] > now["overlay"]["tick"] + 100, "the action bar again", 5)
    alone = hud(d)["overlay"]
    print(f"ALONE {name}: action bar {alone['box']} at {alone['scale']} %")
    shot(d, f"hud-alone-{name}")
    off_the_buttons(alone, buttons)
    if phone and alone["box"][1] != height - 74:                   # no room between the buttons: right above them
        assert alone["scale"] >= 95 and min(b[2] for b in buttons) - 3 <= alone["box"][3] <= min(b[2] for b in buttons) + 1, alone
    else:
        assert alone["box"][1] == height - 74, f"nothing in the chat: vanilla's place: {alone}"


def d_height(d):
    return hud(d)["screen"][1]


def sidebar_clear_of_buttons(d, name):
    """The sidebar's rectangle and every button the page shows, both as drawn: none touches another."""
    gw, gh, _ = hud(d)["screen"]
    top, bottom, _, _, left = hud(d)["side"]
    boxes = d.g.js("""gw => { const c = document.getElementById('game_frame').getBoundingClientRect(), k = gw / c.width;
        return [...document.querySelectorAll('#smp-touch.st-on .st-b')].map(b => [b.getAttribute('aria-label'), b.getBoundingClientRect()])
            .filter(([n, r]) => r.width > 0).map(([n, r]) => [n, (r.left - c.left) * k, (r.top - c.top) * k, (r.right - c.left) * k, (r.bottom - c.top) * k]); }""", gw)
    print(f"SIDEBAR {name}: x from {left}, y {top}-{bottom}; the highest button beside it: "
          f"{min((b for b in boxes if b[3] > left), key=lambda b: b[2], default=None)}")
    assert len(boxes) >= 8, f"the page's buttons are there: {boxes}"
    on = [b[0] for b in boxes if b[3] > left and b[1] < gw and b[4] > top and b[2] < bottom]
    assert not on, f"the sidebar ({left}, {top}-{bottom}) lies under {on}"
    assert 0 <= top < bottom <= gh


def raid(qol, paper):
    """A real raid on WHO: a villager with a bed makes the village, bad omen there becomes a raid omen, 30 s later the raid."""
    paper.send(f"execute at {WHO} run setblock ~3 ~ ~3 red_bed[part=foot,facing=east]")
    paper.send(f"execute at {WHO} run setblock ~4 ~ ~3 red_bed[part=head,facing=east]")
    paper.send(f"execute at {WHO} run summon villager ~3 ~ ~4 {{Tags:[\"hudtest\"],Invulnerable:1b}}")
    time.sleep(8)                                                 # it claims the bed
    paper.send(f"effect give {WHO} bad_omen 60 0")

    def omen():
        has = f'execute if entity @a[name={WHO},nbt={{active_effects:[{{id:"minecraft:raid_omen"}}]}}]'
        return qol.con.run(has, r"Test (passed|failed)").group(1) == "passed"

    wait_for(omen, "the raid omen", 10)
    wait_for(lambda: not omen(), "the raid begins", 45)


def bars_free(d, name, bars, notch=0):
    """`bars` boss bars drawn now: under the page's buttons (and the notch), and clear of the big titles in the middle
    (the start's lights) and the crosshair. Returns the GUI's width."""
    shot(d, f"hud-bar-{name}")
    gw, gh, down = hud(d)["screen"]
    row = d.g.js("""() => { const e = document.querySelector('#smp-touch.st-on .st-top'), c = document.getElementById('game_frame').getBoundingClientRect();
        const r = e && e.getBoundingClientRect(); return r && r.height ? [(r.top - c.top) / c.width, (r.bottom - c.top) / c.width, c.width] : [0, 0, c.width]; }""")
    end = down + 12 + 19 * (bars - 1) + 5                          # vanilla: the first bar at 12 (its text above), 19 each, 5 high
    print(f"HUD {name}: GUI {gw}x{gh}, buttons to {row[1] * gw:.1f}, bars start {down} lower and end at {end}, lights from {gh / 2 - 40}")
    assert down == math.ceil(row[1] * gw - 1e-6), "the bars start right under the buttons"
    assert row[0] * row[2] >= notch, "the buttons are clear of the notch, so the bars are"
    assert end <= gh / 2 - 40, "the lights, the big titles and the crosshair stay free"
    return gw


@pytest.mark.parametrize("w,h,notch", [(844, 390, 0), (667, 375, 0), (390, 844, 47), (1280, 960, None)])
def test_the_bar_is_whole_and_free_on_phones_and_big_guis(qol, race, built, w, h, notch):
    """The boss bar's lines are at most 312 GUI px wide (ConfigTest), so 320 px of GUI hold every one; on a phone every boss
    bar (racing's, a wither's) starts under the page's row of buttons, which sits at the top middle too."""
    phone, name = notch is not None, f"{w}x{h}"
    qol.park_all()
    ctx = qol.browser.new_context(viewport={"width": w, "height": h}, is_mobile=phone, has_touch=phone,
                                  device_scale_factor=3 if phone else 1)
    ctx.add_cookies([qol.stack.cookie(UID)])
    paper = qol.stack.procs["paper"]
    try:
        g = Game(ctx.new_page(), qol.stack.base)
        if notch:
            ctx.new_cdp_session(g.page).send("Emulation.setSafeAreaInsetsOverride", {"insets": {"top": notch, "bottom": 34}})
        g.open()
        g.wait_until(lambda: g.in_world, f"{WHO} on the smp", 240000)
        g.js("() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]'); if (b) b.click(); }")
        d = Driver(g, WHO, race)
        if phone:                                                 # a real wither's bar and a raid's, both at once
            paper.send(f"execute at {WHO} run summon wither ~ ~12 ~ {{NoAI:1b,Silent:1b,Tags:[\"hudtest\"]}}")
            if w == 844:                                          # the real raid takes 40 s: on one phone
                raid(qol, paper)
            else:
                paper.send('bossbar add smptest:raid "Raid"')
                paper.send("bossbar set smptest:raid style notched_10")
                paper.send(f"bossbar set smptest:raid players {WHO}")
            g.page.wait_for_timeout(3000)
            bars_free(d, name + "-wither", 2, notch)
            paper.send("bossbar remove smptest:raid")
            paper.send("kill @e[tag=hudtest]")
            for rows, ranked in ((10, False), (15, False), (15, True)):
                side = full_sidebar(d, paper, f"{name}-{rows}-rows" + ("-ranked" if ranked else ""), rows, ranked)
                if w == 667 and rows == 15:
                    assert len(side) < 15, "too many for a small phone at a size one can read"
            if w == 667:                                          # 568x320 with the browser's own bar (44 px): now drivers go too
                g.page.set_viewport_size({"width": 568, "height": 276})
                g.page.wait_for_timeout(1500)
                for ranked in (False, True):
                    side = full_sidebar(d, paper, "568x276-15-rows" + ("-ranked" if ranked else ""), 15, ranked)
                    assert len(side) < 13, side
                g.page.set_viewport_size({"width": w, "height": h})
                g.page.wait_for_timeout(1500)
        everything_at_once(d, paper, name, phone)
        qol.stack.procs["velocity"].send(f"send {WHO} race")
        wait_for(lambda: WHO in race.test("state", "race")["players"], f"{WHO} on the racing server", 60)
        g.page.wait_for_timeout(2500)
        watch_action_bar(d)
        act(race, WHO, "trial", "foundry")
        driving_real(race, WHO)
        time.sleep(1)
        shot(d, f"hud-action-bar-{name}")
        time.sleep(2)
        action_bar_clear_of_chat(d, name)
        if phone:
            sidebar_clear_of_buttons(d, name + " at the start")
        assert bars_free(d, name, 1, notch or 0) >= 320, "every line fits"
        if not phone:
            clear_of_each_other(d)
        if phone:
            bot(race, WHO, "on")
            bot(race, WHO, "drive", 0.5, 0, 0)
            wait_for(lambda: not run_of(race, WHO)["sidebar"], "driving on a phone (it has no minimap)", 8)
            shot(d, f"hud-bar-{name}-driving")
            stand(race, WHO)
            wait_for(lambda: len(run_of(race, WHO)["sidebar"]) >= 3, "standing on a phone", 10)
            shot(d, f"hud-bar-{name}-standing")
            sidebar_clear_of_buttons(d, name + " standing")
            bot(race, WHO, "off")
    finally:
        paper.send("scoreboard objectives remove hudtest")
        paper.send("kill @e[tag=hudtest]")
        paper.send("kill @e[type=#minecraft:raiders]")
        if run_of(race, WHO):
            act(race, WHO, "lobby")
        ctx.close()
        wait_for(lambda: WHO not in race.test("state", "race")["players"], f"{WHO} gone", 60)


def test_nobody_is_left_without_their_map(qol, race, newcomer):
    """Out of the car, off the server and back mid-drive, and on the smp: the minimap and the sidebar are there again."""
    d, keys = newcomer, newcomer.page.keyboard
    act(race, WHO, "trial", "foundry")
    driving_real(race, WHO)
    d.grab()
    keys.down("w")
    gone(race, d, "driving", 15)
    qol.stack.procs["velocity"].send(f"send {WHO} smp")           # straight from the wheel to another server
    wait_for(lambda: WHO not in race.test("state", "race")["players"], "off the racing server", 60)
    keys.up("w")
    # (the HUD first: in_world comes from the page's console, which Playwright hands over only while the page is asked something)
    wait_for(lambda: hud(d)["minimap"]["shown"] and d.g.in_world, "on the smp the minimap is there", 60)
    shot(d, "hud-back-on-the-smp")
    qol.stack.procs["velocity"].send(f"send {WHO} race")
    wait_for(lambda: WHO in race.test("state", "race")["players"], "back on the racing server", 60)
    act(race, WHO, "trial", "foundry")
    driving_real(race, WHO)
    shown(race, d, "a new run starts with both", 15)
    d.grab()
    keys.down("w")
    gone(race, d, "driving again", 15)
    d.page.reload(wait_until="commit")                            # the connection goes at full speed
    wait_for(lambda: WHO not in race.test("state", "race")["players"], "gone from the racing server", 60)
    d.g.wait_until(lambda: d.g.in_world, "back in the game", 240000)
    wait_for(lambda: hud(d)["minimap"]["shown"], "after a lost connection: the minimap", 20)
    if WHO not in race.test("state", "race")["players"]:
        qol.stack.procs["velocity"].send(f"send {WHO} race")
        wait_for(lambda: WHO in race.test("state", "race")["players"], "back on the racing server", 60)
    act(race, WHO, "open", "foundry")                             # a race this time (alone in it: the warm-up)
    driving_real(race, WHO)
    shown(race, d, "a race starts with both", 15, rows=1)       # (alone in it: one driver to list)
    d.grab()
    keys.down("w")
    gone(race, d, "driving in a race", 15)
    keys.up("w")
    act(race, WHO, "lobby")                                       # out of a moving car
    wait_for(lambda: not run_of(race, WHO), "in the lobby", 20)
    wait_for(lambda: hud(d)["minimap"]["shown"], "on foot: the minimap", 5)


def test_on_its_roof_the_map_is_back(race, newcomer):
    d, keys = newcomer, newcomer.page.keyboard
    act(race, WHO, "trial", "foundry")
    driving_real(race, WHO)
    d.grab()
    keys.down("w")
    gone(race, d, "driving", 15)
    keys.up("w")
    act(race, WHO, "flip")
    shown(race, d, "lying on its roof", 12)
    shot(d, "hud-on-its-roof")


def test_a_lost_connection_in_a_race_with_others(qol, race, newcomer, rival):
    """One of two drivers loses the connection mid-race and comes back: the race goes on, and they have map and sidebar."""
    other = RACE_PLAYERS[1][1]
    d, keys = newcomer, newcomer.page.keyboard
    since = mark(race)
    bot_off(race, WHO)
    bot(race, other, "on")
    act(race, WHO, "open", "foundry")
    driving_real(race, WHO)
    act(race, other, "open", "foundry")
    seated(race, other)
    for who in (WHO, other):
        act(race, who, "ready")
    wait_for(lambda: events(race, since, "light"), "the start lights", 60)
    assert both(race, d)[0] >= 2 and both(race, d)[1], "under the lights: the standings and the map"
    shot(d, "hud-lights")
    wait_for(lambda: events(race, since, "go"), "lights out", 30)
    d.grab()
    keys.down("w")
    bot(race, other, "drive", 0.4, 0, 0)
    gone(race, d, "racing", 15)
    d.page.reload(wait_until="commit")
    wait_for(lambda: WHO not in race.test("state", "race")["players"], "gone from the racing server", 60)
    stand(race, other)
    assert run_of(race, other), "the other one's race goes on"
    d.g.wait_until(lambda: d.g.in_world, "back in the game", 240000)
    wait_for(lambda: hud(d)["minimap"]["shown"], "back in the game: the minimap", 20)
    if WHO not in race.test("state", "race")["players"]:
        qol.stack.procs["velocity"].send(f"send {WHO} race")
        wait_for(lambda: WHO in race.test("state", "race")["players"], "back on the racing server", 60)
    wait_for(lambda: hud(d)["minimap"]["shown"], "in the lobby: the minimap", 20)
    act(race, WHO, "trial", "foundry")
    driving_real(race, WHO)
    shown(race, d, "a new run: both", 15)
    act(race, other, "lobby")
    bot_off(race, other)
