package fun.cuzzilla.smp.polish.core.race;

/**
 * Whether a driver's screen is cleared for the road (owner 2026-12-27: the sidebar and the minimap covered half of the
 * windscreen's right side): both go the moment the car moves and come back once it has stood for {@link #STAND} seconds,
 * so a spin, a wall or a slow hairpin doesn't make them flicker. The boss bar has what a driver needs meanwhile.
 */
public final class DriveHud {
    /** Blocks a second: faster is driving. */
    public static final double MOVING = 1.5;
    /** This long (seconds) standing still, and they are back. */
    public static final double STAND = 1.75;

    private boolean clear;
    private double stillSince = Double.NaN;

    /** {@code driving}: at the wheel of a car that is free to go (not on the grid, not finished). → hide both? */
    public boolean update(boolean driving, double speed, double now) {
        if (!driving) {
            clear = false;
            stillSince = Double.NaN;
        } else if (speed > MOVING) {
            clear = true;
            stillSince = Double.NaN;
        } else if (clear) {
            if (Double.isNaN(stillSince)) stillSince = now;
            if (now - stillSince >= STAND) clear = false;
        }
        return clear;
    }

    public boolean clear() {
        return clear;
    }
}
