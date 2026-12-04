package fun.cuzzilla.smp.polish.core;

import fun.cuzzilla.smp.polish.core.Vein.P;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class VeinTest {
    static final class W {
        final Map<P, String> blocks = new HashMap<>();
        final Set<P> canopy = new HashSet<>();
        W put(int x, int y, int z, String m) { blocks.put(new P(x, y, z), m); return this; }
        String at(P p) { return blocks.getOrDefault(p, "stone"); }
    }

    @Test void groups() {
        assertEquals(new Vein.Group(Vein.Kind.ORE, "iron_ore"), Vein.group("deepslate_iron_ore").orElseThrow());
        assertEquals(Vein.group("iron_ore"), Vein.group("DEEPSLATE_IRON_ORE"));
        assertEquals(Vein.Kind.ORE, Vein.group("nether_quartz_ore").orElseThrow().kind());
        assertEquals(Vein.Kind.TREE, Vein.group("oak_log").orElseThrow().kind());
        assertEquals(Vein.Kind.TREE, Vein.group("crimson_stem").orElseThrow().kind());
        for (String no : new String[]{"ancient_debris", "stripped_oak_log", "stripped_warped_stem", "oak_planks", "oak_wood",
                "stone", "raw_iron_block", "", null})
            assertTrue(Vein.group(no).isEmpty(), String.valueOf(no));
        assertNotEquals(Vein.group("oak_log"), Vein.group("birch_log"));
        assertNotEquals(Vein.group("iron_ore"), Vein.group("gold_ore"));
    }

    @Test void oreVeinIncludesDeepslateAndDiagonalsButNotOtherOres() {
        W w = new W().put(0, 0, 0, "iron_ore").put(1, 0, 0, "deepslate_iron_ore").put(2, 1, 1, "iron_ore") // diagonal
                .put(0, 1, 0, "gold_ore").put(-1, 0, 0, "ancient_debris");
        var r = Vein.find(new P(0, 0, 0), w::at, p -> false, 64).orElseThrow();
        assertEquals(Set.of(new P(0, 0, 0), new P(1, 0, 0), new P(2, 1, 1)), new HashSet<>(r.blocks()));
        assertEquals(new P(0, 0, 0), r.blocks().get(0), "the mined block comes first");
    }

    @Test void capKeepsTheNearestAndCountsTheFirst() {
        W w = new W();
        for (int x = 0; x < 10; x++) for (int y = 0; y < 10; y++) for (int z = 0; z < 10; z++) w.put(x, y, z, "coal_ore");
        var r = Vein.find(new P(0, 0, 0), w::at, p -> false, 64).orElseThrow();
        assertEquals(64, r.blocks().size());
        long far = r.blocks().stream().mapToLong(p -> p.dist2(new P(0, 0, 0))).max().orElseThrow();
        // nothing left out is nearer than the farthest one taken
        for (var e : w.blocks.keySet()) if (!r.blocks().contains(e)) assertTrue(e.dist2(new P(0, 0, 0)) >= far);
        assertEquals(1, Vein.find(new P(0, 0, 0), w::at, p -> false, 1).orElseThrow().blocks().size());
        assertThrows(IllegalArgumentException.class, () -> Vein.find(new P(0, 0, 0), w::at, p -> false, 0));
    }

    @Test void unknownBlocksAreWalls() {
        W w = new W().put(0, 0, 0, "iron_ore").put(1, 0, 0, "iron_ore").put(3, 0, 0, "iron_ore");
        w.blocks.put(new P(2, 0, 0), null); // unloaded chunk / outside the border between them
        var r = Vein.find(new P(0, 0, 0), p -> w.blocks.containsKey(p) ? w.blocks.get(p) : "stone", p -> false, 64).orElseThrow();
        assertEquals(2, r.blocks().size());
    }

    @Test void treeNeedsNaturalCanopyElseOnlyOneLog() {
        W w = new W();
        for (int y = 0; y < 5; y++) w.put(0, y, 0, "oak_log");
        w.put(1, 5, 1, "oak_log"); // diagonal branch
        w.put(0, 2, 1, "birch_log"); // other wood touching: not part of it
        assertEquals(1, Vein.find(new P(0, 0, 0), w::at, p -> false, 64).orElseThrow().blocks().size(), "a log pillar without leaves is a build");
        w.canopy.add(new P(1, 6, 1));
        var r = Vein.find(new P(0, 0, 0), w::at, w.canopy::contains, 64).orElseThrow();
        assertEquals(6, r.blocks().size());
        assertFalse(r.blocks().contains(new P(0, 2, 1)));
    }

    @Test void notVeinmineable() {
        W w = new W();
        assertTrue(Vein.find(new P(0, 0, 0), w::at, p -> true, 64).isEmpty());
        w.put(0, 0, 0, "ancient_debris").put(1, 0, 0, "ancient_debris");
        assertTrue(Vein.find(new P(0, 0, 0), w::at, p -> true, 64).isEmpty());
    }

    @Test void randomVeinsAreConnectedSameGroupAndCapped() {
        Random rnd = new Random(42);
        String[] mats = {"iron_ore", "deepslate_iron_ore", "gold_ore", "stone", "coal_ore"};
        for (int run = 0; run < 300; run++) {
            W w = new W();
            for (int x = -4; x <= 4; x++) for (int y = -4; y <= 4; y++) for (int z = -4; z <= 4; z++)
                w.put(x, y, z, mats[rnd.nextInt(mats.length)]);
            w.put(0, 0, 0, "iron_ore");
            int cap = 1 + rnd.nextInt(80);
            var r = Vein.find(new P(0, 0, 0), w::at, p -> false, cap).orElseThrow();
            assertTrue(r.blocks().size() <= cap);
            assertEquals(new HashSet<>(r.blocks()).size(), r.blocks().size(), "no duplicates");
            for (P p : r.blocks()) assertEquals(Vein.group("iron_ore"), Vein.group(w.at(p)));
        }
    }

    @Test void costsAndDurability() {
        assertEquals(0f, Vein.extraExhaustion(0.005f, 0.005f));
        assertEquals(0.045f, Vein.extraExhaustion(0.05f, 0.005f), 1e-6);
        assertEquals(0f, Vein.extraExhaustion(0f, 0.005f), "never negative");
        assertTrue(Vein.toolCanTakeAnother(1561, 0));
        assertTrue(Vein.toolCanTakeAnother(1561, 1559));
        assertFalse(Vein.toolCanTakeAnother(1561, 1560), "1 point left: stop");
        assertTrue(Vein.toolCanTakeAnother(0, 0), "unbreakable/no durability");
    }
}
