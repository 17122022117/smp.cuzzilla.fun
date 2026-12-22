package fun.cuzzilla.smp.cars.physics;

/**
 * The few operations whose Java library or bytecode form a browser build (TeaVM to WebAssembly) computes differently,
 * written so both give the same bits. The car code never uses the originals (a source scan in the tests fails on
 * them; CARS-PLAN § Physics "Determinism"):
 * <ul>
 * <li>unary minus on a double or float: TeaVM emits {@code 0.0 - x}, which is +0.0 for x = +0.0 where Java gives
 * −0.0. {@link #neg} is {@code 0.0 - x} everywhere, so the JVM takes the browser's result;</li>
 * <li>{@code Math.round}: TeaVM rounds halves away from zero (−2.5 → −3) and gets 0.49999999999999994 wrong.
 * {@link #round} is Java's own definition, floor(x + 0.5) computed exactly;</li>
 * <li>{@code Double.isInfinite}: true for NaN in TeaVM. {@link #finite} and {@link #nan} are explicit comparisons;</li>
 * <li>{@code <, <=, >, >=} with a NaN operand: TeaVM folds javac's compare-and-branch into one wasm comparison, so a
 * NaN can take the other branch. No NaN may reach a comparison: non-finite state, input and specs are refused at the
 * door ({@link CarState#sane}, {@link CarInput#of}, {@link CarSpec} decode).</li>
 * </ul>
 * Everything else the step uses (+ − × ÷, sqrt, abs, min, max, floor, ceil, signum, casts, ==) was measured equal.
 */
public final class M {
    private M() {
    }

    /** −x as the browser computes it: 0.0 − x (+0.0 for x = +0.0 on both sides). */
    public static double neg(double x) {
        return 0.0 - x;
    }

    /** −x for a float, the same way. */
    public static float neg(float x) {
        return 0.0f - x;
    }

    /** −x for an int (exact on both sides; here so one name covers every negation the scan allows). */
    public static int neg(int x) {
        return 0 - x;
    }

    /** −x for a long. */
    public static long neg(long x) {
        return 0L - x;
    }

    /**
     * Java's Math.round(double), bit for bit on both sides: the nearest long, halves up (−2.5 → −2, 0.49999999999999994
     * → 0), NaN → 0, beyond the long range saturated. x − floor(x) is exact for every finite double (below 2^52 the
     * two share an exponent range; from 2^52 up x is whole and the difference is 0), so no rounding happens in the
     * comparison.
     */
    public static long round(double x) {
        if (x != x) return 0;
        if (x >= 9.223372036854775807E18) return Long.MAX_VALUE;
        if (x <= -9.223372036854775808E18) return Long.MIN_VALUE;
        double f = Math.floor(x);
        long r = (long) f;
        return x - f >= 0.5 ? r + 1 : r;
    }

    /** Java's Math.round(float) (an int, halves up), the same way. */
    public static int round(float x) {
        if (x != x) return 0;
        if (x >= 2.14748365E9f) return Integer.MAX_VALUE;
        if (x <= -2.14748365E9f) return Integer.MIN_VALUE;
        float f = (float) Math.floor(x);
        int r = (int) f;
        return x - f >= 0.5f ? r + 1 : r;
    }

    /** NaN (written as x != x: the library's isNaN is equal too, but this needs no library). */
    public static boolean nan(double x) {
        return x != x;
    }

    /** Neither NaN nor ±infinity (only == and !=, which agree with NaN on both sides). */
    public static boolean finite(double x) {
        return x == x && x != Double.POSITIVE_INFINITY && x != Double.NEGATIVE_INFINITY;
    }

    /** ±infinity, false for NaN (as Java's isInfinite, unlike the browser's). */
    public static boolean infinite(double x) {
        return x == Double.POSITIVE_INFINITY || x == Double.NEGATIVE_INFINITY;
    }
}
