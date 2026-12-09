package fun.cuzzilla.smp.polish;

import org.bukkit.Bukkit;
import org.bukkit.GameRules;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldLoadEvent;

/**
 * Game rules that hold on every server and world (smp, museum, kitpvp). The locator bar is off (owner, 2026-12-09):
 * its dots on the XP bar show where everyone else is, which spoils hide-and-seek on the smp and aim in the arena.
 */
final class WorldRules implements Listener {
    private final SmpPolish plugin;

    WorldRules(SmpPolish plugin) {
        this.plugin = plugin;
        Bukkit.getWorlds().forEach(this::apply);
    }

    @EventHandler
    void onWorldLoad(WorldLoadEvent e) {
        apply(e.getWorld());
    }

    private void apply(World w) {
        boolean bar = plugin.settings().merged().getBoolean("world-rules.locator-bar", false);
        if (!Boolean.valueOf(bar).equals(w.getGameRuleValue(GameRules.LOCATOR_BAR))) w.setGameRule(GameRules.LOCATOR_BAR, bar);
    }
}
