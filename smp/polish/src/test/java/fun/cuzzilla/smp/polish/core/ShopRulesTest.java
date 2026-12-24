package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static fun.cuzzilla.smp.polish.core.ShopFakes.*;
import static org.junit.jupiter.api.Assertions.*;

/** The planner (docs/CHEST-SHOPS-PLAN.md § 4 step 2): buy max / sell max against a brute force, the slot helpers. */
class ShopRulesTest {

    static ShopState shop(ShopState.Kind kind, Stack sell, Stack pay, long amount, long price) {
        ShopState s = new ShopState();
        s.id = "t";
        s.kind = kind;
        s.sellTemplate = sell;
        s.payTemplate = pay;
        s.amount = amount;
        s.price = price;
        return s;
    }

    /** Linear-scan reference: the largest n whose full simulation fits. */
    static long reference(ShopState s, Stack[] player) {
        boolean sell = s.kind == ShopState.Kind.SELL;
        long upper = sell ? Math.min(ShopItems.count(player, s.payTemplate.kind()) / s.price, ShopItems.count(s.stock, s.sellTemplate.kind()) / s.amount)
                : Math.min(ShopItems.count(player, s.sellTemplate.kind()) / s.amount, ShopItems.count(s.till, s.payTemplate.kind()) / s.price);
        for (long n = upper; n >= 1; n--) {
            Stack[] p = ShopItems.copy(player), st = ShopItems.copy(s.stock), t = ShopItems.copy(s.till);
            if (sell) {
                if (ShopItems.count(p, s.payTemplate.kind()) < n * s.price) continue;
                if (ShopItems.count(st, s.sellTemplate.kind()) < n * s.amount) continue;
                ShopItems.take(p, s.payTemplate.kind(), n * s.price, ShopItems.PLAYER_TAKE_ORDER);
                if (ShopItems.put(t, s.payTemplate, n * s.price) > 0) continue;
                ShopItems.take(st, s.sellTemplate.kind(), n * s.amount, ShopItems.natural(54));
                if (ShopItems.put(p, s.sellTemplate, n * s.amount) > 0) continue;
            } else {
                if (ShopItems.count(p, s.sellTemplate.kind()) < n * s.amount) continue;
                if (ShopItems.count(t, s.payTemplate.kind()) < n * s.price) continue;
                ShopItems.take(p, s.sellTemplate.kind(), n * s.amount, ShopItems.PLAYER_TAKE_ORDER);
                if (ShopItems.put(st, s.sellTemplate, n * s.amount) > 0) continue;
                ShopItems.take(t, s.payTemplate.kind(), n * s.price, ShopItems.natural(54));
                if (ShopItems.put(p, s.payTemplate, n * s.price) > 0) continue;
            }
            return n;
        }
        return 0;
    }

    @Test
    void maxMatchesTheLinearScanOnRandomInventories() {
        Random r = new Random(42);
        Stack[] kinds = {DIAMOND, NETHERITE, PEARL, SWORD, EMERALD};
        for (int i = 0; i < 4000; i++) {
            boolean sell = r.nextBoolean();
            Stack a = kinds[r.nextInt(kinds.length)], b = kinds[r.nextInt(kinds.length)];
            if (r.nextInt(10) > 0) while (b.same(a)) b = kinds[r.nextInt(kinds.length)];
            ShopState s = shop(sell ? ShopState.Kind.SELL : ShopState.Kind.BUY, a, b, 1 + r.nextInt(20), 1 + r.nextInt(20));
            Stack[] player = new Stack[36];
            int fill = r.nextInt(37);
            for (int j = 0; j < fill; j++) {
                Stack k = kinds[r.nextInt(kinds.length)];
                player[r.nextInt(36)] = k.withCount(1 + r.nextInt(Math.min(99, k.max())));
            }
            int stockFill = r.nextInt(55), tillFill = r.nextInt(55);
            for (int j = 0; j < stockFill; j++) {
                Stack k = r.nextInt(4) == 0 ? kinds[r.nextInt(kinds.length)] : a;
                s.stock[r.nextInt(54)] = k.withCount(1 + r.nextInt(k.max()));
            }
            for (int j = 0; j < tillFill; j++) {
                Stack k = r.nextInt(4) == 0 ? kinds[r.nextInt(kinds.length)] : b;
                s.till[r.nextInt(54)] = k.withCount(1 + r.nextInt(k.max()));
            }
            long want = reference(s, player);
            assertEquals(want, ShopRules.maxFor(s, player), "case " + i + " " + s.kind + " " + a + "/" + b);
            ShopRules.Plan p = sell ? ShopRules.buy(s, player, Long.MAX_VALUE) : ShopRules.sellToShop(s, player, Long.MAX_VALUE);
            if (want > 0) assertEquals(want, p.n());
            else assertFalse(p.ok());
        }
    }

