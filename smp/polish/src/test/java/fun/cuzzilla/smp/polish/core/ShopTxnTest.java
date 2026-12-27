package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.ShopFakes.Disk;
import fun.cuzzilla.smp.polish.core.ShopFakes.Player;
import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import fun.cuzzilla.smp.polish.core.ShopTxn.Facts;
import fun.cuzzilla.smp.polish.core.ShopTxn.Op;
import fun.cuzzilla.smp.polish.core.ShopTxn.Outcome;
import fun.cuzzilla.smp.polish.core.ShopTxn.Point;
import fun.cuzzilla.smp.polish.core.ShopTxn.Req;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static fun.cuzzilla.smp.polish.core.ShopFakes.*;
import static org.junit.jupiter.api.Assertions.*;

/** The chest-shop transaction on fakes (docs/CHEST-SHOPS-PLAN.md § 4, § 7.1): every op, every step-0 guard, every
 *  fault of steps 4-6, recovery, tombstones, the feed. The item-conservation invariant is asserted after each op. */
class ShopTxnTest {
    static final String REALM = "world:r1";

    Disk disk;
    static long seed = 7;
    long now;
    List<String> alerts;
    List<String> ledger;
    ShopTxn txn;
    Player owner, buyer, other;
    List<Player> players;
    Map<String, Long> start;

    ShopTxn engine(String realm) {
        ShopTxn t = new ShopTxn(ShopTxn.Config.defaults(), disk, realm, () -> now, new Random(seed++), new ShopTxn.Events() {
            @Override public void alert(String text) { alerts.add(text); }
            @Override public void ledger(String line) { ledger.add(line); }
        });
        return t;
    }

    @BeforeEach
    void setUp() {
        disk = new Disk();
        now = 1_000_000;
        alerts = new ArrayList<>();
        ledger = new ArrayList<>();
        txn = engine(REALM);
        owner = new Player("owner").give(SIGN, 3).give(NETHERITE, 20).give(DIAMOND, 64);
        buyer = new Player("buyer").give(DIAMOND, 100);
        other = new Player("other").give(DIAMOND, 30).give(NETHERITE, 5);
        players = list(owner, buyer, other);
        players.forEach(Player::save);
        start = ShopFakes.tally(players, false, List.of());
    }

    void invariant() {
        assertEquals(start, ShopFakes.tally(players, false, txn.shops()), "items appeared or vanished");
        assertEquals(0, txn.checkFailures);
    }

    Outcome go(Player p, Req r) { return go(p, Facts.ok(), r); }

    Outcome go(Player p, Facts f, Req r) {
        now += 200;                     // never trips the 8/s cap unless a test wants it
        txn.tick();
        Outcome o = txn.run(p, f, r);
        invariant();
        return o;
    }

    String setup(Player p, ShopState.Kind kind, Stack sell, Stack pay, long amount, long price) {
        long n = txn.issueNonce(p.id, "setup");
        Outcome o = go(p, new Req(Op.SETUP, null, n, 0, null, 0, 0, 0, -1, -1, false,
                new ShopTxn.Setup("world", 1, 64, txn.shops().size(), "CHEST", kind, sell, pay, amount, price, true, SIGN.kind(), p.name), null));
        assertTrue(o.ok(), o.key());
        return o.after().id;
    }

    Req req(Player p, Op op, String shop) {
        return Req.of(op, shop, txn.issueNonce(p.id, shop));
    }

    Req buy(Player p, String shop, long want) {
        ShopState s = txn.get(shop);
        return new Req(Op.BUY, shop, txn.issueNonce(p.id, shop), s.termsRev, null, 0, 0, want, -1, -1, false, null, null);
    }

    Req sell(Player p, String shop, long want) {
        ShopState s = txn.get(shop);
        return new Req(Op.SELL_TO_SHOP, shop, txn.issueNonce(p.id, shop), s.termsRev, null, 0, 0, want, -1, -1, false, null, null);
    }

    Req tap(Player p, Op op, String shop, int pslot, int sslot, boolean half) {
        return new Req(op, shop, txn.issueNonce(p.id, shop), 0, null, 0, 0, 0, pslot, sslot, half, null, null);
    }

    static int slotOf(Stack[] inv, Stack kind) {
        for (int i = 0; i < inv.length; i++) if (inv[i] != null && inv[i].same(kind)) return i;
        return -1;
    }

    String sellShop() {
        String id = setup(owner, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 12);
        assertTrue(go(owner, tap(owner, Op.STOCK_IN, id, slotOf(owner.inv, NETHERITE), -1, false)).ok());
        return id;
    }

    // ------------------------------------------------------------------ buying
    @Test
    void buyOneAndMaxAgainstEveryLimit() {
        String id = sellShop();
        assertEquals(20, ShopRules.salesLeft(txn.get(id)));
        Outcome o = go(buyer, buy(buyer, id, 1));
        assertTrue(o.ok());
        assertEquals(1, ShopItems.count(buyer.inv, NETHERITE.kind()));
        assertEquals(88, ShopItems.count(buyer.inv, DIAMOND.kind()));
        assertEquals(12, ShopItems.count(txn.get(id).till, DIAMOND.kind()));
        assertEquals(7, ShopRules.maxFor(txn.get(id), buyer.storage()));    // 88 / 12
        o = go(buyer, buy(buyer, id, Long.MAX_VALUE));
        assertEquals(7, o.n());
        assertEquals(4, ShopItems.count(buyer.inv, DIAMOND.kind()));
        assertEquals(ShopRules.CANT_PAY, go(buyer, buy(buyer, id, 1)).key());
        assertEquals(1, buyer.filePseq == buyer.pseq ? 1 : 0, "the player file has the stamp");
        assertEquals(12, ShopRules.salesLeft(txn.get(id)));
    }

    @Test
    void soldOutAndNoRoomAndTillFull() {
        String id = setup(owner, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 2);
        assertEquals(ShopRules.SOLD_OUT, go(buyer, buy(buyer, id, 1)).key());
        go(owner, tap(owner, Op.STOCK_IN, id, slotOf(owner.inv, NETHERITE), -1, false));
        // the buyer's storage full of pearls except their diamond slots
        for (int i = 0; i < 36; i++) if (buyer.inv[i] == null) buyer.inv[i] = PEARL.withCount(16);
        start = ShopFakes.tally(players, false, txn.shops());
        // 2 diamond stacks: 64 + 36 and no free slot. Buy 1 pays 2: no room. Buy max pays 40: the 36-stack empties
        assertEquals(ShopRules.NO_ROOM, go(buyer, buy(buyer, id, 1)).key());
        Outcome o = go(buyer, buy(buyer, id, Long.MAX_VALUE));
        assertTrue(o.ok(), o.key());
        assertEquals(20, o.n());          // the stock's limit
        assertEquals(0, ShopRules.salesLeft(txn.get(id)));
        assertEquals(ShopRules.SOLD_OUT, go(buyer, buy(buyer, id, 1)).key());
    }

    @Test
    void nonMonotonicFitFindsTheLargestThatFits() {
        String id = setup(owner, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1);
        go(owner, tap(owner, Op.STOCK_IN, id, slotOf(owner.inv, NETHERITE), -1, false));
        Player p = new Player("full");
        for (int i = 0; i < 36; i++) p.inv[i] = PEARL.withCount(16);
        p.inv[5] = DIAMOND.withCount(2);
        players.add(p);
        start = ShopFakes.tally(players, false, txn.shops());
        assertEquals(ShopRules.NO_ROOM, go(p, buy(p, id, 1)).key());        // 1 diamond left in the slot: no room
        Outcome o = go(p, buy(p, id, Long.MAX_VALUE));
        assertEquals(2, o.n());                                              // paying 2 empties the slot
        assertEquals(2, ShopItems.count(p.inv, NETHERITE.kind()));
    }

