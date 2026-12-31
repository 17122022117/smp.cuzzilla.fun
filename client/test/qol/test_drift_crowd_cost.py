"""What seven others sliding round one's own car cost a player on drift together (docs/DRIFT-PLAN.md § Drift together): the marks, the smoke, the
points over the cars. A phone's and a PC's window on a new player's settings, no frame cap, at full speed (never with the
browser's CPU throttle: the page grows past 3 GB in about a minute and the figures are void; a phone's is an estimate, the work times four);
alone on the map first, then with the seven, then alone again. Only when asked:

    SMP_COST=1 SMP_UNCAP=1 SMP_MAX_PLAYERS=10 SMP_STACK=stack-drift SMP_GPU=1 SMP_SITE=<site> .venv/bin/python -m pytest -q -s qol/test_drift_crowd_cost.py
"""
import json
import math
import os
import re
import statistics
import time

import pytest

from qol_fixtures import FPS_PLAYERS, KITPVP_PLAYERS, MUSEUM_PLAYER, RACE_PLAYERS, VIEW, cap_frames
from race_rival import Rival

from .test_drift import D, join, race                                                       # noqa: F401 (race is a fixture)
from .test_race import act, driving_real, game, run_of, shot, wait_for

pytestmark = pytest.mark.skipif(not os.environ.get("SMP_COST"), reason="SMP_COST not set (a measurement, not a check)")
CROWD = [name for _, name in RACE_PLAYERS[1:] + KITPVP_PLAYERS + FPS_PLAYERS + [MUSEUM_PLAYER]]
SECONDS = 20
OFF = 12        # blocks a car may be drawn from where the server has it a moment later: they do up to 15 a second
FAST = 25       # blocks a second between two looks at the server: nobody drove that far (they do up to 15), the server put the car there
NEAR = 3        # blocks a leap may begin beside what the car drove since the server's look at it
LOOKS = 1500    # ms: a look at the server longer ago than that proves nothing about a leap
STOOD = 1       # blocks beside its own start place a car the server put back there is drawn
LATE = 400      # ms a leap may come after the server's next look: the others are drawn up to 0.25 s behind


# Every frame of the game (it says each one itself, to __smpGf) and who called for it: the screen (requestAnimationFrame), or the game's own
# timer, which takes over after a minute without input; "other" is anything else. [which, when, work in ms]
PACED = """(() => { const rows = window.__paced = []; let who = 'other', mine = 0;
  window.__smpGf = { length: 0, push: () => { mine++; rows.push([who, performance.now(), 0]); } };
  const watch = (which, f) => function () { const n = mine, before = who, a = performance.now(); who = which; try { return f.apply(this, arguments); }
    finally { who = before; if (mine > n) { const r = rows[rows.length - 1]; if (r) { r[1] = a; r[2] = performance.now() - a; } if (window.__leaps) leaps(a); } } };
  // with window.__leaps = []: every frame, a car drawn further from its last frame's place than its speed takes it, and every car that comes or goes
  // (reads the whole of __smpCar each frame: never while the work is measured)
  let last = null;
  // (the lower speed of the two frames: the page works a watched car's speed out from its way, so after a leap of 50 blocks it says 1,600 a second)
  const leaps = t => { const now = JSON.parse(window.__smpCar || '{}'), at = {}; for (const c of now.cars || []) at[c.id] = c;
    if (last) for (const id of new Set([...Object.keys(at), ...Object.keys(last.at)])) { const a = last.at[id], b = at[id];
      if (!a || !b) { window.__leaps.push([t, +id, a ? 'gone' : 'here', (a || b).x, (a || b).z]); continue; }
      const step = Math.hypot(b.x - a.x, b.z - a.z);
      if (step > 3 + 1.5 * Math.min(Math.abs(a.speed), Math.abs(b.speed)) * (t - last.t) / 1000) window.__leaps.push([t, +id, 'leap', a.x, a.z, b.x, b.z, t - last.t, a.speed, b.speed]); }
    window.__trail.push([t, Object.values(at).map(c => [c.id, c.x, c.z, c.speed])]); if (window.__trail.length > 8000) window.__trail.splice(0, 2000);
    last = { t, at }; };
  const raf = window.requestAnimationFrame.bind(window), timer = window.setTimeout.bind(window);
  window.requestAnimationFrame = f => raf(watch('screen', f));
  window.setTimeout = (f, ms, ...rest) => timer(typeof f === 'function' ? watch('timer', f) : f, ms, ...rest); })()"""


