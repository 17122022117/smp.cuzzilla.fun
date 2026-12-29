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
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Race records (docs/RACING-PLAN.md § Modes, Stats): on each {@link Board} every player's best per track × car (a lap with
 * its splits, for the next run's deltas), from which the track records per car and per class follow; and per-player race
 * counts (races, wins, podiums, km) for the stats page. Only the server's own clock writes here (Timing), never a client.
 *
 * <p>Stored as one JSON file, written as a temp file moved over the old one; a file that can't be read is set aside
 * (never saved over) and the records start empty. Pure apart from that file: unit-tested.
 */
public final class Records {
    /**
     * What a best was set in. Races and time trials never share a board (owner 2026-12-27: a slipstream helps): TRIAL is
     * the clean measure, alone on the track, and what the medals and the reference lap are about; RACE the best lap in a
     * race; DISTANCE a whole race from lights out to the finish, penalties included. Another kind (drift: points, the most
     * wins) is another constant here with its own {@link #beats}. {@code id} is what the file and the bot know it by.
     */
    public enum Board {
        TRIAL("trial", "time trial"), RACE("race", "race lap"), DISTANCE("distance", "race time");

        public final String id, label;

        Board(String id, String label) {
            this.id = id;
            this.label = label;
        }

        /** {@code a} is better than {@code b} on this board (equal is not). */
        public boolean beats(double a, double b) {
            return a < b;
        }

        Comparator<Best> bestFirst() {
            return ((Comparator<Best>) (a, b) -> beats(a.lap(), b.lap()) ? -1 : beats(b.lap(), a.lap()) ? 1 : 0).thenComparingLong(Best::at);
        }
    }

    /**
     * A best: who, how long ({@code lap}; on DISTANCE the whole race), the splits at each gate (seconds from the line; the
     * finish slot holds the lap; none on DISTANCE), when, and its path (PoseTrace, 10 Hz; null when none was recorded) for
     * the ghost cars, and whether any of it was driven changing gear by hand: one board for both, a manual time carries
     * an "M" (a file from before has none).
     */
    public record Best(String uuid, String name, double lap, double[] splits, long at, String trace, boolean manual) {
        public Best(String uuid, String name, double lap, double[] splits, long at) {
            this(uuid, name, lap, splits, at, null, false);
        }

        /** The time as every board and menu shows it. */
        public String time() {
            return LapTime.format(lap) + (manual ? " M" : "");
        }
    }

    /**
     * A board set aside because its layout changed (the track was rebuilt, the car's physics or balance changed).
     * {@code kind}: its {@link Board#id}; null: from before 2026-12-27, race and time trial laps together.
     */
    public record Archived(String track, String car, String layout, long archivedAt, Map<String, Best> board, String kind) {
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

    /** board → track → car → uuid → best. */
    private final Map<Board, Map<String, Map<String, Map<String, Best>>>> boards = new EnumMap<>(Board.class);
    private Map<String, Tally> tally = new TreeMap<>();
    /** track → car → the layout its board belongs to (see {@link #layout}). */
    private Map<String, Map<String, String>> layouts = new TreeMap<>();
    private List<Archived> archive = new ArrayList<>();
    /** track → car → uuid → the best medal won there. Won is won: other medal times or another layout take none. */
    private Map<String, Map<String, Map<String, Medals.Medal>>> medals = new TreeMap<>();
    /** The file is from before medals were stored ({@link #medalsFromBefore}). */
    private boolean unstored;
    private final Path file;
    /** Why the file was set aside (null = fine). */
    private String broken;

    private Records(Path file) {
        this.file = file;
        for (Board b : Board.values()) boards.put(b, new TreeMap<>());
    }

    /** An empty set kept in memory only (tests, a server without a data folder). */
    public static Records memory() {
        return new Records(null);
    }

    private static final class Disk {
        int format = 1;
        /** The time trial board (where every lap was before 2026-12-27), then the others by {@link Board#id}. */
        Map<String, Map<String, Map<String, Best>>> best;
        Map<String, Map<String, Map<String, Map<String, Best>>>> boards;
        Map<String, Tally> tally;
        Map<String, Map<String, String>> layouts;
        List<Archived> archive;
        Map<String, Map<String, Map<String, Medals.Medal>>> medals;
    }

