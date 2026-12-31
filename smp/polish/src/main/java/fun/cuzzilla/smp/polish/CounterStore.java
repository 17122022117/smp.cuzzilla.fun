package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.CounterBook;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * counters/&lt;uuid&gt;.yml: one small file per player, written by one background thread in the order asked for, so an older
 * book never lands on a newer one. Temp file, sync, move ({@link SafeYaml}): a crash leaves the previous file. One that
 * can't be read is copied aside and never written again until the server restarts with it fixed.
 */
final class CounterStore {
    static final int FORMAT = 1;
    private final File dir;
    private final Logger log;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "smp-counters-save");
        t.setDaemon(true);
        return t;
    });
    private final Set<UUID> failed = ConcurrentHashMap.newKeySet();
    /** Whose file is broken, and what the owner should be told. */
    final Map<UUID, String> broken = new HashMap<>();

    CounterStore(File dir, Logger log) {
        this.dir = dir;
        this.log = log;
    }

    Map<UUID, CounterBook> load() {
        Map<UUID, CounterBook> out = new HashMap<>();
        File[] files = dir.listFiles((d, n) -> n.endsWith(".yml"));
        if (files == null) return out;
        for (File f : files) {
            UUID id;
            try {
                id = UUID.fromString(f.getName().substring(0, f.getName().length() - 4));
            } catch (IllegalArgumentException e) {
                continue;                                      // (not one of ours)
            }
            SafeYaml.Loaded l = SafeYaml.load(f, log);
            if (l.broken()) {
                broken.put(id, l.note());
                continue;
            }
            try {
                out.put(id, read(l.yaml()));
            } catch (IllegalArgumentException e) {             // readable YAML that isn't ours: same rule
                broken.put(id, f.getName() + " isn't a counter file (" + e.getMessage() + "); it is left alone");
                log.log(Level.SEVERE, broken.get(id));
            }
        }
        return out;
    }

    static CounterBook read(YamlConfiguration y) {
        if (y.getInt("format") != FORMAT || !y.isList("numbers")) throw new IllegalArgumentException("no numbers in it");
        List<?> raw = y.getList("numbers");
        List<String> lines = new ArrayList<>();
        for (Object o : raw) lines.add(String.valueOf(o));
        return CounterBook.read(y.getString("name"), y.getLong("day"), y.getLong("week"), lines);
    }

    static YamlConfiguration write(CounterBook b) {
        YamlConfiguration y = new YamlConfiguration();
        y.set("format", FORMAT);
        y.set("name", b.name());
        y.set("day", b.day());
        y.set("week", b.week());
        y.set("numbers", b.lines());
        return y;
    }

    /** On disk soon. {@code copy}: nobody else changes it any more. */
    void save(UUID id, CounterBook copy) {
        if (broken.containsKey(id)) return;
        writer.execute(() -> {
            try {
                if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("can't make " + dir);
                SafeYaml.save(write(copy), new File(dir, id + ".yml"));
            } catch (IOException | RuntimeException e) {
                if (failed.add(id)) log.log(Level.SEVERE, "could not save the counters of " + id + "; trying again", e);
            }
        });
    }

    /** Whose last write failed since this was last asked (a full disk): save them again. */
    Set<UUID> takeFailed() {
        Set<UUID> f = Set.copyOf(failed);
        failed.removeAll(f);
        return f;
    }

    /** Everything asked for is on disk when this returns (10 s at most). */
    void close() {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(10, TimeUnit.SECONDS)) log.warning("counters: the last saves are still running");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
