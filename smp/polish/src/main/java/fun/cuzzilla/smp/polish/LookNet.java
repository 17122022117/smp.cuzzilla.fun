package fun.cuzzilla.smp.polish;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/**
 * QoL batch 4 (docs/QOL4-PLAN.md § 12, 13, 17): the server's lines in the look-at panel, over smp:qol.
 * <pre>
 * client → server: 5 LOOK(byte kind: 0 entity / 1 block, int entity id, int x, int y, int z)   (17 bytes)
 * server → client: 3 LINES(byte kind, int entity id, int x, int y, int z, byte n, n × UTF line)
 * </pre>
 * The client asks when its look-at target changes and once a second while it stays. The server answers only if the
 * target is within reach + 2 blocks and the player really looks at it (the target's box within a few degrees of the
 * view ray), so nobody reads entities or chests they aren't looking at.
 * <ul>
 *   <li>entity: worker A's look-info lines (breeding, growth, pet owner), through {@link #entityLines};</li>
 *   <li>block: chest peek (#12), the deliberate exception to "the panel shows only what the client knows": a chest,
 *       barrel or shulker box the player could open (ContainerAccess.canOpen: never a mailbox, grave, lucky block,
 *       locked or blocked one) shows up to 9 kinds with their totals, most first, + "and N more".</li>
 * </ul>
 * Nothing to show = an answer with no lines, so the client drops a stale panel line.
 */
final class LookNet {
    static final int LOOK = 5, LINES = 3;
    static final int PEEK_KINDS = 9;
    private static final double TOLERANCE = 0.35;           // blocks around the target's box the view ray may pass

    private final SmpPolish plugin;
    /** Entity lines (A's LookInfo.lines once merged); empty until then. */
    BiFunction<Player, Entity, List<String>> entityLines = (p, e) -> List.of();
    /** Chest shops (docs/CHEST-SHOPS-PLAN.md § 3.5): the shop line for a shop body, null for any other block. A shop
     *  body is never peeked into (its own inventory is empty anyway; the shop's stock lives in its file). */
    BiFunction<Player, Block, List<String>> shopLines = (p, b) -> null;
    private final Map<UUID, String> last = new HashMap<>();             // test probe: last answer per player
    private final Map<String, Integer> refused = new LinkedHashMap<>();

    LookNet(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.qolNet().on(LOOK, 17, (p, in) -> look(p, in.readByte(), in.readInt(), in.readInt(), in.readInt(), in.readInt()));
        plugin.qolNet().addFeatures(p -> on(p, "chest-peek") ? QolNet.F_PEEK : 0);
        TestHooks th = plugin.testHooks();
        th.state("look-net", a -> {
            Player p = Bukkit.getPlayerExact(a.trim());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("last", p == null ? null : last.get(p.getUniqueId()));
            m.put("refused", refused);
            return m;
        });
        th.state("peek", a -> {                                // peek <player> x y z: the lines, checks included
            String[] s = a.trim().split("\\s+");
            Player p = Bukkit.getPlayerExact(s[0]);
            Block b = p.getWorld().getBlockAt(Integer.parseInt(s[1]), Integer.parseInt(s[2]), Integer.parseInt(s[3]));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("why", why(p, b));
            m.put("lines", peekLines(p, b));
            return m;
        });
    }

    private boolean on(Player p, String feature) {
        return plugin.settings().on("qol4-client." + feature + ".enabled") && plugin.settings().play(p.getWorld())
                && (plugin.museum() == null || !plugin.museum().here(p.getWorld()));
    }

    private void look(Player p, byte kind, int id, int x, int y, int z) {
        List<String> lines;
        if (kind == 0) {
            Entity e = entity(p, id);
            if (e == null) {
                refuse(p, "entity");
                return;
            }
            lines = safe(entityLines.apply(p, e));
        } else if (kind == 1) {
            if (!on(p, "chest-peek")) {
                refuse(p, "off");
                return;
            }
            World w = p.getWorld();
            if (!w.isChunkLoaded(x >> 4, z >> 4)) {
                refuse(p, "chunk");
                return;
            }
            Block b = w.getBlockAt(x, y, z);
            List<String> shop = ContainerAccess.isKind(b.getType()) && aimedAt(p, BoundingBox.of(b),
                    attr(p, Attribute.BLOCK_INTERACTION_RANGE, 4.5) + 2) ? shopLines.apply(p, b) : null;
            String why = shop != null ? "" : why(p, b);
            if (shop != null) {
                lines = safe(shop);
            } else if (!why.isEmpty()) {
                refuse(p, why);
                lines = List.of();                              // an answer anyway: the client drops old lines
            } else {
                lines = peekLines(p, b);
            }
        } else {
            refuse(p, "kind");
            return;
        }
        List<String> out = lines;
        last.put(p.getUniqueId(), kind + ":" + id + ":" + x + "," + y + "," + z + "=" + String.join("|", out));
        plugin.qolNet().send(p, o -> {
            o.writeByte(LINES);
            o.writeByte(kind);
            o.writeInt(id);
            o.writeInt(x);
            o.writeInt(y);
            o.writeInt(z);
            o.writeByte(out.size());
            for (String l : out) o.writeUTF(l);
        });
    }

