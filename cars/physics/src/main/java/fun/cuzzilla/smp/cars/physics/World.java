package fun.cuzzilla.smp.cars.physics;

/**
 * What the simulation asks about the block world. The caller adapts its own world to it: the server reads Paper's
 * block states, the client reads its chunk cache. Both must answer with the same numbers (the same Mojang collision
 * shapes), or the two simulations part ways and the server corrects the driver.
 *
 * <p>Cells are block positions. A cell's collision boxes are in cell-local coordinates: x and z in 0..1, y in 0..1.5
 * (fences and walls reach 1.5 high into the cell above, as in Minecraft). {@link Terrain} does the geometry (rays,
 * box overlap) on top of this.
 */
public interface World {
    /** Returned by {@link #shape} for a cell that isn't loaded: the simulation treats it as a solid wall. */
    int UNKNOWN = -1;
    /** Most boxes one cell may return (Mojang's shapes have at most a handful; stairs 2, a full fence ≤ 5). */
    int MAX_BOXES = 16;

    int FLUID_NONE = 0, FLUID_WATER = 1, FLUID_LAVA = 2;

    /**
     * Writes the cell's collision boxes into out (6 doubles each: minX, minY, minZ, maxX, maxY, maxZ, cell-local) and
     * returns how many; 0 for air or a passable block, {@link #UNKNOWN} for an unloaded cell (never load a chunk for a
     * car).
     */
    int shape(int x, int y, int z, double[] out);

    /** The surface id (see {@link Surfaces}) of the cell's top: grip, rolling resistance, speed factor, tyre wear. */
    int surface(int x, int y, int z);

    /** The fluid in the cell: {@link #FLUID_NONE}, {@link #FLUID_WATER} or {@link #FLUID_LAVA}. */
    int fluid(int x, int y, int z);

    /** The fluid's surface height in the cell, 0..1 (a source block or falling fluid is 1; Minecraft level 7 ≈ 1/8). */
    double fluidHeight(int x, int y, int z);
}
