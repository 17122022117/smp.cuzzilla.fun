package fun.cuzzilla.smp.polish.core;

import java.util.Map;

/**
 * Dynamic lights (owner 2026-12-10, mod-style pack): how bright a held or dropped item shines, by item id (no
 * namespace). Values follow the blocks they place (torch 14, lantern 15, soul fire 10, …); buckets of lava shine like
 * lava. Anything else: 0.
 */
public final class LightLevels {
    private LightLevels() {}

    private static final Map<String, Integer> LEVEL = Map.ofEntries(
            Map.entry("torch", 14), Map.entry("wall_torch", 14), Map.entry("copper_torch", 14),
            Map.entry("soul_torch", 10), Map.entry("redstone_torch", 7),
            Map.entry("lantern", 15), Map.entry("soul_lantern", 10), Map.entry("copper_lantern", 15),
            Map.entry("glowstone", 15), Map.entry("sea_lantern", 15), Map.entry("shroomlight", 15),
            Map.entry("jack_o_lantern", 15), Map.entry("lava_bucket", 15), Map.entry("beacon", 15), Map.entry("conduit", 15),
            Map.entry("ochre_froglight", 15), Map.entry("verdant_froglight", 15), Map.entry("pearlescent_froglight", 15),
            Map.entry("end_rod", 14), Map.entry("campfire", 15), Map.entry("soul_campfire", 10),
            Map.entry("glow_berries", 14), Map.entry("blaze_rod", 10), Map.entry("blaze_powder", 8),
            Map.entry("magma_block", 3), Map.entry("crying_obsidian", 10), Map.entry("respawn_anchor", 15),
            Map.entry("amethyst_cluster", 5), Map.entry("sea_pickle", 6), Map.entry("glow_lichen", 7),
            Map.entry("enchanting_table", 7), Map.entry("ender_chest", 7), Map.entry("brewing_stand", 1),
            Map.entry("nether_star", 15), Map.entry("glow_ink_sac", 8), Map.entry("light", 15));

    public static int of(String itemId) {
        return LEVEL.getOrDefault(itemId, 0);
    }

    /** The brighter of two hands (or a hand and burning: 15). */
    public static int max(int a, int b) {
        return Math.max(0, Math.max(a, b));
    }
}
