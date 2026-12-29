package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.LoaderRules;
import fun.cuzzilla.smp.polish.core.LoaderRules.Loader;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.persistence.PersistentDataType;

/**
 * Chunk loaders (owner, 2026-12-09): an expensive craftable lodestone that keeps its own chunk loaded while nobody is
 * near (furnaces, hoppers, redstone, animals keep going). Recipe: obsidian corners, an eye of ender on top, three diamond
 * blocks and a netherite ingot in the middle. {@code per-player} each (owner = whoever placed it). A loader whose owner
 * hasn't played for {@code dormant-days} loads nothing until they're back (no server-wide cap: owner 2026-12-10).
 * Only the tagged item loads chunks: a plain lodestone stays vanilla. Season worlds + the test plot (Settings.play), so the museum and
 * the arena never register the recipe. A plugin chunk ticket per loader, saved in loaders.yml and restored on start.
 * The block can't be blown up, pushed or burned; breaking it gives the loader back.
 */
final class ChunkLoaders implements Listener {
    private final SmpPolish plugin;
    private final File file;
    private final NamespacedKey tag, recipeKey, lookKey;
    /** The model in the client's built-in pack (client/icons/assets/smp). Vanilla clients would show a missing model. */
    static final NamespacedKey MODEL = new NamespacedKey("smp", "chunk_loader");
    private final Map<String, Loader> loaders = new LinkedHashMap<>();
    /** Owner -> last time seen online (plugin clock), persisted: drives dormancy. */
    private final Map<UUID, Long> lastSeen = new java.util.HashMap<>();
    /** Loaders whose chunk ticket is held right now. */
    private final java.util.Set<String> ticketed = new java.util.HashSet<>();
    private boolean broken;

