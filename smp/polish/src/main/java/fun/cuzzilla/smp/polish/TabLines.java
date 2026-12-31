package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.Fmt;
import fun.cuzzilla.smp.polish.core.NetworkLine;
import fun.cuzzilla.smp.polish.core.TabText;
import fun.cuzzilla.smp.polish.core.race.Records;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The tab list on every server (owner 2026-12-23): TAB runs with ONE shared config everywhere (smp/plugins/TAB/), and
 * what differs per server comes from here through PlaceholderAPI (PolishExpansion):
 * <ul>
 *   <li>%smppolish_server%: this server's Velocity name (smp, kitpvp, fps, museum, race, plots, brawl): TAB conditions use it</li>
 *   <li>%smppolish_tab_info%: footer line (smp: the day; kitpvp: your kills, K/D, best streak; deathmatch: time left,
 *       your score, the leader; Season 0: last year's world + visitors so far; racing: the track you are on and your best
 *       there, in the lobby your races, wins and podiums; brawl: your wins, fights and how many you knocked off)</li>
 *   <li>%smppolish_tab_suffix%: after each name (smp: ☠ deaths ⏱ playtime; the arenas: ⚔ kills ☠ deaths; racing: 🏆 wins,
 *       on a drift map their best run there; brawl: ♥ lives in a fight, else 🏆 wins)</li>
 *   <li>%smppolish_below% / %smppolish_below_fancy%: under name tags (smp: ☠ deaths; the arenas: ⚔ kills)</li>
 *   <li>%smppolish_network%: "5 online: 3 smp · 1 kitpvp · 1 deathmatch", counts from smp-return (channel smp:network)</li>
 * </ul>
 * Season stats (day, playtime, deaths) stay on the smp only. Everything is worked out on the main thread twice a second
 * for the few players online and handed to TAB's threads from a cache: features keep plain (non thread-safe) maps.
 * <p>
 * A future server plugs in its own numbers with {@link #source(String, Source)}, keyed by its Velocity name; without one
 * it shows just its name.
 */
final class TabLines implements PluginMessageListener {
    static final String CHANNEL = "smp:network";
    static final long REFRESH_TICKS = 10;

    /** One server's numbers for one player. Main thread. */
    interface Source {
        String info(Player p);
        String suffix(Player p);
        long below(Player p);
        String belowFancy(Player p);
    }

    record Row(String info, String suffix, long below, String belowFancy) {
        static final Row EMPTY = new Row("", "", 0, "");
    }

    private final SmpPolish plugin;
    private final String server;
    private final Map<String, Source> sources = new ConcurrentHashMap<>();
    private final Map<UUID, Row> rows = new ConcurrentHashMap<>();
    private volatile String network = "";
    private volatile Map<String, Integer> counts;
    private volatile long countsAt;

    TabLines(SmpPolish plugin) {
        this.plugin = plugin;
        this.server = serverName(plugin);
        sources.put("smp", smp());
        sources.put("kitpvp", kitpvp());
        sources.put("fps", deathmatch());
        sources.put("museum", museum());
        sources.put("race", race());
        sources.put("brawl", brawl());
    }

    /** This server's Velocity name, from its mode (the private config of each side server switches one on). */
    static String serverName(SmpPolish plugin) {
        var s = plugin.settings();
        if (s.on("fps.server")) return "fps";
        if (s.on("kitpvp.server")) return "kitpvp";
        if (s.on("season0.server")) return "museum";
        if (s.on("race.server")) return "race";            // (Velocity's name for it; the label says "racing")
        if (s.on("plots.server")) return "plots";
        if (s.on("brawl.server")) return "brawl";
        return "smp";
    }

    String server() {
        return server;
    }

    /** The hook for a server's own numbers. Replaces any earlier source for that server. */
    void source(String server, Source s) {
        sources.put(server, s);
    }

    void start() {
        Bukkit.getMessenger().registerIncomingPluginChannel(plugin, CHANNEL, this);
        Bukkit.getScheduler().runTaskTimer(plugin, this::refresh, 1, REFRESH_TICKS);
        plugin.testHooks().state("tab-lines", a -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("server", server);
            out.put("network", network);
            out.put("counts", counts == null ? Map.of() : counts);
            Map<String, Object> players = new LinkedHashMap<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                Row r = row(p.getUniqueId());
                players.put(p.getName(), Map.of("info", r.info(), "suffix", r.suffix(), "below", r.below(),
                        "belowFancy", r.belowFancy()));
            }
            out.put("players", players);
            return out;
        });
    }

    /** smp-return's counts (only Velocity can put a message on this channel: it drops any a client sends). */
    @Override
    public void onPluginMessageReceived(String channel, Player via, byte[] message) {
        if (!CHANNEL.equals(channel)) return;
        Map<String, Integer> c = NetworkLine.decode(message);
        if (c == null) return;
        counts = java.util.Collections.unmodifiableMap(c);   // decode's own fresh map, in Velocity's order
        countsAt = plugin.clock().millis();
        network = networkLine(Bukkit.getOnlinePlayers().size());     // at once, not at the next refresh
    }

    Row row(UUID id) {
        return rows.getOrDefault(id, Row.EMPTY);
    }

    String network() {
        return network;
    }

    private void refresh() {
        Source src = sources.get(server);
        Set<UUID> seen = new HashSet<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            seen.add(p.getUniqueId());
            try {
                rows.put(p.getUniqueId(), src == null
                        ? new Row(TabText.placeInfo(label(server)), "", 0, "")
                        : new Row(src.info(p), src.suffix(p), src.below(p), src.belowFancy(p)));
            } catch (RuntimeException e) {
                rows.put(p.getUniqueId(), Row.EMPTY);                // one odd number must not stop the rest
            }
        }
        rows.keySet().retainAll(seen);
        network = networkLine(seen.size());
    }

    /**
     * tab.network.* from the merged config. Never with an explicit default (Bukkit then skips the public defaults layer,
     * see Settings.on), and a section's keys from both layers (a section that only exists in the defaults lists none).
     */
    private String setting(String key) {
        return plugin.settings().merged().getString("tab.network." + key);
    }

    private String label(String name) {
        String l = setting("labels." + name);
        return l != null ? l : name;
    }

    private Map<String, String> labels() {
        var merged = plugin.settings().merged();
        Set<String> keys = new java.util.TreeSet<>();
        for (ConfigurationSection c : new ConfigurationSection[]{merged.getConfigurationSection("tab.network.labels"),
                merged.getDefaults() == null ? null : merged.getDefaults().getConfigurationSection("tab.network.labels")}) {
            if (c != null) keys.addAll(c.getKeys(false));
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (String k : keys) out.put(k, label(k));
        return out;
    }

    private String networkLine(int here) {
        var merged = plugin.settings().merged();
        List<String> order = merged.getStringList("tab.network.order");
        Set<String> hidden = new HashSet<>(merged.getStringList("tab.network.hidden"));
        if (!plugin.raceLive()) hidden.add("race");          // racing stays unnamed until RACE_LIVE (race/README.md)
        if (!plugin.plotsLive()) hidden.add("plots");        // and the plots until PLOTS_LIVE (plots/README.md)
        if (!plugin.brawlLive()) hidden.add("brawl");        // and Brawl until BRAWL_LIVE (brawl/README.md)
        return NetworkLine.line(counts, countsAt, plugin.clock().millis(), staleMs(), order, labels(),
                hidden, server, here);
    }

    private long staleMs() {
        long s = plugin.settings().merged().getLong("tab.network.stale-seconds") * 1000L;
        return s > 0 ? s : 20_000L;
    }

    /** How many are on that server now (Velocity's name for it); -1 when smp-return hasn't said so lately. */
    int count(String name) {
        Map<String, Integer> c = counts;
        return c == null || plugin.clock().millis() - countsAt > staleMs() ? -1 : c.getOrDefault(name, -1);
    }

    // ------------------------------------------------------------------ the servers' own numbers

    private Source smp() {
        return new Source() {
            public String info(Player p) { return TabText.smpInfo(plugin.settings().season().label(Instant.now())); }
            public String suffix(Player p) {
                Stats.Snap s = plugin.stats().get(p.getUniqueId());
                return TabText.smpSuffix(s.deaths(), Fmt.playtime(s.playTicks()));
            }
            public long below(Player p) { return plugin.stats().get(p.getUniqueId()).deaths(); }
            public String belowFancy(Player p) { return TabText.deathsFancy(below(p)); }
        };
    }

    private Source kitpvp() {
        return new Source() {
            private fun.cuzzilla.smp.polish.core.Streaks.Record r(Player p) {
                var r = plugin.kitpvp().records().get(p.getUniqueId());
                return r != null ? r : new fun.cuzzilla.smp.polish.core.Streaks.Record();
            }
            public String info(Player p) { var r = r(p); return TabText.kitpvpInfo(r.kills, r.deaths, r.best); }
            public String suffix(Player p) { var r = r(p); return TabText.fightSuffix(r.kills, r.deaths); }
            public long below(Player p) { return r(p).kills; }
            public String belowFancy(Player p) { return TabText.killsFancy(r(p).kills); }
        };
    }

    private Source brawl() {
        return new Source() {
            public String info(Player p) {
                var l = plugin.brawl().book().of(p.getUniqueId());
                return TabText.brawlInfo(l.wins, l.fights, l.knockedOff);
            }
            public String suffix(Player p) {
                int lives = plugin.brawl().lives(p);
                return lives >= 0 ? TabText.livesSuffix(lives) : TabText.raceSuffix(plugin.brawl().book().of(p.getUniqueId()).wins);
            }
            public long below(Player p) { return 0; }              // (TAB's belowname is off here: config.yml condition)
            public String belowFancy(Player p) { return ""; }
        };
    }

    private Source deathmatch() {
        return new Source() {
            public String info(Player p) {
                Deathmatch.TabState t = plugin.deathmatch().tabState();
                return TabText.deathmatchInfo(t.resting(), t.leftMs(), plugin.deathmatch().roundKills(p.getName()), p.getName(),
                        t.leader(), t.leaderKills());
            }
            public String suffix(Player p) {
                return TabText.fightSuffix(plugin.deathmatch().roundKills(p.getName()), plugin.deathmatch().roundDeaths(p.getName()));
            }
            public long below(Player p) { return plugin.deathmatch().roundKills(p.getName()); }
            public String belowFancy(Player p) { return TabText.killsFancy(below(p)); }
        };
    }

    private Source museum() {
        return new Source() {
            public String info(Player p) { return TabText.museumInfo(plugin.season0().visitors()); }
            public String suffix(Player p) { return ""; }          // spectators: nothing to count
            public long below(Player p) { return 0; }              // (TAB's belowname is off here: config.yml condition)
            public String belowFancy(Player p) { return ""; }
        };
    }

    /**
     * Racing. Only what is kept for good: wins, podiums and bests change when a race, a lap or a run is over, so a driver who
     * holds Tab reads nothing about the race that is on (its standings stay out of the way while driving, DriveHud).
     */
    private Source race() {
        return new Source() {
            private RaceRun run(Player p) {
                RaceGame g = plugin.racing().game();             // (null with the cars off)
                return g == null ? null : g.run(p);
            }
            private String drift(Player p, RaceRun r) {
                double best = plugin.racing().game().drift.records().best(r.track.id, p.getUniqueId().toString());
                return best > 0 ? DriftRuns.number(best) : null;
            }
            public String info(Player p) {
                RaceRun r = run(p);
                String id = p.getUniqueId().toString();
                if (r == null) {
                    var t = plugin.racing().records().tally(id);
                    return TabText.raceLobbyInfo(t.races, t.wins, t.podiums);
                }
                if (r.track.drift()) return DriftRuns.practice(r.track) ? TabText.raceInfo(r.track.name, null, null)
                        : TabText.raceInfo(r.track.name, "best run", drift(p, r));
                if (r.track.proving()) return TabText.raceInfo(r.track.name, null, null);
                boolean race = r.mode == RaceRun.Mode.RACE;        // (laps of a race and of a time trial never share a board)
                var best = plugin.racing().records().personalOnTrack(race ? Records.Board.RACE : Records.Board.TRIAL, r.track.id, id);
                return TabText.raceInfo(r.track.name, race ? "best race lap" : "best lap", best == null ? null : best.time());
            }
            public String suffix(Player p) {
                RaceRun r = run(p);
                long wins = plugin.racing().records().tally(p.getUniqueId().toString()).wins;
                return r != null && r.track.drift() ? TabText.driftSuffix(drift(p, r), wins) : TabText.raceSuffix(wins);
            }
            public long below(Player p) { return 0; }              // (nothing over a car's roof: config.yml condition)
            public String belowFancy(Player p) { return ""; }
        };
    }
}
