package fun.cuzzilla.smp.polish;

import com.destroystokyo.paper.event.player.PlayerClientOptionsChangeEvent;
import fun.cuzzilla.smp.polish.core.ViewCap;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.ChunkLoadEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Dynamic view distance (owner 12-23, docs/VIEW-DISTANCE-PLAN.md). Every player's Paper view distance (chunks loaded
 * and sent around them; the simulation distance stays the server's) is min(their client's render distance, cap), and
 * the cap ({@link ViewCap}) follows the server's health: Paper's average tick time, the players online and how many
 * chunks are being generated (fresh terrain outside the pre-generated area). Changes reach the client as vanilla's
 * chunk-radius packet; our client's Render Distance slider then shows "(actual: N)".
 * <p>
 * {@code view-distance.enabled: auto} = on for the smp, off on the side servers (they keep server.properties').
 * Ops: {@code /smppolish view}. Test mode: states "view" and "view-feed &lt;mspt&gt; [new chunks/s] | off".
 */
final class ViewDistance implements Listener {
    private static ViewDistance instance;

    private final SmpPolish plugin;
    private ViewCap cap;
    private Double fakeMspt;   // test mode only
    private Double fakeGen;    // test mode only
    private long lastSample;
    private int newChunks;
    private double genRate;    // new chunks per second, ~20 s average
    private double lastMspt;
    private boolean wasOn;
    private final Map<java.util.UUID, Integer> playerNew = new java.util.HashMap<>();   // new chunks near them since the last sample
    private final Map<java.util.UUID, Double> playerGen = new java.util.HashMap<>();    // ~10 s average, per second
    private final Map<String, Double> fakePlayerGen = new java.util.HashMap<>();        // test mode only     // switched off by a reload: players go back to the server's view distance

    ViewDistance(SmpPolish plugin) {
        this.plugin = plugin;
        instance = this;
        this.cap = new ViewCap(limits());
        this.lastSample = plugin.clock().millis();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20, 20);
        plugin.testHooks().state("view-feed", a -> {                 // "<mspt> [gen/s]" or "off"
            String[] p = a == null ? new String[0] : a.strip().split("\\s+");
            boolean off = p.length == 0 || p[0].equals("off");
            fakeMspt = off ? null : Double.valueOf(p[0]);
            fakeGen = off || p.length < 2 ? null : Double.valueOf(p[1]);
            return Map.of("mspt", fakeMspt == null ? "off" : fakeMspt, "gen", fakeGen == null ? "off" : fakeGen);
        });
        plugin.testHooks().state("view", a -> state());
        plugin.testHooks().state("view-gen", a -> {                   // "<player> <new chunks/s>" or "<player> off"
            String[] p = a == null ? new String[0] : a.strip().split("\\s+");
            if (p.length == 2) {
                if (p[1].equals("off")) fakePlayerGen.remove(p[0]);
                else fakePlayerGen.put(p[0], Double.valueOf(p[1]));
            }
            applyAll();
            return Map.of("fake", fakePlayerGen);
        });
        plugin.testHooks().reset("view", () -> {
            fakeMspt = null;
            fakeGen = null;
            fakePlayerGen.clear();
            cap = new ViewCap(limits());
            lastSample = plugin.clock().millis();
            applyAll();
        });
        if (on()) plugin.getLogger().info("dynamic view distance: on (" + describe() + ")");
    }

    /** The live controller (null before smp-polish enabled it): ops readout, stats export. */
    static ViewDistance get() {
        return instance;
    }

    private ConfigurationSection cfg() {
        return plugin.settings().merged().getConfigurationSection("view-distance");
    }

    boolean on() {
        String mode = String.valueOf(plugin.settings().merged().get("view-distance.enabled", "auto")).strip().toLowerCase();
        if (mode.equals("true") || mode.equals("on")) return true;
        if (!mode.equals("auto")) return false;
        return !plugin.kitpvp().active() && !plugin.deathmatch().active() && !plugin.season0().active() && !plugin.plots().active()
                && !plugin.racing().active() && !plugin.brawl().active();      // every change makes the client draw its whole world again: gone for a third of a second, at 35 blocks/s
    }

    private ViewCap.Limits limits() {
        ConfigurationSection c = cfg();
        return new ViewCap.Limits(c.getInt("floor"), c.getInt("normal"), c.getInt("ceiling"), c.getDouble("down-ms"),
                c.getInt("down-seconds"), c.getDouble("hard-ms"), c.getDouble("up-ms"), c.getDouble("boost-ms"),
                c.getInt("up-seconds"), c.getInt("hold-seconds"), c.getInt("crowd"), c.getDouble("gen-per-second"),
                c.getDouble("player-gen-per-second"));
    }

    int cap() {
        return cap.cap();
    }

    private void tick() {
        long now = plugin.clock().millis();
        long every = Math.max(1, cfg().getLong("sample-seconds")) * 1000L;
        if (now - lastSample < every) return;
        double dt = Math.max(1, now - lastSample) / 1000.0;
        lastSample = now;
        double rate = newChunks / dt;
        newChunks = 0;
        genRate += (rate - genRate) * Math.min(1, dt / 20.0);
        double k = Math.min(1, dt / 10.0);
        playerGen.keySet().retainAll(Bukkit.getOnlinePlayers().stream().map(Player::getUniqueId).toList());
        for (Player p : Bukkit.getOnlinePlayers()) {
            double r = playerNew.getOrDefault(p.getUniqueId(), 0) / dt;
            playerGen.merge(p.getUniqueId(), r * k, (old, x) -> old + (r - old) * k);
        }
        playerNew.clear();
        boolean on = on();
        if (wasOn && !on) {
            for (Player p : Bukkit.getOnlinePlayers()) p.setViewDistance(-1);   // -1 = the world's (server.properties)
            plugin.getLogger().info("dynamic view distance: off, everyone back to " + Bukkit.getViewDistance());
        }
        wasOn = on;
        if (!on) return;
        try {
            cap.limits(limits());
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("view-distance: bad floor/normal/ceiling (" + e.getMessage() + "), kept " + describe());
        }
        lastMspt = fakeMspt != null ? fakeMspt : Bukkit.getServer().getAverageTickTime();
        double gen = fakeGen != null ? fakeGen : genRate;
        int before = cap.cap();
        int after = cap.sample(lastMspt, Bukkit.getOnlinePlayers().size(), gen, now);
        if (after != before) {
            plugin.getLogger().info("view distance cap " + before + " -> " + after + " (" + cap.reason().name().toLowerCase()
                    + ", " + Math.round(lastMspt) + " ms/tick, " + Bukkit.getOnlinePlayers().size() + " online, "
                    + Math.round(gen) + " new chunks/s)");
            plugin.testHooks().log("SMPVIEW", Map.of("from", before, "to", after, "reason", cap.reason().name()));
        }
        applyAll();   // also catches anyone whose distance something else changed
    }

    private void applyAll() {
        if (!on()) return;
        for (Player p : Bukkit.getOnlinePlayers()) apply(p, p.getClientViewDistance());
    }

    private double gen(Player p) {
        Double fake = fakePlayerGen.get(p.getName());
        return fake != null ? fake : playerGen.getOrDefault(p.getUniqueId(), 0.0);
    }

    private void apply(Player p, int requested) {
        int want = cap.forPlayer(requested, gen(p));
        try {
            if (p.getViewDistance() != want) p.setViewDistance(want);
        } catch (RuntimeException e) {
            plugin.getLogger().warning("view-distance: could not set " + p.getName() + " to " + want + ": " + e);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void join(PlayerJoinEvent e) {
        if (on()) apply(e.getPlayer(), e.getPlayer().getClientViewDistance());
    }

    /** The player moved their Render Distance slider (our client tells the server at once, vanilla on closing). */
    @EventHandler
    void options(PlayerClientOptionsChangeEvent e) {
        if (!e.hasViewDistanceChanged()) return;
        Player p = e.getPlayer();
        int requested = e.getViewDistance();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (p.isOnline() && on()) apply(p, requested);
        });
    }

    /** New terrain: counted for the server and for the nearest player (the one whose flight made it). */
    @EventHandler
    void chunk(ChunkLoadEvent e) {
        if (!e.isNewChunk()) return;
        newChunks++;
        int cx = e.getChunk().getX(), cz = e.getChunk().getZ();
        Player near = null;
        int best = Integer.MAX_VALUE;
        for (Player p : e.getWorld().getPlayers()) {
            int d = Math.max(Math.abs((p.getLocation().getBlockX() >> 4) - cx), Math.abs((p.getLocation().getBlockZ() >> 4) - cz));
            if (d < best && d <= p.getViewDistance() + 2) {
                best = d;
                near = p;
            }
        }
        if (near != null) playerNew.merge(near.getUniqueId(), 1, Integer::sum);
    }

    private String describe() {
        ViewCap.Limits l = cap.limits();
        return "cap " + cap.cap() + ", floor " + l.floor() + " · normal " + l.normal() + " · ceiling " + l.ceiling();
    }

    /** /smppolish view: the cap, why, and every player's asked/given. */
    List<String> report() {
        List<String> out = new ArrayList<>();
        if (!on()) {
            out.add("dynamic view distance is off here (server view distance " + Bukkit.getViewDistance() + ").");
            return out;
        }
        out.add("view distance " + describe() + " · last change: " + cap.reason().name().toLowerCase());
        out.add(Math.round(lastMspt * 10) / 10.0 + " ms/tick (50 = full speed) · " + Math.round(genRate * 10) / 10.0
                + " new chunks/s · " + Bukkit.getOnlinePlayers().size() + " online");
        StringBuilder b = new StringBuilder();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (b.length() > 0) b.append(", ");
            b.append(p.getName()).append(' ').append(p.getViewDistance()).append('/').append(p.getClientViewDistance());
            if (gen(p) >= cap.limits().playerGenPerSecond()) b.append(" (new terrain)");
        }
        if (b.length() > 0) out.add("given/asked: " + b);
        return out;
    }

    private Map<String, Object> state() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("on", on());
        m.put("cap", cap.cap());
        m.put("reason", cap.reason().name());
        m.put("mspt", lastMspt);
        m.put("gen", genRate);
        Map<String, Object> players = new TreeMap<>();
        for (Player p : Bukkit.getOnlinePlayers())
            players.put(p.getName(), Map.of("asked", p.getClientViewDistance(), "view", p.getViewDistance(),
                    "send", p.getSendViewDistance(), "sim", p.getSimulationDistance(), "gen", gen(p)));
        m.put("players", players);
        return m;
    }
}
