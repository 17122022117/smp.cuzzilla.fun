package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.ShopItems.Stack;
import fun.cuzzilla.smp.polish.core.ShopState;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What a shop file must hold to load (docs/CHEST-SHOPS-PLAN.md H-21; B's sliders cap a quantity at 9 stacks): the
 * terms caps are checked on load as well as at commit, and numbers are whole numbers only. (Item bytes need a running
 * server; the e2e covers a whole file.)
 */
class ShopFilesTest {
    static final Stack DIAMOND = new Stack("diamond", new byte[0], 1, 64);
    static final Stack PEARL = new Stack("pearl", new byte[0], 1, 16);
    static final Stack SWORD = new Stack("sword", new byte[0], 1, 1);

    static ShopState shop(ShopState.Kind kind, Stack sell, Stack pay, long amount, long price) {
        ShopState s = new ShopState();
        s.id = "t";
        s.owner = UUID.randomUUID();
        s.kind = kind;
        s.sellTemplate = sell;
        s.payTemplate = pay;
        s.amount = amount;
        s.price = price;
        return s;
    }

    @Test
    void termsAtTheCapsLoad() {
        ShopFiles.checkLoaded(shop(ShopState.Kind.SELL, DIAMOND, PEARL, 9 * 64, 9 * 16));
        ShopFiles.checkLoaded(shop(ShopState.Kind.BUY, SWORD, DIAMOND, 9, 9 * 64));
        ShopFiles.checkLoaded(shop(ShopState.Kind.SELL, DIAMOND, SWORD, 1, 1));
    }

    @Test
    void termsOverTheCapsDoNot() {
        assertThrows(IllegalArgumentException.class, () -> ShopFiles.checkLoaded(shop(ShopState.Kind.SELL, DIAMOND, PEARL, 9 * 64 + 1, 1)));
        assertThrows(IllegalArgumentException.class, () -> ShopFiles.checkLoaded(shop(ShopState.Kind.SELL, DIAMOND, PEARL, 1, 9 * 16 + 1)));
        assertThrows(IllegalArgumentException.class, () -> ShopFiles.checkLoaded(shop(ShopState.Kind.BUY, SWORD, DIAMOND, 10, 1)));
        assertThrows(IllegalArgumentException.class, () -> ShopFiles.checkLoaded(shop(ShopState.Kind.SELL, DIAMOND, SWORD, 1, 10)));
        assertThrows(IllegalArgumentException.class, () -> ShopFiles.checkLoaded(shop(ShopState.Kind.SELL, DIAMOND, PEARL, 0, 1)));
        assertThrows(IllegalArgumentException.class, () -> ShopFiles.checkLoaded(shop(ShopState.Kind.SELL, DIAMOND, PEARL, 1, 0)));
        assertThrows(IllegalArgumentException.class, () -> ShopFiles.checkLoaded(shop(ShopState.Kind.SELL, DIAMOND, PEARL, 1, -5)));
    }

    @Test
    void anEndedShopLoadsWhateverItsTerms() {
        ShopState s = shop(ShopState.Kind.SELL, DIAMOND, PEARL, 10_000, 10_000);
        s.ended = true;
        ShopFiles.checkLoaded(s);
    }

    @Test
    void showcaseListingPricesHaveTheSameCap() {
        ShopState s = shop(ShopState.Kind.SHOWCASE, null, PEARL, 1, 1);
        s.listings.put(3, new ShopState.Listing("a", 3, PEARL, 9 * 16, 1));
        ShopFiles.checkLoaded(s);
        s.listings.put(4, new ShopState.Listing("b", 4, SWORD, 10, 1));
        assertThrows(IllegalArgumentException.class, () -> ShopFiles.checkLoaded(s));
        s.listings.remove(4);
        s.listings.put(5, new ShopState.Listing("c", 5, DIAMOND, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> ShopFiles.checkLoaded(s));
    }

    @Test
    void wholeNumbersOnly() {
        assertEquals(5, ShopFiles.whole(5));
        assertEquals(5_000_000_000L, ShopFiles.whole(5_000_000_000L));
        assertEquals(0, ShopFiles.whole(null), "missing: 0, which the terms check refuses");
        for (Object bad : new Object[]{2.5, Double.NaN, Double.POSITIVE_INFINITY, 3.0f, "7", new BigInteger("99999999999999999999"), true})
            assertThrows(IllegalArgumentException.class, () -> ShopFiles.whole(bad), String.valueOf(bad));
    }

    @Test
    void anUnconfirmedNewestEntryNeedsItsBefore() {
        ShopState s = shop(ShopState.Kind.SELL, DIAMOND, PEARL, 1, 1);
        s.journal.add(new ShopState.Entry("r", UUID.randomUUID(), 1, null, true, "BUY", 0));
        ShopFiles.checkLoaded(s);
        s.journal.add(new ShopState.Entry("r", UUID.randomUUID(), 2, null, false, "BUY", 0));
        assertThrows(IllegalArgumentException.class, () -> ShopFiles.checkLoaded(s));
    }
}
