package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.ItemRules;
import fun.cuzzilla.smp.polish.core.RedstoneMeter;
import io.papermc.paper.datacomponent.DataComponentType;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Fireworks;
import io.papermc.paper.datacomponent.item.ItemEnchantments;
import io.papermc.paper.datacomponent.item.PotionContents;
import io.papermc.paper.event.player.PlayerPickItemEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.vehicle.VehicleCreateEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Pre-season creative test plot lockdown. Active ONLY in the worlds listed under {@code test-guard.worlds}
 * (default: testworld), so the season world is never touched. Four parts (owner decision 2026-12-04):
 * <ol>
 *   <li>no mobs at all (spawn eggs, spawners, golems/withers, breeding, buckets of fish, thrown eggs...)</li>
 *   <li>banned items: explosives, end crystals, respawn anchors, command/structure blocks, xp bottles...</li>
 *   <li>per-chunk caps on armor stands, minecarts, boats, frames, paintings, falling blocks, dropped items, projectiles</li>
 *   <li>items taken from the creative menu are rebuilt from a clean copy with only vanilla cosmetic data
 *       (hand-made NBT from a modified client is dropped; enchantments clamped to their max level)</li>
 * </ol>
 * Plus a redstone throttle: a chunk whose redstone/pistons/dispensers run too fast is paused (doubling pauses).
 */
final class TestGuard implements Listener {
    record ChunkId(UUID world, long key) {}

    /** Data the creative menu legitimately puts on items. Everything else (attributes, can_break, containers,
     *  custom entity/block-entity data, max stack size overrides...) is dropped from creative-menu items. */
    private static final Set<DataComponentType> KEEP = Set.of(
            DataComponentTypes.DAMAGE, DataComponentTypes.CUSTOM_NAME, DataComponentTypes.ENCHANTMENTS,
            DataComponentTypes.STORED_ENCHANTMENTS, DataComponentTypes.POTION_CONTENTS,
            DataComponentTypes.SUSPICIOUS_STEW_EFFECTS, DataComponentTypes.OMINOUS_BOTTLE_AMPLIFIER,
            DataComponentTypes.INSTRUMENT, DataComponentTypes.FIREWORKS, DataComponentTypes.FIREWORK_EXPLOSION,
            DataComponentTypes.BANNER_PATTERNS, DataComponentTypes.BASE_COLOR, DataComponentTypes.DYED_COLOR,
            DataComponentTypes.TRIM, DataComponentTypes.POT_DECORATIONS, DataComponentTypes.PAINTING_VARIANT,
            // no book contents / map ids: the creative menu never hands those out (a client can, with anything in them)
            DataComponentTypes.LODESTONE_TRACKER, DataComponentTypes.BLOCK_DATA,
            DataComponentTypes.JUKEBOX_PLAYABLE, DataComponentTypes.WAXED);
    private static final int MAX_NAME = 50, MAX_FIREWORK_EFFECTS = 8, MAX_FLIGHT = 3;

    private final SmpPolish plugin;
    private final Logger log;
    private final Set<String> worlds;
    private final ItemRules banned;
    private final Map<String, Integer> caps;
    private final RedstoneMeter<ChunkId> meter;
    private final Map<UUID, Long> lastNotice = new HashMap<>();
    private final Map<UUID, Long> lastStripLog = new HashMap<>();