    @Test
    void tillFullPausesTheShop() {
        String id = setup(owner, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 64);
        go(owner, tap(owner, Op.STOCK_IN, id, slotOf(owner.inv, NETHERITE), -1, false));
        ShopState s = txn.get(id);
        for (int i = 0; i < 54; i++) s.till[i] = EMERALD.withCount(64);   // a till someone filled (fake state)
        start = ShopFakes.tally(players, false, txn.shops());
        assertTrue(ShopRules.tillFull(s));
        assertEquals(ShopRules.TILL_FULL, go(buyer, buy(buyer, id, 1)).key());
    }

    @Test
    void sellToABuyShop() {
        String id = setup(owner, ShopState.Kind.BUY, NETHERITE, DIAMOND, 1, 10);
        assertEquals(ShopRules.NO_BUDGET, go(other, sell(other, id, 1)).key());
        assertTrue(go(owner, tap(owner, Op.TILL_IN, id, slotOf(owner.inv, DIAMOND), -1, false)).ok());  // 64 budget
        ShopState s = txn.get(id);
        assertEquals(6, ShopRules.budgetFor(s));
        assertEquals(5, ShopRules.maxFor(s, other.storage()));
        Outcome o = go(other, sell(other, id, Long.MAX_VALUE));
        assertEquals(5, o.n());
        assertEquals(80, ShopItems.count(other.inv, DIAMOND.kind()));
        assertEquals(ShopRules.NOTHING_TO_SELL, go(other, sell(other, id, 1)).key());
        assertEquals(5, ShopItems.count(txn.get(id).stock, NETHERITE.kind()));
        assertTrue(go(owner, tap(owner, Op.STOCK_OUT, id, -1, 0, false)).ok());
        assertTrue(go(owner, tap(owner, Op.TILL_OUT, id, -1, 0, true)).ok());    // half of the 14 left
        assertEquals(7, ShopItems.count(txn.get(id).till, DIAMOND.kind()));
    }

    @Test
    void buyShopStockFull() {
        String id = setup(owner, ShopState.Kind.BUY, PEARL, DIAMOND, 16, 1);
        go(owner, tap(owner, Op.TILL_IN, id, slotOf(owner.inv, DIAMOND), -1, false));
        ShopState s = txn.get(id);
        for (int i = 0; i < 54; i++) s.stock[i] = PEARL.withCount(16);
        other.give(PEARL, 16);
        start = ShopFakes.tally(players, false, txn.shops());
        assertEquals(ShopRules.STOCK_FULL, go(other, sell(other, id, 1)).key());
    }

    @Test
    void showcaseListingsWithStaleOffers() {
        owner.give(SWORD_SHARP, 1).give(SWORD, 1).give(SHULKER, 1);
        start = ShopFakes.tally(players, false, txn.shops());
        String id = setup(owner, ShopState.Kind.SHOWCASE, null, DIAMOND, 1, 5);
        assertTrue(go(owner, tap(owner, Op.STOCK_IN, id, slotOf(owner.inv, SWORD_SHARP), -1, false)).ok());
        assertTrue(go(owner, tap(owner, Op.STOCK_IN, id, slotOf(owner.inv, SWORD), -1, false)).ok());
        assertTrue(go(owner, tap(owner, Op.STOCK_IN, id, slotOf(owner.inv, SHULKER), -1, false)).ok());
        ShopState s = txn.get(id);
        assertEquals(3, s.listings.size());
        ShopState.Listing sharp = s.listings.get(0);
        // the owner raises the sharp sword's price while the buyer looks at the old one
        long n = txn.issueNonce(owner.id, id);
        assertTrue(go(owner, new Req(Op.SETTINGS, id, n, 0, null, 0, 0, 0, -1, -1, false, null,
                new ShopTxn.Settings(null, null, null, null, null, sharp.id(), DIAMOND, 30L))).ok());
        Req stale = new Req(Op.BUY, id, txn.issueNonce(buyer.id, id), txn.get(id).termsRev, sharp.id(), sharp.rev(), sharp.price(), 1, -1, -1, false, null, null);
        assertEquals(ShopRules.PRICE_CHANGED, go(buyer, stale).key());
        ShopState.Listing now2 = txn.get(id).listings.get(0);
        Outcome o = go(buyer, new Req(Op.BUY, id, txn.issueNonce(buyer.id, id), txn.get(id).termsRev, now2.id(), now2.rev(), now2.price(), 1, -1, -1, false, null, null));
        assertTrue(o.ok(), o.key());
        assertEquals(1, ShopItems.count(buyer.inv, SWORD_SHARP.kind()));
        assertEquals(0, ShopItems.count(buyer.inv, SWORD.kind()), "two similar items: the listing id decides");
        // exact item: the buyer gets the stored stack byte for byte (nothing rebuilt, no template or display copy)
        Stack got = buyer.inv[slotOf(buyer.inv, SWORD_SHARP)];
        assertArrayEquals(SWORD_SHARP.one(), got.one());
        assertEquals(SWORD_SHARP.kind(), got.kind());
        assertEquals(30, ShopItems.count(txn.get(id).till, DIAMOND.kind()));
        // the same listing again: gone
        assertEquals(ShopRules.LISTING_GONE, go(buyer, new Req(Op.BUY, id, txn.issueNonce(buyer.id, id), 1, now2.id(), now2.rev(), now2.price(), 1, -1, -1, false, null, null)).key());
        // the owner takes the shulker back out: its listing ends
        int slot = -1;
        for (var l : txn.get(id).listings.values()) if (txn.get(id).stock[l.slot()].same(SHULKER)) slot = l.slot();
        assertTrue(go(owner, tap(owner, Op.STOCK_OUT, id, -1, slot, false)).ok());
        assertEquals(1, txn.get(id).listings.size());
    }

    @Test
    void ownerTapsOnlyAcceptTheRightItems() {
        String id = setup(owner, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 12);
        assertEquals(ShopRules.WRONG_ITEM, go(owner, tap(owner, Op.STOCK_IN, id, slotOf(owner.inv, DIAMOND), -1, false)).key());
        assertEquals(ShopRules.NOT_FOR_TILL, go(owner, tap(owner, Op.TILL_IN, id, slotOf(owner.inv, DIAMOND), -1, false)).key());
        assertEquals(ShopRules.EMPTY_SLOT, go(owner, tap(owner, Op.STOCK_IN, id, 35, -1, false)).key());
        assertEquals(ShopRules.EMPTY_SLOT, go(owner, tap(owner, Op.STOCK_OUT, id, -1, 3, false)).key());
        assertTrue(go(owner, tap(owner, Op.STOCK_IN, id, slotOf(owner.inv, NETHERITE), -1, true)).ok());   // half: 10
        assertEquals(10, ShopItems.count(txn.get(id).stock, NETHERITE.kind()));
        assertEquals(ShopTxn.NOT_YOURS, go(buyer, tap(buyer, Op.STOCK_OUT, id, -1, 0, false)).key());
        assertEquals(ShopTxn.OWN, go(owner, buy(owner, id, 1)).key());
    }

    // ------------------------------------------------------------------ step 0
    @Test
    void settleRefusesEveryBadState() {
        String id = sellShop();
        assertEquals(ShopTxn.NOT_NOW, go(buyer, new Facts(false, true, true, true, true, false, false, true, true), buy(buyer, id, 1)).key());
        assertEquals(ShopTxn.NOT_NOW, go(buyer, new Facts(true, false, true, true, true, false, false, true, true), buy(buyer, id, 1)).key());
        assertEquals(ShopTxn.TOO_FAR, go(buyer, new Facts(true, true, false, true, true, false, false, true, true), buy(buyer, id, 1)).key());
        assertEquals(ShopTxn.TOO_FAR, go(buyer, new Facts(true, true, true, false, true, false, false, true, true), buy(buyer, id, 1)).key());
        assertEquals(ShopTxn.MODE, go(buyer, new Facts(true, true, true, true, false, false, false, true, true), buy(buyer, id, 1)).key());
        assertEquals(ShopTxn.TAP_AGAIN, go(buyer, new Facts(true, true, true, true, true, true, false, true, true), buy(buyer, id, 1)).key());
        assertEquals(ShopTxn.ONE_MOMENT, go(buyer, new Facts(true, true, true, true, true, false, true, true, true), buy(buyer, id, 1)).key());
        assertEquals(ShopTxn.CURSOR, go(buyer, new Facts(true, true, true, true, true, false, false, false, true), buy(buyer, id, 1)).key());
        assertEquals(ShopTxn.GONE, go(buyer, new Facts(true, true, true, true, true, false, false, true, false), buy(buyer, id, 1)).key());
        assertEquals(ShopTxn.GONE, go(buyer, Req.of(Op.BUY, "nope", 1)).key());
        assertEquals(ShopTxn.ERROR, txn.run(buyer, Facts.ok(), null).key());
        assertEquals(0, ShopItems.count(buyer.inv, NETHERITE.kind()));
    }

