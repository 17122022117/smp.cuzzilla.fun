package fun.cuzzilla.smp.cars.check;

import fun.cuzzilla.smp.cars.net.CarClient;
import fun.cuzzilla.smp.cars.net.CarView;
import fun.cuzzilla.smp.cars.physics.GridWorld;

/**
 * What the browser's class library answers, by value (docs/CARS-PLAN.md § Physics "Determinism"). {@link CarCheck#ops} only says
 * whether the bits are the same, and for the picture's functions they needn't be: Math.IEEEremainder was "different, allowed" while it
 * answered 6.2 for −0.08 and threw other people's cars off the road. Here every library function the cars and our client layer use is
 * asked about awkward numbers, and a recorded race is played through the driver's side of the netcode; client/test/test_car_determinism.py
 * compares both with the JVM's answers. LibCheckTest demands that every function in use is in {@link #ONE} or {@link #TWO}.
 */
public final class LibCheck {
    private LibCheck() {
    }

    private static final double[] NUMBERS = {0.0, -0.0, 0.25, -0.25, 0.5, -0.5, 0.49999999999999994, 1, -1, 1.5, -1.5, 2.5, -2.5, 3.7, -3.7, Math.PI, -Math.PI,
            Math.PI / 2, -Math.PI / 2, 3.2, -3.2, 6.2, -6.2, 2 * Math.PI, -2 * Math.PI, 9.5, -9.5, 45, 179.9, -179.9, 180.5, 359.5, -720.25, 1e6 + 0.5,
            2147483647.0, 2147483648.0, -2147483648.0, -2147483649.0, 4e9, 9.3e18, -9.3e18, 1e20, 1e300, -1e300, 5e-324, 1e-9,
            Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN};
    /** Second numbers, for the functions of two. */
    private static final double[] SECONDS = {0.0, -0.0, 1, -1, 2.5, -2.5, 7, -16, Math.PI, 2 * Math.PI, 360, 1e300, Double.POSITIVE_INFINITY, Double.NaN};

    /** The functions asked, as written in the sources ("Math.": StrictMath too). */
    public static final String[] ONE = {"Math.abs", "Math.acos", "Math.asin", "Math.atan", "Math.ceil", "Math.cos", "Math.exp", "Math.floor", "Math.rint",
            "Math.round", "Math.round float", "Math.signum", "Math.sin", "Math.sqrt", "Math.tan", "Math.tanh", "Math.toDegrees", "Math.toRadians",
            "Double.isFinite", "Double.isInfinite", "Double.isNaN", "Double.doubleToLongBits", "Double.doubleToRawLongBits", "Double.longBitsToDouble",
            "Double.parseDouble", "Double.toString", "Double.valueOf", "Float.isFinite", "Float.isNaN", "Float.floatToIntBits", "Float.floatToRawIntBits",
            "Float.intBitsToFloat", "Float.parseFloat", "Integer.numberOfLeadingZeros", "Integer.signum", "Integer.toHexString", "Integer.toString",
            "Integer.parseInt", "Integer.valueOf", "Long.toHexString", "Long.toString", "Long.parseLong", "(int)", "(long)", "(int) float", "(float)", "(byte)"};
    public static final String[] TWO = {"Math.atan2", "Math.hypot", "Math.pow", "Math.min", "Math.max", "Math.copySign", "Math.floorDiv", "Math.floorMod",
            "Double.compare", "Float.compare", "Integer.compare", "%", "%  float", "less"};

    private static final StringBuilder OUT = new StringBuilder();

    private static void row(String name, double a, double b, String answer) {
        OUT.append(name).append('|').append(CarCheck.hex(Double.doubleToRawLongBits(a))).append('|').append(CarCheck.hex(Double.doubleToRawLongBits(b)))
                .append('|').append(answer).append(';');
    }

    /** "D" + the bits of a number (compared by value), or "L" + a whole number, or "T" + words (compared exactly). */
    private static String d(double v) {
        return "D" + CarCheck.hex(Double.doubleToLongBits(v));
    }

    private static String l(long v) {
        return "L" + CarCheck.hex(v);
    }

