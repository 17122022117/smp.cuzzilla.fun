package fun.cuzzilla.smp.polish.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Armor stand poser (QoL batch 4 #19): the presets and the slider rules. A pose is six parts × three angles in degrees
 * (X/Y/Z, like vanilla's Pose tag): head, body, left arm, right arm, left leg, right leg.
 */
public final class Poses {
    public static final List<String> PARTS = List.of("head", "body", "left_arm", "right_arm", "left_leg", "right_leg");
    public static final int STEP = 5;

    private static final Map<String, double[][]> PRESETS = new LinkedHashMap<>();

    static {
        //             head          body        left arm         right arm        left leg        right leg
        put("stand",   0, 0, 0,      0, 0, 0,    -10, 0, -10,     -15, 0, 10,      -1, 0, -1,      1, 0, 1);
        put("wave",    0, 0, 0,      0, 0, 0,    -10, 0, -10,     -160, 0, 25,     -1, 0, -1,      1, 0, 1);
        put("walk",    0, 0, 0,      0, 0, 0,    25, 0, -5,       -25, 0, 5,       -25, 0, 0,      25, 0, 0);
        put("sit",     0, 0, 0,      0, 0, 0,    -30, 0, -10,     -30, 0, 10,      -90, -10, 0,    -90, 10, 0);
        put("salute",  0, 0, 0,      0, 0, 0,    -10, 0, -10,     -125, -45, 0,    -1, 0, -1,      1, 0, 1);
        put("zombie",  0, 0, 0,      0, 0, 0,    -90, 5, 0,       -90, -5, 0,      -1, 0, -1,      1, 0, 1);
        put("point",   0, -20, 0,    0, 0, 0,    -10, 0, -10,     -90, -20, 0,     -1, 0, -1,      1, 0, 1);
    }

    private static void put(String name, double... v) {
        double[][] p = new double[6][3];
        for (int i = 0; i < 18; i++) p[i / 3][i % 3] = v[i];
        PRESETS.put(name, p);
    }

    private Poses() {}

    public static List<String> presets() { return List.copyOf(PRESETS.keySet()); }

    /** A copy of the preset's angles, or null for an unknown name. */
    public static double[][] preset(String name) {
        double[][] p = PRESETS.get(name);
        if (p == null) return null;
        double[][] c = new double[6][];
        for (int i = 0; i < 6; i++) c[i] = p[i].clone();
        return c;
    }

    /** A slider value from the client: snapped to 5°, kept within -180..180; NaN/missing = the fallback. */
    public static double snap(Float v, double fallback) {
        if (v == null || v.isNaN() || v.isInfinite()) return fallback;
        double s = Math.round(v / STEP) * STEP;
        return Math.max(-180, Math.min(180, s));
    }

    /** Degrees in -180..180 (what vanilla stores can be anything; the slider shows this range). */
    public static double wrap(double deg) {
        double d = deg % 360;
        if (d > 180) d -= 360;
        if (d < -180) d += 360;
        return d;
    }
}
