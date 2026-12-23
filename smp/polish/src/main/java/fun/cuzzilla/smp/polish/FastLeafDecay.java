package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.LeafDecay;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.LeavesDecayEvent;

/**
 * Fast leaf decay (owner 2026-12-10, mod-style pack): after a log is broken (by hand or by sneak-felling, which also
 * goes through BlockBreakEvent), the leaves that lost their tree fall apart within ~2 s instead of minutes, with their
 * normal drops (saplings, sticks, apples). Leaves a player placed (persistent) never decay. Vanilla needs a few ticks to
 * spread the new leaf distances, so the area is scanned at +8 ticks and once more at +50 for the outer leaves.
 */
final class FastLeafDecay implements Listener {
    private final SmpPolish plugin;
    private final Random rnd = new Random();
    private final Set<String> pending = new HashSet<>();   // world:x:y:z (review MODS-7: keys ignored the world)
    private int decayed;

    FastLeafDecay(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("leaf-decay", a -> Map.of("decayed", decayed, "pending", pending.size()));
        plugin.testHooks().reset("leaf-decay", () -> { decayed = 0; pending.clear(); });
    }

    private boolean on(World w) {
        return plugin.settings().on("mods.leaf-decay.enabled") && plugin.settings().play(w);
    }

    private int radius() { return plugin.settings().merged().getInt("mods.leaf-decay.radius"); }
    private int max() { return plugin.settings().merged().getInt("mods.leaf-decay.max"); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        if (!Tag.LOGS.isTagged(b.getType()) || !on(b.getWorld())) return;
        World w = b.getWorld();
        int x = b.getX(), y = b.getY(), z = b.getZ();
        Bukkit.getScheduler().runTaskLater(plugin, () -> scan(w, x, y, z), 8);
        Bukkit.getScheduler().runTaskLater(plugin, () -> scan(w, x, y, z), 50);
    }

    private static String key(World w, int x, int y, int z) {
        return w.getName() + ":" + x + ":" + y + ":" + z;
    }

    private void scan(World w, int x, int y, int z) {
        int r = radius(), budget = max();
        for (int dx = -r; dx <= r && budget > 0; dx++)
            for (int dy = -r; dy <= r && budget > 0; dy++)
                for (int dz = -r; dz <= r && budget > 0; dz++) {
                    if (!LeafDecay.inRadius(dx, dy, dz, r)) continue;
                    int bx = x + dx, by = y + dy, bz = z + dz;
                    if (by < w.getMinHeight() || by >= w.getMaxHeight() || !w.isChunkLoaded(bx >> 4, bz >> 4)) continue;
                    Block l = w.getBlockAt(bx, by, bz);
                    if (!(l.getBlockData() instanceof Leaves lv) || !LeafDecay.loose(lv.isPersistent(), lv.getDistance())) continue;
                    if (!pending.add(key(w, bx, by, bz))) continue;
                    budget--;
                    Bukkit.getScheduler().runTaskLater(plugin, () -> decay(l), LeafDecay.delay(rnd));
                }
    }

    private void decay(Block l) {
        pending.remove(key(l.getWorld(), l.getX(), l.getY(), l.getZ()));
        if (!(l.getBlockData() instanceof Leaves lv) || !LeafDecay.loose(lv.isPersistent(), lv.getDistance())) return;
        LeavesDecayEvent ev = new LeavesDecayEvent(l);
        Bukkit.getPluginManager().callEvent(ev);
        if (ev.isCancelled()) return;
        l.breakNaturally(true);
        decayed++;
    }
}