    /** Loads the file (a missing file = empty records; an unreadable one is renamed aside and the records start empty). */
    public static Records load(Path file, long now) {
        Records r = new Records(file);
        if (file == null || !Files.isRegularFile(file)) return r;
        try {
            Disk d = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), new TypeToken<Disk>() { }.getType());
            if (d == null || d.format != 1) throw new IllegalStateException("not a records file (format " + (d == null ? "?" : d.format) + ")");
            r.read(Board.TRIAL, d.best);
            if (d.boards != null) for (var e : d.boards.entrySet()) {
                Board board = null;
                for (Board b : Board.values()) if (b.id.equals(e.getKey())) board = b;
                if (board == null) throw new IllegalStateException("an unknown board " + e.getKey());   // a newer file: never saved over
                r.read(board, e.getValue());
            }
            if (d.tally != null) r.tally.putAll(d.tally);
            if (d.layouts != null) d.layouts.forEach((t, m) -> r.layouts.put(t, new TreeMap<>(m)));
            if (d.archive != null) r.archive.addAll(d.archive);
            r.unstored = d.medals == null;
            if (d.medals != null) d.medals.forEach((t, cars) -> cars.forEach((c, who) -> who.forEach((u, m) -> {
                if (m == null) throw new IllegalStateException("an unknown medal under " + t);
                r.award(t, c, u, m);
            })));
        } catch (IOException | RuntimeException e) {
            r.boards.values().forEach(Map::clear);
            r.tally = new TreeMap<>();
            r.layouts = new TreeMap<>();
            r.archive = new ArrayList<>();
            r.medals = new TreeMap<>();
            r.unstored = false;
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

    private void read(Board board, Map<String, Map<String, Map<String, Best>>> from) {
        if (from == null) return;
        for (var t : from.entrySet())
            for (var c : t.getValue().entrySet())
                for (var p : c.getValue().entrySet()) {
                    Best b = p.getValue();
                    if (b == null || !(b.lap() > 0) || b.splits() == null) throw new IllegalStateException("a bad lap under " + t.getKey());
                    boards.get(board).computeIfAbsent(t.getKey(), k -> new TreeMap<>()).computeIfAbsent(c.getKey(), k -> new TreeMap<>()).put(p.getKey(), b);
                }
    }

    public String broken() {
        return broken;
    }

    /** Writes the file (temp file + atomic move). A no-op in memory. */
    public void save() throws IOException {
        if (file == null) return;
        Disk d = new Disk();
        d.best = boards.get(Board.TRIAL);
        d.boards = new TreeMap<>();
        boards.forEach((b, laps) -> { if (b != Board.TRIAL) d.boards.put(b.id, laps); });
        d.tally = tally;
        d.layouts = layouts;
        d.archive = archive;
        d.medals = medals;
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(tmp, GSON.toJson(d), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * A valid lap by the server's clock (time trial). Keeps it if it beats the player's best on this track in this car, and says
     * whether it is also the record for the car and for its class ({@code classOf}: car → class id; cars of the same
     * class share a class record).
     */
    public Result submit(String track, String car, Map<String, String> classOf, String uuid, String name, double lap, double[] splits, long at) {
        return submit(track, car, classOf, uuid, name, lap, splits, at, null, false);
    }

    /** {@link #submit(String, String, Map, String, String, double, double[], long)} with the lap's path (PoseTrace) and gearbox. */
    public Result submit(String track, String car, Map<String, String> classOf, String uuid, String name, double lap, double[] splits, long at,
                         String trace, boolean manual) {
        return submit(Board.TRIAL, track, car, classOf, uuid, name, lap, splits, at, trace, manual);
    }

    /** The same on any board. */
    public Result submit(Board board, String track, String car, Map<String, String> classOf, String uuid, String name, double lap,
                         double[] splits, long at, String trace, boolean manual) {
        if (!(lap > 0) || splits == null) throw new IllegalArgumentException("a lap needs a positive time and its splits");
        Best mine = personal(board, track, car, uuid);
        Best carRec = carRecord(board, track, car);
        String cls = classOf.get(car);
        Best clsRec = cls == null ? null : classRecord(board, track, cls, classOf);
        boolean pb = mine == null || board.beats(lap, mine.lap());
        if (pb) boards.get(board).computeIfAbsent(track, k -> new TreeMap<>()).computeIfAbsent(car, k -> new TreeMap<>())
                .put(uuid, new Best(uuid, name, lap, splits.clone(), at, trace, manual));
        boolean rec = pb && (carRec == null || board.beats(lap, carRec.lap()));
        boolean crec = pb && cls != null && (clsRec == null || board.beats(lap, clsRec.lap()));
        name(uuid, name);
        return new Result(pb, rec, crec, mine, carRec, clsRec);
    }

    // (without a board: the time trial's)

    public Best personal(String track, String car, String uuid) {
        return personal(Board.TRIAL, track, car, uuid);
    }

    public Best personal(Board board, String track, String car, String uuid) {
        return boards.get(board).getOrDefault(track, Map.of()).getOrDefault(car, Map.of()).get(uuid);
    }

    /** This player's best on this track in any car (null: no lap there yet). The tab list's "best lap". */
    public Best personalOnTrack(String track, String uuid) {
        return personalOnTrack(Board.TRIAL, track, uuid);
    }

    public Best personalOnTrack(Board board, String track, String uuid) {
        List<Best> mine = new ArrayList<>();
        for (Map<String, Best> byPlayer : boards.get(board).getOrDefault(track, Map.of()).values()) {
            Best b = byPlayer.get(uuid);
            if (b != null) mine.add(b);
        }
        return first(board, mine);
    }

    /** The fastest lap on this track in this car (ties: the earlier one keeps it). */
    public Best carRecord(String track, String car) {
        return carRecord(Board.TRIAL, track, car);
    }

    public Best carRecord(Board board, String track, String car) {
        return first(board, boards.get(board).getOrDefault(track, Map.of()).getOrDefault(car, Map.of()).values());
    }

    /** The fastest lap on this track in any car of this class. */
    public Best classRecord(String track, String cls, Map<String, String> classOf) {
        return classRecord(Board.TRIAL, track, cls, classOf);
    }

    public Best classRecord(Board board, String track, String cls, Map<String, String> classOf) {
        List<Best> all = new ArrayList<>();
        for (var e : boards.get(board).getOrDefault(track, Map.of()).entrySet())
            if (cls.equals(classOf.get(e.getKey()))) all.addAll(e.getValue().values());
        return first(board, all);
    }

    private static Best first(Board board, java.util.Collection<Best> all) {
        return all.stream().min(board.bestFirst()).orElse(null);
    }

    /** Everyone's best on this track in this car, fastest first (the menu's and the board's list). */
    public List<Best> board(Board board, String track, String car) {
        List<Best> out = new ArrayList<>(boards.get(board).getOrDefault(track, Map.of()).getOrDefault(car, Map.of()).values());
        out.sort(board.bestFirst());
        return out;
    }

    /** Tracks with at least one lap, and the cars driven on each. */
    public Map<String, List<String>> tracks() {
        Map<String, java.util.TreeSet<String>> all = new TreeMap<>();
        for (var b : boards.values()) b.forEach((t, cars) -> all.computeIfAbsent(t, k -> new java.util.TreeSet<>()).addAll(cars.keySet()));
        Map<String, List<String>> out = new LinkedHashMap<>();
        all.forEach((t, cars) -> out.put(t, List.copyOf(cars)));
        return out;
    }

    // ------------------------------------------------------------------ layouts

    /**
     * Records are kept per layout (docs/RACING-PLAN.md § Car-game review, Records): a board belongs to one (track id,
     * BuiltTrack hash, car, physics/balance version), given here as one {@code key}. When the key for a track × car
     * changes, its old boards are archived ("previous layout") and the car starts a fresh board on the new layout. True
     * when a board was archived now. A board with laps but no key (a file from
     * before layouts were kept) is archived too, with an empty layout: nobody knows what those laps were driven with.
     */
    public boolean layout(String track, String car, String key, long now) {
        Map<String, String> byCar = layouts.computeIfAbsent(track, k -> new TreeMap<>());
        String old = byCar.put(car, key);
        if (key.equals(old)) return false;
        boolean any = false;
        for (Board kind : Board.values()) {
            var best = boards.get(kind);
            Map<String, Best> board = best.getOrDefault(track, Map.of()).get(car);
            if (board == null || board.isEmpty()) continue;
            boolean split = old == null ? kind != Board.TRIAL : old.endsWith(RaceSpec.SPLIT);
            archive.add(new Archived(track, car, old == null ? "" : old, now, new TreeMap<>(board), split ? kind.id : null));
            best.get(track).remove(car);
            if (best.get(track).isEmpty()) best.remove(track);
            any = true;
        }
        return any;
    }

    /** The layout key a track × car's board belongs to (null: none set). */
    public String layoutOf(String track, String car) {
        return layouts.getOrDefault(track, Map.of()).get(car);
    }

    /** This player had a time that is in the archive now: for them the boards started over. */
    public boolean startedOver(String uuid) {
        for (Archived a : archive) if (a.board() != null && a.board().containsKey(uuid)) return true;
        return false;
    }

    /** Every archived board, oldest first. */
    public List<Archived> archive() {
        return List.copyOf(archive);
    }

    // ------------------------------------------------------------------ medals

    /** The best medal this player has won on this track in this car. */
    public Medals.Medal medal(String track, String car, String uuid) {
        return medals.getOrDefault(track, Map.of()).getOrDefault(car, Map.of()).getOrDefault(uuid, Medals.Medal.NONE);
    }

    private boolean award(String track, String car, String uuid, Medals.Medal m) {
        if (m.ordinal() <= medal(track, car, uuid).ordinal()) return false;
        medals.computeIfAbsent(track, k -> new TreeMap<>()).computeIfAbsent(car, k -> new TreeMap<>()).put(uuid, m);
        return true;
    }

    /** Everyone's time trial best on this track in this car against these times (null: none): how many got a medal, or a better one. */
    public int earn(String track, String car, Medals.Times times) {
        if (times == null) return 0;
        int n = 0;
        for (Best b : boards.get(Board.TRIAL).getOrDefault(track, Map.of()).getOrDefault(car, Map.of()).values())
            if (award(track, car, b.uuid(), times.of(b.lap()))) n++;
        return n;
    }

    /** The bot laps the medals were measured by until 12-29 (gold 1.00, silver 1.05, bronze 1.12 of them), for the layouts (track hash) of then. */
    private static final Map<String, Map<String, Double>> BEFORE = Map.of(
            "7307ddcc90eea804", Map.of("cagouille", 59.78, "diplomat", 40.98, "diplomat_estate", 43.31, "highwayman", 42.34),
            "db70e34d4bc6c074", Map.of("cagouille", 60.26, "diplomat", 44.35, "diplomat_estate", 46.06, "highwayman", 44.32, "thunderclap", 39.9, "vandal", 40.02),
            "85070f688eb359da", Map.of("quad", 87.38, "crocodile", 84.33, "prospector", 72.76));

    /**
     * Until 12-29 a medal was only worked out from the board when it was shown. The first time such a file is loaded, whoever had one
     * gets it stored; before {@link #layout}, which archives those boards. How many (0 for any later file).
     */
    public int medalsFromBefore() {
        if (!unstored) return 0;
        unstored = false;
        Medals then = new Medals(List.of(1.00, 1.05, 1.12));
        int n = 0;
        for (var t : layouts.entrySet())
            for (var c : t.getValue().entrySet()) {
                Double lap = BEFORE.getOrDefault(c.getValue().split(":")[0], Map.of()).get(c.getKey());
                if (lap != null) n += earn(t.getKey(), c.getKey(), then.times(lap));
            }
        return n;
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
