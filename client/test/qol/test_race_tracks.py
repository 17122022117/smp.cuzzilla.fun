"""The tracks laid out for the faster cars (docs/RACE-MAPS-PLAN.md), on a real server and in our real client: every one of
them is driven for a whole lap, the lap counts and is recorded, a reset puts the car back, and at top speed the road ahead
is there. Pictures (driver's seat, from above) go to RACE_SHOTS for the eye. RACE_ONLY=<id>: that track alone."""
import io
import math
import os
import re
import time

import pytest
import yaml
from PIL import Image

from conftest import Game
from qol_fixtures import SMP
from qol.test_race import (D, RACE_PLAYERS, VIEW, Driver, KeyPursuit, Pursuit, SHOTS, act, bot, bot_off, built, cap_frames,  # noqa: F401
                       close_dialog, driving_real, events, game, level, mark, path, played_before, run_of, seated, shot, wait_for)

SPECS = {f.stem: yaml.safe_load(f.read_text()) for f in sorted((SMP / "race" / "tracks").glob("*.yml"))}
for off in yaml.safe_load((SMP / "smp/polish/src/main/resources/config.yml").read_text())["race"]["tracks-off"]:
    del SPECS[off]                                                 # (not built on the server)
NEW = [t for t, s in SPECS.items() if s.get("format", "club") != "club" or s.get("scenery")]
DRIFT = [t for t, s in SPECS.items() if s.get("mode") == "drift"]  # no clock, no reference lap; open only with race.drift-trial
if os.environ.get("RACE_ONLY"):
    NEW = [t for t in NEW if t in os.environ["RACE_ONLY"].split(",")]


def plan(pts, top, lateral=11.0, braking=9.0, circuit=True):
    """A calm speed for every point of the centreline: what the bends allow, braked for in time."""
    v = [min(top, math.sqrt(lateral / max(1e-6, abs(p[4])))) for p in pts]
    n = len(v)
    for i in range((2 if circuit else 1) * n - 2, -1, -1):
        a, b = i % n, (i + 1) % n
        if not circuit and b == 0:
            continue
        v[a] = min(v[a], math.sqrt(v[b] ** 2 + 2 * braking * math.hypot(pts[b][0] - pts[a][0], pts[b][2] - pts[a][2])))
    return v


class Paced:
    """Mixin: the speed and the look-ahead follow the plan (the steering step takes 0.1-0.2 s: aim further at speed)."""

    def paced(self, speeds):
        self.speeds = speeds
        r = run_of(self.race, self.who)                            # the car may stand anywhere (after a reset half way)
        self.i = min(range(len(self.pts)), key=lambda k: (self.pts[k][0] - r["x"]) ** 2 + (self.pts[k][2] - r["z"]) ** 2)
        return self

    def step(self):
        n = len(self.pts)
        self.v = min(self.speeds[(self.i + k) % n] for k in range(int(3 + self.v * 0.15)))
        self.ahead = max(8.0, 5 + 0.55 * self.v)
        return super().step()


class BotLap(Paced, Pursuit):
    pass


class KeyLap(Paced, KeyPursuit):
    pass


def runout(pts, circuit):
    """A sprint's line goes straight on past the finish."""
    if circuit:
        return pts
    a, b = pts[-4], pts[-1]
    h = math.hypot(b[0] - a[0], b[2] - a[2])
    return pts + [[b[0] + (b[0] - a[0]) / h * 2 * k, b[1], b[2] + (b[2] - a[2]) / h * 2 * k, b[3] + 2 * k, 0, 0, 0] for k in range(1, 12)]


def browser_with(qol, race, chunks):
    """The driver's own browser on the racing server, with this render distance (our presets: Low 4, Medium 6, High 12)."""
    qol.park_all()
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(RACE_PLAYERS[0][0])])
    pre = ctx.new_page()
    pre.goto(qol.stack.base + "/")
    pre.evaluate("(o) => { localStorage.setItem('mc:/options.txt', o); localStorage.setItem('minecraft_web:defaults', '3'); }",
                 f'version:5023\ngraphicsPreset:"custom"\nrenderDistance:{chunks}\ntutorialStep:none\n')
    pre.close()
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{D} on the smp", 240000)
    played_before(g, D)
    qol.stack.procs["velocity"].send(f"send {D} race")
    wait_for(lambda: D in race.test("state", "race")["players"], f"{D} on the racing server", 60)
    g.page.wait_for_timeout(2500)
    return ctx, Driver(g, D, race)


