package fun.cuzzilla.smp.polish.core;

import java.util.List;
import java.util.Locale;

/**
 * Banned item names for the test plot. Entries are material keys ("end_crystal") or a wildcard on one side
 * ("*_spawn_egg", "command_block*"). Case and an optional "minecraft:" prefix are ignored.
 */
public record ItemRules(List<String> patterns) {
    public ItemRules {
        patterns = patterns.stream().map(ItemRules::norm).filter(p -> !p.isEmpty()).toList();
    }

    public boolean banned(String material) {
        String m = norm(material);
        for (String p : patterns) {
            if (p.startsWith("*") ? m.endsWith(p.substring(1)) : p.endsWith("*") ? m.startsWith(p.substring(0, p.length() - 1)) : m.equals(p))
                return true;
        }
        return false;
    }

    static String norm(String s) {
        String n = s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
        return n.startsWith("minecraft:") ? n.substring("minecraft:".length()) : n;
    }
}
