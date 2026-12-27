"""Chest shops, the experience (docs/CHEST-SHOPS-PLAN.md § 3; smp-polish ShopUx, ShopDisplays, ShopNotes, ShopDirectory).

Real browser players do everything a player does: place a chest, right-click it with a Shop Sign, pick the kind, tap the
items, set the sliders, stock the shop, buy from it, sell to it, browse a showcase, change the settings, close it. Every
action counts the items before and after with worker A's full-fingerprint ledger (`shop-fp-ledger`: players and cursors,
every shop's stock + till + sign + arriving, every body): nothing appears or vanishes and no display copy escapes. After every step the floating display and the look-at panel must say what the
shop really holds (`shops-displays`, `shops-look` against the core's own view).

Dialog buttons and sliders are found by their captions in the client's widget probe (window.__smpHud.widgets, GUI px),
then clicked with the real mouse: the dialog layout can change without breaking a test.
"""
import json
import time

import pytest

from qol_fixtures import GROUND, Box, chat_lines

from .test_shops_core import conserved, fp

X, Z = 1300, 700                    # own chunks: nothing else in the suite is out here
A, B, C = "smptester", "smpalt", "smpthird"         # A owns shops, B buys, C stays away (offline summary, /shops)
AREA = Box(X - 16, GROUND - 3, Z - 16, X + 16, GROUND + 8, Z + 16)
SHOP = (X, GROUND, Z)
SHOP2 = (X + 4, GROUND, Z)
ROWS = 6                            # every shop menu: 6 rows (5 + the button row)
HOT = ROWS * 9 + 27                 # hotbar 0 in a 6-row menu
MAIN = ROWS * 9                     # main inventory row 1, slot 0 in a 6-row menu
B_STOCK, B_TILL, B_PAGE, B_SETTINGS, B_STATUS, B_STRAYS, B_CLOSE = 45, 46, 47, 49, 50, 51, 53


# --------------------------------------------------------------------------------------------------- fixtures
@pytest.fixture
def shops(qol):
    for n in (A, B, C):
        qol.player(n)
    qol.con.test("reset", "shops-ux")
    qol.con.test("reset", "shops")
    qol.scene.clear_area(X, Z, r=16)
    qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..40]")
    for n in (A, B, C):
        p = qol.player(n)
        close_dialog(p)
        p.close_any_screen()
        qol.scene.clear_inv(n)
        qol.con.food(n, 20)
        qol.con.run(f"gamemode survival {n}")
    qol.con.run(f"tp {C} {X - 60.5} {GROUND} {Z + 0.5}")
    qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z + 8.5}")         # parked: never where A places or aims
    yield qol.player(A), qol.player(B)
    for n in (A, B):
        close_dialog(qol.player(n))
        qol.player(n).close_any_screen()
    qol.con.test("reset", "shops-ux")
    qol.con.test("reset", "shops")
    qol.scene.clear_area(X, Z, r=16)


# --------------------------------------------------------------------------------------------------- probes
def ux(qol, name):
    return qol.con.test("state", "shops-ux", name)


def displays(qol):
    return qol.con.test("state", "shops-displays")


def look(qol, name, at=SHOP):
    return qol.con.test("state", "shops-look", name, *at)["lines"]


def msgs(qol, mark, to=None, key=None):
    return [m for m in qol.con.logs("SMPMSG", mark) if (to is None or m["to"] == to) and (key is None or m["key"] == key)]


def runs(qol, mark, kind=None):
    return [l for l in qol.con.logs("SMPSHOPUX", mark) if l.get("event") == "run" and (kind is None or l["kind"] == kind)]


def inv_count(qol, name, kind):
    return sum(v["amount"] for v in qol.con.inv(name)["slots"].values() if v["type"] == kind)


def stock(qol, name, slot, item, count=1):
    qol.con.run(f"item replace entity {name} {slot} with {item} {count}")


def hud(p):
    raw = p.g.js("() => window.__smpHud || '{}'")
    return json.loads(raw) if isinstance(raw, str) else (raw or {})


def widgets(p, timeout=8):
    """The open screen's widgets (label, GUI rect). The probe is published every few frames: wait for a fresh list."""
    deadline = time.time() + timeout
    ws = []
    while time.time() < deadline:
        ws = hud(p).get("widgets") or []
        if ws:
            return ws
        p.page.wait_for_timeout(200)
    return ws


def find(p, pred, timeout=10):
    deadline = time.time() + timeout
    ws = []
    while time.time() < deadline:
        ws = widgets(p)
        w = next((x for x in ws if pred(x["label"].lower())), None)
        if w:
            return w
        p.page.wait_for_timeout(250)
    p.screenshot(f"fail-{p.name}-widget-{int(time.time())}")
    raise AssertionError(f"{p.name}: no widget matching; have {[x['label'] for x in ws]}; screens {p.g.screens[-4:]}")


