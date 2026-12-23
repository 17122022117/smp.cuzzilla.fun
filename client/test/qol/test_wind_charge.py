"""Wind charges under 1.8 combat (owner 2026-12-22: "wind charges barely push players, why"; docs/COMBAT-PLAN.md) and
harder on other players (owner 2026-12-23: `wind-charge.push-others`, as hard as a self-launch).

Real throws from real browser players in the flat QoL world, measured as vanilla (legacy-combat off, push-others 1 =
vanilla 26.3 + the rest of smp-polish) and with our defaults: the thrower's own launch (straight down at their feet), a
direct hit on another player, and a charge landing at another player's feet; and a TNT blast, which stays vanilla. The
victim's path comes from the position their client reports, sampled every tick; the server's knockback events (SMPCOMBAT
"push", logged at MONITOR = what really went out) say why.
"""
import threading
import time
import uuid

import pytest

from qol_fixtures import ANSI, GROUND, PLAYERS

A, B = PLAYERS[0][1], PLAYERS[1][1]   # thrower, victim
X, Z = 440, 440


@pytest.fixture(scope="module")
def duo(qol):
    a, b = qol.player(A), qol.player(B)
    qol.scene.clear_area(X + 4, Z, r=14, h=30)
    for n in (A, B):
        qol.con.run(f"gamemode survival {n}")
        qol.scene.clear_inv(n)
        qol.con.run(f"effect clear {n}")
        qol.con.run(f"effect give {n} resistance 600 4 true")   # fall damage from the launches: nobody dies mid-module
    return qol, a, b


class Track:
    """Ask for `name`'s position every 50 ms (one console command per tick, not waiting for the answers)."""

    def __init__(self, con, name, seconds=3.0):
        self.con, self.name, self.seconds = con, name, seconds
        self.ids, self.since = [], con.mark
        self.t = threading.Thread(target=self._run, daemon=True)

    def _run(self):
        end = time.time() + self.seconds
        while time.time() < end:
            rid = uuid.uuid4().hex[:10]
            self.ids.append(rid)
            self.con.proc.send(f"smppolish test player {rid} {self.name}")
            time.sleep(0.05)

    def __enter__(self):
        self.t.start()
        return self

    def __exit__(self, *exc):
        self.t.join()
        time.sleep(0.5)

    def path(self):
        import json
        want, out = set(self.ids), []
        for line in self.con.proc.lines[self.since:]:
            line = ANSI.sub("", line)
            i = line.find("SMPTEST ")
            if i >= 0 and line[i + 8:i + 18] in want:
                d = json.loads(line[i + 19:])
                out.append((d["x"], d["y"], d["z"]))
        return out


def summary(path):
    x0, y0, z0 = path[0]
    peak = max(p[1] for p in path) - y0
    x1, _, z1 = path[-1]
    return {"rise": round(peak, 2), "moved": round(((x1 - x0) ** 2 + (z1 - z0) ** 2) ** 0.5, 2)}


def throw_at(qol, d, at, stand, dy):
    """`d` stands at block `stand`, looks at block `at` (dy inside it) and throws one wind charge (real right-click)."""
    qol.scene.clear_inv(d.name)
    qol.scene.give(d.name, "wind_charge", 16)
    d.key("1")
    d.aim(*stand, at=at, stand_y=GROUND, dy=dy)


def settle(qol, name, x, z):
    qol.scene.tp(name, x + 0.5, GROUND, z + 0.5)
    qol.con.run("kill @e[type=wind_charge]")
    time.sleep(1.2)          # down, still, and out of any hurt window


def measure(qol, a, b, case):
    """One throw; returns the victim's (or for 'self' the thrower's) rise/move + the pushes the server sent."""
    victim = b if case != "self" else a
    if case == "self":
        throw_at(qol, a, (X, GROUND - 1, Z), (X, GROUND, Z), dy=1.0)
        qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 90")   # straight down at their own feet
        time.sleep(0.5)
    else:
        settle(qol, B, X + 4, Z)
        qol.con.run(f"tp {B} {X + 4.5} {GROUND} {Z + 0.5} 90 0")   # facing the thrower, standing still
        # direct: at B's chest; feet: the ground half a block in front of B (the charge doesn't touch B)
        target, dy = ((X + 4, GROUND, Z), 1.1) if case == "direct" else ((X + 3, GROUND - 1, Z), 1.0)
        throw_at(qol, a, target, (X, GROUND, Z), dy)
        time.sleep(0.6)
    since = qol.con.mark
    with Track(qol.con, victim.name) as t:
        time.sleep(0.15)
        a.use()
    out = summary(t.path())
    out["pushes"] = [p for p in qol.con.logs("SMPCOMBAT", since) if p["event"] == "push" and p["victim"] == victim.name]
    return out


def strength(p):
    return sum(c * c for c in p["push"]) ** 0.5


VANILLA = {"legacy-combat.enabled": False, "wind-charge.push-others": 1}
PUSH_OTHERS = 1.6        # smp/polish config.yml wind-charge.push-others


