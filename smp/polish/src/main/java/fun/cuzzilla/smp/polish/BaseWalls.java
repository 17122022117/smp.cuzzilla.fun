package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.BaseBook.Base;
import fun.cuzzilla.smp.polish.core.SiegeLog;
import fun.cuzzilla.smp.polish.core.SiegeLog.At;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.world.WorldSaveEvent;

/**
 * The blocks a raid took out of a base, and putting them back exactly as they were (docs/BASE-PROTECTION.md § 2). One file per base
 * (raids/&lt;owner&gt;.log, format in core/SiegeLog): the line is in the file before the block changes, so a server that is killed
 * in the middle puts everything back at the next start, whichever chunks it had saved. The file reaches the disk itself
 * within a moment (its own thread) and at the latest before a world is saved, so a power cut can't leave a saved hole
 * without its line. It is thrown away once the world was saved after the repair; whatever its owner changes until then is
 * taken off the list first.
 */
final class BaseWalls implements Listener {
    /** One base's list. {@code was}: how every block was; {@code open}: those that aren't back yet. */
    private static final class Log {
        final UUID owner;
        final Base base;
        final File file;
        FileChannel ch;
        final Map<At, String> was = new LinkedHashMap<>();
        final Set<At> open = new HashSet<>();
        int lines;
        boolean raid, restoring, unforced;
        long doneAt, longest;                                            // (longest: the longest batch of the repair, ns)
        int saves;
        Log(UUID owner, Base base, File file) { this.owner = owner; this.base = base; this.file = file; }
    }

