package fun.cuzzilla.smp.polish.core;

/**
 * Durability warning (owner 2026-12-10, mod-style pack): a tool or armour piece warns twice before it breaks, at about
 * 10 % of its uses left (at least 10) and at 3 left, so there is time to repair it (Mending, anvil).
 */
public final class DurabilityWarn {
    private DurabilityWarn() {}

    /** Uses-left levels that warn, high to low; an item too small for one of them skips it. */
    public static int[] thresholds(int max) {
        int high = Math.max(10, (int) Math.ceil(max * 0.10));
        if (max <= 3) return new int[0];
        if (high >= max || high <= 3) return new int[] {3};
        return new int[] {high, 3};
    }

    /**
     * The warning level this damage step crossed (uses left went from above it to at or below it), or -1. When one hit
     * crosses both, the lower (more urgent) one wins.
     */
    public static int crossed(int max, int damageBefore, int damageAfter) {
        if (max <= 0 || damageAfter <= damageBefore) return -1;
        int before = max - damageBefore, after = max - damageAfter;
        int hit = -1;
        for (int t : thresholds(max)) if (before > t && after <= t) hit = t;
        return hit;
    }
}
