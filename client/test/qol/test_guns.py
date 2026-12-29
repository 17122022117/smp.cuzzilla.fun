"""Guns (docs/GUNS-PLAN.md): the browser client fires (TaCZ model + animation, predicted), smp-polish decides
(rate, ammo, aim, lag-compensated hitscan, GunMath damage) and answers on smp:gun.

Two real browser players in the flat QoL world; the shots are real clicks. Damage is read off the SMPGUN test log
and the victim's health.
"""
import time

import pytest

from qol_fixtures import GROUND, PLAYERS, slow_frames

A, B = PLAYERS[0][1], PLAYERS[1][1]   # shooter, target
X, Z = 600, 400


def wait_for(cond, what, timeout=10, show=None):
    deadline = time.time() + timeout
    while True:
        v = cond()
        if v:
            return v
        assert time.time() < deadline, f"{what}: {show() if show else v}"
        time.sleep(0.2)


@pytest.fixture(scope="module")
def duo(qol):
    a, b = qol.player(A), qol.player(B)
    qol.scene.clear_area(X, Z, r=12)
    for n in (A, B):
        qol.con.run(f"gamemode survival {n}")
        qol.scene.clear_inv(n)
        qol.con.run(f"effect clear {n}")
    return qol, a, b


def heal(qol, name):
    qol.con.food(name, 17)            # below 18: no natural regen between the shot and the health check
    qol.con.run(f"effect clear {name}")
    qol.con.run(f"attribute {name} minecraft:max_health base set 20")
    qol.con.run(f"effect give {name} minecraft:instant_health 1 5")
    time.sleep(0.6)


def arm(qol, a, gun):
    qol.scene.clear_inv(A)
    r = qol.con.test("state", "gun-give", f"{A} {gun}")
    assert r.get("given"), r
    ammo = {"glock_17": "pistol", "m1911": "pistol", "m4a1": "rifle"}.get(gun, "rifle")
    qol.con.test("state", "gun-give", f"{A} ammo {ammo} 64")          # survival: reloads come out of the inventory
    a.key("1")
    time.sleep(1.5)   # draw animation + the AMMO answer


def face_off(qol, a, gap=6):
    if qol.con.player(B).get("dead"):      # killed in between (full-suite order): respawn + heal before aiming at B
        qol.player(B)
        heal(qol, B)
    qol.scene.tp(B, X + 0.5, GROUND, Z + 0.5, facing=(X - 10, GROUND + 1, Z + 0.5))
    a.aim(X - gap, GROUND, Z, at=(X, GROUND, Z), stand_y=GROUND, dy=1.0)   # chest height
    time.sleep(0.6)


def shots(qol, since):
    return [l for l in qol.con.logs("SMPGUN", since) if l.get("player") == A and l["event"] in ("hit", "miss", "refused")]


def test_pistol_body_shot_is_server_damage(duo):
    qol, a, b = duo
    bad = []
    a.page.on("response", lambda r: bad.append(r.url) if r.status >= 400 else None)
    heal(qol, B)
    arm(qol, a, "glock_17")
    face_off(qol, a)
    a.screenshot("guns-pistol-first-person")
    b.screenshot("guns-pistol-third-person")             # B looks at A: the Glock in A's hand, not a carrot on a stick
    mark = qol.con.mark
    a.attack_hold(60)
    hit = wait_for(lambda: [l for l in shots(qol, mark) if l["event"] == "hit"], "the pistol shot registers on the server",
                   show=lambda: shots(qol, mark))[0]
    assert hit["victim"] == B and hit["gun"] == "glock_17"
    assert hit["damage"] == pytest.approx(5.5, abs=0.01), "bare target, 6 blocks: full pistol damage"
    a.page.wait_for_timeout(1500)
    print("DBG 404", bad, flush=True)
    hp = wait_for(lambda: (h := qol.con.player(B)["health"]) < 20 and h, "the target lost health")
    assert hp == pytest.approx(14.5, abs=0.05)


