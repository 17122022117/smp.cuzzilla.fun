package fun.cuzzilla.smp.cars.net;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assertions;

/**
 * The simulator tests' assertions. Normally JUnit's. With -Dcars.soft=1 (the seed sweep) a failed one is written down
 * and the test goes on, so that one run gives every row of every table and every bar that is missed, not the first.
 */
final class Check {
    static final boolean SOFT = Boolean.getBoolean("cars.soft") || "1".equals(System.getProperty("cars.soft"));
    static final List<String> FAILED = new ArrayList<>();

    private Check() {
    }

    private static void run(Runnable r) {
        if (!SOFT) {
            r.run();
            return;
        }
        try {
            r.run();
        } catch (AssertionError e) {
            String m = String.valueOf(e.getMessage()).replace('\n', ' ');
            FAILED.add(m);
            System.out.println("SOFTFAIL " + m);
        }
    }

    static void assertTrue(boolean ok, String what) {
        run(() -> Assertions.assertTrue(ok, what));
    }

    static void assertTrue(boolean ok) {
        run(() -> Assertions.assertTrue(ok, at()));
    }

    static void assertFalse(boolean no, String what) {
        run(() -> Assertions.assertFalse(no, what));
    }

    static void assertFalse(boolean no) {
        run(() -> Assertions.assertFalse(no, at()));
    }

    static void assertEquals(long want, long got, String what) {
        run(() -> Assertions.assertEquals(want, got, what));
    }

    static void assertEquals(long want, long got) {
        run(() -> Assertions.assertEquals(want, got, at()));
    }

    static void assertEquals(double want, double got, double within, String what) {
        run(() -> Assertions.assertEquals(want, got, within, what));
    }

    static void assertEquals(double want, double got, double within) {
        run(() -> Assertions.assertEquals(want, got, within, at()));
    }

    static void assertEquals(Object want, Object got, String what) {
        run(() -> Assertions.assertEquals(want, got, what));
    }

    static void assertEquals(Object want, Object got) {
        run(() -> Assertions.assertEquals(want, got, at()));
    }

    /** Where an assertion without a message stands (file:line of the test). */
    private static String at() {
        for (StackTraceElement e : new Throwable().getStackTrace()) {
            if (!e.getClassName().endsWith(".Check")) {
                return e.getFileName() + ":" + e.getLineNumber();
            }
        }
        return "?";
    }
}
