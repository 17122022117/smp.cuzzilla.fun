package fun.cuzzilla.smp.polish.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The test plot's extra rules (owner 2026-12-23): animals there, and a small test nether for its portals. Pure, so the
 * "never in the season" part is unit-tested: the test nether exists only while a test plot world is really loaded on
 * this server (the season phase loads "world", never "testworld"), never on a side server or in the museum.
 */
public final class TestPlotRules {
    private TestPlotRules() {}

    public static final String NETHER = "testnether";
    public static final int NETHER_BORDER = 256;

    /** Should the test nether be created / loaded right now? */
    public static boolean netherActive(boolean guardOn, boolean netherOn, Set<String> plotWorlds, Set<String> loaded,
                                       boolean sideServer, boolean museum) {
        if (!guardOn || !netherOn || sideServer || museum) return false;
        for (String w : plotWorlds) if (!w.equals(NETHER) && loaded.contains(w)) return true;
        return false;
    }

    /** The test plot's spawning gamerules (26.x names): animals spawn naturally when on, monsters never. */
    public static Map<String, Boolean> gamerules(boolean animals) {
        Map<String, Boolean> m = new LinkedHashMap<>();
        m.put("spawn_mobs", animals);
        m.put("spawn_monsters", false);
        return m;
    }

    /** Items the guard bans only because they make mobs: allowed again when animals are on (spawn eggs: by their mob). */
    public static final Set<String> ANIMAL_ITEMS = Set.of("egg", "blue_egg", "brown_egg", "turtle_egg", "sniffer_egg",
            "frogspawn", "cod_bucket", "salmon_bucket", "pufferfish_bucket", "tropical_fish_bucket", "axolotl_bucket",
            "tadpole_bucket");
}
