package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.QuietRules;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Is this a moment to read something? Not in a fight (10 s after the last blow, by or against a player or a mob), not in
 * a vehicle, not behind an open menu, not dead. The how-it-works card ({@link HowTo}) and the hints that can wait
 * ({@link Hints}) ask here. A feature with its own kind of fight (a raid) says so with {@link #fighting}.
 */
final class Quiet implements Listener {
    private final SmpPolish plugin;
    private final Map<UUID, Long> fought = new HashMap<>();
    private Consumer<Player> onFight = p -> { };

    Quiet(SmpPolish plugin) {
        this.plugin = plugin;
    }

    /** What keeps this player busy ("fight", "riding", "menu", "dead"), or null. */
    String busy(Player p) {
        // a chest or a menu is known here; chat, their own inventory, the map or a book only from their client (ActivityNet)
        InventoryType open = p.getOpenInventory().getType();                 // (their own inventory view = no screen)
        boolean screen = open != InventoryType.CRAFTING && open != InventoryType.CREATIVE
                || plugin.activity() != null && plugin.activity().screen(p);
        return QuietRules.why(plugin.clock().millis(), fought.get(p.getUniqueId()), p.isInsideVehicle(), screen, p.isDead());
    }

    /** This player is in a fight right now. */
    void fighting(Player p) {
        fought.put(p.getUniqueId(), plugin.clock().millis());
        onFight.accept(p);
    }

    void onFight(Consumer<Player> then) { onFight = then; }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onDamage(EntityDamageEvent e) {
        if (!(e.getDamageSource().getCausingEntity() instanceof org.bukkit.entity.LivingEntity by) || by == e.getEntity()) return;
        if (e.getEntity() instanceof Player p) fighting(p);
        // hitting a cow is not a fight; a player or something that hits back is
        if (by instanceof Player p && (e.getEntity() instanceof Player || e.getEntity() instanceof org.bukkit.entity.Enemy)) fighting(p);
    }

    @EventHandler void onQuit(PlayerQuitEvent e) { fought.remove(e.getPlayer().getUniqueId()); }
}