    ChunkLoaders(SmpPolish plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "loaders.yml");
        this.tag = new NamespacedKey(plugin, "chunk-loader");
        this.recipeKey = new NamespacedKey(plugin, "chunk_loader");
        this.lookKey = new NamespacedKey(plugin, "chunk-loader-look");
        load();
        if (on()) {
            Bukkit.removeRecipe(recipeKey);
            ShapedRecipe r = new ShapedRecipe(recipeKey, item());
            r.shape("OEO", "DND", "ODO");
            r.setIngredient('O', Material.OBSIDIAN);
            r.setIngredient('E', Material.ENDER_EYE);
            r.setIngredient('D', Material.DIAMOND_BLOCK);
            r.setIngredient('N', Material.NETHERITE_INGOT);
            Bukkit.addRecipe(r);
        }
        if (on()) plugin.howTo().add(HowTo.card("chunk-loader", p -> item()).insteadOf("chunk-loader").next(this::showChunk)
                .values(p -> new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[]{Placeholder.unparsed("n", Integer.toString(perPlayer())), days()}));
        Bukkit.getScheduler().runTask(plugin, this::refresh);
        Bukkit.getScheduler().runTaskTimer(plugin, this::verify, 1200, 1200);
        plugin.testHooks().state("loaders", a -> {
            List<Map<String, Object>> l = new ArrayList<>();
            for (Loader x : loaders.values()) {
                World w = Bukkit.getWorld(x.world());
                l.add(Map.of("owner", x.ownerName(), "world", x.world(), "x", x.x(), "y", x.y(), "z", x.z(),
                        "ticket", w != null && w.getPluginChunkTickets().getOrDefault(plugin, List.of()).stream()
                                .anyMatch(c -> c.getX() == x.chunkX() && c.getZ() == x.chunkZ()),
                        "loaded", w != null && w.isChunkLoaded(x.chunkX(), x.chunkZ()), "active", ticketed.contains(x.key()),
                        "look", findLook(x) != null, "label", findLabel(x) == null ? ""
                                : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(findLabel(x).text())));
            }
            return Map.of("loaders", l, "recipe", Bukkit.getRecipe(recipeKey) != null);
        });
        // a loader owned by someone who is offline and was last seen <hours> ago (dormancy): `state loader-fake x y z hours`
        plugin.testHooks().state("loader-fake", a -> {
            String[] v = a.trim().split("\\s+");
            World w = Bukkit.getWorlds().get(0);
            UUID owner = UUID.nameUUIDFromBytes(("fake-owner-" + v[0]).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Loader l = new Loader(owner, "fakeowner", w.getName(), Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]), plugin.clock().millis());
            w.getBlockAt(l.x(), l.y(), l.z()).setType(Material.LODESTONE);
            loaders.put(l.key(), l);
            lastSeen.put(owner, plugin.clock().millis() - (long) (Double.parseDouble(v[3]) * 3_600_000L));
            refresh();
            look(l);
            return Map.of("active", ticketed.contains(l.key()));
        });
        plugin.testHooks().state("loader-item", a -> {            // gives the tagged item: `state loader-item <player>`
            Player p = Bukkit.getPlayerExact(a);
            if (p != null) p.getInventory().addItem(item());
            return Map.of("given", p != null);
        });
        plugin.testHooks().reset("loaders", () -> {
            for (Loader x : List.copyOf(loaders.values())) { release(x); removeLook(x); }
            loaders.clear();
            save();
        });
    }

    boolean on() {
        return plugin.settings().on("chunk-loaders.enabled") && !plugin.settings().qolWorlds().isEmpty();
    }

    private int perPlayer() { return plugin.settings().merged().getInt("chunk-loaders.per-player"); }
    private int maxTotal() { return plugin.settings().merged().getInt("chunk-loaders.max-total"); }   // 0 = no cap
    private long dormantMillis() { return Math.round(plugin.settings().merged().getDouble("chunk-loaders.dormant-days") * 86_400_000L); }

    ItemStack item() {
        ItemStack s = new ItemStack(Material.LODESTONE);
        s.editMeta(m -> {
            m.displayName(Component.text("Chunk Loader", Brand.GLOW).decoration(TextDecoration.ITALIC, false));
            m.lore(List.of(
                    Component.text("your farm keeps running while you're away", Brand.IRON).decoration(TextDecoration.ITALIC, false),
                    Component.text("furnaces, hoppers, animals · not crops", Brand.IRON).decoration(TextDecoration.ITALIC, false),
                    Component.text(perPlayer() + " per player · break it to take it back", Brand.IRON).decoration(TextDecoration.ITALIC, false)));
            m.setItemModel(MODEL);                                // client/icons: the glowing-rune look
            m.setEnchantmentGlintOverride(true);
            m.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
        });
        return s;
    }

    boolean isLoaderItem(ItemStack s) {
        return s != null && s.getType() == Material.LODESTONE && s.hasItemMeta()
                && s.getItemMeta().getPersistentDataContainer().has(tag, PersistentDataType.BYTE);
    }

    /** Registered and still a lodestone: a stale key (the world was replaced, /setblock) is no loader. */
    private Loader at(Block b) {
        Loader l = loaders.get(key(b));
        return l != null && b.getType() == Material.LODESTONE ? l : null;
    }

    private static String key(Block b) {
        return b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
    }

    private void drop(Loader l, String why) {
        loaders.remove(l.key());
        release(l);
        removeLook(l);
        save();
        plugin.getLogger().info("chunk loader of " + l.ownerName() + " at " + l.key() + " " + why + ": released");
    }

    /**
     * Review REG-3: a record whose block is something else (a wiped world, /setblock) goes as soon as its chunk loads,
     * not a minute later, and a plain lodestone placed on such a spot never becomes a loader.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPlainPlace(BlockPlaceEvent e) {
        if (isLoaderItem(e.getItemInHand())) return;
        Loader l = loaders.get(key(e.getBlockPlaced()));
        if (l != null) drop(l, "replaced by a plain block");
    }

    @EventHandler
    void onChunkStale(org.bukkit.event.world.ChunkLoadEvent e) {
        String w = e.getWorld().getName();
        int cx = e.getChunk().getX(), cz = e.getChunk().getZ();
        for (Loader l : List.copyOf(loaders.values())) {
            if (!l.sameChunk(w, cx, cz)) continue;
            Bukkit.getScheduler().runTask(plugin, () -> {
                World world = Bukkit.getWorld(l.world());
                if (loaders.get(l.key()) == l && world != null && world.isChunkLoaded(cx, cz)
                        && world.getBlockAt(l.x(), l.y(), l.z()).getType() != Material.LODESTONE) drop(l, "is gone");
            });
        }
    }

    // ------------------------------------------------------------------ discovery
    @EventHandler
    void onJoin(PlayerJoinEvent e) {
        if (on()) e.getPlayer().discoverRecipe(recipeKey);          // shows in the recipe book: the discovery path
    }

    /** A right-click on a placed one with an empty hand: how it works, again. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onRead(org.bukkit.event.player.PlayerInteractEvent e) {
        if (e.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK || e.getHand() != org.bukkit.inventory.EquipmentSlot.HAND
                || e.getPlayer().isSneaking() || !e.getPlayer().getInventory().getItemInMainHand().isEmpty() || at(e.getClickedBlock()) == null) return;
        plugin.howTo().open(e.getPlayer(), "chunk-loader", null);
    }

    /** The edge of the chunk the nearest loader keeps running, as sparks for ten seconds, only for this player. */
    private void showChunk(Player p) {
        Loader l = null;
        double best = 32 * 32;
        for (Loader x : loaders.values()) {
            if (!x.world().equals(p.getWorld().getName())) continue;
            double d = p.getLocation().distanceSquared(new Location(p.getWorld(), x.x() + 0.5, x.y(), x.z() + 0.5));
            if (d < best) { best = d; l = x; }
        }
        if (l == null) { plugin.messenger().send(p, "chunk-loader-none-near", Messenger.Channel.ACTIONBAR); return; }
        World w = p.getWorld();
        int x0 = l.chunkX() << 4, z0 = l.chunkZ() << 4;
        var dust = new org.bukkit.Particle.DustOptions(org.bukkit.Color.fromRGB(Brand.GLOW.value()), 1.4f);
        int[] left = {20};
        plugin.testHooks().log("SMPLOADER", Map.of("event", "shown", "player", p.getName(), "cx", l.chunkX(), "cz", l.chunkZ()));
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (!p.isOnline() || p.getWorld() != w || --left[0] < 0) { task.cancel(); return; }
            double y = p.getLocation().getY();
            for (int i = 0; i <= 16; i++) for (double h = 0.3; h < 3; h += 1.2) {
                for (double[] at : new double[][]{{x0 + i, z0}, {x0 + i, z0 + 16}, {x0, z0 + i}, {x0 + 16, z0 + i}})
                    p.spawnParticle(org.bukkit.Particle.DUST, at[0], y + h, at[1], 1, 0, 0, 0, 0, dust);
            }
        }, 1, 10);
    }

    // ------------------------------------------------------------------ place / break
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onPlace(BlockPlaceEvent e) {
        if (!isLoaderItem(e.getItemInHand())) return;
        Player p = e.getPlayer();
        Block b = e.getBlockPlaced();
        if (!on() || !plugin.settings().play(b.getWorld())) {
            e.setCancelled(true);
            plugin.messenger().send(p, "chunk-loader-world", Messenger.Channel.ACTIONBAR);
            return;
        }
        LoaderRules.Verdict v = LoaderRules.place(loaders.values(), w -> Bukkit.getWorld(w) != null, p.getUniqueId(), b.getWorld().getName(), b.getX(), b.getZ(),
                perPlayer(), maxTotal());
        if (v != LoaderRules.Verdict.OK) {
            e.setCancelled(true);
            String key = switch (v) {
                case SAME_CHUNK -> "chunk-loader-same-chunk";
                case OWN_LIMIT -> "chunk-loader-own-limit";
                default -> "chunk-loader-server-cap";
            };
            plugin.messenger().send(p, key, Messenger.Channel.ACTIONBAR, Placeholder.unparsed("n", Integer.toString(
                    v == LoaderRules.Verdict.SERVER_CAP ? maxTotal() : perPlayer())));
            plugin.testHooks().log("SMPLOADER", Map.of("event", "refused", "player", p.getName(), "why", v.name()));
            return;
        }
        Loader l = new Loader(p.getUniqueId(), p.getName(), b.getWorld().getName(), b.getX(), b.getY(), b.getZ(), plugin.clock().millis());
        loaders.put(l.key(), l);
        lastSeen.put(p.getUniqueId(), plugin.clock().millis());
        refresh();
        look(l);
        save();
        long mine = LoaderRules.owned(loaders.values(), p.getUniqueId());
        plugin.messenger().send(p, "chunk-loader-placed", Messenger.Channel.CHAT,
                Placeholder.unparsed("cx", Integer.toString(l.chunkX())), Placeholder.unparsed("cz", Integer.toString(l.chunkZ())),
                Placeholder.unparsed("used", Long.toString(mine)), Placeholder.unparsed("n", Integer.toString(perPlayer())));
        plugin.howTo().offer(p, "chunk-loader");
        plugin.testHooks().log("SMPLOADER", Map.of("event", "placed", "player", p.getName(), "x", l.x(), "y", l.y(), "z", l.z()));
    }

    // MONITOR: the refund only once the break is final (review REG-6: at HIGH a later canceller left a plain block
    // behind after the item had already dropped)
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onBreak(BlockBreakEvent e) {
        Loader l = at(e.getBlock());
        if (l == null) return;
        e.setDropItems(false);                                    // the loader comes back, not a plain lodestone
        if (e.getPlayer().getGameMode() != GameMode.CREATIVE) {
            Location c = e.getBlock().getLocation().add(0.5, 0.5, 0.5);
            e.getBlock().getWorld().dropItemNaturally(c, item());
        }
        loaders.remove(l.key());
        release(l);
        removeLook(l);
        save();
        plugin.messenger().send(e.getPlayer(), "chunk-loader-removed", Messenger.Channel.ACTIONBAR);
        if (!e.getPlayer().getUniqueId().equals(l.owner())) {
            Player owner = Bukkit.getPlayer(l.owner());
            if (owner != null) plugin.messenger().send(owner, "chunk-loader-broken", Messenger.Channel.CHAT,
                    Placeholder.unparsed("who", e.getPlayer().getName()), Placeholder.unparsed("x", Integer.toString(l.x())),
                    Placeholder.unparsed("y", Integer.toString(l.y())), Placeholder.unparsed("z", Integer.toString(l.z())));
        }
        plugin.testHooks().log("SMPLOADER", Map.of("event", "broken", "player", e.getPlayer().getName(), "owner", l.ownerName()));
    }

    // an expensive block: nothing but a player's pickaxe takes it away (like graves)
    boolean guarded(Block b) { return at(b) != null; }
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

    // ------------------------------------------------------------------ tickets + dormancy
    @EventHandler
    void onWorldLoad(WorldLoadEvent e) {
        ticketed.removeIf(k -> k.startsWith(e.getWorld().getName() + ":"));
        refresh();
    }

    @EventHandler
    void onJoinSeen(PlayerJoinEvent e) {
        if (owns(e.getPlayer().getUniqueId())) { lastSeen.put(e.getPlayer().getUniqueId(), plugin.clock().millis()); refresh(); save(); }
    }

    @EventHandler
    void onQuitSeen(org.bukkit.event.player.PlayerQuitEvent e) {
        if (owns(e.getPlayer().getUniqueId())) { lastSeen.put(e.getPlayer().getUniqueId(), plugin.clock().millis()); save(); }
    }

    private boolean owns(UUID id) {
        return loaders.values().stream().anyMatch(l -> l.owner().equals(id));
    }

    /** Hold a ticket exactly for the active loaders (owner online or seen within the dormant window). */
    private void refresh() {
        long now = plugin.clock().millis();
        for (Loader l : loaders.values()) {
            World w = Bukkit.getWorld(l.world());
            if (w == null) continue;
            boolean online = Bukkit.getPlayer(l.owner()) != null;
            if (online) lastSeen.put(l.owner(), now);
            boolean want = on() && LoaderRules.active(online, lastSeen.get(l.owner()), now, dormantMillis());
            boolean has = ticketed.contains(l.key());
            if (want && !has) {
                w.addPluginChunkTicket(l.chunkX(), l.chunkZ(), plugin);
                ticketed.add(l.key());
                label(l);
            } else if (!want && has) {
                release(l);
                label(l);
            }
        }
    }

    private void release(Loader l) {
        ticketed.remove(l.key());
        if (loaders.values().stream().anyMatch(o -> o != l && ticketed.contains(o.key()) && o.sameChunk(l.world(), l.chunkX(), l.chunkZ())))
            return;                                                    // (one per chunk, but never drop someone else's)
        World w = Bukkit.getWorld(l.world());
        if (w != null) w.removePluginChunkTicket(l.chunkX(), l.chunkZ(), plugin);
    }

    /** A loader whose block is gone some other way (/setblock, /fill) stops loading its chunk. Once a minute. */
    private void verify() {
        for (Loader l : List.copyOf(loaders.values())) {
            World w = Bukkit.getWorld(l.world());
            if (w == null || !w.isChunkLoaded(l.chunkX(), l.chunkZ())) continue;
            if (w.getBlockAt(l.x(), l.y(), l.z()).getType() != Material.LODESTONE) drop(l, "is gone");
        }
        refresh();                                                     // dormancy: owners coming and going
        for (Loader l : loaders.values()) {
            World w = Bukkit.getWorld(l.world());
            if (w != null && w.isChunkLoaded(l.chunkX(), l.chunkZ()) && (findLook(l) == null || findLabel(l) == null)) look(l);
        }
    }

    // ------------------------------------------------------------------ the look
    // A placed loader is a vanilla lodestone underneath (its block texture can't change per block); an item display of
    // the loader model sits around it, a hair bigger so its faces win. Display entities don't tick and have no hitbox:
    // clicks and mining still reach the lodestone. Full brightness so the runes glow in the dark.
    private void look(Loader l) {
        label(l);
        World w = Bukkit.getWorld(l.world());
        if (w == null || findLook(l) != null) return;
        ItemStack model = new ItemStack(Material.LODESTONE);
        model.editMeta(m -> m.setItemModel(MODEL));
        w.spawn(new Location(w, l.x() + 0.5, l.y() + 0.5, l.z() + 0.5), org.bukkit.entity.ItemDisplay.class, d -> {
            d.setItemStack(model);
            d.setItemDisplayTransform(org.bukkit.entity.ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(), new org.joml.AxisAngle4f(),
                    new org.joml.Vector3f(1.004f, 1.004f, 1.004f), new org.joml.AxisAngle4f()));
            d.setBrightness(new org.bukkit.entity.Display.Brightness(15, 15));
            d.setPersistent(true);
            d.getPersistentDataContainer().set(lookKey, PersistentDataType.STRING, l.key());
        });
    }

    private org.bukkit.entity.ItemDisplay findLook(Loader l) {
        return find(l, org.bukkit.entity.ItemDisplay.class, l.key());
    }

    private org.bukkit.entity.TextDisplay findLabel(Loader l) {
        return find(l, org.bukkit.entity.TextDisplay.class, "label:" + l.key());
    }

    private <T extends org.bukkit.entity.Display> T find(Loader l, Class<T> type, String id) {
        World w = Bukkit.getWorld(l.world());
        if (w == null || !w.isChunkLoaded(l.chunkX(), l.chunkZ())) return null;
        for (T d : w.getNearbyEntitiesByType(type, new Location(w, l.x() + 0.5, l.y() + 1, l.z() + 0.5), 1.2))
            if (id.equals(d.getPersistentDataContainer().get(lookKey, PersistentDataType.STRING))) return d;
        return null;
    }

    private void removeLook(Loader l) {
        org.bukkit.entity.ItemDisplay d = findLook(l);
        if (d != null) d.remove();
        org.bukkit.entity.TextDisplay t = findLabel(l);
        if (t != null) t.remove();
    }

    /** "X's chunk loader" floating above it (owner 2026-12-10), "· asleep" while its owner is away too long. */
    private void label(Loader l) {
        World w = Bukkit.getWorld(l.world());
        if (w == null || !w.isChunkLoaded(l.chunkX(), l.chunkZ())) return;
        boolean awake = ticketed.contains(l.key());
        Component text = plugin.messenger().render(awake ? "chunk-loader-title" : "chunk-loader-title-asleep",
                Messenger.Channel.ACTIONBAR, Placeholder.unparsed("owner", l.ownerName()));
        if (text == null) text = Component.text(l.ownerName() + "'s chunk loader", Brand.GLOW);
        org.bukkit.entity.TextDisplay t = findLabel(l);
        if (t == null) {
            Component first = text;
            t = w.spawn(new Location(w, l.x() + 0.5, l.y() + 1.35, l.z() + 0.5), org.bukkit.entity.TextDisplay.class, d -> {
                d.text(first);
                d.setBillboard(org.bukkit.entity.Display.Billboard.CENTER);
                d.setPersistent(true);
                d.setViewRange(0.25f);                                     // ~16 blocks: a label, not a beacon
                d.getPersistentDataContainer().set(lookKey, PersistentDataType.STRING, "label:" + l.key());
            });
        } else if (!text.equals(t.text())) {
            t.text(text);
        }
    }

    // ------------------------------------------------------------------ admin (/smppolish loaders)
    List<Loader> list() {
        return List.copyOf(loaders.values());
    }

    boolean remove(String key) {
        Loader l = loaders.remove(key);
        if (l == null) return false;
        release(l);
        removeLook(l);
        save();
        return true;
    }

    // ------------------------------------------------------------------ persistence
    private void load() {
        SafeYaml.Loaded loaded = SafeYaml.load(file, plugin.getLogger());
        if (loaded.broken()) {
            broken = true;
            plugin.relay().admin("loaders: " + loaded.note());
            return;
        }
        fromYaml(loaded.yaml(), loaders, lastSeen, plugin.getLogger());
    }

    /** The file's contents into the two maps (an unreadable entry is dropped and logged, never the whole file). */
    static void fromYaml(final YamlConfiguration y, final Map<String, Loader> into, final Map<UUID, Long> seenInto,
                         final java.util.logging.Logger log) {
        ConfigurationSection s = y.getConfigurationSection("loaders");
        if (s != null) for (String k : s.getKeys(false)) {
            try {
                ConfigurationSection c = s.getConfigurationSection(k);
                Loader l = new Loader(UUID.fromString(c.getString("owner")), c.getString("owner-name", ""), c.getString("world"),
                        c.getInt("x"), c.getInt("y"), c.getInt("z"), c.getLong("placed"));
                into.put(l.key(), l);
            } catch (RuntimeException ex) {
                log.log(Level.SEVERE, "unreadable chunk loader " + k + " (dropped)", ex);
            }
        }
        ConfigurationSection seen = y.getConfigurationSection("last-seen");
        if (seen != null) for (String k : seen.getKeys(false)) {
            try { seenInto.put(UUID.fromString(k), seen.getLong(k)); } catch (IllegalArgumentException ignored) { }
        }
    }

    static YamlConfiguration toYaml(final java.util.Collection<Loader> loaders, final Map<UUID, Long> lastSeen) {
        YamlConfiguration y = new YamlConfiguration();
        int i = 0;
        for (Loader l : loaders) {
            String p = "loaders.l" + i++;
            y.set(p + ".owner", l.owner().toString());
            y.set(p + ".owner-name", l.ownerName());
            y.set(p + ".world", l.world());
            y.set(p + ".x", l.x()); y.set(p + ".y", l.y()); y.set(p + ".z", l.z());
            y.set(p + ".placed", l.placed());
        }
        for (Loader l : loaders) {                                    // only owners that still have loaders
            Long t = lastSeen.get(l.owner());
            if (t != null) y.set("last-seen." + l.owner(), t);
        }
        return y;
    }

    private void save() {
        if (broken) return;
        YamlConfiguration y = toYaml(loaders.values(), lastSeen);
        try {
            SafeYaml.save(y, file);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "could not save " + file, ex);
        }
    }

    /** The hint names the configured dormancy, not a fixed number (review DOC-23). */
    private net.kyori.adventure.text.minimessage.tag.resolver.TagResolver days() {
        return Placeholder.unparsed("days", Integer.toString(plugin.settings().merged().getInt("chunk-loaders.dormant-days", 3)));
    }
}
