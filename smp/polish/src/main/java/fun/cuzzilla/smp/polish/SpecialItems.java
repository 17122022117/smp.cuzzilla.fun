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
import org.bukkit.event.block.CrafterCraftEvent;

/**
 * Our special items sit on vanilla bases (glider: paper, elevator: smooth stone, chunk loader: lodestone, Gunsmith's
 * Bench: polished deepslate), and vanilla recipes only look at the material: a glider in a crafting grid worked as
 * paper, an elevator in the stonecutter became two slabs. An expensive item gone without a word (review MODS-14). The crafting result is blanked and the stonecutter
 * output can't be taken while one of them is an ingredient; our own recipes never take them, so nothing real is lost.
 * The redstone Crafter skips PrepareItemCraftEvent: it gets its own check (2026-12-16 audit: 9 rounds of ammo or gun
 * parts, iron-nugget based, became an iron ingot; a grenade, a firework star, went into a rocket).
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

    // a special item on a base that burns (the lucky block is wool) is never fuel: shift-clicking it with a furnace
    // open puts it in the fuel slot, and a hopper feeds it there too
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onFuel(org.bukkit.event.inventory.FurnaceBurnEvent e) {
        if (special.test(e.getFuel())) {
            e.setCancelled(true);
            plugin.testHooks().log("SMPSPECIAL", Map.of("event", "fuel-blocked",
                    "at", e.getBlock().getX() + "," + e.getBlock().getY() + "," + e.getBlock().getZ()));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onCrafter(CrafterCraftEvent e) {
        if (!(e.getBlock().getState() instanceof org.bukkit.block.Crafter c)) return;
        for (ItemStack s : c.getInventory().getContents()) {
            if (s != null && special.test(s)) {
                e.setCancelled(true);
                plugin.testHooks().log("SMPSPECIAL", Map.of("event", "crafter-blocked",
                        "at", e.getBlock().getX() + "," + e.getBlock().getY() + "," + e.getBlock().getZ()));
                return;
            }
        }
    }
}
