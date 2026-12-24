"""The client's world adapter answers exactly as the server's (docs/CARS-PLAN.md § Driving client): for every block
state there is, the collision boxes (in order, to the bit), the surface, the fluid and its height. A driver's simulation
reads the client's blocks and the server's re-simulation reads the server's: one block read differently and an honest
drive is corrected there every time."""
import json

from qol_fixtures import PLAYERS
from stack import STACK

from .carkit import wait

P = (8, 200, 8)          # where the server sets each state in turn (smp-polish "car-blocks")


def client_states(d) -> dict[str, str]:
    out, at, step = {}, 0, 2000
    while True:
        d.g.js("(q) => { window.__smpCarCheckOut = []; window.__smpCarCheck = q; }", [f"blocks {at} {at + step} {P[0]} {P[1]} {P[2]}"])
        wait(lambda: d.g.js("() => (window.__smpCarCheckOut || []).length") >= 1, 60, why="the client never answered")
        text = d.g.js("() => window.__smpCarCheckOut[0].answer")
        assert not text.startswith("error"), text[:300]
        if not text:
            return out
        for line in text.splitlines():
            state, _, rest = line.partition("|")
            out[state] = rest
        at += step


def test_every_block_state_reads_the_same_on_both_sides(cars):
    env = cars
    d = env.player(PLAYERS[0][1])
    file = STACK / "car-blocks.txt"
    told = env.con.test("state", "car-blocks", file, timeout=120)
    server = dict(line.split("|", 1) for line in file.read_text().splitlines())
    assert told["states"] == len(server) > 20000
    client = client_states(d)
    only_server, only_client = sorted(set(server) - set(client)), sorted(set(client) - set(server))
    different = {s: {"server": server[s], "client": client[s]} for s in server if s in client and server[s] != client[s]}
    solid = sum(1 for v in server.values() if int(v.split()[3]) > 0)
    report = {"block states": len(server), "with a collision shape": solid,
              "fluids": sum(1 for v in server.values() if v.split()[1] != "0"),
              "surfaces seen": len({v.split()[0] for v in server.values()}),
              "only on the server": only_server[:20], "only on the client": only_client[:20],
              "answered differently": len(different), "examples": dict(list(different.items())[:12])}
    (STACK / "car-world-parity.json").write_text(json.dumps(report, indent=1))
    print("\nCAR WORLD PARITY " + json.dumps(report, indent=1))
    assert not only_server and not only_client, "the two sides don't know the same block states"
    assert not different, f"{len(different)} block states are read differently"
