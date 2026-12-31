package fun.cuzzilla.smp.polish;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import fun.cuzzilla.smp.polish.core.race.BuiltTrack;
import fun.cuzzilla.smp.polish.core.race.RefLaps;
import fun.cuzzilla.smp.polish.core.race.TrackBuild;
import fun.cuzzilla.smp.polish.core.race.TrackCourse;
import fun.cuzzilla.smp.polish.core.race.TrackSlots;
import fun.cuzzilla.smp.polish.core.race.TrackSpec;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Lightable;

/**
 * The tracks in the racing server's void world (docs/RACING-PLAN.md § Server layout, § Track file): every
 * {@code tracks/<id>.yml} (directory {@code SMP_RACE_TRACKS}, else the plugin's own {@code tracks/}) built by
 * core.race.TrackBuild, {@code race.instances} copies each (copy 0 races, the others are private time-trial copies), each
 * track in its own slot (core.race.TrackSlots). The world keeps what was built: a stamp file in the data folder says
 * which layout (BuiltTrack.hash) each copy holds, and only a copy whose layout changed is rebuilt: the old layout's
 * blocks are cleared exactly (its YAML is kept beside the stamp), then the new one is placed, a few milliseconds of
 * every tick so the server never stalls. A track is offered in the menu once all its copies are built.
 */
final class RaceWorld {
    /** One track on this server. */
    static final class Track {
        final String id, name;
        final BuiltTrack built;
        final RefLaps ref;
        final int slot;
        final String yaml;
        final int[] bounds;
        final List<int[]> offsets = new ArrayList<>();
        final List<TrackCourse> courses = new ArrayList<>();
        /** What its card in the race menu says. */
        fun.cuzzilla.smp.polish.core.race.TrackCard card = fun.cuzzilla.smp.polish.core.race.TrackCard.PLAIN;
        /** The laps the medals are measured by (keys.json: the quickest ones found with a keyboard's keys). */
        RefLaps keys;
        boolean ready;

        Track(BuiltTrack built, RefLaps ref, int slot, String yaml, int copies) {
            this.id = built.spec.id;
            this.name = built.spec.name;
            this.built = built;
            this.ref = ref;
            this.keys = RefLaps.none(id);
            this.slot = slot;
            this.yaml = yaml;
            this.bounds = built.bounds();
            for (int c = 0; c < copies; c++) {
                int[] o = TrackSlots.offset(slot, c, bounds);
                offsets.add(o);
                courses.add(new TrackCourse(built, o[0], o[1], o[2]));
            }
        }

        int copies() {
            return offsets.size();
        }

        boolean circuit() {
            return built.spec.kind == TrackSpec.Kind.CIRCUIT;
        }

        /** A drift map: its cars drift (docs/DRIFT-PLAN.md). */
        boolean drift() {
            return built.spec.drift;
        }

        boolean proving() {
            return built.spec.kind == TrackSpec.Kind.PROVING;
        }

        /** A pose of the track's own coordinates in one copy, in world coordinates. */
        BuiltTrack.Pose world(int copy, BuiltTrack.Pose p) {
            int[] o = offsets.get(copy);
            return new BuiltTrack.Pose(p.x() + o[0], p.y() + o[1], p.z() + o[2], p.yaw());
        }

        /** World x/z of one copy back to the track's own (for the cell map and traces). */
        double localX(int copy, double x) {
            return x - offsets.get(copy)[0];
        }

        double localY(int copy, double y) {
            return y - offsets.get(copy)[1];
        }

        double localZ(int copy, double z) {
            return z - offsets.get(copy)[2];
        }
    }

    static final String STAMP = "race-built.json";
    static final String KEPT = "race-built";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final SmpPolish plugin;
    private final Map<String, Track> tracks = new LinkedHashMap<>();
    private World world;
    private Stamp stamp = new Stamp();
    /** Blocks still to place or clear: (world, x, y, z, block data or null = air), consumed a few ms per tick. */
    private final ArrayDeque<Runnable> work = new ArrayDeque<>();
    private final List<Runnable> whenDone = new ArrayList<>();
    private int task = -1;
    private long placed;

    static final class Stamp {
        Map<String, Integer> slots = new TreeMap<>();
        /** "id#copy" → the layout hash that copy holds. */
        Map<String, String> built = new TreeMap<>();
    }

