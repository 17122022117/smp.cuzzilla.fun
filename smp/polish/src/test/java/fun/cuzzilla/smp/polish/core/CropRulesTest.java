package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.CropRules.Drop;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class CropRulesTest {
    @Test void knownCropsAndSeeds() {
        for (var e : Map.of("wheat", "wheat_seeds", "carrots", "carrot", "potatoes", "potato", "beetroots", "beetroot_seeds",
                "nether_wart", "nether_wart", "cocoa", "cocoa_beans").entrySet()) {
            assertTrue(CropRules.harvestable(e.getKey()));
            assertEquals(e.getValue(), CropRules.seedFor(e.getKey()).orElseThrow());
        }
        for (String no : List.of("melon", "pumpkin", "sugar_cane", "sweet_berry_bush", "torchflower", "pitcher_crop", "stone"))
            assertFalse(CropRules.harvestable(no), no);
        assertTrue(CropRules.seedFor("melon").isEmpty());
    }

    @Test void takesExactlyOneSeedFromTheFirstSeedStack() {
        var h = CropRules.takeSeed("wheat", List.of(new Drop("wheat", 1), new Drop("wheat_seeds", 3))).orElseThrow();
        assertEquals("wheat_seeds", h.seed());
        assertEquals(List.of(new Drop("wheat", 1), new Drop("wheat_seeds", 2)), h.give());
        // a single seed stack disappears entirely; a second seed stack is untouched
        h = CropRules.takeSeed("wheat", List.of(new Drop("wheat_seeds", 1), new Drop("wheat", 1), new Drop("wheat_seeds", 2))).orElseThrow();
        assertEquals(List.of(new Drop("wheat", 1), new Drop("wheat_seeds", 2)), h.give());
        // carrots: the crop is its own seed
        h = CropRules.takeSeed("carrots", List.of(new Drop("carrot", 4))).orElseThrow();
        assertEquals(List.of(new Drop("carrot", 3)), h.give());
    }

    @Test void noSeedInTheDropsMeansNoHarvest() {
        assertTrue(CropRules.takeSeed("wheat", List.of(new Drop("wheat", 1))).isEmpty());
        assertTrue(CropRules.takeSeed("wheat", List.of()).isEmpty());
        assertTrue(CropRules.takeSeed("wheat", List.of(new Drop("wheat_seeds", 0))).isEmpty());
        assertTrue(CropRules.takeSeed("stone", List.of(new Drop("stone", 1))).isEmpty());
    }

    @Test void neverCreatesItems() {
        // property: for random drop lists, output = input minus exactly one seed (never more, never less)
        Random r = new Random(7);
        String[] types = {"wheat", "wheat_seeds", "poisonous_potato", "potato"};
        for (int run = 0; run < 2000; run++) {
            String crop = r.nextBoolean() ? "wheat" : "potatoes";
            var drops = new java.util.ArrayList<Drop>();
            for (int n = r.nextInt(5); n > 0; n--) drops.add(new Drop(types[r.nextInt(types.length)], r.nextInt(5)));
            var in = totals(drops);
            var res = CropRules.takeSeed(crop, drops);
            String seed = CropRules.seedFor(crop).orElseThrow();
            if (in.getOrDefault(seed, 0) == 0) {
                assertTrue(res.isEmpty(), drops.toString());
                continue;
            }
            var out = totals(res.orElseThrow().give());
            in.merge(seed, -1, Integer::sum);
            in.values().removeIf(v -> v == 0);
            assertEquals(in, out, drops.toString());
            assertTrue(res.get().give().stream().allMatch(d -> d.amount() > 0));
        }
    }

    @Test void dropsRejectNegativeAmounts() {
        assertThrows(IllegalArgumentException.class, () -> new Drop("wheat", -1));
    }

    private static Map<String, Integer> totals(List<Drop> l) {
        Map<String, Integer> m = new HashMap<>();
        for (Drop d : l) if (d.amount() > 0) m.merge(d.type(), d.amount(), Integer::sum);
        return m;
    }
}
