package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.TestPlotRules;
import io.papermc.paper.event.entity.EntityPortalReadyEvent;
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
    private boolean failed;

    TestPlotWorlds(SmpPolish plugin) {
        this.plugin = plugin;
        // at startup, once the worlds are loaded: the plot's spawning rules, then its nether. Not on reload: a reload
        // must not rewrite gamerules of a world that only just became the plot (the e2e's override)
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (World w : Bukkit.getWorlds()) if (plot(w) && !w.getName().equals(TestPlotRules.NETHER)) rules(w);
            nether();
        });
        // a world can't be created while the worlds tick (a portal is handled inside that): it is made here, ahead of
        // time, as soon as the plot is active (startup, or a reload that made a world the plot); the portal handlers
        // only ever use a loaded one
        Bukkit.getScheduler().runTaskTimer(plugin, () -> { if (Bukkit.getWorld(TestPlotRules.NETHER) == null) nether(); }, 100, 100);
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

    /** The test nether if it is loaded and the plot is active (never creates: safe inside a world tick). */
    private World loaded() {
        World n = Bukkit.getWorld(TestPlotRules.NETHER);
        return n != null && active() ? n : null;
    }

    /** The test nether, created or loaded if the plot is active; null otherwise (never in the season). Not from inside
     *  a world tick (Paper refuses to create a world then). */
    World nether() {
        World n = Bukkit.getWorld(TestPlotRules.NETHER);
        if (n != null || !active()) return n;
        long t0 = System.nanoTime();
        try {
            n = WorldCreator.name(TestPlotRules.NETHER)            // key minecraft:testnether (a name and an own key must match)
                    .environment(World.Environment.NETHER)
                    .seed("smp-test-plot".hashCode())
                    .generateStructures(false)
                    .createWorld();
        } catch (RuntimeException ex) {
            if (!failed) plugin.getLogger().warning("test nether: could not be created: " + ex);
            failed = true;                                   // said once; the timer tries again quietly
            return null;
        }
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

    /** Second line of routing: the portal event (fired before vanilla searches for the exit portal, in the event's
     *  target world). With the real Nether loaded (the e2e's world) a plot portal still goes to the test nether. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPortal(org.bukkit.event.player.PlayerPortalEvent e) {
        if (e.getCause() != org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.NETHER_PORTAL) return;
        org.bukkit.Location to = reroute(e.getFrom(), e.getTo());
        plugin.testHooks().log("SMPTESTNETHER", Map.of("event", "portal", "player", e.getPlayer().getName(),
                "from", e.getFrom().getWorld().getName(), "to", e.getTo() == null ? "" : e.getTo().getWorld().getName(),
                "rerouted", to != null));
        if (to != null) e.setTo(to);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onEntityPortal(org.bukkit.event.entity.EntityPortalEvent e) {
        if (e.getPortalType() != PortalType.NETHER) return;
        org.bukkit.Location to = reroute(e.getFrom(), e.getTo());
        if (to != null) e.setTo(to);
    }

    /** Where a nether portal from a plot world should lead instead (null: leave it). Vanilla's 8:1 scale. */
    private org.bukkit.Location reroute(org.bukkit.Location from, org.bukkit.Location to) {
        World fw = from.getWorld();
        if (to == null || !plot(fw) || !plugin.settings().on("test-guard.test-nether")) return null;
        if (fw.getName().equals(TestPlotRules.NETHER)) {
            World back = plotOverworld();
            if (back == null || back.equals(to.getWorld())) return null;
            return new org.bukkit.Location(back, from.getX() * 8, to.getY(), from.getZ() * 8, to.getYaw(), to.getPitch());
        }
        if (fw.getEnvironment() != World.Environment.NORMAL) return null;
        World n = loaded();
        if (n == null || n.equals(to.getWorld())) return null;
        double half = TestPlotRules.NETHER_BORDER / 2.0 - 16;
        double x = Math.max(-half, Math.min(half, from.getX() / 8)), z = Math.max(-half, Math.min(half, from.getZ() / 8));
        return new org.bukkit.Location(n, x, Math.max(32, Math.min(100, to.getY())), z, to.getYaw(), to.getPitch());
    }

    /** The plot's overworld: the first loaded test plot world that isn't the test nether. */
    private World plotOverworld() {
        for (World w : Bukkit.getWorlds())
            if (plot(w) && !w.getName().equals(TestPlotRules.NETHER) && w.getEnvironment() == World.Environment.NORMAL) return w;
        return null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPortalReady(EntityPortalReadyEvent e) {
        if (e.getEntity() instanceof org.bukkit.entity.Player p)
            plugin.testHooks().log("SMPTESTNETHER", Map.of("event", "ready", "player", p.getName(), "type", String.valueOf(e.getPortalType()),
                    "target", e.getTargetWorld() == null ? "" : e.getTargetWorld().getName()));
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
        World n = loaded();
        if (n != null) e.setTargetWorld(n);
        if (e.getEntity() instanceof org.bukkit.entity.Player p)
            plugin.testHooks().log("SMPTESTNETHER", Map.of("event", n != null ? "routed" : "inactive", "player", p.getName()));
    }
}
