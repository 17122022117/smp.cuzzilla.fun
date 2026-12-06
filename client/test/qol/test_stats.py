"""Stats page feed: smp-polish's snapshot (real vanilla statistics) reaches the gateway, which keeps it for /stats.
The page itself (escaping, ranking, members only) is tested in gateway/tests."""
import json
import time

from qol_fixtures import SEASON0_FIXTURE
import stack as stack_mod


def gateway_snapshot(server, timeout=90, until=lambda snap: True):
    """The gateway's newest snapshot for `server` that satisfies `until` (an older file may predate the test)."""
    f = stack_mod.STACK / f"stats-{server}.json"
    deadline = time.time() + timeout
    snap = None
    while time.time() < deadline:
        if f.exists():
            try:
                snap = json.loads(f.read_text())
            except ValueError:
                snap = None
            if snap is not None and until(snap):
                return snap
        time.sleep(2)
    raise AssertionError(f"no matching {server} snapshot at the gateway (last: {snap})")


def test_the_smp_snapshot_has_real_statistics(qol):
    qol.player("smptester")
    snap = json.loads(qol.con.test("state", "stats-export", "now")["json"])
    me = [p for p in snap["players"] if p["name"] == "smptester"]
    assert me and me[0]["playMinutes"] >= 0 and "deaths" in me[0], snap
    assert snap["server"] == "smp" and snap["length"] > 0
    assert not [p for p in snap["players"] if p["name"].startswith("loadbot")]
    got = gateway_snapshot("smp", until=lambda s: any(p["name"] == "smptester" for p in s["players"]))
    assert got["server"] == "smp"


def test_season0_numbers_come_from_last_years_players(qol):
    if not SEASON0_FIXTURE.is_dir():
        return
    snap = json.loads(qol.stack.museum.test("state", "stats-export", "now")["json"])
    assert snap["server"] == "museum"
    # the fixture world carries last year's playerdata/stats: real names with real playtime
    assert any(p["playMinutes"] > 0 for p in snap["players"]), snap["players"][:3]
