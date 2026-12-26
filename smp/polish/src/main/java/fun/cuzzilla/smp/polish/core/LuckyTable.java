package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.random.RandomGenerator;

/**
 * The lucky block's table and rules (docs/LUCKY-PLAN.md; owner 2026-12-21). Pure: the plugin feeds weights from
 * config.yml {@code lucky-blocks.table} and does the world part. Weights are percents and must add up to 100; an
 * outcome that can't happen right now (guns off on this server) is left out and the rest share its chance.
 */
public final class LuckyTable {
    /** Good = loot, odd = funny, bad = a trap, jackpot = rare and brilliant. Odd + jackpot are announced. */
    public enum Kind { GOOD, ODD, BAD, JACKPOT }

    /** Every outcome the plugin knows, in table order. */
    public static final Map<String, Kind> OUTCOMES;
    static {
        Map<String, Kind> m = new LinkedHashMap<>();
        for (String g : List.of("metals", "food", "diamonds", "books", "pearls", "discs", "tool", "guns", "cars", "gadget")) m.put(g, Kind.GOOD);
        for (String o : List.of("sheep", "confetti", "dead-bush")) m.put(o, Kind.ODD);
        for (String b : List.of("coal", "zombies", "blind", "launch", "creeper", "lava", "cage", "pit", "tnt")) m.put(b, Kind.BAD);
        for (String j : List.of("netherite", "totem", "loader")) m.put(j, Kind.JACKPOT);
        OUTCOMES = java.util.Collections.unmodifiableMap(m);
    }

    /**
     * Rarity tiers, shown like CS2 cases (owner 2026-12-21: "addictive but not necessarily worth it"): grey, blue,
     * purple, pink, gold; a trap is red. Ordered worst to best (the tally's "best pull" compares them).
     */
    public enum Tier { TRAP, COMMON, UNCOMMON, RARE, EPIC, JACKPOT }

    public static final Map<String, Tier> TIERS;
    static {
        Map<String, Tier> t = new LinkedHashMap<>();
        for (String c : List.of("metals", "food", "gadget", "sheep", "confetti", "dead-bush")) t.put(c, Tier.COMMON);
        for (String u : List.of("pearls", "discs", "guns", "cars")) t.put(u, Tier.UNCOMMON);
        for (String r : List.of("books", "diamonds")) t.put(r, Tier.RARE);
        t.put("tool", Tier.EPIC);
        for (String j : List.of("netherite", "totem", "loader")) t.put(j, Tier.JACKPOT);
        for (String b : List.of("coal", "zombies", "blind", "launch", "creeper", "lava", "cage", "pit", "tnt")) t.put(b, Tier.TRAP);
        TIERS = java.util.Collections.unmodifiableMap(t);
    }

    private LuckyTable() {
    }

    public static Tier tier(String id) {
        return TIERS.get(id);
    }

    /** The chance of each tier in percent (what /smppolish lucky shows: the honest odds). */
    public static Map<Tier, Integer> tierChances(Map<String, Integer> weights) {
        Map<Tier, Integer> out = new LinkedHashMap<>();
        for (Tier t : Tier.values()) out.put(t, 0);
        weights.forEach((id, w) -> { Tier t = TIERS.get(id); if (t != null) out.merge(t, w, Integer::sum); });
        return out;
    }

    /** Better than {@code best} (null = nothing yet)? Equal tiers keep the first pull. */
    public static boolean better(String id, String best) {
        if (best == null || TIERS.get(best) == null) return TIERS.containsKey(id);
        Tier a = TIERS.get(id);
        return a != null && a.ordinal() > TIERS.get(best).ordinal();
    }

    /**
     * The colours the opening flickers through before it settles on {@code result}: a spin over the reward tiers that
     * slows down, and, where there is a better tier to miss, one last flash of the tier just above (the near miss)
     * before the real one. Only the show: the result was rolled before the spin started.
     */
    public static List<Tier> spin(Tier result, int steps, RandomGenerator rnd) {
        List<Tier> out = new ArrayList<>();
        Tier[] rewards = {Tier.COMMON, Tier.UNCOMMON, Tier.RARE, Tier.EPIC};
        Tier prev = null;
        for (int i = 0; i < Math.max(0, steps - 2); i++) {
            Tier t;
            do { t = rewards[rnd.nextInt(rewards.length)]; } while (t == prev);
            out.add(t);
            prev = t;
        }
        boolean nearMiss = result != Tier.JACKPOT && result != Tier.EPIC;
        out.add(nearMiss ? (result == Tier.TRAP ? Tier.RARE : Tier.values()[result.ordinal() + 1]) : Tier.EPIC);
        out.add(result);
        return out;
    }

    public static Kind kind(String id) {
        return OUTCOMES.get(id);
    }

    /** Odd and jackpot results go to chat and Discord (owner 2026-12-21); the rest stay with the player. */
    public static boolean announced(String id) {
        Kind k = OUTCOMES.get(id);
        return k == Kind.ODD || k == Kind.JACKPOT;
    }

