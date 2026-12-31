package fun.cuzzilla.smp.polish;

import com.destroystokyo.paper.event.block.BlockDestroyEvent;
import fun.cuzzilla.smp.polish.Bases.Found;
import io.papermc.paper.event.player.PlayerItemFrameChangeEvent;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.TileState;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.type.Door;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Animals;
import org.bukkit.entity.AnimalTamer;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Golem;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.LeashHitch;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Shulker;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.Vehicle;
import org.bukkit.entity.WaterMob;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.CauldronLevelChangeEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.block.SpongeAbsorbEvent;
import org.bukkit.event.block.TNTPrimeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityInteractEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.event.player.PlayerUnleashEntityEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataHolder;
import org.bukkit.entity.LightningStrike;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.projectiles.BlockProjectileSource;
import io.papermc.paper.event.entity.EntityKnockbackEvent;
import io.papermc.paper.event.entity.EntityPushedByEntityAttackEvent;
import com.destroystokyo.paper.event.entity.EntityZapEvent;

/**
 * A base protects (docs/BASE-PROTECTION.md § 1): outsiders change nothing in it, by hand, by shot, by machine or by anything they
 * let loose, until its base block falls. During a raid on it they dig and build by {@link BaseRaids}' rules. Everything here
 * asks one question first, {@link Bases#at}: a few comparisons, and in the wild that is all.
 * <p>
 * It decides at LOW, before the features: a refused event is cancelled when they see it. What belongs to a feature
 * (a shop, a mailbox, a grave...) has its own rules and is left to it.
 */
final class BaseGuard implements Listener {
    private final SmpPolish plugin;
    private final Bases bases;
    private final Map<UUID, Long> told = new HashMap<>(), silent = new HashMap<>();
    /** A portal whose other end would have been made in somebody's base: the next step through it comes out beside it. */
    private final Map<UUID, Long> beside = new HashMap<>();

    BaseGuard(SmpPolish plugin, Bases bases) {
        this.plugin = plugin;
        this.bases = bases;
    }

    // ------------------------------------------------------------------ the question
    private Found at(Block b) { return bases.at(b.getWorld(), b.getX(), b.getZ()); }
    private Found at(Location l) { return bases.at(l.getWorld(), l.getBlockX(), l.getBlockZ()); }

    /** The base this player has no business in, or null. (Creative is the admins' own.) */
    Found foreign(Player p, Found f) {
        return f == null || p.getGameMode() == GameMode.CREATIVE || bases.ours(p.getUniqueId(), f.owner()) ? null : f;
    }

    private void need(Cancellable e, Player p, Found f) {
        if (foreign(p, f) == null) return;
        e.setCancelled(true);
        tell(p, f);
    }

    /** One short line, at most every 2 s; the first one ever says what this is and what to do about it. */
    void tell(Player p, Found f) {
        long now = System.currentTimeMillis();
        Long last = told.get(p.getUniqueId());
        if (last != null && now - last < 2000) return;
        told.put(p.getUniqueId(), now);
        String name = bases.book().get(f.owner()).name();
        if (bases.raids().mayRaid(p, f.owner())) { bases.bar(p, "base-raid-not"); return; }
        // an answer to what they just did is never swallowed: with a one-time tip on the action bar it goes to chat
        if (plugin.hints().holdsActionBar(p)) bases.chat(p, "base-not-yours", Bases.ph("name", name));
        else bases.bar(p, "base-not-yours", Bases.ph("name", name));
        plugin.hints().offerChat(p, "base-refused", "hint-base-refused", Bases.ph("name", name));
    }

    /** Who is behind it: a player, or null. */
    static Player behind(Entity e) {
        if (e instanceof Player p) return p;
        if (e instanceof Projectile s) return s.getShooter() instanceof Entity x && x != e ? behind(x) : null;
        if (e instanceof TNTPrimed t) return t.getSource() == null || t.getSource() == e ? null : behind(t.getSource());
        if (e instanceof AreaEffectCloud c) return c.getSource() instanceof Player p ? p : null;
        if (e instanceof LightningStrike l) return l.getCausingPlayer();
        if (e instanceof Tameable t && t.getOwner() instanceof Player p) return p;
        return null;
    }