TOP = 34                             # GUI px at the top of a dialog: its title
FOOTER_LABELS = {"open shop", "cancel", "save", "back", "close shop"}   # our dialogs' fixed footer buttons


def visible(p, pred, footer_button=False):
    """The widget, scrolled into the dialog's visible body first, with a rect that held still for two reads. The probe's
    rects of rows never scrolled into view are stale, and a click on a body row that overlaps the fixed footer lands on a
    footer button (seen: a slider click pressed "open shop"). Footer buttons themselves are always visible."""
    _, _, gw, gh = p.gui()
    w = None
    for _ in range(14):
        w = find(p, pred)
        p.page.wait_for_timeout(300)
        ws = widgets(p)
        again = next((x for x in ws if x["label"] == w["label"] and x["x"] == w["x"]), None)
        if again != w:
            continue                                      # still laying out / scrolling: read again
        if footer_button:
            return w                                      # the fixed footer row: always where it says
        footer_top = min((x["y"] for x in ws if x["y"] >= gh - 40 and x["label"].lower() in FOOTER_LABELS), default=gh)
        if w["y"] >= TOP and w["y"] + w["h"] < footer_top:
            return w
        p.page.mouse.move(*p.gui_xy(gw / 2, gh / 2))
        p.page.mouse.wheel(0, 60 if w["y"] + w["h"] >= footer_top else -60)
        p.page.wait_for_timeout(400)
    raise AssertionError(f"{p.name}: couldn't get {w} into view")


def press(p, label, exact=False):
    """Click the dialog button whose caption is `label` (or starts with it)."""
    w = visible(p, (lambda s: s == label) if exact else (lambda s: s.startswith(label)), footer_button=label in FOOTER_LABELS)
    p.click(p.gui_xy(w["x"] + w["w"] / 2, w["y"] + w["h"] / 2))
    return w


def slide(p, prefix, value, lo, hi):
    """Set a dialog slider ("per sale: 1") to `value` by clicking where that value sits (a vanilla slider maps x+4 ..
    x+w-4 onto lo..hi), correcting by the reading until the caption says so."""
    w = visible(p, lambda s: s.startswith(prefix))
    span = (w["w"] - 8) / max(1, hi - lo)
    gx = w["x"] + 4 + (value - lo) * span
    cur = w["label"]
    for _ in range(6):
        p.click(p.gui_xy(gx, w["y"] + w["h"] / 2))
        p.page.wait_for_timeout(300)
        cur = find(p, lambda s: s.startswith(prefix))["label"]
        n = int(cur.rsplit(":", 1)[1].strip())
        if n == value:
            return
        gx += (value - n) * span
    raise AssertionError(f"{p.name}: slider {prefix} stuck at {cur}, wanted {value}")


def close_dialog(p):
    if p.g.screens and "Dialog" in p.g.screens[-1]:
        p.close_screen()


def wait_screen(p, part, n, timeout=20):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if any(part in s for s in p.g.screens[n:]):
            return
        p.page.wait_for_timeout(100)                       # (not time.sleep: the page's messages only arrive while it is asked)
    p.screenshot(f"fail-{p.name}-{part}-{int(time.time())}")
    raise AssertionError(f"{p.name}: no {part} screen; screens {p.g.screens[-6:]}")


def wait(pred, what, timeout=10):
    deadline = time.time() + timeout
    while time.time() < deadline:
        v = pred()
        if v:
            return v
        time.sleep(0.2)
    raise AssertionError(f"timed out: {what}")


# --------------------------------------------------------------------------------------------------- actions
def place_chest(qol, p, at=SHOP, block="chest"):
    """`p` places a chest from hotbar 0 on the ground at `at` (a real placement: the core records the placer)."""
    x, y, z = at
    stock(qol, p.name, "hotbar.0", block, 1)
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with {block} 1")
    p.aim(x - 2, y, z, at=(x, y - 1, z), dy=0.9)
    for _ in range(2):
        p.use()
        if wait(lambda: qol.con.block(x, y, z).get("type", "").endswith(block), "placed", timeout=5):
            break
    assert qol.con.block(x, y, z)["type"].endswith(block), qol.con.block(x, y, z)
    # a slow client can hold the click long enough to repeat it (vanilla): with an empty hand that opens the new chest
    p.close_any_screen()


def right_click(qol, p, at=SHOP, from_east=None):
    """The owner comes from the west, everyone else from the east: two players on one spot block each other's aim."""
    x, y, z = at
    if from_east is None:
        from_east = p.name != A
    p.aim(x + 2 if from_east else x - 2, y, z, at=at, dy=0.5)
    p.use()


