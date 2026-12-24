package fun.cuzzilla.smp.polish.core.race;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The car menu's 1-5 bars (docs/RACING-PLAN.md § Car-game review, Cars): speed, grip and acceleration of each race car
 * against the others, from the proving ground's measured numbers (proving.ref.json: trap speed, lateral g on the
 * skidpad, the time to the 100 line). The fastest car of the field gets 5, the slowest 1, the rest in between. Pure.
 */
public final class CarBars {
    /** Speed, grip, acceleration: 1..5 each. */
    public record Bars(int speed, int grip, int accel) {
    }

    private CarBars() {
    }

    /** {@code numbers}: car → its proving numbers (needs "trap", "lateralG", "t100"); cars missing one are left out. */
    public static Map<String, Bars> of(Map<String, Map<String, Double>> numbers) {
        Map<String, double[]> v = new LinkedHashMap<>();
        numbers.forEach((car, n) -> {
            Double trap = n.get("trap"), lat = n.get("lateralG"), t100 = n.get("t100");
            if (trap != null && lat != null && t100 != null && t100 > 0) v.put(car, new double[] {trap, lat, 1 / t100});
        });
        double[] lo = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE}, hi = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (double[] x : v.values())
            for (int i = 0; i < 3; i++) {
                lo[i] = Math.min(lo[i], x[i]);
                hi[i] = Math.max(hi[i], x[i]);
            }
        Map<String, Bars> out = new LinkedHashMap<>();
        v.forEach((car, x) -> out.put(car, new Bars(bar(x[0], lo[0], hi[0]), bar(x[1], lo[1], hi[1]), bar(x[2], lo[2], hi[2]))));
        return out;
    }

    static int bar(double x, double lo, double hi) {
        if (!(hi > lo)) return 3;
        return 1 + (int) Math.round(4 * (x - lo) / (hi - lo));
    }

    /** "■■■□□" */
    public static String text(int n) {
        return "■".repeat(Math.max(0, Math.min(5, n))) + "□".repeat(5 - Math.max(0, Math.min(5, n)));
    }
}
