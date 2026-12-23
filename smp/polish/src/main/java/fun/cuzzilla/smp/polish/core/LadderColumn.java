package fun.cuzzilla.smp.polish.core;

/**
 * Placing ladders downward (QoL batch 4 #21): from a clicked ladder, go down the column of ladders with the same facing;
 * the first spot below that isn't one is where the new ladder goes, if it is free and has a wall to hang on.
 */
public final class LadderColumn {
    public static final int MAX_DOWN = 64;

    public enum Spot { LADDER, FREE, BLOCKED }

    @FunctionalInterface
    public interface At { Spot at(int y); }

    @FunctionalInterface
    public interface Wall { boolean sturdy(int y); }

    private LadderColumn() {}

    /** The y where the new ladder goes, or null (blocked, no wall, under the world, or more than MAX_DOWN). */
    public static Integer target(int clickedY, int minY, At spot, Wall wall) {
        for (int y = clickedY - 1; y >= minY && clickedY - y <= MAX_DOWN; y--) {
            Spot s = spot.at(y);
            if (s == Spot.LADDER) continue;
            if (s == Spot.BLOCKED || !wall.sturdy(y)) return null;
            return y;
        }
        return null;
    }
}