def setup_shop(qol, p, kind, sell_slot=None, pay=None, pay_slot=None, amount=1, price=1, location=True, at=SHOP):
    """The whole setup flow: sign in hand → right-click the chest → kind → picker taps → sliders → open shop.
    `sell_slot`/`pay_slot`: hotbar index of the item to tap in the picker; `pay`: a currency button (row 2) instead."""
    qol.con.run(f"item replace entity {p.name} hotbar.0 with air")
    qol.con.test("state", "shop-sign", p.name)           # A's hook: into the first free slot = hotbar 0
    p.key("1")                                            # hold the sign
    p.page.wait_for_timeout(300)
    n = len(p.g.screens)
    mark = qol.con.mark
    right_click(qol, p, at)
    wait_screen(p, "Dialog", n, timeout=30)
    assert [l for l in qol.con.logs("SMPSHOPUX", mark) if l.get("event") == "setup-kind"], qol.con.logs("SMPSHOPUX", mark)
    n = len(p.g.screens)
    press(p, kind, exact=True)
    wait_screen(p, "ContainerScreen", n)
    if kind != "showcase":
        p.click_until(p.container_slot_xy(3, 27 + 27 + sell_slot), lambda: ux(qol, p.name)["menu"] == "PICK" and
                      any(s["slot"] == 0 and s.get("marked") for s in ux(qol, p.name).get("slots", [])))
    n = len(p.g.screens)
    if pay is not None:
        p.click(p.container_slot_xy(3, 9 + pay))
    else:
        p.click(p.container_slot_xy(3, 27 + 27 + pay_slot))
    wait_screen(p, "Dialog", n)
    if kind != "showcase":
        slide(p, "per sale" if kind == "sell" else "you buy per sale", min(amount, 64), 1, 64)
    slide(p, "price" if kind != "showcase" else "starting price", min(price, 64), 1, 64)
    if not location:
        press(p, "show where it is")
    p.screenshot(f"shops-terms-{kind}")
    n = len(p.g.screens)
    mark = qol.con.mark
    press(p, "open shop", exact=True)
    wait_screen(p, "ContainerScreen", n)
    r = runs(qol, mark, "SETUP")
    assert r and r[-1]["ok"], (r, qol.con.logs("SMPMSG", mark))
    return "sign"


def expected_left(d):
    """What the display must say is left, worked out here from the core's raw numbers (not from the plugin's text code)."""
    if d["kind"] == "SELL":
        return d["stock"] // d["amount"]
    if d["kind"] == "SHOWCASE":
        return d["listings"]
    return None                                           # buy: room/budget, checked per test


def assert_displays_match(qol, name=B):
    """Each floating display and the look-at panel say what the shop really holds (the core's view)."""
    shown = displays(qol)
    assert shown, "no shop displays at all"
    for sid, d in shown.items():
        assert not d["persistent"], "shop displays are never saved with the chunk"
        assert d["marked"], "the floating item is a marked display copy"
        top, bottom = d["text"].split("\n", 1)
        n = expected_left(d)
        if d["kind"] == "SHOWCASE":
            assert top == f"showcase · {n} item" + ("" if n == 1 else "s"), d
        if d["frozen"]:
            assert bottom.startswith("closed for a moment"), d
        elif d["paused"]:
            assert bottom.startswith("paused"), d
        elif n == 0:
            assert bottom.startswith("sold out"), d
        elif d["kind"] == "SELL":
            assert bottom.startswith(f"{n} left"), d
        if d["arriving"]:
            assert f"+{d['arriving']} arriving" in bottom, d
        lines = look(qol, name, (d["x"], d["y"], d["z"]))
        assert lines and lines[0].endswith(top) and lines[1].startswith(bottom), (lines, d["text"])


def owner_tab(qol, p, slot, tab):
    """A tab button of the owner menu (not a request: the menu redraws)."""
    p.click_until(p.container_slot_xy(ROWS, slot), lambda: ux(qol, p.name).get("tab") == tab)


def owner_tap(qol, p, slot, button="left"):
    mark = qol.con.mark
    p.click(p.container_slot_xy(ROWS, slot), button=button)
    wait(lambda: runs(qol, mark), "a request after the tap", timeout=6)
    return runs(qol, mark)[-1]


