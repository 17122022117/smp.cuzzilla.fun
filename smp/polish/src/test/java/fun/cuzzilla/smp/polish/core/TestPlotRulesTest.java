package fun.cuzzilla.smp.polish.core;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestPlotRulesTest {
    static final Set<String> PLOT = Set.of("testworld");

    @Test
    void the_test_nether_comes_only_with_a_loaded_test_plot() {
        assertTrue(TestPlotRules.netherActive(true, true, PLOT, Set.of("testworld"), false, false));
        // the season phase: the level is "world" (+ its real nether/end), the plot world isn't loaded
        assertFalse(TestPlotRules.netherActive(true, true, PLOT, Set.of("world", "world_nether", "world_the_end"), false, false));
        // a test nether loaded from before doesn't keep itself alive
        assertFalse(TestPlotRules.netherActive(true, true, Set.of("testworld", TestPlotRules.NETHER), Set.of("world", TestPlotRules.NETHER), false, false));
        assertFalse(TestPlotRules.netherActive(true, false, PLOT, Set.of("testworld"), false, false), "switch off");
        assertFalse(TestPlotRules.netherActive(false, true, PLOT, Set.of("testworld"), false, false), "guard off");
        assertFalse(TestPlotRules.netherActive(true, true, PLOT, Set.of("testworld"), true, false), "side server");
        assertFalse(TestPlotRules.netherActive(true, true, PLOT, Set.of("testworld"), false, true), "museum");
        assertFalse(TestPlotRules.netherActive(true, true, Set.of(), Set.of("testworld"), false, false), "no plot configured");
    }

    @Test
    void monsters_never_spawn_on_the_plot_animals_by_the_switch() {
        assertEquals(Map.of("spawn_mobs", true, "spawn_monsters", false), TestPlotRules.gamerules(true));
        assertEquals(Map.of("spawn_mobs", false, "spawn_monsters", false), TestPlotRules.gamerules(false));
    }
}