    /** Put up by this player: a container and the like (also from before the land was somebody's). */
    static boolean own(Player p, Block b) {
        if (!(b.getState(false) instanceof TileState t) || !(t instanceof Container)) return false;
        if (ContainerAccess.isKind(b.getType())) {
            for (Block h : ContainerAccess.halves(b)) if (!(h.getState(false) instanceof TileState s) || !p.getUniqueId().equals(BaseSpots.by(s))) return false;
            return true;
        }
        return p.getUniqueId().equals(BaseSpots.by(t));
    }

    private static boolean own(Player p, Entity e) {
        if (e instanceof Tameable t && t.isTamed()) {
            AnimalTamer o = t.getOwner();
            return o != null && o.getUniqueId().equals(p.getUniqueId());
        }
        return p.getUniqueId().equals(BaseSpots.by((PersistentDataHolder) e));
    }

    /** What lives or stands in a base and is part of it. Monsters and players fight as everywhere. */
    private static boolean kept(Entity e) {
        return e instanceof Animals || e instanceof AbstractVillager || e instanceof Golem && !(e instanceof Shulker) || e instanceof WaterMob || e instanceof ArmorStand
                || e instanceof Hanging || e instanceof Vehicle || e instanceof LeashHitch || e instanceof EnderCrystal || e instanceof org.bukkit.entity.Allay;
    }

    /** This entity belongs to a base {@code p} is no part of: whoever hurts, pushes or splits something past the events asks here. */
    boolean refuses(Player p, Entity x) {
        return p != null && !bases.wild(x.getWorld()) && kept(x) && !own(p, x) && foreign(p, at(x.getLocation())) != null;
    }

    /** ... and tells them. */
    boolean refused(Player p, Entity x) {
        if (!refuses(p, x)) return false;
        tell(p, at(x.getLocation()));
        return true;
    }

    /** This player stands in a base that isn't theirs. */
    boolean stranger(Player p) { return foreign(p, at(p.getLocation())) != null; }