# --------------------------------------------------------------------------------------------------- tests
def test_a_sell_shop_is_set_up_stocked_and_its_display_follows_the_stock(qol, shops):
    pa, pb = shops
    place_chest(qol, pa)
    stock(qol, A, "hotbar.1", "oak_log", 64)
    stock(qol, A, "hotbar.2", "oak_log", 32)
    before = fp(qol)
    sign = setup_shop(qol, pa, "sell", sell_slot=1, pay=1, amount=4, price=2)     # pay: emerald (2nd currency)
    st = ux(qol, A)
    assert st["menu"] == "OWNER" and st["tab"] == "STOCK", st
    assert all(s["marked"] for s in st["slots"]), "every icon in a shop menu is a marked display copy"
    before = conserved(qol, before, {"oak_sign": 1})      # the test gave the sign; it now sits in the shop (A counts it)
    # stock: tap the logs in your own inventory (two taps, two stacks)
    r = owner_tap(qol, pa, HOT + 1)
    assert r["ok"] and r["kind"] == "STOCK_IN", r
    r = owner_tap(qol, pa, HOT + 2)
    assert r["ok"], r
    assert inv_count(qol, A, "oak_log") == 0
    conserved(qol, before)
    wait(lambda: any("24 left" in d["text"] for d in displays(qol).values()), "display says 24 left")
    assert_displays_match(qol)
    # take half a stack back out (right-click), then put it back
    r = owner_tap(qol, pa, 0, button="right")
    assert r["ok"] and r["kind"] == "STOCK_OUT", r
    assert inv_count(qol, A, "oak_log") == 32
    assert_displays_match(qol)
    owner_tap(qol, pa, HOT)
    conserved(qol, before)
    assert_displays_match(qol)
    qol.brand.assert_ok(msgs(qol, 0))


def test_buy_1_then_buy_max_the_dialog_comes_back_with_new_numbers(qol, shops):
    pa, pb = shops
    place_chest(qol, pa)
    stock(qol, A, "hotbar.1", "oak_log", 64)
    setup_shop(qol, pa, "sell", sell_slot=1, pay=1, amount=4, price=2)
    owner_tap(qol, pa, HOT + 1)
    pa.close_any_screen()
    qol.con.run(f"tp {A} {X - 8.5} {GROUND} {Z + 0.5}")
    stock(qol, B, "hotbar.0", "emerald", 7)
    before = fp(qol)
    n = len(pb.g.screens)
    right_click(qol, pb)
    wait_screen(pb, "Dialog", n, timeout=30)
    assert find(pb, lambda s: s == "buy 1")
    find(pb, lambda s: s == "buy max (3)")                # 7 emeralds / 2 = 3 sales
    mark = qol.con.mark
    press(pb, "buy 1", exact=True)
    wait(lambda: runs(qol, mark, "BUY"), "a buy")
    assert inv_count(qol, B, "oak_log") == 4 and inv_count(qol, B, "emerald") == 5
    find(pb, lambda s: s == "buy max (2)")                # the dialog is back, updated
    press(pb, "buy max", exact=False)
    wait(lambda: len(runs(qol, mark, "BUY")) == 2, "the second buy")
    assert inv_count(qol, B, "oak_log") == 12 and inv_count(qol, B, "emerald") == 1
    conserved(qol, before)
    find(pb, lambda s: s == "cancel")
    assert not any(w["label"].lower().startswith("buy") for w in widgets(pb)), "can't pay any more: no buy buttons"
    press(pb, "cancel", exact=True)
    assert_displays_match(qol)
    # the owner hears about it once, batched
    qol.con.test("state", "shops-flush")
    lines = msgs(qol, mark, A, "shops-ux-sales")
    assert len(lines) == 1 and "4 sales" not in lines[0]["plain"] and "3 sales" in lines[0]["plain"], lines
    qol.brand.assert_ok(msgs(qol, mark))


def test_a_buy_shop_pays_sellers_out_of_its_budget(qol, shops):
    pa, pb = shops
    place_chest(qol, pa)
    stock(qol, A, "hotbar.1", "wheat", 1)
    stock(qol, A, "hotbar.2", "emerald", 10)
    setup_shop(qol, pa, "buy", sell_slot=1, pay_slot=2, amount=16, price=1)
    mark = qol.con.mark
    owner_tab(qol, pa, B_TILL, "TILL")                    # the till tab = the budget
    r = owner_tap(qol, pa, HOT + 2)
    assert r["ok"] and r["kind"] == "TILL_IN", r
    pa.close_any_screen()
    stock(qol, B, "hotbar.0", "wheat", 40)
    before = fp(qol)
    n = len(pb.g.screens)
    right_click(qol, pb)
    wait_screen(pb, "Dialog", n, timeout=30)
    press(pb, "sell max", exact=False)
    wait(lambda: runs(qol, mark, "SELL_TO_SHOP"), "a sale to the shop")
    assert inv_count(qol, B, "wheat") == 8 and inv_count(qol, B, "emerald") == 2
    conserved(qol, before)
    close_dialog(pb)
    assert_displays_match(qol)


