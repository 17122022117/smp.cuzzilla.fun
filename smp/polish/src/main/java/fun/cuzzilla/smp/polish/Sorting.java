package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.Sorter;
import org.bukkit.Sound;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Inventory sorting (DECISIONS.md § Season QoL). Gesture: RIGHT-click an EMPTY slot with an EMPTY cursor (a no-op in
 * vanilla) sorts the inventory that slot belongs to:
 * <ul>
 *   <li>a real chest / double chest / barrel / shulker box, or your own ender chest (the whole container)</li>
 *   <li>your own inventory: only the 27 main slots (hotbar, armour, offhand untouched)</li>
 * </ul>
 * Plugin GUIs (e.g. graves) are never sortable: their holders aren't block containers. Items only merge when
 * ItemStack#isSimilar (same type and identical data), and the item multiset never changes (core/Sorter). The whole
 * rewrite happens inside the click event on the main thread, so hoppers/other viewers can't interleave.
 */
final class Sorting implements Listener {
    static final long MIN_GAP_MS = 250;
    private static final Set<InventoryType> TYPES = Set.of(InventoryType.CHEST, InventoryType.BARREL,
            InventoryType.SHULKER_BOX, InventoryType.ENDER_CHEST);

    private final SmpPolish plugin;
    private final Map<UUID, Long> last = new ConcurrentHashMap<>();
    private volatile Map<String, Object> lastSort = Map.of();

    Sorting(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("sort-last", a -> lastSort);
    }

    private boolean on(Player p) {
        return plugin.settings().on("sorting.enabled") && plugin.settings().play(p.getWorld());
    }

    static boolean sortableTop(Inventory inv, Player viewer) {
        if (!TYPES.contains(inv.getType())) return false;
        if (inv.getType() == InventoryType.ENDER_CHEST) return inv.equals(viewer.getEnderChest());
        InventoryHolder h = inv.getHolder(false);
        return h instanceof org.bukkit.block.Container || h instanceof DoubleChest;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p) || !on(p) || plugin.museum().here(p.getWorld())) return;
        if (e.getClick() != ClickType.RIGHT) return;
        if (e.getCurrentItem() != null && !e.getCurrentItem().isEmpty()) return;
        if (!e.getCursor().isEmpty()) return;
        Inventory clicked = e.getClickedInventory();
        if (clicked == null) return;
        List<Integer> area = new ArrayList<>();
        String what;
        if (clicked.equals(e.getView().getTopInventory())) {
            if (!sortableTop(clicked, p)) return;
            for (int i = 0; i < clicked.getSize(); i++) area.add(i);
            what = clicked.getType().name();
        } else if (clicked instanceof PlayerInventory && clicked.equals(e.getView().getBottomInventory())) {
            if (e.getSlot() < 9 || e.getSlot() > 35) return;   // the click must be in the main area too
            for (int i = 9; i <= 35; i++) area.add(i);
            what = "PLAYER";
        } else {
            return;
        }
        e.setCancelled(true);
        sortNow(p, clicked, area, what, "click");
    }

    /**
     * Sorts the area now, with the same gap for the right-click and the sort button (QoL batch 4, smp:qol): spamming
     * either one sorts at most every {@link #MIN_GAP_MS}. True when it sorted.
     */
    boolean sortNow(Player p, Inventory inv, List<Integer> area, String what, String via) {
        long now = plugin.clock().millis();
        Long prev = last.get(p.getUniqueId());
        if (prev != null && now - prev < MIN_GAP_MS) return false;
        last.put(p.getUniqueId(), now);
        long t0 = System.nanoTime();
        if (!sort(inv, area)) return false;
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.35f, 1.6f);
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("player", p.getName());
        l.put("inventory", what);
        l.put("slots", area.size());
        l.put("via", via);
        l.put("ms", (System.nanoTime() - t0) / 1e6);
        lastSort = l;
        plugin.testHooks().log("SMPSORT", l);
        return true;
    }

    /** Sorts the given slots of an inventory in place. False when nothing could be done safely. */
    static boolean sort(Inventory inv, List<Integer> area) {
        List<ItemStack> reps = new ArrayList<>();       // one representative item per kind
        List<Integer> maxes = new ArrayList<>();        // per kind: max stack size (an oversized stack raises it)
        int[] kindOf = new int[area.size()];
        for (int i = 0; i < area.size(); i++) {
            ItemStack it = inv.getItem(area.get(i));
            if (it == null || it.isEmpty()) { kindOf[i] = -1; continue; }
            int kind = -1;
            for (int k = 0; k < reps.size(); k++) if (reps.get(k).isSimilar(it)) { kind = k; break; }
            if (kind < 0) {
                reps.add(it.clone());
                maxes.add(it.getMaxStackSize());
                kind = reps.size() - 1;
            }
            maxes.set(kind, Math.max(maxes.get(kind), it.getAmount()));
            kindOf[i] = kind;
        }
        List<Sorter.Stack> in = new ArrayList<>();
        for (int i = 0; i < area.size(); i++) {
            if (kindOf[i] < 0) { in.add(null); continue; }
            ItemStack it = inv.getItem(area.get(i));
            in.add(new Sorter.Stack(kindOf[i], it.getAmount(), maxes.get(kindOf[i]), orderKey(it)));
        }
        var out = Sorter.sort(in);
        if (out.isEmpty()) return false;
        List<Sorter.Out> res = out.get();
        for (int i = 0; i < area.size(); i++) {
            Sorter.Out o = res.get(i);
            if (o == null) {
                inv.setItem(area.get(i), null);
            } else {
                ItemStack it = reps.get(o.kind()).clone();
                it.setAmount(o.amount());
                inv.setItem(area.get(i), it);
            }
        }
        return true;
    }

    /** Registry order of the item type (≈ the creative inventory order: wood types, tools, ... stay together). */
    private static String orderKey(ItemStack it) {
        return String.format("%06d", it.getType().ordinal());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onOpen(InventoryOpenEvent e) {
        if (e.getPlayer() instanceof Player p && on(p) && sortableTop(e.getInventory(), p)) plugin.hints().offer(p, "sorting");
    }

    void forget(UUID u) {
        last.remove(u);
    }
}
