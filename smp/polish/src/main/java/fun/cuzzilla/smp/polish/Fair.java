package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.FairRules;
import fun.cuzzilla.smp.polish.core.FairRules.Doer;
import fun.cuzzilla.smp.polish.core.FairRules.Verdict;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;

/**
 * The gate in front of every count (docs/COUNTERS.md § Fair): brings core/FairRules the facts of the running server. Kills
 * have their rules there already (FairRules.Kills); whoever counts the first kill adds its facts here.
 */
final class Fair {
    private final SmpPolish plugin;

    Fair(SmpPolish plugin) { this.plugin = plugin; }

    /** Does what this player does right now count? */
    Verdict check(Player p) { return check(p, false); }

    /** {@code awake}: the feature itself saw them act (a driver who steers moves neither head nor feet, which is all {@link Afk} sees). */
    Verdict check(Player p, boolean awake) {
        GameMode m = p.getGameMode();
        return FairRules.doer(new Doer(!plugin.sideServer() && plugin.settings().qol(p.getWorld()),
                m == GameMode.SURVIVAL || m == GameMode.ADVENTURE, !awake && plugin.afk() != null && plugin.afk().isAfk(p)));
    }
}