def test_a_showcase_lists_each_item_with_its_price_and_sells_the_exact_one(qol, shops):
    pa, pb = shops
    place_chest(qol, pa)
    stock(qol, A, "hotbar.1", "diamond", 5)
    qol.con.run(f'item replace entity {A} hotbar.2 with diamond_sword[enchantments={{"minecraft:sharpness":5}}] 1')
    qol.con.run(f'item replace entity {A} hotbar.3 with diamond_sword 1')
    setup_shop(qol, pa, "showcase", pay_slot=1, price=3)
    owner_tap(qol, pa, HOT + 2)
    owner_tap(qol, pa, HOT + 3)
    pa.close_any_screen()
    stock(qol, B, "hotbar.0", "diamond", 3)
    before = fp(qol)
    n = len(pb.g.screens)
    right_click(qol, pb)
    wait_screen(pb, "ContainerScreen", n, timeout=30)
    st = ux(qol, B)
    assert st["menu"] == "BROWSE" and len([s for s in st["slots"] if s["slot"] < 45]) == 2, st
    n = len(pb.g.screens)
    pb.click(pb.container_slot_xy(ROWS, 0))               # the enchanted one (slot order)
    wait_screen(pb, "Dialog", n)
    mark = qol.con.mark
    press(pb, "buy", exact=True)
    wait(lambda: runs(qol, mark, "BUY"), "the showcase buy")
    inv = qol.con.inv(B)["slots"]
    swords = [v for v in inv.values() if v["type"] == "diamond_sword"]
    assert len(swords) == 1 and "sharpness" in json.dumps(swords[0]).lower(), swords
    conserved(qol, before)
    assert_displays_match(qol)


def test_the_price_changes_under_an_open_dialog_and_the_buyer_sees_the_new_terms(qol, shops):
    pa, pb = shops
    place_chest(qol, pa)
    stock(qol, A, "hotbar.1", "oak_log", 64)
    setup_shop(qol, pa, "sell", sell_slot=1, pay=1, amount=4, price=2)
    owner_tap(qol, pa, HOT + 1)
    stock(qol, B, "hotbar.0", "emerald", 10)
    n = len(pb.g.screens)
    right_click(qol, pb)
    wait_screen(pb, "Dialog", n, timeout=30)
    # the owner raises the price meanwhile (settings dialog)
    n = len(pa.g.screens)
    pa.click(pa.container_slot_xy(ROWS, B_SETTINGS))
    wait_screen(pa, "Dialog", n)
    slide(pa, "price", 5, 1, 64)
    n = len(pa.g.screens)
    press(pa, "save", exact=True)
    wait_screen(pa, "ContainerScreen", n)
    before = fp(qol)
    mark = qol.con.mark
    press(pb, "buy 1", exact=True)
    r = wait(lambda: runs(qol, mark, "BUY"), "the stale buy")
    assert not r[-1]["ok"] and "price" in r[-1]["key"], r
    conserved(qol, before)                          # nothing moved on the old terms
    find(pb, lambda s: s == "buy max (2)")                # the new dialog: 10 / 5
    close_dialog(pb)


def test_closing_with_a_full_inventory_moves_nothing_then_closes_exactly(qol, shops):
    pa, pb = shops
    place_chest(qol, pa)
    stock(qol, A, "hotbar.1", "oak_log", 64)
    setup_shop(qol, pa, "sell", sell_slot=1, pay=1, amount=1, price=1)
    owner_tap(qol, pa, HOT + 1)
    for i in range(36):
        stock(qol, A, f"{'hotbar' if i < 9 else 'inventory'}.{i if i < 9 else i - 9}", "cobblestone", 64)
    before = fp(qol)
    n = len(pa.g.screens)
    pa.click(pa.container_slot_xy(ROWS, B_CLOSE))
    wait_screen(pa, "Dialog", n)
    mark = qol.con.mark
    n = len(pa.g.screens)
    press(pa, "close shop", exact=True)
    wait_screen(pa, "ContainerScreen", n)
    r = runs(qol, mark, "CLOSE")
    assert r and not r[-1]["ok"] and r[-1]["key"] == "shop-no-room", r       # all or nothing (A's rule)
    assert msgs(qol, mark, A, "shop-no-room"), "the owner is told why"
    assert inv_count(qol, A, "cobblestone") == 36 * 64 and inv_count(qol, A, "oak_log") == 0
    assert len(displays(qol)) == 1, "the shop is still there, display and all"
    conserved(qol, before)
    pa.close_any_screen()
    qol.scene.clear_inv(A)
    before = fp(qol)
    n = len(pa.g.screens)
    right_click(qol, pa)
    wait_screen(pa, "ContainerScreen", n)
    n = len(pa.g.screens)
    pa.click(pa.container_slot_xy(ROWS, B_CLOSE))
    wait_screen(pa, "Dialog", n)
    mark = qol.con.mark
    press(pa, "close shop", exact=True)
    wait(lambda: msgs(qol, mark, A, "shops-ux-closed"), "closed")
    assert inv_count(qol, A, "oak_log") == 64 and inv_count(qol, A, "oak_sign") == 1, "the stock and the sign came back"
    conserved(qol, before)
    assert not displays(qol), "the display went with the shop"