    @Test
    void noncesAreOneTimeAndBoundToTheShopAndTheSession() {
        String id = sellShop();
        long n = txn.issueNonce(buyer.id, id);
        Req r = new Req(Op.BUY, id, n, 1, null, 0, 0, 1, -1, -1, false, null, null);
        assertTrue(go(buyer, r).ok());
        assertEquals(ShopTxn.STALE, go(buyer, r).key(), "a replayed click buys nothing");
        Req forOther = new Req(Op.BUY, id, txn.issueNonce(other.id, id), 1, null, 0, 0, 1, -1, -1, false, null, null);
        assertEquals(ShopTxn.STALE, go(buyer, forOther).key(), "another player's offer");
        long n2 = txn.issueNonce(buyer.id, "elsewhere");
        assertEquals(ShopTxn.STALE, go(buyer, new Req(Op.BUY, id, n2, 1, null, 0, 0, 1, -1, -1, false, null, null)).key());
        Req old = buy(buyer, id, 1);
        txn.endSession(buyer.id);                                           // disconnect
        assertEquals(ShopTxn.STALE, go(buyer, old).key());
        for (int i = 0; i < 70; i++) txn.issueNonce(buyer.id, id);          // the book keeps the newest 64
        assertEquals(1, ShopItems.count(buyer.inv, NETHERITE.kind()));
    }

    @Test
    void termsRevisionRefusesAnOldPrice() {
        String id = sellShop();
        Req r = buy(buyer, id, 1);
        assertTrue(go(owner, new Req(Op.SETTINGS, id, txn.issueNonce(owner.id, id), 0, null, 0, 0, 0, -1, -1, false, null,
                new ShopTxn.Settings(null, 20L, false, null, false, null, null, null))).ok());
        assertEquals(2, txn.get(id).termsRev);
        assertFalse(txn.get(id).listed);
        assertEquals(ShopRules.PRICE_CHANGED, go(buyer, r).key());
        assertEquals(ShopRules.BAD_TERMS, go(owner, new Req(Op.SETTINGS, id, txn.issueNonce(owner.id, id), 0, null, 0, 0, 0, -1, -1, false, null,
                new ShopTxn.Settings(0L, null, null, null, null, null, null, null))).key());
        assertEquals(ShopRules.BAD_TERMS, go(owner, new Req(Op.SETTINGS, id, txn.issueNonce(owner.id, id), 0, null, 0, 0, 0, -1, -1, false, null,
                new ShopTxn.Settings(null, 64L * 9 + 1, null, null, null, null, null, null))).key());
        assertEquals(ShopTxn.NOT_YOURS, go(buyer, new Req(Op.SETTINGS, id, txn.issueNonce(buyer.id, id), 0, null, 0, 0, 0, -1, -1, false, null,
                new ShopTxn.Settings(null, 1L, null, null, null, null, null, null))).key());
        assertTrue(go(owner, new Req(Op.SETTINGS, id, txn.issueNonce(owner.id, id), 0, null, 0, 0, 0, -1, -1, false, null,
                new ShopTxn.Settings(null, null, null, true, null, null, null, null))).ok());
        assertEquals(ShopRules.PAUSED, go(buyer, buy(buyer, id, 1)).key());
    }

    @Test
    void ratePerPlayerAndPerTick() {
        String id = sellShop();
        int ok = 0, slow = 0;
        for (int i = 0; i < 12; i++) {
            txn.tick();
            Outcome o = txn.run(buyer, Facts.ok(), buy(buyer, id, 1));
            if (o.ok()) ok++;
            else if (o.key().equals(ShopTxn.SLOW)) slow++;
            invariant();
        }
        assertEquals(8, ok);
        assertEquals(4, slow);
        now += 5000;
        // 25 players in one tick: 20 go through, the rest wait a tick
        txn.tick();
        int done = 0, moment = 0;
        for (int i = 0; i < 25; i++) {
            Player p = new Player("p" + i).give(DIAMOND, 12);
            players.add(p);
            start = ShopFakes.tally(players, false, txn.shops());
            Outcome o = txn.run(p, Facts.ok(), buy(p, id, 1));
            if (o.ok()) done++;
            else if (o.key().equals(ShopTxn.ONE_MOMENT)) moment++;
            invariant();
        }
        assertEquals(12, done);           // 20 per tick, but only 12 netherite were left
        assertEquals(5, moment);
    }

    // ------------------------------------------------------------------ setup, close, break, limit
    @Test
    void setupCloseAndBreak() {
        String id = sellShop();
        go(buyer, buy(buyer, id, 3));
        assertEquals(ShopRules.NOT_EMPTY, go(owner, Req.of(Op.BREAK_EMPTY, id, 0)).key());
        Outcome c = go(owner, req(owner, Op.CLOSE, id));
        assertTrue(c.ok());
        assertTrue(txn.get(id).ended, "everything fitted: the shop ended");
        assertEquals(3, ShopItems.count(owner.inv, SIGN.kind()));
        assertEquals(ShopTxn.GONE, go(buyer, buy(buyer, id, 1)).key());
        String id2 = setup(owner, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1);
        Outcome b = go(owner, Req.of(Op.BREAK_EMPTY, id2, 0));
        assertTrue(b.ok());
        assertTrue(txn.get(id2).ended);
    }

    @Test
    void closeWithAFullInventoryKeepsTheRest() {
        String id = sellShop();
        go(buyer, buy(buyer, id, 5));                                       // 60 diamonds in the till
        for (int i = 0; i < 36; i++) if (owner.inv[i] == null) owner.inv[i] = PEARL.withCount(16);
        owner.inv[slotOf(owner.inv, DIAMOND)] = DIAMOND.withCount(60);     // room for 4 diamonds
        start = ShopFakes.tally(players, false, txn.shops());
        assertTrue(go(owner, req(owner, Op.CLOSE, id)).ok());
        ShopState s = txn.get(id);
        assertFalse(s.ended);
        assertEquals(56, ShopItems.count(s.till, DIAMOND.kind()));
        assertNotNull(s.sign, "the sign stays until the rest is out");
        for (int i = 0; i < 36; i++) if (owner.inv[i] != null && owner.inv[i].same(PEARL)) owner.inv[i] = null;
        start = ShopFakes.tally(players, false, txn.shops());   // (test made room by deleting pearls)
        assertTrue(go(owner, req(owner, Op.CLOSE, id)).ok());
        assertTrue(txn.get(id).ended);
        for (int i = 0; i < 36; i++) if (owner.inv[i] == null) owner.inv[i] = PEARL.withCount(16);
        start = ShopFakes.tally(players, false, txn.shops());
        assertEquals(ShopTxn.GONE, go(owner, req(owner, Op.CLOSE, id)).key());
    }

    @Test
    void breakRefusedWhenTheSignDoesNotFit() {
        String id = setup(owner, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1);
        for (int i = 0; i < 36; i++) if (owner.inv[i] == null || owner.inv[i].same(SIGN)) owner.inv[i] = PEARL.withCount(16);
        start = ShopFakes.tally(players, false, txn.shops());
        assertEquals(ShopRules.NO_ROOM, go(owner, Req.of(Op.BREAK_EMPTY, id, 0)).key());
        assertFalse(txn.get(id).ended);
        assertEquals(ShopRules.NO_ROOM, go(owner, req(owner, Op.CLOSE, id)).key());
    }

