package fun.cuzzilla.smp.polish;

import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.Repairable;
import org.bukkit.inventory.view.AnvilView;

import java.util.Map;

/**
 * Anvil (owner, batch 2):
 * <ul>
 *   <li>no 40-level "Too Expensive!" cap (the maximum repair cost is raised; the vanilla client may still print
 *       "Too Expensive!" for 40+, so the real cost is shown in the action bar)</li>
 *   <li>Mending + Infinity can sit on one bow: when a bow combine would drop one of them as "incompatible", it is
 *       kept, at a vanilla-like cost. Every other incompatible pair stays vanilla; the enchanting table is untouched.</li>
 * </ul>
 */
final class Anvil implements Listener {
    static final int NO_CAP = 100_000;

    private final SmpPolish plugin;
    private volatile Map<String, Object> last = Map.of();

    Anvil(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("anvil-last", a -> last);
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onPrepare(PrepareAnvilEvent e) {
        AnvilView view = e.getView();
        HumanEntity who = view.getPlayer();
        if (!plugin.settings().play(who.getWorld())) return;
        if (plugin.settings().on("anvil.mending-infinity")) mendingInfinity(e, view);
        if (plugin.settings().on("anvil.no-cap")) {
            view.setMaximumRepairCost(NO_CAP);
            int cost = view.getRepairCost();
            ItemStack res = e.getResult();
            if (cost >= 40 && res != null && !res.isEmpty() && who instanceof Player p)
                plugin.messenger().send(p, "anvil-cost", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("cost", Integer.toString(cost)));
        }
        last = Map.of("cost", view.getRepairCost(), "max", view.getMaximumRepairCost(),
                "result", e.getResult() == null ? "" : e.getResult().getType().getKey().getKey());
    }

    private static Map<Enchantment, Integer> enchants(ItemStack it) {
        if (it == null || it.isEmpty() || !it.hasItemMeta()) return Map.of();
        if (it.getItemMeta() instanceof EnchantmentStorageMeta book) return book.getStoredEnchants();
        return it.getEnchantments();
    }

    private static int repairCost(ItemStack it) {
        return it != null && it.getItemMeta() instanceof Repairable r ? r.getRepairCost() : 0;
    }

    private void mendingInfinity(PrepareAnvilEvent e, AnvilView view) {
        ItemStack first = e.getInventory().getFirstItem(), second = e.getInventory().getSecondItem();
        if (first == null || first.getType() != Material.BOW || second == null || second.isEmpty()) return;
        if (second.getType() != Material.BOW && second.getType() != Material.ENCHANTED_BOOK) return;
        Map<Enchantment, Integer> have = enchants(first), add = enchants(second);
        Enchantment missing = null;
        if (have.containsKey(Enchantment.INFINITY) && add.containsKey(Enchantment.MENDING) && !have.containsKey(Enchantment.MENDING))
            missing = Enchantment.MENDING;
        else if (have.containsKey(Enchantment.MENDING) && add.containsKey(Enchantment.INFINITY) && !have.containsKey(Enchantment.INFINITY))
            missing = Enchantment.INFINITY;
        if (missing == null) return;

        ItemStack vanilla = e.getResult();
        boolean vanillaHadResult = vanilla != null && !vanilla.isEmpty();
        ItemStack result = vanillaHadResult ? vanilla.clone() : first.clone();
        result.addUnsafeEnchantment(missing, 1);
        int fromBook = second.getType() == Material.ENCHANTED_BOOK ? 2 : 1;
        int extra = Math.max(1, missing.getAnvilCost() / fromBook);
        int cost;
        if (vanillaHadResult) {
            cost = view.getRepairCost() + extra;
        } else {
            // vanilla produced nothing (the conflicting enchantment was its only change): price it like vanilla
            cost = repairCost(first) + repairCost(second) + extra;
            if (result.getItemMeta() instanceof Repairable r) {
                r.setRepairCost(Math.max(repairCost(first), repairCost(second)) * 2 + 1);
                result.setItemMeta(r);
            }
            String rename = view.getRenameText();
            if (rename != null && !rename.isBlank()) {
                var m = result.getItemMeta();
                m.displayName(net.kyori.adventure.text.Component.text(rename));
                result.setItemMeta(m);
                cost += 1;
            }
        }
        e.setResult(result);
        view.setRepairCost(cost);
        plugin.testHooks().log("SMPANVIL", Map.of("added", missing.getKey().getKey(), "cost", cost));
    }
}