def test_an_offline_owner_gets_one_summary_on_join(qol, shops):
    pa, pb = shops
    place_chest(qol, pa)
    stock(qol, A, "hotbar.1", "oak_log", 64)
    setup_shop(qol, pa, "sell", sell_slot=1, pay=1, amount=1, price=1)
    owner_tap(qol, pa, HOT + 1)
    pa.close_any_screen()
    qol.forget(A)                                         # A leaves
    stock(qol, B, "hotbar.0", "emerald", 3)
    n = len(pb.g.screens)
    right_click(qol, pb)
    wait_screen(pb, "Dialog", n, timeout=30)
    press(pb, "buy max", exact=False)
    time.sleep(1.0)
    close_dialog(pb)
    qol.con.test("state", "shops-flush")
    mark = qol.con.mark
    qol.player(A)                                         # back
    got = wait(lambda: msgs(qol, mark, A, "shops-ux-away-tills") or msgs(qol, mark, A, "shops-ux-away"), "the summary", timeout=20)
    assert len(got) == 1 and "3 sales in 1 shop" in got[0]["plain"], got
    time.sleep(6)
    assert len(msgs(qol, mark, A, "shops-ux-away-tills") + msgs(qol, mark, A, "shops-ux-away")) == 1, "once"


def test_the_directory_and_the_maps_list_located_shops_and_never_hidden_ones(qol, shops):
    pa, pb = shops
    place_chest(qol, pa)
    place_chest(qol, pa, at=SHOP2)
    stock(qol, A, "hotbar.1", "oak_log", 64)
    stock(qol, A, "hotbar.2", "cobblestone", 64)
    setup_shop(qol, pa, "sell", sell_slot=1, pay=1, amount=4, price=2)
    pa.close_any_screen()
    setup_shop(qol, pa, "sell", sell_slot=2, pay=0, amount=8, price=1, location=False, at=SHOP2)
    pa.close_any_screen()
    # /shops for B: both listed; the hidden one without owner, distance or coordinates
    n = len(pb.g.screens)
    pb.chat("/shops")
    wait_screen(pb, "ContainerScreen", n)
    st = ux(qol, B)
    assert st["menu"] == "DIRECTORY", st
    entries = [s for s in st["slots"] if s["slot"] < 45]
    assert len(entries) == 2, entries
    text = json.dumps(entries)
    assert "keeps its location to themselves" in text and f"{A}'s shop" in text
    hidden = [e for e in entries if "keeps its location" in json.dumps(e)][0]
    assert "x " not in json.dumps(hidden.get("lore", "")) and A not in json.dumps(hidden), hidden
    pb.close_any_screen()
    # client map markers: only the located one
    marks = wait(lambda: hud(pb).get("shopMarkers"), "markers on B's client", timeout=10)
    assert len(marks) == 1 and marks[0]["x"] == SHOP[0] and marks[0]["z"] == SHOP[2], marks
    maps = qol.con.test("state", "shops-maps")
    assert B in maps["client"]
    # Discord /shops export: no names, the hidden one without an area
    snap = json.loads(qol.con.test("state", "stats-export", "now")["json"])
    rows = snap.get("shops") or []
    assert len(rows) == 2 and A not in json.dumps(rows), rows
    assert sum(1 for r in rows if "area" in r) == 1, rows


def gone_within(pred, what, budget, show=lambda: ""):
    """Poll fast; True once `pred` holds. Fails when it took longer than `budget` seconds (with `show()` for the why)."""
    t0 = time.time()
    while not pred():
        assert time.time() - t0 < budget, f"not within {budget} s: {what} {show()}"
        time.sleep(0.05)
    return time.time() - t0


def save_settings(qol, pa, change):
    """Owner menu → settings dialog → `change(pa)` → save; returns once the core ran SETTINGS (ok)."""
    n = len(pa.g.screens)
    pa.click(pa.container_slot_xy(ROWS, B_SETTINGS))
    wait_screen(pa, "Dialog", n)
    change(pa)
    n = len(pa.g.screens)
    mark = qol.con.mark
    press(pa, "save", exact=True)
    t0 = time.time()
    while not runs(qol, mark, "SETTINGS"):
        assert time.time() - t0 < 10, "no SETTINGS request after save"
        time.sleep(0.05)
    r = runs(qol, mark, "SETTINGS")[-1]
    assert r["ok"], r
    wait_screen(pa, "ContainerScreen", n)
    return r