@pytest.fixture(scope="module")
def driver(qol, race):
    ctx, d = browser_with(qol, race, 12)
    yield d
    ctx.close()


@pytest.fixture(scope="module")
def race(qol):
    """The racing server with the drift courses open too (off as shipped), if this file is the one that starts it."""
    if getattr(qol.stack, "race", None) is None:
        f = qol.stack.race_private
        conf = yaml.safe_load(f.read_text()) or {}
        conf.setdefault("race", {})["drift-trial"] = True
        f.write_text(yaml.safe_dump(conf))
    return qol.stack.start_race()


def test_building_the_tracks_is_paid_once_and_small(race, built):
    """What the big tracks cost the server, printed for the plan: time to build, region files, memory after a collection."""
    lines = [l for _, l in race.proc.lines] if isinstance(race.proc.lines[0], tuple) else list(race.proc.lines)
    for l in lines:
        if "race: " in str(l) and re.search(r"building|built|every track", str(l)):
            print("BUILD", str(l).strip()[:200])
    import stack as stack_mod
    size = sum(f.stat().st_size for f in (stack_mod.STACK / "race" / "race").rglob("*.mca"))
    print(f"REGION files {size / 1e6:.1f} MB")
    pid = race.proc.p.pid
    import subprocess
    jcmd = str(__import__("pathlib").Path(stack_mod.JAVA).with_name("jcmd"))
    subprocess.run([jcmd, str(pid), "GC.run"], capture_output=True)
    heap = subprocess.run([jcmd, str(pid), "GC.heap_info"], capture_output=True, text=True).stdout
    rss = re.search(r"VmRSS:\s+(\d+)", open(f"/proc/{pid}/status").read()).group(1)
    print(f"MEMORY rss {int(rss) // 1024} MB, heap after a full collection:\n{heap}")
    for t in NEW:
        if t in DRIFT and t not in built["tracks"]:
            continue                                               # started without them (their own tests skip and say so)
        assert built["tracks"][t]["ready"] and (t in DRIFT or built["tracks"][t]["ref"]), t


@pytest.fixture
def quiet(request, race, driver, built):
    track = getattr(request.node, "callspec", None) and request.node.callspec.params.get("track")
    if track in DRIFT and track not in built["tracks"]:
        pytest.skip("another test file started this racing server, without the drift courses")
    driver.close_any_screen()
    close_dialog(driver)
    yield D
    try:
        bot(race, D, "drive", 0, 0, 0)
    except Exception:  # noqa: BLE001 - no bot: our client drove
        pass
    act(race, D, "lobby")
    bot_off(race, D)


def halt(drv):
    """Stops the scripted car and lets go of everything: a brake held past standstill is reverse gear, and it would drive
    off backwards after the next placement (as it would under anyone who keeps holding S)."""
    drv.stop()
    wait_for(lambda: run_of(drv.race, D)["speed"] < 2, "braking", 6)
    bot(drv.race, D, "drive", 0, 0, 0, 1)
    wait_for(lambda: run_of(drv.race, D)["speed"] < 0.3, "standing", 3)
    bot(drv.race, D, "drive", 0, 0, 0)


def stand_at_the_start(race, p, since):
    """Restart (standing) from wherever the car is: it comes to rest on the start's road, let go, and not in the air
    (12-27: from far away the start's chunks weren't loaded, a wall to the physics, and the car stood 13 blocks up)."""
    road = min(p["points"], key=lambda q: abs(q[3]))
    act(race, D, "restart", "standing")
    far = wait_for(lambda: events(race, since, "restart", D), "the restart", 10)[-1]
    wait_for(lambda: (r := run_of(race, D)) and not r["held"] and math.hypot(r["x"] - road[0], r["z"] - road[2]) < 25
             and r["speed"] < 0.6 and abs(r["y"] - road[1]) < 2, f"the car stands on the road at the start (y {road[1]:.1f})", 12)
    return far


