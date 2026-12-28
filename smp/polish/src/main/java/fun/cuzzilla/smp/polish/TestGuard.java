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

import fun.cuzzilla.smp.polish.core.RecentlyHeld;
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
 *   <li>no mobs (spawn eggs, spawners, golems/withers...); since 12-23 (owner) animals are let in when
 *       {@code test-guard.animals} is on: passive and tameable mobs from their spawn eggs, breeding, thrown eggs, buckets
 *       and natural spawning, under the per-chunk "animal" cap. Monsters never.</li>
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
    private final ItemRules banned;
    private final Map<String, Integer> caps;
    private final RedstoneMeter<ChunkId> meter;
    private final Map<UUID, Long> lastNotice = new HashMap<>();
    private final Map<UUID, Long> lastStripLog = new HashMap<>();

    private TestGuard(SmpPolish plugin, ConfigurationSection c) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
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
        plugin.testHooks().state("test-guard", a -> {     // "<world>": guard it too (the e2e's world); reset test-guard ends it
            if (a != null && !a.isBlank()) g.testWorlds.add(a.strip());
            return Map.of("worlds", List.copyOf(g.testWorlds));
        });
        plugin.testHooks().reset("test-guard", () -> { g.testWorlds.clear(); g.recentlyHeld.clear(); });
        Bukkit.getScheduler().runTaskTimer(plugin, g::secondTick, 20, 20);
        plugin.getLogger().info("test guard: on for worlds " + c.getStringList("worlds") + " (" + g.caps.size() + " entity caps)");
    }

    /** Test hooks only (SMP_POLISH_TEST=1): worlds guarded on top of the config, so the e2e can try the guard in its world. */
    private final Set<String> testWorlds = new HashSet<>();

    /** The test plot (Settings.testPlot: config test-guard.worlds, re-read on reload) or a test hook's world. */
    boolean guarded(World w) { return w != null && (plugin.settings().testPlot(w) || onPlots(w) || testWorlds.contains(w.getName())); }

    /** The plot server's world (docs/PLOTWORLD-PLAN.md § 3): the same items, caps and redstone budget, and no animals. */
    private boolean onPlots(World w) { return plugin.plots() != null && plugin.plots().here(w); }

    private boolean banned(ItemStack i) { return i != null && !i.getType().isAir() && banned(i.getType()); }

    /** Banned on the plot; with animals on, the items that only make animals (a cow egg, a fish bucket) are fine. */
    private boolean banned(Material m) {
        String key = m.getKey().getKey();
        if (!banned.banned(key)) return false;
        return !(animals() && animalItem(key));
    }

    private boolean animals() { return plugin.settings().on("test-guard.animals") && !plugin.settings().on("plots.server"); }

    /** An item that only makes an animal: a spawn egg of a passive mob, an egg, a fish/axolotl/tadpole bucket... */
    static boolean animalItem(String key) {
        if (fun.cuzzilla.smp.polish.core.TestPlotRules.ANIMAL_ITEMS.contains(key)) return true;
        if (!key.endsWith("_spawn_egg")) return false;
        org.bukkit.entity.EntityType t = org.bukkit.Registry.ENTITY_TYPE.get(org.bukkit.NamespacedKey.minecraft(key.substring(0, key.length() - "_spawn_egg".length())));
        return t != null && passive(t.getEntityClass());
    }

    /** Passive and tameable mobs: animals, fish/squid/dolphins, bats. Never a monster (a hoglin is an animal AND an enemy). */
    static boolean passive(Class<? extends Entity> c) {
        return c != null && (org.bukkit.entity.Animals.class.isAssignableFrom(c) || org.bukkit.entity.WaterMob.class.isAssignableFrom(c)
                || org.bukkit.entity.Ambient.class.isAssignableFrom(c)) && !org.bukkit.entity.Enemy.class.isAssignableFrom(c);
    }

    private void notice(Player p, String msg) {
        long now = System.currentTimeMillis();
        Long last = lastNotice.get(p.getUniqueId());
        if (last != null && now - last < 2000) return;
        lastNotice.put(p.getUniqueId(), now);
        p.sendActionBar(Component.text((onPlots(p.getWorld()) ? "" : "Test plot: ") + msg, Brand.EMBER));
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
        // the server's inventory before this change: an item moved from slot to slot is gone from its old slot by the next
        // event, so each event remembers what was there (before the air early-return: picking up sends the empty slot first)
        RecentlyHeld<ItemStack> held = recentlyHeld.computeIfAbsent(p.getUniqueId(), u -> new RecentlyHeld<>(HELD_MS));
        long now = plugin.clock().millis();
        held.remember(now, special(p));
        if (in == null || in.getType().isAir()) return;
        if (carCopy(e, p, in)) return;
        if (banned(in)) {
            e.setCursor(ItemStack.empty());
            notice(p, pretty(in.getType()) + " is turned off here");
            return;
        }
        ItemStack clean = sanitize(in);
        // our own items (armored elytra, guns, bench, mailbox...) carry data the creative menu never hands out: one the
        // server really had in this inventory a moment ago is theirs and keeps it; a made-up one is still cleaned
        if (!clean.equals(in) && in.getAmount() <= in.getMaxStackSize() && held.held(now, in, ItemStack::isSimilar)) return;
        if (!clean.equals(in)) {
            e.setCursor(clean);
            long wall = System.currentTimeMillis();
            Long last = lastStripLog.get(p.getUniqueId());
            if (last == null || wall - last > 60_000) {
                lastStripLog.put(p.getUniqueId(), wall);
                log.info("test guard: stripped extra item data from " + p.getName() + "'s " + in.getType().getKey());
            }
        }
    }

    /**
     * Owner 12-24: the creative inventory cloned car items (a middle-click copy, a copy dropped or put in a slot), and
     * every older copy turned to wreckage when placed. A car item is one of a kind: one arriving in a creative event
     * while this player still has the same car (id and generation) elsewhere is a copy. Dropped out of the window: refused
     * at once. Put in a slot: checked on the next tick, because a hotbar swap in the creative menu sends the two slots one
     * after the other (the first event sees the car twice for a moment); if the car is then in two places, the one this
     * event made goes. Moving the one real item (pick up = its old slot emptied first) is never touched.
     */
    private boolean carCopy(InventoryCreativeEvent e, Player p, ItemStack in) {
        SurvivalCars cars = plugin.cars();
        int[] c = cars == null ? null : cars.parts().carOf(in);
        if (c == null) return false;
        int slot = e.getSlot();
        if (slot < 0 || e.getSlotType() == org.bukkit.event.inventory.InventoryType.SlotType.OUTSIDE) {
            if (count(p, c, -1) > 0) {
                e.setCancelled(true);
                e.setCursor(ItemStack.empty());
                plugin.messenger().send(p, "car-copy-refused", Messenger.Channel.ACTIONBAR);
                log.info("test guard: refused a creative copy of car " + c[0] + " gen " + c[1] + " dropped by " + p.getName());
                return true;
            }
            return false;
        }
        int raw = e.getRawSlot();
        org.bukkit.Bukkit.getScheduler().runTask(plugin, () -> {
            if (!p.isOnline() || count(p, c, -1) < 2) return;
            org.bukkit.inventory.InventoryView view = p.getOpenInventory();
            ItemStack now = raw >= 0 && raw < view.countSlots() ? view.getItem(raw) : null;
            int[] there = now == null ? null : cars.parts().carOf(now);
            if (there == null || there[0] != c[0] || there[1] != c[1]) return;
            view.setItem(raw, ItemStack.empty());
            plugin.messenger().send(p, "car-copy-refused", Messenger.Channel.ACTIONBAR);
            log.info("test guard: removed a creative copy of car " + c[0] + " gen " + c[1] + " (" + p.getName() + ", slot " + raw + ")");
            plugin.testHooks().log("SMPCAR", java.util.Map.of("event", "creative-copy", "player", p.getName(), "car", c[0], "gen", c[1]));
        });
        return false;
    }

    /** How many items of car c (id, gen) the player has: inventory, armour, off hand, cursor. */
    private int count(Player p, int[] c, int skip) {
        int n = 0;
        SurvivalCars cars = plugin.cars();
        ItemStack[] all = p.getInventory().getContents();
        for (int i = 0; i < all.length; i++) {
            int[] x = i == skip ? null : cars.parts().carOf(all[i]);
            if (x != null && x[0] == c[0] && x[1] == c[1]) n += all[i].getAmount();
        }
        int[] cur = cars.parts().carOf(p.getItemOnCursor());
        if (cur != null && cur[0] == c[0] && cur[1] == c[1]) n++;
        return n;
    }

    private static final long HELD_MS = 10_000;
    private final Map<UUID, RecentlyHeld<ItemStack>> recentlyHeld = new HashMap<>();

    /** Items in their inventory (armour, off hand, cursor too) that carry more than the creative menu's data. */
    private List<ItemStack> special(Player p) {
        List<ItemStack> out = new java.util.ArrayList<>();
        java.util.List<ItemStack> all = new java.util.ArrayList<>(java.util.Arrays.asList(p.getInventory().getContents()));
        all.add(p.getItemOnCursor());
        for (ItemStack i : all)
            if (i != null && !i.getType().isAir() && !banned(i) && !sanitize(i).equals(i)) out.add(i.clone());
        return out;
    }

    /**
     * Join / world change: clear anything banned that is already in the inventory (e.g. from before the guard).
     * <p>
     * Only banned items go, and an over-full stack is cut to the item's own maximum; every other item stays exactly as
     * it is. This inventory is the server's own data (playerdata, or the world the player just left), not something a
     * client sent: on the plot every creative-menu item already went through {@link #onCreative}, and off the plot a
     * non-op has no creative mode (TestPlotModes takes it away), so there is nothing made-up to clean. Rebuilding these
     * items with {@link #sanitize} (what this did until 12-23) wiped all our own items' data on every relog: an armored
     * elytra came back as a plain chestplate, guns lost their attachments and look, the hang glider, radios, benches,
     * mailboxes, lucky blocks, elevators and loaders their markers, shulker boxes and bundles their contents.
     * Banned items inside containers are left alone: using, placing, picking or dispensing a banned item is refused anyway.
     */
    private void sweep(Player p) {
        if (!guarded(p.getWorld())) return;
        PlayerInventory inv = p.getInventory();
        ItemStack[] items = inv.getContents();
        boolean any = false;
        for (int i = 0; i < items.length; i++) {
            ItemStack it = items[i];
            if (it == null || it.getType().isAir()) continue;
            if (banned(it)) { items[i] = ItemStack.empty(); any = true; }
            else if (it.getAmount() > it.getMaxStackSize()) {          // the item's own max (our MAX_STACK_SIZE included)
                items[i] = it.clone();
                items[i].setAmount(Math.max(1, it.getMaxStackSize()));
                any = true;
            }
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
        if (banned(e.getBlockPlaced().getType())) {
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
        if (e instanceof LivingEntity && passive(e.getClass())) return "animal";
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
            if (other != spawning && g.equals(group(other)) && (n += plugin.animals(other)) >= cap) return true;
        }
        return false;
    }

    private static boolean isMob(Entity e) {
        return e instanceof LivingEntity && !(e instanceof Player) && !(e instanceof ArmorStand);
    }

    /** A mob the plot keeps out: every mob, except passive ones while animals are on. */
    private boolean blockedMob(Entity e) {
        return isMob(e) && !(animals() && passive(e.getClass()));
    }

    /** The one kind of entity our own code is spawning right now (null: none). Main thread only. */
    private static Class<? extends Entity> trustedType;

    /**
     * One of the plugin's OWN spawns (a lucky block trap's zombies, creeper or TNT, its sheep): let through on the test
     * plot (no-mobs rule and entity caps), so every outcome can be tried there. Scoped to that single call and that one
     * kind: anything it drags along (a chicken jockey's chicken), every player's spawn, eggs, spawners, breeding and
     * dispensers stay under the guard. The callers make what they let in leave again (LuckyBlocks: mob-seconds).
     */
    static <T extends Entity> T trusted(Class<T> type, java.util.function.Supplier<T> spawn) {
        Class<? extends Entity> before = trustedType;
        trustedType = type;
        try { return spawn.get(); } finally { trustedType = before; }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onSpawn(EntitySpawnEvent e) {
        Entity ent = e.getEntity();
        if (!guarded(ent.getWorld())) return;
        if (trustedType != null && trustedType.isInstance(ent) && Bukkit.isPrimaryThread()) return;
        if (blockedMob(ent)) { e.setCancelled(true); return; }
        if (overCap(ent, e.getLocation())) {
            e.setCancelled(true);
            // natural spawning hitting the cap is no news; a player's egg / breeding / bucket is
            if (e instanceof org.bukkit.event.entity.CreatureSpawnEvent cs && (cs.getSpawnReason() == org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.NATURAL
                    || cs.getSpawnReason() == org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.CHUNK_GEN)) return;
            Player near = nearest(e.getLocation(), 16);
            if (near != null) notice(near, "this chunk is full of " + group(ent).replace('_', ' ') + "s");
        }
    }

    /** Minecarts and boats don't go through EntitySpawnEvent (checked on Paper 26.3), only this. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onVehicle(VehicleCreateEvent e) {
        Entity v = e.getVehicle();
        if (!guarded(v.getWorld())) return;
        if (blockedMob(v) || overCap(v, v.getLocation())) {
            e.setCancelled(true);
            Player near = nearest(v.getLocation(), 16);
            String g = group(v);
            if (near != null) notice(near, g == null ? "that is turned off here" : "this chunk is full of " + g.replace('_', ' ') + "s");
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    void onEntityPlace(EntityPlaceEvent e) {
        if (!guarded(e.getEntity().getWorld())) return;
        if (blockedMob(e.getEntity()) || overCap(e.getEntity(), e.getEntity().getLocation())) {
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
}