    private static String l(boolean v) {
        return v ? "L1" : "L0";
    }

    /**
     * "name|a|b|answer;" for every number, of function {@code k} ({@link #ONE}, then {@link #TWO}); empty past the last. One at a time: what
     * the browser cannot do at all (a trap, no exception) ends the frame without an answer, and then it is known which one it was.
     */
    public static String table(int k) {
        OUT.setLength(0);
        if (k < ONE.length) {
            for (double a : NUMBERS) {
                row(ONE[k], a, 0, ask(ONE[k], a, 0, false));
            }
        } else if (k < ONE.length + TWO.length) {
            String n = TWO[k - ONE.length];
            for (double a : NUMBERS) {
                for (double b : SECONDS) {
                    if ((int) a == Integer.MIN_VALUE && (int) b == -1 && n.startsWith("Math.floor")) {
                        continue;                        // (see divide)
                    }
                    row(n, a, b, ask(n, a, b, true));
                }
            }
        }
        String s = OUT.toString();
        OUT.setLength(0);
        return s;
    }

    /** a / b in whole numbers. The lowest int by -1 is itself in Java and a trap in WebAssembly: the frame ends there, nothing catches it. */
    public static String divide(int a, int b) {
        return Integer.toString(a / b);
    }

    /** (An answer may be an exception: Double.parseDouble("Infinity") is one in the browser.) */
    private static String ask(String n, double a, double b, boolean two) {
        try {
            return two ? two(n, a, b) : one(n, a);
        } catch (RuntimeException e) {
            return "Xthrows";
        }
    }

    private static String one(String n, double a) {
        int i = (int) Double.doubleToRawLongBits(a * 1.1) ^ (int) (Double.doubleToRawLongBits(a) >>> 32);
        long bits = Double.doubleToRawLongBits(a);
        return switch (n) {
            case "Math.abs" -> d(Math.abs(a));
            case "Math.acos" -> d(Math.acos(a));
            case "Math.asin" -> d(Math.asin(a));
            case "Math.atan" -> d(Math.atan(a));
            case "Math.ceil" -> d(Math.ceil(a));
            case "Math.cos" -> d(Math.cos(a));
            case "Math.exp" -> d(Math.exp(a));
            case "Math.floor" -> d(Math.floor(a));
            case "Math.rint" -> d(Math.rint(a));
            case "Math.round" -> l(Math.round(a));
            case "Math.round float" -> l(Math.round((float) a));
            case "Math.signum" -> d(Math.signum(a));
            case "Math.sin" -> d(Math.sin(a));
            case "Math.sqrt" -> d(Math.sqrt(a));
            case "Math.tan" -> d(Math.tan(a));
            case "Math.tanh" -> d(Math.tanh(a));
            case "Math.toDegrees" -> d(Math.toDegrees(a));
            case "Math.toRadians" -> d(Math.toRadians(a));
            case "Double.isFinite" -> l(Double.isFinite(a));
            case "Double.isInfinite" -> l(Double.isInfinite(a));
            case "Double.isNaN" -> l(Double.isNaN(a));
            case "Double.doubleToLongBits" -> l(Double.doubleToLongBits(a));
            case "Double.doubleToRawLongBits" -> a != a ? l(0) : l(Double.doubleToRawLongBits(a));       // (which NaN is nobody's promise)
            case "Double.longBitsToDouble" -> d(Double.longBitsToDouble(bits ^ 1L << 51));
            case "Double.toString", "Double.parseDouble" -> d(Double.parseDouble(Double.toString(a)));
            case "Double.valueOf" -> d(Double.valueOf(Double.toString(a)));
            case "Float.isFinite" -> l(Float.isFinite((float) a));
            case "Float.isNaN" -> l(Float.isNaN((float) a));
            case "Float.floatToIntBits" -> l(Float.floatToIntBits((float) a));
            case "Float.floatToRawIntBits" -> a != a ? l(0) : l(Float.floatToRawIntBits((float) a));
            case "Float.intBitsToFloat" -> d(Float.intBitsToFloat(i));
            case "Float.parseFloat" -> d(Float.parseFloat(Float.toString((float) a)));
            case "Integer.numberOfLeadingZeros" -> l(Integer.numberOfLeadingZeros(i));
            case "Integer.signum" -> l(Integer.signum(i));
            case "Integer.toHexString" -> "T" + Integer.toHexString(i);
            case "Integer.toString" -> "T" + Integer.toString(i);
            case "Integer.parseInt" -> l(Integer.parseInt(Integer.toString(i)));
            case "Integer.valueOf" -> l(Integer.valueOf(Integer.toString(i)));
            case "Long.toHexString" -> "T" + Long.toHexString(bits);
            case "Long.toString" -> "T" + Long.toString(bits);
            case "Long.parseLong" -> l(Long.parseLong(Long.toString(bits)));
            case "(int)" -> l((int) a);
            case "(long)" -> l((long) a);
            case "(int) float" -> l((int) (float) a);
            case "(float)" -> d((float) a);
            case "(byte)" -> l((byte) (int) a);
            default -> "?";
        };
    }

