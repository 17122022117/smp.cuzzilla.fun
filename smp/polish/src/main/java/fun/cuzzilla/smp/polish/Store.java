package fun.cuzzilla.smp.polish;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Plugin state in plugins/SmpPolish/data.yml: flairs, season firsts, the daily snapshot. Main-thread writes only. */
final class Store {
    private final File file;
    private final Logger log;
    final Map<UUID, String> flairs = new ConcurrentHashMap<>();
    final Map<String, String> firsts = new HashMap<>();          // first id -> player name
    final Map<UUID, Long> dailyDeaths = new HashMap<>();
    final Map<UUID, Long> dailyPlaytime = new HashMap<>();
    long dailyAt; // epoch millis of the snapshot (0 = none yet)
    boolean museumAnnounced; // the season-end announcement went out once
    final Map<UUID, java.util.Set<String>> hints = new ConcurrentHashMap<>(); // one-time hints already shown

    Store(File file, Logger log) {
        this.file = file;
        this.log = log;
        SafeYaml.Loaded loaded = SafeYaml.load(file, log);
        broken = loaded.broken();
        brokenNote = loaded.note();
        YamlConfiguration y = loaded.yaml();
        readUuidMap(y.getConfigurationSection("flairs"), flairs, ConfigurationSection::getString);
        ConfigurationSection f = y.getConfigurationSection("firsts");
        if (f != null) for (String k : f.getKeys(false)) firsts.put(k, f.getString(k));
        readUuidMap(y.getConfigurationSection("daily.deaths"), dailyDeaths, ConfigurationSection::getLong);
        readUuidMap(y.getConfigurationSection("daily.playtime"), dailyPlaytime, ConfigurationSection::getLong);
        dailyAt = y.getLong("daily.at", 0);
        museumAnnounced = y.getBoolean("museum.announced", false);
        readUuidMap(y.getConfigurationSection("hints"), hints, (sec, k) -> new java.util.HashSet<>(sec.getStringList(k)));
    }

    private static <V> void readUuidMap(ConfigurationSection s, Map<UUID, V> into,
                                        java.util.function.BiFunction<ConfigurationSection, String, V> get) {
        if (s == null) return;
        for (String k : s.getKeys(false)) {
            try { into.put(UUID.fromString(k), get.apply(s, k)); } catch (IllegalArgumentException ignored) { }
        }
    }

    /** data.yml couldn't be read: never saved over (flairs, firsts and the season-end flag would be lost or re-fire). */
    boolean broken;
    String brokenNote;

    void save() {
        if (broken) return;
        YamlConfiguration y = new YamlConfiguration();
        flairs.forEach((k, v) -> y.set("flairs." + k, v));
        firsts.forEach((k, v) -> y.set("firsts." + k, v));
        dailyDeaths.forEach((k, v) -> y.set("daily.deaths." + k, v));
        dailyPlaytime.forEach((k, v) -> y.set("daily.playtime." + k, v));
        y.set("daily.at", dailyAt);
        y.set("museum.announced", museumAnnounced);
        hints.forEach((k, v) -> y.set("hints." + k, new java.util.ArrayList<>(new java.util.TreeSet<>(v))));
        try {
            SafeYaml.save(y, file);
        } catch (IOException e) {
            log.log(Level.WARNING, "could not save " + file, e);
        }
    }
}
