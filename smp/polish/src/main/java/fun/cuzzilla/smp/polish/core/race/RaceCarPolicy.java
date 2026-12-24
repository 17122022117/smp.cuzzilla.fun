package fun.cuzzilla.smp.polish.core.race;

/**
 * Who gets into a race car (docs/RACING-PLAN.md § Race cars): one driver per car, no passengers, nobody else's car.
 * Pure: Racing asks it on every click on a car.
 */
public final class RaceCarPolicy {
    /** What a click on a car does. */
    public enum Click { NOTHING, ENTER_DRIVER, NOT_YOURS }

    private RaceCarPolicy() {
    }

    /**
     * @param raceCar  the car is one of this server's race cars (there are no others here)
     * @param yours    it was spawned for the one clicking
     * @param seated   the one clicking already sits in it
     */
    public static Click click(boolean raceCar, boolean yours, boolean seated) {
        if (!raceCar || seated) return Click.NOTHING;
        return yours ? Click.ENTER_DRIVER : Click.NOT_YOURS;
    }

    /** A seat taken in a race car that isn't its driver's seat by its driver: put them straight back out. */
    public static boolean allowedSeat(boolean yours, int seat) {
        return yours && seat == 0;
    }
}
