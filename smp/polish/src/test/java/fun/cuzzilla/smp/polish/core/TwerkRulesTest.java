package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TwerkRulesTest {
    @Test void whatGrows() {
        for (String yes : new String[]{"wheat", "CARROTS", "potatoes", "beetroots", "melon_stem", "pumpkin_stem",
                "sweet_berry_bush", "cocoa", "oak_sapling", "cherry_sapling", "bamboo_sapling", "mangrove_propagule",
                "torchflower_crop", "pitcher_crop"})
            assertTrue(TwerkRules.growable(yes), yes);
        for (String no : new String[]{"grass_block", "short_grass", "moss_block", "dandelion", "nether_wart",
                "sugar_cane", "cactus", "stone", "", null})
            assertFalse(TwerkRules.growable(no), String.valueOf(no));
    }

    @Test void atMostNPerSecondSliding() {
        var t = new TwerkRules(4);
        int counted = 0;
        for (int ms = 0; ms < 1000; ms += 25) if (t.count("a", ms)) counted++;   // 40 sneaks in one second
        assertEquals(4, counted);
        assertTrue(t.count("a", 1000), "the oldest (t=0) left the window");
        assertTrue(t.count("b", 0), "per player");
        t.forget("a");
        for (int i = 0; i < 4; i++) assertTrue(t.count("a", 1001));
        assertFalse(t.count("a", 1001));
        assertThrows(IllegalArgumentException.class, () -> new TwerkRules(0));
    }

    @Test void neverMoreThanNInAnyWindow() {
        var t = new TwerkRules(4);
        java.util.List<Long> ok = new java.util.ArrayList<>();
        java.util.Random r = new java.util.Random(3);
        long now = 0;
        for (int i = 0; i < 5000; i++) {
            now += r.nextInt(120);
            if (t.count("p", now)) ok.add(now);
        }
        for (int i = 4; i < ok.size(); i++) assertTrue(ok.get(i) - ok.get(i - 4) >= 1000, "5 counted within 1 s at " + i);
    }
}
