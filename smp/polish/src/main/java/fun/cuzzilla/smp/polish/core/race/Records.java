package fun.cuzzilla.smp.polish.core.race;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Race records (docs/RACING-PLAN.md § Modes, Stats): every player's best valid lap per track × car (with its splits,
 * for the next run's deltas), from which the track records per car and per class follow; and per-player race counts
 * (races, wins, podiums, km) for the stats page. Only the server's own clock writes here (Timing), never a client.
 *
 * <p>Stored as one JSON file, written as a temp file moved over the old one; a file that can't be read is set aside
 * (never saved over) and the records start empty. Pure apart from that file: unit-tested.
 */
public final class Records {
    /**
     * A best lap: who, how long, the splits at each gate (seconds from the line; the finish slot holds the lap), when,
     * and its path (PoseTrace, 10 Hz; null when none was recorded) for the ghost cars.
     */
    public record Best(String uuid, String name, double lap, double[] splits, long at, String trace) {
        public Best(String uuid, String name, double lap, double[] splits, long at) {
            this(uuid, name, lap, splits, at, null);
        }
    }

    /** A board set aside because its layout changed (the track was rebuilt, the car's physics or balance changed). */
    public record Archived(String track, String car, String layout, long archivedAt, Map<String, Best> board) {
    }

    /** Per player, all tracks: races started, wins, podiums, km driven in race cars. */
    public static final class Tally {
        public String name = "";
        public int races, wins, podiums;
        public double km;
    }

    /** What a lap did: a personal best, the track record for its car, for its class (each with the time it beat). */
    public record Result(boolean personal, boolean carRecord, boolean classRecord, Best before, Best carBefore, Best classBefore) {
        public boolean any() {
            return personal || carRecord || classRecord;
        }
    }

    private static final Gson GSON = new GsonBuilder().serializeSpecialFloatingPointValues().create();

    /** track → car → uuid → best. */
    private Map<String, Map<String, Map<String, Best>>> best = new TreeMap<>();
    private Map<String, Tally> tally = new TreeMap<>();
    /** track → car → the layout its board belongs to (see {@link #layout}). */
    private Map<String, Map<String, String>> layouts = new TreeMap<>();
    private List<Archived> archive = new ArrayList<>();
    private final Path file;
    /** Why the file was set aside (null = fine). */
    private String broken;

    private Records(Path file) {
        this.file = file;
    }

    /** An empty set kept in memory only (tests, a server without a data folder). */
    public static Records memory() {
        return new Records(null);
    }

    private static final class Disk {
        int format = 1;
        Map<String, Map<String, Map<String, Best>>> best;
        Map<String, Tally> tally;
        Map<String, Map<String, String>> layouts;
        List<Archived> archive;
    }