def test_settings_reach_every_screen_within_a_second(qol, shops):
    """Red team 5: hiding the location takes the shop off B's client map, the web map layer and B's open /shops page
    (it turns into a "keeps its location" entry) within a second; a new price is on the floating display and the
    look-at line within a second. Nothing waits for some other shop to change."""
    pa, pb = shops
    place_chest(qol, pa)
    stock(qol, A, "hotbar.1", "oak_log", 64)
    setup_shop(qol, pa, "sell", sell_slot=1, pay=1, amount=4, price=2)
    owner_tap(qol, pa, HOT + 1)
    sid = wait(lambda: next(iter(displays(qol)), None), "the shop's display")
    key = "shop_" + "".join(ch if ch.isalnum() or ch == "_" else "_" for ch in sid.lower())
    marks = wait(lambda: hud(pb).get("shopMarkers"), "the marker on B's client", timeout=10)
    assert [(m["x"], m["z"]) for m in marks] == [(SHOP[0], SHOP[2])], marks
    layer = wait(lambda: qol.con.test("state", "shops-maps")["layer"], "the web map layer", timeout=10)
    assert key in json.dumps(layer), (key, layer)
    n = len(pb.g.screens)
    pb.chat("/shops")
    wait_screen(pb, "ContainerScreen", n)
    assert "keeps its location" not in json.dumps(ux(qol, B)["slots"])

    save_settings(qol, pa, lambda p: press(p, "show where it is"))
    took = gone_within(lambda: not hud(pb).get("shopMarkers"), "the marker leaves B's client map", 1.0)
    gone_within(lambda: key not in json.dumps(qol.con.test("state", "shops-maps")["layer"]), "the web map pin goes", 1.0)
    gone_within(lambda: "keeps its location" in json.dumps(ux(qol, B)["slots"]), "B's open /shops page catches up", 1.0)
    assert qol.con.test("state", "shops-maps")["web"] == {}, "nothing pinned"
    print(f"\nmarker gone after {took:.2f} s")
    pb.close_any_screen()

    save_settings(qol, pa, lambda p: slide(p, "price", 5, 1, 64))
    gone_within(lambda: any(d["price"] == 5 and " · 5× " in d["text"].split("\n")[0] for d in displays(qol).values()),
                "the floating display shows the new price", 1.0, lambda: displays(qol))
    assert_displays_match(qol)
    lines = look(qol, B)
    assert lines and " · 5× " in lines[0], lines
    time.sleep(1.5)                                   # and no marker comes back on any later refresh
    assert not hud(pb).get("shopMarkers") and qol.con.test("state", "shops-maps")["web"] == {}


def mspt(qol):
    m = qol.con.run("mspt", expect=r"(?s)([\d.]+)/([\d.]+)/([\d.]+), ([\d.]+)/([\d.]+)/([\d.]+)", timeout=10)
    return float(m.group(4))                                 # the last 10 s average


def test_a_hopper_fed_shop_never_floods_three_open_directories(qol, shops):
    """Red team 4: a hopper-fed shop changes every 8 ticks. With three players on /shops, their pages are redrawn at most
    once a second (and only when what they show changed), the coalesced refresh runs at most once a second, and MSPT
    stays flat."""
    pa, pb = shops
    pc = qol.player(C)
    place_chest(qol, pa)
    stock(qol, A, "hotbar.1", "oak_log", 64)
    setup_shop(qol, pa, "sell", sell_slot=1, pay=1, amount=4, price=2)
    owner_tap(qol, pa, HOT + 1)
    pa.close_any_screen()
    x, y, z = SHOP
    for p in (pa, pb, pc):
        n = len(p.g.screens)
        p.chat("/shops")
        wait_screen(p, "ContainerScreen", n)
    time.sleep(3)
    quiet = mspt(qol)
    qol.con.run(f"setblock {x} {y + 1} {z} hopper[facing=down]")
    for slot in range(5):
        qol.con.run(f"item replace block {x} {y + 1} {z} container.{slot} with oak_log 64")
    m0 = qol.con.test("state", "shops-maps")
    t0 = time.time()
    time.sleep(10)
    m1 = qol.con.test("state", "shops-maps")
    secs = time.time() - t0
    fed = displays(qol)
    arriving = next(iter(fed.values()))["arriving"]
    assert arriving >= 20, f"the hopper fed only {arriving} items in {secs:.0f} s: the load never happened"
    refreshes, pages = m1["refreshes"] - m0["refreshes"], m1["pages"] - m0["pages"]
    builds = m1["builds"] - m0["builds"]
    assert refreshes <= secs + 2, f"{refreshes} refreshes in {secs:.1f} s ({arriving} changes)"
    assert builds <= 3 * (secs + 2), f"{builds} page builds for 3 viewers in {secs:.1f} s ({arriving} changes)"
    assert pages <= 3 * (secs + 2), f"{pages} page redraws for 3 viewers in {secs:.1f} s ({arriving} changes)"
    assert pages >= 3, "the open pages never caught up with the arriving items"
    assert all("arriving" in json.dumps(ux(qol, n)["slots"]) for n in (A, B, C)), "every open page shows the new count"
    busy = mspt(qol)
    print(f"\nMSPT quiet {quiet:.2f}, hopper + 3 viewers {busy:.2f}; {arriving} changes -> {refreshes} refreshes, {builds} builds, {pages} redraws")
    assert busy < max(quiet * 1.5, quiet + 3), (quiet, busy)
    for p in (pa, pb, pc):
        p.close_any_screen()
    qol.con.run(f"setblock {x} {y + 1} {z} air")


