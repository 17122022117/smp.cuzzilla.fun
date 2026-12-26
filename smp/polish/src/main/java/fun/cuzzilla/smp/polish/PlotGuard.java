package fun.cuzzilla.smp.polish;

import com.destroystokyo.paper.event.block.TNTPrimeEvent;
import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import fun.cuzzilla.smp.polish.core.plot.PlotGrid;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.TileState;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Vehicle;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.event.weather.LightningStrikeEvent;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.StructureGrowEvent;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Nothing on a plot changes unless its owner or a friend does it there (docs/PLOTWORLD-PLAN.md § 3). Two rules, applied to
 * every way the game has of changing something: a player needs the plot they touch, and anything that moves by itself (water,
 * pistons, trees, falling blocks, dispensers, boats) stays in the plot it started in. Roads belong to nobody. There is no
 * bypass, not for ops either. Item and entity caps, banned items and the redstone budget are {@link TestGuard}'s.
 */
final class PlotGuard implements Listener {
    /** Blocks with data (chests, signs, hoppers) placed by hand, per chunk. */
    private static final int MAX_TILES = 256;

    private final SmpPolish plugin;
    private final Plots plots;
    /** Where everything that isn't a player belongs. An entity outside its plot is gone within a tick. */
    private final Map<UUID, PlotGrid.Cell> homes = new HashMap<>();
    private final Map<UUID, Long> told = new HashMap<>();

    PlotGuard(SmpPolish plugin, Plots plots) {
        this.plugin = plugin;
        this.plots = plots;
        Bukkit.getScheduler().runTaskTimer(plugin, this::leash, 1, 1);
    }

    // ------------------------------------------------------------------ the two rules
    private boolean may(Player p, Location at) { return plots.here(at.getWorld()) && plots.mayBuild(p.getUniqueId(), PlotGrid.at(at.getBlockX(), at.getBlockZ())); }

    private boolean may(Player p, Block b) { return may(p, b.getLocation()); }

    private static boolean same(Block a, Block b) { return PlotGrid.same(a.getX(), a.getZ(), b.getX(), b.getZ()); }

    private void need(Cancellable e, Player p, Location at) {
        if (may(p, at)) return;
        e.setCancelled(true);
        tell(p);
    }

    private void need(Cancellable e, Player p, Block b) { need(e, p, b.getLocation()); }

    private void tell(Player p) {
        long now = System.currentTimeMillis();
        Long last = told.put(p.getUniqueId(), now);
        if (last == null || now - last > 2000) plugin.messenger().send(p, "plot-not-yours", Messenger.Channel.ACTIONBAR);
        else told.put(p.getUniqueId(), last);
    }

    /** Who is behind it: the player, or whoever shot it; null = nobody. */
    private static Player behind(Entity e) {
        if (e instanceof Player p) return p;
        return e instanceof Projectile s && s.getShooter() instanceof Player p ? p : null;
    }