    @Test
    void setupNeedsASignAndValidTermsAndRespectsTheLimit() {
        long n = txn.issueNonce(buyer.id, "setup");
        Outcome o = go(buyer, new Req(Op.SETUP, null, n, 0, null, 0, 0, 0, -1, -1, false,
                new ShopTxn.Setup("world", 9, 9, 9, "CHEST", ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1, true, SIGN.kind(), "buyer"), null));
        assertEquals(ShopRules.NO_SIGN, o.key());
        o = go(owner, new Req(Op.SETUP, null, txn.issueNonce(owner.id, "setup"), 0, null, 0, 0, 0, -1, -1, false,
                new ShopTxn.Setup("world", 9, 9, 9, "CHEST", ShopState.Kind.SELL, NETHERITE, DIAMOND, 0, 1, true, SIGN.kind(), "owner"), null));
        assertEquals(ShopRules.BAD_TERMS, o.key());
        o = go(owner, new Req(Op.SETUP, null, txn.issueNonce(owner.id, "setup"), 0, null, 0, 0, 0, -1, -1, false,
                new ShopTxn.Setup("world", 9, 9, 9, "CHEST", ShopState.Kind.SHOWCASE, NETHERITE, DIAMOND, 1, 1, true, SIGN.kind(), "owner"), null));
        assertEquals(ShopRules.BAD_TERMS, o.key(), "a showcase has no sell item");
        Stack huge = new Stack("huge", new byte[300 * 1024], 1, 1);
        o = go(owner, new Req(Op.SETUP, null, txn.issueNonce(owner.id, "setup"), 0, null, 0, 0, 0, -1, -1, false,
                new ShopTxn.Setup("world", 9, 9, 9, "CHEST", ShopState.Kind.SELL, huge, DIAMOND, 1, 1, true, SIGN.kind(), "owner"), null));
        assertEquals(ShopRules.TOO_BIG, o.key());
        owner.give(SIGN, 13);
        start = ShopFakes.tally(players, false, txn.shops());
        for (int i = 0; i < 10; i++) setup(owner, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1);
        o = go(owner, new Req(Op.SETUP, null, txn.issueNonce(owner.id, "setup"), 0, null, 0, 0, 0, -1, -1, false,
                new ShopTxn.Setup("world", 99, 9, 9, "CHEST", ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1, true, SIGN.kind(), "owner"), null));
        assertEquals(ShopTxn.LIMIT, o.key());
        // the test plot is its own group
        txn.groups(w -> w.startsWith("plot") ? "plot" : "season");
        o = go(owner, new Req(Op.SETUP, null, txn.issueNonce(owner.id, "setup"), 0, null, 0, 0, 0, -1, -1, false,
                new ShopTxn.Setup("plot", 99, 9, 9, "CHEST", ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1, true, SIGN.kind(), "owner"), null));
        assertTrue(o.ok());
        assertEquals(1, txn.ownedIn(owner.id, "plot"));
        // the same body twice
        ShopState s = txn.get(o.after().id);
        o = go(owner, new Req(Op.SETUP, null, txn.issueNonce(owner.id, "setup"), 0, null, 0, 0, 0, -1, -1, false,
                new ShopTxn.Setup("plot", s.x, s.y, s.z, "CHEST", ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1, true, SIGN.kind(), "owner"), null));
        assertEquals(ShopTxn.GONE, o.key());
    }

    @Test
    void creativeAndSpectatorCantTrade() {
        String id = sellShop();
        Facts creative = new Facts(true, true, true, true, false, false, false, true, true);
        assertEquals(ShopTxn.MODE, go(buyer, creative, buy(buyer, id, 1)).key());
        assertEquals(ShopTxn.MODE, go(owner, creative, tap(owner, Op.STOCK_OUT, id, -1, 0, false)).key());
    }

    // ------------------------------------------------------------------ faults in steps 4-6
    @Test
    void exceptionInsideApplyRevertsEverything() {
        String id = sellShop();
        long k = buyer.pseq;
        buyer.throwOnSet = 1;
        Outcome o = go(buyer, buy(buyer, id, 1));
        assertEquals(ShopTxn.ERROR, o.key());
        assertEquals(k, buyer.pseq);
        assertEquals(100, ShopItems.count(buyer.inv, DIAMOND.kind()));
        assertFalse(txn.frozen(), "nothing durable happened: no freeze");
        assertTrue(go(buyer, buy(buyer, id, 1)).ok());
    }

    @Test
    void silentPlayerSaveFailureIsCaughtByTheReadBack() {
        String id = sellShop();
        int writes = disk.writes;
        buyer.saveSilentlyFails = true;
        Outcome o = go(buyer, buy(buyer, id, 1));
        assertEquals(ShopTxn.FROZEN, o.key());
        assertEquals(100, ShopItems.count(buyer.inv, DIAMOND.kind()), "undone in memory");
        assertEquals(0, ShopItems.count(buyer.inv, NETHERITE.kind()));
        assertTrue(txn.frozen());
        assertTrue(txn.needsRecovery());
        assertFalse(txn.thaw("needs-recovery"), "a plain thaw can't lift it");
        txn.freeze("backup");
        assertTrue(txn.thaw("backup"), "a backup's own freeze always lifts");
        assertEquals(java.util.Set.of("needs-recovery"), txn.frozenReasons(), "the hard freeze stays");
        assertEquals(writes + 1, disk.writes, "the shop file holds the unconfirmed entry");
        assertEquals(ShopTxn.FROZEN, go(other, buy(other, id, 1)).key());
        assertFalse(alerts.isEmpty());
        // recovery (nobody online): the player's file never had it -> restore
        buyer.saveSilentlyFails = false;
        ShopTxn.Report r = restart();
        assertEquals(1, r.restored());
        assertEquals(20, ShopItems.count(txn.get(id).stock, NETHERITE.kind()));
        assertEquals(start, ShopFakes.tally(players, false, txn.shops()));
    }

    @Test
    void readBackThrowingFreezesAndRestores() {
        String id = sellShop();
        buyer.readBackThrows = true;
        assertEquals(ShopTxn.FROZEN, go(buyer, buy(buyer, id, 1)).key());
        buyer.readBackThrows = false;
        // here the save DID land: memory was reverted and saved again, so the file is old again -> restore
        ShopTxn.Report r = restart();
        assertEquals(1, r.restored());
        assertEquals(start, ShopFakes.tally(players, false, txn.shops()));
    }

    @Test
    void readBackFailureWhoseSaveLandedAndThenTheProcessDied() {
        String id = sellShop();
        buyer.readBackThrows = true;
        // the file has k+1 (the save landed); the undo's save is lost because the process dies right then
        txn.crashAt(Point.PLAYER_SAVED, () -> { buyer.saveSilentlyFails = true; });
        assertEquals(ShopTxn.FROZEN, go(buyer, buy(buyer, id, 1)).key());
        buyer.readBackThrows = false;
        buyer.saveSilentlyFails = false;
        ShopTxn.Report r = restart();
        assertEquals(1, r.confirmed(), "the player's file has it: the shop keeps it too");
        assertEquals(1, ShopItems.count(buyer.inv, NETHERITE.kind()));
        assertEquals(start, ShopFakes.tally(players, false, txn.shops()));
    }

    @Test
    void shopWriteThrowingRevertsAndFreezes() {
        String id = sellShop();
        disk.failNext = true;
        assertEquals(ShopTxn.FROZEN, go(buyer, buy(buyer, id, 1)).key());
        assertEquals(100, ShopItems.count(buyer.inv, DIAMOND.kind()));
        assertTrue(txn.needsRecovery());
        restart();
        assertEquals(start, ShopFakes.tally(players, false, txn.shops()));
        assertTrue(go(buyer, buy(buyer, id, 1)).ok(), "after recovery shops run again");
    }

