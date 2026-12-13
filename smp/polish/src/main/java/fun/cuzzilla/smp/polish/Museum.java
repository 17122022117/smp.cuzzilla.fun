package fun.cuzzilla.smp.polish;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.GameRules;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Season end (owner, batch 2): "museum" mode. The world stays open to walk around and look at, nothing changes:
 * everyone in adventure, no damage or hunger, no block/container/entity changes by players, no drops or pickups,
 * no explosions, fire or mob griefing; chat, warps and walking stay. Containers open read-only.
 * <p>
 * On when {@code museum.mode} is "on", or "auto" (default) once the season is over (day &gt; season length).
 * The env var SMP_MUSEUM (set by {@code ./ops.sh phase museum}) overrides the config. Ops (smppolish.admin) are exempt
 * from the gamemode switch so the owner can still fix things.
 */
final class Museum implements Listener {
    private static final Set<String> BLOCKED_COMMANDS = Set.of("trade", "image", "vault");

    private final SmpPolish plugin;
    private boolean announced;

    Museum(SmpPolish plugin) {
        this.plugin = plugin;
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40, 100);
        plugin.testHooks().state("museum", a -> Map.of("active", active()));
    }

    String mode() {
        String env = System.getenv("SMP_MUSEUM");
        if (env != null && !env.isBlank()) return env.strip().toLowerCase(Locale.ROOT);
        return plugin.settings().merged().getString("museum.mode", "auto").toLowerCase(Locale.ROOT);
    }

    boolean active() {
        return switch (mode()) {
            case "on" -> true;
            case "off" -> false;
            default -> {
                var s = plugin.settings().season();
                int day = s.day(java.time.Instant.ofEpochMilli(plugin.clock().millis()));
                yield day > s.lengthDays();
            }
        };
    }

    /** Museum mode applies in this world: QoL features that change the world (sorting, bonemeal, graves) stay off. */
    boolean here(World w) {
        return active() && w != null && plugin.settings().qol(w);
    }

    private boolean exempt(Player p) {
        return p.hasPermission("smppolish.admin");
    }

    // ------------------------------------------------------------------ switching on
    private void tick() {
        if (!active()) {
            announced = false;
            return;
        }
        for (World w : Bukkit.getWorlds()) {
            if (!plugin.settings().qol(w)) continue;
            set(w, GameRules.MOB_GRIEFING, false);
            set(w, GameRules.TNT_EXPLODES, false);
            set(w, GameRules.SPAWN_MOBS, false);
            set(w, GameRules.SPAWN_PHANTOMS, false);
            set(w, GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, 0);
        }
        for (Player p : Bukkit.getOnlinePlayers()) settle(p);
        if (!announced) {
            announced = true;
            if (!plugin.store().museumAnnounced) {
                plugin.store().museumAnnounced = true;
                plugin.store().save();
                for (Player p : Bukkit.getOnlinePlayers()) plugin.hints().offerChat(p, "museum", "museum-start");
                var s = plugin.settings().season();
                plugin.relay().daily(s.lengthDays(), s.lengthDays(), List.of(
                        Component.text("the season is over. the world stays open as a museum: walk around, nothing changes."),
                        Component.text("the site stays up: come back any time and look around in spectator, like season 0.")), true);
                plugin.getLogger().info("museum: on");
            }
        }
    }

    private static <T> void set(World w, org.bukkit.GameRule<T> rule, T value) {
        if (!value.equals(w.getGameRuleValue(rule))) w.setGameRule(rule, value);
    }

    private void settle(Player p) {
        if (!here(p.getWorld()) || exempt(p) || !plugin.settings().on("museum.adventure")) return;
        if (p.getGameMode() != GameMode.ADVENTURE) p.setGameMode(GameMode.ADVENTURE);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onJoin(PlayerJoinEvent e) {
        settle(e.getPlayer());
        if (here(e.getPlayer().getWorld())) plugin.hints().offerChat(e.getPlayer(), "museum", "museum-start");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onWorld(PlayerChangedWorldEvent e) {
        settle(e.getPlayer());
    }

    // ------------------------------------------------------------------ nothing changes
    private void deny(Cancellable e, World w) {
        if (here(w)) e.setCancelled(true);
    }

    private void deny(Cancellable e, Player p) {
        if (here(p.getWorld()) && !exempt(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST) void onBreak(BlockBreakEvent e) { deny(e, e.getPlayer()); }
    @EventHandler(priority = EventPriority.LOWEST) void onPlace(BlockPlaceEvent e) { deny(e, e.getPlayer()); }
    @EventHandler(priority = EventPriority.LOWEST) void onSign(SignChangeEvent e) { deny(e, e.getPlayer()); }
    @EventHandler(priority = EventPriority.LOWEST) void onBook(PlayerEditBookEvent e) { deny(e, e.getPlayer()); }
    @EventHandler(priority = EventPriority.LOWEST) void onEmpty(PlayerBucketEmptyEvent e) { deny(e, e.getPlayer()); }
    @EventHandler(priority = EventPriority.LOWEST) void onFill(PlayerBucketFillEvent e) { deny(e, e.getPlayer()); }
    @EventHandler(priority = EventPriority.LOWEST) void onDrop(PlayerDropItemEvent e) { deny(e, e.getPlayer()); }
    @EventHandler(priority = EventPriority.LOWEST) void onStand(PlayerArmorStandManipulateEvent e) { deny(e, e.getPlayer()); }
    @EventHandler(priority = EventPriority.LOWEST) void onEntity(PlayerInteractEntityEvent e) { deny(e, e.getPlayer()); }
    @EventHandler(priority = EventPriority.LOWEST) void onHangPlace(HangingPlaceEvent e) { deny(e, e.getEntity().getWorld()); }
    @EventHandler(priority = EventPriority.LOWEST) void onHangBreak(HangingBreakEvent e) { deny(e, e.getEntity().getWorld()); }
    @EventHandler(priority = EventPriority.LOWEST) void onDamage(EntityDamageEvent e) {
        if (e.getCause() != EntityDamageEvent.DamageCause.KILL && e.getCause() != EntityDamageEvent.DamageCause.WORLD_BORDER
                && e.getCause() != EntityDamageEvent.DamageCause.VOID) deny(e, e.getEntity().getWorld());
    }
    @EventHandler(priority = EventPriority.LOWEST) void onVehicleDamage(VehicleDamageEvent e) { deny(e, e.getVehicle().getWorld()); }
    @EventHandler(priority = EventPriority.LOWEST) void onVehicleDestroy(VehicleDestroyEvent e) { deny(e, e.getVehicle().getWorld()); }
    @EventHandler(priority = EventPriority.LOWEST) void onFood(FoodLevelChangeEvent e) {
        if (e.getFoodLevel() < e.getEntity().getFoodLevel()) deny(e, e.getEntity().getWorld());
    }
    @EventHandler(priority = EventPriority.LOWEST) void onChange(EntityChangeBlockEvent e) {
        if (!(e.getEntity() instanceof Player p) || !exempt(p)) deny(e, e.getBlock().getWorld());
    }
    @EventHandler(priority = EventPriority.LOWEST) void onIgnite(BlockIgniteEvent e) { deny(e, e.getBlock().getWorld()); }

    @EventHandler(priority = EventPriority.LOWEST)
    void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p) deny(e, p);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onExplode(EntityExplodeEvent e) {
        if (here(e.getLocation().getWorld())) e.blockList().clear();
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onBlockExplode(BlockExplodeEvent e) {
        if (here(e.getBlock().getWorld())) e.blockList().clear();
    }

    /** Right-clicks on blocks: containers may open (read-only, below); everything else that changes a block doesn't. */
    @EventHandler(priority = EventPriority.LOWEST)
    void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (!here(p.getWorld()) || exempt(p)) return;
        if (e.getAction() == Action.PHYSICAL) {          // farmland, pressure plates, tripwires, turtle eggs
            e.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
            return;
        }
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) {
            if (e.getAction() == Action.RIGHT_CLICK_AIR) e.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
            return;
        }
        boolean container = e.getClickedBlock().getState(false) instanceof org.bukkit.block.Container
                || e.getClickedBlock().getType() == org.bukkit.Material.ENDER_CHEST;
        e.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
        if (!container) e.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
    }

    /** Containers are read-only: nothing moves in or out (the player's own inventory screen still works). */
    @EventHandler(priority = EventPriority.LOWEST)
    void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p) || !here(p.getWorld()) || exempt(p)) return;
        if (e.getView().getTopInventory().getType() != InventoryType.CRAFTING) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onDrag(InventoryDragEvent e) {
        if (!(e.getWhoClicked() instanceof Player p) || !here(p.getWorld()) || exempt(p)) return;
        if (e.getView().getTopInventory().getType() != InventoryType.CRAFTING) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (!here(p.getWorld()) || exempt(p)) return;
        String cmd = fun.cuzzilla.smp.polish.core.CommandNames.base(e.getMessage());  // "/smppolish:vault" too
        if (BLOCKED_COMMANDS.contains(cmd)) {
            e.setCancelled(true);
            plugin.messenger().send(p, "museum-closed", Messenger.Channel.CHAT);
        }
    }
}
