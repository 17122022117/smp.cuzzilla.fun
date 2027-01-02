package fun.cuzzilla.smp.polish;

import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityMountEvent;

/**
 * Vanilla's "Press Left Shift to Dismount" names a key a phone and a controller don't have. Whoever plays with one of
 * those gets the right button over it, in every seat there is (car, boat, horse, minecart, stairs). Keyboard players and
 * those whose device isn't known keep vanilla's line, which names the key they really bound. The client writes its line
 * when it hears of the seat, so ours goes out a moment after that. A racing car has its own line ({@link RaceGame}).
 */
final class SeatLine implements Listener {
    private static final long AFTER = 3;                    // ticks

    private final SmpPolish plugin;

    SeatLine(SmpPolish plugin) { this.plugin = plugin; }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onMount(EntityMountEvent e) {
        if (!(e.getEntity() instanceof Player p) || plugin.settings().on("race.server")) return;
        Entity seat = e.getMount();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            String key = plugin.messenger().keyFor(p, "seat-leave");
            // (a one-time hint that came with the seat is already over vanilla's line)
            if (key.equals("seat-leave") || !p.isOnline() || p.getVehicle() != seat || plugin.hints().holdsActionBar(p)) return;
            plugin.messenger().send(p, key, Messenger.Channel.ACTIONBAR);
        }, AFTER);
    }
}