    @Test
    void shopWriteLandingButReportingAnErrorIsRestored() {
        String id = sellShop();
        disk.landThenFail = true;
        assertEquals(ShopTxn.FROZEN, go(buyer, buy(buyer, id, 1)).key());
        buyer.save();                                                        // an autosave of the reverted player
        ShopTxn.Report r = restart();
        assertEquals(1, r.restored());
        assertEquals(start, ShopFakes.tally(players, false, txn.shops()));
    }

    @Test
    void settingsAndFeedWritesFailingFreezeToo() {
        String id = sellShop();
        disk.failNext = true;
        assertEquals(ShopTxn.FROZEN, go(owner, new Req(Op.SETTINGS, id, txn.issueNonce(owner.id, id), 0, null, 0, 0, 0, -1, -1, false, null,
                new ShopTxn.Settings(null, 2L, null, null, null, null, null, null))).key());
        assertTrue(txn.needsRecovery());
        assertEquals(0, txn.feedRoom(id, NETHERITE), "frozen shops take nothing from hoppers");
    }

    // ------------------------------------------------------------------ crash at every point + recovery
    /** A restart: durable state only, then recovery. Players come back from their files. */
    ShopTxn.Report restart() {
        return restart(REALM, true);
    }

    ShopTxn.Report restart(String realm, boolean playerData) {
        txn = engine(realm);
        for (ShopState s : disk.files.values()) txn.load(s.copy());
        players.forEach(Player::reload);
        ShopTxn.Report r = txn.recover(new ShopTxn.Recovery() {
            @Override public long savedPseq(UUID player) {
                for (Player p : players) if (p.id.equals(player)) return p.filePseq;
                return -1;
            }
            @Override public boolean playerDataExists() { return playerData; }
            @Override public boolean worldLoaded(String world) { return true; }
        });
        return r;
    }

    @Test
    void crashAtEveryPointLeavesBothSidesTheSame() {
        for (Point point : Point.values()) {
            setUp();
            String id = sellShop();
            Map<String, Long> beforeDurable = ShopFakes.tally(players, true, disk.files.values());
            txn.crashAt(point, () -> { throw new ShopTxn.Crash(point.name()); });
            assertThrows(ShopTxn.Crash.class, () -> txn.run(buyer, Facts.ok(), buy(buyer, id, 1)), point.name());
            ShopTxn.Report r = restart();
            assertEquals(beforeDurable, ShopFakes.tally(players, false, txn.shops()), "after a crash at " + point);
            boolean happened = ShopItems.count(buyer.inv, NETHERITE.kind()) == 1;
            boolean expect = point == Point.PLAYER_SAVED || point == Point.CONFIRMED;
            assertEquals(expect, happened, point + ": " + r);
            assertEquals(happened ? 88 : 100, ShopItems.count(buyer.inv, DIAMOND.kind()), point.name());
            // idempotent: once more, nothing changes
            Map<String, Long> once = ShopFakes.tally(players, false, txn.shops());
            int writes = disk.writes;
            ShopTxn.Report again = txn.recover(new ShopTxn.Recovery() {
                @Override public long savedPseq(UUID p) { return players.stream().filter(x -> x.id.equals(p)).findFirst().get().filePseq; }
                @Override public boolean playerDataExists() { return true; }
                @Override public boolean worldLoaded(String w) { return true; }
            });
            assertEquals(0, again.restored() + again.confirmed(), point.name());
            assertEquals(once, ShopFakes.tally(players, false, txn.shops()));
            assertEquals(writes, disk.writes, "a second recovery writes nothing");
            assertTrue(go(other, buy(other, id, 1)).ok(), "the shop works after the restart (" + point + ")");
        }
    }

    @Test
    void realmMismatchRestoresNothingAndFreezes() {
        String id = sellShop();
        txn.crashAt(Point.FILE_WRITTEN, () -> { throw new ShopTxn.Crash("x"); });
        assertThrows(ShopTxn.Crash.class, () -> txn.run(buyer, Facts.ok(), buy(buyer, id, 1)));
        ShopTxn.Report r = restart("testworld:r9", true);
        assertEquals(0, r.restored());
        assertEquals(1, r.frozen());
        assertNotNull(txn.shopFrozen(id));
        assertEquals(19, ShopItems.count(txn.get(id).stock, NETHERITE.kind()), "kept as it is for an op");
        assertEquals(ShopTxn.FROZEN, txn.run(other, Facts.ok(), buy(other, id, 1)).key());
        r = restart(REALM, false);
        assertEquals(1, r.frozen(), "no player data directory: never restore");
    }

    @Test
    void unreadablePlayerFileOrAnOlderUnconfirmedEntryFreezes() {
        String id = sellShop();
        txn.crashAt(Point.FILE_WRITTEN, () -> { throw new ShopTxn.Crash("x"); });
        assertThrows(ShopTxn.Crash.class, () -> txn.run(buyer, Facts.ok(), buy(buyer, id, 1)));
        txn = engine(REALM);
        for (ShopState s : disk.files.values()) txn.load(s.copy());
        ShopTxn.Report r = txn.recover(new ShopTxn.Recovery() {
            @Override public long savedPseq(UUID p) { throw new IllegalStateException("corrupt .dat"); }
            @Override public boolean playerDataExists() { return true; }
            @Override public boolean worldLoaded(String w) { return true; }
        });
        assertEquals(1, r.frozen());
        // an older unconfirmed entry (never written by construction): an anomaly
        ShopState s = disk.files.get(id).copy();
        ShopState.Entry e = s.newest();
        s.append(new ShopState.Entry(REALM, buyer.id, 99, null, true, "BUY", 0));
        s.journal.set(s.journal.size() - 2, e);
        txn = engine(REALM);
        txn.load(s);
        r = txn.recover(new ShopTxn.Recovery() {
            @Override public long savedPseq(UUID p) { return 0; }
            @Override public boolean playerDataExists() { return true; }
            @Override public boolean worldLoaded(String w) { return true; }
        });
        assertEquals(1, r.frozen());
        assertEquals(0, r.restored());
        // an undecodable stack (the adapter freezes the shop before recovery): skipped, refused
        txn = engine(REALM);
        txn.load(disk.files.get(id).copy());
        txn.freezeShop(id, "a stack won't decode");
        assertEquals(1, txn.recover(new ShopTxn.Recovery() {
            @Override public long savedPseq(UUID p) { return 0; }
            @Override public boolean playerDataExists() { return true; }
            @Override public boolean worldLoaded(String w) { return true; }
        }).frozen());
    }

    @Test
    void worldNotLoadedFreezes() {
        String id = sellShop();
        txn.crashAt(Point.FILE_WRITTEN, () -> { throw new ShopTxn.Crash("x"); });
        assertThrows(ShopTxn.Crash.class, () -> txn.run(buyer, Facts.ok(), buy(buyer, id, 1)));
        txn = engine(REALM);
        for (ShopState s : disk.files.values()) txn.load(s.copy());
        assertEquals(1, txn.recover(new ShopTxn.Recovery() {
            @Override public long savedPseq(UUID p) { return 0; }
            @Override public boolean playerDataExists() { return true; }
            @Override public boolean worldLoaded(String w) { return false; }
        }).frozen());
    }

    @Test
    void tombstonesKeepTheJournalUntilConfirmedAndOneRecoveryRan() {
        String id = sellShop();
        assertTrue(go(owner, req(owner, Op.CLOSE, id)).ok());
        assertTrue(disk.files.get(id).ended);
        assertFalse(disk.files.get(id).newest().confirmed(), "the confirm rides on the next write");
        restart();
        assertTrue(disk.files.containsKey(id), "first recovery: confirmed + seen, kept");
        assertTrue(disk.files.get(id).tombstoneSeen);
        ShopTxn.Report r = restart();
        assertEquals(1, r.tombstonesDeleted());
        assertFalse(disk.files.containsKey(id));
        // the per-player counter keeps going: a later crash on another shop recovers right
        String id2 = sellShop2();
        txn.crashAt(Point.FILE_WRITTEN, () -> { throw new ShopTxn.Crash("x"); });
        Map<String, Long> durable = ShopFakes.tally(players, true, disk.files.values());
        assertThrows(ShopTxn.Crash.class, () -> txn.run(buyer, Facts.ok(), buy(buyer, id2, 1)));
        restart();
        assertEquals(durable, ShopFakes.tally(players, false, txn.shops()));
    }

