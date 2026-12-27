package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.LookLines;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Look-at lines only the server knows (QoL batch 4 #13 + #17's owner line): breeding cooldown, love mode, how long a
 * baby takes to grow up, a tamed animal's owner (works for offline owners too). Answered only for an entity within the
 * player's reach + {@link #SLACK} blocks that they really look at (a server ray-trace with a little tolerance, not
 * through blocks). The client asks over `smp:qol` (QolNet, worker B), which calls {@link #lines}.
 */
final class LookInfo {
    static final double SLACK = 2.0;
    static final double TOLERANCE = 0.3;

    private final SmpPolish plugin;

    LookInfo(SmpPolish plugin) {
        this.plugin = plugin;
        // "<viewer> <entity uuid>": what that player would be told about it
        plugin.testHooks().state("look-info", a -> {
            String[] p = a == null ? new String[0] : a.strip().split("\\s+");
            Player viewer = p.length == 2 ? Bukkit.getPlayerExact(p[0]) : null;
            Entity target = null;
            try {
                if (p.length == 2 && p[1].startsWith("@")) {            // a selector, e.g. @e[tag=cow,limit=1]
                    var found = Bukkit.selectEntities(Bukkit.getConsoleSender(), p[1]);
                    target = found.isEmpty() ? null : found.get(0);
                } else if (p.length == 2) target = Bukkit.getEntity(UUID.fromString(p[1]));
            } catch (IllegalArgumentException ignored) {
                // not a uuid / not a selector
            }
            if (viewer == null || target == null) return Map.of("error", "state look-info <viewer> <entity uuid | selector>");
            return Map.of("lines", lines(viewer, target), "looking", looksAt(viewer, target));
        });
    }

    /** The lines for this viewer about this entity; empty = nothing to say (or not allowed to say it). */
    List<String> lines(Player viewer, Entity target) {
        if (!plugin.settings().on("qol4-server.look-info.enabled") || !plugin.settings().play(viewer.getWorld())
                || plugin.museum().here(viewer.getWorld()) || !(target instanceof Animals an) || !target.isValid()) return List.of();
        if (!looksAt(viewer, target)) return List.of();
        String owner = null;
        if (target instanceof Tameable t && t.isTamed() && t.getOwnerUniqueId() != null) {
            String n = Bukkit.getOfflinePlayer(t.getOwnerUniqueId()).getName();
            owner = n == null ? "someone" : n;
        }
        int together = plugin.animals(target);
        return LookLines.lines(together, new LookLines.Animal(true, an.getAge(), an.isLoveMode(), an.getAgeLock(), owner));
    }

    /** Same world, within reach + slack, on the crosshair (with a little tolerance) and not behind a block. */
    boolean looksAt(Player viewer, Entity target) {
        if (!viewer.getWorld().equals(target.getWorld())) return false;
        var attr = viewer.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        double reach = (attr == null ? 3.0 : attr.getValue()) + SLACK;
        Vector eye = viewer.getEyeLocation().toVector();
        Vector dir = viewer.getEyeLocation().getDirection();
        BoundingBox box = target.getBoundingBox().clone().expand(TOLERANCE);
        if (box.contains(eye)) return true;
        RayTraceResult hit = box.rayTrace(eye, dir, reach);
        if (hit == null) return false;
        double dist = hit.getHitPosition().distance(eye);
        RayTraceResult wall = viewer.getWorld().rayTraceBlocks(viewer.getEyeLocation(), dir, dist, FluidCollisionMode.NEVER, true);
        return wall == null || wall.getHitPosition().distance(eye) >= dist;
    }
}
