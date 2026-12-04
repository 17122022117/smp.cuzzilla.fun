package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.FlairRules;
import fun.cuzzilla.smp.polish.core.Lines;
import fun.cuzzilla.smp.polish.core.Season;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

/**
 * Public defaults (bundled config.yml) overlaid by the private file (inside jokes, season start, blocklist).
 * The private file lives outside the plugin folder: $SMP_POLISH_PRIVATE, default /private/polish.yml.
 */
public record Settings(
        Season season, FlairRules flair, int flairCooldownSeconds,
        List<Long> deathSteps, List<Long> playtimeHourSteps,
        Map<String, String> firsts, LocalTime dailyAt, ZoneId zone, Lines lines,
        Map<String, String> messages, boolean hintsEnabled, java.util.Set<String> hintsOff,
        java.util.Set<String> qolWorlds, org.bukkit.configuration.Configuration merged) {

    /** QoL features act only in these worlds (config `qol.worlds`: the season world + its nether/end). */
    public boolean qol(org.bukkit.World w) {
        return w != null && qolWorlds.contains(w.getName());
    }

    /** A feature switch from the merged config (public defaults + private overrides), e.g. "crops.enabled". */
    public boolean on(String path) {
        return merged.getBoolean(path); // NOT getBoolean(path, def): an explicit default skips the public defaults layer
    }

    static Settings load(FileConfiguration pub, Logger log) {
        String path = System.getenv().getOrDefault("SMP_POLISH_PRIVATE", "/private/polish.yml");
        File f = new File(path);
        // own = only what the private file says; priv = the same with public defaults underneath
        YamlConfiguration own = f.isFile() ? YamlConfiguration.loadConfiguration(f) : new YamlConfiguration();
        YamlConfiguration priv = f.isFile() ? YamlConfiguration.loadConfiguration(f) : new YamlConfiguration();
        log.info(f.isFile() ? "private config loaded from " + path : "no private config at " + path + " (public defaults only)");
        priv.setDefaults(pub);

        String start = priv.getString("season.start", "");
        Instant startAt = start == null || start.isBlank() ? null : OffsetDateTime.parse(start).toInstant();
        Season season = new Season(startAt, priv.getInt("season.length-days", 14));

        List<String> block = new java.util.ArrayList<>(pub.getStringList("flair.blocklist"));
        block.addAll(own.getStringList("flair.blocklist"));
        FlairRules rules = new FlairRules(priv.getInt("flair.max-length", 16), block);

        Map<String, String> firsts = new LinkedHashMap<>();
        for (ConfigurationSection fs : new ConfigurationSection[]{pub.getConfigurationSection("firsts"), own.getConfigurationSection("firsts")}) {
            if (fs != null) for (String k : fs.getKeys(false)) firsts.put(k, fs.getString(k));
        }

        // lines: private keys replace public keys of the same name; everything else falls through
        Map<String, List<String>> lines = new HashMap<>();
        for (ConfigurationSection s : new ConfigurationSection[]{pub.getConfigurationSection("lines"), own.getConfigurationSection("lines")}) {
            if (s == null) continue;
            for (String k : s.getKeys(false)) {
                List<String> l = s.isList(k) ? s.getStringList(k) : List.of(String.valueOf(s.getString(k)));
                lines.put(k, l);
            }
        }
        // messages (QoL, Messenger): private keys replace public ones, like lines
        Map<String, String> messages = new HashMap<>();
        for (ConfigurationSection s : new ConfigurationSection[]{pub.getConfigurationSection("messages"), own.getConfigurationSection("messages")}) {
            if (s == null) continue;
            for (String k : s.getKeys(false)) messages.put(k, s.getString(k));
        }
        return new Settings(season, rules, priv.getInt("flair.cooldown-seconds", 60),
                priv.getLongList("milestones.deaths"), priv.getLongList("milestones.playtime-hours"), firsts,
                LocalTime.parse(priv.getString("daily.at", "21:00")), ZoneId.of(priv.getString("daily.zone", "+04:00")),
                new Lines(lines, ThreadLocalRandom.current()),
                Map.copyOf(messages), priv.getBoolean("hints.enabled", true), java.util.Set.copyOf(priv.getStringList("hints.off")),
                java.util.Set.copyOf(priv.getStringList("qol.worlds")), priv);
    }
}