def test_semi_auto_needs_a_click_per_shot_and_the_mag_runs_dry(duo):
    qol, a, b = duo
    heal(qol, B)
    qol.con.run(f"effect give {B} minecraft:resistance 60 4")   # count shots, not kills (a dead target slows the browser)
    arm(qol, a, "m1911")                                         # 8 rounds: a short loop (the browser is slow under load)
    face_off(qol, a)
    mark = qol.con.mark
    a.attack_hold(1500)   # holding a semi-auto: one shot
    time.sleep(0.8)
    assert len([l for l in shots(qol, mark) if l["event"] in ("hit", "miss")]) == 1, shots(qol, mark)
    for i in range(11):   # 8 in the mag
        a.attack_hold(40)
        # wait THROUGH Playwright: time.sleep stalls its event pump, and with a player being hit the browser's event
        # backlog made every later click seconds slower (found 2026-12-15; a zombie target didn't show it)
        a.page.wait_for_timeout(180)
    time.sleep(1)
    fired = [l for l in shots(qol, mark) if l["event"] in ("hit", "miss")]
    assert len(fired) == 8, f"the client stops at an empty mag (no wasted packets): {len(fired)}"
    mark2 = qol.con.mark
    a.key("r")
    wait_for(lambda: [l for l in qol.con.logs("SMPGUN", mark2) if l["event"] == "reloaded"], "R reloads", timeout=6)


def test_full_auto_respects_the_fire_rate(duo):
    qol, a, b = duo
    heal(qol, B)
    qol.con.run(f"effect give {B} minecraft:resistance 120 4")   # stay alive: count shots, not kills
    arm(qol, a, "m4a1")
    face_off(qol, a, gap=8)
    a.screenshot("guns-m4-first-person")
    mark = qol.con.mark
    a.aim(X - 8, GROUND, Z, at=(X, GROUND, Z), stand_y=GROUND, dy=1.0)   # fresh aim right before the burst
    where = {"A": {k: qol.con.player(A)[k] for k in ("x", "z", "yaw", "pitch")}, "B": {k: qol.con.player(B)[k] for k in ("x", "z", "dead")}}
    a.grab()
    a.page.mouse.down(button="right")      # aim down sights, like a player would for a burst at range
    time.sleep(0.5)
    a.screenshot("guns-m4-ads")
    t0 = time.time()
    a.attack_hold(1000)
    held = time.time() - t0 - 0.3          # attack_hold waits 300 ms after letting go
    a.page.mouse.up(button="right")
    time.sleep(0.8)
    fired = [l for l in shots(qol, mark) if l["event"] in ("hit", "miss")]
    refused = [l for l in shots(qol, mark) if l["event"] == "refused"]
    # 750 rpm = 12.5/s while the button is really down (a loaded test machine stretches the hold): never faster
    assert 9 <= len(fired) <= held * 12.5 + 2, (len(fired), round(held, 2), refused)
    assert not [r for r in refused if r["why"] == "rate"], "the client keeps to the rate the server enforces"
    first = sorted(fired, key=lambda l: l["seq"])[:8]       # the burst's start: before the recoil climb matters
    assert len([l for l in first if l["event"] == "hit"]) >= 5, ("8 blocks, sighted in on the chest: the first 8 mostly hit", first, where)


def test_a_gun_never_breaks_blocks_or_swings(duo):
    qol, a, b = duo
    arm(qol, a, "glock_17")
    qol.scene.set(X - 4, GROUND, Z, "stone")
    a.aim(X - 6, GROUND, Z, at=(X - 4, GROUND, Z), stand_y=GROUND, dy=0.5)
    a.attack_hold(1500)
    assert qol.con.block(X - 4, GROUND, Z)["type"].endswith("stone"), "holding fire at a block doesn't mine it"