    String sellShop2() {
        String id = setup(owner, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 12);
        assertTrue(go(owner, tap(owner, Op.STOCK_IN, id, slotOf(owner.inv, NETHERITE), -1, false)).ok());
        return id;
    }

    @Test
    void setupCrashBeforeTheSaveRestoresToNoShop() {
        long n = txn.issueNonce(owner.id, "setup");
        txn.crashAt(Point.PLAYER_TEMP, () -> { throw new ShopTxn.Crash("x"); });
        assertThrows(ShopTxn.Crash.class, () -> txn.run(owner, Facts.ok(), new Req(Op.SETUP, null, n, 0, null, 0, 0, 0, -1, -1, false,
                new ShopTxn.Setup("world", 1, 2, 3, "CHEST", ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1, true, SIGN.kind(), "owner"), null)));
        ShopTxn.Report r = restart();
        assertEquals(1, r.restored());
        assertEquals(3, ShopItems.count(owner.inv, SIGN.kind()));
        assertTrue(txn.shops().stream().allMatch(s -> s.ended), "no live shop");
        assertEquals(start, ShopFakes.tally(players, false, txn.shops()));
    }

    // ------------------------------------------------------------------ the hopper feed
    @Test
    void feedArrivesThenBecomesStockAfterThreeSavesAndTwoAutosaveIntervals() {
        txn.arrivingMinMs(600_000);
        String id = setup(owner, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1);
        assertEquals(0, txn.feedRoom(id, DIAMOND), "only the shop's own item");
        assertEquals(256, txn.feedRoom(id, NETHERITE), "the window cap");
        assertTrue(txn.credit(id, NETHERITE, 70, "world:1:65:0"));
        assertEquals(70, txn.get(id).arrivingCount());
        assertFalse(txn.credit(id, NETHERITE, 187, "world:1:65:0"), "beyond the window cap");
        assertEquals(186, txn.feedRoom(id, NETHERITE));
        txn.worldSaved("world");
        assertEquals(0, ShopItems.count(txn.get(id).stock, NETHERITE.kind()), "one save is not enough");
        txn.worldSaved("nether");
        txn.worldSaved("world");
        assertEquals(0, ShopItems.count(txn.get(id).stock, NETHERITE.kind()), "two saves are not enough (red team 12-24 #3)");
        txn.worldSaved("world");
        assertEquals(0, ShopItems.count(txn.get(id).stock, NETHERITE.kind()), "three saves, but not the time yet");
        now += 600_000;
        txn.worldSaved("world");
        assertEquals(70, ShopItems.count(txn.get(id).stock, NETHERITE.kind()));
        assertEquals(0, txn.get(id).arrivingCount());
        now += 300_000;
        assertEquals(256, txn.feedRoom(id, NETHERITE), "a new window");
        // a crash drops arriving (never doubled: the hopper's chunk may not have been saved)
        assertTrue(txn.credit(id, NETHERITE, 5, "world:1:65:0"));
        ShopTxn.Report r = restart();
        assertEquals(5, r.arrivingDropped());
        assertEquals(0, txn.get(id).arrivingCount());
        start = ShopFakes.tally(players, false, txn.shops());              // (the hopper's items joined the world)
        // buy shops / showcases take nothing; a full stock takes nothing
        String buyShop = setup(owner, ShopState.Kind.BUY, NETHERITE, DIAMOND, 1, 1);
        assertEquals(0, txn.feedRoom(buyShop, NETHERITE));
        ShopState s = txn.get(id);
        for (int i = 0; i < 54; i++) s.stock[i] = NETHERITE.withCount(64);
        assertEquals(0, txn.feedRoom(id, NETHERITE));
        assertFalse(txn.credit(id, NETHERITE, 1, "x"));
        assertEquals(0, txn.feedRoom("nope", NETHERITE));
    }

    @Test
    void arrivingThatDoesNotFitWaitsAndShutdownGivesItBack() {
        String id = setup(owner, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1);
        assertTrue(txn.credit(id, NETHERITE, 64, "world:1:65:0"));
        ShopState s = txn.get(id);
        for (int i = 0; i < 54; i++) s.stock[i] = NETHERITE.withCount(64);
        s.stock[0] = NETHERITE.withCount(60);
        txn.worldSaved("world");
        txn.worldSaved("world");
        assertEquals(64, txn.get(id).arrivingCount(), "two saves are never enough (no time rule here)");
        txn.worldSaved("world");
        assertEquals(60, txn.get(id).arrivingCount(), "4 fitted, 60 wait");
        List<ShopState.Arriving> back = txn.takeArrivingForShutdown(id);
        assertEquals(60, back.stream().mapToLong(a -> a.item().count()).sum());
        assertEquals("world:1:65:0", back.get(0).source());
        assertEquals(0, disk.files.get(id).arrivingCount());
        assertTrue(txn.takeArrivingForShutdown(id).isEmpty());
    }

    @Test
    void lostShopsAreCollectedByTheOwnerFromAnywhere() {
        String id = sellShop();
        go(buyer, buy(buyer, id, 2));
        assertEquals(ShopTxn.NOT_LOST, go(owner, req(owner, Op.COLLECT_LOST, id)).key());
        assertTrue(txn.markLost(id));
        assertFalse(txn.markLost(id));
        assertEquals(ShopTxn.GONE, go(other, buy(other, id, 1)).key());
        Facts far = new Facts(true, true, false, false, true, false, false, true, false);
        assertEquals(ShopTxn.NOT_YOURS, go(other, far, req(other, Op.COLLECT_LOST, id)).key());
        assertTrue(go(owner, far, req(owner, Op.COLLECT_LOST, id)).ok());
        assertTrue(txn.get(id).ended);
    }

    /** Whatever was going on when a shop is marked lost (op /setblock today; a base owner sending a stranger's shop
     *  back later), its contents stay whole and only its owner gets them. */
    @Test
    void aLiveShopMarkedLostKeepsEverythingForItsOwner() {
        String id = sellShop();
        assertTrue(go(buyer, buy(buyer, id, 2)).ok());                 // confirmed in memory, not yet on disk
        Req open = buy(buyer, id, 3);                                  // the buyer's dialog is open on it
        assertTrue(txn.credit(id, NETHERITE, 5, "world:1:65:0"));      // a hopper is feeding it
        start = ShopFakes.tally(players, false, txn.shops());
        // frozen (a backup is running): refused, nothing changes, works after the thaw
        txn.freeze("backup");
        assertFalse(txn.markLost(id));
        assertFalse(txn.get(id).lost);
        txn.thaw("backup");
        assertTrue(txn.markLost(id));
        invariant();
        assertEquals(ShopTxn.GONE, go(buyer, open).key(), "the open dialog buys nothing");
        assertEquals(0, txn.feedRoom(id, NETHERITE), "hoppers feed it no more");
        assertFalse(txn.credit(id, NETHERITE, 1, "world:1:65:0"));
        // what was arriving isn't handed out before its time: the shop stays open for collecting until it landed
        assertTrue(go(owner, req(owner, Op.COLLECT_LOST, id)).ok());
        assertFalse(txn.get(id).ended);
        assertEquals(5, txn.get(id).arrivingCount());
        for (int i = 0; i < 3; i++) txn.worldSaved("world");
        invariant();
        assertTrue(go(owner, req(owner, Op.COLLECT_LOST, id)).ok());
        assertTrue(txn.get(id).ended);
        assertEquals(20 - 2 + 5, ShopItems.count(owner.inv, NETHERITE.kind()));
        assertEquals(64 + 24, ShopItems.count(owner.inv, DIAMOND.kind()));
        assertEquals(3, ShopItems.count(owner.inv, SIGN.kind()));
    }

