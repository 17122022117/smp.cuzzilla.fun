package fun.cuzzilla.smp.polish;

import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.Lockable;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Cat;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;

/**
 * Could this player open this container right now, the way vanilla would let them? One answer for every QoL feature
 * that reaches into a container without opening it (quick-stack, chest peek), so the two never disagree
 * (docs/QOL4-PLAN.md § 7). Only real chests, trapped chests, barrels and placed shulker boxes count. Never ender chests
 * (per player), mailboxes, graves, vaults, lucky blocks, the Gunsmith's Bench, the signal pod or any plugin GUI.
 */
final class ContainerAccess {
    private final SmpPolish plugin;

    ContainerAccess(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("can-open", a -> {             // `state can-open <player> <x> <y> <z>`
            String[] v = a.trim().split("\\s+");
            Player p = org.bukkit.Bukkit.getPlayerExact(v[0]);
            if (p == null) return java.util.Map.of("error", "no player");
            Block b = p.getWorld().getBlockAt(Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3]));
            return java.util.Map.of("why", why(p, b), "open", canOpen(p, b));
        });
    }

    static boolean isKind(Material m) {
        return m == Material.CHEST || m == Material.TRAPPED_CHEST || m == Material.BARREL || Tag.SHULKER_BOXES.isTagged(m);
    }

    boolean canOpen(Player p, Block b) {
        return why(p, b).isEmpty();
    }

    /** "" when the player could open it; else the first reason they couldn't (tests and logs). */
    String why(Player p, Block b) {
        if (b == null || !p.isOnline() || p.isDead()) return "player";
        if (!b.getWorld().equals(p.getWorld())) return "world";
        if (!plugin.settings().play(b.getWorld()) || plugin.museum().here(b.getWorld())) return "not-play";
        if (p.getGameMode() == org.bukkit.GameMode.SPECTATOR) return "spectator";
        if (!isKind(b.getType())) return "kind";
        if (special(b)) return "special";
        BlockState st = b.getState(false);
        if (!(st instanceof Container c)) return "kind";
        if (st instanceof Lockable l && l.isLocked()) return "locked";
        if (plugin.bases() != null && !plugin.bases().mayOpen(p, b)) return "base";
        if (!opens(b)) return "blocked";
        if (!(c.getInventory().getHolder(false) instanceof InventoryHolder h)
                || !(h instanceof Container || h instanceof DoubleChest)) return "holder";
        if (!seen(p, b)) return "sight";
        return "";
    }

    /** A block one of our features owns, even if it looks like a chest or a barrel. */
    private boolean special(Block b) {
        return (plugin.drops() != null && plugin.drops().isPodBlock(b))
                || (plugin.mailboxes() != null && plugin.mailboxes().isMailbox(b))
                || (plugin.graves() != null && plugin.graves().isGrave(b))
                || (plugin.lucky() != null && plugin.lucky().isLucky(b))
                || (plugin.gunBench() != null && plugin.gunBench().isBench(b))
                || (plugin.shops() != null && plugin.shops().isBody(b))
                || (plugin.shopsCore() != null && plugin.shopsCore().isOrphanBody(b));   // a body nobody knows: closed for repairs        // chest shops: quick-stack + peek skip bodies
    }

    /** Vanilla's own refusals: a chest (either half of a double) under a solid block or a sitting cat; a shulker box
     *  whose lid would hit a block. Barrels always open. */
    static boolean opens(Block b) {
        Material m = b.getType();
        if (m == Material.CHEST || m == Material.TRAPPED_CHEST) {
            for (Block half : halves(b)) if (chestBlocked(half)) return false;
            return true;
        }
        if (Tag.SHULKER_BOXES.isTagged(m) && b.getBlockData() instanceof Directional d) {
            BlockFace f = d.getFacing();
            Block next = b.getRelative(f);
            // the lid rises half a block out of the facing side: the half of the next block that touches us
            double x0 = f.getModX() < 0 ? 0.5 : 0, x1 = f.getModX() > 0 ? 0.5 : 1;
            double y0 = f.getModY() < 0 ? 0.5 : 0, y1 = f.getModY() > 0 ? 0.5 : 1;
            double z0 = f.getModZ() < 0 ? 0.5 : 0, z1 = f.getModZ() > 0 ? 0.5 : 1;
            double e = 1.0E-6;
            return !next.getCollisionShape().overlaps(new BoundingBox(x0 + e, y0 + e, z0 + e, x1 - e, y1 - e, z1 - e));
        }
        return true;
    }

    private static boolean chestBlocked(Block half) {
        Block above = half.getRelative(BlockFace.UP);
        if (above.getType().isOccluding()) return true;
        BoundingBox box = BoundingBox.of(above);
        for (var en : half.getWorld().getNearbyEntities(box, x -> x instanceof Cat)) {
            if (en instanceof Cat cat && cat.isSitting()) return true;
        }
        return false;
    }

    /** The chest and, for a double chest, its other half. */
    static List<Block> halves(Block b) {
        List<Block> out = new ArrayList<>(2);
        out.add(b);
        if (b.getState(false) instanceof Chest ch && ch.getInventory().getHolder(false) instanceof DoubleChest dc) {
            for (InventoryHolder side : new InventoryHolder[]{dc.getLeftSide(false), dc.getRightSide(false)}) {
                if (side instanceof Chest c && !c.getBlock().equals(b)) out.add(c.getBlock());
            }
        }
        return out;
    }

    /** Line of sight from the eyes to the container (either chest half): a ray to its centre or to a face centre must
     *  hit the container first. A container behind a wall doesn't count. */
    private static boolean seen(Player p, Block b) {
        Location eye = p.getEyeLocation();
        List<Block> parts = halves(b);
        for (Block part : parts) {
            Vector c = part.getLocation().toVector().add(new Vector(0.5, 0.5, 0.5));
            Vector[] targets = {c, c.clone().add(new Vector(0, 0.45, 0)), c.clone().add(new Vector(0, -0.45, 0)),
                    c.clone().add(new Vector(0.45, 0, 0)), c.clone().add(new Vector(-0.45, 0, 0)),
                    c.clone().add(new Vector(0, 0, 0.45)), c.clone().add(new Vector(0, 0, -0.45))};
            for (Vector t : targets) {
                Vector d = t.clone().subtract(eye.toVector());
                double len = d.length();
                if (len < 1.0E-3) return true;
                RayTraceResult r = p.getWorld().rayTraceBlocks(eye, d.normalize(), len + 0.5, FluidCollisionMode.NEVER, true);
                if (r != null && r.getHitBlock() != null && parts.contains(r.getHitBlock())) return true;
            }
        }
        return false;
    }

    /** The live inventory of a container block (a double chest's whole inventory). */
    static Inventory inventory(Block b) {
        return b.getState(false) instanceof Container c ? c.getInventory() : null;
    }
}