@pytest.mark.parametrize("track", [t for t, s in SPECS.items() if t not in NEW and s.get("kind") == "sprint"])
def test_a_sprint_restarted_from_far_away_stands_on_its_start(race, quiet, track):
    """The older sprint has the same long way back from its finish."""
    bot(race, D, "on")
    act(race, D, "trial", track)
    seated(race, D)
    p = path(race, run_of(race, D)["copy"], track=track)
    pts = runout(p["points"], False)
    since = mark(race)
    drv = BotLap(race, D, pts, gain=1.6).paced(plan(pts, 14.0, circuit=False))
    drv.until(lambda r: r and r["along"] > p["length"] * 0.6, "well away from the start", 200)
    halt(drv)
    print(f"RESTART {track}:", stand_at_the_start(race, p, since))


@pytest.mark.parametrize("track", NEW)
def test_a_whole_lap_counts_and_a_reset_puts_the_car_back(race, quiet, track):
    bot(race, D, "on")
    act(race, D, "trial", track)
    seated(race, D)
    p = path(race, run_of(race, D)["copy"], track=track)
    circuit = p["circuit"]
    pts = runout(p["points"], circuit)
    top = SPECS[track].get("_top", 24.0)
    drv = BotLap(race, D, pts, gain=1.6).paced(plan(pts, top, circuit=circuit))
    since = mark(race)
    drv.until(lambda r: r and r["along"] > p["length"] * 0.4 and r["along"] < p["length"] * 0.6, "half way round", 200)
    halt(drv)                                                      # a reset half way: back on the road, held, released
    act(race, D, "reset")
    done = wait_for(lambda: events(race, since, "reset", D), "the reset", 10)[0]
    rel = wait_for(lambda: [e for e in events(race, since, "release", D) if e["at"] > done["at"]],   # not the start's own release
                   "released after the hold", 6)[0]
    assert 0.9 <= rel["at"] - done["at"] <= 2.0, (done, rel)
    r = wait_for(lambda: (r := run_of(race, D)) and not r["held"] and r, "the car let go", 3)
    assert math.hypot(r["x"] - done["x"], r["z"] - done["z"]) < 3, f"the car stands where the reset put it: {done}, {r}"
    if track in DRIFT:                                             # no clock, so no lap and no restart
        assert not events(race, since, "lap", D), "a course without a clock counted a lap"
        return
    stand_at_the_start(race, p, since)                             # from half a lap away
    drv = BotLap(race, D, pts, gain=1.6).paced(plan(pts, top, circuit=circuit))
    t0 = time.time()
    lap = drv.until(lambda r: next((e for e in events(race, since, "lap", D) if e["valid"]), None), "a lap that counts", 420)
    drv.stop()
    print(f"LAP {track}: {lap}; cuts {events(race, since, 'cut', D)}; driven in {time.time() - t0:.0f} s")
    assert lap["pb"], lap


def flat_out(race, driver, track, name):
    """One lap by our client with real keys: how far it got, and (along, speed, road sent ahead) all the way."""
    act(race, D, "trial", track)
    driving_real(race, D)
    driver.grab()
    level(driver, 3)
    p = path(race, run_of(race, D)["copy"], track=track)
    circuit = p["circuit"]
    pts = runout(p["points"], circuit)
    drv = KeyLap(race, D, driver.page, pts, gain=1.3).paced(plan(pts, 40.0, lateral=9.0, circuit=circuit))
    shots, rows, every = 0, [], p["length"] / 14
    driver.page.wait_for_timeout(1500)
    shot(driver, f"{name}-00-start")
    deadline, start, far = time.time() + 260, None, 0.0
    while time.time() < deadline:
        r = drv.step()
        if r is None or r["along"] < 0:
            time.sleep(0.05)
            continue
        start = r["along"] if start is None else start
        gone = (r["along"] - start) % p["length"]
        if gone > p["length"] * 0.97:
            break
        far = max(far, gone if gone < p["length"] * 0.9 or far > p["length"] * 0.8 else 0)
        rows.append((round(r["along"]), round(r["speed"], 1), r["roadSent"]))
        if far > shots * every:
            shots += 1
            shot(driver, f"{name}-{shots:02d}-at{round(r['along'])}")
        time.sleep(0.04)
    drv.stop()
    fast = max(v for _, v, _ in rows)
    thin = min(rows, key=lambda q: q[2])
    quick = [q for q in rows if q[1] > 0.85 * fast]
    print(f"ROAD {name}: {len(rows)} looks, top {fast} b/s, least road ahead {thin}, at speed {min(q[2] for q in quick)} "
          f"(median {sorted(q[2] for q in quick)[len(quick) // 2]}); went {far:.0f} of {p['length']:.0f}; "
          f"in seconds at 36 b/s: {min(q[2] for q in quick) / 36:.1f} least, {sorted(q[2] for q in quick)[len(quick) // 2] / 36:.1f} median")
    return far, p, quick, thin, rows


