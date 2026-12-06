package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.Vein;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.persistence.PersistentDataType;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Logs, stems, ores and nether canopy blocks a player placed (audit DUPE-8): the veinminer never takes them, so it can't
 * fell someone's log house or ore wall (a griefer only needed a sapling + bonemeal next to it). Kept in each chunk's
 * persistent data (survives restarts), cached per loaded chunk.
 */
final class PlacedBlocks implements Listener {
    private final NamespacedKey key;
    private final Map<Long, Set<Long>> cache = new HashMap<>();   // chunk key -> packed in-chunk positions

    PlacedBlocks(SmpPolish plugin) {
        this.key = new NamespacedKey(plugin, "placed");
        // tests: "placed <world> <x> <y> <z>" marks a block as player-placed (BlockPlaceEvent needs a real click)
        plugin.testHooks().state("placed", arg -> {
            String[] a = arg == null ? new String[0] : arg.trim().split("\\s+");
            if (a.length != 4) return Map.of("error", "state placed <world> <x> <y> <z>");
            World w = org.bukkit.Bukkit.getWorld(a[0]);
            if (w == null) return Map.of("error", "no world " + a[0]);
            Block b = w.getBlockAt(Integer.parseInt(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3]));
            Set<Long> s = set(b.getChunk());
            s.add(pack(b.getX(), b.getY(), b.getZ()));
            store(b.getChunk(), s);
            return Map.of("ok", true);
        });
    }

    static boolean tracked(Material m) {
        return Vein.group(m.getKey().getKey()).isPresent()
                || m == Material.NETHER_WART_BLOCK || m == Material.WARPED_WART_BLOCK || m == Material.SHROOMLIGHT;
    }

    private static long chunkKey(World w, int cx, int cz) {
        return ((long) w.getUID().hashCode() << 42) ^ ((long) cx << 21) ^ (cz & 0x1FFFFFL);
    }

    private static long pack(int x, int y, int z) {
        return ((long) y << 8) | ((x & 15) << 4) | (z & 15);
    }

    private Set<Long> set(Chunk c) {
        return cache.computeIfAbsent(chunkKey(c.getWorld(), c.getX(), c.getZ()), k -> {
            Set<Long> s = new HashSet<>();
            long[] stored = c.getPersistentDataContainer().get(key, PersistentDataType.LONG_ARRAY);
            if (stored != null) for (long v : stored) s.add(v);
            return s;
        });
    }

    private void store(Chunk c, Set<Long> s) {
        if (s.isEmpty()) c.getPersistentDataContainer().remove(key);
        else c.getPersistentDataContainer().set(key, PersistentDataType.LONG_ARRAY, s.stream().mapToLong(Long::longValue).toArray());
    }

    /** Was the block at x/y/z placed by a player? Only asks loaded chunks (the veinminer never looks further). */
    boolean placed(World w, int x, int y, int z) {
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return false;
        return set(w.getChunkAt(x >> 4, z >> 4)).contains(pack(x, y, z));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        Block b = e.getBlockPlaced();
        if (!tracked(b.getType())) return;
        Set<Long> s = set(b.getChunk());
        if (s.add(pack(b.getX(), b.getY(), b.getZ()))) store(b.getChunk(), s);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        if (!tracked(b.getType())) return;
        Set<Long> s = set(b.getChunk());
        if (s.remove(pack(b.getX(), b.getY(), b.getZ()))) store(b.getChunk(), s);
    }

    @EventHandler
    void onUnload(ChunkUnloadEvent e) {
        cache.remove(chunkKey(e.getWorld(), e.getChunk().getX(), e.getChunk().getZ()));
    }
}
