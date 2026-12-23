"""/trade and a server stop (the owner restarts the server while two friends have a trade open): both offers sit in the
trade screens, not in anyone's inventory. A disabling plugin gets no close events, so nothing handed them back."""
import time

from qol_fixtures import GROUND, Box

from .test_trade import A, B, C, X, Z, offer_from_hotbar, start, two  # noqa: F401 - `two` is the fixture

AREA = Box(X - 45, GROUND - 3, Z - 12, X + 45, GROUND + 8, Z + 12)


def count(qol, name, item):
    return sum(v["amount"] for v in qol.con.inv(name)["slots"].values() if v["type"] == item)


def test_a_server_stop_with_a_trade_open_returns_both_offers(qol, two):
    pa, pb = two
    qol.con.clock(60)          # test_trade.py's last test ends mid-fight, just after a request: neither holds a trade back here
    qol.con.run(f"item replace entity {A} hotbar.0 with diamond 5")
    qol.con.run(f"item replace entity {B} hotbar.0 with emerald 3")
    start(qol, pa, pb)
    offer_from_hotbar(pa)
    offer_from_hotbar(pb)
    time.sleep(0.8)
    assert count(qol, A, "diamond") == 0 and count(qol, B, "emerald") == 0, "both offers are in the trade screens"
    qol.restart_server()                                    # a real stop: offers on the screens, nobody ready
    for n in (A, B, C):
        qol.player(n)
    assert count(qol, A, "diamond") == 5, f"{A}'s offer came back: {qol.con.inv(A)}"
    assert count(qol, B, "emerald") == 3, f"{B}'s offer came back: {qol.con.inv(B)}"
    totals = qol.ledger(AREA).totals()
    assert totals.get("diamond", 0) == 5 and totals.get("emerald", 0) == 3, f"exactly once: {totals}"
