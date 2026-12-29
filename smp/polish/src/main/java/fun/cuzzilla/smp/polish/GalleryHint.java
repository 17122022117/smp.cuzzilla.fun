package fun.cuzzilla.smp.polish;

import org.bukkit.Bukkit;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;

/**
 * The screenshot gallery lives in the client + gateway (F2 offers "post to the gallery"); nothing here but its
 * discovery (owner, 2026-12-07: "this feature is pretty unexpected, so hint it"). One hint per player, ever, at a
 * moment worth a picture: the first time they reach the Nether or the End, or after gallery.hint-minutes of play.
 * The schematics hint follows the same path later (gallery.schematics-hint-minutes), then the plot server's.
 */
final class GalleryHint implements Listener {
    private final SmpPolish plugin;

    GalleryHint(SmpPolish plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::byPlaytime, 20L * 60, 20L * 60 * 5);
    }

    private boolean on(Player p) {
        return plugin.settings().on("gallery.hint") && plugin.settings().play(p.getWorld());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onWorld(PlayerChangedWorldEvent e) {
        Player p = e.getPlayer();
        World.Environment env = p.getWorld().getEnvironment();
        if (env == World.Environment.NETHER || env == World.Environment.THE_END) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {   // after the arrival, not over the loading screen
                if (p.isOnline() && on(p)) plugin.hints().offer(p, "gallery");
            }, 100);
        }
    }

    private void byPlaytime() {
        long ticks = 20L * 60 * Math.max(1, plugin.settings().merged().getInt("gallery.hint-minutes", 75));
        // schematics (review DOC-20): later, for builders, and never in the same round as the gallery hint
        long schem = 20L * 60 * Math.max(1, plugin.settings().merged().getInt("gallery.schematics-hint-minutes", 150));
        long plots = 20L * 60 * Math.max(1, plugin.settings().merged().getInt("gallery.plots-hint-minutes", 200));
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!on(p)) continue;
            long played = p.getStatistic(Statistic.PLAY_ONE_MINUTE);
            if (played >= ticks && plugin.hints().offer(p, "gallery")) continue;
            if (played >= schem && plugin.hints().seen(p, "gallery") && plugin.hints().offer(p, "schematics")) continue;
            if (plugin.plotsLive() && played >= plots && plugin.hints().seen(p, "schematics")) plugin.hints().offer(p, "plots");
        }
    }
}
