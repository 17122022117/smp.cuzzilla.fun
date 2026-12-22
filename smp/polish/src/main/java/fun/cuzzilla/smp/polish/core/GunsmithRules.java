package fun.cuzzilla.smp.polish.core;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The Gunsmith's Bench recipes (docs/GUNS-PLAN.md § survival), pure so the progression can be pinned in tests: a gun
 * costs its tier's parts plus its class's extras (or its own explicit cost), parts cost materials and sometimes other
 * parts. Keys are part ids, material names or #item-tags; the server counts and takes them.
 */
public final class GunsmithRules {
    private GunsmithRules() {
    }

    /** What one gun costs: its explicit cost if it has one, else tier base + class extras (summed per key). */
    public static Map<String, Integer> cost(String tier, String cls, Map<String, Map<String, Integer>> tiers,
                                            Map<String, Map<String, Integer>> classes, Map<String, Integer> explicit) {
        if (explicit != null && !explicit.isEmpty()) return new LinkedHashMap<>(explicit);
        Map<String, Integer> base = tiers.get(tier);
        if (base == null) return null;                                    // no recipe (deathmatch-only guns)
        Map<String, Integer> out = new LinkedHashMap<>(base);
        classes.getOrDefault(cls, Map.of()).forEach((k, v) -> out.merge(k, v, Integer::sum));
        return out;
    }

    /** The same cost in raw materials (parts opened up, recursively). A part that needs itself is an error. */
    public static Map<String, Integer> raw(Map<String, Integer> cost, Map<String, Map<String, Integer>> parts) {
        Map<String, Integer> out = new LinkedHashMap<>();
        cost.forEach((k, n) -> expand(k, n, parts, out, 0));
        return out;
    }

    private static void expand(String key, int n, Map<String, Map<String, Integer>> parts, Map<String, Integer> out, int depth) {
        if (depth > 8) throw new IllegalArgumentException("part recipe loop at " + key);
        Map<String, Integer> p = parts.get(key);
        if (p == null) {
            out.merge(key, n, Integer::sum);
            return;
        }
        p.forEach((k, m) -> expand(k, m * n, parts, out, depth + 1));
    }

    /** Per key, how many more are needed (only keys that fall short). */
    public static Map<String, Integer> missing(Map<String, Integer> cost, Map<String, Integer> have) {
        Map<String, Integer> out = new LinkedHashMap<>();
        cost.forEach((k, n) -> {
            int h = have.getOrDefault(k, 0);
            if (h < n) out.put(k, n - h);
        });
        return out;
    }

    /** What taking something off gives back: this share of its cost, each material rounded down (never more than paid). */
    public static Map<String, Integer> refund(Map<String, Integer> cost, double share) {
        Map<String, Integer> out = new LinkedHashMap<>();
        cost.forEach((k, n) -> {
            int back = (int) Math.floor(n * Math.max(0, Math.min(1, share)) + 1e-9);
            if (back > 0) out.put(k, back);
        });
        return out;
    }

    /**
     * "click to make": a left or right click, with or without Shift (ClickType names). Not the third click the client
     * adds to every double-click (DOUBLE_CLICK: one double-click made three), and not a key pressed while the mouse
     * happens to be over an entry (Q, Ctrl+Q, a hotbar number, F: each spent the materials, a tier-3 gun's netherite
     * included).
     */
    public static boolean makes(String clickType) {
        return switch (clickType) {
            case "LEFT", "RIGHT", "SHIFT_LEFT", "SHIFT_RIGHT" -> true;
            default -> false;
        };
    }

    /** "iron_ingot" -> "Iron Ingot", "#planks" -> "Any Planks" (menu lore when no nicer name is known). */
    public static String label(String key) {
        boolean tag = key.startsWith("#");
        String k = tag ? key.substring(1) : key;
        int colon = k.indexOf(':');
        if (colon >= 0) k = k.substring(colon + 1);
        StringBuilder b = new StringBuilder(tag ? "Any " : "");
        for (String w : k.split("_")) {
            if (w.isEmpty()) continue;
            if (b.length() > 0 && b.charAt(b.length() - 1) != ' ') b.append(' ');
            b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return b.toString();
    }
}
