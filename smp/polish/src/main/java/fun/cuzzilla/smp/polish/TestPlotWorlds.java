package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.TestPlotRules;
import io.papermc.paper.event.entity.EntityPortalReadyEvent;
import net.kyori.adventure.util.TriState;
import org.bukkit.Bukkit;
import org.bukkit.GameRule;
import org.bukkit.GameRules;
import org.bukkit.NamespacedKey;
import org.bukkit.PortalType;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The test plot's worlds (owner 2026-12-23):
 * <ul>
 *   <li>animals: natural spawning on with monsters off (gamerules spawn_mobs / spawn_monsters from
 *       {@code test-guard.animals}); TestGuard lets passive mobs in.</li>
 *   <li>a small test nether ({@code test-guard.test-nether}): the real Nether stays off in the test phase
 *       (SMP_ALLOW_NETHER false), so a portal lit on the plot leads here (and back) through Paper's portal-ready event:
 *       vanilla then finds or builds the exit portal in that world like in any nether, and Portals' link-back works on
 *       top of it. NETHER environment, 256-block border, no structures, the plot's rules (Settings adds it to the test
 *       plot worlds, so TestGuard and every play() feature treat it as the plot).</li>
 * </ul>
 * Never in the season: the world is only created or loaded while a test plot world is loaded on this server
 * (core/TestPlotRules.netherActive); the season phase loads "world", never "testworld". Its folder lives with the
 * plot's world data (Paper keeps a plugin world under the level's dimensions), so it goes wherever the plot goes.
 */
final class TestPlotWorlds implements Listener {
    private final SmpPolish plugin;

    TestPlotWorlds(SmpPolish plugin) {
        this.plugin = plugin;
        // at startup, once the worlds are loaded: the plot's spawning rules, then its nether. Not on reload: a reload
        // must not rewrite gamerules of a world that only just became the plot (the e2e's override)
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (World w : Bukkit.getWorlds()) if (plot(w) && !w.getName().equals(TestPlotRules.NETHER)) rules(w);
            nether();
        });
        plugin.testHooks().state("test-nether", a -> {
            World n = Bukkit.getWorld(TestPlotRules.NETHER);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("active", active());
            m.put("loaded", n != null);
            if (n != null) {
                m.put("environment", n.getEnvironment().name());
                m.put("border", n.getWorldBorder().getSize());
                m.put("plot", plugin.settings().testPlot(n));
                m.put("folder", n.getWorldPath().toString());
                m.put("spawn_monsters", n.getGameRuleValue(GameRules.SPAWN_MONSTERS));
            }
            return m;
        });
    }

    private boolean plot(World w) { return plugin.settings().testPlot(w); }

    boolean active() {
        Set<String> loaded = new HashSet<>();
        for (World w : Bukkit.getWorlds()) loaded.add(w.getName());
        return TestPlotRules.netherActive(plugin.publicConfig().getBoolean("test-guard.enabled", true) && plugin.settings().on("test-guard.enabled"),
                plugin.settings().on("test-guard.test-nether"), plugin.settings().testPlotWorlds(), loaded,
                plugin.sideServer(), plugin.museum() != null && plugin.museum().active());
    }

    /** The test nether, created or loaded if the plot is active; null otherwise (never in the season). */
    World nether() {
        World n = Bukkit.getWorld(TestPlotRules.NETHER);
        if (n != null || !active()) return n;
        long t0 = System.nanoTime();
        n = new WorldCreator(TestPlotRules.NETHER, new NamespacedKey("smp", TestPlotRules.NETHER))
                .environment(World.Environment.NETHER)
                .seed("smp-test-plot".hashCode())
                .generateStructures(false)
                .keepSpawnLoaded(TriState.FALSE)
                .createWorld();
        if (n == null) {
            plugin.getLogger().warning("test nether: could not be created");
            return null;
        }
        n.getWorldBorder().setCenter(0, 0);
        n.getWorldBorder().setSize(TestPlotRules.NETHER_BORDER);
        n.setGameRule(GameRules.MOB_GRIEFING, false);
        n.setGameRule(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, 0);
        World plot = plotOverworld();
        if (plot != null) n.setDifficulty(plot.getDifficulty());
        rules(n);
        plugin.getLogger().info("test nether: ready (" + (System.nanoTime() - t0) / 1_000_000 + " ms, border "
                + TestPlotRules.NETHER_BORDER + ")");
        return n;
    }

    private void rules(World w) {
        for (var r : TestPlotRules.gamerules(plugin.settings().on("test-guard.animals")).entrySet()) {
            GameRule<Boolean> rule = switch (r.getKey()) {
                case "spawn_mobs" -> GameRules.SPAWN_MOBS;
                case "spawn_monsters" -> GameRules.SPAWN_MONSTERS;
                default -> null;
            };
            if (rule != null) w.setGameRule(rule, r.getValue());
        }
    }

    /** The plot's overworld: the first loaded test plot world that isn't the test nether. */
    private World plotOverworld() {
        for (World w : Bukkit.getWorlds())
            if (plot(w) && !w.getName().equals(TestPlotRules.NETHER) && w.getEnvironment() == World.Environment.NORMAL) return w;
        return null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPortalReady(EntityPortalReadyEvent e) {
        if (e.getPortalType() != PortalType.NETHER) return;
        World from = e.getEntity().getWorld();
        if (!plot(from) || !plugin.settings().on("test-guard.test-nether")) {
            if (e.getEntity() instanceof org.bukkit.entity.Player)
                plugin.testHooks().log("SMPTESTNETHER", Map.of("event", "not-plot", "from", from.getName(),
                        "plot", plot(from), "plots", String.valueOf(plugin.settings().testPlotWorlds())));
            return;
        }
        if (from.getName().equals(TestPlotRules.NETHER)) {
            World back = plotOverworld();
            if (back != null) e.setTargetWorld(back);
            if (e.getEntity() instanceof org.bukkit.entity.Player p)
                plugin.testHooks().log("SMPTESTNETHER", Map.of("event", "back", "player", p.getName(), "to", back == null ? "" : back.getName()));
            return;
        }
        if (from.getEnvironment() != World.Environment.NORMAL) return;
        World n = nether();
        if (n != null) e.setTargetWorld(n);
        if (e.getEntity() instanceof org.bukkit.entity.Player p)
            plugin.testHooks().log("SMPTESTNETHER", Map.of("event", n != null ? "routed" : "inactive", "player", p.getName()));
    }
}