class Watch:
    """The game's frames and where the others are drawn, from now on; `there` presses a key now and then (somebody plays)."""

    def __init__(self, race, d, others):                                                    # noqa: F811
        self.race, self.d, self.others, self.pressed = race, d, others, 0
        self.looks, self.back, self.skid, self.wrong, self.server = [], {}, {}, [], []
        self.t0 = d.g.js("() => { window.__paced.length = 0; return performance.now(); }")

    def run(self, seconds, there=True):
        end, looked = time.time() + seconds, 0
        while time.time() < end:
            if there and time.time() - self.pressed > 5:
                self.key()
            for k, o in enumerate(self.others):                 # round and round on the gas, a tap of the handbrake now and then
                self.race.test("state", "car-bot", o.name, "drive", *((0, 1 if k % 2 else -1, 1, 0) if self.back.get(o.name, 0) > time.time()
                               else (1, 1 if k % 2 else -1, 0, 1 if (time.time() + k * 0.4) % 3 < 0.4 else 0)))
            self.d.page.wait_for_timeout(150)
            now = json.loads(self.d.g.js("() => window.__smpCar"))
            if not there:                                       # (the part whose every frame is kept: the server's places beside them)
                a, runs, b = self.d.g.js("() => performance.now()"), game(self.race)["runs"], self.d.g.js("() => performance.now()")
                self.server.append((a, b, {r["carId"]: (r["x"], r["z"], r["speed"], bool((r.get("drift") or {}).get("late"))) for r in runs.values() if "x" in r}))
            if self.others and time.time() - looked > 1.5:
                self.compare()
                looked = time.time()
            self.skid = {k: max(self.skid.get(k, 0), now["skid"][k]) for k in ("marks", "puffs")} | {"over": max(self.skid.get("over", 0), len(now.get("over") or {}))}

    def key(self):
        self.d.page.keyboard.press("a")
        self.pressed = time.time()

    def rows(self):
        return self.d.g.js("() => window.__paced")

    def compare(self):
        """Each of the others: where the client draws it against where the server has it, and how far it went on both since the last look.
        A bot at a wall stands on both; it backs off then."""
        t, now, before, runs = self.look()
        row = {}
        at = {c["id"]: (c["x"], c["z"]) for c in now["cars"]}
        for o in self.others:
            r = runs.get(o.name) or {}
            if "x" not in r:
                continue
            here, there, was = at.get(r.get("carId")), (r["x"], r["z"]), self.looks[-1][1].get(o.name) if self.looks else None
            first = before.get(o.name) or r
            row[o.name] = dict(server=there, client=here, away=math.dist(there, at[now["car"]]), off=here and min(math.dist(here, there), math.dist(here, (first["x"], first["z"])) if "x" in first else 9e9), went=was and math.dist(there, was["server"]),
                               drawn=was and here and was["client"] and math.dist(here, was["client"]))
            if here and min(math.dist(here, p) for p in (there, (first["x"], first["z"]))) >= OFF and "x" in first:
                self.d.page.wait_for_timeout(400)                # is it still wrong, or was that one moment?
                t2, now2, _, runs2 = self.look()
                c2, r2 = next(((c["x"], c["z"]) for c in now2["cars"] if c["id"] == r["carId"]), None), runs2.get(o.name) or {}
                row[o.name]["wrong"] = len(self.wrong)
                self.wrong.append(dict(t=t, at=round((t - self.t0) / 1000, 1), who=o.name, id=r["carId"], drawn=here, server_before=(first["x"], first["z"]), server_after=there,
                                       mine=at[now["car"]], next_at=round((t2 - self.t0) / 1000, 1), next_drawn=c2, next_server=(r2.get("x"), r2.get("z"))))
            if r["speed"] < 1:
                self.back[o.name] = time.time() + 1.5
        self.looks.append((t, row))

    def look(self):
        """What the page draws, with the server asked just before and just after: (when, the page's state, the runs before, the runs after)."""
        before = game(self.race)["runs"]
        t, now = self.d.g.js("() => [performance.now(), window.__smpCar]")
        return t, json.loads(now), before, game(self.race)["runs"]

    def put_back(self, made):
        """A look in the moment the server put that car elsewhere (it is drawn up to 0.25 s behind) is no fault, if the next look has it right."""
        for _, row in self.looks:
            for c in row.values():
                x = self.wrong[c["wrong"]] if "wrong" in c else None
                if x and x["next_drawn"] and math.dist(x["next_drawn"], x["next_server"]) < OFF and any(car == x["id"] and a - 50 < x["t"] < b + 400 for car, a, b, _, _ in made):
                    x["put back"], c["off"] = c["off"], 0.0

    def others_seen(self):
        """Every look at every other car. `frozen`: the server moved it well on and the client drew it on the same spot."""
        if not self.others:
            return None
        every = [(round((t - self.t0) / 1000, 1), name, c) for t, row in self.looks for name, c in row.items()]
        seen = [e for e in every if e[2]["client"]]
        two = [e for e in seen if e[2]["drawn"] is not None]
        return {"looks": len(every), "near and not drawn": sum(not e[2]["client"] and e[2]["away"] < 64 for e in every), "far and not drawn": sum(not e[2]["client"] and e[2]["away"] >= 64 for e in every), "furthest off": round(max(e[2]["off"] for e in seen), 1),
                "off": [(t, n, *(round(v, 1) for v in (*c["server"], *c["client"], c["away"], c["went"] or 0, c["drawn"] or 0))) for t, n, c in seen if c["off"] >= OFF],
                "wrong": self.wrong, "moved on the server": sum(e[2]["went"] > 3 for e in two), "and on the screen": sum(e[2]["went"] > 3 and e[2]["drawn"] > 0.5 for e in two),
                "frozen": [(t, n, round(c["went"], 1)) for t, n, c in two if c["went"] > 3 and c["drawn"] <= 0.5],
                "least moving": min(sum(c["went"] > 3 for c in row.values()) for _, row in self.looks[1:])}