    private TestGuard(SmpPolish plugin, ConfigurationSection c) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
        this.worlds = new HashSet<>(c.getStringList("worlds"));
        this.banned = new ItemRules(c.getStringList("banned-items"));
        Map<String, Integer> caps = new LinkedHashMap<>();
        ConfigurationSection cs = c.getConfigurationSection("entity-caps");
        if (cs != null) for (String k : cs.getKeys(false)) caps.put(k, cs.getInt(k));
        this.caps = Map.copyOf(caps);
        ConfigurationSection r = c.getConfigurationSection("redstone");
        this.meter = new RedstoneMeter<>(new RedstoneMeter.Limits(
                r.getInt("score-per-second"), r.getInt("burst"), r.getInt("sustain-seconds"),
                r.getInt("pause-seconds"), r.getInt("max-pause-seconds"), r.getInt("forgive-seconds")));
    }

    /** Registers the guard if enabled. Unknown banned-item names are reported (typos would silently allow). */
    static void start(SmpPolish plugin) {
        ConfigurationSection c = plugin.publicConfig().getConfigurationSection("test-guard");
        if (c == null || !c.getBoolean("enabled", true)) {
            plugin.getLogger().info("test guard: off");
            return;
        }
        TestGuard g = new TestGuard(plugin, c);
        for (String p : c.getStringList("banned-items")) {
            if (p.contains("*")) continue;
            if (Material.matchMaterial(p) == null) plugin.getLogger().warning("test guard: unknown banned item '" + p + "'");
        }
        Bukkit.getPluginManager().registerEvents(g, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, g::secondTick, 20, 20);
        plugin.getLogger().info("test guard: on for worlds " + g.worlds + " (" + g.caps.size() + " entity caps)");
    }

    private boolean guarded(World w) { return w != null && worlds.contains(w.getName()); }

    private boolean banned(ItemStack i) { return i != null && !i.getType().isAir() && banned.banned(i.getType().getKey().getKey()); }

    private void notice(Player p, String msg) {
        long now = System.currentTimeMillis();
        Long last = lastNotice.get(p.getUniqueId());
        if (last != null && now - last < 2000) return;
        lastNotice.put(p.getUniqueId(), now);
        p.sendActionBar(Component.text("Test plot: " + msg, Brand.EMBER));
    }

    private static String pretty(Material m) { return m.getKey().getKey().replace('_', ' '); }

    // ---- items --------------------------------------------------------------------------------------------------

    /** Clean copy with only the {@link #KEEP} data, clamped. Returns AIR for banned items. */
    ItemStack sanitize(ItemStack in) {
        if (in == null || in.getType().isAir()) return in;
        if (banned(in)) return ItemStack.empty();
        ItemStack out = ItemStack.of(in.getType(), Math.max(1, Math.min(in.getAmount(), in.getType().getMaxStackSize())));
        out.copyDataFrom(in, KEEP::contains);
        clampEnchants(out, DataComponentTypes.ENCHANTMENTS);
        clampEnchants(out, DataComponentTypes.STORED_ENCHANTMENTS);
        PotionContents pc = out.getData(DataComponentTypes.POTION_CONTENTS);
        if (pc != null && !pc.customEffects().isEmpty()) {
            var b = PotionContents.potionContents().potion(pc.potion());
            if (pc.customColor() != null) b.customColor(pc.customColor());
            out.setData(DataComponentTypes.POTION_CONTENTS, b.build());
        }
        Fireworks fw = out.getData(DataComponentTypes.FIREWORKS);
        if (fw != null && (fw.effects().size() > MAX_FIREWORK_EFFECTS || fw.flightDuration() > MAX_FLIGHT)) {
            out.setData(DataComponentTypes.FIREWORKS, Fireworks.fireworks(
                    fw.effects().subList(0, Math.min(fw.effects().size(), MAX_FIREWORK_EFFECTS)),
                    Math.max(0, Math.min(fw.flightDuration(), MAX_FLIGHT))));
        }
        Component name = out.getData(DataComponentTypes.CUSTOM_NAME);
        if (name != null) {
            // size the tree before serializing it (nested translations can blow up), then keep plain text only:
            // no hover/click events, no translate/selector/score parts
            String plain = nodes(name, 0, new int[]{0}) ? PlainTextComponentSerializer.plainText().serialize(name) : null;
            if (plain == null || plain.length() > MAX_NAME) out.unsetData(DataComponentTypes.CUSTOM_NAME);
            else out.setData(DataComponentTypes.CUSTOM_NAME, Component.text(plain));
        }
        return out;
    }

    /** false when the component has more than 32 parts or nests deeper than 4 (anvil names are one plain part). */
    private static boolean nodes(Component c, int depth, int[] count) {
        if (depth > 4 || ++count[0] > 32) return false;
        if (c instanceof net.kyori.adventure.text.TranslatableComponent t)
            for (var a : t.arguments()) if (!nodes(a.asComponent(), depth + 1, count)) return false;
        for (Component child : c.children()) if (!nodes(child, depth + 1, count)) return false;
        return true;
    }

    private static void clampEnchants(ItemStack item, DataComponentType.Valued<ItemEnchantments> type) {
        ItemEnchantments e = item.getData(type);
        if (e == null) return;
        boolean changed = false;
        Map<Enchantment, Integer> ok = new HashMap<>();
        for (var en : e.enchantments().entrySet()) {
            int lvl = Math.max(1, Math.min(en.getValue(), en.getKey().getMaxLevel()));
            changed |= lvl != en.getValue();
            ok.put(en.getKey(), lvl);
        }
        if (changed) item.setData(type, ItemEnchantments.itemEnchantments(ok));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    void onCreative(InventoryCreativeEvent e) {
        if (!(e.getWhoClicked() instanceof Player p) || !guarded(p.getWorld())) return;
        ItemStack in = e.getCursor();
        if (in == null || in.getType().isAir()) return;
        if (banned(in)) {
            e.setCursor(ItemStack.empty());
            notice(p, pretty(in.getType()) + " is turned off here");
            return;
        }
        ItemStack clean = sanitize(in);
        if (!clean.equals(in)) {
            e.setCursor(clean);
            long now = System.currentTimeMillis();
            Long last = lastStripLog.get(p.getUniqueId());
            if (last == null || now - last > 60_000) {
                lastStripLog.put(p.getUniqueId(), now);
                log.info("test guard: stripped extra item data from " + p.getName() + "'s " + in.getType().getKey());
            }
        }
    }

    /** Join / world change: clear anything banned that is already in the inventory (e.g. from before the guard). */
    private void sweep(Player p) {
        if (!guarded(p.getWorld())) return;
        PlayerInventory inv = p.getInventory();
        ItemStack[] items = inv.getContents();
        boolean any = false;
        for (int i = 0; i < items.length; i++) {
            if (items[i] == null || items[i].getType().isAir()) continue;
            ItemStack clean = sanitize(items[i]);
            if (!clean.equals(items[i])) { items[i] = clean; any = true; }
        }
        if (any) inv.setContents(items);
    }

    @EventHandler void onJoin(PlayerJoinEvent e) { sweep(e.getPlayer()); }
    @EventHandler void onWorld(PlayerChangedWorldEvent e) { sweep(e.getPlayer()); }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onPick(PlayerPickItemEvent e) {
        if (guarded(e.getPlayer().getWorld()) && banned(e.getItem())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    void onUse(PlayerInteractEvent e) {
        if (!guarded(e.getPlayer().getWorld()) || !banned(e.getItem())) return;
        e.setUseItemInHand(Event.Result.DENY);
        e.setUseInteractedBlock(Event.Result.DENY);
        notice(e.getPlayer(), pretty(e.getItem().getType()) + " is turned off here");
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        if (!guarded(e.getBlock().getWorld())) return;
        if (banned.banned(e.getBlockPlaced().getType().getKey().getKey())) {
            e.setCancelled(true);
            notice(e.getPlayer(), pretty(e.getBlockPlaced().getType()) + " is turned off here");
        }
    }

    // ---- entities -----------------------------------------------------------------------------------------------

    /** Cap group for an entity type, or null when uncapped. */
    static String group(Entity e) {
        String t = e.getType().getKey().getKey();
        if (e instanceof Projectile) return "projectile";
        if (t.equals("armor_stand")) return "armor_stand";
        if (t.contains("minecart")) return "minecart";
        if (t.endsWith("boat") || t.endsWith("raft")) return "boat";
        if (t.endsWith("item_frame")) return "item_frame";
        if (t.equals("painting")) return "painting";
        if (t.equals("falling_block")) return "falling_block";
        if (t.equals("item")) return "item";
        if (t.equals("experience_orb")) return "experience_orb";
        if (t.equals("tnt")) return "tnt";
        if (t.equals("end_crystal")) return "end_crystal";
        if (t.endsWith("_display") || t.equals("interaction")) return "display";
        return null;
    }

    private boolean overCap(Entity spawning, Location at) {
        String g = group(spawning);
        Integer cap = g == null ? null : caps.get(g);
        if (cap == null) return false;
        if (cap <= 0) return true;
        int n = 0;
        Chunk c = at.getChunk();
        for (Entity other : c.getEntities()) {
            if (other != spawning && g.equals(group(other)) && ++n >= cap) return true;
        }
        return false;
    }

    private static boolean isMob(Entity e) {
        return e instanceof LivingEntity && !(e instanceof Player) && !(e instanceof ArmorStand);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onSpawn(EntitySpawnEvent e) {
        Entity ent = e.getEntity();
        if (!guarded(ent.getWorld())) return;
        if (isMob(ent)) { e.setCancelled(true); return; }
        if (overCap(ent, e.getLocation())) {
            e.setCancelled(true);
            Player near = nearest(e.getLocation(), 16);
            if (near != null) notice(near, "this chunk is full of " + group(ent).replace('_', ' ') + "s");
        }
    }

    /** Minecarts and boats don't go through EntitySpawnEvent (checked on Paper 26.3), only this. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onVehicle(VehicleCreateEvent e) {
        Entity v = e.getVehicle();
        if (!guarded(v.getWorld())) return;
        if (isMob(v) || overCap(v, v.getLocation())) {
            e.setCancelled(true);
            Player near = nearest(v.getLocation(), 16);
            String g = group(v);
            if (near != null) notice(near, g == null ? "that is turned off here" : "this chunk is full of " + g.replace('_', ' ') + "s");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onEntityPlace(EntityPlaceEvent e) {
        if (!guarded(e.getEntity().getWorld())) return;
        if (isMob(e.getEntity()) || overCap(e.getEntity(), e.getEntity().getLocation())) {
            e.setCancelled(true);
            String g = group(e.getEntity());
            if (e.getPlayer() != null) notice(e.getPlayer(), g == null ? "that is turned off here" : "this chunk is full of " + g.replace('_', ' ') + "s");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onHang(HangingPlaceEvent e) {
        if (!guarded(e.getEntity().getWorld())) return;
        if (overCap(e.getEntity(), e.getEntity().getLocation())) {
            e.setCancelled(true);
            if (e.getPlayer() != null) notice(e.getPlayer(), "this chunk is full of " + group(e.getEntity()).replace('_', ' ') + "s");
        }
    }

    private static Player nearest(Location at, double radius) {
        Player best = null;
        double bestD = radius * radius;
        for (Player p : at.getWorld().getPlayers()) {
            double d = p.getLocation().distanceSquared(at);
            if (d <= bestD) { bestD = d; best = p; }
        }
        return best;
    }

    // ---- redstone -----------------------------------------------------------------------------------------------

    private static ChunkId id(org.bukkit.block.Block b) {
        return new ChunkId(b.getWorld().getUID(), Chunk.getChunkKey(b.getX() >> 4, b.getZ() >> 4));
    }

    private static long nowSec() { return System.currentTimeMillis() / 1000; }

    /** True = the chunk is paused and the event must be blocked. Otherwise the points are counted. */
    private boolean meter(org.bukkit.block.Block b, int points) {
        if (!guarded(b.getWorld())) return false;
        ChunkId c = id(b);
        if (meter.paused(c, nowSec())) return true;
        meter.add(c, points);
        return false;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onRedstone(BlockRedstoneEvent e) {
        if (meter(e.getBlock(), 1)) e.setNewCurrent(e.getOldCurrent());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onPistonOut(BlockPistonExtendEvent e) {
        if (meter(e.getBlock(), 4 + e.getBlocks().size())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onPistonIn(BlockPistonRetractEvent e) {
        if (meter(e.getBlock(), 4 + e.getBlocks().size())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onDispense(BlockDispenseEvent e) {
        if (!guarded(e.getBlock().getWorld())) return;
        if (banned(e.getItem()) || meter(e.getBlock(), 3)) e.setCancelled(true);
    }

    private void secondTick() {
        for (var t : meter.second(nowSec())) {
            World w = Bukkit.getWorld(t.chunk().world());
            if (w == null) continue;
            int cx = (int) t.chunk().key(), cz = (int) (t.chunk().key() >> 32); // Chunk.getChunkKey layout
            Location centre = new Location(w, (cx << 4) + 8, 64, (cz << 4) + 8);
            log.info("test guard: redstone paused " + t.seconds() + "s in " + w.getName() + " chunk " + cx + "," + cz
                    + " (" + t.score() + " points/s)");
            Component msg = Brand.tag().append(Component.text(" Redstone around " + centre.getBlockX() + ", " + centre.getBlockZ()
                    + " ran too fast and was stopped (frozen for " + t.seconds() + "s, longer if it happens again).", Brand.EMBER));
            for (Player p : w.getPlayers()) {
                Location l = p.getLocation();
                double dx = l.getX() - centre.getX(), dz = l.getZ() - centre.getZ();
                if (dx * dx + dz * dz <= 64 * 64) p.sendMessage(msg);
            }
        }
    }

    List<String> worlds() { return List.copyOf(worlds); }
}
