package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.brawl.Arenas.Arena;
import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Every arena looks the same at the start of every round: trampled fields, open doors, moved steps go back. The first time an
 * arena is used it is remembered as the map has it; later it is copied a few chunks a tick, compared off the main thread, and
 * only what differs is set. The big wall's lamps are not its business (they show lives).
 */
final class BrawlRestore {
    private static final int Z0 = -4, Z1 = 3, LOW = 20, HIGH = 110, PER_TICK = 4;

    private record Fix(int x, int y, int z, BlockData to) {}

    private final SmpPolish plugin;
    private final Map<String, List<ChunkSnapshot>> untouched = new HashMap<>();
    private int run, lastFixes, rounds;
    private boolean busy;

    BrawlRestore(SmpPolish plugin) {
        this.plugin = plugin;
    }

    /** For tests: how many blocks the last comparison put back, how many there were, whether one is under way. */
    Map<String, Object> state() {
        return Map.of("fixed", lastFixes, "times", rounds, "busy", busy);
    }

    /** Remember it (the first time) or put it back. The chunks are loaded and stay so. */
    void start(World w, Arena a) {
        int mine = ++run;
        busy = true;
        step(w, a, mine, 0, new ArrayList<>());
    }

    private void step(World w, Arena a, int mine, int from, List<ChunkSnapshot> got) {
        if (mine != run) return;
        int x0 = a.minX() >> 4, wide = (a.maxX() >> 4) - x0 + 1, all = wide * (Z1 - Z0 + 1);
        for (int i = from; i < Math.min(all, from + PER_TICK); i++) got.add(w.getChunkAt(x0 + i % wide, Z0 + i / wide).getChunkSnapshot(false, false, false));
        if (got.size() < all) {
            Bukkit.getScheduler().runTask(plugin, () -> step(w, a, mine, from + PER_TICK, got));
            return;
        }
        List<ChunkSnapshot> was = untouched.putIfAbsent(a.id(), got);
        if (was == null) {
            busy = false;
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            List<Fix> fixes = compare(was, got);
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> {
                if (mine == run) put(w, fixes);
            });
        });
    }

    private static List<Fix> compare(List<ChunkSnapshot> was, List<ChunkSnapshot> now) {
        List<Fix> r = new ArrayList<>();
        for (int i = 0; i < was.size(); i++) {
            ChunkSnapshot a = was.get(i), b = now.get(i);
            for (int s = LOW >> 4; s <= HIGH >> 4; s++) {
                int sec = s - (Bukkit.getWorlds().get(0).getMinHeight() >> 4);
                if (a.isSectionEmpty(sec) && b.isSectionEmpty(sec)) continue;
                for (int y = s << 4; y < (s << 4) + 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    if (a.getBlockType(x, y, z) == b.getBlockType(x, y, z) && plain(a.getBlockType(x, y, z))) continue;
                    BlockData want = a.getBlockData(x, y, z);
                    if (want.getMaterial() != Material.REDSTONE_LAMP && !want.equals(b.getBlockData(x, y, z))) r.add(new Fix((a.getX() << 4) + x, y, (a.getZ() << 4) + z, want));
                }
            }
        }
        return r;
    }

    /** Has only one look. */
    private static boolean plain(Material m) {
        return m.isAir() || m == Material.STONE || m == Material.DIRT || m == Material.END_STONE || m == Material.NETHER_BRICKS || m == Material.OBSIDIAN;
    }

    private void put(World w, List<Fix> fixes) {
        for (Fix f : fixes) {
            Block b = w.getBlockAt(f.x, f.y, f.z);
            b.setBlockData(f.to, false);
        }
        lastFixes = fixes.size();
        rounds++;
        busy = false;
        if (plugin.testHooks().active()) plugin.testHooks().log("SMPBRAWL", Map.of("event", "restored", "blocks", fixes.size(),
                "kinds", fixes.stream().map(f -> f.to.getMaterial().name()).distinct().sorted().toList()));
    }
}