def fine(o):
    """The others drive on, on the server and on the screen, in the same places."""
    return o["near and not drawn"] == 0 and not o["frozen"] and o["furthest off"] < OFF and o["least moving"] >= 3


def frames(race, d, others):                                                                # noqa: F811
    """The frames of some seconds with somebody at the keys: (between, work) medians and the slow end, in ms. They have to cover all of it."""
    w = Watch(race, d, others)
    w.run(SECONDS)
    rows = w.rows()
    between, work = sorted(b[1] - a[1] for a, b in zip(rows, rows[1:])), sorted(r[2] for r in rows)
    out = {"between": round(statistics.median(between), 2), "between 95%": round(between[int(len(between) * 0.95)], 2), "longest": round(between[-1]),
           "work": round(statistics.median(work), 2), "work 95%": round(work[int(len(work) * 0.95)], 2), "frames": len(rows),
           "not by the screen": sum(r[0] != "screen" for r in rows), "covers": round(sum(between) / 1000, 1), "others": w.others_seen()} | w.skid
    print("PART", json.dumps(out))
    assert out["covers"] > SECONDS - 1 and out["longest"] < 1000, f"the game stood: {out}"
    assert not others or fine(out["others"]), f"the others stood on the screen: {out}"
    return out


def hops(server):
    """Where a car was elsewhere at the server's next look, a second later: (car, between when and when, from (and how fast), to). Driven there, or put there by the
    server (3 s after its time ran out it stands at the start again): `put` are those that nobody can have driven."""
    out = []
    for (a, _, was), (_, b, now) in zip(server, server[1:]):
        out += [(car, a, b, was[car][:3], now[car][:2]) for car in now if car in was and math.dist(was[car][:2], now[car][:2]) >= OFF]
    return out


def put(made):
    return [m for m in made if math.dist(m[3][:2], m[4]) > FAST * (m[2] - m[1]) / 1000]


def short_put_backs(server, start):
    """A car that ran out of time close to the start is put back over less than OFF blocks, which `hops` leaves out. The server says it itself: a run is `late`
    from the end of its time until the car is put at the start (3 s, so no look a second apart misses it), and a new one from that moment on. Its place follows with
    the car's next message, so a look right behind the put-back can still have the old one: then the look after it says where the car is.
    [car, looked from, until, from (and how fast), when it was seen at the start, how far from its own start place, how fast]; never one that `hops` has too."""
    out, made = [], hops(server)
    for i, ((a, _, was), (_, b, now)) in enumerate(zip(server, server[1:])):
        for car in now:
            if was.get(car, ())[3:] != (True,) or now[car][3:] != (False,) or car not in start:
                continue
            for _, seen, at in server[i + 1:i + 3]:
                if car in at and not any(m[0] == car and m[1] >= a and m[2] <= seen for m in made):
                    out.append((car, a, b, was[car][:3], seen, math.dist(at[car][:2], start[car]), at[car][2]))
    return out


