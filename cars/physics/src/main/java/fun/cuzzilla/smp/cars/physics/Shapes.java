package fun.cuzzilla.smp.cars.physics;

/**
 * Collision shapes of common blocks (cell-local boxes, Mojang's numbers), for tests and for adapters that map block
 * states to shapes. The real adapters (server, client) should take every shape from the game's own VoxelShapes; these
 * are the reference values the tests pin.
 */
public final class Shapes {
    private Shapes() {}

    public static final double[] EMPTY = {};
    public static final double[] FULL = {0, 0, 0, 1, 1, 1};
    public static final double[] BOTTOM_SLAB = {0, 0, 0, 1, 0.5, 1};
    public static final double[] TOP_SLAB = {0, 0.5, 0, 1, 1, 1};
    public static final double[] CARPET = {0, 0, 0, 1, 1 / 16.0, 1};
    /** A fence post alone (no connections): 4/16 wide, 1.5 high. */
    public static final double[] FENCE_POST = {0.375, 0, 0.375, 0.625, 1.5, 0.625};
    /** A cobblestone wall post: 8/16 wide, 1.5 high. */
    public static final double[] WALL_POST = {0.25, 0, 0.25, 0.75, 1.5, 0.75};
    /** A glass pane / iron bars running along x (2/16 thick). */
    public static final double[] PANE_X = {0, 0, 0.4375, 1, 1, 0.5625};
    /** A glass pane running along z. */
    public static final double[] PANE_Z = {0.4375, 0, 0, 0.5625, 1, 1};
    /** A fence running along x (post + both connections), 1.5 high. */
    public static final double[] FENCE_X = {0, 0, 0.375, 1, 1.5, 0.625};
    /** A closed trapdoor at the bottom (3/16). */
    public static final double[] TRAPDOOR_BOTTOM = {0, 0, 0, 1, 3 / 16.0, 1};

    /**
     * A bottom-half stair that climbs toward a direction: a bottom slab plus the upper half on the far side.
     * dir: 0 = climbs toward +z, 1 = toward -x... (Minecraft "facing" is the side of the high step: south = +z).
     */
    public static double[] stairs(int facing) {
        switch (facing) {
            case 0: return new double[]{0, 0, 0, 1, 0.5, 1, 0, 0.5, 0.5, 1, 1, 1};      // high side +z (south)
            case 1: return new double[]{0, 0, 0, 1, 0.5, 1, 0, 0.5, 0, 0.5, 1, 1};      // high side -x (west)
            case 2: return new double[]{0, 0, 0, 1, 0.5, 1, 0, 0.5, 0, 1, 1, 0.5};      // high side -z (north)
            default: return new double[]{0, 0, 0, 1, 0.5, 1, 0.5, 0.5, 0, 1, 1, 1};     // high side +x (east)
        }
    }

    public static final int SOUTH = 0, WEST = 1, NORTH = 2, EAST = 3;
}