    private static String two(String n, double a, double b) {
        int i = (int) a, j = (int) b;
        return switch (n) {
            case "Math.atan2" -> d(Math.atan2(a, b));
            case "Math.hypot" -> d(Math.hypot(a, b));
            case "Math.pow" -> d(Math.pow(a, b));
            case "Math.min" -> d(Math.min(a, b));
            case "Math.max" -> d(Math.max(a, b));
            case "Math.copySign" -> d(Math.copySign(a, b));
            case "Math.floorDiv" -> l(j == 0 ? 0 : Math.floorDiv(i, j));
            case "Math.floorMod" -> l(j == 0 ? 0 : Math.floorMod(i, j) * 31L + Math.floorMod((long) a, (long) j));
            case "Double.compare" -> l(Double.compare(a, b));
            case "Float.compare" -> l(Float.compare((float) a, (float) b));
            case "Integer.compare" -> l(Integer.compare(i, j));
            case "%" -> d(a % b);
            case "%  float" -> d((float) a % (float) b);
            case "less" -> l((a < b ? 1 : 0) + (a <= b ? 2 : 0) + (a > b ? 4 : 0) + (a >= b ? 8 : 0));
            default -> "?";
        };
    }

    /**
     * A recorded race through the driver's side of the netcode: {@code tape} holds every message this driver got and every frame it drew
     * with its keys, in order (LibCheckTest writes it), on a flat road. Answer: for every frame and every car, "car px py pz qx qy qz qw"
     * as raw bits, frames parted by ";".
     */
    public static String race(byte[] tape) {
        CarClient c = new CarClient(new GridWorld());
        StringBuilder sb = new StringBuilder();
        int at = 0;
        boolean driven = false;
        while (at < tape.length) {
            int kind = tape[at++];
            long bits = 0;
            for (int i = 0; i < 8; i++) {
                bits = bits << 8 | tape[at++] & 0xff;
            }
            double now = Double.longBitsToDouble(bits);
            int n = (tape[at] & 0xff) << 24 | (tape[at + 1] & 0xff) << 16 | (tape[at + 2] & 0xff) << 8 | tape[at + 3] & 0xff;
            at += 4;
            if (kind == 2) {                                 // where the other car truly was: the test's, not the client's
                at += n;
                continue;
            }
            driven |= kind == 1;
            if (!driven) {                                   // a page draws before anybody sits down: our car's steps count from there
                c.frame(Math.floor(now * 60) / 60, 0);
            }
            if (kind == 0) {
                byte[] m = new byte[n];
                System.arraycopy(tape, at, m, 0, n);
                at += n;
                c.receive(m, now);
                continue;
            }
            c.frame(now, n);
            for (CarClient.Known k : c.cars()) {
                CarView v = c.view(k.id);
                sb.append(k.id);
                for (double x : new double[] {v.px, v.py, v.pz, v.qx, v.qy, v.qz, v.qw}) {
                    sb.append(' ').append(CarCheck.hex(Double.doubleToRawLongBits(x)));
                }
                sb.append(' ');
            }
            sb.append(';');
        }
        return sb.toString();
    }
}
