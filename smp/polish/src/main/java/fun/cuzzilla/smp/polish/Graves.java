package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.GraveRules;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Skull;
import org.bukkit.block.data.Rotatable;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Graves (owner rules, DECISIONS.md § Season QoL). On death in a QoL world (keep_inventory off) the drops and the XP
 * vanilla would drop go into a grave: a player head at the death spot (or the nearest usable spot; void deaths use
 * the last safe ground spot). 0-10 min only the owner can open it, 10-30 min anyone, after 30 min it breaks open and
 * the items drop. Items live in graves.yml (not in a block container): hoppers can't drain it, restarts keep it.
 * <p>
 * Safety: one shared GUI inventory per grave (two looters see the same items: no dupe), items can only be taken OUT
 * (every click type that would put an item in is cancelled, drags too), the head can't be broken, blown up, pushed,
 * washed away or taken by mobs, and a grave that expires in an unloaded chunk loads it and drops exactly once.
 */
final class Graves implements Listener {
    static final class Grave {
        final UUID id, owner;
        final String ownerName, world;
        final int x, y, z;
        final long created;
        List<ItemStack> items;
        int xp;
        boolean notifiedOwner;

        Grave(UUID id, UUID owner, String ownerName, String world, int x, int y, int z, long created, List<ItemStack> items, int xp) {
            this.id = id; this.owner = owner; this.ownerName = ownerName; this.world = world;
            this.x = x; this.y = y; this.z = z; this.created = created; this.items = items; this.xp = xp;
        }

        String key() { return world + ":" + x + ":" + y + ":" + z; }
    }

    /** The GUI of one grave; shared by everyone who has it open. */
    static final class GraveHolder implements InventoryHolder, LiveNet.Shown {
        final UUID id;
        Inventory inv;
        GraveHolder(UUID id) { this.id = id; }
        @Override public Inventory getInventory() { return inv; }
    }

    private static final Set<InventoryAction> TAKE_FROM_GRAVE = EnumSet.of(InventoryAction.PICKUP_ALL,
            InventoryAction.PICKUP_HALF, InventoryAction.PICKUP_ONE, InventoryAction.PICKUP_SOME,
            InventoryAction.MOVE_TO_OTHER_INVENTORY, InventoryAction.DROP_ALL_SLOT, InventoryAction.DROP_ONE_SLOT,
            InventoryAction.NOTHING);

    private final SmpPolish plugin;
    private final File file;
    private final Map<String, Map<String, Object>> unreadable = new java.util.LinkedHashMap<>(); // raw entries kept as-is
    private final NamespacedKey pdcKey;
    private final Map<UUID, Grave> graves = new ConcurrentHashMap<>();
    private final Map<String, UUID> byBlock = new ConcurrentHashMap<>();
    private final Map<UUID, GraveHolder> open = new HashMap<>();
    private final java.util.Set<UUID> pendingSave = new java.util.HashSet<>();   // a saveData of theirs still queued

    /** A grave write/save for this player that hasn't landed yet (chest shops wait for it: plan § 5.6 H-29). */
    boolean pendingFor(UUID u) { return pendingSave.contains(u); }
    private final Map<UUID, Location> lastSafe = new ConcurrentHashMap<>();
    private final Map<UUID, Map.Entry<String, Location>> pendingDeathLine = new ConcurrentHashMap<>();
    private final Map<UUID, List<Map.Entry<String, Location>>> pendingNotes = new ConcurrentHashMap<>();

