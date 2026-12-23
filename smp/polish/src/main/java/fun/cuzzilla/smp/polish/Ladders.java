package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.LadderColumn;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.SoundCategory;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.BlockSupport;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.type.Ladder;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Better ladders, server part (QoL batch 4 #21): right-clicking a ladder with a ladder hangs the new one at the bottom
 * of that ladder column (the first free spot below with a wall behind it, at most 64 down), so a shaft is laddered from
 * the top. A real BlockPlaceEvent decides (protections apply); one ladder is used (none in creative). Sneak + click
 * places the vanilla way. The faster climb is client-side (SmpQol, worker B).
 */
final class Ladders implements Listener {
    private final SmpPolish plugin;
    private volatile Map<String, Object> last = Map.of();

    Ladders(SmpPolish plugin) {
        this.plugin = plugin;
        plugin.testHooks().state("ladder-last", a -> last);
        plugin.testHooks().reset("ladders", () -> last = Map.of());
    }

    private boolean on(Block b) {
        return plugin.settings().on("qol4-server.ladders.place-down") && plugin.settings().play(b.getWorld())
                && !plugin.museum().here(b.getWorld());
    }

    @EventHandler(priority = EventPriority.HIGH)
    void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null || e.getHand() == null) return;
        if (e.useInteractedBlock() == Event.Result.DENY || e.useItemInHand() == Event.Result.DENY) return;
        Block clicked = e.getClickedBlock();
        Player p = e.getPlayer();
        ItemStack hand = p.getInventory().getItem(e.getHand());
        if (clicked.getType() != Material.LADDER || hand.getType() != Material.LADDER || p.isSneaking() || !on(clicked)) return;
        if (p.getGameMode() == GameMode.SPECTATOR || p.getGameMode() == GameMode.ADVENTURE) return;
        Ladder top = (Ladder) clicked.getBlockData();
        BlockFace facing = top.getFacing();
        Integer y = LadderColumn.target(clicked.getY(), clicked.getWorld().getMinHeight(), yy -> {
            Block b = clicked.getWorld().getBlockAt(clicked.getX(), yy, clicked.getZ());
            if (b.getType() == Material.LADDER && ((Ladder) b.getBlockData()).getFacing() == facing) return LadderColumn.Spot.LADDER;
            return free(b) ? LadderColumn.Spot.FREE : LadderColumn.Spot.BLOCKED;
        }, yy -> clicked.getWorld().getBlockAt(clicked.getX(), yy, clicked.getZ()).getRelative(facing.getOppositeFace())
                .getBlockData().isFaceSturdy(facing, BlockSupport.FULL));
        e.setCancelled(true);                                // never the vanilla placement beside the clicked ladder
        if (y == null) return;
        Block target = clicked.getWorld().getBlockAt(clicked.getX(), y, clicked.getZ());
        Block against = target.getRelative(BlockFace.UP);
        BlockState replaced = target.getState();
        Ladder data = (Ladder) Material.LADDER.createBlockData();
        data.setFacing(facing);
        data.setWaterlogged(target.getType() == Material.WATER);
        target.setBlockData(data, false);
        BlockPlaceEvent pe = new BlockPlaceEvent(target, replaced, against, hand.clone(), p, true, e.getHand());
        plugin.getServer().getPluginManager().callEvent(pe);
        if (pe.isCancelled() || !pe.canBuild()) {
            replaced.update(true, false);
            return;
        }
        target.getState().update(true, true);               // neighbours see the new ladder
        if (p.getGameMode() != GameMode.CREATIVE) hand.setAmount(hand.getAmount() - 1);
        if (e.getHand() == EquipmentSlot.HAND) p.swingMainHand(); else p.swingOffHand();
        target.getWorld().playSound(target.getLocation().add(0.5, 0.5, 0.5), data.getSoundGroup().getPlaceSound(),
                SoundCategory.BLOCKS, 1.0f, 0.8f);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("player", p.getName());
        m.put("x", target.getX()); m.put("y", target.getY()); m.put("z", target.getZ());
        m.put("depth", clicked.getY() - target.getY());
        last = m;
        plugin.testHooks().log("SMPLADDER", m);
    }

    /** Air, a water source (the ladder is waterlogged) or a plant-like block that gives way. Never lava. */
    private static boolean free(Block b) {
        if (b.getType().isAir()) return true;
        if (b.getType() == Material.WATER) return b.getBlockData() instanceof Levelled l && l.getLevel() == 0;
        return b.isReplaceable() && !b.isLiquid();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        if (e.getBlockPlaced().getType() == Material.LADDER && on(e.getBlockPlaced())) plugin.hints().offer(e.getPlayer(), "ladders");
    }
}