def unmatched(server, leaps, trail, start=None):
    """Every leap on the screen is one the server made, and every one the server made is there: at once, from the one place to the other. Where a car leapt
    from is measured against the server's last look at it: no further away than it drives since then at the speed the SERVER gave it there.
    `start`: each car's own start place; a leap there of a car that the server put back over a short way (`short_put_backs`) is one the server made too, once."""
    made, bad = hops(server), []
    left = [e for e in leaps if e[2] == "leap"]
    for car, a, b, old, new in made:
        at = [(t, (c[1], c[2])) for t, cars in trail for c in cars if c[0] == car and a - 400 < t < b + 1000]
        if not at:                                             # (out of sight all the time)
            continue
        mine = [e for e in left if e[1] == car and a - 50 < e[0] < b + LATE and math.dist(e[3:5], old[:2]) < NEAR + abs(old[2]) * max(0, e[0] - a) / 1000
                and math.dist(e[5:7], new) < OFF]
        came = [e for e in leaps if e[1] == car and e[2] != "leap" and a - 400 < e[0] < b + 1000]
        if mine:
            left.remove(mine[0])
            if mine[0][0] - a > LOOKS:
                bad.append(("not proven: the server's look is too long ago", car, a, old, new))
        elif not came and put([(car, a, b, old, new)]):
            bad.append(("the server put it back, the screen didn't show it at once", car, a, old, new))
    done = set()
    for car, a, b, old, seen, off, speed in short_put_backs(server, start or {}):
        mine = [e for e in left if e[1] == car and a - 50 < e[0] < b + LATE and math.dist(e[3:5], old[:2]) < NEAR + abs(old[2]) * max(0, e[0] - a) / 1000
                and math.dist(e[5:7], start[car]) < STOOD and off < NEAR + abs(speed) * max(0, seen - e[0]) / 1000]
        if mine and (car, a) not in done:
            done.add((car, a))
            left.remove(mine[0])
            if mine[0][0] - a > LOOKS:
                bad.append(("not proven: the server's look is too long ago", car, a, old, start[car]))
    return bad + [("only on the screen", *e) for e in left]


def test_the_check_of_the_leaps():
    """No game: car 13 of the run of 2026-12-31, 19:49, as the server and the screen had it, and the same car wrong in every way the check is there for."""
    server = [(72240, 72341, {13: (4290.48, 93.31, 13.3)}), (73397, 73499, {13: (4252.72, 83.97, 1.54)})]
    trail = [(t, [(13, 4290.3, 105.7)]) for t in range(72300, 73240, 30)]
    leap = lambda t=73246, x=4290.3, z=105.7, to=(4252.6, 84.0): [[t, 13, "leap", x, z, *to, 31, 14.4, 1447.2]]
    said = lambda *leaps, server=server: [b[0] for b in unmatched(server, [e for l in leaps for e in l], trail)]
    late, only = "the server put it back, the screen didn't show it at once", "only on the screen"
    assert said(leap()) == []
    assert said() == [late], "never shown"
    assert said(leap(z=105.7 + 6)) == [late, only], "it leapt from six blocks further on than it can have driven"
    assert said(leap(t=72100)) == [late, only] and said(leap(t=73499 + LATE + 100)) == [late, only], "before the server did it, long after"
    assert said(leap(to=(4252.6, 84.0 + OFF + 1))) == [late, only], "to another place"
    assert said(leap(), leap(t=73300)) == [only], "twice"
    slow = [server[0], (74900, 75000, server[1][2])]
    assert said(leap(t=74800), server=slow)[0].startswith("not proven"), "nobody looked for too long"


