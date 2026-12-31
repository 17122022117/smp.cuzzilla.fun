package fun.cuzzilla.smp.polish;

import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Mannequin;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.util.Vector;

/**
 * What the server does for the first time is slow: Java loads and links everything on the way. The first death took a tick of 100 ms on the
 * homelab's processor, the first hit 30 to 50, the first entity that any plugin makes 600. So it all happens once while the server starts:
 * every plugin is on, but nobody can be in the game or on their way in, because the server lets them in with its first tick. All of it on the
 * server's own thread (two threads that load classes which need each other can lock each other out for good).
 *
 * The two tables below hold one constructor for each kind of block and entity, written in the server's code: nothing in them comes from a data
 * pack or a plugin, so nothing is asked too early. The figure is there for this one moment only: never saved, with nothing that could drop and no
 * name that a message or a statistic could use. No player's record is touched.
 */
final class Warmup implements Listener {
    private static final int BLOWS = 36;

    private final SmpPolish plugin;

    Warmup(SmpPolish plugin) {
        this.plugin = plugin;
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onLoad(ServerLoadEvent e) {
        if (e.getType() != ServerLoadEvent.LoadType.STARTUP) return;
        World w = Bukkit.getWorlds().getFirst();
        Location at = w.getSpawnLocation();
        at.setY(w.getMaxHeight() - 4);
        long t0 = System.nanoTime();
        try {
            figure(at, 0, false);                                   // (the table of all entities)
            long t1 = System.nanoTime();
            boolean fights = !plugin.racing().active() && !plugin.museum().active() && !plugin.settings().on("season0.server");
            if (fights) plugin.graves().warm();                     // (the table of all blocks)
            long t2 = System.nanoTime();
            boolean died = fights && figure(at, BLOWS, true);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("entities", (t1 - t0) / 1e6);
            m.put("blocks", (t2 - t1) / 1e6);
            m.put("blows", (System.nanoTime() - t2) / 1e6);
            m.put("died", died);
            plugin.testHooks().log("SMPWARM", m);
        } catch (RuntimeException | LinkageError x) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "the warm-up didn't go through (the first hit and the first death may be slow ticks)", x);
        }
    }

    /** It comes, takes so many blows, and goes or dies of the last one. Whether it died. */
    private static boolean figure(Location at, int blows, boolean dies) {
        Mannequin figure = at.getWorld().spawn(at, Mannequin.class, m -> {
            m.setPersistent(false);
            m.setSilent(true);
            m.setInvisible(true);
            m.setGravity(false);
        });
        try {
            DamageSource by = DamageSource.builder(DamageType.MOB_ATTACK).build();
            for (int i = 0; i < blows; i++) {
                figure.setNoDamageTicks(0);
                figure.setHealth(20);
                figure.damage(2, by);
                figure.setVelocity(new Vector(0, 0.1, 0));
            }
            if (dies) {
                figure.setNoDamageTicks(0);
                figure.damage(1000, by);
            }
            return figure.isDead();
        } finally {
            figure.remove();
        }
    }
}