def test_resource_reload_screen_is_branded(duo):
    """F3+T (or the gun pack arriving) shows the reload screen: our void + wordmark, never Mojang red."""
    qol, a, b = duo
    a.grab()
    a.page.keyboard.down("F3")
    a.page.keyboard.press("t")
    a.page.keyboard.up("F3")
    a.g.wait_until(lambda: a.g.overlay, "the reload screen", 10000)
    try:
        a.page.wait_for_timeout(1200)                    # the overlay fades in over ~0.5 s (covers toasts once opaque)
        shot = a.screenshot("reload-screen")
        from PIL import Image
        im = Image.open(shot).convert("RGB")
        w, h = im.size
        # not the top right: vanilla draws toasts (the tutorial's "Move with WASD") above the loading overlay
        corners = [im.getpixel((5, 5)), im.getpixel((5, h - 6)), im.getpixel((w - 6, h - 6))]
        for c in corners:
            assert not (c[0] > 180 and c[1] < 90 and c[2] < 90), f"Mojang red on the reload screen: {c}"
            assert max(c) < 40, f"the brand void (#050607) behind the reload: {c}"
    finally:
        a.g.wait_until(lambda: not a.g.overlay, "the reload finishing", 120000)   # before the next test
        a.page.wait_for_timeout(500)


def test_survival_reload_takes_rounds_from_the_inventory(duo):
    qol, a, b = duo
    qol.scene.clear_inv(A)
    qol.con.test("state", "gun-give", f"{A} m1911")                   # 8 in the mag
    qol.con.test("state", "gun-give", f"{A} ammo pistol 5")           # only 5 spare
    a.key("1")
    a.page.wait_for_timeout(1500)
    a.aim(X - 6, GROUND, Z, at=(X - 6, GROUND + 40, Z + 40), stand_y=GROUND, dy=0.5)   # into the sky
    fmark = qol.con.mark
    for _ in range(6):                  # 3 shots (a click right after the previous test's pack reload can be swallowed)
        if len(shots(qol, fmark)) >= 3:
            break
        a.attack_hold(40)
        a.page.wait_for_timeout(350)
    fired = len([l for l in shots(qol, fmark) if l["event"] in ("hit", "miss")])
    assert fired == 3, shots(qol, fmark)
    mark = qol.con.mark
    a.key("r")
    done = wait_for(lambda: [l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "reloaded"], "reloaded", 8)[0]
    assert done["mag"] == 8, done
    def pistol_rounds():
        return sum(v["amount"] for v in qol.con.inv(A)["slots"].values() if v["type"] == "iron_nugget")
    assert pistol_rounds() == 2, "3 rounds went from the inventory into the mag"
    gun = next(v for v in qol.con.inv(A)["slots"].values() if v["type"] == "carrot_on_a_stick")
    assert '"smppolish:gun-mag": 8' in gun["components"], f"the gun in hand really holds 8: {gun['components']}"
    for _ in range(8):                                                  # empty the mag, then the last 2 go in
        a.attack_hold(40)
        a.page.wait_for_timeout(350)
    mark = qol.con.mark
    a.key("r")
    done = wait_for(lambda: [l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "reloaded"], "reloaded", 8)[0]
    assert done["mag"] == 2 and pistol_rounds() == 0, (done, pistol_rounds())