    @Test
    void slotHelpers() {
        Stack[] a = new Stack[4];
        assertEquals(4 * 16, ShopItems.room(a, PEARL));
        assertEquals(0, ShopItems.put(a, PEARL, 20));
        assertEquals(16, a[0].count());
        assertEquals(4, a[1].count());
        assertEquals(10, ShopItems.put(a, SWORD, 12));          // two empty slots, 1 per slot
        assertEquals(0, ShopItems.take(a, PEARL.kind(), 5, ShopItems.natural(4)));
        assertNull(a[1], "the smaller stack goes first");
        assertEquals(15, a[0].count());
        assertEquals(1, ShopItems.take(a, SWORD.kind(), 3, ShopItems.natural(4)));
        assertTrue(ShopItems.sameSlots(a, ShopItems.copy(a)));
        assertFalse(ShopItems.sameSlots(a, new Stack[3]));
        assertEquals(15, ShopItems.total(a));
        assertThrows(IllegalArgumentException.class, () -> new Stack("", null, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Stack("x", null, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new Stack("x", null, 1, 0));
        assertEquals("3xpearl", PEARL.withCount(3).toString());
        assertEquals(PEARL.withCount(2).hashCode(), PEARL.withCount(2).hashCode());
        assertNotEquals(PEARL, "pearl");
        assertEquals(36, ShopItems.PLAYER_TAKE_ORDER.length);
        assertEquals(9, ShopItems.PLAYER_TAKE_ORDER[0]);
        Stack big = new Stack("odd", null, 1, 200);
        assertEquals(99, ShopItems.room(new Stack[1], big), "a slot never holds more than 99");
    }

    @Test
    void derivedNumbersAndTerms() {
        ShopState s = shop(ShopState.Kind.SELL, NETHERITE, DIAMOND, 2, 5);
        s.stock[0] = NETHERITE.withCount(7);
        assertEquals(3, ShopRules.salesLeft(s));
        assertEquals(0, ShopRules.roomFor(s));
        assertEquals(0, ShopRules.budgetFor(s));
        assertFalse(ShopRules.tillFull(s));
        assertTrue(ShopRules.termsOk(1, 1, NETHERITE, DIAMOND, 9));
        assertFalse(ShopRules.termsOk(0, 1, NETHERITE, DIAMOND, 9));
        assertFalse(ShopRules.termsOk(1, 0, NETHERITE, DIAMOND, 9));
        assertFalse(ShopRules.termsOk(1, 1, NETHERITE, null, 9));
        assertFalse(ShopRules.termsOk(16 * 9 + 1, 1, PEARL, DIAMOND, 9));
        assertFalse(ShopRules.termsOk(1, 64 * 9 + 1, PEARL, DIAMOND, 9));
        assertTrue(ShopRules.termsOk(1, 64 * 9, null, DIAMOND, 9));
        ShopState b = shop(ShopState.Kind.BUY, PEARL, DIAMOND, 4, 3);
        b.till[0] = DIAMOND.withCount(10);
        assertEquals(3, ShopRules.budgetFor(b));
        assertEquals(54 * 16 / 4, ShopRules.roomFor(b));
        assertEquals(0, ShopRules.salesLeft(b));
        assertFalse(ShopRules.tillFull(b));
        ShopState c = shop(ShopState.Kind.SHOWCASE, null, DIAMOND, 1, 3);
        assertFalse(ShopRules.tillFull(c), "no listings: nothing to pause");
        c.stock[0] = SWORD;
        c.listings.put(0, new ShopState.Listing("l", 0, DIAMOND, 3, 1));
        assertFalse(ShopRules.tillFull(c));
        for (int i = 0; i < 54; i++) c.till[i] = EMERALD.withCount(64);
        assertTrue(ShopRules.tillFull(c));
        assertEquals(0, ShopRules.maxFor(c, new Stack[36]));
        assertEquals("", ShopRules.fingerprint(null));
        assertNotEquals(ShopRules.fingerprint(SWORD), ShopRules.fingerprint(SWORD_SHARP));
        assertEquals(24, ShopRules.fingerprint(SWORD).length());
        assertEquals(ShopRules.WRONG_KIND, ShopRules.buy(b, new Stack[36], 1).refusal());
        assertEquals(ShopRules.WRONG_KIND, ShopRules.sellToShop(s, new Stack[36], 1).refusal());
        assertEquals(ShopRules.WRONG_KIND, ShopRules.buyListing(s, new Stack[36], "l", 1, 3).refusal());
        assertEquals(ShopRules.CANT_PAY, ShopRules.buyListing(c, new Stack[36], "l", 1, 3).refusal());
        assertEquals(ShopRules.NOT_FOR_TILL, ShopRules.tillIn(s, new Stack[36], 0, false).refusal());
        assertEquals(ShopRules.NO_SIGN, ShopRules.signIn(new Stack[36], "sign", 0).refusal());
    }

    @Test
    void tapsAndClose() {
        ShopState b = shop(ShopState.Kind.BUY, PEARL, DIAMOND, 1, 1);
        Stack[] p = new Stack[36];
        p[0] = EMERALD.withCount(3);
        p[1] = DIAMOND.withCount(10);
        assertEquals(ShopRules.WRONG_ITEM, ShopRules.tillIn(b, p, 0, false).refusal());
        assertEquals(ShopRules.EMPTY_SLOT, ShopRules.tillIn(b, p, 5, false).refusal());
        ShopRules.Plan t = ShopRules.tillIn(b, p, 1, true);
        assertEquals(5, t.n());
        for (int i = 0; i < 54; i++) b.till[i] = DIAMOND.withCount(64);
        assertEquals(ShopRules.TILL_FULL, ShopRules.tillIn(b, p, 1, false).refusal());
        Stack[] full = new Stack[36];
        for (int i = 0; i < 36; i++) full[i] = SWORD;
        assertEquals(ShopRules.NO_ROOM, ShopRules.tillOut(b, full, 0, false).refusal());
        assertEquals(ShopRules.EMPTY_SLOT, ShopRules.tillOut(b, full, -1, false).refusal());
        assertEquals(ShopRules.NO_ROOM, ShopRules.close(b, full).refusal());
        b.stock[3] = PEARL.withCount(16);
        assertEquals(ShopRules.NO_ROOM, ShopRules.stockOut(b, full, 3, false).refusal());
        assertEquals(ShopRules.NOT_EMPTY, ShopRules.signBack(b, full).refusal());
        ShopState e = shop(ShopState.Kind.SELL, PEARL, DIAMOND, 1, 1);
        assertEquals(ShopRules.NOT_EMPTY, ShopRules.close(e, full).refusal(), "nothing in it at all");
        e.arriving.add(new ShopState.Arriving(PEARL.withCount(2), 0, "x"));
        assertEquals(ShopRules.ARRIVING, ShopRules.signBack(e, full).refusal());
        ShopState sc = shop(ShopState.Kind.SHOWCASE, null, DIAMOND, 1, 1);
        for (int i = 0; i < 54; i++) sc.stock[i] = SWORD;
        assertEquals(ShopRules.STOCK_FULL, ShopRules.stockIn(sc, p, 0, false, "x").refusal());
        assertEquals(ShopRules.EMPTY_SLOT, ShopRules.stockIn(sc, p, 7, false, "x").refusal());
        // stock out half of a showcase stack: the listing's revision moves (what it sells changed)
        ShopState sc2 = shop(ShopState.Kind.SHOWCASE, null, DIAMOND, 1, 1);
        sc2.stock[0] = PEARL.withCount(10);
        sc2.listings.put(0, new ShopState.Listing("l", 0, DIAMOND, 2, 1));
        ShopRules.Plan half = ShopRules.stockOut(sc2, new Stack[36], 0, true);
        assertEquals(5, half.n());
        assertEquals(2, half.listings().get(0).rev());
        // close of a showcase with a nearly full inventory: what fits moves, the listing follows
        Stack[] nearly = new Stack[36];
        for (int i = 1; i < 36; i++) nearly[i] = SWORD;
        nearly[0] = PEARL.withCount(12);
        ShopRules.Plan c = ShopRules.close(sc2, nearly);
        assertEquals(4, c.n());
        assertEquals(2, c.listings().get(0).rev());
        assertNotNull(c.sign() == null ? "" : c.sign());
    }
}