def test_the_check_of_a_short_put_back():
    """No game: car 12 of the run of 2027-01-01, 02:07, put back over 11 blocks, and the same car wrong in every way."""
    home, other = {12: (4252.56, 84.0)}, {12: (4252.56, 87.0), 13: (4252.56, 84.0)}
    was, stood, on = (72572, 72600, {12: (4263.77, 82.19, 13.95, True)}), (73574, 73600, {12: (4252.69, 84.02, 1.32, False)}), (74740, 74844, {12: (4256.12, 80.43, 7.03, False)})
    leap = lambda t=73322, x=4255.08, z=78.78, to=(4252.56, 84.0): [t, 12, "leap", x, z, *to, 31, 14.2, 184.7]
    trail = [(t, [(12, 4256.0, 79.0)]) for t in range(72300, 73320, 30)]
    said = lambda *leaps, server=(was, stood, on), start=home: [b[0] for b in unmatched(list(server), list(leaps), trail, start)]
    only = "only on the screen"
    assert said(leap()) == [] and said() == []
    assert said(leap(), leap(t=73400)) == [only], "twice: one put-back, one leap"
    assert said(leap(to=(4252.56, 84.0 + STOOD + 0.1))) == [only], "to another place"
    assert said(leap(), start=other) == [only] and said(leap(), start={}) == [only], "to the start place of another car"
    assert said(leap(t=72500)) == [only] and said(leap(t=73600 + LATE + 10)) == [only], "before the server did it, long after"
    assert said(leap(z=78.78 - 14)) == [only], "from where it can't have been"
    drove = (73574, 73600, {12: (4258.5, 80.0, 1.3, False)}), (74740, 74844, {12: (4263.0, 78.0, 3.0, False)})
    assert said(leap(), server=(was, *drove)) == [only], "the server has it drive on elsewhere"
    for before, after in ((False, False), (True, True), (False, True)):
        same = lambda look, late: (*look[:2], {12: (*look[2][12][:3], late)})
        assert said(leap(), server=(same(was, before), same(stood, after), same(on, after))) == [only], "the server never put it back"
    behind = (73200, 73210, {12: (4255.4, 78.9, 14.2, False)})
    assert said(leap(t=73250), server=(was, behind, stood, on)) == [], "the server's place comes with the car's next message"
    assert said(leap(t=73250), leap(t=73300), server=(was, behind, stood, on)) == [only]
    assert said(leap(t=74800), server=(was, (74900, 74950, stood[2]), on))[0].startswith("not proven"), "nobody looked for too long"
    far = (72572, 72600, {12: (4275.0, 82.19, 13.95, True)})
    assert said(leap(x=4266.0, z=80.0), leap(x=4266.0, z=80.0, t=73400), server=(far, stood, on)) == [only], "a long put-back isn't counted a second time as a short one"


def nobody_there(race, d, others, start):                                                      # noqa: F811
    """No input for 75 s: the game goes to 30 frames a second by its own timer after a minute, the others drive on; a key brings the screen's pace back."""
    w = Watch(race, d, others)
    d.g.js("() => { window.__leaps = []; window.__trail = []; }")
    w.key()
    w.run(75, there=False)
    back = d.g.js("() => performance.now()")
    w.key()
    w.run(4)
    rows = w.rows()
    leaps = d.g.js("() => { const l = window.__leaps; window.__leaps = null; return l; }")
    trail, sec = d.g.js("() => window.__trail"), lambda t: round((t - w.t0) / 1000, 3)
    made, bad = hops(w.server), unmatched(w.server, leaps, trail, start)
    w.put_back(made)
    print("PUT BACK", json.dumps([(car, sec(a), sec(b), *old, *new) for car, a, b, old, new in put(made)]))
    print("SHORT PUT BACK", json.dumps([(car, sec(a), sec(b), *old, sec(seen), off, speed) for car, a, b, old, seen, off, speed in short_put_backs(w.server, start)]))
    print("NOT MATCHED", json.dumps(bad))
    leaps = [[round((e[0] - w.t0) / 1000, 2), *e[1:3], *(round(v, 1) for v in e[3:])] for e in leaps]
    print("LEAPS", json.dumps(leaps))
    for at, car in {(e[0], e[1]) for e in leaps if e[2] == "leap"} | {(x["at"], x["id"]) for x in w.wrong} | {(sec(b), car) for car, _, b, _, _ in put(made)}:       # what was drawn and where the server had it, a second round it
        print("ROUND", car, at, json.dumps({"drawn": [[sec(t), *c[1:]] for t, cars in trail for c in cars if c[0] == car and abs(sec(t) - at) < 1],
              "server": [[sec(a), sec(b), *(round(v, 2) for v in p[car])] for a, b, p in w.server if car in p and abs(sec(a) - at) < 2.5]}))
    second = {}
    for which, t, _ in rows:
        n = second.setdefault(int((t - w.t0) / 1000), {"screen": 0, "timer": 0, "other": 0})
        n[which] += 1
    slow = [k for k, n in second.items() if n["timer"] > n["screen"]]
    out = {"timer from second": min(slow, default=None), "timer until": max(slow, default=None), "a second then": statistics.median([second[k]["timer"] for k in slow] or [0]),
           "key at": round((back - w.t0) / 1000, 1), "longest": round(max(b[1] - a[1] for a, b in zip(rows, rows[1:]))), "others": w.others_seen(),
           "seconds": [(k, n["screen"], n["timer"]) for k, n in sorted(second.items()) if k > 55]}
    print("NOBODY", json.dumps(out))
    assert 58 <= out["timer from second"] <= 63 and 25 <= out["a second then"] <= 32, out
    assert abs(out["timer until"] - out["key at"]) < 2 and second[max(second) - 1]["timer"] == 0, f"a key brings it back: {out}"
    assert out["longest"] < 1000 and fine(out["others"]), f"it stood: {out}"
    assert put(made) and not bad, f"cars put back by the server and leaps on the screen: {bad}"
    return out


