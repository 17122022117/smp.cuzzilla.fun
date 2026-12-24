package fun.cuzzilla.smp.polish.core.race;

import java.util.HashMap;
import java.util.Map;

/**
 * Time gaps between cars in a race (docs/RACING-PLAN.md § Car-game review, HUD: sidebar gaps in seconds, gap ahead and
 * behind on the action bar). Every gate a car passes is a timing point (lap, gate); the gap from car A (ahead) to car B
 * is the time B crossed its latest point minus the time A crossed that same point. So a gap is always measured where
 * both cars really were, by the server's clock, and it changes only when the car behind passes a gate. Pure.
 */
public final class Gaps {
    /** driver → (lap * 1000 + gates passed) → time. */
    private final Map<String, Map<Integer, Double>> at = new HashMap<>();
    private final Map<String, Integer> last = new HashMap<>();

    private static int key(int lap, int passed) {
        return lap * 1000 + passed;
    }

    /** {@code driver} passed its {@code passed}-th gate of lap {@code lap} (1-based) at {@code time}. */
    public void passed(String driver, int lap, int passed, double time) {
        int k = key(lap, passed);
        at.computeIfAbsent(driver, d -> new HashMap<>()).putIfAbsent(k, time);
        last.merge(driver, k, Math::max);
    }

    /** Seconds from {@code ahead} to {@code behind} at {@code behind}'s latest point; NaN when they share none yet. */
    public double gap(String ahead, String behind) {
        Integer k = last.get(behind);
        if (k == null) return Double.NaN;
        Double ta = at.getOrDefault(ahead, Map.of()).get(k), tb = at.get(behind).get(k);
        return ta == null || tb == null ? Double.NaN : tb - ta;
    }

    /** Whole laps {@code behind} is down on {@code ahead} (by their latest points). */
    public int lapsDown(String ahead, String behind) {
        Integer a = last.get(ahead), b = last.get(behind);
        if (a == null || b == null) return 0;
        int la = a / 1000, lb = b / 1000;
        int down = la - lb;
        if (down > 0 && a % 1000 < b % 1000) down--;
        return Math.max(0, down);
    }

    public void forget(String driver) {
        at.remove(driver);
        last.remove(driver);
    }
}
