package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.FishingRoll;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootContext;
import org.bukkit.loot.LootTables;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Fishing like 1.15 (owner, batch 2): a catch outside open water can be treasure again, at vanilla's odds
 * (core/FishingRoll). The treasure item comes from vanilla's own fishing-treasure loot table. Open water: untouched.
 */
final class Fishing implements Listener {
    private final SmpPolish plugin;
    private final Random rnd = new Random();

    Fishing(SmpPolish plugin) {
        this.plugin = plugin;
    }

    static double luck(Player p, EquipmentSlot hand) {
        ItemStack rod = hand == EquipmentSlot.OFF_HAND ? p.getInventory().getItemInOffHand() : p.getInventory().getItemInMainHand();
        double l = rod == null ? 0 : rod.getEnchantmentLevel(Enchantment.LUCK_OF_THE_SEA);
        var a = p.getAttribute(Attribute.LUCK);
        return l + (a == null ? 0 : a.getValue());
    }

    /** One treasure item from vanilla's table, or null if the table gave nothing. */
    ItemStack treasure(Player p, Location at, double luck) {
        Collection<ItemStack> loot = LootTables.FISHING_TREASURE.getLootTable().populateLoot(rnd,
                new LootContext.Builder(at).luck((float) luck).killer(p).build());
        for (ItemStack it : loot) if (it != null && !it.isEmpty()) return it;
        return null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onFish(PlayerFishEvent e) {
        Player p = e.getPlayer();
        FishHook hook = e.getHook();
        if (!plugin.settings().on("fishing.treasure-anywhere") || !plugin.settings().play(p.getWorld())) return;
        if (e.getState() == PlayerFishEvent.State.BITE) {
            plugin.testHooks().log("SMPFISH", Map.of("event", "bite", "player", p.getName()));
            return;
        }
        if (e.getState() != PlayerFishEvent.State.CAUGHT_FISH || !(e.getCaught() instanceof Item caught)) return;
        boolean open = hook.isInOpenWater();
        double luck = luck(p, e.getHand());
        String made = "vanilla";
        if (!open && FishingRoll.treasure(rnd, luck)) {
            ItemStack t = treasure(p, hook.getLocation(), luck);
            if (t != null) {
                caught.setItemStack(t);
                made = "treasure";
            }
        }
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("event", "caught");
        l.put("player", p.getName());
        l.put("openWater", open);
        l.put("luck", luck);
        l.put("result", made);
        l.put("item", caught.getItemStack().getType().getKey().getKey());
        plugin.testHooks().log("SMPFISH", l);
    }

    /** Test hook: n rolls through the same path (category + loot table) → counts, for the odds test. */
    Map<String, Object> simulate(Player p, int n, double luck) {
        int treasure = 0;
        List<String> kinds = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (!FishingRoll.treasure(rnd, luck)) continue;
            ItemStack t = treasure(p, p.getLocation(), luck);
            if (t != null) {
                treasure++;
                if (kinds.size() < 200) kinds.add(t.getType().getKey().getKey());
            }
        }
        return Map.of("n", n, "treasure", treasure, "kinds", kinds);
    }
}
