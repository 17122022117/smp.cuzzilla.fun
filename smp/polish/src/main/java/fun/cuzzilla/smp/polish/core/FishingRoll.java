package fun.cuzzilla.smp.polish.core;

import java.util.random.RandomGenerator;

/**
 * Fishing like 1.15 (owner, batch 2): treasure without the open-water rule. Vanilla's fishing table weights by luck L
 * (Luck of the Sea level + Luck attribute): fish 85 - L, junk 10 - 2L, treasure 5 + 2L (each at least 0). Outside open
 * water vanilla only picks fish or junk; re-rolling "treasure?" with P = treasure / total restores the 1.15 odds while
 * keeping vanilla's own fish/junk choice for the rest.
 */
public final class FishingRoll {
    private FishingRoll() {}

    public static double treasureChance(double luck) {
        double fish = Math.max(0, 85 - luck), junk = Math.max(0, 10 - 2 * luck), treasure = Math.max(0, 5 + 2 * luck);
        double total = fish + junk + treasure;
        return total <= 0 ? 0 : treasure / total;
    }

    public static boolean treasure(RandomGenerator rnd, double luck) {
        return rnd.nextDouble() < treasureChance(luck);
    }
}
