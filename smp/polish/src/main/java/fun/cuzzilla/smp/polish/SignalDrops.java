package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.DropPod;
import fun.cuzzilla.smp.polish.core.DropSchedule;
import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.loot.LootContext;
import org.bukkit.loot.LootTables;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Signal Drops (owner 2026-12-10): about 3 times a week, on an evening while 2+ players are on, a supply pod lands
 * 500-1500 blocks from spawn. "SIGNAL DETECTED" in game (title + chat) and in Discord (@here), a pin on the web map,
 * a glowing light column, a countdown label. It unlocks after 10 minutes; the first player to take an item claims it
 * (announced, counted on /stats). It goes quiet 30 minutes after unlocking, or once emptied after a claim.
 * <p>
 * The pod is a vanilla barrel (protected like graves: no breaking, blowing up, pushing, hoppers: the block under it is guarded too) wearing the client
 * pack's signal pod model on an item display. One drop at a time; saved in drops.yml so a restart resumes it.
 */
final class SignalDrops implements Listener {
    static final NamespacedKey MODEL = new NamespacedKey("smp", "signal_pod");
    private final SmpPolish plugin;
    private final File file;
    private final NamespacedKey tag;
    private final Random rnd = new Random();
    private final Map<UUID, Long> claims = new HashMap<>();
    private final Set<UUID> barShown = new HashSet<>();
    private final BossBar bar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.GREEN, BossBar.Overlay.NOTCHED_10);
    private DropPod pod;
    private Instant slot;
    private long retryAt;
    private boolean broken, searching;

    SignalDrops(SmpPolish plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "drops.yml");
        this.tag = new NamespacedKey(plugin, "signal-pod");
        load();
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40, 20);
        plugin.testHooks().state("drops", a -> state());
        // `state drop-now [x z]`: land one now (at x z, or a random spot like the real thing)
        plugin.testHooks().state("drop-now", a -> {
            String[] v = a == null ? new String[0] : a.trim().split("\\s+");
            World w = seasonWorld();
            if (w == null) return Map.of("error", "no season world");
            if (v.length >= 2 && !v[0].isEmpty()) {
                int x = Integer.parseInt(v[0]), z = Integer.parseInt(v[1]);
                Block top = w.getHighestBlockAt(x, z);
                land(w, top.getRelative(BlockFace.UP));
            } else {
                search(w, 0);
            }
            return state();
        });
        // `state drop-dry x z`: would a pod land on the top block there (natural, dry ground)?
        plugin.testHooks().state("drop-dry", a -> {
            String[] v = a.trim().split("\\s+");
            World w = seasonWorld();
            if (w == null) return Map.of("error", "no season world");
            Block top = w.getHighestBlockAt(Integer.parseInt(v[0]), Integer.parseInt(v[1]));
            return Map.of("dry", dry(w, top), "top", top.getType().getKey().getKey());
        });
        plugin.testHooks().reset("drops", () -> {
            if (pod != null) remove(false);
            claims.clear();
            slot = null;
            save();
        });
    }

    private ConfigurationSection cfg() {
        return plugin.settings().merged().getConfigurationSection("signal-drops");
    }

    private boolean on() {
        return plugin.settings().on("signal-drops.enabled") && !plugin.settings().qolWorlds().isEmpty();
    }

    private DropSchedule schedule() {
        LocalTime[] w = DropSchedule.window(cfg().getString("window", "18:00-23:00"));
        return new DropSchedule(plugin.settings().zone(), w[0], w[1], cfg().getInt("per-week", 3),
                Duration.ofHours(cfg().getLong("min-gap-hours", 36)));
    }

    private boolean museumMode() {
        return plugin.museum() != null && plugin.museum().active();
    }

    /** The overworld of the season (first qol world that is a normal world). */
    private World seasonWorld() {
        for (World w : Bukkit.getWorlds())
            if (w.getEnvironment() == World.Environment.NORMAL && plugin.settings().qol(w)) return w;
        return null;
    }

    long claims(UUID id) {
        return claims.getOrDefault(id, 0L);
    }

    // ------------------------------------------------------------------ the clock
    private void tick() {
        if (!on()) return;
        if (museumMode()) {                     // the season is over: no drops (the museum is read-only), a live pod goes quietly
            if (pod != null) remove(false);
            return;
        }
        long now = plugin.clock().millis();
        if (pod != null) {
            podTick(now);
            return;
        }
        if (searching) return;
        Instant t = Instant.ofEpochMilli(now);
        if (slot == null) {
            slot = schedule().next(t, rnd);
            save();
            return;
        }
        if (now < retryAt) return;
        World w = seasonWorld();
        int online = w == null ? 0 : (int) Bukkit.getOnlinePlayers().stream().filter(p -> plugin.settings().qol(p.getWorld())).count();
        switch (schedule().step(t, slot, online, cfg().getInt("min-players", 2))) {
            case WAIT -> { }
            case LAND -> { if (w != null) search(w, 0); }
            case RETRY_LATER -> retryAt = now + 600_000L;
        }
    }

    // ------------------------------------------------------------------ finding a spot
    /** Random spot 500-1500 around spawn, inside the border, on dry solid land. Chunks load async (pregenerated). */
    private void search(World w, int attempt) {
        search(w, w.getSpawnLocation(), cfg().getInt("radius-min", 500), cfg().getInt("radius-max", 1500), attempt);
    }

    private void search(World w, Location around, int min, int max, int attempt) {
        if (attempt >= 12) {
            searching = false;
            plugin.getLogger().warning("signal drops: no dry spot found in 12 tries; next slot");
            slot = schedule().next(Instant.ofEpochMilli(plugin.clock().millis()), rnd);
            save();
            return;
        }
        searching = true;
        Location spawn = around;
        double a = rnd.nextDouble() * Math.PI * 2;
        double r = min + rnd.nextDouble() * Math.max(0, max - min);
        int x = (int) Math.floor(spawn.getX() + Math.cos(a) * r), z = (int) Math.floor(spawn.getZ() + Math.sin(a) * r);
        if (!w.isChunkGenerated(x >> 4, z >> 4)) {      // never generate terrain for a drop (weak CPU): a failed try
            search(w, around, min, max, attempt + 1);
            return;
        }
        w.getChunkAtAsync(x >> 4, z >> 4, false).whenComplete((c, err) -> {
            if (err != null || c == null) {               // a failed load must not leave the search stuck "searching"
                search(w, around, min, max, attempt + 1);
                return;
            }
            Block top = w.getHighestBlockAt(x, z);
            if (dry(w, top)) {
                searching = false;
                if (pod == null) land(w, top.getRelative(BlockFace.UP));
            } else {
                search(w, around, min, max, attempt + 1);
            }
        });
    }

    private boolean dry(World w, Block top) {
        if (!w.getWorldBorder().isInside(top.getLocation())) return false;
        if (plugin.bases() != null && plugin.bases().at(top) != null) return false;      // only its owner could dig to it there
        Material m = top.getType();
        if (!m.isSolid() || top.isLiquid() || m.name().endsWith("LEAVES") || Warps.HAZARDS.contains(m)) return false;
        if (!natural(m)) return false;              // never on a build: a hopper, a chest, a loader, an elevator, a roof
        String biome = top.getBiome().getKey().getKey();
        if (biome.contains("ocean") || biome.contains("river")) return false;
        Block at = top.getRelative(BlockFace.UP);
        return at.getType().isAir() && at.getRelative(BlockFace.UP).getType().isAir();
    }

    /** Natural ground only (review EVENTS-12, MODS-3): a pod on a player's hopper was drained while sealed, and one on a
     *  chunk loader or elevator made their break handlers misfire. */
    static boolean natural(Material m) {
        return org.bukkit.Tag.DIRT.isTagged(m) || org.bukkit.Tag.SAND.isTagged(m) || org.bukkit.Tag.BASE_STONE_OVERWORLD.isTagged(m)
                || org.bukkit.Tag.TERRACOTTA.isTagged(m) || m == Material.GRASS_BLOCK || m == Material.GRAVEL
                || m == Material.SNOW_BLOCK || m == Material.SANDSTONE || m == Material.RED_SANDSTONE || m == Material.CLAY
                || m == Material.PACKED_ICE || m == Material.CALCITE;
    }

    // ------------------------------------------------------------------ landing
    private void land(World w, Block at) {
        long now = plugin.clock().millis();
        pinned = false;
        pod = DropPod.landing(w.getName(), at.getX(), at.getY(), at.getZ(), now,
                cfg().getLong("unlock-minutes", 10) * 60_000L, cfg().getLong("despawn-minutes", 30) * 60_000L);
        at.setType(Material.BARREL);
        if (at.getBlockData() instanceof Directional d) {
            d.setFacing(BlockFace.UP);
            at.setBlockData(d);
        }
        if (at.getState() instanceof Barrel b) {
            b.customName(Component.text("Signal Pod", Brand.GLOW));
            b.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
            b.update();
            fill(b.getInventory(), at.getLocation());
        }
        dress(w);
        slot = null;
        save();
        String x = Integer.toString(pod.x), z = Integer.toString(pod.z), mins = Long.toString(cfg().getLong("unlock-minutes", 10));
        Component title = plugin.messenger().render("drop-title", Messenger.Channel.ACTIONBAR);
        Component sub = plugin.messenger().render("drop-subtitle", Messenger.Channel.ACTIONBAR,
                Placeholder.unparsed("x", x), Placeholder.unparsed("z", z));
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!hears(p, w.getName())) continue;
            if (title != null) p.showTitle(Title.title(title, sub == null ? Component.empty() : sub,
                    Title.Times.times(Duration.ofMillis(300), Duration.ofSeconds(4), Duration.ofSeconds(1))));
            plugin.messenger().send(p, "drop-detected", Messenger.Channel.CHAT, Placeholder.unparsed("x", x),
                    Placeholder.unparsed("z", z), Placeholder.unparsed("n", mins));
        }
        if (!testPod(pod.world)) plugin.relay().drop("detected", pod.x, pod.z, (int) cfg().getLong("unlock-minutes", 10), null);
        plugin.testHooks().log("SMPDROP", Map.of("event", "landed", "x", pod.x, "y", pod.y, "z", pod.z));
    }

    private void fill(Inventory inv, Location at) {
        List<ItemStack> loot = new ArrayList<>();
        for (String t : cfg().getStringList("loot-tables")) {
            try {
                LootTables lt = LootTables.valueOf(t.toUpperCase(java.util.Locale.ROOT));
                loot.addAll(lt.getLootTable().populateLoot(rnd, new LootContext.Builder(at).build()));
            } catch (RuntimeException e) {
                plugin.getLogger().warning("signal drops: loot table " + t + ": " + e.getMessage());
            }
        }
        for (String spec : cfg().getStringList("guaranteed")) {
            ItemStack s = guaranteed(spec);
            if (s != null) loot.add(s);
        }
        loot.removeIf(s -> s == null || s.getType().isAir() || BANNED.contains(s.getType()));
        java.util.Collections.shuffle(loot, rnd);
        for (ItemStack s : loot) {
            int slotNo = rnd.nextInt(inv.getSize());
            for (int i = 0; i < inv.getSize() && inv.getItem(slotNo) != null; i++) slotNo = (slotNo + 1) % inv.getSize();
            if (inv.getItem(slotNo) == null) inv.setItem(slotNo, s);
        }
    }

    /** Never from a pod, whatever a loot table rolls: keeps drops "nice", not game-changing. */
    private static final Set<Material> BANNED = Set.of(Material.ELYTRA, Material.NETHERITE_BLOCK, Material.ENCHANTED_GOLDEN_APPLE,
            Material.NETHER_STAR, Material.BEACON, Material.TOTEM_OF_UNDYING);

    /** "diamond 3-6", "experience_bottle 8", "enchanted_book" (one random non-treasure enchantment). */
    private ItemStack guaranteed(String spec) {
        try {
            String[] p = spec.trim().split("\\s+");
            Material m = Material.matchMaterial(p[0]);
            if (m == null) return null;
            int n = 1;
            if (p.length > 1) {
                String[] r = p[1].split("-");
                int lo = Integer.parseInt(r[0]), hi = r.length > 1 ? Integer.parseInt(r[1]) : lo;
                n = lo + rnd.nextInt(Math.max(1, hi - lo + 1));
            }
            ItemStack s = new ItemStack(m, Math.max(1, Math.min(m.getMaxStackSize(), n)));
            if (m == Material.ENCHANTED_BOOK) {
                List<Enchantment> all = new ArrayList<>();
                Registry.ENCHANTMENT.forEach(e -> { if (!e.isTreasure() && !e.isCursed()) all.add(e); });
                if (!all.isEmpty()) {
                    Enchantment e = all.get(rnd.nextInt(all.size()));
                    s.editMeta(EnchantmentStorageMeta.class, meta -> meta.addStoredEnchant(e, 1 + rnd.nextInt(e.getMaxLevel()), false));
                }
            }
            return s;
        } catch (RuntimeException e) {
            plugin.getLogger().warning("signal drops: bad guaranteed item '" + spec + "'");
            return null;
        }
    }

    // ------------------------------------------------------------------ the look: model, label, light column, map pin
    private void dress(World w) {
        if (pod == null || !w.isChunkLoaded(pod.x >> 4, pod.z >> 4)) return;
        Location c = new Location(w, pod.x + 0.5, pod.y + 0.5, pod.z + 0.5);
        if (find(ItemDisplay.class, "look") == null) w.spawn(c, ItemDisplay.class, d -> {
            ItemStack model = new ItemStack(Material.BARREL);
            model.editMeta(m -> m.setItemModel(MODEL));
            d.setItemStack(model);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(1.004f, 1.004f, 1.004f), new AxisAngle4f()));
            d.setBrightness(new Display.Brightness(15, 15));
            mark(d, "look");
        });
        if (find(BlockDisplay.class, "beam") == null) w.spawn(new Location(w, pod.x + 0.5, pod.y + 1, pod.z + 0.5), BlockDisplay.class, d -> {
            d.setBlock(Material.LIME_STAINED_GLASS.createBlockData());
            d.setTransformation(new Transformation(new Vector3f(-0.15f, 0, -0.15f), new AxisAngle4f(), new Vector3f(0.3f, 160f, 0.3f), new AxisAngle4f()));
            d.setBrightness(new Display.Brightness(15, 15));
            d.setGlowing(true);
            d.setGlowColorOverride(org.bukkit.Color.fromRGB(0x8fd19e));
            d.setViewRange(6f);                                         // seen from ~380 blocks away
            mark(d, "beam");
        });
        if (find(TextDisplay.class, "label") == null) w.spawn(new Location(w, pod.x + 0.5, pod.y + 1.5, pod.z + 0.5), TextDisplay.class, d -> {
            d.setBillboard(Display.Billboard.CENTER);
            d.setViewRange(0.5f);
            mark(d, "label");
        });
        label(plugin.clock().millis());
        pin(w);
    }

    private boolean pinned;                         // shown for the current pod (squaremap keeps it until cleared)

    /** The web-map pin, once per pod: right after a restart too, wherever the players are (review EVENTS-11). */
    private void pin(World w) {
        if (pinned || pod == null || !Bukkit.getPluginManager().isPluginEnabled("squaremap")) return;
        try {
            DropMarkers.show(w, pod.x, pod.z, "▚ SIGNAL DETECTED " + pod.x + ", " + pod.z);
            pinned = true;
        } catch (RuntimeException | LinkageError e) {
            plugin.getLogger().log(Level.WARNING, "signal drops: map pin failed", e);
        }
    }

    private void mark(Display d, String role) {
        d.setPersistent(true);
        d.getPersistentDataContainer().set(tag, PersistentDataType.STRING, role + ":" + pod.key());
    }

    private <T extends Display> T find(Class<T> type, String role) {
        if (pod == null) return null;
        World w = Bukkit.getWorld(pod.world);
        if (w == null || !w.isChunkLoaded(pod.x >> 4, pod.z >> 4)) return null;
        String id = role + ":" + pod.key();
        for (T d : w.getNearbyEntitiesByType(type, new Location(w, pod.x + 0.5, pod.y + 1, pod.z + 0.5), 2.5))
            if (id.equals(d.getPersistentDataContainer().get(tag, PersistentDataType.STRING))) return d;
        return null;
    }

    private void label(long now) {
        TextDisplay t = find(TextDisplay.class, "label");
        if (t == null) return;
        Component c = pod.locked(now)
                ? plugin.messenger().render("drop-label-locked", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("t", DropPod.clock(pod.remainingMs(now))))
                : pod.claimedName != null
                ? plugin.messenger().render("drop-label-claimed", Messenger.Channel.ACTIONBAR, Placeholder.unparsed("player", pod.claimedName))
                : plugin.messenger().render("drop-label-open", Messenger.Channel.ACTIONBAR);
        if (c != null && !c.equals(t.text())) t.text(c);
    }

    // ------------------------------------------------------------------ while it's out there
    private void podTick(long now) {
        World w = Bukkit.getWorld(pod.world);
        if (w == null) return;
        pin(w);
        boolean loaded = w.isChunkLoaded(pod.x >> 4, pod.z >> 4);
        if (loaded) {
            dress(w);
            Block b = w.getBlockAt(pod.x, pod.y, pod.z);
            if (b.getType() != Material.BARREL) {                    // gone some other way (/setblock): tidy up
                remove(false);
                return;
            }
            boolean empty = b.getState() instanceof Barrel br && br.getInventory().isEmpty();
            if (pod.gone(now, empty)) {
                remove(true);
                return;
            }
        } else if (now >= pod.despawnAt) {
            remove(true);
            return;
        }
        // countdown bar for everyone near; a one-time hint the first time someone comes close
        int radius = cfg().getInt("bossbar-radius", 96);
        Location c = new Location(w, pod.x + 0.5, pod.y, pod.z + 0.5);
        bar.name(plugin.messenger().render(pod.locked(now) ? "drop-bar-locked" : "drop-bar-open", Messenger.Channel.ACTIONBAR,
                Placeholder.unparsed("t", DropPod.clock(pod.remainingMs(now)))));
        long unlockMs = Math.max(1, pod.unlockAt - pod.landedAt);
        bar.progress(pod.locked(now) ? Math.max(0f, Math.min(1f, pod.remainingMs(now) / (float) unlockMs)) : 1f);
        Set<UUID> near = new HashSet<>();
        for (Player p : w.getPlayers()) {
            if (p.getLocation().distanceSquared(c) <= (double) radius * radius) {
                near.add(p.getUniqueId());
                if (barShown.add(p.getUniqueId())) p.showBossBar(bar);
                plugin.hints().offer(p, "signal-drop", Placeholder.unparsed("n", Long.toString(cfg().getLong("unlock-minutes", 10))));
            }
        }
        for (UUID id : new HashSet<>(barShown)) {
            if (near.contains(id)) continue;
            barShown.remove(id);
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.hideBossBar(bar);
        }
        if (loaded) label(now);
    }

    /** End of a drop: block, displays, pin, bar gone; announce when it went quiet on its own. */
    private void remove(boolean announce) {
        DropPod p = pod;
        World w = Bukkit.getWorld(p.world);
        if (w != null) {
            // every display of this pod (all matches); an unloaded chunk's are swept when its entities load (onEntities)
            if (w.isChunkLoaded(p.x >> 4, p.z >> 4))
                for (Display d : w.getNearbyEntitiesByType(Display.class, new Location(w, p.x + 0.5, p.y + 1, p.z + 0.5), 3))
                    if (d.getPersistentDataContainer().has(tag, PersistentDataType.STRING)) d.remove();
            Block b = w.getBlockAt(p.x, p.y, p.z);
            if (b.getType() == Material.BARREL && b.getState() instanceof Barrel br
                    && br.getPersistentDataContainer().has(tag, PersistentDataType.BYTE)) {
                br.getInventory().clear();
                b.setType(Material.AIR);
            }
            if (Bukkit.getPluginManager().isPluginEnabled("squaremap")) {
                try { DropMarkers.clear(w); } catch (RuntimeException | LinkageError ignored) { }
            }
        }
        for (UUID id : barShown) {
            Player pl = Bukkit.getPlayer(id);
            if (pl != null) pl.hideBossBar(bar);
        }
        barShown.clear();
        pod = null;
        pinned = false;
        save();
        if (announce) {
            for (Player pl : Bukkit.getOnlinePlayers())
                if (hears(pl, p.world)) plugin.messenger().send(pl, "drop-gone", Messenger.Channel.CHAT);
            if (!testPod(p.world)) plugin.relay().drop("gone", p.x, p.z, 0, p.claimedName);
        }
        plugin.testHooks().log("SMPDROP", Map.of("event", "gone", "claimed", p.claimedName == null ? "" : p.claimedName));
    }

    /** Pod displays left in a chunk that was unloaded when its pod ended: gone as soon as the chunk's entities load. */
    @EventHandler
    void onEntities(org.bukkit.event.world.EntitiesLoadEvent e) {
        String live = pod == null ? null : pod.key();
        for (Entity en : e.getEntities()) {
            if (!(en instanceof Display d)) continue;
            String v = d.getPersistentDataContainer().get(tag, PersistentDataType.STRING);
            if (v == null) continue;
            if (live == null || !v.endsWith(":" + live)) {
                d.remove();
                plugin.testHooks().log("SMPDROP", Map.of("event", "swept", "role", v.substring(0, Math.max(0, v.indexOf(':')))));
            }
        }
    }

    // ------------------------------------------------------------------ the pod as a container
    /** The signal pod's barrel (QoL batch 4 ContainerAccess: never quick-stacked into or peeked). */
    boolean isPodBlock(Block b) { return isPod(b); }

    private boolean isPod(Block b) {
        return pod != null && b != null && b.getWorld().getName().equals(pod.world) && b.getX() == pod.x && b.getY() == pod.y && b.getZ() == pod.z;
    }

    private boolean isPod(Inventory inv) {
        return inv != null && inv.getLocation() != null && isPod(inv.getLocation().getBlock());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onOpen(InventoryOpenEvent e) {
        if (!isPod(e.getInventory())) return;
        long now = plugin.clock().millis();
        if (pod.locked(now)) {
            e.setCancelled(true);
            if (e.getPlayer() instanceof Player p) plugin.messenger().send(p, "drop-locked", Messenger.Channel.ACTIONBAR,
                    Placeholder.unparsed("t", DropPod.clock(pod.remainingMs(now))));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onTake(InventoryClickEvent e) {
        if (pod == null || !isPod(e.getView().getTopInventory()) || !(e.getWhoClicked() instanceof Player p)) return;
        boolean fromPod = e.getRawSlot() < e.getView().getTopInventory().getSize() && e.getCurrentItem() != null
                && !e.getCurrentItem().getType().isAir();
        if (fromPod && pod.claim(p.getUniqueId(), p.getName(), plugin.clock().millis())) claimed(p);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onDrag(InventoryDragEvent e) {
        // nothing goes INTO a pod (no stashing in a box that vanishes)
        if (pod != null && isPod(e.getView().getTopInventory())
                && e.getRawSlots().stream().anyMatch(s -> s < e.getView().getTopInventory().getSize())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPut(InventoryClickEvent e) {
        if (pod == null || !isPod(e.getView().getTopInventory())) return;
        int top = e.getView().getTopInventory().getSize();
        var click = e.getClick();
        boolean intoPod = (e.getRawSlot() < top && e.getCursor() != null && !e.getCursor().getType().isAir())
                || (e.getRawSlot() >= top && e.isShiftClick())
                || (e.getRawSlot() < top && click == org.bukkit.event.inventory.ClickType.NUMBER_KEY)
                // F swaps the off-hand item in; a double-click collects matching stacks out of the pod without a claim
                || (e.getRawSlot() < top && click == org.bukkit.event.inventory.ClickType.SWAP_OFFHAND)
                || click == org.bukkit.event.inventory.ClickType.DOUBLE_CLICK;
        if (intoPod) e.setCancelled(true);
    }

    private void claimed(Player p) {
        claims.merge(p.getUniqueId(), 1L, Long::sum);
        save();
        for (Player o : Bukkit.getOnlinePlayers())
            if (hears(o, pod.world)) plugin.messenger().send(o, "drop-claimed", Messenger.Channel.CHAT,
                    Placeholder.unparsed("player", p.getName()));
        if (!testPod(pod.world)) plugin.relay().drop("claimed", pod.x, pod.z, 0, p.getName());
        plugin.testHooks().log("SMPDROP", Map.of("event", "claimed", "player", p.getName()));
    }

    /** The pod and the block under it: hoppers and hopper minecarts can only drain a container from right below, and
     *  the smp runs with Paper's hopper.disable-move-event (CPU), so onHopper never fires there; with the support
     *  block unbreakable nothing can get under the pod in survival. */
    boolean guarded(Block b) { return isPod(b) || isPod(b.getRelative(org.bukkit.block.BlockFace.UP)); }
    @EventHandler(priority = EventPriority.HIGHEST) void onBreak(BlockBreakEvent e) {
        if (!guarded(e.getBlock())) return;
        e.setCancelled(true);
        // review EVENTS-15: "wait for it to open" only while it is sealed, and only on the pod itself
        String key = !isPod(e.getBlock()) ? "drop-unbreakable-under"
                : pod.locked(plugin.clock().millis()) ? "drop-unbreakable" : "drop-unbreakable-open";
        plugin.messenger().send(e.getPlayer(), key, Messenger.Channel.ACTIONBAR);
    }
    @EventHandler(priority = EventPriority.HIGHEST) void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(this::guarded); }
    @EventHandler(priority = EventPriority.HIGHEST) void onBlockExplode(BlockExplodeEvent e) { e.blockList().removeIf(this::guarded); }
    @EventHandler(priority = EventPriority.HIGHEST) void onPiston(BlockPistonExtendEvent e) {
        if (e.getBlocks().stream().anyMatch(this::guarded)) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) void onPistonRetract(BlockPistonRetractEvent e) {
        if (e.getBlocks().stream().anyMatch(this::guarded)) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) void onBurn(BlockBurnEvent e) { if (guarded(e.getBlock())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) void onEntityChange(EntityChangeBlockEvent e) { if (guarded(e.getBlock())) e.setCancelled(true); }
    /** The smp runs with Paper's hopper move event off, so onHopper never fires there: nothing that pushes items may go
     *  next to a pod (a hopper on top filled it; review TEST-8). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPlaceNear(org.bukkit.event.block.BlockPlaceEvent e) {
        Material m = e.getBlockPlaced().getType();
        if (m != Material.HOPPER && m != Material.DROPPER && m != Material.DISPENSER && m != Material.CRAFTER) return;
        for (BlockFace f : List.of(BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)) {
            if (isPod(e.getBlockPlaced().getRelative(f))) {
                e.setCancelled(true);
                plugin.messenger().send(e.getPlayer(), "drop-no-feeding", Messenger.Channel.ACTIONBAR);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST) void onHopper(InventoryMoveItemEvent e) {   // servers with the move event on
        if (isPod(e.getSource()) || isPod(e.getDestination())) e.setCancelled(true);
    }

    // ------------------------------------------------------------------ admin (/smppolish drop)
    String status() {
        long now = plugin.clock().millis();
        if (pod != null) return "pod at " + pod.x + " " + pod.y + " " + pod.z + (pod.locked(now) ? ", unlocks in " + DropPod.clock(pod.remainingMs(now))
                : pod.claimedName != null ? ", claimed by " + pod.claimedName : ", open");
        return slot == null ? "no slot yet (next tick)" : "next drop slot: " + slot.atZone(plugin.settings().zone())
                + (!on() ? " (off)" : museumMode() ? " (museum mode: none)" : "");
    }

    String now(org.bukkit.command.CommandSender by) {
        if (museumMode()) return "museum mode: no drops after the season";
        if (pod != null) return "a pod is already out (cancel it first)";
        if (searching) return "already looking for a spot";
        World w = seasonWorld();
        if (w == null && by instanceof Player op && plugin.settings().testPlot(op.getWorld())) {
            // the test plot (owner 12-22: everything testable there): a pod close by, for the people on the plot only,
            // never on Discord. The scheduled drops stay season-only.
            search(op.getWorld(), op.getLocation(), 12, 40, 0);
            return "test plot: looking for a spot 12-40 blocks from you (only the test plot hears of it, not Discord)";
        }
        if (w == null) return "no season world loaded";
        search(w, 0);
        return "looking for a spot...";
    }

    /** A pod on the test plot (an op's `/smppolish drop now` there): told to that world only, never to Discord. */
    private boolean testPod(String world) {
        World w = Bukkit.getWorld(world);
        return w != null && plugin.settings().testPlot(w);
    }

    /** Who is told about a pod in that world: the season worlds, or for a test pod the people on the test plot. */
    private boolean hears(Player p, String world) {
        return testPod(world) ? p.getWorld().getName().equals(world) : plugin.settings().qol(p.getWorld());
    }

    void cancel() {
        if (pod != null) remove(false);
        slot = null;
        save();
    }

    private Map<String, Object> state() {
        Map<String, Object> m = new LinkedHashMap<>();
        long now = plugin.clock().millis();
        m.put("slot", slot == null ? "" : slot.toString());
        if (pod != null) {
            m.put("pod", Map.of("x", pod.x, "y", pod.y, "z", pod.z, "locked", pod.locked(now),
                    "claimedBy", pod.claimedName == null ? "" : pod.claimedName, "look", find(ItemDisplay.class, "look") != null,
                    "beam", find(BlockDisplay.class, "beam") != null, "label", find(TextDisplay.class, "label") == null ? ""
                            : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(find(TextDisplay.class, "label").text())));
            World w = Bukkit.getWorld(pod.world);
            boolean pin = false;
            if (w != null && Bukkit.getPluginManager().isPluginEnabled("squaremap")) {
                try { pin = DropMarkers.shown(w); } catch (RuntimeException | LinkageError ignored) { }
            }
            m.put("pin", pin);
        }
        Map<String, Long> c = new LinkedHashMap<>();
        claims.forEach((k, v) -> { Player p = Bukkit.getPlayer(k); c.put(p != null ? p.getName() : k.toString(), v); });
        m.put("claims", c);
        m.put("bar", barShown.size());
        return m;
    }

    // ------------------------------------------------------------------ persistence
    private void load() {
        SafeYaml.Loaded loaded = SafeYaml.load(file, plugin.getLogger());
        if (loaded.broken()) {
            broken = true;
            plugin.relay().admin("drops: " + loaded.note());
            return;
        }
        YamlConfiguration y = loaded.yaml();
        try {
            if (y.isString("slot")) slot = Instant.parse(y.getString("slot"));
            ConfigurationSection p = y.getConfigurationSection("pod");
            if (p != null) {
                pod = new DropPod(p.getString("world"), p.getInt("x"), p.getInt("y"), p.getInt("z"),
                        p.getLong("landed"), p.getLong("unlock"), p.getLong("despawn"));
                if (p.isString("claimed-by")) {
                    pod.claimedBy = UUID.fromString(p.getString("claimed-by"));
                    pod.claimedName = p.getString("claimed-name", "");
                }
            }
            ConfigurationSection c = y.getConfigurationSection("claims");
            if (c != null) for (String k : c.getKeys(false)) claims.put(UUID.fromString(k), c.getLong(k));
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "drops.yml: unreadable part (ignored)", e);
        }
    }

    private void save() {
        if (broken) return;
        YamlConfiguration y = new YamlConfiguration();
        if (slot != null) y.set("slot", slot.toString());
        if (pod != null) {
            y.set("pod.world", pod.world);
            y.set("pod.x", pod.x); y.set("pod.y", pod.y); y.set("pod.z", pod.z);
            y.set("pod.landed", pod.landedAt); y.set("pod.unlock", pod.unlockAt); y.set("pod.despawn", pod.despawnAt);
            if (pod.claimedBy != null) { y.set("pod.claimed-by", pod.claimedBy.toString()); y.set("pod.claimed-name", pod.claimedName); }
        }
        claims.forEach((k, v) -> y.set("claims." + k, v));
        try {
            SafeYaml.save(y, file);
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "could not save " + file, e);
        }
    }
}
