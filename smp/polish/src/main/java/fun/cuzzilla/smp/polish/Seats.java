package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.SeatRules;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;

/**
 * Sitting (owner 2026-12-10, mod-style pack): right-click a bottom stair or bottom slab with an empty hand to sit on
 * it (chairs, benches, hanging out in voice chat); sneak to stand up. The seat is an invisible, never-saved display
 * entity the player rides (riding gives the sitting pose); it goes away when the player gets off, leaves, dies or the
 * block is broken, pushed or blown up. One player per block. Season worlds + the test plot (Settings.play).
 */
final class Seats implements Listener {
    /** Seat entity height above the block's bottom (tuned in the e2e: the rider's feet end up on the seat surface). */
    static final double SEAT_Y = 0.35;
    private final SmpPolish plugin;
    private final NamespacedKey tag;
    private final Map<UUID, ItemDisplay> seated = new HashMap<>();     // player → seat
    private final Map<String, UUID> taken = new HashMap<>();             // block → player

    Seats(SmpPolish plugin) {
        this.plugin = plugin;
        this.tag = new NamespacedKey(plugin, "seat");
        plugin.testHooks().state("seats", a -> {
            Map<String, Object> m = new HashMap<>();
            for (Map.Entry<UUID, ItemDisplay> e : seated.entrySet()) {
                Player p = Bukkit.getPlayer(e.getKey());
                if (p != null) m.put(p.getName(), e.getValue().isValid() && p.getVehicle() == e.getValue());
            }
            return m;
        });
        plugin.testHooks().reset("seats", () -> { for (UUID u : Map.copyOf(seated).keySet()) stand(u, false); });
    }

    void shutdown() {
        for (UUID u : Map.copyOf(seated).keySet()) stand(u, false);
    }

    /** Per world too (review MODS-7: the same x y z in the Nether blocked a seat in the overworld). */
    private static String key(Block b) {
        return b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        Block b = e.getClickedBlock();
        if (b == null || p.isSneaking() || p.isInsideVehicle()) return;
        if (p.getGameMode() == GameMode.SPECTATOR || !plugin.settings().on("mods.sit.enabled") || !plugin.settings().play(b.getWorld())) return;
        boolean stairs = b.getBlockData() instanceof Stairs, slab = b.getBlockData() instanceof Slab;
        boolean bottom = b.getBlockData() instanceof Stairs s ? s.getHalf() == Bisected.Half.BOTTOM
                : b.getBlockData() instanceof Slab sl && sl.getType() == Slab.Type.BOTTOM;
        if (!SeatRules.seat(stairs, slab, bottom)) return;
        // both hands empty: with a torch in the off hand the client would sit AND place it (review MODS-12)
        if (!p.getInventory().getItemInMainHand().isEmpty() || !p.getInventory().getItemInOffHand().isEmpty()) {   // DOC-20 hint: once
            plugin.hints().offer(p, "sit");
            return;
        }
        if (!b.getRelative(BlockFace.UP).isPassable() || taken.containsKey(key(b))) return;
        if (p.getEyeLocation().distanceSquared(b.getLocation().add(0.5, 0.5, 0.5)) > 9) return;
        e.setCancelled(true);
        float yaw = b.getBlockData() instanceof Stairs s ? SeatRules.yaw(s.getFacing().name()) : p.getLocation().getYaw();
        Location at = b.getLocation().add(0.5, SEAT_Y, 0.5);
        at.setYaw(yaw);
        ItemDisplay seat = b.getWorld().spawn(at, ItemDisplay.class, d -> {
            d.setPersistent(false);
            d.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
        });
        if (!seat.addPassenger(p)) { seat.remove(); return; }
        p.setRotation(yaw, p.getLocation().getPitch());
        seated.put(p.getUniqueId(), seat);
        taken.put(key(b), p.getUniqueId());
        plugin.testHooks().log("SMPSEAT", Map.of("event", "sit", "player", p.getName(), "x", b.getX(), "y", b.getY(), "z", b.getZ()));
    }

    @EventHandler
    void onDismount(EntityDismountEvent e) {
        if (e.getEntity() instanceof Player p && seated.get(p.getUniqueId()) == e.getDismounted()) stand(p.getUniqueId(), true);
    }

    @EventHandler void onQuit(PlayerQuitEvent e) { stand(e.getPlayer().getUniqueId(), false); }
    @EventHandler void onDeath(PlayerDeathEvent e) { stand(e.getPlayer().getUniqueId(), false); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onTeleport(PlayerTeleportEvent e) {
        ItemDisplay seat = seated.get(e.getPlayer().getUniqueId());
        if (seat != null && e.getTo().distanceSquared(seat.getLocation()) > 4) stand(e.getPlayer().getUniqueId(), false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) { free(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onExplode(EntityExplodeEvent e) { e.blockList().forEach(this::free); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBlockExplode(BlockExplodeEvent e) { e.blockList().forEach(this::free); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPiston(BlockPistonExtendEvent e) { e.getBlocks().forEach(this::free); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPistonBack(BlockPistonRetractEvent e) { e.getBlocks().forEach(this::free); }

    /** Seats left over from a crash (they're never saved, but just in case) go away when their chunk loads. */
    @EventHandler
    void onLoad(EntitiesLoadEvent e) {
        for (Entity en : e.getEntities())
            if (en instanceof ItemDisplay d && d.getPersistentDataContainer().has(tag) && !seated.containsValue(d)) d.remove();
    }

    private void free(Block b) {
        UUID u = taken.get(key(b));
        if (u != null) stand(u, false);
    }

    /** A hit stands you up first (review MODS-6: a passenger takes no knockback, so sitting dodged it in a fight). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onHit(org.bukkit.event.entity.EntityDamageByEntityEvent e) {
        if (e.getEntity() instanceof Player p && seated.containsKey(p.getUniqueId())) stand(p.getUniqueId(), true);
    }

    private void stand(UUID u, boolean placeOnTop) {
        ItemDisplay seat = seated.remove(u);
        if (seat == null) return;
        taken.values().remove(u);
        Player p = Bukkit.getPlayer(u);
        Location seatAt = seat.getLocation();
        seat.eject();
        seat.remove();
        if (p != null && placeOnTop) {
            Block b = seatAt.getBlock();
            Location up = b.getLocation().add(0.5, 1, 0.5);
            up.setYaw(p.getLocation().getYaw());
            up.setPitch(p.getLocation().getPitch());
            if (up.getBlock().isPassable() && up.clone().add(0, 1, 0).getBlock().isPassable())
                Bukkit.getScheduler().runTask(plugin, () -> { if (p.isOnline() && !p.isInsideVehicle()) p.teleport(up); });
        }
        if (p != null) plugin.testHooks().log("SMPSEAT", Map.of("event", "stand", "player", p.getName()));
    }
}