def test_tube_gun_loads_round_by_round_and_a_shot_ends_it(duo):
    """Pump shotgun: R puts the rounds in one by one (server: GunMath.Tube, client: intro / loop / end animations), the
    pump cycles after every shot, and firing with rounds in the tube ends the reload with those rounds kept (CoD)."""
    qol, a, b = duo
    qol.scene.clear_inv(A)
    qol.con.test("state", "gun-give", f"{A} m870")                    # 6 in the tube
    qol.con.test("state", "gun-give", f"{A} ammo shell 20")
    a.key("1")
    a.page.wait_for_timeout(1500)
    a.aim(X - 6, GROUND, Z, at=(X - 6, GROUND + 40, Z + 40), stand_y=GROUND, dy=0.5)   # into the sky
    mark = qol.con.mark
    for _ in range(3):
        a.attack_hold(40)
        a.page.wait_for_timeout(1300)                                     # the pump between shots
    fired = [l for l in shots(qol, mark) if l["event"] in ("hit", "miss")]
    assert len(fired) == 3, shots(qol, mark)
    a.screenshot("guns-m870-pump")
    mark = qol.con.mark
    a.key("r")
    started = wait_for(lambda: [l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "reload"], "reload starts")[0]
    assert started["rounds"] == 3, started
    wait_for(lambda: [l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "round-in"], "the first round goes in", 4)
    a.screenshot("guns-m870-tube-reload")
    done = wait_for(lambda: [l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "reloaded"], "reloaded", 8)[0]
    assert done["mag"] == 6 and len([l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "round-in"]) == 3, done
    # interrupt: empty 2, reload, fire after the first round is in
    for _ in range(2):
        a.attack_hold(40)
        a.page.wait_for_timeout(1300)
    mark = qol.con.mark
    a.key("r")
    wait_for(lambda: [l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "round-in"], "a round goes in", 4)
    a.attack_hold(40)
    stop = wait_for(lambda: [l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "reload-interrupted"], "the shot ends the reload", 4)[0]
    assert stop["mag"] == 5, stop                                         # 4 + the round that went in
    a.page.wait_for_timeout(1500)
    assert len([l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "round-in"]) == 1, "no more rounds after the interrupt"


def test_fire_mode_key_switches_an_automatic_gun_to_single_shots(duo):
    qol, a, b = duo
    qol.scene.clear_inv(A)
    qol.con.test("state", "gun-give", f"{A} m4a1")
    a.key("1")
    a.page.wait_for_timeout(1500)
    a.aim(X - 6, GROUND, Z, at=(X - 6, GROUND + 40, Z + 40), stand_y=GROUND, dy=0.5)   # into the sky
    a.key("g")                                                       # AUTO -> SEMI
    a.page.wait_for_timeout(400)
    mark = qol.con.mark
    a.attack_hold(1200)                                              # held for over a second: one shot on semi
    a.page.wait_for_timeout(600)
    assert len([l for l in shots(qol, mark) if l["event"] in ("hit", "miss")]) == 1, shots(qol, mark)
    a.key("g")                                                       # back to AUTO
    a.page.wait_for_timeout(400)
    mark = qol.con.mark
    a.attack_hold(1000)
    a.page.wait_for_timeout(600)
    assert len([l for l in shots(qol, mark) if l["event"] in ("hit", "miss")]) >= 4, shots(qol, mark)


def test_a_launcher_round_explodes_where_it_lands_and_breaks_nothing(duo):
    """RPG-7 / M320 (deathmatch only): the round goes off at the wall or floor it hits (config guns.list.<id>.blast),
    hurting what the blast can see, like a frag; no block is touched (owner rule)."""
    qol, a, b = duo
    qol.scene.clear_inv(A)
    qol.scene.tp(B, X - 6.5, GROUND, Z - 6.5)                                         # behind A: out of the blast
    qol.scene.fill(X - 2, GROUND, Z + 6, X + 2, GROUND + 3, Z + 6, "stone")              # a wall 6 blocks ahead
    qol.con.run(f"summon husk {X + 0.5} {GROUND} {Z + 4.5} {{NoAI:1b,PersistenceRequired:1b,Health:40f,Tags:[\"rpg\"]}}")
    qol.con.test("state", "gun-give", f"{A} rpg7")
    qol.con.test("state", "gun-give", f"{A} ammo rocket 4")
    a.key("1")
    a.aim(X, GROUND, Z, at=(X + 1.8, GROUND + 1.5, Z + 6), stand_y=GROUND, dy=0.5)          # the wall beside the husk
    a.page.wait_for_timeout(1500)
    mark = qol.con.mark
    deadline = time.time() + 8
    while not (boom := [l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "blast"]):
        assert time.time() < deadline, "no blast"
        a.attack_hold(40)
        a.page.wait_for_timeout(500)
    assert boom[0]["hit"] >= 1, boom                                                   # the husk next to the impact
    assert qol.con.block(X + 2, GROUND + 1, Z + 6)["type"].endswith("stone"), "the wall is untouched"
    qol.con.run("kill @e[type=husk,tag=rpg]")