    /** Bases: the owner of the base sends it back in the middle of a sale and a hopper push. */
    @Test
    void anEvictedShopKeepsEverythingForItsOwnerAndSaysWho() {
        String id = sellShop();
        assertTrue(go(buyer, buy(buyer, id, 2)).ok());
        Req open = buy(buyer, id, 3);
        assertTrue(txn.credit(id, NETHERITE, 5, "world:1:65:0"));
        start = ShopFakes.tally(players, false, txn.shops());
        txn.freeze("backup");
        assertFalse(txn.evict(id, other.id));
        txn.thaw("backup");
        disk.failNext = true;
        assertFalse(txn.evict(id, other.id), "a write that fails changes nothing");
        assertFalse(txn.get(id).lost);
        invariant();
        restart();                                                     // (a failed write freezes every shop until then)
        start = ShopFakes.tally(players, false, txn.shops());          // (a crash drops what was arriving: H-9)
        assertTrue(txn.credit(id, NETHERITE, 5, "world:1:65:0"));
        start = ShopFakes.tally(players, false, txn.shops());
        assertTrue(txn.evict(id, other.id));
        assertFalse(txn.evict(id, other.id));
        invariant();
        assertTrue(txn.get(id).evicted);
        assertTrue(ledger.stream().anyMatch(l -> l.contains(" EVICT shop=" + id) && l.contains("by=" + other.id)), ledger.toString());
        assertEquals(1, txn.ownedIn(owner.id, "world"), "it counts until it is collected");
        assertEquals(ShopTxn.GONE, go(buyer, open).key());
        assertEquals(ShopTxn.NOT_YOURS, go(other, req(other, Op.COLLECT_LOST, id)).key());
        assertEquals(5, txn.takeArrivingForShutdown(id).stream().mapToLong(x -> x.item().count()).sum(), "a clean stop gives the hopper its items");
        start = ShopFakes.tally(players, false, txn.shops());
        assertTrue(go(owner, req(owner, Op.COLLECT_LOST, id)).ok());
        assertTrue(txn.get(id).ended);
        assertEquals(0, txn.ownedIn(owner.id, "world"));
    }

    /** Whether its owner knows is part of the shop: it survives a crash, a collect that is undone, and a backup. */
    @Test
    void anEvictedShopRemembersUntilItsOwnerWasTold() {
        String id = sellShop();
        assertFalse(txn.canTell(id));
        assertFalse(txn.told(id));
        assertTrue(txn.evict(id, other.id));
        restart();
        assertTrue(txn.get(id).tellOwner && txn.canTell(id));
        owner.readBackThrows = true;
        assertFalse(go(owner, req(owner, Op.COLLECT_LOST, id)).ok());
        assertFalse(txn.canTell(id), "nothing can be written now");
        owner.readBackThrows = false;
        restart();
        txn.freeze("backup");
        assertFalse(txn.canTell(id));
        assertFalse(txn.told(id));
        txn.thaw("backup");
        assertTrue(txn.canTell(id));
        assertTrue(txn.told(id));
        assertFalse(txn.canTell(id));
        restart();
        assertFalse(txn.get(id).tellOwner);
        assertTrue(txn.get(id).lost && txn.get(id).evicted);
        invariant();
    }

    /** kill -9 in the middle of a sale, then the start decides that sale, then it is sent back: nothing doubled. */
    @Test
    void anUndecidedSaleKeepsAShopWhereItIs() {
        String id = sellShop();
        buyer.readBackThrows = true;
        assertFalse(go(buyer, buy(buyer, id, 2)).ok());
        assertFalse(txn.evict(id, other.id), "its newest entry isn't decided");
        buyer.readBackThrows = false;
        restart();
        assertTrue(txn.evict(id, other.id));
        assertEquals(start, ShopFakes.tally(players, false, txn.shops()));
        restart();
        assertTrue(txn.get(id).lost);
        assertTrue(go(owner, req(owner, Op.COLLECT_LOST, id)).ok());
    }

    /** kill -9 right after a shop was marked lost: still lost, and the last sale stays exactly once. */
    @Test
    void aShopMarkedLostRightAfterASaleSurvivesACrash() {
        String id = sellShop();
        assertTrue(go(buyer, buy(buyer, id, 2)).ok());
        assertTrue(txn.markLost(id));
        ShopTxn.Report r = restart();
        assertEquals(0, r.restored());
        assertTrue(txn.get(id).lost);
        assertEquals(start, ShopFakes.tally(players, false, txn.shops()));
        assertTrue(go(owner, req(owner, Op.COLLECT_LOST, id)).ok());
        assertTrue(txn.get(id).ended);
    }

    /** A lost shop has no place any more: a new shop can stand where it stood while its owner hasn't collected yet. */
    @Test
    void aLostShopDoesNotBlockItsOldPlace() {
        String id = sellShop();
        assertTrue(txn.markLost(id));
        ShopState was = txn.get(id);
        long n = txn.issueNonce(owner.id, "setup");
        Outcome o = go(owner, new Req(Op.SETUP, null, n, 0, null, 0, 0, 0, -1, -1, false,
                new ShopTxn.Setup(was.world, was.x, was.y, was.z, "CHEST", ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1, true, SIGN.kind(), "owner"), null));
        assertTrue(o.ok(), o.key());
        assertTrue(go(owner, req(owner, Op.COLLECT_LOST, id)).ok());
        assertTrue(txn.get(id).ended);
        assertFalse(txn.get(o.after().id).ended);
    }

    @Test
    void ledgerLinesAndRestartKeepsCounters() {
        String id = sellShop();
        go(buyer, buy(buyer, id, 2));
        assertTrue(ledger.stream().anyMatch(l -> l.contains(" BUY shop=" + id) && l.contains("n=2")));
        assertEquals(2, txn.get(id).sales);
        restart();
        assertEquals(2, txn.get(id).sales);
    }

    @Test
    void thawLiftsAnOrdinaryFreeze() {
        String id = sellShop();
        txn.freeze("backup");
        assertEquals(ShopTxn.FROZEN, go(buyer, buy(buyer, id, 1)).key());
        assertEquals(java.util.Set.of("backup"), txn.frozenReasons());
        assertTrue(txn.thaw("backup"));
        assertTrue(go(buyer, buy(buyer, id, 1)).ok());
        txn.worldSaved("world");          // nothing arriving: nothing happens
    }

    @Test
    void commandRecoveryClearsTheHardFreeze() {
        String id = sellShop();
        buyer.saveSilentlyFails = true;
        go(buyer, buy(buyer, id, 1));
        buyer.saveSilentlyFails = false;
        assertTrue(txn.needsRecovery());
        // the adapter reloads the files, recovers, clears
        txn.clear();
        for (ShopState s : disk.files.values()) txn.load(s.copy());
        txn.recover(new ShopTxn.Recovery() {
            @Override public long savedPseq(UUID p) { return players.stream().filter(x -> x.id.equals(p)).findFirst().get().filePseq; }
            @Override public boolean playerDataExists() { return true; }
            @Override public boolean worldLoaded(String w) { return true; }
        });
        assertTrue(txn.clearRecovery());
        assertTrue(txn.thaw("needs-recovery"));
        assertFalse(txn.frozen());
        assertEquals(start, ShopFakes.tally(players, false, txn.shops()));
    }

    @Test
    void aRecoveryWriteThatFailsKeepsTheHardFreezeUntilTheNextRecovery() {
        String id = setup(owner, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1);
        assertTrue(txn.credit(id, NETHERITE, 5, "world:1:65:0"));
        disk.failNext = true;                                   // recovery's own write (dropping arriving) fails
        ShopTxn.Report r = restart();
        assertEquals(1, r.frozen());
        assertTrue(txn.frozen(id), "a shop recovery couldn't write stays shut");
        assertEquals(ShopTxn.FROZEN, txn.run(buyer, ShopTxn.Facts.ok(), ShopTxn.Req.of(ShopTxn.Op.BUY, id, txn.issueNonce(buyer.id, id))).key());
        r = restart();                                          // the next recovery (disk fine again) settles it
        assertEquals(5, r.arrivingDropped());
        assertEquals(0, txn.get(id).arrivingCount());
        assertFalse(txn.frozen(id));
    }

