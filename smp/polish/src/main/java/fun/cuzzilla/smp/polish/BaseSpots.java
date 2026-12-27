package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.BaseRules.Area;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.TileState;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.generator.structure.GeneratedStructure;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.BoundingBox;

/**
 * Looking at land: what may not become somebody's base (places of the world everybody needs, somebody's home), and safe ground
 * to stand on (outside a border, or far from a raid). Chunks are always fetched in the background: nothing here holds a tick.
 */
final class BaseSpots {
    /** Who put this up: on containers, stands, boats, carts and frames. */
    static final NamespacedKey BY = new NamespacedKey("smp", "by");

    private final SmpPolish plugin;
    private final Bases bases;
    /** A chunk's structures never change: which of the listed ones it holds, as boxes. */
    private final Map<String, List<BoundingBox>> structures = new HashMap<>();

    BaseSpots(SmpPolish plugin, Bases bases) {
        this.plugin = plugin;
        this.bases = bases;
    }

    // ------------------------------------------------------------------ may this land be somebody's
    /**
     * Null, or why this land can't be this player's: {@code base-land} (one of the world's places is on it: nothing says
     * which or where) or {@code base-lived} (somebody who isn't a friend lives here: their chests stand on it).
     */
    void check(UUID owner, World w, Area a, Consumer<String> then) {
        int x1 = a.x() - a.r() >> 4, x2 = a.x() + a.r() >> 4, z1 = a.z() - a.r() >> 4, z2 = a.z() + a.r() >> 4;
        BoundingBox land = new BoundingBox(a.x() - a.r(), w.getMinHeight(), a.z() - a.r(), a.x() + a.r() + 1, w.getMaxHeight(), a.z() + a.r() + 1);
        ArrayDeque<int[]> left = new ArrayDeque<>();
        for (int x = x1; x <= x2; x++) for (int z = z1; z <= z2; z++) left.add(new int[]{x, z});
        Map<UUID, Integer> chests = new HashMap<>();
        int chunks = left.size();
        long t0 = System.nanoTime();
        long[] mine = new long[2];                                       // main thread: all of it, the longest tick of it
        look(w, a, land, owner, left, chests, mine, no -> {
            bases.log("looked", null, Map.of("why", no == null ? "" : no, "chunks", chunks - left.size(), "main-us", mine[0] / 1000, "longest-us", mine[1] / 1000,
                    "ms", (System.nanoTime() - t0) / 1_000_000));
            then.accept(no);
        });
    }

    /** Some chunks a tick: a big square has 169 of them. */
    private void look(World w, Area a, BoundingBox land, UUID owner, ArrayDeque<int[]> left, Map<UUID, Integer> chests, long[] mine, Consumer<String> then) {
        List<CompletableFuture<Chunk>> now = new ArrayList<>();
        for (int i = 0; i < bases.cfg("land.chunks-per-tick", 16) && !left.isEmpty(); i++) {
            int[] c = left.poll();
            now.add(w.getChunkAtAsync(c[0], c[1]));
        }
        CompletableFuture.allOf(now.toArray(CompletableFuture[]::new)).thenRun(() -> {
            long t0 = System.nanoTime();
            String no = places(w, a, land, owner, now, chests);
            long t = System.nanoTime() - t0;
            mine[0] += t;
            mine[1] = Math.max(mine[1], t);
            if (no != null || left.isEmpty()) then.accept(no);
            else Bukkit.getScheduler().runTask(plugin, () -> look(w, a, land, owner, left, chests, mine, then));
        });
    }

    private String places(World w, Area a, BoundingBox land, UUID owner, List<CompletableFuture<Chunk>> now, Map<UUID, Integer> chests) {
        for (CompletableFuture<Chunk> f : now) {
            Chunk c = f.join();
            for (BoundingBox b : places(w, c.getX(), c.getZ())) if (b.overlaps(land)) return "base-land";
            for (BlockState s : c.getTileEntities(b -> a.contains(w.getName(), b.getX(), b.getZ()), false)) {
                UUID by = s instanceof Container && s instanceof TileState t ? by(t) : null;
                if (by != null && !bases.ours(by, owner)) chests.merge(by, 1, Integer::sum);
            }
        }
        return chests.values().stream().anyMatch(n -> n >= bases.cfg("land.lived-containers", 6)) ? "base-lived" : null;
    }

    private List<BoundingBox> places(World w, int x, int z) {
        return structures.computeIfAbsent(w.getName() + ":" + x + ":" + z, k -> {
            Set<String> no = new HashSet<>(plugin.settings().merged().getStringList("bases.land.no-structures"));
            List<BoundingBox> l = new ArrayList<>();
            for (GeneratedStructure s : w.getStructures(x, z)) {
                NamespacedKey key = org.bukkit.Registry.STRUCTURE.getKey(s.getStructure());
                if (key != null && no.contains(key.getKey())) l.add(s.getBoundingBox());
            }
            return List.copyOf(l);
        });
    }

