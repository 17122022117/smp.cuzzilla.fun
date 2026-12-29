package fun.cuzzilla.smp.cars.physics;

/**
 * Which car shapes a test run drives: the real ones, or the built-in stand-ins where the private file is missing (GitHub).
 * A few limits are tuned to the real cars; with the stand-ins such a test checks its general rule instead and says so in the log.
 */
public final class CarShapes {
    /** The real cars' shapes are loaded. */
    public static final boolean REAL = RealCarsTest.find() != null;

    private CarShapes() {}

    /** Says in the log which tuned number this run couldn't judge; silent with the real cars, where it is judged. */
    public static void notJudged(String what) {
        if (!REAL) System.out.println("  NOT JUDGED, built-in car shapes (tuned to the real cars): " + what);
    }
}
