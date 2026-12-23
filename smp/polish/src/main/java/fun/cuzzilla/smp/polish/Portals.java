package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.PortalFrame;
import fun.cuzzilla.smp.polish.core.PortalLinks;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.Orientable;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Nether portals link back (QoL batch 4 #2, docs/QOL4-PLAN.md). Going through portal A and coming out of B stores
 * B → A for that player; entering B again sends them to A (if A is still a lit portal of the same size), so two portals
 * that share one exit both lead back to themselves. Only players and only nether portals; everything else is vanilla.
 * The stored portal is handed to vanilla as the destination, so vanilla's own exit search still places the player.
 */
final class Portals implements Listener {
    private static final long PENDING_MS = 15_000;

    private final SmpPolish plugin;
    private final File file;
    private boolean broken;
    private final Map<UUID, PortalLinks> links = new HashMap<>();
    /** player → (source portal key, when): set on entering, turned into a link when they come out. */
    private final Map<UUID, Map.Entry<String, Long>> pending = new HashMap<>();
    private volatile Map<String, Object> last = Map.of();

    Portals(SmpPolish plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "portal-links.yml");
        load();
        plugin.testHooks().state("portal-links", a -> {
            Player p = a == null ? null : Bukkit.getPlayerExact(a.strip());
            PortalLinks l = p == null ? null : links.get(p.getUniqueId());
            return Map.of("links", l == null ? java.util.List.of() : l.lines(), "last", last);
        });
        plugin.testHooks().reset("portals", () -> { links.clear(); pending.clear(); last = Map.of(); save(); });
    }

    private boolean on(World w) {
        return plugin.settings().on("qol4-server.portals.enabled") && plugin.settings().play(w) && !plugin.museum().here(w);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPortal(PlayerPortalEvent e) {
        if (e.getCause() != PlayerTeleportEvent.TeleportCause.NETHER_PORTAL) return;
        Player p = e.getPlayer();
        if (!on(p.getWorld())) return;
        PortalFrame.Frame from = portalAt(p.getLocation());
        if (from == null) return;
        pending.put(p.getUniqueId(), Map.entry(from.key(), plugin.clock().millis()));
        PortalLinks l = links.get(p.getUniqueId());
        String back = l == null ? null : l.get(from.key());
        if (back == null) return;
        PortalFrame.Frame to = PortalFrame.Frame.parse(back);
        World tw = to == null ? null : Bukkit.getWorld(to.world());
        if (tw == null || !on(tw) || !PortalFrame.intact(to, isPortal(tw, to.axis()))) {
            l.forget(from.key());                            // gone or rebuilt: vanilla decides, the link is forgotten
            save();
            record(p, "stale", from.key(), back);
            return;
        }
        double[] c = to.centre();
        Location dest = new Location(tw, c[0], c[1], c[2], p.getLocation().getYaw(), p.getLocation().getPitch());
        e.setTo(dest);
        record(p, "linked", from.key(), back);
        Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline()) plugin.hints().offer(p, "portals"); }, 60);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onArrive(PlayerChangedWorldEvent e) {
        Player p = e.getPlayer();
        var pend = pending.get(p.getUniqueId());
        if (pend == null) return;
        // a few tries: the player is placed in the exit portal, but a chunk may still be settling for a tick
        int[] tries = {0};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (!p.isOnline() || ++tries[0] > 10 || pending.get(p.getUniqueId()) != pend) { task.cancel(); return; }
            if (plugin.clock().millis() - pend.getValue() > PENDING_MS) { pending.remove(p.getUniqueId()); task.cancel(); return; }
            PortalFrame.Frame arrival = portalAt(p.getLocation());
            if (arrival == null) return;
            task.cancel();
            pending.remove(p.getUniqueId());
            if (!on(p.getWorld())) return;
            links.computeIfAbsent(p.getUniqueId(), u -> new PortalLinks()).link(arrival.key(), pend.getKey());
            save();
            record(p, "stored", arrival.key(), pend.getKey());
        }, 1, 2);
    }

    /** The portal whose blocks the player's body touches (feet first, then head, then a block around). */
    private PortalFrame.Frame portalAt(Location at) {
        World w = at.getWorld();
        int bx = at.getBlockX(), by = at.getBlockY(), bz = at.getBlockZ();
        for (int dy : new int[] {0, 1, -1, 2})
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++) {
                    var b = w.getBlockAt(bx + dx, by + dy, bz + dz);
                    if (b.getType() != Material.NETHER_PORTAL) continue;
                    char axis = b.getBlockData() instanceof Orientable o && o.getAxis() == org.bukkit.Axis.Z ? 'z' : 'x';
                    PortalFrame.Frame f = PortalFrame.find(w.getName(), b.getX(), b.getY(), b.getZ(), axis, isPortal(w, axis));
                    if (f != null) return f;
                }
        return null;
    }

    private static PortalFrame.IsPortal isPortal(World w, char axis) {
        return (x, y, z) -> {
            if (y < w.getMinHeight() || y >= w.getMaxHeight() || !w.isChunkLoaded(x >> 4, z >> 4)) return false;
            var b = w.getBlockAt(x, y, z);
            if (b.getType() != Material.NETHER_PORTAL) return false;
            char a = b.getBlockData() instanceof Orientable o && o.getAxis() == org.bukkit.Axis.Z ? 'z' : 'x';
            return a == axis;
        };
    }

    private void record(Player p, String what, String from, String to) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("player", p.getName());
        m.put("event", what);
        m.put("from", from);
        m.put("to", to);
        last = m;
        plugin.testHooks().log("SMPPORTAL", m);
    }

    // ------------------------------------------------------------------ persistence
    private void load() {
        SafeYaml.Loaded loaded = SafeYaml.load(file, plugin.getLogger());
        if (loaded.broken()) {
            broken = true;
            if (plugin.relay() != null) plugin.relay().admin("portal links: " + loaded.note());
            return;
        }
        var s = loaded.yaml().getConfigurationSection("links");
        if (s == null) return;
        for (String k : s.getKeys(false)) {
            try {
                links.put(UUID.fromString(k), PortalLinks.of(s.getStringList(k)));
            } catch (IllegalArgumentException ignored) {
                // not a player id: skipped
            }
        }
    }

    private void save() {
        if (broken) return;
        YamlConfiguration y = new YamlConfiguration();
        links.forEach((u, l) -> { if (l.size() > 0) y.set("links." + u, l.lines()); });
        try {
            SafeYaml.save(y, file);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "could not save " + file, ex);
        }
    }
}