    // ------------------------------------------------------------------ breaking and building
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        Found f = foreign(e.getPlayer(), bases.at(e.getPlayer(), e.getBlock()));
        if (f == null || bases.isBase(e.getBlock()) || own(e.getPlayer(), e.getBlock()) || plugin.keepsItself(e.getBlock()) || plugin.tvs().builtBy(e.getPlayer(), e.getBlock())) return;
        e.setCancelled(true);
        if (bases.raids().mayRaid(e.getPlayer(), f.owner()) && bases.raids().diggable(e.getBlock())) bases.raids().dig(e.getPlayer(), f.owner(), e.getBlock());
        else tell(e.getPlayer(), f);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        if (!(e instanceof BlockMultiPlaceEvent)) place(e, List.of(e.getBlockReplacedState()));
    }

    /** Beds, doors, tall plants: every block of it. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPlaceMany(BlockMultiPlaceEvent e) { place(e, e.getReplacedBlockStates()); }

    private void place(BlockPlaceEvent e, List<BlockState> was) {
        Player p = e.getPlayer();
        for (BlockState s : was) {
            Found f = at(s.getLocation());
            if (f == null) continue;
            if (foreign(p, f) != null) {
                Block b = s.getBlock();
                if (was.size() == 1 && bases.raids().mayRaid(p, f.owner()) && bases.raids().mayBuild(b.getType()) && !(s instanceof TileState)
                        && !wearsModel(e.getItemInHand()) && bases.raids().built(p, f.owner(), b, s.getBlockData())) return;
                e.setCancelled(true);
                if (bases.raids().mayRaid(p, f.owner())) { if (stale(p)) bases.bar(p, "base-raid-build"); } else tell(p, f);
                return;
            }
            if (bases.raids().running(f.owner()) && !defend(e, p, f, was)) return;
        }
    }

    /** An item of ours that only looks like a block (a base block, a shop sign, an elevator...). */
    private static boolean wearsModel(ItemStack s) { return s.hasItemMeta() && s.getItemMeta().hasItemModel(); }

    /** The owner's side builds during a raid: in a hole the wall itself comes back, and nobody builds faster than it can be dug. */
    private boolean defend(BlockPlaceEvent e, Player p, Found f, List<BlockState> was) {
        long wait = p.getGameMode() == GameMode.CREATIVE ? 0 : bases.raids().wallWait(p, f.owner());
        boolean solid = was.stream().anyMatch(s -> !s.getBlock().isPassable());
        if (wait > 0 && solid) {
            e.setCancelled(true);
            bases.bar(p, "base-wall-wait", Bases.ph("seconds", (wait + 999) / 1000));
            return false;
        }
        boolean hole = false;
        for (BlockState s : was) {
            var o = bases.walls().original(f.owner(), s.getBlock());
            if (o == null) continue;
            if (o.getMaterial().isAir() || o.isReplaceable()) { bases.walls().forget(f.owner(), s.getBlock()); continue; }
            hole = true;
        }
        if (!hole) { bases.raids().walled(p, f.owner(), e.getBlockPlaced()); return true; }
        // the wall as it was; what they hold stays in their hand (the event's undo comes first, so a tick later)
        e.setCancelled(true);
        List<Block> l = was.stream().map(BlockState::getBlock).toList();
        org.bukkit.Bukkit.getScheduler().runTask(plugin, () -> {
            if (!bases.raids().running(f.owner())) return;
            for (Block b : l) {
                if (!bases.walls().open(f.owner(), b)) continue;
                Block o = null;
                bases.walls().back(f.owner(), b);
                o = BaseRaids.half(b);
                if (o == null) for (BlockFace d : new BlockFace[]{BlockFace.UP, BlockFace.DOWN})
                    if (bases.walls().original(f.owner(), b.getRelative(d)) instanceof org.bukkit.block.data.Bisected x && x.getMaterial() == b.getType()) o = b.getRelative(d);
                if (o != null && bases.walls().open(f.owner(), o)) bases.walls().back(f.owner(), o);
                bases.raids().walled(p, f.owner(), b);
                b.getWorld().playSound(b.getLocation().add(0.5, 0.5, 0.5), b.getBlockData().getSoundGroup().getPlaceSound(), 1, 0.8f);
                bases.log("wall-back", p, Map.of("x", b.getX(), "y", b.getY(), "z", b.getZ()));
            }
        });
        return false;
    }

    /** Who put it up: remembered on everything that holds things. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlaced(BlockPlaceEvent e) {
        if (!bases.on(e.getBlock().getWorld()) || !(e.getBlock().getState(false) instanceof TileState t) || !(t instanceof Container)) return;
        BaseSpots.by(t, e.getPlayer());
        t.update(false, false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPut(EntityPlaceEvent e) { if (e.getPlayer() != null && bases.on(e.getEntity().getWorld())) BaseSpots.by(e.getEntity(), e.getPlayer()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onHung(HangingPlaceEvent e) { if (e.getPlayer() != null && bases.on(e.getEntity().getWorld())) BaseSpots.by(e.getEntity(), e.getPlayer()); }

    // ------------------------------------------------------------------ using
    @EventHandler(priority = EventPriority.LOW)
    void onUse(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        Block b = e.getClickedBlock();
        ItemStack in = e.getItem();
        if (e.getAction() == Action.RIGHT_CLICK_BLOCK && bases.items().isCharge(in)) {
            e.setCancelled(true);
            if (e.getHand() == EquipmentSlot.HAND) bases.raids().charge(p, b);
            return;
        }
        if (b == null || e.getAction() == Action.LEFT_CLICK_BLOCK || e.useInteractedBlock() == Event.Result.DENY) return;
        Found f = foreign(p, at(b));
        if (f == null) return;
        Material m = b.getType();
        if (e.getAction() == Action.PHYSICAL) {                          // (plates and wires work: they may be a trap)
            if (m == Material.FARMLAND || m == Material.TURTLE_EGG || m == Material.SNIFFER_EGG) e.setCancelled(true);
            return;
        }
        if (bases.isBase(b) || plugin.guarded(b)) return;                // (they have their own rules)
        // (a ripe field too: features harvest by hand. Sneaking with something in hand builds against it, like everywhere)
        boolean opens = (m.isInteractable() || b.getBlockData() instanceof org.bukkit.block.data.Ageable) && !visitor(b) && !own(p, b) && !(p.isSneaking() && in != null);
        boolean acts = in != null && works(in.getType()) && !(p.getGameMode() == GameMode.ADVENTURE);
        if (opens) e.setUseInteractedBlock(Event.Result.DENY);           // (only then: a refused block also stops the item in hand)
        if (acts) e.setUseItemInHand(Event.Result.DENY);
        if ((opens || acts) && e.getHand() == EquipmentSlot.HAND) tell(p, f);
    }

    /** What anybody may use in a base: doors a hand opens, and what only shows them their own things. */
    private static boolean visitor(Block b) {
        Material m = b.getType();
        return b.getBlockData() instanceof Door && m != Material.IRON_DOOR || m == Material.CRAFTING_TABLE || m == Material.ENDER_CHEST;
    }

    /** Items that change the block they are used on without an event of their own that says so. Food, bows, pearls... stay free. */
    private static boolean works(Material m) {
        String n = m.name();
        return Tag.ITEMS_HOES.isTagged(m) || Tag.ITEMS_AXES.isTagged(m) || Tag.ITEMS_SHOVELS.isTagged(m) || n.endsWith("_SPAWN_EGG") || n.endsWith("_DYE") || n.endsWith("MINECART")
                || n.endsWith("_BOAT") || n.endsWith("_RAFT") || switch (m) {
                    case FLINT_AND_STEEL, FIRE_CHARGE, BONE_MEAL, HONEYCOMB, BRUSH, SHEARS, GLASS_BOTTLE, INK_SAC, GLOW_INK_SAC, ENDER_EYE, ARMOR_STAND, END_CRYSTAL, ITEM_FRAME,
                         GLOW_ITEM_FRAME, PAINTING, LEAD -> true;
                    default -> false;
                };
    }

    /** At most one line every 2 s. */
    private boolean stale(Player p) {
        long now = System.currentTimeMillis();
        Long t = silent.get(p.getUniqueId());
        if (t != null && now - t < 2000) return false;
        silent.put(p.getUniqueId(), now);
        return true;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBucketOut(PlayerBucketEmptyEvent e) {
        Found f = at(e.getBlock());
        need(e, e.getPlayer(), f);
        if (f != null && !e.isCancelled() && bases.walls().open(f.owner(), e.getBlock())) {    // (the wall comes back there: it would be gone)
            e.setCancelled(true);
            bases.bar(e.getPlayer(), "base-wall-block");
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) void onBucketIn(PlayerBucketFillEvent e) { need(e, e.getPlayer(), at(e.getBlock())); }
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) void onSign(SignChangeEvent e) { need(e, e.getPlayer(), at(e.getBlock())); }
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) void onHarvest(PlayerHarvestBlockEvent e) { need(e, e.getPlayer(), at(e.getHarvestedBlock())); }
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) void onLectern(PlayerTakeLecternBookEvent e) { need(e, e.getPlayer(), at(e.getLectern().getLocation())); }
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) void onCauldron(CauldronLevelChangeEvent e) { if (e.getEntity() instanceof Player p) need(e, p, at(e.getBlock())); }

    // ------------------------------------------------------------------ things that aren't blocks
    private void touch(Cancellable e, Player p, Entity x) { if (kept(x) && !own(p, x)) need(e, p, at(x.getLocation())); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) void onTouch(PlayerInteractEntityEvent e) { touch(e, e.getPlayer(), e.getRightClicked()); }
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) void onTouchAt(PlayerInteractAtEntityEvent e) { touch(e, e.getPlayer(), e.getRightClicked()); }
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) void onStand(PlayerArmorStandManipulateEvent e) { touch(e, e.getPlayer(), e.getRightClicked()); }
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) void onFrame(PlayerItemFrameChangeEvent e) { touch(e, e.getPlayer(), e.getItemFrame()); }
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) void onLeash(PlayerLeashEntityEvent e) { touch(e, e.getPlayer(), e.getEntity()); }
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) void onUnleash(PlayerUnleashEntityEvent e) { touch(e, e.getPlayer(), e.getEntity()); }
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) void onShear(PlayerShearEntityEvent e) { touch(e, e.getPlayer(), e.getEntity()); }
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true) void onScoop(PlayerBucketEntityEvent e) { touch(e, e.getPlayer(), e.getEntity()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onRod(PlayerFishEvent e) { if (e.getState() == PlayerFishEvent.State.CAUGHT_ENTITY && e.getCaught() != null) touch(e, e.getPlayer(), e.getCaught()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onRide(VehicleEnterEvent e) {
        if (e.getEntered() instanceof Player p) { touch(e, p, e.getVehicle()); return; }
        // an animal into a boat or cart that an outsider sent in, or sits in: that is how animals leave
        Found f = kept(e.getEntered()) ? at(e.getEntered().getLocation()) : null;
        if (f == null) return;
        UUID by = BaseSpots.by((PersistentDataHolder) e.getVehicle());
        if (by != null && !bases.ours(by, f.owner()) || e.getVehicle().getPassengers().stream().anyMatch(x -> x instanceof Player p && refuses(p, e.getEntered()))) e.setCancelled(true);
    }

    /** An outsider's wheat leads nothing away (silently: a visitor may well hold some). */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onLure(EntityTargetEvent e) {
        if (e.getReason() == EntityTargetEvent.TargetReason.TEMPT && e.getTarget() instanceof Player p && refuses(p, e.getEntity())) e.setCancelled(true);
        // nor do their wolves chase one: they couldn't bite it, but an arrow that did no harm would send them after it
        else if (e.getEntity() instanceof Tameable && e.getTarget() != null && refuses(behind(e.getEntity()), e.getTarget())) e.setCancelled(true);
    }

    /** Wind charges, blasts and blows push nothing over the fence. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onKnock(EntityKnockbackEvent e) {
        if (bases.wild(e.getEntity().getWorld()) || !kept(e.getEntity())) return;
        Player p = e instanceof EntityPushedByEntityAttackEvent by ? behind(by.getPushedBy()) : null;
        if (p == null && e.getCause() == EntityKnockbackEvent.Cause.EXPLOSION) {
            UUID by = plugin.friendFire().nameless(e.getEntity().getLocation());
            p = by == null ? null : org.bukkit.Bukkit.getPlayer(by);
        }
        if (refuses(p, e.getEntity())) e.setCancelled(true);
    }

    /** What a splash does besides its damage: poison, slowness... from an outsider, or a dispenser outside. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onSplash(PotionSplashEvent e) {
        for (LivingEntity v : e.getAffectedEntities()) if (spares(e.getPotion().getShooter(), v)) e.setIntensity(v, 0);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onCloud(AreaEffectCloudApplyEvent e) { e.getAffectedEntities().removeIf(v -> spares(e.getEntity().getSource(), v)); }

    /** What {@code by} threw does nothing to this one. */
    boolean spares(ProjectileSource by, LivingEntity v) {
        if (by instanceof BlockProjectileSource d) return !bases.wild(v.getWorld()) && kept(v) && at(v.getLocation()) != null && at(d.getBlock()) != at(v.getLocation());
        return by instanceof Entity x && refuses(behind(x), v);
    }

    /** Called lightning turns no pig and no villager into something else. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onZap(EntityZapEvent e) { if (refuses(behind(e.getBolt()), e.getEntity())) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onMount(EntityMountEvent e) { if (e.getEntity() instanceof Player p) touch(e, p, e.getMount()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onHang(HangingPlaceEvent e) { if (e.getPlayer() != null) need(e, e.getPlayer(), at(e.getEntity().getLocation())); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPutIn(EntityPlaceEvent e) { if (e.getPlayer() != null) need(e, e.getPlayer(), at(e.getEntity().getLocation())); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onUnhang(HangingBreakEvent e) {
        if (e instanceof HangingBreakByEntityEvent by && by.getRemover() != null) harm(e, e.getEntity(), by.getRemover());
        else if (e.getCause() == HangingBreakEvent.RemoveCause.EXPLOSION && at(e.getEntity().getLocation()) != null) e.setCancelled(true);
        else if (e.getCause() == HangingBreakEvent.RemoveCause.PHYSICS) {                      // (the wall behind it was dug: it hangs on)
            Found f = at(e.getEntity().getLocation());
            if (f != null && bases.walls().raid(f.owner()) && bases.walls().near(f.owner(), e.getEntity().getLocation().getBlock().getRelative(e.getEntity().getAttachedFace()))) e.setCancelled(true);
        }
    }

    /** Something of a base is hurt by {@code by}: only ours may, or whoever it belongs to. */
    private void harm(Cancellable e, Entity what, Entity by) {
        Found f = at(what.getLocation());
        if (f == null) return;
        Player p = behind(by);
        if (p != null) { if (!own(p, what)) need(e, p, f); }
        else if ((by instanceof TNTPrimed || by instanceof EnderCrystal || by instanceof Projectile) && !blast(by, f)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onHurt(EntityDamageEvent e) {
        Entity x = e.getEntity();
        if (!kept(x)) return;
        Found f = at(x.getLocation());
        if (f == null) return;
        Entity cause = e.getDamageSource().getCausingEntity(), direct = e.getDamageSource().getDirectEntity();
        Player p = cause == null ? null : behind(cause);
        if (p == null && direct != null) p = behind(direct);
        if (p == null && e instanceof EntityDamageByEntityEvent by) p = behind(by.getDamager());       // (lightning is only named here)
        if (p != null) {
            if (!own(p, x)) need(e, p, f);
            // (a wolf that was after it before they came onto the land: it gives up at the first bite; next tick, it is in the middle of it)
            if (e.isCancelled() && direct instanceof Mob m && m instanceof Tameable) plugin.getServer().getScheduler().runTask(plugin, () -> { if (x.equals(m.getTarget())) m.setTarget(null); });
            return;
        }
        if (e.getCause() == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION) { if (direct == null || !blast(direct, f)) e.setCancelled(true); }
        else if (e.getCause() == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION) {
            Location o = e.getDamageSource().getSourceLocation();
            if (o == null || at(o) != f) e.setCancelled(true);
        } else if (e instanceof EntityDamageByEntityEvent by && by.getDamager() instanceof Projectile s && s.getShooter() instanceof BlockProjectileSource d
                && at(d.getBlock()) != f) e.setCancelled(true);          // (a dispenser outside)
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onSetAlight(EntityCombustByEntityEvent e) {
        Player p = behind(e.getCombuster());
        if (p != null && kept(e.getEntity()) && !own(p, e.getEntity()) && foreign(p, at(e.getEntity().getLocation())) != null) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onVehicleHit(VehicleDamageEvent e) { if (e.getAttacker() != null) harm(e, e.getVehicle(), e.getAttacker()); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onVehicleGone(VehicleDestroyEvent e) { if (e.getAttacker() != null) harm(e, e.getVehicle(), e.getAttacker()); }

    /** Only what they dropped themselves. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPickUp(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p && foreign(p, at(e.getItem().getLocation())) != null && !p.getUniqueId().equals(e.getItem().getThrower())
                && !p.getUniqueId().equals(e.getItem().getOwner())) e.setCancelled(true);
    }

    /** What falls out of something they may take apart is theirs to pick up. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onOwnDrops(org.bukkit.event.block.BlockDropItemEvent e) {
        if (foreign(e.getPlayer(), at(e.getBlock())) != null) e.getItems().forEach(i -> i.setThrower(e.getPlayer().getUniqueId()));
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onOwnDrops(org.bukkit.event.entity.EntityDropItemEvent e) {
        UUID by = at(e.getEntity().getLocation()) == null ? null : BaseSpots.by((PersistentDataHolder) e.getEntity());
        if (by != null) e.getItemDrop().setThrower(by);
    }

    /** A hopper cart somebody else sent in takes nothing while it is in there. */
    @EventHandler
    void onRoll(VehicleMoveEvent e) {
        if (!(e.getVehicle() instanceof HopperMinecart h) || e.getFrom().getBlockX() == e.getTo().getBlockX() && e.getFrom().getBlockZ() == e.getTo().getBlockZ()) return;
        Found f = at(e.getTo());
        UUID by = BaseSpots.by((PersistentDataHolder) h);
        boolean off = f != null && by != null && !bases.ours(by, f.owner()), was = h.getPersistentDataContainer().has(OFF);
        if (off && !was && h.isEnabled()) {
            h.setEnabled(false);
            h.getPersistentDataContainer().set(OFF, org.bukkit.persistence.PersistentDataType.BOOLEAN, true);
        } else if (!off && was) {
            h.setEnabled(true);
            h.getPersistentDataContainer().remove(OFF);
        }
    }

    private static final org.bukkit.NamespacedKey OFF = new org.bukkit.NamespacedKey("smp", "base-off");

    // ------------------------------------------------------------------ cars
    /**
     * A car that stands in somebody's base, to someone who is neither one of them nor its owner: nothing but looking at it, until
     * one of them sits in it. Then a guest may ride along, and in a fight it is a car like any other (or a raid would be
     * sat out in one).
     */
    boolean car(Player p, UUID owner, Location at, Player[] riders) {
        Found f = p.getUniqueId().equals(owner) ? null : foreign(p, at(at));
        if (f == null) return false;
        for (Player r : riders) if (r != null && (r.getUniqueId().equals(owner) || bases.ours(r.getUniqueId(), f.owner()))) return false;
        return true;
    }

    /** Its trunk is a container like the chests around it, whoever sits in the car. */
    boolean trunk(Player p, UUID owner, Location at) { return !p.getUniqueId().equals(owner) && foreign(p, at(at)) != null; }

    /** A blast nobody of theirs set off, or a knock: an empty car in a base takes neither. {@code by} null: a block's blast at {@code from}. */
    boolean carBlast(Entity by, Location from, Location at) {
        Found f = at(at);
        return f != null && (by == null ? at(from) != f : !blast(by, f));
    }

    // ------------------------------------------------------------------ blasts
    /** This may break things in that base: one of us set it off, or it was lit in there. */
    private boolean blast(Entity by, Found f) {
        Player p = behind(by);
        if (p != null) return foreign(p, f) == null;
        Location o = by.getOrigin();
        return by instanceof TNTPrimed && o != null && at(o) == f;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBoom(EntityExplodeEvent e) {
        if (bases.wild(e.getLocation().getWorld())) return;
        e.blockList().removeIf(b -> { Found f = at(b); return f != null && !blast(e.getEntity(), f); });
    }

    /** Beds, anchors, lucky block traps: only in the base they stand in themselves. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBlockBoom(BlockExplodeEvent e) {
        if (bases.wild(e.getBlock().getWorld())) return;
        Found from = at(e.getBlock());
        e.blockList().removeIf(b -> { Found f = at(b); return f != null && f != from; });
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onTnt(TNTPrimeEvent e) {
        Found f = at(e.getBlock());
        Player p = f == null || e.getPrimingEntity() == null ? null : behind(e.getPrimingEntity());
        if (p != null) need(e, p, f);
    }

    // ------------------------------------------------------------------ what moves by itself doesn't come in
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onFlow(BlockFromToEvent e) {
        Block to = e.getToBlock();
        Found f = at(to);
        if (f != null && (f != at(e.getBlock()) || bases.walls().open(f.owner(), to))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPush(BlockPistonExtendEvent e) { if (!bases.wild(e.getBlock().getWorld()) && moves(e.getBlock(), e.getBlocks(), e.getDirection(), true)) e.setCancelled(true); }

    /** A pull reports the way the blocks go on some versions and the way the piston looks on others: both ends are checked. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPull(BlockPistonRetractEvent e) {
        if (bases.wild(e.getBlock().getWorld()) || e.getBlocks().isEmpty()) return;
        if (moves(e.getBlock(), e.getBlocks(), e.getDirection(), false) || moves(e.getBlock(), e.getBlocks(), e.getDirection().getOppositeFace(), false)) e.setCancelled(true);
    }

    private boolean moves(Block piston, List<Block> moved, BlockFace to, boolean head) {
        Found home = at(piston);
        if (head && into(home, piston.getRelative(to))) return true;
        for (Block b : moved) if (into(home, b) || into(home, b.getRelative(to))) return true;
        return false;
    }

    private boolean into(Found home, Block b) {
        Found f = at(b);
        return f != null && (f != home || bases.walls().open(f.owner(), b));
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onDispense(BlockDispenseEvent e) {
        Block b = e.getBlock();
        if (b.getBlockData() instanceof Directional d && into(at(b), b.getRelative(d.getFacing()))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onGrow(StructureGrowEvent e) {
        if (bases.wild(e.getWorld())) return;
        Found from = at(e.getLocation());
        e.getBlocks().removeIf(s -> into(from, s.getBlock()));
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBoneMeal(BlockFertilizeEvent e) {
        if (bases.wild(e.getBlock().getWorld())) return;
        Found from = at(e.getBlock());
        if (e.getPlayer() != null) need(e, e.getPlayer(), from);
        e.getBlocks().removeIf(s -> into(from, s.getBlock()));
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onSponge(SpongeAbsorbEvent e) {
        if (bases.wild(e.getBlock().getWorld())) return;
        Found from = at(e.getBlock());
        e.getBlocks().removeIf(s -> into(from, s.getBlock()));
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onSpread(BlockSpreadEvent e) { if (e.getNewState().getType() == Material.FIRE && into(at(e.getSource()), e.getBlock())) e.setCancelled(true); }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onBurn(BlockBurnEvent e) {
        Found f = at(e.getBlock());
        if (f != null && (e.getIgnitingBlock() == null || at(e.getIgnitingBlock()) != f)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onIgnite(BlockIgniteEvent e) {
        Found f = at(e.getBlock());
        if (f == null) return;
        if (e.getPlayer() != null) { need(e, e.getPlayer(), f); return; }
        Player p = e.getIgnitingEntity() == null ? null : behind(e.getIgnitingEntity());
        if (p != null) { if (foreign(p, f) != null) e.setCancelled(true); }
        else if (e.getIgnitingBlock() == null || at(e.getIgnitingBlock()) != f) e.setCancelled(true);      // lightning, a ghast, fire and lava outside
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onFrost(EntityBlockFormEvent e) { if (e.getEntity() instanceof Player p && foreign(p, at(e.getBlock())) != null) e.setCancelled(true); }

    /** Falling blocks, endermen, the wither, zombies at doors, arrows into pots and flowers. Sheep eat and villagers farm. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onEntityBlock(EntityChangeBlockEvent e) {
        Found f = at(e.getBlock());
        if (f == null) return;
        Entity x = e.getEntity();
        if (x instanceof FallingBlock b) {
            boolean lands = !e.getTo().isAir();
            Location o = b.getOrigin();
            if (lands ? o == null || at(o) != f || bases.walls().open(f.owner(), e.getBlock()) : bases.walls().raid(f.owner()) && bases.walls().near(f.owner(), e.getBlock())) e.setCancelled(true);
            return;
        }
        Player p = behind(x);
        if (p != null) { if (foreign(p, f) != null) { e.setCancelled(true); if (x == p) tell(p, f); } }
        else if (!(x instanceof Animals) && !(x instanceof AbstractVillager)) e.setCancelled(true);
    }

    /** An outsider's arrow or thrown thing on a button. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onEntityUse(EntityInteractEvent e) {
        if (!(e.getEntity() instanceof Projectile)) return;
        Player p = behind(e.getEntity());
        if (p != null && foreign(p, at(e.getBlock())) != null) e.setCancelled(true);
    }

    // ------------------------------------------------------------------ holes a raid made stay as they are
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPopOff(BlockDestroyEvent e) {
        Found f = bases.walls().idle() ? null : at(e.getBlock());
        if (f != null && bases.walls().near(f.owner(), e.getBlock())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onDecay(LeavesDecayEvent e) {
        Found f = bases.walls().idle() ? null : at(e.getBlock());
        if (f != null && bases.walls().raid(f.owner())) e.setCancelled(true);
    }

    // ------------------------------------------------------------------ portals
    /** A portal that is there works for everybody. One somebody else lights isn't made in a base; and when the other side of a
     *  trip would be, it is made beside the base instead. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onPortal(PortalCreateEvent e) {
        if (bases.wild(e.getWorld()) || !(e.getEntity() instanceof Player p)) return;
        Found f = null;
        for (BlockState s : e.getBlocks()) if (f == null) f = foreign(p, at(s.getLocation()));
        if (f == null) return;
        e.setCancelled(true);
        if (e.getReason() == PortalCreateEvent.CreateReason.NETHER_PAIR) beside.put(p.getUniqueId(), System.currentTimeMillis());
        else tell(p, f);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    void onTrip(PlayerPortalEvent e) {
        Long t = beside.get(e.getPlayer().getUniqueId());
        if (t == null || e.getTo() == null) return;
        if (System.currentTimeMillis() - t > 10_000) { beside.remove(e.getPlayer().getUniqueId()); return; }
        Location to = e.getTo().clone();
        World w = to.getWorld();
        // a base may stand next to the next one: out past each of them
        for (int i = 0; i < 8; i++) {
            Found f = null;
            int r = e.getCreationRadius() + 4;
            for (int dx = -r; dx <= r && f == null; dx += r) for (int dz = -r; dz <= r && f == null; dz += r) f = foreign(e.getPlayer(), bases.at(w, to.getBlockX() + dx, to.getBlockZ() + dz));
            if (f == null) break;
            var a = bases.area(f.base());
            int far = a.r() + r + 2;
            double dx = to.getX() - a.x(), dz = to.getZ() - a.z();
            if (Math.abs(dx) >= Math.abs(dz)) to.setX(a.x() + (dx < 0 ? -far : far));
            else to.setZ(a.z() + (dz < 0 ? -far : far));
        }
        e.setTo(to);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        told.remove(u);
        silent.remove(u);
        beside.remove(u);
    }
}
