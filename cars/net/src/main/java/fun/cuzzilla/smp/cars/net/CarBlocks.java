package fun.cuzzilla.smp.cars.net;

import fun.cuzzilla.smp.cars.physics.Surfaces;

/**
 * What a block is to a car, by its id ("stone_bricks", no namespace). The server and the client must answer the same
 * for the same block or their simulations part ways, so the table lives here, in the code both compile. Collision
 * boxes are not here: both sides take them from the game's own collision shape of the block state.
 */
public final class CarBlocks {
    private CarBlocks() {
    }

    /** The surface id ({@link Surfaces}) a tyre finds on top of this block. */
    public static int surface(String id) {
        if (id.endsWith("ice")) {
            return Surfaces.ICE;
        }
        if (id.equals("snow") || id.equals("snow_block") || id.equals("powder_snow")) {
            return Surfaces.SNOW;
        }
        if (id.endsWith("sand") || id.endsWith("concrete_powder")) {
            return Surfaces.SAND;
        }
        if (id.equals("gravel") || id.equals("suspicious_gravel")) {
            return Surfaces.GRAVEL;
        }
        if (id.equals("grass_block") || id.equals("moss_block") || id.equals("podzol") || id.equals("mycelium") || id.endsWith("nylium")) {
            return Surfaces.GRASS;
        }
        if (id.equals("dirt") || id.equals("coarse_dirt") || id.equals("rooted_dirt") || id.equals("farmland") || id.equals("mud")
                || id.equals("clay") || id.equals("soul_sand") || id.equals("soul_soil")) {
            return id.equals("soul_sand") ? Surfaces.SAND : Surfaces.DIRT;
        }
        // roads: what people pave with
        if (id.equals("dirt_path") || id.contains("concrete") || id.contains("brick") || id.contains("polished") || id.contains("smooth")
                || id.contains("terracotta") || id.contains("planks") || id.contains("cobble") || id.contains("tiles") || id.contains("cut_")
                || id.contains("deepslate") || id.contains("blackstone") || id.equals("stone") || id.endsWith("_slab") || id.endsWith("_stairs")
                || id.contains("basalt") || id.contains("copper") || id.contains("quartz") || id.contains("prismarine")
                || id.equals("andesite") || id.equals("diorite") || id.equals("granite") || id.equals("tuff") || id.endsWith("_carpet")) {
            return Surfaces.ROAD;
        }
        return Surfaces.GROUND;
    }

    /** A fluid's surface height in its cell from its level (0 = source, 1-7 flowing, 8+ falling). */
    public static double fluidHeight(int level) {
        return level <= 0 || level >= 8 ? 1.0 : (8 - level) / 8.0;
    }
}