    void forget() { structures.clear(); }

    /** Test hook. */
    void pretend(World w, int x, int z, int r) {
        BoundingBox b = new BoundingBox(x - r, 0, z - r, x + r, 60, z + r);
        for (int cx = x - r >> 4; cx <= x + r >> 4; cx++) for (int cz = z - r >> 4; cz <= z + r >> 4; cz++) structures.put(w.getName() + ":" + cx + ":" + cz, List.of(b));
    }

    static UUID by(org.bukkit.persistence.PersistentDataHolder h) {
        String s = h.getPersistentDataContainer().get(BY, PersistentDataType.STRING);
        return s == null ? null : UUID.fromString(s);
    }

    static void by(org.bukkit.persistence.PersistentDataHolder h, Player p) {
        h.getPersistentDataContainer().set(BY, PersistentDataType.STRING, p.getUniqueId().toString());
    }

    // ------------------------------------------------------------------ safe ground
    /** Somewhere to stand in this column (its chunk is loaded): the surface, or in the Nether any floor. */
    private Location ground(World w, int x, int z) {
        if (bases.at(w, x, z) != null || !w.getWorldBorder().isInside(new Location(w, x, 64, z))) return null;
        int top = w.getEnvironment() == World.Environment.NETHER ? 120 : w.getHighestBlockYAt(x, z) + 1;
        int low = w.getEnvironment() == World.Environment.NETHER ? 32 : top;
        for (int y = top; y >= low; y--) {
            Block feet = w.getBlockAt(x, y, z), below = feet.getRelative(0, -1, 0);
            Location l = new Location(w, x + 0.5, y, z + 0.5);
            if (below.isSolid() && !feet.isLiquid() && feet.isPassable() && feet.getRelative(0, 1, 0).isPassable() && Warps.safe(l)) return l;
        }
        return null;
    }

    /** Tries these columns in turn until {@code want} good ones are found. */
    private void find(World w, ArrayDeque<int[]> tries, int want, List<Location> found, Runnable done) {
        int[] c = tries.poll();
        if (c == null || found.size() >= want) { done.run(); return; }
        w.getChunkAtAsync(c[0] >> 4, c[1] >> 4).thenAccept(ch -> {
            Location l = null;
            // (this column, then a few in the same chunk)
            for (int i = 0; i < 9 && l == null; i++) {
                int x = (c[0] & ~15) + (c[0] + i % 3 * 5 & 15), z = (c[1] & ~15) + (c[1] + i / 3 * 5 & 15);
                l = ground(w, x, z);
            }
            if (l != null) found.add(l);
            Bukkit.getScheduler().runTask(plugin, () -> find(w, tries, want, found, done));
        });
    }

    /** Where people come back during a raid: this far from the base block, every direction as likely. Fills the list bit by bit. */
    void around(World w, int x, int z, int min, int max, int want, List<Location> into) {
        ArrayDeque<int[]> tries = new ArrayDeque<>();
        for (int i = 0; i < want * 6; i++) {
            double turn = ThreadLocalRandom.current().nextDouble(Math.PI * 2);
            // (columns move by up to 15 blocks inside their chunk: kept off both ends)
            double d = min + 22 + ThreadLocalRandom.current().nextDouble(Math.max(1, max - min - 44));
            tries.add(new int[]{(int) Math.floor(x + Math.cos(turn) * d), (int) Math.floor(z + Math.sin(turn) * d)});
        }
        find(w, tries, want, into, () -> bases.log("spots", null, Map.of("found", into.size())));
    }

    /** Just outside this base, as near as it gets to where they are. */
    void outside(Player p, Area a, Runnable then) {
        World w = p.getWorld();
        Location at = p.getLocation();
        int x = at.getBlockX(), z = at.getBlockZ();
        List<int[]> l = new ArrayList<>();
        for (int far = 3; far <= 51; far += 12) for (int side = -32; side <= 32; side += 16) {
            l.add(new int[]{a.x() - a.r() - far, z + side});
            l.add(new int[]{a.x() + a.r() + far, z + side});
            l.add(new int[]{x + side, a.z() - a.r() - far});
            l.add(new int[]{x + side, a.z() + a.r() + far});
        }
        l.sort(java.util.Comparator.comparingDouble(c -> Math.hypot(c[0] - x, c[1] - z)));
        List<Location> found = new ArrayList<>();
        find(w, new ArrayDeque<>(l), 1, found, () -> {
            Location to = found.isEmpty() ? w.getSpawnLocation() : found.get(0);
            if (!p.isOnline() || p.isDead()) return;
            if (p.isInsideVehicle()) p.leaveVehicle();
            to.setYaw(at.getYaw());
            p.teleportAsync(to, PlayerTeleportEvent.TeleportCause.PLUGIN).thenAccept(ok -> { if (ok) then.run(); });
        });
    }
}
