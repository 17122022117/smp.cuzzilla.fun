package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.SlabHalf;
import io.papermc.paper.datacomponent.DataComponentTypes;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Statistic;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.type.Slab;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.RayTraceResult;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Half-slab breaking (QoL batch 4 #5): breaking a double slab takes only the half under the crosshair; the other half
 * stays as a single slab. Sneaking breaks both the vanilla way. Runs last (MONITOR, only when nobody cancelled the
 * break), so every protection has had its say; then the vanilla break is cancelled and done by hand: one slab's drops
 * for the tool (tool tier, Silk Touch), BlockDropItemEvent, the tool's normal wear, the mining stat, exhaustion, and the
 * break sound + particles.
 */
final class Slabs implements Listener {
    private final SmpPolish plugin;
    private volatile Map<String, Object> last = Map.of();

    Slabs(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("slab-last", a -> last);
        plugin.testHooks().reset("slabs", () -> last = Map.of());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        Block b = e.getBlock();
        if (!(b.getBlockData() instanceof Slab slab) || slab.getType() != Slab.Type.DOUBLE || p.isSneaking()) return;
        if (!plugin.settings().on("qol4-server.slabs.enabled") || !plugin.settings().play(b.getWorld()) || plugin.museum().here(b.getWorld())) return;
        if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.CREATIVE) return;
        var range = p.getAttribute(org.bukkit.attribute.Attribute.BLOCK_INTERACTION_RANGE);
        RayTraceResult hit = p.rayTraceBlocks((range == null ? 4.5 : range.getValue()) + 1.0, FluidCollisionMode.NEVER);
        if (hit == null || hit.getHitBlock() == null || !hit.getHitBlock().equals(b) || hit.getHitBlockFace() == null) return;
        boolean top = SlabHalf.top(hit.getHitBlockFace().name(), SlabHalf.frac(hit.getHitPosition().getY(), b.getY()));
        e.setCancelled(true);
        BlockState before = b.getState();
        boolean survival = p.getGameMode() == GameMode.SURVIVAL;
        ItemStack tool = p.getInventory().getItemInMainHand();
        // drops: what ONE slab of this kind drops for this tool (vanilla's loot table, Silk Touch and tool tier included)
        List<ItemStack> drops = new ArrayList<>();
        Slab broken = (Slab) slab.clone();
        broken.setType(top ? Slab.Type.TOP : Slab.Type.BOTTOM);
        broken.setWaterlogged(false);
        b.setBlockData(broken, false);
        if (survival) for (ItemStack d : b.getDrops(tool, p)) if (d != null && !d.isEmpty()) drops.add(d);
        Slab rest = (Slab) slab.clone();
        rest.setType(top ? Slab.Type.BOTTOM : Slab.Type.TOP);
        rest.setWaterlogged(false);
        b.setBlockData(rest, true);
        // vanilla's break effect (level event 2001): the block's break sound + its particles, here only around the half
        var group = broken.getSoundGroup();
        var mid = b.getLocation().add(0.5, top ? 0.75 : 0.25, 0.5);
        b.getWorld().playSound(mid, group.getBreakSound(), org.bukkit.SoundCategory.BLOCKS, (group.getVolume() + 1f) / 2f, group.getPitch() * 0.8f);
        b.getWorld().spawnParticle(org.bukkit.Particle.BLOCK, mid, 24, 0.25, 0.12, 0.25, 0, broken);
        int dropped = 0;
        if (!drops.isEmpty()) {
            List<Item> items = new ArrayList<>();
            var at = b.getLocation().add(0.5, top ? 0.75 : 0.25, 0.5);
            for (ItemStack d : drops) items.add(b.getWorld().dropItemNaturally(at, d));
            BlockDropItemEvent de = new BlockDropItemEvent(b, before, p, new ArrayList<>(items));
            plugin.getServer().getPluginManager().callEvent(de);
            if (de.isCancelled()) items.forEach(Item::remove);
            else {
                for (Item it : items) if (!de.getItems().contains(it)) it.remove();
                for (Item it : de.getItems()) dropped += it.getItemStack().getAmount();
            }
        }
        if (survival) {
            var t = tool.getData(DataComponentTypes.TOOL);
            if (t != null && t.damagePerBlock() > 0 && tool.hasData(DataComponentTypes.MAX_DAMAGE))
                p.damageItemStack(EquipmentSlot.HAND, t.damagePerBlock());
            p.incrementStatistic(Statistic.MINE_BLOCK, slab.getMaterial());
            p.setExhaustion(p.getExhaustion() + 0.005f);
            plugin.hints().offer(p, "slabs");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("player", p.getName());
        m.put("half", top ? "top" : "bottom");
        m.put("face", hit.getHitBlockFace().name());
        m.put("dropped", dropped);
        last = m;
        plugin.testHooks().log("SMPSLAB", m);
    }
}