    private void refuse(Player p, String why) {
        refused.merge(why, 1, Integer::sum);
    }

    /** At most 10 lines of at most 64 chars: whatever a source returns, the packet stays small. */
    private static List<String> safe(List<String> in) {
        List<String> out = new ArrayList<>();
        if (in == null) return out;
        for (String s : in) {
            if (s == null) continue;
            out.add(s.length() > 64 ? s.substring(0, 63) + "…" : s);
            if (out.size() == 10) break;
        }
        return out;
    }

    /** "" when the player may peek into {@code b}, else why not. */
    String why(Player p, Block b) {
        if (!ContainerAccess.isKind(b.getType())) return "kind";
        double reach = attr(p, Attribute.BLOCK_INTERACTION_RANGE, 4.5) + 2;
        BoundingBox box = BoundingBox.of(b);
        if (!aimedAt(p, box, reach)) return "aim";
        return plugin.containerAccess().why(p, b);
    }

    /** Up to 9 kinds, most first: "12 × Cobblestone", then "and N more" / "empty". */
    List<String> peekLines(Player p, Block b) {
        Inventory inv = ContainerAccess.inventory(b);
        if (inv == null) return List.of();
        List<ItemStack> kinds = new ArrayList<>();
        List<Integer> counts = new ArrayList<>();
        for (ItemStack raw : inv.getContents()) {
            if (raw == null || raw.isEmpty()) continue;
            ItemStack it = CarItemNames.fresh(raw);               // (named as they will be once it is opened)
            int i = 0;
            while (i < kinds.size() && !kinds.get(i).isSimilar(it)) i++;
            if (i == kinds.size()) {
                kinds.add(it);
                counts.add(0);
            }
            counts.set(i, counts.get(i) + it.getAmount());
        }
        if (kinds.isEmpty()) return List.of("empty");
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < kinds.size(); i++) order.add(i);
        order.sort((a, c) -> counts.get(c) - counts.get(a));                 // stable: ties keep the chest's order
        List<String> out = new ArrayList<>();
        for (int k = 0; k < Math.min(PEEK_KINDS, order.size()); k++) {
            int i = order.get(k);
            String name = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                    .serialize(kinds.get(i).effectiveName());
            if (name.length() > 40) name = name.substring(0, 39) + "…";
            out.add(counts.get(i) + " × " + name);
        }
        if (order.size() > PEEK_KINDS) out.add("and " + (order.size() - PEEK_KINDS) + " more");
        return out;
    }

    /** The entity with that id the player is looking at within reach + 2, or null. */
    private Entity entity(Player p, int id) {
        double reach = attr(p, Attribute.ENTITY_INTERACTION_RANGE, 3) + 2;
        for (Entity e : p.getNearbyEntities(reach + 3, reach + 3, reach + 3)) {
            if (e.getEntityId() == id) {
                return aimedAt(p, e.getBoundingBox(), reach) ? e : null;
            }
        }
        return null;
    }

    private static double attr(Player p, Attribute a, double fallback) {
        var i = p.getAttribute(a);
        return i == null ? fallback : i.getValue();
    }

    /** The view ray passes through the box (grown by the tolerance) within {@code reach} of the eyes. */
    static boolean aimedAt(Player p, BoundingBox box, double reach) {
        Location eye = p.getEyeLocation();
        Vector o = eye.toVector(), d = eye.getDirection();
        var hit = box.clone().expand(TOLERANCE).rayTrace(o, d, reach);
        return hit != null || box.clone().expand(TOLERANCE).contains(o);
    }
}
