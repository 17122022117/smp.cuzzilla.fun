"""The deathmatch respawn screen, the hard way (skeptic pass on "pick before spawning", owner 2026-12-21): what bored
friends do around a death. Real browsers on the fps server; each test failed before its fix in Deathmatch / Grenades.
"""
import time

from qol.test_fps import FLOOR, G, S, deploy, fps, me, players, state, wait_for  # noqa: F401  (fixtures)

FRAG, FLASH = "3", "4"                                      # hotbar keys: guns in 1 + 2, then one frag and one flash


def grenade(fps, mark, kind):
    return [l for l in fps.logs("SMPGRENADE", mark) if l["event"] == kind]


def on_the_map(fps, *names):
    wait_for(lambda: not state(fps)["resting"], "between rounds", 25)
    for n in names:
        if me(fps, n)["waiting"]:
            deploy(fps, n)
    for n in names:
        wait_for(lambda: not me(fps, n)["protected"], f"{n}'s spawn protection is over", 12)


def die_once(fps, name):
    deaths = me(fps, name)["deaths"]
    fps.run(f"kill {name}")
    wait_for(lambda: me(fps, name)["deaths"] == deaths + 1 and me(fps, name)["waiting"], f"{name} died and waits", 10)


def test_a_frag_still_kills_after_its_thrower_died(fps, players):
    """Throw a frag, get shot before it goes off: it's still your frag and your kill (it was a dud: the explosion showed
    but hurt nobody, because nothing a waiting player causes may hurt)."""
    g = players[G]
    on_the_map(fps, G, S)
    g.close_any_screen()
    fps.run(f"tp {S} -20.5 {FLOOR} -20.5")                  # out of the way until the frag lies still
    g.aim(6, FLOOR, -10, at=(10, FLOOR - 1, -10), stand_y=FLOOR, dy=1.0)
    g.key(FRAG)
    kills, deaths = me(fps, G)["kills"], me(fps, S)["deaths"]
    mark = fps.mark
    g.use()
    wait_for(lambda: grenade(fps, mark, "thrown"), "G threw the frag", 5)
    die_once(fps, G)                                        # ... and dies with it in the air
    fps.run(f"execute as {S} at @e[type=item,limit=1,sort=nearest] run tp @s ~ ~ ~")   # S stands right on it
    boom = wait_for(lambda: grenade(fps, mark, "frag"), "the frag goes off", 8)[0]
    assert boom["hit"] >= 1, boom
    death = wait_for(lambda: [l for l in fps.logs("SMPFPS", mark) if l["event"] == "death" and l["player"] == S],
                     "a frag right next to someone at full health kills, whoever threw it is alive or not", 5)[0]
    assert death["killer"] == G, death
    assert me(fps, G)["kills"] == kills + 1 and me(fps, S)["deaths"] == deaths + 1
    assert me(fps, G)["waiting"] and me(fps, G)["health"] == 20, "the thrower is still off the map, untouched"


def test_your_own_grenades_leave_you_alone_on_the_respawn_screen(fps, players):
    """A flashbang (or frag) at your own feet, then you die: it goes off next to your camera while you pick a gun. It must
    not white out the menu or shove you (it did: the thrower was never checked for being off the map)."""
    g = players[G]
    for key, kind in ((FLASH, "flash"), (FRAG, "frag")):
        on_the_map(fps, G, S)
        g.close_any_screen()
        fps.run(f"tp {S} -25.5 {FLOOR} 25.5")               # S far away, behind the building
        g.aim(20, FLOOR, -20, at=(21, FLOOR - 1, -20), stand_y=FLOOR, dy=1.0)   # at their own feet
        g.key(key)
        mark = fps.mark
        g.use()
        wait_for(lambda: grenade(fps, mark, "thrown"), f"G threw the {kind}", 5)
        die_once(fps, G)
        went = wait_for(lambda: grenade(fps, mark, kind), f"the {kind} goes off", 8)[0]
        assert went["hit"] == 0, f"a {kind} reached its own thrower on the respawn screen: {went}"
        g.page.wait_for_timeout(300)
        g.screenshot(f"fps-hard-own-{kind}-waiting")
        assert me(fps, G)["waiting"]