    RaceWorld(SmpPolish plugin) {
        this.plugin = plugin;
    }

    Map<String, Track> tracks() {
        return tracks;
    }

    Track track(String id) {
        return id == null ? null : tracks.get(id);
    }

    World world() {
        return world;
    }

    /** Every track built and ready (the menu offers only ready tracks). */
    boolean allReady() {
        return task == -1;
    }

    static Path dir(SmpPolish plugin) {
        String env = System.getenv("SMP_RACE_TRACKS");
        if (env != null && !env.isBlank()) return Path.of(env);
        return new File(plugin.getDataFolder(), "tracks").toPath();
    }

    /** Reads every track file (the drift maps only with {@code drift}: config race.drift-trial; those in {@code off} not at all: race.tracks-off), then queues what has to be built in {@code w}. Main thread, once. */
    void load(World w, int copies, boolean drift, List<String> off) {
        this.world = w;
        Path dir = dir(plugin);
        File stampFile = new File(plugin.getDataFolder(), STAMP);
        if (stampFile.isFile()) {
            try {
                Stamp s = GSON.fromJson(Files.readString(stampFile.toPath(), StandardCharsets.UTF_8), Stamp.class);
                if (s != null && s.slots != null && s.built != null) stamp = s;
            } catch (IOException | RuntimeException e) {
                plugin.getLogger().warning("race: the build stamp was unreadable (" + e.getMessage() + "): every track is rebuilt");
            }
        }
        Map<String, BuiltTrack> built = new LinkedHashMap<>();
        Map<String, String> yaml = new LinkedHashMap<>();
        Map<String, RefLaps> refs = new LinkedHashMap<>(), keys = new LinkedHashMap<>();
        Map<String, fun.cuzzilla.smp.polish.core.race.TrackCard> cards = new TreeMap<>();
        List<Path> files = new ArrayList<>();
        if (Files.isDirectory(dir)) {
            try (var s = Files.list(dir)) {
                files.addAll(s.filter(p -> p.getFileName().toString().endsWith(".yml")).sorted().toList());
            } catch (IOException e) {
                plugin.getLogger().warning("race: can't list " + dir + ": " + e.getMessage());
            }
        } else {
            plugin.getLogger().warning("race: no track directory at " + dir);
        }
        for (Path f : files) {
            if (off.contains(f.getFileName().toString().replace(".yml", ""))) {
                plugin.getLogger().info("race: track " + f.getFileName() + " is switched off (race.tracks-off)");
                continue;
            }
            try {
                String text = Files.readString(f, StandardCharsets.UTF_8);
                TrackSpec spec = TrackSpec.parse(text, f.getFileName().toString());
                if (spec.drift && !drift) continue;
                BuiltTrack t = TrackBuild.build(spec);
                String big = TrackSlots.tooBig(t.bounds());
                if (big != null) throw new IllegalArgumentException(big);
                built.put(t.spec.id, t);
                yaml.put(t.spec.id, text);
                refs.put(t.spec.id, laps(f, t, ".ref.json", "no track-limits times or reference line until TrackLapTest rewrites it"));
                keys.put(t.spec.id, laps(f, t, ".keys.json", "no medals until KeyLap -Dkeep rewrites it"));
                Path card = f.resolveSibling(t.spec.id + ".card.json");
                if (Files.isRegularFile(card)) {
                    try {
                        cards.put(t.spec.id, fun.cuzzilla.smp.polish.core.race.TrackCard.parse(Files.readString(card, StandardCharsets.UTF_8)));
                    } catch (RuntimeException e) {
                        plugin.getLogger().warning("race: " + card.getFileName() + " unreadable: " + e.getMessage());
                    }
                }
            } catch (IOException | RuntimeException e) {
                plugin.getLogger().warning("race: track " + f.getFileName() + " left out: " + e.getMessage());
            }
        }
        Map<String, Boolean> isLong = new LinkedHashMap<>();
        built.forEach((id, t) -> isLong.put(id, TrackSlots.isLong(t.bounds())));
        Map<String, Integer> slots = TrackSlots.assign(stamp.slots, isLong);
        // a slot that changes hands (a track gone, its slot reused) is cleared by its old track's kept YAML first
        Map<Integer, String> oldBySlot = new TreeMap<>();
        stamp.slots.forEach((id, s) -> oldBySlot.put(s, id));
        for (var e : built.entrySet()) {
            String id = e.getKey();
            Track t = new Track(e.getValue(), refs.get(id), slots.get(id), yaml.get(id), copies);
            t.card = cards.getOrDefault(id, t.card);
            t.keys = keys.getOrDefault(id, t.keys);
            tracks.put(id, t);
            String oldOwner = oldBySlot.get(t.slot);
            boolean allSame = true;
            for (int c = 0; c < copies; c++) {
                String key = id + "#" + c;
                String have = stamp.built.get(key);
                if (!t.built.hash().equals(have) || !id.equals(oldOwner)) {
                    allSame = false;
                    queueCopy(t, c, oldOwner);
                }
            }
            if (allSame) {
                t.ready = true;
                t.built.dropBlocks();
            }
        }
        // slots that tracks left (gone, or in a slot of the other kind now): cleared too, and forgotten
        for (var e : stamp.slots.entrySet())
            if (!e.getValue().equals(slots.get(e.getKey())) && !slots.containsValue(e.getValue())) queueClear(e.getKey(), e.getValue(), copies);
        stamp.slots = new TreeMap<>(slots);
        stamp.built.keySet().removeIf(k -> !tracks.containsKey(k.substring(0, k.lastIndexOf('#'))));
        if (!work.isEmpty()) {
            plugin.getLogger().info("race: building " + work.size() + " track copies into the world");
            task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1, 1).getTaskId();
        } else {
            saveStamp();
        }
        for (Track t : tracks.values())
            plugin.getLogger().info("race: track " + t.id + " (" + t.built.spec.kind.name().toLowerCase(java.util.Locale.ROOT) + ", "
                    + Math.round(t.built.length) + " blocks, slot " + t.slot + ", " + copies + " copies" + (t.ready ? ", built" : ", to build")
                    + (t.ref.matches(t.built) ? ", reference laps for " + t.ref.cars.keySet() : ", no reference") + ")");
    }

    /** Runs once every queued copy is built (now if nothing is queued). */
    /** The track's lap file with this ending; none where there isn't one, it can't be read or it is for another layout ({@code without}: what is missing then). */
    private RefLaps laps(Path track, BuiltTrack t, String ending, String without) throws IOException {
        Path f = track.resolveSibling(t.spec.id + ending);
        if (!Files.isRegularFile(f)) return RefLaps.none(t.spec.id);
        try {
            RefLaps r = RefLaps.parse(Files.readString(f, StandardCharsets.UTF_8));
            if (!r.matches(t)) plugin.getLogger().warning("race: " + f.getFileName() + " is for another layout of " + t.spec.id + " (" + without + ")");
            return r;
        } catch (RuntimeException e) {
            plugin.getLogger().warning("race: " + f.getFileName() + " unreadable: " + e.getMessage());
            return RefLaps.none(t.spec.id);
        }
    }

    void whenReady(Runnable r) {
        if (task == -1) r.run();
        else whenDone.add(r);
    }

    private BuiltTrack keptLayout(String id) {
        Path f = new File(new File(plugin.getDataFolder(), KEPT), id + ".yml").toPath();
        if (!Files.isRegularFile(f)) return null;
        try {
            return TrackBuild.build(TrackSpec.parse(Files.readString(f, StandardCharsets.UTF_8), f.getFileName().toString()));
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().warning("race: the kept layout of " + id + " can't be rebuilt to clear it: " + e.getMessage());
            return null;
        }
    }

    /** One copy: clear what the slot held (the old layout of this track or of the track that had the slot), then build. */
    private void queueCopy(Track t, int copy, String oldOwner) {
        String owner = oldOwner == null ? t.id : oldOwner;
        BuiltTrack old = stamp.built.containsKey(owner + "#" + copy) ? keptLayout(owner) : null;
        work.add(() -> {
            if (old != null) {
                int[] o = TrackSlots.offset(t.slot, copy, old.bounds());
                fills.add(new Fill(old, o, null));
            }
            fills.add(new Fill(t.built, t.offsets.get(copy), t.built.palette().stream().map(this::data).toArray(BlockData[]::new)));
            finishing = () -> {
                stamp.built.put(t.id + "#" + copy, t.built.hash());
                boolean all = true;
                for (int c = 0; c < t.copies(); c++) all &= t.built.hash().equals(stamp.built.get(t.id + "#" + c));
                if (all) {
                    t.ready = true;
                    t.built.dropBlocks();
                    keep(t);
                    plugin.getLogger().info("race: track " + t.id + " built (" + t.copies() + " copies)");
                }
                saveStamp();
            };
        });
    }

    private void queueClear(String id, int slot, int copies) {
        BuiltTrack old = keptLayout(id);
        if (old == null) return;
        work.add(() -> {
            for (int c = 0; c < copies; c++) {
                int[] o = TrackSlots.offset(slot, c, old.bounds());
                fills.add(new Fill(old, o, null));
            }
            finishing = () -> {
                if (!tracks.containsKey(id)) for (int c = 0; c < copies; c++) stamp.built.remove(id + "#" + c);
                saveStamp();
            };
        });
    }

    private void keep(Track t) {
        try {
            File d = new File(plugin.getDataFolder(), KEPT);
            Files.createDirectories(d.toPath());
            Files.writeString(new File(d, t.id + ".yml").toPath(), t.yaml, StandardCharsets.UTF_8);
        } catch (IOException e) {
            plugin.getLogger().warning("race: can't keep the layout of " + t.id + ": " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ placing, a few ms a tick

    /** One pass over a track's blocks: placed at an offset, or cleared ({@code data} null). {@code next}: the block it is at. */
    private static final class Fill {
        final BuiltTrack from;
        final int[] at;
        final BlockData[] data;
        int next;

        Fill(BuiltTrack from, int[] at, BlockData[] data) {
            this.from = from;
            this.at = at;
            this.data = data;
        }
    }

    private final Map<String, BlockData> blockData = new LinkedHashMap<>();
    private final ArrayDeque<Fill> fills = new ArrayDeque<>();
    private Runnable finishing;
    private static final long BUDGET_NS = 15_000_000L;

    private BlockData data(String id) {
        return blockData.computeIfAbsent(id, k -> {
            try {
                return Bukkit.createBlockData(k.contains(":") ? k : "minecraft:" + k);
            } catch (IllegalArgumentException e) {
                plugin.getLogger().warning("race: unknown block " + k + " (built as stone)");
                return Material.STONE.createBlockData();
            }
        });
    }

    private void step() {
        long until = System.nanoTime() + BUDGET_NS;
        BlockData air = Material.AIR.createBlockData();
        while (System.nanoTime() < until) {
            if (fills.isEmpty()) {
                if (finishing != null) {
                    finishing.run();
                    finishing = null;
                }
                Runnable next = work.poll();
                if (next == null) {
                    Bukkit.getScheduler().cancelTask(task);
                    task = -1;
                    plugin.getLogger().info("race: every track is built (" + placed + " blocks set)");
                    world.save();
                    List<Runnable> r = List.copyOf(whenDone);
                    whenDone.clear();
                    r.forEach(Runnable::run);
                    return;
                }
                next.run();
                continue;
            }
            Fill f = fills.peek();
            int to = Math.min(f.next + 256, f.from.blockCount());
            f.from.blocks(f.next, to, (x, y, z, id) ->
                    world.getBlockAt(x + f.at[0], y + f.at[1], z + f.at[2]).setBlockData(f.data == null ? air : f.data[id], false));
            placed += to - f.next;
            f.next = to;
            if (to == f.from.blockCount()) fills.remove();
        }
    }

    private void saveStamp() {
        try {
            Files.createDirectories(plugin.getDataFolder().toPath());
            Path f = new File(plugin.getDataFolder(), STAMP).toPath(), tmp = f.resolveSibling(STAMP + ".tmp");
            Files.writeString(tmp, GSON.toJson(stamp), StandardCharsets.UTF_8);
            Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            plugin.getLogger().warning("race: can't save the build stamp: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ start lights

    /** The gantry's five lamps of copy 0: the first {@code on} lit (0 = all off). */
    void lights(Track t, int on) {
        if (world == null) return;
        int[] o = t.offsets.get(0);
        for (int i = 0; i < t.built.startLights.size(); i++) {
            int[] c = t.built.startLights.get(i);
            Block b = world.getBlockAt(c[0] + o[0], c[1] + o[1], c[2] + o[2]);
            if (b.getBlockData() instanceof Lightable l) {
                l.setLit(i < on);
                b.setBlockData(l, false);
            }
        }
    }
}
