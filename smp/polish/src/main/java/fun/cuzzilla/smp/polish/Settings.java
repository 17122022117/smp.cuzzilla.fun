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
        java.util.Set<String> qolWorlds, java.util.Set<String> testPlotWorlds, org.bukkit.configuration.Configuration merged) {

    /** The season worlds (config `qol.worlds`: the season world + its nether/end). Season-only systems (signal drops,
     *  the finale, the season welcome, SeasonGuard, the museum) act only here; player features use {@link #play}. */
    public boolean qol(org.bukkit.World w) {
        return w != null && qolWorlds.contains(w.getName());
    }

    /** The pre-season creative test plot (config `test-guard.worlds` while the guard is on; TestGuard watches it). */
    public boolean testPlot(org.bukkit.World w) {
        return w != null && testPlotWorlds.contains(w.getName());
    }

    /** Where players can use the features: the season worlds and the test plot. Owner 2026-12-22: "the test plot is a
     *  TEST plot, anything you ask me to test should be testable there". */
    public boolean play(org.bukkit.World w) {
        return qol(w) || testPlot(w);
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
        // a typo here used to throw in onEnable and switch the whole plugin off: log it loudly and run without a season
        Instant startAt = null;
        if (start != null && !start.isBlank()) {
            try {
                startAt = OffsetDateTime.parse(start).toInstant();
            } catch (java.time.DateTimeException e) {
                log.severe("season.start '" + start + "' isn't a date-time with an offset (2027-01-01T18:00:00+04:00): no season");
            }
        }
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
                safe(() -> LocalTime.parse(priv.getString("daily.at", "21:00")), LocalTime.of(21, 0), "daily.at", log),
                safe(() -> ZoneId.of(priv.getString("daily.zone", "+04:00")), ZoneId.of("+04:00"), "daily.zone", log),
                new Lines(lines, ThreadLocalRandom.current()),
                Map.copyOf(messages), priv.getBoolean("hints.enabled", true), java.util.Set.copyOf(priv.getStringList("hints.off")),
                java.util.Set.copyOf(priv.getStringList("qol.worlds")),
                plotWorlds(priv),
                priv);
    }

    /** test-guard.worlds while the guard is on, plus the test nether when it is switched on (it only exists while a plot
     *  world is loaded: TestPlotWorlds). */
    private static java.util.Set<String> plotWorlds(org.bukkit.configuration.Configuration c) {
        if (!c.getBoolean("test-guard.enabled")) return java.util.Set.of();
        java.util.Set<String> w = new java.util.HashSet<>(c.getStringList("test-guard.worlds"));
        if (c.getBoolean("test-guard.test-nether")) w.add(fun.cuzzilla.smp.polish.core.TestPlotRules.NETHER);
        return java.util.Set.copyOf(w);
    }

    private static <T> T safe(java.util.function.Supplier<T> parse, T fallback, String key, java.util.logging.Logger log) {
        try {
            return parse.get();
        } catch (RuntimeException e) {
            log.severe(key + " is invalid (" + e.getMessage() + "): using " + fallback);
            return fallback;
        }
    }
}
