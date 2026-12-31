package fun.cuzzilla.smp.polish.core.race;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Every player's best drift run per map × car (docs/DRIFT-PLAN.md § Points), the highest first: the board of all cars together and
 * the one of a car follow from it. A board belongs to one map, car handling and version of the rules ({@code key}); when that changes
 * the old one is set aside, as {@link Records} does. One JSON file, written as a temp file moved over the old one; a file that can't
 * be read is set aside, never saved over.
 */
public final class DriftRecords {
    /** seconds: how long the run took; null: from before runs were timed (2026-12-30). */
    public record Best(String uuid, String name, String car, double points, long at, Double seconds) {
    }

    /** personal: their best in this car; carRecord, record: the best in this car, in any car; before: their best in this car until now (null: none). */
    public record Result(boolean personal, boolean carRecord, boolean record, Best before) {
    }

    private static final class Board {
        String key = "";
        Map<String, Best> best = new TreeMap<>();
    }

    private record Old(String map, String car, String key, long at, Map<String, Best> best) {
    }

    private static final class Disk {
        int format = 1;
        Map<String, Map<String, Board>> boards = new TreeMap<>();
        List<Old> old = new ArrayList<>();
    }

    private static final Gson GSON = new Gson();
    private static final Comparator<Best> ORDER = Comparator.comparingDouble(Best::points).reversed().thenComparingLong(Best::at);

    private final Path file;
    private Disk d = new Disk();
    private String broken;

    private DriftRecords(Path file) {
        this.file = file;
    }

    /** Kept in memory only. */
    public static DriftRecords memory() {
        return new DriftRecords(null);
    }

    public static DriftRecords load(Path file, long now) {
        DriftRecords r = new DriftRecords(file);
        if (!Files.isRegularFile(file)) return r;
        try {
            Disk d = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), new TypeToken<Disk>() { }.getType());
            if (d == null || d.format != 1 || d.boards == null || d.old == null) throw new IllegalStateException("not a drift records file");
            for (var m : d.boards.values()) for (Board b : m.values()) for (Best x : b.best.values())
                if (x == null || !(x.points() > 0) || x.uuid() == null || x.car() == null) throw new IllegalStateException("a bad run");
            r.d = d;
        } catch (IOException | RuntimeException e) {
            Path aside = file.resolveSibling(file.getFileName() + ".bad-" + now);
            try {
                Files.move(file, aside, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // stays where it is; broken says so
            }
            r.broken = file.getFileName() + " couldn't be read (" + e.getMessage() + "), set aside as " + aside.getFileName();
        }
        return r;
    }

    /** Why the file was set aside (null: fine). */
    public String broken() {
        return broken;
    }

    public void save() throws IOException {
        if (file == null) return;
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(tmp, GSON.toJson(d), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** What this map × car is now: another key than the board's sets the board aside. True when it did. */
    public boolean key(String map, String car, String key, long now) {
        Board b = d.boards.computeIfAbsent(map, k -> new TreeMap<>()).computeIfAbsent(car, k -> new Board());
        if (b.key.equals(key)) return false;
        boolean had = !b.best.isEmpty();
        if (had) {
            d.old.add(new Old(map, car, b.key, now, b.best));
            b.best = new TreeMap<>();
        }
        b.key = key;
        return had;
    }

    public Result submit(String map, String car, String uuid, String name, double points, double seconds, long at) {
        if (!(points > 0)) return new Result(false, false, false, personal(map, car, uuid));
        Best mine = personal(map, car, uuid), first = first(board(map, car)), any = first(board(map));
        boolean pb = mine == null || points > mine.points();
        if (pb) d.boards.computeIfAbsent(map, k -> new TreeMap<>()).computeIfAbsent(car, k -> new Board()).best.put(uuid, new Best(uuid, name, car, points, at, seconds));
        return new Result(pb, first == null || points > first.points(), any == null || points > any.points(), mine);
    }

    private static Best first(List<Best> l) {
        return l.isEmpty() ? null : l.get(0);
    }

    public Best personal(String map, String car, String uuid) {
        Board b = d.boards.getOrDefault(map, Map.of()).get(car);
        return b == null ? null : b.best.get(uuid);
    }

    /** This player's best points on this map in any car (0: no run yet). */
    public double best(String map, String uuid) {
        double top = 0;
        for (Board b : d.boards.getOrDefault(map, Map.of()).values()) {
            Best x = b.best.get(uuid);
            if (x != null) top = Math.max(top, x.points());
        }
        return top;
    }

    /** Everyone's best in this car, the highest first. */
    public List<Best> board(String map, String car) {
        Board b = d.boards.getOrDefault(map, Map.of()).get(car);
        List<Best> out = b == null ? new ArrayList<>() : new ArrayList<>(b.best.values());
        out.sort(ORDER);
        return out;
    }

    /** Everyone's best in any car, each player once, the highest first. */
    public List<Best> board(String map) {
        Map<String, Best> top = new TreeMap<>();
        for (Board b : d.boards.getOrDefault(map, Map.of()).values())
            for (Best x : b.best.values()) top.merge(x.uuid(), x, (p, q) -> ORDER.compare(p, q) <= 0 ? p : q);
        List<Best> out = new ArrayList<>(top.values());
        out.sort(ORDER);
        return out;
    }
}
