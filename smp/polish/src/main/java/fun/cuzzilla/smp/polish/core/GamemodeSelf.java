package fun.cuzzilla.smp.polish.core;

import java.util.Locale;

/** The test plot's /gamemode (smp-polish TestPlotModes): a player may change their own mode only. */
public final class GamemodeSelf {
    private GamemodeSelf() {}

    /** True when this typed command is /gamemode (or /minecraft:gamemode) aimed at someone other than {@code self}. */
    public static boolean aimsAtOthers(String message, String self) {
        String[] w = message.trim().split("\\s+");
        String label = w[0].toLowerCase(Locale.ROOT);
        if (!label.equals("/gamemode") && !label.equals("/minecraft:gamemode")) return false;
        if (w.length <= 2) return false;                                            // "/gamemode survival": themselves
        return !(w.length == 3 && (w[2].equalsIgnoreCase(self) || w[2].equals("@s")));
    }
}
