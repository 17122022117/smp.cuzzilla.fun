package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.CarRegistry;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * cars.yml: the car registry on disk (docs/CARS-PLAN.md § No dupes). The only place a car is saved. Every change of what
 * exists or what it is worth (place, pickup, trunk, fuel, tyres, repair, paint) is on disk before the tick ends; where a
 * driven car is follows every half minute and with the world's own save, written off the main thread. A write is a temp
 * file moved over the old one ({@link SafeYaml}), and an older picture never lands on a newer one.
 */
final class CarStore {
    static final int FORMAT = 1;
    private final File file;
    private final Logger log;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "smp-cars-save");
        t.setDaemon(true);
        return t;
    });
    private final Object lock = new Object();
    private long made, written;
    boolean broken;
    String note;

    CarStore(File file, Logger log) {
        this.file = file;
        this.log = log;
    }

    CarRegistry load() {
        SafeYaml.Loaded l = SafeYaml.load(file, log);
        broken = l.broken();
        note = l.note();
        CarRegistry r = new CarRegistry();
        if (broken) return r;
        try {
            read(l.yaml(), r);
        } catch (RuntimeException e) {                         // readable YAML that isn't ours: same rule, never save over it
            broken = true;
            note = file.getName() + " has a car that can't be read (" + e.getMessage() + "); cars are off and the file is left alone";
            log.log(Level.SEVERE, note, e);
            return new CarRegistry();
        }
        return r;
    }

    static void read(YamlConfiguration y, CarRegistry r) {
        r.next(y.getInt("next", 1));
        ConfigurationSection cars = y.getConfigurationSection("cars");
        if (cars == null) return;
        for (String k : cars.getKeys(false)) {
            ConfigurationSection c = cars.getConfigurationSection(k);
            if (c == null) throw new IllegalArgumentException("car " + k + " is not a section");
            List<Double> wear = c.getDoubleList("wear");
            List<String> trunk = c.getStringList("trunk");
            CarRegistry.Entry e = new CarRegistry.Entry(Integer.parseInt(k), UUID.fromString(need(c, "owner", k)), c.getString("owner-name", "?"),
                    need(c, "model", k), wear.size(), trunk.size());
            e.state = CarRegistry.State.valueOf(need(c, "state", k));
            e.gen = c.getInt("gen");
            if (e.gen < 1) throw new IllegalArgumentException("car " + k + " has no generation");
            e.owed = c.getBoolean("owed");
            e.health = c.getDouble("health");
            e.fuel = c.getDouble("fuel");
            for (int i = 0; i < e.wear.length; i++) e.wear[i] = wear.get(i);
            e.paint = c.getInt("paint");
            e.odometer = c.getDouble("odometer");
            e.radio = c.getInt("radio");
            for (int i = 0; i < e.trunk.length; i++) e.trunk[i] = trunk.get(i).isEmpty() ? null : Base64.getDecoder().decode(trunk.get(i));
            if (e.state == CarRegistry.State.PLACED) {
                e.world = need(c, "world", k);
                e.x = c.getDouble("x");
                e.y = c.getDouble("y");
                e.z = c.getDouble("z");
                e.yaw = (float) c.getDouble("yaw");
                String exact = c.getString("exact", "");
                e.exact = exact.isEmpty() ? null : Base64.getDecoder().decode(exact);
            }
            r.put(e);
        }
    }

    private static String need(ConfigurationSection c, String key, String car) {
        String v = c.getString(key);
        if (v == null) throw new IllegalArgumentException("car " + car + " has no " + key);
        return v;
    }

    static YamlConfiguration write(CarRegistry r) {
        YamlConfiguration y = new YamlConfiguration();
        y.set("format", FORMAT);
        y.set("next", r.next());
        for (CarRegistry.Entry e : r.all()) {
            String p = "cars." + e.id + ".";
            y.set(p + "owner", e.owner.toString());
            y.set(p + "owner-name", e.ownerName);
            y.set(p + "model", e.model);
            y.set(p + "state", e.state.name());
            y.set(p + "gen", e.gen);
            if (e.owed) y.set(p + "owed", true);
            y.set(p + "health", e.health);
            y.set(p + "fuel", e.fuel);
            List<Double> wear = new ArrayList<>();
            for (double w : e.wear) wear.add(w);
            y.set(p + "wear", wear);
            y.set(p + "paint", e.paint);
            y.set(p + "odometer", e.odometer);
            y.set(p + "radio", e.radio);
            List<String> trunk = new ArrayList<>();
            for (byte[] b : e.trunk) trunk.add(b == null ? "" : Base64.getEncoder().encodeToString(b));
            y.set(p + "trunk", trunk);
            if (e.state == CarRegistry.State.PLACED) {
                y.set(p + "world", e.world);
                y.set(p + "x", e.x);
                y.set(p + "y", e.y);
                y.set(p + "z", e.z);
                y.set(p + "yaw", (double) e.yaw);
                if (e.exact != null) y.set(p + "exact", Base64.getEncoder().encodeToString(e.exact));
            }
        }
        return y;
    }

    /** On disk when this returns. False = it could not be written (logged): the caller must not hand anything out. */
    boolean save(CarRegistry r) {
        if (broken) return false;
        return put(write(r), ++made);
    }

    /** On disk soon; skipped if something newer got there first. */
    void saveSoon(CarRegistry r) {
        if (broken) return;
        YamlConfiguration y = write(r);
        long n = ++made;
        writer.execute(() -> put(y, n));
    }

    private boolean put(YamlConfiguration y, long n) {
        synchronized (lock) {
            if (n < written) return true;
            try {
                SafeYaml.save(y, file);
                written = n;
                return true;
            } catch (IOException e) {
                log.log(Level.SEVERE, "could not save " + file, e);
                return false;
            }
        }
    }

    void close() {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(10, TimeUnit.SECONDS)) log.warning("cars.yml: the last background save is still running");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