@pytest.mark.parametrize("case", ["self", "direct", "feet"])
def test_wind_charges_push_others_as_hard_as_a_self_launch(duo, case):
    """Vanilla 26.3, measured 2026-12-22 (4 throws each): self 6.1 blocks up (burst push 1.09 straight up); direct hit
    2.6-4.5 back / 3.5-4.4 up (hit push 0.40 back + 0.44 up, burst ~0.36 back + ~0.50 up = 0.62), at the feet ~2.3
    back / ~1.6 up (burst ~0.41 + ~0.57 = 0.70). Owner 12-23: someone else's burst throws you about as hard as your own
    launch: x1.6 (~1.0-1.1 at close range), same direction, same fall-off; the thrower's own launch stays vanilla. The
    spread is the throw's own inaccuracy, so the other-player cases compare the pushes, the paths only loosely."""
    qol, a, b = duo
    with qol.override(VANILLA):
        time.sleep(1)
        van = measure(qol, a, b, case)
    time.sleep(1)
    old = measure(qol, a, b, case)
    short = {k: (v["rise"], v["moved"], [(p["cause"], p["by"], [round(c, 3) for c in p["push"]], p["cancelled"]) for p in v["pushes"]])
             for k, v in (("vanilla", van), ("ours", old))}
    print(f"\nWIND {case}: {short}")
    vb = [p for p in van["pushes"] if p["cause"] == "EXPLOSION"]
    ob = [p for p in old["pushes"] if p["cause"] == "EXPLOSION"]
    assert vb and not any(p["cancelled"] for p in vb), f"vanilla baseline: {short}"
    assert ob and not any(p["cancelled"] for p in ob), f"the burst's push went out under 1.8: {short}"
    if case == "self":
        assert strength(ob[0]) == pytest.approx(strength(vb[0]), rel=0.15), f"own launch as strong as vanilla: {short}"
        assert van["rise"] > 4, f"vanilla launch: {short}"
        assert old["rise"] == pytest.approx(van["rise"], rel=0.15), f"as high as vanilla: {short}"
        return
    v, o = vb[0]["push"], ob[0]["push"]
    assert strength(ob[0]) == pytest.approx(PUSH_OTHERS * strength(vb[0]), rel=0.2), f"x{PUSH_OTHERS} vanilla's burst: {short}"
    assert 0.9 < strength(ob[0]) < 1.3, f"about a self-launch's 1.09: {short}"
    cos = sum(x * y for x, y in zip(v, o)) / (strength(vb[0]) * strength(ob[0]))
    assert o[0] > 0.15 and o[1] > 0.3 and cos > 0.95, f"away from the burst (+x) and up, like vanilla's: {short}"
    if case == "direct":
        hurt = [p for p in old["pushes"] if p["cause"] == "ENTITY_ATTACK"]
        assert hurt and hurt[0]["push"][0] == pytest.approx(0.4, abs=0.03) and hurt[0]["push"][1] == pytest.approx(0.44, abs=0.03), \
            f"the hit's own push: 1.8 = vanilla here (0.4 away, 0.4 up from standing): {short}"
    floor = {"direct": (4.5, 3.0), "feet": (3.0, 2.5)}[case]
    assert old["rise"] > floor[0] and old["moved"] > floor[1], f"thrown (vanilla this run: {van['rise']} up, {van['moved']} back): {short}"
    assert old["rise"] > van["rise"], f"higher than vanilla: {short}"


def test_a_harder_throw_still_takes_vanilla_fall_damage(duo):
    """Vanilla only counts the fall below where a wind charge's burst hit you (ServerPlayer.onExplosionHit: impulse from
    a WIND_CHARGE): thrown x1.6 higher on flat ground, B still lands without a scratch. No resistance this time."""
    qol, a, b = duo
    qol.con.run(f"effect clear {B}")
    qol.con.run(f"effect give {B} instant_health 1 4 true")
    time.sleep(0.5)
    try:
        assert qol.con.player(B)["health"] == 20
        got = measure(qol, a, b, "feet")
        time.sleep(2)
        hp = qol.con.player(B)["health"]
        print(f"\nWIND fall: {got['rise']} up, {got['moved']} back, health {hp}")
        assert got["pushes"] and got["rise"] > 2.5, f"thrown well above vanilla's ~1.6: {got}"
        assert hp == 20, f"no fall damage landing back on the ground it was hit on (vanilla's rule): {hp} {got}"
    finally:
        qol.con.run(f"effect give {B} resistance 600 4 true")


def tnt_push(qol, b, x, z):
    """A TNT going off 1.5 blocks in front of B (fresh ground each time: the crater would change the next one)."""
    qol.scene.clear_area(x, z, r=5, h=10)
    settle(qol, B, x, z)
    qol.con.run(f"tp {B} {x + 0.5} {GROUND} {z + 0.5} 90 0")
    time.sleep(0.5)
    since = qol.con.mark
    qol.con.run(f"summon tnt {x - 1} {GROUND} {z + 0.5} {{fuse:0}}")
    time.sleep(1.5)
    return [p for p in qol.con.logs("SMPCOMBAT", since) if p["event"] == "push" and p["victim"] == B and p["cause"] == "EXPLOSION"]


def test_tnt_pushes_like_vanilla(duo):
    """Only wind charges got stronger: a TNT blast pushes exactly as hard with push-others 1.6 as with 1."""
    qol, a, b = duo
    with qol.override({"wind-charge.push-others": 1}):
        time.sleep(1)
        van = tnt_push(qol, b, X + 4, Z + 30)
    ours = tnt_push(qol, b, X + 4, Z + 50)
    print(f"\nTNT: vanilla {van}, ours {ours}")
    assert van and ours and van[0]["by"] == ours[0]["by"] == "tnt", (van, ours)
    assert strength(van[0]) > 0.3, f"a real blast push: {van}"
    for vv, oo in zip(van[0]["push"], ours[0]["push"]):
        assert oo == pytest.approx(vv, abs=0.02), (van, ours)
