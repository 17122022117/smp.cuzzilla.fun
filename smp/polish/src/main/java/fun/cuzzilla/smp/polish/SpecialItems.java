package fun.cuzzilla.smp.polish;

import java.util.Map;
import java.util.function.Predicate;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Our special items sit on vanilla bases (glider: paper, elevator: smooth stone, chunk loader: lodestone), and vanilla
 * recipes only look at the material: a glider in a crafting grid worked as paper, an elevator in the stonecutter became
 * two slabs. An expensive item gone without a word (review MODS-14). The crafting result is blanked and the stonecutter
 * output can't be taken while one of them is an ingredient; our own recipes never take them, so nothing real is lost.
 */
final class SpecialItems implements Listener {
    private final SmpPolish plugin;
    private final Predicate<ItemStack> special;

    SpecialItems(SmpPolish plugin, Predicate<ItemStack> special) {
        this.plugin = plugin;
        this.special = special;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onPrepare(PrepareItemCraftEvent e) {
        for (ItemStack s : e.getInventory().getMatrix()) {
            if (s != null && special.test(s)) {
                e.getInventory().setResult(null);
                if (e.getView().getPlayer() instanceof Player p)
                    plugin.testHooks().log("SMPSPECIAL", Map.of("event", "craft-blocked", "player", p.getName()));
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onStonecutter(InventoryClickEvent e) {
        if (e.getView().getTopInventory().getType() != InventoryType.STONECUTTER) return;
        ItemStack in = e.getView().getTopInventory().getItem(0);
        // the result slot (1) of the stonecutter while a special item is its input
        if (e.getRawSlot() == 1 && in != null && special.test(in)) {
            e.setCancelled(true);
            if (e.getWhoClicked() instanceof Player p)
                plugin.testHooks().log("SMPSPECIAL", Map.of("event", "cut-blocked", "player", p.getName()));
        }
    }
}