    /** Loads the file (a missing file = empty records; an unreadable one is renamed aside and the records start empty). */
    public static Records load(Path file, long now) {
        Records r = new Records(file);
        if (file == null || !Files.isRegularFile(file)) return r;
        try {
            Disk d = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), new TypeToken<Disk>() { }.getType());
            if (d == null || d.format != 1) throw new IllegalStateException("not a records file (format " + (d == null ? "?" : d.format) + ")");
            if (d.best != null) {
                for (var t : d.best.entrySet())
                    for (var c : t.getValue().entrySet())
                        for (var p : c.getValue().entrySet()) {
                            Best b = p.getValue();
                            if (b == null || !(b.lap() > 0) || b.splits() == null) throw new IllegalStateException("a bad lap under " + t.getKey());
                            r.best.computeIfAbsent(t.getKey(), k -> new TreeMap<>()).computeIfAbsent(c.getKey(), k -> new TreeMap<>()).put(p.getKey(), b);
                        }
            }
            if (d.tally != null) r.tally.putAll(d.tally);
            if (d.layouts != null) d.layouts.forEach((t, m) -> r.layouts.put(t, new TreeMap<>(m)));
            if (d.archive != null) r.archive.addAll(d.archive);
        } catch (IOException | RuntimeException e) {
            r.best = new TreeMap<>();
            r.tally = new TreeMap<>();
            r.layouts = new TreeMap<>();
            r.archive = new ArrayList<>();
            Path aside = file.resolveSibling(file.getFileName() + ".bad-" + now);
            try {
                Files.move(file, aside, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // left where it is; still never saved over: broken stays set
            }
            r.broken = file.getFileName() + " couldn't be read (" + e.getMessage() + "), set aside as " + aside.getFileName();
        }
        return r;
    }

    public String broken() {
        return broken;
    }

    /** Writes the file (temp file + atomic move). A no-op in memory. */
    public void save() throws IOException {
        if (file == null) return;
        Disk d = new Disk();
        d.best = best;
        d.tally = tally;
        d.layouts = layouts;
        d.archive = archive;
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(tmp, GSON.toJson(d), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * A valid lap by the server's clock. Keeps it if it beats the player's best on this track in this car, and says
     * whether it is also the record for the car and for its class ({@code classOf}: car → class id; cars of the same
     * class share a class record).
     */
    public Result submit(String track, String car, Map<String, String> classOf, String uuid, String name, double lap, double[] splits, long at) {
        return submit(track, car, classOf, uuid, name, lap, splits, at, null);
    }

    /** {@link #submit(String, String, Map, String, String, double, double[], long)} with the lap's path (PoseTrace). */
    public Result submit(String track, String car, Map<String, String> classOf, String uuid, String name, double lap, double[] splits, long at,
                         String trace) {
        if (!(lap > 0) || splits == null) throw new IllegalArgumentException("a lap needs a positive time and its splits");
        Best mine = personal(track, car, uuid);
        Best carRec = carRecord(track, car);
        String cls = classOf.get(car);
        Best clsRec = cls == null ? null : classRecord(track, cls, classOf);
        boolean pb = mine == null || lap < mine.lap();
        if (pb) best.computeIfAbsent(track, k -> new TreeMap<>()).computeIfAbsent(car, k -> new TreeMap<>())
                .put(uuid, new Best(uuid, name, lap, splits.clone(), at, trace));
        boolean rec = pb && (carRec == null || lap < carRec.lap());
        boolean crec = pb && cls != null && (clsRec == null || lap < clsRec.lap());
        name(uuid, name);
        return new Result(pb, rec, crec, mine, carRec, clsRec);
    }

    public Best personal(String track, String car, String uuid) {
        return best.getOrDefault(track, Map.of()).getOrDefault(car, Map.of()).get(uuid);
    }

    /** This player's best on this track in any car (null: no lap there yet). The tab list's "best lap". */
    public Best personalOnTrack(String track, String uuid) {
        List<Best> mine = new ArrayList<>();
        for (Map<String, Best> byPlayer : best.getOrDefault(track, Map.of()).values()) {
            Best b = byPlayer.get(uuid);
            if (b != null) mine.add(b);
        }
        return fastest(mine);
    }

    /** The fastest lap on this track in this car (ties: the earlier one keeps it). */
    public Best carRecord(String track, String car) {
        return fastest(best.getOrDefault(track, Map.of()).getOrDefault(car, Map.of()).values());
    }

    /** The fastest lap on this track in any car of this class. */
    public Best classRecord(String track, String cls, Map<String, String> classOf) {
        List<Best> all = new ArrayList<>();
        for (var e : best.getOrDefault(track, Map.of()).entrySet())
            if (cls.equals(classOf.get(e.getKey()))) all.addAll(e.getValue().values());
        return fastest(all);
    }

    private static Best fastest(java.util.Collection<Best> all) {
        return all.stream().min(Comparator.comparingDouble(Best::lap).thenComparingLong(Best::at)).orElse(null);
    }

    /** Everyone's best on this track in this car, fastest first (the menu's and the board's list). */
    public List<Best> board(String track, String car) {
        List<Best> out = new ArrayList<>(best.getOrDefault(track, Map.of()).getOrDefault(car, Map.of()).values());
        out.sort(Comparator.comparingDouble(Best::lap).thenComparingLong(Best::at));
        return out;
    }

    /** Tracks with at least one lap, and the cars driven on each. */
    public Map<String, List<String>> tracks() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        best.forEach((t, cars) -> out.put(t, List.copyOf(cars.keySet())));
        return out;
    }

    // ------------------------------------------------------------------ layouts

    /**
     * Records are kept per layout (docs/RACING-PLAN.md § Car-game review, Records): a board belongs to one (track id,
     * BuiltTrack hash, car, physics/balance version), given here as one {@code key}. When the key for a track × car
     * changes, the old board is archived ("previous layout") and the car starts a fresh board on the new layout. True
     * when a board was archived now. The first key seen for a board that already has laps (records from before layouts
     * were kept) adopts it as it is.
     */
    public boolean layout(String track, String car, String key, long now) {
        Map<String, String> byCar = layouts.computeIfAbsent(track, k -> new TreeMap<>());
        String old = byCar.put(car, key);
        if (old == null || old.equals(key)) return false;
        Map<String, Best> board = best.getOrDefault(track, Map.of()).get(car);
        if (board == null || board.isEmpty()) return false;
        archive.add(new Archived(track, car, old, now, new TreeMap<>(board)));
        best.get(track).remove(car);
        if (best.get(track).isEmpty()) best.remove(track);
        return true;
    }

    /** The layout key a track × car's board belongs to (null: none set). */
    public String layoutOf(String track, String car) {
        return layouts.getOrDefault(track, Map.of()).get(car);
    }

    /** Every archived board, oldest first. */
    public List<Archived> archive() {
        return List.copyOf(archive);
    }

    // ------------------------------------------------------------------ race counts

    public Tally tally(String uuid) {
        return tally.getOrDefault(uuid, new Tally());
    }

    public Map<String, Tally> tallies() {
        return java.util.Collections.unmodifiableMap(tally);
    }

    private Tally mutable(String uuid) {
        return tally.computeIfAbsent(uuid, k -> new Tally());
    }

    private void name(String uuid, String name) {
        if (name != null && !name.isEmpty()) mutable(uuid).name = name;
    }

    /** A race ended for this player: its finishing place (1-based; 0 = did not finish). */
    public void raced(String uuid, String name, int place) {
        Tally t = mutable(uuid);
        name(uuid, name);
        t.races++;
        if (place == 1) t.wins++;
        if (place >= 1 && place <= 3) t.podiums++;
    }

    /** Distance driven in a race car (blocks). */
    public void drove(String uuid, String name, double blocks) {
        if (!(blocks > 0)) return;
        name(uuid, name);
        mutable(uuid).km += blocks / 1000.0;
    }
}