def test_one_death_counts_once_however_fast_the_next_hit_comes(fps, players, qol):
    """The server respawns a dead player onto the respawn screen. For one tick in between they stood at the spot they
    died: alive, visible and not yet waiting, so whoever kept firing got a second kill (and a third ...)."""
    on_the_map(fps, G, S)
    deaths = me(fps, S)["deaths"]
    mark = fps.mark
    proc = qol.stack.procs["fps"]
    for _ in range(150):                                    # a hit in every tick for 1.5 s, like someone holding the trigger
        proc.send(f"kill {S}")
        time.sleep(0.01)
    wait_for(lambda: me(fps, S)["waiting"], "S waits on the respawn screen", 10)
    time.sleep(1.0)
    died = [l for l in fps.logs("SMPFPS", mark) if l["event"] == "death" and l["player"] == S]
    assert len(died) == 1 and me(fps, S)["deaths"] == deaths + 1, f"one death, counted once: {len(died)} deaths logged"


DEPLOY_SLOT = 50                                            # the green row: slots 48-53 of the 6-row menu


def test_deploy_with_a_controller(fps, players):
    """Dead with a pad in hand: the cursor shows on the loadout menu, the stick reaches the green row, A deploys."""
    from qol.test_gamepad import A, STUB, Pad
    g = players[G]
    on_the_map(fps, G)
    g.close_any_screen()
    g.g.js(STUB)
    pad = Pad(g)
    pad.neutral()
    try:
        pad.axes(lx=0.6)                                    # the pad is what they play with: a push on the stick
        g.page.wait_for_timeout(400)
        pad.neutral()
        die_once(fps, G)
        wait_for(lambda: fps.player(G)["open"] != "CRAFTING", "the loadout menu is open", 8)
        g.page.wait_for_timeout(800)
        pad.axes(lx=0.5)                                    # the stick wakes the cursor on the menu
        g.page.wait_for_timeout(200)
        pad.axes()
        wait_for(lambda: pad.cursor() is not None, "the pad cursor shows on the loadout menu", 5)
        pad.steer_to(g.container_slot_xy(6, DEPLOY_SLOT))
        g.screenshot("fps-hard-pad-deploy")
        pad.tap(A)
        wait_for(lambda: not me(fps, G)["waiting"], "A on the green row deploys", 8)
    finally:
        pad.neutral()
        g.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")


def test_deploy_on_a_phone(fps, players, qol):
    """A phone on its side joins the deathmatch: the loadout menu and its green row fit the screen, a tap deploys; after
    a death the menu is back and a tap deploys again. (Last in this file: the phone takes S's session.)"""
    from conftest import Game
    from qol.test_touch_controls import Finger
    from qol_fixtures import FPS_PLAYERS, Driver
    uid = next(u for u, n in FPS_PLAYERS if n == S)
    ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, is_mobile=True, has_touch=True)
    try:
        ctx.add_cookies([qol.stack.cookie(uid)])
        game = Game(ctx.new_page(), qol.stack.base)
        game.open("/fps/")
        game.wait_until(lambda: game.in_world, "the phone in the deathmatch", 240000)
        p = Driver(game, S, fps)
        wait_for(lambda: me(fps, S)["waiting"] and fps.player(S)["open"] != "CRAFTING", "waiting, the loadout menu open", 20)
        game.page.wait_for_timeout(2500)
        p.screenshot("fps-hard-phone-join")
        choice = game.js("""() => { const e = document.querySelector('#smp-voice-choice [data-mode=vad]'); if (!e) return null;
            const b = e.getBoundingClientRect(); return [b.left + b.width / 2, b.top + b.height / 2]; }""")
        if choice:                                          # first time on a phone: how voice should work, asked once
            game.page.touchscreen.tap(*choice)
            game.page.wait_for_timeout(600)
            assert me(fps, S)["waiting"] and fps.player(S)["open"] != "CRAFTING", "answering it keeps the menu"
        vw, vh = 844, 390
        f = Finger(game)
        for round_ in (1, 2):
            x, y = p.container_slot_xy(6, DEPLOY_SLOT)
            assert 0 < x < vw and 0 < y < vh - 8, f"the DEPLOY row is on the screen: {(x, y)}"
            p.screenshot(f"fps-hard-phone-menu-{round_}")
            f.tap(x, y)
            wait_for(lambda: not me(fps, S)["waiting"], f"a tap on the green row deploys (time {round_})", 8)
            if round_ == 1:
                wait_for(lambda: not me(fps, S)["protected"], "spawn protection over", 12)
                die_once(fps, S)
                wait_for(lambda: fps.player(S)["open"] != "CRAFTING", "the menu is back after dying", 8)
                game.page.wait_for_timeout(1200)
    finally:
        ctx.close()
