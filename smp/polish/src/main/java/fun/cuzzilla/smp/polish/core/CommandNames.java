package fun.cuzzilla.smp.polish.core;

import java.util.Locale;
import java.util.Set;

/** Command names as players type and see them. Pure logic (unit-tested). */
public final class CommandNames {
    /** What a non-op player keeps from vanilla/Bukkit (the smp's own tree test uses the same set). */
    public static final Set<String> VANILLA = Set.of("?", "help", "me", "msg", "teammsg", "tell", "tm", "trigger", "w");

    private CommandNames() {}

    /** "/smppolish:Vault open" -> "vault": the label without slash, namespace or arguments, lower case. */
    public static String base(String message) {
        String m = message.startsWith("/") ? message.substring(1) : message;
        String cmd = m.strip().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        int colon = cmd.lastIndexOf(':');
        return colon >= 0 ? cmd.substring(colon + 1) : cmd;
    }

    /**
     * Side servers (Season 0, KitPvP) have no permission plugin: a non-op's tree is an allowlist there. Namespaced
     * entries (bukkit:, minecraft:, smppolish:) and Paper's own (about, version, plugins, ...) never show.
     */
    public static boolean sideServerShows(String treeEntry, Set<String> own) {
        String c = treeEntry.toLowerCase(Locale.ROOT);
        return c.indexOf(':') < 0 && (VANILLA.contains(c) || own.contains(c));
    }
}
