"""Stats page feed: smp-polish's snapshot (real vanilla statistics) reaches the gateway, which keeps it for /stats.
The page itself (escaping, ranking, members only) is tested in gateway/tests."""
import json
import time

from qol_fixtures import SEASON0_FIXTURE
import stack as stack_mod


def gateway_snapshot(server, timeout=90):
    f = stack_mod.STACK / f"stats-{server}.json"
    deadline = time.time() + timeout
    while time.time() < deadline:
        if f.exists():
            return json.loads(f.read_text())
        time.sleep(2)
    raise AssertionError(f"no {server} snapshot at the gateway")


def test_the_smp_snapshot_has_real_statistics(qol):
    qol.player("smptester")
    snap = json.loads(qol.con.test("state", "stats-export", "now")["json"])
    me = [p for p in snap["players"] if p["name"] == "smptester"]
    assert me and me[0]["playMinutes"] >= 0 and "deaths" in me[0], snap
    assert snap["server"] == "smp" and snap["length"] > 0
    assert not [p for p in snap["players"] if p["name"].startswith("loadbot")]
    got = gateway_snapshot("smp")                       # sent within the first minute
    assert any(p["name"] == "smptester" for p in got["players"])


def test_season0_numbers_come_from_last_years_players(qol):
    if not SEASON0_FIXTURE.is_dir():
        return
    snap = json.loads(qol.stack.museum.test("state", "stats-export", "now")["json"])
    assert snap["server"] == "museum"
    # the fixture world carries last year's playerdata/stats: real names with real playtime
    assert any(p["playMinutes"] > 0 for p in snap["players"]), snap["players"][:3]
