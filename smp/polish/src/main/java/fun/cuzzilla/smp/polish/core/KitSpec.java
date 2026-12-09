package fun.cuzzilla.smp.polish.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * KitPvP kit lines from config.yml (docs/KITPVP-PLAN.md), parsed without Bukkit so they can be checked in tests:
 * <ul>
 *   <li>item: {@code "iron_sword sharpness:1 unbreaking:3"} or {@code "arrow 16"} (material, optional count, then
 *       enchantment:level pairs)</li>
 *   <li>effect: {@code "speed 0"} (amplifier, lasts while the kit does) or {@code "speed 0 30"} (seconds)</li>
 * </ul>
 */
public final class KitSpec {
    public record Item(String material, int count, Map<String, Integer> enchants) {
    }

    public record Effect(String type, int amplifier, int seconds) {      // seconds 0 = for as long as the kit lives
    }

    private KitSpec() {
    }

    private static String key(String s) {
        return s.trim().toLowerCase(Locale.ROOT).replace("minecraft:", "");
    }

    public static Item item(String line) {
        String[] parts = line.trim().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) throw new IllegalArgumentException("empty item");
        int count = 1, i = 1;
        if (parts.length > 1 && parts[1].matches("\\d+")) {
            count = Integer.parseInt(parts[1]);
            i = 2;
        }
        if (count < 1 || count > 64) throw new IllegalArgumentException("count must be 1-64: " + line);
        Map<String, Integer> ench = new LinkedHashMap<>();
        for (; i < parts.length; i++) {
            String[] kv = parts[i].split(":");
            if (kv.length != 2 || !kv[1].matches("\\d+")) throw new IllegalArgumentException("bad enchantment '" + parts[i] + "' in: " + line);
            int lvl = Integer.parseInt(kv[1]);
            if (lvl < 1 || lvl > 10) throw new IllegalArgumentException("enchantment level must be 1-10: " + line);
            ench.put(key(kv[0]), lvl);
        }
        return new Item(key(parts[0]), count, ench);
    }

    public static Effect effect(String line) {
        String[] parts = line.trim().split("\\s+");
        if (parts.length < 2 || parts.length > 3 || !parts[1].matches("\\d+") || parts.length == 3 && !parts[2].matches("\\d+"))
            throw new IllegalArgumentException("effect must be '<type> <amplifier> [seconds]': " + line);
        int amp = Integer.parseInt(parts[1]);
        if (amp > 4) throw new IllegalArgumentException("amplifier must be 0-4: " + line);
        return new Effect(key(parts[0]), amp, parts.length == 3 ? Integer.parseInt(parts[2]) : 0);
    }

    public static List<Item> items(List<String> lines) {
        List<Item> out = new ArrayList<>();
        for (String l : lines) out.add(item(l));
        return out;
    }

    public static List<Effect> effects(List<String> lines) {
        List<Effect> out = new ArrayList<>();
        for (String l : lines) out.add(effect(l));
        return out;
    }

    /** Inside a cylinder around the spawn (the safe zone): horizontal distance only, any height. */
    public static boolean inZone(double x, double z, double cx, double cz, double radius) {
        double dx = x - cx, dz = z - cz;
        return dx * dx + dz * dz <= radius * radius;
    }

    /**
     * Inside a box of whole blocks (any height): two corner blocks, in any order, both included. Used once the owner has
     * marked the spawn area with /kitpvp zone pos1 + pos2 (owner, 2026-12-09: the circle didn't fit the platform).
     */
    public static boolean inBox(double x, double z, int x1, int z1, int x2, int z2) {
        return x >= Math.min(x1, x2) && x < Math.max(x1, x2) + 1 && z >= Math.min(z1, z2) && z < Math.max(z1, z2) + 1;
    }
}