    /** What is wrong with a table: unknown ids, negative weights, a total other than 100. Empty = fine. */
    public static List<String> problems(Map<String, Integer> weights) {
        List<String> out = new ArrayList<>();
        int sum = 0;
        for (Map.Entry<String, Integer> e : weights.entrySet()) {
            if (!OUTCOMES.containsKey(e.getKey())) out.add("unknown outcome " + e.getKey());
            if (e.getValue() < 0) out.add("negative weight for " + e.getKey());
            sum += e.getValue();
        }
        if (sum != 100) out.add("weights add up to " + sum + ", not 100");
        return out;
    }

    /** Picks an outcome by weight, skipping {@code unavailable}; null when nothing is left. */
    public static String roll(RandomGenerator rnd, Map<String, Integer> weights, Set<String> unavailable) {
        int total = 0;
        for (Map.Entry<String, Integer> e : weights.entrySet())
            if (e.getValue() > 0 && !unavailable.contains(e.getKey()) && OUTCOMES.containsKey(e.getKey())) total += e.getValue();
        if (total <= 0) return null;
        int r = rnd.nextInt(total);
        for (Map.Entry<String, Integer> e : weights.entrySet()) {
            if (e.getValue() <= 0 || unavailable.contains(e.getKey()) || !OUTCOMES.containsKey(e.getKey())) continue;
            r -= e.getValue();
            if (r < 0) return e.getKey();
        }
        throw new IllegalStateException("unreachable");
    }

    /** A count between min and max, both included (a reversed pair is read the right way round). */
    public static int amount(RandomGenerator rnd, int min, int max) {
        int lo = Math.min(min, max), hi = Math.max(min, max);
        return lo + rnd.nextInt(hi - lo + 1);
    }

    /** Milliseconds this player still waits before the next opening (0 = go). */
    public static long waitMillis(Long lastOpened, long now, long cooldownMillis) {
        if (lastOpened == null) return 0;
        return Math.max(0, lastOpened + cooldownMillis - now);
    }

    /** Average value of one opening, given each outcome's value (missing = 0). */
    public static double expectedValue(Map<String, Integer> weights, Map<String, Double> value) {
        int total = weights.values().stream().mapToInt(Integer::intValue).sum();
        double ev = 0;
        for (Map.Entry<String, Integer> e : weights.entrySet()) ev += e.getValue() * value.getOrDefault(e.getKey(), 0.0);
        return total == 0 ? 0 : ev / total;
    }

    // ------------------------------------------------------------------ trap shapes (block offsets from the player's feet)

    /** One block offset. */
    public record Cell(int dx, int dy, int dz) {}

    /**
     * The lava ring: every cell two blocks out (a 5x5 square's edge) at foot level, but the one straight ahead of where
     * the player faces stays open, so there is always one way out.
     */
    public static List<Cell> lavaRing(int faceDx, int faceDz) {
        int gx = Integer.signum(faceDx) * 2, gz = Integer.signum(faceDz) * 2;
        if (gx != 0 && gz != 0) gz = 0;                                  // a diagonal facing: the gap goes on the x side
        if (gx == 0 && gz == 0) gz = 2;
        List<Cell> out = new ArrayList<>();
        for (int dx = -2; dx <= 2; dx++)
            for (int dz = -2; dz <= 2; dz++)
                if (Math.max(Math.abs(dx), Math.abs(dz)) == 2 && !(dx == gx && dz == gz)) out.add(new Cell(dx, 0, dz));
        return out;
    }

    /** The cage: iron bars on the eight cells around the player for two blocks up, and a roof of nine above their head. */
    public static List<Cell> cage() {
        List<Cell> out = new ArrayList<>();
        for (int dy = 0; dy <= 1; dy++)
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++)
                    if (dx != 0 || dz != 0) out.add(new Cell(dx, dy, dz));
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) out.add(new Cell(dx, 2, dz));
        return out;
    }

    /** The pit: a 3x3 shaft {@code depth} deep under the player; the bottom layer is water so the fall doesn't kill. */
    public static List<Cell> pitShaft(int depth) {
        List<Cell> out = new ArrayList<>();
        for (int dy = -1; dy > -depth; dy--)
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++) out.add(new Cell(dx, dy, dz));
        return out;
    }

    public static List<Cell> pitWater(int depth) {
        List<Cell> out = new ArrayList<>();
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) out.add(new Cell(dx, -depth, dz));
        return out;
    }

    // ------------------------------------------------------------------ the launch

    /**
     * The upward speed (blocks per tick) that carries a player {@code height} blocks up, by the game's own player motion:
     * each tick the speed loses 0.08 (gravity), then 2 % (drag). Found by bisection over that simulation.
     */
    public static double launchSpeed(double height) {
        double lo = 0, hi = 10;
        for (int i = 0; i < 60; i++) {
            double mid = (lo + hi) / 2;
            if (peak(mid) < height) lo = mid; else hi = mid;
        }
        return (lo + hi) / 2;
    }

    /** How high a player thrown up at {@code speed} gets. */
    public static double peak(double speed) {
        double y = 0, v = speed;
        for (int t = 0; t < 400 && v > 0; t++) {
            y += v;
            v = (v - 0.08) * 0.98;
        }
        return y;
    }

    /** Sum of a collection of weights (for messages and the admin view). */
    public static int total(Collection<Integer> weights) {
        return weights.stream().mapToInt(Integer::intValue).sum();
    }
}
