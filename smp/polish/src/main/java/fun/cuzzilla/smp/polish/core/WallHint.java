package fun.cuzzilla.smp.polish.core;

/**
 * When a driver reads "hold S to back out": the car has stood with its nose at a wall for {@link #STAND_MS} with the gas
 * held. After hard hits most cars never come off a wall on the gas alone, steering or not, and one second of reverse
 * frees most of them (race maps, 12-27: 11,599 of 17,263 hits stayed, reverse freed 87 %). One per driver and drive.
 * Not again within {@link #AGAIN_MS}, gone once the car moves; and a driver who backs out unasked knows it. Pure.
 */
public final class WallHint {
    public static final long STAND_MS = 1500, AGAIN_MS = 10_000, SHOWN_MS = 3000;
    /** Shorter than this at the wall is a bump, not standing there. */
    static final long BUMP_MS = 400;
    public static final double STILL = 0.5;

    public enum Do { NOTHING, SHOW, CLEAR, BACKED_OUT }

    private long since = -1, shownAt = Long.MIN_VALUE / 2;
    private boolean showing, stood, told;

    /**
     * One tick. {@code atWall}: a block right in front of the nose; {@code along}: speed along the car, backwards
     * negative; {@code quiet}: no hint now (they know it, or something else is on the action bar).
     */
    public Do step(long now, boolean atWall, double gas, double brake, double speed, double along, boolean quiet) {
        if (showing && now - shownAt >= SHOWN_MS) showing = false;      // it has faded by itself
        if (speed >= STILL) {
            since = -1;
            boolean alone = stood && !told && along < 0 && brake > 0;
            stood = told = false;
            if (showing) {
                showing = false;
                return Do.CLEAR;
            }
            return alone ? Do.BACKED_OUT : Do.NOTHING;
        }
        if (!atWall || gas <= 0.5) {
            since = -1;
            return Do.NOTHING;
        }
        if (since < 0) since = now;
        if (now - since >= BUMP_MS) stood = true;
        if (quiet || now - since < STAND_MS || now - shownAt < AGAIN_MS) return Do.NOTHING;
        shownAt = now;
        showing = told = true;
        return Do.SHOW;
    }
}