    // ------------------------------------------------------------------ players and blocks
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) { need(e, e.getPlayer(), e.getBlock()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        need(e, e.getPlayer(), e.getBlock());
        if (!e.isCancelled() && e.getBlockPlaced().getState(false) instanceof TileState
                && e.getBlock().getChunk().getTileEntities(false).length > MAX_TILES) {
            e.setCancelled(true);
            plugin.messenger().send(e.getPlayer(), "plot-tiles-full", Messenger.Channel.ACTIONBAR);
        }
    }

    /** Beds, doors, tall plants: every block of it. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPlaceMany(BlockMultiPlaceEvent e) {
        for (BlockState s : e.getReplacedBlockStates()) if (!e.isCancelled()) need(e, e.getPlayer(), s.getBlock());
    }

    @EventHandler(priority = EventPriority.LOW)
    void onUse(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (e.useInteractedBlock() == Event.Result.DENY && e.useItemInHand() == Event.Result.DENY && e.getAction() != Action.PHYSICAL) return;
        Block b = e.getClickedBlock();
        // in the air: what they hold acts where they stand (or where they point: buckets and spawn eggs ask again below)
        if (b == null ? may(p, p.getLocation()) : may(p, b)) return;
        if (b == null && e.getItem() != null && e.getItem().getType().isEdible()) return;
        e.setUseInteractedBlock(Event.Result.DENY);
        e.setUseItemInHand(Event.Result.DENY);
        e.setCancelled(true);
        if (e.getAction() != Action.PHYSICAL && (b != null || e.getItem() != null)) tell(p);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBucketOut(PlayerBucketEmptyEvent e) { need(e, e.getPlayer(), e.getBlock()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBucketIn(PlayerBucketFillEvent e) { need(e, e.getPlayer(), e.getBlock()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onSign(SignChangeEvent e) { need(e, e.getPlayer(), e.getBlock()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onHarvest(PlayerHarvestBlockEvent e) { need(e, e.getPlayer(), e.getHarvestedBlock()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onLectern(PlayerTakeLecternBookEvent e) { need(e, e.getPlayer(), e.getLectern().getLocation()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onCauldron(CauldronLevelChangeEvent e) { if (e.getEntity() instanceof Player p) need(e, p, e.getBlock()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBed(PlayerBedEnterEvent e) { e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onDrop(PlayerDropItemEvent e) { need(e, e.getPlayer(), e.getItemDrop().getLocation()); }

    // ------------------------------------------------------------------ players and things that aren't blocks
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onTouch(PlayerInteractEntityEvent e) { if (!(e.getRightClicked() instanceof Player)) need(e, e.getPlayer(), e.getRightClicked().getLocation()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onTouchAt(PlayerInteractAtEntityEvent e) { onTouch(e); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onStand(PlayerArmorStandManipulateEvent e) { need(e, e.getPlayer(), e.getRightClicked().getLocation()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onLeash(PlayerLeashEntityEvent e) { need(e, e.getPlayer(), e.getEntity().getLocation()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onShear(PlayerShearEntityEvent e) { need(e, e.getPlayer(), e.getEntity().getLocation()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onHang(HangingPlaceEvent e) {
        if (e.getPlayer() == null) e.setCancelled(true);
        else need(e, e.getPlayer(), e.getEntity().getLocation());
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onUnhang(HangingBreakByEntityEvent e) { hit(e, e.getRemover(), e.getEntity().getLocation()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPut(EntityPlaceEvent e) {
        if (e.getPlayer() == null) return;                        // (a dispenser: onDispense)
        need(e, e.getPlayer(), e.getBlock());
        if (!e.isCancelled()) need(e, e.getPlayer(), e.getEntity().getLocation());
    }

    /** Nobody gets hurt here; things only by someone who may build where they are. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onHurt(EntityDamageEvent e) {
        if (!plots.here(e.getEntity().getWorld())) return;
        if (e.getEntity() instanceof Player) e.setCancelled(true);
        else if (e instanceof EntityDamageByEntityEvent by) hit(e, by.getDamager(), e.getEntity().getLocation());
        else if (e.getCause() == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION) e.setCancelled(true);
    }

    private void hit(Cancellable e, Entity by, Location at) {
        Player p = by == null ? null : behind(by);
        if (p != null) need(e, p, at);
        else e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onVehicleHit(VehicleDamageEvent e) { hit(e, e.getAttacker(), e.getVehicle().getLocation()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onVehicleGone(VehicleDestroyEvent e) { if (e.getAttacker() != null) hit(e, e.getAttacker(), e.getVehicle().getLocation()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onRide(VehicleEnterEvent e) { if (e.getEntered() instanceof Player p) need(e, p, e.getVehicle().getLocation()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onShoot(ProjectileLaunchEvent e) { if (e.getEntity().getShooter() instanceof Player p) need(e, p, e.getLocation()); }

    // ------------------------------------------------------------------ what moves by itself stays in its plot
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onFlow(BlockFromToEvent e) { if (!same(e.getBlock(), e.getToBlock())) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPush(BlockPistonExtendEvent e) { piston(e, e.getBlocks(), e.getDirection()); }

    /** A pull reports the way the blocks go on some versions and the way the piston looks on others: both ends are checked. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPull(BlockPistonRetractEvent e) {
        piston(e, e.getBlocks(), e.getDirection());
        if (!e.isCancelled() && !e.getBlocks().isEmpty()) piston(e, e.getBlocks(), e.getDirection().getOppositeFace());
    }

    private static void piston(BlockPistonEvent e, List<Block> moved, BlockFace to) {
        Block from = e.getBlock();
        boolean out = e instanceof BlockPistonExtendEvent && !same(from, from.getRelative(to));
        for (Block b : moved) out |= !same(from, b) || !same(from, b.getRelative(to));
        if (out) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onDispense(BlockDispenseEvent e) {
        Block b = e.getBlock();
        if (PlotGrid.at(b.getX(), b.getZ()) == null
                || b.getBlockData() instanceof Directional d && !same(b, b.getRelative(d.getFacing()))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onGrowUp(StructureGrowEvent e) {
        Block from = e.getLocation().getBlock();
        if (e.getPlayer() != null && !may(e.getPlayer(), from)) e.setCancelled(true);
        e.getBlocks().removeIf(s -> !same(from, s.getBlock()));
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBoneMeal(BlockFertilizeEvent e) {
        if (e.getPlayer() != null) need(e, e.getPlayer(), e.getBlock());
        e.getBlocks().removeIf(s -> !same(e.getBlock(), s.getBlock()));
    }

    /** (Fire is off as an item and never spreads.) */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onSpread(BlockSpreadEvent e) {
        if (!same(e.getSource(), e.getBlock()) || e.getNewState().getType() == org.bukkit.Material.FIRE) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onForm(BlockFormEvent e) {
        if (PlotGrid.at(e.getBlock().getX(), e.getBlock().getZ()) == null) e.setCancelled(true);
        else if (e instanceof EntityBlockFormEvent by) {                       // frost walker, a snow golem
            if (!(by.getEntity() instanceof Player p) || !may(p, e.getBlock())) e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onGrow(BlockGrowEvent e) { if (PlotGrid.at(e.getBlock().getX(), e.getBlock().getZ()) == null) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onSponge(SpongeAbsorbEvent e) { e.getBlocks().removeIf(s -> !same(e.getBlock(), s.getBlock())); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onIgnite(BlockIgniteEvent e) {
        if (e.getPlayer() == null) e.setCancelled(true);
        else need(e, e.getPlayer(), e.getBlock());
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBurn(BlockBurnEvent e) { e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBlockBoom(BlockExplodeEvent e) { e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBoom(EntityExplodeEvent e) { e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPrime(ExplosionPrimeEvent e) { e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onTnt(TNTPrimeEvent e) { e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPortal(PortalCreateEvent e) { e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPortal(PlayerPortalEvent e) { e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPortal(EntityPortalEvent e) { e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onLightning(LightningStrikeEvent e) { e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onRain(WeatherChangeEvent e) { if (e.toWeatherState()) e.setCancelled(true); }

    /** Pressure plates, trampled fields, a falling block landing, an arrow in a target or a chorus flower. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onEntityBlock(EntityChangeBlockEvent e) {
        Player p = behind(e.getEntity());
        if (p != null) need(e, p, e.getBlock());
        else if (!home(e.getEntity(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onEntityUse(EntityInteractEvent e) {
        Player p = behind(e.getEntity());
        if (p != null ? !may(p, e.getBlock()) : !home(e.getEntity(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onProjectile(ProjectileHitEvent e) {
        Player p = behind(e.getEntity());
        if (e.getHitBlock() != null && p != null && !may(p, e.getHitBlock())) {
            e.setCancelled(true);
            e.getEntity().remove();
        }
    }

    // ------------------------------------------------------------------ the leash
    private boolean home(Entity e, Location at) {
        PlotGrid.Cell h = homes.get(e.getUniqueId());
        return h != null && h.equals(PlotGrid.at(at.getBlockX(), at.getBlockZ()));
    }

    @EventHandler
    void onAdded(EntityAddToWorldEvent e) {
        Entity x = e.getEntity();
        if (x instanceof Player || !plots.here(e.getWorld())) return;
        homes.put(x.getUniqueId(), PlotGrid.at(x.getLocation().getBlockX(), x.getLocation().getBlockZ()));
    }

    @EventHandler
    void onRemoved(EntityRemoveFromWorldEvent e) { homes.remove(e.getEntity().getUniqueId()); }

    @EventHandler
    void onQuit(PlayerQuitEvent e) { told.remove(e.getPlayer().getUniqueId()); }

    private void leash() {
        if (homes.isEmpty()) return;
        for (org.bukkit.World w : Bukkit.getWorlds()) {
            if (!plots.here(w)) continue;
            for (Entity e : w.getEntities()) {
                if (e instanceof Player || home(e, e.getLocation())) continue;
                if (!homes.containsKey(e.getUniqueId())) {            // here from before this plugin listened
                    homes.put(e.getUniqueId(), PlotGrid.at(e.getLocation().getBlockX(), e.getLocation().getBlockZ()));
                    continue;
                }
                if (e instanceof Vehicle) e.eject();
                e.remove();
            }
        }
    }
}
