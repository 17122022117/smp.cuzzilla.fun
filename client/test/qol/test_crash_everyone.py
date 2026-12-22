"""A crash of the smp with several friends online (kill -9: the OOM killer, a power cut of the container). Velocity
makes up a kick reason for whoever it was talking to at that moment ("internal server connection error"); the others
just lose the connection. smp-return once took the made-up reason for a real kick: with three players on, one or two
were thrown out to a disconnect screen while the rest waited in the limbo (seen again 2026-12-22 in a three-player run
on a jar from before the fix). Nobody may be dropped: everyone waits in the limbo and is pulled back by smp-return."""
from .test_trade import A, B, C, two  # noqa: F401 - `two` is the fixture (it boots A and B)


def test_a_crash_with_three_players_on_drops_nobody(qol, two):
    for n in (A, B, C):
        qol.player(n)
    vel = qol.stack.procs["velocity"]
    since = len(vel.lines)
    qol.restart_server(hard=True)             # raises when not every player is back on the smp
    lines = vel.lines[since:]
    dropped = [l for l in lines if "disconnecting instead of the waiting room" in l]
    assert not dropped, f"a crash was treated as a kick: {dropped}"
    for n in (A, B, C):
        assert any(f"smp-return: {n} is back on smp" in l for l in lines), f"{n} was not pulled back: {lines[-12:]}"
        p = qol.player(n)
        assert p.g.in_world, f"{n} is not in the world after the crash: {p.g.screens[-4:]}"
