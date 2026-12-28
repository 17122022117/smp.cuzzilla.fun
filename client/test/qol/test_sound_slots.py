"""All 30 sound slots taken (rain, steps, a crowd): the sounds that matter still play (SmpSounds, Library.webSteal), and nothing
is cut short that shouldn't be. Read from what the page really starts and stops. The edit was lost in the build until
2026-12-28, so before that a shot simply made no sound when every slot was taken.
"""
import pytest

from qol_fixtures import GROUND

ME = "smptester"
X, Z = 1300, 1300
GUN = ("smpguns:ak47/ak47_shoot", 1)
HORN = ("minecraft:event.raid.horn", 64)                # one of four recordings, each some seconds long; its file says volume 0.01, so vanilla plays it at 64
BREACH = ("minecraft:entity.wither.spawn", 0.5)         # a breach charge going off (BaseRaids)
FILL = "minecraft:block.portal.travel"                  # 30 quiet long ones take every slot
SLOTS = 30                                              # Library.STATIC_CHANNEL_COUNT
# every sound the page starts: its length, whether it repeats, and how it ended (by itself, or stopped by the game)
HOOK = """() => { if (window.__slots) return; const all = window.__slots = [], P = AudioBufferSourceNode.prototype, start = P.start, stop = P.stop;
  P.start = function () { const e = {len: this.buffer ? this.buffer.duration : 0, loop: this.loop, ended: false, cut: false}; this.__e = e; all.push(e);
    this.addEventListener('ended', () => { if (!e.cut) e.ended = true; }); return start.apply(this, arguments); };
  P.stop = function () { if (this.__e && !this.__e.ended) this.__e.cut = true; return stop.apply(this, arguments); }; }"""


@pytest.fixture
def ear(qol):
    p = qol.player(ME)
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=6)
    qol.con.run("weather clear")
    qol.con.run(f"gamemode creative {ME}")
    qol.con.run(f"tp {ME} {X}.5 {GROUND} {Z}.5")
    p.grab()                                             # a gesture: sound may play
    p.g.js(HOOK)
    p.page.wait_for_timeout(800)
    quiet(qol, p)
    yield p
    quiet(qol, p)
    qol.con.run("kill @e[tag=slots]")
    qol.con.run(f"gamemode survival {ME}")


def quiet(qol, p):
    qol.con.run(f"stopsound {ME}")
    p.page.wait_for_timeout(700)


def play(qol, sound, volume, times=1):
    for _ in range(times):
        qol.con.run(f"playsound {sound} master {ME} {X} {GROUND} {Z} {volume}")


def heard(p, since=0):
    return p.g.js("(n) => window.__slots.slice(n)", since)


def live(p):
    return [e for e in heard(p) if not e["ended"] and not e["cut"]]


def fill(qol, p):
    """A long quiet sound in every slot that is free. Its length tells it from every other sound."""
    n = len(heard(p))
    play(qol, FILL, 0.15, SLOTS + 6)
    p.page.wait_for_timeout(900)
    assert len(live(p)) >= SLOTS, f"only {len(live(p))} slots taken: nothing tested"
    return heard(p, n)[-1]["len"]


def others(entries, long):
    return [e for e in entries if abs(e["len"] - long) > 0.01]


@pytest.mark.parametrize("sound", [GUN, HORN, BREACH], ids=["gun", "horn", "breach"])
def test_what_matters_plays_with_every_slot_taken(qol, ear, sound):
    play(qol, *sound)                                   # (decoded once: from now on it starts at once)
    ear.g.wait_until(lambda: heard(ear), f"{sound} plays", 8000)
    quiet(qol, ear)
    long = fill(qol, ear)
    n = len(heard(ear))
    play(qol, *sound)
    ear.page.wait_for_timeout(1500)
    new = heard(ear, n)
    assert others(new, long), f"{sound} made no sound: {new}"
    assert not new[-1]["cut"]
    assert len(live(ear)) <= SLOTS


def test_a_footstep_never_ends_a_long_important_sound(qol, ear):
    n = len(heard(ear))
    play(qol, *HORN)
    ear.g.wait_until(lambda: len(heard(ear)) > n, "the horn", 8000)
    horn = lambda: heard(ear)[n]
    assert horn()["len"] > 3.5, horn()
    fill(qol, ear)
    ear.page.wait_for_timeout(1000)                       # two seconds into the horn: steps, and louder things than steps
    play(qol, "minecraft:block.stone.step", 0.15, 10)
    play(qol, "minecraft:block.anvil.land", 0.6, 4)
    ear.page.wait_for_timeout(500)
    assert not horn()["cut"], horn()


def test_repeating_sounds_are_never_cut(qol, ear):
    """A bee's hum (silent while it hangs still): the engine wouldn't start it again, the bee would stay silent."""
    qol.con.run(f"execute in minecraft:overworld run summon bee {X + 2} {GROUND + 1} {Z} {{NoAI:1b,Tags:[slots]}}")
    ear.g.wait_until(lambda: any(e["loop"] for e in live(ear)), "the bee's hum", 15000)
    fill(qol, ear)
    play(qol, *GUN, 40)
    ear.page.wait_for_timeout(900)
    loops = [e for e in heard(ear) if e["loop"]]
    assert loops and not any(e["cut"] for e in loops), loops