@pytest.mark.parametrize("track", [t for t in NEW if t == "coldlight"])
def test_the_road_stays_drawn_at_speed(race, driver, quiet, track):
    """Sent is not drawn (12-30: the world was gone for a third of a second whenever the server changed the driver's view distance,
    every few seconds on fresh ground: so this stands before the other flat out drive). Flat out, seen from behind the car, as many pictures as the page gives: the road under the
    horizon is never the sky's colour, and the view distance stays the one the container sets (docker-compose.yml, VIEW_DISTANCE)."""
    act(race, D, "trial", track)
    driving_real(race, D)
    driver.grab()
    level(driver, 12)
    driver.page.keyboard.press("F5")                               # (the seat looks out sideways)
    p = path(race, run_of(race, D)["copy"], track=track)
    pts = runout(p["points"], p["circuit"])
    drv = KeyLap(race, D, driver.page, pts, gain=1.3).paced(plan(pts, 40.0, lateral=9.0, circuit=p["circuit"]))
    driver.page.wait_for_timeout(1500)
    seen, gone, views, first, far, look, end = 0, [], set(), None, 0, 0, time.time() + 240
    try:
        while time.time() < end and far <= p["length"] * 0.9:
            r = drv.step()
            if r is None or r["along"] < 0:
                time.sleep(0.05)
                continue
            first = r["along"] if first is None else first
            far = (r["along"] - first) % p["length"]
            if time.time() - look > 1:
                look = time.time()
                views.add(race.test("state", "view")["players"][D]["view"])
            im = Image.open(io.BytesIO(driver.page.screenshot(type="jpeg", quality=80))).convert("RGB")
            w, h = im.size
            road = [im.getpixel((x, round(h * y))) for x in range(round(w * .46), round(w * .54), 8) for y in (.44, .455, .47)]
            seen += 1
            if sum(b > 140 and b > a + 25 for a, _, b in road) > len(road) / 2:
                gone.append(round(r["along"]))
                if len(gone) == 1:
                    im.save(SHOTS / f"{track}-gone-{gone[0]}.jpg")
    finally:
        drv.stop()
        driver.page.keyboard.press("F5")
        driver.page.keyboard.press("F5")
    print(f"DRAWN {track}: {seen} pictures over {far:.0f} blocks, gone at {gone}, view distance {views}")
    assert far > p["length"] * 0.85 and seen > 100, (far, seen)
    assert not gone and views == {10}, (gone, views)


@pytest.mark.parametrize("track", NEW)
def test_the_road_ahead_is_there_at_top_speed(race, driver, quiet, track):
    """Our client drives with real keys, flat out where the road lets it: the server must have sent 80 blocks of road
    (over three braking distances from top speed) at every fast moment, and nothing may stop the car (unloaded chunks are
    walls to the physics)."""
    far, p, quick, thin, rows = flat_out(race, driver, track, track)
    assert far > p["length"] * 0.9, f"the client drove {far:.0f} of {p['length']:.0f} blocks: {rows[-5:]}"
    # an open course ends: the server counts no road behind its last sample (RaceGame.roadSent), so at its last bend 80 blocks are never there
    # (Cedar Pass: 79.99 of 80 at 928, red as soon as that bend was taken fast). There all that is left must be there; 3: the path's step and the rounding
    end = math.inf if p["circuit"] else p["points"][-1][3]
    gaps = [q for q in quick if q[2] < min(80, end - q[0] - 3)]
    assert not gaps, f"road missing at speed: {gaps}, the course ends at {end}"


