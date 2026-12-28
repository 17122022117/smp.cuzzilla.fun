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
    void whetherTheOwnerWasToldIsInTheFile() throws Exception {
        ShopState s = shop(null, null, null, 0, 0);
        s.world = "w";
        s.ended = true;
        for (boolean tell : new boolean[] {true, false}) {
            s.tellOwner = tell;
            var y = new org.bukkit.configuration.file.YamlConfiguration();
            y.loadFromString(ShopFiles.encode(s).saveToString());
            assertEquals(tell, ShopFiles.decode(y).tellOwner);
        }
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

    /** #4: what one whole-shop write (YAML + temp + fsync + rename + dir fsync) costs at the per-shop byte cap.
     *  Prints the numbers (run with -Dshops.measure=true); the cap in config.yml (max-shop-kb) comes from them. */
    @Test
    void measureAWholeShopWriteAtTheCap() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Boolean.getBoolean("shops.measure"), "measurement: -Dshops.measure=true");
        java.io.File dir = java.nio.file.Files.createTempDirectory("shopwrite").toFile();
        ShopFiles f = new ShopFiles(dir, java.util.logging.Logger.getLogger("t"));
        java.util.Random r = new java.util.Random(1);
        for (int kb : new int[]{64, 256, 1024, 2048, 8192}) {
            ShopState s = shop(ShopState.Kind.SHOWCASE, null, DIAMOND, 1, 1);
            s.id = "m" + kb;
            int per = kb * 1024 / 54;
            for (int i = 0; i < 54; i++) {
                byte[] b = new byte[per];
                r.nextBytes(b);
                s.stock[i] = new Stack("k" + i, b, 1, 1);
            }
            long[] t = new long[11];
            for (int i = 0; i < t.length; i++) {
                s.writeCounter = i + 1;
                long t0 = System.nanoTime();
                f.write(s, () -> {});
                t[i] = System.nanoTime() - t0;
            }
            java.util.Arrays.sort(t);
            System.out.printf("SHOP WRITE %5d KB: median %.1f ms, max %.1f ms%n", kb, t[5] / 1e6, t[10] / 1e6);
        }
    }
}