def test_a_gun_never_stays_in_the_off_hand(duo):
    """A gun in the off-hand drew as a giant flat icon and couldn't fire (owner 2026-12-15): F doesn't move it there, and
    one put there from the inventory goes back to the main hand / inventory."""
    qol, a, b = duo
    qol.scene.clear_inv(A)
    qol.con.test("state", "gun-give", f"{A} glock_17")
    a.key("1")
    a.page.wait_for_timeout(500)
    a.key("f")                                                                        # swap hands
    a.page.wait_for_timeout(800)
    inv = qol.con.inv(A)
    assert "40" not in inv["slots"] and inv["slots"]["0"]["type"] == "carrot_on_a_stick", inv
    # straight into the off-hand slot (a menu click / plugin): moved out on the next inventory change
    qol.con.run(f"item replace entity {A} weapon.offhand from entity {A} hotbar.0")
    qol.con.run(f"item replace entity {A} hotbar.0 with air")
    a.open_screen(lambda: a.key("e"), name="InventoryScreen")
    a.click(a.screen_xy(8 + 4 * 18, 84))                                              # any click in the inventory
    a.page.wait_for_timeout(800)
    a.close_screen()
    inv = qol.con.inv(A)
    assert "40" not in inv["slots"], inv
    assert any(v["type"] == "carrot_on_a_stick" for v in inv["slots"].values()), inv


def test_firing_and_reloading_with_the_sprint_key_held(duo):
    """Owner 2026-12: a held sprint key restarted the sprint between shots, and each restart delayed the next shot again.
    Also what a miss leaves behind: spark, dust and a hole in the wall (screenshot guns-impact)."""
    qol, a, _ = duo
    arm(qol, a, "m4a1")
    qol.scene.fill(X + 8, GROUND, Z - 6, X + 8, GROUND + 5, Z + 6, "white_concrete")
    a.aim(X - 10, GROUND, Z, at=(X + 8, GROUND + 1, Z), stand_y=GROUND, dy=0.6)
    a.grab()
    kb, mouse = a.page.keyboard, a.page.mouse
    slow_frames(a.page, 0)                                   # (counts the frames: below about 6 a second shots go missing)
    mark = qol.con.mark
    kb.down("Control")                                       # the sprint key (Ctrl, like vanilla)
    kb.down("w")
    a.page.wait_for_timeout(500)
    x0 = qol.con.player(A)
    frames = a.page.evaluate("() => window.__slowFrames")
    mouse.down()
    a.page.wait_for_timeout(1300)
    mouse.up()
    frames = a.page.evaluate("() => window.__slowFrames") - frames
    a.screenshot("guns-impact")
    n = len([s for s in shots(qol, mark) if s["event"] != "refused"])
    assert n >= 10, f"only {n} shots in 1.3 s with the sprint key held, {frames} frames drawn: {x0}"
    kb.press("r")                                            # still running: the reload goes through and finishes
    wait_for(lambda: [l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "reloaded"], "reloaded while moving", 8)
    kb.up("w")
    kb.up("Control")
    a.aim(X + 5, GROUND, Z, at=(X + 8, GROUND + 1, Z), stand_y=GROUND, dy=0.6)
    a.page.wait_for_timeout(700)
    a.screenshot("guns-holes")
    qol.scene.fill(X + 8, GROUND, Z - 6, X + 8, GROUND + 5, Z + 6, "air")
    errors = [c for c in a.g.console if ("[smp] gun" in c and "[smp] gun pack" not in c) or "[smp] sprint" in c]
    assert not errors, errors[-3:]