    @Test
    void aPlannerBugIsCaughtByTheConservationCheck() {
        String id = sellShop();
        int writes = disk.writes;
        // a plan that hands the buyer one netherite too many (the stock isn't charged for it)
        txn.planTamper = p -> {
            Stack[] pl = ShopItems.copy(p.player());
            ShopItems.put(pl, NETHERITE, 1);
            return new ShopRules.Plan(p.n(), pl, p.stock(), p.till(), p.sign(), p.listings(), null);
        };
        now += 200;
        Outcome o = txn.run(buyer, Facts.ok(), buy(buyer, id, 1));     // (go() asserts zero check failures)
        assertFalse(o.ok());
        assertEquals(ShopTxn.ERROR, o.key());
        assertEquals(1, txn.checkFailures);
        assertEquals(start, ShopFakes.tally(players, false, txn.shops()), "nothing moved");
        assertEquals(writes, disk.writes, "nothing written");
        assertFalse(alerts.isEmpty());
        txn.planTamper = null;
        txn.checkFailures = 0;
        assertTrue(go(buyer, buy(buyer, id, 1)).ok());
    }

    @Test
    void aShopWithAnUnconfirmedNewestEntryTakesNoTransactions() {
        String id = sellShop();
        ShopState s = txn.get(id).copy();
        s.append(new ShopState.Entry(REALM, buyer.id, 99, s.snapshot(), false, "BUY", now));
        txn.load(s);                                     // (loaded without a recovery: the adapter never does this)
        assertEquals(ShopTxn.FROZEN, go(buyer, buy(buyer, id, 1)).key());
    }


    // ------------------------------------------------------------------ red team 12-24
    ShopTxn.Recovery env(boolean worldLoaded, List<String> order) {
        return new ShopTxn.Recovery() {
            @Override public long savedPseq(UUID player) {
                for (Player p : players) if (p.id.equals(player)) return p.filePseq;
                return -1;
            }
            @Override public boolean playerDataExists() { return true; }
            @Override public boolean worldLoaded(String world) { return worldLoaded; }
            @Override public boolean beforeDelete(String id) {
                order.add("index-without " + id + (disk.files.containsKey(id) ? " (file still there)" : " (file gone!)"));
                return true;
            }
        };
    }

    @Test
    void aPlayerNamedInAnUndecidedEntryCantTradeUntilItIsDecided() {
        // #2: the buy's entry can't be decided (its world isn't loaded at enable). If the buyer could trade elsewhere
        // meanwhile, their saved stamp would pass the entry's and the later recovery would confirm a buy that never
        // reached their file: a dupe. They are blocked until it's decided; the world's load decides it.
        String id = sellShop();
        other.give(SIGN, 1);
        other.save();
        start = ShopFakes.tally(players, false, txn.shops());
        String id2 = setup(other, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1);
        assertTrue(go(other, tap(other, Op.STOCK_IN, id2, slotOf(other.inv, NETHERITE), -1, false)).ok());
        assertTrue(txn.flushConfirmations() >= 1, "a world save writes the confirmations");
        Map<String, Long> durable = ShopFakes.tally(players, true, disk.files.values());
        txn.crashAt(Point.FILE_WRITTEN, () -> { throw new ShopTxn.Crash("x"); });
        assertThrows(ShopTxn.Crash.class, () -> txn.run(buyer, Facts.ok(), buy(buyer, id, 1)));
        txn = engine(REALM);
        for (ShopState st : disk.files.values()) txn.load(st.copy());
        players.forEach(Player::reload);
        ShopTxn.Report r = txn.recover(env(false, new ArrayList<>()));
        assertEquals(1, r.frozen(), "only the undecided shop: the other one's confirmation reached its file");
        assertTrue(txn.shopFrozen(id).startsWith(ShopTxn.WORLD_NOT_LOADED), txn.shopFrozen(id));
        assertNull(txn.shopFrozen(id2));
        assertTrue(txn.unresolvedFor(buyer.id));
        assertFalse(txn.unresolvedFor(other.id));
        // (txn.run, not go(): until it's decided the undecided shop's file and the buyer's file don't add up, by design)
        now += 200;
        txn.tick();
        assertEquals(ShopTxn.FROZEN, txn.run(buyer, Facts.ok(), buy(buyer, id2, 1)).key(), "blocked everywhere until decided");
        assertEquals(ShopTxn.OWN, txn.run(other, Facts.ok(), buy(other, id2, 1)).key(), "everyone else trades as usual");
        // the world loads: decided now (the buyer's file never got the buy: restored)
        ShopTxn.Report w = txn.recoverWorld("world", env(true, new ArrayList<>()));
        assertEquals(1, w.restored());
        assertFalse(txn.unresolvedFor(buyer.id));
        assertEquals(durable, ShopFakes.tally(players, false, txn.shops()));
        assertTrue(go(buyer, buy(buyer, id2, 1)).ok());
        assertTrue(go(buyer, buy(buyer, id, 1)).ok());
        assertEquals(0, txn.recoverWorld("world", env(true, new ArrayList<>())).restored(), "nothing left to decide");
    }

    @Test
    void confirmationsReachTheFileAtAWorldSaveSoACleanRestartHasNothingToDecide() {
        String id = sellShop();
        go(buyer, buy(buyer, id, 1));
        assertFalse(disk.files.get(id).newest().confirmed(), "lazy until something writes");
        int writes = disk.writes;
        assertEquals(1, txn.flushConfirmations());
        assertEquals(writes + 1, disk.writes);
        assertTrue(disk.files.get(id).newest().confirmed());
        assertEquals(0, txn.flushConfirmations(), "nothing twice");
        ShopTxn.Report r = restart();
        assertEquals(0, r.confirmed() + r.restored(), "a clean restart decides nothing");
        // a failed flush (hard freeze) keeps it for the next one
        go(buyer, buy(buyer, id, 1));
        disk.failNext = true;
        assertEquals(0, txn.flushConfirmations());
        assertTrue(txn.needsRecovery());
    }

    @Test
    void theIndexDropsATombstoneBeforeItsFileIsDeleted() {
        String id = sellShop();
        assertTrue(go(owner, req(owner, Op.CLOSE, id)).ok());
        List<String> order = new ArrayList<>();
        txn = engine(REALM);
        for (ShopState st : disk.files.values()) txn.load(st.copy());
        txn.recover(env(true, order));                         // first recovery: seen, kept
        assertTrue(order.isEmpty());
        txn = engine(REALM);
        for (ShopState st : disk.files.values()) txn.load(st.copy());
        assertEquals(1, txn.recover(env(true, order)).tombstonesDeleted());
        assertEquals(List.of("index-without " + id + " (file still there)"), order);
        assertFalse(disk.files.containsKey(id));
        // an index write that fails keeps the file
        String id2 = sellShop2();
        assertTrue(go(owner, req(owner, Op.CLOSE, id2)).ok());
        restart();
        txn = engine(REALM);
        for (ShopState st : disk.files.values()) txn.load(st.copy());
        txn.recover(new ShopTxn.Recovery() {
            @Override public long savedPseq(UUID p) { return 99; }
            @Override public boolean playerDataExists() { return true; }
            @Override public boolean worldLoaded(String w) { return true; }
            @Override public boolean beforeDelete(String i) { return false; }
        });
        assertTrue(disk.files.containsKey(id2));
    }

    @Test
    void aFrozenShopsArrivingItemsGoBackAtACleanStopToo() {
        String id = setup(owner, ShopState.Kind.SELL, NETHERITE, DIAMOND, 1, 1);
        assertTrue(txn.credit(id, NETHERITE, 7, "world:1:65:0"));
        txn.freezeShop(id, "an op is looking");
        List<ShopState.Arriving> back = txn.takeArrivingForShutdown(id);
        assertEquals(7, back.stream().mapToLong(a -> a.item().count()).sum(), "#9: back to the source, not dropped later");
        assertEquals(0, disk.files.get(id).arrivingCount());
    }
}
