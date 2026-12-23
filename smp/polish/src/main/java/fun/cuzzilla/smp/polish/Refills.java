package fun.cuzzilla.smp.polish;

import com.destroystokyo.paper.event.player.PlayerElytraBoostEvent;
import fun.cuzzilla.smp.polish.core.Refill;
import io.papermc.paper.datacomponent.DataComponentTypes;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.entity.ThrowableProjectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Auto-refill hotbar (QoL batch 4 #8): when the stack in your hand runs out (the last block placed, the last food
 * eaten or potion drunk, the last snowball/egg/pearl/wind charge/firework used) or your tool breaks, the next tick
 * moves a matching stack from your inventory into the same slot (core/Refill picks it). A move, never a copy: it only
 * happens if the slot is still empty (or holds just the bottle/bowl the last one left, which then swaps places with
 * the refill), all within one tick on the main thread. Not with a menu open, not in creative. Buckets aren't refilled
 * (the empty bucket stays in the hand).
 */
final class Refills implements Listener {
    private static final Set<Material> LEFTOVERS = Set.of(Material.GLASS_BOTTLE, Material.BOWL);

    private final SmpPolish plugin;
    private volatile Map<String, Object> last = Map.of();
    private volatile int moves;

    Refills(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("refill", a -> Map.of("moves", moves, "last", last));
        plugin.testHooks().reset("refill", () -> { moves = 0; last = Map.of(); });
    }

    private boolean on(Player p) {
        return plugin.settings().on("qol4-server.refill.enabled") && plugin.settings().play(p.getWorld())
                && !plugin.museum().here(p.getWorld())
                && (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE);
    }

    private static int slotOf(Player p, EquipmentSlot hand) {
        return hand == EquipmentSlot.OFF_HAND ? 40 : p.getInventory().getHeldItemSlot();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        if (e.getItemInHand().getAmount() == 1) watch(e.getPlayer(), slotOf(e.getPlayer(), e.getHand()), e.getItemInHand(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onConsume(PlayerItemConsumeEvent e) {
        if (e.getItem().getAmount() == 1 && e.getItem().getType() != Material.MILK_BUCKET)
            watch(e.getPlayer(), slotOf(e.getPlayer(), e.getHand()), e.getItem(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onBreak(PlayerItemBreakEvent e) {
        Player p = e.getPlayer();
        ItemStack broken = e.getBrokenItem();
        PlayerInventory inv = p.getInventory();
        // by type: the broken copy's damage may already differ from what the slot shows
        int slot = inv.getItemInMainHand().getType() == broken.getType() ? inv.getHeldItemSlot()
                : inv.getItemInOffHand().getType() == broken.getType() ? 40 : -1;
        if (slot >= 0) watch(p, slot, broken, true);       // armour breaking isn't a hand slot: nothing to refill
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onThrow(ProjectileLaunchEvent e) {
        if (!(e.getEntity().getShooter() instanceof Player p)) return;
        ItemStack thrown = e.getEntity() instanceof ThrowableProjectile tp ? tp.getItem()
                : e.getEntity() instanceof Firework f ? f.getItem() : null;
        if (thrown == null || thrown.isEmpty()) return;
        handWith(p, thrown);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBoost(PlayerElytraBoostEvent e) {
        if (e.shouldConsume() && e.getItemStack().getAmount() <= 1) watch(e.getPlayer(), slotOf(e.getPlayer(), e.getHand()), e.getItemStack(), false);
    }

    /** The hand that threw it: holding the last one of that kind (or nothing any more: already used up). */
    private void handWith(Player p, ItemStack thrown) {
        PlayerInventory inv = p.getInventory();
        for (EquipmentSlot hand : new EquipmentSlot[] {EquipmentSlot.HAND, EquipmentSlot.OFF_HAND}) {
            ItemStack h = inv.getItem(hand);
            if (h.getType() == thrown.getType() && h.getAmount() == 1) { watch(p, slotOf(p, hand), h, false); return; }
        }
        if (inv.getItemInMainHand().isEmpty()) watch(p, inv.getHeldItemSlot(), thrown, false);
    }

    private void watch(Player p, int slot, ItemStack template, boolean tool) {
        if (!on(p)) return;
        ItemStack t = template.clone();
        t.setAmount(1);
        Bukkit.getScheduler().runTask(plugin, () -> refill(p, slot, t, tool));
    }

    private void refill(Player p, int slot, ItemStack template, boolean tool) {
        if (!p.isOnline() || p.isDead() || !on(p)) return;
        InventoryType open = p.getOpenInventory().getType();
        if (open != InventoryType.CRAFTING && open != InventoryType.CREATIVE) return;   // a menu is open
        PlayerInventory inv = p.getInventory();
        ItemStack now = inv.getItem(slot) == null ? null : inv.getItem(slot).clone();
        boolean leftover = now != null && !now.isEmpty();
        if (leftover && (tool || !LEFTOVERS.contains(now.getType()))) return;          // something else is there now
        List<Refill.Slot> slots = new ArrayList<>();
        ItemStack[] storage = inv.getStorageContents();                                   // 0..35
        for (int i = 0; i < storage.length; i++) {
            ItemStack it = storage[i];
            if (it == null || it.isEmpty() || i == slot) continue;
            Map<String, Integer> ench = new HashMap<>();
            it.getEnchantments().forEach((k, v) -> ench.put(k.getKey().getKey(), v));
            Integer max = it.getData(DataComponentTypes.MAX_DAMAGE), dmg = it.getData(DataComponentTypes.DAMAGE);
            slots.add(new Refill.Slot(i, it.getType().getKey().getKey(), it.getAmount(), ench,
                    max == null ? 0 : max - (dmg == null ? 0 : dmg), it.isSimilar(template)));
        }
        int src;
        if (tool) {
            Map<String, Integer> ench = new HashMap<>();
            template.getEnchantments().forEach((k, v) -> ench.put(k.getKey().getKey(), v));
            src = Refill.forTool(template.getType().getKey().getKey(), ench, slot, slots);
        } else {
            src = Refill.forSame(slot, slots);
        }
        if (src < 0) return;
        ItemStack moving = inv.getItem(src).clone();
        inv.setItem(slot, moving);
        inv.setItem(src, leftover ? now : null);            // the bottle/bowl takes the refill's old place
        moves++;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("player", p.getName());
        m.put("slot", slot);
        m.put("from", src);
        m.put("item", moving.getType().getKey().getKey());
        m.put("amount", moving.getAmount());
        m.put("leftover", leftover ? now.getType().getKey().getKey() : null);
        last = m;
        plugin.testHooks().log("SMPREFILL", m);
        plugin.hints().offer(p, "refill");
    }
}