def test_hints_show_once_and_help_has_a_shops_page(qol, shops):
    pa, pb = shops
    # a player who never had a hint: the mailbox tests give C 26 minutes of playtime, so after them the hint had already
    # come by itself on the way here (2026-12-27)
    qol.con.test("state", "shops-hint-clock", C, 0)
    qol.con.test("hints", C)
    mark = qol.con.mark
    qol.con.test("state", "shops-hint-clock", C, 29)
    assert not msgs(qol, mark, C, "hint-shops"), "before half an hour"
    qol.con.test("state", "shops-hint-clock", C, 31)
    qol.con.test("state", "shops-hint-clock", C, 61)
    wait(lambda: msgs(qol, mark, C, "hint-shops"), "the shops hint (3 s later when another one is up)")
    time.sleep(3.5)                                       # (a second one would have waited its turn)
    got = msgs(qol, mark, C, "hint-shops")
    assert len(got) == 1, got
    since = len(pb.g.console)
    pb.chat("/help shops")
    lines = wait(lambda: [l for l in chat_lines(pb.g, since) if "shop" in l.lower()], "the /help shops page in chat")
    assert any("a sign + a gold ingot" in l.lower() for l in chat_lines(pb.g, since)), chat_lines(pb.g, since)


def test_shop_menus_are_button_menus_with_no_inventory_buttons(qol, shops):
    """H-29: no sort (right-click an empty slot), no sort/stack/trash buttons on a shop menu, not even on your own half."""
    pa, pb = shops
    place_chest(qol, pa)
    stock(qol, A, "hotbar.1", "oak_log", 64)
    setup_shop(qol, pa, "sell", sell_slot=1, pay=1, amount=4, price=2)
    stock(qol, A, "inventory.5", "dirt", 3)
    stock(qol, A, "inventory.0", "stone", 3)
    before = fp(qol)
    # the client draws no buttons on it (VIEW flag 2), not even "sort your inventory"
    deadline = time.time() + 8
    bar = None
    while time.time() < deadline:
        raw = pa.g.js("() => window.__smpQol || null")
        bar = json.loads(raw) if raw else None
        if bar and bar.get("screen") == "container":
            break
        pa.page.wait_for_timeout(100)
    assert bar and bar["screen"] == "container", bar
    pa.page.wait_for_timeout(600)                         # VIEW arrives a tick after the open
    raw = pa.g.js("() => window.__smpQol || null")
    assert json.loads(raw)["buttons"] == [], raw
    # a forged sort (own half and the top) and quick-stack while the shop menu is open: refused, nothing moves
    from .test_inv_buttons import menu_ids, ops_since, raw
    w = menu_ids(qol, A)["window"]
    inv_before = qol.con.inv(A)["slots"]
    for area in (0, 1):
        mark = qol.con.mark
        raw(qol, A, ("B", 1), ("i", w), ("b", area))
        time.sleep(0.4)
        assert ops_since(qol, mark)[-1]["refused"] == "shop-menu", ops_since(qol, mark)
    assert qol.con.inv(A)["slots"] == inv_before
    # right-click on an empty slot of your own half (the sorting gesture elsewhere): nothing sorts, nothing moves
    mark = qol.con.mark
    pa.click(pa.container_slot_xy(ROWS, MAIN + 20), button="right")
    time.sleep(0.6)
    assert not qol.con.logs("SMPSORT", mark), qol.con.logs("SMPSORT", mark)
    assert qol.con.inv(A)["slots"] == inv_before
    conserved(qol, before)
