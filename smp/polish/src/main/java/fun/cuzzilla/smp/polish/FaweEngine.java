package fun.cuzzilla.smp.polish;

import com.fastasyncworldedit.core.Fawe;
import com.fastasyncworldedit.core.configuration.Settings;
import com.fastasyncworldedit.core.extent.clipboard.CPUOptimizedClipboard;
import com.fastasyncworldedit.core.extent.processor.ProcessorScope;
import com.fastasyncworldedit.core.history.DiskStorageHistory;
import com.fastasyncworldedit.core.history.changeset.AbstractChangeSet;
import com.fastasyncworldedit.core.internal.exception.FaweException;
import com.fastasyncworldedit.core.limit.FaweLimit;
import com.fastasyncworldedit.core.queue.IBatchProcessor;
import com.fastasyncworldedit.core.queue.IChunk;
import com.fastasyncworldedit.core.queue.IChunkGet;
import com.fastasyncworldedit.core.queue.IChunkSet;
import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.EditSessionBuilder;
import com.sk89q.worldedit.MaxChangedBlocksException;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.extent.clipboard.BlockArrayClipboard;
import com.sk89q.worldedit.function.mask.BlockMask;
import com.sk89q.worldedit.function.mask.ExistingBlockMask;
import com.sk89q.worldedit.function.mask.Mask;
import com.sk89q.worldedit.function.mask.SolidBlockMask;
import com.sk89q.worldedit.function.operation.ChangeSetExecutor;
import com.sk89q.worldedit.function.operation.ForwardExtentCopy;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.function.pattern.Pattern;
import com.sk89q.worldedit.function.pattern.RandomPattern;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.math.Vector3;
import com.sk89q.worldedit.math.convolution.GaussianKernel;
import com.sk89q.worldedit.math.convolution.HeightMap;
import com.sk89q.worldedit.math.convolution.HeightMapFilter;
import com.sk89q.worldedit.math.transform.AffineTransform;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.regions.Region;
import com.sk89q.worldedit.session.ClipboardHolder;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockTypesCache;
import fun.cuzzilla.smp.polish.core.plot.EditCommands;
import fun.cuzzilla.smp.polish.core.plot.EditShape;
import fun.cuzzilla.smp.polish.core.plot.Hollow;
import fun.cuzzilla.smp.polish.core.plot.PlotGrid;
import fun.cuzzilla.smp.polish.core.schem.BlockBox;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * FastAsyncWorldEdit as a library, and the only class that names it (loaded only where the plugin is there). Players hold
 * no FAWE permission, command, tool or session: every edit is an EditSession made here, with one plot as the only place it
 * can write, our own limit, and block patterns built from words {@link EditCommands} has checked. What it reads is the
 * marked box ({@link PlotWorldEdit} has checked that it lies in that plot) or the player's own clipboard.
 *
 * <p><b>Never two sessions at once</b> ({@link #ONE}). FAWE's bulk edits share a small pool of threads with one queue each
 * (QueueHandler.queuePool). When two edits overlap, a thread that helps out with the second one in the middle of the first
 * resets that queue: chunks of the first are lost, and the rest of it runs with the second one's plot and undo history
 * (seen live, 2.16.3: ten edits at once, one 24 chunks short, another with a chunk too many). One at a time, each session
 * is finished to its last chunk before the next one starts.
 *
 * <p>Everything but the constructor runs on {@link PlotWorldEdit}'s worker thread; FAWE hands finished chunks to the main
 * thread itself.
 */
final class FaweEngine {
    /** Item and block data that never travels with a block: contents, books, loot, our own markers. Sign text does. */
    private static final Set<String> STRIP = Set.of("Items", "item", "Book", "RecordItem", "LootTable", "LootTableSeed", "components",
            "PublicBukkitValues", "SpawnData", "SpawnPotentials", "Command", "bees", "shared_data", "server_data", "listener");
    private static final long MAX_LOOKS = 40_000_000;
    static final int MAX_TILES = 2_000;             // blocks with data (signs, chests, banners) in one edit

    /** One command, ready to run. {@code at}: the player's block; {@code step}: the direction it named. */
    record Job(UUID who, World world, PlotGrid.Cell plot, EditCommands.Parsed cmd, BlockBox box, int[] at, EditShape.Step step,
               String mask, int limit, Clip clip) {}

    /** What the player copied, with the turns made since. Immutable: //rotate makes another one of the same blocks. */
    static final class Clip {
        private final BlockArrayClipboard blocks;
        private final com.sk89q.worldedit.math.transform.Transform turn;

        private Clip(BlockArrayClipboard blocks, com.sk89q.worldedit.math.transform.Transform turn) {
            this.blocks = blocks;
            this.turn = turn;
        }

        Clip rotate(int degrees) { return new Clip(blocks, new AffineTransform().rotateY(-degrees).combine(turn)); }

        Clip flip(EditShape.Step d) {
            return new Clip(blocks, new AffineTransform().scale(Vector3.at(d.x() != 0 ? -1 : 1, d.y() != 0 ? -1 : 1, d.z() != 0 ? -1 : 1)).combine(turn));
        }

        long volume() { return blocks.getRegion().getVolume(); }

        /** Where it lands when pasted at {@code to}. */
        BlockBox lands(BlockVector3 to) {
            Region r = blocks.getRegion();
            Vector3 a = to.toVector3().add(turn.apply(r.getMinimumPoint().subtract(blocks.getOrigin()).toVector3()));
            BlockVector3 p = a.toBlockPoint();
            BlockVector3 q = a.add(turn.apply(r.getMaximumPoint().subtract(r.getMinimumPoint()).toVector3())).toBlockPoint();
            return BlockBox.of(p.x(), p.y(), p.z(), q.x(), q.y(), q.z());
        }
    }

    /** One finished edit that can be taken back. */
    record Undo(PlotGrid.Cell plot, AbstractChangeSet changes, long blocks) {}

    /** {@code no}: a message key, and then nothing was changed. {@code cut}: part of it lay past the plot's edge. */
    record Result(String no, long changed, long charged, boolean cut, Undo undo, Clip clip, BlockBox lands) {
        static Result no(String key, long charged) { return new Result(key, 0, charged, false, null, null, null); }
    }

    /** Held from before a session is built until its last chunk and its undo file are written. */
    private static final Object ONE = new Object();

    private final Logger log;
    private final Set<String> off;

    /** @param off blocks turned off here ("minecraft:tnt"); FAWE refuses them once more by itself */
    FaweEngine(Logger log, Set<String> off) {
        this.log = log;
        this.off = off;
        Settings s = Settings.settings();
        s.HISTORY.USE_DATABASE = false;             // undo is ours, on disk, and gone when they leave
        File old = new File(Fawe.platform().getDirectory(), s.PATHS.HISTORY);
        delete(old);
    }

    private static void delete(File f) {
        File[] in = f.listFiles();
        if (in != null) for (File x : in) delete(x);
        f.delete();
    }

    static String version() { return Bukkit.getPluginManager().getPlugin("FastAsyncWorldEdit").getPluginMeta().getVersion(); }

    // ------------------------------------------------------------------ sessions
    private FaweLimit limit(long blocks) {
        FaweLimit l = new FaweLimit();
        l.MAX_ACTIONS = 1;
        l.MAX_CHANGES = new AtomicLong(blocks);
        l.MAX_CHECKS = new AtomicLong(MAX_LOOKS);
        l.MAX_FAILS = new AtomicInteger(Integer.MAX_VALUE);
        l.MAX_ITERATIONS = new AtomicInteger(10_000_000);
        l.MAX_BLOCKSTATES = new AtomicInteger(MAX_TILES);
        l.MAX_ENTITIES = new AtomicInteger(1_000);
        l.INVENTORY_MODE = 0;
        l.SPEED_REDUCTION = 0;
        l.FAST_PLACEMENT = true;
        l.CONFIRM_LARGE = false;
        l.SKIP_ENTITY_SPAWN_EVENTS = false;
        l.STRIP_NBT = STRIP;
        l.DISALLOWED_BLOCKS = off;
        return l;
    }

    private static Region region(com.sk89q.worldedit.world.World w, BlockBox b) {
        return new CuboidRegion(w, BlockVector3.at(b.x1(), b.y1(), b.z1()), BlockVector3.at(b.x2(), b.y2(), b.z2()));
    }

    /** The only way an edit starts: it can write in this one plot and nowhere else. */
    private EditSessionBuilder session(World world, PlotGrid.Cell plot, FaweLimit limit) {
        var w = BukkitAdapter.adapt(world);
        return WorldEdit.getInstance().newEditSessionBuilder().world(w).fastMode(false).checkMemory(false).combineStages(true)
                .limit(limit).allowedRegions(new Region[]{region(w, plot.box())});
    }

    /**
     * The last look at every chunk before it is written, in every session. FAWE writes the very object it shows us here
     * whatever its processors return (ChunkHolder.call), and an exception thrown here stays behind in one of its threads and
     * breaks somebody's next edit (SingleThreadQueueExtent.reset keeps the failed work). So a chunk that may not be written is
     * emptied in place, and nothing is ever thrown.
     * <ul><li>a chunk outside the plot: never. FAWE's own region check has already refused it; this one doesn't rely on that;</li>
     * <li>blocks with data (chests, signs, banners): FAWE's MAX_BLOCKSTATES only counts those that come with their data, so an
     * empty chest from "//set chest" was free;</li>
     * <li>how many blocks go in, to hold against the undo.</li></ul>
     */
    private static final class Gate implements IBatchProcessor {
        private static final boolean[] TILE = new boolean[BlockTypesCache.states.length];
        static {
            for (int i = 0; i < TILE.length; i++) TILE[i] = BlockTypesCache.states[i] != null && BlockTypesCache.states[i].getMaterial().isTile();
        }
        private final PlotGrid.Cell plot;
        private final int maxTiles;
        private final AtomicInteger tiles = new AtomicInteger(), outside = new AtomicInteger();
        private final AtomicLong written = new AtomicLong();

        Gate(PlotGrid.Cell plot, int maxTiles) {
            this.plot = plot;
            this.maxTiles = maxTiles;
        }

        boolean over() { return tiles.get() > maxTiles; }

        @Override
        public IChunkSet processSet(IChunk chunk, IChunkGet get, IChunkSet set) {
            int x = chunk.getX() << 4, z = chunk.getZ() << 4;          // plots begin and end on chunk borders
            if (x < plot.minX() || x + 15 > plot.maxX() || z < plot.minZ() || z + 15 > plot.maxZ()) {
                outside.incrementAndGet();
                set.reset();
                return set;
            }
            int data = 0, all = 0;
            for (int layer = set.getMinSectionPosition(); layer <= set.getMaxSectionPosition(); layer++) {
                char[] in = set.hasSection(layer) ? set.loadIfPresent(layer) : null;
                if (in != null) for (char c : in) if (c != BlockTypesCache.ReservedIDs.__RESERVED__) {
                    all++;
                    if (TILE[c]) data++;
                }
            }
            if (tiles.addAndGet(data) > maxTiles) set.reset();
            else written.addAndGet(all);
            return set;
        }

        @Override
        public Extent construct(Extent child) { throw new IllegalStateException("a session without a queue"); }

        @Override
        public ProcessorScope getScope() { return ProcessorScope.READING_BLOCKS; }
    }

    /**
     * After an edit that went wrong: every one of FAWE's threads forgets its queue, so nothing of it waits there for the next
     * edit. Nothing else runs in that pool while we hold {@link #ONE}; each task keeps its thread until all of them have one.
     */
    private void forgetQueues() {
        var q = Fawe.instance().getQueueHandler();
        q.unCache();
        int n = Settings.settings().QUEUE.PARALLEL_THREADS;
        var all = new java.util.concurrent.CyclicBarrier(n);
        var done = new java.util.concurrent.CountDownLatch(n);
        for (int i = 0; i < n; i++) q.getForkJoinPoolPrimary().execute(() -> {
            q.unCache();
            try {
                all.await(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException | java.util.concurrent.BrokenBarrierException | java.util.concurrent.TimeoutException e) {
                return;
            }
            done.countDown();
        });
        try {
            if (!done.await(6, java.util.concurrent.TimeUnit.SECONDS)) log.warning("plots: not every FAWE thread could be cleaned after a failed edit");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private interface Work { void on(EditSession s) throws Exception; }

    /** All of it or nothing: what a failed edit had already changed is put back. */
    private Result edit(Job j, boolean cut, Work work) {
        AbstractChangeSet changes = null;
        FaweLimit limit = limit(j.limit);
        String no = null;
        long charged = 0;
        EditSession s = null;
        Gate gate = new Gate(j.plot, MAX_TILES);
        try {
            EditSessionBuilder b = session(j.world, j.plot, limit).changeSet(true, j.who);
            s = b.build();
            changes = (AbstractChangeSet) s.getChangeSet();
            s.addProcessor(gate);
            if (!j.mask.isEmpty()) s.setMask(mask(j.mask, s));
            work.on(s);
        } catch (Throwable t) {
            no = why(t);
        }
        try {
            if (s != null) {
                s.close();
                charged = Math.clamp(s.getLimitUsed().MAX_CHANGES.get(), 0, j.limit);
            }
            if (changes != null) changes.close();
        } catch (Throwable t) {
            if (no == null) no = why(t);
        }
        if (gate.over()) no = "plot-we-too-many-tiles";
        check(gate);
        if (no != null) forgetQueues();
        if (changes == null) return Result.no(no == null ? "plot-we-failed" : no, charged);
        long n = changes.longSize();
        if (n < gate.written.get()) log.severe("plots: undo is missing " + (gate.written.get() - n) + " of " + gate.written + " blocks (" + j.cmd.name() + ")");
        Undo undo = new Undo(j.plot, changes, n);
        if (no != null) {
            if (n > 0) back(j.world, undo, false);
            forget(undo);
            return Result.no(no, charged);
        }
        if (n == 0) {
            forget(undo);
            return new Result(null, 0, charged, cut, null, null, null);
        }
        return new Result(null, n, Math.max(n, charged), cut, undo, null, null);
    }

    private String why(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof MaxChangedBlocksException) return "plot-we-too-big";
            if (c instanceof FaweException f) switch (f.getType()) {
                case MAX_CHANGES, MAX_CHECKS, MAX_ITERATIONS -> { return "plot-we-too-big"; }
                case MAX_TILES -> { return "plot-we-too-many-tiles"; }
                default -> { }
            }
        }
        log.log(Level.WARNING, "plots: an edit failed", t);
        return "plot-we-failed";
    }

    /** Takes an edit back, or makes it again. True when it went through. */
    boolean back(World world, Undo u, boolean again) {
        synchronized (ONE) { return backAlone(world, u, again); }
    }

    private boolean backAlone(World world, Undo u, boolean again) {
        FaweLimit l = limit(Long.MAX_VALUE / 2);
        l.MAX_BLOCKSTATES = new AtomicInteger(Integer.MAX_VALUE);
        l.STRIP_NBT = Set.of();                     // it was there before: chests get their things back
        Gate gate = new Gate(u.plot, Integer.MAX_VALUE);
        try (EditSession s = session(world, u.plot, l).changeSetNull().build()) {
            s.addProcessor(gate);
            u.changes.close();
            s.setBlocks(u.changes, again ? ChangeSetExecutor.Type.REDO : ChangeSetExecutor.Type.UNDO);
            return true;
        } catch (Throwable t) {
            why(t);
            forgetQueues();
            return false;
        } finally {
            check(gate);
        }
    }

    private void check(Gate gate) {
        if (gate.outside.get() > 0) log.severe("plots: FAWE wanted to write " + gate.outside + " chunks outside " + gate.plot + "; kept out");
    }

    static long onDisk(Undo u) { return u.changes instanceof DiskStorageHistory d ? d.getSizeOnDisk() : 0; }

    void forget(Undo u) {
        try {
            u.changes.close();
        } catch (IOException e) {
            log.warning("plots: could not close an undo file: " + e.getMessage());
        }
        u.changes.delete();
    }

    // ------------------------------------------------------------------ words into blocks
    /** Null when a block has no such state ("oak_stairs[facing=purple]"). */
    private static Pattern pattern(String word) {
        List<EditCommands.Part> parts = EditCommands.parts(word);
        RandomPattern all = new RandomPattern();
        for (EditCommands.Part p : parts) {
            BlockState b = BukkitAdapter.adapt(data(p));
            if (parts.size() == 1) return b;
            all.add(b, p.weight());
        }
        return all;
    }

    private static BlockData data(EditCommands.Part p) {
        return Bukkit.createBlockData("minecraft:" + p.name() + (p.states().isEmpty() ? "" : "[" + p.states() + "]"));
    }

    /** Main thread, before anything starts: does every block of it exist with these states? */
    static boolean real(String word) {
        try {
            for (EditCommands.Part p : EditCommands.parts(word)) if (p.tag() ? tag(p) == null : data(p) == null) return false;
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static Tag<Material> tag(EditCommands.Part p) { return Bukkit.getTag(Tag.REGISTRY_BLOCKS, NamespacedKey.minecraft(p.name()), Material.class); }

    /** Every block state the words mean. */
    private static Predicate<BlockState> matches(String word) {
        if (word.startsWith("!")) return matches(word.substring(1)).negate();
        switch (word) {
            case "#air": return b -> b.getBlockType().getMaterial().isAir();
            case "#existing": return b -> !b.getBlockType().getMaterial().isAir();
            case "#solid": return b -> b.getBlockType().getMaterial().isMovementBlocker();
            default:
        }
        Predicate<BlockState> any = b -> false;
        for (EditCommands.Part p : EditCommands.parts(word)) {
            if (p.tag()) {
                Set<String> ids = tag(p).getValues().stream().map(m -> m.getKey().toString()).collect(Collectors.toSet());
                any = any.or(b -> ids.contains(b.getBlockType().id()));
            } else {
                String id = "minecraft:" + p.name();
                List<String> states = p.states().isEmpty() ? List.of() : List.of(p.states().split(","));
                any = any.or(b -> {
                    if (!b.getBlockType().id().equals(id)) return false;
                    if (states.isEmpty()) return true;
                    String s = b.getAsString();
                    List<String> has = List.of(s.substring(s.indexOf('[') + 1, s.endsWith("]") ? s.length() - 1 : s.length()).split(","));
                    return has.containsAll(states);
                });
            }
        }
        return any;
    }

    private static Mask mask(String word, EditSession s) { return new BlockMask(s).add(matches(word)); }

    // ------------------------------------------------------------------ the commands
    Result run(Job j) {
        synchronized (ONE) { return runAlone(j); }
    }

    private Result runAlone(Job j) {
        List<String> a = j.cmd.args();
        Set<Character> flags = j.cmd.flags();
        BlockVector3 at = BlockVector3.at(j.at[0], j.at[1], j.at[2]);
        var w = BukkitAdapter.adapt(j.world);
        Region box = j.box == null ? null : region(w, j.box);
        BlockVector3 step = j.step == null ? null : BlockVector3.at(j.step.x(), j.step.y(), j.step.z());
        switch (j.cmd.name()) {
            case "/set": return edit(j, false, s -> s.setBlocks(box, pattern(a.get(0))));
            case "/replace": return edit(j, false, s -> replace(s, box, mask(a.get(0), s), pattern(a.get(1))));
            case "/walls": return edit(j, false, s -> s.makeCuboidWalls(box, pattern(a.get(0))));
            case "/faces": return edit(j, false, s -> s.makeCuboidFaces(box, pattern(a.get(0))));
            case "/overlay": return edit(j, false, s -> s.overlayCuboidBlocks(box, pattern(a.get(0))));
            case "/hollow": return edit(j, false, s -> hollow(s, j.box, j.cmd.count(0, 1), pattern(or(a.get(1), "air"))));
            case "/smooth": return edit(j, false, s -> new HeightMap(s, box).applyFilter(new HeightMapFilter(new GaussianKernel(5, 1.0)), j.cmd.count(0, 1)));
            case "/move": return edit(j, false, s -> s.moveRegion(box, step, j.cmd.count(0, 1), false, false,
                    flags.contains('a') ? new ExistingBlockMask(s) : null, pattern(or(a.get(2), "air"))));
            case "/stack": return edit(j, false, s -> s.stackCuboidRegion(box, step, j.cmd.count(0, 1), false, false,
                    flags.contains('a') ? new ExistingBlockMask(s) : null));
            case "/copy": return copy(j, box, at);
            case "/cut": {
                Result c = copy(j, box, at);
                if (c.no != null) return c;
                Result r = edit(j, false, s -> s.setBlocks(box, pattern(or(a.get(0), "air"))));
                return r.no != null ? r : new Result(null, r.changed, r.charged, false, r.undo, c.clip, null);
            }
            case "/paste": {
                BlockVector3 to = flags.contains('o') ? j.clip.blocks.getOrigin() : at;
                BlockBox lands = j.clip.lands(to);
                Result r = edit(j, !j.plot.box().contains(lands), s -> {
                    ClipboardHolder h = new ClipboardHolder(j.clip.blocks);
                    h.setTransform(j.clip.turn);
                    Operations.complete(h.createPaste(s).to(to).ignoreAirBlocks(flags.contains('a')).copyEntities(false).copyBiomes(false).build());
                });
                return new Result(r.no, r.changed, r.charged, r.cut, r.undo, null, lands);
            }
            case "/cyl", "/hcyl": {
                double[] r = radii(a.get(1));
                int h = j.cmd.count(2, 1);
                boolean hollow = j.cmd.name().equals("/hcyl") || flags.contains('h');
                return edit(j, past(j, r[0], 0, h, r[r.length - 1]), s -> s.makeCylinder(at, pattern(a.get(0)), r[0], r[r.length - 1], h, !hollow));
            }
            case "/sphere", "/hsphere": {
                double[] r = radii(a.get(1));
                double rx = r[0], ry = r[r.length > 1 ? 1 : 0], rz = r[r.length - 1];
                boolean hollow = j.cmd.name().equals("/hsphere") || flags.contains('h');
                BlockVector3 c = flags.contains('r') ? at.add(0, (int) ry, 0) : at;
                return edit(j, past(j, rx, 0, 0, rz), s -> s.makeSphere(c, pattern(a.get(0)), rx, ry, rz, !hollow));
            }
            case "/pyramid", "/hpyramid": {
                int n = j.cmd.count(1, 1);
                boolean hollow = j.cmd.name().equals("/hpyramid") || flags.contains('h');
                return edit(j, past(j, n - 1, 0, n, n - 1), s -> s.makePyramid(at, pattern(a.get(0)), n, !hollow));
            }
            case "brush": {
                double r = a.get(2).isEmpty() ? 2 : radii(a.get(2))[0];
                boolean hollow = flags.contains('h');
                return edit(j, past(j, r, 0, 0, r), s -> {
                    if (a.get(0).equals("sphere")) s.makeSphere(at, pattern(a.get(1)), r, !hollow);
                    else s.makeCylinder(at, pattern(a.get(1)), r, j.cmd.count(3, 1), !hollow);
                });
            }
            default: throw new IllegalStateException("no such edit: " + j.cmd.name());
        }
    }

    private static String or(String s, String otherwise) { return s.isEmpty() ? otherwise : s; }

    private static double[] radii(String w) {
        String[] f = w.split(",");
        double[] r = new double[f.length];
        for (int i = 0; i < r.length; i++) r[i] = Math.max(0, Double.parseDouble(f[i]));
        return r;
    }

    private static boolean past(Job j, double rx, int down, int up, double rz) {
        int x = (int) Math.ceil(rx), z = (int) Math.ceil(rz);
        PlotGrid.Cell p = j.plot;
        return j.at[0] - x < p.minX() || j.at[0] + x > p.maxX() || j.at[2] - z < p.minZ() || j.at[2] + z > p.maxZ()
                || j.at[1] - down < PlotGrid.MIN_Y || j.at[1] + up > PlotGrid.MAX_Y + 1;
    }

    /** Counts what it changes, not what it looks at (EditSession.replaceBlocks charges the whole box). */
    private static void replace(EditSession s, Region box, Mask from, Pattern to) throws Exception {
        for (BlockVector3 p : box) if (from.test(p)) to.apply(s, p, p);
    }

    private static void hollow(EditSession s, BlockBox b, int thickness, Pattern to) throws Exception {
        Mask solid = new SolidBlockMask(s);
        Hollow.inside((int) b.sizeX(), (int) b.sizeY(), (int) b.sizeZ(), thickness, (x, y, z) -> solid.test(BlockVector3.at(b.x1() + x, b.y1() + y, b.z1() + z)),
                (x, y, z) -> {
                    BlockVector3 p = BlockVector3.at(b.x1() + x, b.y1() + y, b.z1() + z);
                    to.apply(s, p, p);
                });
    }

    private Result copy(Job j, Region box, BlockVector3 at) {
        try (EditSession s = session(j.world, j.plot, limit(0)).changeSetNull().build()) {
            BlockArrayClipboard c = new BlockArrayClipboard(box, new CPUOptimizedClipboard(box));
            c.setOrigin(at);
            ForwardExtentCopy copy = new ForwardExtentCopy(s, box, c, box.getMinimumPoint());
            copy.setCopyingEntities(false);
            copy.setCopyingBiomes(false);
            Operations.complete(copy);
            return new Result(null, box.getVolume(), 0, false, null, new Clip(c, new com.sk89q.worldedit.math.transform.Identity()), null);
        } catch (Throwable t) {
            forgetQueues();
            return Result.no(why(t), 0);
        }
    }

    /** The whole plot back to grass. No undo: whoever wants that saves the build first. */
    boolean clear(World world, PlotGrid.Cell c) {
        synchronized (ONE) { return clearAlone(world, c); }
    }

    private boolean clearAlone(World world, PlotGrid.Cell c) {
        FaweLimit l = limit(Long.MAX_VALUE / 2);
        var w = BukkitAdapter.adapt(world);
        Gate gate = new Gate(c, Integer.MAX_VALUE);
        try (EditSession s = session(world, c, l).changeSetNull().build()) {
            s.addProcessor(gate);
            layer(s, w, c, PlotGrid.MIN_Y, PlotGrid.MIN_Y, "bedrock");
            layer(s, w, c, PlotGrid.MIN_Y + 1, PlotGrid.GROUND_Y - 4, "stone");
            layer(s, w, c, PlotGrid.GROUND_Y - 3, PlotGrid.GROUND_Y - 1, "dirt");
            layer(s, w, c, PlotGrid.GROUND_Y, PlotGrid.GROUND_Y, "grass_block");
            layer(s, w, c, PlotGrid.GROUND_Y + 1, PlotGrid.MAX_Y, "air");
            return true;
        } catch (Throwable t) {
            why(t);
            forgetQueues();
            return false;
        } finally {
            check(gate);
        }
    }

    private static void layer(EditSession s, com.sk89q.worldedit.world.World w, PlotGrid.Cell c, int y1, int y2, String block) throws Exception {
        s.setBlocks(region(w, new BlockBox(c.minX(), y1, c.minZ(), c.maxX(), y2, c.maxZ())), pattern(block));
    }
}