@pytest.mark.parametrize("track", [t for t in NEW if t in ("coldlight", "long_mile")])
def test_the_road_stays_drawn_at_speed(race, driver, quiet, track):
    """Sent is not drawn (12-30: the world was gone for a third of a second whenever the server changed the driver's view distance,
    every few seconds on fresh ground). Flat out, seen from behind the car, as many pictures as the page gives: the road under the
    horizon is never the sky's colour, and the view distance never changes."""
    act(race, D, "trial", track)
    driving_real(race, D)
    driver.grab()
    level(driver, 12)
    driver.page.keyboard.press("F5")                               # (the seat looks out sideways)
    p = path(race, run_of(race, D)["copy"], track=track)
    pts = runout(p["points"], p["circuit"])
    drv = KeyLap(race, D, driver.page, pts, gain=1.3).paced(plan(pts, 40.0, lateral=9.0, circuit=p["circuit"]))
    driver.page.wait_for_timeout(1500)
    seen, gone, views, first, far, look, end = 0, [], set(), None, 0, 0, time.time() + 240
    try:
        while time.time() < end and far <= p["length"] * 0.9:
            r = drv.step()
            if r is None or r["along"] < 0:
                time.sleep(0.05)
                continue
            first = r["along"] if first is None else first
            far = (r["along"] - first) % p["length"]
            if time.time() - look > 1:
                look = time.time()
                views.add(race.test("state", "view")["players"][D]["view"])
            im = Image.open(io.BytesIO(driver.page.screenshot(type="jpeg", quality=80))).convert("RGB")
            w, h = im.size
            road = [im.getpixel((x, round(h * y))) for x in range(round(w * .46), round(w * .54), 8) for y in (.44, .455, .47)]
            seen += 1
            if sum(b > 140 and b > a + 25 for a, _, b in road) > len(road) / 2:
                gone.append(round(r["along"]))
                if len(gone) == 1:
                    im.save(SHOTS / f"{track}-gone-{gone[0]}.jpg")
    finally:
        drv.stop()
        driver.page.keyboard.press("F5")
        driver.page.keyboard.press("F5")
    print(f"DRAWN {track}: {seen} pictures over {far:.0f} blocks, gone at {gone}, view distance {views}")
    assert far > p["length"] * 0.85 and seen > 100, (far, seen)
    assert not gone and len(views) == 1, (gone, views)


