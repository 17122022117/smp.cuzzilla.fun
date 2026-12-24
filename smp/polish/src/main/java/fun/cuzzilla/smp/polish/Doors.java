package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.DoorPair;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Door;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Double doors + knocking (QoL batch 4 #18).
 * <ul>
 * <li>Opening a door by hand also opens the door mirroring it (beside it, same facing, opposite hinge, same open state
 *   before the click). Only doors that open by hand (wood, copper); sneaking opens just the one; redstone stays vanilla
 *   (only a player's click drives the partner). The partner follows one tick later, only if vanilla really toggled the
 *   clicked door (a protection that refused the click leaves both shut).</li>
 * <li>Left-clicking a door (iron too) with an empty hand in survival or adventure knocks: two raps of the door's hit
 *   sound, heard ~16 blocks away, at most one knock per 0.4 s. Mining goes on as usual; creative breaks doors at once.</li>
 * </ul>
 */
final class Doors implements Listener {
    static final long KNOCK_GAP_MS = 400;

    private final SmpPolish plugin;
    private final Map<UUID, Long> lastKnock = new HashMap<>();
    private volatile Map<String, Object> last = Map.of();
    private volatile int knocks, pairs;

    Doors(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("doors", a -> Map.of("knocks", knocks, "pairs", pairs, "last", last));
        plugin.testHooks().reset("doors", () -> { lastKnock.clear(); knocks = 0; pairs = 0; last = Map.of(); });
    }

    private boolean on(Block b, String feature) {
        return plugin.settings().on("qol4-server.doors." + feature) && plugin.settings().play(b.getWorld())
                && !plugin.museum().here(b.getWorld());
    }

    static boolean handOpened(Material m) {
        return Tag.DOORS.isTagged(m) && m != Material.IRON_DOOR;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND || e.getClickedBlock() == null) return;
        if (e.useInteractedBlock() == Event.Result.DENY) return;
        Player p = e.getPlayer();
        Block clicked = e.getClickedBlock();
        if (!handOpened(clicked.getType()) || p.isSneaking() || !on(clicked, "double")) return;
        plugin.hints().offer(p, "doors");                  // any door: pairs open together, an empty hand knocks
        Block lower = lower(clicked);
        if (!(lower.getBlockData() instanceof Door d)) return;
        int[] off = DoorPair.partner(d.getFacing().name(), d.getHinge().name());
        Block other = lower.getRelative(off[0], 0, off[1]);
        if (!handOpened(other.getType()) || !(other.getBlockData() instanceof Door od) || od.getHalf() != Bisected.Half.BOTTOM) return;
        if (!DoorPair.matches(d.getFacing().name(), d.getHinge().name(), d.isOpen(), od.getFacing().name(), od.getHinge().name(), od.isOpen())) return;
        boolean was = d.isOpen();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!(lower.getBlockData() instanceof Door now) || now.isOpen() == was) return;       // vanilla didn't toggle it
            if (!(other.getBlockData() instanceof Door o) || o.isOpen() != was || o.getHalf() != Bisected.Half.BOTTOM) return;
            setOpen(other, !was);
            pairs++;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("player", p.getName());
            m.put("open", !was);
            m.put("x", other.getX()); m.put("y", other.getY()); m.put("z", other.getZ());
            last = m;
            plugin.testHooks().log("SMPDOOR", m);
        });
    }

    private static Block lower(Block b) {
        return b.getBlockData() instanceof Bisected bi && bi.getHalf() == Bisected.Half.TOP ? b.getRelative(0, -1, 0) : b;
    }

    /** Both halves, without physics (so nothing in between sees a half-open door). */
    private static void setOpen(Block lower, boolean open) {
        Block upper = lower.getRelative(0, 1, 0);
        if (lower.getBlockData() instanceof Door l) { l.setOpen(open); lower.setBlockData(l, false); }
        if (upper.getBlockData() instanceof Door u && u.getHalf() == Bisected.Half.TOP) { u.setOpen(open); upper.setBlockData(u, false); }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onKnock(PlayerInteractEvent e) {
        if (e.getAction() != Action.LEFT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND || e.getClickedBlock() == null) return;
        if (e.useInteractedBlock() == Event.Result.DENY) return;
        Player p = e.getPlayer();
        Block b = e.getClickedBlock();
        if (!Tag.DOORS.isTagged(b.getType()) || !p.getInventory().getItemInMainHand().isEmpty()) return;
        if ((p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) || !on(b, "knock")) return;
        long now = plugin.clock().millis();
        Long prev = lastKnock.get(p.getUniqueId());
        if (prev != null && now - prev < KNOCK_GAP_MS) return;
        lastKnock.put(p.getUniqueId(), now);
        var sound = b.getBlockData().getSoundGroup().getHitSound();
        var at = b.getLocation().add(0.5, 0.5, 0.5);
        b.getWorld().playSound(at, sound, SoundCategory.BLOCKS, 1.0f, 0.75f);
        Bukkit.getScheduler().runTaskLater(plugin, () -> b.getWorld().playSound(at, sound, SoundCategory.BLOCKS, 1.0f, 0.7f), 4);
        knocks++;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("player", p.getName());
        m.put("sound", sound.key().asString());
        m.put("x", b.getX()); m.put("y", b.getY()); m.put("z", b.getZ());
        last = m;
        plugin.testHooks().log("SMPKNOCK", m);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) { lastKnock.remove(e.getPlayer().getUniqueId()); }
}