    Graves(SmpPolish plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "graves.yml");
        this.pdcKey = new NamespacedKey(plugin, "grave");
        load();
        plugin.testHooks().state("graves", a -> {
            List<Map<String, Object>> l = new ArrayList<>();
            for (Grave g : graves.values()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", g.id.toString());
                m.put("owner", g.ownerName);
                m.put("world", g.world);
                m.put("x", g.x); m.put("y", g.y); m.put("z", g.z);
                m.put("state", state(g).name());
                m.put("stacks", (int) currentItems(g).stream().filter(i -> i != null && !i.isEmpty()).count());
                m.put("xp", g.xp);
                m.put("open", open.containsKey(g.id));
                l.add(m);
            }
            return l;
        });
        plugin.testHooks().reset("graves", () -> {
            for (Grave g : new ArrayList<>(graves.values())) {
                g.items = new ArrayList<>();
                g.xp = 0;
                remove(g, "reset");
            }
        });
        plugin.testHooks().ledgerExtra(() -> {
            List<TestHooks.Held> all = new ArrayList<>();
            for (Grave g : graves.values())
                for (ItemStack it : currentItems(g)) if (!isEmpty(it)) all.add(new TestHooks.Held(g.world, g.x, g.y, g.z, it));
            return all;
        });
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20, 20);
    }

    private boolean on() { return plugin.settings().on("graves.enabled"); }
    private long protectMs() { return plugin.settings().merged().getLong("graves.owner-only-minutes") * 60_000L; }
    private long lifeMs() { return plugin.settings().merged().getLong("graves.lifetime-minutes") * 60_000L; }

    GraveRules.State state(Grave g) {
        return GraveRules.state(g.created, plugin.clock().millis(), protectMs(), lifeMs());
    }

    /** The live items: the open GUI if someone has it open, else the stored list. */
    private List<ItemStack> currentItems(Grave g) {
        GraveHolder h = open.get(g.id);
        if (h != null && h.inv != null) return new ArrayList<>(java.util.Arrays.asList(h.inv.getContents()));
        return g.items;
    }

    boolean isGrave(Block b) {
        return (b.getType() == Material.PLAYER_HEAD || b.getType() == Material.PLAYER_WALL_HEAD)
                && byBlock.containsKey(b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ());
    }

    private Grave graveAt(Block b) {
        if (!isGrave(b)) return null;
        UUID id = byBlock.get(b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ());
        return id == null ? null : graves.get(id);
    }

    // ------------------------------------------------------------------ death → grave
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDeath(PlayerDeathEvent e) {
        Player p = e.getEntity();
        World w = p.getWorld();
        if (!plugin.settings().play(w) || plugin.museum().here(w)) return;   // museum: nothing is placed, vanilla drops
        Location at = plugin.bases() == null ? p.getLocation() : plugin.bases().graveNear(p);   // (never shut in somebody's base)
        if (!on() || e.getKeepInventory()) {
            pendingDeathLine.put(p.getUniqueId(), deathLine("death-nograve", at));
            return;
        }
        List<ItemStack> items = new ArrayList<>();
        for (ItemStack it : e.getDrops()) if (it != null && !it.isEmpty()) items.add(it.clone());
        if (items.isEmpty() || items.size() > 54) {
            // nothing to keep (vanilla XP drop stays), or more stacks than a GUI holds (vanilla drops: never lose items)
            pendingDeathLine.put(p.getUniqueId(), deathLine("death-nograve", at));
            return;
        }
        Location safe = lastSafe.get(p.getUniqueId());
        if (safe == null || safe.getWorld() != w) safe = w.getSpawnLocation();   // never a grave floating in the void
        GraveRules.Spot fallback = new GraveRules.Spot(safe.getBlockX(), safe.getBlockY(), safe.getBlockZ());
        Optional<GraveRules.Spot> spot = GraveRules.place(at.getBlockX(), at.getBlockY(), at.getBlockZ(), w.getMinHeight(),
                w.getMaxHeight() - 1, s -> free(w, s), s -> liquid(w, s), fallback);
        if (spot.isEmpty()) {
            plugin.getLogger().warning("no grave spot for " + p.getName() + " at " + at + ": vanilla drops");
            pendingDeathLine.put(p.getUniqueId(), deathLine("death-nograve", at));
            return;
        }
        GraveRules.Spot s = spot.get();
        Grave g = new Grave(UUID.randomUUID(), p.getUniqueId(), p.getName(), w.getName(), s.x(), s.y(), s.z(),
                plugin.clock().millis(), items, e.getDroppedExp());
        placeHead(g, p.getLocation().getYaw());
        graves.put(g.id, g);
        byBlock.put(g.key(), g.id);
        save(); // before the drops vanish: a crash right after must not lose them
        pendingSave.add(p.getUniqueId());
        Bukkit.getScheduler().runTask(plugin, () -> { pendingSave.remove(p.getUniqueId()); if (p.isOnline()) p.saveData(); }); // ... nor dupe them
        e.getDrops().clear();
        e.setDroppedExp(0);
        pendingDeathLine.put(p.getUniqueId(), deathLine("death-grave", new Location(w, s.x(), s.y(), s.z())));
        pendingNotes.put(p.getUniqueId(), enforceCap(g));
        Map<String, Object> l = new LinkedHashMap<>();
        l.put("event", "created");
        l.put("owner", p.getName());
        l.put("x", s.x()); l.put("y", s.y()); l.put("z", s.z());
        l.put("stacks", items.size());
        l.put("xp", g.xp);
        plugin.testHooks().log("SMPGRAVE", l);
    }

    private Map.Entry<String, Location> deathLine(String key, Location at) {
        return Map.entry(key, at.clone());
    }

    private TagResolver coords(Location at) {
        String dim = switch (at.getWorld().getEnvironment()) {
            case NETHER -> "nether";
            case THE_END -> "the end";
            default -> "overworld";
        };
        return TagResolver.resolver(Placeholder.unparsed("x", Integer.toString(at.getBlockX())),
                Placeholder.unparsed("y", Integer.toString(at.getBlockY())),
                Placeholder.unparsed("z", Integer.toString(at.getBlockZ())), Placeholder.unparsed("world", dim));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onRespawn(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        Map.Entry<String, Location> line = pendingDeathLine.remove(p.getUniqueId());
        if (line == null) return;
        // a few ticks later, so it isn't lost in the respawn screen transition
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!p.isOnline()) return;
            plugin.messenger().send(p, line.getKey(), Messenger.Channel.CHAT, coords(line.getValue()));
            for (var note : pendingNotes.getOrDefault(p.getUniqueId(), List.of()))
                plugin.messenger().send(p, note.getKey(), Messenger.Channel.CHAT, coords(note.getValue()),
                        Placeholder.unparsed("max", Integer.toString(plugin.settings().merged().getInt("graves.max-per-player"))));
            pendingNotes.remove(p.getUniqueId());
            if (line.getKey().equals("death-grave"))
                plugin.hints().offer(p, "graves", TagResolver.resolver(
                        Placeholder.unparsed("protect", Long.toString(protectMs() / 60_000)),
                        Placeholder.unparsed("life", Long.toString(lifeMs() / 60_000))));
        }, 5);
    }

    /** Last spot the player stood on solid ground: where a void death's grave goes. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onMove(PlayerMoveEvent e) {
        if (e.getFrom().getBlockX() == e.getTo().getBlockX() && e.getFrom().getBlockY() == e.getTo().getBlockY()
                && e.getFrom().getBlockZ() == e.getTo().getBlockZ()) return;
        Location to = e.getTo();
        Block below = to.clone().subtract(0, 1, 0).getBlock();
        if (below.getType().isSolid() && free(to.getWorld(), new GraveRules.Spot(to.getBlockX(), to.getBlockY(), to.getBlockZ())))
            lastSafe.put(e.getPlayer().getUniqueId(), to.toBlockLocation());
    }

    @EventHandler void onQuit(PlayerQuitEvent e) {
        lastSafe.remove(e.getPlayer().getUniqueId());
    }

    private static boolean free(World w, GraveRules.Spot s) {
        if (s.y() < w.getMinHeight() || s.y() >= w.getMaxHeight()) return false;
        if (!w.getWorldBorder().isInside(new Location(w, s.x() + 0.5, s.y(), s.z() + 0.5))) return false;
        Block b = w.getBlockAt(s.x(), s.y(), s.z());
        return !b.isLiquid() && (b.getType().isAir() || (b.isReplaceable() && !(b.getState(false) instanceof InventoryHolder)));
    }

    private static boolean liquid(World w, GraveRules.Spot s) {
        if (s.y() < w.getMinHeight() || s.y() >= w.getMaxHeight()) return false;
        return w.getBlockAt(s.x(), s.y(), s.z()).isLiquid();
    }

    private void placeHead(Grave g, float yaw) {
        World w = Bukkit.getWorld(g.world);
        if (w == null) return;
        Block b = w.getBlockAt(g.x, g.y, g.z);
        b.setType(Material.PLAYER_HEAD, false);
        if (b.getBlockData() instanceof Rotatable r) {
            r.setRotation(yawFace(yaw));
            b.setBlockData(r, false);
        }
        if (b.getState(false) instanceof Skull skull) {
            dress(skull, g.owner, g.ownerName, g.id);
            skull.update(true, false);
        }
    }

    private void dress(Skull skull, UUID owner, String name, UUID id) {
        skull.setProfile(io.papermc.paper.datacomponent.item.ResolvableProfile.resolvableProfile(Bukkit.createProfile(owner, name)));
        skull.getPersistentDataContainer().set(pdcKey, PersistentDataType.STRING, id.toString());
    }

    /** A head that is in no world and belongs to nobody. (Warmup: the first one loads what the server knows about every kind of block, half of the first death's 100 ms.) */
    void warm() {
        if (Material.PLAYER_HEAD.createBlockData().createBlockState() instanceof Skull skull) dress(skull, new UUID(0, 0), "nobody", new UUID(0, 0));
    }

    private static BlockFace yawFace(float yaw) {
        BlockFace[] faces = {BlockFace.SOUTH, BlockFace.SOUTH_SOUTH_WEST, BlockFace.SOUTH_WEST, BlockFace.WEST_SOUTH_WEST,
                BlockFace.WEST, BlockFace.WEST_NORTH_WEST, BlockFace.NORTH_WEST, BlockFace.NORTH_NORTH_WEST, BlockFace.NORTH,
                BlockFace.NORTH_NORTH_EAST, BlockFace.NORTH_EAST, BlockFace.EAST_NORTH_EAST, BlockFace.EAST,
                BlockFace.EAST_SOUTH_EAST, BlockFace.SOUTH_EAST, BlockFace.SOUTH_SOUTH_EAST};
        int i = Math.round(((yaw % 360 + 360) % 360) / 22.5f) % 16;
        return faces[i].getOppositeFace(); // the head looks back at where the player faced from
    }

    // ------------------------------------------------------------------ opening
    @EventHandler(priority = EventPriority.HIGH)
    void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        Grave g = graveAt(e.getClickedBlock());
        if (g == null) return;
        e.setUseInteractedBlock(Event.Result.DENY);
        e.setUseItemInHand(Event.Result.DENY);
        if (e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        GraveRules.State st = state(g);
        boolean owner = p.getUniqueId().equals(g.owner);
        if (!GraveRules.mayOpen(st, owner)) {
            long left = GraveRules.remaining(g.created, plugin.clock().millis(), protectMs(), lifeMs());
            plugin.messenger().send(p, "grave-locked", Messenger.Channel.ACTIONBAR,
                    Placeholder.unparsed("owner", g.ownerName), Placeholder.unparsed("time", GraveRules.mmss(left)));
            return;
        }
        GraveHolder h = open.computeIfAbsent(g.id, id -> {
            GraveHolder nh = new GraveHolder(id);
            int rows = Math.max(1, Math.min(6, (g.items.size() + 8) / 9));
            Component title = plugin.messenger().render("grave-title", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("owner", g.ownerName));
            nh.inv = Bukkit.createInventory(nh, rows * 9, title == null ? Component.text(g.ownerName) : title);
            for (int i = 0; i < g.items.size() && i < rows * 9; i++) nh.inv.setItem(i, g.items.get(i));
            return nh;
        });
        if (g.xp > 0) {
            p.giveExp(g.xp);
            plugin.testHooks().log("SMPGRAVE", Map.of("event", "xp", "to", p.getName(), "xp", g.xp));
            g.xp = 0;
            save();
        }
        if (!owner && !g.notifiedOwner) {
            g.notifiedOwner = true;
            Player o = Bukkit.getPlayer(g.owner);
            if (o != null) plugin.messenger().send(o, "grave-opened", Messenger.Channel.CHAT, Placeholder.unparsed("who", p.getName()));
        }
        p.openInventory(h.inv);
        p.playSound(p.getLocation(), Sound.BLOCK_CHEST_OPEN, 0.5f, 0.7f);
        plugin.testHooks().log("SMPGRAVE", Map.of("event", "opened", "by", p.getName(), "owner", g.ownerName));
    }

    // ------------------------------------------------------------------ GUI: take only
    @EventHandler(priority = EventPriority.HIGHEST)
    void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof GraveHolder h)) return;
        Inventory top = e.getView().getTopInventory();
        boolean inTop = e.getClickedInventory() != null && e.getClickedInventory().equals(top);
        InventoryAction a = e.getAction();
        boolean ok;
        if (inTop) {
            ok = TAKE_FROM_GRAVE.contains(a)
                    || (a == InventoryAction.HOTBAR_SWAP && e.getHotbarButton() >= 0
                        && isEmpty(e.getWhoClicked().getInventory().getItem(e.getHotbarButton())))
                    || (a == InventoryAction.HOTBAR_SWAP && e.getHotbarButton() < 0
                        && isEmpty(e.getWhoClicked().getInventory().getItemInOffHand()));
        } else {
            // in the player's own inventory: anything except sending items INTO the grave
            ok = a != InventoryAction.MOVE_TO_OTHER_INVENTORY;
        }
        if (a == InventoryAction.COLLECT_TO_CURSOR) ok = true; // only ever moves items onto the cursor
        if (!ok) {
            e.setCancelled(true);
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> sync(h.id));
    }

    private static boolean isEmpty(ItemStack it) {
        return it == null || it.isEmpty();
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onDrag(InventoryDragEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof GraveHolder)) return;
        int topSize = e.getView().getTopInventory().getSize();
        if (e.getRawSlots().stream().anyMatch(s -> s < topSize)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder(false) instanceof GraveHolder h)) return;
        if (e.getPlayer() instanceof Player looter) pendingSave.add(looter.getUniqueId());
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (e.getPlayer() instanceof Player looter) pendingSave.remove(looter.getUniqueId());
            sync(h.id);
            GraveHolder still = open.get(h.id);
            if (still != null && still.inv.getViewers().isEmpty()) {
                open.remove(h.id);
                save();
            }
            // what was taken is in the looter's inventory now: put that on disk too (a crash can't dupe it)
            if (e.getPlayer() instanceof Player pl && pl.isOnline()) pl.saveData();
        });
    }

    /** GUI → store; an empty grave (no items, no xp) is removed. */
    private void sync(UUID id) {
        Grave g = graves.get(id);
        GraveHolder h = open.get(id);
        if (g == null || h == null) return;
        g.items = new ArrayList<>(java.util.Arrays.asList(h.inv.getContents()));
        boolean empty = g.items.stream().allMatch(Graves::isEmpty);
        if (empty && g.xp <= 0) remove(g, "emptied");
    }

    private void remove(Grave g, String why) {
        graves.remove(g.id);
        // another grave may own this block now (this one's head was lost): never clear that one's key or head
        boolean owner = g.id.equals(byBlock.get(g.key()));
        if (owner) byBlock.remove(g.key());
        GraveHolder h = open.remove(g.id);
        if (h != null) for (var v : new ArrayList<>(h.inv.getViewers())) v.closeInventory();
        World w = Bukkit.getWorld(g.world);
        if (w != null && owner) {
            Block b = w.getBlockAt(g.x, g.y, g.z);
            if (b.getType() == Material.PLAYER_HEAD || b.getType() == Material.PLAYER_WALL_HEAD) b.setType(Material.AIR, false);
        }
        save();
        plugin.testHooks().log("SMPGRAVE", Map.of("event", "removed", "why", why, "owner", g.ownerName, "x", g.x, "y", g.y, "z", g.z));
    }

    // ------------------------------------------------------------------ indestructible
    boolean guarded(Block b) {
        return plugin.settings().on("graves.indestructible") && isGrave(b);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onBreak(BlockBreakEvent e) {
        if (guarded(e.getBlock())) {
            e.setCancelled(true);
            plugin.messenger().send(e.getPlayer(), "grave-break", Messenger.Channel.ACTIONBAR);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST) void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(this::guarded); }
    @EventHandler(priority = EventPriority.HIGHEST) void onBlockExplode(BlockExplodeEvent e) { e.blockList().removeIf(this::guarded); }
    @EventHandler(priority = EventPriority.HIGHEST) void onPiston(BlockPistonExtendEvent e) {
        if (e.getBlocks().stream().anyMatch(this::guarded) || guarded(e.getBlock().getRelative(e.getDirection()))) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) void onPistonRetract(BlockPistonRetractEvent e) {
        if (e.getBlocks().stream().anyMatch(this::guarded)) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) void onFlow(BlockFromToEvent e) { if (guarded(e.getToBlock())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) void onEntityChange(EntityChangeBlockEvent e) { if (guarded(e.getBlock())) e.setCancelled(true); }

    // ------------------------------------------------------------------ expiry (once a second)
    private void tick() {
        for (Grave g : new ArrayList<>(graves.values()))
            if (state(g) == GraveRules.State.EXPIRED) breakOpen(g, "expired");
    }

    /** Drops everything at the grave and removes it: on expiry, and for the oldest grave over the cap. Exactly once. */
    private void breakOpen(Grave g, String why) {
        World w = Bukkit.getWorld(g.world);
        if (w == null || !graves.containsKey(g.id)) return;
        w.getChunkAt(g.x >> 4, g.z >> 4); // loads it if nobody is near: the items must still drop, exactly once
        GraveHolder h = open.get(g.id);
        if (h != null) {
            for (var v : new ArrayList<>(h.inv.getViewers())) v.closeInventory();
            g.items = new ArrayList<>(java.util.Arrays.asList(h.inv.getContents()));
            open.remove(g.id);
        }
        Location at = new Location(w, g.x + 0.5, g.y + 0.5, g.z + 0.5);
        // where it is, even in lava (owner, 2026-12-07: reaching your grave in time is on you)
        List<ItemStack> drop = g.items;
        int xp = g.xp;
        g.items = new ArrayList<>();
        g.xp = 0;
        remove(g, why); // saved before anything hits the ground
        for (ItemStack it : drop) if (!isEmpty(it)) w.dropItemNaturally(at, it);
        if (xp > 0) w.spawn(at, ExperienceOrb.class, o -> o.setExperience(xp));
        Player o = Bukkit.getPlayer(g.owner);
        if (o != null && why.equals("expired")) plugin.messenger().send(o, "grave-expired", Messenger.Channel.CHAT, coords(at));
    }

    /** Owner rule: at most graves.max-per-player; a new one over the cap breaks open the oldest. */
    private List<Map.Entry<String, Location>> enforceCap(Grave newest) {
        int max = Math.max(1, plugin.settings().merged().getInt("graves.max-per-player"));
        List<Grave> mine = graves.values().stream().filter(x -> x.owner.equals(newest.owner))
                .sorted(java.util.Comparator.comparingLong((Grave x) -> x.created)).toList();
        List<Map.Entry<String, Location>> notes = new ArrayList<>();
        int over = mine.size() - max;
        for (int i = 0; i < over; i++) {                 // the owner is dead right now: told on respawn
            Grave old = mine.get(i);
            World ow = Bukkit.getWorld(old.world);
            breakOpen(old, "cap");
            if (ow != null) notes.add(Map.entry("grave-cap-broke", new Location(ow, old.x, old.y, old.z)));
        }
        if (mine.size() - Math.max(0, over) == max) {
            World w = Bukkit.getWorld(newest.world);
            if (w != null) notes.add(Map.entry("grave-cap-warn", new Location(w, newest.x, newest.y, newest.z)));
        }
        return notes;
    }

    // ------------------------------------------------------------------ storage
    private void load() {
        SafeYaml.Loaded loaded = SafeYaml.load(file, plugin.getLogger());
        if (loaded.broken()) {      // graves keep working (new deaths must not drop items); the old file is copied aside
            plugin.relay().admin("graves: " + loaded.note().replace("it won't be saved over until it's fixed and the server restarted",
                    "new graves are saved again from now on, so restore old ones from that copy"));
            return;
        }
        YamlConfiguration y = loaded.yaml();
        ConfigurationSection s = y.getConfigurationSection("graves");
        if (s == null) return;
        for (String k : s.getKeys(false)) {
            try {
                ConfigurationSection c = s.getConfigurationSection(k);
                List<ItemStack> items = new ArrayList<>();
                for (String b64 : c.getStringList("items"))
                    items.add(b64.isEmpty() ? null : ItemStack.deserializeBytes(Base64.getDecoder().decode(b64)));
                Grave g = new Grave(UUID.fromString(k), UUID.fromString(c.getString("owner")), c.getString("owner-name"),
                        c.getString("world"), c.getInt("x"), c.getInt("y"), c.getInt("z"), c.getLong("created"), items, c.getInt("xp"));
                g.notifiedOwner = c.getBoolean("notified");
                graves.put(g.id, g);
                byBlock.put(g.key(), g.id);
            } catch (RuntimeException ex) {
                ConfigurationSection raw = s.getConfigurationSection(k);
                if (raw != null) unreadable.put(k, raw.getValues(true));
                plugin.getLogger().log(Level.SEVERE, "unreadable grave " + k + " in " + file + " (kept in the file)", ex);
            }
        }
        plugin.getLogger().info("graves: " + graves.size() + " loaded");
    }

    void save() {
        YamlConfiguration y = new YamlConfiguration();
        unreadable.forEach((k, v) -> v.forEach((path, val) -> {
            if (!(val instanceof ConfigurationSection)) y.set("graves." + k + "." + path, val);
        }));
        for (Grave g : graves.values()) {
            String p = "graves." + g.id;
            y.set(p + ".owner", g.owner.toString());
            y.set(p + ".owner-name", g.ownerName);
            y.set(p + ".world", g.world);
            y.set(p + ".x", g.x); y.set(p + ".y", g.y); y.set(p + ".z", g.z);
            y.set(p + ".created", g.created);
            y.set(p + ".xp", g.xp);
            y.set(p + ".notified", g.notifiedOwner);
            List<String> items = new ArrayList<>();
            for (ItemStack it : currentItems(g)) items.add(isEmpty(it) ? "" : Base64.getEncoder().encodeToString(it.serializeAsBytes()));
            y.set(p + ".items", items);
        }
        try {
            SafeYaml.save(y, file);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "could not save " + file, ex);
        }
    }

    /** On shutdown: GUIs → store, then save. */
    void shutdown() {
        for (UUID id : new ArrayList<>(open.keySet())) {
            Grave g = graves.get(id);
            GraveHolder h = open.get(id);
            if (g != null && h != null) g.items = new ArrayList<>(java.util.Arrays.asList(h.inv.getContents()));
        }
        save();
    }
}