    private final SmpPolish plugin;
    private final Bases bases;
    private final File dir;
    private final Map<UUID, Log> logs = new HashMap<>();
    private final ExecutorService disk = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "smp-raid-log");
        t.setDaemon(true);
        return t;
    });

    BaseWalls(SmpPolish plugin, Bases bases) {
        this.plugin = plugin;
        this.bases = bases;
        this.dir = new File(plugin.getDataFolder(), "raids");
        Bukkit.getScheduler().runTaskTimer(plugin, this::force, 2, 2);
        Bukkit.getScheduler().runTaskTimer(plugin, this::stuck, 100, 100);
    }

    // ------------------------------------------------------------------ the raid's side
    /** A raid begins. False: the file can't be written, so there is no raid. */
    boolean open(UUID owner, Base base) {
        Log l = logs.get(owner);
        if (l != null && l.restoring) return false;
        if (l != null && l.base.equals(base)) {                          // (the last raid's list isn't thrown away yet: it goes on)
            l.raid = true;
            l.doneAt = 0;
            l.saves = 0;
            return true;
        }
        if (l != null) drop(l);
        l = new Log(owner, base, new File(dir, owner + ".log"));
        try {
            Files.createDirectories(dir.toPath());
            l.ch = FileChannel.open(l.file.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            put(l, SiegeLog.head(new SiegeLog.Head(owner, base.world(), base.x(), base.y(), base.z(), base.since())));
            l.ch.force(true);
        } catch (IOException e) {
            plugin.getLogger().severe("raids: can't write " + l.file + ": " + e);
            close(l);
            return false;
        }
        l.raid = true;
        logs.put(owner, l);
        return true;
    }

    private static void put(Log l, String s) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(s.getBytes(StandardCharsets.UTF_8));
        while (b.hasRemaining()) l.ch.write(b);
        l.lines++;
        l.unforced = true;
    }

    /** This block is about to change. False: it must not (the disk is full, or the list is as long as it may get). */
    boolean was(UUID owner, Block b, BlockData data) {
        Log l = logs.get(owner);
        if (l == null || !l.raid) return false;
        At a = at(b);
        if (!l.was.containsKey(a)) {
            if (l.lines >= bases.cfg("raid.max-blocks", 20000)) return false;
            try {
                put(l, SiegeLog.was(a, data.getAsString()));
            } catch (IOException e) {
                plugin.getLogger().severe("raids: can't write " + l.file + ": " + e);
                return false;
            }
            l.was.put(a, data.getAsString());
        }
        l.open.add(a);
        return true;
    }

    /** A raider changed this block and it isn't back yet. */
    boolean open(UUID owner, Block b) {
        Log l = logs.get(owner);
        return l != null && !l.open.isEmpty() && l.open.contains(at(b));
    }

    /** ... or one of its six neighbours. */
    boolean near(UUID owner, Block b) {
        Log l = logs.get(owner);
        if (l == null || l.open.isEmpty()) return false;
        int x = b.getX(), y = b.getY(), z = b.getZ();
        return l.open.contains(new At(x, y, z)) || l.open.contains(new At(x + 1, y, z)) || l.open.contains(new At(x - 1, y, z)) || l.open.contains(new At(x, y + 1, z))
                || l.open.contains(new At(x, y - 1, z)) || l.open.contains(new At(x, y, z + 1)) || l.open.contains(new At(x, y, z - 1));
    }

    /** What stood here before the raid, while it isn't back. */
    BlockData original(UUID owner, Block b) {
        Log l = logs.get(owner);
        return l == null || !l.open.contains(at(b)) ? null : data(l.was.get(at(b)));
    }

    /** The owner's side put the wall back here. */
    void back(UUID owner, Block b) {
        Log l = logs.get(owner);
        BlockData d = original(owner, b);
        if (d == null) return;
        b.setBlockData(d, false);
        l.open.remove(at(b));
        lift(b.getWorld(), List.of(at(b)));
    }

    /** The owner's side built here: from now on it's theirs again. */
    void forget(UUID owner, Block b) {
        Log l = logs.get(owner);
        At a = at(b);
        if (l == null || !l.was.containsKey(a)) return;
        try {
            put(l, SiegeLog.forget(a));
        } catch (IOException e) {
            plugin.getLogger().severe("raids: can't write " + l.file + ": " + e);
        }
        l.was.remove(a);
        l.open.remove(a);
    }

    boolean raid(UUID owner) { Log l = logs.get(owner); return l != null && l.raid; }
    boolean restoring(UUID owner) { Log l = logs.get(owner); return l != null && l.restoring; }
    int dug(UUID owner) { Log l = logs.get(owner); return l == null ? 0 : l.open.size(); }

    private static At at(Block b) { return new At(b.getX(), b.getY(), b.getZ()); }

    private BlockData data(String s) {
        try {
            return Bukkit.createBlockData(s);
        } catch (IllegalArgumentException e) {
            plugin.getLogger().severe("raids: no such block any more: " + s);
            return null;
        }
    }

    // ------------------------------------------------------------------ putting it back
    /** The base fell, or isn't there any more: nothing comes back. */
    void discard(UUID owner) { Log l = logs.get(owner); if (l != null) drop(l); }

    /** The raid is over and the base stands: everything comes back, a few blocks a tick, chunk by chunk. */
    void restore(UUID owner) {
        Log l = logs.get(owner);
        if (l == null) return;
        l.raid = false;
        World w = Bukkit.getWorld(l.base.world());
        if (w == null || l.restoring) return;
        l.restoring = true;
        Map<Long, ArrayDeque<At>> by = new LinkedHashMap<>();
        for (At a : l.was.keySet()) if (l.open.contains(a)) by.computeIfAbsent(((long) (a.x() >> 4)) << 32 | (a.z() >> 4) & 0xffffffffL, k -> new ArrayDeque<>()).add(a);
        chunks(l, w, new ArrayDeque<>(by.values()));
    }

    private void chunks(Log l, World w, ArrayDeque<ArrayDeque<At>> left) {
        if (logs.get(l.owner) != l) return;
        ArrayDeque<At> c = left.poll();
        if (c == null) {
            l.restoring = false;
            l.doneAt = bases.now();
            l.saves = 0;
            bases.log("restored", null, Map.of("owner", bases.book().get(l.owner).name(), "left", l.open.size(), "longest-us", l.longest / 1000));
            return;
        }
        w.getChunkAtAsync(c.peek().x() >> 4, c.peek().z() >> 4).thenAccept(ch -> {
            ch.addPluginChunkTicket(plugin);
            Bukkit.getScheduler().runTaskTimer(plugin, t -> {
                if (logs.get(l.owner) == l) {
                    long t0 = System.nanoTime();
                    batch(l, w, c, bases.cfg("raid.restore-per-tick", 200));
                    l.longest = Math.max(l.longest, System.nanoTime() - t0);
                    if (!c.isEmpty()) return;
                }
                t.cancel();
                ch.removePluginChunkTicket(plugin);
                chunks(l, w, left);
            }, 1, 1);
        });
    }

    private void batch(Log l, World w, ArrayDeque<At> c, int most) {
        List<At> done = new ArrayList<>();
        for (int i = 0; i < most && !c.isEmpty(); i++) {
            At a = c.poll();
            if (!l.open.contains(a)) continue;                           // (put back or built on meanwhile)
            Block b = w.getBlockAt(a.x(), a.y(), a.z());
            // a grave (or anything else that holds things) got into the hole: the wall waits until it is gone
            if (b.getState(false) instanceof TileState) continue;
            BlockData d = data(l.was.get(a));
            if (d != null) b.setBlockData(d, false);
            l.open.remove(a);
            done.add(a);
        }
        lift(w, done);
    }

    /** Whoever stands where a block just came back goes up to the first free spot. */
    private static void lift(World w, List<At> done) {
        if (done.isEmpty()) return;
        int x1 = Integer.MAX_VALUE, y1 = x1, z1 = x1, x2 = Integer.MIN_VALUE, y2 = x2, z2 = x2;
        Set<At> set = new HashSet<>(done);
        for (At a : done) {
            x1 = Math.min(x1, a.x()); y1 = Math.min(y1, a.y()); z1 = Math.min(z1, a.z());
            x2 = Math.max(x2, a.x()); y2 = Math.max(y2, a.y()); z2 = Math.max(z2, a.z());
        }
        for (LivingEntity e : w.getNearbyEntitiesByType(LivingEntity.class, new Location(w, (x1 + x2 + 1) / 2.0, (y1 + y2 + 1) / 2.0, (z1 + z2 + 1) / 2.0),
                (x2 - x1) / 2.0 + 2, (y2 - y1) / 2.0 + 3, (z2 - z1) / 2.0 + 2)) {
            Block feet = e.getLocation().getBlock();
            boolean in = false;
            for (int i = 0; i < Math.ceil(e.getHeight()); i++) {
                Block b = feet.getRelative(0, i, 0);
                in |= set.contains(at(b)) && !b.isPassable();
            }
            if (!in) continue;
            for (Block b = feet; b.getY() < w.getMaxHeight(); b = b.getRelative(0, 1, 0))
                if (b.isPassable() && b.getRelative(0, 1, 0).isPassable()) {
                    Location to = e.getLocation();
                    to.setY(b.getY());
                    e.teleport(to);
                    break;
                }
        }
    }

    /** Holes something stood in: looked at again. */
    private void stuck() {
        for (Log l : List.copyOf(logs.values())) if (!l.raid && !l.restoring && !l.open.isEmpty()) restore(l.owner);
    }

    // ------------------------------------------------------------------ after the raid: what its owner changes is theirs
    boolean idle() { return logs.isEmpty(); }

    private void changed(Block b) {
        Bases.Found f = bases.at(b);
        Log l = f == null ? null : logs.get(f.owner());
        if (l == null) return;
        At a = at(b);
        if (l.was.containsKey(a) && !l.open.contains(a)) forget(f.owner(), b);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) void onBreak(BlockBreakEvent e) {
        if (idle()) return;
        changed(e.getBlock());
        Block o = BaseRaids.half(e.getBlock());                          // (a door goes as a whole)
        if (o != null) changed(o);
    }
    // what falls off or is washed away with it has dropped: not a second time out of the list
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) void onPopOff(com.destroystokyo.paper.event.block.BlockDestroyEvent e) { if (!idle()) changed(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) void onFlow(org.bukkit.event.block.BlockFromToEvent e) { if (!idle()) changed(e.getToBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) void onPlace(BlockPlaceEvent e) { if (!idle()) changed(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) void onBurn(BlockBurnEvent e) { if (!idle()) changed(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) void onBoom(EntityExplodeEvent e) { if (!idle()) e.blockList().forEach(this::changed); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) void onBoom(BlockExplodeEvent e) { if (!idle()) e.blockList().forEach(this::changed); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) void onEntity(EntityChangeBlockEvent e) { if (!idle()) changed(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) void onPush(BlockPistonExtendEvent e) { if (!idle()) moved(e.getBlocks(), e.getDirection()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) void onPull(BlockPistonRetractEvent e) {
        if (idle()) return;
        moved(e.getBlocks(), e.getDirection());
        moved(e.getBlocks(), e.getDirection().getOppositeFace());
    }

    private void moved(List<Block> l, org.bukkit.block.BlockFace d) {
        for (Block b : l) {
            changed(b);
            changed(b.getRelative(d));
        }
    }

    // ------------------------------------------------------------------ the files
    private void force() {
        for (Log l : logs.values()) if (l.unforced && l.ch != null) {
            l.unforced = false;
            FileChannel ch = l.ch;
            disk.execute(() -> {
                try {
                    ch.force(false);
                } catch (IOException ignored) {
                    // (closed: thrown away meanwhile; a real error shows at the next write)
                }
            });
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onSave(WorldSaveEvent e) {
        for (Log l : List.copyOf(logs.values())) {
            if (!l.base.world().equals(e.getWorld().getName())) continue;
            if (l.unforced && l.ch != null) {
                try {
                    l.ch.force(false);
                    l.unforced = false;
                } catch (IOException x) {
                    plugin.getLogger().severe("raids: " + l.file + ": " + x);
                }
            }
            // (the event comes before the chunks are written, and they are written over some time: the second one after ten minutes)
            if (l.doneAt != 0 && l.open.isEmpty() && e.getWorld().isAutoSave() && ++l.saves >= 2 && bases.now() - l.doneAt >= bases.cfg("raid.keep-list-minutes", 10) * 60_000L) drop(l);
        }
    }

    private void drop(Log l) {
        logs.remove(l.owner, l);
        close(l);
        if (l.file.exists() && !l.file.delete()) plugin.getLogger().warning("raids: can't delete " + l.file);
    }

    private static void close(Log l) {
        try {
            if (l.ch != null) l.ch.close();
        } catch (IOException ignored) {
            // nothing left to lose: every line was written when it was made
        }
        l.ch = null;
    }

    /** At start: whatever a raid had open when the server stopped comes back, unless that base is gone. */
    void load() {
        File[] all = dir.listFiles((d, n) -> n.endsWith(".log"));
        if (all != null) for (File f : all) {
            try {
                SiegeLog.Read r = SiegeLog.read(Files.readString(f.toPath()));
                Base b = r.head() == null ? null : bases.baseOf(r.head().owner());
                if (b == null || !b.world().equals(r.head().world()) || b.x() != r.head().x() || b.y() != r.head().y() || b.z() != r.head().z() || b.since() != r.head().since()) {
                    Files.delete(f.toPath());                            // (no such base any more: open to all, nothing comes back)
                    continue;
                }
                if (r.broken() > 0) plugin.relay().admin("raids: " + r.broken() + " unreadable lines in " + f.getName());
                Log l = new Log(r.head().owner(), b, f);
                l.ch = FileChannel.open(f.toPath(), StandardOpenOption.WRITE);
                l.ch.truncate(whole(Files.readAllBytes(f.toPath())));     // (a line cut off by the kill: its block hadn't changed yet)
                l.ch.position(l.ch.size());
                l.was.putAll(r.blocks());
                l.open.addAll(r.blocks().keySet());
                l.lines = l.was.size();
                logs.put(l.owner, l);
                Bukkit.getScheduler().runTask(plugin, () -> restore(l.owner));
                bases.log("raid-log", null, Map.of("owner", bases.book().get(l.owner).name(), "blocks", l.open.size()));
            } catch (IOException e) {
                plugin.getLogger().severe("raids: can't read " + f + ": " + e);
                plugin.relay().admin("raids: can't read " + f.getName() + ": blocks of a raid may be missing");
            }
        }
    }

    /** How much of it is whole lines. */
    private static int whole(byte[] b) {
        int n = b.length;
        while (n > 0 && b[n - 1] != '\n') n--;
        return n;
    }

    void reset() { List.copyOf(logs.values()).forEach(this::drop); }

    /** A clean stop: the files stay, the next start puts back what is still open. */
    void shutdown() {
        for (Log l : logs.values()) close(l);
        disk.shutdown();
    }
}
