package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.CropRules;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Statistic;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityInteractEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Crops (season QoL, DECISIONS.md § Season QoL):
 * <ul>
 *   <li>right-click a fully grown crop (not sneaking) → its normal drops minus one seed, and the crop is planted
 *       again at age 0. Same exhaustion and statistic as breaking it by hand. Sneak + right-click stays vanilla.</li>
 *   <li>farmland can't be trampled by players or mobs (all three vanilla paths are cancelled).</li>
 *   <li>hint: the first time a player breaks a grown crop by hand, once ever.</li>
 * </ul>
 * QoL worlds only (config qol.worlds).
 */
final class Crops implements Listener {
    static final float EXHAUSTION_PER_BLOCK = 0.005f; // vanilla: exhaustion for breaking one block

    private final SmpPolish plugin;
    private volatile Map<String, Object> last = Map.of();

    Crops(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("crops-last", a -> last);
    }

    private boolean harvestOn() {
        return plugin.settings().on("crops.enabled");
    }

    private boolean trampleOn() {
        return plugin.settings().on("crops.trample-protection");
    }

    private static String key(Material m) {
        return m.getKey().getKey();
    }

    /** A fully grown crop we know how to replant, or null. */
    private static Ageable grown(Block b) {
        if (!CropRules.harvestable(key(b.getType()))) return null;
        return b.getBlockData() instanceof Ageable a && a.getAge() == a.getMaximumAge() ? a : null;
    }

    // ------------------------------------------------------------------ right-click harvest + replant
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        if (e.useInteractedBlock() == Event.Result.DENY) return;
        Block b = e.getClickedBlock();
        Player p = e.getPlayer();
        if (b == null || !harvestOn() || !plugin.settings().play(b.getWorld()) || p.isSneaking()) return;
        if (p.getGameMode() == GameMode.ADVENTURE || p.getGameMode() == GameMode.SPECTATOR) return;
        Ageable age = grown(b);
        if (age == null) return;

        ItemStack tool = p.getInventory().getItemInMainHand();
        List<CropRules.Drop> drops = new ArrayList<>();
        for (ItemStack it : b.getDrops(tool, p)) drops.add(new CropRules.Drop(key(it.getType()), it.getAmount()));
        var harvest = CropRules.takeSeed(key(b.getType()), drops);
        if (harvest.isEmpty()) return; // no seed dropped: leave it to vanilla (no free replant)

        // the click is ours now: no item use, no block use
        e.setUseInteractedBlock(Event.Result.DENY);
        e.setUseItemInHand(Event.Result.DENY);

        var centre = b.getLocation().add(0.5, 0.5, 0.5);
        b.getWorld().playSound(centre, b.getBlockData().getSoundGroup().getBreakSound(), 1f, 0.8f);
        b.getWorld().spawnParticle(Particle.BLOCK, centre, 12, 0.25, 0.2, 0.25, b.getBlockData());
        Ageable replanted = (Ageable) age.clone(); // keeps cocoa's facing
        replanted.setAge(0);
        Material crop = b.getType();
        b.setBlockData(replanted, true);
        var at = b.getLocation().add(0.5, 0.3, 0.5);
        for (CropRules.Drop d : harvest.get().give()) {
            Material m = Material.matchMaterial(d.type());
            if (m != null) b.getWorld().dropItemNaturally(at, new ItemStack(m, d.amount()));
        }
        p.setExhaustion(p.getExhaustion() + EXHAUSTION_PER_BLOCK);
        p.incrementStatistic(Statistic.MINE_BLOCK, crop);
        p.swingMainHand();

        Map<String, Object> l = new LinkedHashMap<>();
        l.put("player", p.getName());
        l.put("crop", key(crop));
        l.put("drops", drops.stream().map(d -> Map.of("type", d.type(), "amount", d.amount())).toList());
        l.put("give", harvest.get().give().stream().map(d -> Map.of("type", d.type(), "amount", d.amount())).toList());
        l.put("seed", harvest.get().seed());
        last = l;
    }

    // ------------------------------------------------------------------ discovery hint
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        if (harvestOn() && plugin.settings().play(e.getBlock().getWorld()) && grown(e.getBlock()) != null)
            plugin.hints().offer(e.getPlayer(), "crops");
    }

    // ------------------------------------------------------------------ trample protection
    @EventHandler(priority = EventPriority.HIGH)
    void onPlayerTrample(PlayerInteractEvent e) {
        if (e.getAction() == Action.PHYSICAL && isFarmland(e.getClickedBlock()) && trampleOn()
                && plugin.settings().play(e.getClickedBlock().getWorld())) {
            e.setUseInteractedBlock(Event.Result.DENY);
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onMobTrample(EntityInteractEvent e) {
        if (isFarmland(e.getBlock()) && trampleOn() && plugin.settings().play(e.getBlock().getWorld())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onTrampleChange(EntityChangeBlockEvent e) {
        if (isFarmland(e.getBlock()) && e.getTo() == Material.DIRT && trampleOn() && plugin.settings().play(e.getBlock().getWorld()))
            e.setCancelled(true);
    }

    private static boolean isFarmland(Block b) {
        return b != null && b.getType() == Material.FARMLAND;
    }
}