@pytest.mark.parametrize("track", NEW)
def test_pictures_from_above(race, driver, quiet, track):
    """No car: a spectator over the track, for the eye."""
    act(race, D, "trial", track)
    seated_at = wait_for(lambda: run_of(race, D), "a run", 30)
    p = path(race, seated_at["copy"], every=4.0, track=track)["points"]
    driver.page.wait_for_timeout(2500)
    act(race, D, "lobby")
    race.run(f"gamemode spectator {D}")
    try:
        for k in range(6):
            a, b = p[len(p) * k // 6], p[(len(p) * k // 6 + 6) % len(p)]
            h = math.hypot(b[0] - a[0], b[2] - a[2]) or 1
            fx, fz = (b[0] - a[0]) / h, (b[2] - a[2]) / h
            yaw = math.degrees(math.atan2(-fx, fz))
            race.run(f"minecraft:tp {D} {a[0] - fx * 40:.1f} {a[1] + 38:.1f} {a[2] - fz * 40:.1f} {yaw:.1f} 28")
            driver.page.wait_for_timeout(7000)
            shot(driver, f"{track}-above-{k}")
    finally:
        race.run(f"gamemode adventure {D}")
        act(race, D, "lobby")


# The menu card's picture (race/tracks/<id>.card.png, 640 x 360): from a stand beside the road, no car, no HUD, no words.
# where (blocks along), how far to the side of the centreline (+ = right), how high, how far ahead it looks, the hour
# (then x, z: a spot of the track's own coordinates to look at instead: the circles of The Lot are beside its road)
CARDS = {
    "coldlight": (225, -13, 9, 80, 1000), "night_shift": (225, 5, 8, 80, 18000), "rust_canyon": (1960, 6, 9, 70, 1500),
    "cauldron": (600, -11, 10, 60, 12700), "foundry": (90, 8, 9, 55, 1000), "ridgeway": (790, 8, 9, 50, 1000),
    "quarry_dash": (640, 7, 9, 55, 1000), "proving": (60, 10, 9, 80, 1000),
    "the_lot": (60, 4, 24, 0, 1000, -75, 85), "dockyard": (670, -6, 8, 45, 18000), "cedar_pass": (200, -7, 10, 50, 23200), "old_town": (315, 6, 12, 60, 12500),
    "long_mile": (1400, -4, 12, 90, 4000), "bayline": (1000, -10, 14, 90, 4000),
}


@pytest.mark.parametrize("track", [t for t in SPECS if t in CARDS and (not os.environ.get("RACE_ONLY") or t in NEW)])
def test_card_pictures(race, driver, quiet, track):
    """Shot in our client, the same stand every time: RACE_SHOTS/<id>.card.png, looked at and copied to race/tracks by hand."""
    from PIL import Image
    along, side, up, ahead, hour, *spot = CARDS[track]
    assert race.test("state", "race-game")["tracks"][track]["ready"]
    p = path(race, 0, every=2.0, track=track)["points"]
    at = min(range(len(p)), key=lambda k: abs(p[k][3] - along))
    a, b, c = p[at], p[(at + 2) % len(p)], p[(at + ahead // 2) % len(p)]
    h = math.hypot(b[0] - a[0], b[2] - a[2]) or 1
    fx, fz = (b[0] - a[0]) / h, (b[2] - a[2]) / h
    x, y, z = a[0] - fz * side, a[1] + up, a[2] + fx * side
    yaw = math.degrees(math.atan2(-(c[0] - x), c[2] - z))
    if spot:
        first = SPECS[track]["centerline"][0]                      # (the copy's place in the world: from the road's first point)
        c = [p[0][0] + spot[0] - first["x"], a[1], p[0][2] + spot[1] - first["z"]]
        yaw = math.degrees(math.atan2(-(c[0] - x), c[2] - z))
    pitch = math.degrees(math.atan2(y - 3 - c[1], math.hypot(c[0] - x, c[2] - z)))   # the road's far end a little above the middle
    race.run(f"gamemode spectator {D}")
    race.run(f"time set {hour}")
    try:
        race.run(f"minecraft:tp {D} {x:.1f} {y:.1f} {z:.1f} {yaw:.1f} {pitch:.1f}")
        driver.page.wait_for_timeout(9000)
        driver.page.keyboard.press("F1")
        driver.page.wait_for_timeout(600)
        shot(driver, f"{track}-card-full")
        driver.page.keyboard.press("F1")
        Image.open(SHOTS / f"{track}-card-full.png").convert("RGB").resize((640, 360), Image.LANCZOS).quantize(256).save(SHOTS / f"{track}.card.png", optimize=True)
        assert (SHOTS / f"{track}.card.png").stat().st_size <= 300_000
    finally:
        race.run("time set 1000")
        race.run(f"gamemode adventure {D}")
        act(race, D, "lobby")


LONGEST = next((t for t in NEW if t == "coldlight"), None)        # the longest time at top speed


@pytest.mark.skipif(LONGEST is None, reason="RACE_ONLY names another track")
@pytest.mark.parametrize("preset, chunks", [("low", 4), ("medium", 6)])
def test_the_road_ahead_on_the_smaller_presets(qol, race, built, preset, chunks):
    """What a new player (and a phone) has: Low asks for 4 chunks, so standing still there is no more road than that. At top
    speed the server must keep up: never more than a chunk's row (16 blocks) less than the preset gives at rest."""
    ctx, d = browser_with(qol, race, chunks)                       # (its own browser: the same player, so the other one is out)
    try:
        far, p, quick, _, rows = flat_out(race, d, LONGEST, f"{LONGEST}-{preset}")
        assert far > p["length"] * 0.9, rows[-5:]
        assert min(q[2] for q in quick) >= chunks * 16, f"the server fell behind the preset: {min(quick, key=lambda q: q[2])}"
    finally:
        try:
            act(race, D, "lobby")
        finally:
            ctx.close()