# (without a phone's browser name the game draws the desktop way in a small window: DEVICE says what it made of it)
WINDOWS = {"phone": dict(viewport={"width": 844, "height": 390}, device_scale_factor=2, is_mobile=True, has_touch=True,
                         user_agent="Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"),
           "pc": dict(viewport={"width": VIEW[0], "height": VIEW[1]})}


@pytest.mark.parametrize("window", WINDOWS)
def test_seven_others_sliding_round_the_car(qol, race, window):                             # noqa: F811
    qol.park_all()
    out, others = {}, []
    ctx = cap_frames(qol.browser.new_context(**WINDOWS[window]))
    ctx.add_init_script(PACED)
    try:
        d = join(qol, race, ctx, D, RACE_PLAYERS[0][0])
        act(race, D, "together", "dockyard", "diplomat")
        driving_real(race, D)
        d.page.wait_for_timeout(8000)
        print("DEVICE", window, json.dumps(d.g.js("() => { const c = document.querySelector('canvas'); return { canvas: [c.width, c.height], shown: [c.clientWidth, c.clientHeight],"
              " ratio: devicePixelRatio, ua: navigator.userAgent,"
              " phone: /iPhone|iPad|iPod|Android|Mobile/.test(navigator.userAgent) || (/Macintosh/.test(navigator.userAgent) && navigator.maxTouchPoints > 1)"
              " || (matchMedia('(pointer: coarse)').matches && !matchMedia('(hover: hover)').matches),"        # (as SmpHeavy.mobile)
              " options: (localStorage.getItem('mc:/options.txt') || '').split('\\n').filter(l => /^(particles|graphicsPreset|renderDistance|renderScale)/.test(l)) }; }")),
              [l[:200] for l in d.g.console if re.search(r"constrained|mobile|render.?scale|phone", l, re.I)][:6])
        out["alone"] = frames(race, d, [])
        for name in CROWD:
            others.append(Rival(race, qol.stack.procs["velocity"], qol.stack.ports["velocity"], name))
            act(race, name, "together", "dockyard", "diplomat")
        wait_for(lambda: all((run_of(race, n) or {}).get("carId", -1) >= 0 for n in CROWD), "eight cars on the map", 60)
        stand = lambda: [r for r in (run_of(race, n) or {} for n in CROWD) if r.get("x") and abs(r["speed"]) < 0.1]
        wait_for(lambda: len(stand()) == len(CROWD), "the seven stand at the start", 30)
        start = {r["carId"]: (r["x"], r["z"]) for r in stand()}                             # (each one's own start place, before anybody drives)
        print("START", json.dumps(start))
        out["with seven"] = frames(race, d, others)
        shot(d, "crowd-" + window)
        if window == "pc":
            out["nobody there"] = nobody_there(race, d, others, start)
        for o in others:
            act(race, o.name, "lobby")
        d.page.wait_for_timeout(12000)
        out["alone again"] = frames(race, d, [])
    finally:
        print(f"CROWD {window} " + json.dumps(out, indent=1))
        for o in others:
            o.close()
        ctx.close()
    assert out["alone again"]["work"] < 1.5 * out["alone"]["work"], "nothing stays behind when they have gone"
    assert out["with seven"]["puffs"] > out["alone"]["puffs"], "they slid beside it"
