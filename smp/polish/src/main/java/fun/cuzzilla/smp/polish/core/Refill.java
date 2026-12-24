package fun.cuzzilla.smp.polish.core;

import java.util.List;
import java.util.Map;

/**
 * Auto-refill (QoL batch 4 #8): which inventory slot refills an emptied hotbar/off-hand slot. Main inventory (9..35)
 * before the other hotbar slots; a tool takes the same item type with the most matching enchantments, then the most
 * durability left; anything else takes an identical item (same data), the smallest stack first (it empties the
 * inventory of odd remainders before full stacks).
 */
public final class Refill {
    /** One inventory slot's item. enchants: id -> level. sameAsTemplate: identical data (ItemStack#isSimilar). */
    public record Slot(int index, String type, int amount, Map<String, Integer> enchants, int durabilityLeft, boolean sameAsTemplate) {}

    private Refill() {}

    /** The best slot or -1. `empty` = the slot to refill (never a source). */
    public static int forTool(String type, Map<String, Integer> enchants, int empty, List<Slot> slots) {
        Slot best = null;
        int bestScore = Integer.MIN_VALUE;
        for (Slot s : slots) {
            if (s == null || s.index() == empty || !s.type().equals(type) || s.amount() <= 0) continue;
            int match = 0;
            for (var e : enchants.entrySet()) if (e.getValue().equals(s.enchants().get(e.getKey()))) match++;
            for (var e : s.enchants().keySet()) if (!enchants.containsKey(e)) match--;   // extra enchants count less than equal ones
            int score = match * 100_000 + Math.min(s.durabilityLeft(), 99_999);
            if (best == null || score > bestScore || (score == bestScore && order(s.index()) < order(best.index()))) {
                best = s; bestScore = score;
            }
        }
        return best == null ? -1 : best.index();
    }

    public static int forSame(int empty, List<Slot> slots) {
        Slot best = null;
        for (Slot s : slots) {
            if (s == null || s.index() == empty || !s.sameAsTemplate() || s.amount() <= 0) continue;
            if (best == null || s.amount() < best.amount()
                    || (s.amount() == best.amount() && order(s.index()) < order(best.index()))) best = s;
        }
        return best == null ? -1 : best.index();
    }

    /** Main inventory first (9..35), then hotbar (0..8), then anything else (off hand 40). */
    static int order(int index) {
        if (index >= 9 && index <= 35) return index - 9;
        if (index >= 0 && index <= 8) return 100 + index;
        return 200 + index;
    }
}
