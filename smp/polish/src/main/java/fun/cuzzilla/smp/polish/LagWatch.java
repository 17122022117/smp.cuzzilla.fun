package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.LagPolicy;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lag watchdog (owner, batch 2). Every {@code sample-seconds} the average tick time feeds {@link LagPolicy}: sustained
 * lag → an owner note naming the busiest chunk (entities, block entities, redstone). The view distance is
 * {@link ViewDistance}'s (per player, 12-23). Test mode can feed fake tick times (state "lag-feed").
 */
final class LagWatch {
    private final SmpPolish plugin;
    private final SeasonGuard guard;
    private LagPolicy policy;
    private Double fake;   // test mode only

    LagWatch(SmpPolish plugin, SeasonGuard guard) {
        this.plugin = plugin;
        this.guard = guard;
        reload();
        long every = Math.max(1, cfg().getLong("sample-seconds")) * 20L;
        Bukkit.getScheduler().runTaskTimer(plugin, this::sample, every, every);
        plugin.testHooks().state("lag-feed", a -> {          // "<mspt>" or "off"
            fake = a == null || a.strip().equals("off") ? null : Double.parseDouble(a.strip());
            return Map.of("fake", fake == null ? "off" : fake);
        });
        plugin.testHooks().reset("lag", () -> {
            fake = null;
            reload();
        });
    }

    private ConfigurationSection cfg() {
        return plugin.settings().merged().getConfigurationSection("lag-watch");
    }

    void reload() {
        ConfigurationSection c = cfg();
        policy = new LagPolicy(new LagPolicy.Limits(c.getDouble("alert-ms"), c.getInt("alert-seconds"),
                c.getInt("alert-cooldown-seconds")));
    }

    private List<World> worlds() {
        List<World> out = new ArrayList<>();
        for (World w : Bukkit.getWorlds()) if (plugin.settings().qol(w)) out.add(w);
        return out;
    }

    private void sample() {
        if (!plugin.settings().on("lag-watch.enabled")) return;
        double mspt = fake != null ? fake : Bukkit.getServer().getAverageTickTime();
        if (policy.sample(mspt, plugin.clock().millis())) alert(mspt);
    }

    /** The busiest loaded chunk in the season worlds: entities + block entities / 4 + last redstone score / 20. */
    private void alert(double mspt) {
        Chunk worst = null;
        double worstScore = -1;
        int ents = 0, tiles = 0, red = 0;
        for (World w : worlds())
            for (Chunk c : w.getLoadedChunks()) {
                int e = c.getEntities().length, t = c.getTileEntities(false).length;
                int r = guard.meter().lastScore(SeasonGuard.id(w, c.getX(), c.getZ()));
                double s = e + t / 4.0 + r / 20.0;
                if (s > worstScore) {
                    worstScore = s;
                    worst = c;
                    ents = e;
                    tiles = t;
                    red = r;
                }
            }
        String text = "server lagging: " + Math.round(mspt) + " ms/tick (50 = full speed)";
        if (worst == null) guard.note("lag", null, 0, 0, text);
        else guard.note("lag", worst.getWorld(), (worst.getX() << 4) + 8, (worst.getZ() << 4) + 8,
                text + "; busiest chunk: " + ents + " entities, " + tiles + " block entities, " + red + " redstone points/s");
    }
}
